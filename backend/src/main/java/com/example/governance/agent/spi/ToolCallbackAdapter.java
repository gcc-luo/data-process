package com.example.governance.agent.spi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.Objects;

public class ToolCallbackAdapter implements ToolCallback {
    private static final String SERIALIZE_ERROR_JSON =
            "{\"ok\":false,\"summary\":\"工具结果序列化失败\",\"data\":{},\"uiActions\":[]}";

    private final PlatformAgentTool tool;
    private final AgentRunContext ctx;
    private final ObjectMapper objectMapper;
    private final ToolDefinition toolDefinition;

    public ToolCallbackAdapter(PlatformAgentTool tool, AgentRunContext ctx, ObjectMapper objectMapper) {
        this.tool = Objects.requireNonNull(tool, "tool must not be null");
        this.ctx = Objects.requireNonNull(ctx, "ctx must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.toolDefinition = ToolDefinition.builder()
                .name(tool.name())
                .description(tool.description())
                .inputSchema(tool.inputSchemaJson())
                .build();
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return toolDefinition;
    }

    @Override
    public String call(String toolInput) {
        if (!ctx.hasAllPermissions(tool.requiredPermissions())) {
            return toJson(ToolResult.fail("无权限执行工具: " + tool.name()));
        }
        JsonNode args;
        if (toolInput == null || toolInput.isBlank()) {
            args = objectMapper.createObjectNode();
        } else {
            try {
                JsonNode parsed = objectMapper.readTree(toolInput);
                args = (parsed == null || parsed.isNull()) ? objectMapper.createObjectNode() : parsed;
            } catch (JsonProcessingException e) {
                return toJson(ToolResult.fail("工具参数不是合法的 JSON: " + e.getOriginalMessage()));
            }
        }
        ToolResult result = tool.execute(args, ctx);
        return toJson(result == null ? ToolResult.fail("工具未返回结果: " + tool.name()) : result);
    }

    private String toJson(ToolResult result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            return SERIALIZE_ERROR_JSON;
        }
    }
}
