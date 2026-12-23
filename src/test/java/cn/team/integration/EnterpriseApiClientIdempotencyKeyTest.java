package cn.team.integration;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EnterpriseApiClientIdempotencyKeyTest {
    @Test void longBusinessKeysAreShrunkDeterministicallyIntoKingdeeLimit() {
        String original="PURCHASE_OUTBOUND:0D2AF820-A11C-4CC3-BEDA-18CE6E427F88:AUDIT";
        assertTrue(original.length()>48);
        String key=EnterpriseApiClient.safeIdempotencyKey(original);
        assertEquals(32,key.length());
        assertTrue(key.matches("[0-9a-f]{32}"));
        assertEquals(key,EnterpriseApiClient.safeIdempotencyKey(original));
        assertNotEquals(key,EnterpriseApiClient.safeIdempotencyKey(original+"-other"));
    }

    @Test void keysAlreadyWithinKingdeeLimitRemainUnchanged() {
        assertEquals("FKTEST-1111111122223333",EnterpriseApiClient.safeIdempotencyKey("FKTEST-1111111122223333"));
        String exactly48="x".repeat(48);
        assertEquals(exactly48,EnterpriseApiClient.safeIdempotencyKey(exactly48));
        assertEquals(32,EnterpriseApiClient.safeIdempotencyKey("x".repeat(49)).length());
    }
}
