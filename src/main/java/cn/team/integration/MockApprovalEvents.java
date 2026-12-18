package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.DocumentRequest;
import cn.team.integration.business.assets.AssetsService;
import cn.team.integration.business.finance.FinanceMockDocuments;
import cn.team.integration.business.supply.SupplyService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockApprovalEvents {
    private final ApprovalSync sync;
    private final MockClients mock;
    private final FinanceMockDocuments finance;
    private final SupplyService supply;
    private final AssetsService assets;

    MockApprovalEvents(ApprovalSync sync, MockClients mock, FinanceMockDocuments finance,
                       SupplyService supply, AssetsService assets) {
        this.sync = sync;
        this.mock = mock;
        this.finance = finance;
        this.supply = supply;
        this.assets = assets;
    }

    @Transactional
    public ApprovalSync.Result receive(Approval approval, boolean simulateLostResponse) {
        sync.lock(approval);
        mock.trigger(approval);
        return sync.processLocked(approval, this::mapDocument, simulateLostResponse);
    }

    private DocumentRequest mapDocument(Approval approval) {
        return switch (approval.businessType()) {
            case EXPENSE, PAYMENT -> finance.mapForSync(approval);
            case PROCUREMENT -> supply.procurementRequest(approval);
            case ASSET -> assets.mapDocument(approval);
            case INVENTORY, BUDGET -> null;
        };
    }
}
