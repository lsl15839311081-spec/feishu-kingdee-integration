package cn.team.integration.business.supply;

import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.util.*;
import static cn.team.integration.business.supply.RealInventoryDocumentAdapter.*;

/** Exact template/widget bindings. Asset approvals are not treated as material movements. */
public final class FeishuInventoryAdapter {
    private final ObjectMapper json;
    public FeishuInventoryAdapter(ObjectMapper json) { this.json=json; }
    public Command normalize(JsonNode approval,JsonNode rule) throws Exception {
        if (!rule.path("verified").asBoolean() || !required(rule,"approvalCode").equals(required(approval,"approval_code")))
            throw new IllegalArgumentException("缺少已确认的出入库审批模板");
        JsonNode form=approval.path("form");
        if (form.isTextual()) form=json.readTree(form.asText());
        Map<String,JsonNode> header=controls(form);
        JsonNode fields=rule.path("fields");
        String org=scalar(header.get(required(fields,"organization")));
        String warehouse=scalar(header.get(required(fields,"warehouse")));
        JsonNode rows=header.get(required(fields,"lines"));
        if (rows==null || !rows.isArray() || rows.isEmpty()) throw new IllegalArgumentException("缺少出入库明细");
        List<Line> lines=new ArrayList<>();
        for (JsonNode row:rows) {
            Map<String,JsonNode> cells=controls(row);
            lines.add(new Line(scalar(cells.get(required(fields,"material"))),scalar(cells.get(required(fields,"unit"))),
                    new BigDecimal(scalar(cells.get(required(fields,"quantity"))))));
        }
        return new Command(required(approval,"instance_code"),org,warehouse,Direction.valueOf(required(rule,"direction")),lines);
    }
    private static Map<String,JsonNode> controls(JsonNode list) {
        if (!list.isArray()) throw new IllegalArgumentException("Invalid inventory form controls");
        Map<String,JsonNode> out=new HashMap<>();
        for (JsonNode cell:list) if (out.putIfAbsent(required(cell,"id"),cell.path("value"))!=null)
            throw new IllegalArgumentException("Duplicate inventory widget ID");
        return out;
    }
    private static String scalar(JsonNode value) {
        if (value==null || (!value.isTextual() && !value.isNumber()) || value.asText().isBlank())
            throw new IllegalArgumentException("出入库字段需为已确认的编码或数值");
        return value.asText().trim();
    }
    private static String required(JsonNode node,String key) { return scalar(node.path(key)); }
}
