package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 流式引擎端到端测试。
 */
class StreamingExecutorTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 27);

    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    /** 批量插入，避免逐行开关连接 */
    private static void batchInsert(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private static void insertMany(DataSource s, int count) throws Exception {
        try (Connection c = s.getConnection(); Statement st = c.createStatement()) {
            for (int i = 1; i <= count; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
            }
            st.executeBatch();
        }
    }

    private static void insertManyAmount(DataSource s, int count) throws Exception {
        try (Connection c = s.getConnection(); Statement st = c.createStatement()) {
            for (int i = 1; i <= count; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, %d.00)", i, i));
            }
            st.executeBatch();
        }
    }

    @Test
    void streamingExecutorHandlesSimpleSync() throws Exception {
        var source = db();
        var target = db();

        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        insertMany(source, 10000);
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40), amount DECIMAL(10,2))");

        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name,amount FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new StreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );

        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

        assertTrue(result.allSucceeded());
        assertEquals(10000, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void streamingExecutorWithFilterTransform() throws Exception {
        var source = db();
        var target = db();

        exec(source, "CREATE TABLE src(id INT, amount DECIMAL(10,2))");
        insertManyAmount(source, 1000);
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");

        // source -> filter(amount >= 500) -> sink
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,amount FROM src\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 500\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new StreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );

        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);

        assertTrue(result.allSucceeded());
        // 500-1000 共 501 行
        assertEquals(501, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void streamingExecutorWithMaskTransform() throws Exception {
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

        var executor = new StreamingExecutor();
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
    void streamingExecutorReportsUnlimitedCapacity() {
        var executor = new StreamingExecutor();
        assertEquals(Long.MAX_VALUE, executor.maxCapacity());
        assertEquals(50000, executor.recommendedThreshold());
        assertEquals("STREAMING", executor.engineId());
    }
}
