package com.example.governance.agent.spi;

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
    public boolean hasAllPermissions(Set<String> required) {
        return required == null || required.isEmpty()
                || (permissions != null && permissions.containsAll(required));
    }
}
