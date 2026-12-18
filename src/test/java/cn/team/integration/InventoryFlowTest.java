package cn.team.integration;

import cn.team.integration.Models.*;
import cn.team.integration.business.supply.MockInventoryService;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.datasource.url=${JOURNAL_TEST_URL:jdbc:h2:mem:inventory-check;MODE=MySQL;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${JOURNAL_TEST_USER:sa}",
    "spring.datasource.password=${JOURNAL_TEST_PASSWORD:}"
})
class InventoryFlowTest {
    @Autowired MockApprovalEvents events;
    @Autowired MockInventoryService inventory;
    @Autowired MockClients mock;
    @Autowired JdbcTemplate db;
    String warehouse;
    @BeforeEach void location() {
        warehouse = UUID.randomUUID().toString();
        for (String material : List.of("MAT001", "MAT002"))
            db.update("INSERT INTO mock_available_stock VALUES('TEST_ORG',?,?,20)", warehouse, material);
    }
    Map<String,Object> item(String material, Object quantity) { return Map.of("materialCode", material, "quantity", quantity); }
    Approval approval(String direction, List<Map<String,Object>> items) {
        return new Approval("STOCK-"+UUID.randomUUID(), Business.INVENTORY, ApprovalStatus.APPROVED, "TEST_USER",
                Map.of("organizationCode", "TEST_ORG", "warehouseCode", warehouse, "direction", direction, "items", items));
    }
    void stock(String code, String expected) {
        assertEquals(0, new BigDecimal(expected).compareTo(inventory.balance("TEST_ORG", warehouse, code).availableQuantity()));
    }
    @Test void outboundAndReturnProduceDocumentsAndAuditableBalances() {
        var outbound = approval("OUT", List.of(item("MAT001", 1), item("MAT001", 5), item("MAT002", 2)));
        var result = events.receive(outbound, false);
        assertEquals("SAVED", result.syncStatus()); stock("MAT001", "14"); stock("MAT002", "18");
        assertEquals("OTHER_OUTBOUND", mock.getDocument(result.documentNo()).source().fields().get("documentType"));
        var movement = inventory.movement(outbound.instanceId());
        assertEquals(result.documentNo(), movement.get("documentNo"));
        assertEquals(2, ((List<?>) movement.get("items")).size());
        assertEquals("SAVED", events.receive(approval("IN", List.of(item("MAT001", 2))), false).syncStatus());
        stock("MAT001", "16");
    }
    @Test void lostResponseAndConcurrentReplayNeverDeductTwice() throws Exception {
        var approval = approval("OUT", List.of(item("MAT001", 6)));
        assertEquals("UNKNOWN", events.receive(approval, true).syncStatus()); stock("MAT001", "14");
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Future<ApprovalSync.Result>> results = new ArrayList<>();
            for (int i=0;i<12;i++) results.add(pool.submit(() -> events.receive(approval, true)));
            Set<String> numbers = new HashSet<>();
            for (var result : results) { var value=result.get(30, TimeUnit.SECONDS); assertEquals("SAVED", value.syncStatus()); numbers.add(value.documentNo()); }
            assertEquals(1, numbers.size());
        }
        stock("MAT001", "14");
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM mock_stock_movement WHERE instance_id=?", Integer.class, approval.instanceId()));
    }
    @Test void competingApprovalsCannotOverdraw() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a=approval("OUT", List.of(item("MAT001", 15)));
            var b=approval("OUT", List.of(item("MAT001", 15)));
            Callable<Boolean> first=() -> { try { events.receive(a,false); return true; } catch (MockInventoryService.InsufficientStock e) { return false; } };
            Callable<Boolean> second=() -> { try { events.receive(b,false); return true; } catch (MockInventoryService.InsufficientStock e) { return false; } };
            var results=pool.invokeAll(List.of(first,second));
            assertNotEquals(results.get(0).get(), results.get(1).get());
        }
        stock("MAT001", "5");
    }
    @Test void shortageRollsBackWholeDocumentAndCanBeRetriedAfterReceipt() {
        var outbound = approval("OUT", List.of(item("MAT001",5), item("MAT002",21)));
        assertThrows(MockInventoryService.InsufficientStock.class, () -> events.receive(outbound,false));
        stock("MAT001","20"); stock("MAT002","20");
        assertTrue(mock.findByApproval(outbound.instanceId()).isEmpty());
        assertThrows(NoSuchElementException.class, () -> inventory.movement(outbound.instanceId()));
        assertEquals("FAILED", db.queryForObject("SELECT status FROM sync_task WHERE instance_id=?", String.class, outbound.instanceId()));
        events.receive(approval("IN", List.of(item("MAT002",3))),false);
        assertEquals("SAVED", events.receive(outbound,false).syncStatus());
        stock("MAT001","15"); stock("MAT002","2");
    }
    @Test void rejectionsAndEditsDoNotChangeCommittedStock() {
        var a=approval("OUT", List.of(item("MAT001",2)));
        var rejected=new Approval(a.instanceId(), a.businessType(), ApprovalStatus.REJECTED,a.applicantId(),a.fields());
        assertEquals("SKIPPED", events.receive(rejected,false).syncStatus()); stock("MAT001","20");
        events.receive(a,false); stock("MAT001","18");
        var edited=approval("OUT", List.of(item("MAT001",3)));
        assertEquals("REVIEW_REQUIRED", events.receive(new Approval(a.instanceId(),a.businessType(),a.status(),a.applicantId(),edited.fields()),false).syncStatus());
        assertEquals("REVIEW_REQUIRED", events.receive(rejected,false).syncStatus()); stock("MAT001","18");
    }
    @ParameterizedTest @ValueSource(strings={"0","-1","NaN","0.0000001","1000000000000000000"})
    void invalidQuantityCannotCreateDocument(String quantity) {
        var a=approval("OUT", List.of(item("MAT001",quantity)));
        assertThrows(IllegalArgumentException.class, () -> events.receive(a,false));
        stock("MAT001","20"); assertTrue(mock.findByApproval(a.instanceId()).isEmpty());
    }
    @Test void duplicateRowsCannotBypassAvailableCheck() {
        var a=approval("OUT", List.of(item("MAT001",19),item("MAT001",2)));
        assertThrows(MockInventoryService.InsufficientStock.class, () -> events.receive(a,false)); stock("MAT001","20");
    }
    @Test void unknownMaterialAndWarehouseDoNotCreateStockSilently() {
        var a=approval("IN", List.of(item("UNKNOWN",1)));
        assertThrows(IllegalArgumentException.class, () -> events.receive(a,false));
        assertThrows(NoSuchElementException.class, () -> inventory.balance("TEST_ORG","UNKNOWN","MAT001"));
        stock("MAT001","20");
    }
    @Test void manualDocumentCreationCannotBypassStockValidationOrRepeatMovement() {
        var a=approval("OUT",List.of(item("MAT001",3)));
        var request=inventory.request(a);
        mock.save(request); stock("MAT001","17");
        assertThrows(IllegalArgumentException.class, () -> mock.save(request)); stock("MAT001","17");
        var invalid=approval("OUT",List.of(item("MAT001",100)));
        assertThrows(MockInventoryService.InsufficientStock.class, () -> mock.save(inventory.request(invalid)));
        stock("MAT001","17");
    }
    @Test void procurementApplicationDoesNotIncreaseStock() {
        var a=new Approval("PURCHASE-"+UUID.randomUUID(),Business.PROCUREMENT,ApprovalStatus.APPROVED,"TEST_USER",
                Map.of("materialCode","MAT001","quantity",10,"expectedDeliveryDate","2026-12-20"));
        assertEquals("SAVED", events.receive(a,false).syncStatus()); stock("MAT001","20");
    }
    @Test void fractionalQuantityIsPreserved() {
        events.receive(approval("OUT",List.of(item("MAT001","0.125"))),false); stock("MAT001","19.875");
        events.receive(approval("IN",List.of(item("MAT001","0.125"))),false); stock("MAT001","20");
    }
    @Test void organizationAndWarehouseBalancesAreIsolated() {
        db.update("INSERT INTO mock_available_stock VALUES('OTHER_ORG',?,'MAT001',50)",warehouse);
        events.receive(approval("OUT",List.of(item("MAT001",2))),false); stock("MAT001","18");
        assertEquals(0,new BigDecimal("50").compareTo(inventory.balance("OTHER_ORG",warehouse,"MAT001").availableQuantity()));
        stock("MAT002","20");
    }
}
