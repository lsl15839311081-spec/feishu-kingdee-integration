package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Document;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists the shared approval, document, task and call history.
 * Normal writes take part in the approval synchronization transaction.
 */
@Service
class ApprovalJournal {
    record Attempt(long taskId, int number) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;

    ApprovalJournal(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    Attempt begin(Approval approval) {
        saveApproval(approval);
        String key = taskKey(approval);
        String payload = encode(approval);
        db.update("""
                INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,request_payload)
                VALUES(?,?,'APPROVAL','FEISHU','KINGDEE','PROCESSING',?)
                ON DUPLICATE KEY UPDATE retry_count=retry_count+1,status='PROCESSING',
                    request_payload=?,last_error=NULL,next_retry_at=NULL,updated_at=CURRENT_TIMESTAMP
                """, key, approval.instanceId(), payload, payload);
        return attempt(key);
    }

    void saveApproval(Approval approval) {
        String code = optionalText(approval.fields().get("approvalCode"));
        String payload = encode(approval);
        db.update("""
                INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
                VALUES(?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE approval_code=COALESCE(?,approval_code),business_type=?,applicant_id=?,
                    approval_status=?,raw_payload=?,updated_at=CURRENT_TIMESTAMP
                """, approval.instanceId(), code, approval.businessType().name(), approval.applicantId(),
                approval.status().name(), payload, code, approval.businessType().name(), approval.applicantId(),
                approval.status().name(), payload);
    }

    void recordDocument(Approval approval, Document document) {
        var source = document.source();
        // The mock contract does not always carry an organization or form identifier.
        String organization = optionalText(source.fields().get("organizationCode"));
        String form = source.target() == null ? null : optionalText(source.target().formId());
        db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,
                    document_no,document_status)
                VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE document_status=?,updated_at=CURRENT_TIMESTAMP
                """, approval.instanceId(), organization == null ? "" : organization, form == null ? "" : form,
                document.documentNo(), document.status(), document.status());
    }

    void log(Attempt attempt, String operation, String outcome, String error, long durationMs) {
        db.update("""
                INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message,duration_ms)
                VALUES(?,?,?,?,?,?)
                """, attempt.taskId(), attempt.number(), operation, outcome, error, durationMs);
    }

    void finish(Attempt attempt, String status, String error, long durationMs) {
        db.update("""
                UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP
                WHERE id=?
                """, status, error, attempt.taskId());
        log(attempt, "APPROVAL_SYNC", status, error, durationMs);
    }

    /**
     * Called after a failed processing transaction has rolled back. Keep any
     * previously committed approval/result while appending the failed delivery.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Approval approval, String operation, String error, long durationMs) {
        String payload = encode(approval);
        db.update("""
                INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
                VALUES(?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE instance_id=?
                """, approval.instanceId(), optionalText(approval.fields().get("approvalCode")),
                approval.businessType().name(), approval.applicantId(), approval.status().name(), payload,
                approval.instanceId());
        String key = taskKey(approval);
        // Leave the previous committed task outcome intact after a failed edit/replay.
        db.update("""
                INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,request_payload,last_error)
                VALUES(?,?,'APPROVAL','FEISHU','KINGDEE','FAILED',?,?)
                ON DUPLICATE KEY UPDATE retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
                """, key, approval.instanceId(), payload, error);
        var attempt = attempt(key);
        log(attempt, operation, "FAILED", error, durationMs);
        log(attempt, "APPROVAL_SYNC", "FAILED", error, durationMs);
    }

    private Attempt attempt(String key) {
        return db.queryForObject("SELECT id,retry_count FROM sync_task WHERE task_key=?",
                (rs, row) -> new Attempt(rs.getLong("id"), rs.getInt("retry_count") + 1), key);
    }

    private String encode(Approval approval) {
        try {
            return json.writeValueAsString(approval);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialize approval", e);
        }
    }

    private static String taskKey(Approval approval) {
        return "APPROVAL:" + approval.instanceId();
    }

    private static String optionalText(Object value) {
        return value instanceof String text && !Models.invalidId(text) ? text : null;
    }
}
