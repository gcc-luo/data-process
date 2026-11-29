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

class LightweightExecutorTest {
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
    void lightweightExecutorHandlesSmallDataset() throws Exception {
        var source = db();
        var target = db();
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40))");
        exec(source, "INSERT INTO src VALUES (1,'a'),(2,'b')");
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        try (var sql = new SqlTaskExecutor()) {
            var executor = new LightweightExecutor(sql, new HttpTargetGuard(""));
            
            var ctx = new ExecutionContext(
                1L, 1L, DATE, Map.of(), false,
                id -> id == 1 ? source : target,
                new RunCancelContext(), ExecutionSinks.NOOP,
                ExecutionContext.noopNodeSink(), 0, 50000, null
            );
            
            var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
            
            assertTrue(result.allSucceeded());
            assertEquals(2, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        }
    }
    
    @Test
    void lightweightExecutorReportsCapacity() throws Exception {
        try (var sql = new SqlTaskExecutor()) {
            var executor = new LightweightExecutor(sql, new HttpTargetGuard(""));
            assertEquals(50000, executor.maxCapacity());
            assertEquals(25000, executor.recommendedThreshold());
            assertEquals("LIGHTWEIGHT", executor.engineId());
        }
    }
}
