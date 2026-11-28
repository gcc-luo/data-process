package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 轻量引擎 vs 流式引擎性能对比测试。
 * 
 * 注意：这是手动测试，用于展示两种引擎的性能差异。
 */
class PerformanceComparisonTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 27);
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void comparePerformance100kRows() throws Exception {
        int rowCount = 100000;
        
        var source = db();
        var target = db();
        
        // 准备数据
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        System.out.println("准备 " + rowCount + " 行测试数据...");
        long prepareStart = System.currentTimeMillis();
        
        // 使用批量插入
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
        
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name,amount FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var definition = OrchDefinition.parse(M.readTree(def));
        
        // 测试流式引擎
        System.out.println("\n=== 流式引擎测试 ===");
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
        System.out.println("流式引擎耗时: " + streamingTime + "ms");
        
        // 轻量引擎无法处理超过 50000 行的数据
        System.out.println("\n=== 轻量引擎测试 ===");
        System.out.println("轻量引擎最大支持 50000 行，跳过 " + rowCount + " 行测试");
        
        // 输出对比
        System.out.println("\n=== 性能对比 ===");
        System.out.println("数据量: " + rowCount + " 行");
        System.out.println("流式引擎: " + streamingTime + "ms");
        System.out.println("轻量引擎: 不支持（超过 50000 行限制）");
    }
}
