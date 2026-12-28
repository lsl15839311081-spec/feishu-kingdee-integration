package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RealFinancePreviewTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RealFinancePreview preview =
            new RealFinancePreview(null, new FinanceService(null), json, "INSTANCE");

    @Test
    void mergesLocalFieldsAndExpenseMappingsWithoutDroppingPackagedDrafts() throws Exception {
        String general = "FAE9A4CA-15C3-4F93-8A7B-237BDFECE694";
        String meeting = "A03BA632-F22F-4788-A211-C75BCF8133CB";
        var api = org.mockito.Mockito.mock(EnterpriseApiClient.class);
        var overrides = json.createObjectNode();
        overrides.putObject(general).putObject("fields").put("expenseReason", "local-reason");
        overrides.putObject(meeting).putObject("kingdeeReadback").putObject("expenseItems")
                .putObject("sourceNameToCode").put("办公费", "OVERRIDE").put("测试项目", "TEST-ITEM");
        org.mockito.Mockito.when(api.config("finance-preview.json")).thenReturn(overrides);
        org.mockito.Mockito.when(api.pointsToKingdeeTestAccount()).thenReturn(true);

        var rules = new RealFinancePreview(api, null, json, "INSTANCE").rules();
        var defaults = json.readTree(java.nio.file.Path.of("examples/finance-preview.example.json").toFile());
        String expenseCodes = "/kingdeeReadback/expenseItems/sourceNameToCode";
        var generalRule = rules.path(general);
        assertEquals("local-reason", generalRule.at("/fields/expenseReason").asText());
        assertEquals(RealFinancePreview.EXPENSE_SAVE, generalRule.at("/kingdeeDraft/path").asText());
        assertEquals(RealFinancePreview.EXPENSE_QUERY_SOURCE, generalRule.at("/kingdeeReadback/documents/path").asText());
        assertEquals(defaults.path(general).at(expenseCodes).size(), generalRule.at(expenseCodes).size());
        var meetingRule = rules.path(meeting);
        var codes = meetingRule.at(expenseCodes);
        assertEquals(defaults.path(meeting).at(expenseCodes).size() + 1, codes.size());
        assertEquals("FYXM0015", codes.path("差旅费").asText());
        assertEquals("OVERRIDE", codes.path("办公费").asText());
        assertEquals("TEST-ITEM", codes.path("测试项目").asText());
        assertEquals("A", meetingRule.at("/kingdeeDraft/draftStatus").asText());
    }

    @Test
    void deliveryUsesVerifiedQueryOnlyInKingdeeTestAndChecksPaymentFields() throws Exception {
        var payment = json.readTree(java.nio.file.Path.of(
                "examples/simulated-approval-samples/payment.json").toFile()).path("details");
        String expense = "FAE9A4CA-15C3-4F93-8A7B-237BDFECE694";
        String query = "/" + expense + "/kingdeeReadback/documents";
        var api = org.mockito.Mockito.mock(EnterpriseApiClient.class);
        org.mockito.Mockito.when(api.config("finance-preview.json")).thenReturn(json.createObjectNode());
        var finance = new RealFinancePreview(api, new FinanceService(null), json, "MOCK-PAYMENT");
        org.junit.jupiter.api.Assertions.assertTrue(finance.rules().at(query).isMissingNode());
        org.mockito.Mockito.when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        var rules = finance.rules();
        assertEquals("/data/trdbizno", rules.at(query + "/inputFields/source").asText());
        assertEquals("/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_query_trd",
                rules.at(query + "/path").asText());
        var mapped = finance.preview(payment, rules);
        assertEquals(Models.Business.PAYMENT, mapped.businessType());
        assertEquals("2026-12-21", mapped.fields().get("paymentDate"));
        assertEquals("货到付款", mapped.fields().get("paymentControl"));
        assertEquals("联调演练", mapped.lines().getFirst().get("paymentReason"));
    }

    @Test
    void mapsCapturedGeneralAndChecksRequiredDateOnLegacyMeetingForm() throws Exception {
        var rules = json.readTree(java.nio.file.Path.of("examples/finance-preview.example.json").toFile());
        for (String tag : java.util.List.of("expense-general", "expense-meeting")) {
            var approval = json.readTree(java.nio.file.Path.of(
                    "examples/real-approval-samples/" + tag + "-real-sample.json").toFile()).path("details");
            var mapper = new RealFinancePreview(null, new FinanceService(null), json,
                    approval.path("instance_code").asText());
            if (tag.equals("expense-meeting")) {
                // The archived meeting form predates the required expense date. Only enrich the in-memory test.
                var failure = assertThrows(IllegalArgumentException.class, () -> mapper.preview(approval, rules));
                assertEquals("Missing configured Feishu control value", failure.getMessage());
                var detailId = rules.path(approval.path("approval_code").asText()).path("detailControlId").asText();
                for (var control : approval.path("form")) {
                    if (detailId.equals(control.path("id").asText())) {
                        ((ArrayNode) control.at("/value/0")).addObject()
                                .put("name", "费用发生日期").put("type", "date").put("value", "2026-12-21");
                    }
                }
            }
            var actual = mapper.preview(approval, rules);
            assertEquals(0, new java.math.BigDecimal(actual.fields().get("amount").toString())
                    .compareTo(java.math.BigDecimal.ONE));
            assertEquals(1, actual.lines().size());
            if (tag.equals("expense-meeting")) {
                assertEquals("2026-12-21", actual.lines().getFirst().get("expenseDate"));
            }
        }
    }
    @Test
    void mapsSimulatedTravelAndPaymentFormsWithoutUsingRealEndpoints() throws Exception {
        var base = java.nio.file.Path.of("examples/simulated-approval-samples");
        var rules = json.readTree(base.resolve("finance-preview.mock.json").toFile());
        for (var tag : java.util.List.of("expense-travel", "payment")) {
            var approval = json.readTree(base.resolve(tag + ".json").toFile()).path("details");
            var mapped = new RealFinancePreview(null, new FinanceService(null), json,
                    approval.path("instance_code").asText()).preview(approval, rules);
            int expected = tag.equals("expense-travel") ? 270 : 1;
            assertEquals(0, new java.math.BigDecimal(mapped.fields().get("amount").toString())
                    .compareTo(java.math.BigDecimal.valueOf(expected)));
            assertEquals(1, mapped.lines().size());
        }
    }
    @Test
    void mapsSimulatedNewPurchaseUsingItsRealControlIds() throws Exception {
        var sample = json.readTree(java.nio.file.Path.of(
                "examples/simulated-approval-samples/purchase-second.json").toFile());
        var approval = new cn.team.integration.business.supply.FeishuProcurementAdapter(json)
                .normalize(sample.path("details"), null);
        var supply = new cn.team.integration.business.supply.SupplyService(null,
                code -> new java.math.BigDecimal("5"));
        var document = supply.procurementRequest(approval);
        var items = (java.util.List<?>) document.fields().get("items");
        assertEquals(1, items.size());
        assertEquals("MOCK-MAT-001", ((java.util.Map<?, ?>) items.getFirst()).get("materialCode"));
        assertEquals(new java.math.BigDecimal("10.00"), document.fields().get("totalAmount"));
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

    @Test
    void readsReceiverControlsByExactName() throws Exception {
        var approval = receiverApproval();
        ((ArrayNode) approval.path("form")).addObject().put("id", "opaque-widget")
                .put("name", "开户银行").put("value", "测试银行");
        var document = preview.preview(approval, receiverRules());
        assertEquals("转账", document.fields().get("payType"));
        assertEquals("测试银行", document.fields().get("bankName"));
        assertEquals(1, document.fields().get("amount"));
    }

    @Test
    void rejectsDuplicateNamesEvenWhenOneReceiverValueIsEmpty() throws Exception {
        var approval = receiverApproval();
        ((ArrayNode) approval.path("form")).addObject().put("id", "other-widget")
                .put("name", "支付方式").putNull("value");
        var rules = receiverRules();
        var error = assertThrows(IllegalArgumentException.class, () -> preview.preview(approval, rules));
        assertEquals("Duplicate Feishu control", error.getMessage());
    }

    @Test
    void skipsMissingAndEmptyReceiverFieldsWithoutRelaxingRequiredControls() throws Exception {
        var approval = receiverApproval();
        var form = (ArrayNode) approval.path("form");
        form.addObject().put("name", "开户银行").put("value", " ");
        form.addObject().put("name", "银行账号").putObject("value").put("number", "000123");
        var rules = receiverRules();
        ((ObjectNode) rules.path("GENERAL")).putObject("receiverValuePointers").put("bankAccount", "/number");
        var document = preview.preview(approval, rules);
        assertEquals("转账", document.fields().get("payType"));
        assertEquals("000123", document.fields().get("bankAccount"));
        assertFalse(document.fields().containsKey("payee"));
        assertFalse(document.fields().containsKey("bankName"));

        form.remove(0);
        var error = assertThrows(IllegalArgumentException.class, () -> preview.preview(approval, rules));
        assertEquals("Missing configured Feishu control value", error.getMessage());
    }

    @Test
    void leavesDocumentUnchangedWhenReceiverFieldsAreNotConfigured() throws Exception {
        var approval = receiverApproval();
        var rules = receiverRules();
        ((ObjectNode) rules.path("GENERAL")).remove("receiverFields");
        var document = preview.preview(approval, rules);
        ((ArrayNode) approval.path("form")).remove(2);
        assertEquals(preview.preview(approval, rules), document);
        assertFalse(document.fields().containsKey("payType"));
    }

    private ObjectNode receiverApproval() throws Exception {
        return (ObjectNode) json.readTree("""
                {"instance_code":"INSTANCE","status":"APPROVED","approval_code":"GENERAL","open_id":"APPLICANT",
                 "form":[{"id":"total","name":"总金额","value":1},
                 {"id":"table","value":[[{"id":"item","value":"办公费"},{"id":"amount","value":1}]]},
                 {"id":"opaque-pay-type","name":"支付方式","value":"转账"}]}
                """);
    }

    private ObjectNode receiverRules() throws Exception {
        var rules = (ObjectNode) json.readTree("""
                {"GENERAL":{"type":"GENERAL","currency":"CNY","fields":{"amount":"name:总金额"},
                 "detailControlId":"table","lineFields":{"expenseItem":"item","amount":"amount"}}}
                """);
        var packaged = json.readTree(java.nio.file.Path.of("examples/finance-preview.example.json").toFile());
        ((ObjectNode) rules.path("GENERAL")).set("receiverFields",
                packaged.at("/FAE9A4CA-15C3-4F93-8A7B-237BDFECE694/receiverFields"));
        return rules;
    }
}
