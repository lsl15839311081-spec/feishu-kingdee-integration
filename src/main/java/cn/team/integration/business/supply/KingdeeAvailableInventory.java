package cn.team.integration.business.supply;

import cn.team.integration.EnterpriseApiClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;

/** Official getInventorySum contract: group by org/material/warehouse/unit and read avbqty. */
public final class KingdeeAvailableInventory {
    private final EnterpriseApiClient api;
    public KingdeeAvailableInventory(EnterpriseApiClient api) { this.api=Objects.requireNonNull(api); }
    public RealSupplyQueryAdapter.Stock available(RealSupplyQueryAdapter.StockQuery query) throws Exception {
        Objects.requireNonNull(query,"Stock query required");
        for (String value:Arrays.asList(query.organization(),query.warehouse(),query.material(),query.unit()))
            if (value==null || value.isBlank() || value.length()>128 || value.contains(","))
                throw new IllegalArgumentException("库存查询需单个组织、仓库、物料及单位编码");
        BigDecimal total=BigDecimal.ZERO;
        boolean matched=false;
        Set<String> seen=new HashSet<>();
        for (int page=1;page<=1000;page++) {
            JsonNode response=api.queryKingdee("/v2/im/getInventorySum",Map.of("pageNo",page,"pageSize",100,
                    "params",Map.of("org",query.organization(),"material",query.material(),"warehouse",query.warehouse(),
                            "group","org,material,warehouse,unit")));
            JsonNode data=response.path("data"),rows=data.path("rows");
            if (!rows.isArray() || !data.path("lastPage").isBoolean() || data.path("pageNo").asInt(-1)!=page)
                throw new IllegalStateException("库存查询分页不完整");
            for (JsonNode row:rows) {
                if (!query.organization().equals(row.path("org.number").asText()) || !query.material().equals(row.path("material.number").asText())
                        || !query.warehouse().equals(row.path("warehouse.number").asText()))
                    throw new IllegalStateException("库存查询返回了其他组织、物料或仓库");
                String unit=row.path("unit.number").asText();
                if (unit.isBlank()) throw new IllegalStateException("库存返回缺少单位");
                // All dimensions have been grouped; repeated unit rows indicate overlapping pages or an ignored grouping.
                if (!seen.add(unit)) throw new IllegalStateException("库存汇总出现重复分组，不能重复计入");
                if (!query.unit().equals(unit)) continue;
                JsonNode available=row.path("avbqty");
                if ((!available.isNumber() && !available.isTextual()) || available.asText().isBlank())
                    throw new IllegalStateException("库存返回缺少可用量 avbqty");
                try { total=total.add(new BigDecimal(available.asText())); }
                catch (NumberFormatException invalid) { throw new IllegalStateException("可用库存数值无效",invalid); }
                matched=true;
            }
            if (data.path("lastPage").booleanValue()) {
                // No matching row may mean missing master data or another unit, so it is not an asserted zero balance.
                if (!matched) throw new IllegalStateException("未查到该组织/仓库/物料/单位的可用量记录");
                return new RealSupplyQueryAdapter.Stock(total,query,"AVAILABLE_QUANTITY","KINGDEE_API");
            }
            if (rows.isEmpty()) throw new IllegalStateException("库存分页未结束但没有数据");
        }
        throw new IllegalStateException("库存查询超过分页上限");
    }
}
