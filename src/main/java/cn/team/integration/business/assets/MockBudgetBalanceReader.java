package cn.team.integration.business.assets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockBudgetBalanceReader implements BudgetBalanceReader {
    private static final Map<BudgetQuery, BudgetBalance> BALANCES = Map.of(
            new BudgetQuery(null, null, null, null, null, "PRJ001"),
            new BudgetBalance(new BigDecimal("10000"), new BigDecimal("2000"), BigDecimal.ZERO, "CNY"),
            new BudgetQuery(null, null, null, null, null, "PRJ002"),
            new BudgetBalance(new BigDecimal("1000"), BigDecimal.ZERO, BigDecimal.ZERO, "CNY"),
            new BudgetQuery("ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null),
            new BudgetBalance(new BigDecimal("5000"), new BigDecimal("1200"), new BigDecimal("800"), "CNY")
    );

    @Override
    public Optional<BudgetBalance> find(BudgetQuery query) {
        return Optional.ofNullable(BALANCES.get(query));
    }
}
