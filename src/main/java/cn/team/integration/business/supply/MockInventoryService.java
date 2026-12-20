package cn.team.integration.business.supply;

import cn.team.integration.Models.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Local mock stock. Real inventory changes must be performed by the client-provided ERP API. */
@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
public class MockInventoryService {
    public record Balance(String organizationCode, String warehouseCode, String materialCode,
                          BigDecimal availableQuantity, String inventoryBasis, boolean mock) {}
    public static class InsufficientStock extends IllegalArgumentException {
        public InsufficientStock() { super("Insufficient available stock"); }
    }
    private record Movement(String organization, String warehouse, String direction,
                            SortedMap<String, BigDecimal> quantities) {}
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public MockInventoryService(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }

    public DocumentRequest request(Approval approval) {
        if (approval.businessType() != Business.INVENTORY || approval.status() != ApprovalStatus.APPROVED)
            throw new IllegalArgumentException("Expected approved inventory movement");
        Movement movement = parse(approval.fields());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("organizationCode", movement.organization());
        fields.put("warehouseCode", movement.warehouse());
        fields.put("direction", movement.direction());
        fields.put("documentType", movement.direction().equals("OUT") ? "OTHER_OUTBOUND" : "OTHER_INBOUND");
        List<Map<String,Object>> lines = new ArrayList<>();
        movement.quantities().forEach((code, quantity) -> lines.add(Map.of("materialCode", code, "quantity", quantity)));
        fields.put("items", lines);
        fields.put("sourceApprovalFields", approval.fields());
        return new DocumentRequest(approval.instanceId(), Business.INVENTORY, fields, null, lines);
    }

    public Balance balance(String organization, String warehouse, String material) {
        validCode(organization); validCode(warehouse); validCode(material);
        BigDecimal quantity = db.query("""
                SELECT available_quantity FROM mock_available_stock
                WHERE organization_code=? AND warehouse_code=? AND material_code=?
                """, (rs, row) -> rs.getBigDecimal(1), organization, warehouse, material)
                .stream().findFirst().orElseThrow();
        return new Balance(organization, warehouse, material, quantity, "AVAILABLE_QUANTITY", true);
    }

    public Map<?,?> movement(String instanceId) {
        String payload = db.query("SELECT payload FROM mock_stock_movement WHERE instance_id=? AND status='APPLIED'",
                (rs, row) -> rs.getString(1), instanceId).stream().findFirst().orElseThrow();
        try { return json.readValue(payload, Map.class); }
        catch (JsonProcessingException error) { throw new IllegalStateException("Invalid movement history", error); }
    }

    /** Runs in the same transaction as document creation, including manual mock document requests. */
    @Transactional
    public void apply(DocumentRequest request, String documentNo) {
        Movement movement = parse(request.fields());
        List<Object> keyLines = new ArrayList<>();
        movement.quantities().forEach((code, quantity) -> keyLines.add(List.of(code, quantity.toPlainString())));
        String key = encode(List.of(movement.organization(), movement.warehouse(), movement.direction(), keyLines));
        db.update("""
                INSERT INTO mock_stock_movement(instance_id,document_no,request_key,status)
                VALUES(?,?,?,'PENDING') ON DUPLICATE KEY UPDATE instance_id=?
                """, request.instanceId(), documentNo, key, request.instanceId());
        var claimed = db.queryForMap("SELECT document_no,request_key,status FROM mock_stock_movement WHERE instance_id=? FOR UPDATE",
                request.instanceId());
        if (!documentNo.equals(claimed.get("document_no")) || !key.equals(claimed.get("request_key")))
            throw new IllegalArgumentException("Movement already exists for this approval");
        if ("APPLIED".equals(claimed.get("status"))) return;
        List<Map<String,Object>> changes = new ArrayList<>();
        // Fixed material order avoids deadlocks between multi-line movements.
        for (var line : movement.quantities().entrySet()) {
            String code = line.getKey();
            BigDecimal before = db.query("""
                    SELECT available_quantity FROM mock_available_stock
                    WHERE organization_code=? AND warehouse_code=? AND material_code=? FOR UPDATE
                    """, (rs, row) -> rs.getBigDecimal(1), movement.organization(), movement.warehouse(), code)
                    .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown stock location or material"));
            BigDecimal delta = movement.direction().equals("OUT") ? line.getValue().negate() : line.getValue();
            BigDecimal after = before.add(delta);
            if (after.signum() < 0) throw new InsufficientStock();
            if (after.compareTo(new BigDecimal("1000000000000000000")) >= 0)
                throw new IllegalArgumentException("Stock quantity too large");
            db.update("""
                    UPDATE mock_available_stock SET available_quantity=?
                    WHERE organization_code=? AND warehouse_code=? AND material_code=?
                    """, after, movement.organization(), movement.warehouse(), code);
            changes.add(Map.of("materialCode", code, "quantity", line.getValue(), "delta", delta,
                    "before", before, "after", after));
        }
        String payload = encode(Map.of("instanceId", request.instanceId(), "documentNo", documentNo,
                "organizationCode", movement.organization(), "warehouseCode", movement.warehouse(),
                "direction", movement.direction(), "items", changes, "inventoryBasis", "AVAILABLE_QUANTITY", "mock", true));
        db.update("UPDATE mock_stock_movement SET status='APPLIED',payload=? WHERE instance_id=?", payload, request.instanceId());
    }

    private Movement parse(Map<String,Object> fields) {
        String organization = text(fields.get("organizationCode"));
        String warehouse = text(fields.get("warehouseCode"));
        String direction = text(fields.get("direction"));
        validCode(organization); validCode(warehouse);
        if (!Set.of("IN", "OUT").contains(direction)) throw new IllegalArgumentException("direction must be IN or OUT");
        Object input = fields.get("items");
        if (!(input instanceof List<?> rows) || rows.isEmpty()) throw new IllegalArgumentException("items required");
        SortedMap<String,BigDecimal> quantities = new TreeMap<>();
        for (Object row : rows) {
            if (!(row instanceof Map<?,?> item)) throw new IllegalArgumentException("Invalid inventory item");
            String code = text(item.get("materialCode")); validCode(code);
            BigDecimal quantity;
            try { quantity = new BigDecimal(text(item.get("quantity"))).stripTrailingZeros(); }
            catch (NumberFormatException error) { throw new IllegalArgumentException("Invalid quantity", error); }
            if (quantity.signum() <= 0 || quantity.scale() > 6 || quantity.compareTo(new BigDecimal("1000000000000000000")) >= 0)
                throw new IllegalArgumentException("Positive quantity with at most 6 decimals required");
            BigDecimal total = quantities.merge(code, quantity, BigDecimal::add);
            if (total.compareTo(new BigDecimal("1000000000000000000")) >= 0)
                throw new IllegalArgumentException("Quantity too large");
        }
        return new Movement(organization, warehouse, direction, quantities);
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException error) { throw new IllegalArgumentException("Cannot encode movement", error); }
    }
    private static String text(Object value) { return value instanceof String s ? s.trim() : value == null ? "" : value.toString(); }
    private static void validCode(String code) {
        if (code == null || code.isBlank() || code.length() > 128) throw new IllegalArgumentException("Missing organization, warehouse or material code");
    }
}
