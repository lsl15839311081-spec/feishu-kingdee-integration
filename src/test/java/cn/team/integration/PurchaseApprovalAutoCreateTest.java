package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PurchaseApprovalAutoCreateTest {
    final ObjectMapper json=new ObjectMapper();
    final String id="11111111-2222-3333-4444-555555555555";
    final String no="FKTEST-1111111122223333";
    EnterpriseApiClient api;
    FeishuProcurementAdapter adapter;
    FoundationMappings foundation;
    SupplyRealQueries queries;
    PurchaseMaterials materials;
    JdbcTemplate db;
    PurchaseApprovalPoll poll;
    JsonNode approval;

    @BeforeEach void setup() throws Exception {
        api=mock(EnterpriseApiClient.class);
        adapter=mock(FeishuProcurementAdapter.class);
        foundation=mock(FoundationMappings.class);
        queries=mock(SupplyRealQueries.class);
        materials=mock(PurchaseMaterials.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:purchase-auto-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        db=new JdbcTemplate(data);
        poll=new PurchaseApprovalPoll(api,db,json,adapter,new RealKingdeeDocuments(api),foundation,queries,materials,"TEMPLATE");
        approval=json.readTree("""
            {"instance_code":"%s","approval_code":"TEMPLATE","status":"APPROVED","user_id":"USER","department_id":"DEPT-ID"}
            """.formatted(id));
        when(api.feishuApproval("token",id)).thenReturn(approval);
        when(foundation.resolveApproval(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("ORG","EMP","DEPT"));
        when(api.kingdeeHeaders()).thenReturn(Map.of("accesstoken","token"));
    }

    private void source(String materialCode) { source(materialCode,null); }

    private void source(String materialCode,String warehouseFlag) {
        Map<String,Object> fields=new LinkedHashMap<>();
        fields.put("expectedDeliveryDate","2026-12-25");
        fields.put("items",List.of(Map.of("materialCode",materialCode,"quantity","3",
                "specification","SPEC","submittedAmount","999")));
        if(warehouseFlag!=null) fields.put("involvesWarehouse",warehouseFlag);
        when(adapter.normalize(eq(approval),isNull())).thenReturn(new Models.Approval(id,
                Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",fields));
    }

    private void readback() throws Exception {
        JsonNode empty=json.readTree("{\"data\":{\"rows\":[],\"lastPage\":true,\"totalCount\":0}}");
        JsonNode found=json.readTree("""
            {"data":{"rows":[{"id":"KD-ID","billno":"%s","org_number":"ORG","trdbillno":"%s","billstatus":"A"}],
             "lastPage":true,"totalCount":1}}
            """.formatted(no,id));
        when(api.kingdeeList(any(),eq(1),eq(100),any())).thenReturn(empty,found);
    }

    @Test void approvedPurchaseWithBasicMappingCreatesAndReadsBackKingdeeDocument() throws Exception {
        source("SRC");
        readback();
        JsonNode rules=json.readTree("""
            {"instances":{"%s":{"lineMappingMode":"BASIC","organization":"ORG",
             "materials":{"SRC":{"code":"MAT","unit":"PCS"}},"testOnly":true}}}
            """.formatted(id));

        poll.process("token",id,rules);

        ArgumentCaptor<Object> captured=ArgumentCaptor.forClass(Object.class);
        verify(api).saveKingdee(eq("/v2/pm/pm_purapplybill/add"),captured.capture(),anyString());
        JsonNode request=json.valueToTree(captured.getValue()).at("/data/0");
        assertEquals(no,request.path("billno").asText());
        assertEquals("ORG",request.path("org_number").asText());
        JsonNode line=request.path("billentry").get(0);
        assertEquals("MAT",line.path("material_number").asText());
        assertEquals("PCS",line.path("unit_number").asText());
        assertEquals("3",line.path("applyqty").asText());
        assertEquals("2026-12-25",line.path("reqdate").asText());
        assertFalse(line.has("price"));
        assertFalse(line.has("spec"));
        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM document_relation WHERE instance_id=?",Integer.class,id));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM document_relation WHERE document_no=?",Integer.class,no));
        verifyNoInteractions(queries);
    }

    @Test void exactMaterialCodeInCatalogAutoMapsAndCreates() throws Exception {
        db.update("""
            INSERT INTO integration_material_catalog(organization_code,material_code,material_name,unit_code,active)
            VALUES('ORG','Item-00000001','物料1','pcs',TRUE)
            """);
        source("Item-00000001");
        readback();

        poll.process("token",id,json.readTree("{\"instances\":{}}"));

        verify(api).saveKingdee(eq("/v2/pm/pm_purapplybill/add"),any(),anyString());
        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        JsonNode saved=json.readTree(db.queryForObject(
                "SELECT rule_json FROM purchase_approval_mapping WHERE instance_id=?",String.class,id));
        assertTrue(saved.path("autoMatchedByCode").asBoolean());
        assertEquals("ORG",saved.path("organization").asText());
        assertEquals("Item-00000001",saved.at("/materials/Item-00000001/code").asText());
        assertEquals("pcs",saved.at("/materials/Item-00000001/unit").asText());
    }

    @Test void unknownOrNearMatchedMaterialCodeStillRequiresManualMapping() throws Exception {
        db.update("""
            INSERT INTO integration_material_catalog(organization_code,material_code,material_name,unit_code,active)
            VALUES('ORG','Item-00000001','物料1','pcs',TRUE)
            """);
        source("ltem-00000001");

        poll.process("token",id,json.readTree("{\"instances\":{}}"));

        assertEquals("NEEDS_MAPPING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        assertTrue(db.queryForList("SELECT instance_id FROM purchase_approval_mapping").isEmpty());
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }

    @Test void warehousePurchaseQueuesOtherOutboundAfterPurchaseApplication() throws Exception {
        db.update("""
            INSERT INTO integration_material_catalog(organization_code,material_code,material_name,unit_code,active)
            VALUES('ORG','Item-00000001','物料1','pcs',TRUE)
            """);
        source("Item-00000001","是");
        readback();

        poll.process("token",id,json.readTree("{\"instances\":{}}"));

        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseStockOutbound.TASK_KEY_PREFIX+id));
    }

    @Test void nonWarehousePurchaseCreatesOnlyPurchaseApplication() throws Exception {
        db.update("""
            INSERT INTO integration_material_catalog(organization_code,material_code,material_name,unit_code,active)
            VALUES('ORG','Item-00000001','物料1','pcs',TRUE)
            """);
        source("Item-00000001","否");
        readback();

        poll.process("token",id,json.readTree("{\"instances\":{}}"));

        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        assertEquals(0,db.queryForObject("""
                SELECT COUNT(*) FROM sync_task WHERE task_type='REAL_PURCHASE_OUTBOUND' AND instance_id=?
                """,Integer.class,id));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseInboundFlow.TASK_KEY_PREFIX+id));
    }

    @Test void nonWarehouseBlankMaterialCodeAutoCreatesMaterialThenPurchaseApplication() throws Exception {
        Map<String,Object> fields=new LinkedHashMap<>();
        fields.put("expectedDeliveryDate","2026-12-25");
        fields.put("involvesWarehouse","否");
        fields.put("items",List.of(Map.of("materialCode","","materialName","不涉及仓库物品",
                "specification","双","quantity","10","submittedAmount","100")));
        when(adapter.normalize(eq(approval),isNull())).thenReturn(new Models.Approval(id,
                Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",fields));
        String materialCode=PurchaseMaterials.materialCode(id,1);
        when(materials.create("ORG",id,1,"不涉及仓库物品","双"))
                .thenReturn(new PurchaseMaterials.Created(materialCode,"double"));
        readback();

        poll.process("token",id,json.readTree("{\"instances\":{}}"));

        verify(materials).create("ORG",id,1,"不涉及仓库物品","双");
        verify(materials).ensureActive("ORG",materialCode);
        ArgumentCaptor<Object> captured=ArgumentCaptor.forClass(Object.class);
        verify(api).saveKingdee(eq("/v2/pm/pm_purapplybill/add"),captured.capture(),anyString());
        JsonNode line=json.valueToTree(captured.getValue()).at("/data/0/billentry/0");
        assertEquals(materialCode,line.path("material_number").asText());
        assertEquals("double",line.path("unit_number").asText());
        assertEquals(0,new java.math.BigDecimal("10").compareTo(new java.math.BigDecimal(line.path("applyqty").asText())));
        JsonNode saved=json.readTree(db.queryForObject(
                "SELECT rule_json FROM purchase_approval_mapping WHERE instance_id=?",String.class,id));
        assertTrue(saved.path("autoCreatedMaterials").asBoolean());
        assertEquals("ORG",saved.path("organization").asText());
        assertEquals(0,saved.path("materials").size());
        JsonNode auto=saved.path("autoMaterials").get(0);
        assertEquals(0,auto.path("line").asInt());
        assertEquals(materialCode,auto.path("code").asText());
        assertEquals("double",auto.path("unit").asText());
        assertEquals("不涉及仓库物品",auto.path("name").asText());
        assertEquals("双",auto.path("specification").asText());
        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseInboundFlow.TASK_KEY_PREFIX+id));
    }

    @Test void warehouseBlankMaterialCodeDoesNotAutoCreateMaterial() throws Exception {
        Map<String,Object> fields=new LinkedHashMap<>();
        fields.put("expectedDeliveryDate","2026-12-25");
        fields.put("involvesWarehouse","是");
        fields.put("items",List.of(Map.of("materialCode","","materialName","不涉及仓库物品",
                "specification","双","quantity","10","submittedAmount","100")));
        when(adapter.normalize(eq(approval),isNull())).thenReturn(new Models.Approval(id,
                Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",fields));

        poll.process("token",id,json.readTree("{\"instances\":{}}"));

        verifyNoInteractions(materials);
        assertEquals("NEEDS_MAPPING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,"REAL_PURCHASE:"+id));
        assertTrue(db.queryForList("SELECT instance_id FROM purchase_approval_mapping").isEmpty());
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
}
