package com.example.governance.workflow.plugin.spi;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable metadata claims. The host compares these with the validated package manifest. */
public record PluginDescriptor(String id, String version, String hostApiVersion,
                               String camelVersion, List<String> componentIds) {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}");
    private static final Pattern COMPONENT = Pattern.compile("[a-z][a-z0-9-]*(?:\\.[a-z][a-z0-9-]*)+");

    public PluginDescriptor {
        requireMatch(id, ID, "id");
        requireMatch(version, VERSION, "version");
        requireMatch(hostApiVersion, VERSION, "host API version");
        requireMatch(camelVersion, VERSION, "Camel version");
        Objects.requireNonNull(componentIds, "componentIds");
        if (componentIds.isEmpty() || componentIds.size() > 256)
            throw new IllegalArgumentException("Invalid component count");
        componentIds = List.copyOf(componentIds);
        var unique = new HashSet<String>();
        for (String component : componentIds) {
            requireMatch(component, COMPONENT, "component ID");
            if (!unique.add(component)) throw new IllegalArgumentException("Duplicate component ID");
        }
    }

    private static void requireMatch(String value, Pattern pattern, String field) {
        if (value == null || !pattern.matcher(value).matches()) throw new IllegalArgumentException("Invalid " + field);
    }
}
