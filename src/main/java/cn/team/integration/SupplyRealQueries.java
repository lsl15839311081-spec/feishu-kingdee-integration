package cn.team.integration;

import cn.team.integration.business.supply.RealSupplyQueryAdapter;
import cn.team.integration.business.supply.KingdeeAvailableInventory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@Service
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class SupplyRealQueries {
    private final EnterpriseApiClient api;
    private final ObjectMapper json;
    private final RealSupplyQueryAdapter adapter;
    SupplyRealQueries(EnterpriseApiClient api, ObjectMapper json) {
        this.api=api; this.json=json; this.adapter=new RealSupplyQueryAdapter(api);
    }
    private RealSupplyQueryAdapter.Contract contract(String kind) throws Exception {
        JsonNode node=api.config("supply-query-contracts.json").path(kind);
        if (!node.path("verified").asBoolean(false)) throw new IllegalArgumentException("需配置已核对的真实查询契约: "+kind);
        var contract=json.treeToValue(node.path("contract"), RealSupplyQueryAdapter.Contract.class);
        if (contract.responseFields().isEmpty()) throw new IllegalArgumentException("需配置真实查询返回的组织/仓库/物料/单位等核对字段");
        if ("available".equals(kind) && !"AVAILABLE_QUANTITY".equals(node.path("basis").asText()))
            throw new IllegalArgumentException("库存接口需确认口径为可用量");
        return contract;
    }
    RealSupplyQueryAdapter.Price price(RealSupplyQueryAdapter.PriceQuery query) throws Exception {
        return adapter.price(contract("price"),query);
    }
    java.math.BigDecimal purchasePrice(String organization,String material,String unit,String date,String taxBasis) throws Exception {
        JsonNode definition=api.config("supply-query-contracts.json").path("price");
        if (!taxBasis.equals(definition.path("taxBasis").asText()))
            throw new IllegalArgumentException("真实价格接口与采购金额含税口径不一致");
        return price(new RealSupplyQueryAdapter.PriceQuery(organization,material,unit,"CNY",date)).unitPrice();
    }
    Map<String,Object> available(RealSupplyQueryAdapter.StockQuery query) throws Exception {
        var stock=new KingdeeAvailableInventory(api).available(query);
        return Map.of("availableQuantity",stock.availableQuantity(),"context",stock.context(),"basis",stock.basis(),
                "source",stock.source(),"queriedAt",Instant.now().toString());
    }
}

/** Same delivery API boundary as the existing catalog. No simulated price or stock fallback. */
@RestController
@RequestMapping("/api/delivery/c")
@ConditionalOnProperty(name="integration.real-test.enabled", havingValue="true")
class SupplyQueryApi {
    private final SupplyRealQueries queries;
    SupplyQueryApi(SupplyRealQueries queries) { this.queries=queries; }
    @PostMapping("/available") Map<String,Object> available(@RequestBody RealSupplyQueryAdapter.StockQuery query) throws Exception {
        return queries.available(query);
    }
    @PostMapping("/price") RealSupplyQueryAdapter.Price price(@RequestBody RealSupplyQueryAdapter.PriceQuery query) throws Exception {
        return queries.price(query);
    }
}
