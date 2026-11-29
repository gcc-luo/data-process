package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.ExecutionResult;
import com.fasterxml.jackson.databind.JsonNode;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.ProcessorDefinition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.*;

/**
 * 将 OrchDefinition 转换为 Camel Route（使用 Camel 原生组件）
 * 
 * <p>转换规则：
 * <ul>
 *   <li>Source 节点 → camel-sql 组件</li>
 *   <li>Transform 节点 → Camel EIP（filter/process）</li>
 *   <li>Sink 节点 → JDBC 批量写入（在 Camel Processor 中）</li>
 * </ul>
 */
public class OrchRouteBuilder extends RouteBuilder {
    private static final Logger log = LoggerFactory.getLogger(OrchRouteBuilder.class);
    
    private final OrchDefinition definition;
    private final Map<Long, DataSource> dataSources;
    private final Map<String, Object> variables;
    private final String routeId;
    private final boolean dryRun;
    private final int previewLimit;
    private final Map<String, List<Map<String, Object>>> samples = new java.util.concurrent.ConcurrentHashMap<>();
    private void sample(String id, Exchange exchange) {
        if (previewLimit <= 0) return;
        Map<?, ?> row = exchange.getIn().getBody(Map.class);
        if (row == null) return;
        var list = samples.computeIfAbsent(id, key -> Collections.synchronizedList(new ArrayList<>()));
        synchronized (list) {
            if (list.size() < previewLimit) {
                Map<String, Object> copy = new LinkedHashMap<>();
                row.forEach((key, value) -> copy.put(String.valueOf(key), value));
                list.add(copy);
            }
        }
    }
    public Map<String, ExecutionResult.Preview> previews() {
        Map<String, ExecutionResult.Preview> result = new LinkedHashMap<>();
        samples.forEach((id, rows) -> {
            if (rows.isEmpty()) return;
            List<String> columns = new ArrayList<>(rows.get(0).keySet());
            List<List<Object>> values = new ArrayList<>();
            for (var row : rows) values.add(columns.stream().map(row::get).toList());
            result.put(id, new ExecutionResult.Preview(columns, values));
        });
        return result;
    }
    private final Map<String, java.util.concurrent.atomic.AtomicLong> rows = new java.util.concurrent.ConcurrentHashMap<>();
    public long rows(String nodeId) { return rows.getOrDefault(nodeId, new java.util.concurrent.atomic.AtomicLong()).get(); }
    private void count(String nodeId) { rows.computeIfAbsent(nodeId, k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet(); }
    
    public OrchRouteBuilder(OrchDefinition definition, 
                            Map<Long, DataSource> dataSources,
                            Map<String, Object> variables, boolean dryRun, int previewLimit) {
        this.definition = definition;
        this.dataSources = dataSources;
        this.variables = variables;
        this.dryRun = dryRun;
        this.previewLimit = Math.max(0, Math.min(previewLimit, 1000));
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
            .log("处理失败：${exception.message}");
        
        // 分析 DAG 结构
        Chain chain = analyzeChain();
        
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("需要完整的 source -> sink 链路");
        }
        
        // 构建路由
        ProcessorDefinition<?> route = from("direct:" + routeId)
            .routeId(routeId);
        
        // Source 节点：使用 camel-sql 组件读取
        route = applySource(route, chain.source);
        
        // Transform 节点：使用 Camel EIP
        for (var transform : chain.transforms) {
            route = applyTransform(route.process(exchange -> count(transform.id())), transform);
            route = route.process(exchange -> sample(transform.id(), exchange));
        }
        
        // Sink 节点：JDBC 批量写入
        route = applySink(route, chain.sink);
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
                    throw new IllegalArgumentException("数据源不存在：" + sourceId);
                }
                
                // 注册 DataSource 到 Camel 注册表
                String dsRef = "dataSource_" + sourceId;
                getContext().getRegistry().bind(dsRef, ds);
                
                String sql = buildSourceSql(cfg);
                
                // 使用 camel-sql 组件流式读取
                // outputType=StreamList: 返回 Stream<List<Map>>，支持大数据流式处理
                yield route
                    .log("Source: 执行 SQL: " + sql)
                    .to("sql:" + sql + "?dataSource=#" + dsRef + "&outputType=StreamList")
                    .log("Source: 读取完成，结果类型：${body.getClass().getName}")
                    // 流式拆分：每行一个 Exchange，内存恒定
                    .split(body()).streaming()
                    .process(exchange -> { count(source.id()); sample(source.id(), exchange); })
                    // 并发处理：使用 4 个线程并行处理
                    .threads(4);
            }
            default -> throw new IllegalArgumentException("不支持的 Source 组件：" + component);
        };
    }
    
    /**
     * Transform 节点：使用 Camel EIP
     */
    private ProcessorDefinition<?> applyTransform(ProcessorDefinition<?> route, OrchDefinition.Node transform) {
        String component = transform.component();
        JsonNode cfg = transform.config();
        
        return switch (component) {
            case "transform.filter" -> {
                String expression = cfg.path("expression").asText();
                // 使用 Camel filter EIP
                yield route.filter(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    return row != null && evaluateFilter(expression, row);
                });
            }
            case "transform.mask" -> {
                String field = cfg.path("field").asText().toLowerCase();
                // 使用 Camel process EIP
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        Map<String, Object> newRow = new LinkedHashMap<>();
                        for (var entry : row.entrySet()) {
                            String key = entry.getKey().toLowerCase();
                            Object value = entry.getValue();
                            if (key.equals(field)) {
                                newRow.put(entry.getKey(), "****");
                            } else {
                                newRow.put(entry.getKey(), value);
                            }
                        }
                        exchange.getIn().setBody(newRow);
                    }
                });
            }
            case "transform.calc" -> {
                String field = cfg.path("field").asText().toLowerCase();
                String expression = cfg.path("expression").asText();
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
     * 
     * 使用动态列名 + batch=true 实现高效批量写入
     */
    private ProcessorDefinition<?> applySink(ProcessorDefinition<?> route, OrchDefinition.Node sink) throws Exception {
        JsonNode cfg = sink.config();
        String component = sink.component();
        route = route.process(exchange -> { count(sink.id()); sample(sink.id(), exchange); });
        if (dryRun) return route;
        
        return switch (component) {
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> {
                long sourceId = cfg.path("sourceId").asLong();
                DataSource ds = dataSources.get(sourceId);
                if (ds == null) {
                    throw new IllegalArgumentException("数据源不存在：" + sourceId);
                }
                
                // 注册 DataSource
                String dsRef = "dataSource_" + sourceId + "_sink";
                getContext().getRegistry().bind(dsRef, ds);
                
                String table = cfg.path("table").asText();
                
                // 使用 camel-sql 批量写入
                // 动态构建列名和参数，使用 batch=true 实现批量插入
                yield route
                    // 聚合为批次（每 10 行一批，适应小数据量）
                    .aggregate(constant(true), new BatchAggregationStrategy())
                        .completionSize(10)
                        .completionTimeout(2000)
                        .forceCompletionOnStop()
                    // 动态构建 SQL
                    .process(exchange -> {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> rows = exchange.getIn().getBody(List.class);
                        if (rows != null && !rows.isEmpty()) {
                            log.info("Sink: 准备写入 {} 行到表 {}", rows.size(), table);
                            // 使用第一行的列名
                            List<String> columns = new ArrayList<>(rows.get(0).keySet());
                            String columnList = String.join(",", columns);
                            String paramList = columns.stream()
                                .map(col -> ":#" + "${body['" + col + "']}")
                                .reduce((a, b) -> a + "," + b)
                                .orElse("");
                            String sql = "INSERT INTO " + table + " (" + columnList + ") VALUES (" + paramList + ")";
                            exchange.getIn().setHeader("CamelSqlQuery", sql);
                            exchange.getIn().setBody(rows);
                        } else {
                            log.info("Sink: 没有数据需要写入");
                        }
                    })
                    // 使用 camel-sql 批量写入
                    .to("sql:dummy?dataSource=#" + dsRef + "&batch=true")
                    .log("Sink: 批量写入完成：${body.size} 行");
            }
            default -> throw new IllegalArgumentException("不支持的 Sink 组件：" + component);
        };
    }
    
    private String buildSourceSql(JsonNode cfg) {
        String readMode = cfg.path("readMode").asText("TABLE");
        if ("TABLE".equals(readMode)) {
            return "SELECT * FROM " + cfg.path("table").asText();
        }
        return cfg.path("sql").asText();
    }
    
    private boolean evaluateFilter(String expression, Map<String, Object> row) {
        try {
            if (expression.contains(">=")) {
                String[] parts = expression.split(">=");
                String field = parts[0].trim();
                double threshold = Double.parseDouble(parts[1].trim());
                Object value = row.get(field.toLowerCase());
                if (value instanceof Number n) return n.doubleValue() >= threshold;
                if (value instanceof java.math.BigDecimal bd) return bd.doubleValue() >= threshold;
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
