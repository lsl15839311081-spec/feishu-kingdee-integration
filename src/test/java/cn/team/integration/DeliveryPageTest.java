package cn.team.integration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryPageTest {
    private String resource(String name) throws IOException {
        try (var stream = getClass().getResourceAsStream("/static/" + name)) {
            assertThat(stream).as(name).isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void deliveryIncludesDirectoryAndBudgetWithoutSimulatorLink() throws IOException {
        assertThat(resource("delivery.html"))
                .contains("data-module=\"FOUNDATION\"", "id=\"foundation-people\"",
                        "id=\"foundation-departments\"", "data-module=\"BUDGET\"",
                        "id=\"d-budget-balances\"", "src=\"/foundation.js", "src=\"/delivery.js")
                .doesNotContain("模拟联调台");
        assertThat(resource("delivery.js")).contains("基础数据管理");
        assertThat(resource("foundation.js")).contains("window.loadFoundation =");
    }
}
