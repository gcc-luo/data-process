package com.example.governance.agent;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.agent.tools.bi.BiDashboardTools;
import com.example.governance.agent.tools.bi.BiDatasetTools;
import com.example.governance.agent.tools.bi.BiScreenTools;
import com.example.governance.agent.tools.system.SystemTools;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartStore;
import com.example.governance.bi.dashboard.BiDashboardGroupStore;
import com.example.governance.bi.dashboard.BiDashboardStore;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.screen.BiScreenGroupStore;
import com.example.governance.bi.screen.BiScreenModels.SaveScreenRequest;
import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;
import com.example.governance.bi.screen.BiScreenStore;
import com.example.governance.organization.OrganizationService;
import com.example.governance.security.AccountCredentials;
import com.example.governance.security.AuditLog;
import com.example.governance.security.PermissionCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BiScreenToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final List<String> ALL_VALID_THEMES = List.of(
            "deep-space", "tech-cyan", "night-violet", "graphite-gold",
            "business-white", "fresh-green", "warm-orange", "minimal-gray");

    private static AgentRunContext ctxFor(long userId, String username, Set<String> permissions) {
        return new AgentRunContext(1L, 10L, userId, username, permissions, Map.of());
    }

    private static DatasetDetail sampleDataset(long id) {
        UnionNode root = new UnionNode("t1", 1L, "DB", null, null, "orders", null, "t1", null, List.of(), List.of());
        List<DatasetField> fields = List.of(
                new DatasetField(1L, "t1", "region", "地区", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(2L, "t1", "amount", "金额", "NUMBER", "MEASURE", false, null, true, 1));
        return new DatasetDetail(id, 10L, null, "订单分析数据集", "订单数据", "SINGLE_SOURCE",
                root, List.of(), fields, Instant.now(), Instant.now());
    }

    private static ScreenDetail sampleScreen(long id, String name, String status, ArrayNode pages) {
        ObjectNode config = MAPPER.createObjectNode();
        config.put("width", 1920);
        config.put("height", 1080);
        config.put("themeId", "deep-space");
        config.put("frameId", "corner");
        config.putObject("background").put("mode", "theme");
        config.put("carouselSeconds", 0);
        config.put("refreshSeconds", 0);
        config.put("enableLinkage", true);
        return new ScreenDetail(id, 20L, null, name, "经营看板大屏", status,
                config, pages, Instant.now(), Instant.now());
    }

    private static ArrayNode oneEmptyPage() {
        ArrayNode pages = MAPPER.createArrayNode();
        ObjectNode p = pages.addObject();
        p.put("id", "page-1");
        p.put("name", "页面 1");
        p.putArray("items");
        ObjectNode guides = p.putObject("guides");
        guides.putArray("x");
        guides.putArray("y");
        return pages;
    }

    private static DashboardDetail sampleDashboard(long id, String name, String status, List<ChartDetail> charts) {
        ObjectNode canvas = MAPPER.createObjectNode();
        canvas.put("themeId", "business-white");
        ArrayNode layout = MAPPER.createArrayNode();
        return new DashboardDetail(id, 30L, null, name, "运营分析仪表板", status,
                canvas, layout, charts, Instant.now(), Instant.now());
    }

    @Test
    void upsertWidgetAddsAndUpdatesChartWidgetWithRefreshUiAction() throws Exception {
        BiScreenGroupStore screenGroups = mock(BiScreenGroupStore.class);
        BiScreenStore screenStore = mock(BiScreenStore.class);
        BiDatasetStore datasetStore = mock(BiDatasetStore.class);
        BiScreenTools tools = new BiScreenTools(screenGroups, screenStore, datasetStore, MAPPER);

        PlatformAgentTool upsert = tools.biScreenUpsertWidgetTool();
        assertEquals(RiskLevel.WRITE, upsert.riskLevel());
        assertEquals(Set.of("bi.screen.update"), upsert.requiredPermissions());

        when(screenStore.find(101L, false)).thenReturn(Optional.of(sampleScreen(101L, "经营总览大屏", "DRAFT", oneEmptyPage())));
        when(datasetStore.find(5L)).thenReturn(Optional.of(sampleDataset(5L)));
        when(screenStore.update(eq(101L), any(SaveScreenRequest.class))).thenReturn(true);

        AgentRunContext ctx = ctxFor(10L, "analyst", Set.of("bi.screen.update"));
        JsonNode addArgs = MAPPER.readTree("""
                {
                  "screenId": 101,
                  "title": "地区销售额",
                  "chartType": "bar",
                  "datasetId": 5,
                  "dimensions": ["region"],
                  "metrics": [{"field": "amount", "alias": "总金额", "aggregation": "SUM"}],
                  "x": 60,
                  "y": 120,
                  "width": 640,
                  "height": 360
                }
                """);

        ToolResult addRes = upsert.execute(addArgs, ctx);
        assertTrue(addRes.ok(), addRes.summary());
        assertEquals(List.of(Map.of("type", "refresh", "target", "bi-screen", "id", 101L)), addRes.uiActions());

        ArgumentCaptor<SaveScreenRequest> addCaptor = ArgumentCaptor.forClass(SaveScreenRequest.class);
        verify(screenStore).update(eq(101L), addCaptor.capture());
        JsonNode addedItem = addCaptor.getValue().pages().get(0).path("items").get(0);
        String createdWidgetId = addedItem.path("id").asText();
        assertFalse(createdWidgetId.isBlank());
        assertEquals("chart", addedItem.path("type").asText());
        assertEquals("地区销售额", addedItem.path("name").asText());
        assertEquals(60, addedItem.path("x").asInt());
        assertEquals(120, addedItem.path("y").asInt());
        assertEquals(640, addedItem.path("width").asInt());
        assertEquals(360, addedItem.path("height").asInt());
        assertEquals(5L, addedItem.path("chart").path("datasetId").asLong());
        assertEquals("BAR", addedItem.path("chart").path("chartType").asText());
        assertEquals("region", addedItem.path("chart").path("queryConfig").path("dimensions").get(0).path("field").asText());
        assertEquals("amount", addedItem.path("chart").path("queryConfig").path("measures").get(0).path("field").asText());

        // Now update the existing widget in place
        when(screenStore.find(101L, false)).thenReturn(
                Optional.of(sampleScreen(101L, "经营总览大屏", "DRAFT", (ArrayNode) addCaptor.getValue().pages())));
        ObjectNode updateArgs = MAPPER.createObjectNode();
        updateArgs.put("screenId", 101L);
        updateArgs.put("widgetId", createdWidgetId);
        updateArgs.put("title", "地区销售额（趋势）");
        updateArgs.put("chartType", "LINE");
        updateArgs.put("datasetId", 5L);
        updateArgs.put("x", 100);
        updateArgs.put("y", 140);
        updateArgs.put("width", 720);
        updateArgs.put("height", 400);
        updateArgs.putArray("dimensions").add("region");
        updateArgs.putArray("measures").add("amount");

        ToolResult updateRes = upsert.execute(updateArgs, ctx);
        assertTrue(updateRes.ok(), updateRes.summary());
        assertEquals(List.of(Map.of("type", "refresh", "target", "bi-screen", "id", 101L)), updateRes.uiActions());

        ArgumentCaptor<SaveScreenRequest> updateCaptor = ArgumentCaptor.forClass(SaveScreenRequest.class);
        verify(screenStore, times(2)).update(eq(101L), updateCaptor.capture());
        ArrayNode updatedItems = (ArrayNode) updateCaptor.getAllValues().get(1).pages().get(0).path("items");
        assertEquals(1, updatedItems.size());
        assertEquals(createdWidgetId, updatedItems.get(0).path("id").asText());
        assertEquals("地区销售额（趋势）", updatedItems.get(0).path("name").asText());
        assertEquals("LINE", updatedItems.get(0).path("chart").path("chartType").asText());
        assertEquals(100, updatedItems.get(0).path("x").asInt());
        assertEquals(720, updatedItems.get(0).path("width").asInt());

        // Missing dataset fails
        when(datasetStore.find(999L)).thenReturn(Optional.empty());
        ObjectNode missingDs = updateArgs.deepCopy();
        missingDs.put("datasetId", 999L);
        assertFalse(upsert.execute(missingDs, ctx).ok());

        // Invalid coordinates fail
        ObjectNode badCoord = updateArgs.deepCopy();
        badCoord.put("x", -10);
        assertFalse(upsert.execute(badCoord, ctx).ok());
    }

    @Test
    void setThemeValidatesAllEightAllowedThemesAndRejectsInvalidOnes() throws Exception {
        BiScreenGroupStore screenGroups = mock(BiScreenGroupStore.class);
        BiScreenStore screenStore = mock(BiScreenStore.class);
        BiDatasetStore datasetStore = mock(BiDatasetStore.class);
        BiScreenTools tools = new BiScreenTools(screenGroups, screenStore, datasetStore, MAPPER);

        PlatformAgentTool setTheme = tools.biScreenSetThemeTool();
        assertEquals(RiskLevel.WRITE, setTheme.riskLevel());
        assertEquals(Set.of("bi.screen.update"), setTheme.requiredPermissions());

        AgentRunContext ctx = ctxFor(10L, "designer", Set.of("bi.screen.update"));
        when(screenStore.find(88L, false)).thenReturn(Optional.of(sampleScreen(88L, "主题测试大屏", "DRAFT", oneEmptyPage())));
        when(screenStore.update(eq(88L), any(SaveScreenRequest.class))).thenReturn(true);

        for (String themeId : ALL_VALID_THEMES) {
            ObjectNode args = MAPPER.createObjectNode();
            args.put("screenId", 88L);
            args.put("themeId", themeId);
            ToolResult res = setTheme.execute(args, ctx);
            assertTrue(res.ok(), "Expected valid theme to pass: " + themeId);
            assertEquals(List.of(Map.of("type", "refresh", "target", "bi-screen", "id", 88L)), res.uiActions());
        }

        ArgumentCaptor<SaveScreenRequest> captor = ArgumentCaptor.forClass(SaveScreenRequest.class);
        verify(screenStore, times(ALL_VALID_THEMES.size())).update(eq(88L), captor.capture());
        assertEquals("minimal-gray", captor.getValue().config().path("themeId").asText());

        // Invalid themes must return fail and must not call update
        for (String bad : List.of("neon-pink", "dark", "ocean", "", "deep-space ")) {
            ObjectNode args = MAPPER.createObjectNode();
            args.put("screenId", 88L);
            args.put("themeId", bad);
            ToolResult res = setTheme.execute(args, ctx);
            assertFalse(res.ok(), "Expected invalid theme to fail: '" + bad + "'");
        }
        verify(screenStore, times(ALL_VALID_THEMES.size())).update(eq(88L), any(SaveScreenRequest.class));
    }

    @Test
    void highRiskBiAndSystemToolsRequireConfirmationWithRealPreviewsAndSelfProtection() throws Exception {
        // Screen publish & delete
        BiScreenStore screenStore = mock(BiScreenStore.class);
        BiScreenTools screenTools = new BiScreenTools(
                mock(BiScreenGroupStore.class), screenStore, mock(BiDatasetStore.class), MAPPER);
        ArrayNode pages = MAPPER.createArrayNode();
        ObjectNode p1 = pages.addObject();
        p1.put("id", "p1");
        p1.put("name", "总览");
        p1.putArray("items").addObject().put("id", "w1").put("type", "text").put("name", "标题");
        ObjectNode p2 = pages.addObject();
        p2.put("id", "p2");
        p2.put("name", "明细");
        ArrayNode p2Items = p2.putArray("items");
        p2Items.addObject().put("id", "w2").put("type", "chart").put("name", "趋势图");
        p2Items.addObject().put("id", "w3").put("type", "chart").put("name", "占比图");
        when(screenStore.find(7L, false)).thenReturn(Optional.of(sampleScreen(7L, "年度运营大屏", "DRAFT", pages)));

        PlatformAgentTool screenPublish = screenTools.biScreenPublishTool();
        PlatformAgentTool screenDelete = screenTools.biScreenDeleteTool();
        assertEquals(RiskLevel.HIGH_RISK, screenPublish.riskLevel());
        assertEquals(RiskLevel.HIGH_RISK, screenDelete.riskLevel());

        ToolPreview pubPreview = screenPublish.preview(MAPPER.readTree("{\"id\":7}"),
                ctxFor(2L, "admin", Set.of("bi.screen.publish")));
        assertTrue(pubPreview.summary().contains("年度运营大屏"));
        assertTrue(pubPreview.summary().contains("3"));
        assertFalse(pubPreview.rows().isEmpty());
        assertEquals("年度运营大屏", pubPreview.rows().get(0).get("大屏名称"));
        assertEquals(2, pubPreview.rows().get(0).get("页面数"));
        assertEquals(3, pubPreview.rows().get(0).get("组件总数"));

        ToolPreview delScreenPreview = screenDelete.preview(MAPPER.readTree("{\"id\":7}"),
                ctxFor(2L, "admin", Set.of("bi.screen.delete")));
        assertFalse(delScreenPreview.rows().isEmpty());
        assertFalse(delScreenPreview.warnings().isEmpty());
        assertTrue(delScreenPreview.summary().contains("年度运营大屏"));

        // Dashboard publish & delete
        BiDashboardStore dashStore = mock(BiDashboardStore.class);
        BiDashboardTools dashTools = new BiDashboardTools(
                mock(BiDashboardGroupStore.class), dashStore, mock(BiChartStore.class),
                mock(BiDatasetStore.class), MAPPER);
        ChartDetail chart = new ChartDetail(50L, 12L, 5L, "订单量", "BAR",
                MAPPER.createObjectNode(), MAPPER.createObjectNode(), Instant.now(), Instant.now());
        when(dashStore.find(12L)).thenReturn(Optional.of(sampleDashboard(12L, "销售驾驶舱", "DRAFT", List.of(chart))));

        PlatformAgentTool dashPublish = dashTools.biDashboardPublishTool();
        PlatformAgentTool dashDelete = dashTools.biDashboardDeleteTool();
        assertEquals(RiskLevel.HIGH_RISK, dashPublish.riskLevel());
        assertEquals(RiskLevel.HIGH_RISK, dashDelete.riskLevel());

        ToolPreview dashPubPreview = dashPublish.preview(MAPPER.readTree("{\"id\":12}"),
                ctxFor(2L, "admin", Set.of("bi.dashboard.publish")));
        assertFalse(dashPubPreview.rows().isEmpty());
        assertTrue(dashPubPreview.summary().contains("销售驾驶舱"));
        ToolPreview dashDelPreview = dashDelete.preview(MAPPER.readTree("{\"id\":12}"),
                ctxFor(2L, "admin", Set.of("bi.dashboard.delete")));
        assertFalse(dashDelPreview.rows().isEmpty());
        assertFalse(dashDelPreview.warnings().isEmpty());
        assertTrue(dashDelPreview.summary().contains("销售驾驶舱"));

        // System user disable & delete + self protection
        OrganizationService orgService = mock(OrganizationService.class);
        AccountCredentials credentials = mock(AccountCredentials.class);
        AuditLog auditLog = mock(AuditLog.class);
        SystemTools systemTools = new SystemTools(orgService, credentials, auditLog);
        when(orgService.allUsers()).thenReturn(List.of(
                new OrganizationService.User(10L, "alice", "爱丽丝", "a@example.com", "13800000001", 1L, true, Set.of(2L),
                        LocalDateTime.now(), LocalDateTime.now()),
                new OrganizationService.User(20L, "bob", "鲍勃", "b@example.com", "13800000002", 1L, true, Set.of(2L),
                        LocalDateTime.now(), null)));

        PlatformAgentTool userDisable = systemTools.systemUserDisableTool();
        PlatformAgentTool userDelete = systemTools.systemUserDeleteTool();
        assertEquals(RiskLevel.HIGH_RISK, userDisable.riskLevel());
        assertEquals(RiskLevel.HIGH_RISK, userDelete.riskLevel());

        ToolPreview disablePreview = userDisable.preview(MAPPER.readTree("{\"id\":20}"),
                ctxFor(10L, "alice", Set.of("system.user.set_status")));
        assertFalse(disablePreview.rows().isEmpty());
        assertTrue(disablePreview.summary().contains("bob"));

        ToolPreview deletePreview = userDelete.preview(MAPPER.readTree("{\"id\":20}"),
                ctxFor(10L, "alice", Set.of("system.user.delete")));
        assertFalse(deletePreview.rows().isEmpty());
        assertTrue(deletePreview.summary().contains("bob"));

        // Self-disable and self-delete must be rejected
        ToolResult selfDisable = userDisable.execute(MAPPER.readTree("{\"id\":10}"),
                ctxFor(10L, "alice", Set.of("system.user.set_status")));
        assertFalse(selfDisable.ok());
        verify(credentials, never()).setEnabled(eq(10L), anyBoolean());

        ToolResult selfDelete = userDelete.execute(MAPPER.readTree("{\"id\":10}"),
                ctxFor(10L, "alice", Set.of("system.user.delete")));
        assertFalse(selfDelete.ok());
        verify(orgService, never()).deleteUser(eq(10L), any());

        // Disabling/deleting another user succeeds
        ToolResult okDisable = userDisable.execute(MAPPER.readTree("{\"id\":20}"),
                ctxFor(10L, "alice", Set.of("system.user.set_status")));
        assertTrue(okDisable.ok());
        verify(credentials).setEnabled(20L, false);

        ToolResult okDelete = userDelete.execute(MAPPER.readTree("{\"id\":20}"),
                ctxFor(10L, "alice", Set.of("system.user.delete")));
        assertTrue(okDelete.ok());
        verify(orgService).deleteUser(20L, "alice");
    }

    @Test
    void systemUserListAndCreateNeverExposePasswordsAndRegistryValidatesAllTools() throws Exception {
        OrganizationService orgService = mock(OrganizationService.class);
        AccountCredentials credentials = mock(AccountCredentials.class);
        AuditLog auditLog = mock(AuditLog.class);
        SystemTools systemTools = new SystemTools(orgService, credentials, auditLog);

        when(orgService.allUsers()).thenReturn(List.of(
                new OrganizationService.User(2L, "charlie", "查理", "c@example.com", "13800000003", 1L, true, Set.of(2L),
                        LocalDateTime.now(), null)));
        when(orgService.createUser(eq("dave"), eq("戴夫"), eq("d@example.com"), eq(null),
                eq("Str0ng!Pass"), eq(1L), eq(true), eq(Set.of()), any())).thenReturn(3L);

        ToolResult listRes = systemTools.systemUserListTool().execute(
                MAPPER.readTree("{}"), ctxFor(1L, "admin", Set.of("system.user.read")));
        assertTrue(listRes.ok());
        String listJson = MAPPER.writeValueAsString(listRes.data());
        assertTrue(listJson.contains("charlie"));
        assertFalse(listJson.toLowerCase().contains("passwordhash"));
        assertFalse(listJson.toLowerCase().contains("password_hash"));
        assertFalse(listJson.toLowerCase().contains("password"));
        assertFalse(listJson.toLowerCase().contains("securityversion"));
        assertFalse(listJson.toLowerCase().contains("token"));

        ToolResult createRes = systemTools.systemUserCreateTool().execute(MAPPER.readTree("""
                {"username":"dave","nickname":"戴夫","email":"d@example.com","password":"Str0ng!Pass","departmentId":1}
                """), ctxFor(1L, "admin", Set.of("system.user.create")));
        assertTrue(createRes.ok(), createRes.summary());
        String createJson = MAPPER.writeValueAsString(createRes.data());
        assertFalse(createJson.contains("Str0ng!Pass"));
        assertFalse(createJson.toLowerCase().contains("password"));

        // Weak password fails before reaching service
        ToolResult weakRes = systemTools.systemUserCreateTool().execute(MAPPER.readTree("""
                {"username":"eve","password":"123","departmentId":1}
                """), ctxFor(1L, "admin", Set.of("system.user.create")));
        assertFalse(weakRes.ok());

        // Validate all BI + System tools in AgentToolRegistry against PermissionCatalog.codes()
        BiDatasetTools dsTools = new BiDatasetTools(
                mock(BiDatasetGroupStore.class), mock(BiDatasetStore.class), mock(DataSourceStore.class), MAPPER);
        BiDashboardTools dashTools = new BiDashboardTools(
                mock(BiDashboardGroupStore.class), mock(BiDashboardStore.class),
                mock(BiChartStore.class), mock(BiDatasetStore.class), MAPPER);
        BiScreenTools screenTools = new BiScreenTools(
                mock(BiScreenGroupStore.class), mock(BiScreenStore.class), mock(BiDatasetStore.class), MAPPER);

        List<PlatformAgentTool> all = List.of(
                dsTools.biDatasetListTool(),
                dsTools.biDatasetGetTool(),
                dsTools.biDatasetCreateTool(),
                dashTools.biDashboardListTool(),
                dashTools.biDashboardGetTool(),
                dashTools.biDashboardCreateDraftTool(),
                dashTools.biDashboardUpsertChartTool(),
                dashTools.biDashboardPublishTool(),
                dashTools.biDashboardDeleteTool(),
                screenTools.biScreenListTool(),
                screenTools.biScreenGetTool(),
                screenTools.biScreenCreateDraftTool(),
                screenTools.biScreenUpsertWidgetTool(),
                screenTools.biScreenSetThemeTool(),
                screenTools.biScreenPublishTool(),
                screenTools.biScreenDeleteTool(),
                systemTools.systemDeptListTool(),
                systemTools.systemRoleListTool(),
                systemTools.systemUserListTool(),
                systemTools.systemAuditSearchTool(),
                systemTools.systemUserCreateTool(),
                systemTools.systemUserUpdateTool(),
                systemTools.systemUserDisableTool(),
                systemTools.systemUserDeleteTool());

        AgentToolRegistry registry = new AgentToolRegistry(all);
        assertEquals(24, registry.all().size());

        Set<String> validCodes = PermissionCatalog.codes();
        for (PlatformAgentTool tool : registry.all()) {
            assertNotNull(tool.requiredPermissions());
            assertFalse(tool.requiredPermissions().isEmpty(), "Tool has no permission: " + tool.name());
            for (String perm : tool.requiredPermissions()) {
                assertTrue(validCodes.contains(perm),
                        "Tool " + tool.name() + " references unknown permission: " + perm);
            }
            assertTrue(Set.of("bi", "system").contains(tool.domain()),
                    "Unexpected domain for tool " + tool.name() + ": " + tool.domain());
        }
    }
}
