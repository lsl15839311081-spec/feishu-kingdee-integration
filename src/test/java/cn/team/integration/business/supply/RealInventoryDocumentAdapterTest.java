package cn.team.integration.business.supply;

import cn.team.integration.EnterpriseApiClient;
import cn.team.integration.Models.ApprovalStatus;
import com.fasterxml.jackson.databind.node.NullNode;
import java.math.BigDecimal;
import java.net.http.HttpTimeoutException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static cn.team.integration.business.supply.RealInventoryDocumentAdapter.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RealInventoryDocumentAdapterTest {
    final EnterpriseApiClient api=mock(EnterpriseApiClient.class);
    final Mapping mapping=mock(Mapping.class);
    final Availability availability=mock(Availability.class);
    final Paths paths=new Paths("/v2/TEST/list","/v2/TEST/save");
    final Command command=new Command("APPROVAL","ORG","WH",Direction.OUT,List.of(new Line("MAT","PCS",new BigDecimal("2"))));
    final Existing document=new Existing("ID","NO","DRAFT",command);
    RealInventoryDocumentAdapter adapter() throws Exception {
        when(mapping.lookupRequest(any())).thenReturn(Map.of("source","APPROVAL"));
        when(mapping.saveRequest(any())).thenReturn(Map.of("testOnly",true));
        when(mapping.sourceReferenceIsUnique()).thenReturn(true);
        when(api.queryKingdee(anyString(),any())).thenReturn(NullNode.instance);
        when(availability.available(anyString(),anyString(),anyString(),anyString())).thenReturn(new BigDecimal("20"));
        return new RealInventoryDocumentAdapter(api,paths,mapping,availability);
    }
    @Test void existingDocumentIsReturnedWithoutSaving() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(document),true));
        assertEquals(State.SAVED,adapter.receive(command,ApprovalStatus.APPROVED).state());
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void responseLossIsReconciledWithoutSecondSave() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(),true),new Lookup(List.of(document),true));
        when(api.saveKingdee(anyString(),any(),anyString())).thenThrow(new HttpTimeoutException("test timeout"));
        assertEquals(State.SAVED,adapter.receive(command,ApprovalStatus.APPROVED).state());
        verify(api,times(1)).saveKingdee(anyString(),any(),anyString());
    }
    @Test void successfulResponseWithoutQueryConfirmationIsUnknown() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(),true));
        assertEquals(State.UNKNOWN,adapter.receive(command,ApprovalStatus.APPROVED).state());
        verify(api,times(1)).saveKingdee(anyString(),any(),anyString());
    }
    @Test void incompleteLookupPreventsSaving() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(),false));
        assertThrows(IllegalStateException.class,()->adapter.receive(command,ApprovalStatus.APPROVED));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void rejectionDoesNotSaveAndExistingCancellationNeedsReview() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(),true),new Lookup(List.of(document),true));
        assertEquals(State.SKIPPED,adapter.receive(command,ApprovalStatus.REJECTED).state());
        assertEquals(State.REVIEW_REQUIRED,adapter.receive(command,ApprovalStatus.CANCELED).state());
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void duplicateDocumentsAndChangedWarehouseNeedReview() throws Exception {
        var adapter=adapter(); var changed=new Command("APPROVAL","ORG","OTHER",Direction.OUT,command.lines());
        when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(document,document),true),
                new Lookup(List.of(new Existing("ID","NO","DRAFT",changed)),true));
        assertEquals(State.REVIEW_REQUIRED,adapter.receive(command,ApprovalStatus.APPROVED).state());
        assertEquals(State.REVIEW_REQUIRED,adapter.receive(command,ApprovalStatus.APPROVED).state());
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void unconfirmedUniquenessStopsBeforeSave() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(),true));
        when(mapping.sourceReferenceIsUnique()).thenReturn(false);
        assertThrows(IllegalStateException.class,()->adapter.receive(command,ApprovalStatus.APPROVED));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
    @Test void duplicateLinesAreNormalizedWithoutLosingUnit() {
        var merged=new Command("APPROVAL","ORG","WH",Direction.OUT,List.of(
                new Line("MAT","PCS",new BigDecimal("1.0")),new Line("MAT","PCS",new BigDecimal("1.00"))));
        assertEquals(command,merged);
    }
    @Test void shortagePreventsOutboundSave() throws Exception {
        var adapter=adapter(); when(mapping.readLookup(any())).thenReturn(new Lookup(List.of(),true));
        when(availability.available(anyString(),anyString(),anyString(),anyString())).thenReturn(BigDecimal.ONE);
        assertThrows(IllegalStateException.class,()->adapter.receive(command,ApprovalStatus.APPROVED));
        verify(api,never()).saveKingdee(anyString(),any(),anyString());
    }
}
