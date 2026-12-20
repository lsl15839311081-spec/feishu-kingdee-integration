package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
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
        if (rule.has("invoiceAttachmentControlIds")) {
            var links = FinanceApprovalAttachments.links(form(approval),
                    stringSet(rule.path("invoiceAttachmentControlIds")),
                    stringSet(rule.path("invoiceAttachmentHosts")));
            if (links.isEmpty()) {
                throw new IllegalArgumentException("No attachments found in configured invoice controls");
            }
            for (var link : links) {
                FinanceApprovalAttachments.verifyDownload(link);
            }
            LoggerFactory.getLogger(RealFinancePreview.class).info(
                    "Finance invoice attachment download passed: files={}", links.size());
        }
        LoggerFactory.getLogger(RealFinancePreview.class).info(
                "Finance preview passed: business={}, expenseType={}, lines={}",
                document.businessType(), document.fields().get("expenseType"), document.lines().size());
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
