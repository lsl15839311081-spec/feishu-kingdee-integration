package cn.team.integration;

import cn.team.integration.Models.*;
import cn.team.integration.business.assets.AssetsService;
import cn.team.integration.business.finance.FinanceService;
import cn.team.integration.business.supply.SupplyService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class ApprovalSync {
    record Result(String instanceId, Business businessType, ApprovalStatus approvalStatus,
                  String syncStatus, String documentNo) {}

    private final JdbcTemplate db;
    private final MockClients mock;
    private final KingdeeClient kingdee;
    private final FinanceService finance;
    private final SupplyService supply;
    private final AssetsService assets;

    ApprovalSync(JdbcTemplate db, MockClients mock, KingdeeClient kingdee,
                 FinanceService finance, SupplyService supply, AssetsService assets) {
        this.db = db;
        this.mock = mock;
        this.kingdee = kingdee;
        this.finance = finance;
        this.supply = supply;
        this.assets = assets;
    }

    @Transactional
    public Result receive(Approval event, boolean lostResponse) {
        MockClients.validate(event);
        String id = event.instanceId();
        // A primary-key upsert serializes concurrent deliveries, including the first delivery.
        db.update("""
                INSERT INTO sync_record(instance_id,business_type,approval_status,sync_status)
                VALUES(?,?,?,'RECEIVED') ON DUPLICATE KEY UPDATE instance_id=?
                """, id, event.businessType().name(), event.status().name(), id);
        if (result(id).businessType() != event.businessType())
            throw new IllegalArgumentException("Business type changed");
        mock.trigger(event);
        Approval approval = switch (event.businessType()) {
            case EXPENSE, PAYMENT -> finance.loadApproval(id);
            case PROCUREMENT, INVENTORY -> supply.loadApproval(id);
            case ASSET, BUDGET -> assets.loadApproval(id);
        };
        // Always reconcile before attempting another save.
        var existing = kingdee.findByApproval(id);
        if (approval.status() != ApprovalStatus.APPROVED)
            return update(approval, existing.isPresent() ? "REVIEW_REQUIRED" : "SKIPPED",
                    existing.map(Document::documentNo).orElse(null));
        if (existing.isPresent()) {
            var doc = existing.get();
            Object original = doc.source().fields();
            if (approval.businessType() == Business.PROCUREMENT)
                original = doc.source().fields().getOrDefault("sourceApprovalFields", doc.source().fields());
            return update(approval, original.equals(approval.fields()) ? "SAVED" : "REVIEW_REQUIRED",
                    doc.documentNo());
        }
        if (approval.businessType() != Business.EXPENSE && approval.businessType() != Business.PROCUREMENT)
            return update(approval, "AWAITING_MODULE", null);
        var request = approval.businessType() == Business.PROCUREMENT
                ? supply.procurementRequest(approval)
                : new DocumentRequest(id, approval.businessType(), approval.fields());
        var doc = kingdee.saveForApproval(request);
        return lostResponse ? update(approval, "UNKNOWN", null) : update(approval, "SAVED", doc.documentNo());
    }

    Result result(String id) {
        return db.query("SELECT * FROM sync_record WHERE instance_id=?", (rs, n) ->
                new Result(rs.getString("instance_id"), Business.valueOf(rs.getString("business_type")),
                ApprovalStatus.valueOf(rs.getString("approval_status")), rs.getString("sync_status"),
                rs.getString("document_no")), id).stream().findFirst().orElseThrow();
    }

    private Result update(Approval a, String status, String no) {
        db.update("UPDATE sync_record SET approval_status=?,sync_status=?,document_no=? WHERE instance_id=?",
                a.status().name(), status, no, a.instanceId());
        return new Result(a.instanceId(), a.businessType(), a.status(), status, no);
    }
}
