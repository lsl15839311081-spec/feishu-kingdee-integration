package cn.team.integration;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds a draft payload only from explicit field bindings and approved test defaults. */
final class RealFinanceDraftPayload {
    private RealFinanceDraftPayload() {}

    static ObjectNode build(Models.DocumentRequest document, JsonNode contract, ObjectMapper json) {
        return build(document, contract, json, "expenseItemCode");
    }

    static ObjectNode build(Models.DocumentRequest document, JsonNode contract, ObjectMapper json,
                            String requiredLineField) {
        if (!(contract.path("request") instanceof ObjectNode template)
                || !(contract.path("lineTemplate") instanceof ObjectNode lineTemplate)
                || !contract.path("headerFields").has("source")
                || !contract.path("lineFields").has("amount")
                || !contract.path("lineFields").has(requiredLineField)
                || document.lines().isEmpty()) {
            throw new IllegalArgumentException("Missing finance draft template or approval detail");
        }
        var savedFields = new LinkedHashMap<>(document.fields());
        savedFields.put("source", document.instanceId());
        if (contract.path("headerFields").has("billNumber")) {
            savedFields.put("billNumber", RealFinanceKingdeeDocuments.billNumberForSource(document.instanceId()));
        }
        ObjectNode payload = template.deepCopy();
        bind(payload, contract.path("headerFields"), savedFields, json);
        JsonNode detail = payload.at(pointer(contract.path("linesPointer")));
        if (!(detail instanceof ArrayNode array) || !array.isEmpty()) {
            throw new IllegalArgumentException("Finance draft template requires an empty detail array");
        }
        for (var line : document.lines()) {
            ObjectNode mapped = lineTemplate.deepCopy();
            bind(mapped, contract.path("lineFields"), line, json);
            array.add(mapped);
        }
        return payload;
    }

    private static void bind(ObjectNode target, JsonNode bindings, Map<String, Object> values, ObjectMapper json) {
        if (!bindings.isObject() || bindings.isEmpty()) {
            throw new IllegalArgumentException("Invalid finance draft field bindings");
        }
        var locations = new java.util.HashSet<JsonPointer>();
        bindings.fields().forEachRemaining(binding -> {
            var location = pointer(binding.getValue());
            if (!locations.add(location)) {
                throw new IllegalArgumentException("Multiple finance fields target the same draft field");
            }
            Object value = values.get(binding.getKey());
            String property = location.last().getMatchingProperty();
            if (value == null || value instanceof String text && text.isBlank()
                    || !(target.at(location.head()) instanceof ObjectNode parent) || !parent.has(property)) {
                throw new IllegalArgumentException("Missing mapped finance value or draft field: " + binding.getKey());
            }
            parent.set(property, json.valueToTree(value));
        });
    }

    private static JsonPointer pointer(JsonNode value) {
        if (!value.isTextual() || !value.asText().startsWith("/")) {
            throw new IllegalArgumentException("Invalid finance draft JSON pointer");
        }
        return JsonPointer.compile(value.asText());
    }
}
