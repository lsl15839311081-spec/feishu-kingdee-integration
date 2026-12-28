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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RealAssetChangeDocumentsTest {
    private static final String INSTANCE = "b76bfca0-8868-40ab-9e76-ed663fe2a677";
    private static final String ORG = "ryhk.test";
    private static final String APPLICANT = "ID-000010";
    private static final String ASSET = "ryhk.tes0DZSB_000004";
    private static final String GENERATED = "ryhk.tes0BG026120000002";
    private static final String ID = "2644569264752743424";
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
        return RealAssetChangeDocuments.buildUsePersonChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), "0", APPLICANT);
    }

    @Test
    void buildsVerifiedStandardAddUsingPersonRequest() {
        Map<String,Object> request = build();
        assertThat(request)
                .containsEntry("billstatus", "A")
                .containsEntry("changedate", "2026-09-30")
                .containsEntry("remark", "部门调整")
                .containsEntry("org_number", ORG)
                .containsEntry("appliantid_number", APPLICANT)
                .doesNotContainKey("main_changebillentry");
        assertThat((String) request.get("billno")).startsWith("FC").hasSizeLessThanOrEqualTo(30);
        assertThat(request.get("changeitem")).isEqualTo(List.of(Map.of("number", "headuseperson", "name", "使用人")));
        assertThat((List<?>) request.get("fieldentry")).singleElement().satisfies(raw -> {
            assertThat(raw).isInstanceOf(Map.class);
            @SuppressWarnings("unchecked")
            var entry = (Map<String,Object>) raw;
            assertThat(entry)
                    .containsEntry("assetnumber", ASSET)
                    .containsEntry("field", "fa_card_real.headuseperson")
                    .containsEntry("beforevalue", "0")
                    .containsEntry("aftervalue", APPLICANT)
                    .containsEntry("reason", "部门调整")
                    .containsEntry("isadjustdepre1", true)
                    .containsEntry("bizdate1", "2026-09-01 00:00:00")
                    .containsEntry("policyfield_number", "001")
                    .doesNotContainKeys("fieldentry", "assetname");
        });
        assertThat(request).doesNotContainValue(null);
    }

    @Test
    void buildsCombinedTransferWithDepartmentAndPersonFieldEntries() {
        var request = RealAssetChangeDocuments.buildTransferChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1),
                "Org-00002", "Org-00004", "0", APPLICANT);
        assertThat(request)
                .containsEntry("billstatus", "A")
                .containsEntry("changedate", "2026-09-30")
                .containsEntry("org_number", ORG)
                .containsEntry("appliantid_number", APPLICANT);
        List<?> changeItems = (List<?>) request.get("changeitem");
        assertThat(changeItems).hasSize(2);
        assertThat(changeItems.get(0)).isEqualTo(Map.of("number", "headusedept", "name", "使用部门"));
        assertThat(changeItems.get(1)).isEqualTo(Map.of("number", "headuseperson", "name", "使用人"));
        @SuppressWarnings("unchecked")
        var entries = (List<Map<String,Object>>) request.get("fieldentry");
        assertThat(entries).hasSize(2);
        assertThat(entries.get(0))
                .containsEntry("assetnumber", ASSET)
                .containsEntry("field", "fa_card_real.headusedept")
                .containsEntry("beforevalue", "Org-00002")
                .containsEntry("aftervalue", "Org-00004")
                .containsEntry("isadjustdepre1", true)
                .containsEntry("bizdate1", "2026-09-01 00:00:00")
                .containsEntry("policyfield_number", "001");
        assertThat(entries.get(1))
                .containsEntry("assetnumber", ASSET)
                .containsEntry("field", "fa_card_real.headuseperson")
                .containsEntry("beforevalue", "0")
                .containsEntry("aftervalue", APPLICANT)
                .containsEntry("isadjustdepre1", true)
                .containsEntry("bizdate1", "2026-09-01 00:00:00")
                .containsEntry("policyfield_number", "001");
    }

    @Test
    void refusesCombinedTransferWithUnchangedDepartmentOrMissingPerson() {
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildTransferChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1),
                "Org-00002", "Org-00002", "0", APPLICANT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildTransferChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1),
                "Org-00002", "Org-00004", "0", ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oneFieldEntryPerAssetAndBlankBeforeBecomesZero() {
        var approval = transfer();
        var fields = new LinkedHashMap<>(approval.fields());
        fields.put("assets", List.of(
                Map.of("assetCode", ASSET, "assetName", "电脑"),
                Map.of("assetCode", "ryhk.tes0DZSB_000005", "assetName", "电脑")));
        var multiple = new Approval(approval.instanceId(), Business.ASSET, approval.status(),
                approval.applicantId(), fields);
        var request = RealAssetChangeDocuments.buildUsePersonChange(
                multiple, new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), "", APPLICANT);
        assertThat((List<?>) request.get("fieldentry")).hasSize(2);
        @SuppressWarnings("unchecked")
        var first = (Map<String,Object>) ((List<?>) request.get("fieldentry")).get(0);
        assertThat(first).containsEntry("beforevalue", "0");
    }

    @Test
    void refusesBadTransferInputAndMissingMappings() {
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildUsePersonChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), "0", ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildUsePersonChange(
                transfer(), new FoundationMappings.ApprovalCodes("", APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), "0", APPLICANT))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildUsePersonChange(
                transfer(), new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), APPLICANT, APPLICANT))
                .isInstanceOf(IllegalArgumentException.class);

        var approval = transfer();
        var fields = new LinkedHashMap<>(approval.fields());
        fields.put("assets", List.of(Map.of("assetCode", "", "quantity", "1")));
        var missing = new Approval(approval.instanceId(), Business.ASSET, approval.status(),
                approval.applicantId(), fields);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildUsePersonChange(
                missing, new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), "0", APPLICANT))
                .isInstanceOf(IllegalArgumentException.class);

        fields = new LinkedHashMap<>(approval.fields());
        fields.put("actionType", "领用");
        var wrongAction = new Approval(approval.instanceId(), Business.ASSET, approval.status(),
                approval.applicantId(), fields);
        assertThatThrownBy(() -> RealAssetChangeDocuments.buildUsePersonChange(
                wrongAction, new FoundationMappings.ApprovalCodes(ORG, APPLICANT, "Org-00003"),
                LocalDate.of(2026, 9, 30), LocalDate.of(2026, 9, 1), "0", APPLICANT))
                .isInstanceOf(IllegalArgumentException.class);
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
    void usesStandardAddArrayEnvelopeAndExactBillnoQuery() {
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
                  {"id":"2640102772174752768","billno":"FCBILL","billstatus":"A"}]}}
                """);
        when(api.queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest("FCBILL"))).thenReturn(response);
        var found = new RealAssetChangeDocuments(api, json).find("FCBILL");
        assertThat(found.billNo()).isEqualTo("FCBILL");
        assertThat(found.status()).isEqualTo("A");
        assertThat(found.id()).isEqualTo("2640102772174752768");
    }

    @Test
    void addsViaStandardApiThenConfirmsGeneratedNumberByReadback() throws Exception {
        var added = json.readTree("""
                {"status":true,"errorCode":"0","data":{"failCount":"0","result":[{
                  "billIndex":0,"billStatus":true,"entryIds":{},"errors":[],"id":"2644569264752743424",
                  "keys":{"billno":"FCBILL"},"number":"ryhk.tes0BG026120000002","type":"Add"}],
                  "successCount":"1"}}
                """);
        var found = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"2644569264752743424","billno":"ryhk.tes0BG026120000002","billstatus":"A"}]}}
                """);
        var request = build();
        when(api.saveKingdee(eq(RealAssetChangeDocuments.ADD_PATH), any(),
                eq("ASSET_CHANGE:" + INSTANCE))).thenReturn(added);
        when(api.queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest(GENERATED))).thenReturn(found);

        var doc = new RealAssetChangeDocuments(api, json).addAndReadback(INSTANCE, request);
        assertThat(doc.id()).isEqualTo(ID);
        assertThat(doc.billNo()).isEqualTo(GENERATED);
        assertThat(doc.status()).isEqualTo("A");
        verify(api).saveKingdee(RealAssetChangeDocuments.ADD_PATH,
                RealAssetChangeDocuments.saveRequest(request), "ASSET_CHANGE:" + INSTANCE);
        verify(api).queryKingdee(RealAssetChangeDocuments.QUERY_PATH,
                RealAssetChangeDocuments.queryRequest(GENERATED));
    }

    @Test
    void rejectsFailedAddResultBeforeReadback() throws Exception {
        var added = json.readTree("""
                {"status":true,"errorCode":"0","data":{"failCount":"1","result":[{
                  "billIndex":0,"billStatus":false,"errors":[{"rowMsg":["no"]}],"id":"","number":null}],
                  "successCount":"0"}}
                """);
        when(api.saveKingdee(eq(RealAssetChangeDocuments.ADD_PATH), any(), any())).thenReturn(added);
        assertThatThrownBy(() -> new RealAssetChangeDocuments(api, json).addAndReadback(INSTANCE, build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("新增未成功");
    }

    @Test
    void rejectsNonDraftStatusAfterAdd() throws Exception {
        var added = json.readTree("""
                {"status":true,"errorCode":"0","data":{"failCount":"0","result":[{
                  "billIndex":0,"billStatus":true,"id":"2644569264752743424",
                  "keys":{"billno":"FCBILL"},"number":"ryhk.tes0BG026120000002","type":"Add"}],
                  "successCount":"1"}}
                """);
        var approved = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":1,"rows":[
                  {"id":"2644569264752743424","billno":"ryhk.tes0BG026120000002","billstatus":"C"}]}}
                """);
        when(api.saveKingdee(eq(RealAssetChangeDocuments.ADD_PATH), any(), any())).thenReturn(added);
        when(api.queryKingdee(eq(RealAssetChangeDocuments.QUERY_PATH), any())).thenReturn(approved);
        assertThatThrownBy(() -> new RealAssetChangeDocuments(api, json).addAndReadback(INSTANCE, build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不是暂存状态");
    }

    @Test
    void failsWhenGeneratedBillCannotBeReadBack() throws Exception {
        var added = json.readTree("""
                {"status":true,"errorCode":"0","data":{"failCount":"0","result":[{
                  "billIndex":0,"billStatus":true,"id":"2644569264752743424",
                  "keys":{"billno":"FCBILL"},"number":"ryhk.tes0BG026120000002","type":"Add"}],
                  "successCount":"1"}}
                """);
        var empty = json.readTree("""
                {"status":true,"errorCode":"0","data":{"totalCount":0,"rows":[]}}
                """);
        when(api.saveKingdee(eq(RealAssetChangeDocuments.ADD_PATH), any(), any())).thenReturn(added);
        when(api.queryKingdee(eq(RealAssetChangeDocuments.QUERY_PATH), any())).thenReturn(empty);
        assertThatThrownBy(() -> new RealAssetChangeDocuments(api, json).addAndReadback(INSTANCE, build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未回查到单据");
        verify(api, times(3)).queryKingdee(eq(RealAssetChangeDocuments.QUERY_PATH), any());
    }
}
