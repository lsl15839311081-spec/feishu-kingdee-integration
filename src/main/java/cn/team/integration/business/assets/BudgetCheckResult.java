package cn.team.integration.business.assets;

import java.math.BigDecimal;

public record BudgetCheckResult(boolean allowed, BigDecimal requestedAmount,
                                BigDecimal availableAmount, BigDecimal shortfall,
                                String message) {}
