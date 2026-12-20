package cn.team.integration.business.finance;

import cn.team.integration.KingdeeClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.DocumentRequest;
import java.util.LinkedHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "integration.mode", havingValue = "mock")
public class FinanceMockDocuments {
    private final FinanceService finance;
    private final FinanceInvoices invoices;
    private final KingdeeClient kingdee;

    FinanceMockDocuments(FinanceService finance, FinanceInvoices invoices, KingdeeClient kingdee) {
        this.finance = finance;
        this.invoices = invoices;
        this.kingdee = kingdee;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public DocumentRequest mapForSync(Approval approval) {
        if (!FinanceService.supports(approval.businessType())) {
            return null;
        }
        var previous = kingdee.findByApproval(approval.instanceId());
        if (previous.isEmpty()) {
            var request = finance.mapDocument(approval);
            if (request != null) {
                invoices.claim(approval.instanceId(), FinanceInvoices.numbers(request.fields().get("invoiceNumbers")));
            }
            return request;
        }

        var stored = previous.get().source();
        if (stored.target() == null && stored.lines().isEmpty()
                && stored.fields().equals(approval.fields())
                && !stored.fields().containsKey("applicantId")) {
            return stored;
        }
        try {
            var request = finance.mapDocument(approval);
            if (request != null && !request.lines().isEmpty()) {
                // The earlier B mock embedded lines in fields.details.
                var legacyFields = new LinkedHashMap<>(request.fields());
                legacyFields.put("details", request.lines());
                if (stored.target() == null && stored.lines().isEmpty() && stored.fields().equals(legacyFields)) {
                    return stored;
                }
            }
            return request;
        } catch (IllegalArgumentException | FinanceInvoices.DuplicateInvoiceException e) {
            // ApprovalSync marks an existing document as REVIEW_REQUIRED when no mapping matches.
            return null;
        }
    }
}
