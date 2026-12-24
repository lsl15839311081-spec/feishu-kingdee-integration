package cn.team.integration.business.assets;

import cn.team.integration.FoundationMappings;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Read-only scope for the Feishu budget-query entry.
 *
 * <p>A viewer is resolved from the current foundation directory. Department users see only
 * budget rows whose department code equals their foundation department code. A missing
 * identity, department or budget mapping is an explicit empty state and never an all-access
 * fallback. Full access requires an explicit admin allow-list.</p>
 */
@Service
public class BudgetPortalService {
    private final FoundationMappings foundation;
    private final BudgetBalanceCatalog catalog;
    private final BudgetService budgets;
    private final Set<String> adminViewerIds;
    private final boolean demo;
    private final String mode;

    public BudgetPortalService(
            FoundationMappings foundation,
            BudgetBalanceCatalog catalog,
            BudgetService budgets,
            @Value("${integration.budget.portal.admin-viewer-ids:}") String adminViewerIds,
            @Value("${integration.budget.portal.demo:false}") boolean demo,
            @Value("${integration.mode:mock}") String mode) {
        this.foundation = foundation;
        this.catalog = catalog;
        this.budgets = budgets;
        this.adminViewerIds = Arrays.stream(Objects.toString(adminViewerIds, "").split(","))
                .map(String::trim).filter(value -> !value.isEmpty()).collect(Collectors.toUnmodifiableSet());
        this.demo = demo;
        this.mode = mode;
    }

    public record Viewer(boolean resolved, String viewerId, String name, String departmentCode,
                         String departmentName, String organizationCode, String role,
                         boolean allDepartments, String message) {}

    public record IdentityOption(String viewerId, String name, String departmentName) {}

    public record BudgetRow(String organizationCode, String departmentCode, String budgetYear,
                            String period, String expenseItemCode, String projectCode,
                            BigDecimal budgetAmount, BigDecimal occupiedAmount, BigDecimal actualAmount,
                            BigDecimal availableAmount, String currency) {
        static BudgetRow of(BudgetBalanceEntry entry) {
            BudgetQuery query = entry.query();
            BudgetBalance balance = entry.balance();
            return new BudgetRow(query.organizationCode(), query.departmentCode(), query.budgetYear(),
                    query.period(), query.expenseItemCode(), query.projectCode(), balance.budgetAmount(),
                    balance.occupiedAmount(), balance.actualAmount(), balance.availableAmount(), balance.currency());
        }
    }

    public record Home(boolean demo, boolean mock, Viewer viewer, List<IdentityOption> identities,
                       List<BudgetRow> entries, String message) {}

    public static class AccessDenied extends RuntimeException {
        public AccessDenied(String message) {
            super(message);
        }
    }

    public Viewer resolveViewer(String viewerId) throws Exception {
        return resolveViewer(foundation.current().data(), viewerId);
    }

    /** Matches the Feishu OAuth identity (user_id or open_id) to an explicitly mapped directory person. */
    public Optional<String> matchViewerId(String... feishuIds) throws Exception {
        if (feishuIds == null) return Optional.empty();
        Set<String> candidates = Arrays.stream(feishuIds).filter(Objects::nonNull)
                .map(String::trim).filter(value -> !value.isEmpty()).collect(Collectors.toSet());
        if (candidates.isEmpty()) return Optional.empty();
        return foundation.current().data().people().stream().map(FoundationMappings.Person::feishuId)
                .filter(candidates::contains).findFirst();
    }

    public Home home(String viewerId) throws Exception {
        FoundationMappings.Directory directory = foundation.current().data();
        Viewer viewer = resolveViewer(directory, viewerId);
        List<BudgetRow> entries = viewer.resolved() ? scopedEntries(viewer) : List.of();
        List<IdentityOption> identities = demo ? identities(directory) : List.of();
        String message = viewer.message();
        if (viewer.resolved()) {
            if (viewer.allDepartments()) {
                message = "当前为预算管理员，可查看全公司预算。";
            } else if (entries.isEmpty()) {
                message = "已识别您的部门「" + viewer.departmentName()
                        + "」，但暂无可查看的预算余额；可能尚未配置该部门的预算编码或预算数据。";
            } else {
                message = "已识别您的部门「" + viewer.departmentName() + "」，仅显示本部门预算。";
            }
        }
        return new Home(demo, "mock".equalsIgnoreCase(Objects.toString(mode, "").trim()), viewer,
                identities, entries, message);
    }

    private Viewer resolveViewer(FoundationMappings.Directory directory, String viewerId) {
        String id = Objects.toString(viewerId, "").trim();
        if (id.isEmpty())
            return unresolved("", "未能确认当前飞书身份。请从飞书工作台入口打开，或由管理员配置演示身份。");
        FoundationMappings.Person person = directory.people().stream()
                .filter(candidate -> id.equals(candidate.feishuId())).findFirst().orElse(null);
        if (person == null)
            return unresolved(id, "未找到您的飞书用户映射。请联系管理员补充人员和部门数据。");
        FoundationMappings.Department department = directory.departments().stream()
                .filter(candidate -> Objects.equals(candidate.code(), person.departmentCode())).findFirst().orElse(null);
        if (department == null || blank(department.code()))
            return unresolved(id, "已识别用户「" + person.name()
                    + "」，但所属部门或部门编码尚未配置，请联系管理员。");
        String organizationCode = directory.organization() == null ? "" : Objects.toString(directory.organization().kingdeeCode(), "");
        if (blank(organizationCode))
            return unresolved(id, "所属组织信息尚未配置，请联系管理员。");
        boolean admin = adminViewerIds.contains(id);
        return new Viewer(true, id, person.name(), department.code().trim(), department.name(),
                organizationCode.trim(), admin ? "BUDGET_ADMIN" : "DEPARTMENT_USER", admin,
                admin ? "当前为预算管理员，可查看全公司预算。" : "仅可查看所属部门的预算。");
    }

    private static Viewer unresolved(String viewerId, String message) {
        return new Viewer(false, viewerId, "", "", "", "", "", false, message);
    }

    private List<IdentityOption> identities(FoundationMappings.Directory directory) {
        return directory.people().stream().map(person -> {
            FoundationMappings.Department department = directory.departments().stream()
                    .filter(candidate -> Objects.equals(candidate.code(), person.departmentCode()))
                    .findFirst().orElse(null);
            return new IdentityOption(person.feishuId(), person.name(),
                    department == null ? "" : department.name());
        }).toList();
    }

    private List<BudgetRow> scopedEntries(Viewer viewer) {
        List<BudgetBalanceEntry> entries = catalog.list();
        if (entries == null) return List.of();
        return entries.stream()
                .filter(Objects::nonNull)
                .filter(entry -> viewer.allDepartments()
                        || Objects.equals(viewer.departmentCode(), entry.query().departmentCode()))
                .map(BudgetRow::of).toList();
    }

    /** Applies the viewer's department/organization scope to a budget query. */
    public BudgetQuery scopeQuery(Viewer viewer, BudgetQuery query) {
        if (viewer == null || !viewer.resolved())
            throw new AccessDenied(viewer == null || blank(viewer.message())
                    ? "未能确认当前身份，无法查询预算。" : viewer.message());
        if (query == null) throw new IllegalArgumentException("Missing budget query");
        if (viewer.allDepartments()) return normalized(query);

        if (!blank(query.projectCode()))
            throw new AccessDenied("项目预算仅对预算管理员开放；项目负责人范围待项目归属数据接入后开放。");
        if (!blank(query.departmentCode()) && !viewer.departmentCode().equals(query.departmentCode().trim()))
            throw new AccessDenied("只能查询您所属部门的预算，不能查看其他部门。");
        // The organization dimension has no verified budget-to-foundation mapping yet.
        // The department is the enforced scope; do not invent an organization mapping here.
        return new BudgetQuery(blankToNull(query.organizationCode()), viewer.departmentCode(),
                blankToNull(query.budgetYear()), blankToNull(query.period()),
                blankToNull(query.expenseItemCode()), null);
    }

    public Optional<BudgetBalance> findScoped(Viewer viewer, BudgetQuery query) {
        return budgets.find(scopeQuery(viewer, query));
    }

    public BudgetCheckResult checkScoped(Viewer viewer, BudgetQuery query, BigDecimal amount, String currency) {
        return budgets.check(scopeQuery(viewer, query), amount, currency);
    }

    private static BudgetQuery normalized(BudgetQuery query) {
        return new BudgetQuery(blankToNull(query.organizationCode()), blankToNull(query.departmentCode()),
                blankToNull(query.budgetYear()), blankToNull(query.period()),
                blankToNull(query.expenseItemCode()), blankToNull(query.projectCode()));
    }

    private static String blankToNull(String value) {
        return blank(value) ? null : value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
