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

    MockApprovalEvents(ApprovalSync sync, MockClients mock) {
        this.sync = sync;
        this.mock = mock;
    }

    @Transactional
    public ApprovalSync.Result receive(Approval approval, boolean simulateLostResponse) {
        sync.lock(approval);
        mock.trigger(approval);
        boolean loseResponse = simulateLostResponse && mock.findByApproval(approval.instanceId()).isEmpty();
        var result = sync.processLocked(approval, this::mapExpense);
        if (loseResponse && "SAVED".equals(result.syncStatus()))
            return sync.update(approval, "UNKNOWN", null);
        return result;
    }

    private DocumentRequest mapExpense(Approval approval) {
        return approval.businessType() == Business.EXPENSE
                ? new DocumentRequest(approval.instanceId(), approval.businessType(), approval.fields())
                : null;
    }
}
