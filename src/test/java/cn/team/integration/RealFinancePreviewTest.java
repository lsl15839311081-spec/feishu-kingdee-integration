package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RealFinancePreviewTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RealFinancePreview preview =
            new RealFinancePreview(null, new FinanceService(null), json, "INSTANCE");

    @Test
    void mapsMeetingControlsByIdAndUsesFinanceTotalValidation() throws Exception {
        var rule = json.readTree("""
                {"MEETING":{"type":"MEETING_TRAINING","currency":"CNY","fields":{"amount":"total"},
                "detailControlId":"table","lineFields":{"expenseCategory":"category","amount":"line"}}}
                """);
        var approval = json.createObjectNode()
                .put("instance_code", "INSTANCE").put("approval_code", "MEETING")
                .put("status", "APPROVED").put("open_id", "APPLICANT");
        String form = """
                [{"id":"table","value":[[{"id":"line","value":120},
                {"id":"category","value":"住宿费"}]]},{"id":"total","value":120}]
                """;
        approval.put("form", form);
        var document = preview.preview(approval, rule);
        assertEquals("APPLICANT", document.fields().get("applicantId"));
        assertEquals("住宿费", document.lines().getFirst().get("expenseCategory"));

        // Change only the total, leaving the detail amount intact.
        approval.put("form", form.replace("\"total\",\"value\":120", "\"total\",\"value\":119"));
        assertThrows(IllegalArgumentException.class, () -> preview.preview(approval, rule));
    }

    @Test
    void mapsGeneralExpenseFromApprovalControls() throws Exception {
        var rule = json.readTree("""
                {"GENERAL":{"type":"GENERAL","currency":"CNY","fields":{"amount":"total"},
                "detailControlId":"table","lineFields":{"expenseItem":"item","amount":"line",
                "expenseDate":"date","businessPurpose":"purpose"}}}
                """);
        var approval = json.createObjectNode()
                .put("instance_code", "INSTANCE").put("approval_code", "GENERAL")
                .put("status", "APPROVED").put("open_id", "APPLICANT");
        approval.set("form", json.readTree("""
                [{"id":"total","value":1},{"id":"table","value":[[
                  {"id":"item","value":"测试资料费"},{"id":"line","value":1},
                  {"id":"date","value":"2026-12-20T00:00:00+08:00"},{"id":"purpose","value":"模拟报销测试"}
                ]]}]
                """));
        var document = preview.preview(approval, rule);
        assertEquals("GENERAL", document.fields().get("expenseType"));
        var line = document.lines().getFirst();
        assertEquals("测试资料费", line.get("expenseItem"));
        assertEquals("2026-12-20", line.get("expenseDate"));
        assertEquals("模拟报销测试", line.get("businessPurpose"));

        var totalControl = (com.fasterxml.jackson.databind.node.ObjectNode) approval.path("form").get(0);
        var generalRule = (com.fasterxml.jackson.databind.node.ObjectNode) rule.path("GENERAL");
        generalRule.put("totalFromDetails", true);
        var mappings = (com.fasterxml.jackson.databind.node.ObjectNode) generalRule.path("fields");
        mappings.remove("amount");
        mappings.put("expenseReason", "reason");
        ((com.fasterxml.jackson.databind.node.ArrayNode) approval.path("form")).add(
                json.createObjectNode().put("id", "reason").put("value", "测试报销"));
        assertEquals(new java.math.BigDecimal("1"), preview.preview(approval, rule).fields().get("amount"));

        mappings.put("amount", "total");
        totalControl.put("value", 2);
        assertThrows(IllegalArgumentException.class, () -> preview.preview(approval, rule));
    }

    @Test
    void carriesRecognizedNumbersAndRejectsAConflictWithTheForm() {
        var original = new Models.DocumentRequest("INSTANCE", Models.Business.EXPENSE,
                java.util.Map.of("invoiceNumbers", java.util.List.of()));
        var recognized = java.util.Set.of("00001234", "00005678");
        var prepared = RealFinancePreview.withRecognizedInvoices(original, recognized);
        assertEquals(java.util.List.of("00001234", "00005678"), prepared.fields().get("invoiceNumbers"));
        assertEquals(java.util.List.of(), original.fields().get("invoiceNumbers"));
        assertEquals(prepared.fields(), RealFinancePreview.withRecognizedInvoices(prepared, recognized).fields());
        assertThrows(IllegalArgumentException.class,
                () -> RealFinancePreview.withRecognizedInvoices(prepared, java.util.Set.of("00001234")));
    }
}
