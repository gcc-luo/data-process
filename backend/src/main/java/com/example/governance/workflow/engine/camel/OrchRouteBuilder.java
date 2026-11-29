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
 * 将 OrchDefinition 转换为 Camel Route
 * 
 * <p>转换规则：
 * <ul>
 *   <li>Source 节点 → JdbcStreamingReader（流式读取）</li>
 *   <li>Transform 节点 → Camel Processor（过滤、脱敏等）</li>
 *   <li>Sink 节点 → JdbcBatchWriter（批量写入）</li>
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
            .maximumRedeliveries(0)
            .redeliveryDelay(0)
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
        
        // Source 节点：使用 JdbcStreamingReader 读取数据，生成 List<RowBatch>
        route = applySource(route, chain.source);
        
        // 拆分为单个 RowBatch
        route = route.split(body()).log("处理批次 ${exchangeProperty.CamelSplitIndex}");
        
        // Transform 节点
        for (var transform : chain.transforms) {
            route = applyTransform(route, transform);
        }
        
        // Sink 节点：使用 JdbcBatchWriter 写入数据
        route = applySink(route, chain.sink);
        
        // 完成
        route.log("批次处理完成");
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
                
                final String sql = buildSourceSql(cfg);
                final int fetchSize = Math.max(100, cfg.path("fetchSize").asInt(5000));
                
                yield route.process(exchange -> {
                    try (var reader = new JdbcStreamingReader(ds, sql, List.of(), fetchSize, null)) {
                        reader.open();
                        List<String> columns = reader.getColumns();
                        List<RowBatch> batches = new ArrayList<>();
                        reader.readBatches(2000, batches::add);
                        // 如果没有数据，发送一个空批次
                        if (batches.isEmpty()) {
                            batches.add(RowBatch.empty(columns, 0));
                        }
                        exchange.getIn().setBody(batches);
                    }
                }).log("读取完成，共 ${body.size} 个批次");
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
                yield route.process(exchange -> {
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
                
                final String table = cfg.path("table").asText();
                final String writeMode = cfg.path("writeMode").asText("APPEND");
                final int batchSize = Math.max(100, cfg.path("batchSize").asInt(2000));
                
                // 收集 keyColumns（UPSERT 模式需要）
                final List<String> keyColumns = new ArrayList<>();
                JsonNode keys = cfg.path("keyColumns");
                if (keys.isArray()) {
                    for (JsonNode k : keys) keyColumns.add(k.asText());
                }
                
                yield route.process(exchange -> {
                    RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                    if (batch == null || batch.rows().isEmpty()) return;
                    
                    try (var writer = new JdbcBatchWriter(ds, table, writeMode, keyColumns, batchSize, null)) {
                        writer.open(batch.columns());
                        writer.writeBatch(batch);
                        writer.commit();
                    }
                }).log("写入完成");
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
    
    private boolean evaluateFilter(String expression, Map<String, Object> row) {
        try {
            if (expression.contains(">=")) {
                String[] parts = expression.split(">=");
                String field = parts[0].trim();
                double threshold = Double.parseDouble(parts[1].trim());
                Object value = row.get(field.toLowerCase());
                if (value instanceof Number n) return n.doubleValue() >= threshold;
                if (value instanceof java.math.BigDecimal bd) return bd.doubleValue() >= threshold;
            } else if (expression.contains("<=")) {
                String[] parts = expression.split("<=");
                String field = parts[0].trim();
                double threshold = Double.parseDouble(parts[1].trim());
                Object value = row.get(field.toLowerCase());
                if (value instanceof Number n) return n.doubleValue() <= threshold;
                if (value instanceof java.math.BigDecimal bd) return bd.doubleValue() <= threshold;
            } else if (expression.contains(">")) {
                String[] parts = expression.split(">");
                String field = parts[0].trim();
                double threshold = Double.parseDouble(parts[1].trim());
                Object value = row.get(field.toLowerCase());
                if (value instanceof Number n) return n.doubleValue() > threshold;
                if (value instanceof java.math.BigDecimal bd) return bd.doubleValue() > threshold;
            } else if (expression.contains("<")) {
                String[] parts = expression.split("<");
                String field = parts[0].trim();
                double threshold = Double.parseDouble(parts[1].trim());
                Object value = row.get(field.toLowerCase());
                if (value instanceof Number n) return n.doubleValue() < threshold;
                if (value instanceof java.math.BigDecimal bd) return bd.doubleValue() < threshold;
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
