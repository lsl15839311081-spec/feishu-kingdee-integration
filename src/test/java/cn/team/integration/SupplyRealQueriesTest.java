package cn.team.integration;

import cn.team.integration.business.supply.RealSupplyQueryAdapter.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SupplyRealQueriesTest {
    final ObjectMapper json=new ObjectMapper();
    final EnterpriseApiClient api=mock(EnterpriseApiClient.class);
    final SupplyRealQueries queries=new SupplyRealQueries(api,json);
    @Test void missingAvailableQuantityNeverReturnsMockStock() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(json.readTree("{\"data\":{\"pageNo\":1,\"lastPage\":true,\"rows\":[]}}"));
        assertThrows(IllegalStateException.class,()->queries.available(new StockQuery("ORG","WH","MAT","PCS")));
    }
    @Test void availableCarriesActualBalanceScopeAndQueryTime() throws Exception {
        when(api.config(anyString())).thenReturn(json.readTree("""
            {"available":{"verified":true,"basis":"AVAILABLE_QUANTITY","contract":{"path":"/v2/TEST/available",
            "requestFields":{"organization":"org","warehouse":"wh","material":"mat","unit":"unit"},"valuePointer":"/data/available",
            "responseFields":{"organization":"/data/org","warehouse":"/data/wh","material":"/data/mat","unit":"/data/unit"}}}}
            """));
        when(api.queryKingdee(anyString(),any())).thenReturn(json.readTree("{\"data\":{\"pageNo\":1,\"lastPage\":true,\"rows\":[{\"avbqty\":4.5,\"org.number\":\"ORG\",\"warehouse.number\":\"WH\",\"material.number\":\"MAT\",\"unit.number\":\"PCS\"}]}}"));
        var result=queries.available(new StockQuery("ORG","WH","MAT","PCS"));
        assertEquals(new BigDecimal("4.5"),result.get("availableQuantity"));
        assertEquals("KINGDEE_API",result.get("source"));assertNotNull(result.get("queriedAt"));
    }
    @Test void priceTaxBasisMismatchStopsBeforeExternalQuery() throws Exception {
        when(api.config(anyString())).thenReturn(json.readTree("{\"price\":{\"taxBasis\":\"TAX_INCLUSIVE\"}}"));
        assertThrows(IllegalArgumentException.class,()->queries.purchasePrice("ORG","MAT","PCS","2026-12-25","TAX_EXCLUSIVE"));
        verify(api,never()).queryKingdee(anyString(),any());
    }
}
