package com.example.governance.workflow.plugin.spi;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PluginDescriptorTest {
    @Test void copiesDeclarationsAndKeepsThemImmutable() {
        var ids = new ArrayList<>(List.of("source.example"));
        var descriptor = new PluginDescriptor("example", "1.0", HostPlugin.API_VERSION, "4.18.5", ids);
        ids.add("sink.example");
        assertEquals(List.of("source.example"), descriptor.componentIds());
        assertThrows(UnsupportedOperationException.class, () -> descriptor.componentIds().add("sink.example"));
    }

    @Test void rejectsInvalidAndDuplicateDeclarations() {
        assertThrows(IllegalArgumentException.class,
            () -> new PluginDescriptor("../bad", "1", "1", "4.18.5", List.of("source.example")));
        assertThrows(IllegalArgumentException.class,
            () -> new PluginDescriptor("example", "1", "1", "4.18.5", List.of("source.example", "source.example")));
        assertThrows(IllegalArgumentException.class,
            () -> new PluginDescriptor("example", "1", "1", "4.18.5", List.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new PluginDescriptor("example", "1", "1", "4.18.5", List.of("../source")));
    }
}
