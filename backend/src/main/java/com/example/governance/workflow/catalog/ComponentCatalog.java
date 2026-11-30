package com.example.governance.workflow.catalog;

import com.example.governance.workflow.OrchComponents.Component;
import com.example.governance.workflow.OrchComponents.Port;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Atomic metadata snapshots. Runtime instances and plugin leases are managed separately. */
public final class ComponentCatalog {
    public record Entry(String owner, String generation, Component component) {}

    public static final class Snapshot {
        private final long version;
        private final Map<String, Entry> entries;
        private final Map<String, String> generations;

        private Snapshot(long version, Map<String, Entry> entries, Map<String, String> generations) {
            this.version = version;
            this.entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
            this.generations = Collections.unmodifiableMap(new LinkedHashMap<>(generations));
        }

        public long version() { return version; }
        public List<Entry> entries() { return List.copyOf(entries.values()); }
        public Optional<Entry> find(String type) { return Optional.ofNullable(entries.get(type)); }
        public Optional<String> generation(String owner) { return Optional.ofNullable(generations.get(owner)); }
    }

    private volatile Snapshot current = new Snapshot(0, Map.of(), Map.of());

    public Snapshot snapshot() { return current; }

    /** The expected snapshot is an instance-scoped CAS token, including for a new owner. */
    public synchronized Snapshot replace(String owner, Snapshot expected, String newGeneration,
                                         List<Component> components) {
        requireText(owner, "owner");
        requireText(newGeneration, "generation");
        Objects.requireNonNull(components, "components");
        Snapshot previous = current;
        if (expected != previous) throw new IllegalStateException("Component catalog changed");
        Map<String, Entry> next = new LinkedHashMap<>(previous.entries);
        next.values().removeIf(entry -> entry.owner().equals(owner));
        for (Component raw : components) {
            Component component = freezeComponent(Objects.requireNonNull(raw, "component"));
            requireText(component.type(), "component type");
            if (next.putIfAbsent(component.type(), new Entry(owner, newGeneration, component)) != null) {
                throw new IllegalArgumentException("Duplicate component type: " + component.type());
            }
        }
        Map<String, String> generations = new LinkedHashMap<>(previous.generations);
        generations.put(owner, newGeneration);
        Snapshot replacement = new Snapshot(previous.version + 1, next, generations);
        current = replacement;
        return replacement;
    }

    /** A stale or foreign snapshot cannot remove an owner, even after an ABA update. */
    public synchronized Snapshot remove(String owner, Snapshot expected) {
        requireText(owner, "owner");
        Snapshot previous = current;
        if (expected != previous) throw new IllegalStateException("Component catalog changed");
        if (!previous.generations.containsKey(owner)) throw new IllegalArgumentException("Unknown component owner: " + owner);
        Map<String, Entry> next = new LinkedHashMap<>(previous.entries);
        next.values().removeIf(entry -> entry.owner().equals(owner));
        Map<String, String> generations = new LinkedHashMap<>(previous.generations);
        generations.remove(owner);
        Snapshot replacement = new Snapshot(previous.version + 1, next, generations);
        current = replacement;
        return replacement;
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " must not be blank");
    }

    private static Component freezeComponent(Component c) {
        return new Component(c.type(), c.name(), c.category(), c.engine(), c.icon(), c.color(), c.description(),
            c.enabled(), c.note(), freezePorts(c.inputPorts()), freezePorts(c.outputPorts()),
            freezeFields(c.fields()), freezeMap(c.capabilities()), c.executionMode());
    }

    private static List<Port> freezePorts(List<Port> ports) {
        Objects.requireNonNull(ports, "ports");
        List<Port> result = new ArrayList<>();
        for (Port p : ports) {
            Objects.requireNonNull(p, "port");
            result.add(new Port(p.id(), p.kind(), p.label(), p.maxConnections(),
                p.when() == null ? null : freezeMap(p.when()), p.dynamic()));
        }
        return List.copyOf(result);
    }

    private static List<Map<String, Object>> freezeFields(List<Map<String, Object>> fields) {
        Objects.requireNonNull(fields, "fields");
        return fields.stream().map(ComponentCatalog::freezeMap).toList();
    }

    private static Map<String, Object> freezeMap(Map<String, Object> map) {
        Objects.requireNonNull(map, "metadata map");
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(Objects.requireNonNull(key, "metadata key"), freezeValue(value)));
        return Collections.unmodifiableMap(result);
    }

    private static Object freezeValue(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Integer
                || value instanceof Long || value instanceof Double || value instanceof Float
                || value instanceof Short || value instanceof Byte || value instanceof java.math.BigDecimal
                || value instanceof java.math.BigInteger) return value;
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            list.forEach(item -> result.add(freezeValue(item)));
            return Collections.unmodifiableList(result);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> {
                if (!(key instanceof String text)) throw new IllegalArgumentException("Metadata keys must be strings");
                result.put(text, freezeValue(item));
            });
            return Collections.unmodifiableMap(result);
        }
        throw new IllegalArgumentException("Unsupported metadata value: " + value.getClass().getName());
    }
}
