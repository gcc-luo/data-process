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
            "\"edges\":[]}";
        assertTrue(executor.canExecute(OrchDefinition.parse(M.readTree(supported))));
        
        // 不支持的组件（source.http）
        String unsupported = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"h\",\"component\":\"source.http\",\"name\":\"API\",\"enabled\":true,\"config\":{}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{}}]," +
            "\"edges\":[]}";
        assertFalse(executor.canExecute(OrchDefinition.parse(M.readTree(unsupported))));
    }
}
