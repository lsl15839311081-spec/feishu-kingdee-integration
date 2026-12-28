package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MaterialBitablePublishTest {
    final ObjectMapper json=new ObjectMapper();

    @Test void createsStockDisplayColumnsAndPublishesInventorySnapshot() throws Exception {
        EnterpriseApiClient api=mock(EnterpriseApiClient.class);
        when(api.config("material-bitable.json")).thenReturn(json.readTree(
                "{\"app_token\":\"app\",\"table_id\":\"tbl\"}"));
        when(api.feishuToken()).thenReturn("token");
        List<Object> createdFields=new ArrayList<>();
        List<Object> createdRecords=new ArrayList<>();
        when(api.feishuCall(anyString(),anyString(),any(),anyString())).thenAnswer(call->{
            String method=call.getArgument(0),path=call.getArgument(1); Object body=call.getArgument(2);
            if("GET".equals(method)&&path.contains("/fields?")) return json.readTree(
                    "{\"items\":[{\"field_name\":\"物料标识\",\"type\":1}],\"has_more\":false}");
            if("GET".equals(method)&&path.contains("/records?")) return json.readTree(
                    "{\"items\":[],\"has_more\":false}");
            if("POST".equals(method)&&path.endsWith("/fields")) { createdFields.add(body); return json.createObjectNode(); }
            if("POST".equals(method)&&path.contains("/records")) { createdRecords.add(body); return json.createObjectNode(); }
            throw new AssertionError(method+" "+path);
        });
        when(api.publishMaterials(anyList())).thenCallRealMethod();

        Map<String,Object> material=new LinkedHashMap<>();
        material.put("organization_code","ryhk.test"); material.put("material_code","Item-00000001");
        material.put("material_name","物料1"); material.put("unit_code","pcs"); material.put("active",true);
        material.put("specification","MODEL-1"); material.put("warehouse_code","CK-001");
        material.put("available_quantity",new BigDecimal("118.000000")); material.put("query_state","OK");
        material.put("queried_at",Timestamp.valueOf("2026-12-28 10:30:00"));
        Map<String,Object> blank=new LinkedHashMap<>(material);
        blank.put("material_code","Item-00000002"); blank.put("material_name","物料2");
        blank.put("specification",""); blank.put("available_quantity",null); blank.put("query_state","NO_RECORD");
        int changed=api.publishMaterials(List.of(material,blank));

        assertEquals(2,changed);
        assertEquals(5,createdFields.size());
        assertEquals(List.of("规格型号","库存仓库","可用余量","库存状态","库存更新时间"),
                createdFields.stream().map(f->((Map<?,?>)f).get("field_name")).toList());
        assertEquals(2,((Map<?,?>)createdFields.get(2)).get("type"));
        JsonNode record=json.valueToTree(((Map<?,?>)createdRecords.getFirst()).get("fields"));
        assertEquals("MODEL-1",record.path("规格型号").asText());
        assertEquals("CK-001",record.path("库存仓库").asText());
        assertEquals(0,new BigDecimal("118").compareTo(record.path("可用余量").decimalValue()));
        assertEquals("正常",record.path("库存状态").asText());
        assertEquals("2026-12-28 10:30:00",record.path("库存更新时间").asText());
        JsonNode blankRecord=json.valueToTree(((Map<?,?>)createdRecords.get(1)).get("fields"));
        assertEquals("未回填",blankRecord.path("规格型号").asText());
        assertEquals("未查到",blankRecord.path("库存状态").asText());
        assertTrue(blankRecord.path("可用余量").isNull());
    }

    @Test void configuredLookupTargetOverridesCredentialFileTarget() throws Exception {
        EnterpriseApiClient api=mock(EnterpriseApiClient.class);
        ReflectionTestUtils.setField(api,"json",json);
        ReflectionTestUtils.setField(api,"materialLookupAppToken","lookup-app");
        ReflectionTestUtils.setField(api,"materialLookupTableId","lookup-table");
        when(api.feishuToken()).thenReturn("token");
        when(api.feishuCall(anyString(),anyString(),any(),anyString())).thenAnswer(call->{
            String method=call.getArgument(0),path=call.getArgument(1);
            if("GET".equals(method)&&path.contains("/fields?")) return json.readTree("""
                {"items":[{"field_name":"规格型号","type":1},{"field_name":"库存仓库","type":1},
                 {"field_name":"可用余量","type":2},{"field_name":"库存状态","type":1},
                 {"field_name":"库存更新时间","type":1}],"has_more":false}
                """);
            if("GET".equals(method)&&path.contains("/records?")) return json.readTree("{\"items\":[],\"has_more\":false}");
            if("POST".equals(method)&&path.contains("/records")) return json.createObjectNode();
            throw new AssertionError(method+" "+path);
        });
        when(api.publishMaterials(anyList())).thenCallRealMethod();
        Map<String,Object> material=new LinkedHashMap<>();
        material.put("organization_code","ryhk.test"); material.put("material_code","Item-00000001");
        material.put("material_name","物料1"); material.put("unit_code","pcs"); material.put("active",true);
        material.put("specification","MODEL-1"); material.put("warehouse_code","CK-001");
        material.put("available_quantity",new BigDecimal("107")); material.put("query_state","OK");
        material.put("queried_at",Timestamp.valueOf("2026-12-28 13:00:00"));

        assertEquals(1,api.publishMaterials(List.of(material)));
        verify(api).feishuCall(eq("GET"),contains("/apps/lookup-app/tables/lookup-table/fields?"),isNull(),eq("token"));
        verify(api).feishuCall(eq("GET"),contains("/apps/lookup-app/tables/lookup-table/records?"),isNull(),eq("token"));
        verify(api).feishuCall(eq("POST"),contains("/apps/lookup-app/tables/lookup-table/records"),any(),eq("token"));
    }
}
