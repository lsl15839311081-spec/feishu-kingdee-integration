package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read-only catalog of Kingdee other-in/other-out bills.
 * Unlike the Feishu-triggered task list, this also surfaces bills created or edited
 * directly in Kingdee. It never writes ERP documents or stock.
 */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class SupplyInventoryCatalog {
    private static final String TASK_KEY="KINGDEE:INVENTORY:CATALOG";
    private static final List<String> DIRECTIONS=List.of("IN","OUT");
    private static final int PAGE_SIZE=100;
    private final EnterpriseApiClient api;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    SupplyInventoryCatalog(EnterpriseApiClient api,JdbcTemplate db,ObjectMapper json,TransactionTemplate tx) {
        this.api=api;this.db=db;this.json=json;this.tx=tx;
    }

    @Scheduled(initialDelayString="20000",fixedDelayString="${integration.real-test.inventory-catalog-interval-ms:120000}")
    void scheduled() {
        try { refresh(); }
        catch (Exception ignored) { /* The attempt and per-direction result are recorded in sync_task/sync_log. */ }
    }

    synchronized Map<String,Object> refresh() {
        db.update("""
            INSERT INTO sync_task(task_key,task_type,source_system,target_system,status,retry_count)
            VALUES(?, 'KINGDEE_INVENTORY_CATALOG','KINGDEE','PLATFORM','RUNNING',1)
            ON DUPLICATE KEY UPDATE status='RUNNING',retry_count=retry_count+1,updated_at=CURRENT_TIMESTAMP
            """,TASK_KEY);
        long task=db.queryForObject("SELECT id FROM sync_task WHERE task_key=?",Long.class,TASK_KEY);
        int attempt=db.queryForObject("SELECT retry_count FROM sync_task WHERE id=?",Integer.class,task);
        long start=System.nanoTime();
        List<String> errors=new ArrayList<>();
        int count=0;
        try {
            JsonNode config=api.config("supply-inventory-catalog.json");
            for(String direction:DIRECTIONS) {
                try {
                    Map<String,JsonNode> rows=fetch(direction,config);
                    tx.executeWithoutResult(status->save(direction,rows));
                    count+=rows.size();
                    log(task,attempt,direction,"SUCCESS",null,start);
                } catch (Exception ex) {
                    errors.add(direction+": "+ex.getClass().getSimpleName());
                    log(task,attempt,direction,"FAILED",ex.getClass().getSimpleName(),start);
                }
            }
            boolean success=errors.isEmpty();
            db.update("UPDATE sync_task SET status=?,last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    success?"VERIFIED":"FAILED",success?null:String.join("; ",errors),task);
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("success",success);result.put("count",count);result.put("errors",errors);
            return result;
        } catch (Exception ex) {
            String error=ex.getClass().getSimpleName();
            db.update("UPDATE sync_task SET status='FAILED',last_error=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",error,task);
            log(task,attempt,"BOTH","FAILED",error,start);
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("success",false);result.put("count",0);result.put("errors",List.of(error));
            return result;
        }
    }

    private Map<String,JsonNode> fetch(String direction,JsonNode config) throws Exception {
        String path=path(direction,config);
        Map<String,Object> filter=filter(direction,config);
        Map<String,JsonNode> rows=new LinkedHashMap<>();
        for(int page=1;page<=1000;page++) {
            Map<String,Object> request=new LinkedHashMap<>();
            request.put("pageNo",page);request.put("pageSize",PAGE_SIZE);request.put("data",filter);
            JsonNode data=api.queryKingdee(path,request).path("data");
            JsonNode batch=data.path("rows");
            if(!batch.isArray()) throw new IllegalStateException("Missing inventory bill rows");
            int before=rows.size();
            for(JsonNode row:batch) {
                String id=text(row,"id"),no=text(row,"billno");
                if(id.isBlank()||no.isBlank()) throw new IllegalStateException("Missing inventory bill identity");
                rows.put(id,enrich(direction,config,row));
            }
            int total=data.path("totalCount").asInt(-1);
            boolean paginationUnknown=!data.path("lastPage").isBoolean()&&total<=0;
            if(data.path("lastPage").asBoolean(false)||batch.isEmpty()||(total>0&&rows.size()>=total)
                    ||(paginationUnknown&&batch.size()<PAGE_SIZE)) return rows;
            if(rows.size()==before) throw new IllegalStateException("Inventory bill pagination did not advance");
        }
        throw new IllegalStateException("Inventory bill page limit");
    }

    private static JsonNode section(JsonNode config,String direction) {
        JsonNode node=config.path(direction.toLowerCase(Locale.ROOT));
        if(!node.isObject()) node=config.path(direction);
        return node;
    }

    private static String path(String direction,JsonNode config) {
        String configured=section(config,direction).path("path").asText("").trim();
        if(!configured.isBlank()) return configured;
        return "IN".equals(direction)?"/v2/im/im_otherinbill/getList":"/v2/im/im_otheroutbill/getList";
    }

    private static String detailPath(String direction,JsonNode config) {
        String configured=section(config,direction).path("detailPath").asText("").trim();
        if(!configured.isBlank()) return configured;
        return "IN".equals(direction)?"/v2/im/im_otherinbill/query":"/v2/im/im_otheroutbill/query";
    }

    private Map<String,Object> filter(String direction,JsonNode config) {
        JsonNode section=section(config,direction);
        JsonNode filter=section.path("filter");
        Map<String,Object> result=new LinkedHashMap<>();
        if(filter.isObject()) filter.properties().forEach(entry->result.put(entry.getKey(),json.convertValue(entry.getValue(),Object.class)));
        int lookback=Math.max(1,Math.min(90,section.path("lookbackDays").asInt(config.path("lookbackDays").asInt(30))));
        LocalDate end=LocalDate.now(ZoneId.of("Asia/Shanghai"));
        result.putIfAbsent("start_biztime",end.minusDays(lookback).toString());
        result.putIfAbsent("end_biztime",end.toString());
        String organization=section.path("organization").asText("").trim();
        if(!organization.isBlank()) result.putIfAbsent("org_number",List.of(organization));
        return result;
    }

    private JsonNode enrich(String direction,JsonNode config,JsonNode row) {
        String detailPath=detailPath(direction,config);
        if(detailPath.isBlank()||!needsDetail(row)) return row;
        try {
            String no=text(row,"billno");
            Map<String,Object> request=new LinkedHashMap<>();
            request.put("data",Map.of("billno",no));
            request.put("pageNo",1);
            request.put("pageSize",10);
            JsonNode data=api.queryKingdee(detailPath,request).path("data");
            JsonNode details=data.path("rows");
            if(!details.isArray()&&data.isArray()) details=data;
            if(details.isArray()) for(JsonNode detail:details)
                if(no.equals(text(detail,"billno"))) return merge(row,detail);
        } catch (Exception ignored) {
            // The list row already carries enough information to display the bill.
        }
        return row;
    }

    private boolean needsDetail(JsonNode row) {
        if(text(row,"org_number").isBlank()) return true;
        JsonNode entries=entries(row);
        if(entries==null) return true;
        for(JsonNode item:entries) {
            if(!item.isObject()) continue;
            if(text(item,"unit_number").isBlank()||text(item,"warehouse_number").isBlank()) return true;
        }
        return false;
    }

    private JsonNode entries(JsonNode row) {
        for(String key:List.of("billentry","entries","entry","details","detail"))
            if(row.path(key).isArray()) return row.path(key);
        return null;
    }

    private JsonNode merge(JsonNode listRow,JsonNode detail) {
        if(!detail.isObject()) return listRow;
        ObjectNode merged=listRow.deepCopy();
        detail.properties().forEach(entry->merged.set(entry.getKey(),entry.getValue().deepCopy()));
        return merged;
    }

    private void save(String direction,Map<String,JsonNode> rows) {
        String formId="IN".equals(direction)?"im_otherinbill":"im_otheroutbill";
        for(JsonNode row:rows.values()) {
            String id=text(row,"id"),no=text(row,"billno");
            String org=text(row,"org_number","org.number","organization_number","org_name");
            String status=text(row,"billstatus","bill_status","documentstatus","document_status","status");
            String biztime=text(row,"biztime","business_date","biz_date","date");
            String modified=text(row,"modifytime","modified_time");
            ArrayNode lines=lines(row);
            String warehouse=text(row,"warehouse_number","warehouse.number","warehouse_name","warehouse");
            if(warehouse.isBlank()&&!lines.isEmpty()) warehouse=lines.get(0).path("warehouse").asText("");
            db.update("""
                INSERT INTO kingdee_inventory_snapshot(direction,document_id,document_no,organization_code,document_status,
                    business_date,warehouse_code,modified_time,raw_payload)
                VALUES(?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE document_no=VALUES(document_no),
                    organization_code=VALUES(organization_code),document_status=VALUES(document_status),
                    business_date=VALUES(business_date),warehouse_code=VALUES(warehouse_code),
                    modified_time=VALUES(modified_time),raw_payload=VALUES(raw_payload),synced_at=CURRENT_TIMESTAMP
                """,direction,id,no,org,status,biztime,warehouse,modified,row.toString());
            db.update("""
                UPDATE document_relation SET document_status=?,updated_at=CURRENT_TIMESTAMP
                WHERE kingdee_form_id=? AND (kingdee_document_id=? OR document_no=?)
                """,status,formId,id,no);
        }
    }

    List<Map<String,Object>> records() {
        return db.query("""
            SELECT s.*, (SELECT MIN(r.instance_id) FROM document_relation r
                WHERE r.kingdee_form_id=CASE WHEN s.direction='IN' THEN 'im_otherinbill' ELSE 'im_otheroutbill' END
                  AND (r.kingdee_document_id=s.document_id OR r.document_no=s.document_no)) instance_id
            FROM kingdee_inventory_snapshot s
            ORDER BY s.business_date DESC,s.document_no DESC
            """,(rs,n)->{
            JsonNode raw;
            try { raw=json.readTree(rs.getString("raw_payload")); }
            catch (Exception ex) { throw new IllegalStateException("Invalid inventory snapshot"); }
            ArrayNode lines=lines(raw);
            String instanceId=rs.getString("instance_id");
            Map<String,Object> result=new LinkedHashMap<>();
            result.put("documentId",rs.getString("document_id"));
            result.put("documentNo",rs.getString("document_no"));
            result.put("direction",rs.getString("direction"));
            result.put("organization",rs.getString("organization_code"));
            result.put("status",rs.getString("document_status"));
            result.put("date",rs.getString("business_date"));
            result.put("warehouse",rs.getString("warehouse_code"));
            result.put("instanceId",instanceId);
            result.put("source",instanceId==null||instanceId.isBlank()?"KINGDEE_MANUAL":"FEISHU");
            result.put("createdAt",raw.path("createtime").asText(""));
            result.put("syncedAt",rs.getTimestamp("synced_at").toString());
            result.put("lines",lines);
            result.put("lineSummary",lineSummary(lines));
            return result;
        });
    }

    private ArrayNode lines(JsonNode row) {
        JsonNode items=entries(row);
        ArrayNode out=json.createArrayNode();
        if(items==null) return out;
        for(JsonNode item:items) {
            if(!item.isObject()) continue;
            ObjectNode line=out.addObject();
            line.put("material",text(item,"material_number","material.number","material"));
            line.put("materialName",text(item,"material_name","materialname","material.name"));
            line.put("unit",text(item,"unit_number","unit.number","unit_name","unit.name","unit"));
            line.put("unitName",text(item,"unit_name","unit.name"));
            line.put("quantity",text(item,"qty","quantity","outqty","inqty"));
            line.put("warehouse",text(item,"warehouse_number","warehouse.number","warehouse_name","warehouse.name","warehouse"));
            line.put("warehouseName",text(item,"warehouse_name","warehouse.name"));
        }
        return out;
    }

    private static String lineSummary(ArrayNode lines) {
        List<String> values=new ArrayList<>();
        for(JsonNode line:lines) {
            String material=line.path("material").asText(""),quantity=line.path("quantity").asText(""),
                    unit=line.path("unit").asText("");
            values.add((material.isBlank()?"-":material)+" / "+(quantity.isBlank()?"-":quantity)+(unit.isBlank()?"":" "+unit));
        }
        return String.join("；",values);
    }

    private static String text(JsonNode node,String... names) {
        for(String name:names) {
            JsonNode value=node.path(name);
            if((value.isTextual()||value.isNumber())&&!value.asText().isBlank()) return value.asText();
        }
        return "";
    }

    private void log(long task,int attempt,String direction,String outcome,String error,long start) {
        db.update("""
            INSERT INTO sync_log(task_id,attempt_no,operation,outcome,error_message,duration_ms)
            VALUES(?,?,?,?,?,?)
            """,task,attempt,"KINGDEE_INVENTORY_LIST:"+direction,outcome,error,(System.nanoTime()-start)/1_000_000);
    }
}
