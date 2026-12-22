package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Captures actual approval instances by explicitly configured template. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class RealApprovalCapture {
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FinanceService finance;
    @Value("${integration.real-test.finance-auto-save-draft:false}")
    private boolean autoSaveExpenseDraft;
    @Value("${integration.real-test.finance-ocr-executable:}")
    private String financeOcrExecutable;

    private final String purchaseTemplate;

    RealApprovalCapture(EnterpriseApiClient api, JdbcTemplate db, ObjectMapper json, FinanceService finance,
                        @Value("${integration.real-test.purchase-template:D5E955E3-2E7A-4202-8963-C352F45AE7F5}") String purchaseTemplate) {
        this.api = api;
        this.db = db;
        this.json = json;
        this.finance = finance;
        this.purchaseTemplate = purchaseTemplate;
    }

    @Scheduled(initialDelay=60000,fixedDelayString="${integration.real-test.approval-capture-interval-ms:120000}")
    void scheduled() {
        try { refresh(); }
        catch(Exception ex) { /* Status is available per template. */ }
    }

    synchronized List<Map<String,Object>> refresh() throws Exception {
        JsonNode config=api.config("approval-templates.json");
        String token=api.feishuToken();
        List<Map<String,Object>> results=new ArrayList<>();
        for(JsonNode template:config.path("templates")) {
            String code=template.path("code").asText(),business=template.path("business").asText();
            if(!code.matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException("Invalid template code");
            Models.Business.valueOf(business);
            String key="FEISHU:TEMPLATE:"+code;
            db.update("""
                INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count)
                VALUES(?,'APPROVAL_CAPTURE','FEISHU','PLATFORM','RUNNING',1)
                ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
                """,key);
            long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
            int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
            try {
                long now=System.currentTimeMillis();
                int days=Math.max(1,Math.min(config.path("lookbackDays").asInt(30),90));
                Set<String> ids=new LinkedHashSet<>(api.recentApprovalIds(token,code,now-days*86400000L,now));
                ids.addAll(api.capturedApprovalIds(code));
                ids.addAll(db.queryForList("SELECT instance_id FROM approval_record WHERE approval_code=?",String.class,code));
                int count=0;
                for(String id:ids) {
                    JsonNode approval=api.feishuApproval(token,id);
                    if(!code.equals(approval.path("approval_code").asText())||!id.equals(approval.path("instance_code").asText()))continue;
                    String applicant=approval.path("user_id").asText(approval.path("open_id").asText());
                    db.update("""
                        INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
                        VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE approval_status=VALUES(approval_status),raw_payload=VALUES(raw_payload),
                        updated_at=CURRENT_TIMESTAMP
                        """,id,code,business,applicant,approval.path("status").asText(),approval.toString());
                    count++;
                    if (autoSaveExpenseDraft && "EXPENSE".equals(business)
                            && "APPROVED".equals(approval.path("status").asText())) {
                        saveExpenseDraft(id, approval);
                    }
                }
                finish(task,attempt,"VERIFIED",null);
                results.add(Map.of("template",code,"business",business,"count",count,"success",true));
            } catch(Exception ex) {
                finish(task,attempt,"FAILED",ex.getClass().getSimpleName());
                results.add(Map.of("template",code,"business",business,"success",false));
            }
        }
        return results;
    }

    private void saveExpenseDraft(String id, JsonNode approval) throws InterruptedException {
        try {
            new RealFinancePreview(api, finance, json, id).saveCapturedExpense(approval, financeOcrExecutable);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception ex) {
            LoggerFactory.getLogger(RealApprovalCapture.class)
                    .warn("Finance test draft could not be confirmed for approval {}", id, ex);
        }
    }

    private void finish(long task,int attempt,String state,String error) {
        db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",state,error,task);
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
            task,attempt,"FEISHU_APPROVAL_CAPTURE",state,error);
    }

    Map<String, Object> detail(String instanceId) throws Exception {
        var rows = db.queryForList("""
            SELECT raw_payload, business_type FROM approval_record
            WHERE instance_id=? AND approval_code IS NOT NULL
            """, instanceId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        JsonNode data = json.readTree(rows.getFirst().get("raw_payload").toString());
        JsonNode form = data.path("form");
        if (form.isTextual()) form = json.readTree(form.asText());
        if (!form.isArray()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("name", data.path("approval_name").asText("业务审批"),
                "status", data.path("status").asText(), "fields", displayFields(form));
    }

    private List<Map<String, Object>> displayFields(JsonNode form) {
        var fields = new ArrayList<Map<String, Object>>();
        for (JsonNode field : form) {
            String name = field.path("name").asText();
            if (name.isBlank()) continue;
            String type = field.path("type").asText();
            JsonNode value = field.path("value");
            if ("fieldList".equals(type) && value.isArray()) {
                var lines = new ArrayList<List<Map<String, Object>>>();
                for (JsonNode line : value) if (line.isArray()) lines.add(displayFields(line));
                fields.add(Map.of("name", name, "rows", lines));
            } else if (Set.of("amount", "number", "formula", "date", "serialNumber", "radioV2",
                    "input", "textarea", "text").contains(type) && value.isValueNode() && !value.isNull()) {
                fields.add(Map.of("name", name, "value", value.asText()));
            } else if (!value.isMissingNode() && !value.isNull()) {
                fields.add(Map.of("name", name, "value", "已提供（明细请在飞书查看）"));
            }
        }
        return fields;
    }
    List<Map<String,Object>> records() {
        return db.queryForList("""
            SELECT instance_id,approval_code,business_type,approval_status,updated_at
            FROM approval_record WHERE approval_code IS NOT NULL AND approval_code<>?
            ORDER BY updated_at DESC LIMIT 500
            """, purchaseTemplate);
    }
}
