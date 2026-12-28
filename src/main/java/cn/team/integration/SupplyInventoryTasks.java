package cn.team.integration;

import cn.team.integration.business.supply.*;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static cn.team.integration.business.supply.RealInventoryDocumentAdapter.*;

/** Durable C-module workflow. ERP controls posting and real stock; no local real-stock decrement. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class SupplyInventoryTasks {
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final SupplyRealQueries queries;
    private final boolean enabled;
    SupplyInventoryTasks(EnterpriseApiClient api,JdbcTemplate db,ObjectMapper json,TransactionTemplate tx,SupplyRealQueries queries,
            @Value("${integration.real-test.supply-inventory-enabled:false}") boolean enabled) {
        this.api=api;this.db=db;this.json=json;this.tx=tx;this.queries=queries;this.enabled=enabled;
    }
    @Scheduled(initialDelay=90000,fixedDelayString="${integration.real-test.supply-inventory-interval-ms:120000}")
    void scheduled() {
        if (!enabled) return;
        try {
            JsonNode templates=api.config("supply-inventory-contracts.json").path("templates");
            String token=api.feishuToken();
            long now=System.currentTimeMillis();
            for (var template:templates.properties()) {
                Set<String> ids=new LinkedHashSet<>(api.recentApprovalIds(token,template.getKey(),now-30L*86400000,now));
                ids.addAll(db.queryForList("SELECT instance_id FROM approval_record WHERE business_type='INVENTORY' AND approval_code=?",String.class,template.getKey()));
                for (String id:ids) {
                    try { execute(id); }
                    catch (Exception ignored) { /* Per-approval task records retain the processing result. */ }
                }
            }
            db.update("UPDATE sync_task SET status='COMPLETED',last_error=NULL,updated_at=CURRENT_TIMESTAMP WHERE task_key='REAL_INVENTORY:DISCOVERY'");
        } catch (Exception ex) {
            // This error has no approval yet, so expose a singleton discovery task instead of hiding it.
            db.update("""
                INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count,last_error)
                VALUES('REAL_INVENTORY:DISCOVERY','REAL_INVENTORY','FEISHU','KINGDEE','FAILED',1,?)
                ON DUPLICATE KEY UPDATE status='FAILED',retry_count=retry_count+1,last_error=VALUES(last_error),updated_at=CURRENT_TIMESTAMP
                """,ex.getClass().getSimpleName());
        }
    }
    Map<String,Object> execute(String id) throws Exception {
        if (!enabled || !api.pointsToKingdeeTestAccount())
            throw new IllegalArgumentException("真实出入库需显式启用，且仅允许已配置的金蝶测试账套");
        JsonNode first=api.readApproval(id);
        if (!id.equals(first.path("instance_code").asText())) throw new IllegalArgumentException("Approval identity mismatch");
        String code=first.path("approval_code").asText();
        JsonNode rule=api.config("supply-inventory-contracts.json").path("templates").path(code);
        if (!rule.isObject()) throw new IllegalArgumentException("该审批未配置为 C 出入库模板");
        db.update("""
            INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
            VALUES(?,?,'INVENTORY',?,?,?) ON DUPLICATE KEY UPDATE updated_at=CURRENT_TIMESTAMP
            """,id,code,first.path("user_id").asText(first.path("open_id").asText()),first.path("status").asText(),first.toString());
        String key="REAL_INVENTORY:"+id;
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_INVENTORY','FEISHU','KINGDEE','PENDING',0) ON DUPLICATE KEY UPDATE task_key=VALUES(task_key)
            """,key,id);
        return tx.execute(transaction->{
            // The DB row lock also serializes independent application instances and manual retries.
            long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=? FOR UPDATE",Long.class,key);
            db.update("UPDATE sync_task SET status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",task);
            int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
            try {
                JsonNode approval=api.readApproval(id); // Re-read status after acquiring the durable lock.
                if (!id.equals(approval.path("instance_code").asText()) || !code.equals(approval.path("approval_code").asText()))
                    throw new IllegalArgumentException("Approval identity changed");
                db.update("UPDATE approval_record SET approval_status=?,raw_payload=?,updated_at=CURRENT_TIMESTAMP WHERE instance_id=?",
                        approval.path("status").asText(),approval.toString(),id);
                String status=approval.path("status").asText();
                Models.ApprovalStatus state;
                try { state=Models.ApprovalStatus.valueOf(status); }
                catch (IllegalArgumentException pending) {
                    return finish(task,attempt,"WAITING_APPROVAL",Map.of("approvalStatus",status),null);
                }
                var command=new FeishuInventoryAdapter(json).normalize(approval,rule);
                var mapping=new ConfiguredInventoryMapping(rule.path("erp"),json);
                String payload=json.writeValueAsString(Map.of("command",command,"saveRequest",mapping.saveRequest(command)));
                db.update("UPDATE sync_task SET request_payload=? WHERE id=?",payload,task);
                Map<String,Object> before=new LinkedHashMap<>();
                var adapter=new RealInventoryDocumentAdapter(api,mapping.paths(),mapping,(org,warehouse,material,unit)->{
                    Map<String,Object> snapshot=queries.available(new RealSupplyQueryAdapter.StockQuery(org,warehouse,material,unit));
                    before.put(material+" / "+unit,snapshot);
                    return (BigDecimal)snapshot.get("availableQuantity");
                });
                Result result=adapter.receive(command,state);
                Map<String,Object> details=new LinkedHashMap<>();
                details.put("state",result.state()); details.put("availableBefore",before);
                if (result.document()!=null) {
                    Existing doc=result.document(); details.put("document",doc);
                    db.update("""
                        INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,kingdee_document_id,document_status)
                        VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
                        """,id,command.organization(),mapping.formId(),doc.documentNo(),doc.documentId(),doc.status());
                }
                String stage=result.state().name();
                if (result.state()==State.SAVED) {
                    stage="SAVED_AWAITING_STOCK";
                    boolean effective=false;
                    for (JsonNode s:rule.path("stockEffectiveStatuses")) effective |= s.asText().equals(result.document().status());
                    if (effective) {
                        try {
                            List<Map<String,Object>> after=new ArrayList<>();
                            for (Line line:command.lines()) after.add(queries.available(new RealSupplyQueryAdapter.StockQuery(
                                    command.organization(),command.warehouse(),line.material(),line.unit())));
                            details.put("availableAfter",after); stage="SAVED_STOCK_READBACK";
                        } catch (Exception stockPending) { details.put("stockReadback","待重查真实可用量"); }
                    }
                }
                return finish(task,attempt,stage,details,null);
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                return finish(task,attempt,ex instanceof IllegalArgumentException?"NEEDS_MAPPING":"FAILED",Map.of(),ex.getClass().getSimpleName());
            }
        });
    }
    private Map<String,Object> finish(long task,int attempt,String stage,Map<String,Object> details,String error) {
        try {
            var out=new LinkedHashMap<String,Object>(details);out.put("stage",stage);out.put("taskId",task);
            db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",stage,error,task);
            db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",task,attempt,"REAL_INVENTORY",stage,error);
            // Keep command/request and latest readback together for subsequent review.
            String previous=db.queryForObject("SELECT request_payload FROM sync_task WHERE id=?",String.class,task);
            var payload=previous==null?json.createObjectNode():(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(previous);
            payload.set("latestResult",json.valueToTree(out));
            db.update("UPDATE sync_task SET request_payload=? WHERE id=?",payload.toString(),task);
            return out;
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) { throw new IllegalStateException("Invalid stored inventory task",malformed); }
    }
    List<Map<String,Object>> records() {
        return db.queryForList("SELECT id,instance_id,status,retry_count,last_error,request_payload,created_at,updated_at FROM sync_task WHERE task_type='REAL_INVENTORY' ORDER BY updated_at DESC LIMIT 100");
    }
}

@RestController
@RequestMapping("/api/delivery/c/inventory")
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class SupplyInventoryApi {
    private final SupplyInventoryTasks tasks;
    private final SupplyInventoryCatalog catalog;
    SupplyInventoryApi(SupplyInventoryTasks tasks,SupplyInventoryCatalog catalog) { this.tasks=tasks;this.catalog=catalog; }
    @GetMapping List<Map<String,Object>> records() { return tasks.records(); }
    @PostMapping("/{id}/retry") Map<String,Object> retry(@PathVariable String id) throws Exception { return tasks.execute(id); }
    @GetMapping("/catalog") List<Map<String,Object>> catalog() { return catalog.records(); }
    @PostMapping("/catalog/refresh") Map<String,Object> refreshCatalog() { return catalog.refresh(); }
}
