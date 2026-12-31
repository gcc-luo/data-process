package com.example.governance.agent.spi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.Objects;

public class ToolCallbackAdapter implements ToolCallback {
    private static final Logger log = LoggerFactory.getLogger(ToolCallbackAdapter.class);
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
                if (parsed == null || parsed.isNull()) {
                    args = objectMapper.createObjectNode();
                } else if (!parsed.isObject()) {
                    return toJson(ToolResult.fail("工具参数必须为 JSON 对象"));
                } else {
                    args = parsed;
                }
            } catch (JsonProcessingException e) {
                return toJson(ToolResult.fail("工具参数不是合法的 JSON: " + e.getOriginalMessage()));
            }
        }
        ToolResult result;
        try {
            result = tool.execute(args, ctx);
        } catch (RuntimeException ex) {
            String safeMessage = (ex.getMessage() == null || ex.getMessage().isBlank())
                    ? ex.getClass().getSimpleName()
                    : ex.getMessage();
            log.warn("Agent tool execution failed: runId={}, toolName={}, error={}",
                    ctx.runId(), tool.name(), safeMessage, ex);
            return toJson(ToolResult.fail("工具执行失败: " + safeMessage));
        }
        return toJson(result == null ? ToolResult.fail("工具未返回结果: " + tool.name()) : result);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return call(toolInput);
    }

    private String toJson(ToolResult result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            return SERIALIZE_ERROR_JSON;
        }
    }
}
