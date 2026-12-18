package cn.team.integration.business.supply;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockPurchasePriceClient implements PurchasePriceClient {
    private final Map<String, BigDecimal> prices = Map.of(
            "MAT001", new BigDecimal("100.00"), "MAT002", new BigDecimal("250.00"));

    public BigDecimal unitPrice(String materialCode) {
        BigDecimal price = prices.get(materialCode);
        if (price == null) throw new IllegalArgumentException("Unknown mock material: " + materialCode);
        return price;
    }
}
