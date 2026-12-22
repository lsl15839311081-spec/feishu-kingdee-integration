package cn.team.integration.business.assets.stock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;

/** Strict parser: unknown dynamic option values must be mapped, never guessed. */
public final class AssetStockApprovalParser {
    private final ObjectMapper json = new ObjectMapper();

    public AssetStockLedger.Command parse(JsonNode approval, JsonNode config) throws Exception {
        String id = approval.path("instance_code").asText(), status = approval.path("status").asText();
        if (!"APPROVED".equals(status)) return new AssetStockLedger.Command(id, status, "", List.of());
        JsonNode form = approval.path("form");
        if (form.isTextual()) form = json.readTree(form.asText());
        if (!form.isArray()) throw new IllegalArgumentException("INVALID_APPROVAL_FORM");
        String action = scalar(field(form, "申请类型").path("value"));
        action = config.path("actionValues").path(action).asText(action);
        if (Set.of("领用", "REQUISITION").contains(action)) action = "REQUISITION";
        else if (Set.of("转移", "变更", "处置", "CHANGE", "DISPOSAL").contains(action)) action = "OTHER";
        else throw new IllegalArgumentException("UNMAPPED_ACTION_VALUE");
        if (!"REQUISITION".equals(action)) return new AssetStockLedger.Command(id, status, action, List.of());
        JsonNode rows = field(form, "明细").path("value");
        if (!rows.isArray() || rows.isEmpty()) throw new IllegalArgumentException("EMPTY_LINES");
        List<AssetStockLedger.Line> lines = new ArrayList<>();
        for (JsonNode row : rows) {
            if (!row.isArray()) throw new IllegalArgumentException("INVALID_DETAIL_ROW");
            String code = scalar(field(row, "资产编码").path("value"));
            code = config.path("assetCodeValues").path(code).asText(code);
            long quantity;
            try { quantity = new BigDecimal(scalar(field(row, "本次申请数量").path("value"))).longValueExact(); }
            catch (RuntimeException ex) { throw new IllegalArgumentException("INVALID_QUANTITY"); }
            lines.add(new AssetStockLedger.Line(code, quantity));
        }
        return new AssetStockLedger.Command(id, status, action, List.copyOf(lines));
    }

    private JsonNode field(JsonNode fields, String name) {
        JsonNode result = null;
        for (JsonNode field : fields) if (name.equals(field.path("name").asText())) {
            if (result != null) throw new IllegalArgumentException("DUPLICATE_FIELD_NAME");
            result = field;
        }
        if (result == null) throw new IllegalArgumentException("MISSING_FIELD_MAPPING");
        return result;
    }

    public static String scalar(JsonNode value) {
        if (value.isTextual() || value.isNumber()) return value.asText().trim();
        if (value.isArray() && value.size() == 1) return scalar(value.get(0));
        if (value.isObject() && value.path("text").isTextual()) return value.path("text").asText().trim();
        throw new IllegalArgumentException("UNSUPPORTED_FIELD_VALUE");
    }
}
