package com.example.governance.agent.tools.core;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Core UI navigation and refresh tools exposed to the AI Agent Copilot. */
@Configuration
public class UiNavigationTools {

    private static final String PERMISSION_COPILOT_USE = "agent.copilot.use";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String NAVIGATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"page\":{\"type\":\"string\",\"description\":\"目标页面标识或路由，例如 assets/dictionary、assets/sources、assets/objects、assets/master-data、bi/screens\"},"
                    + "\"params\":{\"type\":\"object\",\"description\":\"可选的页面查询参数或状态参数\",\"additionalProperties\":true}"
                    + "},"
                    + "\"required\":[\"page\"]}";

    private static final String REFRESH_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"target\":{\"type\":\"string\",\"description\":\"需要刷新的目标模块或资源类型，例如 dictionary、datasource、object、master_data、bi_screen\"},"
                    + "\"id\":{\"type\":\"string\",\"description\":\"可选的刷新对象 ID\"}"
                    + "},"
                    + "\"required\":[\"target\"]}";

    @Bean
    public PlatformAgentTool uiNavigateTool() {
        return new UiNavigateTool();
    }

    @Bean
    public PlatformAgentTool uiRefreshTool() {
        return new UiRefreshTool();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readParams(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return Map.of();
        }
        return MAPPER.convertValue(node, Map.class);
    }

    private static String readText(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static final class UiNavigateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "ui.navigate";
        }

        @Override
        public String domain() {
            return "core";
        }

        @Override
        public String description() {
            return "引导前端界面跳转到指定页面，并可携带查询参数";
        }

        @Override
        public String inputSchemaJson() {
            return NAVIGATE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_COPILOT_USE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String page = readText(args, "page");
            if (page == null) {
                return ToolResult.fail("缺少有效的 page 参数");
            }
            Map<String, Object> params = readParams(args.get("params"));
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("type", "navigate");
            action.put("page", page);
            action.put("params", params);
            return ToolResult.okWithUi("已请求跳转到页面: " + page, action, List.of(action));
        }
    }

    private static final class UiRefreshTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "ui.refresh";
        }

        @Override
        public String domain() {
            return "core";
        }

        @Override
        public String description() {
            return "通知前端界面刷新指定模块或资源列表";
        }

        @Override
        public String inputSchemaJson() {
            return REFRESH_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_COPILOT_USE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String target = readText(args, "target");
            if (target == null) {
                return ToolResult.fail("缺少有效的 target 参数");
            }
            Map<String, Object> action = new LinkedHashMap<>();
            action.put("type", "refresh");
            action.put("target", target);
            if (args.hasNonNull("id")) {
                JsonNode idNode = args.get("id");
                if (idNode.isIntegralNumber() && idNode.canConvertToLong()) {
                    action.put("id", idNode.asLong());
                } else if (idNode.isTextual() && !idNode.asText().isBlank()) {
                    action.put("id", idNode.asText().trim());
                }
            }
            return ToolResult.okWithUi("已请求刷新: " + target, action, List.of(action));
        }
    }
}
