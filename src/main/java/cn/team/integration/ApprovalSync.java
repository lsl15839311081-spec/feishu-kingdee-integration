package cn.team.integration;

import cn.team.integration.Models.*;
import cn.team.integration.business.assets.AssetsService;
import cn.team.integration.business.finance.FinanceService;
import cn.team.integration.business.supply.SupplyService;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ApprovalSync {
    public record Result(String instanceId, Business businessType, ApprovalStatus approvalStatus,
                  String syncStatus, String documentNo) {}

    private final JdbcTemplate db;
    private final KingdeeClient kingdee;
    private final FinanceService finance;
    private final SupplyService supply;
    private final AssetsService assets;
    private final ApprovalJournal journal;

    ApprovalSync(JdbcTemplate db, KingdeeClient kingdee,
                 FinanceService finance, SupplyService supply, AssetsService assets, ApprovalJournal journal) {
        this.db = db;
        this.kingdee = kingdee;
        this.finance = finance;
        this.supply = supply;
        this.assets = assets;
        this.journal = journal;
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
        return processLocked(event, mapDocument, false);
    }

    Result processLocked(Approval event, Function<Approval, DocumentRequest> mapDocument,
                         boolean simulateLostResponse) {
        var attempt = journal.begin(event);
        String id = event.instanceId();
        long started = System.nanoTime();
        String operation = "FETCH_APPROVAL";
        long operationStarted = System.nanoTime();
        try {
            Approval approval = switch (event.businessType()) {
                case EXPENSE, PAYMENT -> finance.loadApproval(id);
                case PROCUREMENT, INVENTORY -> supply.loadApproval(id);
                case ASSET, BUDGET -> assets.loadApproval(id);
            };
            approval.validate();
            if (!id.equals(approval.instanceId()) || event.businessType() != approval.businessType())
                throw new IllegalArgumentException("Approval details do not match the event");
            journal.saveApproval(approval);
            journal.log(attempt, operation, "SUCCESS", null, elapsed(operationStarted));

            // Always reconcile before attempting another save.
            operation = "FIND_DOCUMENT";
            operationStarted = System.nanoTime();
            var existing = kingdee.findByApproval(id);
            journal.log(attempt, operation, existing.isPresent() ? "FOUND" : "NOT_FOUND", null,
                    elapsed(operationStarted));
            if (approval.status() != ApprovalStatus.APPROVED) {
                existing.ifPresent(doc -> journal.recordDocument(approval, doc));
                return finish(attempt, approval, existing.isPresent() ? "REVIEW_REQUIRED" : "SKIPPED",
                        existing.map(Document::documentNo).orElse(null), null, started);
            }

            operation = "MAP_DOCUMENT";
            operationStarted = System.nanoTime();
            var request = mapDocument.apply(approval);
            if (existing.isPresent()) {
                var doc = existing.get();
                journal.recordDocument(approval, doc);
                boolean unchanged = request != null && doc.source().equals(request);
                if (approval.businessType() == Business.PROCUREMENT || approval.businessType() == Business.INVENTORY)
                    unchanged = doc.source().fields().getOrDefault("sourceApprovalFields", doc.source().fields())
                            .equals(approval.fields());
                return finish(attempt, approval,
                        unchanged ? "SAVED" : "REVIEW_REQUIRED",
                        doc.documentNo(), null, started);
            }
            if (request == null)
                return finish(attempt, approval, "AWAITING_MODULE", null, null, started);
            if (!id.equals(request.instanceId()) || approval.businessType() != request.businessType())
                throw new IllegalArgumentException("Document does not match approval");

            operation = "SAVE_DOCUMENT";
            operationStarted = System.nanoTime();
            var doc = kingdee.saveForApproval(request);
            if (simulateLostResponse) {
                String error = "SAVE_RESPONSE_LOST";
                journal.log(attempt, operation, "UNKNOWN", error, elapsed(operationStarted));
                return finish(attempt, approval, "UNKNOWN", null, error, started);
            }
            journal.log(attempt, operation, "SUCCESS", null, elapsed(operationStarted));
            journal.recordDocument(approval, doc);
            return finish(attempt, approval, "SAVED", doc.documentNo(), null, started);
        } catch (RuntimeException failure) {
            recordFailureAfterRollback(event, operation, failure, elapsed(operationStarted));
            throw failure;
        }
    }

    private Result finish(ApprovalJournal.Attempt attempt, Approval approval, String status, String no,
                          String error, long started) {
        var result = update(approval, status, no);
        journal.finish(attempt, status, error, elapsed(started));
        return result;
    }

    private void recordFailureAfterRollback(Approval approval, String operation, RuntimeException failure,
                                            long durationMs) {
        // Preserve the atomic business transaction. A rolled-back attempt is
        // recorded separately without committing its partial business writes.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK)
                    journal.recordFailure(approval, operation, failure.getClass().getSimpleName(), durationMs);
            }
        });
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000;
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
