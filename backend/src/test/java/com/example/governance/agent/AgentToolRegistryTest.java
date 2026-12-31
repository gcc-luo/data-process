package com.example.governance.agent;

import com.example.governance.agent.spi.AgentDomainRouter;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolCallbackAdapter;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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

        executed.set(false);
        for (String nonObject : List.of("[]", "123", "\"hello\"")) {
            String nonObjectRaw = allowedAdapter.call(nonObject);
            assertFalse(executed.get());
            JsonNode nonObjectJson = OBJECT_MAPPER.readTree(nonObjectRaw);
            assertFalse(nonObjectJson.path("ok").asBoolean());
            assertEquals("工具参数必须为 JSON 对象", nonObjectJson.path("summary").asText());
        }

        String withContextRaw = allowedAdapter.call("{\"keyword\":\"ctx\"}", new ToolContext(Map.of()));
        assertTrue(executed.get());
        JsonNode withContextJson = OBJECT_MAPPER.readTree(withContextRaw);
        assertTrue(withContextJson.path("ok").asBoolean());
        assertEquals("ctx", withContextJson.path("data").path("keyword").asText());
    }

    @Test
    void toolCallbackAdapterCatchesRuntimeExceptionAndReturnsStructuredFailure() throws Exception {
        PlatformAgentTool failingTool = new PlatformAgentTool() {
            @Override
            public String name() {
                return "dict.boom";
            }

            @Override
            public String domain() {
                return "assets";
            }

            @Override
            public String description() {
                return "会抛出异常的工具";
            }

            @Override
            public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{}}";
            }

            @Override
            public Set<String> requiredPermissions() {
                return Set.of();
            }

            @Override
            public RiskLevel riskLevel() {
                return RiskLevel.READ;
            }

            @Override
            public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                if (args.path("blankMsg").asBoolean()) {
                    throw new IllegalStateException();
                }
                throw new IllegalArgumentException("数据库连接失败");
            }
        };

        var ctx = new AgentRunContext(9L, 20L, 200L, "alice", Set.of(), Map.of());
        var adapter = new ToolCallbackAdapter(failingTool, ctx, OBJECT_MAPPER);

        JsonNode withMsg = OBJECT_MAPPER.readTree(adapter.call("{}"));
        assertFalse(withMsg.path("ok").asBoolean());
        assertEquals("工具执行失败: 数据库连接失败", withMsg.path("summary").asText());

        JsonNode blankMsg = OBJECT_MAPPER.readTree(adapter.call("{\"blankMsg\":true}"));
        assertFalse(blankMsg.path("ok").asBoolean());
        assertEquals("工具执行失败: IllegalStateException", blankMsg.path("summary").asText());
    }

    @Test
    void domainRouterMatchesUppercaseActivePageAndKeepsUnknownExtensionDomains() {
        var registry = new AgentToolRegistry(List.of(
                stubTool("ui.navigate", "core", "跳转页面", Set.of(), RiskLevel.READ),
                stubTool("dict.batch_import", "assets", "导入数据字典", Set.of(), RiskLevel.HIGH_RISK),
                stubTool("bi.screen.list", "bi", "查询大屏", Set.of(), RiskLevel.READ),
                stubTool("system.user.list", "system", "查询用户", Set.of(), RiskLevel.READ),
                stubTool("workflow.trigger", "workflow", "触发自定义流程", Set.of(), RiskLevel.WRITE)
        ));
        var router = new AgentDomainRouter(registry);

        var upperBi = router.route("看看", Set.of(), "BI-DESIGNER")
                .stream().map(PlatformAgentTool::name).toList();
        assertTrue(upperBi.contains("ui.navigate"));
        assertTrue(upperBi.contains("bi.screen.list"));
        assertTrue(upperBi.contains("workflow.trigger"));
        assertFalse(upperBi.contains("dict.batch_import"));

        var upperSys = router.route("看看", Set.of(), "SYSTEM_USERS")
                .stream().map(PlatformAgentTool::name).toList();
        assertTrue(upperSys.contains("system.user.list"));
        assertFalse(upperSys.contains("bi.screen.list"));

        var assetsIntent = router.route("帮我导入字典", Set.of(), null)
                .stream().map(PlatformAgentTool::name).toList();
        assertTrue(assetsIntent.contains("ui.navigate"));
        assertTrue(assetsIntent.contains("dict.batch_import"));
        assertTrue(assetsIntent.contains("workflow.trigger"));
        assertFalse(assetsIntent.contains("bi.screen.list"));
    }

    @Test
    void registryValidatesMetadataAndInputSchemaFailFast() {
        PlatformAgentTool badSchema = new PlatformAgentTool() {
            @Override
            public String name() {
                return "bad.schema";
            }

            @Override
            public String domain() {
                return "assets";
            }

            @Override
            public String description() {
                return "非法 schema";
            }

            @Override
            public String inputSchemaJson() {
                return "[]";
            }

            @Override
            public Set<String> requiredPermissions() {
                return Set.of();
            }

            @Override
            public RiskLevel riskLevel() {
                return RiskLevel.READ;
            }

            @Override
            public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                return ToolResult.ok("ok", Map.of());
            }
        };
        assertThrows(IllegalStateException.class, () -> new AgentToolRegistry(List.of(badSchema)));
        assertThrows(IllegalStateException.class,
                () -> new AgentToolRegistry(List.of(stubTool("bad.domain", " ", "d", Set.of(), RiskLevel.READ))));
        assertThrows(IllegalStateException.class,
                () -> new AgentToolRegistry(List.of(stubTool("bad.desc", "assets", "", Set.of(), RiskLevel.READ))));
        assertThrows(IllegalStateException.class,
                () -> new AgentToolRegistry(List.of(stubTool("bad.risk", "assets", "d", Set.of(), null))));

        PlatformAgentTool invalidJsonSchema = new PlatformAgentTool() {
            @Override
            public String name() {
                return "bad.json";
            }

            @Override
            public String domain() {
                return "assets";
            }

            @Override
            public String description() {
                return "损坏 JSON";
            }

            @Override
            public String inputSchemaJson() {
                return "{not-json";
            }

            @Override
            public Set<String> requiredPermissions() {
                return Set.of();
            }

            @Override
            public RiskLevel riskLevel() {
                return RiskLevel.READ;
            }

            @Override
            public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                return ToolResult.ok("ok", Map.of());
            }
        };
        assertThrows(IllegalStateException.class, () -> new AgentToolRegistry(List.of(invalidJsonSchema)));
    }

    @Test
    void agentRunContextAndResultModelsAreDefensivelyCopiedAndNullSafe() {
        Set<String> mutablePerms = new HashSet<>();
        mutablePerms.add("dict.read");
        mutablePerms.add(null);
        Map<String, Object> mutablePage = new HashMap<>();
        mutablePage.put("route", "dict");
        mutablePage.put("optional", null);

        var ctx = new AgentRunContext(1L, 2L, 3L, "alice", mutablePerms, mutablePage);
        mutablePerms.add("dict.delete");
        mutablePage.put("route", "bi");

        assertEquals(Set.of("dict.read"), ctx.permissions());
        assertEquals("dict", ctx.pageContext().get("route"));
        assertTrue(ctx.pageContext().containsKey("optional"));
        assertNull(ctx.pageContext().get("optional"));
        assertThrows(UnsupportedOperationException.class, () -> ctx.permissions().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> ctx.pageContext().put("k", "v"));

        Set<String> reqWithNull = new HashSet<>();
        reqWithNull.add("dict.read");
        reqWithNull.add(null);
        assertFalse(ctx.hasAllPermissions(reqWithNull));
        assertTrue(ctx.hasAllPermissions(Set.of("dict.read")));

        List<String> mutableCols = new ArrayList<>(List.of("a"));
        var preview = new ToolPreview("t", "s", mutableCols, null, null);
        mutableCols.add("b");
        assertEquals(List.of("a"), preview.columns());
        assertTrue(preview.rows().isEmpty());
        assertTrue(preview.warnings().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> preview.columns().add("c"));

        var result = new ToolResult(true, "ok", Map.of(), null);
        assertTrue(result.uiActions().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> result.uiActions().add(Map.of()));
    }
}
