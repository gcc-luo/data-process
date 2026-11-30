package com.example.governance.workflow.catalog;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchComponents.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ComponentCatalogTest {
    private static Component component(String type, Map<String, Object> field) {
        return new Component(type, type, "SOURCE", "CAMEL", "icon", "blue", "description", true, null,
            List.of(), List.of(), List.of(field), Map.of(), OrchComponents.ExecutionMode.BOTH);
    }

    @Test void snapshotDeeplyFreezesMetadataAndDoesNotChangeAfterReplacement() {
        var options = new ArrayList<>(List.of("one"));
        var field = new LinkedHashMap<String, Object>();
        field.put("options", options);
        var catalog = new ComponentCatalog();
        var first = catalog.replace("owner", catalog.snapshot(), "v1", List.of(component("source.example", field)));
        options.add("two");
        field.put("extra", true);
        var frozen = first.find("source.example").orElseThrow().component().fields().get(0);
        assertEquals(List.of("one"), frozen.get("options"));
        assertFalse(frozen.containsKey("extra"));
        assertThrows(UnsupportedOperationException.class, () -> frozen.put("bad", true));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) frozen.get("options")).clear());
        catalog.replace("owner", first, "v2", List.of(component("source.new", Map.of())));
        assertTrue(first.find("source.example").isPresent());
        assertTrue(first.find("source.new").isEmpty());
    }

    @Test void conflictsAndStaleGenerationLeavePreviousSnapshotUntouched() {
        var catalog = new ComponentCatalog();
        var initial = catalog.snapshot();
        var first = catalog.replace("one", initial, "v1", List.of(component("source.a", Map.of())));
        assertThrows(IllegalArgumentException.class, () -> catalog.replace("two", first, "v1", List.of(component("source.a", Map.of()))));
        assertThrows(IllegalArgumentException.class, () -> catalog.replace("two", first, "v1", List.of(component("source.b", Map.of()), component("source.b", Map.of()))));
        assertThrows(IllegalStateException.class, () -> catalog.replace("one", initial, "v2", List.of()));
        assertSame(first, catalog.snapshot());
    }

    @Test void snapshotsPreventAbaEvenIfGenerationIsReused() {
        var catalog = new ComponentCatalog();
        var old = catalog.replace("owner", catalog.snapshot(), "v1", List.of(component("source.a", Map.of())));
        var second = catalog.replace("owner", old, "v2", List.of(component("source.b", Map.of())));
        assertThrows(IllegalStateException.class, () -> catalog.remove("owner", old));
        assertTrue(catalog.snapshot().find("source.b").isPresent());
        var removed = catalog.remove("owner", second);
        assertTrue(removed.entries().isEmpty());
        assertTrue(removed.generation("owner").isEmpty());
        assertTrue(old.find("source.a").isPresent());
        catalog.replace("owner", removed, "v1", List.of(component("source.c", Map.of())));
        assertThrows(IllegalStateException.class, () -> catalog.replace("owner", old, "v4", List.of()));
        assertThrows(IllegalStateException.class, () -> catalog.remove("owner", new ComponentCatalog().snapshot()));
        assertEquals("v1", catalog.snapshot().generation("owner").orElseThrow());
    }

    @Test void readersSeeCompleteOldOrNewOwnerRegistrations() throws Exception {
        var catalog = new ComponentCatalog();
        catalog.replace("owner", catalog.snapshot(), "v1", List.of(component("a1", Map.of()), component("a2", Map.of())));
        var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var reader = workers.submit(() -> {
                start.await();
                for (int i = 0; i < 5000; i++) {
                    var snapshot = catalog.snapshot();
                    var types = snapshot.entries().stream().map(e -> e.component().type()).toList();
                    assertTrue(types.equals(List.of("a1", "a2")) || types.equals(List.of("b1", "b2")), types.toString());
                }
                return null;
            });
            var writer = workers.submit(() -> {
                start.await();
                catalog.replace("owner", catalog.snapshot(), "v2", List.of(component("b1", Map.of()), component("b2", Map.of())));
                return null;
            });
            start.countDown();
            reader.get(10, TimeUnit.SECONDS);
            writer.get(10, TimeUnit.SECONDS);
        } finally { workers.shutdownNow(); }
    }

    @Test void concurrentWritersFromOneSnapshotCannotBothPublish() throws Exception {
        var catalog = new ComponentCatalog();
        var expected = catalog.snapshot();
        var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var a = workers.submit(() -> publish(catalog, expected, start, "a"));
            var b = workers.submit(() -> publish(catalog, expected, start, "b"));
            start.countDown();
            assertNotEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertEquals(1, catalog.snapshot().entries().size());
            assertEquals(1, catalog.snapshot().version());
        } finally { workers.shutdownNow(); }
    }

    private static boolean publish(ComponentCatalog catalog, ComponentCatalog.Snapshot expected,
                                   CountDownLatch start, String owner) throws InterruptedException {
        start.await();
        try {
            catalog.replace(owner, expected, "generation", List.of(component(owner, Map.of())));
            return true;
        } catch (IllegalStateException stale) {
            return false;
        }
    }
}
