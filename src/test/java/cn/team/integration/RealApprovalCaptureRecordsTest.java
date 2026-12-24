package cn.team.integration;

import cn.team.integration.business.assets.FeishuAssetFormAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RealApprovalCaptureRecordsTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void addsChineseAssetApplicationTypeWithoutReturningRawPayload() throws Exception {
        var raw = json.readTree("""
                {"instance_code":"ASSET-1","approval_code":"E111E742-A4C4-43AB-907D-75857CE6A925",
                 "status":"APPROVED","user_id":"u1","form":[
                   {"id":"widget17924688298740001","name":"申请类型","value":"处置"},
                   {"id":"widget17932385821610001","name":"明细","value":[[
                     {"id":"widget17924688735960001","name":"资产编码","value":"ryhk.tes0DZSB_000003"},
                     {"id":"widget17924689041810001","name":"本次申请数量","value":"1"}]]}]}
                """).toString();
        var rows = new ArrayList<Map<String,Object>>();
        rows.add(new LinkedHashMap<>(Map.of("instance_id","ASSET-1","business_type","ASSET","raw_payload",raw)));
        rows.add(new LinkedHashMap<>(Map.of("instance_id","EXPENSE-1","business_type","EXPENSE","raw_payload","{}")));
        var db = mock(JdbcTemplate.class);
        when(db.queryForList(anyString(), any(Object[].class))).thenReturn(rows);
        var capture = new RealApprovalCapture(mock(EnterpriseApiClient.class), db, json,
                mock(RealBusinessDispatch.class), mock(PurchaseApprovalPoll.class),
                new FeishuAssetFormAdapter(json), mock(cn.team.integration.business.finance.FinanceService.class), "PURCHASE");

        var result = capture.records();

        assertThat(result).hasSize(2);
        assertThat(result.get(0)).containsEntry("application_type", "处置").doesNotContainKey("raw_payload");
        assertThat(result.get(1)).containsEntry("application_type", "—");
    }
}
