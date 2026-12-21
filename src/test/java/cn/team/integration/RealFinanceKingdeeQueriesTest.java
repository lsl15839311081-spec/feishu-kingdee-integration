package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RealFinanceKingdeeQueriesTest {
    @Test
    void checksHistoryByExactInvoiceNumberAndOnlyAllowsTheSameApproval() throws Exception {
        var json = new ObjectMapper();
        var api = mock(EnterpriseApiClient.class);
        var queries = new RealFinanceKingdeeQueries(api, json);
        var contract = json.readTree("""
                {"path":"/v2/test/invoices/query","request":{"data":{"number":""}},
                 "inputFields":{"invoiceNumber":"/data/number"},"rowsPointer":"/data/rows",
                 "invoiceNumberPointer":"/number","sourcePointer":"/source","completeExactQuery":true}
                """);
        var request = json.readTree("{\"data\":{\"number\":\"00123456\"}}");
        var history = json.readTree("""
                {"data":{"rows":[{"number":"00123456","source":"TEST-APPROVAL"}]}}
                """);
        when(api.queryKingdee("/v2/test/invoices/query", request)).thenReturn(history);
        queries.checkInvoiceHistory(contract, "TEST-APPROVAL", "00123456");
        assertThrows(IllegalStateException.class,
                () -> queries.checkInvoiceHistory(contract, "OTHER-APPROVAL", "00123456"));
    }

    @Test
    void bindsNestedFilterAndRejectsAmbiguousExactMatches() throws Exception {
        var json = new ObjectMapper();
        var api = mock(EnterpriseApiClient.class);
        var queries = new RealFinanceKingdeeQueries(api, json);
        String path = "/v2/test/expense/query";
        var contract = json.readTree("""
                {"path":"/v2/test/expense/query","request":{"data":{"name":""}},
                "inputFields":{"name":"/data/name"},"rowsPointer":"/data/rows",
                "namePointer":"/name","codePointer":"/number","completeExactQuery":true}
                """);
        var request = json.readTree("""
                {"data":{"name":"测试资料费"}}
                """);
        when(api.queryKingdee(path, request)).thenReturn(
                json.readTree("""
                        {"data":{"rows":[{"name":"测试资料费","number":"TEST-01"}]}}
                        """),
                json.readTree("""
                        {"data":{"rows":[{"name":"测试资料费","number":"TEST-01"},
                        {"name":"测试资料费","number":"TEST-02"}]}}
                        """));
        assertEquals("TEST-01", queries.findCode(contract, "测试资料费").orElseThrow());
        assertThrows(IllegalStateException.class, () -> queries.findCode(contract, "测试资料费"));
    }

    @Test
    void carriesVerifiedExpenseCodeIntoTheMeetingDetail() throws Exception {
        var json = new ObjectMapper();
        var api = mock(EnterpriseApiClient.class);
        var preview = new RealFinancePreview(api, null, json, "TEST-APPROVAL");
        var contract = json.readTree("""
                {"expenseItems":{"path":"/v2/test/expense/query","request":{"data":{"number":""}},
                "inputFields":{"code":"/data/number"},"rowsPointer":"/data/rows",
                "codePointer":"/number","completeExactQuery":true,
                "sourceNameToCode":{"其它":"TEST-OTHER"}}}
                """);
        var request = json.readTree("""
                {"data":{"number":"TEST-OTHER"}}
                """);
        when(api.queryKingdee("/v2/test/expense/query", request)).thenReturn(
                json.readTree("""
                        {"data":{"rows":[{"name":"其他","number":"TEST-OTHER"}]}}
                        """),
                json.readTree("""
                        {"data":{"rows":[]}}
                        """));
        var originalLine = java.util.Map.<String, Object>of("expenseCategory", "其它", "amount", 1);
        var document = new Models.DocumentRequest("TEST-APPROVAL", Models.Business.EXPENSE,
                java.util.Map.of("expenseType", "MEETING_TRAINING"), null, java.util.List.of(originalLine));
        var resolved = preview.verifyKingdeeLookups(document, contract);
        assertEquals("TEST-OTHER", resolved.lines().getFirst().get("expenseItemCode"));
        assertEquals("其它", resolved.lines().getFirst().get("expenseCategory"));
        org.junit.jupiter.api.Assertions.assertFalse(originalLine.containsKey("expenseItemCode"));
        assertThrows(IllegalStateException.class, () -> preview.verifyKingdeeLookups(document, contract));
    }
}
