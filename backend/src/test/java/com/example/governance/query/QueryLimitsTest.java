package com.example.governance.query;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class QueryLimitsTest {
    @Test void rejectsConcurrentQueriesAndReleasesCapacityAfterCompletion() throws Exception {
        var limits = new QueryLimits(1, 7, 25);
        try (var permit = limits.acquire()) {
            assertThrows(java.sql.SQLTransientException.class, limits::acquire);
            assertEquals(7, limits.timeoutSeconds()); assertEquals(25, limits.maxRows());
        }
        try (var permit = limits.acquire()) { assertNotNull(permit); }
    }
    @Test void rejectsUnsafeLimits() {
        assertThrows(IllegalArgumentException.class, () -> new QueryLimits(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new QueryLimits(1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new QueryLimits(1, 1, 1001));
    }
}
