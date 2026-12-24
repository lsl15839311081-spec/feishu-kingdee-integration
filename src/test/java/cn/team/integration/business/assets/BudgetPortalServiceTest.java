package cn.team.integration.business.assets;

import cn.team.integration.FoundationMappings;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BudgetPortalServiceTest {
    private static final String ORG = "ORG001";
    private static final String DEPT = "DEPT001";
    private static final String YEAR = "2026";
    private static final String PERIOD = "2026-12";
    private static final String EXPENSE = "TRAVEL";
    private static final BudgetQuery DEPT_QUERY = new BudgetQuery(ORG, DEPT, YEAR, PERIOD, EXPENSE, null);
    private static final BudgetQuery PROJECT_QUERY = new BudgetQuery(null, null, null, null, null, "PRJ001");
    private final List<BudgetBalanceEntry> entries = List.of(
            new BudgetBalanceEntry(DEPT_QUERY,
                    new BudgetBalance(new BigDecimal("5000"), new BigDecimal("1200"), new BigDecimal("800"), "CNY")),
            new BudgetBalanceEntry(PROJECT_QUERY,
                    new BudgetBalance(new BigDecimal("10000"), new BigDecimal("2000"), BigDecimal.ZERO, "CNY")));
    private BudgetPortalService portal;

    private static FoundationMappings.Directory directory() {
        return new FoundationMappings.Directory(FoundationMappings.Mode.VERIFIED,
                new FoundationMappings.Organization("测试公司", "org-fs", ORG),
                List.of(
                        new FoundationMappings.Department("测试部门", DEPT, "dept-fs-1", "Org-00003"),
                        new FoundationMappings.Department("财务部", "DEPT002", "dept-fs-2", "Org-00004")),
                List.of(
                        new FoundationMappings.Person("普通员工", "EMP001", DEPT, "u-dept", "K-EMP-1"),
                        new FoundationMappings.Person("预算管理员", "EMP002", DEPT, "u-admin", "K-EMP-2"),
                        new FoundationMappings.Person("没有部门的员工", "EMP003", "missing", "u-nodept", "K-EMP-3")));
    }

    @BeforeEach
    void setUp() throws Exception {
        var foundation = mock(FoundationMappings.class);
        when(foundation.current()).thenReturn(new FoundationMappings.Snapshot(1, directory()));
        var catalog = mock(BudgetBalanceCatalog.class);
        when(catalog.list()).thenReturn(entries);
        BudgetBalanceReader reader = query -> entries.stream().filter(entry -> entry.query().equals(query))
                .map(BudgetBalanceEntry::balance).findFirst();
        BudgetService budgetService = new BudgetService(reader);
        portal = new BudgetPortalService(foundation, catalog, budgetService, "u-admin", true, "mock");
    }

    @Test
    void departmentUserGetsOnlyOwnDepartmentEntriesByDefault() throws Exception {
        var home = portal.home("u-dept");
        assertThat(home.viewer().resolved()).isTrue();
        assertThat(home.viewer().allDepartments()).isFalse();
        assertThat(home.viewer().departmentCode()).isEqualTo(DEPT);
        assertThat(home.viewer().organizationCode()).isEqualTo(ORG);
        assertThat(home.entries()).singleElement().extracting(BudgetPortalService.BudgetRow::departmentCode)
                .isEqualTo(DEPT);
        assertThat(home.entries()).singleElement().extracting(BudgetPortalService.BudgetRow::projectCode).isNull();
        assertThat(home.entries()).singleElement().extracting(BudgetPortalService.BudgetRow::availableAmount)
                .isEqualTo(new BigDecimal("3000"));
        assertThat(home.message()).contains("仅显示本部门预算");
    }

    @Test
    void configuredAdminGetsFullCatalog() throws Exception {
        var home = portal.home("u-admin");
        assertThat(home.viewer().allDepartments()).isTrue();
        assertThat(home.viewer().role()).isEqualTo("BUDGET_ADMIN");
        assertThat(home.entries()).hasSize(2);
        assertThat(home.message()).contains("全公司预算");
    }

    @Test
    void unknownOrDepartmentlessUserGetsEmptyStateNotAllAccess() throws Exception {
        var unknown = portal.home("u-unknown");
        assertThat(unknown.viewer().resolved()).isFalse();
        assertThat(unknown.entries()).isEmpty();
        assertThat(unknown.message()).contains("未找到您的飞书用户映射");

        var departmentless = portal.home("u-nodept");
        assertThat(departmentless.viewer().resolved()).isFalse();
        assertThat(departmentless.entries()).isEmpty();
        assertThat(departmentless.message()).contains("所属部门或部门编码尚未配置");
    }

    @Test
    void departmentUserCannotQueryAnotherDepartment() throws Exception {
        var viewer = portal.resolveViewer("u-dept");
        assertThatThrownBy(() -> portal.findScoped(viewer,
                new BudgetQuery(null, "DEPT002", null, null, null, null)))
                .isInstanceOf(BudgetPortalService.AccessDenied.class)
                .hasMessageContaining("只能查询您所属部门");
    }

    @Test
    void departmentUserCannotQueryProjectBudgetBeforeOwnershipDataExists() throws Exception {
        var viewer = portal.resolveViewer("u-dept");
        assertThatThrownBy(() -> portal.findScoped(viewer, new BudgetQuery(null, null, null, null, null, "PRJ001")))
                .isInstanceOf(BudgetPortalService.AccessDenied.class)
                .hasMessageContaining("项目预算仅对预算管理员开放");
    }

    @Test
    void departmentQueryIsScopedToViewerDepartmentEvenWhenDepartmentOmitted() throws Exception {
        var viewer = portal.resolveViewer("u-dept");
        var found = portal.findScoped(viewer, new BudgetQuery(ORG, null, YEAR, PERIOD, EXPENSE, null));
        assertThat(found).isPresent();
        assertThat(found.get().availableAmount()).isEqualByComparingTo("3000");
        assertThat(portal.findScoped(viewer,
                new BudgetQuery("OTHER-ORG", null, YEAR, PERIOD, EXPENSE, null))).isEmpty();
    }

    @Test
    void adminCanQueryProjectBudget() throws Exception {
        var viewer = portal.resolveViewer("u-admin");
        assertThat(portal.findScoped(viewer, PROJECT_QUERY)).isPresent();
    }

    @Test
    void amountCheckUsesScopedBalanceAndShowsShortfall() throws Exception {
        var viewer = portal.resolveViewer("u-dept");
        var passed = portal.checkScoped(viewer, DEPT_QUERY, new BigDecimal("3000"), "CNY");
        assertThat(passed.allowed()).isTrue();
        assertThat(passed.shortfall()).isEqualByComparingTo("0");
        var failed = portal.checkScoped(viewer, DEPT_QUERY, new BigDecimal("3001"), "CNY");
        assertThat(failed.allowed()).isFalse();
        assertThat(failed.shortfall()).isEqualByComparingTo("1");
        assertThat(failed.message()).contains("预算余额不足");
    }

    @Test
    void demoIdentitiesExposeOnlyViewerIdsNamesAndDepartments() throws Exception {
        var home = portal.home(null);
        assertThat(home.demo()).isTrue();
        assertThat(home.viewer().resolved()).isFalse();
        assertThat(home.identities()).extracting(BudgetPortalService.IdentityOption::viewerId)
                .containsExactly("u-dept", "u-admin", "u-nodept");
    }

    @Test
    void demoIdentitiesAreHiddenWhenDemoIsDisabled() throws Exception {
        var foundation = mock(FoundationMappings.class);
        when(foundation.current()).thenReturn(new FoundationMappings.Snapshot(1, directory()));
        var catalog = mock(BudgetBalanceCatalog.class);
        when(catalog.list()).thenReturn(entries);
        var disabled = new BudgetPortalService(foundation, catalog, new BudgetService(query -> Optional.empty()),
                "", false, "mock");
        assertThat(disabled.home(null).identities()).isEmpty();
    }

    @Test
    void oauthIdentityMatchesDirectoryByUserIdOrOpenId() throws Exception {
        assertThat(portal.matchViewerId("u-dept")).contains("u-dept");
        assertThat(portal.matchViewerId("ou-not-used", "u-admin")).contains("u-admin");
        assertThat(portal.matchViewerId("someone-else")).isEmpty();
        assertThat(portal.matchViewerId((String[]) null)).isEmpty();
    }
}
