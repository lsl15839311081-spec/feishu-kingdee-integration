package cn.team.integration;

import cn.team.integration.business.supply.RealSupplyQueryAdapter.StockQuery;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MaterialInventorySyncTest {
    final ObjectMapper json=new ObjectMapper();

    private JsonNode row(String org,String code,String name,String unit,String spec,String enable,String status) throws Exception {
        return json.readTree("""
            {"org_number":"%s","number":"%s","name":"%s","baseunit_number":"%s",
             "modelnum":"%s","enable":"%s","status":"%s"}
            """.formatted(org,code,name,unit,spec,enable,status));
    }

    @Test void storesAvailableQuantityAndDistinguishesNoRecordErrorAndDisabled() throws Exception {
        var data=new DriverManagerDataSource("jdbc:h2:mem:material-inventory-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        var queries=mock(SupplyRealQueries.class);
        when(queries.available(any())).thenAnswer(call->{
            StockQuery query=call.getArgument(0);
            return switch(query.material()) {
                case "M-OK" -> Map.of("availableQuantity",new BigDecimal("118.000000"));
                case "M-ZERO" -> Map.of("availableQuantity",BigDecimal.ZERO);
                case "M-MISSING" -> throw new IllegalStateException(MaterialInventorySync.NO_STOCK_MESSAGE);
                default -> throw new IllegalStateException("timeout");
            };
        });
        var sync=new MaterialInventorySync(queries,db,"CK-001");
        List<JsonNode> rows=List.of(
                row("ryhk.test","M-OK","物料1","pcs","MODEL-1","1","C"),
                row("ryhk.test","M-ZERO","零库存","pcs","MODEL-Z","1","C"),
                row("ryhk.test","M-MISSING","无记录","pcs","MODEL-M","1","C"),
                row("ryhk.test","M-ERROR","查询失败","pcs","MODEL-E","1","C"),
                row("ryhk.test","M-DISABLED","停用物料","pcs","MODEL-D","0","C"));

        var summary=sync.refresh(rows);

        assertEquals("CK-001",summary.get("warehouse"));
        assertEquals(2,summary.get("ok"));
        assertEquals(1,summary.get("noRecord"));
        assertEquals(1,summary.get("errors"));
        assertEquals(1,summary.get("disabled"));
        Map<String,Object> ok=db.queryForMap("SELECT * FROM integration_material_inventory WHERE material_code='M-OK'");
        assertEquals(0,new BigDecimal("118").compareTo((BigDecimal)ok.get("AVAILABLE_QUANTITY")));
        assertEquals("OK",ok.get("QUERY_STATE"));
        assertEquals("MODEL-1",ok.get("SPECIFICATION"));
        Map<String,Object> zero=db.queryForMap("SELECT * FROM integration_material_inventory WHERE material_code='M-ZERO'");
        assertEquals(0,BigDecimal.ZERO.compareTo((BigDecimal)zero.get("AVAILABLE_QUANTITY")));
        assertEquals("OK",zero.get("QUERY_STATE"));
        assertNull(db.queryForObject("SELECT available_quantity FROM integration_material_inventory WHERE material_code='M-MISSING'",BigDecimal.class));
        assertEquals("NO_RECORD",db.queryForObject("SELECT query_state FROM integration_material_inventory WHERE material_code='M-MISSING'",String.class));
        assertNull(db.queryForObject("SELECT available_quantity FROM integration_material_inventory WHERE material_code='M-ERROR'",BigDecimal.class));
        assertEquals("ERROR",db.queryForObject("SELECT query_state FROM integration_material_inventory WHERE material_code='M-ERROR'",String.class));
        assertTrue(db.queryForList("SELECT * FROM integration_material_inventory WHERE material_code='M-DISABLED'").isEmpty());
    }

    @Test void materialCatalogViewJoinsTheLatestSnapshot() throws Exception {
        var data=new DriverManagerDataSource("jdbc:h2:mem:material-view-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        db.update("""
            INSERT INTO integration_material_catalog(organization_code,material_code,material_name,unit_code,active)
            VALUES('ryhk.test','M-OK','物料1','pcs',TRUE)
            """);
        var queries=mock(SupplyRealQueries.class);
        when(queries.available(any())).thenReturn(Map.of("availableQuantity",new BigDecimal("118")));
        var sync=new MaterialInventorySync(queries,db,"CK-001");
        sync.refresh(List.of(row("ryhk.test","M-OK","物料1","pcs","MODEL-1","1","C")));
        var master=new RealMasterData(null,db,null,sync,"CK-001");

        Map<String,Object> row=master.materials().getFirst();
        assertEquals("MODEL-1",row.get("specification"));
        assertEquals("CK-001",row.get("warehouse_code"));
        assertEquals(0,new BigDecimal("118").compareTo((BigDecimal)row.get("available_quantity")));
        assertEquals("OK",row.get("query_state"));
    }
}
