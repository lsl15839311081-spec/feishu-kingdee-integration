package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import com.fasterxml.jackson.databind.ObjectMapper;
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

class RealAssetChangeDocumentsTest {
    private static final String INSTANCE = "b76bfca0-8868-40ab-9e76-ed663fe2a677";
    private static final String ORG = "ryhk.test";
    private static final String APPLICANT = "ID-000010";
    private static final String BEFORE_DEPT = "Org-00002";
    private static final String AFTER_DEPT = "Org-00004";
    private static final String ASSET = "ryhk.tes0DZSB_000004";
    private final ObjectMapper json = new ObjectMapper();
    private final EnterpriseApiClient api = mock(EnterpriseApiClient.class);

    private Approval transfer() {
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("assetCode", ASSET);
        row.put("assetName", "电脑");
        row.put("quantity", "1");
        Map<String,Object> fields = new LinkedHashMap<>();
        fields.put("actionType", "转移");
        fields.put("changeReason", "部门调整");
        fields.put("assets", List.of(row));
        return new Approval(INSTANCE, Business.ASSET, ApprovalStatus.APPROVED, "open-id", fields);
    }

    private Map<String,Object> build() {
        return RealAssetChangeDocuments.buildDepartmentChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), BEFORE_DEPT, AFTER_DEPT);
    }

    @Test
    void buildsMinimalUsingDepartmentChangeDraftFromTransferApproval() {
        Map<String,Object> request = build();
        assertThat(request)
                .containsEntry("billstatus", "A")
                .containsEntry("changedate", "2026-09-30")
                .containsEntry("remark", "部门调整")
                .containsEntry("org_number", ORG)
                .containsEntry("appliantid_number", APPLICANT);
        assertThat((String) request.get("billno")).startsWith("FC").hasSizeLessThanOrEqualTo(30);
        assertThat(request.get("changeitem")).isEqualTo(List.of(Map.of("number", "headusedept")));
        assertThat((List<?>) request.get("main_changebillentry")).singleElement().satisfies(raw -> {
            assertThat(raw).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            var entry = (Map<String,Object>) raw;
            assertThat(entry)
                    .containsEntry("m_assetnumber", ASSET)
                    .containsEntry("m_realcardview_number", ASSET)
                    .containsEntry("m_bef_headusedept_number", BEFORE_DEPT)
                    .containsEntry("m_aft_headusedept_number", AFTER_DEPT)
                    .containsEntry("m_isadjustdepre", "1");
            assertThat(entry).doesNotContainKeys("billstatus", "m_realcard_number", "m_bef_assetname");
        });
    }

    @Test
    void billNumberIsStableAndDistinctPerApproval() {
        String first = RealAssetChangeDocuments.billNumberForSource(INSTANCE);
        assertThat(first).isEqualTo(RealAssetChangeDocuments.billNumberForSource(INSTANCE));
        assertThat(first).isNotEqualTo(RealAssetChangeDocuments.billNumberForSource(
                "cc11f2d0-9999-4b62-a7eb-a47a1d6bae2b"));
        assertThatThrownBy(() -> RealAssetChangeDocuments.billNumberForSource("not-a-uuid"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesSameDepartmentMissingAssetCodeAndWrongAction() {
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildDepartmentChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), BEFORE_DEPT, BEFORE_DEPT))
                .isInstanceOf(IllegalArgumentException.class);

        var approval = transfer();
        var fields = new LinkedHashMap<>(approval.fields());
        fields.put("assets", List.of(Map.of("assetCode", "", "quantity", "1")));
        var missing = new Approval(approval.instanceId(), Business.ASSET, approval.status(),
                approval.applicantId(), fields);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildDepartmentChange(
                missing, new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), BEFORE_DEPT, AFTER_DEPT))
                .isInstanceOf(IllegalArgumentException.class);

        fields = new LinkedHashMap<>(approval.fields());
        fields.put("actionType", "领用");
        var wrongAction = new Approval(approval.instanceId(), Business.ASSET, approval.status(),
                approval.applicantId(), fields);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildDepartmentChange(
                wrongAction, new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), BEFORE_DEPT, AFTER_DEPT))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void usesGeneratedArrayDataEnvelopeAndExactBillnoQuery() {
        assertThat(RealAssetChangeDocuments.queryRequest("FCBILL"))
                .containsEntry("pageNo", 1)
                .containsEntry("pageSize", 20)
                .containsEntry("data", Map.of("billno", "FCBILL"));
        assertThat(RealAssetChangeDocuments.saveRequest(Map.of("billno", "FCBILL")))
                .containsEntry("data", List.of(Map.of("billno", "FCBILL")));
    }

    @Test
    void readsBackTheSingleExactBillNumberMatch() throws Exception {
        var response = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"7614287701202630981","billno":"FCBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest("FCBILL"))).thenReturn(response);
        var found = new RealAssetChangeDocuments(api, json).find("FCBILL");
        assertThat(found.billNo()).isEqualTo("FCBILL");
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
                  {"id":"7614287701202630981","billno":"FCBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest("FCBILL"))).thenReturn(empty, found);
        when(api.saveKingdee(eq(RealAssetChangeDocuments.SAVE_PATH), any(),
                eq("ASSET_CHANGE:" + INSTANCE))).thenReturn(json.readTree("{\"status\":true,\"errorCode\":\"0\"}"));
        var confirmed = new RealAssetChangeDocuments(api, json).saveAndReadback(INSTANCE,
                Map.of("billno", "FCBILL"));
        assertThat(confirmed.status()).isEqualTo("A");
        verify(api).saveKingdee(eq(RealAssetChangeDocuments.SAVE_PATH),
                eq(Map.of("data", List.of(Map.of("billno", "FCBILL")))), eq("ASSET_CHANGE:" + INSTANCE));
    }

    @Test
    void existingDocumentIsReturnedWithoutWritingAgain() throws Exception {
        var found = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"7614287701202630981","billno":"FCBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest("FCBILL"))).thenReturn(found);
        var existing = new RealAssetChangeDocuments(api, json).saveAndReadback(INSTANCE,
                Map.of("billno", "FCBILL"));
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
                  {"id":"7614287701202630981","billno":"FCBILL","billstatus":"C"}]}}
                """);
        when(api.queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest("FCBILL"))).thenReturn(empty, approved);
        when(api.saveKingdee(eq(RealAssetChangeDocuments.SAVE_PATH), any(),
                eq("ASSET_CHANGE:" + INSTANCE))).thenReturn(json.readTree("{\"status\":true,\"errorCode\":\"0\"}"));
        assertThatThrownBy(() -> new RealAssetChangeDocuments(api, json).saveAndReadback(INSTANCE,
                Map.of("billno", "FCBILL"))).isInstanceOf(IllegalStateException.class);
    }
}
