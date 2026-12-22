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
        if(found==null) found=writeAndReadback(path,request,idempotencyKey,lookup::find);
        if(found==null || !matches.test(found)) throw new IllegalStateException("金蝶单据回查未匹配");
        return found;
    }

    @FunctionalInterface
    public interface TypedLookup<T> {
        T find() throws Exception;
    }

    /** One remote mutation followed by readback, including uncertain responses. */
    public <T> T writeAndReadback(String path, Object request, String key, TypedLookup<T> lookup) throws Exception {
        try {
            api.saveKingdee(path,request,key);
        } catch(InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch(Exception uncertain) {
            // The write may have committed. Check the result instead of repeating it.
        }
        return lookup.find();
    }

    /** Submit an already verified document using the caller's validated submit contract. */
    public JsonNode submitAndReadback(String path, Object request, String key, Lookup lookup,
            Predicate<JsonNode> identity, Predicate<JsonNode> readyToSubmit, Predicate<JsonNode> submitted) throws Exception {
        JsonNode before = lookup.find();
        if (before == null || !identity.test(before)) throw new IllegalStateException("Cannot identify Kingdee document");
        if (submitted.test(before)) return before;
        if (!readyToSubmit.test(before)) throw new IllegalStateException("Kingdee document is not eligible for submission");
        JsonNode after = writeAndReadback(path, request, key, lookup::find);
        if (after == null || !identity.test(after) || !submitted.test(after)) {
            throw new IllegalStateException("Kingdee submission has not been verified");
        }
        return after;
    }
}