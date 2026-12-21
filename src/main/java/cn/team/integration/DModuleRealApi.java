package cn.team.integration;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * D module endpoints backed by the real Kingdee test account. Only loaded when
 * the authenticated real-test transport is configured; the browser never
 * receives credentials.
 */
@RestController
@RequestMapping("/api/delivery/d")
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class DModuleRealApi {
    private final RealAssetCardLookup cards;
    private final String defaultOrganization;

    DModuleRealApi(RealAssetCardLookup cards,
                   @Value("${integration.real-test.asset-org:ryhk.test}") String defaultOrganization) {
        this.cards = cards;
        this.defaultOrganization = defaultOrganization;
    }

    @GetMapping("/assets/cards")
    Map<String,Object> assetCards(@RequestParam(required=false) String orgNumber,
                                  @RequestParam(required=false) String keyword) throws Exception {
        String org = orgNumber == null || orgNumber.isBlank() ? defaultOrganization : orgNumber.trim();
        return cards.list(org, keyword);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of(
                "code", "INVALID_INPUT",
                "message", error.getMessage() == null ? "Invalid input" : error.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String,String>> unavailable(Exception error) {
        LoggerFactory.getLogger(DModuleRealApi.class).warn(
                "Real asset card lookup failed: {}", error.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "code", "ASSET_CARD_QUERY_FAILED",
                "message", "金蝶资产卡片查询未成功，请稍后重试或查看服务状态"));
    }
}
