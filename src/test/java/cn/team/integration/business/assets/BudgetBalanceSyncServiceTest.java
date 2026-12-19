package cn.team.integration.business.assets;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BudgetBalanceSyncServiceTest {
    private static final BudgetQuery DEPARTMENT_BUDGET =
            new BudgetQuery("ORG001", "DEPT001", "2026", "2026-12", "TRAVEL", null);

    @Test
    void publishesMockBalancesToFeishuOptions() {
        MockFeishuBudgetOptions publisher = new MockFeishuBudgetOptions();
        BudgetBalanceSyncService service =
                new BudgetBalanceSyncService(new MockBudgetBalanceReader(), publisher);

        BudgetSyncResult first = service.sync();

        assertThat(first.syncedCount()).isEqualTo(3);
        assertThat(first.syncedAt()).isNotNull();
        assertThat(publisher.published()).hasSize(3);
        assertThat(publisher.published()).filteredOn(entry -> entry.query().equals(DEPARTMENT_BUDGET))
                .singleElement()
                .satisfies(entry -> assertThat(entry.availableAmount()).isEqualByComparingTo("3000"));

        BudgetSyncResult second = service.sync();
        assertThat(second.syncedCount()).isEqualTo(3);
        assertThat(publisher.published()).hasSize(3);
    }

    @Test
    void publishesEmptyCatalogWithoutError() {
        MockFeishuBudgetOptions publisher = new MockFeishuBudgetOptions();
        BudgetBalanceSyncService service = new BudgetBalanceSyncService(List::of, publisher);

        assertThat(service.sync().syncedCount()).isZero();
        assertThat(publisher.published()).isEmpty();
    }
}
