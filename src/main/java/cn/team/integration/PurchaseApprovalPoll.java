package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import cn.team.integration.business.supply.PurchaseLineMapping;
import cn.team.integration.business.supply.RealSupplyQueryAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class PurchaseApprovalPoll {
    static final String BASELINE_CHANGED_ERROR="已建采购单的审批明细改变或缺少基线，需人工核对";
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FeishuProcurementAdapter adapter;
    private final String template;
    private final RealKingdeeDocuments documents;
    private final FoundationMappings foundation;
    private final SupplyRealQueries queries;
    private final PurchaseMaterials materials;

    PurchaseApprovalPoll(EnterpriseApiClient api,JdbcTemplate db,ObjectMapper json,FeishuProcurementAdapter adapter, RealKingdeeDocuments documents, FoundationMappings foundation, SupplyRealQueries queries, PurchaseMaterials materials,
            @Value("${integration.real-test.purchase-template:D5E955E3-2E7A-4202-8963-C352F45AE7F5}") String template) {
        this.api=api;this.db=db;this.json=json;this.adapter=adapter;this.template=template;this.documents=documents;
        this.foundation=foundation;this.queries=queries;this.materials=materials;
    }


    synchronized Map<String,Object> refresh() {
        int count=0;
        String token;
        try {
            token=api.feishuToken();
            long now=System.currentTimeMillis();
            JsonNode rules=api.purchaseRules();
            int days=Math.max(1,Math.min(rules.path("lookbackDays").asInt(30),90));
            Set<String> ids=new LinkedHashSet<>(api.recentApprovalIds(token,template,now-days*86400000L,now));
            ids.addAll(api.capturedApprovalIds(template));
            ids.addAll(db.queryForList("SELECT instance_id FROM approval_record WHERE business_type='PROCUREMENT' AND approval_code=?",String.class,template));
            for(String id:ids) { process(token,id,rules); count++; }
            return Map.of("success",true,"count",count);
        } catch(Exception ex) { throw new IllegalStateException("飞书采购审批列表同步失败"); }
    }

    void process(String token,String id,JsonNode rules) throws Exception {
        JsonNode approval=api.feishuApproval(token,id);
        if(!template.equals(approval.path("approval_code").asText()) || !id.equals(approval.path("instance_code").asText())) return;
        String status=approval.path("status").asText();
        String applicant=approval.path("user_id").asText(approval.path("open_id").asText());
        db.update("""
            INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
            VALUES(?,?,'PROCUREMENT',?,?,?) ON DUPLICATE KEY UPDATE approval_status=VALUES(approval_status),
            raw_payload=VALUES(raw_payload),updated_at=CURRENT_TIMESTAMP
            """,id,template,applicant,status,approval.toString());
        if(db.queryForObject("SELECT COUNT(*) FROM document_relation WHERE instance_id=? AND kingdee_form_id='pm_purapplybill'",Integer.class,id)>0) {
            if(reviewLinkedApproval(id,approval)&&"APPROVED".equals(approval.path("status").asText())) {
                try {
                    var source=adapter.normalize(approval,null);
                    if(PurchaseStockOutbound.involvesWarehouse(source)) queueOutbound(id);
                    else queueInbound(id);
                } catch(Exception invalid) { /* the linked approval remains visible; the next poll retries */ }
            }
            return;
        }
        String key="REAL_PURCHASE:"+id;
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_PURCHASE_APPROVAL','FEISHU','KINGDEE','RUNNING',1)
            ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
            """,key,id);
        long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
        int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
        if(!"APPROVED".equals(status)) { finish(task,attempt,"WAITING_APPROVAL",status,null); return; }
        try {
            var source=adapter.normalize(approval,null);
            JsonNode rule=rules.path("instances").path(id);
            List<String> storedRules=db.queryForList("SELECT rule_json FROM purchase_approval_mapping WHERE instance_id=?",String.class,id);
            if(!storedRules.isEmpty()) rule=json.readTree(storedRules.getFirst());
            boolean autoMatched=false;
            if(!rule.isObject()) {
                rule=autoRule(source);
                if(rule==null&&!PurchaseStockOutbound.involvesWarehouse(source)) {
                    rule=autoRuleWithNewMaterials(source,approval,id);
                }
                autoMatched=rule!=null;
            }
            if(rule==null||!rule.isObject()) { finish(task,attempt,"NEEDS_MAPPING","需配置该审批的组织及物料映射",null); return; }
            if(autoMatched) db.update("""
                INSERT INTO purchase_approval_mapping(instance_id,rule_json) VALUES(?,?)
                ON DUPLICATE KEY UPDATE rule_json=VALUES(rule_json),updated_at=CURRENT_TIMESTAMP
                """,id,rule.toString());
            var mapped=foundation.resolveApproval(approval.path("user_id").asText(), approval.path("open_id").asText(),
                    rule.path("organization").asText(), approval.path("department_id").asText());
            String org=mapped.organizationCode();
            if(org.isBlank()) throw new IllegalArgumentException("缺少组织映射");
            boolean strict="STRICT".equalsIgnoreCase(rule.path("lineMappingMode").asText("BASIC"));
            if(!strict&&!PurchaseStockOutbound.involvesWarehouse(source)&&rule.path("autoMaterials").isArray()) {
                for(JsonNode auto:rule.path("autoMaterials")) {
                    String materialCode=auto.path("code").asText();
                    if(materialCode.isBlank()) throw new IllegalArgumentException("自动创建物料映射缺少编码");
                    materials.ensureActive(org,materialCode);
                }
            }
            String deliveryDate=Objects.toString(source.fields().get("expectedDeliveryDate"),"");
            List<Map<String,Object>> lines;
            if (strict) {
                String taxBasis=rule.path("amountRule").path("taxBasis").asText();
                lines=PurchaseLineMapping.map((List<?>)source.fields().get("items"),org,deliveryDate,rule,
                        (organization,material,unit,date)->queries.purchasePrice(organization,material,unit,date,taxBasis)).lines();
            } else {
                lines=PurchaseLineMapping.mapBasic((List<?>)source.fields().get("items"),org,deliveryDate,rule);
            }
            String no="FKTEST-"+id.replace("-","").substring(0,16);
            Map<String,Object> request=new LinkedHashMap<>(Map.of("org_number",org,"billno",no,"billtype_number","pm_PurApplyBill_STD_BT_S",
                    "biztype_number","110","biztime",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(),"currency_number","CNY",
                    "comment","联调测试："+id,"billentry",lines,"trdbillno",id));
            JsonNode foundationFields=rule.path("foundationFields");
            if (foundationFields.isObject()) {
                var fields=mapped.fields();
                foundationFields.fields().forEachRemaining(binding->{
                    String targetField=binding.getValue().asText();
                    Object value=fields.get(binding.getKey());
                    if (value==null || !targetField.matches("[a-zA-Z][a-zA-Z0-9_]*") || request.containsKey(targetField)) {
                        throw new IllegalArgumentException("Missing or conflicting verified foundation field: "+binding.getKey());
                    }
                    request.put(targetField,value);
                });
            }
            var mapping=Map.of("原始审批字段",source.fields(),"测试映射规则",rule,"金蝶请求",request,
                    "foundationMapping",mapped.fields(),"missingFoundationMappings",mapped.missing());
            String payload=json.writeValueAsString(mapping);
            db.update("UPDATE sync_task SET request_payload=? WHERE id=?",payload,task);
            var headers=api.kingdeeHeaders();
            JsonNode found=find(headers,no);
            if(found==null) {
                Exception sendFailure=null;
                try {
                    api.saveKingdee("/v2/pm/pm_purapplybill/add",Map.of("data",List.of(request)),
                            "PURCHASE_APPLICATION:"+id+":ADD");
                } catch(Exception ex) {
                    if(ex instanceof InterruptedException) Thread.currentThread().interrupt();
                    sendFailure=ex;
                }
                found=find(headers,no);
                if(found==null) throw sendFailure==null
                        ? new IllegalStateException("采购申请单新增后回查不到") : sendFailure;
            }
            if(!(strict?PurchaseLineMapping.matches(found,request,json):PurchaseLineMapping.matchesBasic(found,request)))
                throw new IllegalStateException("金蝶单据回查未匹配");
            db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,kingdee_document_id,document_status)
                VALUES(?,?,'pm_purapplybill',?,?,?) ON DUPLICATE KEY UPDATE document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
                """,id,org,no,found.path("id").asText(),found.path("billstatus").asText());
            if(PurchaseStockOutbound.involvesWarehouse(source)) queueOutbound(id);
            else queueInbound(id);
            finish(task,attempt,"VERIFIED",null,payload);
        } catch(IllegalArgumentException ex) {
            finish(task,attempt,"NEEDS_MAPPING",ex.getMessage(),null);
        } catch(Exception ex) {
            String message=ex.getMessage();
            if(message==null||message.isBlank()) message=ex.getClass().getSimpleName();
            finish(task,attempt,"FAILED",message.length()>500?message.substring(0,500):message,null);
        }
    }

    /**
     * Only an exact material-code match in the verified Kingdee material catalog is
     * auto-mapped, and only when that code belongs to one organization. Names, models
     * and near-matches are never used to guess a material.
     */
    private JsonNode autoRule(Models.Approval source) throws Exception {
        Object value=source.fields().get("items");
        if(!(value instanceof List<?> items)||items.isEmpty()) return null;
        String organization=null;
        Map<String,Map<String,String>> materials=new LinkedHashMap<>();
        for(Object row:items) {
            if(!(row instanceof Map<?,?> values)) return null;
            String original=Objects.toString(values.get("materialCode"),"").trim();
            if(original.isEmpty()) return null;
            if(materials.containsKey(original)) continue;
            List<Map<String,Object>> matches=db.queryForList("""
                SELECT organization_code,material_code,unit_code FROM integration_material_catalog
                WHERE active=TRUE AND unit_code<>'' AND material_code=?
                """,original);
            if(matches.size()!=1) return null;
            Map<String,Object> material=matches.getFirst();
            String org=Objects.toString(material.get("organization_code"),"").trim();
            String code=Objects.toString(material.get("material_code"),"").trim();
            String unit=Objects.toString(material.get("unit_code"),"").trim();
            if(org.isEmpty()||code.isEmpty()||unit.isEmpty()||!original.equals(code)) return null;
            if(organization==null) organization=org;
            else if(!organization.equals(org)) return null;
            materials.put(original,Map.of("code",code,"unit",unit));
        }
        if(organization==null) return null;
        var rule=json.createObjectNode();
        rule.put("organization",organization);
        rule.set("materials",json.valueToTree(materials));
        rule.put("testOnly",true);
        rule.put("autoMatchedByCode",true);
        return rule;
    }

    /**
     * Only the non-warehouse purchase flow may add a material that has no
     * source code.  The material gets a deterministic code and is explicitly
     * bound to the approval line in autoMaterials; existing non-blank codes
     * still require an exact catalogue match and are never guessed.
     */
    private JsonNode autoRuleWithNewMaterials(Models.Approval source,JsonNode approval,String id) throws Exception {
        Object value=source.fields().get("items");
        if(!(value instanceof List<?> items)||items.isEmpty()) return null;
        boolean missing=false;
        for(Object row:items) {
            if(!(row instanceof Map<?,?> values)) return null;
            if(Objects.toString(values.get("materialCode"),"").trim().isEmpty()) missing=true;
        }
        if(!missing) return null;
        var mapped=foundation.resolveApproval(approval.path("user_id").asText(),approval.path("open_id").asText(),
                "",approval.path("department_id").asText());
        String organization=mapped.organizationCode().trim();
        if(organization.isEmpty()) throw new IllegalArgumentException("缺少组织映射，无法自动创建物料");
        Map<String,Map<String,String>> existing=new LinkedHashMap<>();
        for(Object row:items) {
            if(!(row instanceof Map<?,?> values)) return null;
            String original=Objects.toString(values.get("materialCode"),"").trim();
            if(original.isEmpty()) continue;
            List<Map<String,Object>> matches=db.queryForList("""
                SELECT organization_code,material_code,unit_code FROM integration_material_catalog
                WHERE active=TRUE AND unit_code<>'' AND organization_code=? AND material_code=?
                """,organization,original);
            if(matches.size()!=1) return null;
            Map<String,Object> material=matches.getFirst();
            String org=Objects.toString(material.get("organization_code"),"").trim();
            String code=Objects.toString(material.get("material_code"),"").trim();
            String unit=Objects.toString(material.get("unit_code"),"").trim();
            if(org.isEmpty()||code.isEmpty()||unit.isEmpty()||!original.equals(code)) return null;
            existing.put(original,Map.of("code",code,"unit",unit));
        }
        List<Map<String,Object>> auto=new ArrayList<>();
        for(int index=0;index<items.size();index++) {
            Map<?,?> values=(Map<?,?>)items.get(index);
            if(!Objects.toString(values.get("materialCode"),"").trim().isEmpty()) continue;
            String name=Objects.toString(values.get("materialName"),"").trim();
            String specification=Objects.toString(values.get("specification"),"").trim();
            var created=materials.create(organization,id,index+1,name,specification);
            Map<String,Object> line=new LinkedHashMap<>();
            line.put("line",index);
            line.put("code",created.code());
            line.put("unit",created.unit());
            line.put("name",name);
            line.put("specification",specification);
            auto.add(line);
        }
        if(auto.isEmpty()) return null;
        var rule=json.createObjectNode();
        rule.put("organization",organization);
        rule.set("materials",json.valueToTree(existing));
        rule.set("autoMaterials",json.valueToTree(auto));
        rule.put("autoCreatedMaterials",true);
        rule.put("testOnly",true);
        return rule;
    }

    private void queueOutbound(String id) {
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_PURCHASE_OUTBOUND','FEISHU','KINGDEE','PENDING',0)
            ON DUPLICATE KEY UPDATE task_key=VALUES(task_key)
            """,PurchaseStockOutbound.TASK_KEY_PREFIX+id,id);
    }

    private void queueInbound(String id) {
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_PURCHASE_INBOUND','FEISHU','KINGDEE','PENDING',0)
            ON DUPLICATE KEY UPDATE task_key=VALUES(task_key)
            """,PurchaseInboundFlow.TASK_KEY_PREFIX+id,id);
    }

    private boolean reviewLinkedApproval(String id,JsonNode approval) throws Exception {
        String key="REAL_PURCHASE:"+id;
        String reason=null;
        if(!"APPROVED".equals(approval.path("status").asText())) reason="已建采购单的审批状态改变，需人工核对";
        else {
            try {
                List<String> payloads=db.queryForList("SELECT request_payload FROM sync_task WHERE task_key=?",String.class,key);
                JsonNode previous=payloads.isEmpty()||payloads.getFirst()==null?json.createObjectNode():json.readTree(payloads.getFirst());
                JsonNode current=json.valueToTree(adapter.normalize(approval,null).fields());
                if(!previous.path("原始审批字段").equals(current)) reason=BASELINE_CHANGED_ERROR;
            } catch(Exception invalid) { reason="已建采购单的审批字段无法复核，需人工核对"; }
        }
        if(reason==null) return true; // Never auto-clear an existing manual review decision.
        var existing=db.queryForList("SELECT status,last_error FROM sync_task WHERE task_key=?",key);
        if(!existing.isEmpty() && "REVIEW_REQUIRED".equals(existing.getFirst().get("status")) && reason.equals(existing.getFirst().get("last_error"))) return false;
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_PURCHASE_APPROVAL','FEISHU','KINGDEE','RUNNING',1)
            ON DUPLICATE KEY UPDATE retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
            """,key,id);
        long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
        int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
        finish(task,attempt,"REVIEW_REQUIRED",reason,null);
        return false;
    }

    /**
     * One-off repair for the nested_mutable_group parsing regression: restore
     * only rows that were flagged by that regression and whose current
     * approval fields exactly equal the already saved baseline. A real change
     * (or missing baseline) is never cleared by this operation.
     */
    synchronized Map<String,Object> recoverRegressionReview() throws Exception {
        var candidates=db.queryForList("""
            SELECT t.id,t.instance_id,t.retry_count,t.request_payload
            FROM sync_task t
            WHERE t.task_type='REAL_PURCHASE_APPROVAL' AND t.status='REVIEW_REQUIRED' AND t.last_error=?
              AND EXISTS (SELECT 1 FROM document_relation d WHERE d.instance_id=t.instance_id
                          AND d.kingdee_form_id='pm_purapplybill')
            ORDER BY t.instance_id
            """,BASELINE_CHANGED_ERROR);
        int recovered=0,skipped=0,failed=0;
        for(var row:candidates) {
            String id=Objects.toString(row.get("instance_id"));
            try {
                JsonNode approval=api.readApproval(id);
                String saved=Objects.toString(row.get("request_payload"),"");
                if(saved.isBlank()) { skipped++; continue; }
                JsonNode previous=json.readTree(saved);
                JsonNode current=json.valueToTree(adapter.normalize(approval,null).fields());
                if(!"APPROVED".equals(approval.path("status").asText())
                        ||!previous.path("原始审批字段").equals(current)) { skipped++; continue; }
                long task=((Number)row.get("id")).longValue();
                int attempt=((Number)row.get("retry_count")).intValue();
                int updated=db.update("""
                    UPDATE sync_task SET status='VERIFIED',last_error=NULL,updated_at=CURRENT_TIMESTAMP
                    WHERE id=? AND status='REVIEW_REQUIRED' AND last_error=?
                    """,task,BASELINE_CHANGED_ERROR);
                if(updated==0) { skipped++; continue; }
                recovered++;
                db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
                    task,attempt+1,"REVIEW_RECOVERY","VERIFIED","解析回归已恢复：当前审批字段与原基线一致");
            } catch(Exception error) { failed++; }
        }
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("candidates",candidates.size());
        result.put("recovered",recovered);
        result.put("skipped",skipped);
        result.put("failed",failed);
        return result;
    }

    private JsonNode find(Map<String,String> headers,String no) throws Exception {
        JsonNode found=null;
        JsonNode data=api.kingdeeList(headers,1,100,Map.of("billno",List.of(no))).path("data");
        JsonNode rows=data.path("rows");
        if(!rows.isArray() || (!data.path("lastPage").asBoolean() &&
                (!data.path("totalCount").canConvertToInt() || data.path("totalCount").asInt()!=rows.size())))
            throw new IllegalStateException("采购回查分页未证实完整，停止建单");
        for(JsonNode row:rows)
            if(no.equals(row.path("billno").asText())) {
                if(found!=null) throw new IllegalStateException("重复金蝶单号");
                found=row;
            }
        return found;
    }

    private void finish(long task,int attempt,String status,String error,String payload) {
        db.update("UPDATE sync_task SET status=?,last_error=?,request_payload=COALESCE(?,request_payload),updated_at=CURRENT_TIMESTAMP WHERE id=?",
                status,error,payload,task);
        db.update("INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)",
                task,attempt,"FEISHU_PURCHASE_APPROVAL",status,error);
    }

    synchronized Map<String,Object> mapping(String id) throws Exception {
        String raw=db.queryForObject("SELECT raw_payload FROM approval_record WHERE instance_id=? AND approval_code=?",String.class,id,template);
        var source=adapter.normalize(json.readTree(raw),null);
        if(source.status()!=Models.ApprovalStatus.APPROVED) throw new IllegalArgumentException("审批尚未通过");
        List<String> codes=new ArrayList<>();
        for(Object item:(List<?>)source.fields().get("items")) {
            String code=Objects.toString(((Map<?,?>)item).get("materialCode"),"");
            if(!codes.contains(code)) codes.add(code);
        }
        Set<Map<String,String>> options=new LinkedHashSet<>();
        db.query("SELECT organization_code,material_code,material_name,unit_code FROM integration_material_catalog WHERE active=TRUE AND unit_code<>''",
            rs -> { options.add(Map.of("organization",rs.getString(1),"code",rs.getString(2),
                "name",rs.getString(3),"unit",rs.getString(4))); });
        for(String data:db.queryForList("SELECT raw_payload FROM kingdee_purchase_snapshot",String.class)) {
            JsonNode row=json.readTree(data);
            String org=row.path("org_number").asText();
            for(JsonNode line:row.path("billentry")) {
                String code=line.path("material_number").asText(), unit=line.path("unit_number").asText();
                if(!org.isBlank()&&!code.isBlank()&&!unit.isBlank())
                    options.add(Map.of("organization",org,"code",code,"unit",unit,"name",line.path("material_name").asText()));
            }
        }
        return Map.of("sourceCodes",codes,"options",options);
    }

    record MappingRequest(String organization,Map<String,MaterialChoice> materials) {}
    record MaterialChoice(String code,String unit) {}

    synchronized Map<String,Object> saveMapping(String id,MappingRequest request) throws Exception {
        if(db.queryForObject("SELECT COUNT(*) FROM document_relation WHERE instance_id=? AND kingdee_form_id='pm_purapplybill'",Integer.class,id)>0)
            throw new IllegalArgumentException("该审批已有金蝶单据");
        Map<String,Object> available=mapping(id);
        List<?> codes=(List<?>)available.get("sourceCodes");
        Set<?> options=(Set<?>)available.get("options");
        if(request.materials()==null || request.organization()==null || !request.materials().keySet().equals(new HashSet<>(codes)))
            throw new IllegalArgumentException("请为每种审批物料配置映射");
        for(MaterialChoice choice:request.materials().values()) {
            if(choice==null || options.stream().noneMatch(option -> {
                Map<?,?> item=(Map<?,?>)option;
                return request.organization().equals(item.get("organization")) && choice.code().equals(item.get("code")) && choice.unit().equals(item.get("unit"));
            })) throw new IllegalArgumentException("请选择目录内已验证的测试物料及单位");
        }
        List<String> previous=db.queryForList("SELECT rule_json FROM purchase_approval_mapping WHERE instance_id=?",String.class,id);
        JsonNode configured=previous.isEmpty()?api.purchaseRules().path("instances").path(id):json.readTree(previous.getFirst());
        var merged=configured.isObject()?((com.fasterxml.jackson.databind.node.ObjectNode)configured).deepCopy():json.createObjectNode();
        merged.put("organization",request.organization());
        merged.set("materials",json.valueToTree(request.materials()));
        merged.put("testOnly",true);
        String rule=json.writeValueAsString(merged);
        db.update("""
            INSERT INTO purchase_approval_mapping(instance_id,rule_json) VALUES(?,?)
            ON DUPLICATE KEY UPDATE rule_json=VALUES(rule_json),updated_at=CURRENT_TIMESTAMP
            """,id,rule);
        return Map.of("saved",true);
    }
    List<Map<String,Object>> approvals() {
        List<Map<String,Object>> rows=db.queryForList("""
            SELECT a.instance_id,a.approval_status,a.updated_at,t.status,t.last_error,
               (SELECT MIN(r.document_no) FROM document_relation r WHERE r.instance_id=a.instance_id AND r.kingdee_form_id='pm_purapplybill') document_no,
               (SELECT MIN(r.document_no) FROM document_relation r WHERE r.instance_id=a.instance_id AND r.kingdee_form_id='im_otheroutbill') outbound_no,
               (SELECT o.status FROM sync_task o WHERE o.task_key=CONCAT('REAL_PURCHASE_OUTBOUND:',a.instance_id)) outbound_status,
               (SELECT o.last_error FROM sync_task o WHERE o.task_key=CONCAT('REAL_PURCHASE_OUTBOUND:',a.instance_id)) outbound_error,
               (SELECT MIN(r.document_no) FROM document_relation r WHERE r.instance_id=a.instance_id AND r.kingdee_form_id='pm_purorderbill') purchase_order_no,
               (SELECT MIN(r.document_no) FROM document_relation r WHERE r.instance_id=a.instance_id AND r.kingdee_form_id='im_purinbill') purchase_receipt_no,
               (SELECT r.document_status FROM document_relation r WHERE r.instance_id=a.instance_id AND r.kingdee_form_id='im_purinbill' ORDER BY r.id DESC LIMIT 1) purchase_receipt_status,
               (SELECT i.status FROM sync_task i WHERE i.task_key=CONCAT('REAL_PURCHASE_INBOUND:',a.instance_id)) inbound_status,
               (SELECT i.last_error FROM sync_task i WHERE i.task_key=CONCAT('REAL_PURCHASE_INBOUND:',a.instance_id)) inbound_error,
               a.raw_payload raw_payload
            FROM approval_record a LEFT JOIN sync_task t ON t.task_key=CONCAT('REAL_PURCHASE:',a.instance_id)
            WHERE a.approval_code=? AND a.business_type='PROCUREMENT' ORDER BY a.created_at DESC
            """,template);
        for(Map<String,Object> row:rows) {
            String raw=Objects.toString(row.remove("raw_payload"),"");
            try {
                JsonNode payload=json.readTree(raw);
                row.put("serial_no",payload.path("serial_number").asText(""));
                row.put("involves_warehouse",PurchaseStockOutbound.involvesWarehouse(adapter.normalize(payload,null)));
            } catch(Exception invalid) {
                row.put("serial_no","");
                row.put("involves_warehouse",false); // keep the row visible even if legacy form data is invalid
            }
        }
        rows.sort(Comparator.comparing((Map<String,Object> row)->Objects.toString(row.get("serial_no"),"")).reversed());
        return rows;
    }
}
