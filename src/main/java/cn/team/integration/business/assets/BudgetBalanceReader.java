package cn.team.integration.business.assets;

import java.util.Optional;

/** Reads budget balances. The real adapter will query Kingdee AI Star. */
public interface BudgetBalanceReader {
    Optional<BudgetBalance> find(BudgetQuery query);
}
