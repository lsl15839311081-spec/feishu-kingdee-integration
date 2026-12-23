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
 * Real 清理申请单 (fa_clearapplybill) adapter for approved Feishu asset disposals.
 * Both paths are zero-code APIs configured in the Kingdee test account:
 * ap_clearapplybill_save and ap_clearapplybill_query (billno, exact match).
 */
final class RealAssetClearanceDocuments {
    static final String FORM_ID = "fa_clearapplybill";
    static final String SAVE_PATH = "/v2/bo13/fa/fa_clearapplybill/ap_clearapplybill_save";
    static final String QUERY_PATH = "/v2/bo13/fa/fa_clearapplybill/ap_clearapplybill_query";

    private final EnterpriseApiClient api;
    private final ObjectMapper json;

    RealAssetClearanceDocuments(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
    }

    record Document(String id, String billNo, String status) {}

    /**
     * Stable Kingdee bill number for a Feishu approval instance. The prefix keeps
     * it under the 30-character limit and all 128 UUID bits remain in the suffix.
     */
    static String billNumberForSource(String source) {
        if (source == null || !source.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Expected a Feishu approval UUID for cleanup bill number");
        String digits = new BigInteger(source.replace("-", ""), 16).toString(32).toUpperCase(Locale.ROOT);
        return "FS" + "0".repeat(26 - digits.length()) + digits;
    }

    static Map<String, Object> buildSaveRequest(Approval approval, FoundationMappings.ApprovalCodes codes,
                                                LocalDate clearDate) {
        if (approval == null || approval.businessType() != Models.Business.ASSET)
            throw new IllegalArgumentException("Expected an asset approval");
        if (!AssetAction.DISPOSAL.equals(AssetAction.parse(string(approval.fields().get("actionType")))))
            throw new IllegalArgumentException("Only asset disposal can create a cleanup application");
        if (codes == null || codes.organizationCode().isBlank() || codes.applicantCode().isBlank())
            throw new IllegalArgumentException("Missing verified Kingdee organization or applicant mapping");
        if (clearDate == null) throw new IllegalArgumentException("Missing cleanup application date");

        List<Map<String, Object>> entries = new ArrayList<>();
        Object assets = approval.fields().get("assets");
        if (!(assets instanceof List<?> rawLines) || rawLines.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        for (Object rawLine : rawLines) {
            if (!(rawLine instanceof Map<?, ?> line))
                throw new IllegalArgumentException("Invalid asset detail row");
            String assetCode = requiredText(line.get("assetCode"), "资产编码");
            BigDecimal quantity = positiveQuantity(line.get("quantity"));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("realcard_number", assetCode);
            entry.put("clearqty", plainNumber(quantity));
            entries.add(entry);
        }

        String reason = string(approval.fields().get("necessity")).strip();
        if (reason.isBlank()) reason = "飞书固定资产处置审批";
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("billno", billNumberForSource(approval.instanceId()));
        request.put("billstatus", "A");
        request.put("cleardate", clearDate.toString());
        request.put("reaseon", reason);
        request.put("org_number", codes.organizationCode());
        request.put("handler_number", codes.applicantCode());
        request.put("assetunit_number", codes.organizationCode());
        request.put("clrapplybill_entry", entries);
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
        if (value == null) throw new IllegalArgumentException("申请清理数量 is required");
        try {
            BigDecimal quantity = new BigDecimal(string(value).replace(",", "").strip());
            if (quantity.signum() <= 0) throw new IllegalArgumentException("申请清理数量 must be positive");
            return quantity;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("申请清理数量 must be numeric: " + value, error);
        }
    }

    private static Number plainNumber(BigDecimal value) {
        BigDecimal normalized = value.stripTrailingZeros();
        return normalized.scale() <= 0 ? normalized.toBigIntegerExact() : normalized;
    }

    static Map<String, Object> queryRequest(String billNo) {
        if (billNo == null || billNo.isBlank()) throw new IllegalArgumentException("cleanup billno is required");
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

    /** Returns the single exact billno match, or null when the cleanup application does not exist. */
    Document find(String billNo) throws Exception {
        JsonNode response = api.queryKingdee(QUERY_PATH, queryRequest(billNo));
        JsonNode data = response.path("data");
        JsonNode rows;
        if (data.isArray()) {
            rows = data;
        } else if (data.isObject() && data.path("rows").isArray()) {
            rows = data.path("rows");
            if (data.has("totalCount") && data.path("totalCount").asLong(-1) != rows.size())
                throw new IllegalStateException("Kingdee cleanup query returned an incomplete result");
        } else if (data.isNull() || data.isMissingNode()) {
            return null;
        } else {
            throw new IllegalStateException("Kingdee cleanup query did not return a row array");
        }
        if (rows.isEmpty()) return null;
        if (rows.size() != 1) throw new IllegalStateException("Multiple cleanup applications matched billno " + billNo);
        JsonNode row = rows.get(0);
        if (!billNo.equals(row.path("billno").asText()))
            throw new IllegalStateException("Kingdee cleanup query billno does not match");
        String status = row.path("billstatus").asText("").strip();
        if (status.isEmpty()) throw new IllegalStateException("Kingdee cleanup application has no billstatus");
        return new Document(row.path("id").asText(""), billNo, status);
    }

    /**
     * Lookup before writing, save once, then lookup again. A lost/uncertain response
     * is resolved by readback rather than by repeating the write.
     */
    Document saveAndReadback(String source, Map<String, Object> request) throws Exception {
        String billNo = string(request.get("billno")).strip();
        if (billNo.isEmpty()) throw new IllegalArgumentException("cleanup billno is required");
        Document existing = find(billNo);
        if (existing != null) return existing;
        Exception writeError = null;
        try {
            api.saveKingdee(SAVE_PATH, saveRequest(request), "ASSET_CLEARANCE:" + source);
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
                throw new IllegalStateException("金蝶清理申请单保存失败：" + writeError.getMessage(), writeError);
            throw new IllegalStateException("金蝶清理申请单保存后未回查到单据");
        }
        if (!"A".equals(confirmed.status()))
            throw new IllegalStateException("金蝶清理申请单不是暂存状态：" + confirmed.status());
        return confirmed;
    }
}
