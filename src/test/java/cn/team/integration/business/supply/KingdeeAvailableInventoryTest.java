package cn.team.integration.business.supply;

import cn.team.integration.EnterpriseApiClient;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class KingdeeAvailableInventoryTest {
    final ObjectMapper json=new ObjectMapper();
    final EnterpriseApiClient api=mock(EnterpriseApiClient.class);
    final KingdeeAvailableInventory service=new KingdeeAvailableInventory(api);
    final RealSupplyQueryAdapter.StockQuery query=new RealSupplyQueryAdapter.StockQuery("ORG","WH","MAT","PCS");
    JsonNode page(int page,boolean last,String unit,String available) throws Exception {
        return json.readTree("""
            {"data":{"pageNo":%d,"lastPage":%s,"rows":[{"org.number":"ORG","warehouse.number":"WH",
            "material.number":"MAT","unit.number":"%s","qty":"900","avbqty":"%s"}]}}
            """.formatted(page,last,unit,available));
    }
    @Test void usesDocumentedNestedParamsAndAvailableQuantityInsteadOfOnHand() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(page(1,true,"PCS","8"));
        assertEquals(new BigDecimal("8"),service.available(query).availableQuantity());
        verify(api).queryKingdee("/v2/im/getInventorySum",Map.of("pageNo",1,"pageSize",100,"params",
                Map.of("org","ORG","warehouse","WH","material","MAT","group","org,material,warehouse,unit")));
    }
    @Test void readsAllPagesAndDoesNotMixUnits() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(page(1,false,"BOX","100"),page(2,true,"PCS","8"));
        assertEquals(new BigDecimal("8"),service.available(query).availableQuantity());
        verify(api,times(2)).queryKingdee(anyString(),any());
    }
    @Test void missingAvailableFieldIsNotZeroOrOnHand() throws Exception {
        var data=page(1,true,"PCS","8");((com.fasterxml.jackson.databind.node.ObjectNode)data.at("/data/rows/0")).remove("avbqty");
        when(api.queryKingdee(anyString(),any())).thenReturn(data);
        assertThrows(IllegalStateException.class,()->service.available(query));
    }
    @Test void rejectsAnotherOrganizationEvenIfQuantityLooksValid() throws Exception {
        var data=page(1,true,"PCS","8");((com.fasterxml.jackson.databind.node.ObjectNode)data.at("/data/rows/0")).put("org.number","OTHER");
        when(api.queryKingdee(anyString(),any())).thenReturn(data);
        assertThrows(IllegalStateException.class,()->service.available(query));
    }
    @Test void duplicateGroupsAndNonAdvancingPagesCannotBeCountedTwice() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(page(1,false,"PCS","8"),page(2,true,"PCS","8"));
        assertThrows(IllegalStateException.class,()->service.available(query));
    }
    @Test void preservesRealNegativeAvailabilityAndAcceptsExplicitZero() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(page(1,true,"PCS","-2"),page(1,true,"PCS","0"));
        assertEquals(new BigDecimal("-2"),service.available(query).availableQuantity());
        assertEquals(BigDecimal.ZERO,service.available(query).availableQuantity());
    }
    @Test void missingWarehouseOrMultiValueInputStopsBeforeApiCall() {
        for (String warehouse:Arrays.asList(null,"","WH,OTHER"))
            assertThrows(IllegalArgumentException.class,()->service.available(new RealSupplyQueryAdapter.StockQuery("ORG",warehouse,"MAT","PCS")));
        verifyNoInteractions(api);
    }
}
