package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.business.assets.AssetAction;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Real 资产申请单 (fa_asset_apply) adapter for approved Feishu asset requisitions.
 * The endpoints below are zero-code APIs created in the Kingdee test account.
 */
final class RealAssetApplicationDocuments {
    static final String FORM_ID = "fa_asset_apply";
    static final String SAVE_PATH = "/v2/bo13/fa/fa_asset_apply/ap_assetapply_save";
    static final String QUERY_PATH = "/v2/bo13/fa/fa_asset_apply/ap_assetapply_query";

    private final EnterpriseApiClient api;
    private final ObjectMapper json;

    RealAssetApplicationDocuments(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
    }

    record Document(String id, String billNo, String status) {}

    static String billNumberForSource(String source) {
        if (source == null || !source.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Expected a Feishu approval UUID for asset application bill number");
        String digits = new BigInteger(source.replace("-", ""), 16).toString(32).toUpperCase(Locale.ROOT);
        return "FA" + "0".repeat(26 - digits.length()) + digits;
    }

    static Map<String, Object> buildSaveRequest(Approval approval, FoundationMappings.ApprovalCodes codes,
                                                LocalDate applyDate) {
        if (approval == null || approval.businessType() != Models.Business.ASSET)
            throw new IllegalArgumentException("Expected an asset approval");
        if (!AssetAction.REQUISITION.equals(AssetAction.parse(string(approval.fields().get("actionType")))))
            throw new IllegalArgumentException("Only asset requisition can create an asset application");
        if (codes == null || codes.organizationCode().isBlank() || codes.applicantCode().isBlank()
                || codes.departmentCode().isBlank())
            throw new IllegalArgumentException("Missing verified Kingdee organization, applicant, or department mapping");
        if (applyDate == null) throw new IllegalArgumentException("Missing asset application date");

        List<Map<String, Object>> entries = new ArrayList<>();
        Object assets = approval.fields().get("assets");
        if (!(assets instanceof List<?> rawLines) || rawLines.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        for (Object rawLine : rawLines) {
            if (!(rawLine instanceof Map<?, ?> line))
                throw new IllegalArgumentException("Invalid asset detail row");
            String assetName = requiredText(line.get("assetName"), "资产名称");
            BigDecimal quantity = positiveQuantity(line.get("quantity"));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("asset_name", assetName);
            entry.put("number", plainNumber(quantity));
            entries.add(entry);
        }

        String reason = string(approval.fields().get("necessity")).strip();
        if (reason.isBlank()) reason = "飞书固定资产领用审批";
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("billno", billNumberForSource(approval.instanceId()));
        request.put("billstatus", "A");
        request.put("apply_date", applyDate.toString());
        request.put("apply_reason", reason);
        request.put("org_number", codes.organizationCode());
        request.put("applyuser_number", codes.applicantCode());
        request.put("assetorg_number", codes.organizationCode());
        request.put("department_number", codes.departmentCode());
        request.put("entryentity", entries);
        return request;
    }

    private static String requiredText(Object value, String field) {
        String text = string(value).strip();
        if (text.isEmpty()) throw new IllegalArgumentException(field + " is required");
        return text;
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static BigDecimal positiveQuantity(Object value) {
        if (value == null) throw new IllegalArgumentException("数量 is required");
        try {
            BigDecimal quantity = new BigDecimal(string(value).replace(",", "").strip());
            if (quantity.signum() <= 0) throw new IllegalArgumentException("数量 must be positive");
            return quantity;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("数量 must be numeric: " + value, error);
        }
    }

    private static Number plainNumber(BigDecimal value) {
        BigDecimal normalized = value.stripTrailingZeros();
        return normalized.scale() <= 0 ? normalized.toBigIntegerExact() : normalized;
    }

    static Map<String, Object> queryRequest(String billNo) {
        if (billNo == null || billNo.isBlank()) throw new IllegalArgumentException("asset application billno is required");
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("billno", billNo);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("pageNo", 1);
        request.put("pageSize", 20);
        request.put("data", filter);
        return request;
    }

    static Map<String, Object> saveRequest(Map<String, Object> data) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("data", data);
        return request;
    }

    Document find(String billNo) throws Exception {
        JsonNode response = api.queryKingdee(QUERY_PATH, queryRequest(billNo));
        JsonNode data = response.path("data");
        JsonNode rows;
        if (data.isArray()) {
            rows = data;
        } else if (data.isObject() && data.path("rows").isArray()) {
            rows = data.path("rows");
            if (data.has("totalCount") && data.path("totalCount").asLong(-1) != rows.size())
                throw new IllegalStateException("Kingdee asset-application query returned an incomplete result");
        } else if (data.isNull() || data.isMissingNode()) {
            return null;
        } else {
            throw new IllegalStateException("Kingdee asset-application query did not return a row array");
        }
        if (rows.isEmpty()) return null;
        if (rows.size() != 1) throw new IllegalStateException("Multiple asset applications matched billno " + billNo);
        JsonNode row = rows.get(0);
        if (!billNo.equals(row.path("billno").asText()))
            throw new IllegalStateException("Kingdee asset-application query billno does not match");
        String status = row.path("billstatus").asText("").strip();
        if (status.isEmpty()) throw new IllegalStateException("Kingdee asset application has no billstatus");
        return new Document(row.path("id").asText(""), billNo, status);
    }

    /** Query first, write once only if absent, then verify by the same billno. */
    Document saveAndReadback(String source, Map<String, Object> request) throws Exception {
        String billNo = string(request.get("billno")).strip();
        if (billNo.isEmpty()) throw new IllegalArgumentException("asset application billno is required");
        Document existing = find(billNo);
        if (existing != null) return existing;
        Exception writeError = null;
        try {
            api.saveKingdee(SAVE_PATH, saveRequest(request), "ASSET_APPLICATION:" + source);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception error) {
            writeError = error;
        }
        Document confirmed = null;
        for (int attempt = 0; attempt < 3 && confirmed == null; attempt++) {
            if (attempt > 0) Thread.sleep(400);
            confirmed = find(billNo);
        }
        if (confirmed == null) {
            if (writeError != null)
                throw new IllegalStateException("金蝶资产申请单保存失败：" + writeError.getMessage(), writeError);
            throw new IllegalStateException("金蝶资产申请单保存后未回查到单据");
        }
        if (!"A".equals(confirmed.status()))
            throw new IllegalStateException("金蝶资产申请单不是暂存状态：" + confirmed.status());
        return confirmed;
    }
}
