package cn.team.integration.business.supply;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;
import java.util.*;
import static cn.team.integration.business.supply.RealInventoryDocumentAdapter.*;

/** Explicit templates and response pointers supplied by the verified ERP API contract. */
public final class ConfiguredInventoryMapping implements Mapping {
    private final JsonNode config;
    private final ObjectMapper json;
    public ConfiguredInventoryMapping(JsonNode config, ObjectMapper json) {
        this.config=config.deepCopy(); this.json=json;
        if (!config.path("verified").asBoolean() || !config.path("sourceReferenceUnique").asBoolean())
            throw new IllegalArgumentException("需确认真实出入库契约及 ERP 来源唯一约束");
        new Paths(text(config,"lookupPath"),text(config,"savePath"));
        for (String key:List.of("lookupTemplate","saveTemplate","lineTemplate"))
            if (!config.path(key).isObject()) throw new IllegalArgumentException("Missing inventory request template: "+key);
        requireVariables(config.path("lookupTemplate"),Set.of("approvalId","organization"));
        requireVariables(config.path("saveTemplate"),Set.of("approvalId","organization","warehouse","lines"));
        requireVariables(config.path("lineTemplate"),Set.of("material","unit","quantity"));
        for (String key:List.of("rows","complete","id","no","status","approvalId","organization","warehouse","direction","lines","material","unit","quantity","lineWarehouse")) {
            String pointer=text(config.path("response"),key);
            if (!pointer.startsWith("/") || pointer.equals("/")) throw new IllegalArgumentException("Invalid inventory response pointer: "+key);
        }
        if (text(config,"formId").length()>128) throw new IllegalArgumentException("Invalid inventory form ID");
    }
    public Paths paths() { return new Paths(text(config,"lookupPath"),text(config,"savePath")); }
    private static void requireVariables(JsonNode template,Set<String> expected) {
        Set<String> found=new HashSet<>(); collect(template,found);
        if (!found.containsAll(expected)) throw new IllegalArgumentException("出入库请求模板缺少来源或业务字段");
    }
    private static void collect(JsonNode node,Set<String> found) {
        if (node.isTextual() && node.asText().startsWith("${") && node.asText().endsWith("}"))
            found.add(node.asText().substring(2,node.asText().length()-1));
        else if (node.isContainerNode()) node.forEach(child->collect(child,found));
    }
    public String formId() { return text(config,"formId"); }
    public boolean sourceReferenceIsUnique() { return true; }
    public Object lookupRequest(Command command) { return render(config.path("lookupTemplate"),variables(command)); }
    public Object saveRequest(Command command) {
        var values=variables(command);
        ArrayNode lines=json.createArrayNode();
        for (Line line:command.lines()) {
            var row=new HashMap<>(values);
            row.put("material",json.valueToTree(line.material())); row.put("unit",json.valueToTree(line.unit()));
            row.put("quantity",json.valueToTree(line.quantity()));
            lines.add(render(config.path("lineTemplate"),row));
        }
        values.put("lines",lines);
        return render(config.path("saveTemplate"),values);
    }
    private Map<String,JsonNode> variables(Command c) {
        Map<String,JsonNode> vars=new HashMap<>();
        vars.put("approvalId",json.valueToTree(c.approvalId())); vars.put("organization",json.valueToTree(c.organization()));
        vars.put("warehouse",json.valueToTree(c.warehouse())); vars.put("direction",json.valueToTree(c.direction().name()));
        return vars;
    }
    private JsonNode render(JsonNode template,Map<String,JsonNode> vars) {
        if (template.isTextual() && template.asText().startsWith("${")) {
            String s=template.asText();
            if (!s.endsWith("}") || s.length()<4) throw new IllegalArgumentException("Invalid inventory template variable");
            JsonNode value=vars.get(s.substring(2,s.length()-1));
            if (!s.endsWith("}") || value==null) throw new IllegalArgumentException("Unknown inventory template variable");
            return value.deepCopy();
        }
        if (template.isObject()) {
            ObjectNode out=json.createObjectNode(); template.properties().forEach(e->out.set(e.getKey(),render(e.getValue(),vars))); return out;
        }
        if (template.isArray()) {
            ArrayNode out=json.createArrayNode(); template.forEach(v->out.add(render(v,vars))); return out;
        }
        return template.deepCopy();
    }
    private JsonNode at(JsonNode node,String key) { return node.at(text(config.path("response"),key)); }
    public Lookup readLookup(JsonNode response) {
        JsonNode rows=at(response,"rows"), complete=at(response,"complete");
        if (!rows.isArray() || !complete.isBoolean()) throw new IllegalStateException("库存单据查询未提供完整分页证明");
        List<Existing> found=new ArrayList<>();
        for (JsonNode row:rows) {
            JsonNode detail=at(row,"lines");
            if (!detail.isArray() || detail.isEmpty()) throw new IllegalStateException("库存单据缺少回查明细");
            String warehouse=value(at(row,"warehouse"));
            List<Line> lines=new ArrayList<>();
            for (JsonNode item:detail) {
                if(!warehouse.equals(value(at(item,"lineWarehouse")))) throw new IllegalStateException("库存单据明细仓库不匹配");
                lines.add(new Line(value(at(item,"material")),value(at(item,"unit")),new BigDecimal(value(at(item,"quantity")))));
            }
            Command command=new Command(value(at(row,"approvalId")),value(at(row,"organization")),value(at(row,"warehouse")),
                    Direction.valueOf(value(at(row,"direction"))),lines);
            found.add(new Existing(value(at(row,"id")),value(at(row,"no")),value(at(row,"status")),command));
        }
        return new Lookup(found,complete.booleanValue());
    }
    private static String value(JsonNode node) {
        if ((!node.isTextual() && !node.isNumber()) || node.asText().isBlank()) throw new IllegalArgumentException("Missing inventory business value");
        return node.asText();
    }
    private static String text(JsonNode node,String key) { return value(node.path(key)); }
}
