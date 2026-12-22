package cn.team.integration;

import cn.team.integration.business.assets.AssetCard;
import cn.team.integration.business.assets.AssetCardQuery;
import cn.team.integration.business.assets.AssetCardQueryService;
import cn.team.integration.business.assets.BudgetBalance;
import cn.team.integration.business.assets.BudgetBalanceCatalog;
import cn.team.integration.business.assets.BudgetBalanceEntry;
import cn.team.integration.business.assets.BudgetBalanceSyncService;
import cn.team.integration.business.assets.BudgetCheckResult;
import cn.team.integration.business.assets.BudgetQuery;
import cn.team.integration.business.assets.BudgetService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * D module's read/check surface on the delivery platform.
 *
 * <p>The budget endpoints deliberately use the configured
 * {@link BudgetBalanceCatalog} and {@link BudgetService} beans. When the
 * platform runs with the default mock reader, the returned mock flag tells
 * the UI (and callers) that these are demonstration balances, not Kingdee
 * figures. Replacing the reader with a real adapter needs no controller or
 * browser change.</p>
 */
@RestController
@RequestMapping("/api/delivery/d")
class DModuleApi {
    private final BudgetService budgets;
    private final BudgetBalanceCatalog catalog;
    private final BudgetBalanceSyncService budgetSync;
    private final AssetCardQueryService assetCards;
    private final String mode;

    DModuleApi(BudgetService budgets, BudgetBalanceCatalog catalog,
               BudgetBalanceSyncService budgetSync, AssetCardQueryService assetCards,
               @Value("${integration.mode:mock}") String mode) {
        this.budgets = budgets;
        this.catalog = catalog;
        this.budgetSync = budgetSync;
        this.assetCards = assetCards;
        this.mode = mode;
    }

    record BalanceView(
            String organizationCode, String departmentCode, String budgetYear, String period,
            String expenseItemCode, String projectCode, BigDecimal budgetAmount,
            BigDecimal occupiedAmount, BigDecimal actualAmount, BigDecimal availableAmount,
            String currency) {}

    record BalanceCatalogView(boolean mock, String mode, List<BalanceView> entries) {}

    record BudgetCheckRequest(
            String organizationCode, String departmentCode, String budgetYear, String period,
            String expenseItemCode, String projectCode, BigDecimal requestedAmount,
            String currency) {}

    record AssetVisibilityRequest(
            String requesterDepartmentCode, String keyword, String assetCategoryCode,
            String organizationCode, String useStatus) {}

    record AssetVisibilityView(boolean mock, String requesterDepartmentCode, List<AssetCard> cards) {}

    @GetMapping("/budget/balances")
    BalanceCatalogView budgetBalances() {
        List<BudgetBalanceEntry> entries = catalog.list();
        List<BalanceView> views = new ArrayList<>();
        if (entries != null) {
            for (BudgetBalanceEntry entry : entries) {
                BudgetBalance balance = entry.balance();
                BudgetQuery query = entry.query();
                views.add(new BalanceView(
                        query.organizationCode(), query.departmentCode(), query.budgetYear(),
                        query.period(), query.expenseItemCode(), query.projectCode(),
                        balance.budgetAmount(), balance.occupiedAmount(), balance.actualAmount(),
                        balance.availableAmount(), balance.currency()));
            }
        }
        return new BalanceCatalogView(isMock(), mode, List.copyOf(views));
    }

    @PostMapping("/budget/query")
    Map<String,Object> queryBudget(@RequestBody BudgetQuery query) {
        if (query == null) throw new IllegalArgumentException("Missing budget query");
        Optional<BudgetBalance> found = budgets.find(query);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("found", found.isPresent());
        found.ifPresent(balance -> {
            result.put("budgetAmount", balance.budgetAmount());
            result.put("occupiedAmount", balance.occupiedAmount());
            result.put("actualAmount", balance.actualAmount());
            result.put("availableAmount", balance.availableAmount());
            result.put("currency", balance.currency());
        });
        return result;
    }

    @PostMapping("/budget/check")
    BudgetCheckResult checkBudget(@RequestBody BudgetCheckRequest request) {
        if (request == null) throw new IllegalArgumentException("Missing budget check request");
        return budgets.check(new BudgetQuery(
                request.organizationCode(), request.departmentCode(), request.budgetYear(),
                request.period(), request.expenseItemCode(), request.projectCode()),
                request.requestedAmount(), request.currency());
    }

    @PostMapping("/budget/sync")
    Map<String,Object> syncBudgets() {
        var result = budgetSync.sync();
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("syncedCount", result.syncedCount());
        response.put("syncedAt", result.syncedAt());
        response.put("mock", isMock());
        response.put("target", isMock()
                ? "飞书预算余额选项（Mock，内存写入）"
                : "飞书预算余额选项");
        return response;
    }

    @PostMapping("/assets/visible")
    AssetVisibilityView visibleAssets(@RequestBody AssetVisibilityRequest request) {
        if (request == null) throw new IllegalArgumentException("Missing asset card query");
        String department = request.requesterDepartmentCode();
        if (department == null || department.isBlank())
            throw new IllegalArgumentException("Missing requesterDepartmentCode");
        List<AssetCard> cards = assetCards.findVisible(
                new AssetCardQuery(null, request.keyword(), request.assetCategoryCode(),
                        request.organizationCode(), request.useStatus()),
                department.trim());
        return new AssetVisibilityView(isMock(), department.trim(), cards);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of(
                "code", "INVALID_INPUT",
                "message", error.getMessage() == null ? "Invalid input" : error.getMessage()));
    }

    private boolean isMock() {
        return "mock".equalsIgnoreCase(mode == null ? "" : mode.trim());
    }
}
