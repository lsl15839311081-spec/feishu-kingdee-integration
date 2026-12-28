package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PaymentSummaryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final RealApprovalCapture capture = new RealApprovalCapture(
            null, null, json, null, null, null, null, "", null);

    @Test
    void readsBothFormEncodingsAndKeepsDistinctItemsInOrder() throws Exception {
        String form = """
            [{"type":"fieldList","value":[
               [{"name":"费用项目","value":"办公费"},{"name":"付款事由","value":"验收"}],
               [{"id":"widget17924595150330001","value":"差旅费"}],
               [{"name":"费用项目","value":"办公费"}]]},
             {"name":"付款控制","value":"预付30%，货到付款70%"}]
            """;
        var expected = Map.of("expense_items","办公费、差旅费","payment_control","预付30%，货到付款70%");
        assertEquals(expected, capture.paymentSummary(json.writeValueAsString(Map.of("form",form))));
        assertEquals(expected, capture.paymentSummary(json.writeValueAsString(Map.of("form",json.readTree(form)))));
    }

    @Test
    void missingAndMalformedFormsLeaveBothValuesEmpty() {
        var empty = Map.of("expense_items","","payment_control","");
        assertEquals(empty,capture.paymentSummary("{}"));
        assertEquals(empty,capture.paymentSummary("{\"form\":\"invalid\"}"));
    }
}
