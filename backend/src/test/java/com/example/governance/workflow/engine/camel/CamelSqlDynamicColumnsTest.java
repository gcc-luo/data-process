package com.example.governance.workflow.engine.camel;

import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 测试 camel-sql 动态列名批量写入
 */
class CamelSqlDynamicColumnsTest {
    
    private static DriverManagerDataSource createDataSource() {
        return new DriverManagerDataSource("jdbc:h2:mem:test_" + System.currentTimeMillis() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    @Test
    void testDynamicColumnInsert() throws Exception {
        DataSource ds = createDataSource();
        
        // 准备测试表
        try (var conn = ds.getConnection(); var stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE test_table(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        }
        
        CamelContext camelContext = new DefaultCamelContext();
        DefaultRegistry registry = (DefaultRegistry) camelContext.getRegistry();
        registry.bind("myDataSource", ds);
        
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() throws Exception {
                // 测试动态列名插入
                from("direct:dynamicInsert")
                    .process(exchange -> {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> row = exchange.getIn().getBody(Map.class);
                        if (row != null) {
                            // 动态构建列名和占位符
                            List<String> columns = new java.util.ArrayList<>(row.keySet());
                            String columnList = String.join(",", columns);
                            String paramList = columns.stream()
                                .map(col -> ":#" + "${body['" + col + "']}")
                                .reduce((a, b) -> a + "," + b)
                                .orElse("");
                            String sql = "INSERT INTO test_table (" + columnList + ") VALUES (" + paramList + ")";
                            exchange.getIn().setHeader("CamelSqlQuery", sql);
                        }
                    })
                    .to("sql:dummy?dataSource=#myDataSource")
                    .log("写入完成");
            }
        });
        
        camelContext.start();
        
        try {
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                // 测试插入
                Map<String, Object> row = Map.of("id", 1, "name", "Alice", "amount", 100.50);
                template.sendBody("direct:dynamicInsert", row);
                
                // 验证
                JdbcTemplate jdbc = new JdbcTemplate(ds);
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM test_table", Integer.class).intValue());
                assertEquals("Alice", jdbc.queryForObject("SELECT name FROM test_table WHERE id=1", String.class));
            }
        } finally {
            camelContext.stop();
        }
    }
    
    @Test
    void testBatchInsertWithHeader() throws Exception {
        DataSource ds = createDataSource();
        
        // 准备测试表
        try (var conn = ds.getConnection(); var stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE batch_table(id INT, name VARCHAR(40))");
        }
        
        CamelContext camelContext = new DefaultCamelContext();
        DefaultRegistry registry = (DefaultRegistry) camelContext.getRegistry();
        registry.bind("myDataSource", ds);
        
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() throws Exception {
                // 测试批量插入
                from("direct:batchInsert")
                    .process(exchange -> {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> rows = exchange.getIn().getBody(List.class);
                        if (rows != null && !rows.isEmpty()) {
                            // 使用第一行的列名
                            List<String> columns = new java.util.ArrayList<>(rows.get(0).keySet());
                            String columnList = String.join(",", columns);
                            String paramList = columns.stream()
                                .map(col -> ":#" + "${body['" + col + "']}")
                                .reduce((a, b) -> a + "," + b)
                                .orElse("");
                            String sql = "INSERT INTO batch_table (" + columnList + ") VALUES (" + paramList + ")";
                            exchange.getIn().setHeader("CamelSqlQuery", sql);
                        }
                    })
                    .to("sql:dummy?dataSource=#myDataSource&batch=true")
                    .log("批量写入完成");
            }
        });
        
        camelContext.start();
        
        try {
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                // 测试批量插入
                List<Map<String, Object>> rows = List.of(
                    Map.of("id", 1, "name", "Alice"),
                    Map.of("id", 2, "name", "Bob"),
                    Map.of("id", 3, "name", "Charlie")
                );
                template.sendBody("direct:batchInsert", rows);
                
                // 验证
                JdbcTemplate jdbc = new JdbcTemplate(ds);
                assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM batch_table", Integer.class).intValue());
            }
        } finally {
            camelContext.stop();
        }
    }
}
