package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class RealMasterData {
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final MaterialInventorySync inventory;
    private final String inventoryWarehouse;

    RealMasterData(EnterpriseApiClient api,JdbcTemplate db,TransactionTemplate tx,
            MaterialInventorySync inventory,
            @Value("${integration.real-test.material-inventory-warehouse:CK-001}") String inventoryWarehouse) {
        this.api=api;this.db=db;this.tx=tx;this.inventory=inventory;
        this.inventoryWarehouse=inventoryWarehouse==null||inventoryWarehouse.isBlank()?"CK-001":inventoryWarehouse.trim();
    }

    @Scheduled(initialDelay=30000,fixedDelayString="${integration.real-test.material-interval-ms:180000}")
    void scheduled() {
        try { syncMaterials(); }
        catch(Exception ex) { /* The latest result is recorded in sync_task. */ }
    }

    synchronized Map<String,Object> syncMaterials() throws Exception {
        String key="KINGDEE:MATERIAL:CATALOG";
        db.update("""
            INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count)
            VALUES(?,'MATERIAL_CATALOG','KINGDEE','PLATFORM','RUNNING',1)
            ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
            """,key);
        long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
        int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
        try {
            var headers=api.kingdeeHeaders();
            Map<String,JsonNode> rows=new LinkedHashMap<>();
            boolean complete=false;
            for(int page=1;page<=1000;page++) {
                JsonNode data=api.kingdeeCall("/v2/basedata/bd_material/batchQuery",headers,
                    Map.of("data",Map.of(),"pageNo",page,"pageSize",100)).path("data");
                JsonNode batch=data.path("rows");
                if(!batch.isArray()) throw new IllegalStateException("Missing material page");
                int before=rows.size();
                for(JsonNode row:batch) {
                    String org=row.path("org_number").asText(),code=row.path("number").asText();
                    if(org.isBlank()||code.isBlank())throw new IllegalStateException("Missing material key");
                    rows.put(org+"\0"+code,row);
                }
                if(data.path("lastPage").asBoolean()||batch.isEmpty()||rows.size()>=data.path("totalCount").asInt(Integer.MAX_VALUE)){complete=true;break;}
                if(rows.size()==before)throw new IllegalStateException("Material pagination did not advance");
            }
            if(!complete)throw new IllegalStateException("Material page limit");
            tx.executeWithoutResult(status -> {
                db.update("UPDATE integration_material_catalog SET active=FALSE");
                for(JsonNode row:rows.values()) {
                    db.update("""
                        INSERT INTO integration_material_catalog(organization_code,material_code,material_name,unit_code,active)
                        VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE material_name=VALUES(material_name),unit_code=VALUES(unit_code),
                        active=VALUES(active),synced_at=CURRENT_TIMESTAMP
                        """,row.path("org_number").asText(),row.path("number").asText(),row.path("name").asText(),
                        row.path("baseunit_number").asText(),"1".equals(row.path("enable").asText())&&"C".equals(row.path("status").asText()));
                }
            });
            Map<String,Object> stock=inventory.refresh(rows.values());
            db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
                task,attempt,"KINGDEE_MATERIAL_INVENTORY","VERIFIED",stock.toString());
            finish(task,attempt,"VERIFIED",null);
            List<Map<String,Object>> materials=materials();
            int changed;
            try {
                changed=api.publishMaterials(materials);
                if(changed>=0)db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome) VALUES(?,?,?,?)",
                    task,attempt,"FEISHU_MATERIAL_BITABLE","SUCCESS");
            } catch(Exception ex){
                db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
                    task,attempt,"FEISHU_MATERIAL_BITABLE","FAILED",message(ex));
                changed=-2;
            }
            return Map.of("count",rows.size(),"materials",materials,"bitableChanged",changed,"inventory",stock);
        } catch(Exception ex) {finish(task,attempt,"FAILED",message(ex));throw ex;}
    }

    private static String message(Exception ex) {
        String message=ex.getMessage();
        if(message==null||message.isBlank()) message=ex.getClass().getSimpleName();
        return message.length()<=500?message:message.substring(0,500);
    }

    private void finish(long task,int attempt,String state,String error) {
        db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",state,error,task);
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
            task,attempt,"KINGDEE_MATERIAL_LIST",state,error);
    }

    List<Map<String,Object>> materials() {
        return db.queryForList("""
            SELECT c.organization_code,c.material_code,c.material_name,c.unit_code,c.active,
                   i.specification,i.warehouse_code,i.available_quantity,i.query_state,i.query_error,i.queried_at
            FROM integration_material_catalog c
            LEFT JOIN integration_material_inventory i ON i.organization_code=c.organization_code
              AND i.material_code=c.material_code AND i.unit_code=c.unit_code AND i.warehouse_code=?
            ORDER BY c.organization_code,c.material_code
            """,inventoryWarehouse);
    }
}
