package cn.team.integration.business.assets;

import java.math.BigDecimal;

public record BudgetBalance(BigDecimal budgetAmount, BigDecimal occupiedAmount,
                            BigDecimal actualAmount, String currency) {
    public BudgetBalance {
        if (budgetAmount == null || occupiedAmount == null || actualAmount == null)
            throw new IllegalArgumentException("Missing budget amounts");
    }

    public BigDecimal availableAmount() {
        return budgetAmount.subtract(occupiedAmount).subtract(actualAmount);
    }
}
