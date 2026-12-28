package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.business.assets.AssetAction;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Contract helpers for the Kingdee asset-change order (fa_change_dept).
 *
 * <p>The zero-code API pair ap_assetchange_save / ap_assetchange_query exists
 * in the test account. The operation API's generated request example wraps the
 * document in a one-element {@code data} array, unlike the older asset-apply
 * and clearance adapters. The actual end-to-end save is not wired into
 * {@link RealBusinessDispatch} yet because the required hidden asset-card
 * reference still has to be confirmed.</p>
 */
final class RealAssetChangeDocuments {
    static final String FORM_ID = "fa_change_dept";
    static final String SAVE_PATH = "/v2/bo13/fa/fa_change_dept/ap_assetchange_save";
    static final String QUERY_PATH = "/v2/bo13/fa/fa_change_dept/ap_assetchange_query";

    /** fa_change_item number for the "使用部门" change item observed in the Kingdee UI. */
    static final String CHANGE_ITEM_USED_DEPARTMENT = "headusedept";

    private final EnterpriseApiClient api;
    private final ObjectMapper json;

    RealAssetChangeDocuments(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
    }

    record Document(String id, String billNo, String status) {}

    /** Stable, 28-character Kingdee bill number for a Feishu approval UUID. */
    static String billNumberForSource(String source) {
        if (source == null || !source.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Expected a Feishu approval UUID for asset change bill number");
        String digits = new BigInteger(source.replace("-", ""), 16).toString(32).toUpperCase(Locale.ROOT);
        return "FC" + "0".repeat(26 - digits.length()) + digits;
    }

    /**
     * Builds the first minimal "using department only" asset-change draft.
     *
     * <p>The before-department code must come from the real card/card lookup,
     * not from the applicant's Feishu department. {@code afterDepartmentCode}
     * must be a verified Kingdee administrative-organization code rather than a
     * Feishu department id. Those mappings are deliberately passed in here so
     * this builder never guesses identity or department values.</p>
     */
    static Map<String,Object> buildDepartmentChange(Approval approval, FoundationMappings.ApprovalCodes codes,
                                                    LocalDate changeDate, String beforeDepartmentCode,
                                                    String afterDepartmentCode) {
        if (approval == null || approval.businessType() != Models.Business.ASSET)
            throw new IllegalArgumentException("Expected an asset approval");
        if (!AssetAction.CHANGE.equals(AssetAction.parse(string(approval.fields().get("actionType")))))
            throw new IllegalArgumentException("Only asset transfer can create an asset change order");
        if (codes == null || codes.organizationCode().isBlank() || codes.applicantCode().isBlank())
            throw new IllegalArgumentException("Missing verified Kingdee organization or applicant mapping");
        if (changeDate == null) throw new IllegalArgumentException("Missing asset change date");
        beforeDepartmentCode = requiredCode(beforeDepartmentCode, "before using-department code");
        afterDepartmentCode = requiredCode(afterDepartmentCode, "after using-department code");
        if (beforeDepartmentCode.equals(afterDepartmentCode))
            throw new IllegalArgumentException("Before and after using-department codes must differ");

        List<Map<String,Object>> entries = new ArrayList<>();
        Object assets = approval.fields().get("assets");
        if (!(assets instanceof List<?> rawLines) || rawLines.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        for (Object rawLine : rawLines) {
            if (!(rawLine instanceof Map<?,?> line))
                throw new IllegalArgumentException("Invalid asset detail row");
            String assetCode = requiredCode(string(line.get("assetCode")), "资产编码");
            Map<String,Object> entry = new LinkedHashMap<>();
            // Both asset-code views are needed by the Kingdee save contract.
            entry.put("m_assetnumber", assetCode);
            entry.put("m_realcardview_number", assetCode);
            entry.put("m_bef_headusedept_number", beforeDepartmentCode);
            entry.put("m_aft_headusedept_number", afterDepartmentCode);
            entry.put("m_isadjustdepre", "1");
            entries.add(entry);
        }

        String reason = string(approval.fields().get("changeReason")).strip();
        if (reason.isBlank()) reason = string(approval.fields().get("necessity")).strip();
        if (reason.isBlank()) reason = "飞书固定资产转移审批";

        Map<String,Object> request = new LinkedHashMap<>();
        request.put("billno", billNumberForSource(approval.instanceId()));
        request.put("billstatus", "A");
        request.put("changedate", changeDate.toString());
        request.put("remark", reason);
        request.put("changeitem", List.of(Map.of("number", CHANGE_ITEM_USED_DEPARTMENT)));
        request.put("org_number", codes.organizationCode());
        request.put("appliantid_number", codes.applicantCode());
        request.put("main_changebillentry", entries);
        return request;
    }

    private static String requiredCode(String value, String field) {
        String text = string(value).strip();
        if (text.isEmpty()) throw new IllegalArgumentException(field + " is required");
        return text;
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    static Map<String,Object> queryRequest(String billNo) {
        if (billNo == null || billNo.isBlank()) throw new IllegalArgumentException("asset change billno is required");
        Map<String,Object> filter = new LinkedHashMap<>();
        filter.put("billno", billNo);
        Map<String,Object> request = new LinkedHashMap<>();
        request.put("pageNo", 1);
        request.put("pageSize", 20);
        request.put("data", filter);
        return request;
    }

    /** The generated parameter example for ap_assetchange_save has data as an array. */
    static Map<String,Object> saveRequest(Map<String,Object> data) {
        Map<String,Object> request = new LinkedHashMap<>();
        request.put("data", List.of(data));
        return request;
    }

    /** Returns the single exact billno match, or null when the asset-change order does not exist. */
    Document find(String billNo) throws Exception {
        JsonNode response = api.queryKingdee(QUERY_PATH, queryRequest(billNo));
        JsonNode data = response.path("data");
        JsonNode rows;
        if (data.isArray()) {
            rows = data;
        } else if (data.isObject() && data.path("rows").isArray()) {
            rows = data.path("rows");
            if (data.has("totalCount") && data.path("totalCount").asLong(-1) != rows.size())
                throw new IllegalStateException("Kingdee asset-change query returned an incomplete result");
        } else if (data.isNull() || data.isMissingNode()) {
            return null;
        } else {
            throw new IllegalStateException("Kingdee asset-change query did not return a row array");
        }
        if (rows.isEmpty()) return null;
        if (rows.size() != 1) throw new IllegalStateException("Multiple asset changes matched billno " + billNo);
        JsonNode row = rows.get(0);
        if (!billNo.equals(row.path("billno").asText()))
            throw new IllegalStateException("Kingdee asset-change query billno does not match");
        String status = row.path("billstatus").asText("").strip();
        if (status.isEmpty()) throw new IllegalStateException("Kingdee asset change has no billstatus");
        return new Document(row.path("id").asText(""), billNo, status);
    }

    /** Query first, write once only if absent, then verify by the same billno. */
    Document saveAndReadback(String source, Map<String,Object> request) throws Exception {
        String billNo = string(request.get("billno")).strip();
        if (billNo.isEmpty()) throw new IllegalArgumentException("asset change billno is required");
        Document existing = find(billNo);
        if (existing != null) return existing;
        Exception writeError = null;
        try {
            api.saveKingdee(SAVE_PATH, saveRequest(request), "ASSET_CHANGE:" + source);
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
                throw new IllegalStateException("金蝶资产变更单保存失败：" + writeError.getMessage(), writeError);
            throw new IllegalStateException("金蝶资产变更单保存后未回查到单据");
        }
        if (!"A".equals(confirmed.status()))
            throw new IllegalStateException("金蝶资产变更单不是暂存状态：" + confirmed.status());
        return confirmed;
    }
}
