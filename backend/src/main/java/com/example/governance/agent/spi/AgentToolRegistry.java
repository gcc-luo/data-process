package com.example.governance.agent.spi;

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
    private final Map<String, PlatformAgentTool> byName;

    public AgentToolRegistry(List<PlatformAgentTool> tools) {
        Map<String, PlatformAgentTool> map = new LinkedHashMap<>();
        if (tools != null) {
            for (PlatformAgentTool tool : tools) {
                if (tool == null) {
                    throw new IllegalStateException("AgentTool must not be null");
                }
                if (tool.name() == null || tool.name().isBlank()) {
                    throw new IllegalStateException("AgentTool name must not be blank");
                }
                if (map.putIfAbsent(tool.name(), tool) != null) {
                    throw new IllegalStateException("Duplicate AgentTool name: " + tool.name());
                }
            }
        }
        this.byName = Collections.unmodifiableMap(map);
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
                .filter(t -> {
                    Set<String> required = t.requiredPermissions();
                    return required == null || required.isEmpty() || effectivePermissions.containsAll(required);
                })
                .toList();
    }
}
