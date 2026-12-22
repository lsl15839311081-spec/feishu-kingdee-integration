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
    void onlyRequisitionPreviewCanClaimFieldValidation() throws Exception {
        String js;
        try (var stream = getClass().getResourceAsStream("/static/delivery.js")) {
            assertThat(stream).isNotNull();
            js = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(js)
                .contains("d.stage===\"AWAITING_ERP\"&&d.action===\"REQUISITION\"")
                .contains("if(d.stage===\"AWAITING_ERP\"&&d.action!==\"REQUISITION\"&&d.reason)stage=d.reason;")
                .doesNotContain("d.stage===\"AWAITING_ERP\"?\"字段验证通过\"");
    }
}
