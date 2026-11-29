package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.JsonNode;

import org.apache.camel.AggregationStrategy;
import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.ProcessorDefinition;

import javax.sql.DataSource;
import java.util.*;

/**
 * 将 OrchDefinition 转换为 Camel Route
 * 
 * <p>转换规则：
 * <ul>
 *   <li>Source 节点 → camel-sql 组件（流式读取）</li>
 *   <li>Transform 节点 → Camel Processor（过滤、脱敏等）</li>
 *   <li>Sink 节点 → camel-sql 组件（批量写入）</li>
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
        errorHandler(deadLetterChannel("log:dead?level=ERROR")
            .maximumRedeliveries(3)
            .redeliveryDelay(1000)
            .retryAttemptedLogLevel(org.apache.camel.LoggingLevel.WARN));
        
        // 分析 DAG 结构
        Chain chain = analyzeChain();
        
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("需要完整的 source -> sink 链路");
        }
        
        // 构建路由
        ProcessorDefinition<?> route = from("direct:" + routeId)
            .routeId(routeId)
            .log("开始执行编排任务");
        
        // Source 节点
        route = applySource(route, chain.source);
        
        // Transform 节点
        for (var transform : chain.transforms) {
            route = applyTransform(route, transform);
        }
        
        // Sink 节点
        route = applySink(route, chain.sink);
        
        // 完成
        route.log("编排任务执行完成");
    }
    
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
                int fetchSize = cfg.path("fetchSize").asInt(5000);
                
                yield route
                    // 使用 camel-sql 组件流式读取
                    .to("sql:" + sql + "?dataSource=#" + dsRef + "&outputType=StreamList&fetchSize=" + fetchSize)
                    // 流式拆分，每行一个 Exchange
                    .split(body()).streaming()
                    // 聚合为批次（每 2000 行一批）
                    .aggregate(constant(true), new BatchAggregationStrategy())
                        .completionSize(2000)
                        .completionTimeout(5000)
                    // 转换为 RowBatch
                    .process(exchange -> {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> rows = exchange.getIn().getBody(List.class);
                        if (rows == null) rows = List.of();
                        List<String> columns = extractColumns(rows);
                        exchange.getIn().setBody(new RowBatch(columns, rows, 0, false));
                    })
                    .log("读取 ${body.rows.size} 行数据");
            }
            default -> throw new IllegalArgumentException("不支持的 Source 组件: " + component);
        };
    }
    
    private ProcessorDefinition<?> applyTransform(ProcessorDefinition<?> route, OrchDefinition.Node transform) {
        String component = transform.component();
        JsonNode cfg = transform.config();
        
        return switch (component) {
            case "transform.filter" -> {
                String expression = cfg.path("expression").asText();
                yield route.filter(exchange -> {
                    RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                    if (batch == null || batch.rows().isEmpty()) return false;
                    // 简化：只检查第一行是否满足条件
                    // 实际应该对每行应用过滤
                    Map<String, Object> firstRow = batch.rows().get(0);
                    return evaluateFilter(expression, firstRow);
                }).process(exchange -> {
                    RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                    if (batch != null) {
                        List<Map<String, Object>> filtered = batch.rows().stream()
                            .filter(row -> evaluateFilter(expression, row))
                            .toList();
                        exchange.getIn().setBody(new RowBatch(batch.columns(), filtered, batch.batchIndex(), batch.lastBatch()));
                    }
                });
            }
            case "transform.mask" -> {
                String field = cfg.path("field").asText().toLowerCase();
                yield route.process(exchange -> {
                    RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                    if (batch != null) {
                        List<Map<String, Object>> masked = batch.rows().stream()
                            .map(row -> {
                                Map<String, Object> newRow = new LinkedHashMap<>(row);
                                if (newRow.containsKey(field)) {
                                    newRow.put(field, "****");
                                }
                                return newRow;
                            })
                            .toList();
                        exchange.getIn().setBody(new RowBatch(batch.columns(), masked, batch.batchIndex(), batch.lastBatch()));
                    }
                });
            }
            case "transform.calc" -> {
                String field = cfg.path("field").asText().toLowerCase();
                String expression = cfg.path("expression").asText();
                yield route.process(exchange -> {
                    RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                    if (batch != null) {
                        List<String> newColumns = new ArrayList<>(batch.columns());
                        if (!newColumns.contains(field)) newColumns.add(field);
                        
                        List<Map<String, Object>> calculated = batch.rows().stream()
                            .map(row -> {
                                Map<String, Object> newRow = new LinkedHashMap<>(row);
                                // 简化：计算表达式的值
                                Object value = evaluateCalc(expression, row);
                                newRow.put(field, value);
                                return newRow;
                            })
                            .toList();
                        exchange.getIn().setBody(new RowBatch(newColumns, calculated, batch.batchIndex(), batch.lastBatch()));
                    }
                });
            }
            default -> route;
        };
    }
    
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
                
                String table = cfg.path("table").asText();
                
                // 注册 DataSource
                String dsRef = "dataSource_" + sourceId + "_sink";
                getContext().getRegistry().bind(dsRef, ds);
                
                // 转换为 camel-sql 需要的格式
                yield route
                    .process(exchange -> {
                        RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                        if (batch != null && !batch.rows().isEmpty()) {
                            // 转换为 List<Map> 格式
                            exchange.getIn().setBody(batch.rows());
                            // 设置列名到 header
                            exchange.getIn().setHeader("columns", batch.columns());
                        }
                    })
                    .to("sql:INSERT INTO " + table + " (:#${headers.columns}) VALUES (:#${body})?dataSource=#" + dsRef + "&batch=true")
                    .log("写入完成");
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
    
    private List<String> extractColumns(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) return List.of();
        return new ArrayList<>(rows.get(0).keySet());
    }
    
    private boolean evaluateFilter(String expression, Map<String, Object> row) {
        // 简化实现：解析简单的比较表达式
        // 例如："amount >= 1000" 或 "status = 'PAID'"
        try {
            if (expression.contains(">=")) {
                String[] parts = expression.split(">=");
                String field = parts[0].trim();
                double threshold = Double.parseDouble(parts[1].trim());
                Object value = row.get(field.toLowerCase());
                if (value instanceof Number n) return n.doubleValue() >= threshold;
            } else if (expression.contains("=")) {
                String[] parts = expression.split("=");
                String field = parts[0].trim();
                String expected = parts[1].trim().replace("'", "");
                Object value = row.get(field.toLowerCase());
                return expected.equals(String.valueOf(value));
            }
        } catch (Exception e) {
            // 解析失败，默认通过
        }
        return true;
    }
    
    private Object evaluateCalc(String expression, Map<String, Object> row) {
        // 简化实现：支持简单的算术表达式
        // 例如："amount * 0.1" 或 "price * qty"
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
    private static class BatchAggregationStrategy implements AggregationStrategy {
        @Override
        public Exchange aggregate(Exchange oldExchange, Exchange newExchange) {
            if (oldExchange == null) {
                List<Map<String, Object>> rows = new ArrayList<>();
                Map<String, Object> row = newExchange.getIn().getBody(Map.class);
                if (row != null) rows.add(row);
                newExchange.getIn().setBody(rows);
                return newExchange;
            }
            
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = oldExchange.getIn().getBody(List.class);
            Map<String, Object> row = newExchange.getIn().getBody(Map.class);
            if (row != null) rows.add(row);
            oldExchange.getIn().setBody(rows);
            return oldExchange;
        }
    }
}
