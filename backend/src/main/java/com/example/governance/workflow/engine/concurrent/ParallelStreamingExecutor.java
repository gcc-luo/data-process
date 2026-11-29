package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.ExecutionContext;
import com.example.governance.workflow.engine.ExecutionResult;
import com.example.governance.workflow.engine.TaskExecutor;
import com.example.governance.workflow.engine.camel.JdbcBatchWriter;
import com.example.governance.workflow.engine.camel.JdbcStreamingReader;
import com.example.governance.workflow.engine.camel.RowBatch;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 并发流式执行引擎：支持分片并发读取和多线程写入。
 * 
 * <p>特点：
 * <ul>
 *   <li>按主键范围分片，多线程并行读取</li>
 *   <li>读写流水线重叠（生产者-消费者模式）</li>
 *   <li>有界队列背压控制</li>
 * </ul>
 */
public final class ParallelStreamingExecutor implements TaskExecutor {
    
    public static final String ENGINE_ID = "PARALLEL_STREAMING";
    public static final int DEFAULT_BATCH_SIZE = 2000;
    public static final int DEFAULT_FETCH_SIZE = 5000;
    public static final int DEFAULT_PARALLELISM = 4;
    public static final int DEFAULT_QUEUE_CAPACITY = 8;
    
    private final int batchSize;
    private final int fetchSize;
    private final int parallelism;
    private final int queueCapacity;
    
    public ParallelStreamingExecutor() {
        this(DEFAULT_BATCH_SIZE, DEFAULT_FETCH_SIZE, DEFAULT_PARALLELISM, DEFAULT_QUEUE_CAPACITY);
    }
    
    public ParallelStreamingExecutor(int batchSize, int fetchSize, int parallelism, int queueCapacity) {
        this.batchSize = batchSize;
        this.fetchSize = fetchSize;
        this.parallelism = Math.max(1, parallelism);
        this.queueCapacity = Math.max(1, queueCapacity);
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
        return hasSplitConfiguration(definition);
    }
    
    @Override
    public ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception {
        long startTime = System.currentTimeMillis();
        var states = new ArrayList<ExecutionResult.NodeState>();
        
        var chain = analyzeChain(definition);
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("并发引擎需要完整的 source -> sink 链路");
        }
        
        try {
            executeParallel(chain, definition, context, states, startTime);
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
        return 100000;
    }
    
    private boolean hasSplitConfiguration(OrchDefinition definition) {
        for (var node : definition.nodes) {
            var comp = OrchComponents.find(node.component());
            if (comp.isPresent() && "SOURCE".equals(comp.get().category())) {
                JsonNode cfg = node.config();
                return cfg.has("splitPk") && !cfg.path("splitPk").asText().isBlank();
            }
        }
        return false;
    }
    
    private void executeParallel(Chain chain, OrchDefinition definition,
                                  ExecutionContext context,
                                  List<ExecutionResult.NodeState> states,
                                  long startTime) throws Exception {
        var provider = context.dataSourceProvider();
        var cancel = context.cancel();
        
        JsonNode sourceCfg = chain.source.config();
        long sourceId = sourceCfg.path("sourceId").asLong();
        String baseSql = buildSourceSql(sourceCfg);
        String splitPk = sourceCfg.path("splitPk").asText("id");
        String sourceTable = sourceCfg.path("table").asText("");
        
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
        
        // 1. 分片
        var splitter = new RangeSplitter(provider.get(sourceId), sourceTable, splitPk, parallelism);
        List<RangeSplitter.Split> splits = splitter.split();
        
        // 2. 创建有界队列
        var queue = new BatchQueue(queueCapacity);
        
        // 3. 统计
        AtomicLong totalRead = new AtomicLong(0);
        AtomicLong totalWritten = new AtomicLong(0);
        
        // 4. 启动写入线程（消费者）
        ExecutorService writerPool = Executors.newFixedThreadPool(1);
        Future<?> writerFuture = writerPool.submit(() -> {
            try (var writer = new JdbcBatchWriter(
                    provider.get(targetId), table, writeMode, keys, batchSize, cancel)) {
                
                RowBatch firstBatch = queue.take();
                if (firstBatch == null) return;
                
                List<String> columns = firstBatch.columns();
                List<String> transformedColumns = applyTransformColumns(chain.transforms, columns);
                writer.open(transformedColumns);
                
                RowBatch transformed = applyTransforms(chain.transforms, firstBatch);
                writer.writeBatch(transformed);
                totalWritten.addAndGet(transformed.size());
                
                RowBatch batch;
                while ((batch = queue.take()) != null) {
                    if (cancel.isCancelled()) break;
                    transformed = applyTransforms(chain.transforms, batch);
                    writer.writeBatch(transformed);
                    totalWritten.addAndGet(transformed.size());
                }
                
                writer.commit();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        
        // 5. 启动读取线程池（生产者）
        ExecutorService readerPool = Executors.newFixedThreadPool(Math.min(splits.size(), parallelism));
        List<Future<?>> readerFutures = new ArrayList<>();
        
        for (int i = 0; i < splits.size(); i++) {
            final RangeSplitter.Split split = splits.get(i);
            
            readerFutures.add(readerPool.submit(() -> {
                try {
                    String sql = split.applyTo(baseSql);
                    try (var reader = new JdbcStreamingReader(
                            provider.get(sourceId), sql, 
                            java.util.Arrays.asList(split.params()),
                            fetchSize, cancel)) {
                        
                        reader.open();
                        reader.readBatches(batchSize, batch -> {
                            try {
                                totalRead.addAndGet(batch.size());
                                RowBatch toSend = batch;
                                
                                while (!queue.put(toSend)) {
                                    if (cancel.isCancelled() || queue.isClosed()) break;
                                }
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        });
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }));
        }
        
        // 6. 等待所有读取完成
        for (var future : readerFutures) {
            future.get();
        }
        readerPool.shutdown();
        
        // 7. 关闭队列
        queue.close();
        
        // 8. 等待写入完成
        writerFuture.get();
        writerPool.shutdown();
        
        // 9. 记录结果
        long duration = System.currentTimeMillis() - startTime;
        if (context.nodeSink() != null) {
            context.nodeSink().success(chain.source.id(), 1, 0, totalRead.get(), duration / 3);
            for (var t : chain.transforms) {
                context.nodeSink().success(t.id(), 1, totalRead.get(), totalRead.get(), duration / 3);
            }
            context.nodeSink().success(chain.sink.id(), 1, totalRead.get(), totalWritten.get(), duration / 3);
        }
        
        states.add(new ExecutionResult.NodeState(chain.source.id(), "SUCCEEDED", 0, totalRead.get(), duration / 3, 1, null));
        for (var t : chain.transforms) {
            states.add(new ExecutionResult.NodeState(t.id(), "SUCCEEDED", totalRead.get(), totalRead.get(), duration / 3, 1, null));
        }
        states.add(new ExecutionResult.NodeState(chain.sink.id(), "SUCCEEDED", totalRead.get(), totalWritten.get(), duration / 3, 1, null));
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
                if (!withCalc.contains(field)) withCalc.add(field);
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
            if (Boolean.TRUE.equals(expr.eval(row))) filtered.add(row);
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
                newRow.put(m.path("to").asText().toLowerCase(), row.get(m.path("from").asText().toLowerCase()));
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
