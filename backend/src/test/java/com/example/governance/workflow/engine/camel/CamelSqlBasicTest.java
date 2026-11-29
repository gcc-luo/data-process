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
 * 验证 camel-sql 组件的基本用法
 */
class CamelSqlBasicTest {
    
    private static DriverManagerDataSource createDataSource() {
        return new DriverManagerDataSource("jdbc:h2:mem:test_" + System.currentTimeMillis() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    @Test
    void testCamelSqlBasicReadWrite() throws Exception {
        DataSource ds = createDataSource();
        
        // 准备测试数据
        try (var conn = ds.getConnection(); var stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE test_table(id INT, name VARCHAR(40))");
            stmt.execute("INSERT INTO test_table VALUES (1, 'Alice'), (2, 'Bob'), (3, 'Charlie')");
        }
        
        // 创建 Camel 上下文
        CamelContext camelContext = new DefaultCamelContext();
        
        // 注册 DataSource
        DefaultRegistry registry = (DefaultRegistry) camelContext.getRegistry();
        registry.bind("myDataSource", ds);
        
        // 添加路由
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() throws Exception {
                // 读取路由
                from("direct:read")
                    .to("sql:SELECT * FROM test_table?dataSource=#myDataSource")
                    .log("读取结果: ${body}");
                
                // 写入路由
                from("direct:write")
                    .to("sql:INSERT INTO test_table (id, name) VALUES (:#${body['id']}, :#${body['name']})?dataSource=#myDataSource")
                    .log("写入完成");
            }
        });
        
        camelContext.start();
        
        try {
            // 测试读取
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                Object result = template.requestBody("direct:read", (Object) null);
                System.out.println("读取结果类型: " + result.getClass().getName());
                System.out.println("读取结果: " + result);
                
                // 验证读取结果
                assertTrue(result instanceof List);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rows = (List<Map<String, Object>>) result;
                assertEquals(3, rows.size());
            }
            
            // 测试写入
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                template.sendBody("direct:write", Map.of("id", 4, "name", "David"));
                
                // 验证写入
                JdbcTemplate jdbc = new JdbcTemplate(ds);
                assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM test_table", Integer.class).intValue());
            }
            
        } finally {
            camelContext.stop();
        }
    }
    
    @Test
    void testCamelSqlBatchWrite() throws Exception {
        DataSource ds = createDataSource();
        
        // 准备测试数据
        try (var conn = ds.getConnection(); var stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE batch_table(id INT, name VARCHAR(40))");
        }
        
        CamelContext camelContext = new DefaultCamelContext();
        DefaultRegistry registry = (DefaultRegistry) camelContext.getRegistry();
        registry.bind("myDataSource", ds);
        
        camelContext.addRoutes(new RouteBuilder() {
            @Override
            public void configure() throws Exception {
                // 批量写入路由
                from("direct:batchWrite")
                    .to("sql:INSERT INTO batch_table (id, name) VALUES (:#${body[id]}, :#${body[name]})?dataSource=#myDataSource&batch=true")
                    .log("批量写入完成");
            }
        });
        
        camelContext.start();
        
        try {
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                // 发送多条数据
                List<Map<String, Object>> rows = List.of(
                    Map.of("id", 1, "name", "Alice"),
                    Map.of("id", 2, "name", "Bob"),
                    Map.of("id", 3, "name", "Charlie")
                );
                template.sendBody("direct:batchWrite", rows);
                
                // 验证写入
                JdbcTemplate jdbc = new JdbcTemplate(ds);
                assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM batch_table", Integer.class).intValue());
            }
        } finally {
            camelContext.stop();
        }
    }
}
