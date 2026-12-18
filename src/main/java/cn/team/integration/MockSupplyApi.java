package cn.team.integration;

import cn.team.integration.Models.Approval;
import cn.team.integration.business.supply.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.NoSuchElementException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Mock-only adapters. These routes never connect to a real Feishu or Kingdee environment. */
@RestController
@RequestMapping("/mock")
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockSupplyApi {
    private final FeishuProcurementAdapter procurement;
    private final MockApprovalEvents events;
    private final MockInventoryService inventory;
    private final PurchasePriceClient prices;
    MockSupplyApi(FeishuProcurementAdapter procurement, MockApprovalEvents events,
                  MockInventoryService inventory, PurchasePriceClient prices) {
        this.procurement = procurement; this.events = events; this.inventory = inventory; this.prices = prices;
    }
    @PostMapping("/feishu/procurement/preview")
    Approval preview(@RequestBody JsonNode input, @RequestParam(required=false) String applicantId) {
        return procurement.normalize(input, applicantId);
    }
    @PostMapping("/feishu/procurement/sync")
    ApprovalSync.Result receive(@RequestBody JsonNode input, @RequestParam(required=false) String applicantId) {
        return events.receive(procurement.normalize(input, applicantId), false);
    }
    @GetMapping("/inventory")
    MockInventoryService.Balance balance(@RequestParam String organizationCode, @RequestParam String warehouseCode,
                                        @RequestParam String materialCode) {
        return inventory.balance(organizationCode, warehouseCode, materialCode);
    }
    @GetMapping("/inventory/movements/{id}")
    Map<?,?> movement(@PathVariable String id) { return inventory.movement(id); }
    @GetMapping("/materials/{code}/price")
    Map<String,Object> price(@PathVariable String code) {
        return Map.of("materialCode", code, "unitPrice", prices.unitPrice(code), "mock", true);
    }
    @ExceptionHandler(MockInventoryService.InsufficientStock.class)
    ResponseEntity<Map<String,String>> insufficient() {
        return ResponseEntity.status(409).body(Map.of("code", "INSUFFICIENT_STOCK", "message", "可用库存不足，整单未出库"));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String,String>> invalid() {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT", "message", "请检查组织、仓库、物料和数量"));
    }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String,String>> missing() { return ResponseEntity.status(404).body(Map.of("code", "NOT_FOUND")); }
}
