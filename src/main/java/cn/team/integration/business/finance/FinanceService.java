package cn.team.integration.business.finance;

import cn.team.integration.FeishuClient;
import cn.team.integration.Models.Approval;
import cn.team.integration.Models.ApprovalStatus;
import cn.team.integration.Models.Business;
import cn.team.integration.Models.DocumentRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class FinanceService {
    private static final Set<String> EXPENSE_TYPES = Set.of("TRAVEL", "MEETING_TRAINING", "GENERAL");
    private static final List<String> TRAVEL_EXTRAS =
            List.of("mealAllowance", "localTransportAllowance", "additionalExpenseAmount");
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
        copyReferences(source, fields, "attachmentRefs");
        copyReferences(source, fields, "relatedApprovalRefs");
        String expenseType = null;
        if (approval.businessType() == Business.EXPENSE) {
            expenseType = requiredText(source.get("expenseType"), "expenseType");
            if (!EXPENSE_TYPES.contains(expenseType)) {
                throw new IllegalArgumentException("Unknown expenseType");
            }
            fields.put("expenseType", expenseType);
            copyText(source, fields, "currency");
            copyOptionalText(source, fields, "expenseReason", "applicationDate",
                    "expenseCompanyCode", "expenseDepartmentCode");
            if (source.containsKey("payees")) {
                fields.put("payees", mapPayees(source.get("payees")));
            }
            if ("MEETING_TRAINING".equals(expenseType)) {
                copyOptionalText(source, fields, "approvalSerialNo");
                copyOptionalYesNo(source, fields, "requiresLeaderApproval");
                copyOptionalYesNo(source, fields, "submittedOnBehalf");
            }
        } else {
            copyOptionalText(source, fields, "supplierCode", "bankAccountRef", "currency", "paymentControl", "paymentDate");
            if (!fields.containsKey("supplierCode") && !fields.containsKey("bankAccountRef")) {
                throw new IllegalArgumentException("Expected supplierCode or bankAccountRef");
            }
        }
        boolean hasTravelExtras = false;
        BigDecimal includedTravelAmount = BigDecimal.ZERO;
        if ("TRAVEL".equals(expenseType)) {
            copyOptionalText(source, fields, "travelRequestRef", "projectName",
                    "additionalExpenseReason", "travelTypeCode");
            for (String key : TRAVEL_EXTRAS) {
                if (source.containsKey(key) && copyNonnegativeAmount(source, fields, key).signum() > 0) {
                    hasTravelExtras = true;
                }
            }
            if (hasTravelExtras || source.containsKey("includedTravelExtras")) {
                includedTravelAmount = mapIncludedTravelExtras(source, fields);
            }
        }
        BigDecimal expectedDetailTotal = amount.subtract(includedTravelAmount);
        List<Map<String, Object>> lines = List.of();
        if (source.containsKey("details")) {
            lines = mapDetails(source.get("details"), expenseType, expectedDetailTotal, hasTravelExtras);
        } else if (hasTravelExtras && expectedDetailTotal.signum() != 0) {
            throw new IllegalArgumentException("Detail amounts and included travel extras must match the approval amount");
        }
        fields.put("invoiceNumbers", FinanceInvoices.numbers(source.getOrDefault("invoiceNumbers", List.of())));
        // The target remains unset until the customer's test-account form identifiers are confirmed.
        return new DocumentRequest(approval.instanceId(), approval.businessType(), fields, null, lines);
    }

    private static BigDecimal mapIncludedTravelExtras(Map<String, Object> source, Map<String, Object> fields) {
        if (!(source.get("includedTravelExtras") instanceof List<?> included)) {
            throw new IllegalArgumentException("Specify includedTravelExtras when separate travel amounts are provided");
        }
        var selected = new HashSet<String>();
        for (Object entry : included) {
            String key = requiredText(entry, "includedTravelExtras entry");
            if (!TRAVEL_EXTRAS.contains(key) || !fields.containsKey(key) || !selected.add(key)) {
                throw new IllegalArgumentException("includedTravelExtras must contain distinct travel amount fields present on the approval");
            }
        }
        var ordered = TRAVEL_EXTRAS.stream().filter(selected::contains).toList();
        fields.put("includedTravelExtras", ordered);
        return ordered.stream().map(key -> decimal(fields.get(key))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static List<Map<String, Object>> mapDetails(Object value, String expenseType, BigDecimal expected,
                                                        boolean hasTravelExtras) {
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
                        subtotal = subtotal.add(copyNonnegativeAmount(input, detail, field));
                    }
                }
                if (subtotal.signum() == 0 && !hasTravelExtras) {
                    throw new IllegalArgumentException("A travel detail must have a positive subtotal");
                }
                copyOptionalText(input, detail, "departureDate", "departureLocation", "arrivalDate",
                        "arrivalLocation", "transportMethod", "travelArea", "seatGrade",
                        "expenseItem", "expenseItemCode", "expenseDate");
                copyOptionalAmounts(input, detail, "amountExcludingTax", "taxAmount", "taxRate");
                detail.put("amount", subtotal);
                if (input.containsKey("travelerCount")) {
                    BigDecimal count = positiveAmount(input.get("travelerCount"));
                    if (count.stripTrailingZeros().scale() > 0) {
                        throw new IllegalArgumentException("travelerCount must be a positive integer");
                    }
                    detail.put("travelerCount", input.get("travelerCount"));
                }
                total = total.add(subtotal);
            } else {
                copyText(input, detail, "MEETING_TRAINING".equals(expenseType) ? "expenseCategory" : "expenseItem");
                if (expenseType == null) {
                    copyText(input, detail, "paymentReason");
                    for (String field : List.of("payeeType", "payeeCode")) {
                        if (input.containsKey(field)) {
                            detail.put(field, input.get(field));
                        }
                    }
                } else {
                    copyOptionalText(input, detail, "expenseItemCode", "expenseDate");
                    copyOptionalAmounts(input, detail, "amountExcludingTax", "taxAmount", "taxRate");
                    if ("GENERAL".equals(expenseType)) {
                        copyOptionalText(input, detail, "businessPurpose");
                    }
                }
                total = total.add(positiveAmount(input.get("amount")));
                detail.put("amount", input.get("amount"));
            }
            copyOptionalText(input, detail, "remark");
            copyReferences(input, detail, "attachmentRefs");
            details.add(detail);
        }
        if (total.compareTo(expected) != 0) {
            throw new IllegalArgumentException("Detail amounts and any included travel extras must match the approval amount");
        }
        return details;
    }

    private static List<Map<String, Object>> mapPayees(Object value) {
        if (!(value instanceof List<?> rows)) {
            throw new IllegalArgumentException("payees must be an array");
        }
        var payees = new ArrayList<Map<String, Object>>(rows.size());
        for (Object row : rows) {
            if (!(row instanceof Map<?, ?> input)) {
                throw new IllegalArgumentException("Each payee must be an object");
            }
            Map<String, Object> payee = new LinkedHashMap<>();
            copyText(input, payee, "payeeRef");
            copyOptionalText(input, payee, "paymentMethod");
            copyOptionalAmounts(input, payee, "amount");
            payees.add(payee);
        }
        return payees;
    }

    private static void copyText(Map<?, ?> source, Map<String, Object> target, String key) {
        target.put(key, requiredText(source.get(key), key));
    }

    private static void copyOptionalText(Map<?, ?> source, Map<String, Object> target, String... keys) {
        for (String key : keys) {
            if (source.containsKey(key)) {
                copyText(source, target, key);
            }
        }
    }

    private static void copyOptionalYesNo(Map<String, Object> source, Map<String, Object> target, String key) {
        if (!source.containsKey(key)) {
            return;
        }
        Object value = source.get(key);
        if (value instanceof Boolean flag) {
            target.put(key, flag);
        } else if (value instanceof String label && "是".equals(label.strip())) {
            target.put(key, true);
        } else if (value instanceof String label && "否".equals(label.strip())) {
            target.put(key, false);
        } else {
            throw new IllegalArgumentException(key + " must be a boolean or a displayed yes/no label");
        }
    }

    private static void copyReferences(Map<?, ?> source, Map<String, Object> target, String key) {
        if (!source.containsKey(key)) {
            return;
        }
        if (!(source.get(key) instanceof List<?> refs)) {
            throw new IllegalArgumentException(key + " must be an array");
        }
        var values = refs.stream().map(ref -> requiredText(ref, key)).toList();
        if (!values.isEmpty()) {
            target.put(key, values);
        }
    }

    private static BigDecimal copyNonnegativeAmount(Map<?, ?> source, Map<String, Object> target, String key) {
        BigDecimal value = decimal(source.get(key));
        if (value.signum() < 0) {
            throw new IllegalArgumentException(key + " must be nonnegative");
        }
        target.put(key, source.get(key));
        return value;
    }

    private static void copyOptionalAmounts(Map<?, ?> source, Map<String, Object> target, String... keys) {
        for (String key : keys) {
            if (source.containsKey(key)) {
                copyNonnegativeAmount(source, target, key);
            }
        }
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
