package cn.team.integration;

import cn.team.integration.business.assets.AssetAction;
import cn.team.integration.business.assets.FeishuAssetFormAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private final RealBusinessDispatch dispatch;
    private final PurchaseApprovalPoll purchase;
    private final FeishuAssetFormAdapter assetAdapter;

    private final String purchaseTemplate;

    RealApprovalCapture(EnterpriseApiClient api, JdbcTemplate db, ObjectMapper json, RealBusinessDispatch dispatch, PurchaseApprovalPoll purchase,
                        FeishuAssetFormAdapter assetAdapter,
                        @Value("${integration.real-test.purchase-template:D5E955E3-2E7A-4202-8963-C352F45AE7F5}") String purchaseTemplate) {
        this.api = api;
        this.db = db;
        this.json = json;
        this.dispatch = dispatch;
        this.purchase = purchase;
        this.assetAdapter = assetAdapter;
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
            if ("PROCUREMENT".equals(business) && !purchaseTemplate.equals(code)) continue;
            String key="FEISHU:TEMPLATE:"+code;
            db.update("""
                INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count)
                VALUES(?,'APPROVAL_CAPTURE','FEISHU','PLATFORM','RUNNING',1)
                ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
                """,key);
            long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
            int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
            try {
                if ("PROCUREMENT".equals(business)) {
                    var result=purchase.refresh();
                    finish(task,attempt,"VERIFIED",null);
                    results.add(Map.of("template",code,"business",business,"count",result.get("count"),"success",true));
                    continue;
                }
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
                    dispatch.dispatch(approval, Models.Business.valueOf(business));
                    count++;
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

    private void finish(long task,int attempt,String state,String error) {
        db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",state,error,task);
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
            task,attempt,"FEISHU_APPROVAL_CAPTURE",state,error);
    }

    Map<String, Object> detail(String instanceId) throws Exception {
        var rows = db.queryForList("""
            SELECT raw_payload, business_type FROM approval_record
            WHERE instance_id=? AND approval_code IS NOT NULL AND (business_type<>'PROCUREMENT' OR approval_code=?)
            """, instanceId, purchaseTemplate);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        JsonNode data = json.readTree(rows.getFirst().get("raw_payload").toString());
        JsonNode form = data.path("form");
        if (form.isTextual()) form = json.readTree(form.asText());
        if (!form.isArray()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("name", data.path("approval_name").asText("业务审批"),
                "status", data.path("status").asText(), "serialNo", data.path("serial_number").asText(""), "fields", displayFields(form));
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
        var rows=db.queryForList("""
            SELECT a.instance_id,JSON_UNQUOTE(JSON_EXTRACT(a.raw_payload,'$.serial_number')) serial_no,a.approval_code,a.business_type,a.approval_status,a.updated_at,t.status sync_status,t.last_error,a.raw_payload FROM approval_record a LEFT JOIN sync_task t ON t.task_key=CONCAT('REAL_BUSINESS:',a.instance_id) WHERE a.approval_code IS NOT NULL AND a.business_type<>'PROCUREMENT' AND a.approval_code<>?
            ORDER BY serial_no DESC,a.created_at DESC LIMIT 500
            """, purchaseTemplate);
        for(int i=0;i<rows.size();i++) {
            var record=new LinkedHashMap<>(rows.get(i));
            Object raw=(Object)record.remove("raw_payload");
            record.put("application_type",applicationType(record.get("business_type"),raw));
            rows.set(i,record);
        }
        return rows;
    }

    private String applicationType(Object businessType,Object rawPayload) {
        if(!"ASSET".equals(String.valueOf(businessType)))return "—";
        try {
            JsonNode raw=json.readTree(String.valueOf(rawPayload));
            var normalized=assetAdapter.normalize(raw,null);
            return switch(AssetAction.parse(Objects.toString(normalized.fields().get("actionType"),""))) {
                case REQUISITION -> "领用";
                case CHANGE -> "转移";
                case DISPOSAL -> "处置";
            };
        } catch(Exception invalid) {
            return "—";
        }
    }
}
