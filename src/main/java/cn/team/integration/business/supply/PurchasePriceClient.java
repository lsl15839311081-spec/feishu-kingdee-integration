package cn.team.integration.business.supply;

import java.math.BigDecimal;

/** Supplies a unit price expressed in the purchase quantity's unit. */
public interface PurchasePriceClient {
    BigDecimal unitPrice(String materialCode);
}
