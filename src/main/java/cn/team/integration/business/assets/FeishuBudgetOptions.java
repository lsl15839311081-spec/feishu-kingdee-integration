package cn.team.integration.business.assets;

import java.util.List;

/** Writes budget balance options to the configured Feishu form/table. */
public interface FeishuBudgetOptions {
    /** Update by budget dimensions. Repeating a batch must not create duplicate options. */
    void upsertBudgetBalances(List<BudgetBalanceEntry> balances);
}
