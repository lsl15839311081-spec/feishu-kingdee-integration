package cn.team.integration.business.supply;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class SupplyService {
    private final FeishuClient feishu;
    private final PurchasePriceClient prices;

    public SupplyService(FeishuClient feishu, PurchasePriceClient prices) {
        this.feishu = feishu;
        this.prices = prices;
    }

    /** Loads an approval for this module before business-specific processing. */
    public Approval loadApproval(String instanceId) {
        Approval approval = feishu.getApproval(instanceId);
        if (approval.businessType() != Business.PROCUREMENT && approval.businessType() != Business.INVENTORY) {
            throw new IllegalArgumentException("Expected PROCUREMENT or INVENTORY");
        }
        return approval;
    }

    public DocumentRequest procurementRequest(Approval approval) {
        if (approval.businessType() != Business.PROCUREMENT ||
                approval.status() != cn.team.integration.Models.ApprovalStatus.APPROVED)
            throw new IllegalArgumentException("Expected approved procurement");
        Map<String, Object> source = approval.fields();
        Object input = source.get("items");
        List<?> rows;
        if (input == null) rows = List.of(source);
        else if (input instanceof List<?> list) rows = list;
        else throw new IllegalArgumentException("items must be an array");
        if (rows.isEmpty()) throw new IllegalArgumentException("items cannot be empty");
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> fields)) throw new IllegalArgumentException("Invalid item");
            String code = text(fields.get("materialCode"));
            if (code.isBlank()) throw new IllegalArgumentException("materialCode is required");
            BigDecimal quantity;
            try { quantity = new BigDecimal(text(fields.get("quantity"))); }
            catch (NumberFormatException error) { throw new IllegalArgumentException("Invalid quantity", error); }
            if (quantity.signum() <= 0) throw new IllegalArgumentException("Quantity must be positive");
            String date = text(fields.get("expectedDeliveryDate"));
            if (date.isBlank()) date = text(source.get("expectedDeliveryDate"));
            try { LocalDate.parse(date); }
            catch (DateTimeParseException error) { throw new IllegalArgumentException("Invalid delivery date", error); }
            BigDecimal price = prices.unitPrice(code);
            if (price == null || price.signum() < 0) throw new IllegalArgumentException("Invalid purchase price");
            BigDecimal amount = quantity.multiply(price).setScale(2, RoundingMode.HALF_UP);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("materialCode", code);
            item.put("quantity", quantity);
            item.put("deliveryDate", date);
            item.put("unitPrice", price);
            item.put("calculatedAmount", amount);
            for (String optional : List.of("materialName", "specification", "purchaseUnit", "expenseItem")) {
                if (fields.containsKey(optional)) item.put(optional, fields.get(optional));
            }
            items.add(item);
            total = total.add(amount);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("documentType", "PURCHASE_REQUISITION");
        result.put("items", items);
        result.put("totalAmount", total);
        result.put("sourceApprovalFields", source);
        return new DocumentRequest(approval.instanceId(), approval.businessType(), result);
    }

    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
}
