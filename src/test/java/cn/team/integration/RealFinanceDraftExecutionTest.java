package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertTrue;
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
