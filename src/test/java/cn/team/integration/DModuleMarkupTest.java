package cn.team.integration;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DModuleMarkupTest {
    @Test
    void everyDModulePanelDeclaresTheTabItBelongsTo() throws Exception {
        String html;
        try (var stream = getClass().getResourceAsStream("/static/delivery.html")) {
            assertThat(stream).isNotNull();
            html = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(html).contains(
                "<section class=\"panel records d-module-panel\" data-view=\"ASSET\" hidden>",
                "<details class=\"technical-details\" data-view=\"ASSET\" hidden open>",
                "<section class=\"panel records d-module-panel\" data-view=\"BUDGET\" hidden>");

        Matcher dPanels = Pattern.compile(
                "<(?:section|details) class=\"[^\"]*(?:d-module-panel|technical-details)\"[^>]*>")
                .matcher(html);
        int budgetPanels = 0;
        while (dPanels.find()) {
            String tag = dPanels.group();
            if (tag.contains("data-view=\"BUDGET\"")) budgetPanels++;
            if (tag.contains("d-module-panel") || tag.contains("technical-details")) {
                assertThat(tag).as("D panel must declare data-view: %s", tag)
                        .contains("data-view=\"");
            }
        }
        assertThat(budgetPanels).isEqualTo(2);
        assertThat(html).contains("id=\"d-asset-visible-dept\"", "id=\"d-budget-check\"");
    }

    @Test
    void assetValidationPanelIsRemovedAndCommonRecordsShowApplicationType() throws Exception {
        String html;
        try (var stream = getClass().getResourceAsStream("/static/delivery.html")) {
            assertThat(stream).isNotNull();
            html = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String js;
        try (var stream = getClass().getResourceAsStream("/static/delivery.js")) {
            assertThat(stream).isNotNull();
            js = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(html)
                .doesNotContain("D 模块 · 固定资产审批字段校验", "id=\"d-asset-approvals-load\"", "id=\"d-asset-approvals-body\"")
                .contains("id=\"d-asset-cards-refresh\"", "<th>审批名称</th><th>申请类型</th><th>申请人</th><th>所属部门</th>");
        assertThat(js)
                .doesNotContain("loadDAssetApprovals", "d-asset-approvals")
                .contains("td(row, x.application_type || \"—\");", "appendApprovalIdentity(row,x.instance_id);", "colSpan = 8");
    }

    @Test
    void standaloneBudgetPortalIsScopedAndClearlyLabeledAsDemo() throws Exception {
        String html;
        try (var stream = getClass().getResourceAsStream("/static/budget-query.html")) {
            assertThat(stream).isNotNull();
            html = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String js;
        try (var stream = getClass().getResourceAsStream("/static/budget-query.js")) {
            assertThat(stream).isNotNull();
            js = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String management;
        try (var stream = getClass().getResourceAsStream("/static/delivery.html")) {
            assertThat(stream).isNotNull();
            management = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(html)
                .contains("<title>茹翼航空 · 预算查询</title>", "id=\"bq-demo-note\"", "id=\"bq-mock-note\"")
                .contains("当前使用演示身份", "Mock 模拟数据");
        assertThat(js)
                .contains("/api/delivery/d/budget-portal/home", "/api/delivery/d/budget-portal/query",
                        "/api/delivery/d/budget-portal/check")
                .doesNotContain("/api/delivery/d/budget/balances", "/api/delivery/d/budget/query");
        assertThat(management).contains("id=\"budget-query-entry\"", "href=\"/budget-query.html\"", "target=\"_blank\"");
    }
}
