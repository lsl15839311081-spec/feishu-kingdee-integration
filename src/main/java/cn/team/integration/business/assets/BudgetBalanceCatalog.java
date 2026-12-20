package cn.team.integration.business.assets;

import java.util.List;

/** Lists all budget balances to be synchronized to Feishu. */
public interface BudgetBalanceCatalog {
    List<BudgetBalanceEntry> list();
}
