package com.example.governance.askdata;

import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.knowledge.AskDataKnowledgeController;
import com.example.governance.askdata.knowledge.AskDataKnowledgeController.BatchDeleteRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeController.RetrievalDebugRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeController.SaveDirRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeController.TestSqlRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeDirStore;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.DirSortItem;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.SaveKnowledgeRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels.SaveModelRequest;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.askdata.rag.InMemoryVectorIndexStore;
import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditCatalog;
import com.example.governance.security.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AskDataRagPipelineTest {

    private static DriverManagerDataSource createH2() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    private static JdbcTemplate initDb(DriverManagerDataSource db) {
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
        return jdbc;
    }

    private static CredentialCipher testCipher() {
        return new CredentialCipher(Base64.getEncoder().encodeToString(
                "01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));
    }

    private static Authentication adminAuth() {
        var principal = new AccountPrincipal(1L, "v", "admin", "h", true, List.of());
        return new UsernamePasswordAuthenticationToken(principal, null, List.of());
    }

    @Test
    void runsHybridRetrievalWithScopeFilteringRerankThresholdAndGracefulDegradation() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", ex -> {
            byte[] resp = "{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.createContext("/v1/rerank", ex -> {
            byte[] resp = "{\"results\":[{\"index\":0,\"relevance_score\":0.91},{\"index\":1,\"relevance_score\":0.20}]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.start();

        try {
            var db = createH2();
            var jdbc = initDb(db);
            var tx = new DataSourceTransactionManager(db);
            var modelStore = new AskDataModelStore(jdbc, tx, testCipher());
            var kbStore = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

            modelStore.create(new SaveModelRequest("emb", "EMBEDDING", "CUSTOM", base, "bge-m3", "", 2, 0.1, 1024, 15, 6, 0.35, true), 1L);
            long rrId = modelStore.create(new SaveModelRequest("rr", "RERANK", "CUSTOM", base, "bge-rr", "", null, 0.1, 1024, 15, 6, 0.35, true), 1L);

            long gmvId = kbStore.create(new SaveKnowledgeRequest(null, "TERM", "有效成交额 GMV", "SUM(pay_amount)", List.of("销售额"), null, "BI_DATASET", 10L, "销售宽表", 500, 80, "MANUAL", true), 1L);
            long otherScopeId = kbStore.create(new SaveKnowledgeRequest(null, "TERM", "其他数据集术语", "SUM(cost)", List.of("成本"), null, "BI_DATASET", 99L, "无关表", 500, 80, "MANUAL", true), 1L);
            long noiseId = kbStore.create(new SaveKnowledgeRequest(null, "RULE", "物流退货规则", "退货率说明", List.of(), null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);

            var vectorIndex = new InMemoryVectorIndexStore(kbStore);
            var pipeline = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(new ObjectMapper()), vectorIndex);
            pipeline.reindexItem(gmvId);
            pipeline.reindexItem(otherScopeId);
            pipeline.reindexItem(noiseId);

            var result = pipeline.retrieve("统计销售额GMV", "BI_DATASET", 10L, 6);
            assertFalse(result.vectorDegraded());
            assertFalse(result.rerankDegraded());
            // otherScopeId filtered out by scope; noiseId filtered out by rerank threshold 0.35
            assertEquals(1, result.keptChunks().size());
            assertEquals(gmvId, result.keptChunks().get(0).itemId());
            assertTrue(result.allCandidates().stream().noneMatch(c -> c.itemId() == otherScopeId));

            // Disable rerank model -> graceful degradation to RRF
            modelStore.update(rrId, new SaveModelRequest("rr", "RERANK", "CUSTOM", base, "bge-rr", "", null, 0.1, 1024, 15, 6, 0.35, false));
            var degraded = pipeline.retrieve("统计销售额GMV", "BI_DATASET", 10L, 6);
            assertTrue(degraded.rerankDegraded());
            assertFalse(degraded.keptChunks().isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void degradesToBm25WhenNoEmbeddingModelIsEnabledAndPreservesPendingChunks() {
        var db = createH2();
        var jdbc = initDb(db);
        var tx = new DataSourceTransactionManager(db);
        var modelStore = new AskDataModelStore(jdbc, tx, testCipher());
        var kbStore = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());

        long gmvId = kbStore.create(new SaveKnowledgeRequest(
                null, "TERM", "有效成交额 GMV", "SUM(pay_amount)", List.of("销售额"),
                null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);
        long otherId = kbStore.create(new SaveKnowledgeRequest(
                null, "RULE", "物流退货规则", "退货率统计说明", List.of(),
                null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);

        var vectorIndex = new InMemoryVectorIndexStore(kbStore);
        var pipeline = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(new ObjectMapper()), vectorIndex);
        var summary = pipeline.reindexAll();

        assertEquals(2, summary.total());
        assertEquals(0, summary.ready());
        assertEquals(0, summary.failed());
        assertEquals(2, summary.pending());
        assertEquals("PENDING", kbStore.find(gmvId).orElseThrow().indexStatus());
        assertEquals(1, kbStore.find(gmvId).orElseThrow().chunkCount());

        var result = pipeline.retrieve("销售额 GMV", "GLOBAL", null, 6);
        assertTrue(result.vectorDegraded());
        assertTrue(result.rerankDegraded());
        assertFalse(result.keptChunks().isEmpty());
        assertEquals(gmvId, result.keptChunks().get(0).itemId());
        assertTrue(result.keptChunks().stream().noneMatch(c -> c.itemId() == otherId));
    }

    @Test
    void recordsFailedStatusOnEmbeddingErrorAndStillServesBm25AndHandlesNullDeleteBatch() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", ex -> {
            byte[] resp = "{\"error\":{\"message\":\"upstream embedding unavailable\"}}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(500, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.start();

        try {
            var db = createH2();
            var jdbc = initDb(db);
            var tx = new DataSourceTransactionManager(db);
            var modelStore = new AskDataModelStore(jdbc, tx, testCipher());
            var kbStore = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

            modelStore.create(new SaveModelRequest("emb", "EMBEDDING", "CUSTOM", base, "bge-m3", "", 2, 0.1, 1024, 10, 6, 0.35, true), 1L);
            long termId = kbStore.create(new SaveKnowledgeRequest(
                    null, "TERM", "客单价 ARPU", "总收入除以活跃用户数", List.of("平均消费"),
                    null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);

            var vectorIndex = new InMemoryVectorIndexStore(kbStore);
            var pipeline = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(new ObjectMapper()), vectorIndex);
            var summary = pipeline.reindexAll();

            assertEquals(1, summary.failed());
            var item = kbStore.find(termId).orElseThrow();
            assertEquals("FAILED", item.indexStatus());
            assertTrue(item.indexError().contains("500"));
            assertEquals(1, item.chunkCount());

            var result = pipeline.retrieve("客单价 ARPU", "GLOBAL", null, 6);
            assertTrue(result.vectorDegraded());
            assertEquals(1, result.keptChunks().size());
            assertEquals(termId, result.keptChunks().get(0).itemId());

            // Null-safe deleteBatch
            assertDoesNotThrow(() -> kbStore.deleteBatch(Arrays.asList((Long) null)));
            kbStore.deleteBatch(Arrays.asList(termId, null));
            assertTrue(kbStore.find(termId).isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void controllerSupportsCrudImportDocSqlValidationPreviewAndAuditLabels() throws Exception {
        var db = createH2();
        var jdbc = initDb(db);
        var tx = new DataSourceTransactionManager(db);
        var cipher = testCipher();
        var modelStore = new AskDataModelStore(jdbc, tx, cipher);
        var dirStore = new AskDataKnowledgeDirStore(jdbc, tx);
        var kbStore = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());
        var vectorIndex = new InMemoryVectorIndexStore(kbStore);
        var pipeline = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(new ObjectMapper()), vectorIndex);

        var dsStore = new DataSourceStore(jdbc, cipher);
        long sourceId = dsStore.create(new DataSourceDefinition("demo-mysql", "MYSQL:8.x", "127.0.0.1", 3306, "demo", "sa", null, Map.of()), "secret");
        var dsProvider = mock(ExecutionDataSourceProvider.class);
        when(dsProvider.get(sourceId)).thenReturn(db);

        var controller = new AskDataKnowledgeController(
                dirStore, kbStore, pipeline, vectorIndex, dsStore, dsProvider, null, null, new AuditLog(jdbc));
        var auth = adminAuth();

        // Knowledge targets discovery (datasets + dataSources without credentials)
        var groupStore = new BiDatasetGroupStore(jdbc, tx);
        long folderId = groupStore.createFolder(null, "交易域", 1L);
        var targetsController = new AskDataKnowledgeController(
                dirStore,
                kbStore,
                pipeline,
                vectorIndex,
                dsStore,
                groupStore,
                new AskDataSqlValidator(),
                AskDataQueryExecutor.forDataSourceOnly(dsStore, dsProvider, null, null),
                new AuditLog(jdbc));
        var targetsResp = targetsController.listTargets();
        assertEquals(1, targetsResp.datasets().size());
        assertEquals(folderId, targetsResp.datasets().get(0).id());
        assertEquals(1, targetsResp.dataSources().size());
        assertEquals(sourceId, targetsResp.dataSources().get(0).id());
        assertEquals("demo-mysql", targetsResp.dataSources().get(0).name());
        assertEquals("demo", targetsResp.dataSources().get(0).database());

        // Directory CRUD & sort
        long dirA = ((Number) controller.createDir(new SaveDirRequest("财务域", null), auth).getBody().get("id")).longValue();
        long dirB = ((Number) controller.createDir(new SaveDirRequest("销售域", null), auth).getBody().get("id")).longValue();
        controller.renameDir(dirB, new SaveDirRequest("交易域", null), auth);
        controller.sortDirs(List.of(new DirSortItem(dirB, null, 0), new DirSortItem(dirA, null, 1)), auth);
        assertEquals(2, controller.listDirs().size());

        // Document import
        String md = "# 交易口径\n\n" + "有效成交额需剔除退款订单与测试账号。\n".repeat(12);
        var mdFile = new MockMultipartFile("file", "trade-rules.md", "text/markdown", md.getBytes(StandardCharsets.UTF_8));
        var importResp = controller.importDocument(mdFile, dirB, null, "GLOBAL", null, null, 200, 30, auth);
        long docId = ((Number) importResp.getBody().get("id")).longValue();
        assertTrue(((Number) importResp.getBody().get("chunkCount")).intValue() >= 2);

        // Invalid extension, blank filename, NUL bytes, and invalid UTF-8 bytes rejected
        var badExt = new MockMultipartFile("file", "bad.pdf", "application/pdf", "hello".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,
                () -> controller.importDocument(badExt, dirB, null, "GLOBAL", null, null, null, null, auth));
        var blankName = new MockMultipartFile("file", "   ", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,
                () -> controller.importDocument(blankName, dirB, null, "GLOBAL", null, null, null, null, auth));
        var nulFile = new MockMultipartFile("file", "nul.txt", "text/plain", "abc\0def".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,
                () -> controller.importDocument(nulFile, dirB, null, "GLOBAL", null, null, null, null, auth));
        var nonUtf8 = new MockMultipartFile("file", "gbk.txt", "text/plain", new byte[]{(byte) 0xFF, (byte) 0xFE, 0x41});
        assertThrows(IllegalArgumentException.class,
                () -> controller.importDocument(nonUtf8, dirB, null, "GLOBAL", null, null, null, null, auth));

        // SQL test: syntax-only & dangerous SQL rejection & DATA_SOURCE preview
        var validSyntax = controller.testSql(new TestSqlRequest("SELECT id, title FROM askdata_knowledge_items", "GLOBAL", null));
        assertTrue(validSyntax.valid());
        var rejectedDml = controller.testSql(new TestSqlRequest("DELETE FROM askdata_knowledge_items", "GLOBAL", null));
        assertFalse(rejectedDml.valid());

        var previewResult = controller.testSql(new TestSqlRequest(
                "SELECT id, title FROM askdata_knowledge_items WHERE id = " + docId, "DATA_SOURCE", sourceId));
        assertTrue(previewResult.valid(), previewResult.message());
        assertEquals(List.of("ID", "TITLE"), previewResult.columns().stream().map(String::toUpperCase).toList());
        assertEquals(1, previewResult.rows().size());

        // Retrieval debug
        var debugRes = controller.retrievalDebug(new RetrievalDebugRequest("有效成交额", "GLOBAL", null, 5));
        assertFalse(debugRes.keptChunks().isEmpty());
        assertEquals(docId, debugRes.keptChunks().get(0).itemId());

        // Batch delete removes from DB and vector index
        controller.batchDelete(new BatchDeleteRequest(List.of(docId)), auth);
        assertTrue(kbStore.find(docId).isEmpty());
        assertTrue(controller.retrievalDebug(new RetrievalDebugRequest("有效成交额", "GLOBAL", null, 5)).keptChunks().isEmpty());

        // AuditCatalog labels check
        for (String action : List.of(
                "askdata.knowledge_dir.create", "askdata.knowledge_dir.update",
                "askdata.knowledge_dir.delete", "askdata.knowledge_dir.sort",
                "askdata.knowledge.create", "askdata.knowledge.update",
                "askdata.knowledge.delete", "askdata.knowledge.import",
                "askdata.knowledge.reindex", "askdata.knowledge.reindex_all")) {
            assertNotEquals(action, AuditCatalog.actionLabel(action), "Missing action label: " + action);
        }
        assertNotEquals("askdata_knowledge", AuditCatalog.objectTypeLabel("askdata_knowledge"));
        assertNotEquals("askdata_knowledge_dir", AuditCatalog.objectTypeLabel("askdata_knowledge_dir"));
    }

    @Test
    void degradesWhenVectorDimensionMismatchesOrRerankReturnsEmptyResults() throws Exception {
        var embResp = new AtomicReference<>("{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}");
        var rerankResp = new AtomicReference<>("{\"results\":[]}");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", ex -> {
            byte[] resp = embResp.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.createContext("/v1/rerank", ex -> {
            byte[] resp = rerankResp.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        server.start();

        try {
            var db = createH2();
            var jdbc = initDb(db);
            var tx = new DataSourceTransactionManager(db);
            var modelStore = new AskDataModelStore(jdbc, tx, testCipher());
            var kbStore = new AskDataKnowledgeStore(jdbc, tx, new ObjectMapper());
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";

            modelStore.create(new SaveModelRequest("emb", "EMBEDDING", "CUSTOM", base, "bge-m3", "", 2, 0.1, 1024, 15, 6, 0.35, true), 1L);
            modelStore.create(new SaveModelRequest("rr", "RERANK", "CUSTOM", base, "bge-rr", "", null, 0.1, 1024, 15, 6, 0.35, true), 1L);

            long gmvId = kbStore.create(new SaveKnowledgeRequest(
                    null, "TERM", "有效成交额 GMV", "SUM(pay_amount)", List.of("销售额"),
                    null, "GLOBAL", null, "全局通用", 500, 80, "MANUAL", true), 1L);

            var vectorIndex = new InMemoryVectorIndexStore(kbStore);
            var pipeline = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(new ObjectMapper()), vectorIndex);
            pipeline.reindexItem(gmvId);

            // 1. Stored vector is 2D, query embedding returns 3D -> dimension mismatch -> vectorDegraded=true
            //    Rerank returns empty results -> rerankDegraded=true + RRF fallback keeps BM25 match
            embResp.set("{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0,0.0]}]}");
            var res = pipeline.retrieve("统计销售额GMV", "GLOBAL", null, 6);
            assertTrue(res.vectorDegraded());
            assertTrue(res.rerankDegraded());
            assertNotNull(res.degradeReason());
            assertEquals(1, res.keptChunks().size());
            assertEquals(gmvId, res.keptChunks().get(0).itemId());

            // 2. Stored vector matches 2D query vector, only rerank returns empty -> vectorDegraded=false, rerankDegraded=true
            embResp.set("{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}");
            var res2 = pipeline.retrieve("统计销售额GMV", "GLOBAL", null, 6);
            assertFalse(res2.vectorDegraded());
            assertTrue(res2.rerankDegraded());
            assertEquals(1, res2.keptChunks().size());
            assertEquals(gmvId, res2.keptChunks().get(0).itemId());
        } finally {
            server.stop(0);
        }
    }
}
