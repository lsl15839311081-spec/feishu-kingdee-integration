package cn.team.integration;

import cn.team.integration.business.supply.RealSupplyQueryAdapter.StockQuery;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Refreshes the inventory snapshot used by the Feishu material lookup table. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
class MaterialInventorySync {
    static final String OK="OK";
    static final String NO_RECORD="NO_RECORD";
    static final String ERROR="ERROR";
    static final String DISABLED="DISABLED";
    static final String NO_STOCK_MESSAGE="未查到该组织/仓库/物料/单位的可用量记录";

    private final SupplyRealQueries queries;
    private final JdbcTemplate db;
    private final String warehouse;

    MaterialInventorySync(SupplyRealQueries queries,JdbcTemplate db,
            @Value("${integration.real-test.material-inventory-warehouse:CK-001}") String warehouse) {
        this.queries=queries;this.db=db;
        this.warehouse=warehouse==null||warehouse.isBlank()?"CK-001":warehouse.trim();
    }

    /**
     * Uses the raw material query rows so the same refresh also captures 规格型号
     * and the active state. A failed stock query never fails the material sync:
     * it is stored as ERROR/NO_RECORD and the next scheduled run retries it.
     */
    Map<String,Object> refresh(Collection<JsonNode> materials) {
        db.update("""
            UPDATE integration_material_inventory
            SET query_state='DISABLED',available_quantity=NULL,query_error=NULL,queried_at=CURRENT_TIMESTAMP
            WHERE warehouse_code=?
            """,warehouse);
        int ok=0,noRecord=0,errors=0,disabled=0;
        for(JsonNode row:materials) {
            String org=row.path("org_number").asText(),code=row.path("number").asText();
            if(org.isBlank()||code.isBlank()) throw new IllegalArgumentException("物料缺少组织或编码");
            String unit=row.path("baseunit_number").asText();
            boolean active="1".equals(row.path("enable").asText())&&"C".equals(row.path("status").asText());
            if(!active) { disabled++; continue; }
            BigDecimal available=null;
            String state,error=null;
            if(unit.isBlank()) {
                state=ERROR;error="缺少基本单位";errors++;
            } else {
                try {
                    Map<String,Object> result=queries.available(new StockQuery(org,warehouse,code,unit));
                    available=new BigDecimal(String.valueOf(result.get("availableQuantity")));
                    state=OK;ok++;
                } catch(Exception ex) {
                    if(ex instanceof InterruptedException) Thread.currentThread().interrupt();
                    error=message(ex);
                    if(error.contains(NO_STOCK_MESSAGE)) {state=NO_RECORD;noRecord++;}
                    else {state=ERROR;errors++;}
                }
            }
            save(row,org,code,unit,available,state,error);
        }
        Map<String,Object> summary=new LinkedHashMap<>();
        summary.put("warehouse",warehouse);
        summary.put("ok",ok);
        summary.put("noRecord",noRecord);
        summary.put("errors",errors);
        summary.put("disabled",disabled);
        return summary;
    }

    private void save(JsonNode row,String org,String code,String unit,BigDecimal available,String state,String error) {
        String name=row.path("name").asText("");
        String specification=row.path("modelnum").asText("");
        if(specification.isBlank()) specification=row.path("specification").asText("");
        db.update("""
            INSERT INTO integration_material_inventory
              (organization_code,warehouse_code,material_code,material_name,specification,unit_code,
               available_quantity,query_state,query_error,queried_at)
            VALUES(?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
            ON DUPLICATE KEY UPDATE material_name=VALUES(material_name),specification=VALUES(specification),
              available_quantity=VALUES(available_quantity),query_state=VALUES(query_state),
              query_error=VALUES(query_error),queried_at=CURRENT_TIMESTAMP
            """,org,warehouse,code,limit(name,255),limit(specification,255),unit,available,state,limit(error,500));
    }

    List<Map<String,Object>> records() {
        return db.queryForList("""
            SELECT organization_code,material_code,material_name,specification,unit_code,
                   available_quantity,query_state,query_error,queried_at,warehouse_code
            FROM integration_material_inventory ORDER BY organization_code,material_code
            """);
    }

    private static String message(Exception ex) {
        if(ex.getMessage()!=null&&!ex.getMessage().isBlank()) return ex.getMessage();
        for(Throwable t=ex.getCause();t!=null;t=t.getCause()) if(t.getMessage()!=null&&!t.getMessage().isBlank()) return t.getMessage();
        return ex.getClass().getSimpleName();
    }

    private static String limit(String value,int max) {
        return value==null?null:value.length()<=max?value:value.substring(0,max);
    }
}
