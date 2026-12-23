package cn.team.integration;

import cn.team.integration.business.finance.FinanceInvoiceOcr;
import cn.team.integration.business.finance.FinanceService;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Validation and opt-in draft saving for test finance approvals. */
@Component
@ConditionalOnProperty(name = {"integration.real-test.enabled", "integration.real-test.finance-preview"},
        havingValue = "true")
class RealFinancePreview implements ApplicationRunner {
    private static final String EXPENSE_API = "/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_";
    static final String EXPENSE_SAVE = EXPENSE_API + "save";
    static final String EXPENSE_QUERY_SOURCE = EXPENSE_API + "query_trd";
    private static final String EXPENSE_QUERY_NUMBER = EXPENSE_API + "query";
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
        JsonNode rules = rules();
        var approval = api.readApproval(instanceId);
        String code = approval.path("approval_code").asText();
        if (RealPaymentKingdee.TEST_APPROVAL_CODE.equals(code)
                || "PAYMENT".equals(rules.path(code).path("type").asText())) {
            var paymentRules = rules;
            var paymentRule = paymentRules.path(code);
            var document = preview(approval, paymentRules);
            if (document.businessType() != Models.Business.PAYMENT) {
                throw new IllegalArgumentException("Expected a payment approval rule");
            }
            var payment = new RealPaymentKingdee(api, json);
            if (List.of("true").equals(args.getOptionValues("integration.real-test.finance-save-draft"))) {
                payment.saveDraft(document, paymentRule);
            } else {
                LoggerFactory.getLogger(RealFinancePreview.class).info("Payment validation: {}",
                        payment.check(document, paymentRule).get("state"));
            }
            return;
        }
        if (!rules.isObject() || rules.isEmpty()) {
            throw new IllegalArgumentException("Configure finance-preview.json");
        }
        process(approval, rules, ocrExecutable,
                List.of("true").equals(args.getOptionValues("integration.real-test.finance-save-draft")));
    }

    void saveCapturedExpense(JsonNode approval, String ocrExecutable) throws Exception {
        if (!"APPROVED".equals(approval.path("status").asText())) return;
        var rules = rules();
        var rule = rules.path(approval.path("approval_code").asText());
        if (!"MEETING_TRAINING".equals(rule.path("type").asText())
                || !instanceId.equals(rule.path("kingdeeDraft").path("allowedInstance").asText())) {
            return;
        }
        if (!api.pointsToKingdeeTestAccount()) {
            throw new IllegalStateException("Finance draft saving requires the Kingdee test account");
        }
        process(approval, rules, ocrExecutable, true);
    }

    private void process(JsonNode approval, JsonNode rules, String ocrExecutable, boolean saveDraft) throws Exception {
        var document = preview(approval, rules);
        JsonNode rule = rules.path(approval.path("approval_code").asText());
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
                document = withRecognizedInvoices(document, invoiceNumbers);
                LoggerFactory.getLogger(RealFinancePreview.class).info(
                        "Finance invoice recognition passed: files={}", invoiceNumbers.size());
            }
            LoggerFactory.getLogger(RealFinancePreview.class).info(
                    "Finance invoice attachment download passed: files={}", links.size());
        }
        if (rule.has("kingdeeReadback")) {
            document = verifyKingdeeLookups(document, rule.path("kingdeeReadback"));
        }
        if (saveDraft) {
            saveTestDraft(document, rule);
        }
        LoggerFactory.getLogger(RealFinancePreview.class).info(
                "Finance preview passed: business={}, expenseType={}, lines={}",
                document.businessType(), document.fields().get("expenseType"), document.lines().size());
    }

    JsonNode rules() throws Exception {
        try (var input = new ClassPathResource("finance-preview.example.json").getInputStream()) {
            var rules = (ObjectNode) json.readTree(input);
            var configured = api.config("finance-preview.json");
            if (!(configured instanceof ObjectNode overrides)) {
                throw new IllegalArgumentException("Expected finance-preview.json to contain template rules");
            }
            overrides.fields().forEachRemaining(entry -> {
                JsonNode original = rules.path(entry.getKey());
                if ("PAYMENT".equals(original.path("type").asText())
                        && entry.getValue() instanceof ObjectNode override
                        && "PAYMENT".equals(override.path("type").asText("PAYMENT"))) {
                    var merged = ((ObjectNode) original).deepCopy();
                    merged.setAll(override);
                    for (String key : List.of("fields", "lineFields")) {
                        if (override.path(key) instanceof ObjectNode controls) {
                            merged.set(key, ((ObjectNode) original.path(key)).deepCopy().setAll(controls));
                        }
                    }
                    rules.set(entry.getKey(), merged);
                } else {
                    rules.set(entry.getKey(), entry.getValue());
                }
            });
            if (api.pointsToKingdeeTestAccount()) {
                addVerifiedExpenseQuery(rules);
            }
            return rules;
        }
    }

    private void addVerifiedExpenseQuery(ObjectNode rules) throws Exception {
        var query = expenseQuery(EXPENSE_QUERY_SOURCE, "source", "trdbizno");
        for (String code : List.of("A03BA632-F22F-4788-A211-C75BCF8133CB",
                "FAE9A4CA-15C3-4F93-8A7B-237BDFECE694")) {
            if (rules.path(code) instanceof ObjectNode rule
                    && (!rule.has("kingdeeReadback") || rule.path("kingdeeReadback").isObject())) {
                var readback = rule.withObjectProperty("kingdeeReadback");
                String path = readback.path("documents").path("path").asText();
                if (!readback.has("documents") || path.endsWith("/b_finance_test_bill_query")) {
                    readback.set("documents", query);
                }
                if (rule.path("kingdeeDraft") instanceof ObjectNode draft) {
                    draft.put("path", EXPENSE_SAVE).put("sourcePointer", "/data/trdbizno");
                }
            }
        }
    }

    private ObjectNode expenseQuery(String path, String input, String parameter) {
        var contract = json.createObjectNode().put("path", path).put("completeExactQuery", true)
                .put("rowsPointer", "/data/rows").put("totalCountPointer", "/data/totalCount")
                .put("sourcePointer", "/trdbizno").put("numberPointer", "/billno")
                .put("statusPointer", "/billstatus").put("amountPointer", "/reimburseamount");
        contract.putObject("request").put("pageSize", 10).put("pageNo", 1).putObject("data").put(parameter, "");
        contract.putObject("inputFields").put(input, "/data/" + parameter);
        return contract;
    }

    private void saveTestDraft(Models.DocumentRequest document, JsonNode rule) throws Exception {
        JsonNode config = rule.path("kingdeeDraft");
        if (!api.pointsToKingdeeTestAccount() || !document.instanceId().equals(config.path("allowedInstance").asText())
                || !"MEETING_TRAINING".equals(document.fields().get("expenseType"))) {
            throw new IllegalStateException("Draft saving requires the configured meeting approval and Kingdee test account");
        }
        var amount = new BigDecimal(document.fields().get("amount").toString());
        if (!"CNY".equals(document.fields().get("currency"))
                || !rule.path("kingdeeReadback").has("expenseItems")
                || document.lines().stream().anyMatch(line -> !(line.get("expenseItemCode") instanceof String code)
                    || code.isBlank())) {
            throw new IllegalStateException("Draft saving requires a CNY test approval and verified expense items");
        }
        if (config.path("draftStatus").asText().isBlank()) {
            throw new IllegalArgumentException("Missing verified Kingdee draft status");
        }
        var lookup = rule.path("kingdeeReadback").path("documents");
        boolean verifiedApi = EXPENSE_SAVE.equals(config.path("path").asText());
        String source = expenseSource(document, lookup);
        var payload = verifiedApi ? RealFinanceDraftPayload.expense(document, source, config, json)
                : RealFinanceDraftPayload.build(document, config, json);
        var documents = new RealFinanceKingdeeDocuments(api, json);
        var result = documents.saveDraft(source, amount, lookup, config, payload);
        if (result.outcome() == RealFinanceKingdeeDocuments.Outcome.UNCONFIRMED) {
            throw new IllegalStateException("Kingdee draft result is unconfirmed; verify before retrying");
        }
        var saved = result.document();
        if (verifiedApi && result.outcome() == RealFinanceKingdeeDocuments.Outcome.VERIFIED_AFTER_SAVE) {
            var byNumber = expenseQuery(EXPENSE_QUERY_NUMBER, "billNumber", "billno");
            saved = documents.findByNumber(source, amount, byNumber, saved.number())
                    .orElseThrow(() -> new IllegalStateException("Kingdee draft was not found by bill number"));
        }
        if (!config.path("draftStatus").asText().equals(saved.status())) {
            throw new IllegalStateException("Kingdee returned a status other than the configured draft status");
        }
        LoggerFactory.getLogger(RealFinancePreview.class).info("Finance test draft result: {}",
                result.outcome());
    }

    static String expenseSource(Models.DocumentRequest document, JsonNode lookup) {
        if (EXPENSE_QUERY_SOURCE.equals(lookup.path("path").asText())) {
            return document.fields().getOrDefault("approvalSerialNo", document.instanceId()).toString();
        }
        return document.instanceId();
    }

    static Models.DocumentRequest withRecognizedInvoices(Models.DocumentRequest document, Set<String> recognized) {
        if (!(document.fields().get("invoiceNumbers") instanceof List<?> declared)) {
            throw new IllegalArgumentException("Missing normalized invoice numbers");
        }
        if (!declared.isEmpty() && !Set.copyOf(declared).equals(recognized)) {
            throw new IllegalArgumentException("Recognized invoice numbers differ from the approval");
        }
        var fields = new LinkedHashMap<>(document.fields());
        fields.put("invoiceNumbers", recognized.stream().sorted().toList());
        return new Models.DocumentRequest(document.instanceId(), document.businessType(),
                fields, document.target(), document.lines());
    }

    Models.DocumentRequest verifyKingdeeLookups(Models.DocumentRequest document, JsonNode config) throws Exception {
        var queries = new RealFinanceKingdeeQueries(api, json);
        if (config.has("expenseItems")) {
            document = resolveExpenseItems(document, config.path("expenseItems"), queries);
        }
        if (config.has("payees")) {
            String name = config.path("testPayeeName").asText();
            queries.findCode(config.path("payees"), name)
                    .orElseThrow(() -> new IllegalStateException("Test payee not found in Kingdee"));
        }
        if (config.has("invoiceHistory")) {
            if (!(document.fields().get("invoiceNumbers") instanceof List<?> numbers) || numbers.isEmpty()) {
                throw new IllegalStateException("Invoice history verification requires invoice numbers");
            }
            for (Object value : numbers) {
                if (!(value instanceof String number)) {
                    throw new IllegalStateException("Expected a normalized invoice number");
                }
                queries.checkInvoiceHistory(config.path("invoiceHistory"), document.instanceId(), number);
            }
        }
        if (config.has("documents")) {
            var amount = new java.math.BigDecimal(document.fields().get("amount").toString());
            var lookup = config.path("documents");
            var existing = new RealFinanceKingdeeDocuments(api, json)
                    .find(expenseSource(document, lookup), amount, lookup);
            LoggerFactory.getLogger(RealFinancePreview.class).info(
                    "Finance Kingdee document lookup passed: found={}", existing.isPresent());
        }
        return document;
    }

    private Models.DocumentRequest resolveExpenseItems(Models.DocumentRequest document, JsonNode contract,
                                                        RealFinanceKingdeeQueries queries) throws Exception {
        if (document.lines().isEmpty()) {
            throw new IllegalArgumentException("No mapped expense names for Kingdee lookup");
        }
        JsonNode mappings = contract.path("sourceNameToCode");
        if ((!mappings.isMissingNode() && !mappings.isObject()) || (mappings.isObject() && mappings.isEmpty())) {
            throw new IllegalArgumentException("Expected a nonempty source name to expense code mapping");
        }
        var resolved = new LinkedHashMap<String, String>();
        var lines = new ArrayList<Map<String, Object>>();
        for (var line : document.lines()) {
            Object name = line.getOrDefault("expenseCategory", line.get("expenseItem"));
            if (!(name instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException("Finance detail is missing its expense name");
            }
            String code = resolved.get(text);
            if (code == null) {
                if (mappings.isObject()) {
                    JsonNode mapped = mappings.path(text);
                    if (!mapped.isTextual() || mapped.asText().isBlank()) {
                        throw new IllegalArgumentException("No approved Kingdee expense code for the source expense name");
                    }
                    code = queries.findCode(contract, "code", mapped.asText())
                            .orElseThrow(() -> new IllegalStateException("Mapped expense code not found in Kingdee"));
                } else {
                    code = queries.findCode(contract, text)
                            .orElseThrow(() -> new IllegalStateException("Expense item not found in Kingdee"));
                }
                resolved.put(text, code);
            }
            Object providedCode = line.get("expenseItemCode");
            if (providedCode != null && !code.equals(providedCode)) {
                throw new IllegalStateException("Finance detail expense code conflicts with Kingdee lookup");
            }
            var enriched = new LinkedHashMap<>(line);
            enriched.put("expenseItemCode", code);
            lines.add(enriched);
        }
        LoggerFactory.getLogger(RealFinancePreview.class).info(
                "Finance Kingdee expense lookup passed: distinctItems={}", resolved.size());
        return new Models.DocumentRequest(document.instanceId(), document.businessType(), document.fields(),
                document.target(), lines);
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
        var fields = values(form, rule.path("fields"),
                business == Models.Business.PAYMENT ? rule.path("fieldValuePointers") : null);
        if (business == Models.Business.EXPENSE) {
            fields.put("expenseType", type);
            if (rule.hasNonNull("currency")) {
                fields.putIfAbsent("currency", rule.path("currency").asText());
            }
        }
        if (business == Models.Business.PAYMENT && rule.hasNonNull("currency")) {
            fields.putIfAbsent("currency", rule.path("currency").asText());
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
            lines.add(values(row, rule.path("lineFields"),
                    business == Models.Business.PAYMENT ? rule.path("lineValuePointers") : null));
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
        if ("GENERAL".equals(type) && rule.path("totalFromDetails").asBoolean(false)
                && !fields.containsKey("amount")) {
            java.math.BigDecimal total = java.math.BigDecimal.ZERO;
            for (var line : lines) {
                Object amount = line.get("amount");
                if (!(amount instanceof Number)) {
                    throw new IllegalArgumentException("Expected a numeric Feishu expense amount");
                }
                total = total.add(new java.math.BigDecimal(amount.toString()));
            }
            fields.put("amount", total);
        }
        var document = finance.mapDocument(new Models.Approval(instanceId, business,
                Models.ApprovalStatus.APPROVED, applicant, fields));
        String serial = approval.path("serial_number").asText("");
        if (business == Models.Business.EXPENSE && !serial.isBlank()) {
            var mapped = new LinkedHashMap<>(document.fields());
            mapped.put("approvalSerialNo", serial);
            return new Models.DocumentRequest(instanceId, business, mapped, document.target(), document.lines());
        }
        return document;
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

    private Map<String, Object> values(JsonNode controls, JsonNode mapping, JsonNode valuePointers) {
        if (!mapping.isObject() || mapping.isEmpty()) {
            throw new IllegalArgumentException("Missing finance control mapping");
        }
        var fields = new LinkedHashMap<String, Object>();
        mapping.fields().forEachRemaining(field -> {
            JsonNode value = control(controls, field.getValue().asText());
            if (valuePointers != null && valuePointers.has(field.getKey())) {
                String pointer = valuePointers.path(field.getKey()).asText();
                if (!pointer.startsWith("/") || (value = value.at(pointer)).isMissingNode() || value.isNull()) {
                    throw new IllegalArgumentException("Missing configured payment value: " + field.getKey());
                }
            }
            Object normalized = json.convertValue(value, Object.class);
            if (("expenseDate".equals(field.getKey()) || "paymentDate".equals(field.getKey()))
                    && value.isTextual() && value.asText().contains("T")) {
                normalized = java.time.OffsetDateTime.parse(value.asText()).toLocalDate().toString();
            }
            fields.put(field.getKey(), normalized);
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
