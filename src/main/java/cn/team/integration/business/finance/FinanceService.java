package cn.team.integration.business.finance;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class FinanceService {
    private static final Set<String> EXPENSE_TYPES = Set.of("TRAVEL", "MEETING_TRAINING", "GENERAL");
    private final FeishuClient feishu;

    public FinanceService(FeishuClient feishu) {
        this.feishu = feishu;
    }

    /** Loads an approval for this module before business-specific processing. */
    public Approval loadApproval(String instanceId) {
        Approval approval = feishu.getApproval(instanceId);
        if (!supports(approval.businessType())) {
            throw new IllegalArgumentException("Expected EXPENSE or PAYMENT");
        }
        return approval;
    }

    public static boolean supports(Business business) {
        return business == Business.EXPENSE || business == Business.PAYMENT;
    }

    /** Maps normalized mock fields to the common document contract. */
    public DocumentRequest mapDocument(Approval approval) {
        if (!supports(approval.businessType()) || approval.status() != ApprovalStatus.APPROVED) {
            return null;
        }
        Map<String, Object> source = approval.fields();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("applicantId", approval.applicantId());
        BigDecimal amount = positiveAmount(source.get("amount"));
        fields.put("amount", source.get("amount"));
        String expenseType = null;
        if (approval.businessType() == Business.EXPENSE) {
            expenseType = requiredText(source.get("expenseType"), "expenseType");
            if (!EXPENSE_TYPES.contains(expenseType)) {
                throw new IllegalArgumentException("Unknown expenseType");
            }
            fields.put("expenseType", expenseType);
            copyText(source, fields, "currency");
        } else {
            copyText(source, fields, "supplierCode");
            if (source.containsKey("currency")) {
                copyText(source, fields, "currency");
            }
        }
        var lines = source.containsKey("details")
                ? mapDetails(source.get("details"), expenseType, amount)
                : List.<Map<String, Object>>of();
        fields.put("invoiceNumbers", FinanceInvoices.numbers(source.getOrDefault("invoiceNumbers", List.of())));
        // The target remains unset until the customer's test-account form identifiers are confirmed.
        return new DocumentRequest(approval.instanceId(), approval.businessType(), fields, null, lines);
    }

    private static List<Map<String, Object>> mapDetails(Object value, String expenseType, BigDecimal expected) {
        if (!(value instanceof List<?> rows) || rows.isEmpty()) {
            throw new IllegalArgumentException("details must be a nonempty array");
        }
        BigDecimal total = BigDecimal.ZERO;
        var details = new ArrayList<Map<String, Object>>(rows.size());
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> input)) {
                throw new IllegalArgumentException("Each detail must be an object");
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            if ("TRAVEL".equals(expenseType)) {
                BigDecimal subtotal = BigDecimal.ZERO;
                for (String field : List.of("transportAmount", "lodgingAmount", "otherAmount")) {
                    if (input.containsKey(field)) {
                        BigDecimal component = decimal(input.get(field));
                        if (component.signum() < 0) {
                            throw new IllegalArgumentException(field + " must be nonnegative");
                        }
                        subtotal = subtotal.add(component);
                        detail.put(field, input.get(field));
                    }
                }
                if (subtotal.signum() <= 0) {
                    throw new IllegalArgumentException("A travel detail must have a positive subtotal");
                }
                total = total.add(subtotal);
            } else {
                copyText(input, detail, "MEETING_TRAINING".equals(expenseType) ? "expenseCategory" : "expenseItem");
                if (expenseType == null) {
                    copyText(input, detail, "paymentReason");
                }
                total = total.add(positiveAmount(input.get("amount")));
                detail.put("amount", input.get("amount"));
            }
            details.add(detail);
        }
        if (total.compareTo(expected) != 0) {
            throw new IllegalArgumentException("Detail amounts must match the approval amount");
        }
        return details;
    }

    private static void copyText(Map<?, ?> source, Map<String, Object> target, String key) {
        target.put(key, requiredText(source.get(key), key));
    }

    static String requiredText(Object value, String field) {
        if (value instanceof String text && !text.isBlank()) {
            return text.strip();
        }
        throw new IllegalArgumentException(field + " must be nonblank text");
    }

    private static BigDecimal positiveAmount(Object value) {
        BigDecimal amount = decimal(value);
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        return amount;
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        throw new IllegalArgumentException("Amount must be a number");
    }
}
