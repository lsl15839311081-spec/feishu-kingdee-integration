package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AssetStockSimulationSyncTest {
    final ObjectMapper json=new ObjectMapper();
    final String template="E111E742-A4C4-43AB-907D-75857CE6A925";
    EnterpriseApiClient api;
    JdbcTemplate db;
    AssetStockSimulationSync sync;
    JsonNode approval,config;
    long remote;
    int writes;
    boolean failWrite, denyWrite;

    @BeforeEach void setup() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        db=new JdbcTemplate(source);
        db.execute("CREATE TABLE approval_record(instance_id VARCHAR(128),approval_code VARCHAR(128),created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        db.update("INSERT INTO approval_record(instance_id,approval_code) VALUES('approval1',?)",template);
        api=mock(EnterpriseApiClient.class);
        remote=5;
        config=json.valueToTree(Map.of("mode","approval-as-mock-outbound","approvalCode",template,"exclusiveStockWriter",true,
                "appToken","testbase","tableId","testtable","baselineAtMs",1000,"initializeBaseline",true));
        approval=json.valueToTree(Map.of("approval_code",template,"instance_code","approval1","start_time","2000","status","APPROVED",
                "form",List.of(Map.of("name","申请类型","value","领用"),Map.of("name","明细","value",List.of(List.of(
                        Map.of("name","资产编码","value","1"),Map.of("name","本次申请数量","value","3")))))));
        when(api.config("asset-stock-simulation.json")).thenAnswer(i->config);
        when(api.feishuToken()).thenReturn("test-token");
        when(api.readApproval("approval1")).thenAnswer(i->approval);
        when(api.feishuCall(anyString(),anyString(),any(),eq("test-token"))).thenAnswer(i->{
            String method=i.getArgument(0),path=i.getArgument(1);
            if(path.contains("?page_size"))return json.valueToTree(Map.of("items",List.of(
                    Map.of("record_id","rec1","fields",Map.of("资产编码","1","型号","测试型号","可用余量",5.0)),
                    Map.of("record_id","recBlank","fields",Map.of())),"has_more",false));
            if("PUT".equals(method)) {
                if(denyWrite)throw new IllegalStateException("access denied");
                Map<?,?> body=i.getArgument(2);
                remote=((Number)((Map<?,?>)body.get("fields")).get("可用余量")).longValue();writes++;
                if(failWrite){failWrite=false;throw new IllegalStateException("lost response");}
                return json.createObjectNode();
            }
            return json.valueToTree(Map.of("record",Map.of("record_id","rec1","fields",Map.of("资产编码","1","可用余量",remote))));
        });
        sync=new AssetStockSimulationSync(api,db,new DataSourceTransactionManager(source));
    }
    @Test void approvedCapturedInstanceUpdatesSourceAndRepeatedRefreshDoesNotDeductAgain() throws Exception {
        sync.sync();sync.sync();
        assertEquals(2,remote);assertEquals(1,writes);
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM asset_sim_movement",Integer.class));
    }
    @Test void failedWriteRetainsCommittedLedgerAndLaterRetryRepairsProjection() throws Exception {
        failWrite=true;
        assertThrows(IllegalStateException.class,()->sync.sync());
        assertEquals(2,remote);
        assertEquals(2,db.queryForObject("SELECT available FROM asset_sim_stock WHERE code='1'",Long.class));
        sync.sync();assertEquals(2,remote);assertEquals(1,writes);
    }
    @Test void deniedPermissionDoesNotMarkRemoteStockPublished() throws Exception {
        denyWrite=true;
        assertThrows(IllegalStateException.class,()->sync.sync());
        assertEquals(5,remote);
        assertEquals(5,db.queryForObject("SELECT published FROM asset_sim_stock WHERE code='1'",Long.class));
        denyWrite=false;sync.sync();assertEquals(2,remote);
    }
    @Test void historyBeforeBaselineAndPendingApprovalsAreNotDeducted() throws Exception {
        ((com.fasterxml.jackson.databind.node.ObjectNode)approval).put("start_time","999");
        sync.sync();assertEquals(5,remote);
        ((com.fasterxml.jackson.databind.node.ObjectNode)approval).put("start_time","2000").put("status","PENDING");
        sync.sync();assertEquals(5,remote);assertEquals(0,writes);
    }
    @Test void changedAppliedApprovalIsReportedForReview() throws Exception {
        sync.sync();
        ((com.fasterxml.jackson.databind.node.ObjectNode)approval).put("status","CANCELED");
        sync.sync();assertEquals(2,remote);
        assertEquals("APPLIED_APPROVAL_CHANGED_REVIEW_REQUIRED",db.queryForObject("SELECT error_code FROM asset_sim_issue WHERE instance_id='approval1'",String.class));
    }
    @Test void sourcePermissionIsNotAssumedAndDisabledInitializationCannotWrite() throws Exception {
        ((com.fasterxml.jackson.databind.node.ObjectNode)config).put("initializeBaseline",false);
        assertThrows(IllegalStateException.class,()->sync.sync());
        assertEquals(0,writes);assertEquals(5,remote);
    }
}
