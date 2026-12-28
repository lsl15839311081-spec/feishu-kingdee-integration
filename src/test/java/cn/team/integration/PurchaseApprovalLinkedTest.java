package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PurchaseApprovalLinkedTest {
    @Test void unchangedChangedCanceledAndRepeatedCallbacksNeverResaveLinkedPurchase() throws Exception {
        var json=new ObjectMapper();var api=mock(EnterpriseApiClient.class);var adapter=mock(FeishuProcurementAdapter.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:linked-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        var poll=new PurchaseApprovalPoll(api,db,json,adapter,mock(RealKingdeeDocuments.class),mock(FoundationMappings.class),mock(SupplyRealQueries.class),mock(PurchaseMaterials.class),"TEMPLATE");
        var approval=json.createObjectNode().put("instance_code","SOURCE").put("approval_code","TEMPLATE").put("status","APPROVED").put("user_id","USER");
        when(api.feishuApproval("token","SOURCE")).thenAnswer(call->approval.deepCopy());
        var original=new Models.Approval("SOURCE",Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",Map.of("quantity",3));
        when(adapter.normalize(any(),isNull())).thenReturn(original);
        db.update("INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload) VALUES('SOURCE','TEMPLATE','PROCUREMENT','USER','APPROVED','{}')");
        db.update("INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no) VALUES('SOURCE','ORG','pm_purapplybill','BILL')");
        db.update("INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count,request_payload) VALUES('REAL_PURCHASE:SOURCE','SOURCE','REAL_PURCHASE_APPROVAL','FEISHU','KINGDEE','VERIFIED',1,?)",json.writeValueAsString(Map.of("原始审批字段",original.fields())));
        poll.process("token","SOURCE",json.createObjectNode());
        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key='REAL_PURCHASE:SOURCE'",String.class));
        assertEquals("PENDING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseInboundFlow.TASK_KEY_PREFIX+"SOURCE"));
        when(adapter.normalize(any(),isNull())).thenReturn(new Models.Approval("SOURCE",Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",Map.of("quantity",20)));
        poll.process("token","SOURCE",json.createObjectNode());poll.process("token","SOURCE",json.createObjectNode());
        assertEquals("REVIEW_REQUIRED",db.queryForObject("SELECT status FROM sync_task WHERE task_key='REAL_PURCHASE:SOURCE'",String.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM sync_log",Integer.class));
        when(adapter.normalize(any(),isNull())).thenReturn(original);
        poll.process("token","SOURCE",json.createObjectNode());
        assertEquals("REVIEW_REQUIRED",db.queryForObject("SELECT status FROM sync_task WHERE task_key='REAL_PURCHASE:SOURCE'",String.class));
        approval.put("status","CANCELED");poll.process("token","SOURCE",json.createObjectNode());
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM sync_log",Integer.class));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }

    @Test void unchangedLinkedWarehousePurchaseAutomaticallyQueuesOutbound() throws Exception {
        var json=new ObjectMapper();var api=mock(EnterpriseApiClient.class);var adapter=mock(FeishuProcurementAdapter.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:linked-out-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        var poll=new PurchaseApprovalPoll(api,db,json,adapter,mock(RealKingdeeDocuments.class),mock(FoundationMappings.class),
                mock(SupplyRealQueries.class),mock(PurchaseMaterials.class),"TEMPLATE");
        var approval=json.createObjectNode().put("instance_code","SOURCE").put("approval_code","TEMPLATE")
                .put("status","APPROVED").put("user_id","USER");
        when(api.feishuApproval("token","SOURCE")).thenAnswer(call->approval.deepCopy());
        var original=new Models.Approval("SOURCE",Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",
                Map.of("involvesWarehouse","是","quantity",3));
        when(adapter.normalize(any(),isNull())).thenReturn(original);
        db.update("INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload) VALUES('SOURCE','TEMPLATE','PROCUREMENT','USER','APPROVED','{}')");
        db.update("INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no) VALUES('SOURCE','ORG','pm_purapplybill','BILL')");
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count,request_payload)
            VALUES('REAL_PURCHASE:SOURCE','SOURCE','REAL_PURCHASE_APPROVAL','FEISHU','KINGDEE','VERIFIED',1,?)
            """,json.writeValueAsString(Map.of("原始审批字段",original.fields())));

        poll.process("token","SOURCE",json.createObjectNode());

        assertEquals("PENDING",db.queryForObject("SELECT status FROM sync_task WHERE task_key=?",
                String.class,PurchaseStockOutbound.TASK_KEY_PREFIX+"SOURCE"));
    }

    @Test void regressionRecoveryRestoresVerifiedOnlyWhenCurrentFieldsMatchBaseline() throws Exception {
        var json=new ObjectMapper();var api=mock(EnterpriseApiClient.class);var adapter=mock(FeishuProcurementAdapter.class);
        var data=new DriverManagerDataSource("jdbc:h2:mem:linked-recovery-"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema-base.sql")).execute(data);
        var db=new JdbcTemplate(data);
        var poll=new PurchaseApprovalPoll(api,db,json,adapter,mock(RealKingdeeDocuments.class),mock(FoundationMappings.class),
                mock(SupplyRealQueries.class),mock(PurchaseMaterials.class),"TEMPLATE");
        var approval=json.createObjectNode().put("instance_code","SOURCE").put("approval_code","TEMPLATE")
                .put("status","APPROVED").put("user_id","USER");
        when(api.readApproval("SOURCE")).thenReturn(approval.deepCopy());
        var original=new Models.Approval("SOURCE",Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",Map.of("quantity",3));
        when(adapter.normalize(any(),isNull())).thenReturn(original);
        db.update("INSERT INTO approval_record(instance_id,approval_code,business_type,applicant_id,approval_status,raw_payload) VALUES('SOURCE','TEMPLATE','PROCUREMENT','USER','APPROVED','{}')");
        db.update("INSERT INTO document_relation(instance_id,kingdee_organization_code,kingdee_form_id,document_no) VALUES('SOURCE','ORG','pm_purapplybill','BILL')");
        db.update("""
            INSERT INTO sync_task(task_key,instance_id,task_type,source_system,target_system,status,retry_count,last_error,request_payload)
            VALUES('REAL_PURCHASE:SOURCE','SOURCE','REAL_PURCHASE_APPROVAL','FEISHU','KINGDEE','REVIEW_REQUIRED',2,?,?)
            """,PurchaseApprovalPoll.BASELINE_CHANGED_ERROR,json.writeValueAsString(Map.of("原始审批字段",original.fields())));

        Map<String,Object> result=poll.recoverRegressionReview();

        assertEquals(1,result.get("candidates"));
        assertEquals(1,result.get("recovered"));
        assertEquals("VERIFIED",db.queryForObject("SELECT status FROM sync_task WHERE task_key='REAL_PURCHASE:SOURCE'",String.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM sync_log WHERE operation='REVIEW_RECOVERY' AND outcome='VERIFIED'",Integer.class));

        // A real field change must remain in manual review, not be auto-cleared.
        db.update("UPDATE sync_task SET status='REVIEW_REQUIRED',last_error=? WHERE task_key='REAL_PURCHASE:SOURCE'",PurchaseApprovalPoll.BASELINE_CHANGED_ERROR);
        when(adapter.normalize(any(),isNull())).thenReturn(new Models.Approval("SOURCE",Models.Business.PROCUREMENT,Models.ApprovalStatus.APPROVED,"USER",Map.of("quantity",20)));
        var skipped=poll.recoverRegressionReview();
        assertEquals(1,skipped.get("skipped"));
        assertEquals("REVIEW_REQUIRED",db.queryForObject("SELECT status FROM sync_task WHERE task_key='REAL_PURCHASE:SOURCE'",String.class));
    }
}
