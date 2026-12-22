package cn.team.integration.business.assets.stock;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class AssetStockLedgerTest {
    JdbcTemplate db;
    DataSourceTransactionManager manager;
    AssetStockLedger ledger;

    @BeforeEach void setup() {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db=new JdbcTemplate(source);
        manager=new DataSourceTransactionManager(source);
        ledger=new AssetStockLedger(db,manager);
        ledger.initialize("test-table/1000",List.of(
                new AssetStockLedger.Stock("1","测试型号 A","rec1",5),
                new AssetStockLedger.Stock("2","测试型号 B","rec2",5),
                new AssetStockLedger.Stock("3","测试型号 C","rec3",0)));
    }
    AssetStockLedger.Command command(String id, AssetStockLedger.Line... lines) {
        return new AssetStockLedger.Command(id,"APPROVED","REQUISITION",List.of(lines));
    }
    AssetStockLedger.Line line(String code,long qty) {return new AssetStockLedger.Line(code,qty);}

    @Test void fiveMinusThreeIsTwoAndDuplicateSurvivesRestart() {
        assertEquals("APPLIED",ledger.apply(command("approval1",line("1",3))));
        assertEquals(2,ledger.available("1"));
        ledger=new AssetStockLedger(db,manager);
        assertEquals("DUPLICATE",ledger.apply(command("approval1",line("1",3))));
        assertEquals(2,ledger.available("1"));
        assertThrows(RuntimeException.class,()->ledger.initialize("test-table/1000",List.of(new AssetStockLedger.Stock("1","型号","rec1",5))));
        assertEquals(2,ledger.available("1"));
    }
    @Test void pendingRejectedCanceledAndOtherActionsDoNotDeduct() {
        for (String status:List.of("PENDING","REJECTED","CANCELED","DELETED"))
            assertEquals("IGNORED",ledger.apply(new AssetStockLedger.Command(status,status,"REQUISITION",List.of(line("1",3)))));
        assertEquals("IGNORED",ledger.apply(new AssetStockLedger.Command("transfer","APPROVED","OTHER",List.of())));
        assertEquals(5,ledger.available("1"));
    }
    @Test void wholeRequestRollsBackOnInsufficientStock() {
        assertThrows(IllegalArgumentException.class,()->ledger.apply(command("tooMany",line("1",3),line("3",1))));
        assertEquals(5,ledger.available("1"));
        assertFalse(ledger.applied("tooMany"));
    }
    @Test void duplicateMaterialLinesAreAggregatedBeforeValidation() {
        assertThrows(IllegalArgumentException.class,()->ledger.apply(command("tooMany",line("1",3),line("1",3))));
        assertEquals(5,ledger.available("1"));
        ledger.apply(command("exact",line("1",2),line("1",3)));
        assertEquals(0,ledger.available("1"));
    }
    @Test void unknownCodeAndInvalidQuantityNeverMutateStock() {
        for (long qty:new long[]{0,-1}) assertThrows(IllegalArgumentException.class,()->ledger.apply(command("invalid",line("1",qty))));
        assertThrows(IllegalArgumentException.class,()->ledger.apply(command("unknown",line("missing",1))));
        assertEquals(5,ledger.available("1"));
    }
    @Test void approvedModificationAndLaterCancellationRequireReview() {
        ledger.apply(command("one",line("1",3)));
        assertThrows(IllegalStateException.class,()->ledger.apply(command("one",line("1",4))));
        assertThrows(IllegalStateException.class,()->ledger.apply(new AssetStockLedger.Command("one","CANCELED","",List.of())));
        assertEquals(2,ledger.available("1"));
    }
    @Test void concurrentWorkersCannotOversell() throws Exception {
        var another=new AssetStockLedger(db,manager);
        var pool=Executors.newFixedThreadPool(2);
        try {
            var futures=pool.invokeAll(List.<Callable<Boolean>>of(
                    ()->attempt(ledger,"a"),()->attempt(another,"b")));
            assertEquals(1,futures.stream().filter(f->{try{return f.get();}catch(Exception e){throw new RuntimeException(e);}}).count());
            assertEquals(2,ledger.available("1"));
        } finally {pool.shutdownNow();}
    }
    private boolean attempt(AssetStockLedger book,String id) {
        try {book.apply(command(id,line("1",3)));return true;}
        catch(IllegalArgumentException ex){return false;}
    }
    static class Sink implements AssetStockLedger.Projection {
        long value=5; int writes; boolean lostResponse;
        public long read(String id){return value;}
        public void write(String id,long available) throws Exception {
            value=available; writes++;
            if(lostResponse){lostResponse=false;throw new Exception("simulated lost response");}
        }
    }
    @Test void lostBitableResponseRetriesAbsoluteWriteWithoutDeductingAgain() {
        var sink=new Sink(); sink.lostResponse=true;
        ledger.apply(command("one",line("1",3)));
        assertThrows(IllegalStateException.class,()->ledger.publish(sink));
        assertEquals(2,sink.value);
        ledger=new AssetStockLedger(db,manager);
        assertEquals(1,ledger.publish(sink));
        assertEquals(1,sink.writes);
        assertEquals(0,ledger.publish(sink));
        assertEquals(2,ledger.available("1"));
    }
    @Test void manualSourceChangeIsNotOverwritten() {
        var sink=new Sink(); sink.value=4;
        ledger.apply(command("one",line("1",3)));
        assertThrows(IllegalStateException.class,()->ledger.publish(sink));
        assertEquals(4,sink.value); assertEquals(0,sink.writes);
        assertThrows(IllegalStateException.class,()->ledger.requireTarget("another-table"));
    }
    @Test void parserUsesRequestedQuantityAndNotDisplayedAvailableBalance() throws Exception {
        var json=new ObjectMapper();
        var fields=List.of(Map.of("name","申请类型","value","领用"),Map.of("name","明细","value",List.of(List.of(
                Map.of("name","资产编码","value",Map.of("text","1","value","dynamic-option")),
                Map.of("name","可用余量","value",9999),Map.of("name","本次申请数量","value","3")))));
        var approval=json.valueToTree(Map.of("instance_code","parser","status","APPROVED","form",json.writeValueAsString(fields)));
        var command=new AssetStockApprovalParser().parse(approval,json.createObjectNode());
        ledger.apply(command);
        assertEquals(2,ledger.available("1"));
    }
    @Test void parserRejectsFractionalQuantitiesAndUnknownActionOptions() throws Exception {
        var json=new ObjectMapper();
        var approval=json.readTree("""
            {"instance_code":"parser","status":"APPROVED","form":[
              {"name":"申请类型","value":"领用"},
              {"name":"明细","value":[[{"name":"资产编码","value":"1"},{"name":"本次申请数量","value":"1.5"}]]}]}
            """);
        assertThrows(IllegalArgumentException.class,()->new AssetStockApprovalParser().parse(approval,json.createObjectNode()));
        ((com.fasterxml.jackson.databind.node.ObjectNode)approval.path("form").get(0)).put("value","unknown-option");
        assertThrows(IllegalArgumentException.class,()->new AssetStockApprovalParser().parse(approval,json.createObjectNode()));
    }
}
