package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.JsonNode;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.ProcessorDefinition;
import org.apache.camel.component.sql.SqlConstants;

import javax.sql.DataSource;
import java.util.*;

/**
 * 将 OrchDefinition 转换为 Camel Route（使用 Camel 原生组件）
 * 
 * <p>转换规则：
 * <ul>
 *   <li>Source 节点 → camel-sql 组件（流式读取）</li>
 *   <li>Transform 节点 → Camel 表达式语言（Simple/OGNL）</li>
 *   <li>Sink 节点 → camel-sql 组件（batch=true 批量写入）</li>
 * </ul>
 */
public class OrchRouteBuilder extends RouteBuilder {
    
    private final OrchDefinition definition;
    private final Map<Long, DataSource> dataSources;
    private final Map<String, Object> variables;
    private final String routeId;
    
    public OrchRouteBuilder(OrchDefinition definition, 
                            Map<Long, DataSource> dataSources,
                            Map<String, Object> variables) {
        this.definition = definition;
        this.dataSources = dataSources;
        this.variables = variables;
        this.routeId = "orch-" + System.currentTimeMillis();
    }
    
    public String getRouteId() {
        return routeId;
    }
    
    @Override
    public void configure() throws Exception {
        // 全局错误处理
        onException(Exception.class)
            .maximumRedeliveries(3)
            .redeliveryDelay(1000)
            .retryAttemptedLogLevel(org.apache.camel.LoggingLevel.WARN)
            .log("处理失败: ${exception.message}");
        
        // 分析 DAG 结构
        Chain chain = analyzeChain();
        
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("需要完整的 source -> sink 链路");
        }
        
        // 构建路由
        ProcessorDefinition<?> route = from("direct:" + routeId)
            .routeId(routeId)
            .log("开始执行编排任务: " + routeId);
        
        // Source 节点：使用 camel-sql 组件读取
        route = applySource(route, chain.source);
        
        // Transform 节点：使用 Camel 表达式语言
        for (var transform : chain.transforms) {
            route = applyTransform(route, transform);
        }
        
        // Sink 节点：使用 camel-sql 组件批量写入
        route = applySink(route, chain.sink);
        
        // 完成
        route.log("编排任务执行完成");
    }
    
    /**
     * Source 节点：使用 camel-sql 组件读取
     */
    private ProcessorDefinition<?> applySource(ProcessorDefinition<?> route, OrchDefinition.Node source) throws Exception {
        JsonNode cfg = source.config();
        String component = source.component();
        
        return switch (component) {
            case "source.mysql", "source.postgresql", "source.oracle" -> {
                long sourceId = cfg.path("sourceId").asLong();
                DataSource ds = dataSources.get(sourceId);
                if (ds == null) {
                    throw new IllegalArgumentException("数据源不存在: " + sourceId);
                }
                
                // 注册 DataSource 到 Camel 注册表
                String dsRef = "dataSource_" + sourceId;
                getContext().getRegistry().bind(dsRef, ds);
                
                String sql = buildSourceSql(cfg);
                
                // 使用 camel-sql 组件读取
                // 返回 List<Map<String, Object>>
                yield route
                    .to("sql:" + sql + "?dataSource=#" + dsRef)
                    .log("读取完成: ${body.size} 行")
                    // 拆分为单行
                    .split(body())
                    .log("处理行: ${body}");
            }
            default -> throw new IllegalArgumentException("不支持的 Source 组件: " + component);
        };
    }
    
    /**
     * Transform 节点：使用 Camel 表达式语言
     */
    private ProcessorDefinition<?> applyTransform(ProcessorDefinition<?> route, OrchDefinition.Node transform) {
        String component = transform.component();
        JsonNode cfg = transform.config();
        
        return switch (component) {
            case "transform.filter" -> {
                String expression = cfg.path("expression").asText();
                // 使用 Camel Simple 语言进行过滤
                yield route.filter(simple(buildSimpleExpression(expression)))
                    .log("过滤通过: ${body}")
                    .end();
            }
            case "transform.mask" -> {
                String field = cfg.path("field").asText().toLowerCase();
                // 使用 Camel Processor 进行脱敏
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        // 创建新 Map（因为原 Map 可能是不可变的）
                        Map<String, Object> newRow = new LinkedHashMap<>(row);
                        if (newRow.containsKey(field)) {
                            newRow.put(field, "****");
                        }
                        exchange.getIn().setBody(newRow);
                    }
                });
            }
            case "transform.calc" -> {
                String field = cfg.path("field").asText().toLowerCase();
                String expression = cfg.path("expression").asText();
                // 使用 Camel Processor 进行计算
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        Map<String, Object> newRow = new LinkedHashMap<>(row);
                        Object value = evaluateCalc(expression, row);
                        newRow.put(field, value);
                        exchange.getIn().setBody(newRow);
                    }
                });
            }
            case "transform.field-map" -> {
                // 字段映射
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        Map<String, Object> mapped = new LinkedHashMap<>();
                        for (JsonNode m : cfg.path("mappings")) {
                            String from = m.path("from").asText().toLowerCase();
                            String to = m.path("to").asText().toLowerCase();
                            mapped.put(to, row.get(from));
                        }
                        exchange.getIn().setBody(mapped);
                    }
                });
            }
            default -> route;
        };
    }
    
    /**
     * Sink 节点：使用 camel-sql 组件批量写入
     */
    private ProcessorDefinition<?> applySink(ProcessorDefinition<?> route, OrchDefinition.Node sink) throws Exception {
        JsonNode cfg = sink.config();
        String component = sink.component();
        
        return switch (component) {
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> {
                long sourceId = cfg.path("sourceId").asLong();
                DataSource ds = dataSources.get(sourceId);
                if (ds == null) {
                    throw new IllegalArgumentException("数据源不存在: " + sourceId);
                }
                
                // 注册 DataSource
                String dsRef = "dataSource_" + sourceId + "_sink";
                getContext().getRegistry().bind(dsRef, ds);
                
                String table = cfg.path("table").asText();
                
                // 使用 Processor 动态构建 INSERT SQL 并批量写入
                yield route
                    // 聚合为批次（每 50 行一批）
                    .aggregate(constant(true), new BatchAggregationStrategy())
                        .completionSize(50)
                        .forceCompletionOnStop()
                    .process(exchange -> {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> rows = exchange.getIn().getBody(List.class);
                        if (rows != null && !rows.isEmpty()) {
                            // 构建 INSERT SQL（使用标准 JDBC ? 占位符）
                            List<String> columns = new ArrayList<>(rows.get(0).keySet());
                            String columnList = String.join(",", columns);
                            String placeholders = String.join(",", Collections.nCopies(columns.size(), "?"));
                            String insertSql = "INSERT INTO " + table + " (" + columnList + ") VALUES (" + placeholders + ")";
                            
                            // 批量插入
                            try (var conn = ds.getConnection();
                                 var stmt = conn.prepareStatement(insertSql)) {
                                conn.setAutoCommit(false);
                                for (Map<String, Object> row : rows) {
                                    for (int i = 0; i < columns.size(); i++) {
                                        stmt.setObject(i + 1, row.get(columns.get(i)));
                                    }
                                    stmt.addBatch();
                                }
                                stmt.executeBatch();
                                conn.commit();
                            }
                        }
                    })
                    .log("批量写入完成: ${body.size} 行");
            }
            default -> throw new IllegalArgumentException("不支持的 Sink 组件: " + component);
        };
    }
    
    private String buildSourceSql(JsonNode cfg) {
        String readMode = cfg.path("readMode").asText("TABLE");
        if ("TABLE".equals(readMode)) {
            return "SELECT * FROM " + cfg.path("table").asText();
        }
        return cfg.path("sql").asText();
    }
    
    /**
     * 将自定义表达式转换为 Camel Simple 语言
     * 例如: "amount >= 1000" -> "${body.amount} >= 1000"
     */
    private String buildSimpleExpression(String expression) {
        // 简单的字段名替换
        // 实际应该更智能地解析表达式
        return expression.replaceAll("(\\w+)(?=\\s*[><=!])", "\\${body.$1}");
    }
    
    private Object evaluateCalc(String expression, Map<String, Object> row) {
        try {
            if (expression.contains("*")) {
                String[] parts = expression.split("\\*");
                Object left = resolveValue(parts[0].trim(), row);
                Object right = resolveValue(parts[1].trim(), row);
                if (left instanceof Number l && right instanceof Number r) {
                    return l.doubleValue() * r.doubleValue();
                }
            }
        } catch (Exception e) {
            // 计算失败
        }
        return 0;
    }
    
    private Object resolveValue(String expr, Map<String, Object> row) {
        try {
            return Double.parseDouble(expr);
        } catch (NumberFormatException e) {
            return row.get(expr.toLowerCase());
        }
    }
    
    private Chain analyzeChain() {
        OrchDefinition.Node source = null;
        OrchDefinition.Node sink = null;
        List<OrchDefinition.Node> transforms = new ArrayList<>();
        
        for (var node : definition.nodes) {
            var comp = OrchComponents.find(node.component());
            if (comp.isEmpty()) continue;
            String category = comp.get().category();
            switch (category) {
                case "SOURCE" -> source = node;
                case "SINK" -> sink = node;
                case "TRANSFORM" -> transforms.add(node);
            }
        }
        
        return new Chain(source, sink, transforms);
    }
    
    private record Chain(OrchDefinition.Node source, OrchDefinition.Node sink, List<OrchDefinition.Node> transforms) {}
    
    /**
     * 批次聚合策略：将多行数据聚合为 List
     */
    private static class BatchAggregationStrategy implements org.apache.camel.AggregationStrategy {
        @Override
        public Exchange aggregate(Exchange oldExchange, Exchange newExchange) {
            if (oldExchange == null) {
                List<Map<String, Object>> rows = new ArrayList<>();
                @SuppressWarnings("unchecked")
                Map<String, Object> row = newExchange.getIn().getBody(Map.class);
                if (row != null) rows.add(row);
                newExchange.getIn().setBody(rows);
                return newExchange;
            }
            
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = oldExchange.getIn().getBody(List.class);
            @SuppressWarnings("unchecked")
            Map<String, Object> row = newExchange.getIn().getBody(Map.class);
            if (row != null) rows.add(row);
            oldExchange.getIn().setBody(rows);
            return oldExchange;
        }
    }
}
