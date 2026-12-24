package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealFinanceDraftPayloadTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void createsOneReceiverEntryUsingTheExpenseLineTotal() throws Exception {
        var config = expenseConfig();
        configureReceiver(config);
        var payload = expensePayload(config, Map.of("payee", "测试收款人", "bankAccount", "000111",
                "accountName", "测试账户", "payType", "转账", "bankName", "测试银行"));
        assertEquals(json.readTree("""
                [{"payername":"测试收款人","payertype":"bd_supplier","payeraccount":"000111",
                  "payeraccountname":"测试账户","oricreceiveamount":"100.30"}]
                """), payload.at("/data/accountentry"));
    }

    @Test
    void omitsReceiverEntryWhenPayeeIsBlankOrMissing() throws Exception {
        var config = expenseConfig();
        configureReceiver(config);
        assertTrue(expensePayload(config, Map.of("payee", " ", "bankAccount", "000111"))
                .at("/data/accountentry").isMissingNode());
        assertTrue(expensePayload(config, Map.of("bankAccount", "000111"))
                .at("/data/accountentry").isMissingNode());
    }

    @Test
    void preservesTheOriginalExpensePayloadWithoutReceiverConfiguration() throws Exception {
        var config = expenseConfig();
        var fields = Map.<String, Object>of("payee", "测试收款人");
        var expected = json.readTree("""
                {"pageSize":10,"pageNo":1,"data":{"bizdate":"2026-12-24","description":"Example",
                 "applier_number":"TEST-EMPLOYEE","costcompany_number":"TEST-COMPANY","trdbizno":"TEST-APPROVAL",
                 "expenseentryentity":[{"expenseamount":"100.10","orientryamount":"100.10","expenseitem_number":"TEST"},
                 {"expenseamount":"0.20","orientryamount":"0.20","expenseitem_number":"TEST"}]}}
                """);
        assertEquals(expected, expensePayload(config, fields));
        config.putNull("receiverEntry");
        assertEquals(expected, expensePayload(config, fields));
        config.putObject("receiverEntry");
        assertEquals(expected, expensePayload(config, fields));
    }

    @Test
    void omitsBlankAccountFieldsAndUsesTheDefaultPayeeType() throws Exception {
        var config = expenseConfig();
        configureReceiver(config).remove("payeeType");
        var payload = expensePayload(config, Map.of("payee", "测试收款人", "bankAccount", " ", "accountName", ""));
        assertEquals(json.readTree("""
                [{"payername":"测试收款人","payertype":"bd_supplier","oricreceiveamount":"100.30"}]
                """), payload.at("/data/accountentry"));
    }

    private ObjectNode expenseConfig() throws Exception {
        return (ObjectNode) json.readTree("""
                {"bizdate":"2026-12-24","applier_number":"TEST-EMPLOYEE",
                 "costcompany_number":"TEST-COMPANY","noTaxConfirmed":true}
                """);
    }

    private ObjectNode configureReceiver(ObjectNode config) throws Exception {
        var defaults = json.readTree(java.nio.file.Path.of("examples/finance-preview.example.json").toFile());
        var receiver = (ObjectNode) defaults.at("/FAE9A4CA-15C3-4F93-8A7B-237BDFECE694/kingdeeDraft/receiverEntry");
        config.set("receiverEntry", receiver);
        return receiver;
    }

    private ObjectNode expensePayload(ObjectNode config, Map<String, Object> receiverFields) {
        var fields = new LinkedHashMap<>(receiverFields);
        fields.put("expenseReason", "Example");
        fields.put("amount", 999);
        var document = new Models.DocumentRequest("TEST-APPROVAL", Models.Business.EXPENSE, fields, null,
                List.of(Map.of("expenseItemCode", "TEST", "amount", "100.10"),
                        Map.of("expenseItemCode", "TEST", "amount", "0.20")));
        return RealFinanceDraftPayload.expense(document, document.instanceId(), config, json);
    }

    @Test
    void usesFirstExpenseDateWhenConfiguredAndApplicationDatesAreMissing() throws Exception {
        var config = json.readTree("""
                {"bizdate":"","applier_number":"TEST-EMPLOYEE","costcompany_number":"TEST-COMPANY","noTaxConfirmed":true}
                """);
        var document = new Models.DocumentRequest("TEST-APPROVAL", Models.Business.EXPENSE,
                Map.of("expenseReason", "Example"), null, List.of(
                        Map.of("expenseItemCode", "TEST", "amount", 200, "expenseDate", "2026-12-24"),
                        Map.of("expenseItemCode", "TEST", "amount", 100, "expenseDate", "2026-12-23")));

        var payload = RealFinanceDraftPayload.expense(document, document.instanceId(), config, json);
        assertEquals("2026-12-24", payload.at("/data/bizdate").asText());
        assertEquals("2026-12-23", payload.at("/data/expenseentryentity/1/happendate").asText());
    }

    @Test
    void buildsSourceAndDetailsWithoutChangingTheConfiguredTemplate() throws Exception {
        var contract = json.readTree("""
                {"request":{"data":[{"source":"","reason":"","details":[]}]},
                "headerFields":{"source":"/data/0/source","expenseReason":"/data/0/reason"},
                "linesPointer":"/data/0/details","lineTemplate":{"item":"","amount":0},
                "lineFields":{"expenseItemCode":"/item","amount":"/amount"}}
                """);
        var document = new Models.DocumentRequest("TEST-APPROVAL", Models.Business.EXPENSE,
                Map.of("expenseReason", "Example"), null, List.of(Map.of("expenseItemCode", "TEST", "amount", 1)));
        var result = RealFinanceDraftPayload.build(document, contract, json);
        assertEquals("TEST-APPROVAL", result.at("/data/0/source").asText());
        assertEquals("TEST", result.at("/data/0/details/0/item").asText());
        assertEquals(1, result.at("/data/0/details/0/amount").intValue());
        assertTrue(contract.at("/request/data/0/details").isEmpty());
        var incomplete = new Models.DocumentRequest("TEST-APPROVAL", Models.Business.EXPENSE,
                document.fields(), null, List.of(Map.of("amount", 1)));
        assertThrows(IllegalArgumentException.class, () -> RealFinanceDraftPayload.build(incomplete, contract, json));
    }

    @Test
    void rejectsProductionAndOtherDomainsForDraftWrites() {
        assertTrue(client("https://example.test.kdgalaxy.com").pointsToKingdeeTestAccount());
        assertFalse(client("https://example.kdgalaxy.com").pointsToKingdeeTestAccount());
        assertFalse(client("https://example.test.kdgalaxy.com.example.org").pointsToKingdeeTestAccount());
        assertFalse(client("https://example.test.kdgalaxy.com/other").pointsToKingdeeTestAccount());
    }

    private EnterpriseApiClient client(String endpoint) {
        return new EnterpriseApiClient(json, ".", "", "", "", "", endpoint);
    }
}
