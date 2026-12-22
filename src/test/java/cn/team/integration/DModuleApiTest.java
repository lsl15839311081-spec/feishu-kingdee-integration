package cn.team.integration;

import cn.team.integration.business.assets.AssetCard;
import cn.team.integration.business.assets.AssetCardQuery;
import cn.team.integration.business.assets.AssetCardQueryService;
import cn.team.integration.business.assets.AssetCardReader;
import cn.team.integration.business.assets.BudgetBalance;
import cn.team.integration.business.assets.BudgetBalanceCatalog;
import cn.team.integration.business.assets.BudgetBalanceEntry;
import cn.team.integration.business.assets.BudgetBalanceSyncService;
import cn.team.integration.business.assets.BudgetCheckResult;
import cn.team.integration.business.assets.BudgetQuery;
import cn.team.integration.business.assets.BudgetService;
import cn.team.integration.business.assets.FeishuBudgetOptions;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DModuleApiTest {
    private static final BudgetQuery DEPARTMENT_BUDGET =
            new BudgetQuery("ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null);
    private static final BudgetQuery PROJECT_BUDGET =
            new BudgetQuery(null, null, null, null, null, "PRJ001");
    private static final BudgetQuery MISSING_BUDGET =
            new BudgetQuery(null, null, null, null, null, "PRJ999");

    private final BudgetBalance departmentBalance =
            new BudgetBalance(new BigDecimal("5000"), new BigDecimal("1200"), new BigDecimal("800"), "CNY");
    private final BudgetBalance projectBalance =
            new BudgetBalance(new BigDecimal("10000"), new BigDecimal("2000"), BigDecimal.ZERO, "CNY");
    private final List<BudgetBalanceEntry> entries = List.of(
            new BudgetBalanceEntry(DEPARTMENT_BUDGET, departmentBalance),
            new BudgetBalanceEntry(PROJECT_BUDGET, projectBalance));
    private final List<BudgetBalanceEntry> published = new ArrayList<>();
    private final AtomicInteger syncCalls = new AtomicInteger();
    private final BudgetBalanceCatalog catalog = () -> entries;
    private final BudgetService budgetService = new BudgetService(query ->
            entries.stream().filter(entry -> entry.query().equals(query))
                    .map(BudgetBalanceEntry::balance).findFirst());
    private final BudgetBalanceSyncService budgetSync = new BudgetBalanceSyncService(catalog, new FeishuBudgetOptions() {
        @Override
        public void upsertBudgetBalances(List<BudgetBalanceEntry> balances) {
            syncCalls.incrementAndGet();
            published.clear();
            published.addAll(balances);
        }
    });
    private final AssetCardReader cardReader = query -> List.of(
            new AssetCard("F-CARD-001", "BILL-001", "电子设备测试资产", "PC", "IT", "电子设备",
                    "ryhk.test", "DEPT001", "USER001", "办公室", "正常使用", false),
            new AssetCard("F-CARD-002", "BILL-002", "在库未分配资产", "PC", "IT", "电子设备",
                    "ryhk.test", "DEPT002", null, "仓库", "正常使用", true),
            new AssetCard("F-CARD-003", "BILL-003", "其他部门已分配资产", "PRINTER", "IT", "电子设备",
                    "ryhk.test", "DEPT002", "USER002", "办公室", "正常使用", false));
    private final DModuleApi api = new DModuleApi(budgetService, catalog, budgetSync,
            new AssetCardQueryService(cardReader), "mock");

    @Test
    void budgetCatalogViewsUseTheConfiguredReaderAndShowMockState() {
        DModuleApi.BalanceCatalogView result = api.budgetBalances();

        assertThat(result.mock()).isTrue();
        assertThat(result.mode()).isEqualTo("mock");
        assertThat(result.entries()).hasSize(2);
        assertThat(result.entries().getFirst().availableAmount()).isEqualByComparingTo("3000");
        assertThat(result.entries()).extracting(DModuleApi.BalanceView::expenseItemCode)
                .contains("TRAVEL");
        assertThat(result.entries()).extracting(DModuleApi.BalanceView::projectCode).contains("PRJ001");
    }

    @Test
    void budgetQueryAndCheckKeepTheDocumentedRules() {
        var found = api.queryBudget(DEPARTMENT_BUDGET);
        var missing = api.queryBudget(MISSING_BUDGET);

        assertThat(found.get("found")).isEqualTo(true);
        assertThat((BigDecimal) found.get("availableAmount")).isEqualByComparingTo("3000");
        assertThat(missing.get("found")).isEqualTo(false);

        BudgetCheckResult equal = api.checkBudget(new DModuleApi.BudgetCheckRequest(
                "ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null,
                new BigDecimal("3000"), "CNY"));
        BudgetCheckResult shortfall = api.checkBudget(new DModuleApi.BudgetCheckRequest(
                "ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null,
                new BigDecimal("3001"), "CNY"));

        assertThat(equal.allowed()).isTrue();
        assertThat(equal.shortfall()).isEqualByComparingTo("0");
        assertThat(shortfall.allowed()).isFalse();
        assertThat(shortfall.shortfall()).isEqualByComparingTo("1");
        assertThat(shortfall.message()).contains("申请预算调剂");
    }

    @Test
    void visibleAssetsIncludeOwnDepartmentAndUnassignedInStockAssetsOnly() {
        DModuleApi.AssetVisibilityView result = api.visibleAssets(
                new DModuleApi.AssetVisibilityRequest("DEPT001", null, null, null, null));

        assertThat(result.mock()).isTrue();
        assertThat(result.requesterDepartmentCode()).isEqualTo("DEPT001");
        assertThat(result.cards()).extracting(AssetCard::assetCode)
                .containsExactly("F-CARD-001", "F-CARD-002");
        assertThat(result.cards()).extracting(AssetCard::assetCode).doesNotContain("F-CARD-003");
        assertThatThrownBy(() -> api.visibleAssets(
                new DModuleApi.AssetVisibilityRequest(" ", null, null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("requesterDepartmentCode");
    }

    @Test
    void syncPublishesTheCatalogAndReportsItsSize() {
        var result = api.syncBudgets();

        assertThat(result.get("syncedCount")).isEqualTo(2);
        assertThat(result.get("mock")).isEqualTo(true);
        assertThat(syncCalls).hasValue(1);
        assertThat(published).hasSize(2);
    }
}
