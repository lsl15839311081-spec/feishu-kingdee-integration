package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RealFinanceDraftExecutionTest {
    private static final String INSTANCE = "TEST-INSTANCE";
    private static final String LOOKUP = "/v2/test/expense/query";
    private static final String DOCUMENTS = "/v2/test/draft/query";
    private static final String SAVE = "/v2/test/draft/save";
    private static final String WRITE = "--integration.real-test.finance-save-draft=true";
    private final ObjectMapper json = new ObjectMapper();
    private final EnterpriseApiClient api = mock(EnterpriseApiClient.class);
    private final RealFinancePreview runner = new RealFinancePreview(api, new FinanceService(null), json, INSTANCE);

    @Test
    void savesExpenseUsingVerifiedFieldsAndReconcilesBySourceAndNumber() throws Exception {
        String code = "A03BA632-F22F-4788-A211-C75BCF8133CB";
        String querySource = "/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_query_trd";
        String queryNumber = "/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_query";
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        var approval = (ObjectNode) json.readTree("""
                {"instance_code":"TEST-INSTANCE","status":"APPROVED","serial_number":"202601010001",
                 "open_id":"TEST-APPLICANT","form":[{"id":"total","value":12.50},
                  {"id":"reason","value":"差旅培训"},{"id":"rows","value":[[
                  {"id":"expense","value":"培训费"},{"id":"amount","value":12.50},{"id":"net","value":11.00}]]}]}
                """);
        when(api.readApproval(INSTANCE)).thenReturn(approval.put("approval_code", code));
        var rule = json.readTree("""
                {"type":"MEETING_TRAINING","currency":"CNY","fields":{"amount":"total","expenseReason":"reason"},
                 "detailControlId":"rows","lineFields":{"expenseCategory":"expense","amount":"amount","amountExcludingTax":"net"},
                 "kingdeeReadback":{"expenseItems":{"path":"/v2/test/expense/query","request":{"name":""},
                 "inputFields":{"name":"/name"},"rowsPointer":"/rows","namePointer":"/name","codePointer":"/code",
                 "completeExactQuery":true}},
                 "kingdeeDraft":{"allowedInstance":"TEST-INSTANCE","draftStatus":"A","draftOnlyConfirmed":true,
                 "uniqueSourceConfirmed":true,"bizdate":"2026-01-01","applier_number":"EMP-1","costcompany_number":"CO-1"}}
                """);
        when(api.config("finance-preview.json")).thenReturn(json.createObjectNode().set(code, rule));
        when(api.queryKingdee(eq(LOOKUP), any(ObjectNode.class))).thenReturn(json.readTree("""
                {"rows":[{"name":"培训费","code":"ITEM-1"}]}
                """));
        var sourceRequest = json.readTree("""
                {"data":{"trdbizno":"202601010001"},"pageSize":10,"pageNo":1}
                """);
        var absent = json.readTree("{\"data\":{\"totalCount\":0,\"rows\":[]}}");
        var present = json.readTree("""
                {"data":{"totalCount":1,"rows":[{"billno":"BX-1","trdbizno":"202601010001",
                 "billstatus":"A","reimburseamount":"12.50"}]}}
                """);
        var mismatch = present.deepCopy();
        ((ObjectNode) mismatch.at("/data/rows/0")).put("reimburseamount", "1.00");
        when(api.queryKingdee(querySource, sourceRequest)).thenReturn(absent, mismatch, absent, absent, present);
        when(api.queryKingdee(queryNumber, json.readTree("""
                {"data":{"billno":"BX-1"},"pageSize":10,"pageNo":1}
                """))).thenReturn(present);

        var foundation = org.mockito.Mockito.mock(FoundationMappings.class);
        org.mockito.Mockito.when(foundation.resolveApproval(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("", "", ""));
        var dispatch = new RealBusinessDispatch(api, null, json, new FinanceService(null), null, null, foundation);
        var delivery = new CommonDeliveryApi(null, null, api, dispatch, null, foundation);
        assertEquals(Map.of("state", "NO_DOCUMENT"), delivery.checkFinance(INSTANCE));
        assertEquals(Map.of("state", "AMOUNT_MISMATCH"), delivery.checkFinance(INSTANCE));
        runner.run(new DefaultApplicationArguments(WRITE));

        verify(api).saveKingdee("/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_save", json.readTree("""
                {"pageSize":10,"pageNo":1,"data":{"bizdate":"2026-01-01","description":"差旅培训",
                 "applier_number":"EMP-1","costcompany_number":"CO-1","trdbizno":"202601010001",
                 "expenseentryentity":[{"expenseamount":"12.5","orientryamount":"11.0","expenseitem_number":"ITEM-1"}]}}
                """), "FINANCE:202601010001");
        assertEquals(Map.of("state", "MATCHED", "documentNo", "BX-1"), delivery.checkFinance(INSTANCE));
    }

    private void configure() throws Exception {
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        when(api.readApproval(INSTANCE)).thenReturn(json.readTree("""
                {"instance_code":"TEST-INSTANCE","approval_code":"MEETING","status":"APPROVED",
                 "open_id":"TEST-APPLICANT","form":[{"id":"total","value":1},{"id":"rows","value":[[
                 {"id":"expense","value":"其它"},{"id":"amount","value":1}]]}]}
                """));
        when(api.config("finance-preview.json")).thenReturn(json.readTree("""
                {"MEETING":{
                  "type":"MEETING_TRAINING","currency":"CNY","fields":{"amount":"total"},
                  "detailControlId":"rows","lineFields":{"expenseCategory":"expense","amount":"amount"},
                  "kingdeeReadback":{
                    "expenseItems":{"path":"/v2/test/expense/query","request":{"number":""},
                      "inputFields":{"code":"/number"},"rowsPointer":"/rows","codePointer":"/code",
                      "completeExactQuery":true,"sourceNameToCode":{"其它":"TEST-OTHER"}},
                    "documents":{"path":"/v2/test/draft/query","request":{"source":""},
                      "inputFields":{"source":"/source"},"rowsPointer":"/rows","sourcePointer":"/source",
                      "numberPointer":"/number","statusPointer":"/status","amountPointer":"/amount",
                      "lastPagePointer":"/lastPage","totalCountPointer":"/totalCount",
                      "completeExactQuery":true}},
                  "kingdeeDraft":{"path":"/v2/test/draft/save","allowedInstance":"TEST-INSTANCE",
                    "organizationCode":"TEST-ORG","formId":"TEST-FORM","draftStatus":"DRAFT","sourcePointer":"/source","draftOnlyConfirmed":true,
                    "uniqueSourceConfirmed":true,"request":{"source":"","details":[]},
                    "headerFields":{"source":"/source"},"linesPointer":"/details","lineTemplate":{"item":"","amount":0},
                    "lineFields":{"expenseItemCode":"/item","amount":"/amount"}}
                }}
                """));
        when(api.queryKingdee(eq(LOOKUP), any(ObjectNode.class))).thenReturn(json.readTree("""
                {"rows":[{"code":"TEST-OTHER"}]}
                """));
    }

    @Test
    void savesTheTestApprovalOnceAcrossTwoRuns() throws Exception {
        configure();
        var absent = json.readTree("{\"rows\":[],\"lastPage\":true,\"totalCount\":0}");
        var present = json.readTree("""
                {"lastPage":true,"totalCount":1,"rows":[{"source":"TEST-INSTANCE","number":"TEST-01","status":"DRAFT","amount":1}]}
                """);
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(absent, absent, present);
        runner.run(new DefaultApplicationArguments(WRITE));
        runner.run(new DefaultApplicationArguments(WRITE));
        verify(api).saveKingdee(SAVE, json.readTree("""
                {"source":"TEST-INSTANCE","details":[{"item":"TEST-OTHER","amount":1}]}
                """), "FINANCE:" + INSTANCE);
    }

    @Test
    void staysReadOnlyWithoutTheExplicitWriteOption() throws Exception {
        configure();
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree("{\"rows\":[],\"lastPage\":true,\"totalCount\":0}"));
        runner.run(new DefaultApplicationArguments());
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void refusesToSaveWhenKingdeeReturnsAnIncompleteLookupPage() throws Exception {
        configure();
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class)))
                .thenReturn(json.readTree("{\"rows\":[],\"lastPage\":false,\"totalCount\":1}"));
        assertThrows(IllegalStateException.class, () -> runner.run(new DefaultApplicationArguments(WRITE)));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void capturesAnApprovedExpenseAndSavesItsDraftOnlyOnce() throws Exception {
        configure();
        when(api.config("approval-templates.json")).thenReturn(json.readTree("""
                {"templates":[{"code":"MEETING","business":"EXPENSE"}]}
                """));
        when(api.feishuToken()).thenReturn("TEST-TOKEN");
        when(api.recentApprovalIds(eq("TEST-TOKEN"), eq("MEETING"), anyLong(), anyLong()))
                .thenReturn(List.of(INSTANCE));
        var approval = api.readApproval(INSTANCE);
        when(api.feishuApproval("TEST-TOKEN", INSTANCE)).thenReturn(approval);
        var absent = json.readTree("""
                {"rows":[],"lastPage":true,"totalCount":0}
                """);
        var present = json.readTree("""
                {"lastPage":true,"totalCount":1,"rows":[{"source":"TEST-INSTANCE","number":"TEST-01","status":"DRAFT","amount":1}]}
                """);
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(absent, absent, present);
        var db = mock(JdbcTemplate.class);
        when(db.queryForObject(anyString(), eq(Long.class), anyString())).thenReturn(1L);
        when(db.queryForObject(anyString(), eq(Integer.class), eq(1L))).thenReturn(1);
        var foundation = mock(FoundationMappings.class);
        when(foundation.resolveApproval(anyString(),anyString(),anyString(),anyString())).thenReturn(new FoundationMappings.ApprovalCodes("TEST-ORG","",""));
        var dispatch = new RealBusinessDispatch(api, db, json, new FinanceService(null), null, null, foundation);
        var capture = new RealApprovalCapture(api, db, json, dispatch, mock(PurchaseApprovalPoll.class),
                new cn.team.integration.business.assets.FeishuAssetFormAdapter(json), "PURCHASE");

        assertTrue((boolean) capture.refresh().getFirst().get("success"));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());

        ReflectionTestUtils.setField(dispatch, "autoSaveExpenseDraft", true);
        assertTrue((boolean) capture.refresh().getFirst().get("success"));
        assertTrue((boolean) capture.refresh().getFirst().get("success"));
        verify(api).saveKingdee(SAVE, json.readTree("""
                {"source":"TEST-INSTANCE","details":[{"item":"TEST-OTHER","amount":1}]}
                """), "FINANCE:" + INSTANCE);
    }
}
