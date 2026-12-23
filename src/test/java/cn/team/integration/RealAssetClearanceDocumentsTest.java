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

class RealAssetClearanceDocumentsTest {
    private static final String INSTANCE = "b76bfca0-8868-40ab-9e76-ed663fe2a677";
    private static final String ORG = "ryhk.test";
    private static final String APPLICANT = "ID-000010";
    private final ObjectMapper json = new ObjectMapper();
    private final EnterpriseApiClient api = mock(EnterpriseApiClient.class);

    private Approval disposal(Object quantity) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("assetCode", "ryhk.tes0DZSB_000003");
        row.put("assetName", "电脑");
        row.put("quantity", quantity);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("actionType", "处置");
        fields.put("necessity", "联调测试-处置申请：验证固定资产处置审批");
        fields.put("assets", List.of(row));
        return new Approval(INSTANCE, Business.ASSET, ApprovalStatus.APPROVED, "open-id", fields);
    }

    private Map<String, Object> build(Object quantity) {
        return RealAssetClearanceDocuments.buildSaveRequest(disposal(quantity),
                new FoundationMappings.ApprovalCodes(ORG, APPLICANT, ""), LocalDate.of(2026, 12, 23));
    }

    @Test
    void buildsDraftCleanupApplicationFromRealApprovalFields() {
        Map<String, Object> request = build("1");
        assertThat(request)
                .containsEntry("billstatus", "A")
                .containsEntry("cleardate", "2026-12-23")
                .containsEntry("reaseon", "联调测试-处置申请：验证固定资产处置审批")
                .containsEntry("org_number", ORG)
                .containsEntry("handler_number", APPLICANT)
                .containsEntry("assetunit_number", ORG);
        assertThat((String) request.get("billno")).startsWith("FS").hasSizeLessThanOrEqualTo(30);
        assertThat((List<?>) request.get("clrapplybill_entry")).singleElement().satisfies(raw -> {
            assertThat(raw).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            var entry = (Map<String, Object>) raw;
            assertThat(entry).containsEntry("realcard_number", "ryhk.tes0DZSB_000003");
            assertThat(new BigDecimal(entry.get("clearqty").toString())).isEqualByComparingTo("1");
            assertThat(entry).doesNotContainKeys("billstatus", "forcedSubmit", "multiOps");
        });
    }

    @Test
    void billNumberIsStableAndDistinctPerApproval() {
        String first = RealAssetClearanceDocuments.billNumberForSource(INSTANCE);
        assertThat(first).isEqualTo(RealAssetClearanceDocuments.billNumberForSource(INSTANCE));
        assertThat(first).isNotEqualTo(RealAssetClearanceDocuments.billNumberForSource(
                "cc11f2d0-9999-4b62-a7eb-a47a1d6bae2b"));
        assertThatThrownBy(() -> RealAssetClearanceDocuments.billNumberForSource("not-a-uuid"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesMissingAssetCodeOrInvalidQuantity() {
        assertThatThrownBy(() -> build("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> build("0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> build("not-a-number")).isInstanceOf(IllegalArgumentException.class);
        var approval = disposal("1");
        var fields = new LinkedHashMap<>(approval.fields());
        fields.put("assets", List.of(Map.of("assetCode", "", "quantity", "1")));
        var missing = new Approval(approval.instanceId(), Business.ASSET, approval.status(), approval.applicantId(), fields);
        assertThatThrownBy(() -> RealAssetClearanceDocuments.buildSaveRequest(missing,
                new FoundationMappings.ApprovalCodes(ORG, APPLICANT, ""), LocalDate.of(2026, 12, 23)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealAssetClearanceDocuments.buildSaveRequest(disposal("1"),
                new FoundationMappings.ApprovalCodes("", APPLICANT, ""), LocalDate.of(2026, 12, 23)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsBackTheSingleExactBillNumberMatch() throws Exception {
        var response = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"7614287701202630981","billno":"FSBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetClearanceDocuments.QUERY_PATH, RealAssetClearanceDocuments.queryRequest("FSBILL")))
                .thenReturn(response);
        var found = new RealAssetClearanceDocuments(api, json).find("FSBILL");
        assertThat(found.billNo()).isEqualTo("FSBILL");
        assertThat(found.status()).isEqualTo("A");
        assertThat(found.id()).isEqualTo("7614287701202630981");
    }

    @Test
    void savesOnceThenConfirmsByReadback() throws Exception {
        var empty = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":0,"rows":[]}}
                """);
        var found = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"7614287701202630981","billno":"FSBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetClearanceDocuments.QUERY_PATH, RealAssetClearanceDocuments.queryRequest("FSBILL")))
                .thenReturn(empty, found);
        when(api.saveKingdee(eq(RealAssetClearanceDocuments.SAVE_PATH), any(), eq("ASSET_CLEARANCE:" + INSTANCE)))
                .thenReturn(json.readTree("{\"status\":true,\"errorCode\":\"0\"}"));
        var confirmed = new RealAssetClearanceDocuments(api, json).saveAndReadback(INSTANCE,
                Map.of("billno", "FSBILL"));
        assertThat(confirmed.status()).isEqualTo("A");
        verify(api).saveKingdee(eq(RealAssetClearanceDocuments.SAVE_PATH),
                eq(Map.of("data", Map.of("billno", "FSBILL"))), eq("ASSET_CLEARANCE:" + INSTANCE));
    }

    @Test
    void existingDocumentIsReturnedWithoutWritingAgain() throws Exception {
        var found = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"7614287701202630981","billno":"FSBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetClearanceDocuments.QUERY_PATH, RealAssetClearanceDocuments.queryRequest("FSBILL")))
                .thenReturn(found);
        var existing = new RealAssetClearanceDocuments(api, json).saveAndReadback(INSTANCE,
                Map.of("billno", "FSBILL"));
        assertThat(existing.status()).isEqualTo("A");
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void rejectsNonDraftStatusAfterWrite() throws Exception {
        var empty = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":0,"rows":[]}}
                """);
        var approved = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"7614287701202630981","billno":"FSBILL","billstatus":"C"}]}}
                """);
        when(api.queryKingdee(RealAssetClearanceDocuments.QUERY_PATH, RealAssetClearanceDocuments.queryRequest("FSBILL")))
                .thenReturn(empty, approved);
        when(api.saveKingdee(eq(RealAssetClearanceDocuments.SAVE_PATH), any(), eq("ASSET_CLEARANCE:" + INSTANCE)))
                .thenReturn(json.readTree("{\"status\":true,\"errorCode\":\"0\"}"));
        assertThatThrownBy(() -> new RealAssetClearanceDocuments(api, json).saveAndReadback(INSTANCE,
                Map.of("billno", "FSBILL"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsIncompleteQueryResultBeforeWriting() throws Exception {
        when(api.queryKingdee(RealAssetClearanceDocuments.QUERY_PATH, RealAssetClearanceDocuments.queryRequest("FSBILL")))
                .thenReturn(json.readTree("""
                        {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[]}}
                        """));
        assertThatThrownBy(() -> new RealAssetClearanceDocuments(api, json).find("FSBILL"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void usesTheVerifiedZeroCodeApiEnvelopes() {
        assertThat(RealAssetClearanceDocuments.queryRequest("FSBILL"))
                .containsEntry("pageNo", 1)
                .containsEntry("pageSize", 20)
                .containsEntry("data", Map.of("billno", "FSBILL"));
        assertThat(RealAssetClearanceDocuments.saveRequest(Map.of("billno", "FSBILL")))
                .containsEntry("data", Map.of("billno", "FSBILL"));
    }
}
