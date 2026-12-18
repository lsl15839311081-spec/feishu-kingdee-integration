package cn.team.integration;

import java.util.List;
import java.util.Map;

public final class Models {
    private Models() {}
    public enum Business { EXPENSE, PAYMENT, PROCUREMENT, INVENTORY, ASSET, BUDGET }
    public enum ApprovalStatus { APPROVED, REJECTED, CANCELED }
    public record Approval(String instanceId, Business businessType, ApprovalStatus status,
                           String applicantId, Map<String,Object> fields) {
        void validate() {
            if (invalidId(instanceId) || invalidId(applicantId) || businessType == null || status == null || fields == null)
                throw new IllegalArgumentException("Missing or invalid approval fields");
        }
    }

    /** ERP document identifier and optional configured subtype. */
    public record DocumentTarget(String formId, String billTypeCode) {
        public DocumentTarget {
            if (formId == null || formId.isBlank())
                throw new IllegalArgumentException("Missing Kingdee form identifier");
        }
    }
    public record DocumentRequest(String instanceId, Business businessType, Map<String,Object> fields,
                                  DocumentTarget target, List<Map<String,Object>> lines) {
        public DocumentRequest {
            lines = lines == null ? List.of() : List.copyOf(lines);
        }
        public DocumentRequest(String instanceId, Business businessType, Map<String,Object> fields) {
            this(instanceId, businessType, fields, null, List.of());
        }
    }
    public record Document(String documentNo, DocumentRequest source, String status) {}

    static boolean invalidId(String value) {
        return value == null || value.isBlank() || value.length() > 128;
    }
}
