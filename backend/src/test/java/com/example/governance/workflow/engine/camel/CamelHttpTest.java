package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.ExecutionContext;
import com.example.governance.workflow.engine.ExecutionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Camel HTTP source/sink integration tests against a local JDK HTTP server and H2. */
class CamelHttpTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 30);

    private DefaultCamelContext camelContext;

    @BeforeEach
    void setUp() throws Exception {
        camelContext = new DefaultCamelContext();
        camelContext.setStreamCaching(true);
        camelContext.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (camelContext != null) camelContext.stop();
    }

    @Test
    void httpSourceLandsRowsInJdbcSink() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/orders", ex -> {
            byte[] body = "{\"data\":{\"items\":[{\"ID\":1,\"Name\":\"a\"},{\"ID\":2,\"Name\":\"b\"}]}}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            var target = db();
            exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40))");
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"h\",\"component\":\"source.http\",\"name\":\"API\",\"enabled\":true,\"config\":{\"method\":\"GET\",\"url\":\"" + base + "/api/orders\",\"extractPath\":\"data.items\",\"timeoutSeconds\":10}}," +
                "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":1,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"h\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            var successCalls = new CopyOnWriteArrayList<String>();
            var nodeSink = new ExecutionContext.NodeStateSink() {
                @Override public void start(String nodeKey, int attempt) { }
                @Override public void success(String nodeKey, int attempt, long rowsIn, long rowsOut, long durationMs) {
                    successCalls.add(nodeKey + ":" + rowsIn + ":" + rowsOut);
                }
                @Override public void failure(String nodeKey, int attempt, String error, long durationMs) { }
                @Override public void skipped(String nodeKey) { }
            };
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return target;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, nodeSink, 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

            assertTrue(result.allSucceeded());
            assertEquals(List.of("id", "name"), result.previews().get("h").columns());
            assertEquals(2, result.previews().get("h").rows().size());
            assertEquals(2, result.previews().get("k").rows().size());
            assertEquals(2, result.states().stream().filter(s -> s.nodeKey().equals("h")).findFirst().orElseThrow().rowsIn());
            assertEquals(2, result.states().stream().filter(s -> s.nodeKey().equals("k")).findFirst().orElseThrow().rowsIn());
            assertTrue(successCalls.contains("h:2:2"));
            assertTrue(successCalls.contains("k:2:2"));
            var jdbc = new JdbcTemplate(target);
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
            assertEquals("a", jdbc.queryForObject("SELECT name FROM dst WHERE id=1", String.class));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkBatchesAndSendsIdempotencyHeader() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2),(3),(4),(5)");
        var bodies = new CopyOnWriteArrayList<String>();
        var idempotencyKeys = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            idempotencyKeys.add(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src ORDER BY id\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":2,\"idempotencyKeyHeader\":\"Idempotency-Key\",\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

            assertTrue(result.allSucceeded());
            assertEquals(3, bodies.size());
            assertEquals(2, M.readTree(bodies.get(0)).size());
            assertEquals(2, M.readTree(bodies.get(1)).size());
            assertEquals(1, M.readTree(bodies.get(2)).size());
            assertTrue(M.readTree(bodies.get(0)).isArray());
            assertEquals(3, new HashSet<>(idempotencyKeys).size());
            assertTrue(idempotencyKeys.stream().allMatch(key -> key != null && key.startsWith("1-p-5-")));
            var sinkState = result.states().stream().filter(s -> s.nodeKey().equals("p")).findFirst().orElseThrow();
            assertEquals(5, sinkState.rowsIn());
            assertEquals(5, sinkState.rowsOut());
            assertEquals(5, result.previews().get("p").rows().size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkDryRunDoesNotPush() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2)");
        var requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            requests.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src ORDER BY id\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":100,\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), true, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

            assertTrue(result.allSucceeded());
            assertEquals(0, requests.get());
            var sinkState = result.states().stream().filter(s -> s.nodeKey().equals("p")).findFirst().orElseThrow();
            assertEquals(2, sinkState.rowsIn());
            assertEquals(0, sinkState.rowsOut());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpTargetGuardBlocksUnlistedHost() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1)");
        var requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            requests.incrementAndGet();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":100,\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard(""));

            var error = assertThrows(Exception.class, () -> executor.execute(OrchDefinition.parse(M.readTree(def)), ctx));
            String messages = messageChain(error);
            assertTrue(messages.contains("内部网络"));
            assertTrue(messages.contains("安全策略"));
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkNon2xxFails() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1)");
        var requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            requests.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(500, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":100,\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));

            var error = assertThrows(IllegalStateException.class,
                () -> executor.execute(OrchDefinition.parse(M.readTree(def)), ctx));
            assertTrue(error.getMessage().contains("节点 p"));
            assertTrue(error.getMessage().contains("500"));
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkUsesStablePerExecutionIdempotencyTokenWhenRunIdIsNull() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2),(3),(4),(5)");
        var keys = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            keys.add(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src ORDER BY id\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":2,\"idempotencyKeyHeader\":\"Idempotency-Key\",\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var definition = OrchDefinition.parse(M.readTree(def));
            for (int run = 0; run < 2; run++) {
                var ctx = new ExecutionContext(1L, null, DATE, Map.of(), false, provider,
                    new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
                assertTrue(executor.execute(definition, ctx).allSucceeded());
            }

            assertEquals(6, keys.size());
            String firstPrefix = idempotencyPrefix(keys.get(0));
            String secondPrefix = idempotencyPrefix(keys.get(3));
            assertTrue(keys.subList(0, 3).stream().allMatch(key -> firstPrefix.equals(idempotencyPrefix(key))));
            assertTrue(keys.subList(3, 6).stream().allMatch(key -> secondPrefix.equals(idempotencyPrefix(key))));
            assertNotEquals(firstPrefix, secondPrefix);
            assertEquals(List.of("0", "1", "2"), keys.subList(0, 3).stream().map(CamelHttpTest::batchSuffix).toList());
            assertEquals(List.of("0", "1", "2"), keys.subList(3, 6).stream().map(CamelHttpTest::batchSuffix).toList());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkPartialSuccessReportsUnpushedBatches() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2),(3),(4),(5)");
        var requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            int request = requests.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(request <= 2 ? 200 : 500, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src ORDER BY id\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":2,\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var error = assertThrows(IllegalStateException.class,
                () -> executor.execute(OrchDefinition.parse(M.readTree(def)), ctx));

            assertEquals(3, requests.get());
            assertTrue(error.getMessage().contains("节点 p"));
            assertTrue(error.getMessage().contains("500"));
            assertTrue(error.getMessage().contains("已成功推送 2 批"));
            assertTrue(error.getMessage().contains("不可回滚"));
            assertTrue(error.getMessage().contains("重复推送"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkBodyTemplateAndCustomHeaderAreSent() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2)");
        var bodies = new CopyOnWriteArrayList<String>();
        var headerValues = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            headerValues.add(ex.getRequestHeaders().getFirst("X-Test"));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        String template = M.writeValueAsString("{\"batch\":{{rows}},\"tag\":\"x\"}");
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src ORDER BY id\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":100,\"bodyTemplate\":" + template + ",\"headers\":[{\"name\":\"X-Test\",\"value\":\"header-ok\"}],\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            assertTrue(executor.execute(OrchDefinition.parse(M.readTree(def)), ctx).allSucceeded());

            assertEquals(1, bodies.size());
            var body = M.readTree(bodies.get(0));
            assertEquals(2, body.path("batch").size());
            assertEquals("x", body.path("tag").asText());
            assertEquals(List.of("header-ok"), headerValues);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void httpSinkTreatsRedirectAsFailureWithoutFollowingIt() throws Exception {
        var source = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1)");
        var requests = new AtomicInteger();
        var redirected = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ingest", ex -> {
            requests.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().add("Location", "/redirected");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/redirected", ex -> {
            redirected.incrementAndGet();
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/ingest\",\"method\":\"POST\",\"batchSize\":100,\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                if (id != 1) throw new IllegalArgumentException("unexpected datasource " + id);
                return source;
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var error = assertThrows(IllegalStateException.class,
                () -> executor.execute(OrchDefinition.parse(M.readTree(def)), ctx));

            assertTrue(error.getMessage().contains("302"));
            assertEquals(1, requests.get());
            assertEquals(0, redirected.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cancelledExecutionFailsBeforeRouteStarts() throws Exception {
        CamelTaskRunner.DataSourceProvider provider = id -> {
            throw new AssertionError("cancel should stop before datasource resolution");
        };
        var cancel = new RunCancelContext();
        cancel.cancel();
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1}}," +
            "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"\",\"batchSize\":100}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
            cancel, ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));

        var error = assertThrows(Exception.class,
            () -> executor.execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertTrue(hasCause(error, InterruptedException.class));
    }

    @Test
    void httpSourceToHttpSinkPushesRowsWithoutResolvingDataSource() throws Exception {
        var sinkBodies = new CopyOnWriteArrayList<String>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/source", ex -> {
            byte[] body = "{\"items\":[{\"id\":1},{\"id\":2}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/sink", ex -> {
            sinkBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        int port = server.getAddress().getPort();
        String base = "http" + "://127.0.0.1:" + port;
        try {
            String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
                "{\"id\":\"h\",\"component\":\"source.http\",\"name\":\"API\",\"enabled\":true,\"config\":{\"method\":\"GET\",\"url\":\"" + base + "/source\",\"extractPath\":\"items\",\"timeoutSeconds\":10}}," +
                "{\"id\":\"p\",\"component\":\"sink.http\",\"name\":\"推送\",\"enabled\":true,\"config\":{\"url\":\"" + base + "/sink\",\"method\":\"POST\",\"batchSize\":100,\"timeoutSeconds\":10}}]," +
                "\"edges\":[{\"id\":\"e1\",\"from\":\"h\",\"fromPort\":\"out\",\"to\":\"p\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
            CamelTaskRunner.DataSourceProvider provider = id -> {
                throw new AssertionError("HTTP-only chain must not resolve datasource " + id);
            };
            var ctx = new ExecutionContext(1L, 5L, DATE, Map.of(), false, provider,
                new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
            var executor = new CamelRouteExecutor(camelContext, provider, new HttpTargetGuard("127.0.0.1"));
            var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

            assertTrue(result.allSucceeded());
            assertEquals(1, sinkBodies.size());
            assertEquals(2, M.readTree(sinkBodies.get(0)).size());
        } finally {
            server.stop(0);
        }
    }

    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    private static void exec(DataSource source, String sql) {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static String idempotencyPrefix(String key) {
        return key.substring(0, key.lastIndexOf('-'));
    }

    private static String batchSuffix(String key) {
        return key.substring(key.lastIndexOf('-') + 1);
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (type.isInstance(current)) return true;
        }
        return false;
    }

    private static String messageChain(Throwable error) {
        var messages = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null) messages.append(current.getMessage()).append(' ');
        }
        return messages.toString();
    }
}
