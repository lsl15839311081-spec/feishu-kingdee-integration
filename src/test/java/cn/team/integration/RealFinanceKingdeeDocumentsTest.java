package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RealFinanceKingdeeDocumentsTest {
    private static final String SOURCE = "TEST-APPROVAL";
    private static final String LOOKUP = "/v2/test/finance/query";
    private static final String SAVE = "/v2/test/finance/save";
    private final ObjectMapper json = new ObjectMapper();
    private final EnterpriseApiClient api = mock(EnterpriseApiClient.class);
    private final RealFinanceKingdeeDocuments documents = new RealFinanceKingdeeDocuments(api, json);
    private final ObjectNode request = json.createObjectNode().put("source", SOURCE);
    private final ObjectNode lookup = json.createObjectNode()
            .put("path", LOOKUP).put("completeExactQuery", true).put("rowsPointer", "/rows")
            .put("sourcePointer", "/source").put("numberPointer", "/number")
            .put("statusPointer", "/status").put("amountPointer", "/amount");
    private final ObjectNode save = json.createObjectNode()
            .put("path", SAVE).put("draftOnlyConfirmed", true).put("uniqueSourceConfirmed", true)
            .put("sourcePointer", "/source");

    RealFinanceKingdeeDocumentsTest() {
        lookup.putObject("request").put("source", "");
        lookup.putObject("inputFields").put("source", "/source");
    }

    @Test
    void reconcilesTimeoutAndDoesNotSaveAgainOnReplay() throws Exception {
        var existing = json.readTree("""
                {"rows":[{"source":"TEST-APPROVAL","number":"TEST-01","status":"DRAFT","amount":"1.00"}]}
                """);
        when(api.queryKingdee(LOOKUP, request)).thenReturn(json.readTree("{\"rows\":[]}"), existing);
        when(api.saveKingdee(SAVE, request, "FINANCE:" + SOURCE)).thenThrow(new IOException("timeout"));

        var result = documents.saveDraft(SOURCE, BigDecimal.ONE, lookup, save, request);
        assertEquals(RealFinanceKingdeeDocuments.Outcome.VERIFIED_AFTER_SAVE, result.outcome());
        assertEquals("TEST-01", result.document().number());
        assertEquals("DRAFT", result.document().status());
        assertEquals(RealFinanceKingdeeDocuments.Outcome.ALREADY_PRESENT,
                documents.saveDraft(SOURCE, BigDecimal.ONE, lookup, save, request).outcome());
        verify(api).saveKingdee(SAVE, request, "FINANCE:" + SOURCE);
    }

    @Test
    void stopsWhenTheExistingDocumentHasTheWrongAmount() throws Exception {
        when(api.queryKingdee(LOOKUP, request)).thenReturn(json.readTree("""
                {"rows":[{"source":"TEST-APPROVAL","number":"TEST-01","status":"DRAFT","amount":2}]}
                """));
        assertThrows(RealFinanceKingdeeDocuments.AmountMismatch.class,
                () -> documents.saveDraft(SOURCE, BigDecimal.ONE, lookup, save, request));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void requiresVerifiedUniquenessBeforeSaving() throws Exception {
        when(api.queryKingdee(LOOKUP, request)).thenReturn(json.readTree("{\"rows\":[]}"));
        save.put("uniqueSourceConfirmed", false);
        assertThrows(IllegalArgumentException.class,
                () -> documents.saveDraft(SOURCE, BigDecimal.ONE, lookup, save, request));
        verify(api, never()).saveKingdee(anyString(), any(), anyString());
    }

    @Test
    void savesAndFindsTheSameBillNumberWhileCheckingTheReturnedApprovalId() throws Exception {
        String instance = "11112222-3333-4444-5555-666677778888";
        String bill = "B0H24H24CPJ8H25ALB6CPRNF248";
        var byNumber = json.readTree("""
                {"path":"/v2/test/finance/query","request":{"data":{"billno":""},"pageSize":10,"pageNo":1},
                 "inputFields":{"billNumber":"/data/billno"},"completeExactQuery":true,
                 "rowsPointer":"/data/rows","lastPagePointer":"/data/lastPage","totalCountPointer":"/data/totalCount",
                 "sourcePointer":"/trdbizno","numberPointer":"/billno","statusPointer":"/billstatus",
                 "amountPointer":"/reimburseamount"}
                """);
        var draft = json.readTree("""
                {"path":"/v2/test/finance/save","draftOnlyConfirmed":true,"uniqueSourceConfirmed":true,
                 "sourcePointer":"/data/0/trdbizno","request":{"data":[{"billno":"","trdbizno":"","expenseentryentity":[]}]},
                 "headerFields":{"source":"/data/0/trdbizno","billNumber":"/data/0/billno"},
                 "linesPointer":"/data/0/expenseentryentity","lineTemplate":{"expenseitem_number":"","expenseamount":0},
                 "lineFields":{"expenseItemCode":"/expenseitem_number","amount":"/expenseamount"}}
                """);
        var approval = new Models.DocumentRequest(instance, Models.Business.EXPENSE, Map.of(), null,
                List.of(Map.of("expenseItemCode", "TEST", "amount", 1)));
        var payload = RealFinanceDraftPayload.build(approval, draft, json);
        assertEquals(bill, payload.at("/data/0/billno").asText());
        assertEquals(instance, payload.at("/data/0/trdbizno").asText());
        var lookupRequest = json.readTree("""
                {"data":{"billno":"%s"},"pageSize":10,"pageNo":1}
                """.formatted(bill));
        var verified = json.readTree("""
                {"data":{"lastPage":true,"totalCount":1,"rows":[
                  {"billno":"%s","trdbizno":"%s","billstatus":"A","reimburseamount":1.0000000000}]}}
                """.formatted(bill, instance));
        when(api.queryKingdee(LOOKUP, lookupRequest))
                .thenReturn(json.readTree("{\"data\":{\"rows\":[],\"lastPage\":true,\"totalCount\":0}}"), verified);
        assertEquals(RealFinanceKingdeeDocuments.Outcome.VERIFIED_AFTER_SAVE,
                documents.saveDraft(instance, BigDecimal.ONE, byNumber, draft, payload).outcome());
        assertEquals(RealFinanceKingdeeDocuments.Outcome.ALREADY_PRESENT,
                documents.saveDraft(instance, BigDecimal.ONE, byNumber, draft, payload).outcome());
        verify(api).saveKingdee(SAVE, payload, "FINANCE:" + instance);

        ((ObjectNode) verified.at("/data/rows/0")).put("trdbizno", "UNRELATED");
        assertThrows(IllegalStateException.class, () -> documents.find(instance, BigDecimal.ONE, byNumber));
    }
}
