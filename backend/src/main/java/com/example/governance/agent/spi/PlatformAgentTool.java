package com.example.governance.agent.spi;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;

public interface PlatformAgentTool {
    String name();
    String domain();
    String description();
    String inputSchemaJson();
    Set<String> requiredPermissions();
    RiskLevel riskLevel();

    default ToolPreview preview(JsonNode args, AgentRunContext ctx) {
        return new ToolPreview(name(), description(), List.of(), List.of(), List.of());
    }

    ToolResult execute(JsonNode args, AgentRunContext ctx);
}
