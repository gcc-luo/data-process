package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.JsonNode;

import org.apache.camel.Exchange;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.ProcessorDefinition;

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
            route = applyTransform(route, transform);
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
                    .to("sql:" + sql + "?dataSource=#" + dsRef + "&outputType=StreamList")
                    // 流式拆分：每行一个 Exchange，内存恒定
                    .split(body()).streaming()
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
     * Sink 节点：JDBC 写入（在 Camel Processor 中）
     */
    private ProcessorDefinition<?> applySink(ProcessorDefinition<?> route, OrchDefinition.Node sink) throws Exception {
        JsonNode cfg = sink.config();
        String component = sink.component();
        
        return switch (component) {
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> {
                long sourceId = cfg.path("sourceId").asLong();
                DataSource ds = dataSources.get(sourceId);
                if (ds == null) {
                    throw new IllegalArgumentException("数据源不存在：" + sourceId);
                }
                
                String table = cfg.path("table").asText();
                
                // 使用 Camel process EIP 进行 JDBC 写入
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        List<String> columns = new ArrayList<>(row.keySet());
                        String columnList = String.join(",", columns);
                        String placeholders = String.join(",", Collections.nCopies(columns.size(), "?"));
                        String insertSql = "INSERT INTO " + table + " (" + columnList + ") VALUES (" + placeholders + ")";
                        
                        try (var conn = ds.getConnection();
                             var stmt = conn.prepareStatement(insertSql)) {
                            for (int i = 0; i < columns.size(); i++) {
                                stmt.setObject(i + 1, row.get(columns.get(i)));
                            }
                            stmt.executeUpdate();
                        }
                    }
                });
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
}
