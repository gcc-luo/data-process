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
import com.example.governance.security.PermissionCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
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

    private List<PlatformAgentTool> allDictionaryTools(
            DictionaryStore dictionaryStore, AgentAttachmentStore attachmentStore) {
        return allDictionaryTools(dictionaryStore, attachmentStore, new ExcelInspectionService(), noopTxManager());
    }

    private List<PlatformAgentTool> allDictionaryTools(
            DictionaryStore dictionaryStore,
            AgentAttachmentStore attachmentStore,
            ExcelInspectionService inspectionService,
            PlatformTransactionManager txManager) {
        DictionaryTools cfg = new DictionaryTools(
                dictionaryStore, attachmentStore, inspectionService, txManager, tempDir.toString());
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
                    {"code": "USER_STATUS", "name": "用户状态", "meaning": "大小写不敏感已存在", "dataType": "varchar", "length": 20},
                    {"code": "order_status", "name": "订单状态", "meaning": "订单流转状态", "dataType": "varchar", "length": 32},
                    {"code": "Order_Status", "name": "订单状态重复", "meaning": "批内大小写重复", "dataType": "varchar", "length": 32}
                  ]
                }
                """);

        ToolPreview preview = batchImport.preview(args, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertEquals(3, preview.rows().size());
        assertEquals("已存在跳过", preview.rows().get(0).get("状态"));
        assertEquals("待新增", preview.rows().get(1).get("状态"));
        assertEquals("批次内重复跳过", preview.rows().get(2).get("状态"));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("USER_STATUS")));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("Order_Status")));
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
                    {"code": "USER_STATUS", "name": "用户状态", "meaning": "已存在", "dataType": "varchar", "length": 20},
                    {"code": "order_status", "name": "订单状态", "meaning": "订单流转状态", "dataType": "varchar", "length": 32},
                    {"code": "Order_Status", "name": "订单状态重复", "meaning": "批内重复", "dataType": "varchar", "length": 32}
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
    void batchImportValidatesDirectoryExistenceRejectsOverLimitAndReturnsFailWhenAllFail() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        stubBasicValidation(dictStore);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(1L, null, "基础数据", 1)));
        when(dictStore.entries()).thenReturn(List.of());

        PlatformAgentTool batchImport = findTool(allDictionaryTools(dictStore, attachmentStore), "dict.batch_import");

        // Non-existent explicit directoryId and non-integer directoryId must NOT silently fall back to defaultDirectoryId
        JsonNode badDirArgs = MAPPER.readTree("""
                {
                  "defaultDirectoryId": 1,
                  "items": [
                    {"directoryId": 999, "code": "c1", "name": "名称1", "meaning": "含义1", "dataType": "varchar"},
                    {"directoryId": "abc", "code": "c2", "name": "名称2", "meaning": "含义2", "dataType": "varchar"}
                  ]
                }
                """);
        ToolPreview preview = batchImport.preview(badDirArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertEquals("校验失败跳过", preview.rows().get(0).get("状态"));
        assertEquals("校验失败跳过", preview.rows().get(1).get("状态"));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("999")));
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("abc")));

        ToolResult allFailed = batchImport.execute(badDirArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertFalse(allFailed.ok());
        assertTrue(allFailed.uiActions().isEmpty());
        verify(dictStore, never()).create(any());

        // >5000 items rejected
        ObjectNode hugeArgs = MAPPER.createObjectNode();
        hugeArgs.put("defaultDirectoryId", 1);
        ArrayNode hugeItems = hugeArgs.putArray("items");
        for (int i = 0; i < DictionaryTools.MAX_IMPORT_ROWS + 1; i++) {
            ObjectNode row = hugeItems.addObject();
            row.put("code", "code_" + i);
            row.put("name", "名称" + i);
            row.put("meaning", "含义" + i);
            row.put("dataType", "varchar");
        }
        ToolPreview hugePreview = batchImport.preview(hugeArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertTrue(hugePreview.rows().isEmpty());
        assertTrue(hugePreview.warnings().stream().anyMatch(w -> w.contains("5000")));

        ToolResult hugeExec = batchImport.execute(hugeArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertFalse(hugeExec.ok());
        assertTrue(hugeExec.summary().contains("5000"));
        verify(dictStore, never()).create(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void batchImportCapsDetailListsWhileKeepingAccurateCountsAndWarnsOnTruncatedAttachment() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        stubBasicValidation(dictStore);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(1L, null, "基础数据", 1)));
        when(dictStore.entries()).thenReturn(List.of());
        when(dictStore.create(any())).thenReturn(1L);

        // 120 items -> created list capped at 100, createdCount = 120
        ObjectNode manyArgs = MAPPER.createObjectNode();
        manyArgs.put("defaultDirectoryId", 1);
        ArrayNode items = manyArgs.putArray("items");
        for (int i = 0; i < 120; i++) {
            ObjectNode row = items.addObject();
            row.put("code", "item_" + i);
            row.put("name", "项" + i);
            row.put("meaning", "含义" + i);
            row.put("dataType", "varchar");
        }
        PlatformAgentTool batchImport = findTool(allDictionaryTools(dictStore, attachmentStore), "dict.batch_import");
        ToolResult manyRes = batchImport.execute(manyArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertTrue(manyRes.ok());
        Map<String, Object> manyData = (Map<String, Object>) manyRes.data();
        assertEquals(120, manyData.get("createdCount"));
        assertEquals(100, ((List<?>) manyData.get("created")).size());
        assertEquals(true, manyData.get("detailsTruncated"));

        // Truncated attachment emits explicit warning in both preview and execute
        Path csv = tempDir.resolve("truncated.csv");
        Files.writeString(csv, "字典标识,字典名,字典含义,类型\ntrunc_code,截断项,测试,varchar\n");
        AgentAttachment owned = new AgentAttachment(
                77L, 10L, 100L, "truncated.csv", "text/csv",
                Files.size(csv), "truncated.csv", null, Instant.now().plusSeconds(3600), Instant.now());
        when(attachmentStore.findById(77L, 100L)).thenReturn(Optional.of(owned));

        ExcelInspectionService mockInspector = mock(ExcelInspectionService.class);
        when(mockInspector.resolveSafePath(any(), eq("truncated.csv"))).thenReturn(csv);
        when(mockInspector.readPage(eq(csv), any(), anyInt(), anyInt())).thenReturn(
                new ExcelInspectionService.SheetPage(
                        "Sheet1",
                        List.of("字典标识", "字典名", "字典含义", "类型"),
                        0, 500, 5000,
                        List.of(Map.of("字典标识", "trunc_code", "字典名", "截断项", "字典含义", "测试", "类型", "varchar")),
                        false, true));

        PlatformAgentTool truncImport = findTool(
                allDictionaryTools(dictStore, attachmentStore, mockInspector, noopTxManager()),
                "dict.batch_import");
        JsonNode truncArgs = MAPPER.readTree("{\"attachmentId\":77,\"defaultDirectoryId\":1}");

        ToolPreview truncPreview = truncImport.preview(truncArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertTrue(truncPreview.warnings().stream().anyMatch(w -> w.contains("5000") && w.contains("截断")));

        ToolResult truncExec = truncImport.execute(truncArgs, ctxFor(100L, Set.of("datasource.dictionary.import")));
        assertTrue(truncExec.ok());
        assertTrue(truncExec.summary().contains("5000"));
        Map<String, Object> truncData = (Map<String, Object>) truncExec.data();
        assertEquals(true, truncData.get("truncated"));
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
    void deletePreviewListsCodeAndChineseNameAndExecuteRunsAtomicallyInTransaction() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(10L, 1L, "user_status", "用户状态", "账号状态", "varchar", 20, null, ""),
                new DictionaryStore.Entry(11L, 1L, "pay_method", "支付方式", "结算方式", "varchar", 32, null, "")));

        AtomicBoolean committed = new AtomicBoolean();
        AtomicBoolean rolledBack = new AtomicBoolean();
        PlatformAgentTool deleteTool = findTool(
                allDictionaryTools(dictStore, attachmentStore, new ExcelInspectionService(), stubTxManager(committed, rolledBack)),
                "dict.delete");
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
        assertTrue(committed.get());
        assertFalse(rolledBack.get());
        verify(dictStore).delete(10L);
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), result.uiActions());

        // Rollback when a mid-batch delete fails
        committed.set(false);
        rolledBack.set(false);
        doThrow(new IllegalArgumentException("被引用无法删除")).when(dictStore).delete(11L);
        assertThrows(IllegalArgumentException.class,
                () -> deleteTool.execute(MAPPER.readTree("{\"ids\":[10, 11]}"), ctxFor(100L, Set.of("datasource.dictionary.delete"))));
        assertFalse(committed.get());
        assertTrue(rolledBack.get());
    }

    @Test
    void createAndUpdatePreserveOmittedFieldsAndRejectInvalidTypes() throws Exception {
        DictionaryStore dictStore = mock(DictionaryStore.class);
        AgentAttachmentStore attachmentStore = mock(AgentAttachmentStore.class);
        when(dictStore.directories()).thenReturn(List.of(
                new DictionaryStore.Directory(1L, null, "基础数据", 1)));
        when(dictStore.create(any())).thenReturn(42L);
        when(dictStore.entries()).thenReturn(List.of(
                new DictionaryStore.Entry(42L, 1L, "cust_level", "客户等级", "分级标准", "decimal", 10, 2, "旧描述")));

        var tools = allDictionaryTools(dictStore, attachmentStore);
        PlatformAgentTool createTool = findTool(tools, "dict.create");
        PlatformAgentTool updateTool = findTool(tools, "dict.update");

        ToolResult created = createTool.execute(MAPPER.readTree("""
                {"directoryId":1,"code":"cust_level","name":"客户等级","meaning":"分级标准","dataType":"decimal","length":10,"precision":2}
                """), ctxFor(100L, Set.of("datasource.dictionary.create")));
        assertTrue(created.ok());
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), created.uiActions());

        // Partial update keeps omitted fields untouched
        ToolResult updated = updateTool.execute(MAPPER.readTree("""
                {"id":42,"name":"客户级别","description":"新描述"}
                """), ctxFor(100L, Set.of("datasource.dictionary.update")));
        assertTrue(updated.ok());
        assertEquals(List.of(Map.of("type", "refresh", "target", "dictionary")), updated.uiActions());
        ArgumentCaptor<DictionaryStore.Input> captor = ArgumentCaptor.forClass(DictionaryStore.Input.class);
        verify(dictStore).update(eq(42L), captor.capture());
        assertEquals(1L, captor.getValue().directoryId());
        assertEquals("cust_level", captor.getValue().code());
        assertEquals("客户级别", captor.getValue().name());
        assertEquals("分级标准", captor.getValue().meaning());
        assertEquals("decimal", captor.getValue().dataType());
        assertEquals(10, captor.getValue().length());
        assertEquals(2, captor.getValue().precision());
        assertEquals("新描述", captor.getValue().description());

        // Explicit null clears length
        ToolResult cleared = updateTool.execute(MAPPER.readTree("""
                {"id":42,"length":null,"precision":null}
                """), ctxFor(100L, Set.of("datasource.dictionary.update")));
        assertTrue(cleared.ok());
        verify(dictStore, times(2)).update(eq(42L), captor.capture());
        assertNull(captor.getValue().length());
        assertNull(captor.getValue().precision());

        // Invalid types rejected with ok=false (no silent nulling/fallback)
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":42,\"length\":\"20\"}"),
                ctxFor(100L, Set.of("datasource.dictionary.update"))).ok());
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":42,\"length\":10.5}"),
                ctxFor(100L, Set.of("datasource.dictionary.update"))).ok());
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":42,\"directoryId\":\"bad\"}"),
                ctxFor(100L, Set.of("datasource.dictionary.update"))).ok());
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":42,\"directoryId\":999}"),
                ctxFor(100L, Set.of("datasource.dictionary.update"))).ok());
        assertFalse(updateTool.execute(MAPPER.readTree("{\"id\":42,\"directoryPath\":\"  \"}"),
                ctxFor(100L, Set.of("datasource.dictionary.update"))).ok());
    }

    @Test
    void objectPreviewValidatesFiltersAndSanitizesUnexpectedErrors() throws Exception {
        ObjectStore objStore = mock(ObjectStore.class);
        ObjectMetadata objMeta = mock(ObjectMetadata.class);
        ObjectPreviewService objPreview = mock(ObjectPreviewService.class);
        DataObjectTools objTools = new DataObjectTools(objStore, objMeta, objPreview);
        PlatformAgentTool previewTool = objTools.objectPreviewTool();
        AgentRunContext ctx = ctxFor(100L, Set.of("datasource.object.preview"));

        // Missing field / missing operator / unsupported operator
        assertFalse(previewTool.execute(
                MAPPER.readTree("{\"objectId\":1,\"filters\":[{\"operator\":\"EQ\",\"value\":\"x\"}]}"), ctx).ok());
        assertFalse(previewTool.execute(
                MAPPER.readTree("{\"objectId\":1,\"filters\":[{\"field\":\"name\"}]}"), ctx).ok());
        assertFalse(previewTool.execute(
                MAPPER.readTree("{\"objectId\":1,\"filters\":[{\"field\":\"name\",\"operator\":\"DROP_TABLE\",\"value\":\"x\"}]}"), ctx).ok());
        assertFalse(previewTool.execute(
                MAPPER.readTree("{\"objectId\":1,\"filters\":[\"not-an-object\"]}"), ctx).ok());

        // Underlying exception details must not leak to caller
        when(objPreview.preview(eq(100L), eq(1L), any(), eq(1), eq(20), any()))
                .thenThrow(new SQLException("JDBC url=jdbc:mysql://secret-host:3306 password=leak"));
        ToolResult failed = previewTool.execute(
                MAPPER.readTree("{\"objectId\":1,\"filters\":[{\"field\":\"name\",\"operator\":\"eq\",\"value\":\"a\"}]}"), ctx);
        assertFalse(failed.ok());
        assertFalse(failed.summary().contains("secret-host"));
        assertFalse(failed.summary().contains("password"));
        assertEquals("预览数据对象失败，请检查数据源连接或筛选条件", failed.summary());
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
                dictStore, attStore, new ExcelInspectionService(), noopTxManager(), tempDir.toString());
        ObjectStore objStore = mock(ObjectStore.class);
        ObjectMetadata objMeta = mock(ObjectMetadata.class);
        ObjectPreviewService objPreview = mock(ObjectPreviewService.class);
        DataObjectTools objTools = new DataObjectTools(objStore, objMeta, objPreview);
        MasterDataRecordService mdRecords = mock(MasterDataRecordService.class);
        MasterDataTools mdTools = new MasterDataTools(mdRecords);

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
