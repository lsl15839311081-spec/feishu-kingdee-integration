package cn.team.integration;

import cn.team.integration.Models.*;
import cn.team.integration.business.assets.AssetsService;
import cn.team.integration.business.finance.FinanceService;
import cn.team.integration.business.supply.SupplyService;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApprovalSync {
    public record Result(String instanceId, Business businessType, ApprovalStatus approvalStatus,
                  String syncStatus, String documentNo) {}

    private final JdbcTemplate db;
    private final KingdeeClient kingdee;
    private final FinanceService finance;
    private final SupplyService supply;
    private final AssetsService assets;

    ApprovalSync(JdbcTemplate db, KingdeeClient kingdee,
                 FinanceService finance, SupplyService supply, AssetsService assets) {
        this.db = db;
        this.kingdee = kingdee;
        this.finance = finance;
        this.supply = supply;
        this.assets = assets;
    }

    @Transactional
    public Result receive(Approval event, Function<Approval, DocumentRequest> mapDocument) {
        lock(event);
        return processLocked(event, mapDocument);
    }

    void lock(Approval event) {
        event.validate();
        String id = event.instanceId();
        // A primary-key upsert serializes concurrent deliveries, including the first delivery.
        db.update("""
                INSERT INTO sync_record(instance_id,business_type,approval_status,sync_status)
                VALUES(?,?,?,'RECEIVED') ON DUPLICATE KEY UPDATE instance_id=?
                """, id, event.businessType().name(), event.status().name(), id);
        if (result(id).businessType() != event.businessType())
            throw new IllegalArgumentException("Business type changed");
    }

    Result processLocked(Approval event, Function<Approval, DocumentRequest> mapDocument) {
        String id = event.instanceId();
        Approval approval = switch (event.businessType()) {
            case EXPENSE, PAYMENT -> finance.loadApproval(id);
            case PROCUREMENT, INVENTORY -> supply.loadApproval(id);
            case ASSET, BUDGET -> assets.loadApproval(id);
        };
        if (!id.equals(approval.instanceId()) || event.businessType() != approval.businessType())
            throw new IllegalArgumentException("Approval details do not match the event");
        // Always reconcile before attempting another save.
        var existing = kingdee.findByApproval(id);
        if (approval.status() != ApprovalStatus.APPROVED)
            return update(approval, existing.isPresent() ? "REVIEW_REQUIRED" : "SKIPPED",
                    existing.map(Document::documentNo).orElse(null));
        var request = mapDocument.apply(approval);
        if (existing.isPresent()) {
            var doc = existing.get();
            boolean unchanged = request != null && doc.source().equals(request);
            if (approval.businessType() == Business.PROCUREMENT)
                unchanged = doc.source().fields().getOrDefault("sourceApprovalFields", doc.source().fields())
                        .equals(approval.fields());
            return update(approval, unchanged ? "SAVED" : "REVIEW_REQUIRED",
                    doc.documentNo());
        }
        if (request == null)
            return update(approval, "AWAITING_MODULE", null);
        if (!id.equals(request.instanceId()) || approval.businessType() != request.businessType())
            throw new IllegalArgumentException("Document does not match approval");
        var doc = kingdee.saveForApproval(request);
        return update(approval, "SAVED", doc.documentNo());
    }

    Result result(String id) {
        return db.query("SELECT * FROM sync_record WHERE instance_id=?", (rs, n) ->
                new Result(rs.getString("instance_id"), Business.valueOf(rs.getString("business_type")),
                ApprovalStatus.valueOf(rs.getString("approval_status")), rs.getString("sync_status"),
                rs.getString("document_no")), id).stream().findFirst().orElseThrow();
    }

    Result update(Approval a, String status, String no) {
        db.update("UPDATE sync_record SET approval_status=?,sync_status=?,document_no=? WHERE instance_id=?",
                a.status().name(), status, no, a.instanceId());
        return new Result(a.instanceId(), a.businessType(), a.status(), status, no);
    }
}
