package cn.team.integration.business.supply;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.*;
import java.time.LocalDate;
import java.util.*;

/** Confirmed material codes only; never infers a material from its name or model. */
public final class PurchaseLineMapping {
    private PurchaseLineMapping() {}
    public record Result(List<Map<String,Object>> lines, BigDecimal totalAmount) {}
    @FunctionalInterface public interface PriceSource {
        BigDecimal price(String organization, String material, String unit, String date) throws Exception;
    }
    public static Result map(List<?> source, String org, String date, JsonNode rule, PriceSource prices) throws Exception {
        LocalDate.parse(date);
        JsonNode amountRule=rule.path("amountRule");
        if (!amountRule.path("confirmed").asBoolean() || amountRule.path("scale").asInt(-1)!=2
                || !"HALF_UP".equals(amountRule.path("rounding").asText())
                || !Set.of("TAX_INCLUSIVE","TAX_EXCLUSIVE").contains(amountRule.path("taxBasis").asText())
                || !"EXPECTED_DELIVERY_DATE".equals(amountRule.path("priceDateBasis").asText()))
            throw new IllegalArgumentException("需确认金额口径、两位小数四舍五入及价格生效日期规则 amountRule");
        JsonNode fields = rule.path("lineFields");
        Set<String> required = Set.of("specification", "deliveryDate", "unitPrice", "amount");
        if (!fields.isObject() || !fields.properties().stream().map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()).equals(required))
            throw new IllegalArgumentException("需确认规格、交货日期、单价及金额的金蝶字段 lineFields");
        Set<String> targets = new HashSet<>(Set.of("entryreqorg_number", "linetype_number", "material_number", "unit_number", "applyqty", "entrypurog_number"));
        for (String key : required) {
            String target = fields.path(key).asText();
            if (!target.matches("[a-zA-Z][a-zA-Z0-9_]*") || !targets.add(target))
                throw new IllegalArgumentException("采购字段绑定无效或重复: " + key);
        }
        if (source == null || source.isEmpty()) throw new IllegalArgumentException("采购明细不能为空");
        List<Map<String,Object>> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO.setScale(2);
        for (Object row : source) {
            Map<?,?> values = (Map<?,?>) row;
            String original = Objects.toString(values.get("materialCode"), "").trim();
            if (original.isEmpty()) throw new IllegalArgumentException("缺少来源物料编码；不自动按名称匹配");
            JsonNode material = rule.path("materials").path(original);
            String code = material.path("code").asText(), unit = material.path("unit").asText();
            if (code.isBlank() || unit.isBlank()) throw new IllegalArgumentException("缺少已确认的物料及单位映射");
            String suppliedUnit = Objects.toString(values.get("purchaseUnit"), "").trim();
            if (!suppliedUnit.isEmpty() && !unit.equals(suppliedUnit))
                throw new IllegalArgumentException("申请计量单位与已确认单位不同，需确认换算");
            BigDecimal quantity = new BigDecimal(Objects.toString(values.get("quantity"), "0")).stripTrailingZeros();
            if (quantity.signum() <= 0 || quantity.scale() > 6 || quantity.precision()-quantity.scale() > 18)
                throw new IllegalArgumentException("采购数量无效");
            String specification = Objects.toString(values.get("specification"), "").trim();
            if (specification.isEmpty()) throw new IllegalArgumentException("缺少采购规格");
            BigDecimal price = Objects.requireNonNull(prices.price(org, code, unit, date));
            if (price.signum() < 0 || price.scale() > 10 || price.precision()-price.scale() > 18)
                throw new IllegalArgumentException("采购单价无效");
            BigDecimal amount = quantity.multiply(price).setScale(2, RoundingMode.HALF_UP);
            Map<String,Object> line = new LinkedHashMap<>(Map.of("entryreqorg_number", org, "linetype_number", "010",
                    "material_number", code, "unit_number", unit, "applyqty", quantity, "entrypurog_number", org));
            line.put(fields.path("specification").asText(), specification);
            line.put(fields.path("deliveryDate").asText(), date);
            line.put(fields.path("unitPrice").asText(), price);
            line.put(fields.path("amount").asText(), amount);
            lines.add(line);
            total = total.add(amount);
        }
        return new Result(List.copyOf(lines), total);
    }

    /**
     * Default automatic-creation mapping. Sends only fields already confirmed on the
     * standard purchase application add API; price, amount, specification and delivery
     * date remain ERP-controlled until a verified strict field contract is configured.
     */
    public static List<Map<String,Object>> mapBasic(List<?> source, String org, String date, JsonNode rule) {
        LocalDate.parse(date);
        if (source == null || source.isEmpty()) throw new IllegalArgumentException("采购明细不能为空");
        List<Map<String,Object>> lines = new ArrayList<>();
        for (int index = 0; index < source.size(); index++) {
            Object row = source.get(index);
            Map<?,?> values = (Map<?,?>) row;
            String original = Objects.toString(values.get("materialCode"), "").trim();
            JsonNode material;
            if (original.isEmpty()) {
                material = autoMaterial(rule, index, values);
                if (material == null)
                    throw new IllegalArgumentException("缺少来源物料编码；不自动按名称匹配");
            } else {
                material = rule.path("materials").path(original);
            }
            String code = material.path("code").asText(), unit = material.path("unit").asText();
            if (code.isBlank() || unit.isBlank()) throw new IllegalArgumentException("缺少已确认的物料及单位映射");
            String suppliedUnit = Objects.toString(values.get("purchaseUnit"), "").trim();
            if (!suppliedUnit.isEmpty() && !unit.equals(suppliedUnit))
                throw new IllegalArgumentException("申请计量单位与已确认单位不同，需确认换算");
            BigDecimal quantity = new BigDecimal(Objects.toString(values.get("quantity"), "0")).stripTrailingZeros();
            if (quantity.signum() <= 0 || quantity.scale() > 6 || quantity.precision()-quantity.scale() > 18)
                throw new IllegalArgumentException("采购数量无效");
            Map<String,Object> line = new LinkedHashMap<>();
            line.put("entryreqorg_number", org);
            line.put("linetype_number", "010");
            line.put("material_number", code);
            line.put("unit_number", unit);
            line.put("applyqty", quantity);
            line.put("entrypurog_number", org);
            line.put("reqdate", date);
            lines.add(line);
        }
        return List.copyOf(lines);
    }

    /**
     * Auto-created materials are explicitly attached to one approval-line in the
     * saved rule.  Looking them up by that line (and its basic description) is
     * not a name-only guess for an arbitrary material.
     */
    private static JsonNode autoMaterial(JsonNode rule,int index,Map<?,?> values) {
        JsonNode materials=rule.path("autoMaterials");
        if (!materials.isArray()) return null;
        String name=Objects.toString(values.get("materialName"),"").trim();
        String specification=Objects.toString(values.get("specification"),"").trim();
        for (JsonNode material : materials) {
            if (material.path("line").asInt(-1)!=index) continue;
            if (!name.equals(material.path("name").asText())
                    || !specification.equals(material.path("specification").asText())) return null;
            return material;
        }
        return null;
    }

    /** Basic readback identity check. A returned source reference must still match the approval. */
    public static boolean matchesBasic(JsonNode document, Map<String,Object> expected) {
        if (!Objects.toString(expected.get("org_number"), "").equals(document.path("org_number").asText())) return false;
        if (!Objects.toString(expected.get("billno"), "").equals(document.path("billno").asText())) return false;
        if (document.path("id").asText().isBlank()) return false;
        String source = document.path("trdbillno").asText("");
        return source.isBlank() || Objects.toString(expected.get("trdbillno"), "").equals(source);
    }

    /** Readback must contain the complete detail array, including every configured business field. */
    public static boolean matches(JsonNode document, Map<String,Object> expected, com.fasterxml.jackson.databind.ObjectMapper json) {
        for (String key : List.of("org_number", "billno", "trdbillno"))
            if (!Objects.toString(expected.get(key), "").equals(document.path(key).asText())) return false;
        JsonNode actual = document.path("billentry");
        JsonNode wanted = json.valueToTree(expected.get("billentry"));
        if (!actual.isArray() || actual.size() != wanted.size()) return false;
        List<JsonNode> remaining = new ArrayList<>(); actual.forEach(remaining::add);
        for (JsonNode line : wanted) {
            int found = -1;
            for (int i = 0; i < remaining.size(); i++) {
                JsonNode candidate = remaining.get(i);
                boolean equal = true;
                for (var entry : line.properties()) {
                    JsonNode value = candidate.path(entry.getKey());
                    if (entry.getValue().isNumber()) {
                        try { equal &= new BigDecimal(entry.getValue().asText()).compareTo(new BigDecimal(value.asText())) == 0; }
                        catch (NumberFormatException ex) { equal = false; }
                    } else equal &= entry.getValue().asText().equals(value.asText());
                }
                if (equal) { found = i; break; }
            }
            if (found < 0) return false;
            remaining.remove(found);
        }
        return !document.path("id").asText().isBlank();
    }
}
