package cn.team.integration;

import cn.team.integration.Models.*;
import java.util.Optional;

public interface KingdeeClient {
    Document save(DocumentRequest request);
    Document getDocument(String documentNo);
    Document saveForApproval(DocumentRequest request);
    Optional<Document> findByApproval(String instanceId);
}
