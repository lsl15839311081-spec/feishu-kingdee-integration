package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The verified, single-line Kingdee payment draft contract. */
final class RealPaymentKingdee {
    static final String TEST_APPROVAL_CODE = "FE4B99C5-D682-4197-B689-3B3089E81F91";
    static final String SAVE = "ap_payapply_save";
    static final String QUERY_NUMBER = "ap_payapply_query";
    static final String QUERY_SOURCE = "ap_payapply_query_trd";
    private static final String CONFIG_FILE = "payment-kingdee.json";
    private static final List<String> REFERENCE_FIELDS = List.of("id", "masterid", "number", "name", "simplename");
    private static final Clock KINGDEE_CLOCK = Clock.system(ZoneId.of("Asia/Shanghai"));

    @FunctionalInterface
    interface Transport {
        JsonNode post(String operation, ObjectNode request) throws Exception;
    }

    record Payment(String source, BigDecimal amount, String payeeType, String payeeCode, String orgCode,
                   String billNumber) {
        Payment(String source, BigDecimal amount, String payeeType, String payeeCode, String orgCode) {
            this(source, amount, payeeType, payeeCode, orgCode, null);
        }
    }
    record Result(String number, String type, String id, boolean billStatus, Readback readback) {}
    record Readback(String billno, String billstatus, String trdbillno, BigDecimal approvalamount) {}

    static final class AmountMismatch extends IllegalStateException {
        AmountMismatch() {
            super("Kingdee payment amount differs. Manual review required.");
        }
    }

    private final EnterpriseApiClient approvalApi;
    private final ObjectMapper json;
    private final Function<JsonNode, Transport> connect;

    RealPaymentKingdee(EnterpriseApiClient approvalApi, ObjectMapper json) {
        this.approvalApi = approvalApi;
        this.json = json;
        this.connect = this::transport;
    }

    RealPaymentKingdee(ObjectMapper json, Function<JsonNode, Transport> connect) {
        this(null, json, connect);
    }

    RealPaymentKingdee(EnterpriseApiClient approvalApi, ObjectMapper json, Function<JsonNode, Transport> connect) {
        this.approvalApi = approvalApi;
        this.json = json;
        this.connect = connect;
    }

    Map<String, String> check(Models.DocumentRequest payment, JsonNode rule) throws Exception {
        var config = approvalApi.config(CONFIG_FILE);
        if (config.isEmpty()) {
            return Map.of("state", "PAYMENT_FIELDS_MAPPED");
        }
        var match = query(transport(config), QUERY_SOURCE, "trdbillno", payment.instanceId());
        if (match.isMissingNode()) {
            return Map.of("state", "NO_DOCUMENT");
        }
        if (!sameAmount(match, amount(payment))) {
            return Map.of("state", "AMOUNT_MISMATCH");
        }
        return Map.of("state", "MATCHED", "documentNo", requiredValue(match, "billno"));
    }

    void saveDraft(Models.DocumentRequest document, JsonNode rule) throws Exception {
        if (document.businessType() != Models.Business.PAYMENT
                || document.lines().size() != 1
                || !rule.path("kingdeeDraft").isObject()) {
            throw new IllegalArgumentException("A configured, single-line test payment is required");
        }
        var line = document.lines().getFirst();
        var payment = new Payment(document.instanceId(), amount(document),
                mappedText(line, "payeeType"), optionalMappedText(line, "payeeCode"),
                mappedText(document.fields(), "applyingOrgCode"));
        run(payment, approvalApi.config(CONFIG_FILE), ignored -> {});
    }

    Result pushDraft(Models.DocumentRequest document) throws Exception {
        if (document.businessType() != Models.Business.PAYMENT || document.lines().size() != 1) {
            throw new IllegalArgumentException("A single-line payment is required");
        }
        var config = approvalApi.config(CONFIG_FILE);
        var organizations = config.path("organizations");
        // A pre-existing configuration with one organization already has an unambiguous default.
        String orgCode = !config.has("defaultOrgCode") && organizations.isObject() && organizations.size() == 1
                ? organizations.fieldNames().next() : requiredValue(config, "defaultOrgCode");
        var payment = new Payment(document.instanceId(), amount(document),
                config.path("defaultPayeeType").asText("bos_user"), "", orgCode);
        return run(payment, config, ignored -> {});
    }

    Result run(Payment payment, JsonNode config, Consumer<ObjectNode> printRequest) throws Exception {
        // Validate the entire request contract before authentication or any ERP call.
        var request = saveRequest(payment, config);
        return execute(payment, request, connect.apply(config), printRequest);
    }

    ObjectNode saveRequest(Payment payment, JsonNode config) {
        return request(payment, config, KINGDEE_CLOCK);
    }

    ObjectNode request(Payment payment, JsonNode config, Clock clock) {
        String source = payment.source();
        if (source == null || !source.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid Feishu instance code");
        }
        if (payment.amount() == null || payment.amount().signum() <= 0) {
            throw new IllegalArgumentException("Payment amount must be positive");
        }
        String number = payment.billNumber() == null
                ? generatedNumber(requiredValue(config, "billNumberPrefix"), source) : payment.billNumber();
        validateNumber(number);

        var org = config.path("organizations").path(payment.orgCode());
        if (payment.orgCode() == null || !payment.orgCode().equals(requiredValue(org, "number"))) {
            throw new IllegalArgumentException("Organization code does not match configured number");
        }
        String type = switch (payment.payeeType()) {
            case "个人", "bos_user" -> "bos_user";
            case "单位", "bd_supplier" -> "bd_supplier";
            default -> throw new IllegalArgumentException("Unsupported payee type");
        };
        // TODO 未验证：金蝶组织、供应商、人员、币种基础资料查询。当前从配置注入。
        // TODO 未验证：收款方编码写入字段名。允许按已实测的暂存报文省略此字段。
        String payeeField = config.path("payeeBindings").path(type).path("codeField").asText("");
        boolean hasPayee = payment.payeeCode() != null && !payment.payeeCode().isBlank();
        if (hasPayee && payeeField.isBlank()) {
            throw new IllegalArgumentException("Payee code was provided but its write field is not configured for " + type);
        }

        var data = json.createObjectNode();
        data.put("billno", number).put("billstatus", "A").put("trdbillno", source);
        for (String field : List.of("applyorg", "settleorg", "payorg")) {
            reference(data, field, org);
        }
        reference(data, "billtype", config.path("billType"));
        for (String field : List.of("paycurrency", "settlecurrency")) {
            var currency = config.path("currency");
            reference(data, field, currency);
            data.put(field + "_sign", requiredValue(currency, "sign"));
            data.put(field + "_isshowsign", requiredBoolean(currency, "isshowsign"));
            data.put(field + "_priceprecision", precision(currency, "priceprecision"));
            data.put(field + "_amtprecision", precision(currency, "amtprecision"));
        }

        String date = LocalDate.now(clock).toString();
        String amount = payment.amount().toPlainString();
        data.put("applydate", date).put("exchangerate", "1")
                .put("applyamount", amount).put("appseleamount", amount)
                .put("approvalamount", amount).put("aprseleamount", amount)
                .put("applycause", requiredValue(config, "applyCause"));
        var entry = data.putArray("entry").addObject();
        entry.put("e_rectunittype", type).put("e_asstacttype", "bd_supplier")
                .put("e_applyamount", amount).put("e_appseleamount", amount)
                .put("e_approvedamt", amount).put("e_approvedseleamt", amount)
                .put("e_duedate", date).put("e_payamount", "0").put("e_pretaxamt", "0").put("e_paidamt", "0")
                .put("e_remark", "").put("e_corebillno", "").put("e_settlerate", "1")
                .put("e_settleratedate", date).put("e_freezestate", "unfreeze").put("e_paymentchannel", "notbei");
        if (hasPayee) {
            if (!payeeField.matches("e_[a-z][a-z0-9_]*") || entry.has(payeeField)) {
                throw new IllegalArgumentException("Invalid payee code field");
            }
            entry.put(payeeField, payment.payeeCode());
        } else {
            LoggerFactory.getLogger(RealPaymentKingdee.class).warn("收款方未落库，单据业务上不完整，字段名待确认");
        }
        return envelope(data);
    }

    Result execute(Payment payment, ObjectNode request, Transport transport,
                   Consumer<ObjectNode> printRequest) throws Exception {
        var data = (ObjectNode) request.path("data");
        var previous = query(transport, QUERY_SOURCE, "trdbillno", payment.source());
        boolean replay = !previous.isMissingNode();
        String previousId = null;
        if (replay) {
            requireAmount(previous, payment.amount());
            previousId = requiredValue(previous, "id");
            if (!"A".equals(previous.path("billstatus").asText())) {
                throw new IllegalStateException("Existing payment is not a draft. Manual review required.");
            }
            var existingEntries = previous.path("entry");
            if (existingEntries.isArray() && (existingEntries.size() != 1
                    || !existingEntries.path(0).path("e_corebillno").asText("").isBlank())) {
                throw new IllegalStateException("Existing payment uses different entry candidate keys. Manual review required.");
            }
            String number = requiredValue(previous, "billno");
            validateNumber(number);
            if (payment.billNumber() != null && !payment.billNumber().equals(number)) {
                throw new IllegalStateException("Existing payment has a different bill number. Manual review required.");
            }
            data.put("billno", number);
        } else if (!query(transport, QUERY_NUMBER, "billno", data.path("billno").asText()).isMissingNode()) {
            throw new IllegalStateException("Payment bill number collision. No save attempted.");
        }

        printRequest.accept(request.deepCopy());
        var response = transport.post(SAVE, request);
        var result = saved(response);
        String type = requiredValue(result, "type");
        String number = requiredValue(result, "number");
        String id = requiredValue(result, "id");
        if (!(replay ? "Update" : "Add").equals(type) || !number.equals(data.path("billno").asText())
                || (replay && !id.equals(previousId))) {
            throw new IllegalStateException("Unexpected save result. Verify the existing draft before retrying.");
        }
        var row = query(transport, QUERY_SOURCE, "trdbillno", payment.source());
        if (!number.equals(row.path("billno").asText()) || !"A".equals(row.path("billstatus").asText())
                || !id.equals(row.path("id").asText())) {
            throw new IllegalStateException("Saved payment could not be confirmed as the expected draft.");
        }
        var confirmedAmount = requireAmount(row, payment.amount());
        var readback = new Readback(row.path("billno").textValue(), row.path("billstatus").textValue(),
                row.path("trdbillno").textValue(), confirmedAmount);
        return new Result(number, type, id, result.path("billStatus").booleanValue(), readback);
    }

    private JsonNode query(Transport transport, String operation, String key, String value) throws Exception {
        var response = transport.post(operation, queryRequest(key, value));
        requireSuccessful(response);
        var data = response.path("data");
        var countValue = data.path("totalCount");
        if (!countValue.isIntegralNumber() || !countValue.canConvertToInt()) {
            throw new IllegalStateException("Invalid Kingdee payment query count");
        }
        int count = countValue.intValue();
        if (count > 1) {
            LoggerFactory.getLogger(RealPaymentKingdee.class).error("Duplicate Kingdee payment query: {} returned {} rows", key, count);
            throw new IllegalStateException("Duplicate payments. Manual review required.");
        }
        var rows = data.path("rows");
        if (count == 0 && (rows.isMissingNode() || (rows.isArray() && rows.isEmpty()))) {
            return MissingNode.getInstance();
        }
        if (count != 1 || !rows.isArray() || rows.size() != 1 || !value.equals(rows.path(0).path(key).asText())) {
            throw new IllegalStateException("Unexpected Kingdee payment query result");
        }
        return rows.path(0);
    }

    ObjectNode queryRequest(String key, String value) {
        return envelope(json.createObjectNode().put(key, value));
    }

    private static JsonNode saved(JsonNode response) {
        var payload = response.path("data");
        var results = payload.path("result");
        if (!success(response) || !"1".equals(payload.path("successCount").textValue())
                || !results.isArray() || results.size() != 1 || !results.path(0).path("billStatus").booleanValue()) {
            logRowErrors(response);
            throw new IllegalStateException("Kingdee payment save rejected (errorCode=" + errorCode(response) + ")");
        }
        return results.path(0);
    }

    private static void requireSuccessful(JsonNode response) {
        if (!success(response)) {
            logRowErrors(response);
            throw new IllegalStateException("Kingdee payment query rejected (errorCode=" + errorCode(response) + ")");
        }
    }

    private static boolean success(JsonNode response) {
        return "0".equals(response.path("errorCode").asText()) && response.path("status").booleanValue();
    }

    private static String errorCode(JsonNode response) {
        String code = response.path("errorCode").asText();
        return code.matches("[0-9]+") ? code : "unknown";
    }

    private static void logRowErrors(JsonNode response) {
        var logger = LoggerFactory.getLogger(RealPaymentKingdee.class);
        logErrors(logger, response.path("errors"));
        var data = response.path("data");
        logErrors(logger, data.path("errors"));
        for (var row : data.path("result")) {
            logErrors(logger, row.path("errors"));
        }
    }

    private static void logErrors(Logger logger, JsonNode errors) {
        for (var error : errors) {
            if (error.path("rowMsg").isTextual()) {
                logger.error("Kingdee payment rowMsg: {}", error.path("rowMsg").textValue());
            }
        }
    }

    private Transport transport(JsonNode config) {
        if (approvalApi != null) {
            return approvalApi::paymentOpenApi;
        }
        String url = requiredValue(config, "baseUrl").replaceFirst("/$", "");
        if (!"https://ryhk.test.kdgalaxy.com".equals(url)) {
            throw new IllegalArgumentException("Payment connection must target the verified Kingdee test account");
        }
        var directory = Path.of(requiredValue(config, "credentialsDirectory"));
        var client = new EnterpriseApiClient(json, directory.toString(), "", requiredValue(config, "clientId"),
                requiredValue(config, "username"), requiredValue(config, "accountId"), url);
        for (String file : List.of("kingdee-test-secret", "kingdee-test-identity")) {
            var path = directory.resolve(file);
            try {
                if (Files.isRegularFile(path) && !Files.readString(path).isBlank()) {
                    continue;
                }
            } catch (java.io.IOException ignored) {
                // Use a configuration error without exposing credential contents or paths.
            }
            throw new IllegalArgumentException("Missing readable Kingdee credential file: " + file);
        }
        return client::paymentOpenApi;
    }

    private ObjectNode envelope(ObjectNode data) {
        var envelope = json.createObjectNode().put("pageSize", 10).put("pageNo", 1);
        envelope.set("data", data);
        return envelope;
    }

    private static void reference(ObjectNode target, String prefix, JsonNode reference) {
        for (String field : REFERENCE_FIELDS) {
            target.put(prefix + "_" + field, requiredValue(reference, field));
        }
    }

    private static boolean requiredBoolean(JsonNode node, String field) {
        if (!node.path(field).isBoolean()) {
            throw new IllegalArgumentException("Missing boolean payment configuration field: " + field);
        }
        return node.path(field).booleanValue();
    }

    private static int precision(JsonNode currency, String field) {
        var value = currency.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw new IllegalArgumentException("Invalid payment currency precision: " + field);
        }
        return value.intValue();
    }

    private static String requiredValue(JsonNode node, String field) {
        var value = node.path(field);
        if ((!value.isTextual() && !value.isIntegralNumber()) || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing payment field: " + field);
        }
        return value.asText();
    }

    private static String mappedText(Map<String, Object> fields, String field) {
        String value = optionalMappedText(fields, field);
        if (!value.isBlank()) {
            return value;
        }
        throw new IllegalArgumentException("Missing Feishu payment field: " + field);
    }

    private static String optionalMappedText(Map<String, Object> fields, String field) {
        Object value = fields.get(field);
        if (value == null) {
            return "";
        }
        if (value instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("Invalid Feishu payment field: " + field);
    }

    private static void validateNumber(String number) {
        if (!number.matches("[A-Za-z0-9_-]{1,20}")) {
            throw new IllegalArgumentException("Kingdee bill number must be 1–20 ASCII letters, digits, underscores or hyphens");
        }
    }

    private static String generatedNumber(String prefix, String source) {
        String number = prefix + source;
        if (number.length() <= 20) return number;
        if (prefix.length() > 8) {
            throw new IllegalArgumentException("Bill number prefix must leave room for a shortened Feishu instance code");
        }
        // Keep the full Feishu code in trdbillno. The bill-number lookup guards against collisions.
        String suffix = UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
        return prefix + suffix.substring(0, 20 - prefix.length());
    }

    private static BigDecimal requireAmount(JsonNode row, BigDecimal expected) {
        BigDecimal actual;
        try {
            actual = new BigDecimal(row.path("approvalamount").asText());
        } catch (NumberFormatException invalid) {
            throw new IllegalStateException("Invalid Kingdee payment amount", invalid);
        }
        if (actual.compareTo(expected) != 0) throw new AmountMismatch();
        return actual;
    }

    private static boolean sameAmount(JsonNode row, BigDecimal amount) {
        try {
            return new BigDecimal(row.path("approvalamount").asText()).compareTo(amount) == 0;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static BigDecimal amount(Models.DocumentRequest payment) {
        Object value = payment.fields().get("amount");
        if (value == null) {
            throw new IllegalArgumentException("Missing Feishu payment amount");
        }
        return new BigDecimal(value.toString());
    }
}
