package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 三种引擎性能对比测试。
 * 
 * 对比：
 * 1. LightweightExecutor（全量物化，上限 5 万行）
 * 2. StreamingExecutor（串行流式）
 * 3. ParallelStreamingExecutor（并发流式）
 */
class ConcurrencyPerformanceTest {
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
    void compareThreeEngines100kRows() throws Exception {
        int rowCount = 100000;
        
        var source = db();
        var target = db();
        
        // 准备数据
        exec(source, "CREATE TABLE src(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2))");
        System.out.println("准备 " + rowCount + " 行测试数据...");
        long prepareStart = System.currentTimeMillis();
        
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= rowCount; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
                if (i % 10000 == 0) {
                    st.executeBatch();
                    conn.commit();
                    System.out.println("  已插入 " + i + " 行");
                }
            }
            st.executeBatch();
            conn.commit();
        }
        
        long prepareTime = System.currentTimeMillis() - prepareStart;
        System.out.println("数据准备完成，耗时 " + prepareTime + "ms");
        
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2))");
        
        // 定义（带 splitPk 以支持并发引擎）
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var definition = OrchDefinition.parse(M.readTree(def));
        
        System.out.println("\n========================================");
        System.out.println("三种引擎性能对比（" + rowCount + " 行）");
        System.out.println("========================================\n");
        
        // 1. 测试 StreamingExecutor（串行流式）
        System.out.println("1. StreamingExecutor（串行流式）");
        exec(target, "DELETE FROM dst");
        var streaming = new StreamingExecutor();
        var ctx1 = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        long streamingStart = System.currentTimeMillis();
        var result1 = streaming.execute(definition, ctx1);
        long streamingTime = System.currentTimeMillis() - streamingStart;
        
        assertTrue(result1.allSucceeded());
        assertEquals(rowCount, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        System.out.println("   耗时: " + streamingTime + "ms");
        
        // 2. 测试 ParallelStreamingExecutor（并发流式）
        System.out.println("\n2. ParallelStreamingExecutor（并发流式，4 线程）");
        exec(target, "DELETE FROM dst");
        var parallel = new ParallelStreamingExecutor(2000, 5000, 4, 8);
        var ctx2 = new ExecutionContext(
            1L, 2L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        long parallelStart = System.currentTimeMillis();
        var result2 = parallel.execute(definition, ctx2);
        long parallelTime = System.currentTimeMillis() - parallelStart;
        
        assertTrue(result2.allSucceeded());
        assertEquals(rowCount, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        System.out.println("   耗时: " + parallelTime + "ms");
        
        // 3. LightweightExecutor 无法处理（超过 5 万行）
        System.out.println("\n3. LightweightExecutor（全量物化）");
        System.out.println("   最大支持 50,000 行，跳过 " + rowCount + " 行测试");
        
        // 输出对比总结
        System.out.println("\n========================================");
        System.out.println("性能对比总结");
        System.out.println("========================================");
        System.out.println("数据量: " + rowCount + " 行");
        System.out.println("StreamingExecutor:        " + streamingTime + "ms");
        System.out.println("ParallelStreamingExecutor: " + parallelTime + "ms");
        System.out.println("LightweightExecutor:      不支持（超过 50,000 行限制）");
        
        if (parallelTime < streamingTime) {
            double speedup = (double) streamingTime / parallelTime;
            System.out.println("\n并发加速比: " + String.format("%.2f", speedup) + "x");
        }
    }
    
    @Test
    void compareWithTransforms50kRows() throws Exception {
        int rowCount = 50000;
        
        var source = db();
        var target = db();
        
        // 准备数据
        exec(source, "CREATE TABLE src(id INT PRIMARY KEY, amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= rowCount; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, %d.00)", i, i));
                if (i % 10000 == 0) {
                    st.executeBatch();
                    conn.commit();
                }
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");
        
        // 定义：source -> filter -> sink
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 25000\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var definition = OrchDefinition.parse(M.readTree(def));
        
        System.out.println("\n========================================");
        System.out.println("带过滤转换的性能对比（" + rowCount + " 行）");
        System.out.println("========================================\n");
        
        // StreamingExecutor
        var streaming = new StreamingExecutor();
        var ctx1 = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        long streamingStart = System.currentTimeMillis();
        streaming.execute(definition, ctx1);
        long streamingTime = System.currentTimeMillis() - streamingStart;
        
        assertEquals(25001, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        
        // ParallelStreamingExecutor
        exec(target, "DELETE FROM dst");
        var parallel = new ParallelStreamingExecutor();
        var ctx2 = new ExecutionContext(
            1L, 2L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        long parallelStart = System.currentTimeMillis();
        parallel.execute(definition, ctx2);
        long parallelTime = System.currentTimeMillis() - parallelStart;
        
        assertEquals(25001, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        
        System.out.println("StreamingExecutor:        " + streamingTime + "ms");
        System.out.println("ParallelStreamingExecutor: " + parallelTime + "ms");
        
        if (parallelTime < streamingTime) {
            System.out.println("加速比: " + String.format("%.2f", (double) streamingTime / parallelTime) + "x");
        }
    }
}
