package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import cn.team.integration.business.supply.PurchaseLineMapping;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

/**
 * Non-warehouse purchases: purchase application -> purchase order -> purchase receipt.
 * The purchase order is submitted and audited so the receipt can reference it; the
 * receipt is only submitted. A person must audit it in Kingdee to increase stock.
 */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class PurchaseInboundFlow {
    static final String TASK_KEY_PREFIX="REAL_PURCHASE_INBOUND:";
    static final String PO_FORM="pm_purorderbill";
    static final String RECEIPT_FORM="im_purinbill";
    static final String PO_ADD="/v2/pm/pm_purorderbill/add";
    static final String PO_QUERY="/v2/pm/pm_purorderbill/query";
    static final String PO_SUBMIT="/v2/pm/pm_purorderbill/batchSubmit";
    static final String PO_AUDIT="/v2/pm/pm_purorderbill/batchAudit";
    static final String RECEIPT_ADD="/v2/im/im_purinbill/add";
    static final String RECEIPT_QUERY="/v2/im/im_purinbill/query";
    static final String RECEIPT_SUBMIT="/v2/im/im_purinbill/batchSubmit";
    static final String PURCHASE_ORDER_BILLTYPE="pm_PurOrderBill_STD_BT_S";
    static final String PURCHASE_RECEIPT_BILLTYPE="im_PurInBill_STD_BT_S";

    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final FeishuProcurementAdapter adapter;
    private final boolean enabled;
    private final String supplier;
    private final String warehouse;
    private final String taxRate;

    PurchaseInboundFlow(EnterpriseApiClient api,JdbcTemplate db,ObjectMapper json,FeishuProcurementAdapter adapter,
            @Value("${integration.real-test.purchase-inbound-enabled:true}") boolean enabled,
            @Value("${integration.real-test.purchase-inbound-supplier:Sup-000001}") String supplier,
            @Value("${integration.real-test.purchase-inbound-warehouse:CK-001}") String warehouse,
            @Value("${integration.real-test.purchase-inbound-taxrate:V13}") String taxRate) {
        this.api=api;this.db=db;this.json=json;this.adapter=adapter;this.enabled=enabled;
        this.supplier=requiredConfig(supplier,"采购订单供应商");
        this.warehouse=requiredConfig(warehouse,"采购入库仓库");
        this.taxRate=Objects.toString(taxRate,"").trim();
    }

    private static String requiredConfig(String value,String label) {
        if(value==null||value.isBlank()) throw new IllegalArgumentException("缺少配置: "+label);
        return value.trim();
    }

    private record InboundLine(String material,String unit,BigDecimal quantity,BigDecimal unitPrice) {}

    @Scheduled(initialDelayString="45000",fixedDelayString="${integration.real-test.purchase-inbound-interval-ms:60000}")
    void scheduled() {
        if(!enabled) return;
        List<String> ids=db.queryForList("""
            SELECT instance_id FROM sync_task
            WHERE task_type='REAL_PURCHASE_INBOUND' AND instance_id IS NOT NULL
              AND status IN ('PENDING','FAILED','RUNNING')
            """,String.class);
        for(String id:ids) {
            try { process(id); }
            catch(Exception ignored) { /* the task row keeps the failure */ }
        }
    }

    Map<String,Object> manual(String id) { return process(id); }

    /** Read-only diagnostics: inspect the actual Kingdee documents linked to one approval. */
    Map<String,Object> documents(String id) throws Exception {
        Map<String,Object> result=new LinkedHashMap<>();
        for(var target:List.of(
                Map.entry("purchaseOrder",PO_QUERY),
                Map.entry("purchaseReceipt",RECEIPT_QUERY))) {
            String form=target.getKey().equals("purchaseOrder")?PO_FORM:RECEIPT_FORM;
            List<String> numbers=db.queryForList("""
                SELECT document_no FROM document_relation
                WHERE instance_id=? AND kingdee_form_id=? ORDER BY id
                """,String.class,id,form);
            List<JsonNode> documents=new ArrayList<>();
            for(String number:numbers) {
                documents.add(api.queryKingdee(target.getValue(),
                        Map.of("data",Map.of("billno",number),"pageNo",1,"pageSize",10)).path("data"));
            }
            result.put(target.getKey(),documents);
        }
        return result;
    }

    private synchronized Map<String,Object> process(String id) {
        String key=TASK_KEY_PREFIX+id;
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count)
            VALUES(?,?,'REAL_PURCHASE_INBOUND','FEISHU','KINGDEE','PENDING',0)
            ON DUPLICATE KEY UPDATE task_key=VALUES(task_key)
            """,key,id);
        long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,key);
        int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task)+1;
        db.update("UPDATE sync_task SET status='RUNNING',retry_count=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",attempt,task);
        Map<String,Object> details=new LinkedHashMap<>();
        try {
            if(!enabled) throw new IllegalStateException("采购入库自动处理未启用");
            if(!api.pointsToKingdeeTestAccount()) throw new IllegalArgumentException("只允许金蝶测试账套");
            JsonNode approval=api.readApproval(id);
            if(!id.equals(approval.path("instance_code").asText())) throw new IllegalArgumentException("Approval identity mismatch");
            if(!"APPROVED".equals(approval.path("status").asText()))
                return finish(task,attempt,"REVIEW_REQUIRED",details,"采购审批当前不是已通过");
            Models.Approval source=adapter.normalize(approval,null);
            if(PurchaseStockOutbound.involvesWarehouse(source))
                return finish(task,attempt,"SKIPPED",details,"涉及仓库，不生成采购订单及采购入库单");
            List<Map<String,Object>> relations=db.queryForList("""
                SELECT kingdee_organization_code,kingdee_document_id,document_no FROM document_relation
                WHERE instance_id=? AND kingdee_form_id='pm_purapplybill' ORDER BY id LIMIT 1
                """,id);
            if(relations.isEmpty()) throw new IllegalArgumentException("未找到采购申请单，不能生成采购订单");
            String org=Objects.toString(relations.getFirst().get("kingdee_organization_code"),"").trim();
            if(org.isEmpty()) throw new IllegalArgumentException("采购申请单缺少组织");
            JsonNode rule=rule(id);
            if(rule==null||!rule.isObject()) throw new IllegalArgumentException("缺少采购映射规则，不能生成采购订单");
            Object rawItems=source.fields().get("items");
            if(!(rawItems instanceof List<?> sourceItems)||sourceItems.isEmpty())
                throw new IllegalArgumentException("采购明细为空");
            String deliveryDate=Objects.toString(source.fields().get("expectedDeliveryDate"),"");
            List<Map<String,Object>> basicLines=PurchaseLineMapping.mapBasic(sourceItems,org,deliveryDate,rule);
            if(basicLines.size()!=sourceItems.size())
                throw new IllegalStateException("采购申请明细与审批明细数量不一致");
            List<InboundLine> lines=new ArrayList<>();
            for(int i=0;i<basicLines.size();i++) {
                Map<String,Object> mapped=basicLines.get(i);
                Map<?,?> sourceLine=(Map<?,?>)sourceItems.get(i);
                BigDecimal quantity=decimal(mapped.get("applyqty"),"采购数量");
                BigDecimal amount=decimal(sourceLine.get("submittedAmount"),"费用明细金额");
                if(quantity.signum()<=0||amount.signum()<0)
                    throw new IllegalArgumentException("采购数量或费用明细金额无效");
                BigDecimal unitPrice=plain(amount.divide(quantity,10,RoundingMode.HALF_UP));
                lines.add(new InboundLine(Objects.toString(mapped.get("material_number"),""),
                        Objects.toString(mapped.get("unit_number"),""),plain(quantity),unitPrice));
            }
            if(lines.isEmpty()) throw new IllegalArgumentException("无采购入库明细");
            String today=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
            details.put("organization",org);
            details.put("purchaseApplication",Objects.toString(relations.getFirst().get("document_no"),""));
            details.put("supplier",supplier);
            details.put("warehouse",warehouse);
            details.put("lines",lines);

            String poNo=purchaseOrderNo(id);
            JsonNode po=findDocument(PO_QUERY,poNo);
            if(po==null) {
                Map<String,Object> request=purchaseOrderRequest(id,org,today,deliveryDate,lines);
                details.put("purchaseOrderRequest",request);
                api.saveKingdee(PO_ADD,Map.of("data",List.of(request)),"PURCHASE_INBOUND:"+id+":PO_ADD");
                po=findDocument(PO_QUERY,poNo);
                if(po==null) throw new IllegalStateException("采购订单新增后回查不到");
            }
            register(id,org,PO_FORM,po);
            details.put("purchaseOrder",document(po));
            String poStatus=po.path("billstatus").asText();
            if("A".equals(poStatus)) {
                api.saveKingdee(PO_SUBMIT,idsBody(po),"PURCHASE_INBOUND:"+id+":PO_SUBMIT");
                po=findDocument(PO_QUERY,poNo);
                if(po==null) throw new IllegalStateException("采购订单提交后回查不到");
                register(id,org,PO_FORM,po);
                details.put("purchaseOrder",document(po));
                poStatus=po.path("billstatus").asText();
            }
            if("B".equals(poStatus)) {
                api.saveKingdee(PO_AUDIT,idsBody(po),"PURCHASE_INBOUND:"+id+":PO_AUDIT");
                po=findDocument(PO_QUERY,poNo);
                if(po==null) throw new IllegalStateException("采购订单审核后回查不到");
                register(id,org,PO_FORM,po);
                details.put("purchaseOrder",document(po));
                poStatus=po.path("billstatus").asText();
            }
            if(!"C".equals(poStatus)) throw new IllegalStateException("采购订单未审核通过: "+poStatus);

            String receiptNo=receiptNo(id);
            JsonNode receipt=findDocument(RECEIPT_QUERY,receiptNo);
            if(receipt==null) {
                Map<String,Object> request=receiptRequest(id,org,today,lines);
                details.put("purchaseReceiptRequest",request);
                api.saveKingdee(RECEIPT_ADD,Map.of("data",List.of(request)),
                        "PURCHASE_INBOUND:"+id+":RECEIPT_ADD");
                receipt=findDocument(RECEIPT_QUERY,receiptNo);
                if(receipt==null) throw new IllegalStateException("采购入库单新增后回查不到");
            }
            register(id,org,RECEIPT_FORM,receipt);
            details.put("purchaseReceipt",document(receipt));
            String receiptStatus=receipt.path("billstatus").asText();
            if("A".equals(receiptStatus)) {
                api.saveKingdee(RECEIPT_SUBMIT,receiptSubmitBody(receipt),
                        "PURCHASE_INBOUND:"+id+":RECEIPT_SUBMIT");
                receipt=findDocument(RECEIPT_QUERY,receiptNo);
                if(receipt==null) throw new IllegalStateException("采购入库单提交后回查不到");
                register(id,org,RECEIPT_FORM,receipt);
                details.put("purchaseReceipt",document(receipt));
                receiptStatus=receipt.path("billstatus").asText();
            }
            if(!"B".equals(receiptStatus)&&!"C".equals(receiptStatus))
                throw new IllegalStateException("采购入库单未到已提交待审核状态: "+receiptStatus);
            if("B".equals(receiptStatus)) details.put("manualAuditRequired",true);
            else details.put("note","采购入库单已经审核，库存由金蝶更新");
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

    private Map<String,Object> purchaseOrderRequest(String id,String org,String today,String deliveryDate,List<InboundLine> lines) {
        List<Map<String,Object>> entries=new ArrayList<>();
        for(InboundLine line:lines) {
            Map<String,Object> entry=new LinkedHashMap<>();
            entry.put("linetype_number","010");
            entry.put("material_number",line.material());
            entry.put("unit_number",line.unit());
            entry.put("qty",line.quantity());
            entry.put("priceandtax",line.unitPrice());
            if(!taxRate.isEmpty()) entry.put("taxrateid_number",taxRate);
            entry.put("discounttype","NULL");
            entry.put("entryreqorg_number",org);
            entry.put("entryrecorg_number",org);
            entry.put("entrysettleorg_number",org);
            entry.put("ownertype","bos_org");
            entry.put("owner_number",org);
            entry.put("warehouse_number",warehouse);
            entry.put("deliverdate",deliveryDate);
            entry.put("entrycomment","飞书采购订单："+id);
            entries.add(entry);
        }
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("billno",purchaseOrderNo(id));
        request.put("org_number",org);
        request.put("billtype_number",PURCHASE_ORDER_BILLTYPE);
        request.put("biztype_number","110");
        request.put("biztime",today);
        request.put("supplier_number",supplier);
        request.put("settlecurrency_number","CNY");
        request.put("paymode","CASH");
        request.put("exratetable_number","ERT-01");
        request.put("exchangerate",1);
        request.put("istax",true);
        request.put("comment","飞书采购订单："+id);
        request.put("trdbillno",id);
        request.put("billentry",entries);
        return request;
    }

    private Map<String,Object> receiptRequest(String id,String org,String today,List<InboundLine> lines) {
        List<Map<String,Object>> entries=new ArrayList<>();
        for(InboundLine line:lines) {
            Map<String,Object> entry=new LinkedHashMap<>();
            entry.put("linetype_number","010");
            entry.put("material_number",line.material());
            entry.put("unit_number",line.unit());
            entry.put("qty",line.quantity());
            entry.put("warehouse_number",warehouse);
            entry.put("invstatus_number","110");
            entry.put("invtype_number","110");
            entry.put("priceandtax",line.unitPrice());
            if(!taxRate.isEmpty()) entry.put("taxrateid_number",taxRate);
            entry.put("ownertype","bos_org");
            entry.put("owner_number",org);
            entry.put("entrycomment","飞书采购入库："+id);
            entries.add(entry);
        }
        Map<String,Object> request=new LinkedHashMap<>();
        request.put("billno",receiptNo(id));
        request.put("biztime",today);
        request.put("comment","飞书采购入库："+id);
        request.put("istax",true);
        request.put("isinitbill",false);
        request.put("exratedate",today);
        request.put("paymode","CASH");
        request.put("org_number",org);
        request.put("billtype_number",PURCHASE_RECEIPT_BILLTYPE);
        request.put("bizorg_number",org);
        request.put("biztype_number","110");
        request.put("invscheme_number","110");
        request.put("supplier_number",supplier);
        request.put("exratetable_number","ERT-01");
        request.put("trdbillno",id);
        request.put("billentry",entries);
        return request;
    }

    private Map<String,Object> idsBody(JsonNode row) {
        String id=row.path("id").asText();
        if(id.isBlank()) throw new IllegalStateException("金蝶单据缺少 id");
        try { Long.parseLong(id); }
        catch(NumberFormatException ex) { throw new IllegalStateException("金蝶单据 id 不是数字"); }
        return Map.of("data",Map.of("ids",List.of(Long.parseLong(id))));
    }

    /**
     * The published purchase-receipt batchSubmit operation in this tenant
     * defines {@code id} as an Array&lt;Long&gt;. That differs from the purchase
     * order batchSubmit contract, which uses {@code ids}.
     */
    private Map<String,Object> receiptSubmitBody(JsonNode row) {
        String id=row.path("id").asText();
        if(id.isBlank()) throw new IllegalStateException("采购入库单缺少 id");
        return Map.of("data",Map.of("id",List.of(id)));
    }

    private JsonNode findDocument(String path,String billno) throws Exception {
        JsonNode data=api.queryKingdee(path,Map.of("data",Map.of("billno",billno),"pageNo",1,"pageSize",10)).path("data");
        JsonNode rows=data.path("rows");
        if(!rows.isArray()) throw new IllegalStateException("金蝶单据查询未返回 rows");
        JsonNode result=null;
        for(JsonNode row:rows) if(billno.equals(row.path("billno").asText())) {
            if(result!=null) throw new IllegalStateException("重复的金蝶单号: "+billno);
            result=row;
        }
        return result;
    }

    private void register(String id,String org,String form,JsonNode row) {
        db.update("""
            INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,kingdee_document_id,document_status)
            VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE kingdee_document_id=VALUES(kingdee_document_id),
            document_status=VALUES(document_status),updated_at=CURRENT_TIMESTAMP
            """,id,org,form,row.path("billno").asText(),row.path("id").asText(),row.path("billstatus").asText());
    }

    private Map<String,Object> document(JsonNode row) {
        Map<String,Object> document=new LinkedHashMap<>();
        document.put("billno",row.path("billno").asText());
        document.put("id",row.path("id").asText());
        document.put("status",row.path("billstatus").asText());
        return document;
    }

    private static BigDecimal decimal(Object value,String label) {
        try {
            String text=Objects.toString(value,"").trim();
            if(text.isEmpty()) throw new NumberFormatException();
            BigDecimal result=new BigDecimal(text);
            if(result.scale()>10||result.precision()-result.scale()>18) throw new NumberFormatException();
            return result;
        } catch(NumberFormatException ex) {
            throw new IllegalArgumentException(label+"无效");
        }
    }

    private static BigDecimal plain(BigDecimal value) {
        return new BigDecimal(value.stripTrailingZeros().toPlainString());
    }

    static String purchaseOrderNo(String id) { return "FKPO-"+compact(id); }
    static String receiptNo(String id) { return "FKRK-"+compact(id); }
    private static String compact(String id) {
        String compact=id.replace("-","");
        return compact.substring(0,Math.min(16,compact.length()));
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
                """,task,attempt,"REAL_PURCHASE_INBOUND",status,error);
            String previous=db.queryForObject("SELECT request_payload FROM sync_task WHERE id=?",String.class,task);
            ObjectNode payload=previous==null?json.createObjectNode():(ObjectNode)json.readTree(previous);
            payload.set("latestResult",json.valueToTree(out));
            db.update("UPDATE sync_task SET request_payload=? WHERE id=?",payload.toString(),task);
            return out;
        } catch(Exception malformed) {
            throw new IllegalStateException("Invalid stored inbound task",malformed);
        }
    }
}

@RestController
@RequestMapping("/api/delivery/catalog/approvals")
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class PurchaseInboundApi {
    private final PurchaseInboundFlow inbound;
    PurchaseInboundApi(PurchaseInboundFlow inbound) { this.inbound=inbound; }
    @PostMapping("/{id}/inbound") Map<String,Object> inbound(@PathVariable String id) { return inbound.manual(id); }
    @GetMapping("/{id}/documents") Map<String,Object> documents(@PathVariable String id) throws Exception {
        return inbound.documents(id);
    }
}
