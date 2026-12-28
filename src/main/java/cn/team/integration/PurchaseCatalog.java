package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@EnableScheduling
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class PurchaseCatalog {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final EnterpriseApiClient api;

    PurchaseCatalog(JdbcTemplate db, ObjectMapper json, TransactionTemplate transaction, EnterpriseApiClient api) {
        this.db = db;
        this.json = json;
        this.transaction = transaction;
        this.api = api;
    }

    @Scheduled(initialDelayString="15000", fixedDelayString="${integration.real-test.catalog-interval-ms:120000}")
    void scheduledRefresh() {
        try { refresh(); }
        catch (Exception ignored) { /* The failed attempt is recorded by refresh. */ }
    }

    synchronized Map<String,Object> refresh() {
        String taskKey = "KINGDEE:PURCHASE:CATALOG";
        db.update("""
            INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count)
            VALUES(?, 'PURCHASE_CATALOG','KINGDEE','PLATFORM','RUNNING',1)
            ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
            """, taskKey);
        long taskId = db.queryForObject("SELECT id FROM sync_task WHERE task_key=?", Long.class, taskKey);
        int attempt = db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?", Integer.class, taskId);
        long start = System.nanoTime();
        try {
            Map<String,JsonNode> rows = api.allKingdeePurchases();
            transaction.executeWithoutResult(status -> {
                for (JsonNode row : rows.values()) {
                    String id = row.path("id").asText();
                    String no = row.path("billno").asText();
                    String org = row.path("org_number").asText();
                    String billStatus = row.path("billstatus").asText();
                    db.update("""
                        INSERT INTO kingdee_purchase_snapshot(document_id,document_no,organization_code,document_status,business_date,modified_time,raw_payload)
                        VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE document_no=VALUES(document_no),
                        organization_code=VALUES(organization_code),document_status=VALUES(document_status),
                        business_date=VALUES(business_date),modified_time=VALUES(modified_time),raw_payload=VALUES(raw_payload),
                        synced_at=CURRENT_TIMESTAMP
                        """,id,no,org,billStatus,row.path("biztime").asText(),row.path("modifytime").asText(),row.toString());
                    db.update("""
                        UPDATE document_relation SET document_status=?,updated_at=CURRENT_TIMESTAMP
                        WHERE kingdee_form_id='pm_purapplybill' AND kingdee_document_id=? AND document_no=?
                        """,billStatus,id,no);
                }
                db.update("UPDATE sync_task SET status='VERIFIED',last_error=NULL,updated_at=CURRENT_TIMESTAMP WHERE id=?",taskId);
                log(taskId,attempt,"SUCCESS",null,start);
            });
            Map<String,Object> bitable;
            try {
                bitable=api.publishBitable(records());
                if(Boolean.TRUE.equals(bitable.get("enabled")))
                    db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome) VALUES(?,?,?,?)",
                        taskId,attempt,"FEISHU_PURCHASE_BITABLE","SUCCESS");
            } catch(Exception ex) {
                db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
                        taskId,attempt,"FEISHU_PURCHASE_BITABLE","FAILED",ex.getMessage()!=null && ex.getMessage().startsWith("飞书业务接口失败: ")?ex.getMessage():ex.getClass().getSimpleName());
                bitable=Map.of("enabled",true,"failed",true);
            }
            return Map.of("success",true,"count",rows.size(),"bitable",bitable);
        } catch (Exception ex) {
            String error = ex.getClass().getSimpleName();
            db.update("UPDATE sync_task SET status='FAILED',last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",error,taskId);
            log(taskId,attempt,"FAILED",error,start);
            throw new IllegalStateException("金蝶采购目录同步失败，请查看任务记录");
        }
    }

    private void log(long taskId,int attempt,String outcome,String error,long start) {
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message,duration_ms) VALUES(?,?,?,?,?,?)",
                taskId,attempt,"KINGDEE_PURCHASE_LIST",outcome,error,(System.nanoTime()-start)/1_000_000);
    }

    List<Map<String,Object>> records() {
        return db.query("""
            SELECT s.*, (SELECT MIN(r.instance_id) FROM document_relation r
              WHERE r.kingdee_form_id='pm_purapplybill' AND r.kingdee_document_id=s.document_id AND r.document_no=s.document_no) instance_id,
            (SELECT JSON_UNQUOTE(JSON_EXTRACT(a.raw_payload,'$.serial_number')) FROM approval_record a WHERE a.instance_id=(SELECT MIN(r.instance_id) FROM document_relation r WHERE r.kingdee_form_id='pm_purapplybill' AND r.kingdee_document_id=s.document_id AND r.document_no=s.document_no)) serial_no
            FROM kingdee_purchase_snapshot s ORDER BY s.modified_time DESC,s.document_no DESC
            """, (rs,n) -> {
            JsonNode row;
            try { row=json.readTree(rs.getString("raw_payload")); }
            catch (Exception ex) { throw new IllegalStateException("Invalid purchase snapshot"); }
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("documentId",rs.getString("document_id"));
            result.put("documentNo",rs.getString("document_no"));
            result.put("organization",rs.getString("organization_code"));
            result.put("status",rs.getString("document_status"));
            result.put("date",rs.getString("business_date"));
            result.put("instanceId",rs.getString("instance_id"));
            result.put("serialNo",rs.getString("serial_no"));
            result.put("createdAt",row.path("createtime").asText(""));
            result.put("syncedAt",rs.getTimestamp("synced_at").toString());
            result.put("lines",row.path("billentry"));
            result.put("amount",row.path("totalallamount"));
            return result;
        });
    }

    List<Map<String,Object>> logs() {
        return db.queryForList("""
            SELECT l.operation,l.outcome,l.error_message,l.duration_ms,l.created_at
            FROM sync_log l JOIN sync_task t ON t.id=l.task_id
            WHERE t.task_type IN ('PURCHASE_CATALOG','REAL_PURCHASE_TEST','REAL_PURCHASE_APPROVAL','MATERIAL_CATALOG','APPROVAL_CAPTURE')
            ORDER BY l.id DESC LIMIT 50
            """);
    }
}
