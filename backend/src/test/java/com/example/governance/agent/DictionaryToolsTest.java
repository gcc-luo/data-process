package com.example.governance.agent;

import com.example.governance.agent.file.ExcelInspectionService;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.agent.tools.assets.DataObjectTools;
import com.example.governance.agent.tools.assets.DatasourceTools;
import com.example.governance.agent.tools.assets.DictionaryTools;
import com.example.governance.agent.tools.assets.MasterDataTools;
import com.example.governance.agent.tools.core.UiNavigationTools;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectPreviewService;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.dictionary.DictionaryStore;
import com.example.governance.masterdata.MasterDataRecordService;
import com.example.governance.masterdata.MasterDataService;
import com.example.governance.security.PermissionCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DictionaryToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private static AgentRunContext ctxFor(long userId, Set<String> permissions) {
        return new AgentRunContext(1L, 10L, userId, "user" + userId, permissions, Map.of());
    }

    private List<PlatformAgentTool> allDictionaryTools(
            DictionaryStore dictionaryStore, AgentAttachmentStore attachmentStore) {
        DictionaryTools cfg = new DictionaryTools(
                dictionaryStore, attachmentStore, new ExcelInspectionService(), MAPPER, tempDir.toString());
        return List.of(
                cfg.dictListDirsTool(),
                cfg.dictSearchTool(),
                cfg.dictCreateTool(),
                cfg.dictUpdateTool(),
                cfg.dictBatchImportTool(),
                cfg.dictDeleteTool());
    }

    private static PlatformAgentTool findTool(List<PlatformAgentTool> tools, String name) {
        return tools.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
    }

    private static void stubBasicValidation(DictionaryStore store) {
        when(store.validate(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void batchImportPreviewDetectsExistingAndNewEntriesFromItemsArray() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        stubBasicValidation(dictStore);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(1L, null, "基础数据", 1)));
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(10L, 1L, "user_status", "用户状态", "账号状态", "varchar", 20, null, "")));

        PlatformAgentTool batchImport = findTool(allDictionaryTools(dictStore, attachmentStore), "dict.batch_import");
        assertEquals(RiskLevel.HIGH_RISK, batchImport.riskLevel());
        assertEquals(Set.of("datasource.dictionary.import"), batchImport.requiredPermissions());

        JsonNode args = MAPPER.readTree("""
                {
                  "defaultDirectoryId": 1,
                  "items": [
                    {"code": "user_status", "name": "用户状态", "meaning": "已存在", "dataType": "varchar", "length": 20},
                    {"code": "order_status", "name": "订单状态", "meaning": "订单流转状态", "dataType": "varchar", "length": 32},
                    {"code": "order_status", "name": "订单状态重复", "meaning": "批内重复", "dataType": "varchar", "length": 32}
                  ]
                }
                """);

        ToolPreview preview = batchImport.preview(args, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertEquals(3, preview.rows().size());
        assertEquals("已存在跳过", preview.rows().get(0).get("状态"));
        assertEquals("待新增", preview.rows().get(1).get("状态"));
        assertEquals("批次内重复跳过", preview.rows().get(2).get("状态"));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("user_status")));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("order_status")));
    }

    @Test
    void batchImportExecuteInsertsOnlyNonDuplicateItemsAndEmitsRefreshAction() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        stubBasicValidation(dictStore);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(1L, null, "基础数据", 1)));
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(10L, 1L, "user_status", "用户状态", "账号状态", "varchar", 20, null, "")));
        when(dictStore.create(any())).thenReturn(21L);

        PlatformAgentTool batchImport = findTool(allDictionaryTools(dictStore, attachmentStore), "dict.batch_import");
        JsonNode args = MAPPER.readTree("""
                {
                  "defaultDirectoryId": 1,
                  "items": [
                    {"code": "user_status", "name": "用户状态", "meaning": "已存在", "dataType": "varchar", "length": 20},
                    {"code": "order_status", "name": "订单状态", "meaning": "订单流转状态", "dataType": "varchar", "length": 32},
                    {"code": "order_status", "name": "订单状态重复", "meaning": "批内重复", "dataType": "varchar", "length": 32}
                  ]
                }
                """);

        ToolResult result = batchImport.execute(args, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertTrue(result.ok());
        ArgumentCaptor<DictionaryStore.Input> captor = ArgumentCaptor.forClass(DictionaryStore.Input.class);
        verify(dictStore, times(1)).create(captor.capture());
        assertEquals("order_status", captor.getValue().code());
        assertEquals(1L, captor.getValue().directoryId());
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), result.uiActions());
    }

    @Test
    void batchImportFromAttachmentValidatesOwnershipAndImportsMappedExcelRows() throws Exception {
        Path xlsx = tempDir.resolve("dicts.xlsx");
        try (var wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(xlsx)) {
            var sheet = wb.createSheet("导入页");
            var header = sheet.createRow(0);
            header.createCell(0).setCellValue("编码");
            header.createCell(1).setCellValue("中文名");
            header.createCell(2).setCellValue("说明含义");
            header.createCell(3).setCellValue("字段类型");
            header.createCell(4).setCellValue("字段长度");

            var r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("existing_code");
            r1.createCell(1).setCellValue("已有字段");
            r1.createCell(2).setCellValue("已存在");
            r1.createCell(3).setCellValue("varchar");
            r1.createCell(4).setCellValue("20");

            var r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue("new_region");
            r2.createCell(1).setCellValue("所属区域");
            r2.createCell(2).setCellValue("销售大区");
            r2.createCell(3).setCellValue("varchar");
            r2.createCell(4).setCellValue("64");
            wb.write(out);
        }

        AgentAttachment owned = new AgentAttachment(
                55L, 10L, 100L, "dicts.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                Files.size(xlsx), "dicts.xlsx", null, Instant.now().plusSeconds(3600), Instant.now());
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        when(attachmentStore.findById(55L, 100L)).thenReturn(Optional.of(owned));
        when(attachmentStore.findById(55L, 999L)).thenReturn(Optional.empty());

        DictionaryStore dictStore = mock(DictionaryStore.class);
        stubBasicValidation(dictStore);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(2L, null, "业务字典", 1)));
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(11L, 2L, "existing_code", "已有字段", "已存在", "varchar", 20, null, "")));
        when(dictStore.create(any())).thenReturn(99L);

        PlatformAgentTool batchImport = findTool(allDictionaryTools(dictStore, attachmentStore), "dict.batch_import");
        JsonNode args = MAPPER.readTree("""
                {
                  "attachmentId": 55,
                  "sheetName": "导入页",
                  "defaultDirectoryId": 2,
                  "columnMapping": {
                    "code": "编码",
                    "name": "中文名",
                    "meaning": "说明含义",
                    "dataType": "字段类型",
                    "length": "字段长度"
                  }
                }
                """);

        // Another user cannot access the attachment
        ToolResult denied = batchImport.execute(args, ctxFor(999L, Set.of("datasource.dictionary.import")));
        assertFalse(denied.ok());
        verify(dictStore, never()).create(any());

        // Owner gets accurate preview and imports only non-duplicate rows
        ToolPreview preview = batchImport.preview(args, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertEquals(2, preview.rows().size());
        assertEquals("已存在跳过", preview.rows().get(0).get("状态"));
        assertEquals("待新增", preview.rows().get(1).get("状态"));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("existing_code")));

        ToolResult ok = batchImport.execute(args, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertTrue(ok.ok());
        ArgumentCaptor<DictionaryStore.Input> captor = ArgumentCaptor.forClass(DictionaryStore.Input.class);
        verify(dictStore, times(1)).create(captor.capture());
        assertEquals("new_region", captor.getValue().code());
        assertEquals("所属区域", captor.getValue().name());
        assertEquals(64, captor.getValue().length());
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), ok.uiActions());
    }

    @Test
    void deletePreviewListsCodeAndChineseNameWithHighRiskLevel() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(10L, 1L, "user_status", "用户状态", "账号状态", "varchar", 20, null, ""),
                new DictionaryStore.Entry(11L, 1L, "pay_method", "支付方式", "结算方式", "varchar", 32, null, "")));

        PlatformAgentTool deleteTool = findTool(allDictionaryTools(dictStore, attachmentStore), "dict.delete");
        assertEquals(RiskLevel.HIGH_RISK, deleteTool.riskLevel());
        assertEquals(Set.of("datasource.dictionary.delete"), deleteTool.requiredPermissions());

        JsonNode args = MAPPER.readTree("{\"ids\":[10, 11, 999]}");
        ToolPreview preview = deleteTool.preview(args, ctxFor(100L, Set.of("datasource.dictionary.delete")));
        assertEquals(2, preview.rows().size());
        assertEquals("user_status", preview.rows().get(0).get("字典标识"));
        assertEquals("用户状态", preview.rows().get(0).get("字典名"));
        assertEquals("pay_method", preview.rows().get(1).get("字典标识"));
        assertEquals("支付方式", preview.rows().get(1).get("字典名"));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("999")));

        ToolResult result = deleteTool.execute(MAPPER.readTree("{\"id\":10}"), ctxFor(100L, Set.of("datasource.dictionary.delete")));
        assertTrue(result.ok());
        verify(dictStore).delete(10L);
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), result.uiActions());
    }

    @Test
    void createAndUpdateReturnDictionaryRefreshUiAction() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(1L, null, "基础数据", 1)));
        when(dictStore.create(any())).thenReturn(42L);
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(42L, 1L, "cust_level", "客户等级", "分级标准", "varchar", 20, null, "旧描述")));

        var tools = allDictionaryTools(dictStore, attachmentStore);
        PlatformAgentTool createTool = findTool(tools, "dict.create");
        PlatformAgentTool updateTool = findTool(tools, "dict.update");

        ToolResult created = createTool.execute(MAPPER.readTree("""
                {"directoryId":1,"code":"cust_level","name":"客户等级","meaning":"分级标准","dataType":"varchar","length":20}
                """), ctxFor(100L, Set.of("datasource.dictionary.create")));
        assertTrue(created.ok());
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), created.uiActions());

        ToolResult updated = updateTool.execute(MAPPER.readTree("""
                {"id":42,"name":"客户级别","description":"新描述"}
                """), ctxFor(100L, Set.of("datasource.dictionary.update")));
        assertTrue(updated.ok());
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), updated.uiActions());
        verify(dictStore).update(eq(42L), any());
    }

    @Test
    void registryValidatesAllCoreAndAssetsToolsAndPermissionsExistInCatalog() throws Exception {
        UiNavigationTools ui = new UiNavigationTools();
        DataSourceStore dsStore = mock(DataSourceStore.class);
        DatabaseInspector inspector = mock(DatabaseInspector.class);
        DatasourceTools dsTools = new DatasourceTools(dsStore, inspector);
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attStore = mock(AgentAttachmentStore.class);
        DictionaryTools dictTools = new DictionaryTools(
                dictStore, attStore, new ExcelInspectionService(), MAPPER, tempDir.toString());
        ObjectStore objStore = mock(ObjectStore.class);
        ObjectMetadata objMeta = mock(ObjectMetadata.class);
        ObjectPreviewService objPreview = mock(ObjectPreviewService.class);
        DataObjectTools objTools = new DataObjectTools(objStore, objMeta, objPreview);
        MasterDataService mdService = mock(MasterDataService.class);
        MasterDataRecordService mdRecords = mock(MasterDataRecordService.class);
        MasterDataTools mdTools = new MasterDataTools(mdService, mdRecords);

        List<PlatformAgentTool> all = new ArrayList<>(List.of(
                ui.uiNavigateTool(),
                ui.uiRefreshTool(),
                dsTools.datasourceListTool(),
                dsTools.datasourceTestTool(),
                dictTools.dictListDirsTool(),
                dictTools.dictSearchTool(),
                dictTools.dictCreateTool(),
                dictTools.dictUpdateTool(),
                dictTools.dictBatchImportTool(),
                dictTools.dictDeleteTool(),
                objTools.objectListTool(),
                objTools.objectPreviewTool(),
                objTools.objectRegisterTool(),
                mdTools.masterdataQueryTool(),
                mdTools.masterdataCreateTool(),
                mdTools.masterdataUpdateTool()));

        AgentToolRegistry registry = new AgentToolRegistry(all);
        assertEquals(16, registry.all().size());

        Set<String> validPerms = PermissionCatalog.codes();
        for (PlatformAgentTool tool : registry.all()) {
            assertNotNull(tool.requiredPermissions());
            assertFalse(tool.requiredPermissions().isEmpty(), "Missing permission on " + tool.name());
            for (String perm : tool.requiredPermissions()) {
                assertTrue(validPerms.contains(perm),
                        "Tool " + tool.name() + " references unknown permission: " + perm);
            }
        }

        // Verify navigation emits expected UI actions
        ToolResult nav = ui.uiNavigateTool().execute(
                MAPPER.readTree("{\"page\":\"assets/dictionary\",\"params\":{\"directoryId\":1}}"),
                ctxFor(100L, Set.of("agent.copilot.use")));
        assertTrue(nav.ok());
        assertEquals("navigate", nav.uiActions().get(0).get("type"));
        assertEquals("assets/dictionary", nav.uiActions().get(0).get("page"));

        // Verify datasource list/test never expose passwords
        DataSourceDefinition def = new DataSourceDefinition(
                "生产MySQL", "MYSQL:8", "127.0.0.1", 3306, "gov", "reader", null,
                Map.of("useSSL", "false", "password", "super-secret"));
        when(dsStore.list()).thenReturn(List.of(new DataSourceStore.Entry(1L, def)));
        when(dsStore.find(1L)).thenReturn(Optional.of(def));
        when(dsStore.passwordForExecution(1L)).thenReturn("super-secret");
        when(inspector.probe(def, "super-secret")).thenReturn(new DatabaseInspector.TestResult(false, "auth failed for ******"));

        ToolResult listRes = dsTools.datasourceListTool().execute(
                MAPPER.readTree("{}"), ctxFor(100L, Set.of("datasource.source.read")));
        String listJson = MAPPER.writeValueAsString(listRes.data());
        assertFalse(listJson.contains("super-secret"));
        assertFalse(listJson.contains("passwordCipher"));

        ToolResult testRes = dsTools.datasourceTestTool().execute(
                MAPPER.readTree("{\"id\":1}"), ctxFor(100L, Set.of("datasource.source.test")));
        assertTrue(testRes.ok());
        String testJson = MAPPER.writeValueAsString(testRes.data());
        assertFalse(testJson.contains("super-secret"));
    }
}
