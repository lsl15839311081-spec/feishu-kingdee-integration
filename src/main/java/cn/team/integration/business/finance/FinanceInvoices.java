package cn.team.integration.business.finance;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "integration.mode", havingValue = "mock")
class FinanceInvoices {
    private static final Pattern NUMBER = Pattern.compile("[0-9]{8}|[0-9]{20}");
    private static final Pattern LABELLED_NUMBER = Pattern.compile(
            "(?:发\\h*票\\h*(?:号\\h*码|号)|invoice\\h*(?:number|no\\.?))\\s*[:：]?\\s*"
                    + "([0-9][0-9\\h]*+)",
            Pattern.CASE_INSENSITIVE);
    private final JdbcTemplate db;

    FinanceInvoices(JdbcTemplate db) {
        this.db = db;
    }

    static List<String> numbers(Object value) {
        if (!(value instanceof List<?> items)) {
            throw new IllegalArgumentException("invoiceNumbers must be an array");
        }
        var numbers = new LinkedHashSet<String>();
        for (Object item : items) {
            String number = FinanceService.requiredText(item, "invoice number");
            if (!NUMBER.matcher(number).matches()) {
                throw new IllegalArgumentException("Mock invoice numbers must contain 8 or 20 digits");
            }
            if (!numbers.add(number)) {
                throw new DuplicateInvoiceException();
            }
        }
        return List.copyOf(numbers);
    }

    static String extractNumber(Object rawText) {
        String text = FinanceService.requiredText(rawText, "invoice text");
        if (text.length() > 32_000) {
            throw new IllegalArgumentException("Invoice text is too long");
        }
        var matcher = LABELLED_NUMBER.matcher(text);
        var candidates = new LinkedHashSet<String>();
        while (matcher.find()) {
            candidates.add(matcher.group(1).replaceAll("\\h", ""));
        }
        if (candidates.size() != 1 || !NUMBER.matcher(candidates.getFirst()).matches()) {
            throw new IllegalArgumentException("Expected one clearly labelled mock invoice number");
        }
        return candidates.getFirst();
    }

    void checkAvailability(String instanceId, List<String> numbers) {
        if (instanceId == null || instanceId.isBlank() || instanceId.length() > 128 || numbers.isEmpty()) {
            throw new IllegalArgumentException("Expected instanceId and at least one invoice number");
        }
        for (String number : numbers) {
            boolean used = !db.queryForList(
                    "SELECT instance_id FROM finance_invoice WHERE invoice_number=? AND instance_id<>?",
                    String.class, number, instanceId).isEmpty();
            if (used) {
                throw new DuplicateInvoiceException();
            }
        }
    }

    // Called before document creation inside the approval synchronization transaction.
    void claim(String instanceId, List<String> numbers) {
        for (String number : numbers.stream().sorted().toList()) {
            try {
                db.update("INSERT INTO finance_invoice(invoice_number,instance_id) VALUES(?,?)", number, instanceId);
            } catch (DuplicateKeyException e) {
                throw new DuplicateInvoiceException();
            }
        }
    }

    static final class DuplicateInvoiceException extends RuntimeException {}
}
