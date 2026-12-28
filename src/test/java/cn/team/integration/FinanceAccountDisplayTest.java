package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FinanceAccountDisplayTest {
    private final ObjectMapper json = new ObjectMapper();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RealApprovalCapture capture = new RealApprovalCapture(
            null, db, json, null, null, null, null, "purchase", null);
    private static final String MASK = "已提供（明细请在飞书查看）";

    @Test
    void masksAccountFieldsBeforeSerializationIncludingNestedRows() throws Exception {
        String form = """
            [{"name":"银行账户","type":"account","value":{"number":"secret-object"}},
             {"name":"银行账号","type":"input","value":"secret-number"},
             {"name":"账户名称","type":"text","value":"secret-name"},
             {"name":"开户银行","type":"textarea","value":"secret-bank"},
             {"name":"其他","id":"widget17980893376640001","type":"input","value":"secret-renamed"},
             {"name":"银行账号","type":"input","value":" "},
             {"name":"明细","type":"fieldList","value":[[
               {"name":"收款银行帐号","type":"number","value":123456789},
               {"name":"付款金额","type":"amount","value":163},
               {"name":"付款事由","type":"input","value":"验收"}]]}]
            """;
        for (String business : List.of("EXPENSE", "PAYMENT")) {
            var payload = json.writeValueAsString(Map.of("form", business.equals("PAYMENT") ? form : json.readTree(form)));
            when(db.queryForList(anyString(), eq("id"), eq("purchase"))).thenReturn(List.of(
                    Map.of("business_type", business, "raw_payload", payload)));
            var detail = json.valueToTree(capture.detail("id"));
            assertThat(detail.toString()).doesNotContain("secret", "123456789").contains("验收", "163");
            for (int i=0; i<5; i++) assertThat(detail.at("/fields/"+i+"/value").asText()).isEqualTo(MASK);
            assertThat(detail.at("/fields/5/value").asText()).isEqualTo("—");
            assertThat(detail.at("/fields/6/rows/0/0/value").asText()).isEqualTo(MASK);
        }
    }

    @Test
    void paymentListDoesNotTreatBankDataAsAnExpenseItem() {
        assertThat(capture.paymentSummary("""
                {"form":[{"type":"fieldList","value":[[
                    {"name":"费用项目","id":"widget17982211403580001","value":"secret"},
                    {"name":"费用项目","value":"办公费"}]]}]}
                """)).containsEntry("expense_items", "办公费");
    }
}
