package cn.team.integration;

import cn.team.integration.business.supply.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SupplyInventoryTasksTest {
    final ObjectMapper json=new ObjectMapper();
    final EnterpriseApiClient api=mock(EnterpriseApiClient.class);
    final SupplyRealQueries queries=mock(SupplyRealQueries.class);
    JdbcTemplate db; SupplyInventoryTasks tasks; ObjectNode rule, approval;
    final String contract="""
        {"verified":true,"approvalCode":"TEMPLATE","direction":"OUT",
         "fields":{"organization":"org","warehouse":"wh","lines":"detail","material":"mat","unit":"unit","quantity":"qty"},
         "stockEffectiveStatuses":["POSTED"],
         "erp":{"verified":true,"sourceReferenceUnique":true,"formId":"TEST_OUT",
          "lookupPath":"/v2/TEST/lookup","savePath":"/v2/TEST/save",
          "lookupTemplate":{"source":"${approvalId}","org":"${organization}"},
          "saveTemplate":{"data":[{"source":"${approvalId}","org":"${organization}","wh":"${warehouse}","rows":"${lines}"}]},
          "lineTemplate":{"material":"${material}","unit":"${unit}","qty":"${quantity}"},
          "response":{"rows":"/data/rows","complete":"/data/complete","id":"/id","no":"/no","status":"/status",
           "approvalId":"/source","organization":"/org","warehouse":"/wh","direction":"/direction","lines":"/rows",
           "material":"/material","unit":"/unit","quantity":"/qty","lineWarehouse":"/wh"}}}
        """;
    @BeforeEach void setup() throws Exception {
        var data=new DriverManagerDataSource("jdbc:h2:mem:c-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        db=new JdbcTemplate(data);
        tasks=new SupplyInventoryTasks(api,db,json,new TransactionTemplate(new DataSourceTransactionManager(data)),queries,true);
        rule=(ObjectNode)json.readTree(contract);
        when(api.config("supply-inventory-contracts.json")).thenAnswer(call->json.createObjectNode().set("templates",json.createObjectNode().set("TEMPLATE",rule)));
        when(api.pointsToKingdeeTestAccount()).thenReturn(true);
        approval=(ObjectNode)json.readTree("""
            {"instance_code":"SOURCE-ID","approval_code":"TEMPLATE","status":"APPROVED","user_id":"USER",
             "form":[{"id":"org","value":"ORG"},{"id":"wh","value":"WH"},{"id":"detail","value":[
             [{"id":"mat","value":"MAT"},{"id":"unit","value":"PCS"},{"id":"qty","value":3}]]}]}
            """);
        when(api.readApproval("SOURCE-ID")).thenAnswer(call->approval.deepCopy());
        when(queries.available(any())).thenReturn(Map.of("availableQuantity",new BigDecimal("8"),"source","KINGDEE_API"));
    }
    JsonNode empty(boolean complete) throws Exception { return json.readTree("{\"data\":{\"rows\":[],\"complete\":"+complete+"}}"); }
    JsonNode existing(String status,int quantity) throws Exception { return json.readTree("""
        {"data":{"complete":true,"rows":[{"id":"ERP-ID","no":"BILL","status":"%s","source":"SOURCE-ID",
          "org":"ORG","wh":"WH","direction":"%s","rows":[{"material":"MAT","unit":"PCS","wh":"WH","qty":%d}]}]}}
        """.formatted(status,rule.path("direction").asText(),quantity)); }
    @Test void outflowPersistsRequestReadbackRelationAndStockEvidenceWithoutLocalDecrement() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(empty(true),existing("POSTED",3));
        var result=tasks.execute("SOURCE-ID");
        assertEquals("SAVED_STOCK_READBACK",result.get("stage"));
        assertNotNull(result.get("availableBefore"));assertNotNull(result.get("availableAfter"));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM document_relation",Integer.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM sync_log",Integer.class));
        assertTrue(db.queryForObject("SELECT request_payload FROM sync_task",String.class).contains("latestResult"));
        verify(api,times(1)).saveKingdee(eq("/v2/TEST/save"),any(),anyString());
    }
    @Test void inflowDraftDoesNotClaimInventoryHasIncreased() throws Exception {
        rule.put("direction","IN");
        when(api.queryKingdee(anyString(),any())).thenReturn(empty(true),existing("DRAFT",3));
        assertEquals("SAVED_AWAITING_STOCK",tasks.execute("SOURCE-ID").get("stage"));
        verifyNoInteractions(queries);
    }
    @Test void insufficientAvailableQuantityStopsBeforeSaveAndKeepsFailureRecord() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(empty(true));
        when(queries.available(any())).thenReturn(Map.of("availableQuantity",new BigDecimal("2")));
        assertEquals("FAILED",tasks.execute("SOURCE-ID").get("stage"));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
        assertEquals("FAILED",db.queryForObject("SELECT status FROM sync_task",String.class));
    }
    @Test void retryReconcilesExistingDocumentAndNeverResaves() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(empty(true),existing("DRAFT",3),existing("DRAFT",3));
        tasks.execute("SOURCE-ID");tasks.execute("SOURCE-ID");
        verify(api,times(1)).saveKingdee(anyString(),any(),anyString());
        assertEquals(2,db.queryForObject("SELECT retry_count FROM sync_task",Integer.class));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM sync_log",Integer.class));
    }
    @Test void changedOrCanceledApprovalRequiresReviewRatherThanOverwritingExistingDocument() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(existing("DRAFT",20));
        assertEquals("REVIEW_REQUIRED",tasks.execute("SOURCE-ID").get("stage"));
        approval.put("status","CANCELED");
        when(api.queryKingdee(anyString(),any())).thenReturn(existing("DRAFT",3));
        assertEquals("REVIEW_REQUIRED",tasks.execute("SOURCE-ID").get("stage"));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void incompleteLookupCannotTriggerNewDocument() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(empty(false));
        assertEquals("FAILED",tasks.execute("SOURCE-ID").get("stage"));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void anotherLineWarehouseNeverCountsAsVerifiedAndNeverTriggersAnotherSave() throws Exception {
        JsonNode found=existing("DRAFT",3);
        ((ObjectNode)found.at("/data/rows/0/rows/0")).put("wh","OTHER");
        when(api.queryKingdee(anyString(),any())).thenReturn(found);
        assertEquals("FAILED",tasks.execute("SOURCE-ID").get("stage"));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void uncertainSavePersistsUnknownForReconciliationInsteadOfInventingSuccess() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(empty(true));
        when(api.saveKingdee(anyString(),any(),anyString())).thenThrow(new java.io.IOException("uncertain"));
        assertEquals("UNKNOWN",tasks.execute("SOURCE-ID").get("stage"));
        verify(api,times(1)).saveKingdee(anyString(),any(),anyString());
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM document_relation",Integer.class));
    }
    @Test void unapprovedInstanceWaitsWithoutQueryOrSave() throws Exception {
        approval.put("status","PENDING");
        assertEquals("WAITING_APPROVAL",tasks.execute("SOURCE-ID").get("stage"));
        verify(api,never()).queryKingdee(anyString(),any());
    }
    @Test void disabledWritePathDoesNotReadAnyApproval() throws Exception {
        var off=new SupplyInventoryTasks(api,db,json,new TransactionTemplate(),queries,false);
        assertThrows(IllegalArgumentException.class,()->off.execute("SOURCE-ID"));
        verify(api,never()).readApproval(anyString());
    }
    @Test void explicitWidgetMappingAggregatesDuplicateMaterialRowsAndRendersNumericQuantity() throws Exception {
        var parser=new FeishuInventoryAdapter(json);
        var command=parser.normalize(approval,rule);
        var mapping=new ConfiguredInventoryMapping(rule.path("erp"),json);
        JsonNode body=(JsonNode)mapping.saveRequest(command);
        assertTrue(body.at("/data/0/rows/0/qty").isNumber());
        assertEquals("SOURCE-ID",body.at("/data/0/source").asText());
        ((ObjectNode)rule.path("erp")).put("sourceReferenceUnique",false);
        assertThrows(IllegalArgumentException.class,()->new ConfiguredInventoryMapping(rule.path("erp"),json));
    }
}
