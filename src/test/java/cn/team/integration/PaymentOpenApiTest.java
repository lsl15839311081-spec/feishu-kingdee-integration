package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PaymentOpenApiTest {
    private static final String SOURCE = "TEST-01";
    private static final String NUMBER = "FKSQ-TEST-01";
    private final ObjectMapper json = new ObjectMapper();
    private final RealPaymentKingdee.Payment payment =
            new RealPaymentKingdee.Payment(SOURCE, new BigDecimal("1.00"), "个人", "LOCAL-PAYEE", "org.test");

    @Test
    void sendsSingleObjectWithPageAndApprovalAmounts() throws Exception {
        var expectedEntry = json.readTree("""
                {"seq":1,"e_asstacttype":"bos_user","e_rectunittype":"bos_user","e_appseleamount":"1.00","e_approvedamt":"1.00",
                 "e_remark":"","e_paymenttype_number":"999","e_localfixture":"LOCAL-PAYEE"}
                """);
        service(new LocalKingdee()).run(payment, config(), request -> {
            assertTrue(request.path("data").isObject());
            assertEquals(10, request.path("pageSize").asInt());
            assertEquals(1, request.path("pageNo").asInt());
            var data = request.path("data");
            assertEquals("1.00", data.path("approvalamount").textValue());
            assertEquals("1.00", data.path("aprseleamount").textValue());
            assertEquals("100", data.path("applyorg_id").textValue());
            assertEquals("org.test", data.path("applyorg_number").textValue());
            assertEquals(expectedEntry, data.path("entry").path(0));
        });
    }

    @Test
    void incompleteConfigurationDoesNotOpenTransport() throws Exception {
        var incomplete = config();
        ((ObjectNode) incomplete.path("currency")).remove("amtprecision");
        var adapter = new RealPaymentKingdee(json, ignored -> fail("No transport should be opened"));
        assertThrows(IllegalArgumentException.class, () -> adapter.run(payment, incomplete, ignored -> fail()));

        var unverified = config();
        ((ObjectNode) unverified.path("payeeBindings").path("bos_user")).remove("codeField");
        assertThrows(IllegalArgumentException.class, () -> adapter.run(payment, unverified, ignored -> fail()));
    }

    @Test
    void omitsPayeeAndSavesDraftWhenNeitherFieldNorCodeIsProvided() throws Exception {
        var config = config();
        config.remove("payeeBindings");
        config.remove("billNumberPrefix");
        var draft = new RealPaymentKingdee.Payment(SOURCE, new BigDecimal("1.00"), "bos_user", "", "org.test", NUMBER);
        var fake = new LocalKingdee();
        var adapter = service(fake);
        var first = adapter.run(draft, config, request -> {
            var data = request.path("data");
            assertEquals(NUMBER, data.path("billno").textValue());
            var entry = data.path("entry").path(0);
            assertEquals("bos_user", entry.path("e_rectunittype").textValue());
            assertEquals("bos_user", entry.path("e_asstacttype").textValue());
            assertEquals("999", entry.path("e_paymenttype_number").textValue());
            assertEquals(7, entry.size());
            assertFalse(entry.has("e_localfixture"));
        });
        var second = adapter.run(draft, config, ignored -> {});
        assertEquals("Add", first.type());
        assertEquals("Update", second.type());
        assertEquals(first.number(), second.number());
    }

    @ParameterizedTest
    @ValueSource(strings = {"400", "603"})
    void rejectsBusinessFailureOnHttp200(String error) throws Exception {
        var fake = new LocalKingdee();
        fake.error = error;
        var failure = assertThrows(IllegalStateException.class,
                () -> service(fake).run(payment, config(), ignored -> {}));
        assertTrue(failure.getMessage().contains(error));
        assertEquals(List.of(RealPaymentKingdee.QUERY_SOURCE, RealPaymentKingdee.QUERY_NUMBER,
                RealPaymentKingdee.SAVE), fake.calls);
    }

    @Test
    void replaysRecordedKingdeeResponsesAndRequiresSameDocumentIdentity() throws Exception {
        String source = "202612230002";
        String number = "FKSQ-API-20261223-02";
        var draft = new RealPaymentKingdee.Payment(source, new BigDecimal("1.00"), "bos_user", "", "org.test", number);
        var add = json.readTree("""
                {"data":{"failCount":"0","result":[{"billIndex":0,"billStatus":true,
                "entryIds":{"entry":["2640954596083658752"]},"errors":[],"id":"2640954596310152192",
                "keys":{"trdbillno":"202612230002"},"number":"FKSQ-API-20261223-02","type":"Add"}],
                "successCount":"1"},"errorCode":"0","message":null,"status":true}
                """);
        var update = add.deepCopy();
        ((ObjectNode) update.path("data").path("result").path(0)).put("type", "Update");
        var found = json.readTree("""
                {"data":{"lastPage":true,"pageNo":1,"pageSize":10,"rows":[{"id":"2640954596310152192",
                "billno":"FKSQ-API-20261223-02","billstatus":"A","billstatus_title":"暂存",
                "applyamount":1.0,"appseleamount":1.0,"approvalamount":1.0,"aprseleamount":1.0,
                "paystatus":"Unpaid","trdbillno":"202612230002",
                "entry":[{"id":"2640954596083658752","e_rectunittype":"bos_user","e_applyamount":1.0,
                "e_appseleamount":1.0,"e_approvedamt":1.0,"e_approvedseleamt":1.0}],"applyorg_id":"100000"}],
                "totalCount":1},"errorCode":"0","message":null,"status":true}
                """);
        var empty = json.readTree("""
                {"data":{"rows":[],"totalCount":0},"errorCode":"0","status":true}
                """);
        var adapter = recorded(List.of(
                call(RealPaymentKingdee.QUERY_SOURCE, empty), call(RealPaymentKingdee.QUERY_NUMBER, empty),
                call(RealPaymentKingdee.SAVE, add), call(RealPaymentKingdee.QUERY_SOURCE, found),
                call(RealPaymentKingdee.QUERY_SOURCE, found), call(RealPaymentKingdee.SAVE, update),
                call(RealPaymentKingdee.QUERY_SOURCE, found)));
        var first = adapter.run(draft, config(), ignored -> {});
        var second = adapter.run(draft, config(), ignored -> {});
        assertEquals("Add", first.type());
        assertEquals("Update", second.type());
        assertEquals(number, first.number());
        assertEquals(first.number(), second.number());
        assertEquals("2640954596310152192", first.id());
        assertEquals(first.id(), second.id());
        assertTrue(first.billStatus());
        assertTrue(second.billStatus());
        assertEquals(first.readback(), second.readback());
        assertEquals(new RealPaymentKingdee.Readback(number, "A", source, new BigDecimal("1.0")), second.readback());

        ((ObjectNode) update.path("data").path("result").path(0)).put("id", "different-id");
        var mismatched = recorded(List.of(call(RealPaymentKingdee.QUERY_SOURCE, found), call(RealPaymentKingdee.SAVE, update)));
        assertThrows(IllegalStateException.class, () -> mismatched.run(draft, config(), ignored -> {}));

        ((ObjectNode) found.path("data")).put("totalCount", 2);
        var duplicate = recorded(List.of(call(RealPaymentKingdee.QUERY_SOURCE, found)));
        assertThrows(IllegalStateException.class, () -> duplicate.run(draft, config(), ignored -> {}));
    }

    private record Call(String operation, JsonNode response) {}

    private Call call(String operation, JsonNode response) {
        return new Call(operation, response);
    }

    private RealPaymentKingdee recorded(List<Call> responses) {
        var queue = responses.iterator();
        return new RealPaymentKingdee(json, ignored -> (operation, request) -> {
            var call = queue.next();
            assertEquals(call.operation(), operation);
            return call.response();
        });
    }

    @Test
    void numberCollisionStopsWithoutSaving() throws Exception {
        var fake = new LocalKingdee();
        fake.collision = true;
        assertThrows(IllegalStateException.class, () -> service(fake).run(payment, config(), ignored -> {}));
        assertEquals(List.of(RealPaymentKingdee.QUERY_SOURCE, RealPaymentKingdee.QUERY_NUMBER), fake.calls);
    }

    private RealPaymentKingdee service(LocalKingdee fake) {
        return new RealPaymentKingdee(json, ignored -> fake);
    }

    private ObjectNode config() throws Exception {
        var config = (ObjectNode) json.readTree("""
                {"billNumberPrefix":"FKSQ-", "applyCause":"Local fixture", "paymentTypeNumber":"999",
                 "payeeBindings":{"bos_user":{"codeField":"e_localfixture"}}}
                """);
        var ref = (ObjectNode) json.readTree("""
                {"id":"100", "masterid":"100", "number":"org.test", "name":"Test", "simplename":"Test"}
                """);
        config.putObject("organizations").set("org.test", ref);
        config.set("billType", ref.deepCopy());
        config.set("currency", ref.deepCopy().put("sign", "¥").put("isshowsign", false)
                .put("priceprecision", 2).put("amtprecision", 2));
        return config;
    }

    private final class LocalKingdee implements RealPaymentKingdee.Transport {
        final List<String> calls = new ArrayList<>();
        boolean saved;
        boolean collision;
        String error;

        @Override
        public JsonNode post(String operation, ObjectNode request) {
            calls.add(operation);
            var response = json.createObjectNode().put("errorCode", "0").put("status", true);
            var data = response.putObject("data");
            if (RealPaymentKingdee.SAVE.equals(operation)) {
                var result = data.putArray("result").addObject();
                if (error != null) {
                    response.put("errorCode", error).put("status", false);
                    data.put("successCount", "0");
                    result.put("billStatus", false).putArray("errors").addObject().put("rowMsg", "fixture row error");
                } else {
                    data.put("successCount", "1");
                    result.put("number", NUMBER).put("id", "42").put("billStatus", true)
                            .put("type", saved ? "Update" : "Add");
                    saved = true;
                }
            } else {
                boolean byNumber = RealPaymentKingdee.QUERY_NUMBER.equals(operation);
                String field = byNumber ? "billno" : "trdbillno";
                assertEquals(1, request.path("data").size());
                assertEquals(byNumber ? NUMBER : SOURCE, request.path("data").path(field).textValue());
                boolean found = byNumber ? collision : saved;
                data.put("totalCount", found ? 1 : 0);
                var rows = data.putArray("rows");
                if (found) {
                    rows.addObject().put("id", "42").put("billno", NUMBER).put("trdbillno", SOURCE)
                            .put("billstatus", "A").put("approvalamount", "1");
                }
            }
            return response;
        }
    }
}
