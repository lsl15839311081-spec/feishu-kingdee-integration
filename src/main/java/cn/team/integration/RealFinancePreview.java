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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.core.io.ClassPathResource;

/** Opt-in, read-only validation of a finance approval against test mapping rules. */
@Component
@ConditionalOnProperty(name = {"integration.real-test.enabled", "integration.real-test.finance-preview"},
        havingValue = "true")
class RealFinancePreview implements ApplicationRunner {
    private static final String EXPENSE_API = "/v2/bo13/em/er_dailyreimbursebill/b_finance_test_bill_";
    static final String EXPENSE_SAVE = EXPENSE_API + "save";
    static final String TRAVEL_SAVE = "/v2/bo13/em/er_tripreimbursebill/b_finance_test_trip_save";
    static final String TRAVEL_QUERY_SOURCE =
            "/v2/bo13/em/er_tripreimbursebill/b_finance_test_trip_query_trd";
    private static final List<String> TRAVEL_HEADER_AMOUNTS =
            List.of("mealAllowance", "localTransportAllowance", "additionalExpenseAmount");
    private static final List<String> TRAVEL_DETAIL_AMOUNTS = List.of("transportAmount", "lodgingAmount", "otherAmount");
    private static final List<String> DATE_FIELDS =
            List.of("expenseDate", "paymentDate", "departureDate", "arrivalDate");
    static final String EXPENSE_QUERY_SOURCE = EXPENSE_API + "query_trd";
    private static final String EXPENSE_QUERY_NUMBER = EXPENSE_API + "query";
    private final EnterpriseApiClient api;
    private final FinanceService finance;
    private final ObjectMapper json;
    private final String instanceId;
    @Value("${integration.real-test.finance-ocr-executable:}")
    private String ocrExecutable = "";
    @Autowired
    private RealApprovalCapture capture;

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
        if (!rules.isObject() || rules.isEmpty()) {
            throw new IllegalArgumentException("Configure finance-preview.json");
        }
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
        if (List.of("true").equals(args.getOptionValues("integration.real-test.finance-save-draft"))) {
            LoggerFactory.getLogger(RealFinancePreview.class).info("Finance test draft result: {}", capture.pushExpense(approval, true));
            return;
        }
        prepare(approval, rules);
    }
    enum PushState {
        PENDING, KINGDEE_TEST_ACCOUNT_REQUIRED, MAPPING_PENDING, INVALID_FIELDS, MATCHED, NO_DOCUMENT, AMOUNT_MISMATCH,
        PUSHED_ALREADY, PUSHED_CREATED, INVOICE_DUPLICATE, INVOICE_UNREADABLE, INVOICE_SKIPPED,
        PUSH_FAILED, BUDGET_INSUFFICIENT
    }

    record PushResult(PushState state, String documentNo, String errorType, PushState invoiceStatus) {
        PushResult(PushState state) {
            this(state, null, null);
        }

        PushResult(PushState state, String documentNo, String errorType) {
            this(state, documentNo, errorType, null);
        }

        Map<String, String> response() {
            var values = new LinkedHashMap<String, String>();
            values.put("state", state.name());
            if (documentNo != null) values.put("documentNo", documentNo);
            if (errorType != null) values.put("errorType", errorType);
            if (invoiceStatus != null) values.put("invoiceStatus", invoiceStatus.name());
            return values;
        }
    }

    @FunctionalInterface
    interface InvoiceCheck {
        PushResult verify() throws Exception;
    }

    PushResult checkExpense(Models.DocumentRequest document, JsonNode rule, boolean push, InvoiceCheck invoiceCheck)
            throws Exception {
        if (!api.pointsToKingdeeTestAccount()) return new PushResult(PushState.KINGDEE_TEST_ACCOUNT_REQUIRED);
        var readback = rule.path("kingdeeReadback");
        var lookup = readback.path("documents");
        if (!lookup.isObject()) return new PushResult(PushState.PENDING);
        try {
            var documents = new RealFinanceKingdeeDocuments(api, json);
            var amount = new BigDecimal(document.fields().get("amount").toString());
            var existing = documents.find(expenseSource(document, lookup), amount, lookup);
            if (existing.isPresent()) {
                return new PushResult(push ? PushState.PUSHED_ALREADY : PushState.MATCHED,
                        existing.get().number(), null);
            }
            if (!push) return new PushResult(PushState.NO_DOCUMENT);
            if (!rule.path("kingdeeDraft").isObject()) return new PushResult(PushState.PENDING);
            var invoice = invoiceCheck.verify();
            boolean skipped = invoice != null && invoice.state() == PushState.INVOICE_SKIPPED;
            if (invoice != null && !skipped) return invoice;
            if (!TRAVEL_SAVE.equals(rule.path("kingdeeDraft").path("path").asText())) {
                document = resolveExpenseItems(document, readback.path("expenseItems").path("sourceNameToCode"));
            }
            var result = saveTestDraft(document, rule);
            if (result.outcome() == RealFinanceKingdeeDocuments.Outcome.UNCONFIRMED) {
                return new PushResult(PushState.PUSH_FAILED, null, result.errorType());
            }
            return new PushResult(PushState.PUSHED_CREATED, result.document().number(), null,
                    skipped ? PushState.INVOICE_SKIPPED : null);
        } catch (RealFinanceKingdeeDocuments.AmountMismatch mismatch) {
            return new PushResult(PushState.AMOUNT_MISMATCH);
        } catch (Exception failure) {
            if (!push) throw failure;
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            LoggerFactory.getLogger(RealFinancePreview.class).warn("Finance push failed: {}", failure.getMessage(), failure);
            return new PushResult(PushState.PUSH_FAILED, null, failureType(failure));
        }
    }

    static String failureType(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        String text = failure.getClass().getSimpleName() + ": " + message.replaceAll("\\s+", " ").strip();
        return text.length() <= 120 ? text : text.substring(0, 120);
    }

    Models.DocumentRequest prepare(JsonNode approval, JsonNode rules) throws Exception {
        var document = preview(approval, rules);
        JsonNode rule = rules.path(approval.path("approval_code").asText());
        if (rule.has("invoiceAttachmentControlIds")) {
            var links = invoiceLinks(approval, rule);
            if (links.isEmpty()) {
                throw new IllegalArgumentException("No attachments found in configured invoice controls");
            }
            if (ocrExecutable.isBlank()) {
                for (var link : links) {
                    FinanceApprovalAttachments.download(link, OutputStream.nullOutputStream());
                }
            } else {
                var invoiceNumbers = recognizeInvoices(links, ocrExecutable);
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
        return document;
    }

    void setOcrExecutable(String executable) {
        this.ocrExecutable = executable;
    }

    List<String> invoiceNumbers(JsonNode approval, JsonNode rule, String executable) throws Exception {
        if (executable != null && !executable.isBlank() && rule.has("invoiceAttachmentControlIds")) {
            var links = invoiceLinks(approval, rule);
            if (!links.isEmpty()) return List.copyOf(recognizeInvoices(links, executable));
        }
        return FinanceApprovalAttachments.textNumbers(form(approval), rule.path("invoiceNumberControlIds"));
    }

    boolean hasInvoiceAttachments(JsonNode approval, JsonNode rule) throws Exception {
        return rule.has("invoiceAttachmentControlIds") && FinanceApprovalAttachments.hasValues(
                form(approval), stringSet(rule.path("invoiceAttachmentControlIds")));
    }

    private List<java.net.URI> invoiceLinks(JsonNode approval, JsonNode rule) throws Exception {
        return FinanceApprovalAttachments.links(form(approval),
                stringSet(rule.path("invoiceAttachmentControlIds")), stringSet(rule.path("invoiceAttachmentHosts")));
    }

    private static Set<String> recognizeInvoices(List<java.net.URI> links, String executable) throws Exception {
        var numbers = new HashSet<String>();
        for (var link : links) {
            Path image = Files.createTempFile("finance-invoice-", ".img");
            try {
                try (var output = Files.newOutputStream(image)) {
                    FinanceApprovalAttachments.download(link, output);
                }
                String number = FinanceInvoiceOcr.recognizeImage(image, Path.of(executable));
                if (!numbers.add(number)) throw new RealFinanceKingdeeQueries.DuplicateInvoice();
            } finally {
                Files.deleteIfExists(image);
            }
        }
        return numbers;
    }

    JsonNode rules() throws Exception {
        try (var input = new ClassPathResource("finance-preview.example.json").getInputStream()) {
            var rules = (ObjectNode) json.readTree(input);
            var configured = api.config("finance-preview.json");
            if (!(configured instanceof ObjectNode overrides)) {
                throw new IllegalArgumentException("Expected finance-preview.json to contain template rules");
            }
            mergeRules(rules, overrides);
            if (api.pointsToKingdeeTestAccount()) {
                addVerifiedExpenseQuery(rules);
            }
            return rules;
        }
    }

    private static void mergeRules(ObjectNode defaults, ObjectNode overrides) {
        overrides.fields().forEachRemaining(entry -> {
            if (defaults.get(entry.getKey()) instanceof ObjectNode current
                    && entry.getValue() instanceof ObjectNode override) {
                mergeRules(current, override);
            } else {
                defaults.set(entry.getKey(), entry.getValue().deepCopy());
            }
        });
    }

    private void addVerifiedExpenseQuery(ObjectNode rules) {
        var expenseQuery = expenseQuery(EXPENSE_QUERY_SOURCE, "source", "trdbizno");
        var travelQuery = travelQuery();
        for (var candidate : rules) {
            if (candidate instanceof ObjectNode rule
                    && Set.of("MEETING_TRAINING", "GENERAL", "TRAVEL").contains(rule.path("type").asText())
                    && (!rule.has("kingdeeReadback") || rule.path("kingdeeReadback").isObject())) {
                var readback = rule.withObjectProperty("kingdeeReadback");
                String path = readback.path("documents").path("path").asText();
                boolean travel = "TRAVEL".equals(rule.path("type").asText());
                if (!readback.has("documents") || EXPENSE_QUERY_NUMBER.equals(path)
                        || (travel && EXPENSE_QUERY_SOURCE.equals(path))) {
                    readback.set("documents", (travel ? travelQuery : expenseQuery).deepCopy());
                }
                if (rule.path("kingdeeDraft") instanceof ObjectNode draft && (!draft.has("path")
                        || draft.path("path").asText().endsWith("/b_finance_test_bill_save"))) {
                    draft.put("path", EXPENSE_SAVE).put("sourcePointer", "/data/trdbizno");
                }
            }
        }
    }

    private ObjectNode travelQuery() {
        var contract = expenseQuery(TRAVEL_QUERY_SOURCE, "source", "trdbizno");
        contract.remove("amountPointer");
        return contract;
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

    RealFinanceKingdeeDocuments.Result saveTestDraft(Models.DocumentRequest document, JsonNode rule) throws Exception {
        JsonNode config = rule.path("kingdeeDraft");
        if (!api.pointsToKingdeeTestAccount() || document.businessType() != Models.Business.EXPENSE
                || !config.isObject()) {
            throw new IllegalStateException("Draft saving requires a configured expense template and Kingdee test account");
        }
        var amount = new BigDecimal(document.fields().get("amount").toString());
        boolean travel = TRAVEL_SAVE.equals(config.path("path").asText());
        if (!"CNY".equals(document.fields().get("currency"))
                || !rule.path("kingdeeReadback").has("expenseItems")
                || !travel && document.lines().stream().anyMatch(line -> !(line.get("expenseItemCode") instanceof String code)
                    || code.isBlank())) {
            throw new IllegalStateException("Draft saving requires a CNY test approval and verified expense items");
        }
        var detailTotal = document.lines().stream()
                .map(line -> new BigDecimal(line.get("amount").toString()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var expectedDetail = amount;
        if (travel) {
            for (String key : TRAVEL_HEADER_AMOUNTS) {
                Object value = document.fields().get(key);
                if (value != null) {
                    expectedDetail = expectedDetail.subtract(new BigDecimal(value.toString()));
                }
            }
        }
        if (detailTotal.compareTo(expectedDetail) != 0) {
            throw new IllegalArgumentException("Kingdee draft detail total does not match the approval amount");
        }
        if (config.path("draftStatus").asText().isBlank()) {
            throw new IllegalArgumentException("Missing verified Kingdee draft status");
        }
        var lookup = rule.path("kingdeeReadback").path("documents");
        boolean verifiedApi = EXPENSE_SAVE.equals(config.path("path").asText());
        String source = expenseSource(document, lookup);
        ObjectNode payload;
        if (travel) {
            var travelConfig = (ObjectNode) config.deepCopy();
            travelConfig.set("kingdeeReadback", rule.path("kingdeeReadback"));
            if ("/data/trdbizno".equals(travelConfig.path("sourcePointer").asText())) {
                travelConfig.put("sourcePointer", "/data/0/trdbizno");
            }
            config = travelConfig;
            payload = RealFinanceDraftPayload.travel(document, source, config, json);
        } else {
            payload = verifiedApi ? RealFinanceDraftPayload.expense(document, source, config, json)
                    : RealFinanceDraftPayload.build(document, config, json);
        }
        var documents = new RealFinanceKingdeeDocuments(api, json);
        var result = documents.saveDraft(source, amount, lookup, config, payload, true);
        if (result.outcome() == RealFinanceKingdeeDocuments.Outcome.UNCONFIRMED) {
            return result;
        }
        var saved = result.document();
        if (!config.path("draftStatus").asText().equals(saved.status())) {
            throw new IllegalStateException("Kingdee returned a status other than the configured draft status");
        }
        LoggerFactory.getLogger(RealFinancePreview.class).info("Finance test draft result: {}",
                result.outcome());
        return result;
    }

    static String expenseSource(Models.DocumentRequest document, JsonNode lookup) {
        String path = lookup.path("path").asText();
        if (EXPENSE_QUERY_SOURCE.equals(path) || TRAVEL_QUERY_SOURCE.equals(path)) {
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
            document = resolveExpenseItems(document, config.path("expenseItems").path("sourceNameToCode"));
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

    private Models.DocumentRequest resolveExpenseItems(Models.DocumentRequest document, JsonNode mappings) {
        if (document.lines().isEmpty()) {
            throw new IllegalArgumentException("No expense details to map");
        }
        if (!mappings.isObject() || mappings.isEmpty()) {
            throw new IllegalArgumentException("Expected a nonempty source name to expense code mapping");
        }
        var lines = new ArrayList<Map<String, Object>>();
        for (var line : document.lines()) {
            Object name = line.getOrDefault("expenseCategory", line.get("expenseItem"));
            if (!(name instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException("Finance detail is missing its expense name");
            }
            JsonNode mapped = mappings.path(text);
            if (!mapped.isTextual() || mapped.asText().isBlank()) {
                throw new IllegalArgumentException("No approved Kingdee expense code for the source expense name");
            }
            String code = mapped.asText();
            Object providedCode = line.get("expenseItemCode");
            if (providedCode != null && !code.equals(providedCode)) {
                throw new IllegalStateException("Finance detail expense code conflicts with configured mapping");
            }
            var enriched = new LinkedHashMap<>(line);
            enriched.put("expenseItemCode", code);
            lines.add(enriched);
        }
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
        boolean travel = "TRAVEL".equals(type) && TRAVEL_SAVE.equals(rule.path("kingdeeDraft").path("path").asText());
        boolean deriveTravelAmount = travel && rule.path("deriveAmountFromLines").asBoolean(false);
        var fields = deriveTravelAmount ? values(form, rule.path("fields"), null, false, TRAVEL_HEADER_AMOUNTS)
                : values(form, rule.path("fields"),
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
        } else if (travel) {
            fields.put("includedTravelExtras", TRAVEL_HEADER_AMOUNTS.stream().filter(fields::containsKey).toList());
        }
        JsonNode details = control(form, rule.path("detailControlId").asText());
        if (!details.isArray() || details.isEmpty()) {
            throw new IllegalArgumentException("Expected finance detail rows");
        }
        var lines = new ArrayList<Map<String, Object>>();
        for (JsonNode row : details) {
            lines.add(deriveTravelAmount ? values(row, rule.path("lineFields"), null, false, TRAVEL_DETAIL_AMOUNTS)
                    : values(row, rule.path("lineFields"),
                            business == Models.Business.PAYMENT ? rule.path("lineValuePointers") : null));
        }
        if (deriveTravelAmount && !fields.containsKey("amount")) {
            BigDecimal total = sumTravelAmounts(fields, TRAVEL_HEADER_AMOUNTS);
            for (var line : lines) {
                total = total.add(sumTravelAmounts(line, TRAVEL_DETAIL_AMOUNTS));
            }
            fields.put("amount", total);
        } else if (rule.path("deriveAmountFromLines").asBoolean(false) && !fields.containsKey("amount")) {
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
        var extras = optionalValues(form, rule.path("receiverFields"), rule.path("receiverValuePointers"));
        String serial = approval.path("serial_number").asText("");
        if (business == Models.Business.EXPENSE && !serial.isBlank()) {
            extras.put("approvalSerialNo", serial);
        }
        if (extras.isEmpty()) return document;
        var mapped = new LinkedHashMap<>(document.fields());
        mapped.putAll(extras);
        return new Models.DocumentRequest(instanceId, business, mapped, document.target(), document.lines());
    }

    private static BigDecimal sumTravelAmounts(Map<String, Object> fields, List<String> keys) {
        BigDecimal total = BigDecimal.ZERO;
        for (String key : keys) {
            if (fields.get(key) instanceof BigDecimal amount) {
                total = total.add(amount);
            }
        }
        return total;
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
        return values(controls, mapping, valuePointers, false);
    }

    private Map<String, Object> optionalValues(JsonNode controls, JsonNode mapping, JsonNode valuePointers) {
        return values(controls, mapping, valuePointers, true);
    }

    private Map<String, Object> values(JsonNode controls, JsonNode mapping, JsonNode valuePointers, boolean optional) {
        return values(controls, mapping, valuePointers, optional, List.of());
    }

    private Map<String, Object> values(JsonNode controls, JsonNode mapping, JsonNode valuePointers, boolean optional,
                                       List<String> optionalAmounts) {
        var fields = new LinkedHashMap<String, Object>();
        if (optional && (mapping.isMissingNode() || mapping.isNull() || mapping.isObject() && mapping.isEmpty())) {
            return fields;
        }
        if (!mapping.isObject() || mapping.isEmpty()) {
            throw new IllegalArgumentException("Missing finance control mapping");
        }
        mapping.fields().forEachRemaining(field -> {
            boolean optionalAmount = optionalAmounts.contains(field.getKey());
            JsonNode value = optional || optionalAmount ? findControl(controls, field.getValue().asText())
                    : control(controls, field.getValue().asText());
            if ((optional || optionalAmount) && isEmptyControlValue(value)) return;
            if (valuePointers != null && valuePointers.has(field.getKey())) {
                String pointer = valuePointers.path(field.getKey()).asText();
                if (!pointer.startsWith("/")) throw missingPointerValue(field.getKey());
                value = value.at(pointer);
                if (optional && isEmptyControlValue(value)) return;
                if (value.isMissingNode() || value.isNull()) throw missingPointerValue(field.getKey());
            }
            Object normalized = optionalAmount ? new BigDecimal(value.asText().strip()) : json.convertValue(value, Object.class);
            if (DATE_FIELDS.contains(field.getKey()) && value.isTextual() && value.asText().contains("T")) {
                normalized = java.time.OffsetDateTime.parse(value.asText()).toLocalDate().toString();
            }
            fields.put(field.getKey(), normalized);
        });
        return fields;
    }

    private static IllegalArgumentException missingPointerValue(String field) {
        return new IllegalArgumentException("Missing configured payment value: " + field);
    }

    private static boolean isEmptyControlValue(JsonNode value) {
        return value == null || value.isMissingNode() || value.isNull()
                || value.isTextual() && value.asText().isBlank()
                || value.isContainerNode() && value.isEmpty();
    }

    private JsonNode control(JsonNode controls, String id) {
        JsonNode value = findControl(controls, id);
        if (value == null || value.isMissingNode() || value.isNull()) {
            throw new IllegalArgumentException("Missing configured Feishu control value");
        }
        return value;
    }

    private JsonNode findControl(JsonNode controls, String id) {
        if (controls == null || !controls.isArray() || id.isBlank()) {
            throw new IllegalArgumentException("Expected Feishu controls and a configured control ID");
        }
        boolean byName = id.startsWith("name:");
        String key = byName ? "name" : "id";
        String selector = byName ? id.substring("name:".length()) : id;
        if (selector.isBlank()) {
            throw new IllegalArgumentException("Expected Feishu controls and a configured control ID");
        }
        JsonNode value = null;
        for (JsonNode control : controls) {
            if (selector.equals(control.path(key).asText())) {
                if (value != null) {
                    throw new IllegalArgumentException("Duplicate Feishu control");
                }
                value = control.path("value");
            }
        }
        return value;
    }
}
