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
 * Verified Kingdee asset-change (fa_change_dept) contract.
 *
 * <p>The zero-code save API could not expose the hidden required m_realcard
 * field. The tested path is instead the standard add operation with a real
 * fieldentry. A successful ZERO-code query (ap_assetchange_query, exact billno)
 * then confirms that the newly-created document is still in draft status A.</p>
 */
final class RealAssetChangeDocuments {
    static final String FORM_ID = "fa_change_dept";
    static final String ADD_PATH = "/v2/fa/fa_change_dept/add";
    static final String QUERY_PATH = "/v2/bo13/fa/fa_change_dept/ap_assetchange_query";

    static final String CHANGE_ITEM_USE_PERSON = "headuseperson";
    static final String FIELD_USE_PERSON = "fa_card_real.headuseperson";
    /** Value observed on the successful manual bill for the default test-account policy. */
    static final String DEFAULT_POLICYFIELD_NUMBER = "001";

    private final EnterpriseApiClient api;
    private final ObjectMapper json;

    RealAssetChangeDocuments(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
    }

    record Document(String id, String billNo, String status) {}
    record Created(String id, String billNo) {}

    /** Stable request key for a Feishu approval UUID; Kingdee still generates the printed bill number. */
    static String billNumberForSource(String source) {
        if (source == null || !source.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Expected a Feishu approval UUID for asset change request number");
        String digits = new BigInteger(source.replace("-", ""), 16).toString(32).toUpperCase(Locale.ROOT);
        return "FC" + "0".repeat(26 - digits.length()) + digits;
    }

    /**
     * Builds the verified standard-add payload for a using-person change on
     * asset transfer. The field path, employee number (NOT internal id),
     * policy number and business date follow the approved manual bill and a
     * successful live add probe made on 2026-12-28.
     *
     * <p>Both people codes and the business date are explicit inputs: they
     * must come from the verified foundation directory / approved form, never
     * from a display name guessed in code.</p>
     */
    static Map<String, Object> buildUsePersonChange(Approval approval, FoundationMappings.ApprovalCodes codes,
                                                    LocalDate changeDate, LocalDate businessDate,
                                                    String beforePersonCode, String afterPersonCode) {
        if (approval == null || approval.businessType() != Models.Business.ASSET)
            throw new IllegalArgumentException("Expected an asset approval");
        if (!AssetAction.CHANGE.equals(AssetAction.parse(string(approval.fields().get("actionType")))))
            throw new IllegalArgumentException("Only asset transfer can create an asset change order");
        if (codes == null || codes.organizationCode().isBlank() || codes.applicantCode().isBlank())
            throw new IllegalArgumentException("Missing verified Kingdee organization or applicant mapping");
        if (changeDate == null) throw new IllegalArgumentException("Missing asset change date");
        if (businessDate == null) throw new IllegalArgumentException("Missing asset change business date");
        afterPersonCode = requiredCode(afterPersonCode, "after using-person code");
        beforePersonCode = string(beforePersonCode).strip();
        if (beforePersonCode.isEmpty()) beforePersonCode = "0";
        if (beforePersonCode.equals(afterPersonCode))
            throw new IllegalArgumentException("Before and after using-person codes must differ");

        String reason = string(approval.fields().get("changeReason")).strip();
        if (reason.isBlank()) reason = string(approval.fields().get("necessity")).strip();
        if (reason.isBlank()) reason = "飞书固定资产转移审批";

        List<Map<String, Object>> fieldEntries = new ArrayList<>();
        Object assets = approval.fields().get("assets");
        if (!(assets instanceof List<?> rawLines) || rawLines.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        for (Object rawLine : rawLines) {
            if (!(rawLine instanceof Map<?, ?> line))
                throw new IllegalArgumentException("Invalid asset detail row");
            String assetCode = requiredCode(string(line.get("assetCode")), "资产编码");
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("assetnumber", assetCode);
            field.put("field", FIELD_USE_PERSON);
            field.put("beforevalue", beforePersonCode);
            field.put("aftervalue", afterPersonCode);
            field.put("reason", reason);
            field.put("isadjustdepre1", true);
            field.put("bizdate1", businessDate + " 00:00:00");
            field.put("policyfield_number", DEFAULT_POLICYFIELD_NUMBER);
            fieldEntries.add(field);
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("billno", billNumberForSource(approval.instanceId()));
        request.put("billstatus", "A");
        request.put("changedate", changeDate.toString());
        request.put("remark", reason);
        request.put("org_number", codes.organizationCode());
        request.put("appliantid_number", codes.applicantCode());
        request.put("changeitem", List.of(Map.of("number", CHANGE_ITEM_USE_PERSON, "name", "使用人")));
        request.put("fieldentry", fieldEntries);
        return request;
    }

    /**
     * Builds the combined transfer actually produced by an approved 飞书“转移”
     * form: both 使用部门 and 使用人 are written in the same standard-add call
     * as two fieldentry rows. Live verification on 2026-12-28 produced
     * ryhk.tes0BG026120000004, status A, with both rows read back.
     */
    static Map<String, Object> buildTransferChange(Approval approval, FoundationMappings.ApprovalCodes codes,
                                                    LocalDate changeDate, LocalDate businessDate,
                                                    String beforeDepartmentCode, String afterDepartmentCode,
                                                    String beforePersonCode, String afterPersonCode) {
        if (approval == null || approval.businessType() != Models.Business.ASSET)
            throw new IllegalArgumentException("Expected an asset approval");
        if (!AssetAction.CHANGE.equals(AssetAction.parse(string(approval.fields().get("actionType")))))
            throw new IllegalArgumentException("Only asset transfer can create an asset change order");
        if (codes == null || codes.organizationCode().isBlank() || codes.applicantCode().isBlank())
            throw new IllegalArgumentException("Missing verified Kingdee organization or applicant mapping");
        if (changeDate == null) throw new IllegalArgumentException("Missing asset change date");
        if (businessDate == null) throw new IllegalArgumentException("Missing asset change business date");
        beforeDepartmentCode = requiredCode(beforeDepartmentCode, "before using-department code");
        afterDepartmentCode = requiredCode(afterDepartmentCode, "after using-department code");
        if (beforeDepartmentCode.equals(afterDepartmentCode))
            throw new IllegalArgumentException("Before and after using-department codes must differ");
        afterPersonCode = requiredCode(afterPersonCode, "after using-person code");
        beforePersonCode = string(beforePersonCode).strip();
        if (beforePersonCode.isEmpty()) beforePersonCode = "0";
        if (beforePersonCode.equals(afterPersonCode))
            throw new IllegalArgumentException("Before and after using-person codes must differ");

        String reason = string(approval.fields().get("changeReason")).strip();
        if (reason.isBlank()) reason = string(approval.fields().get("necessity")).strip();
        if (reason.isBlank()) reason = "飞书固定资产转移审批";

        List<Map<String, Object>> fieldEntries = new ArrayList<>();
        Object assets = approval.fields().get("assets");
        if (!(assets instanceof List<?> rawLines) || rawLines.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        for (Object rawLine : rawLines) {
            if (!(rawLine instanceof Map<?, ?> line))
                throw new IllegalArgumentException("Invalid asset detail row");
            String assetCode = requiredCode(string(line.get("assetCode")), "资产编码");
            Map<String, Object> department = new LinkedHashMap<>();
            department.put("assetnumber", assetCode);
            department.put("field", "fa_card_real.headusedept");
            department.put("beforevalue", beforeDepartmentCode);
            department.put("aftervalue", afterDepartmentCode);
            department.put("reason", reason);
            department.put("isadjustdepre1", true);
            department.put("bizdate1", businessDate + " 00:00:00");
            department.put("policyfield_number", DEFAULT_POLICYFIELD_NUMBER);
            fieldEntries.add(department);

            Map<String, Object> person = new LinkedHashMap<>();
            person.put("assetnumber", assetCode);
            person.put("field", FIELD_USE_PERSON);
            person.put("beforevalue", beforePersonCode);
            person.put("aftervalue", afterPersonCode);
            person.put("reason", reason);
            person.put("isadjustdepre1", true);
            person.put("bizdate1", businessDate + " 00:00:00");
            person.put("policyfield_number", DEFAULT_POLICYFIELD_NUMBER);
            fieldEntries.add(person);
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("billno", billNumberForSource(approval.instanceId()));
        request.put("billstatus", "A");
        request.put("changedate", changeDate.toString());
        request.put("remark", reason);
        request.put("org_number", codes.organizationCode());
        request.put("appliantid_number", codes.applicantCode());
        request.put("changeitem", List.of(
                Map.of("number", "headusedept", "name", "使用部门"),
                Map.of("number", CHANGE_ITEM_USE_PERSON, "name", "使用人")));
        request.put("fieldentry", fieldEntries);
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

    static Map<String, Object> queryRequest(String billNo) {
        if (billNo == null || billNo.isBlank()) throw new IllegalArgumentException("asset change billno is required");
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("billno", billNo);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("pageNo", 1);
        request.put("pageSize", 20);
        request.put("data", filter);
        return request;
    }

    /** Standard fa_change_dept/add accepts the one-element data envelope. */
    static Map<String, Object> saveRequest(Map<String, Object> data) {
        Map<String, Object> request = new LinkedHashMap<>();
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

    /** Reads the generated bill id/number from a standard add response and refuses partial success. */
    static Created parseAdded(JsonNode response) {
        JsonNode data = response.path("data");
        if (!"1".equals(data.path("successCount").asText()) || !"0".equals(data.path("failCount").asText()))
            throw new IllegalStateException("金蝶资产变更单新增未成功");
        JsonNode results = data.path("result");
        if (!results.isArray() || results.size() != 1)
            throw new IllegalStateException("金蝶资产变更单新增结果数量异常");
        JsonNode result = results.get(0);
        if (!result.path("billStatus").asBoolean(false))
            throw new IllegalStateException("金蝶资产变更单新增返回未成功");
        String id = result.path("id").asText("").strip();
        String number = result.path("number").asText("").strip();
        if (id.isEmpty() || number.isEmpty())
            throw new IllegalStateException("金蝶资产变更单新增结果缺少id或单号");
        return new Created(id, number);
    }

    /**
     * Adds once via the standard API, then verifies the generated bill number
     * through ap_assetchange_query. Only status A is accepted.
     *
     * <p>The standard add API ignores the supplied request-level billno for
     * query purposes; readback must use the generated {@code number} returned
     * by add. This method is only called from the existing sync-task journal,
     * which prevents a second dispatch after a verified result.</p>
     */
    Document addAndReadback(String source, Map<String, Object> request) throws Exception {
        Created created;
        try {
            JsonNode response = api.saveKingdee(ADD_PATH, saveRequest(request), "ASSET_CHANGE:" + source);
            created = parseAdded(response);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception error) {
            throw new IllegalStateException("金蝶资产变更单保存失败：" + error.getMessage(), error);
        }

        Document confirmed = null;
        for (int attempt = 0; attempt < 3 && confirmed == null; attempt++) {
            if (attempt > 0) Thread.sleep(400);
            confirmed = find(created.billNo());
        }
        if (confirmed == null)
            throw new IllegalStateException("金蝶资产变更单保存后未回查到单据");
        if (!created.id().equals(confirmed.id()))
            throw new IllegalStateException("金蝶资产变更单回查id不一致");
        if (!"A".equals(confirmed.status()))
            throw new IllegalStateException("金蝶资产变更单不是暂存状态：" + confirmed.status());
        return confirmed;
    }
}
