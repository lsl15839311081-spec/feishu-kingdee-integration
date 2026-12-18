package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${JOURNAL_TEST_URL:jdbc:h2:mem:journal-check;MODE=MySQL;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${JOURNAL_TEST_USER:sa}",
        "spring.datasource.password=${JOURNAL_TEST_PASSWORD:}"
})
class ApprovalJournalTest {
    @Autowired private MockApprovalEvents events;
    @Autowired private MockClients mock;
    @Autowired private ApprovalSync sync;
    @Autowired private JdbcTemplate db;

    @Test
    void lostResponseAndReplaysHaveOneConfirmedRelationAndSeparateAttempts() {
        Approval approval = sample();
        String id = approval.instanceId();
        assertEquals("UNKNOWN", events.receive(approval, true).syncStatus());
        assertEquals("UNKNOWN", taskStatus(id));
        assertEquals(0, count("SELECT COUNT(*) FROM document_relation WHERE instance_id=?", id));
        assertEquals("SAVE_RESPONSE_LOST", db.queryForObject(
                "SELECT last_error FROM sync_task WHERE instance_id=?", String.class, id));

        var confirmed = events.receive(approval, true);
        assertEquals("SAVED", confirmed.syncStatus());
        assertEquals(confirmed.documentNo(), db.queryForObject(
                "SELECT document_no FROM document_relation WHERE instance_id=?", String.class, id));
        assertEquals(confirmed.documentNo(), events.receive(approval, false).documentNo());
        var canceled = new Approval(id, approval.businessType(), ApprovalStatus.CANCELED,
                approval.applicantId(), approval.fields());
        assertEquals("REVIEW_REQUIRED", events.receive(canceled, false).syncStatus());

        assertEquals("CANCELED", db.queryForObject(
                "SELECT approval_status FROM approval_record WHERE instance_id=?", String.class, id));
        assertEquals("REVIEW_REQUIRED", taskStatus(id));
        assertEquals(3, count("SELECT retry_count FROM sync_task WHERE instance_id=?", id));
        assertEquals(1, count("SELECT COUNT(*) FROM document_relation WHERE instance_id=?", id));
        assertEquals(1, count("""
                SELECT COUNT(*) FROM sync_log WHERE task_id=(SELECT id FROM sync_task WHERE instance_id=?)
                    AND operation='SAVE_DOCUMENT'
                """, id));
        assertEquals(4, count("""
                SELECT COUNT(*) FROM sync_log WHERE task_id=(SELECT id FROM sync_task WHERE instance_id=?)
                    AND operation='APPROVAL_SYNC'
                """, id));
    }

    @Test
    void failedBusinessMappingRollsBackAndRecordsFailureForReplay() {
        Approval approval = sample();
        String id = approval.instanceId();
        mock.trigger(approval);
        assertThrows(IllegalArgumentException.class, () -> sync.receive(approval, input -> {
            throw new IllegalArgumentException("Invalid mapping");
        }));
        assertThrows(NoSuchElementException.class, () -> sync.result(id));
        assertEquals("FAILED", taskStatus(id));
        assertEquals(1, count("""
                SELECT COUNT(*) FROM sync_log WHERE task_id=(SELECT id FROM sync_task WHERE instance_id=?)
                    AND operation='MAP_DOCUMENT' AND outcome='FAILED'
                """, id));
        assertEquals(0, count("SELECT COUNT(*) FROM document_relation WHERE instance_id=?", id));

        var result = sync.receive(approval, input ->
                new DocumentRequest(input.instanceId(), input.businessType(), input.fields()));
        assertEquals("SAVED", result.syncStatus());
        assertEquals("SAVED", taskStatus(id));
        assertEquals(1, count("SELECT retry_count FROM sync_task WHERE instance_id=?", id));
        assertEquals(1, count("SELECT COUNT(*) FROM document_relation WHERE instance_id=?", id));

        assertThrows(IllegalArgumentException.class, () -> sync.receive(approval, input -> {
            throw new IllegalArgumentException("Invalid edit");
        }));
        assertEquals(result.documentNo(), sync.result(id).documentNo());
        assertEquals("SAVED", taskStatus(id));
        assertEquals(2, count("SELECT retry_count FROM sync_task WHERE instance_id=?", id));
        assertEquals(2, count("""
                SELECT COUNT(*) FROM sync_log WHERE task_id=(SELECT id FROM sync_task WHERE instance_id=?)
                    AND operation='MAP_DOCUMENT' AND outcome='FAILED'
                """, id));
    }

    @Test
    void existingLegacyRecordIsReconciledOnReplay() {
        Approval approval = sample();
        String id = approval.instanceId();
        mock.trigger(approval);
        var doc = mock.saveForApproval(new DocumentRequest(id, approval.businessType(), approval.fields()));
        db.update("""
                INSERT INTO sync_record(instance_id,business_type,approval_status,sync_status,document_no)
                VALUES(?,'EXPENSE','APPROVED','SAVED',?)
                """, id, doc.documentNo());

        assertEquals(doc.documentNo(), events.receive(approval, false).documentNo());
        assertEquals(doc.documentNo(), db.queryForObject(
                "SELECT document_no FROM document_relation WHERE instance_id=?", String.class, id));
        assertEquals(1, count("SELECT COUNT(*) FROM approval_record WHERE instance_id=?", id));
        assertEquals("SAVED", taskStatus(id));
    }

    private Approval sample() {
        return new Approval("JOURNAL-" + UUID.randomUUID(), Business.EXPENSE, ApprovalStatus.APPROVED,
                "TEST_USER", Map.of("amount", 120, "approvalCode", "TEST_APPROVAL", "expenseType", "TRAVEL", "currency", "CNY"));
    }

    private int count(String sql, String id) {
        return db.queryForObject(sql, Integer.class, id);
    }

    private String taskStatus(String id) {
        return db.queryForObject("SELECT status FROM sync_task WHERE instance_id=?", String.class, id);
    }
}
