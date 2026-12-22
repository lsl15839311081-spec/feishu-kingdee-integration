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
        fields.put("actionType", required(find(controls, APPLICATION_TYPE, "申请类型"), "Application type"));
        copy(controls, fields, NECESSITY, "necessity", "必要性说明");
        copy(controls, fields, CHANGE_REASON, "changeReason", "变更原因");
        copy(controls, fields, TRANSFER_IN_DEPARTMENT, "transferInDepartment", "转入部门");
        copy(controls, fields, NEW_RESPONSIBLE_PERSON, "newResponsiblePerson", "新责任人");
        copy(controls, fields, STORAGE_LOCATION, "storageLocation", "存放地点");
        copy(controls, fields, RELATED_APPROVAL, "relatedApprovalRequired", "是否需要相关人员审批");

        JsonNode rows = find(controls, DETAILS, "明细");
        if (rows == null || !rows.isArray() || rows.isEmpty())
            throw new IllegalArgumentException("Asset details are required");
        List<Map<String,Object>> assets = new ArrayList<>();
        for (JsonNode row : rows) {
            Map<String,JsonNode> cells = controls(row);
            Map<String,Object> asset = new LinkedHashMap<>();
            copy(cells, asset, ASSET_CODE, "assetCode", "资产编码");
            copy(cells, asset, ASSET_NAME, "assetName", "资产名称");
            copy(cells, asset, MODEL, "model", "型号");
            copy(cells, asset, MODEL_REMARK, "modelRemark", "备注(型号)");
            copy(cells, asset, QUANTITY, "quantity", "本次申请数量", "数量");
            copy(cells, asset, EXPECTED_USE_TIME, "expectedUseTime", "预计使用时间");
            copy(cells, asset, USE_DEPARTMENT, "useDepartment", "使用部门");
            copy(cells, asset, RESPONSIBLE_PERSON, "responsiblePerson", "责任人");
            copy(cells, asset, REMARK, "remark", "备注");
            assets.add(asset);
        }
        fields.put("assets", assets);
        return new Approval(instance, Business.ASSET, status, applicant, fields);
    }

    private Map<String,JsonNode> controls(JsonNode list) {
        if (list == null || !list.isArray())
            throw new IllegalArgumentException("Expected an array of form controls");
        Map<String,JsonNode> result = new LinkedHashMap<>();
        Map<String,JsonNode> byLabel = new LinkedHashMap<>();
        Map<String,Integer> labelCounts = new LinkedHashMap<>();
        for (JsonNode control : list) {
            String id = required(control.path("id"), "Control id");
            if (result.putIfAbsent(id, control.path("value")) != null)
                throw new IllegalArgumentException("Duplicate control id");
            String label = label(control.path("name").asText(""));
            if (!label.isEmpty()) {
                byLabel.putIfAbsent(label, control.path("value"));
                labelCounts.merge(label, 1, Integer::sum);
            }
        }
        for (Map.Entry<String,JsonNode> entry : byLabel.entrySet()) {
            if (labelCounts.get(entry.getKey()) == 1) result.put("name:" + entry.getKey(), entry.getValue());
        }
        return result;
    }

    private static JsonNode find(Map<String,JsonNode> controls, String id, String... labels) {
        JsonNode byId = controls.get(id);
        if (byId != null) return byId;
        for (String alias : labels) {
            JsonNode byLabel = controls.get("name:" + label(alias));
            if (byLabel != null) return byLabel;
        }
        return null;
    }

    private static String label(String value) {
        return value == null ? "" : value.trim()
                .replace('（', '(').replace('）', ')')
                .replaceAll("[:：]+$", "").trim();
    }

    private void copy(Map<String,JsonNode> source, Map<String,Object> target, String id, String key, String... labels) {
        JsonNode value = find(source, id, labels);
        if (value != null && !value.isMissingNode() && !value.isNull())
            target.put(key, json.convertValue(value, Object.class));
    }

    private static String required(JsonNode value, String label) {
        if (value == null || !value.isTextual() || value.asText().isBlank())
            throw new IllegalArgumentException(label + " is required");
        return value.asText().trim();
    }
}
