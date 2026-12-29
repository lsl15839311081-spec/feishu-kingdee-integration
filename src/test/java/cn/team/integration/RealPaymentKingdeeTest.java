package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class RealPaymentKingdeeTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void savesTwoMappedRowsWithOneHeaderAndConfirmsTheirTotal() throws Exception {
        var api = mock(EnterpriseApiClient.class);
        var config = (ObjectNode) json.readTree(Path.of("examples/payment-kingdee.example.json").toFile());
        var ref = json.createObjectNode().put("id", "100").put("masterid", "100").put("number", "ryhk.test")
                .put("name", "Fixture").put("simplename", "Fixture");
        config.putObject("organizations").set("ryhk.test", ref);
        config.set("billType", ref.deepCopy().put("number", "ap_payapply_oth_BT_S"));
        config.set("currency", ref.deepCopy().put("number", "CNY").put("sign", "￥")
                .put("isshowsign", true).put("priceprecision", 2).put("amtprecision", 2));
        when(api.config("payment-kingdee.json")).thenReturn(config);
        var saved = new AtomicReference<ObjectNode>();
        var found = json.readTree("""
                {"errorCode":"0","status":true,"data":{"totalCount":1,"rows":[{"id":"42",
                  "billno":"FKSQ-PAY-TEST-003","billstatus":"A","trdbillno":"PAY-TEST-003",
                  "approvalamount":"3.00","entry":[{},{}]}]}}
                """);
        var row = (ObjectNode) found.at("/data/rows/0");
        var add = json.readTree("""
                {"errorCode":"0","status":true,"data":{"successCount":"1","result":[
                  {"id":"42","number":"FKSQ-PAY-TEST-003","type":"Add","billStatus":true}]}}
                """);
        var empty = json.readTree("""
                {"errorCode":"0","status":true,"data":{"totalCount":0,"rows":[]}}
                """);
        var payment = new RealPaymentKingdee(api, json, configNode -> (operation, request) -> {
            if (RealPaymentKingdee.SAVE.equals(operation)) {
                if (saved.getAndSet(request) == null) return add;
                var update = add.deepCopy();
                ((ObjectNode) update.at("/data/result/0")).put("type", "Update");
                return update;
            }
            return saved.get() == null ? empty : found;
        });
        var document = document(List.of(
                Map.of("payeeType", "人员", "payeeCode", "ID-000010", "amount", new BigDecimal("1.00")),
                Map.of("payeeType", "供应商", "payeeCode", "Sup-000001", "amount", new BigDecimal("2.00"))));
        var rule = paymentRule();
        payment.saveDraft(document, rule);

        var data = saved.get().path("data");
        assertEquals("3.00", data.path("appseleamount").textValue());
        assertEquals("3.00", data.path("approvalamount").textValue());
        var entries = data.path("entry");
        assertEquals(2, entries.size());
        var first = entries.get(0);
        var second = entries.get(1);
        assertEquals(1, first.path("seq").intValue());
        assertEquals(2, second.path("seq").intValue());
        assertEquals("PAY-TEST-003-1", first.path("e_remark").textValue());
        assertEquals("PAY-TEST-003-2", second.path("e_remark").textValue());
        assertEquals("bos_user", first.path("e_rectunittype").textValue());
        assertEquals("bd_supplier", second.path("e_rectunittype").textValue());
        assertEquals("bos_user", first.path("e_asstacttype").textValue());
        assertEquals("bd_supplier", second.path("e_asstacttype").textValue());
        assertEquals("ID-000010", first.path("e_rectunit_number").textValue());
        assertEquals("Sup-000001", second.path("e_rectunit_number").textValue());
        assertEquals("999", first.path("e_paymenttype_number").textValue());
        assertEquals("999", second.path("e_paymenttype_number").textValue());
        assertEquals("1.00", first.path("e_appseleamount").textValue());
        assertEquals("2.00", second.path("e_approvedamt").textValue());
        assertEquals("Update", payment.pushDraft(document, rule).type());

        var previousRequest = saved.get();
        row.put("approvalamount", "1.00");
        assertThrows(RealPaymentKingdee.AmountMismatch.class, () -> payment.saveDraft(document, rule));
        assertSame(previousRequest, saved.get());
    }

    @Test
    void rejectsUnknownFeishuPayeeTypeAndEmptyDetails() throws Exception {
        var api = mock(EnterpriseApiClient.class);
        var payment = new RealPaymentKingdee(api, json, config -> fail("No transport should be opened"));
        var rule = paymentRule();
        var unknown = document(List.of(Map.of("payeeType", "my61iz3z-unknown", "amount", BigDecimal.ONE)));
        var failure = assertThrows(IllegalArgumentException.class, () -> payment.saveDraft(unknown, rule));
        assertEquals("Unsupported Feishu payee type: my61iz3z-unknown", failure.getMessage());
        assertThrows(IllegalArgumentException.class, () -> payment.saveDraft(document(List.of()), rule));
    }

    private JsonNode paymentRule() throws Exception {
        return json.readTree(Path.of("examples/finance-preview.example.json").toFile())
                .path(RealPaymentKingdee.TEST_APPROVAL_CODE);
    }

    private static Models.DocumentRequest document(List<Map<String, Object>> lines) {
        return new Models.DocumentRequest("PAY-TEST-003", Models.Business.PAYMENT, Map.of(), null, lines);
    }

    @Test
    void paymentOverrideKeepsPackagedWidgetsAndVerifiesApprovedInstanceWithoutAnErpWrite() throws Exception {
        var api = mock(EnterpriseApiClient.class);
        var sample = json.readTree(Path.of("examples/simulated-approval-samples/payment.json").toFile());
        var approval = (ObjectNode) sample.path("details");
        var form = (ArrayNode) approval.path("form");
        for (var widget : form) {
            if ("widget16510493228640001".equals(widget.path("id").asText())) {
                ((ObjectNode) widget).putObject("value").put("accountId", "TEST-ACCOUNT-REFERENCE");
            }
        }
        var overrides = json.createObjectNode();
        overrides.putObject(RealPaymentKingdee.TEST_APPROVAL_CODE)
                .putObject("fieldValuePointers").put("bankAccountRef", "/accountId");
        when(api.config("finance-preview.json")).thenReturn(overrides);
        when(api.config("payment-kingdee.json")).thenReturn(json.createObjectNode());
        when(api.readApproval("MOCK-PAYMENT")).thenReturn(approval);

        var foundation = org.mockito.Mockito.mock(FoundationMappings.class);
        org.mockito.Mockito.when(foundation.resolveApproval(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("", "", ""));
        var dispatch = new RealBusinessDispatch(api, null, json, new FinanceService(null), null, null, foundation);
        var delivery = new CommonDeliveryApi(null, null, api, dispatch, null, foundation);
        assertEquals(Map.of("state", "PAYMENT_FIELDS_MAPPED"), delivery.checkFinance("MOCK-PAYMENT"));
        org.mockito.Mockito.verify(api).config("finance-preview.json");
        org.mockito.Mockito.verify(api).pointsToKingdeeTestAccount();
        org.mockito.Mockito.verify(api).readApproval("MOCK-PAYMENT");
        org.mockito.Mockito.verify(api).config("payment-kingdee.json");
        verifyNoMoreInteractions(api);
    }
}
