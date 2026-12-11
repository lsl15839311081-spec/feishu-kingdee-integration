package cn.team.integration;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import cn.team.integration.Models.*;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockClients implements FeishuClient, KingdeeClient {
    private final ConcurrentHashMap<String, Approval> approvals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Document> documents = new ConcurrentHashMap<>();

    Approval trigger(Approval approval) {
        if (approval == null || blank(approval.instanceId()) || approval.businessType() == null ||
                approval.status() == null || blank(approval.applicantId()) || approval.fields() == null)
            throw new IllegalArgumentException();
        approvals.put(approval.instanceId(), approval);
        return approval;
    }

    public Approval getApproval(String instanceId) {
        return required(approvals.get(instanceId));
    }

    public Document save(DocumentRequest request) {
        if (request == null || blank(request.instanceId()) || request.businessType() == null || request.fields() == null)
            throw new IllegalArgumentException();
        var document = new Document("MOCK-" + UUID.randomUUID(), request, "SAVED");
        documents.put(document.documentNo(), document);
        return document;
    }

    public Document getDocument(String documentNo) {
        return required(documents.get(documentNo));
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static <T> T required(T value) {
        if (value == null) throw new java.util.NoSuchElementException();
        return value;
    }
}
