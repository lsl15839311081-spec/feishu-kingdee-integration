package cn.team.integration.business.assets;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import cn.team.integration.Models.DocumentTarget;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AssetsService {
    private final FeishuClient feishu;

    public AssetsService(FeishuClient feishu) {
        this.feishu = feishu;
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

        String actionValue = Fields.text(fields, "actionType");
        AssetAction action = actionValue == null ? AssetAction.REQUISITION : AssetAction.parse(actionValue);
        String assetCode = Fields.text(fields, "assetCode");
        String assetName = Fields.text(fields, "assetName");
        if (assetCode == null && assetName == null)
            throw new IllegalArgumentException("Missing assetCode or assetName");
        Integer quantity = Fields.positiveInteger(fields, "quantity");
        switch (action) {
            case REQUISITION -> {
                if (quantity == null) throw new IllegalArgumentException("Missing quantity");
            }
            case CHANGE -> {
                if (assetCode == null) throw new IllegalArgumentException("Missing assetCode");
                if (Fields.text(fields, "changeReason") == null)
                    throw new IllegalArgumentException("Missing changeReason");
                if (Fields.empty(fields.get("changes"))) throw new IllegalArgumentException("Missing changes");
            }
            case DISPOSAL -> {
                if (assetCode == null) throw new IllegalArgumentException("Missing assetCode");
                if (Fields.text(fields, "disposalMethod") == null)
                    throw new IllegalArgumentException("Missing disposalMethod");
                if (Fields.text(fields, "disposalReason") == null)
                    throw new IllegalArgumentException("Missing disposalReason");
            }
        }

        Map<String,Object> mapped = new LinkedHashMap<>(fields);
        mapped.put("actionType", action.name());
        Map<String,Object> line = new LinkedHashMap<>();
        if (assetCode != null) line.put("assetCode", assetCode);
        if (assetName != null) line.put("assetName", assetName);
        if (quantity != null) line.put("quantity", quantity);
        return new DocumentRequest(approval.instanceId(), approval.businessType(), mapped,
                new DocumentTarget(action.formId(), null), List.of(line));
    }
}
