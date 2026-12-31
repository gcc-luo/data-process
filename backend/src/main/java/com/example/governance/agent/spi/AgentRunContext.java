package com.example.governance.agent.spi;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public record AgentRunContext(
        long runId,
        long sessionId,
        long userId,
        String username,
        Set<String> permissions,
        Map<String, Object> pageContext
) {
    public AgentRunContext {
        if (permissions == null || permissions.isEmpty()) {
            permissions = Set.of();
        } else {
            Set<String> permCopy = new LinkedHashSet<>();
            for (String p : permissions) {
                if (p != null) {
                    permCopy.add(p);
                }
            }
            permissions = Collections.unmodifiableSet(permCopy);
        }
        if (pageContext == null || pageContext.isEmpty()) {
            pageContext = Map.of();
        } else {
            pageContext = Collections.unmodifiableMap(new LinkedHashMap<>(pageContext));
        }
    }

    public boolean hasAllPermissions(Set<String> required) {
        if (required == null || required.isEmpty()) {
            return true;
        }
        for (String perm : required) {
            if (perm == null || !permissions.contains(perm)) {
                return false;
            }
        }
        return true;
    }
}
