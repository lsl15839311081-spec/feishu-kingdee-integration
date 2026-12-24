package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PurchaseInboundFlowTest {
    final ObjectMapper json=new ObjectMapper();
    final String id="11111111-2222-3333-4444-555555555555";
    final String poNo=PurchaseInboundFlow.purchaseOrderNo(id);
    final String receiptNo=PurchaseInboundFlow.receiptNo(id);

    record Fixture(EnterpriseApiClient api,FeishuProcurementAdapter adapter,JdbcTemplate db,
                   PurchaseInboundFlow flow,JsonNode approval) {}

    private Fixture fixture(String warehouseFlag) throws Exception {
        var api=mock(EnterpriseApiClient.class);
        var adapter=mock(FeishuProcurementAdapter.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:purchase-inbound-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        db.update("""
            INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload)
            VALUES(?,'TEMPLATE','PROCUREMENT','USER','APPROVED','{}')
            """,id);
        db.update("""
            INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no,kingdee_document_id,document_status)
            VALUES(?,'ORG','pm_purapplybill','FKTEST-1111111122223333','APP-ID','A')
            """,id);
        db.update("INSERT INTO purchase_approval_mapping(instance_id,rule_json) VALUES(?,?)",id,
                "{\"organization\":\"ORG\",\"materials\":{\"SRC\":{\"code\":\"MAT\",\"unit\":\"PCS\"}}}");
        JsonNode approval=json.readTree("""
            {"instance_code":"%s","approval_code":"TEMPLATE","status":"APPROVED","user_id":"USER"}
            """.formatted(id));
        when(api.readApproval(id)).thenReturn(approval);
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        var fields=new LinkedHashMap<String,Object>();
        fields.put("involvesWarehouse",warehouseFlag);
        fields.put("expectedDeliveryDate","2026-12-25");
        fields.put("items",List.of(Map.of("materialCode","SRC","quantity","10","submittedAmount","100")));
        when(adapter.normalize(eq(approval),isNull())).thenReturn(new Models.Approval(id,
                Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",fields));
        var flow=new PurchaseInboundFlow(api,db,json,adapter,true,"Sup-000001","CK-001","V13");
        return new Fixture(api,adapter,db,flow,approval);
    }

    private JsonNode empty() throws Exception {
        return json.readTree("{\"data\":{\"rows\":[],\"lastPage\":true,\"totalCount\":0}}");
    }
    private JsonNode row(String billno,String id,String status) throws Exception {
        return json.readTree("""
            {"data":{"rows":[{"id":"%s","billno":"%s","billstatus":"%s"}],
             "lastPage":true,"totalCount":1}}
            """.formatted(id,billno,status));
    }

    @Test void createsOrderAuditsItThenCreatesReceiptAndLeavesItSubmittedForManualAudit() throws Exception {
        var f=fixture("否");
        when(f.api().queryKingdee(eq(PurchaseInboundFlow.PO_QUERY),any()))
                .thenReturn(empty(),row(poNo,"9001","A"),row(poNo,"9001","B"),row(poNo,"9001","C"));
        when(f.api().queryKingdee(eq(PurchaseInboundFlow.RECEIPT_QUERY),any()))
                .thenReturn(empty(),row(receiptNo,"9002","A"),row(receiptNo,"9002","B"));
        when(f.api().saveKingdee(anyString(),any(),anyString())).thenReturn(json.readTree("{\"status\":true}"));

        var result=f.flow().manual(id);

        assertEquals("VERIFIED",result.get("stage"));
        assertEquals(Boolean.TRUE,result.get("manualAuditRequired"));
        ArgumentCaptor<Object> poAdd=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseInboundFlow.PO_ADD),poAdd.capture(),anyString());
        JsonNode po=json.valueToTree(poAdd.getValue()).at("/data/0");
        assertEquals(poNo,po.path("billno").asText());
        assertEquals("ORG",po.path("org_number").asText());
        assertEquals("Sup-000001",po.path("supplier_number").asText());
        assertEquals("pm_PurOrderBill_STD_BT_S",po.path("billtype_number").asText());
        assertEquals("110",po.path("biztype_number").asText());
        assertEquals("CASH",po.path("paymode").asText());
        assertEquals("ERT-01",po.path("exratetable_number").asText());
        assertEquals(1,po.path("exchangerate").asInt());
        assertEquals(Boolean.TRUE,po.path("istax").asBoolean());
        JsonNode poEntry=po.path("billentry").get(0);
        assertEquals("010",poEntry.path("linetype_number").asText());
        assertEquals("MAT",poEntry.path("material_number").asText());
        assertEquals("PCS",poEntry.path("unit_number").asText());
        assertEquals(0,new BigDecimal("10").compareTo(new BigDecimal(poEntry.path("qty").asText())));
        assertEquals(0,new BigDecimal("10").compareTo(new BigDecimal(poEntry.path("priceandtax").asText())));
        assertEquals("V13",poEntry.path("taxrateid_number").asText());
        assertEquals("NULL",poEntry.path("discounttype").asText());
        assertEquals("ORG",poEntry.path("entryreqorg_number").asText());
        assertEquals("ORG",poEntry.path("entryrecorg_number").asText());
        assertEquals("ORG",poEntry.path("entrysettleorg_number").asText());
        assertEquals("bos_org",poEntry.path("ownertype").asText());
        assertEquals("ORG",poEntry.path("owner_number").asText());
        assertEquals("CK-001",poEntry.path("warehouse_number").asText());
        assertEquals("2026-12-25",poEntry.path("deliverdate").asText());

        ArgumentCaptor<Object> submit=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseInboundFlow.PO_SUBMIT),submit.capture(),anyString());
        assertEquals(9001,json.valueToTree(submit.getValue()).at("/data/ids/0").asLong());
        ArgumentCaptor<Object> audit=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseInboundFlow.PO_AUDIT),audit.capture(),anyString());
        assertEquals(9001,json.valueToTree(audit.getValue()).at("/data/ids/0").asLong());

        ArgumentCaptor<Object> receiptAdd=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseInboundFlow.RECEIPT_ADD),receiptAdd.capture(),anyString());
        JsonNode receipt=json.valueToTree(receiptAdd.getValue()).at("/data/0");
        assertEquals(receiptNo,receipt.path("billno").asText());
        assertEquals("ORG",receipt.path("org_number").asText());
        assertEquals("ORG",receipt.path("bizorg_number").asText());
        assertEquals("Sup-000001",receipt.path("supplier_number").asText());
        assertEquals("im_PurInBill_STD_BT_S",receipt.path("billtype_number").asText());
        assertEquals("110",receipt.path("biztype_number").asText());
        assertEquals("110",receipt.path("invscheme_number").asText());
        assertEquals("CASH",receipt.path("paymode").asText());
        assertEquals(Boolean.TRUE,receipt.path("istax").asBoolean());
        JsonNode receiptEntry=receipt.path("billentry").get(0);
        assertEquals("MAT",receiptEntry.path("material_number").asText());
        assertEquals("010",receiptEntry.path("linetype_number").asText());
        assertEquals("PCS",receiptEntry.path("unit_number").asText());
        assertEquals(0,new BigDecimal("10").compareTo(new BigDecimal(receiptEntry.path("qty").asText())));
        assertEquals("CK-001",receiptEntry.path("warehouse_number").asText());
        assertEquals("110",receiptEntry.path("invstatus_number").asText());
        assertEquals("110",receiptEntry.path("invtype_number").asText());
        assertEquals("bos_org",receiptEntry.path("ownertype").asText());
        assertEquals("ORG",receiptEntry.path("owner_number").asText());
        assertEquals(0,new BigDecimal("10").compareTo(new BigDecimal(receiptEntry.path("priceandtax").asText())));
        ArgumentCaptor<Object> receiptSubmit=ArgumentCaptor.forClass(Object.class);
        verify(f.api()).saveKingdee(eq(PurchaseInboundFlow.RECEIPT_SUBMIT),receiptSubmit.capture(),anyString());
        assertEquals("9002",json.valueToTree(receiptSubmit.getValue()).at("/data/id/0").asText());
        verify(f.api(),times(5)).saveKingdee(anyString(),any(),anyString());

        assertEquals("VERIFIED",f.db().queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseInboundFlow.TASK_KEY_PREFIX+id));
        assertEquals("C",f.db().queryForObject("""
                SELECT document_status FROM document_relation WHERE instance_id=? AND kingdee_form_id='pm_purorderbill'
                """,String.class,id));
        assertEquals("B",f.db().queryForObject("""
                SELECT document_status FROM document_relation WHERE instance_id=? AND kingdee_form_id='im_purinbill'
                """,String.class,id));
        assertTrue(f.db().queryForObject("SELECT request_payload FROM sync_task WHERE task_key=?",
                String.class,PurchaseInboundFlow.TASK_KEY_PREFIX+id).contains("manualAuditRequired"));
    }

    @Test void alreadySubmittedReceiptIsNotResavedOrAuditedAgain() throws Exception {
        var f=fixture("否");
        when(f.api().queryKingdee(eq(PurchaseInboundFlow.PO_QUERY),any())).thenReturn(row(poNo,"9001","C"));
        when(f.api().queryKingdee(eq(PurchaseInboundFlow.RECEIPT_QUERY),any())).thenReturn(row(receiptNo,"9002","B"));

        var result=f.flow().manual(id);

        assertEquals("VERIFIED",result.get("stage"));
        verify(f.api(),never()).saveKingdee(anyString(),any(),anyString());
    }

    @Test void warehouseApprovalIsSkippedWithoutCallingKingdeeDocuments() throws Exception {
        var f=fixture("是");
        var result=f.flow().manual(id);

        assertEquals("SKIPPED",result.get("stage"));
        verify(f.api(),never()).queryKingdee(anyString(),any());
        verify(f.api(),never()).saveKingdee(anyString(),any(),anyString());
        assertEquals("SKIPPED",f.db().queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseInboundFlow.TASK_KEY_PREFIX+id));
    }
}
