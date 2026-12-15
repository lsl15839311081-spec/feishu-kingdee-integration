package cn.team.integration.business.assets;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

@Service
public class BudgetService {
    private final BudgetBalanceReader balances;

    public BudgetService(BudgetBalanceReader balances) {
        this.balances = balances;
    }

    public Optional<BudgetBalance> find(BudgetQuery query) {
        if (query == null) throw new IllegalArgumentException("Missing budget query");
        return balances.find(query);
    }

    /** Reads the BUDGET mock approval shape: projectCode/expenseItemCode and requestedAmount. */
    public BudgetCheckResult check(Approval approval) {
        if (approval == null || approval.businessType() != Business.BUDGET)
            throw new IllegalArgumentException("Expected BUDGET");
        Map<String,Object> fields = approval.fields();
        if (fields == null) throw new IllegalArgumentException("Missing budget fields");
        BudgetQuery query = new BudgetQuery(
                Fields.text(fields, "organizationCode"),
                Fields.text(fields, "departmentCode"),
                Fields.text(fields, "budgetYear"),
                Fields.text(fields, "period"),
                Fields.text(fields, "expenseItemCode"),
                Fields.text(fields, "projectCode"));
        if (query.projectCode() == null && query.expenseItemCode() == null)
            throw new IllegalArgumentException("Missing projectCode or expenseItemCode");
        BigDecimal amount = Fields.positiveAmount(fields.get("requestedAmount"), "requestedAmount");
        return check(query, amount, Fields.text(fields, "currency"));
    }

    public BudgetCheckResult check(BudgetQuery query, BigDecimal requestedAmount, String currency) {
        if (query == null) throw new IllegalArgumentException("Missing budget query");
        if (requestedAmount == null || requestedAmount.signum() <= 0)
            throw new IllegalArgumentException("requestedAmount must be positive");
        BudgetBalance balance = balances.find(query).orElse(null);
        if (balance == null)
            return new BudgetCheckResult(false, requestedAmount, null, null,
                    "未找到对应的预算余额，请联系财务确认预算方案");
        BigDecimal available = balance.availableAmount();
        if (currency != null && balance.currency() != null && !currency.equalsIgnoreCase(balance.currency()))
            return new BudgetCheckResult(false, requestedAmount, available, null,
                    "预算币种与申请币种不一致");
        if (requestedAmount.compareTo(available) <= 0)
            return new BudgetCheckResult(true, requestedAmount, available, BigDecimal.ZERO, "预算校验通过");
        return new BudgetCheckResult(false, requestedAmount, available,
                requestedAmount.subtract(available), "预算余额不足，请申请预算调剂");
    }
}
