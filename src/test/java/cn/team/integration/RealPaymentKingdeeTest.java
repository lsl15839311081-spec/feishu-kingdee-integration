package cn.team.integration;

import cn.team.integration.business.finance.FinanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class RealPaymentKingdeeTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void configuredPaymentDraftAcceptsAnInstanceWithoutAnAllowlist() throws Exception {
        var api = mock(EnterpriseApiClient.class);
        var config = json.createObjectNode();
        when(api.config("payment-kingdee.json")).thenReturn(config);
        var payment = org.mockito.Mockito.spy(new RealPaymentKingdee(api, json));
        var draft = json.readTree("{\"kingdeeDraft\":{}}");
        var document = new Models.DocumentRequest("TEST-PAYMENT", Models.Business.PAYMENT,
                Map.of("amount", BigDecimal.ONE, "applyingOrgCode", "TEST-ORG"), null,
                List.of(Map.of("payeeType", "测试付款方")));
        var expected = new RealPaymentKingdee.Payment("TEST-PAYMENT", BigDecimal.ONE, "测试付款方", "", "TEST-ORG");
        org.mockito.Mockito.doReturn(null).when(payment).run(
                org.mockito.ArgumentMatchers.eq(expected), org.mockito.ArgumentMatchers.eq(config),
                org.mockito.ArgumentMatchers.any());

        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> payment.saveDraft(document, json.createObjectNode()));
        payment.saveDraft(document, draft);
        org.mockito.Mockito.verify(payment).run(
                org.mockito.ArgumentMatchers.eq(expected), org.mockito.ArgumentMatchers.eq(config),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void paymentOverrideKeepsPackagedWidgetsAndVerifiesApprovedInstanceWithoutAnErpWrite() throws Exception {
        var api = mock(EnterpriseApiClient.class);
        var sample = json.readTree(Path.of("examples/simulated-approval-samples/payment.json").toFile());
        var approval = (ObjectNode) sample.path("details");
        var form = (ArrayNode) approval.path("form");
        for (var widget : form) {
            if ("widget16510493228640001".equals(widget.path("id").asText())) {
                ((ObjectNode) widget).putObject("value").put("accountId", "TEST-ACCOUNT-REFERENCE");
            }
        }
        var overrides = json.createObjectNode();
        overrides.putObject(RealPaymentKingdee.TEST_APPROVAL_CODE)
                .putObject("fieldValuePointers").put("bankAccountRef", "/accountId");
        when(api.config("finance-preview.json")).thenReturn(overrides);
        when(api.config("payment-kingdee.json")).thenReturn(json.createObjectNode());
        when(api.readApproval("MOCK-PAYMENT")).thenReturn(approval);

        var foundation = org.mockito.Mockito.mock(FoundationMappings.class);
        org.mockito.Mockito.when(foundation.resolveApproval(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new FoundationMappings.ApprovalCodes("", "", ""));
        var dispatch = new RealBusinessDispatch(api, null, json, new FinanceService(null), null, null, foundation);
        var delivery = new CommonDeliveryApi(null, null, api, dispatch, null, foundation);
        assertEquals(Map.of("state", "PAYMENT_FIELDS_MAPPED"), delivery.checkFinance("MOCK-PAYMENT"));
        org.mockito.Mockito.verify(api).config("finance-preview.json");
        org.mockito.Mockito.verify(api).pointsToKingdeeTestAccount();
        org.mockito.Mockito.verify(api).readApproval("MOCK-PAYMENT");
        org.mockito.Mockito.verify(api).config("payment-kingdee.json");
        verifyNoMoreInteractions(api);
    }
}
