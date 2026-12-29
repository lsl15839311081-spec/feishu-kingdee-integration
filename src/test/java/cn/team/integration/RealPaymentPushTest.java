package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static cn.team.integration.RealPaymentKingdee.QUERY_NUMBER;
import static cn.team.integration.RealPaymentKingdee.QUERY_SOURCE;
import static cn.team.integration.RealPaymentKingdee.SAVE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class RealPaymentPushTest {
    private static final String INSTANCE = "MOCK-PAYMENT";
    private static final String NUMBER = "FKSQ-MOCK-PAYMENT";
    private final ObjectMapper json = new ObjectMapper();
    private final EnterpriseApiClient api = mock(EnterpriseApiClient.class);
    private final RealPaymentKingdee.Transport kingdee = mock(RealPaymentKingdee.Transport.class);
    private EmbeddedDatabase database;
    private JdbcTemplate db;
    private CommonDeliveryApi delivery;
    private ObjectNode approval;

    @BeforeEach
    void setup() throws Exception {
        database = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2)
                .setName(UUID.randomUUID() + ";MODE=MySQL")
                .addScripts("schema.sql", "schema-base.sql").build();
        db = new JdbcTemplate(database);
        var finance = new FinanceService(null);
        var payment = new RealPaymentKingdee(api, json, ignored -> kingdee);
        var capture = new RealApprovalCapture(api, db, json, null, null, null, finance, "PURCHASE", payment);
        delivery = new CommonDeliveryApi(null, capture, api, null, db, null);

        approval = (ObjectNode) json.readTree(Path.of("examples/simulated-approval-samples/payment.json").toFile())
                .path("details");
        when(api.readApproval(INSTANCE)).thenReturn(approval);
        when(api.config("finance-preview.json")).thenReturn(json.createObjectNode());
        var config = json.createObjectNode().put("defaultOrgCode", "org.test")
                .put("billNumberPrefix", "FKSQ-").put("applyCause", "付款申请").put("paymentTypeNumber", "999");
        var ref = json.createObjectNode().put("id", "100").put("masterid", "100")
                .put("number", "org.test").put("name", "Fixture").put("simplename", "Fixture");
        config.putObject("organizations").set("org.test", ref);
        config.set("billType", ref.deepCopy());
        config.set("currency", ref.deepCopy().put("sign", "¥").put("isshowsign", false)
                .put("priceprecision", 2).put("amtprecision", 2));
        var bindings = config.putObject("payeeBindings");
        bindings.putObject("bos_user").put("codeField", "e_rectunit_number");
        bindings.putObject("bd_supplier").put("codeField", "e_rectunit_number");
        when(api.config("payment-kingdee.json")).thenReturn(config);
    }

    @AfterEach
    void closeDatabase() {
        database.shutdown();
    }

    @Test
    void createsDraftAndPersistsOnlyAfterSourceReadback() throws Exception {
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenReturn(empty(), found(INSTANCE, NUMBER, "1"));
        when(kingdee.post(eq(QUERY_NUMBER), any())).thenReturn(empty());
        when(kingdee.post(eq(SAVE), any())).thenReturn(saved(NUMBER, "Add"));

        assertEquals(Map.of("state", "PUSHED_CREATED", "documentNo", NUMBER), delivery.pushFinance(INSTANCE));
        assertStored(INSTANCE, "PUSHED_CREATED", NUMBER, null);
        var payload = ArgumentCaptor.forClass(ObjectNode.class);
        var order = inOrder(kingdee);
        order.verify(kingdee).post(eq(QUERY_SOURCE), any());
        order.verify(kingdee).post(eq(QUERY_NUMBER), any());
        order.verify(kingdee).post(eq(SAVE), payload.capture());
        order.verify(kingdee).post(eq(QUERY_SOURCE), any());
        verifyNoMoreInteractions(kingdee);
        var request = payload.getValue();
        assertEquals(INSTANCE, request.at("/data/trdbillno").asText());
        assertEquals("org.test", request.at("/data/applyorg_number").asText());
        assertEquals("bos_user", request.at("/data/entry/0/e_rectunittype").asText());
        assertTrue(request.at("/data/entry/0/e_rectunit_number").isMissingNode());
        assertFalse(request.toString().contains("MOCK-BANK-ACCOUNT-001"));
    }

    @Test
    void pushesBothFeishuRowsInOneSave() throws Exception {
        var rows = (ArrayNode) approval.at("/form/0/value");
        var first = (ArrayNode) rows.get(0);
        ((ObjectNode) first.get(4)).put("value", "ID-000010");
        var second = first.deepCopy();
        ((ObjectNode) second.get(2)).put("value", 2);
        ((ObjectNode) second.get(3)).put("value", "供应商");
        ((ObjectNode) second.get(4)).put("value", "Sup-000001");
        rows.add(second);
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenReturn(empty(), found(INSTANCE, NUMBER, "3"));
        when(kingdee.post(eq(QUERY_NUMBER), any())).thenReturn(empty());
        when(kingdee.post(eq(SAVE), any())).thenReturn(saved(NUMBER, "Add"));

        assertEquals(Map.of("state", "PUSHED_CREATED", "documentNo", NUMBER), delivery.pushFinance(INSTANCE));
        var payload = ArgumentCaptor.forClass(ObjectNode.class);
        verify(kingdee).post(eq(SAVE), payload.capture());
        var entries = payload.getValue().at("/data/entry");
        assertEquals(2, entries.size());
        assertEquals("ID-000010", entries.at("/0/e_rectunit_number").textValue());
        assertEquals("bd_supplier", entries.at("/1/e_rectunittype").textValue());
        assertEquals("Sup-000001", entries.at("/1/e_rectunit_number").textValue());
    }

    @Test
    void reusesAnExistingDraftNumberAndPersistsAlreadyPushed() throws Exception {
        String existing = "FKSQ-EXISTING";
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenReturn(found(INSTANCE, existing, "1"));
        when(kingdee.post(eq(SAVE), any())).thenReturn(saved(existing, "Update"));

        assertEquals(Map.of("state", "PUSHED_ALREADY", "documentNo", existing), delivery.pushFinance(INSTANCE));
        assertStored(INSTANCE, "PUSHED_ALREADY", existing, null);
        var payload = ArgumentCaptor.forClass(ObjectNode.class);
        var order = inOrder(kingdee);
        order.verify(kingdee).post(eq(QUERY_SOURCE), any());
        order.verify(kingdee).post(eq(SAVE), payload.capture());
        order.verify(kingdee).post(eq(QUERY_SOURCE), any());
        verifyNoMoreInteractions(kingdee);
        assertEquals(existing, payload.getValue().at("/data/billno").asText());
    }

    @Test
    void amountMismatchPersistsAndStopsBeforeAnySave() throws Exception {
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenReturn(found(INSTANCE, NUMBER, "2"));

        assertEquals(Map.of("state", "AMOUNT_MISMATCH"), delivery.pushFinance(INSTANCE));
        assertStored(INSTANCE, "AMOUNT_MISMATCH", null, null);
        verify(kingdee).post(eq(QUERY_SOURCE), any());
        verifyNoMoreInteractions(kingdee);
    }

    @Test
    void unconfirmedSavePersistsFailureAndAcceptsARetry() throws Exception {
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenReturn(empty(), empty(), found(INSTANCE, NUMBER, "1"));
        when(kingdee.post(eq(QUERY_NUMBER), any())).thenReturn(empty());
        when(kingdee.post(eq(SAVE), any())).thenReturn(saved(NUMBER, "Add"), saved(NUMBER, "Update"));

        String diagnostic = "IllegalStateException: Saved payment could not be confirmed as the expected draft.";
        assertEquals(Map.of("state", "PUSH_FAILED", "errorType", diagnostic), delivery.pushFinance(INSTANCE));
        assertStored(INSTANCE, "PUSH_FAILED", null, diagnostic);
        assertEquals(Map.of("state", "PUSHED_ALREADY", "documentNo", NUMBER), delivery.pushFinance(INSTANCE));
        assertStored(INSTANCE, "PUSHED_ALREADY", NUMBER, null);
    }

    @Test
    void transportFailurePersistsExceptionMessageWithinColumnLimit() throws Exception {
        String message = "Synthetic transport error " + "x".repeat(255);
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenThrow(new IOException(message));

        String diagnostic = ("IOException: " + message).substring(0, 255);
        assertEquals(Map.of("state", "PUSH_FAILED", "errorType", diagnostic), delivery.pushFinance(INSTANCE));
        assertStored(INSTANCE, "PUSH_FAILED", null, diagnostic);
        verify(kingdee).post(eq(QUERY_SOURCE), any());
        verifyNoMoreInteractions(kingdee);
    }

    @Test
    void refusesToWriteAnUnapprovedPayment() throws Exception {
        approval.put("status", "PENDING");

        assertEquals(Map.of("state", "INVALID_FIELDS"), delivery.pushFinance(INSTANCE));
        verifyNoInteractions(kingdee);
    }

    @Test
    void shortensTheBillNumberButPreservesTheFullFeishuSource() throws Exception {
        String source = "A1B2C3D4-1234-5678-90AB-1234567890AB";
        approval.put("instance_code", source);
        when(api.readApproval(source)).thenReturn(approval);
        var saveRequest = ArgumentCaptor.forClass(ObjectNode.class);
        when(kingdee.post(eq(QUERY_NUMBER), any())).thenReturn(empty());
        when(kingdee.post(eq(SAVE), saveRequest.capture())).thenAnswer(call ->
                saved(saveRequest.getValue().at("/data/billno").asText(), "Add"));
        when(kingdee.post(eq(QUERY_SOURCE), any())).thenReturn(empty()).thenAnswer(call ->
                found(source, saveRequest.getValue().at("/data/billno").asText(), "1"));

        var result = delivery.pushFinance(source);
        assertEquals("PUSHED_CREATED", result.get("state"));
        assertTrue(result.get("documentNo").matches("FKSQ-[0-9a-f]{15}"));
        assertEquals(source, saveRequest.getValue().at("/data/trdbillno").asText());
        assertStored(source, "PUSHED_CREATED", result.get("documentNo"), null);
    }

    private ObjectNode response() {
        var response = json.createObjectNode().put("errorCode", "0").put("status", true);
        response.putObject("data");
        return response;
    }

    private ObjectNode empty() {
        var response = response();
        ((ObjectNode) response.path("data")).put("totalCount", 0).putArray("rows");
        return response;
    }

    private ObjectNode found(String source, String number, String amount) {
        var response = response();
        ((ObjectNode) response.path("data")).put("totalCount", 1).putArray("rows").addObject()
                .put("id", "42").put("billno", number).put("trdbillno", source)
                .put("billstatus", "A").put("approvalamount", amount);
        return response;
    }

    private ObjectNode saved(String number, String type) {
        var response = response();
        ((ObjectNode) response.path("data")).put("successCount", "1").putArray("result").addObject()
                .put("number", number).put("id", "42").put("billStatus", true).put("type", type);
        return response;
    }

    private void assertStored(String source, String state, String number, String errorType) {
        var row = db.queryForMap("""
                SELECT push_state,document_no,error_type FROM finance_push_status WHERE instance_id=?
                """, source);
        assertEquals(state, row.get("push_state"));
        assertEquals(number, row.get("document_no"));
        Object storedError = row.get("error_type");
        if ("PUSH_FAILED".equals(state) && errorType != null) {
            assertTrue(errorType.equals(storedError)
                    || storedError instanceof String text && text.startsWith(errorType + ": "));
        } else {
            assertEquals(errorType, storedError);
        }
    }
}
