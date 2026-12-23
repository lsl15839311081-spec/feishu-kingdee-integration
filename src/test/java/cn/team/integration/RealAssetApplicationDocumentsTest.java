package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RealAssetApplicationDocumentsTest {
    private static final String INSTANCE = "f8c8a4c5-14c5-4da1-aa3a-d006e51b1390";
    private static final String ORG = "ryhk.test";
    private static final String APPLICANT = "ID-000010";
    private static final String DEPARTMENT = "Org-00003";
    private final ObjectMapper json = new ObjectMapper();
    private final EnterpriseApiClient api = mock(EnterpriseApiClient.class);

    private Approval requisition(Object quantity) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("assetCode", "ryhk.tes0DZSB_000001");
        row.put("assetName", "电脑");
        row.put("model", "台式机-RTX pro 2000 16G");
        row.put("quantity", quantity);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actionType", "领用");
        fields.put("necessity", "测试");
        fields.put("assets", List.of(row));
        return new Approval(INSTANCE, Business.ASSET, ApprovalStatus.APPROVED, "open-id", fields);
    }

    private Map<String, Object> build(Object quantity) {
        return RealAssetApplicationDocuments.buildSaveRequest(requisition(quantity),
                new FoundationMappings.ApprovalCodes(ORG, APPLICANT, DEPARTMENT), LocalDate.of(2026, 12, 24));
    }

    @Test
    void buildsDraftAssetApplicationFromRequisitionFields() {
        Map<String, Object> request = build("1");
        assertThat(request)
                .containsEntry("billstatus", "A")
                .containsEntry("apply_date", "2026-12-24")
                .containsEntry("apply_reason", "测试")
                .containsEntry("org_number", ORG)
                .containsEntry("applyuser_number", APPLICANT)
                .containsEntry("assetorg_number", ORG)
                .containsEntry("department_number", DEPARTMENT);
        assertThat((String) request.get("billno")).startsWith("FA").hasSizeLessThanOrEqualTo(30);
        assertThat((List<?>) request.get("entryentity")).singleElement().satisfies(raw -> {
            assertThat(raw).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            var entry = (Map<String, Object>) raw;
            assertThat(entry).containsEntry("asset_name", "电脑");
            assertThat(new BigDecimal(entry.get("number").toString())).isEqualByComparingTo("1");
            assertThat(entry).doesNotContainKeys("billstatus", "forcedSubmit", "multiOps");
        });
    }

    @Test
    void billNumberIsStableAndDistinctPerApproval() {
        String first = RealAssetApplicationDocuments.billNumberForSource(INSTANCE);
        assertThat(first).isEqualTo(RealAssetApplicationDocuments.billNumberForSource(INSTANCE));
        assertThat(first).isNotEqualTo(RealAssetApplicationDocuments.billNumberForSource(
                "b76bfca0-8868-40ab-9e76-ed663fe2a677"));
        assertThatThrownBy(() -> RealAssetApplicationDocuments.billNumberForSource("not-a-uuid"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesMissingRequiredFields() {
        assertThatThrownBy(() -> build("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> build("0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealAssetApplicationDocuments.buildSaveRequest(requisition("1"),
                new FoundationMappings.ApprovalCodes(ORG, APPLICANT, ""), LocalDate.of(2026, 12, 24)))
                .isInstanceOf(IllegalArgumentException.class);
        var approval = requisition("1");
        var fields = new LinkedHashMap<>(approval.fields());
        fields.put("assets", List.of(Map.of("assetName", " ", "quantity", "1")));
        var missing = new Approval(approval.instanceId(), Business.ASSET, approval.status(),
                approval.applicantId(), fields);
        assertThatThrownBy(() -> RealAssetApplicationDocuments.buildSaveRequest(missing,
                new FoundationMappings.ApprovalCodes(ORG, APPLICANT, DEPARTMENT), LocalDate.of(2026, 12, 24)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsBackTheSingleExactBillNumberMatch() throws Exception {
        when(api.queryKingdee(RealAssetApplicationDocuments.QUERY_PATH,
                RealAssetApplicationDocuments.queryRequest("FABILL")))
                .thenReturn(json.readTree("""
                        {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                          {"id":"2641114208460091392","billno":"FABILL","billstatus":"A"}]}}
                        """));
        var found = new RealAssetApplicationDocuments(api, json).find("FABILL");
        assertThat(found.billNo()).isEqualTo("FABILL");
        assertThat(found.status()).isEqualTo("A");
        assertThat(found.id()).isEqualTo("2641114208460091392");
    }

    @Test
    void savesOnceThenConfirmsByReadback() throws Exception {
        var empty = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":0,"rows":[]}}
                """);
        var found = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"2641114208460091392","billno":"FABILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetApplicationDocuments.QUERY_PATH,
                RealAssetApplicationDocuments.queryRequest("FABILL"))).thenReturn(empty, found);
        when(api.saveKingdee(eq(RealAssetApplicationDocuments.SAVE_PATH), any(),
                eq("ASSET_APPLICATION:" + INSTANCE)))
                .thenReturn(json.readTree("{\"status\":true,\"errorCode\":\"0\"}"));
        var confirmed = new RealAssetApplicationDocuments(api, json)
                .saveAndReadback(INSTANCE, Map.of("billno", "FABILL"));
        assertThat(confirmed.status()).isEqualTo("A");
        verify(api).saveKingdee(eq(RealAssetApplicationDocuments.SAVE_PATH),
                eq(Map.of("data", Map.of("billno", "FABILL"))), eq("ASSET_APPLICATION:" + INSTANCE));
    }

    @Test
    void existingDocumentIsReturnedWithoutWritingAgain() throws Exception {
        when(api.queryKingdee(RealAssetApplicationDocuments.QUERY_PATH,
                RealAssetApplicationDocuments.queryRequest("FABILL")))
                .thenReturn(json.readTree("""
                        {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                          {"id":"2641114208460091392","billno":"FABILL","billstatus":"A"}]}}
                        """));
        var existing = new RealAssetApplicationDocuments(api, json)
                .saveAndReadback(INSTANCE, Map.of("billno", "FABILL"));
        assertThat(existing.status()).isEqualTo("A");
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void usesTheVerifiedZeroCodeApiEnvelopes() {
        assertThat(RealAssetApplicationDocuments.queryRequest("FABILL"))
                .containsEntry("pageNo", 1)
                .containsEntry("pageSize", 20)
                .containsEntry("data", Map.of("billno", "FABILL"));
        assertThat(RealAssetApplicationDocuments.saveRequest(Map.of("billno", "FABILL")))
                .containsEntry("data", Map.of("billno", "FABILL"));
    }

    @Test
    void rejectsNonDraftStatusAfterWrite() throws Exception {
        var empty = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":0,"rows":[]}}
                """);
        var approved = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"2641114208460091392","billno":"FABILL","billstatus":"C"}]}}
                """);
        when(api.queryKingdee(RealAssetApplicationDocuments.QUERY_PATH,
                RealAssetApplicationDocuments.queryRequest("FABILL"))).thenReturn(empty, approved);
        when(api.saveKingdee(eq(RealAssetApplicationDocuments.SAVE_PATH), any(),
                eq("ASSET_APPLICATION:" + INSTANCE)))
                .thenReturn(json.readTree("{\"status\":true,\"errorCode\":\"0\"}"));
        assertThatThrownBy(() -> new RealAssetApplicationDocuments(api, json)
                .saveAndReadback(INSTANCE, Map.of("billno", "FABILL")))
                .isInstanceOf(IllegalStateException.class);
    }
}
