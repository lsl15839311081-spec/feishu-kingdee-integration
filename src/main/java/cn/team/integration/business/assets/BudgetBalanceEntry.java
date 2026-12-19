package cn.team.integration.business.assets;

import java.math.BigDecimal;

/** A budget balance together with the dimensions used to identify it. */
public record BudgetBalanceEntry(BudgetQuery query, BudgetBalance balance) {
    public BudgetBalanceEntry {
        if (query == null || balance == null) throw new IllegalArgumentException("Missing budget balance entry");
    }

    public BigDecimal availableAmount() {
        return balance.availableAmount();
    }
}
