package cn.team.integration.business.assets;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import org.springframework.stereotype.Service;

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
}
