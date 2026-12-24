package cn.team.integration;

import cn.team.integration.business.assets.BudgetBalance;
import cn.team.integration.business.assets.BudgetCheckResult;
import cn.team.integration.business.assets.BudgetPortalService;
import cn.team.integration.business.assets.BudgetQuery;
import java.math.BigDecimal;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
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
    static final String SESSION_VIEWER = "budgetPortal.viewerId";
    static final String SESSION_STATE = "budgetPortal.oauthState";
    private final BudgetPortalService portal;
    private final ObjectProvider<FeishuBudgetLogin> feishuLogin;
    private final boolean loginEnabled;

    BudgetPortalApi(BudgetPortalService portal, ObjectProvider<FeishuBudgetLogin> feishuLogin,
                    @Value("${integration.budget.portal.feishu-login.enabled:false}") boolean loginEnabled) {
        this.portal = portal;
        this.feishuLogin = feishuLogin;
        this.loginEnabled = loginEnabled;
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
    BudgetPortalService.Home home(@RequestParam(required = false) String viewerId,
                                  HttpServletRequest request) throws Exception {
        return portal.home(effectiveViewerId(viewerId, request));
    }

    @PostMapping("/query")
    Map<String, Object> query(@RequestBody BudgetPortalRequest request, HttpServletRequest http) throws Exception {
        if (request == null) throw new IllegalArgumentException("Missing budget portal query");
        Optional<BudgetBalance> found = portal.findScoped(
                portal.resolveViewer(effectiveViewerId(request.viewerId(), http)), request.query());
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
    BudgetCheckResult check(@RequestBody BudgetPortalCheckRequest request, HttpServletRequest http) throws Exception {
        if (request == null) throw new IllegalArgumentException("Missing budget portal check request");
        return portal.checkScoped(portal.resolveViewer(effectiveViewerId(request.viewerId(), http)), request.query(),
                request.requestedAmount(), request.currency());
    }

    @GetMapping("/oauth/login")
    ResponseEntity<Void> oauthLogin(HttpServletRequest request) {
        FeishuBudgetLogin login = requireLogin();
        String state = UUID.randomUUID().toString();
        request.getSession(true).setAttribute(SESSION_STATE, state);
        return seeOther(URI.create(login.authorizeUrl(state)));
    }

    @GetMapping("/oauth/callback")
    ResponseEntity<Void> oauthCallback(@RequestParam(required = false) String code,
                                       @RequestParam(required = false) String state,
                                       HttpServletRequest request) {
        if (!loginEnabled) return loginError("DISABLED");
        HttpSession session = request.getSession(false);
        String expected = session == null ? null : Objects.toString(session.getAttribute(SESSION_STATE), null);
        if (expected == null || state == null || !expected.equals(state)) return loginError("STATE");
        if (code == null || code.isBlank()) return loginError("NO_CODE");
        try {
            FeishuBudgetLogin.Identity identity = feishuLogin.getObject().exchange(code);
            Optional<String> viewerId = portal.matchViewerId(identity.userId(), identity.openId());
            if (viewerId.isEmpty()) return loginError("UNMAPPED");
            session.setAttribute(SESSION_VIEWER, viewerId.get());
            session.removeAttribute(SESSION_STATE);
            return seeOther(URI.create("/budget-query.html"));
        } catch (Exception error) {
            return loginError("FAILED");
        }
    }

    private String effectiveViewerId(String requestedViewerId, HttpServletRequest request) {
        if (!loginEnabled) return requestedViewerId;
        HttpSession session = request.getSession(false);
        return session == null ? null : Objects.toString(session.getAttribute(SESSION_VIEWER), null);
    }

    private FeishuBudgetLogin requireLogin() {
        FeishuBudgetLogin login = feishuLogin.getIfAvailable();
        if (!loginEnabled || login == null)
            throw new IllegalStateException("Feishu budget login is not enabled");
        return login;
    }

    private static ResponseEntity<Void> seeOther(URI location) {
        return ResponseEntity.status(HttpStatus.FOUND).location(location).build();
    }

    private static ResponseEntity<Void> loginError(String code) {
        return seeOther(URI.create("/budget-query.html?loginError=" + code));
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
