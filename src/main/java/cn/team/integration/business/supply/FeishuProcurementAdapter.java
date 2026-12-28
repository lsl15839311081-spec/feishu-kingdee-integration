package cn.team.integration.business.supply;

import cn.team.integration.Models.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Converts the provided procurement template's widget IDs into the shared DTO. */
@Service
public class FeishuProcurementAdapter {
    private final ObjectMapper json;
    public FeishuProcurementAdapter(ObjectMapper json) { this.json = json; }

    public Approval normalize(JsonNode payload, String applicantId) {
        String instance = required(payload.path("instance_code"), "instance_code");
        String template = required(payload.path("approval_code"), "approval_code");
        ApprovalStatus status;
        try { status = ApprovalStatus.valueOf(required(payload.path("status"), "status")); }
        catch (IllegalArgumentException error) { throw new IllegalArgumentException("Unsupported approval status", error); }
        String applicant = payload.path("user_id").asText("").trim();
        if (applicant.isEmpty()) applicant = payload.path("open_id").asText("").trim();
        if (applicant.isEmpty()) applicant = applicantId == null ? "" : applicantId.trim();
        if (applicant.isEmpty()) throw new IllegalArgumentException("Applicant is missing; provide user_id, open_id or applicantId");

        JsonNode form = payload.path("form");
        if (form.isTextual()) {
            try { form = json.readTree(form.asText()); }
            catch (JsonProcessingException error) { throw new IllegalArgumentException("Invalid form JSON", error); }
        }
        Map<String, JsonNode> controls = controls(form);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("approvalCode", template);
        copy(controls, fields, "widget17922882138500001", "procurementDepartment");
        copy(controls, fields, "widget17923765338180001", "projectName");
        copy(controls, fields, "widget16510608596030001", "necessity");
        copy(controls, fields, "widget17923766805550001", "estimatedPrice");
        copy(controls, fields, "widget17923766912240001", "purchaseCycle");
        copy(controls, fields, "widget17923770759770001", "purchaseMethod");
        copy(controls, fields, "widget17923770970890001", "purchaseMethodReason");
        copy(controls, fields, "widget17923771187020001", "involvesWarehouse");
        JsonNode date = controls.get("widget16510608918180001");
        String dateText = required(date, "Expected delivery time");
        try { fields.put("expectedDeliveryDate", LocalDate.parse(dateText).toString()); }
        catch (DateTimeParseException error) {
            try { fields.put("expectedDeliveryDate", OffsetDateTime.parse(dateText).toLocalDate().toString()); }
            catch (DateTimeParseException invalid) { throw new IllegalArgumentException("Invalid expected delivery time", invalid); }
        }
        JsonNode rows = controls.get("widget16510609006710001");
        if (rows == null || !rows.isArray() || rows.isEmpty()) throw new IllegalArgumentException("Expense rows are required");
        var items = new ArrayList<Map<String,Object>>();
        for (JsonNode row : rows) {
            var cells = controls(row);
            Map<String,Object> item = new LinkedHashMap<>();
            copy(cells, item, "widget17923890007680001", "expenseItem");
            // The 2026-12-28 form uses a "引用多维表格" control inside the
            // detail row. Feishu returns its referenced fields as flat child
            // controls in the approval instance: code, name, unit, model, etc.
            copy(cells, item, "widget17984347899700001", "materialCode");
            copy(cells, item, "widget17984347899710001", "materialName");
            copy(cells, item, "widget17984347899730001", "purchaseUnit");
            copy(cells, item, "widget17984347899730002", "specification");
            // Keep the old manual widget IDs as a fallback for saved/test
            // samples and approvals submitted before the form was republished.
            if(!item.containsKey("materialCode"))
                copy(cells, item, "widget17923823789520001", "materialCode");
            if(!item.containsKey("materialName"))
                copy(cells, item, "widget16510609105290001", "materialName");
            if(!item.containsKey("specification"))
                copy(cells, item, "widget16510609161480001", "specification");
            copy(cells, item, "widget16510609215120001", "quantity");
            copy(cells, item, "widget16510609358260001", "submittedAmount");
            items.add(item);
        }
        fields.put("items", items);
        return new Approval(instance, Business.PROCUREMENT, status, applicant, fields);
    }

    private Map<String,JsonNode> controls(JsonNode list) {
        if (list == null || !list.isArray()) throw new IllegalArgumentException("Expected an array of form controls");
        Map<String,JsonNode> result = new LinkedHashMap<>();
        for (JsonNode control : list) {
            String id = required(control.path("id"), "Control id");
            if (result.putIfAbsent(id, control.path("value")) != null)
                throw new IllegalArgumentException("Duplicate control id");
        }
        return result;
    }

    private void copy(Map<String,JsonNode> source, Map<String,Object> target, String id, String key) {
        JsonNode value = source.get(id);
        if (value != null && !value.isMissingNode() && !value.isNull())
            target.put(key, json.convertValue(value, Object.class));
    }

    private static String required(JsonNode value, String label) {
        if (value == null || !value.isTextual() || value.asText().isBlank())
            throw new IllegalArgumentException(label + " is required");
        return value.asText().trim();
    }
}
