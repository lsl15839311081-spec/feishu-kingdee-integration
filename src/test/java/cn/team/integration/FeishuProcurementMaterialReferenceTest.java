package cn.team.integration;

import cn.team.integration.business.supply.FeishuProcurementAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FeishuProcurementMaterialReferenceTest {
    @Test
    @SuppressWarnings("unchecked")
    void readsTheFieldsReturnedByTheMaterialReferenceControl() throws Exception {
        var json=new ObjectMapper();
        var payload=json.readTree("""
            {"instance_code":"INSTANCE","approval_code":"TEMPLATE","status":"APPROVED","user_id":"applicant",
             "form":[
              {"id":"widget16510608918180001","name":"期望交付时间","type":"date","value":"2026-12-29T00:00:00+08:00"},
              {"id":"widget16510609006710001","name":"费用明细","type":"fieldList","value":[[
                {"id":"widget17923890007680001","name":"费用项目","type":"radioV2","value":"测试费用"},
                {"id":"widget17984347899700001","name":"物料编码","type":"radioV2","value":"Item-00000001"},
                {"id":"widget17984347899710001","name":"物料名称","type":"radioV2","value":"物料1"},
                {"id":"widget17984347899730001","name":"基本单位","type":"radioV2","value":"pcs"},
                {"id":"widget17984347899730002","name":"规格型号","type":"radioV2","value":"pcs"},
                {"id":"widget17984347899740001","name":"库存仓库","type":"radioV2","value":"CK-001"},
                {"id":"widget17984347899750001","name":"可用余量","type":"number","value":107},
                {"id":"widget17984347899750002","name":"库存状态","type":"radioV2","value":"正常"},
                {"id":"widget17984347899760001","name":"库存更新时间","type":"radioV2","value":"2026-12-28 13:17:00"},
                {"id":"widget16510609215120001","name":"数量","type":"number","value":2},
                {"id":"widget16510609358260001","name":"金额","type":"amount","value":3}
              ]]}
             ]}
            """);

        var approval=new FeishuProcurementAdapter(json).normalize(payload,"fallback");
        var items=(List<Map<String,Object>>)approval.fields().get("items");
        Map<String,Object> item=items.getFirst();
        assertEquals("Item-00000001",item.get("materialCode"));
        assertEquals("物料1",item.get("materialName"));
        assertEquals("pcs",item.get("specification"));
        assertEquals("pcs",item.get("purchaseUnit"));
        assertEquals(new BigDecimal("2"),new BigDecimal(item.get("quantity").toString()));
        assertEquals("2026-12-29",approval.fields().get("expectedDeliveryDate"));
    }
}
