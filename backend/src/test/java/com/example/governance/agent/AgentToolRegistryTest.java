package com.example.governance.agent;

import com.example.governance.agent.spi.AgentDomainRouter;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolCallbackAdapter;
import com.example.governance.agent.spi.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentToolRegistryTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    static PlatformAgentTool stubTool(String name, String domain, String desc, Set<String> perms, RiskLevel risk) {
        return new PlatformAgentTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String domain() {
                return domain;
            }

            @Override
            public String description() {
                return desc;
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public Set<String> requiredPermissions() {
                return perms;
            }

            @Override
            public RiskLevel riskLevel() {
                return risk;
            }

            @Override
            public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                return ToolResult.ok("done", Map.of("tool", name));
            }
        };
    }

    @Test
    void filtersToolsStrictlyByUserPermissions() {
        var registry = new AgentToolRegistry(List.of(
                stubTool("dict.search", "assets", "查询字典", Set.of("datasource.dictionary.read"), RiskLevel.READ),
                stubTool("dict.delete", "assets", "删除字典", Set.of("datasource.dictionary.delete"), RiskLevel.HIGH_RISK)
        ));
        var readOnly = registry.availableFor(Set.of("datasource.dictionary.read"));
        assertEquals(List.of("dict.search"), readOnly.stream().map(PlatformAgentTool::name).toList());
        assertTrue(registry.availableFor(null).isEmpty());
    }

    @Test
    void rejectsDuplicateToolNames() {
        assertThrows(IllegalStateException.class, () -> new AgentToolRegistry(List.of(
                stubTool("dup.tool", "assets", "a", Set.of(), RiskLevel.READ),
                stubTool("dup.tool", "bi", "b", Set.of(), RiskLevel.READ)
        )));
    }

    @Test
    void domainRouterAlwaysIncludesCoreAndFileAndMatchesIntent() {
        var registry = new AgentToolRegistry(List.of(
                stubTool("ui.navigate", "core", "跳转页面", Set.of(), RiskLevel.READ),
                stubTool("file.inspect_excel", "file", "解析 Excel", Set.of(), RiskLevel.READ),
                stubTool("dict.batch_import", "assets", "导入数据字典", Set.of(), RiskLevel.HIGH_RISK),
                stubTool("bi.screen.upsert_widget", "bi", "大屏加图表", Set.of(), RiskLevel.WRITE)
        ));
        var router = new AgentDomainRouter(registry);
        var routed = router.route("帮我整理 Excel 并导入字典", Set.of(), null);
        var names = routed.stream().map(PlatformAgentTool::name).toList();
        assertTrue(names.contains("ui.navigate"));
        assertTrue(names.contains("file.inspect_excel"));
        assertTrue(names.contains("dict.batch_import"));
        assertFalse(names.contains("bi.screen.upsert_widget"));
    }

    @Test
    void domainRouterUsesActivePageAndFallsBackToAllPermittedWhenNoIntentMatches() {
        var registry = new AgentToolRegistry(List.of(
                stubTool("ui.navigate", "core", "跳转页面", Set.of(), RiskLevel.READ),
                stubTool("dict.search", "assets", "查询字典", Set.of(), RiskLevel.READ),
                stubTool("bi.screen.list", "bi", "查询大屏", Set.of(), RiskLevel.READ)
        ));
        var router = new AgentDomainRouter(registry);

        var biByPage = router.route("帮我看看", Set.of(), "bi-designer")
                .stream().map(PlatformAgentTool::name).toList();
        assertTrue(biByPage.contains("ui.navigate"));
        assertTrue(biByPage.contains("bi.screen.list"));
        assertFalse(biByPage.contains("dict.search"));

        var fallback = router.route("你好", Set.of(), null)
                .stream().map(PlatformAgentTool::name).toList();
        assertEquals(List.of("ui.navigate", "dict.search", "bi.screen.list"), fallback);
    }

    @Test
    void toolCallbackAdapterParsesJsonExecutesAndEnforcesPermissions() throws Exception {
        AtomicBoolean executed = new AtomicBoolean(false);
        AtomicReference<JsonNode> receivedArgs = new AtomicReference<>();
        PlatformAgentTool tool = new PlatformAgentTool() {
            @Override
            public String name() {
                return "dict.search";
            }

            @Override
            public String domain() {
                return "assets";
            }

            @Override
            public String description() {
                return "查询字典";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{\"keyword\":{\"type\":\"string\"}}}";
            }

            @Override
            public Set<String> requiredPermissions() {
                return Set.of("datasource.dictionary.read");
            }

            @Override
            public RiskLevel riskLevel() {
                return RiskLevel.READ;
            }

            @Override
            public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                executed.set(true);
                receivedArgs.set(args);
                return ToolResult.ok("查询成功", Map.of("keyword", args.path("keyword").asText()));
            }
        };

        var allowedCtx = new AgentRunContext(
                1L, 10L, 100L, "alice", Set.of("datasource.dictionary.read"), Map.of());
        var allowedAdapter = new ToolCallbackAdapter(tool, allowedCtx, OBJECT_MAPPER);
        assertEquals("dict.search", allowedAdapter.getToolDefinition().name());
        assertEquals("查询字典", allowedAdapter.getToolDefinition().description());
        assertEquals(tool.inputSchemaJson(), allowedAdapter.getToolDefinition().inputSchema());

        String rawResult = allowedAdapter.call("{\"keyword\":\"status\"}");
        assertTrue(executed.get());
        assertNotNull(receivedArgs.get());
        assertEquals("status", receivedArgs.get().path("keyword").asText());
        JsonNode resultJson = OBJECT_MAPPER.readTree(rawResult);
        assertTrue(resultJson.path("ok").asBoolean());
        assertEquals("查询成功", resultJson.path("summary").asText());
        assertEquals("status", resultJson.path("data").path("keyword").asText());

        executed.set(false);
        var deniedCtx = new AgentRunContext(
                2L, 10L, 101L, "bob", Set.of("other.read"), Map.of());
        var deniedAdapter = new ToolCallbackAdapter(tool, deniedCtx, OBJECT_MAPPER);
        String deniedRaw = deniedAdapter.call("{\"keyword\":\"status\"}");
        assertFalse(executed.get());
        JsonNode deniedJson = OBJECT_MAPPER.readTree(deniedRaw);
        assertFalse(deniedJson.path("ok").asBoolean());
        assertTrue(deniedJson.path("summary").asText().contains("权限"));

        executed.set(false);
        String blankInputRaw = allowedAdapter.call("   ");
        assertTrue(executed.get());
        assertTrue(receivedArgs.get().isObject());

        executed.set(false);
        String invalidJsonRaw = allowedAdapter.call("{bad-json");
        assertFalse(executed.get());
        JsonNode invalidJson = OBJECT_MAPPER.readTree(invalidJsonRaw);
        assertFalse(invalidJson.path("ok").asBoolean());
    }
}
