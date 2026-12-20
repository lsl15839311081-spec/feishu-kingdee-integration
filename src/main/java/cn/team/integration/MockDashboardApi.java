package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.business.assets.BudgetCheckResult;
import cn.team.integration.business.assets.BudgetService;
import cn.team.integration.business.assets.AssetCard;
import cn.team.integration.business.assets.AssetCardQuery;
import cn.team.integration.business.assets.AssetCardQueryService;
import cn.team.integration.business.assets.BudgetBalanceSyncService;
import cn.team.integration.business.assets.BudgetSyncResult;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/mock/dashboard")
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockDashboardApi {
    private final JdbcTemplate db;
    private final BudgetService budget;

    private final AssetCardQueryService cards;
    private final BudgetBalanceSyncService budgetSync;

    MockDashboardApi(JdbcTemplate db, BudgetService budget, AssetCardQueryService cards, BudgetBalanceSyncService budgetSync) {
        this.db = db;
        this.budget = budget;
        this.cards = cards;
        this.budgetSync = budgetSync;
    }

    record Task(String instanceId, String businessType, String approvalStatus, String status,
                int retryCount, String documentNo, String updatedAt, String lastError) {}
    record StatusCount(String status, long count) {}
    record Overview(List<StatusCount> counts, List<Task> tasks) {}
    record Log(int attemptNo, String operation, String outcome, String errorMessage,
               Long durationMs, String createdAt) {}
    record Relation(String formId, String organizationCode, String documentNo, String documentStatus) {}
    record Detail(Task task, List<Log> logs, List<Relation> documents) {}

    private static final String TASKS = """
            SELECT t.instance_id,a.business_type,a.approval_status,t.status,t.retry_count,
                   s.document_no,t.updated_at,t.last_error
            FROM sync_task t JOIN approval_record a ON a.instance_id=t.instance_id
            LEFT JOIN sync_record s ON s.instance_id=t.instance_id
            WHERE t.task_type='APPROVAL'
            """;

    private Task readTask(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Task(rs.getString("instance_id"), rs.getString("business_type"),
                rs.getString("approval_status"), rs.getString("status"), rs.getInt("retry_count"),
                rs.getString("document_no"), rs.getTimestamp("updated_at").toLocalDateTime().toString(),
                rs.getString("last_error"));
    }

    @GetMapping("/tasks")
    Overview tasks() {
        var counts = db.query("""
                SELECT status,COUNT(*) AS total FROM sync_task
                WHERE task_type='APPROVAL' GROUP BY status
                """, (rs, row) -> new StatusCount(rs.getString("status"), rs.getLong("total")));
        var tasks = db.query(TASKS + " ORDER BY t.updated_at DESC,t.id DESC LIMIT 100", this::readTask);
        return new Overview(counts, tasks);
    }

    @GetMapping("/tasks/{instanceId}")
    Detail detail(@PathVariable String instanceId) {
        Task task = db.query(TASKS + " AND t.instance_id=?", this::readTask, instanceId)
                .stream().findFirst().orElseThrow();
        var logs = db.query("""
                SELECT l.attempt_no,l.operation,l.outcome,l.error_message,l.duration_ms,l.created_at
                FROM sync_log l JOIN sync_task t ON t.id=l.task_id
                WHERE t.task_type='APPROVAL' AND t.instance_id=?
                ORDER BY l.id DESC LIMIT 100
                """, (rs, row) -> new Log(rs.getInt("attempt_no"), rs.getString("operation"),
                rs.getString("outcome"), rs.getString("error_message"),
                rs.getObject("duration_ms", Long.class), rs.getTimestamp("created_at").toLocalDateTime().toString()),
                instanceId);
        var documents = db.query("""
                SELECT kingdee_form_id,kingdee_organization_code,document_no,document_status
                FROM document_relation WHERE instance_id=? ORDER BY id
                """, (rs, row) -> new Relation(rs.getString("kingdee_form_id"),
                rs.getString("kingdee_organization_code"), rs.getString("document_no"),
                rs.getString("document_status")), instanceId);
        return new Detail(task, logs, documents);
    }

    @PostMapping("/budget/check")
    BudgetCheckResult checkBudget(@RequestBody Approval approval) {
        return budget.check(approval);
    }

    record AssetQuery(String requesterDepartmentCode, String keyword) {}
    @PostMapping("/assets/query")
    Map<String,Object> queryAssets(@RequestBody AssetQuery query) {
        List<AssetCard> result=cards.findVisible(new AssetCardQuery(null,query.keyword(),null,null,null),query.requesterDepartmentCode());
        return Map.of("mock",true,"cards",result);
    }

    @PostMapping("/budget/sync")
    BudgetSyncResult syncBudget() { return budgetSync.sync(); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT",
                "message", error.getMessage() == null ? "Invalid input" : error.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String,String>> missing() {
        return ResponseEntity.status(404).body(Map.of("code", "NOT_FOUND", "message", "Task not found"));
    }
}
