package com.example.governance.serviceapi;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServicePathTest {
    @Test void acceptsOnlyCanonicalRelativePaths() {
        assertEquals("customer/orders", ServicePath.require("customer/orders"));
        for (String path : new String[]{"", "/customer", "customer/", "a//b", "a/../b",
                "a/%2f/b", "Customer", "a_b", "a?b", "a#b", "a\\b"}) {
            assertThrows(IllegalArgumentException.class, () -> ServicePath.require(path), path);
        }
        assertThrows(IllegalArgumentException.class, () -> ServicePath.require(null));
    }
}
