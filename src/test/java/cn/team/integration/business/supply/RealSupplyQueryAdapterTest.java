package cn.team.integration.business.supply;

import cn.team.integration.EnterpriseApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RealSupplyQueryAdapterTest {
    final EnterpriseApiClient api = mock(EnterpriseApiClient.class);
    final RealSupplyQueryAdapter adapter = new RealSupplyQueryAdapter(api);
    final ObjectMapper json = new ObjectMapper();
    final RealSupplyQueryAdapter.Contract stock = new RealSupplyQueryAdapter.Contract("/v2/TEST/available",
            Map.of("organization","org","warehouse","wh","material","mat","unit","unit"),"/data/available");
    final RealSupplyQueryAdapter.StockQuery query = new RealSupplyQueryAdapter.StockQuery("ORG","WH","MAT","PCS");
    @Test void queryUsesSharedTransportAndConfirmedFieldBindings() throws Exception {
        when(api.queryKingdee(eq(stock.path()),any())).thenReturn(json.readTree("{\"data\":{\"available\":\"12.125\"}}"));
        var result = adapter.available(stock,query);
        assertEquals(new BigDecimal("12.125"),result.availableQuantity());
        assertEquals("AVAILABLE_QUANTITY",result.basis());
        verify(api).queryKingdee(stock.path(), Map.of("org","ORG","wh","WH","mat","MAT","unit","PCS"));
        verifyNoMoreInteractions(api);
    }
    @Test void missingValueIsNeverTreatedAsZero() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(json.readTree("{\"data\":{}}"));
        assertThrows(IllegalStateException.class,()->adapter.available(stock,query));
    }
    @Test void incompleteBindingStopsBeforeCallingApi() {
        var bad = new RealSupplyQueryAdapter.Contract("/v2/TEST/available", Map.of("material","mat"),"/data/available");
        assertThrows(IllegalArgumentException.class,()->adapter.available(bad,query)); verifyNoInteractions(api);
    }
    @Test void actualNegativeAvailableQuantityIsPreserved() throws Exception {
        when(api.queryKingdee(anyString(),any())).thenReturn(json.readTree("{\"data\":{\"available\":-2}}"));
        assertEquals(0,new BigDecimal("-2").compareTo(adapter.available(stock,query).availableQuantity()));
    }
    @Test void priceCarriesUnitCurrencyAndEffectiveDate() throws Exception {
        var contract = new RealSupplyQueryAdapter.Contract("/v2/TEST/price",Map.of("organization","org","material","mat",
                "unit","unit","currency","currency","effectiveDate","date"),"/data/price");
        var priceQuery = new RealSupplyQueryAdapter.PriceQuery("ORG","MAT","PCS","CNY","2026-12-20");
        when(api.queryKingdee(anyString(),any())).thenReturn(json.readTree("{\"data\":{\"price\":\"3.25\"}}"));
        assertEquals(new BigDecimal("3.25"),adapter.price(contract,priceQuery).unitPrice());
        verify(api).queryKingdee(contract.path(),Map.of("org","ORG","mat","MAT","unit","PCS","currency","CNY","date","2026-12-20"));
    }
    @Test void missingWarehouseStopsBeforeCallingApi() {
        assertThrows(IllegalArgumentException.class,()->adapter.available(stock,new RealSupplyQueryAdapter.StockQuery("ORG","","MAT","PCS")));
        verifyNoInteractions(api);
    }
}
