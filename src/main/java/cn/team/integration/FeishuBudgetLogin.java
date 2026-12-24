package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Minimal Feishu web-app OAuth code exchange for the budget query portal. */
@Service
@ConditionalOnProperty(name = "integration.budget.portal.feishu-login.enabled", havingValue = "true")
public class FeishuBudgetLogin {
    public record Identity(String userId, String openId, String name) {}

    private final ObjectMapper json;
    private final String appId;
    private final String appSecret;
    private final String redirectUri;
    private final String authorizeBase;
    private final String apiBase;
    private final String scope;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    @Autowired
    public FeishuBudgetLogin(ObjectMapper json,
                             @Value("${integration.budget.portal.feishu-login.app-id}") String appId,
                             @Value("${integration.budget.portal.feishu-login.app-secret-file}") String secretFile,
                             @Value("${integration.budget.portal.feishu-login.redirect-uri}") String redirectUri,
                             @Value("${integration.budget.portal.feishu-login.authorize-base:https://accounts.feishu.cn}") String authorizeBase,
                             @Value("${integration.budget.portal.feishu-login.api-base:https://open.feishu.cn}") String apiBase,
                             @Value("${integration.budget.portal.feishu-login.scope:}") String scope) throws IOException {
        this(json, appId, Files.readString(Path.of(secretFile), StandardCharsets.UTF_8).trim(), redirectUri,
                authorizeBase, apiBase, scope, true);
    }

    FeishuBudgetLogin(ObjectMapper json, String appId, String appSecret, String redirectUri,
                      String authorizeBase, String apiBase, String scope, boolean secretFileLoaded) {
        this.json = json;
        this.appId = required(appId, "Feishu app id");
        this.appSecret = required(appSecret, "Feishu app secret");
        this.redirectUri = required(redirectUri, "Feishu OAuth redirect URI");
        this.authorizeBase = stripTrailingSlash(authorizeBase);
        this.apiBase = stripTrailingSlash(apiBase);
        this.scope = scope == null ? "" : scope.trim();
    }

    String authorizeUrl(String state) {
        String url = authorizeBase + "/open-apis/authen/v1/authorize?client_id=" + encode(appId)
                + "&redirect_uri=" + encode(redirectUri) + "&state=" + encode(state);
        return scope.isEmpty() ? url : url + "&scope=" + encode(scope);
    }

    Identity exchange(String code) throws Exception {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("Missing Feishu OAuth code");
        JsonNode appToken = post(apiBase + "/open-apis/auth/v3/app_access_token/internal",
                null, Map.of("app_id", appId, "app_secret", appSecret));
        requireSuccess(appToken, "获取飞书 app_access_token");
        String appAccessToken = appToken.path("app_access_token").asText("");
        if (appAccessToken.isBlank()) throw new IllegalStateException("飞书 app_access_token 为空");

        JsonNode token = post(apiBase + "/open-apis/authen/v1/oidc/access_token", appAccessToken,
                Map.of("grant_type", "authorization_code", "code", code));
        requireSuccess(token, "用 code 换取飞书 user_access_token");
        String userAccessToken = token.path("data").path("access_token").asText("");
        if (userAccessToken.isBlank()) throw new IllegalStateException("飞书 user_access_token 为空");

        HttpRequest request = HttpRequest.newBuilder(URI.create(apiBase + "/open-apis/authen/v1/user_info"))
                .timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + userAccessToken)
                .header("Content-Type", "application/json; charset=utf-8").GET().build();
        JsonNode info = send(request);
        requireSuccess(info, "读取飞书当前用户信息");
        JsonNode data = info.path("data");
        String userId = text(data.path("user_id"));
        String openId = text(data.path("open_id"));
        if (userId.isEmpty() && openId.isEmpty()) throw new IllegalStateException("飞书用户信息缺少 user_id/open_id");
        return new Identity(userId, openId, text(data.path("name")));
    }

    private JsonNode post(String url, String bearer, Object body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8));
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        return send(builder.build());
    }

    private JsonNode send(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("飞书登录接口 HTTP " + response.statusCode());
        return json.readTree(response.body());
    }

    private static void requireSuccess(JsonNode response, String action) {
        if (response.path("code").asInt(-1) != 0) {
            String message = response.path("msg").asText(response.path("message").asText(""));
            throw new IllegalStateException(action + "失败" + (message.isBlank() ? "" : "：" + message));
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? "" : node.asText("").trim();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String stripTrailingSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
