package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.junit.jupiter.api.AfterEach;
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
    private static final String ABSENT = "{\"rows\":[],\"lastPage\":true,\"totalCount\":0}";
    private static final String PRESENT = """
            {"lastPage":true,"totalCount":1,"rows":[{"source":"TEST-INSTANCE","number":"TEST-01","status":"DRAFT","amount":1}]}
            """;
    private EmbeddedDatabase database;
    private JdbcTemplate db;
    private RealApprovalCapture capture;

    @BeforeEach
    void setup() {
        database = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                .setName(java.util.UUID.randomUUID() + ";MODE=MySQL")
                .addScripts("schema.sql", "schema-base.sql").build();
        db = new JdbcTemplate(database);
        capture = new RealApprovalCapture(api, db, json, mock(RealBusinessDispatch.class), mock(PurchaseApprovalPoll.class),
                new cn.team.integration.business.assets.FeishuAssetFormAdapter(json), new FinanceService(null), "PURCHASE");
        ReflectionTestUtils.setField(capture, "financeOcrExecutable", "");
        ReflectionTestUtils.setField(runner, "capture", capture);
    }

    @AfterEach
    void closeDatabase() {
        if (database != null) database.shutdown();
    }

    @Test
    void savesExpenseUsingVerifiedFieldsAndReconcilesBySource() throws Exception {
        String code = "TEST-VERIFIED-EXPENSE";
        String querySource = "/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_query_trd";
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        var approval = (ObjectNode) json.readTree("""
                {"instance_code":"TEST-INSTANCE","status":"APPROVED","serial_number":"202601010001",
                 "open_id":"TEST-APPLICANT","form":[{"id":"total","value":12.50},
                  {"id":"reason","value":"差旅培训"},{"id":"serial","value":"202601010001"},
                  {"id":"invoice","value":"12345678"},{"id":"rows","value":[[
                  {"id":"expense","value":"培训费"},{"id":"amount","value":12.50},{"id":"net","value":11.00},
                  {"id":"remark","value":"测试明细"}]]}]}
                """);
        when(api.readApproval(INSTANCE)).thenReturn(approval.put("approval_code", code));
        var rule = json.readTree("""
                {"type":"MEETING_TRAINING","currency":"CNY",
                 "fields":{"amount":"total","expenseReason":"reason","approvalSerialNo":"serial"},
                 "detailControlId":"rows","lineFields":{"expenseCategory":"expense","amount":"amount",
                 "amountExcludingTax":"net","remark":"remark"},
                 "kingdeeReadback":{"expenseItems":{"sourceNameToCode":{"培训费":"ITEM-1"}}},
                 "invoiceNumberControlIds":["invoice"],
                 "kingdeeDraft":{"draftStatus":"A","draftOnlyConfirmed":true,
                 "uniqueSourceConfirmed":true,"bizdate":"2026-01-01","applier_number":"EMP-1","costcompany_number":"CO-1"}}
                """);
        when(api.config("finance-preview.json")).thenReturn(json.createObjectNode().set(code, rule));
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
        when(api.queryKingdee(querySource, sourceRequest)).thenReturn(absent, mismatch, absent, present);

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
        verify(api, never()).queryKingdee(eq(LOOKUP), any());
        assertEquals(Map.of("state", "MATCHED", "documentNo", "BX-1"), delivery.checkFinance(INSTANCE));
    }

    @Test
    void checksTravelDetailAgainstTotalLessAllowancesAndSavesWithoutDetailItemCode() throws Exception {
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        var rule = travelRule();
        var fields = new LinkedHashMap<String, Object>(Map.of("amount", 1500, "currency", "CNY",
                "expenseType", "TRAVEL", "expenseReason", "出差试推", "mealAllowance", 100));
        var document = new Models.DocumentRequest(INSTANCE, Models.Business.EXPENSE, fields, null,
                List.of(Map.of("departureDate", "2026-12-23", "arrivalDate", "2026-12-26",
                        "transportMethod", "飞机", "travelArea", "特殊城市", "seatGrade", "经济舱",
                        "transportAmount", 1000, "lodgingAmount", 500, "amount", 1500)));

        var mismatch = assertThrows(IllegalArgumentException.class, () -> runner.saveTestDraft(document, rule));
        assertEquals("Kingdee draft detail total does not match the approval amount", mismatch.getMessage());
        verify(api, never()).saveKingdee(anyString(), any(), anyString());

        fields.put("mealAllowance", 0);
        var saved = json.readTree(PRESENT);
        ((ObjectNode) saved.at("/rows/0")).put("amount", 1500);
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(ABSENT), saved);
        assertEquals(RealFinancePreview.PushState.PUSHED_CREATED, runner.checkExpense(document, rule, true, () -> null).state());
        var payload = ArgumentCaptor.forClass(ObjectNode.class);
        verify(api).saveKingdee(eq(RealFinancePreview.TRAVEL_SAVE), payload.capture(), eq("FINANCE:" + INSTANCE));
        assertEquals(2, payload.getValue().at("/data/0/tripentry/0/entryentity").size());
    }

    @Test
    void derivesAndPushesATravelTotalWithAnAllowanceWithoutReadingTheFormula() throws Exception {
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        var rules = json.createObjectNode().set("TRAVEL", travelRule());
        when(api.config("finance-preview.json")).thenReturn(rules);
        var approval = json.readTree("""
                {"instance_code":"TEST-INSTANCE","approval_code":"TRAVEL","status":"APPROVED",
                 "open_id":"TEST-APPLICANT","form":[{"id":"total","type":"formula","value":{"result":1}},
                  {"id":"reason","value":"出差试推"},{"id":"meal","value":"100"},{"id":"local","value":""},
                  {"id":"rows","value":[[
                  {"id":"departure","value":"2026-12-23"},{"id":"arrival","value":"2026-12-26"},
                  {"id":"transport","value":"飞机"},{"id":"area","value":"特殊城市"},{"id":"seat","value":"经济舱"},
                  {"id":"fare","value":1000},{"id":"lodging","value":500},{"id":"other","value":null}]]}]}
                """);
        var saved = json.readTree(PRESENT);
        ((ObjectNode) saved.at("/rows/0")).put("amount", 1600);
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(ABSENT), saved);

        assertEquals(new BigDecimal("1600"), runner.preview(approval, rules).fields().get("amount"));
        assertEquals(RealFinancePreview.PushState.PUSHED_CREATED, capture.pushExpense(approval, true).state());
        verify(api).saveKingdee(eq(RealFinancePreview.TRAVEL_SAVE), org.mockito.ArgumentMatchers.argThat(body ->
                body instanceof ObjectNode payload
                        && "004".equals(payload.at("/data/0/tripentry/0/entryentity/2/expenseitem_number").asText())),
                eq("FINANCE:" + INSTANCE));
    }

    private ObjectNode travelRule() throws Exception {
        var rule = (ObjectNode) json.readTree("""
                {"type":"TRAVEL","currency":"CNY","deriveAmountFromLines":true,
                 "fields":{"expenseReason":"reason","mealAllowance":"meal","localTransportAllowance":"local"},
                 "detailControlId":"rows","lineFields":{"departureDate":"departure","arrivalDate":"arrival",
                   "transportMethod":"transport","travelArea":"area","seatGrade":"seat",
                   "transportAmount":"fare","lodgingAmount":"lodging","otherAmount":"other"},
                 "kingdeeDraft":{"draftStatus":"DRAFT","sourcePointer":"/data/0/trdbizno","draftOnlyConfirmed":true,
                   "uniqueSourceConfirmed":true,"applier_number":"EMP-1","costcompany_number":"CO-1",
                   "triptype_number":"001","tripexpenseitem_number":"FYXM0015"},
                 "kingdeeReadback":{"expenseItems":{"sourceNameToCode":{"差旅费":"FYXM0015"}},
                   "travelOptions":{"transportMethodToVehicle":{"飞机":"1"},"travelAreaToNumber":{"特殊城市":"002"},
                     "seatGradeToRef":{"经济舱":{"id":"916604931358779392","number":"03"}},
                     "transportExpenseItemByVehicle":{"1":"001"},"fixedItemByKind":{"lodging":"002","meal":"004"}},
                   "documents":{"request":{"source":""},"inputFields":{"source":"/source"},"rowsPointer":"/rows",
                     "sourcePointer":"/source","numberPointer":"/number","statusPointer":"/status","amountPointer":"/amount",
                     "lastPagePointer":"/lastPage","totalCountPointer":"/totalCount","completeExactQuery":true}}}
                """);
        ((ObjectNode) rule.path("kingdeeDraft")).put("path", RealFinancePreview.TRAVEL_SAVE);
        ((ObjectNode) rule.at("/kingdeeReadback/documents")).put("path", DOCUMENTS);
        return rule;
    }

    private void configure() throws Exception {
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        when(api.readApproval(INSTANCE)).thenReturn(json.readTree("""
                {"instance_code":"TEST-INSTANCE","approval_code":"MEETING","status":"APPROVED",
                 "open_id":"TEST-APPLICANT","form":[{"id":"total","value":1},
                 {"id":"invoice","value":"00001234"},{"id":"rows","value":[[
                 {"id":"expense","value":"其它"},{"id":"amount","value":1}]]}]}
                """));
        when(api.config("finance-preview.json")).thenReturn(json.readTree("""
                {"MEETING":{
                  "type":"MEETING_TRAINING","currency":"CNY","fields":{"amount":"total"},
                  "detailControlId":"rows","invoiceNumberControlIds":["invoice"],
                  "lineFields":{"expenseCategory":"expense","amount":"amount"},
                  "kingdeeReadback":{
                    "expenseItems":{"sourceNameToCode":{"其它":"TEST-OTHER"}},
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
    }

    @Test
    void savesTheTestApprovalOnceAcrossTwoRuns() throws Exception {
        configure();
        var absent = json.readTree("{\"rows\":[],\"lastPage\":true,\"totalCount\":0}");
        var present = json.readTree("""
                {"lastPage":true,"totalCount":1,"rows":[{"source":"TEST-INSTANCE","number":"TEST-01","status":"DRAFT","amount":1}]}
                """);
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(absent, present);
        runner.run(new DefaultApplicationArguments(WRITE));
        runner.run(new DefaultApplicationArguments(WRITE));
        verify(api).saveKingdee(SAVE, json.readTree("""
                {"source":"TEST-INSTANCE","details":[{"item":"TEST-OTHER","amount":1}]}
                """), "FINANCE:" + INSTANCE);
    }

    @Test
    void staysReadOnlyWithoutTheExplicitWriteOption() throws Exception {
        configure();
        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", true);
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree("{\"rows\":[],\"lastPage\":true,\"totalCount\":0}"));
        runner.run(new DefaultApplicationArguments());
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void refusesToSaveWhenKingdeeReturnsAnIncompleteLookupPage() throws Exception {
        configure();
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class)))
                .thenReturn(json.readTree("{\"rows\":[],\"lastPage\":false,\"totalCount\":1}"));
        assertEquals(RealFinancePreview.PushState.PUSH_FAILED, capture.pushExpense(api.readApproval(INSTANCE), true).state());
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
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(absent, present);

        assertTrue((boolean) capture.refresh().getFirst().get("success"));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
        assertEquals(INSTANCE, db.queryForObject("SELECT instance_id FROM invoice_registry", String.class));

        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", true);
        assertTrue((boolean) capture.refresh().getFirst().get("success"));
        assertTrue((boolean) capture.refresh().getFirst().get("success"));
        verify(api).saveKingdee(SAVE, json.readTree("""
                {"source":"TEST-INSTANCE","details":[{"item":"TEST-OTHER","amount":1}]}
                """), "FINANCE:" + INSTANCE);
        assertEquals("PUSHED_CREATED", db.queryForObject("SELECT push_state FROM finance_push_status WHERE instance_id=?", String.class, INSTANCE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GENERAL", "MEETING_TRAINING", "TRAVEL"})
    void pushesEachConfiguredExpenseTypeWithoutAnInstanceAllowlist(String type) throws Exception {
        configure();
        var config = api.config("finance-preview.json");
        var rule = (ObjectNode) config.path("MEETING");
        rule.put("type", type);
        var lines = (ObjectNode) rule.path("lineFields");
        if (!"MEETING_TRAINING".equals(type)) {
            lines.remove("expenseCategory");
            lines.put("expenseItem", "expense");
        }
        if ("TRAVEL".equals(type)) {
            lines.remove("amount");
            lines.put("transportAmount", "amount");
        }
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class)))
                .thenReturn(json.readTree(ABSENT), json.readTree(PRESENT));
        var delivery = delivery();
        assertEquals(Map.of("state", "NO_DOCUMENT"), delivery.checkFinance(INSTANCE));
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class)))
                .thenReturn(json.readTree(ABSENT), json.readTree(PRESENT));
        assertEquals(Map.of("state", "PUSHED_CREATED", "documentNo", "TEST-01"), delivery.pushFinance(INSTANCE));
        assertEquals(Map.of("state", "PUSHED_CREATED", "documentNo", "TEST-01"), delivery.pushFinance(INSTANCE));
        verify(api, org.mockito.Mockito.times(2)).readApproval(INSTANCE);
        verify(api).saveKingdee(eq(SAVE), any(), eq("FINANCE:" + INSTANCE));
    }

    @Test
    void rejectsAnotherApprovalsInvoiceBeforeWriting() throws Exception {
        configure();
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(ABSENT));
        capture.registerInvoices("OTHER-INSTANCE", "MEETING", List.of("00001234"));
        org.junit.jupiter.api.Assertions.assertFalse(api.config("finance-preview.json")
                .path("MEETING").path("kingdeeReadback").has("invoiceHistory"));
        assertEquals(Map.of("state", "INVOICE_DUPLICATE"), delivery().pushFinance(INSTANCE));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void existingDocumentIsReusedWithoutAWrite() throws Exception {
        configure();
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(PRESENT));
        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", true);
        assertEquals(Map.of("state", "PUSHED_ALREADY", "documentNo", "TEST-01"), delivery().pushFinance(INSTANCE));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void uploadedInvoiceWithoutReadableTextStillBlocksWriting() throws Exception {
        configure();
        var approval = api.readApproval(INSTANCE);
        ((ObjectNode) approval.at("/form/1")).put("value", "");
        ((ObjectNode) api.config("finance-preview.json").path("MEETING"))
                .putArray("invoiceAttachmentControlIds").add("attachment");
        ((com.fasterxml.jackson.databind.node.ArrayNode) approval.path("form")).addObject()
                .put("id", "attachment").put("type", "attachment")
                .putArray("value").add("https://example.test/invoice.png");
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(ABSENT));
        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", true);
        assertEquals(Map.of("state", "INVOICE_UNREADABLE"), delivery().pushFinance(INSTANCE));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void postCreatesDraftWithoutAutoSaveAndReportsSkippedInvoiceWhenNoInvoiceWasUploaded() throws Exception {
        configure();
        var approval = api.readApproval(INSTANCE);
        ((ObjectNode) approval.at("/form/1")).put("value", "");
        ((ObjectNode) api.config("finance-preview.json").path("MEETING"))
                .putArray("invoiceAttachmentControlIds").add("attachment");
        ((com.fasterxml.jackson.databind.node.ArrayNode) approval.path("form")).addObject()
                .put("id", "attachment").put("type", "attachment").putArray("value");
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class)))
                .thenReturn(json.readTree(ABSENT), json.readTree(PRESENT));
        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", false);

        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(delivery()).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/delivery/common/approvals/" + INSTANCE + "/finance-check"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().json("""
                        {"state":"PUSHED_CREATED","documentNo":"TEST-01","invoiceStatus":"INVOICE_SKIPPED"}
                        """));
        verify(api).saveKingdee(eq(SAVE), any(), eq("FINANCE:" + INSTANCE));
        assertEquals("INVOICE_SKIPPED", db.queryForObject(
                "SELECT error_type FROM finance_push_status WHERE instance_id=?", String.class, INSTANCE));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM invoice_registry", Integer.class));
    }

    @Test
    void missingStaticExpenseMappingBlocksWriting() throws Exception {
        configure();
        var mappings = (ObjectNode) api.config("finance-preview.json")
                .at("/MEETING/kingdeeReadback/expenseItems/sourceNameToCode");
        mappings.remove("其它");
        mappings.put("办公费", "TEST-OFFICE");
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(ABSENT));
        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", true);
        var result = delivery().pushFinance(INSTANCE);
        assertEquals("PUSH_FAILED", result.get("state"));
        String errorType = result.get("errorType");
        assertTrue("IllegalArgumentException".equals(errorType)
                || errorType != null && errorType.startsWith("IllegalArgumentException: "));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void saveFailureIsAnHttp200WithTheErrorType() throws Exception {
        configure();
        when(api.queryKingdee(eq(DOCUMENTS), any(ObjectNode.class))).thenReturn(json.readTree(ABSENT));
        String errorPrefix = "IllegalStateException: 金蝶接口失败: TEST-001 - ";
        String expectedError = errorPrefix + "拒收".repeat(60);
        when(api.saveKingdee(eq(SAVE), any(), anyString())).thenThrow(
                new IllegalStateException("金蝶接口失败: TEST-001 - \n\t" + "拒收".repeat(60)));
        ReflectionTestUtils.setField(capture, "autoSaveExpenseDraft", true);
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(delivery()).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/delivery/common/approvals/" + INSTANCE + "/finance-check"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.state")
                        .value("PUSH_FAILED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.errorType")
                        .value(expectedError.substring(0, 120)));
        assertEquals(expectedError.substring(0, 120), db.queryForObject(
                "SELECT error_type FROM finance_push_status WHERE instance_id=?", String.class, INSTANCE));
    }

    private CommonDeliveryApi delivery() throws Exception {
        var foundation = mock(FoundationMappings.class);
        when(foundation.resolveApproval(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("", "", ""));
        var dispatch = new RealBusinessDispatch(api, db, json, new FinanceService(null), null, null, foundation);
        return new CommonDeliveryApi(null, capture, api, dispatch, db, foundation);
    }
}
