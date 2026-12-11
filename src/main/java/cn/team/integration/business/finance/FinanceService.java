package cn.team.integration.business.finance;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import org.springframework.stereotype.Service;

@Service
public class FinanceService {
    private final FeishuClient feishu;

    public FinanceService(FeishuClient feishu) {
        this.feishu = feishu;
    }

    /** Loads an approval for this module before business-specific processing. */
    public Approval loadApproval(String instanceId) {
        Approval approval = feishu.getApproval(instanceId);
        if (approval.businessType() != Business.EXPENSE && approval.businessType() != Business.PAYMENT) {
            throw new IllegalArgumentException("Expected EXPENSE or PAYMENT");
        }
        return approval;
    }
}
