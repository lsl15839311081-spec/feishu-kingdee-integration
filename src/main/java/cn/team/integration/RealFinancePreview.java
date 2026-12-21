package cn.team.integration;

import cn.team.integration.business.finance.FinanceInvoiceOcr;
import cn.team.integration.business.finance.FinanceService;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Opt-in, read-only validation of a finance approval against test mapping rules. */
@Component
@ConditionalOnProperty(name = {"integration.real-test.enabled", "integration.real-test.finance-preview"},
        havingValue = "true")
class RealFinancePreview implements ApplicationRunner {
    private final EnterpriseApiClient api;
    private final FinanceService finance;
    private final ObjectMapper json;
    private final String instanceId;
    @Value("${integration.real-test.finance-ocr-executable:}")
    private String ocrExecutable;

    RealFinancePreview(EnterpriseApiClient api, FinanceService finance, ObjectMapper json,
                       @Value("${integration.real-test.finance-instance:}") String instanceId) {
        this.api = api;
        this.finance = finance;
        this.json = json;
        this.instanceId = instanceId;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("Configure integration.real-test.finance-instance");
        }
        JsonNode rules = api.config("finance-preview.json");
        if (!rules.isObject() || rules.isEmpty()) {
            throw new IllegalArgumentException("Configure finance-preview.json");
        }
        JsonNode approval = api.readApproval(instanceId);
        var document = preview(approval, rules);
        JsonNode rule = rules.path(approval.path("approval_code").asText());
        if (rule.has("kingdeeReadback")) {
            verifyKingdeeLookups(document, rule.path("kingdeeReadback"));
        }
        if (rule.has("invoiceAttachmentControlIds")) {
            var links = FinanceApprovalAttachments.links(form(approval),
                    stringSet(rule.path("invoiceAttachmentControlIds")),
                    stringSet(rule.path("invoiceAttachmentHosts")));
            if (links.isEmpty()) {
                throw new IllegalArgumentException("No attachments found in configured invoice controls");
            }
            var invoiceNumbers = new HashSet<String>();
            for (var link : links) {
                if (ocrExecutable.isBlank()) {
                    FinanceApprovalAttachments.download(link, OutputStream.nullOutputStream());
                    continue;
                }
                Path image = Files.createTempFile("finance-invoice-", ".img");
                try {
                    try (var output = Files.newOutputStream(image)) {
                        FinanceApprovalAttachments.download(link, output);
                    }
                    String number = FinanceInvoiceOcr.recognizeImage(image, Path.of(ocrExecutable));
                    if (!invoiceNumbers.add(number)) {
                        throw new IllegalArgumentException("Duplicate invoice number in this approval");
                    }
                } finally {
                    Files.deleteIfExists(image);
                }
            }
            if (!ocrExecutable.isBlank()) {
                LoggerFactory.getLogger(RealFinancePreview.class).info(
                        "Finance invoice recognition passed: files={}", invoiceNumbers.size());
            }
            LoggerFactory.getLogger(RealFinancePreview.class).info(
                    "Finance invoice attachment download passed: files={}", links.size());
        }
        LoggerFactory.getLogger(RealFinancePreview.class).info(
                "Finance preview passed: business={}, expenseType={}, lines={}",
                document.businessType(), document.fields().get("expenseType"), document.lines().size());
    }

    private void verifyKingdeeLookups(Models.DocumentRequest document, JsonNode config) throws Exception {
        var queries = new RealFinanceKingdeeQueries(api, json);
        if (config.has("expenseItems")) {
            var names = new java.util.LinkedHashSet<String>();
            for (var line : document.lines()) {
                Object name = line.getOrDefault("expenseCategory", line.get("expenseItem"));
                if (name instanceof String text && !text.isBlank()) {
                    names.add(text);
                }
            }
            if (names.isEmpty()) {
                throw new IllegalArgumentException("No mapped expense names for Kingdee lookup");
            }
            for (String name : names) {
                queries.findCode(config.path("expenseItems"), name)
                        .orElseThrow(() -> new IllegalStateException("Expense item not found in Kingdee"));
            }
        }
        if (config.has("payees")) {
            String name = config.path("testPayeeName").asText();
            queries.findCode(config.path("payees"), name)
                    .orElseThrow(() -> new IllegalStateException("Test payee not found in Kingdee"));
        }
        if (config.has("documents")) {
            var rows = queries.query(config.path("documents"),
                    Map.of("source", json.getNodeFactory().textNode(document.instanceId())));
            if (rows.size() > 1) {
                throw new IllegalStateException("Multiple Kingdee documents match this approval");
            }
            if (!rows.isEmpty()) {
                var contract = config.path("documents");
                var row = rows.get(0);
                String source = row.at(contract.path("sourcePointer").asText()).asText();
                String status = row.at(contract.path("statusPointer").asText()).asText();
                if (!document.instanceId().equals(source) || status.isBlank()) {
                    throw new IllegalStateException("Kingdee document source or status could not be verified");
                }
            }
            LoggerFactory.getLogger(RealFinancePreview.class).info(
                    "Finance Kingdee document lookup passed: matchingRows={}", rows.size());
        }
    }

    Models.DocumentRequest preview(JsonNode approval, JsonNode rules) throws Exception {
        if (!instanceId.equals(approval.path("instance_code").asText())
                || !"APPROVED".equals(approval.path("status").asText())) {
            throw new IllegalArgumentException("Expected the requested approved Feishu instance");
        }
        JsonNode rule = rules.path(approval.path("approval_code").asText());
        String type = rule.path("type").asText();
        Models.Business business = switch (type) {
            case "PAYMENT" -> Models.Business.PAYMENT;
            case "TRAVEL", "GENERAL", "MEETING_TRAINING" -> Models.Business.EXPENSE;
            default -> throw new IllegalArgumentException("No finance mapping for this approval template");
        };
        String applicant = approval.path("user_id").asText("");
        if (applicant.isBlank()) {
            applicant = approval.path("open_id").asText("");
        }
        if (applicant.isBlank()) {
            throw new IllegalArgumentException("Missing Feishu applicant");
        }
        JsonNode form = form(approval);
        var fields = values(form, rule.path("fields"));
        if (business == Models.Business.EXPENSE) {
            fields.put("expenseType", type);
            if (rule.hasNonNull("currency")) {
                fields.putIfAbsent("currency", rule.path("currency").asText());
            }
        }
        JsonNode included = rule.path("includedTravelExtras");
        if (!included.isMissingNode()) {
            fields.put("includedTravelExtras", json.convertValue(included, Object.class));
        }
        JsonNode details = control(form, rule.path("detailControlId").asText());
        if (!details.isArray() || details.isEmpty()) {
            throw new IllegalArgumentException("Expected finance detail rows");
        }
        var lines = new ArrayList<Map<String, Object>>();
        for (JsonNode row : details) {
            lines.add(values(row, rule.path("lineFields")));
        }
        if (rule.path("deriveAmountFromLines").asBoolean(false) && !fields.containsKey("amount")) {
            BigDecimal total = BigDecimal.ZERO;
            for (Map<String, Object> line : lines) {
                if (!(line.get("amount") instanceof Number amount)) {
                    throw new IllegalArgumentException("Expected numeric finance detail amount");
                }
                total = total.add(new BigDecimal(amount.toString()));
            }
            fields.put("amount", total);
        }
        fields.put("details", lines);
        return finance.mapDocument(new Models.Approval(instanceId, business,
                Models.ApprovalStatus.APPROVED, applicant, fields));
    }

    private JsonNode form(JsonNode approval) throws Exception {
        JsonNode form = approval.path("form");
        if (form.isTextual()) {
            try {
                form = json.readTree(form.textValue());
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalArgumentException("Invalid Feishu form JSON");
            }
        }
        return form;
    }

    private static java.util.Set<String> stringSet(JsonNode array) {
        if (!array.isArray() || array.isEmpty()) {
            throw new IllegalArgumentException("Expected a nonempty attachment configuration array");
        }
        var values = new java.util.HashSet<String>();
        for (JsonNode value : array) {
            if (!value.isTextual() || value.asText().isBlank()) {
                throw new IllegalArgumentException("Invalid attachment configuration value");
            }
            values.add(value.asText());
        }
        return values;
    }

    private Map<String, Object> values(JsonNode controls, JsonNode mapping) {
        if (!mapping.isObject() || mapping.isEmpty()) {
            throw new IllegalArgumentException("Missing finance control mapping");
        }
        var fields = new LinkedHashMap<String, Object>();
        mapping.fields().forEachRemaining(field -> {
            JsonNode value = control(controls, field.getValue().asText());
            fields.put(field.getKey(), json.convertValue(value, Object.class));
        });
        return fields;
    }

    private JsonNode control(JsonNode controls, String id) {
        if (controls == null || !controls.isArray() || id.isBlank()) {
            throw new IllegalArgumentException("Expected Feishu controls and a configured control ID");
        }
        JsonNode value = null;
        for (JsonNode control : controls) {
            if (id.equals(control.path("id").asText())) {
                if (value != null) {
                    throw new IllegalArgumentException("Duplicate Feishu control");
                }
                value = control.path("value");
            }
        }
        if (value == null || value.isMissingNode() || value.isNull()) {
            throw new IllegalArgumentException("Missing configured Feishu control value");
        }
        return value;
    }
}
