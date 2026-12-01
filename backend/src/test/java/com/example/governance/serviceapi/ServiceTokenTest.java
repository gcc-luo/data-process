package com.example.governance.serviceapi;

import java.util.HashSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceTokenTest {
    @Test void generatesDistinctCanonicalSecretsAndStableDigests() {
        var digests = new HashSet<String>();
        for (int i = 0; i < 100; i++) {
            var issued = ServiceToken.issue();
            assertTrue(issued.token().matches("[A-Za-z0-9_-]{43}"));
            assertEquals(64, issued.digest().length());
            assertEquals(issued.digest(), ServiceToken.digest(issued.token()));
            assertTrue(digests.add(issued.digest()));
            assertFalse(issued.toString().contains(issued.token()));
        }
    }

    @Test void rejectsMalformedAndNonCanonicalValues() {
        for (String value : new String[]{"", "Bearer x", "a".repeat(42), "a".repeat(44),
                "a".repeat(42) + "!", "a".repeat(42) + "B"}) {
            assertThrows(IllegalArgumentException.class, () -> ServiceToken.digest(value));
        }
        assertThrows(IllegalArgumentException.class, () -> ServiceToken.digest(null));
    }
}
