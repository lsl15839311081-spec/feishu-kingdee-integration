package cn.team.integration.business.assets;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import cn.team.integration.Models.DocumentTarget;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AssetsService {
    private final FeishuClient feishu;
    private final AssetCardQueryService assetCards;

    public AssetsService(FeishuClient feishu, AssetCardQueryService assetCards) {
        this.feishu = feishu;
        this.assetCards = assetCards;
    }

    /** Loads an approval for this module before business-specific processing. */
    public Approval loadApproval(String instanceId) {
        Approval approval = feishu.getApproval(instanceId);
        if (approval.businessType() != Business.ASSET && approval.businessType() != Business.BUDGET) {
            throw new IllegalArgumentException("Expected ASSET or BUDGET");
        }
        return approval;
    }

    /**
     * Maps an approved fixed-asset approval to the Kingdee document request.
     * Budget approvals do not create documents and return null.
     */
    public DocumentRequest mapDocument(Approval approval) {
        if (approval == null) throw new IllegalArgumentException("Missing approval");
        if (approval.businessType() != Business.ASSET) return null;
        Map<String,Object> fields = approval.fields();
        if (fields == null) throw new IllegalArgumentException("Missing asset fields");

        String actionValue = Fields.text(fields, "actionType", "申请类型");
        AssetAction action = actionValue == null ? AssetAction.REQUISITION : AssetAction.parse(actionValue);

        List<Map<String,Object>> lines = new ArrayList<>();
        for (Map<String,Object> row : assetRows(fields)) {
            String assetCode = Fields.text(row, "assetCode", "资产编码");
            String assetName = Fields.text(row, "assetName", "资产名称");
            if (assetCode == null && assetName == null)
                throw new IllegalArgumentException("Missing assetCode or assetName");
            Object modelValue = Fields.value(row, "model", "型号", "设备型号");
            AssetCard card = null;
            if (action == AssetAction.CHANGE || action == AssetAction.DISPOSAL) {
                card = assetCards.findUniqueExistingAsset(assetCode, assetName,
                        modelValue instanceof String value ? value : null);
                if (assetCode == null) assetCode = card.assetCode();
                if (assetName == null) assetName = card.assetName();
            }
            Integer quantity = Fields.positiveInteger(row, "quantity", "数量");
            if (action == AssetAction.REQUISITION && quantity == null)
                throw new IllegalArgumentException("Missing quantity");
            Map<String,Object> line = new LinkedHashMap<>();
            if (assetCode != null) line.put("assetCode", assetCode);
            if (assetName != null) line.put("assetName", assetName);
            if (card != null) putIfPresent(line, "cardNumber", card.cardNumber());
            putIfPresent(line, "model", modelValue);
            putIfPresent(line, "modelRemark", Fields.value(row, "备注(型号)", "modelRemark"));
            if (quantity != null) line.put("quantity", quantity);
            putIfPresent(line, "expectedUseTime", Fields.value(row, "expectedUseTime", "预计使用时间"));
            putIfPresent(line, "useDepartment", Fields.value(row, "useDepartment", "使用部门"));
            putIfPresent(line, "responsiblePerson", Fields.value(row, "responsiblePerson", "责任人"));
            putIfPresent(line, "remark", Fields.value(row, "备注", "remark"));
            lines.add(line);
        }
        if (lines.isEmpty()) throw new IllegalArgumentException("Missing asset details");

        switch (action) {
            case REQUISITION -> {}
            case CHANGE -> {
                if (Fields.text(fields, "changeReason", "变更原因", "必要性说明", "necessity") == null)
                    throw new IllegalArgumentException("Missing changeReason");
                Object changes = Fields.value(fields, "changes", "变更内容", "变更事项");
                if (changes != null) {
                    if (Fields.empty(changes)) throw new IllegalArgumentException("Missing changes");
                } else {
                    requireNonEmpty(fields, "Missing transferInDepartment", "transferInDepartment", "转入部门");
                    requireNonEmpty(fields, "Missing newResponsiblePerson", "newResponsiblePerson", "新责任人");
                    requireNonEmpty(fields, "Missing storageLocation", "storageLocation", "存放地点");
                }
            }
            case DISPOSAL -> {
                if (Fields.empty(Fields.value(fields, "storageLocation", "存放地点"))) {
                    if (Fields.text(fields, "disposalMethod", "处置方式") == null)
                        throw new IllegalArgumentException("Missing disposalMethod");
                    if (Fields.text(fields, "disposalReason", "处置原因", "必要性说明", "necessity") == null)
                        throw new IllegalArgumentException("Missing disposalReason");
                }
            }
        }

        Map<String,Object> mapped = new LinkedHashMap<>(fields);
        mapped.put("actionType", action.name());
        return new DocumentRequest(approval.instanceId(), approval.businessType(), mapped,
                new DocumentTarget(action.formId(), null), lines);
    }

    private static void putIfPresent(Map<String,Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }

    private static void requireNonEmpty(Map<String,Object> fields, String message, String... keys) {
        if (Fields.empty(Fields.value(fields, keys))) throw new IllegalArgumentException(message);
    }

    private static List<Map<String,Object>> assetRows(Map<String,Object> fields) {
        Object rawDetails = Fields.value(fields, "明细", "assets", "items", "assetItems");
        if (rawDetails == null) return List.of(fields);
        List<?> rawRows;
        if (rawDetails instanceof List<?> list) rawRows = list;
        else if (rawDetails instanceof Map<?,?> map) rawRows = List.of(map);
        else throw new IllegalArgumentException("Asset details must be a list");
        if (rawRows.isEmpty()) throw new IllegalArgumentException("Missing asset details");
        List<Map<String,Object>> rows = new ArrayList<>();
        for (Object raw : rawRows) {
            if (!(raw instanceof Map<?,?> map))
                throw new IllegalArgumentException("Each asset detail must be an object");
            Map<String,Object> row = new LinkedHashMap<>();
            for (Map.Entry<?,?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key))
                    throw new IllegalArgumentException("Asset detail keys must be strings");
                row.put(key, entry.getValue());
            }
            rows.add(row);
        }
        return rows;
    }
}
