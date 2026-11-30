package com.example.governance.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComponentCatalogApiTest {
    @Test
    void componentApiKeepsExistingJsonAndDoesNotAdvertiseUnexecutablePlugins() {
        var catalog = new WorkflowConfiguration().componentCatalog();
        var existing = OrchComponents.all().get(0);
        var plugin = new OrchComponents.Component("source.plugin", "Plugin", existing.category(),
                existing.engine(), existing.icon(), existing.color(), existing.description(), true,
                null, existing.inputPorts(), existing.outputPorts(), existing.fields(), existing.capabilities(),
                existing.executionMode());
        catalog.replace("plugin", catalog.snapshot(), "v1", List.of(plugin));
        var controller = new TaskController(null, null, null, null, null, null, null, null, catalog);
        var mapper = new ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode expected = mapper.valueToTree(OrchComponents.all());
        com.fasterxml.jackson.databind.JsonNode actual = mapper.valueToTree(controller.components());
        assertEquals(expected, actual);
    }

    @Test
    void validationUsesProvidedSnapshotAndRejectsUnimplementedPlugin() throws Exception {
        var catalog = new WorkflowConfiguration().componentCatalog();
        var previous = catalog.snapshot();
        var builtin = OrchComponents.find("source.mysql").orElseThrow();
        var plugin = new OrchComponents.Component("source.plugin", "Plugin", builtin.category(),
                builtin.engine(), builtin.icon(), builtin.color(), builtin.description(), true, null,
                builtin.inputPorts(), builtin.outputPorts(), builtin.fields(), builtin.capabilities(), builtin.executionMode());
        catalog.replace("plugin", previous, "v1", List.of(plugin));
        var withPlugin = catalog.snapshot();
        catalog.remove(WorkflowConfiguration.BUILTIN_COMPONENT_OWNER, withPlugin);
        var withoutBuiltin = catalog.snapshot();
        var mapper = new ObjectMapper();
        var definition = OrchDefinition.parse(mapper.readTree("""
                {"schemaVersion":1,"nodes":[{"id":"a","component":"source.mysql","name":"a","config":{}}],"edges":[]}
                """));
        assertFalse(definition.validate(id -> Optional.empty(), previous).stream()
                .anyMatch(issue -> "COMPONENT_NOT_SUPPORTED".equals(issue.code())));
        assertTrue(definition.validate(id -> Optional.empty(), withoutBuiltin).stream()
                .anyMatch(issue -> "COMPONENT_NOT_SUPPORTED".equals(issue.code())));
        var pluginDefinition = OrchDefinition.parse(mapper.readTree("""
                {"schemaVersion":1,"nodes":[{"id":"p","component":"source.plugin","name":"p","config":{}}],"edges":[]}
                """));
        assertTrue(pluginDefinition.validate(id -> Optional.empty(), withPlugin).stream()
                .anyMatch(issue -> "COMPONENT_NOT_SUPPORTED".equals(issue.code())));
    }

    @Test
    void runtimeRejectsPluginBeforeResolvingSourceOrCallingExecutor() throws Exception {
        var catalog = new WorkflowConfiguration().componentCatalog();
        var builtin = OrchComponents.find("source.mysql").orElseThrow();
        var plugin = new OrchComponents.Component("source.plugin", "Plugin", builtin.category(),
                builtin.engine(), builtin.icon(), builtin.color(), builtin.description(), true, null,
                builtin.inputPorts(), builtin.outputPorts(), builtin.fields(), builtin.capabilities(), builtin.executionMode());
        catalog.replace("plugin", catalog.snapshot(), "v1", List.of(plugin));
        var called = new AtomicBoolean();
        var fake = new com.example.governance.workflow.engine.TaskExecutor() {
            public String engineId() { return "CAMEL_ROUTE"; }
            public boolean canExecute(OrchDefinition definition) { called.set(true); return true; }
            public com.example.governance.workflow.engine.ExecutionResult execute(OrchDefinition definition,
                    com.example.governance.workflow.engine.ExecutionContext context) { throw new AssertionError("must not execute"); }
            public long maxCapacity() { return 1; }
            public long recommendedThreshold() { return 1; }
        };
        var selector = new com.example.governance.workflow.engine.EngineSelector(List.of(fake), fake);
        try (var runner = new CamelTaskRunner(id -> { throw new AssertionError("must not resolve datasource"); },
                null, new HttpTargetGuard(""), 1000, selector, null, catalog)) {
            var task = new TaskVersionStore.Version(1, 1, "ORCH", """
                    {"schemaVersion":1,"nodes":[{"id":"p","component":"source.plugin","name":"p","config":{}}],"edges":[]}
                    """);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> runner.execute(task, LocalDate.of(2026, 11, 30)));
            assertFalse(called.get());
        }
    }

    @Test
    void changedOrUnknownBuiltinMetadataCannotBeAdvertisedOrExecuted() throws Exception {
        var catalog = new WorkflowConfiguration().componentCatalog();
        var original = OrchComponents.find("source.mysql").orElseThrow();
        var changed = new OrchComponents.Component(original.type(), "Changed", original.category(),
                original.engine(), original.icon(), original.color(), original.description(), true, null,
                original.inputPorts(), original.outputPorts(), original.fields(), original.capabilities(), original.executionMode());
        var unknown = new OrchComponents.Component("source.unknown", "Unknown", original.category(),
                original.engine(), original.icon(), original.color(), original.description(), true, null,
                original.inputPorts(), original.outputPorts(), original.fields(), original.capabilities(), original.executionMode());
        catalog.replace(WorkflowConfiguration.BUILTIN_COMPONENT_OWNER, catalog.snapshot(), "changed", List.of(changed, unknown));
        var controller = new TaskController(null, null, null, null, null, null, null, null, catalog);
        assertTrue(controller.components().isEmpty());
        var definition = OrchDefinition.parse(new ObjectMapper().readTree("""
                {"schemaVersion":1,"nodes":[{"id":"a","component":"source.mysql","name":"a","config":{}}],"edges":[]}
                """));
        assertTrue(definition.validate(id -> Optional.empty(), catalog.snapshot()).stream()
                .anyMatch(issue -> "COMPONENT_NOT_SUPPORTED".equals(issue.code())));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> definition.requireExecutableComponents(catalog.snapshot()));
    }
}
