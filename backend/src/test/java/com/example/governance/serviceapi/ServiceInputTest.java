package com.example.governance.serviceapi;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceInputTest {
    private final List<ServiceInput.Parameter> specs = List.of(
        new ServiceInput.Parameter("customerId", "STRING", true),
        new ServiceInput.Parameter("amount", "DECIMAL", false));

    @Test void preservesUntrustedTextAsValueAndDefaultsPaging() {
        String injection = "x' OR 1=1 --";
        var result = ServiceInput.parse(specs, Map.of("customerId", injection), 100);
        assertEquals(injection, result.values().get("customerId"));
        assertEquals(1, result.page());
        assertEquals(20, result.size());
    }

    @Test void validatesTypesLimitsAndUnknownParameters() {
        var result = ServiceInput.parse(specs, Map.of("customerId", "001", "amount", "12.30", "page", "2", "size", "25"), 100);
        assertEquals("001", result.values().get("customerId"));
        assertEquals(new BigDecimal("12.30"), result.values().get("amount"));
        assertEquals(2, result.page());
        assertEquals(25, result.size());
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of(), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "page", "0"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "size", "101"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "extra", "x"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", "1", "amount", "1e9999"), 100));
        assertThrows(IllegalArgumentException.class, () -> ServiceInput.parse(specs, Map.of("customerId", List.of("a", "b")), 100));
    }
}
