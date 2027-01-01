package com.example.governance.askdata;

import com.example.governance.askdata.chat.AskDataChatController;
import com.example.governance.askdata.chat.AskDataChatOrchestrator;
import com.example.governance.askdata.chat.AskDataChatOrchestrator.ChatRequest;
import com.example.governance.askdata.chat.AskDataSessionStore;
import com.example.governance.askdata.chat.AskDataSessionStore.MessageView;
import com.example.governance.askdata.chat.AskDataSessionStore.SessionView;
import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataSchemaResolver;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;
import com.example.governance.askdata.log.AskDataLogController;
import com.example.governance.askdata.log.AskDataLogStore;
import com.example.governance.askdata.log.AskDataLogStore.LogStats;
import com.example.governance.askdata.log.AskDataLogStore.PagedLogs;
import com.example.governance.askdata.log.AskDataLogStore.PromoteResult;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels.SaveModelRequest;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.askdata.rag.InMemoryVectorIndexStore;
import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditCatalog;
import com.example.governance.security.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.io.ByteArrayInputStream;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AskDataChatAndLogTest {

    @Test
    void executesSqlRetryOnErrorBlocksWritesAndPromotesFeedbackToKnowledge() throws Exception {
        var chatCalls = new AtomicInteger(0);
        var mapper = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            int call = chatCalls.incrementAndGet();
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reply;
            if (reqBody.contains("删除")) {
                reply = "{\"sql\":\"DELETE FROM orders\",\"followup\":[]}";
            } else if (call == 1) {
                reply = "{\"sql\":\"SELECT bad_col FROM users\",\"followup\":[]}";
            } else if (call == 2) {
                reply = "{\"sql\":\"SELECT username, COUNT(*) AS cnt FROM users GROUP BY username\",\"followup\":[\"按部门统计人数\"]}";
            } else {
                reply = "共有 1 名有效用户 admin。";
            }
            String json = "{\"choices\":[{\"message\":{\"content\":" + mapper.writeValueAsString(reply) + "}}],\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":20}}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();

        try {
            var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
            Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
            var jdbc = new JdbcTemplate(db);
            jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
            jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
            var tx = new DataSourceTransactionManager(db);
            var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));

            var dsStore = new DataSourceStore(jdbc, cipher);
            long dsId = dsStore.create(new DataSourceDefinition("demo-ds", "MYSQL:8.0", "127.0.0.1", 3306, "testdb", "sa"), "secret");
            var inspector = mock(DatabaseInspector.class);
            when(inspector.tables(any(), eq("secret"), isNull(), isNull()))
                    .thenReturn(List.of(new DatabaseInspector.Table(null, null, "users", "TABLE")));
            when(inspector.columns(any(), eq("secret"), isNull(), isNull(), eq("users")))
                    .thenReturn(List.of(new DatabaseInspector.Column("username", "VARCHAR", 64, false)));

            var modelStore = new AskDataModelStore(jdbc, tx, cipher);
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            long chatId = modelStore.create(new SaveModelRequest("chat", "CHAT", "CUSTOM", base, "deepseek-chat", "", null, 0.1, 2048, 15, 6, 0.35, true), 1L);

            var kbStore = new AskDataKnowledgeStore(jdbc, tx, mapper);
            var vectorIndex = new InMemoryVectorIndexStore(kbStore);
            var client = new AskDataModelClient(mapper);
            var rag = new AskDataRagPipeline(kbStore, modelStore, client, vectorIndex);
            var sessionStore = new AskDataSessionStore(jdbc, tx, mapper);
            var logStore = new AskDataLogStore(jdbc, tx, mapper, kbStore, rag);

            var schemaResolver = new AskDataSchemaResolver(null, null, dsStore, inspector);
            AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) -> {
                try (var conn = db.getConnection();
                     var stmt = conn.createStatement();
                     var rs = stmt.executeQuery(sql)) {
                    var meta = rs.getMetaData();
                    int cols = meta.getColumnCount();
                    var rows = new ArrayList<Map<String, Object>>();
                    while (rs.next()) {
                        var row = new java.util.LinkedHashMap<String, Object>();
                        for (int i = 1; i <= cols; i++) {
                            row.put(meta.getColumnLabel(i), rs.getObject(i));
                        }
                        rows.add(row);
                    }
                    return rows;
                }
            };
            var executor = new AskDataQueryExecutor(schemaResolver, runner, null, null, null, null);
            var orchestrator = new AskDataChatOrchestrator(sessionStore, modelStore, client, rag, schemaResolver, executor, mapper);

            SessionView session = sessionStore.create(1L, "用户统计", "DATA_SOURCE", dsId, List.of("users"), chatId);
            List<String> events = new ArrayList<>();
            MessageView successMsg = orchestrator.run(
                    new ChatRequest(session.id(), "统计有效用户数", null, null, null, null),
                    1L,
                    "admin",
                    (ev, data) -> events.add(ev));

            assertEquals("SUCCESS", successMsg.status());
            assertTrue(successMsg.generatedSql().contains("bad_col"));
            assertNotNull(successMsg.retriedSql());
            assertTrue(successMsg.retriedSql().contains("COUNT(*)"));
            assertEquals(1, successMsg.rowCount());
            assertTrue(successMsg.answerSummary().contains("admin"));
            assertEquals(List.of("按部门统计人数"), successMsg.followupQuestions());
            assertNotNull(successMsg.chartSpec());
            assertEquals("PIE", successMsg.chartSpec().chartType());
            assertTrue(events.contains("rewriting") || events.contains("stage"));
            assertTrue(events.contains("sql"));
            assertTrue(events.contains("result"));
            assertTrue(events.contains("delta"));
            assertTrue(events.contains("done"));

            // Write SQL must be blocked immediately before execution
            List<String> blockedEvents = new ArrayList<>();
            MessageView blockedMsg = orchestrator.run(
                    new ChatRequest(session.id(), "删除所有订单", null, null, null, null),
                    1L,
                    "admin",
                    (ev, data) -> blockedEvents.add(ev));
            assertEquals("BLOCKED", blockedMsg.status());
            assertEquals(0, blockedMsg.rowCount());
            assertNotNull(blockedMsg.errorMessage());
            assertTrue(blockedEvents.contains("error"));
            assertTrue(blockedEvents.contains("done"));

            // Downvote feedback sets feedbackStatus = PENDING
            MessageView downvoted = sessionStore.submitFeedback(successMsg.id(), 1L, "DOWN", "需要过滤禁用用户");
            assertEquals("DOWN", downvoted.feedback());
            assertEquals("PENDING", downvoted.feedbackStatus());

            // Log stats and filtering
            LogStats stats = logStore.stats();
            assertTrue(stats.todayCount() >= 2);
            assertEquals(1L, stats.pendingDownvotes());
            assertTrue(stats.successRate() > 0.0);

            PagedLogs blockedLogs = logStore.list(null, "BLOCKED", null, null, null, null, 1, 20);
            assertEquals(1L, blockedLogs.total());
            assertEquals(blockedMsg.id(), blockedLogs.items().get(0).id());

            PagedLogs pendingLogs = logStore.list("有效用户", "SUCCESS", "DOWN", "PENDING", null, null, 1, 20);
            assertEquals(1L, pendingLogs.total());

            // Promote SQL to knowledge base & verify SecurityException on unsafe override
            assertThrows(SecurityException.class, () -> logStore.promoteToKnowledge(
                    successMsg.id(), "坏SQL", "DELETE FROM users", null, null, null, 1L));

            PromoteResult promoted = logStore.promoteToKnowledge(
                    successMsg.id(), "统计有效用户数", null, null, null, null, 1L);
            assertTrue(promoted.knowledgeId() > 0);
            var kbItem = kbStore.find(promoted.knowledgeId()).orElseThrow();
            assertEquals("SQL_EXAMPLE", kbItem.itemType());
            assertEquals("LOG_PROMOTED", kbItem.sourceType());
            assertTrue(kbItem.sqlText().contains("SELECT username"));

            var updatedLog = logStore.find(successMsg.id()).orElseThrow();
            assertEquals("PROMOTED", updatedLog.feedbackStatus());
            assertEquals(promoted.knowledgeId(), updatedLog.promotedKnowledgeId());

            logStore.setFeedbackStatus(blockedMsg.id(), "IGNORED");
            assertEquals("IGNORED", logStore.find(blockedMsg.id()).orElseThrow().feedbackStatus());

            int deleted = logStore.deleteBatch(List.of(blockedMsg.id()));
            assertEquals(1, deleted);
            assertTrue(logStore.find(blockedMsg.id()).isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void enforcesSessionAndMessageOwnershipAndRegistersAuditLabels() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'alice','h',1,TRUE,'v'),(2,'bob','h',1,TRUE,'v')");
        var tx = new DataSourceTransactionManager(db);
        var mapper = new ObjectMapper();
        var sessionStore = new AskDataSessionStore(jdbc, tx, mapper);

        SessionView s1 = sessionStore.create(1L, "Alice会话", "DATA_SOURCE", 1L, List.of("orders"), null);
        MessageView m1 = sessionStore.saveMessage(new AskDataSessionStore.MessageSaveDraft(
                s1.id(), 1L, "alice", "DATA_SOURCE", 1L, "ds", "deepseek-chat",
                "查订单", "查订单", List.of(), "SELECT 1", null, null, null,
                "1", List.of(), 1, 10, 20, 5, 35, 10, 5, "SUCCESS", null));

        // Bob (userId=2) cannot read, update, delete, or submit feedback on Alice's session/message
        assertTrue(sessionStore.findOwned(s1.id(), 2L).isEmpty());
        assertTrue(sessionStore.list(2L, null).isEmpty());
        assertThrows(EmptyResultDataAccessException.class, () -> sessionStore.listMessages(s1.id(), 2L));
        assertThrows(EmptyResultDataAccessException.class, () -> sessionStore.update(s1.id(), 2L, "hacked", null, null, null, null));
        assertThrows(EmptyResultDataAccessException.class, () -> sessionStore.delete(s1.id(), 2L));
        assertTrue(sessionStore.findOwnedMessage(m1.id(), 2L).isEmpty());
        assertThrows(EmptyResultDataAccessException.class, () -> sessionStore.submitFeedback(m1.id(), 2L, "UP", "x"));

        // Alice can read & update her own session
        assertEquals(1, sessionStore.listMessages(s1.id(), 1L).size());

        // AuditCatalog assertions
        for (String action : List.of(
                "askdata.chat.ask",
                "askdata.chat.session_create",
                "askdata.chat.session_update",
                "askdata.chat.session_delete",
                "askdata.chat.feedback",
                "askdata.chat.export",
                "askdata.log.feedback_status",
                "askdata.log.promote",
                "askdata.log.delete")) {
            assertNotEquals(action, AuditCatalog.actionLabel(action), "missing audit action: " + action);
        }
        for (String obj : List.of("askdata_session", "askdata_message", "askdata_log")) {
            assertNotEquals(obj, AuditCatalog.objectTypeLabel(obj), "missing audit object type: " + obj);
        }
    }

    @Test
    void controllersExportXlsxMaskCredentialsAndSupportMultiTurnContext() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'alice','h',1,TRUE,'v')");
        var tx = new DataSourceTransactionManager(db);
        var mapper = new ObjectMapper();
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));

        var dsStore = new DataSourceStore(jdbc, cipher);
        long dsId = dsStore.create(new DataSourceDefinition("corp-db", "MYSQL:8.0", "10.0.0.8", 3306, "prod_db", "dbuser"), "super-secret-pwd");
        var inspector = mock(DatabaseInspector.class);
        when(inspector.tables(any(), eq("super-secret-pwd"), isNull(), isNull()))
                .thenReturn(List.of(new DatabaseInspector.Table(null, "prod_db", "users", "TABLE")));

        var modelStore = new AskDataModelStore(jdbc, tx, cipher);
        var kbStore = new AskDataKnowledgeStore(jdbc, tx, mapper);
        var rag = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(mapper), new InMemoryVectorIndexStore(kbStore));
        var sessionStore = new AskDataSessionStore(jdbc, tx, mapper);
        var logStore = new AskDataLogStore(jdbc, tx, mapper, kbStore, rag);
        var schemaResolver = new AskDataSchemaResolver(null, null, dsStore, inspector);
        var row = new java.util.LinkedHashMap<String, Object>();
        row.put("username", "alice");
        row.put("cnt", 1);
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) -> List.of(row);
        var queryExecutor = new AskDataQueryExecutor(schemaResolver, runner, null, null, null, null);
        var orchestrator = new AskDataChatOrchestrator(sessionStore, modelStore, new AskDataModelClient(mapper), rag, schemaResolver, queryExecutor, mapper);
        var groupStore = new BiDatasetGroupStore(jdbc, tx);
        var audit = new AuditLog(jdbc);

        var chatController = new AskDataChatController(
                sessionStore, orchestrator, queryExecutor, modelStore, groupStore, dsStore, inspector, mapper, audit);
        var logController = new AskDataLogController(logStore, audit);

        var principal = new AccountPrincipal(1L, "v", "alice", "h", true, List.of());
        var auth = new UsernamePasswordAuthenticationToken(principal, null, List.of());

        var targets = chatController.listTargets(auth);
        assertEquals(1, targets.dataSources().size());
        assertEquals("corp-db", targets.dataSources().get(0).name());
        String serializedTargets = mapper.writeValueAsString(targets);
        assertFalse(serializedTargets.contains("super-secret-pwd"));
        assertFalse(serializedTargets.contains("10.0.0.8"));

        var tables = chatController.listSourceTables(dsId, auth);
        assertEquals(1, tables.size());
        assertEquals("prod_db.users", tables.get(0).fullName());

        SessionView s = sessionStore.create(1L, "测试导出", "DATA_SOURCE", dsId, List.of("users"), null);
        MessageView m = sessionStore.saveMessage(new AskDataSessionStore.MessageSaveDraft(
                s.id(), 1L, "alice", "DATA_SOURCE", dsId, "corp-db", "deepseek-chat",
                "统计用户", "统计用户", List.of(), "SELECT username, COUNT(*) AS cnt FROM users GROUP BY username",
                null, null, null, "共 1 名用户", List.of(), 1, 5, 10, 3, 18, 20, 10, "SUCCESS", null));

        var xlsxResp = chatController.exportMessageExcel(m.id(), auth);
        assertEquals(200, xlsxResp.getStatusCode().value());
        assertNotNull(xlsxResp.getBody());
        try (var wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxResp.getBody()))) {
            var sheet = wb.getSheetAt(0);
            assertEquals("username", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("alice", sheet.getRow(1).getCell(0).getStringCellValue());
        }

        // Verify recentHistory returns chronological turns for multi-turn context
        assertEquals(1, sessionStore.recentHistory(s.id(), 4).size());

        // Verify AskDataLogController endpoints
        assertEquals(1L, logController.stats().todayCount());
        assertEquals(1L, logController.list(null, "SUCCESS", null, null, null, null, 1, 20).total());
        assertEquals(m.id(), logController.get(m.id()).id());
        var promoteResp = logController.promote(m.id(), new AskDataLogController.PromoteRequest("用户统计", null, null, null, null), auth);
        assertEquals(201, promoteResp.getStatusCode().value());
        assertTrue(promoteResp.getBody().knowledgeId() > 0);
        assertEquals(1, logController.batchDeletePost(new AskDataLogController.BatchDeleteRequest(List.of(m.id())), auth).get("deleted"));
    }

    @Test
    void blocksUnsafeRetriedSqlRejectsUnownedSseSynchronouslyAndNeutralizesExcelFormulas() throws Exception {
        var capturedBodies = new ArrayList<String>();
        var chatCalls = new AtomicInteger(0);
        var mapper = new ObjectMapper();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            int call = chatCalls.incrementAndGet();
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedBodies.add(reqBody);
            String reply;
            if (call == 1) {
                reply = "{\"sql\":\"SELECT bad_col FROM users\",\"followup\":[]}";
            } else if (call == 2) {
                // Retry returns unsafe DROP statement
                reply = "{\"sql\":\"DROP TABLE users\",\"followup\":[]}";
            } else if (call == 3) {
                reply = "{\"sql\":\"SELECT username FROM users\",\"followup\":[]}";
            } else {
                reply = "ok";
            }
            String json = "{\"choices\":[{\"message\":{\"content\":" + mapper.writeValueAsString(reply) + "}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();

        try {
            var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
            Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
            var jdbc = new JdbcTemplate(db);
            jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
            jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'alice','h',1,TRUE,'v'),(2,'bob','h',1,TRUE,'v')");
            var tx = new DataSourceTransactionManager(db);
            var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));

            var dsStore = new DataSourceStore(jdbc, cipher);
            long dsId = dsStore.create(new DataSourceDefinition("demo-ds", "MYSQL:8.0", "127.0.0.1", 3306, "testdb", "sa"), "secret");
            var inspector = mock(DatabaseInspector.class);
            when(inspector.tables(any(), eq("secret"), isNull(), isNull()))
                    .thenReturn(List.of(new DatabaseInspector.Table(null, null, "users", "TABLE")));

            var modelStore = new AskDataModelStore(jdbc, tx, cipher);
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            long chatId = modelStore.create(new SaveModelRequest("chat", "CHAT", "CUSTOM", base, "deepseek-chat", "", null, 0.1, 2048, 15, 6, 0.35, true), 1L);

            var kbStore = new AskDataKnowledgeStore(jdbc, tx, mapper);
            var rag = new AskDataRagPipeline(kbStore, modelStore, new AskDataModelClient(mapper), new InMemoryVectorIndexStore(kbStore));
            var sessionStore = new AskDataSessionStore(jdbc, tx, mapper);
            var schemaResolver = new AskDataSchemaResolver(null, null, dsStore, inspector);
            AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) -> {
                try (var conn = db.getConnection();
                     var stmt = conn.createStatement();
                     var rs = stmt.executeQuery(sql)) {
                    var meta = rs.getMetaData();
                    int cols = meta.getColumnCount();
                    var rows = new ArrayList<Map<String, Object>>();
                    while (rs.next()) {
                        var row = new java.util.LinkedHashMap<String, Object>();
                        for (int i = 1; i <= cols; i++) {
                            row.put(meta.getColumnLabel(i), rs.getObject(i));
                        }
                        rows.add(row);
                    }
                    return rows;
                }
            };
            var queryExecutor = new AskDataQueryExecutor(schemaResolver, runner, null, null, null, null);
            var orchestrator = new AskDataChatOrchestrator(sessionStore, modelStore, new AskDataModelClient(mapper), rag, schemaResolver, queryExecutor, mapper);
            var chatController = new AskDataChatController(
                    sessionStore, orchestrator, queryExecutor, modelStore, new BiDatasetGroupStore(jdbc, tx), dsStore, inspector, mapper, new AuditLog(jdbc));

            // 1. Retried SQL containing DROP TABLE must be blocked
            SessionView s1 = sessionStore.create(1L, "重试拦截测试", "DATA_SOURCE", dsId, List.of("users"), chatId);
            MessageView blockedRetry = orchestrator.run(
                    new ChatRequest(s1.id(), "查询用户", null, null, null, null),
                    1L,
                    "alice",
                    (ev, data) -> {});
            assertEquals("BLOCKED", blockedRetry.status());
            assertTrue(blockedRetry.retriedSql().contains("DROP TABLE"));

            // Next turn in same session must NOT include the BLOCKED turn's SQL in prompt history
            MessageView nextSuccess = orchestrator.run(
                    new ChatRequest(s1.id(), "再次查询用户", null, null, null, null),
                    1L,
                    "alice",
                    (ev, data) -> {});
            assertEquals("SUCCESS", nextSuccess.status());
            String thirdCallBody = capturedBodies.get(2);
            assertFalse(thirdCallBody.contains("DROP TABLE"));
            assertFalse(thirdCallBody.contains("bad_col"));

            // 2. chatStream synchronously rejects unowned sessionId & invalid new target
            var bobPrincipal = new AccountPrincipal(2L, "v", "bob", "h", true, List.of());
            var bobAuth = new UsernamePasswordAuthenticationToken(bobPrincipal, null, List.of());
            assertThrows(EmptyResultDataAccessException.class, () -> chatController.chatStream(
                    new ChatRequest(s1.id(), "偷看会话", null, null, null, null), bobAuth));
            assertThrows(IllegalArgumentException.class, () -> chatController.chatStream(
                    new ChatRequest(null, "缺少目标", "INVALID_TYPE", dsId, null, null), bobAuth));
            assertThrows(IllegalArgumentException.class, () -> chatController.chatStream(
                    new ChatRequest(null, "目标ID无效", "DATA_SOURCE", 0L, null, null), bobAuth));

            // 3. Export neutralizes Excel formula injection (=, +, -, @, \t, \r) while keeping real numbers numeric
            var formulaRow = new java.util.LinkedHashMap<String, Object>();
            formulaRow.put("f1", "=1+1");
            formulaRow.put("f2", "+SUM(A1:A2)");
            formulaRow.put("f3", "-cmd|'/C calc'!A0");
            formulaRow.put("f4", "@SUM(1,2)");
            formulaRow.put("f5", "\t=2+2");
            formulaRow.put("f6", "\r=3+3");
            formulaRow.put("num", -42);

            var formulaExecutor = new AskDataQueryExecutor(schemaResolver, (sourceId, sql) -> List.of(formulaRow), null, null, null, null);
            var formulaController = new AskDataChatController(
                    sessionStore, orchestrator, formulaExecutor, modelStore, new BiDatasetGroupStore(jdbc, tx), dsStore, inspector, mapper, new AuditLog(jdbc));

            MessageView exportMsg = sessionStore.saveMessage(new AskDataSessionStore.MessageSaveDraft(
                    s1.id(), 1L, "alice", "DATA_SOURCE", dsId, "demo-ds", "deepseek-chat",
                    "导出安全测试", "导出安全测试", List.of(), "SELECT 1",
                    null, null, null, "ok", List.of(), 1, 1, 1, 1, 3, 1, 1, "SUCCESS", null));

            var alicePrincipal = new AccountPrincipal(1L, "v", "alice", "h", true, List.of());
            var aliceAuth = new UsernamePasswordAuthenticationToken(alicePrincipal, null, List.of());
            var xlsxResp = formulaController.exportMessageExcel(exportMsg.id(), aliceAuth);
            try (var wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxResp.getBody()))) {
                var row = wb.getSheetAt(0).getRow(1);
                assertEquals("'=1+1", row.getCell(0).getStringCellValue());
                assertEquals("'+SUM(A1:A2)", row.getCell(1).getStringCellValue());
                assertEquals("'-cmd|'/C calc'!A0", row.getCell(2).getStringCellValue());
                assertEquals("'@SUM(1,2)", row.getCell(3).getStringCellValue());
                assertEquals("'\t=2+2", row.getCell(4).getStringCellValue());
                assertEquals("'\r=3+3", row.getCell(5).getStringCellValue());
                assertEquals(-42.0, row.getCell(6).getNumericCellValue());
            }

            // 4. execute stays capped at 1000 while executeForExport allows up to 5000
            var capturedExportSql = new java.util.concurrent.atomic.AtomicReference<String>();
            var capExecutor = new AskDataQueryExecutor(schemaResolver, (sourceId, sql) -> {
                capturedExportSql.set(sql);
                return List.of(Map.of("ok", 1));
            }, null, null, null, null);
            capExecutor.execute("DATA_SOURCE", dsId, "SELECT 1", 5000);
            assertTrue(capturedExportSql.get().contains("LIMIT 1000"));
            capExecutor.executeForExport("DATA_SOURCE", dsId, "SELECT 1", 5000);
            assertTrue(capturedExportSql.get().contains("LIMIT 5000"));
        } finally {
            server.stop(0);
        }
    }
}
