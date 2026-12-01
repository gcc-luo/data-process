package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.ExecutionContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CamelRouteExecutor 集成测试
 */
class CamelRouteExecutorTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 28);
    
    private DefaultCamelContext camelContext;
    
    @BeforeEach
    void setUp() throws Exception {
        camelContext = new DefaultCamelContext();
        camelContext.setStreamCaching(true);
        camelContext.start();
    }
    
    @AfterEach
    void tearDown() throws Exception {
        if (camelContext != null) {
            camelContext.stop();
        }
    }
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void camelRouteExecutorSimpleSync() throws Exception {
        var source = db();
        var target = db();
        
        // 准备测试数据
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= 1000; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name,amount FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals(1000, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void camelRouteExecutorWithFilter() throws Exception {
        var source = db();
        var target = db();
        
        exec(source, "CREATE TABLE src(id INT, amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= 100; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, %d.00)", i, i));
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");
        
        // source -> filter(amount >= 50) -> sink
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,amount FROM src\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 50\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        // 50-100 共 51 行
        assertEquals(51, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void camelRouteExecutorWithMask() throws Exception {
        var source = db();
        var target = db();
        
        exec(source, "CREATE TABLE src(id INT, phone VARCHAR(20))");
        exec(source, "INSERT INTO src VALUES (1,'13800138000'),(2,'13900139000')");
        exec(target, "CREATE TABLE dst(id INT, phone VARCHAR(20))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,phone FROM src\"}}," +
            "{\"id\":\"m\",\"component\":\"transform.mask\",\"name\":\"脱敏\",\"enabled\":true,\"config\":{\"field\":\"phone\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"m\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"m\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals("****", new JdbcTemplate(target).queryForObject("SELECT phone FROM dst WHERE id=1", String.class));
    }
    
    @Test
    void dryRunReportsNodeActivityWithoutWritingTarget() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        var logs = new java.util.concurrent.ConcurrentHashMap<String, java.util.List<String>>();
        var sinks = new ExecutionSinks((level, message) -> {}, json -> {}, key ->
            (level, message) -> logs.computeIfAbsent(key, ignored -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(message));
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), sinks, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var result = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        assertEquals(2, result.previews().get("s").rows().size());
        assertEquals(2, result.previews().get("k").rows().size());
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        assertTrue(logs.getOrDefault("s", java.util.List.of()).stream().anyMatch(line -> line.contains("2")));
        assertTrue(logs.getOrDefault("k", java.util.List.of()).stream().anyMatch(line -> line.contains("2") && line.contains("试运行")));
    }

    @Test
    void followsEdgesRatherThanNodeArrayOrder() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, x VARCHAR(20))");
        exec(source, "INSERT INTO src VALUES (1, 'original')");
        exec(target, "CREATE TABLE dst(id INT, x VARCHAR(20))");
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,x FROM src\"}}," +
            "{\"id\":\"m\",\"component\":\"transform.mask\",\"name\":\"脱敏\",\"enabled\":true,\"config\":{\"field\":\"y\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.calc\",\"name\":\"计算\",\"enabled\":true,\"config\":{\"field\":\"y\",\"expression\":\"1 * 2\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"目标\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"c\"},{\"id\":\"e2\",\"from\":\"c\",\"to\":\"m\"},{\"id\":\"e3\",\"from\":\"m\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var result = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        var preview = result.previews().get("k");
        assertTrue(preview.rows().get(0).contains("****"));
        assertFalse(preview.rows().get(0).contains(2.0));
    }

    @Test
    void reportsFailedTargetBatchInsteadOfSuccess() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2)");
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"目标\",\"config\":{\"sourceId\":2,\"table\":\"missing_table\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
    }

    @Test
    void reportsNodeStatesAndCountsToRuntime() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var starts = new java.util.ArrayList<String>();
        var finished = new java.util.HashMap<String, long[]>();
        var sink = new ExecutionContext.NodeStateSink() {
            public void start(String id, int attempt) { starts.add(id); }
            public void success(String id, int attempt, long in, long out, long ms) { finished.put(id, new long[]{in,out}); }
            public void failure(String id, int attempt, String error, long ms) { fail(error); }
            public void skipped(String id) { fail("unexpected skip"); }
        };
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, sink, 100, Integer.MAX_VALUE, null);
        var result = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        assertEquals(java.util.Set.of("s", "k"), new java.util.HashSet<>(starts));
        assertArrayEquals(new long[]{2, 2}, finished.get("s"));
        assertArrayEquals(new long[]{2, 0}, finished.get("k"));
        assertEquals(2, result.states().stream().filter(state -> state.rowsIn() == 2).count());
    }

    @Test
    void filterUsesSharedExpressionSemantics() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(amount INT)");
        exec(source, "INSERT INTO src VALUES (10),(60),(90)");
        exec(target, "CREATE TABLE dst(amount INT)");
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT amount FROM src\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"config\":{\"expression\":\"amount >= 50 and amount < 80\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"f\"},{\"id\":\"e2\",\"from\":\"f\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var result = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        assertEquals(1, result.previews().get("k").rows().size());
    }

    @Test
    void calcUsesSharedExpressionSemantics() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(amount DECIMAL(10,2))");
        exec(source, "INSERT INTO src VALUES (12.34)");
        exec(target, "CREATE TABLE dst(amount DECIMAL(10,2), total DECIMAL(10,2))");
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT amount FROM src\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.calc\",\"config\":{\"field\":\"total\",\"expression\":\"ROUND(amount * 2, 0)\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"c\"},{\"id\":\"e2\",\"from\":\"c\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var preview = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx).previews().get("k");
        assertEquals(0, new java.math.BigDecimal("25").compareTo((java.math.BigDecimal) preview.rows().get(0).get(preview.columns().indexOf("total"))));
    }

    @Test
    void cancelledRunDoesNotReadOrWriteData() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var cancel = new RunCancelContext(); cancel.cancel();
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            cancel, ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(InterruptedException.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void doesNotClaimUnsupportedWriteModes() throws Exception {
        var executor = new CamelRouteExecutor(camelContext, id -> null);
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"incremental\":true}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"writeMode\":\"UNKNOWN\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        assertFalse(executor.canExecute(OrchDefinition.parse(M.readTree(def))));
    }

    @Test
    void simultaneousRouteBuildersHaveUniqueIds() throws Exception {
        var def = OrchDefinition.parse(M.readTree("{\"schemaVersion\":1,\"nodes\":[],\"edges\":[]}"));
        var ids = new java.util.HashSet<String>();
        for (int i = 0; i < 1000; i++) {
            assertTrue(ids.add(new OrchRouteBuilder(def, Map.of(), Map.of(), false, 0).getRouteId()));
        }
    }

    @Test
    void fieldMappingConvertsDefaultsAndSkipsInvalidRows() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, amount VARCHAR(20))");
        exec(source, "INSERT INTO src VALUES (1,'12'),(2,'bad'),(3,NULL)");
        exec(target, "CREATE TABLE dst(mapped_value INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,amount FROM src ORDER BY id\"}}," +
            "{\"id\":\"m\",\"component\":\"transform.field-map\",\"config\":{\"mappings\":[{\"from\":\"amount\",\"to\":\"mapped_value\",\"targetType\":\"INTEGER\",\"defaultValue\":\"7\",\"onError\":\"SKIP_ROW\"}]}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"m\"},{\"id\":\"e2\",\"from\":\"m\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        var preview = executor.execute(definition, ctx).previews().get("k");
        assertEquals(java.util.Set.of(12L, 7L), preview.rows().stream().map(row -> row.get(0)).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, preview.rows().size());
    }

    @Test
    void maskRejectsMissingFieldsLikeExistingEngine() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"m\",\"component\":\"transform.mask\",\"config\":{\"field\":\"missing\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"m\"},{\"id\":\"e2\",\"from\":\"m\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        assertThrows(Exception.class, () -> executor.execute(definition, ctx));
    }

    @Test
    void calcRejectsExistingOutputField() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.calc\",\"config\":{\"field\":\"id\",\"expression\":\"id + 1\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"c\"},{\"id\":\"e2\",\"from\":\"c\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        assertThrows(Exception.class, () -> executor.execute(definition, ctx));
    }

    @Test
    void removesRunScopedDatasourceBindingsAfterExecution() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        var before = new java.util.HashSet<>(camelContext.getRegistry().findByTypeWithName(DataSource.class).keySet());
        new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        assertEquals(before, camelContext.getRegistry().findByTypeWithName(DataSource.class).keySet());
    }

    @Test
    void cancellationAfterNodeStartPreventsWriting() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var cancel = new RunCancelContext();
        var sink = new ExecutionContext.NodeStateSink() {
            public void start(String id, int attempt) { cancel.cancel(); }
            public void success(String id, int attempt, long in, long out, long ms) { }
            public void failure(String id, int attempt, String error, long ms) { }
            public void skipped(String id) { }
        };
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            cancel, ExecutionSinks.NOOP, sink, 0, Integer.MAX_VALUE, null);
        assertThrows(InterruptedException.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void nodeWithoutRetryPolicyDoesNotRepeatFailedRead() throws Exception {
        var source = org.mockito.Mockito.spy(db()); var target = db();
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM missing_table\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
        org.mockito.Mockito.verify(source, org.mockito.Mockito.times(1)).getConnection();
    }

    @Test
    void cancellationDuringSourceReadPreventsTargetWrite() throws Exception {
        var source = org.mockito.Mockito.spy(db()); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        var cancel = new RunCancelContext();
        org.mockito.Mockito.doAnswer(invocation -> { cancel.cancel(); return invocation.callRealMethod(); }).when(source).getConnection();
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            cancel, ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void rollsBackAllTargetBatchesWhenLaterBatchFails() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src SELECT X FROM SYSTEM_RANGE(1,100)");
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY)");
        exec(target, "INSERT INTO dst VALUES (100)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src ORDER BY id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"batchSize\":10}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(1, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void sameDatasourceReadsAndWritesWithSeparateConnections() throws Exception {
        var database = db();
        exec(database, "CREATE TABLE src(id INT, name VARCHAR(30))");
        exec(database, "INSERT INTO src VALUES (1,'a'),(2,'b'),(3,'c')");
        exec(database, "CREATE TABLE dst(id INT, name VARCHAR(30))");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src ORDER BY id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":1,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var executor = new CamelRouteExecutor(camelContext, id -> database);
        var definition = OrchDefinition.parse(M.readTree(def));
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> database,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);

        assertTrue(executor.canExecute(definition));
        executor.execute(definition, ctx);

        assertEquals(3, new JdbcTemplate(database).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void emitsNodeStartAndCompletionLogs() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(30))");
        exec(source, "INSERT INTO src VALUES (1,'a'),(2,'b')");
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(30))");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src ORDER BY id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        List<String> logs = new ArrayList<>();
        var sinks = new ExecutionSinks(
            (level, message) -> logs.add("global:" + message),
            json -> {},
            nodeKey -> (level, message) -> logs.add(nodeKey + ":" + message));
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), sinks, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);

        executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

        assertTrue(logs.contains("s:节点 s (源) 开始"));
        assertTrue(logs.contains("k:节点 k (写) 开始"));
        assertTrue(logs.contains("s:节点 s (源) 完成：入 2 出 2"));
        assertTrue(logs.contains("k:节点 k (写) 完成：入 2 出 2"));
    }

    @Test
    void attributesCamelFailureToTheFailingNode() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.calc\",\"name\":\"计算\",\"config\":{\"field\":\"id\",\"expression\":\"1\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"c\"},{\"id\":\"e2\",\"from\":\"c\",\"to\":\"k\"}]}";
        List<String> logs = new ArrayList<>();
        var sinks = new ExecutionSinks(
            (level, message) -> logs.add("global:" + message),
            json -> {},
            nodeKey -> (level, message) -> logs.add(nodeKey + ":" + message));
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), sinks, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);

        assertThrows(Exception.class, () -> executor.execute(OrchDefinition.parse(M.readTree(def)), ctx));

        assertTrue(logs.stream().anyMatch(line -> line.startsWith("global:执行失败（节点 c）")));
        assertTrue(logs.stream().anyMatch(line -> line.startsWith("c:节点 c 失败: ")));
    }

    @Test
    void upsertInsertsAndUpdatesWithoutDuplicates() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(30))");
        exec(source, "INSERT INTO src VALUES (1,'new'),(2,'second')");
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, name VARCHAR(30))");
        exec(target, "INSERT INTO dst VALUES (1,'old')");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"UPSERT\",\"keyColumns\":[\"id\"]}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, Integer.MAX_VALUE, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        executor.execute(definition, ctx); executor.execute(definition, ctx);
        var jdbc = new JdbcTemplate(target);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        assertEquals("new", jdbc.queryForObject("SELECT name FROM dst WHERE id=1", String.class));
    }

    @Test
    void upsertRejectsNonUniqueTargetKeyEvenWhenSourceIsEmpty() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(30))");
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(30))");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"UPSERT\",\"keyColumns\":[\"id\"]}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
    }

    @Test
    void upsertRollsBackEarlierUpdatesWhenLaterKeyIsNull() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(30))");
        exec(source, "INSERT INTO src VALUES (1,'new'),(NULL,'bad')");
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, name VARCHAR(30))");
        exec(target, "INSERT INTO dst VALUES (1,'old')");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src ORDER BY CASE WHEN id IS NULL THEN 1 ELSE 0 END\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"UPSERT\",\"keyColumns\":[\"id\"]}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals("old", new JdbcTemplate(target).queryForObject("SELECT name FROM dst WHERE id=1", String.class));
    }

    @Test
    void appendRejectsMissingTargetTableEvenWithEmptySource() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"missing_table\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target)
            .execute(OrchDefinition.parse(M.readTree(def)), ctx));
    }

    @Test
    void cleanTrimsDropsNullAndDeduplicates() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(name VARCHAR(40))");
        exec(source, "INSERT INTO src VALUES ('  a '),('a'),(NULL),('b')");
        exec(target, "CREATE TABLE dst(name VARCHAR(40))");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT name FROM src\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.clean\",\"config\":{\"operations\":[{\"op\":\"TRIM\",\"fields\":[\"name\"]},{\"op\":\"DROP_NULL\",\"fields\":[\"name\"]},{\"op\":\"DEDUP\",\"fields\":[\"name\"]}]}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"c\"},{\"id\":\"e2\",\"from\":\"c\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        var preview = executor.execute(definition, ctx).previews().get("k");
        assertEquals(java.util.Set.of("a", "b"), preview.rows().stream().map(row -> row.get(0)).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, preview.rows().size());
    }

    @Test
    void cleanDedupStateHonorsArtifactLimit() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1),(2),(3)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"c\",\"component\":\"transform.clean\",\"config\":{\"operations\":[{\"op\":\"DEDUP\",\"fields\":[\"id\"]}]}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"c\"},{\"id\":\"e2\",\"from\":\"c\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 2, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void appendExecutesConfiguredBatchSizesAndFlushesRemainder() throws Exception {
        var source = db(); var target = org.mockito.Mockito.spy(db());
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src SELECT X FROM SYSTEM_RANGE(1,12)");
        exec(target, "CREATE TABLE dst(id INT)");
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            java.sql.Connection real = (java.sql.Connection) invocation.callRealMethod();
            return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.Connection.class}, (proxy, method, args) -> {
                try {
                    Object value = method.invoke(real, args);
                    if (value instanceof java.sql.PreparedStatement statement && method.getName().equals("prepareStatement")) {
                        return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.PreparedStatement.class}, (p, m, a) -> {
                            try { if (m.getName().equals("executeBatch")) calls.incrementAndGet(); return m.invoke(statement, a); }
                            catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                        });
                    }
                    return value;
                } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
            });
        }).when(target).getConnection();
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"batchSize\":5}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        assertEquals(12, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        assertEquals(3, calls.get());
    }

    @Test
    void cancellationDuringBatchRollsBackPriorWrites() throws Exception {
        var source = db(); var target = org.mockito.Mockito.spy(db());
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src SELECT X FROM SYSTEM_RANGE(1,6)");
        exec(target, "CREATE TABLE dst(id INT)");
        var cancel = new RunCancelContext(); var calls = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            java.sql.Connection real = (java.sql.Connection) invocation.callRealMethod();
            return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.Connection.class}, (proxy, method, args) -> {
                try {
                    Object value = method.invoke(real, args);
                    if (value instanceof java.sql.PreparedStatement statement && method.getName().equals("prepareStatement")) {
                        return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.PreparedStatement.class}, (p, m, a) -> {
                            try { if (m.getName().equals("executeBatch") && calls.incrementAndGet() == 2) cancel.cancel(); return m.invoke(statement, a); }
                            catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                        });
                    }
                    return value;
                } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
            });
        }).when(target).getConnection();
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"batchSize\":2}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            cancel, ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(2, calls.get());
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void sourceBindsTypedNamedVariables() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1),(2),(3)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"variables\":[{\"name\":\"min_id\",\"type\":\"NUMBER\",\"valueSource\":\"MANUAL\",\"required\":true}],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src WHERE id > :min_id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of("min_id", 1), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        assertEquals(2, executor.execute(definition, ctx).previews().get("s").rows().size());
    }

    @Test
    void incrementalWatermarkAdvancesOnlyAfterSuccessfulTargetCommit() throws Exception {
        var source = db(); var target = db(); var metadata = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1),(2)");
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY)");
        exec(metadata, "CREATE TABLE task_watermarks(task_id BIGINT,node_key VARCHAR(80),watermark_value VARCHAR(100),tie_breaker_value VARCHAR(100),committed_run_id BIGINT,updated_at TIMESTAMP)");
        var watermarks = new WatermarkStore(new JdbcTemplate(metadata));
        String def = "{\"schemaVersion\":1,\"variables\":[{\"name\":\"last_id\",\"type\":\"NUMBER\",\"valueSource\":\"WATERMARK\",\"defaultValue\":0}],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src WHERE id > :last_id ORDER BY id\",\"incremental\":true,\"watermarkColumn\":\"id\",\"watermarkVariable\":\"last_id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"UPSERT\",\"keyColumns\":[\"id\"]}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        var ctx = new ExecutionContext(7L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 1000, watermarks);
        assertTrue(executor.canExecute(definition));
        executor.execute(definition, ctx);
        assertEquals("2", watermarks.find(7, "s").orElseThrow().value());
        exec(source, "INSERT INTO src VALUES (3)");
        var next = new ExecutionContext(7L, 2L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 1000, watermarks);
        assertEquals(1, executor.execute(definition, next).states().stream().filter(state -> state.nodeKey().equals("s")).findFirst().orElseThrow().rowsOut());
        assertEquals("3", watermarks.find(7, "s").orElseThrow().value());
        assertEquals(3, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void watermarkStaysUnchangedOnDryRunAndTargetFailure() throws Exception {
        var source = db(); var target = db(); var metadata = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1)");
        exec(metadata, "CREATE TABLE task_watermarks(task_id BIGINT,node_key VARCHAR(80),watermark_value VARCHAR(100),tie_breaker_value VARCHAR(100),committed_run_id BIGINT,updated_at TIMESTAMP)");
        var watermarks = new WatermarkStore(new JdbcTemplate(metadata));
        String def = "{\"schemaVersion\":1,\"variables\":[{\"name\":\"last_id\",\"type\":\"NUMBER\",\"valueSource\":\"WATERMARK\",\"defaultValue\":0}],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src WHERE id > :last_id\",\"incremental\":true,\"watermarkColumn\":\"id\",\"watermarkVariable\":\"last_id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"missing_table\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        var dry = new ExecutionContext(7L, 1L, DATE, Map.of(), true, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, watermarks);
        executor.execute(definition, dry);
        assertTrue(watermarks.find(7, "s").isEmpty());
        var real = new ExecutionContext(7L, 2L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 1000, watermarks);
        assertThrows(Exception.class, () -> executor.execute(definition, real));
        assertTrue(watermarks.find(7, "s").isEmpty());
    }

    @Test
    void incrementalWatermarkUsesTieBreakerForEqualTimestamp() throws Exception {
        var source = db(); var target = db(); var metadata = db();
        exec(source, "CREATE TABLE src(id INT, updated_at TIMESTAMP)");
        exec(source, "INSERT INTO src VALUES (1,TIMESTAMP '2026-11-01 00:00:00'),(2,TIMESTAMP '2026-11-01 00:00:00')");
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, updated_at TIMESTAMP)");
        exec(metadata, "CREATE TABLE task_watermarks(task_id BIGINT,node_key VARCHAR(80),watermark_value VARCHAR(100),tie_breaker_value VARCHAR(100),committed_run_id BIGINT,updated_at TIMESTAMP)");
        var watermarks = new WatermarkStore(new JdbcTemplate(metadata));
        String def = "{\"schemaVersion\":1,\"variables\":[{\"name\":\"last_time\",\"type\":\"DATETIME\",\"valueSource\":\"WATERMARK\",\"defaultValue\":\"2026-01-01T00:00:00\"}],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,updated_at FROM src WHERE updated_at > :last_time OR (updated_at = :last_time AND id > :last_tie_breaker) ORDER BY updated_at,id\",\"incremental\":true,\"watermarkColumn\":\"updated_at\",\"tieBreakerColumn\":\"id\",\"watermarkVariable\":\"last_time\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"UPSERT\",\"keyColumns\":[\"id\"]}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        var ctx = new ExecutionContext(7L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 1000, watermarks);
        executor.execute(definition, ctx);
        assertEquals("2", watermarks.find(7, "s").orElseThrow().tieBreaker());
        exec(source, "INSERT INTO src VALUES (3,TIMESTAMP '2026-11-01 00:00:00')");
        var next = new ExecutionContext(7L, 2L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 1000, watermarks);
        assertEquals(1, executor.execute(definition, next).states().stream().filter(state -> state.nodeKey().equals("s")).findFirst().orElseThrow().rowsOut());
        assertEquals("3", watermarks.find(7, "s").orElseThrow().tieBreaker());
    }

    @Test
    void cancellationCancelsActiveUpsertStatementAndRollsBack() throws Exception {
        var source = db(); var target = org.mockito.Mockito.spy(db());
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(30))"); exec(source, "INSERT INTO src VALUES (1,'new')");
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, name VARCHAR(30))"); exec(target, "INSERT INTO dst VALUES (1,'old')");
        var cancel = new RunCancelContext();
        var cancelledStatements = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            java.sql.Connection real = (java.sql.Connection) invocation.callRealMethod();
            return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.Connection.class}, (proxy, method, args) -> {
                try {
                    Object value = method.invoke(real, args);
                    if (value instanceof java.sql.PreparedStatement statement && method.getName().equals("prepareStatement")) {
                        return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.PreparedStatement.class}, (p, m, a) -> {
                            try {
                                if (m.getName().equals("cancel")) cancelledStatements.incrementAndGet();
                                if (m.getName().equals("executeUpdate")) cancel.cancel();
                                return m.invoke(statement, a);
                            } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                        });
                    }
                    return value;
                } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
            });
        }).when(target).getConnection();
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"UPSERT\",\"keyColumns\":[\"id\"]}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            cancel, ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertTrue(cancelledStatements.get() > 0, "停止应取消正在执行的 UPSERT 语句");
        assertEquals("old", new JdbcTemplate(target).queryForObject("SELECT name FROM dst WHERE id=1", String.class));
    }

    @Test
    void realRunPublishesNodeStatistics() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT)"); exec(source, "INSERT INTO src VALUES (1),(2)");
        exec(target, "CREATE TABLE dst(id INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var stats = new java.util.ArrayList<String>();
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), new ExecutionSinks((level, message) -> {}, stats::add), ExecutionContext.noopNodeSink(), 0, 1000, null);
        new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target).execute(OrchDefinition.parse(M.readTree(def)), ctx);
        assertEquals(1, stats.size());
        var nodes = M.readTree(stats.get(0));
        assertEquals(2, nodes.size());
        assertEquals(2, nodes.get(0).path("rowsOut").asInt());
        assertEquals(2, nodes.get(1).path("rowsIn").asInt());
    }

    @Test
    void sourceNodeRetriesTransientQueryFailureAndReportsAttempts() throws Exception {
        var rawSource = db(); var target = db();
        exec(rawSource, "CREATE TABLE src(id INT)"); exec(rawSource, "INSERT INTO src VALUES (1)");
        exec(target, "CREATE TABLE dst(id INT)");
        var source = org.mockito.Mockito.spy(rawSource);
        org.mockito.Mockito.doThrow(new java.sql.SQLException("temporary"))
            .doCallRealMethod().when(source).getConnection();
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"retry\":{\"enabled\":true,\"maxAttempts\":2,\"intervalSeconds\":0,\"backoff\":\"FIXED\",\"maxIntervalSeconds\":1},\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var starts = new java.util.ArrayList<String>(); var failures = new java.util.ArrayList<String>();
        var sink = new ExecutionContext.NodeStateSink() {
            public void start(String id, int attempt) { starts.add(id + ":" + attempt); }
            public void success(String id, int attempt, long in, long out, long ms) { }
            public void failure(String id, int attempt, String error, long ms) { failures.add(id + ":" + attempt); }
            public void skipped(String id) { }
        };
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, sink, 0, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertFalse(executor.canExecute(definition));
        var result = executor.execute(definition, ctx);
        assertEquals(2, result.states().stream().filter(state -> state.nodeKey().equals("s")).findFirst().orElseThrow().attempt());
        assertTrue(starts.contains("s:1") && starts.contains("s:2"));
        assertTrue(failures.contains("s:1"));
        assertEquals(1, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void sourceResolutionAndQueryShareTheSameRetryBudget() throws Exception {
        var source = org.mockito.Mockito.spy(db()); var target = db();
        exec(target, "CREATE TABLE dst(id INT)");
        org.mockito.Mockito.doThrow(new java.sql.SQLException("query failed")).when(source).getConnection();
        var resolves = new java.util.concurrent.atomic.AtomicInteger();
        CamelTaskRunner.DataSourceProvider provider = id -> {
            if (id == 2) return target;
            if (resolves.incrementAndGet() == 1) throw new IllegalStateException("provider unavailable");
            return source;
        };
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"retry\":{\"enabled\":true,\"maxAttempts\":2,\"intervalSeconds\":0,\"backoff\":\"FIXED\",\"maxIntervalSeconds\":1},\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, provider, new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, 1000, null);
        assertThrows(Exception.class, () -> new CamelRouteExecutor(camelContext, provider).execute(OrchDefinition.parse(M.readTree(def)), ctx));
        assertEquals(2, resolves.get());
        org.mockito.Mockito.verify(source, org.mockito.Mockito.times(1)).getConnection();
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void sourceRetryDoesNotReplayPartiallyConsumedCursor() throws Exception {
        var rawSource = db(); var target = db();
        exec(rawSource, "CREATE TABLE src(id INT)"); exec(rawSource, "INSERT INTO src VALUES (1),(2)");
        exec(target, "CREATE TABLE dst(id INT)");
        var source = org.mockito.Mockito.spy(rawSource);
        var nextCalls = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            java.sql.Connection real = (java.sql.Connection) invocation.callRealMethod();
            return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.Connection.class}, (proxy, method, args) -> {
                try {
                    Object value = method.invoke(real, args);
                    if (value instanceof java.sql.PreparedStatement statement && method.getName().equals("prepareStatement")) {
                        return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.PreparedStatement.class}, (p, m, a) -> {
                            try {
                                Object result = m.invoke(statement, a);
                                if (result instanceof java.sql.ResultSet rows && (m.getName().equals("executeQuery") || m.getName().equals("getResultSet"))) {
                                    return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{java.sql.ResultSet.class}, (rp, rm, ra) -> {
                                        try {
                                            if (rm.getName().equals("next") && nextCalls.incrementAndGet() == 2) throw new java.sql.SQLException("cursor failed");
                                            return rm.invoke(rows, ra);
                                        } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                                    });
                                }
                                return result;
                            } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                        });
                    }
                    return value;
                } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
            });
        }).when(source).getConnection();
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"retry\":{\"enabled\":true,\"maxAttempts\":2,\"intervalSeconds\":0,\"backoff\":\"FIXED\",\"maxIntervalSeconds\":1},\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\",\"batchSize\":1}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 0, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertFalse(executor.canExecute(definition));
        assertThrows(Exception.class, () -> executor.execute(definition, ctx));
        org.mockito.Mockito.verify(source, org.mockito.Mockito.times(1)).getConnection();
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void branchPathsConvergeBeforeSingleTarget() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, amount INT)"); exec(source, "INSERT INTO src VALUES (1,10),(2,80)");
        exec(target, "CREATE TABLE dst(id INT, amount INT, category INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,amount FROM src ORDER BY id\"}}," +
            "{\"id\":\"b\",\"component\":\"control.branch\",\"config\":{\"rules\":[{\"key\":\"high\",\"expression\":\"amount >= 50\"}],\"defaultKey\":\"low\"}}," +
            "{\"id\":\"hi\",\"component\":\"transform.calc\",\"config\":{\"field\":\"category\",\"expression\":\"1\"}}," +
            "{\"id\":\"lo\",\"component\":\"transform.calc\",\"config\":{\"field\":\"category\",\"expression\":\"2\"}}," +
            "{\"id\":\"m\",\"component\":\"control.merge\",\"config\":{\"strategy\":\"UNION\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"b\"},{\"id\":\"e2\",\"from\":\"b\",\"fromPort\":\"high\",\"to\":\"hi\"},{\"id\":\"e3\",\"from\":\"b\",\"fromPort\":\"low\",\"to\":\"lo\"},{\"id\":\"e4\",\"from\":\"hi\",\"to\":\"m\"},{\"id\":\"e5\",\"from\":\"lo\",\"to\":\"m\"},{\"id\":\"e6\",\"from\":\"m\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        var result = executor.execute(definition, ctx);
        assertEquals(1, result.previews().get("b").rows().size());
        var jdbc = new JdbcTemplate(target);
        assertEquals(2, jdbc.queryForObject("SELECT category FROM dst WHERE id=1", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT category FROM dst WHERE id=2", Integer.class));
        var upsert = M.readTree(def).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) upsert.path("nodes").get(5).path("config")).put("writeMode", "UPSERT");
        assertFalse(executor.canExecute(OrchDefinition.parse(upsert)));
        var differingSchema = M.readTree(def).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) differingSchema.path("nodes").get(2).path("config")).put("field", "different");
        assertFalse(executor.canExecute(OrchDefinition.parse(differingSchema)));
        exec(target, "TRUNCATE TABLE dst");
        exec(target, "ALTER TABLE dst ADD CONSTRAINT only_low CHECK(category=2)");
        assertThrows(Exception.class, () -> executor.execute(definition, ctx));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void branchPathFilterDoesNotLeakIntoOtherPaths() throws Exception {
        var source = db(); var target = db();
        exec(source, "CREATE TABLE src(id INT, amount INT)"); exec(source, "INSERT INTO src VALUES (1,80),(2,80),(3,10)");
        exec(target, "CREATE TABLE dst(id INT, amount INT)");
        String def = "{\"schemaVersion\":1,\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,amount FROM src\"}}," +
            "{\"id\":\"b\",\"component\":\"control.branch\",\"config\":{\"rules\":[{\"key\":\"high\",\"expression\":\"amount >= 50\"}],\"defaultKey\":\"low\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"config\":{\"expression\":\"id >= 2\"}}," +
            "{\"id\":\"m\",\"component\":\"control.merge\",\"config\":{\"strategy\":\"UNION\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"config\":{\"sourceId\":2,\"table\":\"dst\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"to\":\"b\"},{\"id\":\"e2\",\"from\":\"b\",\"fromPort\":\"high\",\"to\":\"f\"},{\"id\":\"e3\",\"from\":\"b\",\"fromPort\":\"low\",\"to\":\"m\"},{\"id\":\"e4\",\"from\":\"f\",\"to\":\"m\"},{\"id\":\"e5\",\"from\":\"m\",\"to\":\"k\"}]}";
        var ctx = new ExecutionContext(1L, 1L, DATE, Map.of(), false, id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 1000, null);
        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        executor.execute(definition, ctx);
        assertEquals(java.util.List.of(2, 3), new JdbcTemplate(target).queryForList("SELECT id FROM dst ORDER BY id", Integer.class));
    }

    @Test
    void camelRouteExecutorReportsCapacity() {
        var executor = new CamelRouteExecutor(camelContext, id -> null);
        assertEquals(Long.MAX_VALUE, executor.maxCapacity());
        assertEquals(10000, executor.recommendedThreshold());
        assertEquals("CAMEL_ROUTE", executor.engineId());
    }
    
    @Test
    void canExecuteChecksWithSupportedComponents() throws Exception {
        var executor = new CamelRouteExecutor(camelContext, id -> null);
        
        // 支持的组件
        String supported = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"s\",\"to\":\"k\"}]}";
        assertTrue(executor.canExecute(OrchDefinition.parse(M.readTree(supported))));
        
        // source.http 链路现由 Camel 路由支持
        String httpSource = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"h\",\"component\":\"source.http\",\"name\":\"API\",\"enabled\":true,\"config\":{\"method\":\"GET\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"h\",\"to\":\"k\"}]}";
        assertTrue(executor.canExecute(OrchDefinition.parse(M.readTree(httpSource))));

        // 真正不支持的组件（disabled source.kafka）
        String unsupported = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"h\",\"component\":\"source.kafka\",\"name\":\"Kafka\",\"enabled\":true,\"config\":{}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"h\",\"to\":\"k\"}]}";
        assertFalse(executor.canExecute(OrchDefinition.parse(M.readTree(unsupported))));
    }
}
