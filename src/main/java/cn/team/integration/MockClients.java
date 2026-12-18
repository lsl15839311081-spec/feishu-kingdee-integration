package cn.team.integration;

import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import cn.team.integration.Models.*;

@Service
@ConditionalOnProperty(name="integration.mode", havingValue="mock")
class MockClients implements FeishuClient, KingdeeClient {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final cn.team.integration.business.supply.MockInventoryService inventory;
    MockClients(JdbcTemplate db, ObjectMapper json,
            cn.team.integration.business.supply.MockInventoryService inventory) {
        this.db = db;
        this.json = json;
        this.inventory = inventory;
    }

    Approval trigger(Approval a) {
        a.validate();
        String payload = encode(a);
        db.update("INSERT INTO mock_approval(instance_id,payload) VALUES(?,?) ON DUPLICATE KEY UPDATE payload=?",
                a.instanceId(), payload, payload);
        return a;
    }

    public Approval getApproval(String id) {
        return read("SELECT payload FROM mock_approval WHERE instance_id=?", id, Approval.class).orElseThrow();
    }

    @org.springframework.transaction.annotation.Transactional
    public Document save(DocumentRequest request) { return insert(request, null); }

    @org.springframework.transaction.annotation.Transactional
    public Document saveForApproval(DocumentRequest request) { return insert(request, request.instanceId()); }

    public Optional<Document> findByApproval(String id) {
        return read("SELECT payload FROM mock_document WHERE external_ref=?", id, Document.class);
    }

    private Document insert(DocumentRequest request, String ref) {
        if (request == null || Models.invalidId(request.instanceId()) || request.businessType()==null || request.fields()==null)
            throw new IllegalArgumentException();
        var doc = new Document("MOCK-" + UUID.randomUUID(), request, "SAVED");
        db.update("INSERT INTO mock_document(document_no,external_ref,payload) VALUES(?,?,?)",
                doc.documentNo(), ref, encode(doc));
        if (request.businessType() == Business.INVENTORY) inventory.apply(request, doc.documentNo());
        return doc;
    }

    public Document getDocument(String no) {
        return read("SELECT payload FROM mock_document WHERE document_no=?", no, Document.class).orElseThrow();
    }

    private <T> Optional<T> read(String sql, String key, Class<T> type) {
        return db.query(sql, (rs,n) -> {
            try { return json.readValue(rs.getString(1), type); }
            catch (JsonProcessingException e) { throw new IllegalStateException("Invalid stored JSON", e); }
        }, key).stream().findFirst();
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException(e); }
    }

}
