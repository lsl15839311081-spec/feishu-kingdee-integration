package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupplyInventoryCatalogTest {
    final ObjectMapper json=new ObjectMapper();
    final EnterpriseApiClient api=mock(EnterpriseApiClient.class);
    JdbcTemplate db;
    SupplyInventoryCatalog catalog;

    @BeforeEach void setup() {
        var data=new DriverManagerDataSource("jdbc:h2:mem:inv-catalog-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        db=new JdbcTemplate(data);
        catalog=new SupplyInventoryCatalog(api,db,json,new TransactionTemplate(new DataSourceTransactionManager(data)));
    }

    private JsonNode response(JsonNode... rows) {
        ObjectNode root=json.createObjectNode();root.put("status",true);
        ObjectNode data=root.putObject("data");data.putNull("lastPage");data.put("totalCount",-1);
        ArrayNode list=data.putArray("rows");
        for(JsonNode row:rows) list.add(row);
        return root;
    }

    private JsonNode empty() { return response(); }

    private JsonNode bill(String id,String no) throws Exception {
        return json.readTree("""
            {"id":"%s","billno":"%s","billstatus":"C","biztime":"2026-12-23","org_number":"ORG",
             "billentry":[{"material_number":"MAT1","qty":2,"unit_number":"PCS","warehouse_number":"WH"}]}
            """.formatted(id,no));
    }

    @Test void inboundListSendsRequiredDateRangeAndDetailEnrichesManualBill() throws Exception {
        when(api.config("supply-inventory-catalog.json")).thenReturn(json.readTree("{\"lookbackDays\":30}"));
        when(api.queryKingdee(eq("/v2/im/im_otherinbill/getList"),any())).thenReturn(json.readTree("""
            {"status":true,"data":{"lastPage":null,"totalCount":-1,"rows":[{"id":"100",
             "billno":"QTRK-261223-000001","billstatus":"C","biztime":"2026-12-23","org_name":"测试组织",
             "billentry":[{"material_number":"MAT1","material_name":"测试物料","qty":"2","unit_name":"PCS","warehouse_name":"材料仓"}]}]}}
            """));
        when(api.queryKingdee(eq("/v2/im/im_otherinbill/query"),any())).thenReturn(json.readTree("""
            {"status":true,"data":{"rows":[{"id":"100","billno":"QTRK-261223-000001","billstatus":"C",
             "biztime":"2026-12-23","org_number":"ryhk.test",
             "billentry":[{"material_number":"MAT1","material_name":"测试物料","qty":"2","unit_number":"PCS",
             "warehouse_number":"WH1","warehouse_name":"材料仓"}]}]}}
            """));
        when(api.queryKingdee(eq("/v2/im/im_otheroutbill/getList"),any())).thenReturn(empty());

        var result=catalog.refresh();
        assertEquals(Boolean.TRUE,result.get("success"));
        var records=catalog.records();
        assertEquals(1,records.size());
        var record=records.get(0);
        assertEquals("QTRK-261223-000001",record.get("documentNo"));
        assertEquals("IN",record.get("direction"));
        assertEquals("C",record.get("status"));
        assertEquals("ryhk.test",record.get("organization"));
        assertEquals("WH1",record.get("warehouse"));
        assertEquals("KINGDEE_MANUAL",record.get("source"));
        assertEquals("MAT1 / 2 PCS",record.get("lineSummary"));

        ArgumentCaptor<Object> request=ArgumentCaptor.forClass(Object.class);
        verify(api).queryKingdee(eq("/v2/im/im_otherinbill/getList"),request.capture());
        JsonNode body=json.valueToTree(request.getValue());
        assertTrue(body.at("/data/start_biztime").isTextual());
        assertTrue(body.at("/data/end_biztime").isTextual());
        assertEquals(100,body.at("/pageSize").asInt());
        ArgumentCaptor<Object> detail=ArgumentCaptor.forClass(Object.class);
        verify(api).queryKingdee(eq("/v2/im/im_otherinbill/query"),detail.capture());
        assertEquals("QTRK-261223-000001",json.valueToTree(detail.getValue()).at("/data/billno").asText());
    }

    @Test void unknownTotalDoesNotStopPaginationBeforeEmptyPage() throws Exception {
        when(api.config(anyString())).thenReturn(json.createObjectNode());
        JsonNode[] rows=new JsonNode[100];
        for(int i=0;i<rows.length;i++) rows[i]=bill("200"+i,"QTRK-261223-%06d".formatted(i));
        when(api.queryKingdee(eq("/v2/im/im_otherinbill/getList"),any()))
                .thenReturn(response(rows),empty());
        when(api.queryKingdee(eq("/v2/im/im_otheroutbill/getList"),any())).thenReturn(empty());

        assertEquals(Boolean.TRUE,catalog.refresh().get("success"));
        verify(api,times(2)).queryKingdee(eq("/v2/im/im_otherinbill/getList"),any());
        assertEquals(100,catalog.records().size());
    }

    @Test void oneDirectionFailureKeepsTheOtherDirectionVisible() throws Exception {
        when(api.config(anyString())).thenReturn(json.createObjectNode());
        when(api.queryKingdee(eq("/v2/im/im_otherinbill/getList"),any())).thenThrow(new IllegalStateException("unavailable"));
        when(api.queryKingdee(eq("/v2/im/im_otheroutbill/getList"),any()))
                .thenReturn(response(bill("300","QTCK-261223-000001")),empty());

        var result=catalog.refresh();
        assertEquals(Boolean.FALSE,result.get("success"));
        assertTrue(((List<?>)result.get("errors")).contains("IN: IllegalStateException"));
        var records=catalog.records();
        assertEquals(1,records.size());
        assertEquals("QTCK-261223-000001",records.get(0).get("documentNo"));
        assertEquals("OUT",records.get(0).get("direction"));
    }
}
