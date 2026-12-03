package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Expected identities were worked out separately with Python's hmac module. */
class CallIdentityTest {

    // calls.galene.key as it sits in groups/ocs.json: the base64url of the bytes 0..31.
    private static final String SECRET = GaleneTokensTest.KEY;

    @Test
    void identityIsTheHmacOfTheUid() {
        assertEquals("FXiE_hoDT9yJl72OdVXNKW", CallIdentity.of("ada", SECRET));
        assertEquals("6ke92si9M2sdwBVQwlWWEp", CallIdentity.of("niko", SECRET));
    }

    @Test
    void sameUidSameIdentity() {
        assertEquals(CallIdentity.of("ada", SECRET), CallIdentity.of("ada", SECRET));
    }

    @Test
    void differentUidsDiffer() {
        assertNotEquals(CallIdentity.of("ada", SECRET), CallIdentity.of("niko", SECRET));
    }

    @Test
    void identityHidesTheUid() {
        String identity = CallIdentity.of("ada", SECRET);

        assertFalse(identity.contains("ada"));
        assertTrue(identity.matches("[A-Za-z0-9_-]{22}"));
    }

    @Test
    void anotherSecretGivesAnotherIdentity() {
        // The base64url of the bytes 32..63.
        assertEquals("0-7QRu9C7PfwSWn_U0dekb", CallIdentity.of("ada", "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8"));
    }
}
