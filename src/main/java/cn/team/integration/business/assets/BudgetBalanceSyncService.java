package cn.team.integration.business.assets;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
public class BudgetBalanceSyncService {
    private final BudgetBalanceCatalog balances;
    private final FeishuBudgetOptions feishuOptions;

    public BudgetBalanceSyncService(BudgetBalanceCatalog balances, FeishuBudgetOptions feishuOptions) {
        this.balances = balances;
        this.feishuOptions = feishuOptions;
    }

    /** Synchronizes the full mock balance catalog to the Feishu budget option store. */
    public BudgetSyncResult sync() {
        List<BudgetBalanceEntry> entries = balances.list();
        if (entries == null) entries = List.of();
        feishuOptions.upsertBudgetBalances(entries);
        return new BudgetSyncResult(entries.size(), Instant.now());
    }
}
