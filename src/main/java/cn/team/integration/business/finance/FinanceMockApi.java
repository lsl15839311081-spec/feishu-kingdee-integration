package cn.team.integration.business.finance;

import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestController
@RequestMapping("/mock/finance/invoices")
@ConditionalOnProperty(name = "integration.mode", havingValue = "mock")
class FinanceMockApi {
    private final FinanceInvoices invoices;

    FinanceMockApi(FinanceInvoices invoices) {
        this.invoices = invoices;
    }

    record InvoiceCheck(String instanceId, Object invoiceNumbers) {}
    record InvoiceText(String instanceId, Object text) {}

    @PostMapping("/check")
    Map<String, Boolean> check(@RequestBody InvoiceCheck input) {
        invoices.checkAvailability(input.instanceId(), FinanceInvoices.numbers(input.invoiceNumbers()));
        return Map.of("available", true);
    }

    @PostMapping("/extract-and-check")
    Map<String, Object> extractAndCheck(@RequestBody InvoiceText input) {
        String number = FinanceInvoices.extractNumber(input.text());
        invoices.checkAvailability(input.instanceId(), List.of(number));
        return Map.of("invoiceNumber", number, "available", true);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT", "message", error.getMessage()));
    }
}

@RestControllerAdvice
@ConditionalOnProperty(name = "integration.mode", havingValue = "mock")
class FinanceMockErrors {
    @ExceptionHandler(FinanceInvoices.DuplicateInvoiceException.class)
    ResponseEntity<Map<String, String>> duplicateInvoice() {
        return ResponseEntity.status(409).body(Map.of("code", "DUPLICATE_INVOICE", "message", "Invoice already used"));
    }
}
