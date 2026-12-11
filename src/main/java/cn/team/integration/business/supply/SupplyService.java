package cn.team.integration.business.supply;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import org.springframework.stereotype.Service;

@Service
public class SupplyService {
    private final FeishuClient feishu;

    public SupplyService(FeishuClient feishu) {
        this.feishu = feishu;
    }

    /** Loads an approval for this module before business-specific processing. */
    public Approval loadApproval(String instanceId) {
        Approval approval = feishu.getApproval(instanceId);
        if (approval.businessType() != Business.PROCUREMENT && approval.businessType() != Business.INVENTORY) {
            throw new IllegalArgumentException("Expected PROCUREMENT or INVENTORY");
        }
        return approval;
    }
}
