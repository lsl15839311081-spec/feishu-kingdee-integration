package cn.team.integration.business.assets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@ConditionalOnProperty(name = "integration.mode", havingValue = "mock")
class MockFeishuBudgetOptions implements FeishuBudgetOptions {
    private final Map<BudgetQuery, BudgetBalanceEntry> published = new LinkedHashMap<>();

    @Override
    public synchronized void upsertBudgetBalances(List<BudgetBalanceEntry> balances) {
        if (balances == null) throw new IllegalArgumentException("Missing budget balances");
        for (BudgetBalanceEntry entry : balances) {
            if (entry == null) throw new IllegalArgumentException("Budget balance must not be null");
            published.put(entry.query(), entry);
        }
    }

    synchronized List<BudgetBalanceEntry> published() {
        return List.copyOf(published.values());
    }
}
