package cn.team.integration.business.assets;

import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BudgetServiceTest {
    private static final BudgetQuery PROJECT = new BudgetQuery(null, null, null, null, null, "PRJ001");

    private final BudgetService service = new BudgetService(query ->
            query.equals(PROJECT)
                    ? Optional.of(new BudgetBalance(new BigDecimal("10000"), new BigDecimal("2000"),
                            BigDecimal.ZERO, "CNY"))
                    : Optional.empty());

    @Test
    void allowsAmountWithinAvailableBalance() {
        BudgetCheckResult result = service.check(PROJECT, new BigDecimal("5000"), "CNY");

        assertThat(result.allowed()).isTrue();
        assertThat(result.requestedAmount()).isEqualByComparingTo("5000");
        assertThat(result.availableAmount()).isEqualByComparingTo("8000");
        assertThat(result.shortfall()).isEqualByComparingTo("0");
        assertThat(result.message()).isEqualTo("预算校验通过");
    }

    @Test
    void allowsAmountEqualToAvailableBalance() {
        BudgetCheckResult result = service.check(PROJECT, new BigDecimal("8000"), null);
        assertThat(result.allowed()).isTrue();
    }

    @Test
    void reportsShortfallWhenBalanceIsInsufficient() {
        BudgetCheckResult result = service.check(PROJECT, new BigDecimal("8500"), "CNY");

        assertThat(result.allowed()).isFalse();
        assertThat(result.availableAmount()).isEqualByComparingTo("8000");
        assertThat(result.shortfall()).isEqualByComparingTo("500");
        assertThat(result.message()).contains("申请预算调剂");
    }

    @Test
    void blocksWhenNoBudgetBalanceIsFound() {
        BudgetCheckResult result = service.check(
                new BudgetQuery(null, null, null, null, null, "PRJ999"), BigDecimal.TEN, "CNY");

        assertThat(result.allowed()).isFalse();
        assertThat(result.availableAmount()).isNull();
        assertThat(result.shortfall()).isNull();
        assertThat(result.message()).contains("未找到");
    }

    @Test
    void blocksCurrencyMismatch() {
        BudgetCheckResult result = service.check(PROJECT, BigDecimal.TEN, "USD");

        assertThat(result.allowed()).isFalse();
        assertThat(result.message()).contains("币种");
    }

    @Test
    void parsesBudgetApprovalFields() {
        Approval approval = budget(Map.of(
                "projectCode", "PRJ001",
                "requestedAmount", 5000,
                "currency", "CNY"));
        assertThat(service.check(approval).allowed()).isTrue();
    }

    @Test
    void rejectsInvalidBudgetInput() {
        assertThatThrownBy(() -> service.check(new Approval("FS-EXPENSE-001", Business.EXPENSE,
                ApprovalStatus.APPROVED, "USER001", Map.of("projectCode", "PRJ001"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.check(budget(Map.of("requestedAmount", 5000))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.check(budget(Map.of("projectCode", "PRJ001"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.check(PROJECT, BigDecimal.ZERO, "CNY"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.check(PROJECT, new BigDecimal("-1"), "CNY"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mockReaderProvidesDocumentedBalances() {
        MockBudgetBalanceReader reader = new MockBudgetBalanceReader();

        assertThat(reader.find(PROJECT)).get()
                .extracting(BudgetBalance::availableAmount)
                .isEqualTo(new BigDecimal("8000"));
        BudgetQuery insufficient = new BudgetQuery(null, null, null, null, null, "PRJ002");
        assertThat(reader.find(insufficient)).get()
                .extracting(BudgetBalance::availableAmount)
                .isEqualTo(new BigDecimal("1000"));
    }

    @Test
    void mockReaderSupportsDepartmentAndExpenseItemDimensions() {
        BudgetService mockService = new BudgetService(new MockBudgetBalanceReader());
        BudgetQuery query = new BudgetQuery("ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null);

        assertThat(mockService.find(query)).get()
                .extracting(BudgetBalance::availableAmount)
                .isEqualTo(new BigDecimal("3000"));
        assertThat(mockService.check(query, new BigDecimal("3000"), "CNY").allowed()).isTrue();

        BudgetCheckResult insufficient = mockService.check(query, new BigDecimal("3001"), "CNY");
        assertThat(insufficient.allowed()).isFalse();
        assertThat(insufficient.shortfall()).isEqualByComparingTo("1");
        assertThat(insufficient.message()).contains("申请预算调剂");
    }

    private static Approval budget(Map<String,Object> fields) {
        return new Approval("FS-BUDGET-001", Business.BUDGET, ApprovalStatus.APPROVED, "USER001", fields);
    }
}
