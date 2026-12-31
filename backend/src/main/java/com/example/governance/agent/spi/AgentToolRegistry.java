package com.example.governance.agent.spi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Component
public class AgentToolRegistry {
    private static final ObjectMapper SCHEMA_MAPPER = new ObjectMapper();

    private final Map<String, PlatformAgentTool> byName;

    public AgentToolRegistry(List<PlatformAgentTool> tools) {
        Map<String, PlatformAgentTool> map = new LinkedHashMap<>();
        if (tools != null) {
            for (PlatformAgentTool tool : tools) {
                validateTool(tool);
                if (map.putIfAbsent(tool.name(), tool) != null) {
                    throw new IllegalStateException("Duplicate AgentTool name: " + tool.name());
                }
            }
        }
        this.byName = Collections.unmodifiableMap(map);
    }

    private static void validateTool(PlatformAgentTool tool) {
        if (tool == null) {
            throw new IllegalStateException("AgentTool must not be null");
        }
        if (tool.name() == null || tool.name().isBlank()) {
            throw new IllegalStateException("AgentTool name must not be blank");
        }
        if (tool.domain() == null || tool.domain().isBlank()) {
            throw new IllegalStateException("AgentTool domain must not be blank: " + tool.name());
        }
        if (tool.description() == null || tool.description().isBlank()) {
            throw new IllegalStateException("AgentTool description must not be blank: " + tool.name());
        }
        if (tool.riskLevel() == null) {
            throw new IllegalStateException("AgentTool riskLevel must not be null: " + tool.name());
        }
        String schema = tool.inputSchemaJson();
        if (schema == null || schema.isBlank()) {
            throw new IllegalStateException("AgentTool inputSchemaJson must not be blank: " + tool.name());
        }
        try {
            JsonNode parsed = SCHEMA_MAPPER.readTree(schema);
            if (parsed == null || !parsed.isObject()) {
                throw new IllegalStateException("AgentTool inputSchemaJson must be a JSON object: " + tool.name());
            }
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("AgentTool inputSchemaJson is invalid JSON: " + tool.name(), e);
        }
    }

    public Collection<PlatformAgentTool> all() {
        return byName.values();
    }

    public Optional<PlatformAgentTool> find(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(byName.get(name));
    }

    public List<PlatformAgentTool> availableFor(Set<String> permissions) {
        Set<String> effectivePermissions = permissions == null ? Set.of() : permissions;
        return byName.values().stream()
                .filter(t -> hasAllPermissions(effectivePermissions, t.requiredPermissions()))
                .toList();
    }

    private static boolean hasAllPermissions(Set<String> effectivePermissions, Set<String> required) {
        if (required == null || required.isEmpty()) {
            return true;
        }
        for (String perm : required) {
            if (perm == null || !effectivePermissions.contains(perm)) {
                return false;
            }
        }
        return true;
    }
}
