package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import cn.team.integration.business.supply.PurchaseLineMapping;
import cn.team.integration.business.supply.RealSupplyQueryAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

/** Creates and audits a stock-consuming other-outbound bill for warehouse purchase requests. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class PurchaseStockOutbound {
    static final String TASK_KEY_PREFIX="REAL_PURCHASE_OUTBOUND:";
    // Published copy of the standard batchAdd API with forcedSubmit=submit (test tenant).
    static final String ADD_PATH="/v2/bo13/im/im_otheroutbill/batchAddAuto";
    static final String AUDIT_PATH="/v2/im/im_otheroutbill/billbatchAudit";
    static final String QUERY_PATH="/v2/im/im_otheroutbill/query";
    static final String FORM_ID="im_otheroutbill";
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FeishuProcurementAdapter adapter;
    private final SupplyRealQueries queries;
    private final FoundationMappings foundation;
    private final boolean enabled;
    private final String warehouse;

    PurchaseStockOutbound(EnterpriseApiClient api,JdbcTemplate db,ObjectMapper json,
            FeishuProcurementAdapter adapter,SupplyRealQueries queries,FoundationMappings foundation,
            @Value("${integration.real-test.purchase-outbound-enabled:true}") boolean enabled,
            @Value("${integration.real-test.purchase-outbound-warehouse:CK-001}") String warehouse) {
        this.api=api;this.db=db;this.json=json;this.adapter=adapter;this.queries=queries;this.foundation=foundation;this.enabled=enabled;
        this.warehouse=warehouse==null||warehouse.isBlank()?"CK-001":warehouse.trim();
    }

    static boolean involvesWarehouse(Models.Approval source) {
        return source!=null&&yes(source.fields().get("involvesWarehouse"));
    }
    private static boolean yes(Object value) {
        if(value==null) return false;
        if(value instanceof Boolean bool) return bool;
        if(value instanceof Collection<?> values) return values.stream().anyMatch(PurchaseStockOutbound::yes);
        if(value instanceof Map<?,?> values) return values.values().stream().anyMatch(PurchaseStockOutbound::yes);
        String text=String.valueOf(value).trim();
        return "是".equals(text)||"true".equalsIgnoreCase(text)||"1".equals(text);
    }

    @Scheduled(initialDelayString="30000",fixedDelayString="${integration.real-test.purchase-outbound-interval-ms:60000}")
    void scheduled() {
        if(!enabled) return;
        List<String> ids=db.queryForList("""
            SELECT instance_id FROM sync_task
            WHERE task_type='REAL_PURCHASE_OUTBOUND' AND instance_id IS NOT NULL
              AND status IN ('PENDING','FAILED','RUNNING')
            """,String.class);
        for(String id:ids) {
            try { process(id); }
            catch(Exception ignored) { /* the task row keeps the failure */ }
        }
    }
    Map<String,Object> manual(String id) { return process(id); }

    private synchronized Map<String,Object> process(String id) {
        String key=TASK_KEY_PREFIX+id;
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_PURCHASE_OUTBOUND','FEISHU','KINGDEE','PENDING',0)
            ON DUPLICATE KEY UPDATE task_key=VALUES(task_key)
            """,key,id);
        long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
        int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task)+1;
        db.update("UPDATE sync_task SET status='RUNNING',retry_count=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",attempt,task);
        Map<String,Object> details=new LinkedHashMap<>();
        try {
            if(!enabled) throw new IllegalStateException("采购领料出库自动处理未启用");
            if(!api.pointsToKingdeeTestAccount()) throw new IllegalArgumentException("只允许金蝶测试账套");
            JsonNode approval=api.readApproval(id);
            if(!id.equals(approval.path("instance_code").asText())) throw new IllegalArgumentException("Approval identity mismatch");
            if(!"APPROVED".equals(approval.path("status").asText()))
                return finish(task,attempt,"REVIEW_REQUIRED",details,"采购审批当前不是已通过");
            Models.Approval source=adapter.normalize(approval,null);
            if(!involvesWarehouse(source))
                return finish(task,attempt,"SKIPPED",details,"不涉及仓库，不生成领料出库单");
            List<String> orgs=db.queryForList("""
                SELECT kingdee_organization_code FROM document_relation
                WHERE instance_id=? AND kingdee_form_id='pm_purapplybill' ORDER BY id LIMIT 1
                """,String.class,id);
            if(orgs.isEmpty()) throw new IllegalArgumentException("未找到采购申请单，不能领料出库");
            String org=orgs.getFirst();
            JsonNode rule=rule(id);
            if(rule==null||!rule.isObject()) throw new IllegalArgumentException("缺少采购映射规则，不能生成领料出库单");
            String deliveryDate=Objects.toString(source.fields().get("expectedDeliveryDate"),"");
            List<Map<String,Object>> purchaseLines=PurchaseLineMapping.mapBasic(
                    (List<?>)source.fields().get("items"),org,deliveryDate,rule);
            List<Map<String,Object>> outboundLines=new ArrayList<>();
            for(Map<String,Object> line:purchaseLines) {
                Map<String,Object> out=new LinkedHashMap<>();
                out.put("linetype_number","010");
                out.put("material_number",line.get("material_number"));
                out.put("unit_number",line.get("unit_number"));
                out.put("qty",line.get("applyqty"));
                out.put("warehouse_number",warehouse);
                out.put("outinvtype_number","110");
                out.put("outinvstatus_number","110");
                out.put("outownertype","bos_org");
                out.put("outowner_number",org);
                out.put("outkeepertype","bos_org");
                out.put("outkeeper_number",org);
                outboundLines.add(out);
            }
            if(outboundLines.isEmpty()) throw new IllegalArgumentException("无领料出库明细");
            details.put("warehouse",warehouse);
            String billno=billNo(id);
            JsonNode row=find(billno);
            if(row==null) {
                List<Map<String,Object>> stockBefore=stockSnapshot(org,outboundLines);
                ensureSufficientStock(stockBefore);
                details.put("stockBefore",stockBefore);
                var mapped=foundation.resolveApproval(approval.path("user_id").asText(),
                        approval.path("open_id").asText(),org,approval.path("department_id").asText());
                String department=mapped.departmentCode();
                if(department==null||department.isBlank()) throw new IllegalArgumentException("缺少领用部门映射");
                details.put("department",department);
                Map<String,Object> header=new LinkedHashMap<>();
                header.put("org_number",org);
                header.put("bizdept_number",department);
                header.put("billno",billno);
                header.put("billtype_number","im_OtherOutBill_STD_BT_S");
                header.put("biztype_number","355");
                header.put("invscheme_number","355");
                header.put("biztime",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
                header.put("comment","飞书采购领料："+id);
                header.put("billentry",outboundLines);
                Map<String,Object> request=new LinkedHashMap<>();
                request.put("data",List.of(header));
                details.put("request",request);
                api.saveKingdee(ADD_PATH,request,"PURCHASE_OUTBOUND:"+id+":ADD");
                row=find(billno);
                if(row==null) throw new IllegalStateException("其他出库单新增后回查不到");
            }
            String billStatus=row.path("billstatus").asText();
            details.put("document",document(row));
            if(!"C".equals(billStatus)) {
                if(!"A".equals(billStatus)&&!"B".equals(billStatus))
                    throw new IllegalStateException("其他出库单状态异常: "+billStatus);
                Map<String,Object> audit=new LinkedHashMap<>();
                audit.put("data",Map.of("billno",List.of(billno)));
                api.saveKingdee(AUDIT_PATH,audit,"PURCHASE_OUTBOUND:"+id+":AUDIT");
                row=find(billno);
                if(row==null) throw new IllegalStateException("其他出库单审核后回查不到");
                billStatus=row.path("billstatus").asText();
                details.put("document",document(row));
            }
            if(!"C".equals(billStatus)) throw new IllegalStateException("其他出库单未审核通过: "+billStatus);
            details.put("stockAfter",stockSnapshot(org,outboundLines));
            db.update("""
                INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,kingdee_document_id,document_status)
                VALUES(?,?,'im_otheroutbill',?,?,?) ON DUPLICATE KEY UPDATE kingdee_document_id=VALUES(kingdee_document_id),
                document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
                """,id,org,billno,row.path("id").asText(),billStatus);
            return finish(task,attempt,"VERIFIED",details,null);
        } catch(IllegalArgumentException ex) {
            return finish(task,attempt,"NEEDS_MAPPING",details,message(ex));
        } catch(Exception ex) {
            return finish(task,attempt,"FAILED",details,message(ex));
        }
    }

    private JsonNode rule(String id) throws Exception {
        List<String> stored=db.queryForList("SELECT rule_json FROM purchase_approval_mapping WHERE instance_id=?",String.class,id);
        if(!stored.isEmpty()) return json.readTree(stored.getFirst());
        return api.purchaseRules().path("instances").path(id);
    }
    private static String billNo(String id) {
        String compact=id.replace("-","");
        return "FKCK-"+compact.substring(0,Math.min(16,compact.length()));
    }
    private JsonNode find(String billno) throws Exception {
        JsonNode data=api.queryKingdee(QUERY_PATH,Map.of("data",Map.of("billno",billno),"pageNo",1,"pageSize",10)).path("data");
        JsonNode rows=data.path("rows");
        if(!rows.isArray()) throw new IllegalStateException("其他出库单查询未返回 rows");
        JsonNode result=null;
        for(JsonNode row:rows) if(billno.equals(row.path("billno").asText())) {
            if(result!=null) throw new IllegalStateException("重复的其他出库单");
            result=row;
        }
        return result;
    }
    private Map<String,Object> document(JsonNode row) {
        Map<String,Object> document=new LinkedHashMap<>();
        document.put("billno",row.path("billno").asText());
        document.put("id",row.path("id").asText());
        document.put("status",row.path("billstatus").asText());
        return document;
    }
    private List<Map<String,Object>> stockSnapshot(String org,List<Map<String,Object>> lines) {
        Map<String,Map<String,Object>> grouped=new LinkedHashMap<>();
        for(Map<String,Object> line:lines) {
            String material=Objects.toString(line.get("material_number"),"");
            String unit=Objects.toString(line.get("unit_number"),"");
            String key=material+"\u0000"+unit;
            Map<String,Object> snapshot=grouped.computeIfAbsent(key,ignored->{
                Map<String,Object> entry=new LinkedHashMap<>();
                entry.put("material",material);
                entry.put("unit",unit);
                entry.put("required",BigDecimal.ZERO);
                return entry;
            });
            BigDecimal quantity=line.get("qty") instanceof BigDecimal value?value
                    :new BigDecimal(Objects.toString(line.get("qty"),"0"));
            snapshot.put("required",((BigDecimal)snapshot.get("required")).add(quantity));
        }
        for(Map<String,Object> snapshot:grouped.values()) {
            try {
                Map<String,Object> stock=queries.available(new RealSupplyQueryAdapter.StockQuery(org,warehouse,
                        Objects.toString(snapshot.get("material")),Objects.toString(snapshot.get("unit"))));
                snapshot.put("availableQuantity",stock.get("availableQuantity"));
            } catch(Exception ex) { snapshot.put("error",ex.getClass().getSimpleName()); }
        }
        return new ArrayList<>(grouped.values());
    }

    private static void ensureSufficientStock(List<Map<String,Object>> stock) {
        for(Map<String,Object> snapshot:stock) {
            if(snapshot.containsKey("error"))
                throw new IllegalStateException("库存查询失败，停止生成其他出库单");
            Object available=snapshot.get("availableQuantity");
            if(!(available instanceof BigDecimal quantity))
                throw new IllegalStateException("金蝶未返回可用量，停止生成其他出库单");
            BigDecimal required=(BigDecimal)snapshot.get("required");
            if(quantity.compareTo(required)<0)
                throw new IllegalStateException("库存不足："+snapshot.get("material")+" 可用 "+quantity+"，需要 "+required);
        }
    }
    private static String message(Exception ex) {
        String text=ex.getMessage();
        if(text==null||text.isBlank()) return ex.getClass().getSimpleName();
        return text.length()>500?text.substring(0,500):text;
    }
    private Map<String,Object> finish(long task,int attempt,String status,Map<String,Object> details,String error) {
        try {
            var out=new LinkedHashMap<String,Object>(details);
            out.put("success","VERIFIED".equals(status));
            out.put("stage",status);
            out.put("error",error);
            out.put("taskId",task);
            db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",status,error,task);
            db.update("""
                INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message) VALUES(?,?,?,?,?)
                """,task,attempt,"REAL_PURCHASE_OUTBOUND",status,error);
            String previous=db.queryForObject("SELECT request_payload FROM sync_task WHERE id=?",String.class,task);
            ObjectNode payload=previous==null?json.createObjectNode():(ObjectNode)json.readTree(previous);
            payload.set("latestResult",json.valueToTree(out));
            db.update("UPDATE sync_task SET request_payload=? WHERE id=?",payload.toString(),task);
            return out;
        } catch(Exception malformed) {
            throw new IllegalStateException("Invalid stored outbound task",malformed);
        }
    }
}

@RestController
@RequestMapping("/api/delivery/catalog/approvals")
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class PurchaseStockOutboundApi {
    private final PurchaseStockOutbound outbound;
    PurchaseStockOutboundApi(PurchaseStockOutbound outbound) { this.outbound=outbound; }
    @PostMapping("/{id}/outbound") Map<String,Object> outbound(@PathVariable String id) { return outbound.manual(id); }
}
