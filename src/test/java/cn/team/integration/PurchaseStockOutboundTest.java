package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PurchaseStockOutboundTest {
    final ObjectMapper json=new ObjectMapper();
    final String id="11111111-2222-3333-4444-555555555555";
    final String purchaseNo="FKTEST-1111111122223333";
    final String outboundNo="FKCK-1111111122223333";

    record Fixture(EnterpriseApiClient api,FeishuProcurementAdapter adapter,SupplyRealQueries queries,
                   JdbcTemplate db,PurchaseStockOutbound outbound,JsonNode approval) {}

    private Fixture fixture(String warehouseFlag) throws Exception {
        var api=mock(EnterpriseApiClient.class);var adapter=mock(FeishuProcurementAdapter.class);
        var queries=mock(SupplyRealQueries.class);var foundation=mock(FoundationMappings.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:purchase-out-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        db.update("INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload) VALUES(?,?,?,?,?,?)",
                id,"TEMPLATE","PROCUREMENT","USER","APPROVED","{}");
        db.update("""
            INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no)
            VALUES(?,?,'pm_purapplybill',?)
            """,id,"ORG",purchaseNo);
        db.update("INSERT INTO purchase_approval_mapping(instance_id,rule_json) VALUES(?,?)",id,
                "{\"organization\":\"ORG\",\"materials\":{\"SRC\":{\"code\":\"MAT\",\"unit\":\"PCS\"}}}");
        JsonNode approval=json.readTree("""
            {"instance_code":"%s","approval_code":"TEMPLATE","status":"APPROVED","user_id":"USER",
             "form":[{"id":"org","value":"ORG"},{"id":"detail","value":[[{"id":"mat","value":"SRC"}]]}]}
            """.formatted(id));
        when(api.readApproval(id)).thenReturn(approval);
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        when(foundation.resolveApproval(anyString(),anyString(),eq("ORG"),anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("ORG","","Org-00003"));
        when(adapter.normalize(eq(approval),isNull())).thenReturn(new Models.Approval(id,
                Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",
                Map.of("involvesWarehouse",warehouseFlag,"expectedDeliveryDate","2026-12-25","items",
                        List.of(Map.of("materialCode","SRC","quantity","3")))));
        var outbound=new PurchaseStockOutbound(api,db,json,adapter,queries,foundation,true,"CK-001");
        return new Fixture(api,adapter,queries,db,outbound,approval);
    }

    private JsonNode response(String... rows) throws Exception {
        return json.readTree("{\"data\":{\"rows\":["+String.join(",",rows)+"],\"lastPage\":true,\"totalCount\":1}}");
    }

    @Test void createsAuditsVerifiesAndRecordsTheOtherOutbound() throws Exception {
        var f=fixture("是");
        when(f.api().queryKingdee(eq(PurchaseStockOutbound.QUERY_PATH),any()))
                .thenReturn(response(),response("{\"id\":\"OUT-ID\",\"billno\":\""+outboundNo+"\",\"billstatus\":\"A\"}"),
                        response("{\"id\":\"OUT-ID\",\"billno\":\""+outboundNo+"\",\"billstatus\":\"C\"}"));
        when(f.api().saveKingdee(eq(PurchaseStockOutbound.ADD_PATH),any(),anyString()))
                .thenReturn(json.readTree("{\"status\":true,\"data\":{\"result\":[],\"failCount\":\"0\",\"successCount\":\"1\"}}"));
        when(f.api().saveKingdee(eq(PurchaseStockOutbound.AUDIT_PATH),any(),anyString()))
                .thenReturn(json.readTree("{\"status\":true,\"data\":{\"result\":[],\"failCount\":\"0\",\"successCount\":\"1\",\"totalCount\":\"1\"}}"));
        when(f.queries().available(any())).thenReturn(Map.of("availableQuantity",new BigDecimal("10")));

        var result=f.outbound().manual(id);

        assertEquals("VERIFIED",result.get("stage"));
        assertEquals(Boolean.TRUE,result.get("success"));
        ArgumentCaptor<Object> add=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseStockOutbound.ADD_PATH),add.capture(),anyString());
        JsonNode request=json.valueToTree(add.getValue()).at("/data/0");
        assertEquals(outboundNo,request.path("billno").asText());
        assertEquals("ORG",request.path("org_number").asText());
        assertEquals("im_OtherOutBill_STD_BT_S",request.path("billtype_number").asText());
        assertEquals("355",request.path("biztype_number").asText());
        assertEquals("355",request.path("invscheme_number").asText());
        assertEquals("Org-00003",request.path("bizdept_number").asText());
        JsonNode line=request.path("billentry").get(0);
        assertEquals("010",line.path("linetype_number").asText());
        assertEquals("MAT",line.path("material_number").asText());
        assertEquals("PCS",line.path("unit_number").asText());
        assertEquals("3",line.path("qty").asText());
        assertEquals("CK-001",line.path("warehouse_number").asText());
        assertEquals("110",line.path("outinvtype_number").asText());
        assertEquals("110",line.path("outinvstatus_number").asText());
        assertEquals("bos_org",line.path("outownertype").asText());
        assertEquals("ORG",line.path("outowner_number").asText());
        assertEquals("bos_org",line.path("outkeepertype").asText());
        assertEquals("ORG",line.path("outkeeper_number").asText());
        ArgumentCaptor<Object> audit=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseStockOutbound.AUDIT_PATH),audit.capture(),anyString());
        assertEquals(outboundNo,json.valueToTree(audit.getValue()).at("/data/billno/0").asText());
        assertEquals("VERIFIED",f.db().queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseStockOutbound.TASK_KEY_PREFIX+id));
        assertEquals("C",f.db().queryForObject("""
                SELECT document_status FROM document_relation WHERE instance_id=? AND kingdee_form_id='im_otheroutbill'
                """,String.class,id));
        assertTrue(f.db().queryForObject("SELECT request_payload FROM sync_task WHERE task_key=?",
                String.class,PurchaseStockOutbound.TASK_KEY_PREFIX+id).contains("stockAfter"));
    }

    @Test void alreadyAuditedDocumentIsNotResaved() throws Exception {
        var f=fixture("是");
        when(f.api().queryKingdee(eq(PurchaseStockOutbound.QUERY_PATH),any()))
                .thenReturn(response("{\"id\":\"OUT-ID\",\"billno\":\""+outboundNo+"\",\"billstatus\":\"C\"}"));
        when(f.queries().available(any())).thenReturn(Map.of("availableQuantity",new BigDecimal("7")));

        var result=f.outbound().manual(id);

        assertEquals("VERIFIED",result.get("stage"));
        verify(f.api(),never()).saveKingdee(anyString(),any(),anyString());
    }

    @Test void nonWarehouseRequestIsSkipped() throws Exception {
        var f=fixture("否");
        var result=f.outbound().manual(id);
        assertEquals("SKIPPED",result.get("stage"));
        verify(f.api(),never()).saveKingdee(anyString(),any(),anyString());
        assertEquals("SKIPPED",f.db().queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseStockOutbound.TASK_KEY_PREFIX+id));
    }

    @Test void insufficientStockDoesNotCreateOrAuditAnOtherOutbound() throws Exception {
        var f=fixture("是");
        when(f.api().queryKingdee(eq(PurchaseStockOutbound.QUERY_PATH),any())).thenReturn(response());
        when(f.queries().available(any())).thenReturn(Map.of("availableQuantity",new BigDecimal("2")));

        var result=f.outbound().manual(id);

        assertEquals("FAILED",result.get("stage"));
        assertTrue(String.valueOf(result.get("error")).contains("库存不足"));
        verify(f.api(),never()).saveKingdee(anyString(),any(),anyString());
    }
}
