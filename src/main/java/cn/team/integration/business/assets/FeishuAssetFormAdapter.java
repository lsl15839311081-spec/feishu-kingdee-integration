package cn.team.integration.business.assets;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Converts raw Feishu fixed-asset approval details into the shared Approval DTO
 * using the widget IDs from examples/asset-template-fields.json.
 */
@Service
public class FeishuAssetFormAdapter {
    private static final String APPLICATION_TYPE = "widget17924688298740001";
    private static final String NECESSITY = "widget17929810277590001";
    private static final String DETAILS = "widget17932385821610001";
    private static final String ASSET_CODE = "widget17924688735960001";
    private static final String ASSET_NAME = "widget17924688845920001";
    private static final String MODEL = "widget17931593246850001";
    private static final String MODEL_REMARK = "widget17931593494370001";
    private static final String QUANTITY = "widget17924689041810001";
    private static final String EXPECTED_USE_TIME = "widget17927346559620001";
    private static final String USE_DEPARTMENT = "widget17924689160910001";
    private static final String RESPONSIBLE_PERSON = "widget17954275153760001";
    private static final String REMARK = "widget17956641704770001";
    private static final String CHANGE_REASON = "widget17924689536360001";
    private static final String TRANSFER_IN_DEPARTMENT = "widget17924689717810001";
    private static final String NEW_RESPONSIBLE_PERSON = "widget17924689840370001";
    private static final String STORAGE_LOCATION = "widget17924837495700001";
    private static final String RELATED_APPROVAL = "widget17923832549550001";

    private final ObjectMapper json;

    public FeishuAssetFormAdapter(ObjectMapper json) {
        this.json = json;
    }

    public Approval normalize(JsonNode payload, String applicantId) {
        if (payload == null) throw new IllegalArgumentException("Missing approval payload");
        JsonNode details = payload.path("details").isObject() ? payload.path("details") : payload;
        String instance = required(details.path("instance_code"), "instance_code");
        String template = required(details.path("approval_code"), "approval_code");
        ApprovalStatus status;
        try {
            status = ApprovalStatus.valueOf(required(details.path("status"), "status"));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Unsupported approval status", error);
        }
        String applicant = details.path("user_id").asText("").trim();
        if (applicant.isEmpty()) applicant = details.path("open_id").asText("").trim();
        if (applicant.isEmpty()) applicant = applicantId == null ? "" : applicantId.trim();
        if (applicant.isEmpty())
            throw new IllegalArgumentException("Applicant is missing; provide user_id, open_id or applicantId");

        JsonNode form = details.path("form");
        if (form.isTextual()) {
            try {
                form = json.readTree(form.asText());
            } catch (JsonProcessingException error) {
                throw new IllegalArgumentException("Invalid form JSON", error);
            }
        }
        Map<String,JsonNode> controls = controls(form);
        Map<String,Object> fields = new LinkedHashMap<>();
        fields.put("approvalCode", template);
        fields.put("actionType", required(controls.get(APPLICATION_TYPE), "Application type"));
        copy(controls, fields, NECESSITY, "necessity");
        copy(controls, fields, CHANGE_REASON, "changeReason");
        copy(controls, fields, TRANSFER_IN_DEPARTMENT, "transferInDepartment");
        copy(controls, fields, NEW_RESPONSIBLE_PERSON, "newResponsiblePerson");
        copy(controls, fields, STORAGE_LOCATION, "storageLocation");
        copy(controls, fields, RELATED_APPROVAL, "relatedApprovalRequired");

        JsonNode rows = controls.get(DETAILS);
        if (rows == null || !rows.isArray() || rows.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        List<Map<String,Object>> assets = new ArrayList<>();
        for (JsonNode row : rows) {
            Map<String,JsonNode> cells = controls(row);
            Map<String,Object> asset = new LinkedHashMap<>();
            copy(cells, asset, ASSET_CODE, "assetCode");
            copy(cells, asset, ASSET_NAME, "assetName");
            copy(cells, asset, MODEL, "model");
            copy(cells, asset, MODEL_REMARK, "modelRemark");
            copy(cells, asset, QUANTITY, "quantity");
            copy(cells, asset, EXPECTED_USE_TIME, "expectedUseTime");
            copy(cells, asset, USE_DEPARTMENT, "useDepartment");
            copy(cells, asset, RESPONSIBLE_PERSON, "responsiblePerson");
            copy(cells, asset, REMARK, "remark");
            assets.add(asset);
        }
        fields.put("assets", assets);
        return new Approval(instance, Business.ASSET, status, applicant, fields);
    }

    private Map<String,JsonNode> controls(JsonNode list) {
        if (list == null || !list.isArray())
            throw new IllegalArgumentException("Expected an array of form controls");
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
