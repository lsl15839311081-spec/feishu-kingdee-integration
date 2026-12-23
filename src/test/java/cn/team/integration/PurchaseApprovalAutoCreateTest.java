package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

class PurchaseApprovalAutoCreateTest {
    @Test void approvedPurchaseWithBasicMappingCreatesAndReadsBackKingdeeDocument() throws Exception {
        var json=new ObjectMapper();var api=mock(EnterpriseApiClient.class);
        var adapter=mock(FeishuProcurementAdapter.class);var foundation=mock(FoundationMappings.class);
        var queries=mock(SupplyRealQueries.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:purchase-auto-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        var poll=new PurchaseApprovalPoll(api,db,json,adapter,new RealKingdeeDocuments(api),foundation,queries,"TEMPLATE");
        String id="11111111-2222-3333-4444-555555555555";
        JsonNode approval=json.readTree("""
            {"instance_code":"%s","approval_code":"TEMPLATE","status":"APPROVED","user_id":"USER","department_id":"DEPT-ID"}
            """.formatted(id));
        when(api.feishuApproval("token",id)).thenReturn(approval);
        var source=new Models.Approval(id,Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",
                Map.of("expectedDeliveryDate","2026-12-25","items",List.of(Map.of(
                        "materialCode","SRC","quantity","3","specification","SPEC","submittedAmount","999"))));
        when(adapter.normalize(eq(approval),isNull())).thenReturn(source);
        when(foundation.resolveApproval(anyString(),anyString(),anyString(),anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("ORG","EMP","DEPT"));
        when(api.kingdeeHeaders()).thenReturn(Map.of("accesstoken","token"));
        String no="FKTEST-1111111122223333";
        JsonNode empty=json.readTree("{\"data\":{\"rows\":[],\"lastPage\":true,\"totalCount\":0}}");
        JsonNode found=json.readTree("""
            {"data":{"rows":[{"id":"KD-ID","billno":"%s","org_number":"ORG","trdbillno":"%s","billstatus":"A"}],
             "lastPage":true,"totalCount":1}}
            """.formatted(no,id));
        when(api.kingdeeList(any(),eq(1),eq(100),any())).thenReturn(empty,found);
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
}
