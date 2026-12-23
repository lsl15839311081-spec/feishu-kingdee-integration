package cn.team.integration.business.supply;

import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PurchaseLineMappingTest {
    final ObjectMapper json=new ObjectMapper();
    JsonNode rule() throws Exception { return json.readTree("""
        {"materials":{"SOURCE":{"code":"MAT","unit":"PCS"}},
         "amountRule":{"confirmed":true,"scale":2,"rounding":"HALF_UP","taxBasis":"TAX_EXCLUSIVE","priceDateBasis":"EXPECTED_DELIVERY_DATE"},
         "lineFields":{"specification":"spec","deliveryDate":"delivery","unitPrice":"price","amount":"amount"}}
        """); }
    Map<String,Object> row(String quantity) {
        return new LinkedHashMap<>(Map.of("materialCode","SOURCE","quantity",quantity,"specification","MODEL-A","submittedAmount","999999"));
    }
    PurchaseLineMapping.Result map(List<?> rows,JsonNode rule) throws Exception {
        return PurchaseLineMapping.map(rows,"ORG","2026-12-25",rule,(o,m,u,d)->new BigDecimal("2.335"));
    }
    @Test void computesAmountFromPriceAndQuantityInsteadOfTrustingSubmittedAmount() throws Exception {
        var result=map(List.of(row("3"),row("1")),rule());
        assertEquals(new BigDecimal("9.35"),result.totalAmount());
        assertEquals(new BigDecimal("7.01"),result.lines().getFirst().get("amount"));
        assertEquals("2026-12-25",result.lines().getFirst().get("delivery"));
        assertEquals("MODEL-A",result.lines().getFirst().get("spec"));
        assertEquals("PCS",result.lines().getFirst().get("unit_number"));
    }
    @Test void missingOrConflictingFieldContractStopsBeforePriceLookup() throws Exception {
        var bad=rule(); ((com.fasterxml.jackson.databind.node.ObjectNode)bad.path("lineFields")).put("amount","applyqty");
        assertThrows(IllegalArgumentException.class,()->map(List.of(row("1")),bad));
    }
    @Test void missingMaterialNeverFallsBackToNameOrModelMatching() throws Exception {
        var row=row("1"); row.put("materialCode",""); row.put("materialName","MAT");
        assertThrows(IllegalArgumentException.class,()->map(List.of(row),rule()));
    }
    @Test void rejectsUnitConversionWithoutExplicitConfirmation() throws Exception {
        var row=row("1");row.put("purchaseUnit","BOX");
        assertThrows(IllegalArgumentException.class,()->map(List.of(row),rule()));
    }
    @Test void rejectsZeroNegativeAndOversizedQuantities() {
        for (String value:List.of("0","-1","0.0000001","1000000000000000000"))
            assertThrows(IllegalArgumentException.class,()->map(List.of(row(value)),rule()));
    }
    @Test void unconfirmedAmountRuleStopsBeforeAnyPriceLookup() throws Exception {
        JsonNode bad=rule(); ((com.fasterxml.jackson.databind.node.ObjectNode)bad.path("amountRule")).put("confirmed",false);
        assertThrows(IllegalArgumentException.class,()->map(List.of(row("1")),bad));
    }
    @Test void readbackRequiresMatchingSourceAndEveryLineBusinessValue() throws Exception {
        var lines=map(List.of(row("1"),row("3")),rule()).lines();
        Map<String,Object> request=Map.of("org_number","ORG","billno","BILL","trdbillno","SOURCE-ID","billentry",lines);
        var actual=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(request);actual.put("id","ID");
        assertTrue(PurchaseLineMapping.matches(actual,request,json));
        ((com.fasterxml.jackson.databind.node.ObjectNode)actual.path("billentry").get(0)).put("applyqty","20");
        assertFalse(PurchaseLineMapping.matches(actual,request,json));
        actual.set("billentry",json.valueToTree(lines));actual.put("trdbillno","OTHER");
        assertFalse(PurchaseLineMapping.matches(actual,request,json));
    }
}
