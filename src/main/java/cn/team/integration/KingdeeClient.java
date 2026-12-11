package cn.team.integration;

import cn.team.integration.Models.*;

public interface KingdeeClient {
    Document save(DocumentRequest request);
    Document getDocument(String documentNo);
}
