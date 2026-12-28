package cn.team.integration;

import java.util.*;
import java.math.BigDecimal;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/delivery/common")
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class CommonDeliveryApi {
    private final RealMasterData master;
    private final RealApprovalCapture capture;
    private final EnterpriseApiClient api;
    private final RealBusinessDispatch dispatch;
    private final org.springframework.jdbc.core.JdbcTemplate db;
    private final FoundationMappings foundation;

    CommonDeliveryApi(RealMasterData master, RealApprovalCapture capture, EnterpriseApiClient api,
                      RealBusinessDispatch dispatch, org.springframework.jdbc.core.JdbcTemplate db, FoundationMappings foundation) {
        this.master = master;
        this.capture = capture;
        this.api = api;
        this.dispatch = dispatch;
        this.db = db;
        this.foundation = foundation;
    }
    @GetMapping("/materials") List<Map<String,Object>> materials(){return master.materials();}
    @PostMapping("/materials/refresh") Map<String,Object> syncMaterials() throws Exception{return master.syncMaterials();}
    @GetMapping("/approvals") List<Map<String,Object>> approvals(){return capture.records();}
    @GetMapping("/approvals/{instanceId}") Map<String,Object> detail(@PathVariable String instanceId) throws Exception{return capture.detail(instanceId);}
    @GetMapping("/approvals/{instanceId}/raw") com.fasterxml.jackson.databind.JsonNode rawApproval(@PathVariable String instanceId) throws Exception{
        return api.readApproval(instanceId);
    }
    @GetMapping("/approval-definition/{code}") com.fasterxml.jackson.databind.JsonNode approvalDefinition(@PathVariable String code) throws Exception{
        return api.readApprovalDefinition(code);
    }
    @GetMapping("/approvals/{instanceId}/foundation")
    Map<String,Object> approvalFoundation(@PathVariable String instanceId) throws Exception {
        var rows=db.queryForList("SELECT raw_payload FROM approval_record WHERE instance_id=?",String.class,instanceId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Approval not found");
        var raw=new com.fasterxml.jackson.databind.ObjectMapper().readTree(rows.getFirst());
        var resolved=foundation.resolveApproval(raw.path("user_id").asText(),raw.path("open_id").asText(),"",
                raw.path("department_id").asText());
        return Map.of("fields",resolved.fields(),"missing",resolved.missing());
    }
    /** Read the real approval and validate normalization only. No documents are saved. */
    @GetMapping("/approvals/{instanceId}/preview")
    Map<String, Object> preview(@PathVariable String instanceId) throws Exception {
        var raw = api.readApproval(instanceId);
        String code = raw.path("approval_code").asText();
        for (var template : api.config("approval-templates.json").path("templates")) {
            if (!code.equals(template.path("code").asText())) continue;
            var business = Models.Business.valueOf(template.path("business").asText());
            var outcome = dispatch.preview(raw,business);
            var result = new LinkedHashMap<String,Object>(outcome.result());
            result.put("stage",outcome.stage());
            result.put("reason",outcome.reason());
            return result;
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No configured approval template");
    }

    @GetMapping("/module-status")
    List<Map<String,Object>> moduleStatus() throws Exception {
        var config=api.config("approval-templates.json");
        var result=new ArrayList<Map<String,Object>>();
        for (var business:Models.Business.values()) {
            var codes=new ArrayList<String>();
            for(var template:config.path("templates")) {
                if(business.name().equals(template.path("business").asText())) codes.add(template.path("code").asText());
            }
            var summary=new LinkedHashMap<String,Object>();
            summary.put("business",business.name());
            summary.put("templateCount",codes.size());
            int approvals=0, linked=0, waiting=0, failed=0;
            var tasks=new ArrayList<Map<String,Object>>();
            for(String code:codes) {
                approvals+=db.queryForObject("SELECT COUNT(*) FROM approval_record WHERE approval_code=?",Integer.class,code);
                linked+=db.queryForObject("""
                    SELECT COUNT(DISTINCT a.instance_id) FROM approval_record a JOIN document_relation r ON a.instance_id=r.instance_id
                    JOIN sync_task t ON a.instance_id=t.instance_id
                    WHERE a.approval_code=? AND t.status='VERIFIED' AND t.task_type IN ('REAL_PURCHASE_APPROVAL','REAL_PURCHASE_TEST','REAL_BUSINESS')
                    """,Integer.class,code);
                waiting+=db.queryForObject("""
                    SELECT COUNT(*) FROM sync_task t JOIN approval_record a ON a.instance_id=t.instance_id
                    WHERE a.approval_code=? AND t.task_type IN ('REAL_PURCHASE_APPROVAL','REAL_BUSINESS')
                    AND t.status IN ('NEEDS_MAPPING','WAITING_APPROVAL','AWAITING_ERP')
                    """,Integer.class,code);
                failed+=db.queryForObject("""
                    SELECT COUNT(*) FROM sync_task t JOIN approval_record a ON a.instance_id=t.instance_id
                    WHERE a.approval_code=? AND t.task_type IN ('REAL_PURCHASE_APPROVAL','REAL_BUSINESS') AND t.status='FAILED'
                    """,Integer.class,code);
                tasks.addAll(db.queryForList("SELECT status,last_error,updated_at FROM sync_task WHERE task_key=?","FEISHU:TEMPLATE:"+code));
            }
            summary.put("approvals",approvals);
            summary.put("linked",linked);
            summary.put("waiting",waiting);
            summary.put("failed",failed);
            summary.put("captureTasks",tasks);
            if(business==Models.Business.INVENTORY) {
                summary.put("materialCount",master.materials().size());
                summary.put("materialTask",db.queryForList("SELECT status,last_error,updated_at FROM sync_task WHERE task_type='MATERIAL_CATALOG'"));
            }
            result.add(summary);
        }
        return result;
    }
    @PostMapping("/approvals/refresh") List<Map<String,Object>> capture() throws Exception{return capture.refresh();}

    @GetMapping("/approvals/{instanceId}/finance-check")
    Map<String, String> checkFinance(@PathVariable String instanceId) throws Exception {
        if (!api.pointsToKingdeeTestAccount()) return Map.of("state", "PENDING");
        var rules = api.config("finance-preview.json");
        var raw = api.readApproval(instanceId);
        var lookup = rules.path(raw.path("approval_code").asText()).path("kingdeeReadback").path("documents");
        if (lookup.isMissingNode()) return Map.of("state", "PENDING");
        var document = dispatch.financeDocument(raw, rules);
        if (document.businessType() != Models.Business.EXPENSE) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Expected an expense approval");
        }
        var amount = new BigDecimal(document.fields().get("amount").toString());
        try {
            return new RealFinanceKingdeeDocuments(api, new com.fasterxml.jackson.databind.ObjectMapper()).find(document.instanceId(), amount, lookup)
                    .map(match -> Map.of("state", "MATCHED"))
                    .orElseGet(() -> Map.of("state", "NO_DOCUMENT"));
        } catch (RealFinanceKingdeeDocuments.AmountMismatch mismatch) {
            return Map.of("state", "AMOUNT_MISMATCH");
        }
    }
}
