package cn.team.integration.business.assets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockBudgetBalanceReader implements BudgetBalanceReader, BudgetBalanceCatalog {
    private static final List<BudgetBalanceEntry> ENTRIES = List.of(
            new BudgetBalanceEntry(
                    new BudgetQuery(null, null, null, null, null, "PRJ001"),
                    new BudgetBalance(new BigDecimal("10000"), new BigDecimal("2000"), BigDecimal.ZERO, "CNY")),
            new BudgetBalanceEntry(
                    new BudgetQuery(null, null, null, null, null, "PRJ002"),
                    new BudgetBalance(new BigDecimal("1000"), BigDecimal.ZERO, BigDecimal.ZERO, "CNY")),
            new BudgetBalanceEntry(
                    new BudgetQuery("ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null),
                    new BudgetBalance(new BigDecimal("5000"), new BigDecimal("1200"), new BigDecimal("800"), "CNY")));
    private static final Map<BudgetQuery, BudgetBalance> BALANCES = ENTRIES.stream()
            .collect(Collectors.toUnmodifiableMap(BudgetBalanceEntry::query, BudgetBalanceEntry::balance));

    @Override
    public Optional<BudgetBalance> find(BudgetQuery query) {
        return Optional.ofNullable(BALANCES.get(query));
    }

    @Override
    public List<BudgetBalanceEntry> list() {
        return ENTRIES;
    }
}
