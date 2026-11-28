package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.camel.JdbcBatchWriter;
import com.example.governance.workflow.engine.camel.JdbcStreamingReader;
import com.example.governance.workflow.engine.camel.RowBatch;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 流式执行引擎：使用流式处理模式，适合大数据量同步。
 * 
 * <p>特点：
 * <ul>
 *   <li>数据以批次形式在节点间流转，内存占用恒定</li>
 *   <li>支持 JDBC 流式读取（fetchSize 控制）</li>
 *   <li>支持 JDBC 批量写入（batch insert）</li>
 *   <li>适合大数据量同步场景（百万级）</li>
 * </ul>
 * 
 * <p>当前支持的组件链路：
 * <pre>
 * source.jdbc -> [transform.filter|mask|calc|field-map] -> sink.jdbc
 * </pre>
 */
public final class StreamingExecutor implements TaskExecutor {
    
    public static final String ENGINE_ID = "STREAMING";
    public static final int DEFAULT_BATCH_SIZE = 2000;
    public static final int DEFAULT_FETCH_SIZE = 5000;
    
    private final int batchSize;
    private final int fetchSize;
    
    public StreamingExecutor() {
        this(DEFAULT_BATCH_SIZE, DEFAULT_FETCH_SIZE);
    }
    
    public StreamingExecutor(int batchSize, int fetchSize) {
        this.batchSize = batchSize;
        this.fetchSize = fetchSize;
    }
    
    @Override
    public String engineId() {
        return ENGINE_ID;
    }
    
    @Override
    public boolean canExecute(OrchDefinition definition) {
        for (var node : definition.nodes) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty() || !OrchComponents.supportsStreaming(component.get())) {
                return false;
            }
        }
        return true;
    }
    
    @Override
    public ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception {
        long startTime = System.currentTimeMillis();
        var states = new ArrayList<ExecutionResult.NodeState>();
        
        var chain = analyzeChain(definition);
        
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("流式引擎需要完整的 source -> sink 链路");
        }
        
        try {
            executeStreamingChain(chain, definition, context, states, startTime);
        } catch (Exception e) {
            for (var node : definition.nodes) {
                states.add(new ExecutionResult.NodeState(
                    node.id(), "FAILED", 0, 0, 0, 0, e.getMessage()
                ));
            }
            throw e;
        }
        
        return new ExecutionResult(states, Map.of());
    }
    
    @Override
    public long maxCapacity() {
        return Long.MAX_VALUE;
    }
    
    @Override
    public long recommendedThreshold() {
        return 50000;
    }
    
    private void executeStreamingChain(Chain chain, OrchDefinition definition, 
                                       ExecutionContext context, 
                                       List<ExecutionResult.NodeState> states,
                                       long startTime) throws Exception {
        var provider = context.dataSourceProvider();
        var cancel = context.cancel();
        
        JsonNode sourceCfg = chain.source.config();
        long sourceId = sourceCfg.path("sourceId").asLong();
        String sql = buildSourceSql(sourceCfg);
        
        JsonNode sinkCfg = chain.sink.config();
        long targetId = sinkCfg.path("sourceId").asLong();
        String table = sinkCfg.path("table").asText();
        String writeMode = sinkCfg.path("writeMode").asText("APPEND");
        List<String> keys = new ArrayList<>();
        for (JsonNode k : sinkCfg.path("keyColumns")) {
            keys.add(k.asText());
        }
        
        if (context.nodeSink() != null) {
            context.nodeSink().start(chain.source.id(), 1);
            for (var t : chain.transforms) {
                context.nodeSink().start(t.id(), 1);
            }
            context.nodeSink().start(chain.sink.id(), 1);
        }
        
        long totalRead = 0;
        long totalWritten = 0;
        
        try (var reader = new JdbcStreamingReader(
                provider.get(sourceId), sql, List.of(), fetchSize, cancel);
             var writer = new JdbcBatchWriter(
                provider.get(targetId), table, writeMode, keys, batchSize, cancel)) {
            
            reader.open();
            List<String> columns = reader.getColumns();
            List<String> transformedColumns = applyTransformColumns(chain.transforms, columns);
            writer.open(transformedColumns);
            
            totalRead = reader.readBatches(batchSize, batch -> {
                try {
                    RowBatch transformed = applyTransforms(chain.transforms, batch);
                    writer.writeBatch(transformed);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            
            writer.commit();
            totalWritten = writer.getWrittenCount();
            
        } catch (Exception e) {
            if (context.nodeSink() != null) {
                context.nodeSink().failure(chain.sink.id(), 1, e.getMessage(), 0);
            }
            throw e;
        }
        
        long duration = System.currentTimeMillis() - startTime;
        if (context.nodeSink() != null) {
            context.nodeSink().success(chain.source.id(), 1, 0, totalRead, duration / 3);
            for (var t : chain.transforms) {
                context.nodeSink().success(t.id(), 1, totalRead, totalRead, duration / 3);
            }
            context.nodeSink().success(chain.sink.id(), 1, totalRead, totalWritten, duration / 3);
        }
        
        states.add(new ExecutionResult.NodeState(chain.source.id(), "SUCCEEDED", 0, totalRead, duration / 3, 1, null));
        for (var t : chain.transforms) {
            states.add(new ExecutionResult.NodeState(t.id(), "SUCCEEDED", totalRead, totalRead, duration / 3, 1, null));
        }
        states.add(new ExecutionResult.NodeState(chain.sink.id(), "SUCCEEDED", totalRead, totalWritten, duration / 3, 1, null));
    }
    
    private String buildSourceSql(JsonNode cfg) {
        String readMode = cfg.path("readMode").asText("TABLE");
        if ("TABLE".equals(readMode)) {
            return "SELECT * FROM " + cfg.path("table").asText();
        }
        return cfg.path("sql").asText();
    }
    
    private List<String> applyTransformColumns(List<OrchDefinition.Node> transforms, List<String> columns) {
        List<String> result = new ArrayList<>(columns);
        for (var t : transforms) {
            result = applyTransformColumns(t, result);
        }
        return result;
    }
    
    private List<String> applyTransformColumns(OrchDefinition.Node transform, List<String> columns) {
        String type = OrchComponents.find(transform.component()).get().type();
        JsonNode cfg = transform.config();
        
        return switch (type) {
            case "transform.field-map" -> {
                var mapped = new ArrayList<String>();
                for (JsonNode m : cfg.path("mappings")) {
                    mapped.add(m.path("to").asText().toLowerCase());
                }
                yield mapped;
            }
            case "transform.calc" -> {
                var withCalc = new ArrayList<>(columns);
                String field = cfg.path("field").asText().toLowerCase();
                if (!withCalc.contains(field)) {
                    withCalc.add(field);
                }
                yield withCalc;
            }
            default -> columns;
        };
    }
    
    private RowBatch applyTransforms(List<OrchDefinition.Node> transforms, RowBatch batch) {
        RowBatch result = batch;
        for (var t : transforms) {
            result = applyTransform(t, result);
        }
        return result;
    }
    
    private RowBatch applyTransform(OrchDefinition.Node transform, RowBatch batch) {
        String type = OrchComponents.find(transform.component()).get().type();
        JsonNode cfg = transform.config();
        
        return switch (type) {
            case "transform.filter" -> applyFilter(cfg, batch);
            case "transform.mask" -> applyMask(cfg, batch);
            case "transform.calc" -> applyCalc(cfg, batch);
            case "transform.field-map" -> applyFieldMap(cfg, batch);
            default -> batch;
        };
    }
    
    private RowBatch applyFilter(JsonNode cfg, RowBatch batch) {
        var expr = FlowExpression.parse(cfg.path("expression").asText());
        var filtered = new ArrayList<Map<String, Object>>();
        for (var row : batch.rows()) {
            if (Boolean.TRUE.equals(expr.eval(row))) {
                filtered.add(row);
            }
        }
        return new RowBatch(batch.columns(), filtered, batch.batchIndex(), batch.lastBatch());
    }
    
    private RowBatch applyMask(JsonNode cfg, RowBatch batch) {
        String field = cfg.path("field").asText().toLowerCase();
        var masked = new ArrayList<Map<String, Object>>();
        for (var row : batch.rows()) {
            var newRow = new java.util.LinkedHashMap<>(row);
            newRow.put(field, "****");
            masked.add(newRow);
        }
        return new RowBatch(batch.columns(), masked, batch.batchIndex(), batch.lastBatch());
    }
    
    private RowBatch applyCalc(JsonNode cfg, RowBatch batch) {
        String field = cfg.path("field").asText().toLowerCase();
        var expr = FlowExpression.parse(cfg.path("expression").asText());
        var calculated = new ArrayList<Map<String, Object>>();
        for (var row : batch.rows()) {
            var newRow = new java.util.LinkedHashMap<>(row);
            newRow.put(field, expr.eval(row));
            calculated.add(newRow);
        }
        var newCols = new ArrayList<>(batch.columns());
        if (!newCols.contains(field)) newCols.add(field);
        return new RowBatch(newCols, calculated, batch.batchIndex(), batch.lastBatch());
    }
    
    private RowBatch applyFieldMap(JsonNode cfg, RowBatch batch) {
        var mapped = new ArrayList<Map<String, Object>>();
        var newCols = new ArrayList<String>();
        
        for (JsonNode m : cfg.path("mappings")) {
            newCols.add(m.path("to").asText().toLowerCase());
        }
        
        for (var row : batch.rows()) {
            var newRow = new java.util.LinkedHashMap<String, Object>();
            for (JsonNode m : cfg.path("mappings")) {
                String from = m.path("from").asText().toLowerCase();
                String to = m.path("to").asText().toLowerCase();
                newRow.put(to, row.get(from));
            }
            mapped.add(newRow);
        }
        
        return new RowBatch(newCols, mapped, batch.batchIndex(), batch.lastBatch());
    }
    
    private Chain analyzeChain(OrchDefinition definition) {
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
