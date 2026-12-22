package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RealAssetCardLookupTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void requestsTheVerifiedOrgScopedListAndFiltersKeywordWithoutChangingTotal() throws Exception {
        String body = """
                {"status":true,"data":{"totalCount":2,"rows":[
                  {"id":"A1","number":"ryhk.tes0DZSB_000007","billno":"ryhk.tes0DZSB_000007",
                   "assetname":"飞书金蝶联调测试资产","assetamount":1.0,"billstatus":"C",
                   "org_name":"广东茹翼航空科技有限责任公司"},
                  {"id":"A2","number":"ryhk.tes0DZSB_000008","billno":"ryhk.tes0DZSB_000008",
                   "assetname":"另一张测试资产","assetamount":2.0,"billstatus":"C",
                   "org_name":"广东茹翼航空科技有限责任公司"}
                ]}}
                """;
        JsonNode response = json.readTree(body);
        EnterpriseApiClient client = mock(EnterpriseApiClient.class);
        when(client.queryKingdee(eq(RealAssetCardLookup.GET_LIST_PATH), any())).thenReturn(response);
        RealAssetCardLookup lookup = new RealAssetCardLookup(client, json);

        Map<String,Object> all = lookup.list("ryhk.test", "");
        Map<String,Object> filtered = lookup.list("ryhk.test", "联调测试");

        verify(client, times(2)).queryKingdee(eq(RealAssetCardLookup.GET_LIST_PATH),
                eq(Map.of("pageNo", 1, "pageSize", 100,
                        "data", Map.of("org_number", "ryhk.test"))));
        assertThat(all.get("totalCount")).isEqualTo(2L);
        assertThat(all.get("returnedCount")).isEqualTo(2);
        assertThat(all.get("mock")).isEqualTo(false);
        assertThat((java.util.List<?>) all.get("cards")).hasSize(2);
        assertThat(filtered.get("totalCount")).isEqualTo(2L);
        assertThat(filtered.get("returnedCount")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        Map<String,Object> card = ((java.util.List<Map<String,Object>>) filtered.get("cards")).getFirst();
        assertThat(card).containsEntry("number", "ryhk.tes0DZSB_000007")
                .containsEntry("assetname", "飞书金蝶联调测试资产")
                .containsEntry("billstatus", "C")
                .containsEntry("assetamount", 1.0);
    }

    @Test
    void rejectsMalformedResponseAndInvalidOrganization() throws Exception {
        EnterpriseApiClient client = mock(EnterpriseApiClient.class);
        RealAssetCardLookup lookup = new RealAssetCardLookup(client, json);

        assertThatThrownBy(() -> lookup.list(" ", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("organization");
        assertThatThrownBy(() -> RealAssetCardLookup.view(
                json.readTree("{\"status\":true,\"data\":{}}"), "ryhk.test", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("row array");
    }
}
