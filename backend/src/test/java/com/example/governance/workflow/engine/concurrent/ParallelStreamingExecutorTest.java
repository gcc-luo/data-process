package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.ExecutionContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ParallelStreamingExecutorTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 28);
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void parallelExecutorWithSplit() throws Exception {
        var source = db();
        var target = db();
        
        // 创建 50000 行数据
        exec(source, "CREATE TABLE src(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= 50000; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
                if (i % 10000 == 0) {
                    st.executeBatch();
                    conn.commit();
                }
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2))");
        
        // 配置 splitPk 启用并发
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new ParallelStreamingExecutor(2000, 5000, 4, 8);
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals(50000, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void parallelExecutorWithFilterAndSplit() throws Exception {
        var source = db();
        var target = db();
        
        exec(source, "CREATE TABLE src(id INT PRIMARY KEY, amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= 10000; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, %d.00)", i, i));
                if (i % 5000 == 0) {
                    st.executeBatch();
                    conn.commit();
                }
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 5000\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new ParallelStreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals(5001, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void parallelExecutorReportsCapacity() {
        var executor = new ParallelStreamingExecutor();
        assertEquals(Long.MAX_VALUE, executor.maxCapacity());
        assertEquals(100000, executor.recommendedThreshold());
        assertEquals("PARALLEL_STREAMING", executor.engineId());
    }
}
