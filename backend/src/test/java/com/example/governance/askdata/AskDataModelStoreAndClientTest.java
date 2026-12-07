package com.example.governance.askdata;

import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels.*;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.assets.CredentialCipher;
import com.example.governance.security.AuditCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AskDataModelStoreAndClientTest {
    @Test
    void encryptsAndMasksApiKeyAndSwitchesDefaultModel() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'d')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'admin','h',1,TRUE,'v')");
        var cipher = new CredentialCipher(Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes(StandardCharsets.UTF_8)));
        var store = new AskDataModelStore(jdbc, new DataSourceTransactionManager(db), cipher);

        long id1 = store.create(new SaveModelRequest("DS", "CHAT", "DEEPSEEK", "https://api.deepseek.com/v1", "deepseek-chat", "sk-secret-123456", null, 0.1, 4096, 60, 6, 0.35, true), 1L);
        long id2 = store.create(new SaveModelRequest("Qwen", "CHAT", "VLLM", "http://127.0.0.1:8000/v1", "qwen", "", null, 0.1, 4096, 60, 6, 0.35, false), 1L);

        var view = store.findView(id1).orElseThrow();
        assertTrue(view.hasApiKey());
        assertFalse(view.apiKeyMasked().contains("secret"));
        assertTrue(view.apiKeyMasked().endsWith("3456"));
        assertEquals("sk-secret-123456", store.resolveRuntime(id1).apiKey());

        // Blank apiKey on update preserves old key
        store.update(id1, new SaveModelRequest("DS-Updated", "CHAT", "DEEPSEEK", "https://api.deepseek.com/v1", "deepseek-chat", "", null, 0.2, 4096, 60, 6, 0.35, true));
        assertEquals("sk-secret-123456", store.resolveRuntime(id1).apiKey());

        store.setDefault(id2);
        assertFalse(store.findView(id1).orElseThrow().isDefault());
        assertTrue(store.findView(id2).orElseThrow().isDefault());

        // Switching EMBEDDING default recommends reindexing
        long emb1 = store.create(new SaveModelRequest("Emb1", "EMBEDDING", "SILICONFLOW", "https://api.siliconflow.cn/v1", "BAAI/bge-m3", "sk-emb-1234", 1024, 0.1, 4096, 60, 6, 0.35, true), 1L);
        long emb2 = store.create(new SaveModelRequest("Emb2", "EMBEDDING", "OLLAMA", "http://127.0.0.1:11434/v1", "bge-m3", "", null, 0.1, 4096, 60, 6, 0.35, true), 1L);
        assertFalse(store.setDefault(id1).reindexRecommended());
        assertTrue(store.setDefault(emb2).reindexRecommended());
        assertEquals(emb2, store.findDefaultRuntime("EMBEDDING").orElseThrow().id());

        store.updateTestStatus(emb2, new ModelTestResult(true, 42, 1024, "ok"));
        var emb2View = store.findView(emb2).orElseThrow();
        assertEquals("SUCCESS", emb2View.lastTestStatus());
        assertEquals(1024, emb2View.embeddingDim());

        var paged = store.list("emb", "EMBEDDING", true, 1, 10);
        assertEquals(2L, paged.total());
        assertEquals(2, paged.items().size());

        store.delete(emb1);
        assertTrue(store.findView(emb1).isEmpty());
        assertThrows(IllegalArgumentException.class, () ->
                store.create(new SaveModelRequest("Bad", "CHAT", "CUSTOM", "ftp://bad.host", "m", "", null, 0.1, 1024, 60, 6, 0.35, true), 1L));

        // Short API keys never leak suffix
        long shortSkId = store.create(new SaveModelRequest("ShortSk", "CHAT", "CUSTOM", "https://api.example.com/v1", "m", "sk-1234", null, 0.1, 1024, 60, 6, 0.35, true), 1L);
        var shortSkView = store.findView(shortSkId).orElseThrow();
        assertEquals("sk-****", shortSkView.apiKeyMasked());
        assertFalse(shortSkView.apiKeyMasked().contains("1234"));

        long shortPlainId = store.create(new SaveModelRequest("ShortPlain", "CHAT", "CUSTOM", "https://api.example.com/v1", "m", "abcd1234", null, 0.1, 1024, 60, 6, 0.35, true), 1L);
        var shortPlainView = store.findView(shortPlainId).orElseThrow();
        assertEquals("****", shortPlainView.apiKeyMasked());
        assertFalse(shortPlainView.apiKeyMasked().contains("1234"));
    }

    @Test
    void streamsChatSseAndProbesEndpoints() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            String reqBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (reqBody.contains("\"stream\":true")) {
                byte[] sse = ("data: {\"choices\":[{\"delta\":{\"content\":\"SELECT \"}}]}\n\n"
                        + "data: {\"choices\":[{\"delta\":{\"content\":\"42\"}}],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":2}}\n\n"
                        + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, sse.length);
                ex.getResponseBody().write(sse);
            } else {
                byte[] body = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":1}}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
            ex.close();
        });
        server.createContext("/v1/embeddings", ex -> {
            byte[] body = "{\"data\":[{\"index\":0,\"embedding\":[0.1,0.2,0.3,0.4]}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/v1/rerank", ex -> {
            byte[] body = "{\"results\":[{\"index\":0,\"relevance_score\":0.88}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var client = new AskDataModelClient(new ObjectMapper());
            StringBuilder streamed = new StringBuilder();
            var streamRes = client.chatStream(
                    new RuntimeModel(1L, "chat", "CHAT", base, "m", "", null, 0.1, 1024, 15, 6, 0.35),
                    List.of(new ChatMessage("user", "hi")),
                    streamed::append);
            assertEquals("SELECT 42", streamed.toString());
            assertEquals("SELECT 42", streamRes.content());
            assertEquals(5, streamRes.promptTokens());

            assertTrue(client.probe(new RuntimeModel(1L, "chat", "CHAT", base, "m", "", null, 0.1, 1024, 15, 6, 0.35)).success());
            var embProbe = client.probe(new RuntimeModel(2L, "emb", "EMBEDDING", base, "bge", "", null, 0.1, 1024, 15, 6, 0.35));
            assertTrue(embProbe.success());
            assertEquals(4, embProbe.embeddingDim());
            assertTrue(client.probe(new RuntimeModel(3L, "rr", "RERANK", base, "rr", "", null, 0.1, 1024, 15, 6, 0.35)).success());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void handlesChatStreamHttpErrorAndSseErrorChunk() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/err500/chat/completions", ex -> {
            byte[] body = ("{\"error\":{\"message\":\"upstream down " + "x".repeat(20000) + "\"}}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(500, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/sseerr/chat/completions", ex -> {
            byte[] sse = ("data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n"
                    + "data: {\"error\":{\"message\":\"quota exceeded\"}}\n\n").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, sse.length);
            ex.getResponseBody().write(sse);
            ex.close();
        });
        server.start();
        try {
            var client = new AskDataModelClient(new ObjectMapper());
            String base500 = "http://127.0.0.1:" + server.getAddress().getPort() + "/err500";
            var ex500 = assertThrows(IllegalStateException.class, () -> client.chatStream(
                    new RuntimeModel(1L, "chat", "CHAT", base500, "m", "", null, 0.1, 1024, 15, 6, 0.35),
                    List.of(new ChatMessage("user", "hi")),
                    delta -> {}));
            assertTrue(ex500.getMessage().contains("HTTP 500"));

            String baseSseErr = "http://127.0.0.1:" + server.getAddress().getPort() + "/sseerr";
            var exSse = assertThrows(IllegalStateException.class, () -> client.chatStream(
                    new RuntimeModel(1L, "chat", "CHAT", baseSseErr, "m", "", null, 0.1, 1024, 15, 6, 0.35),
                    List.of(new ChatMessage("user", "hi")),
                    delta -> {}));
            assertTrue(exSse.getMessage().contains("quota exceeded"));
        } finally {
            server.stop(0);
        }

        for (String action : List.of(
                "askdata.model.create", "askdata.model.update", "askdata.model.default",
                "askdata.model.test", "askdata.model.delete")) {
            assertNotEquals(action, AuditCatalog.actionLabel(action));
        }
        assertNotEquals("askdata_model", AuditCatalog.objectTypeLabel("askdata_model"));
    }

    @Test
    void callsMockOpenAiChatEmbeddingAndRerankEndpoints() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"SELECT 1\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":4}}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/v1/embeddings", ex -> {
            byte[] body = "{\"data\":[{\"index\":0,\"embedding\":[0.5,0.5,0.707]}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/v1/rerank", ex -> {
            byte[] body = "{\"results\":[{\"index\":1,\"relevance_score\":0.92},{\"index\":0,\"relevance_score\":0.41}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var client = new AskDataModelClient(new ObjectMapper());
            var chatRes = client.chatCompletion(new RuntimeModel(1L, "chat", "CHAT", base, "m", "k", null, 0.1, 1024, 15, 6, 0.35), List.of(new ChatMessage("user", "hi")));
            assertEquals("SELECT 1", chatRes.content());
            var vecs = client.embed(new RuntimeModel(2L, "emb", "EMBEDDING", base, "bge-m3", "k", null, 0.1, 1024, 15, 6, 0.35), List.of("hello"));
            assertEquals(3, vecs.get(0).size());
            var reranked = client.rerank(new RuntimeModel(3L, "rr", "RERANK", base, "bge-rr", "k", null, 0.1, 1024, 15, 6, 0.35), "q", List.of("doc0", "doc1"), 2);
            assertEquals(1, reranked.get(0).index());
            assertEquals(0.92, reranked.get(0).score(), 0.001);
        } finally {
            server.stop(0);
        }
    }
}
