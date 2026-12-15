package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.business.finance.FinanceMockDocuments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockApprovalEvents {
    private final ApprovalSync sync;
    private final MockClients mock;
    private final FinanceMockDocuments finance;

    MockApprovalEvents(ApprovalSync sync, MockClients mock, FinanceMockDocuments finance) {
        this.sync = sync;
        this.mock = mock;
        this.finance = finance;
    }

    @Transactional
    public ApprovalSync.Result receive(Approval approval, boolean simulateLostResponse) {
        sync.lock(approval);
        mock.trigger(approval);
        boolean loseResponse = simulateLostResponse && mock.findByApproval(approval.instanceId()).isEmpty();
        var result = sync.processLocked(approval, finance::mapForSync);
        if (loseResponse && "SAVED".equals(result.syncStatus()))
            return sync.update(approval, "UNKNOWN", null);
        return result;
    }
}
