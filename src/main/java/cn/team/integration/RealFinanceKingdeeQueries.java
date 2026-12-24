package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import java.util.Optional;

/** Executes finance lookups using test-account contracts supplied by the deployment. */
final class RealFinanceKingdeeQueries {
    static final class DuplicateInvoice extends IllegalStateException {
        DuplicateInvoice() {
            super("Invoice already exists in Kingdee history");
        }
    }
    private final EnterpriseApiClient api;
    private final ObjectMapper json;

    RealFinanceKingdeeQueries(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
    }

    Optional<String> findCode(JsonNode contract, String name) throws Exception {
        return findCode(contract, "name", name);
    }

    Optional<String> findCode(JsonNode contract, String filter, String value) throws Exception {
        if (value.isBlank()) {
            throw new IllegalArgumentException("Finance lookup requires a nonempty value");
        }
        JsonNode rows = query(contract, Map.of(filter, json.getNodeFactory().textNode(value)));
        String match = null;
        for (JsonNode row : rows) {
            if (value.equals(row.at(pointer(contract, filter + "Pointer")).asText())) {
                if (match != null) {
                    throw new IllegalStateException("Finance lookup yielded multiple exact matches");
                }
                match = row.at(pointer(contract, "codePointer")).asText();
                if (match.isBlank()) {
                    throw new IllegalStateException("Finance lookup result has no code");
                }
            }
        }
        return Optional.ofNullable(match);
    }

    void checkInvoiceHistory(JsonNode contract, String instanceId, String invoiceNumber) throws Exception {
        if (!invoiceNumber.matches("[0-9]{8}|[0-9]{20}")) {
            throw new IllegalArgumentException("Expected an 8- or 20-digit invoice number");
        }
        String numberPointer = pointer(contract, "invoiceNumberPointer");
        String sourcePointer = contract.has("sourcePointer") ? pointer(contract, "sourcePointer") : null;
        JsonNode rows = query(contract, Map.of("invoiceNumber", json.getNodeFactory().textNode(invoiceNumber)));
        for (JsonNode row : rows) {
            if (!invoiceNumber.equals(row.at(numberPointer).asText())) {
                throw new IllegalStateException("Kingdee invoice result does not match the requested number");
            }
            if (sourcePointer == null || !instanceId.equals(row.at(sourcePointer).asText())) {
                throw new DuplicateInvoice();
            }
        }
    }

    JsonNode query(JsonNode contract, Map<String, JsonNode> values) throws Exception {
        String path = contract.path("path").asText();
        if (!path.matches("/v2/[A-Za-z0-9_/-]+") || !(contract.path("request") instanceof ObjectNode request)
                || !contract.path("inputFields").isObject()) {
            throw new IllegalArgumentException("Missing verified Kingdee finance query contract");
        }
        ObjectNode body = request.deepCopy();
        if (!contract.path("completeExactQuery").asBoolean(false)) {
            throw new IllegalStateException("Kingdee finance query completeness is unverified");
        }
        for (var entry : values.entrySet()) {
            var location = com.fasterxml.jackson.core.JsonPointer.compile(
                    pointer(contract.path("inputFields"), entry.getKey()));
            String field = location.last().getMatchingProperty();
            if (!(body.at(location.head()) instanceof ObjectNode parent) || !parent.has(field)) {
                throw new IllegalArgumentException("Missing Kingdee finance query field binding");
            }
            parent.set(field, entry.getValue());
        }
        JsonNode response = api.queryKingdee(path, body);
        JsonNode rows = response.at(pointer(contract, "rowsPointer"));
        if (contract.has("totalCountPointer")) {
            JsonNode totalCount = response.at(pointer(contract, "totalCountPointer"));
            if (!contract.has("lastPagePointer") && rows.isMissingNode()
                    && totalCount.isIntegralNumber() && totalCount.bigIntegerValue().signum() == 0) {
                rows = json.createArrayNode();
            }
            if (!totalCount.isIntegralNumber() || !totalCount.canConvertToLong() || totalCount.longValue() != rows.size()) {
                throw new IllegalStateException("Kingdee finance result is incomplete");
            }
        }
        if (!rows.isArray()) {
            throw new IllegalStateException("Kingdee finance query did not return a row array");
        }
        if (contract.has("lastPagePointer")) {
            JsonNode lastPage = response.at(pointer(contract, "lastPagePointer"));
            if (!lastPage.isBoolean() || !lastPage.booleanValue()) {
                throw new IllegalStateException("Kingdee finance result is incomplete");
            }
        }
        return rows;
    }

    private static String pointer(JsonNode contract, String key) {
        String pointer = contract.path(key).asText();
        if (!pointer.startsWith("/")) {
            throw new IllegalArgumentException("Missing Kingdee response pointer: " + key);
        }
        return pointer;
    }
}
