package cn.team.integration;

import java.util.Map;

public final class Models {
    private Models() {}
    public enum Business { EXPENSE, PAYMENT, PROCUREMENT, INVENTORY, ASSET, BUDGET }
    public enum ApprovalStatus { APPROVED, REJECTED, CANCELED }
    public record Approval(String instanceId, Business businessType, ApprovalStatus status,
                           String applicantId, Map<String,Object> fields) {}
    public record DocumentRequest(String instanceId, Business businessType, Map<String,Object> fields) {}
    public record Document(String documentNo, DocumentRequest source, String status) {}
}
