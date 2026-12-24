package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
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
