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
import com.example.governance.assets.DataSourceDefinition;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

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

    private static PlatformTransactionManager stubTxManager(AtomicBoolean committed, AtomicBoolean rolledBack) {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
                committed.set(true);
            }

            @Override
            public void rollback(TransactionStatus status) {
                rolledBack.set(true);
            }
        };
    }

    private static PlatformTransactionManager noopTxManager() {
        return stubTxManager(new AtomicBoolean(), new AtomicBoolean());
    }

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
        SaveScreenRequest lastSaved = captor.getValue();
        assertEquals("minimal-gray", lastSaved.config().path("themeId").asText());
        assertEquals(1920, lastSaved.config().path("width").asInt());
        assertEquals(1080, lastSaved.config().path("height").asInt());
        assertEquals("corner", lastSaved.config().path("frameId").asText());
        assertEquals("theme", lastSaved.config().path("background").path("mode").asText());
        assertTrue(lastSaved.config().path("enableLinkage").asBoolean());
        assertEquals(1, lastSaved.pages().size());
        assertEquals("page-1", lastSaved.pages().get(0).path("id").asText());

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
                mock(BiDatasetStore.class), MAPPER, noopTxManager());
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
                mock(BiChartStore.class), mock(BiDatasetStore.class), MAPPER, noopTxManager());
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

    @Test
    void upsertWidgetPartialUpdatePreservesFieldsLocatesAcrossPagesAndCleansOldType() throws Exception {
        BiScreenStore screenStore = mock(BiScreenStore.class);
        BiDatasetStore datasetStore = mock(BiDatasetStore.class);
        BiScreenTools tools = new BiScreenTools(mock(BiScreenGroupStore.class), screenStore, datasetStore, MAPPER);
        PlatformAgentTool upsert = tools.biScreenUpsertWidgetTool();

        ArrayNode pages = MAPPER.createArrayNode();
        ObjectNode p1 = pages.addObject();
        p1.put("id", "page-1");
        p1.put("name", "总览");
        p1.putArray("items");

        ObjectNode p2 = pages.addObject();
        p2.put("id", "page-2");
        p2.put("name", "明细");
        ObjectNode existingItem = p2.putArray("items").addObject();
        existingItem.put("id", "w-page2");
        existingItem.put("type", "chart");
        existingItem.put("name", "原始标题");
        existingItem.put("x", 320);
        existingItem.put("y", 240);
        existingItem.put("width", 800);
        existingItem.put("height", 450);
        ObjectNode existingChart = existingItem.putObject("chart");
        existingChart.put("name", "原始标题");
        existingChart.put("datasetId", 5L);
        existingChart.put("chartType", "AREA");
        ObjectNode existingQc = existingChart.putObject("queryConfig");
        existingQc.putArray("dimensions").addObject().put("field", "region").put("alias", "地区").put("dateGranularity", "RAW");
        existingQc.putArray("measures").addObject().put("field", "amount").put("alias", "销售额").put("aggregation", "SUM");
        existingQc.put("limit", 500);
        ObjectNode existingStyle = existingChart.putObject("styleConfig");
        existingStyle.put("palette", "ocean");
        existingStyle.put("smooth", true);
        existingStyle.put("showLegend", false);

        when(screenStore.find(200L, false)).thenReturn(Optional.of(sampleScreen(200L, "跨页大屏", "DRAFT", pages)));
        when(datasetStore.find(5L)).thenReturn(Optional.of(sampleDataset(5L)));
        when(screenStore.update(eq(200L), any(SaveScreenRequest.class))).thenReturn(true);

        AgentRunContext ctx = ctxFor(10L, "designer", Set.of("bi.screen.update"));
        // Partial update with ONLY widgetId + title (omitting pageId, coords, chartType, datasetId, queryConfig, styleConfig)
        ToolResult res = upsert.execute(MAPPER.readTree("""
                {"screenId":200,"widgetId":"w-page2","title":"更新后的标题"}
                """), ctx);
        assertTrue(res.ok(), res.summary());

        ArgumentCaptor<SaveScreenRequest> captor = ArgumentCaptor.forClass(SaveScreenRequest.class);
        verify(screenStore).update(eq(200L), captor.capture());
        ArrayNode savedPages = (ArrayNode) captor.getValue().pages();
        // Page 1 must NOT get a duplicate item!
        assertEquals(0, savedPages.get(0).path("items").size());
        assertEquals(1, savedPages.get(1).path("items").size());
        JsonNode updated = savedPages.get(1).path("items").get(0);
        assertEquals("w-page2", updated.path("id").asText());
        assertEquals("更新后的标题", updated.path("name").asText());
        assertEquals(320, updated.path("x").asInt());
        assertEquals(240, updated.path("y").asInt());
        assertEquals(800, updated.path("width").asInt());
        assertEquals(450, updated.path("height").asInt());
        assertEquals("AREA", updated.path("chart").path("chartType").asText());
        assertEquals(5L, updated.path("chart").path("datasetId").asLong());
        assertEquals(500, updated.path("chart").path("queryConfig").path("limit").asInt());
        assertEquals("region", updated.path("chart").path("queryConfig").path("dimensions").get(0).path("field").asText());
        assertEquals("ocean", updated.path("chart").path("styleConfig").path("palette").asText());
        assertTrue(updated.path("chart").path("styleConfig").path("smooth").asBoolean());
        assertFalse(updated.path("chart").path("styleConfig").path("showLegend").asBoolean());

        // Switching widget type chart -> text removes "chart" field
        when(screenStore.find(200L, false)).thenReturn(Optional.of(sampleScreen(200L, "跨页大屏", "DRAFT", savedPages)));
        ToolResult switchRes = upsert.execute(MAPPER.readTree("""
                {"screenId":200,"widgetId":"w-page2","widgetType":"text","text":"纯文本说明"}
                """), ctx);
        assertTrue(switchRes.ok(), switchRes.summary());
        ArgumentCaptor<SaveScreenRequest> switchCaptor = ArgumentCaptor.forClass(SaveScreenRequest.class);
        verify(screenStore, times(2)).update(eq(200L), switchCaptor.capture());
        JsonNode switched = switchCaptor.getAllValues().get(1).pages().get(1).path("items").get(0);
        assertEquals("text", switched.path("type").asText());
        assertEquals("纯文本说明", switched.path("text").asText());
        assertTrue(switched.path("chart").isMissingNode());
    }

    @Test
    void dashboardUpsertChartPreservesFieldsOnPartialUpdateAndUsesTransaction() throws Exception {
        BiDashboardStore dashStore = mock(BiDashboardStore.class);
        BiChartStore chartStore = mock(BiChartStore.class);
        BiDatasetStore datasetStore = mock(BiDatasetStore.class);
        AtomicBoolean committed = new AtomicBoolean();
        AtomicBoolean rolledBack = new AtomicBoolean();
        BiDashboardTools dashTools = new BiDashboardTools(
                mock(BiDashboardGroupStore.class), dashStore, chartStore, datasetStore,
                MAPPER, stubTxManager(committed, rolledBack));
        PlatformAgentTool upsert = dashTools.biDashboardUpsertChartTool();

        ObjectNode existingQc = MAPPER.createObjectNode();
        existingQc.putArray("dimensions").addObject().put("field", "region").put("alias", "地区").put("dateGranularity", "RAW");
        existingQc.putArray("measures").addObject().put("field", "amount").put("alias", "金额").put("aggregation", "SUM");
        existingQc.put("limit", 200);
        ObjectNode existingStyle = MAPPER.createObjectNode();
        existingStyle.put("palette", "warm");
        existingStyle.put("smooth", true);
        ChartDetail existingChart = new ChartDetail(50L, 12L, 5L, "旧图表", "LINE",
                existingQc, existingStyle, Instant.now(), Instant.now());

        when(dashStore.find(12L)).thenReturn(Optional.of(sampleDashboard(12L, "销售驾驶舱", "DRAFT", List.of(existingChart))));
        when(chartStore.find(50L)).thenReturn(Optional.of(existingChart));
        when(datasetStore.find(5L)).thenReturn(Optional.of(sampleDataset(5L)));
        when(chartStore.update(eq(50L), any())).thenReturn(true);
        when(dashStore.update(eq(12L), any())).thenReturn(true);

        AgentRunContext ctx = ctxFor(10L, "analyst", Set.of("bi.dashboard.update"));
        ToolResult updated = upsert.execute(MAPPER.readTree("""
                {"dashboardId":12,"chartId":50,"title":"新图表标题","styleConfig":{"showLabel":true}}
                """), ctx);
        assertTrue(updated.ok(), updated.summary());
        assertTrue(committed.get());
        assertFalse(rolledBack.get());

        ArgumentCaptor<com.example.governance.bi.chart.BiChartModels.SaveChartRequest> reqCaptor =
                ArgumentCaptor.forClass(com.example.governance.bi.chart.BiChartModels.SaveChartRequest.class);
        verify(chartStore).update(eq(50L), reqCaptor.capture());
        assertEquals("新图表标题", reqCaptor.getValue().name());
        assertEquals("LINE", reqCaptor.getValue().chartType());
        assertEquals(5L, reqCaptor.getValue().datasetId());
        assertEquals(200, reqCaptor.getValue().queryConfig().path("limit").asInt());
        assertEquals("warm", reqCaptor.getValue().styleConfig().path("palette").asText());
        assertTrue(reqCaptor.getValue().styleConfig().path("smooth").asBoolean());
        assertTrue(reqCaptor.getValue().styleConfig().path("showLabel").asBoolean());

        // Rollback when dashboardStore.update fails during create
        committed.set(false);
        rolledBack.set(false);
        when(chartStore.create(any())).thenReturn(51L);
        when(dashStore.update(eq(12L), any())).thenReturn(false);
        ToolResult failedCreate = upsert.execute(MAPPER.readTree("""
                {"dashboardId":12,"title":"新增失败测试","chartType":"BAR","datasetId":5}
                """), ctx);
        assertFalse(failedCreate.ok());
        assertFalse(committed.get());
        assertTrue(rolledBack.get());
    }

    @Test
    void datasetCreateRejectsUnsafeSqlAndInvalidCalculatedField() throws Exception {
        BiDatasetStore datasetStore = mock(BiDatasetStore.class);
        DataSourceStore dsStore = mock(DataSourceStore.class);
        when(dsStore.find(1L)).thenReturn(Optional.of(new DataSourceDefinition(
                "测试库", "MYSQL:8", "127.0.0.1", 3306, "gov", "reader", null, Map.of())));

        BiDatasetTools dsTools = new BiDatasetTools(
                mock(BiDatasetGroupStore.class), datasetStore, dsStore, MAPPER);
        PlatformAgentTool create = dsTools.biDatasetCreateTool();
        AgentRunContext ctx = ctxFor(10L, "analyst", Set.of("bi.dataset.create"));

        // DDL/DML rejected
        ToolResult dml = create.execute(MAPPER.readTree("""
                {
                  "name": "危险数据集",
                  "sourceId": 1,
                  "sqlText": "DELETE FROM users",
                  "fields": [{"originName": "id", "dataType": "NUMBER"}]
                }
                """), ctx);
        assertFalse(dml.ok());

        // Multi-statement SQL rejected
        ToolResult multi = create.execute(MAPPER.readTree("""
                {
                  "name": "多语句数据集",
                  "sourceId": 1,
                  "sqlText": "SELECT 1 AS a; DROP TABLE users",
                  "fields": [{"originName": "a", "dataType": "NUMBER"}]
                }
                """), ctx);
        assertFalse(multi.ok());

        // Invalid calculated field expression rejected
        ToolResult badCalc = create.execute(MAPPER.readTree("""
                {
                  "name": "计算字段异常数据集",
                  "sourceId": 1,
                  "tableName": "orders",
                  "fields": [
                    {"originName": "amount", "dataType": "NUMBER"},
                    {"displayName": "非法字段", "dataType": "NUMBER", "isCalculated": true, "expression": "SLEEP(5)"}
                  ]
                }
                """), ctx);
        assertFalse(badCalc.ok());

        verify(datasetStore, never()).create(any(), eq(10L));
    }

    @Test
    void systemUserUpdateBlocksDisableBypassAndInvalidUsernameAndProtectsDefaultAdmin() throws Exception {
        OrganizationService orgService = mock(OrganizationService.class);
        AccountCredentials credentials = mock(AccountCredentials.class);
        AuditLog auditLog = mock(AuditLog.class);
        SystemTools systemTools = new SystemTools(orgService, credentials, auditLog);

        when(orgService.allUsers()).thenReturn(List.of(
                new OrganizationService.User(1L, "admin", "管理员", "admin@example.com", null, 1L, true, Set.of(1L),
                        LocalDateTime.now(), null),
                new OrganizationService.User(20L, "bob", "鲍勃", "b@example.com", null, 1L, true, Set.of(2L),
                        LocalDateTime.now(), null)));

        AgentRunContext ctx = ctxFor(10L, "manager", Set.of("system.user.update", "system.user.set_status", "system.user.delete"));
        PlatformAgentTool updateTool = systemTools.systemUserUpdateTool();

        // Bypass attempt: enabled=false on enabled user must be rejected
        ToolResult bypass = updateTool.execute(MAPPER.readTree("{\"id\":20,\"enabled\":false}"), ctx);
        assertFalse(bypass.ok());
        assertTrue(bypass.summary().contains("system.user.disable"));
        verify(orgService, never()).updateUser(eq(20L), any(), any(), any(), any(), eq(1L), eq(false), any(), any());

        // Blank and non-string username rejected
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":20,\"username\":\"   \"}"), ctx).ok());
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":20,\"username\":12345}"), ctx).ok());

        // Default admin id=1L protected from disable and delete
        assertFalse(systemTools.systemUserDisableTool().execute(MAPPER.readTree("{\"id\":1}"), ctx).ok());
        verify(credentials, never()).setEnabled(eq(1L), anyBoolean());
        assertFalse(systemTools.systemUserDeleteTool().execute(MAPPER.readTree("{\"id\":1}"), ctx).ok());
        verify(orgService, never()).deleteUser(eq(1L), any());
    }
}
