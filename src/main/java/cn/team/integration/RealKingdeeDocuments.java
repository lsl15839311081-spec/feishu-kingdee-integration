package cn.team.integration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Objects;
import java.util.function.Predicate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Shared save/readback sequence. Callers supply their verified ERP lookup contract and business validation. */
@Service
@ConditionalOnProperty(name="integration.real-test.enabled",havingValue="true")
public class RealKingdeeDocuments {
    private final EnterpriseApiClient api;

    public RealKingdeeDocuments(EnterpriseApiClient api) { this.api=api; }

    @FunctionalInterface
    public interface Lookup {
        JsonNode find() throws Exception;
    }

    public JsonNode saveAndReadback(String path, Object request, String idempotencyKey,
                                    Lookup lookup, Predicate<JsonNode> matches) throws Exception {
        Objects.requireNonNull(lookup);
        Objects.requireNonNull(matches);
        JsonNode found=lookup.find();
        if(found==null) {
            try {
                api.saveKingdee(path,request,idempotencyKey);
            } catch(InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw ex;
            } catch(Exception uncertain) {
                // A timeout may occur after the ERP commits. Reconcile without sending a second write.
                found=lookup.find();
                if(found==null) throw uncertain;
            }
            if(found==null) found=lookup.find();
        }
        if(found==null || !matches.test(found)) throw new IllegalStateException("金蝶单据回查未匹配");
        return found;
    }
}
