package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockApprovalEvents {
    private final ApprovalSync sync;
    private final MockClients mock;
    private final cn.team.integration.business.supply.SupplyService supply;
    private final cn.team.integration.business.supply.MockInventoryService inventory;

    MockApprovalEvents(ApprovalSync sync, MockClients mock,
            cn.team.integration.business.supply.SupplyService supply,
            cn.team.integration.business.supply.MockInventoryService inventory) {
        this.sync = sync;
        this.mock = mock;
        this.supply = supply;
        this.inventory = inventory;
    }

    @Transactional
    public ApprovalSync.Result receive(Approval approval, boolean simulateLostResponse) {
        sync.lock(approval);
        mock.trigger(approval);
        return sync.processLocked(approval, this::mapExpense, simulateLostResponse);
    }

    private DocumentRequest mapExpense(Approval approval) {
        if (approval.businessType() == Business.PROCUREMENT) return supply.procurementRequest(approval);
        if (approval.businessType() == Business.INVENTORY) return inventory.request(approval);
        return approval.businessType() == Business.EXPENSE
                ? new DocumentRequest(approval.instanceId(), approval.businessType(), approval.fields())
                : null;
    }
}
