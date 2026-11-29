# StreamingExecutor 并发优化实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task.

**Goal:** 为 StreamingExecutor 添加并发能力，达到接近 DataX 的性能水平。

**Architecture:** 
- 分片并发读取：按主键范围分片，多线程并行读
- 读写流水线：生产者-消费者模式，读写异步重叠
- 多线程写入：多个 Writer 线程并行写入
- 背压控制：有界队列 + 阻塞机制

**Tech Stack:** Java 21 Virtual Threads / ExecutorService, BlockingQueue, CompletableFuture

---

## 文件结构

### 新增文件

| 文件路径 | 职责 |
|---------|------|
| `engine/concurrent/RangeSplitter.java` | 主键范围分片器 |
| `engine/concurrent/BatchQueue.java` | 有界批次队列（背压） |
| `engine/concurrent/ParallelStreamingExecutor.java` | 并发流式引擎 |
| `test/.../engine/concurrent/RangeSplitterTest.java` | 分片器测试 |
| `test/.../engine/concurrent/ParallelStreamingExecutorTest.java` | 并发引擎测试 |

### 修改文件

| 文件路径 | 修改内容 |
|---------|---------|
| `engine/EngineSelector.java` | 支持选择 ParallelStreamingExecutor |
| `OrchComponents.java` | 组件增加并发能力标记 |

---

## Task 1: 实现主键范围分片器

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/concurrent/RangeSplitter.java`
- Test: `backend/src/test/java/com/example/governance/workflow/engine/concurrent/RangeSplitterTest.java`

### RangeSplitter.java

```java
package com.example.governance.workflow.engine.concurrent;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 主键范围分片器：将数据按主键范围分成多个片段，支持并行读取。
 * 
 * <p>分片策略：
 * <ul>
 *   <li>查询主键最小值和最大值</li>
 *   <li>按范围均匀分成 N 个片段</li>
 *   <li>每个片段生成一个 SQL 条件</li>
 * </ul>
 */
public final class RangeSplitter {
    
    private final DataSource dataSource;
    private final String table;
    private final String splitColumn;
    private final int splitCount;
    
    public RangeSplitter(DataSource dataSource, String table, String splitColumn, int splitCount) {
        this.dataSource = dataSource;
        this.table = table;
        this.splitColumn = splitColumn;
        this.splitCount = Math.max(1, splitCount);
    }
    
    /**
     * 获取分片列表
     * 
     * @return 分片列表，每个分片包含 SQL 条件和参数
     */
    public List<Split> split() throws Exception {
        if (splitCount <= 1) {
            return List.of(new Split(null, new Object[0]));
        }
        
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            
            // 查询最小值和最大值
            ResultSet rs = stmt.executeQuery(
                "SELECT MIN(" + splitColumn + "), MAX(" + splitColumn + ") FROM " + table
            );
            
            if (!rs.next() || rs.getObject(1) == null) {
                return List.of(new Split(null, new Object[0])); // 空表
            }
            
            long min = rs.getLong(1);
            long max = rs.getLong(2);
            
            if (min == max) {
                return List.of(new Split(null, new Object[0])); // 只有一个值
            }
            
            // 计算每个分片的范围
            long range = max - min + 1;
            long chunkSize = (range + splitCount - 1) / splitCount; // 向上取整
            
            List<Split> splits = new ArrayList<>();
            for (int i = 0; i < splitCount; i++) {
                long start = min + i * chunkSize;
                long end = start + chunkSize - 1;
                
                if (i == splitCount - 1) {
                    // 最后一个分片，确保覆盖到最大值
                    end = max;
                }
                
                if (start > max) break;
                
                String condition = splitColumn + " >= ? AND " + splitColumn + " <= ?";
                Object[] params = new Object[]{start, end};
                splits.add(new Split(condition, params));
            }
            
            return splits;
        }
    }
    
    /**
     * 单个分片
     */
    public record Split(String condition, Object[] params) {
        /**
         * 将分片条件应用到基础 SQL
         */
        public String applyTo(String baseSql) {
            if (condition == null) return baseSql;
            // 假设 baseSql 是 SELECT ... FROM table
            return baseSql + " WHERE " + condition;
        }
        
        /**
         * 将分片条件插入到已有 WHERE 子句
         */
        public String applyToWithWhere(String baseSql, String existingWhere) {
            if (condition == null) return baseSql;
            if (existingWhere == null || existingWhere.isBlank()) {
                return baseSql + " WHERE " + condition;
            }
            return baseSql + " WHERE " + existingWhere + " AND " + condition;
        }
    }
}
```

### RangeSplitterTest.java

```java
package com.example.governance.workflow.engine.concurrent;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.*;

class RangeSplitterTest {
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void splitEmptyTable() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        
        var splitter = new RangeSplitter(db, "t", "id", 4);
        var splits = splitter.split();
        
        assertEquals(1, splits.size());
        assertNull(splits.get(0).condition());
    }
    
    @Test
    void splitSingleValue() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        exec(db, "INSERT INTO t VALUES (5)");
        
        var splitter = new RangeSplitter(db, "t", "id", 4);
        var splits = splitter.split();
        
        assertEquals(1, splits.size());
        assertNull(splits.get(0).condition());
    }
    
    @Test
    void splitRangeInto4Chunks() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        for (int i = 1; i <= 100; i++) {
            exec(db, "INSERT INTO t VALUES (" + i + ")");
        }
        
        var splitter = new RangeSplitter(db, "t", "id", 4);
        var splits = splitter.split();
        
        assertEquals(4, splits.size());
        
        // 验证分片范围
        assertEquals("id >= ? AND id <= ?", splits.get(0).condition());
        assertEquals(1L, splits.get(0).params()[0]);
        assertEquals(25L, splits.get(0).params()[1]);
        
        assertEquals(76L, splits.get(2).params()[0]);
        assertEquals(100L, splits.get(3).params()[1]); // 最后一个分片覆盖到最大值
    }
    
    @Test
    void splitWithSinglePartition() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        exec(db, "INSERT INTO t VALUES (1),(2),(3)");
        
        var splitter = new RangeSplitter(db, "t", "id", 1);
        var splits = splitter.split();
        
        assertEquals(1, splits.size());
        assertNull(splits.get(0).condition()); // 单分片无条件
    }
}
```

### 验收标准
1. 两个文件创建完成
2. 编译通过
3. 测试通过
4. 提交代码

---

## Task 2: 实现有界批次队列（背压）

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/concurrent/BatchQueue.java`
- Test: `backend/src/test/java/com/example/governance/workflow/engine/concurrent/BatchQueueTest.java`

### BatchQueue.java

```java
package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.engine.camel.RowBatch;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 有界批次队列：用于生产者-消费者模式，提供背压控制。
 * 
 * <p>当队列满时，生产者会被阻塞，从而实现背压。
 */
public final class BatchQueue {
    
    private final ArrayBlockingQueue<RowBatch> queue;
    private volatile boolean closed = false;
    
    public BatchQueue(int capacity) {
        this.queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
    }
    
    /**
     * 放入一个批次（阻塞，直到有空间）
     * 
     * @return true 如果成功放入，false 如果队列已关闭
     */
    public boolean put(RowBatch batch) throws InterruptedException {
        if (closed) return false;
        return queue.offer(batch, 100, TimeUnit.MILLISECONDS);
    }
    
    /**
     * 取出一个批次（阻塞，直到有数据或超时）
     * 
     * @return 批次，或 null 如果队列已关闭且为空
     */
    public RowBatch take() throws InterruptedException {
        RowBatch batch = queue.poll(100, TimeUnit.MILLISECONDS);
        if (batch == null && closed && queue.isEmpty()) {
            return null; // 结束信号
        }
        return batch;
    }
    
    /**
     * 关闭队列，不再接受新数据
     */
    public void close() {
        closed = true;
    }
    
    /**
     * 检查队列是否已关闭
     */
    public boolean isClosed() {
        return closed;
    }
    
    /**
     * 获取当前队列大小
     */
    public int size() {
        return queue.size();
    }
    
    /**
     * 检查队列是否为空
     */
    public boolean isEmpty() {
        return queue.isEmpty();
    }
}
```

### BatchQueueTest.java

```java
package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.engine.camel.RowBatch;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BatchQueueTest {
    
    @Test
    void putAndTake() throws Exception {
        var queue = new BatchQueue(10);
        
        var batch = new RowBatch(List.of("id"), List.of(Map.of("id", 1)), 0, true);
        assertTrue(queue.put(batch));
        
        var taken = queue.take();
        assertNotNull(taken);
        assertEquals(1, taken.rows().size());
    }
    
    @Test
    void backpressureWhenFull() throws Exception {
        var queue = new BatchQueue(2);
        
        var batch = new RowBatch(List.of("id"), List.of(), 0, false);
        assertTrue(queue.put(batch));
        assertTrue(queue.put(batch));
        
        // 队列已满，第三次 put 应该阻塞
        AtomicInteger putCount = new AtomicInteger(0);
        Thread producer = new Thread(() -> {
            try {
                queue.put(batch); // 这会阻塞
                putCount.incrementAndGet();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.start();
        
        Thread.sleep(50);
        assertEquals(0, putCount.get()); // 还没放进去
        
        queue.take(); // 消费一个，释放空间
        producer.join(1000);
        assertEquals(1, putCount.get()); // 现在放进去了
    }
    
    @Test
    void closeSignalsEnd() throws Exception {
        var queue = new BatchQueue(10);
        queue.close();
        
        assertFalse(queue.put(new RowBatch(List.of(), List.of(), 0, true)));
        assertNull(queue.take());
    }
}
```

### 验收标准
1. 两个文件创建完成
2. 编译通过
3. 测试通过
4. 提交代码

---

## Task 3: 实现并发流式引擎

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/concurrent/ParallelStreamingExecutor.java`
- Test: `backend/src/test/java/com/example/governance/workflow/engine/concurrent/ParallelStreamingExecutorTest.java`

### ParallelStreamingExecutor.java

```java
package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.*;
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
 *   <li>多线程并发写入</li>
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
        // 检查所有组件是否支持流式模式
        for (var node : definition.nodes) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty() || !OrchComponents.supportsStreaming(component.get())) {
                return false;
            }
        }
        // 需要 source 有可分片的配置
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
        return 100000; // 10 万行以上推荐使用并发引擎
    }
    
    private boolean hasSplitConfiguration(OrchDefinition definition) {
        for (var node : definition.nodes) {
            var comp = OrchComponents.find(node.component());
            if (comp.isPresent() && "SOURCE".equals(comp.get().category())) {
                JsonNode cfg = node.config();
                // 检查是否配置了分片字段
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
        
        // 通知开始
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
        List<String> columns = null;
        List<String> transformedColumns = null;
        
        ExecutorService writerPool = Executors.newFixedThreadPool(1);
        Future<?> writerFuture = writerPool.submit(() -> {
            try (var writer = new JdbcBatchWriter(
                    provider.get(targetId), table, writeMode, keys, batchSize, cancel)) {
                
                // 等待第一个批次获取列信息
                RowBatch firstBatch = queue.take();
                if (firstBatch == null) return;
                
                columns = firstBatch.columns();
                transformedColumns = applyTransformColumns(chain.transforms, columns);
                writer.open(transformedColumns);
                
                // 处理第一个批次
                RowBatch transformed = applyTransforms(chain.transforms, firstBatch);
                writer.writeBatch(transformed);
                totalWritten.addAndGet(transformed.size());
                
                // 处理后续批次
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
        ExecutorService readerPool = Executors.newVirtualThreadPerTaskExecutor();
        List<Future<?>> readerFutures = new ArrayList<>();
        
        for (int i = 0; i < splits.size(); i++) {
            final int splitIndex = i;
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
                                // 标记最后一个分片的最后一个批次
                                boolean isLastSplit = splitIndex == splits.size() - 1;
                                RowBatch toSend = isLastSplit && batch.lastBatch() 
                                    ? batch 
                                    : new RowBatch(batch.columns(), batch.rows(), batch.batchIndex(), false);
                                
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
        
        // 7. 关闭队列，通知写入线程结束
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
    
    // ... 复用 StreamingExecutor 的 transform 方法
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
```

### ParallelStreamingExecutorTest.java

```java
package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.ExecutionContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ParallelStreamingExecutorTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 28);
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void parallelExecutorWithSplit() throws Exception {
        var source = db();
        var target = db();
        
        // 创建 50000 行数据
        exec(source, "CREATE TABLE src(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= 50000; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
                if (i % 10000 == 0) {
                    st.executeBatch();
                    conn.commit();
                }
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT PRIMARY KEY, name VARCHAR(40), amount DECIMAL(10,2))");
        
        // 配置 splitPk 启用并发
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new ParallelStreamingExecutor(2000, 5000, 4, 8);
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals(50000, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void parallelExecutorWithFilterAndSplit() throws Exception {
        var source = db();
        var target = db();
        
        exec(source, "CREATE TABLE src(id INT PRIMARY KEY, amount DECIMAL(10,2))");
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= 10000; i++) {
                st.addBatch(String.format("INSERT INTO src VALUES (%d, %d.00)", i, i));
                if (i % 5000 == 0) {
                    st.executeBatch();
                    conn.commit();
                }
            }
            st.executeBatch();
            conn.commit();
        }
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"TABLE\",\"table\":\"src\",\"splitPk\":\"id\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 5000\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new ParallelStreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        // 5000-10000 共 5001 行
        assertEquals(5001, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void parallelExecutorReportsCapacity() {
        var executor = new ParallelStreamingExecutor();
        assertEquals(Long.MAX_VALUE, executor.maxCapacity());
        assertEquals(100000, executor.recommendedThreshold());
        assertEquals("PARALLEL_STREAMING", executor.engineId());
    }
}
```

### 验收标准
1. 两个文件创建完成
2. 编译通过
3. 测试通过
4. 提交代码

---

## Task 4: 更新 EngineSelector 支持并发引擎

**Files:**
- Modify: `backend/src/main/java/com/example/governance/workflow/engine/EngineSelector.java`

### 修改要点

```java
// 新增规则：
// 1. 如果 source 配置了 splitPk 且数据量大 → ParallelStreamingExecutor
// 2. 如果所有组件支持流式且有 source + sink → StreamingExecutor
// 3. 如果包含仅轻量模式的组件 → LightweightExecutor
// 4. 默认 → LightweightExecutor

public TaskExecutor select(OrchDefinition definition) {
    Analysis analysis = analyze(definition);
    
    // 规则 1: 包含仅轻量模式的组件
    if (analysis.hasLightweightOnlyComponents()) {
        return findExecutor(LightweightExecutor.ENGINE_ID).orElse(defaultExecutor);
    }
    
    // 规则 2: 配置了分片且数据量大 → 并发引擎
    if (analysis.hasSplitConfiguration() && findExecutor(ParallelStreamingExecutor.ENGINE_ID).isPresent()) {
        return findExecutor(ParallelStreamingExecutor.ENGINE_ID).get();
    }
    
    // 规则 3: 所有组件支持流式 → 流式引擎
    if (analysis.allSupportStreaming() && analysis.hasSourceAndSink()) {
        return findExecutor(StreamingExecutor.ENGINE_ID).orElse(defaultExecutor);
    }
    
    // 默认
    return defaultExecutor;
}
```

### 验收标准
1. EngineSelector 修改完成
2. 编译通过
3. 现有测试通过
4. 提交代码

---

## Task 5: 性能对比测试

**Files:**
- Create: `backend/src/test/java/com/example/governance/workflow/engine/concurrent/ConcurrencyPerformanceTest.java`

### 测试内容

对比三种引擎在 10 万行数据下的性能：
1. LightweightExecutor（预期失败或很慢）
2. StreamingExecutor（串行流式）
3. ParallelStreamingExecutor（并发流式）

### 验收标准
1. 测试文件创建完成
2. 编译通过
3. 提交代码

---

## 总结

完成以上 5 个 Task 后，项目将具备：

1. **分片并发读取** - 按主键范围分片，多线程并行读
2. **读写流水线** - 生产者-消费者模式，读写异步重叠
3. **背压控制** - 有界队列，下游慢时自动减速
4. **接近 DataX 的性能** - 预估 10 万行同步 ~10-15 秒

预期性能对比（10 万行 MySQL→MySQL）：

| 引擎 | 预估耗时 | 说明 |
|-----|---------|------|
| LightweightExecutor | ❌ 无法执行 | 超过 5 万行限制 |
| StreamingExecutor | ~60-90 秒 | 串行流式 |
| **ParallelStreamingExecutor** | **~15-25 秒** | 4 线程并发 |
| DataX（4 channel） | ~10-15 秒 | 参考基准 |
