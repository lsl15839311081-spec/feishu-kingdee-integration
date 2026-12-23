package cn.team.integration;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EnterpriseApiClientIdempotencyKeyTest {
    @Test void everyKingdeeAttemptGetsAFreshIdWithinAllowedLength() {
        String first=EnterpriseApiClient.freshRequestId();
        String second=EnterpriseApiClient.freshRequestId();
        assertNotEquals(first,second);
        assertTrue(first.length()>=1&&first.length()<=48);
        assertTrue(first.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
        assertTrue(second.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
    }
}
