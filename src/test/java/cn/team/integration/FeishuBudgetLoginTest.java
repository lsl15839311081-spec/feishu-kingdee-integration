package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeishuBudgetLoginTest {
    private HttpServer server;
    private String base;
    private final AtomicReference<String> tokenAuth = new AtomicReference<>();
    private final AtomicReference<String> tokenRequestBody = new AtomicReference<>();
    private final AtomicReference<String> infoAuth = new AtomicReference<>();
    private final AtomicReference<String> appTokenRequestBody = new AtomicReference<>();
    private volatile boolean failUserInfo = false;

    @BeforeEach
    void startFakeFeishu() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/open-apis/auth/v3/app_access_token/internal", exchange -> {
            appTokenRequestBody.set(body(exchange));
            respond(exchange, 200, "{\"code\":0,\"app_access_token\":\"app-token-1\"}");
        });
        server.createContext("/open-apis/authen/v1/oidc/access_token", exchange -> {
            tokenAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            tokenRequestBody.set(body(exchange));
            respond(exchange, 200, "{\"code\":0,\"data\":{\"access_token\":\"user-token-1\"}}");
        });
        server.createContext("/open-apis/authen/v1/user_info", exchange -> {
            infoAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if (failUserInfo) respond(exchange, 200, "{\"code\":99991663,\"msg\":\"user_info denied\"}");
            else respond(exchange, 200, "{\"code\":0,\"data\":{\"user_id\":\"u-1\",\"open_id\":\"ou-1\",\"name\":\"Tester\"}}");
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopFakeFeishu() {
        server.stop(0);
    }

    private static String body(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private FeishuBudgetLogin login() {
        return new FeishuBudgetLogin(new ObjectMapper(), "cli-test", "secret-test",
                "https://example.test/api/delivery/d/budget-portal/oauth/callback",
                "https://accounts.feishu.cn", base, "", true);
    }

    @Test
    void authorizesAndExchangesCodeForUserIdentity() throws Exception {
        String url = login().authorizeUrl("state-123");
        assertThat(url).startsWith("https://accounts.feishu.cn/open-apis/authen/v1/authorize?")
                .contains("client_id=cli-test")
                .contains("redirect_uri=https%3A%2F%2Fexample.test%2Fapi%2Fdelivery%2Fd%2Fbudget-portal%2Foauth%2Fcallback")
                .contains("state=state-123");

        FeishuBudgetLogin.Identity identity = login().exchange("code-123");
        assertThat(identity.userId()).isEqualTo("u-1");
        assertThat(identity.openId()).isEqualTo("ou-1");
        assertThat(identity.name()).isEqualTo("Tester");
        assertThat(appTokenRequestBody.get()).contains("\"app_id\":\"cli-test\"", "\"app_secret\":\"secret-test\"");
        assertThat(tokenAuth.get()).isEqualTo("Bearer app-token-1");
        assertThat(tokenRequestBody.get()).contains("\"grant_type\":\"authorization_code\"", "\"code\":\"code-123\"");
        assertThat(infoAuth.get()).isEqualTo("Bearer user-token-1");
    }

    @Test
    void nonZeroFeishuErrorIsNotTreatedAsLoginSuccess() {
        failUserInfo = true;
        assertThatThrownBy(() -> login().exchange("code-123"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("读取飞书当前用户信息失败")
                .hasMessageContaining("user_info denied");
    }

    @Test
    void missingCodeIsRejectedBeforeAnyNetworkCall() {
        assertThatThrownBy(() -> login().exchange(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Missing Feishu OAuth code");
    }
}
