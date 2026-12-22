package cn.team.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RealKingdeeDocumentsTest {
    private final ObjectMapper json=new ObjectMapper();
    private final EnterpriseApiClient api=mock(EnterpriseApiClient.class);
    private final RealKingdeeDocuments service=new RealKingdeeDocuments(api);

    @Test
    void existingDocumentDoesNotCauseAnotherWrite() throws Exception {
        var row=json.createObjectNode().put("id","1");
        assertEquals(row,service.saveAndReadback("/v2/test",Map.of(),"key",()->row,r->true));
        verifyNoInteractions(api);
    }

    @Test
    void uncertainSaveIsReconciledWithoutRepeating() throws Exception {
        var row=json.createObjectNode().put("id","1");
        when(api.saveKingdee(anyString(),any(),anyString())).thenThrow(new IllegalStateException("uncertain"));
        var calls=new AtomicInteger();
        assertEquals(row,service.saveAndReadback("/v2/test",Map.of(),"key",
                ()->calls.getAndIncrement()==0?null:row,r->true));
        verify(api,times(1)).saveKingdee(anyString(),any(),anyString());
    }

    @Test
    void incompleteLookupStopsBeforeWrite() {
        assertThrows(IllegalStateException.class,()->service.saveAndReadback("/v2/test",Map.of(),"key",
                ()->{throw new IllegalStateException("incomplete");},r->true));
        verifyNoInteractions(api);
    }
    @Test
    void submissionChecksIdentityAndDoesNotRepeatCompletedOperation() throws Exception {
        var draft=json.createObjectNode().put("id","1").put("status","DRAFT");
        var submitted=json.createObjectNode().put("id","1").put("status","SUBMITTED");
        var calls=new AtomicInteger();
        RealKingdeeDocuments.Lookup lookup=()->calls.getAndIncrement()==0?draft:submitted;
        var result=service.submitAndReadback("/v2/test/submit",Map.of(),"submit-key",lookup,
                row->row.path("id").asText().equals("1"),row->row.path("status").asText().equals("DRAFT"),
                row->row.path("status").asText().equals("SUBMITTED"));
        assertEquals(submitted,result);
        assertEquals(submitted,service.submitAndReadback("/v2/test/submit",Map.of(),"submit-key",()->submitted,
                row->true,row->false,row->true));
        verify(api,times(1)).saveKingdee(anyString(),any(),anyString());
    }
}