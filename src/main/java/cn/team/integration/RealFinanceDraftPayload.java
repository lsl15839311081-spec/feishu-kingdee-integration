package cn.team.integration;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.RawValue;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** Builds a draft payload only from explicit field bindings and approved test defaults. */
final class RealFinanceDraftPayload {
    private RealFinanceDraftPayload() {}

    static ObjectNode expense(Models.DocumentRequest document, String source, JsonNode config, ObjectMapper json) {
        var fields = document.fields();
        var payload = json.createObjectNode().put("pageSize", 10).put("pageNo", 1);
        var data = payload.putObject("data");
        String date = config.path("bizdate").asText("");
        if (date.isBlank()) {
            if (fields.get("applicationDate") instanceof String applicationDate && !applicationDate.isBlank()) {
                date = applicationDate;
            } else {
                Object firstExpenseDate = document.lines().isEmpty()
                        ? null : document.lines().getFirst().get("expenseDate");
                date = requiredText(firstExpenseDate, "bizdate");
            }
        }
        data.put("bizdate", LocalDate.parse(date).toString());
        data.put("description", requiredText(fields.get("expenseReason"), "description"));
        data.put("applier_number", requiredText(config.path("applier_number").textValue(), "applier_number"));
        data.put("costcompany_number", requiredText(config.path("costcompany_number").textValue(), "costcompany_number"));
        data.put("trdbizno", source);
        String reimburseType = config.path("reimbursetype").asText("");
        if (!reimburseType.isBlank()) {
            data.put("reimbursetype", reimburseType);
        }

        var entries = data.putArray("expenseentryentity");
        BigDecimal total = BigDecimal.ZERO;
        for (var line : document.lines()) {
            var entry = entries.addObject();
            var lineAmount = new BigDecimal(line.get("amount").toString());
            total = total.add(lineAmount);
            String amount = lineAmount.toPlainString();
            Object excludingTax = line.get("amountExcludingTax");
            if (excludingTax == null && config.path("noTaxConfirmed").asBoolean(false)) {
                excludingTax = amount;
            }
            if (excludingTax == null) {
                throw new IllegalArgumentException("Missing expense amount excluding tax");
            }
            entry.put("expenseamount", amount);
            entry.put("orientryamount", new BigDecimal(excludingTax.toString()).toPlainString());
            entry.put("expenseitem_number", requiredText(line.get("expenseItemCode"), "expenseitem_number"));
            if (line.get("expenseDate") instanceof String expenseDate && !expenseDate.isBlank()) {
                entry.put("happendate", LocalDate.parse(expenseDate).toString());
            }
        }
        addReceiverEntry(data, fields, config.path("receiverEntry"), total);
        return payload;
    }

    static ObjectNode travel(Models.DocumentRequest document, String source, JsonNode config, ObjectMapper json) {
        var fields = document.fields();
        var lines = document.lines();
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("Missing travel details");
        }
        var options = config.path("kingdeeReadback").path("travelOptions");
        var payload = json.createObjectNode().put("pageSize", 10).put("pageNo", 1);
        var data = payload.putArray("data").addObject();
        String date = config.path("bizdate").asText("");
        if (date.isBlank()) {
            date = requiredText(lines.getFirst().get("departureDate"), "bizdate");
        }
        data.put("bizdate", LocalDate.parse(date).toString());
        data.put("description", requiredText(fields.get("expenseReason"), "expenseReason"));
        data.put("trdbizno", source);
        data.put("billstatus", requiredText(config.path("draftStatus").textValue(), "draftStatus"));
        for (String key : java.util.List.of("applier_number", "costcompany_number", "triptype_number")) {
            data.put(key, requiredText(config.path(key).textValue(), key));
        }
        String tripItem = requiredText(config.path("tripexpenseitem_number").textValue(), "tripexpenseitem_number");
        var trips = data.putArray("tripentry");
        var fixedItems = options.path("fixedItemByKind");
        var taxRates = options.path("tripExpenseItemTaxRate");
        BigDecimal grandTotal = BigDecimal.ZERO;
        for (int index = 0; index < lines.size(); index++) {
            var line = lines.get(index);
            var trip = trips.addObject();
            trip.put("startdate", LocalDate.parse(requiredText(line.get("departureDate"), "departureDate")).toString());
            trip.put("enddate", LocalDate.parse(requiredText(line.get("arrivalDate"), "arrivalDate")).toString());
            String method = requiredText(line.get("transportMethod"), "transportMethod");
            String vehicle = options.path("transportMethodToVehicle").path(method).asText("");
            if (vehicle.isBlank()) {
                throw new IllegalArgumentException("不支持该交通工具: " + method);
            }
            String area = requiredText(line.get("travelArea"), "travelArea");
            String areaNumber = requiredText(options.path("travelAreaToNumber").path(area).textValue(),
                    "travelAreaToNumber[" + area + "]");
            String seat = requiredText(line.get("seatGrade"), "seatGrade");
            var seatRef = options.path("seatGradeToRef").path(seat);
            var entryTemplate = json.createObjectNode().put("triparea_number", areaNumber);
            entryTemplate.putArray("mulseatgrade").addObject()
                    .put("id", requiredText(seatRef.path("id").textValue(), "seatGradeToRef[" + seat + "].id"))
                    .put("number", requiredText(seatRef.path("number").textValue(), "seatGradeToRef[" + seat + "].number"));
            if (line.get("remark") instanceof String remark && !remark.isBlank()) {
                entryTemplate.put("comment", remark);
            }
            trip.put("vehicle", vehicle).put("tripexpenseitem_number", tripItem).put("tripentryarea_number", areaNumber);
            var entries = trip.putArray("entryentity");
            BigDecimal total = addTravelEntry(entries, entryTemplate, line.get("transportAmount"),
                    options.path("transportExpenseItemByVehicle").path(vehicle), taxRates);
            total = total.add(addTravelEntry(entries, entryTemplate, line.get("lodgingAmount"), fixedItems.path("lodging"), taxRates));
            total = total.add(addTravelEntry(entries, entryTemplate, line.get("otherAmount"), fixedItems.path("other"), taxRates));
            if (index == 0) {
                total = total.add(addTravelEntry(entries, entryTemplate, fields.get("mealAllowance"), fixedItems.path("meal"), taxRates));
                total = total.add(addTravelEntry(entries, entryTemplate, fields.get("localTransportAllowance"),
                        fixedItems.path("localTransport"), taxRates));
                total = total.add(addTravelEntry(entries, entryTemplate, fields.get("additionalExpenseAmount"),
                        fixedItems.path("other"), taxRates));
            }
            if (entries.isEmpty()) {
                throw new IllegalArgumentException("Travel detail " + (index + 1) + " has no reimbursable amounts");
            }
            putTravelNumber(trip, "triporiamount", total);
            putTravelNumber(trip, "tripamount", total);
            grandTotal = grandTotal.add(total);
        }
        addReceiverEntry(data, fields, config.path("receiverEntry"), grandTotal);
        return payload;
    }

    private static BigDecimal addTravelEntry(ArrayNode entries, ObjectNode template, Object value,
                                             JsonNode item, JsonNode taxRates) {
        BigDecimal amount = value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
        if (amount.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        amount = amount.setScale(2, RoundingMode.HALF_UP);
        String itemNumber = requiredText(item.textValue(), "expenseitem_number");
        BigDecimal taxRate = new BigDecimal(taxRates.path(itemNumber).asText("0"));
        BigDecimal netAmount = taxRate.signum() > 0
                ? amount.divide(BigDecimal.ONE.add(taxRate.movePointLeft(2)), 2, RoundingMode.HALF_UP)
                : amount;
        var entry = template.deepCopy().put("expenseitem_number", itemNumber);
        putTravelNumber(entry, "notaxamount", netAmount);
        putTravelNumber(entry, "taxrate", taxRate);
        putTravelNumber(entry, "taxamount", amount.subtract(netAmount));
        putTravelNumber(entry, "orientryamount", amount);
        putTravelNumber(entry, "entryamount", amount);
        entries.add(entry);
        return amount;
    }

    private static void putTravelNumber(ObjectNode node, String field, BigDecimal number) {
        String plain = number.stripTrailingZeros().toPlainString();
        BigDecimal decimal = new BigDecimal(plain);
        if (plain.equals(decimal.toString())) {
            node.put(field, decimal);
        } else {
            // Jackson's default decimal serializer uses exponent notation for very small numbers.
            node.putRawValue(field, new RawValue(plain));
        }
    }

    private static void addReceiverEntry(ObjectNode data, Map<String, Object> fields, JsonNode config,
                                         BigDecimal total) {
        if (!config.isObject() || config.isEmpty()
                || !(fields.get("payee") instanceof String payee) || payee.isBlank()) {
            return;
        }
        String entryName = requiredText(config.path("entryName").textValue(), "receiverEntry.entryName");
        var mapping = config.path("fields");
        var entry = data.putArray(entryName).addObject();
        entry.put(mapping.path("payee").asText("payername"), payee);
        entry.put("payertype", config.path("payeeType").asText("bd_supplier"));
        if (fields.get("bankAccount") instanceof String account && !account.isBlank()) {
            entry.put(mapping.path("bankAccount").asText("payeraccount"), account);
        }
        if (fields.get("accountName") instanceof String accountName && !accountName.isBlank()) {
            entry.put(mapping.path("accountName").asText("payeraccountname"), accountName);
        }
        entry.put(mapping.path("amount").asText("oricreceiveamount"), total.toPlainString());
        var constants = config.path("constants");
        if (constants.isObject() && !constants.isEmpty()) {
            constants.fields().forEachRemaining(field -> {
                var value = field.getValue();
                if (value.isObject() || value.isArray()) {
                    entry.set(field.getKey(), value.deepCopy());
                } else if (value.isTextual() && !value.asText().isBlank()) {
                    entry.put(field.getKey(), value.asText());
                }
            });
        }
    }

    private static String requiredText(Object value, String name) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("Missing Kingdee expense field: " + name);
        }
        return text;
    }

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
