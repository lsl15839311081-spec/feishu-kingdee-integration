package cn.team.integration;

import cn.team.integration.business.assets.BudgetBalance;
import cn.team.integration.business.assets.BudgetCheckResult;
import cn.team.integration.business.assets.BudgetPortalService;
import cn.team.integration.business.assets.BudgetQuery;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Scoped, read-only budget-query surface for the Feishu budget-query entry. */
@RestController
@RequestMapping("/api/delivery/d/budget-portal")
class BudgetPortalApi {
    private final BudgetPortalService portal;

    BudgetPortalApi(BudgetPortalService portal) {
        this.portal = portal;
    }

    record BudgetPortalRequest(String viewerId, String organizationCode, String departmentCode,
                               String budgetYear, String period, String expenseItemCode, String projectCode) {
        BudgetQuery query() {
            return new BudgetQuery(organizationCode, departmentCode, budgetYear, period, expenseItemCode, projectCode);
        }
    }

    record BudgetPortalCheckRequest(String viewerId, String organizationCode, String departmentCode,
                                    String budgetYear, String period, String expenseItemCode, String projectCode,
                                    BigDecimal requestedAmount, String currency) {
        BudgetQuery query() {
            return new BudgetQuery(organizationCode, departmentCode, budgetYear, period, expenseItemCode, projectCode);
        }
    }

    @GetMapping("/home")
    BudgetPortalService.Home home(@RequestParam(required = false) String viewerId) throws Exception {
        return portal.home(viewerId);
    }

    @PostMapping("/query")
    Map<String, Object> query(@RequestBody BudgetPortalRequest request) throws Exception {
        if (request == null) throw new IllegalArgumentException("Missing budget portal query");
        Optional<BudgetBalance> found = portal.findScoped(portal.resolveViewer(request.viewerId()), request.query());
        Map<String, Object> result = new LinkedHashMap<>();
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

    @PostMapping("/check")
    BudgetCheckResult check(@RequestBody BudgetPortalCheckRequest request) throws Exception {
        if (request == null) throw new IllegalArgumentException("Missing budget portal check request");
        return portal.checkScoped(portal.resolveViewer(request.viewerId()), request.query(),
                request.requestedAmount(), request.currency());
    }

    @ExceptionHandler(BudgetPortalService.AccessDenied.class)
    ResponseEntity<Map<String, String>> denied(BudgetPortalService.AccessDenied error) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("code", "BUDGET_SCOPE_DENIED",
                        "message", error.getMessage() == null ? "预算查询范围不允许" : error.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT",
                "message", error.getMessage() == null ? "Invalid input" : error.getMessage()));
    }
}
