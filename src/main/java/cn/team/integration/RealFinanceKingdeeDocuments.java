package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Finance document lookup and draft reconciliation through A's shared client. */
final class RealFinanceKingdeeDocuments {
    enum Outcome { ALREADY_PRESENT, VERIFIED_AFTER_SAVE, UNCONFIRMED }
    record Document(String number, String status) {}
    record Result(Outcome outcome, Document document, String errorType) {}

    static final class AmountMismatch extends IllegalStateException {
        AmountMismatch() {
            super("Kingdee document amount does not match the approval");
        }
    }

    private final EnterpriseApiClient api;
    private final ObjectMapper json;
    private final RealFinanceKingdeeQueries queries;

    RealFinanceKingdeeDocuments(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
        this.queries = new RealFinanceKingdeeQueries(api, json);
    }

    Optional<Document> find(String source, BigDecimal expectedAmount, JsonNode contract) throws Exception {
        if (contract.path("inputFields").has("billNumber")) {
            return findByNumber(source, expectedAmount, contract, billNumberForSource(source));
        }
        return find(source, expectedAmount, contract, "source", source);
    }

    Optional<Document> findByNumber(String source, BigDecimal expectedAmount, JsonNode contract, String number)
            throws Exception {
        if (number == null || number.isBlank()) {
            throw new IllegalArgumentException("Missing Kingdee bill number");
        }
        return find(source, expectedAmount, contract, "billNumber", number);
    }

    private Optional<Document> find(String source, BigDecimal expectedAmount, JsonNode contract,
                                    String lookupKey, String lookupValue) throws Exception {
        if (source == null || !source.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("Invalid finance approval instance ID");
        }
        Objects.requireNonNull(expectedAmount);
        String sourcePointer = pointer(contract, "sourcePointer");
        String numberPointer = pointer(contract, "numberPointer");
        String statusPointer = pointer(contract, "statusPointer");
        String amountPointer = contract.path("amountPointer").asText();
        if (!amountPointer.isEmpty()) {
            amountPointer = pointer(contract, "amountPointer");
        }
        var rows = queries.query(contract, Map.of(lookupKey, json.getNodeFactory().textNode(lookupValue)));
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        if (rows.size() != 1) {
            throw new IllegalStateException("Multiple Kingdee documents match this approval");
        }
        JsonNode row = rows.get(0);
        if (!source.equals(row.at(sourcePointer).asText())) {
            throw new IllegalStateException("Kingdee document source does not match the approval");
        }
        String number = row.at(numberPointer).asText();
        String status = row.at(statusPointer).asText();
        if (number.isBlank() || status.isBlank()) {
            throw new IllegalStateException("Kingdee document number or status is missing");
        }
        if ("billNumber".equals(lookupKey) && !lookupValue.equals(number)) {
            throw new IllegalStateException("Kingdee document number does not match the lookup");
        }
        if (amountPointer.isEmpty()) {
            return Optional.of(new Document(number, status));
        }
        BigDecimal actualAmount;
        try {
            actualAmount = new BigDecimal(row.at(amountPointer).asText());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Kingdee document amount is missing or invalid");
        }
        if (actualAmount.compareTo(expectedAmount) != 0) {
            throw new AmountMismatch();
        }
        return Optional.of(new Document(number, status));
    }

    /**
     * Expects a verified draft-only endpoint and a mapped request. The ERP must
     * enforce uniqueness for the source within the lookup's organization and document type.
     */
    Result saveDraft(String source, BigDecimal amount, JsonNode lookup, JsonNode save,
                     ObjectNode payload) throws Exception {
        var existing = find(source, amount, lookup);
        if (existing.isPresent()) {
            return new Result(Outcome.ALREADY_PRESENT, existing.get(), null);
        }
        return saveDraft(source, amount, lookup, save, payload, false);
    }

    Result saveDraft(String source, BigDecimal amount, JsonNode lookup, JsonNode save,
                     ObjectNode payload, boolean reportSaveFailure) throws Exception {
        String path = save.path("path").asText();
        if (!save.path("uniqueSourceConfirmed").asBoolean(false)
                || !save.path("draftOnlyConfirmed").asBoolean(false)
                || !path.matches("/v2/[A-Za-z0-9_/-]+")
                || !source.equals(payload.at(pointer(save, "sourcePointer")).asText())
                || lookup.path("inputFields").has("billNumber")
                    && !billNumberForSource(source).equals(payload.at(pointer(save.path("headerFields"), "billNumber")).asText())) {
            throw new IllegalArgumentException("Verified draft save contract and matching source required");
        }
        String errorType = null;
        try {
            // importType=overridenew with trdbizno as the candidate key updates an existing draft.
            // Sending changed Feishu data for that source would overwrite the Kingdee document.
            api.saveKingdee(path, payload, "FINANCE:" + source);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Result(Outcome.UNCONFIRMED, null, interrupted.getClass().getSimpleName());
        } catch (Exception uncertain) {
            // A failed response can follow a successful write. Reconcile before permitting another attempt.
            errorType = failureType(uncertain);
        }
        var verified = find(source, amount, lookup);
        if (verified.isPresent() && (!reportSaveFailure || errorType == null)) {
            return new Result(Outcome.VERIFIED_AFTER_SAVE, verified.get(), null);
        }
        return new Result(Outcome.UNCONFIRMED, null, errorType);
    }

    private static String failureType(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        String text = failure.getClass().getSimpleName() + ": " + message.replaceAll("\\s+", " ").strip();
        return text.length() <= 120 ? text : text.substring(0, 120);
    }

    static String billNumberForSource(String source) {
        if (!source.matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Expected a Feishu approval UUID for Kingdee bill number");
        }
        // Kingdee limits the bill number to 30 characters. All 128 UUID bits fit in 26 base-32 digits.
        String digits = new BigInteger(source.replace("-", ""), 16).toString(32).toUpperCase(Locale.ROOT);
        return "B" + "0".repeat(26 - digits.length()) + digits;
    }

    private static String pointer(JsonNode contract, String key) {
        String pointer = contract.path(key).asText();
        if (!pointer.startsWith("/")) {
            throw new IllegalArgumentException("Missing Kingdee document field pointer: " + key);
        }
        return pointer;
    }
}
