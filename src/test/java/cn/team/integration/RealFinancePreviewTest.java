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
    void mapsBothCapturedFinanceApprovalForms() throws Exception {
        var rules = json.readTree(java.nio.file.Path.of("examples/finance-preview.example.json").toFile());
        for (String tag : java.util.List.of("expense-general", "expense-meeting")) {
            var approval = json.readTree(java.nio.file.Path.of(
                    "examples/real-approval-samples/" + tag + "-real-sample.json").toFile()).path("details");
            var actual = new RealFinancePreview(null, new FinanceService(null), json,
                    approval.path("instance_code").asText()).preview(approval, rules);
            assertEquals(0, new java.math.BigDecimal(actual.fields().get("amount").toString())
                    .compareTo(java.math.BigDecimal.ONE));
            assertEquals(1, actual.lines().size());
        }
    }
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
}
