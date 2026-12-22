package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Read-only Kingdee asset-card lookup for the delivery platform.
 *
 * <p>The endpoint and organization code come from the verified test-account
 * contract: POST /kapi/v2/fa/fa_asset_card/getList with
 * data.org_number=ryhk.test. The shared transport authenticates on the test
 * machine; credentials never reach the browser.</p>
 */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class RealAssetCardLookup {
    static final String GET_LIST_PATH = "/v2/fa/fa_asset_card/getList";

    private static final List<String> CARD_FIELDS = List.of(
            "id", "number", "billno", "assetname", "assetamount", "billstatus", "org_name",
            "org_number", "assetcat_number", "assetcat_name", "storeplace_number",
            "storeplace_name", "usedept_number", "usedept_name", "useuser_number",
            "useuser_name", "usestatus_number", "use_status", "assetqty", "quantity", "model");

    private final EnterpriseApiClient api;
    private final ObjectMapper json;

    RealAssetCardLookup(EnterpriseApiClient api, ObjectMapper json) {
        this.api = api;
        this.json = json;
    }

    Map<String,Object> list(String organizationCode, String keyword) throws Exception {
        if (organizationCode == null || organizationCode.isBlank())
            throw new IllegalArgumentException("Missing organization code");
        String org = organizationCode.trim();
        if (!org.matches("[A-Za-z0-9_.-]+"))
            throw new IllegalArgumentException("Invalid organization code");
        Map<String,Object> request = new LinkedHashMap<>();
        request.put("pageNo", 1);
        request.put("pageSize", 100);
        request.put("data", Map.of("org_number", org));
        JsonNode response = api.queryKingdee(GET_LIST_PATH, request);
        return view(response, org, keyword);
    }

    static Map<String,Object> view(JsonNode response, String organizationCode, String keyword) {
        if (response == null) throw new IllegalStateException("Missing Kingdee response");
        JsonNode data = response.path("data");
        JsonNode rows = data.path("rows");
        if (!rows.isArray() && data.isArray()) rows = data;
        if (!rows.isArray()) rows = data.path("list");
        if (!rows.isArray())
            throw new IllegalStateException("Kingdee asset card response has no row array");

        List<Map<String,Object>> cards = new ArrayList<>();
        String needle = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        for (JsonNode row : rows) {
            Map<String,Object> card = new LinkedHashMap<>();
            for (String field : CARD_FIELDS) {
                JsonNode value = row.get(field);
                if (value == null || value.isNull() || value.isMissingNode()) continue;
                card.put(field, value.isValueNode() ? jsonScalar(value) : value.toString());
            }
            if (!needle.isEmpty() && card.values().stream()
                    .noneMatch(value -> String.valueOf(value).toLowerCase(Locale.ROOT).contains(needle)))
                continue;
            cards.add(card);
        }
        long total = data.path("totalCount").isNumber()
                ? data.path("totalCount").asLong()
                : rows.size();
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("organizationCode", organizationCode);
        result.put("totalCount", total);
        result.put("returnedCount", cards.size());
        result.put("cards", cards);
        result.put("mock", false);
        result.put("fetchedAt", Instant.now().toString());
        return result;
    }

    private static Object jsonScalar(JsonNode value) {
        if (value.isNumber()) return value.numberValue();
        if (value.isBoolean()) return value.booleanValue();
        return value.asText();
    }
}
