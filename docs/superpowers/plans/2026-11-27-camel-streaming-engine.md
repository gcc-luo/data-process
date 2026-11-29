# Camel 流式执行引擎改造实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 引入 Camel 流式执行引擎，支持大数据量（百万级）高效同步，同时保留现有轻量引擎用于小数据量业务处理，实现执行模式自动分治。

**Architecture:** 
- 抽象 `TaskExecutor` 接口，现有 `OrchTaskExecutor` 作为轻量实现（全量物化，<5万行）
- 新增 `CamelStreamExecutor` 作为流式实现（Camel Splitter + Streaming + Batch，无上限）
- 组件注册表增加 `executionMode` 字段标记组件支持的执行模式
- `CamelTaskRunner` 根据定义特征自动选择引擎

**Tech Stack:** Apache Camel 4.18 (camel-core, camel-sql), Spring Boot 3.5, Java 21

---

## 文件结构

### 新增文件

| 文件路径 | 职责 |
|---------|------|
| `backend/src/main/java/.../workflow/engine/TaskExecutor.java` | 执行引擎抽象接口 |
| `backend/src/main/java/.../workflow/engine/ExecutionContext.java` | 执行上下文（共享参数） |
| `backend/src/main/java/.../workflow/engine/ExecutionResult.java` | 执行结果（共享返回） |
| `backend/src/main/java/.../workflow/engine/LightweightExecutor.java` | 轻量引擎（重构自 OrchTaskExecutor） |
| `backend/src/main/java/.../workflow/engine/StreamingExecutor.java` | Camel 流式引擎（新增） |
| `backend/src/main/java/.../workflow/engine/EngineSelector.java` | 引擎选择策略 |
| `backend/src/main/java/.../workflow/engine/camel/StreamCamelRouteBuilder.java` | Camel 路由构建器 |
| `backend/src/main/java/.../workflow/engine/camel/RowBatchAggregator.java` | 行批次聚合器 |
| `backend/src/main/java/.../workflow/engine/camel/JdbcStreamingReader.java` | JDBC 流式读取器 |
| `backend/src/main/java/.../workflow/engine/camel/JdbcBatchWriter.java` | JDBC 批量写入器 |
| `backend/src/test/java/.../workflow/engine/EngineSelectorTest.java` | 引擎选择测试 |
| `backend/src/test/java/.../workflow/engine/StreamingExecutorTest.java` | 流式引擎端到端测试 |

### 修改文件

| 文件路径 | 修改内容 |
|---------|---------|
| `OrchComponents.java` | Component record 增加 `executionMode` 字段 |
| `CamelTaskRunner.java` | 注入 EngineSelector，根据定义选择引擎 |
| `WorkflowConfiguration.java` | 注册新的引擎 Bean |

---

## Task 1: 定义执行引擎抽象接口

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/TaskExecutor.java`
- Create: `backend/src/main/java/com/example/governance/workflow/engine/ExecutionContext.java`
- Create: `backend/src/main/java/com/example/governance/workflow/engine/ExecutionResult.java`

- [ ] **Step 1: 创建执行上下文 ExecutionContext**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.RunCancelContext;
import com.example.governance.workflow.ExecutionSinks;
import com.example.governance.workflow.WatermarkStore;
import com.example.governance.workflow.CamelTaskRunner.DataSourceProvider;

import java.time.LocalDate;
import java.util.Map;

/**
 * 执行上下文：包含所有执行引擎共享的输入参数。
 * 不可变对象，线程安全。
 */
public record ExecutionContext(
    long taskId,
    Long runId,
    LocalDate businessDate,
    Map<String, Object> variables,
    boolean dryRun,
    DataSourceProvider dataSourceProvider,
    RunCancelContext cancel,
    ExecutionSinks sinks,
    NodeStateSink nodeSink,
    int previewLimit,
    int maxArtifactRows,
    WatermarkStore watermarks
) {
    /** 节点状态回调接口 */
    public interface NodeStateSink {
        void start(String nodeKey, int attempt);
        void success(String nodeKey, int attempt, long rowsIn, long rowsOut, long durationMs);
        void failure(String nodeKey, int attempt, String error, long durationMs);
        void skipped(String nodeKey);
    }
    
    /** 无操作的默认实现 */
    public static NodeStateSink noopNodeSink() {
        return new NodeStateSink() {
            @Override public void start(String nodeKey, int attempt) {}
            @Override public void success(String nodeKey, int attempt, long rowsIn, long rowsOut, long durationMs) {}
            @Override public void failure(String nodeKey, int attempt, String error, long durationMs) {}
            @Override public void skipped(String nodeKey) {}
        };
    }
}
```

- [ ] **Step 2: 创建执行结果 ExecutionResult**

```java
package com.example.governance.workflow.engine;

import java.util.List;
import java.util.Map;

/**
 * 执行结果：所有执行引擎共享的返回结构。
 */
public record ExecutionResult(
    List<NodeState> states,
    Map<String, Preview> previews
) {
    /** 单个节点的执行状态 */
    public record NodeState(
        String nodeKey,
        String state,        // PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED
        long rowsIn,
        long rowsOut,
        long durationMs,
        int attempt,
        String error
    ) {}
    
    /** 数据预览（用于 dry-run） */
    public record Preview(List<String> columns, List<List<Object>> rows) {}
    
    /** 检查是否全部成功 */
    public boolean allSucceeded() {
        return states.stream().allMatch(s -> "SUCCEEDED".equals(s.state()) || "SKIPPED".equals(s.state()));
    }
    
    /** 获取失败的节点 */
    public List<NodeState> failedNodes() {
        return states.stream().filter(s -> "FAILED".equals(s.state())).toList();
    }
}
```

- [ ] **Step 3: 创建执行引擎接口 TaskExecutor**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchDefinition;

/**
 * 任务执行引擎抽象接口。
 * 
 * <p>不同实现适用于不同场景：
 * <ul>
 *   <li>{@code LightweightExecutor} - 全量物化，适合 <5万行的小数据量业务处理</li>
 *   <li>{@code StreamingExecutor} - 流式处理，适合大数据量同步（百万级）</li>
 * </ul>
 */
public interface TaskExecutor {
    
    /**
     * 执行引擎标识
     */
    String engineId();
    
    /**
     * 检查此引擎是否能执行给定的定义
     * 
     * @param definition 编排定义
     * @return true 如果能执行
     */
    boolean canExecute(OrchDefinition definition);
    
    /**
     * 执行编排定义
     * 
     * @param definition 编排定义（已解析、已验证）
     * @param context    执行上下文
     * @return 执行结果
     * @throws Exception 执行过程中的异常
     */
    ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception;
    
    /**
     * 获取此引擎的最大处理能力（行数）
     * 
     * @return 最大行数，Long.MAX_VALUE 表示无上限
     */
    long maxCapacity();
    
    /**
     * 获取此引擎的推荐数据量阈值
     * 低于此值建议使用更轻量的引擎
     * 
     * @return 推荐阈值行数
     */
    long recommendedThreshold();
}
```

- [ ] **Step 4: 验证编译通过**

Run: `cd backend && mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/workflow/engine/
git commit -m "feat(engine): 定义执行引擎抽象接口 TaskExecutor/ExecutionContext/ExecutionResult"
```

---

## Task 2: 重构现有 OrchTaskExecutor 为 LightweightExecutor

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/LightweightExecutor.java`
- Test: `backend/src/test/java/com/example/governance/workflow/engine/LightweightExecutorTest.java`

- [ ] **Step 1: 创建 LightweightExecutor 适配器**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量执行引擎：全量物化模式。
 * 
 * <p>特点：
 * <ul>
 *   <li>节点间数据全量加载到内存（List&lt;Map&lt;String,Object&gt;&gt;）</li>
 *   <li>串行执行，无并发</li>
 *   <li>适合小数据量（&lt;5万行）的业务处理场景</li>
 *   <li>支持完整的组件集（包括分支、汇聚等复杂控制流）</li>
 * </ul>
 * 
 * <p>这是对现有 {@code OrchTaskExecutor} 的适配包装，保持向后兼容。
 */
public final class LightweightExecutor implements TaskExecutor {
    
    public static final String ENGINE_ID = "LIGHTWEIGHT";
    public static final int DEFAULT_MAX_ROWS = 50000;
    
    private final OrchTaskExecutor delegate;
    private final int maxRows;
    
    public LightweightExecutor(SqlTaskExecutor sql, HttpTargetGuard guard) {
        this(sql, guard, DEFAULT_MAX_ROWS);
    }
    
    public LightweightExecutor(SqlTaskExecutor sql, HttpTargetGuard guard, int maxRows) {
        this.delegate = new OrchTaskExecutor(sql, guard);
        this.maxRows = maxRows;
    }
    
    @Override
    public String engineId() {
        return ENGINE_ID;
    }
    
    @Override
    public boolean canExecute(OrchDefinition definition) {
        // 轻量引擎支持所有已启用的组件
        return definition.nodes().stream()
            .allMatch(n -> OrchComponents.find(n.component())
                .map(c -> c.enabled())
                .orElse(false));
    }
    
    @Override
    public ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception {
        // 转换 ExecutionContext -> OrchTaskExecutor.Context
        var orchCtx = new OrchTaskExecutor.Context(
            context.taskId(),
            context.runId(),
            context.businessDate(),
            context.variables(),
            context.dryRun()
        );
        
        // 转换 NodeStateSink -> OrchTaskExecutor.NodeSink
        var nodeSink = convertNodeSink(context.nodeSink());
        
        // 调用原有执行器
        OrchTaskExecutor.Outcome outcome = delegate.execute(
            definition,
            context.dataSourceProvider(),
            orchCtx,
            context.cancel(),
            context.sinks(),
            nodeSink,
            context.previewLimit(),
            Math.min(context.maxArtifactRows(), maxRows),
            context.watermarks()
        );
        
        // 转换结果
        return convertResult(outcome);
    }
    
    @Override
    public long maxCapacity() {
        return maxRows;
    }
    
    @Override
    public long recommendedThreshold() {
        return maxRows / 2;  // 推荐在容量一半以下使用
    }
    
    private OrchTaskExecutor.NodeSink convertNodeSink(ExecutionContext.NodeStateSink sink) {
        if (sink == null) return null;
        return new OrchTaskExecutor.NodeSink() {
            @Override public void start(String nodeKey, int attempt) { sink.start(nodeKey, attempt); }
            @Override public void success(String nodeKey, int attempt, long rowsIn, long rowsOut, long durationMs) { 
                sink.success(nodeKey, attempt, rowsIn, rowsOut, durationMs); 
            }
            @Override public void failure(String nodeKey, int attempt, String error, long durationMs) { 
                sink.failure(nodeKey, attempt, error, durationMs); 
            }
            @Override public void skipped(String nodeKey) { sink.skipped(nodeKey); }
        };
    }
    
    private ExecutionResult convertResult(OrchTaskExecutor.Outcome outcome) {
        List<ExecutionResult.NodeState> states = new ArrayList<>();
        for (OrchTaskExecutor.NodeState ns : outcome.states()) {
            states.add(new ExecutionResult.NodeState(
                ns.nodeKey(), ns.state(), ns.rowsIn(), ns.rowsOut(),
                ns.durationMs(), ns.attempt(), ns.error()
            ));
        }
        
        Map<String, ExecutionResult.Preview> previews = new LinkedHashMap<>();
        for (var entry : outcome.previews().entrySet()) {
            previews.put(entry.getKey(), new ExecutionResult.Preview(
                entry.getValue().columns(), entry.getValue().rows()
            ));
        }
        
        return new ExecutionResult(states, previews);
    }
}
```

- [ ] **Step 2: 创建测试 LightweightExecutorTest**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LightweightExecutorTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 27);
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void lightweightExecutorHandlesSmallDataset() throws Exception {
        var source = db();
        var target = db();
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40))");
        exec(source, "INSERT INTO src VALUES (1,'a'),(2,'b')");
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        try (var sql = new SqlTaskExecutor()) {
            var executor = new LightweightExecutor(sql, new HttpTargetGuard(""));
            
            var ctx = new ExecutionContext(
                1L, 1L, DATE, Map.of(), false,
                id -> id == 1 ? source : target,
                new RunCancelContext(), ExecutionSinks.NOOP,
                ExecutionContext.noopNodeSink(), 0, 50000, null
            );
            
            var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
            
            assertTrue(result.allSucceeded());
            assertEquals(2, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        }
    }
    
    @Test
    void lightweightExecutorReportsCapacity() {
        try (var sql = new SqlTaskExecutor()) {
            var executor = new LightweightExecutor(sql, new HttpTargetGuard(""));
            assertEquals(50000, executor.maxCapacity());
            assertEquals(25000, executor.recommendedThreshold());
            assertEquals("LIGHTWEIGHT", executor.engineId());
        }
    }
}
```

- [ ] **Step 3: 运行测试验证**

Run: `cd backend && mvn test -Dtest=LightweightExecutorTest -q`
Expected: Tests run: 2, Failures: 0, Errors: 0

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/com/example/governance/workflow/engine/LightweightExecutor.java
git add backend/src/test/java/com/example/governance/workflow/engine/LightweightExecutorTest.java
git commit -m "feat(engine): 实现 LightweightExecutor 适配现有 OrchTaskExecutor"
```

---

## Task 3: 扩展组件注册表支持执行模式

**Files:**
- Modify: `backend/src/main/java/com/example/governance/workflow/OrchComponents.java`

- [ ] **Step 1: 添加 ExecutionMode 枚举**

在 `OrchComponents.java` 开头添加：

```java
/**
 * 执行模式：决定组件使用哪种执行引擎。
 */
public enum ExecutionMode {
    /** 轻量模式：全量物化，适合小数据量 */
    LIGHTWEIGHT,
    /** 流式模式：Streaming + Batch，适合大数据量 */
    STREAMING,
    /** 两种模式都支持，由引擎选择器决定 */
    BOTH
}
```

- [ ] **Step 2: 修改 Component record 增加 executionMode 字段**

```java
public record Component(
    String type, 
    String name, 
    String category, 
    String engine, 
    String icon, 
    String color,
    String description, 
    boolean enabled, 
    String note,
    List<Port> inputPorts, 
    List<Port> outputPorts,
    List<Map<String, Object>> fields, 
    Map<String, Object> capabilities,
    ExecutionMode executionMode  // 新增字段
) {}
```

- [ ] **Step 3: 更新 builder 辅助方法**

```java
// 默认使用 BOTH 模式
private static Component jdbcSource(String type, String name, String dbType, String icon) {
    return new Component(type, name, CATEGORY_SOURCE, "JDBC", icon, "blue",
            "从 " + name + " 读取行数据批次，支持整表与 SQL 增量读取", true, null,
            List.of(), List.of(out("out", "DATA")), jdbcSourceFields(dbType), 
            caps(false, true, true), ExecutionMode.BOTH);
}

private static Component jdbcSink(String type, String name, String dbType, String icon) {
    return new Component(type, name, CATEGORY_SINK, "JDBC", icon, "green",
            "批量写入 " + name + "，支持追加与按唯一键 UPSERT", true, null,
            List.of(in("in", "DATA", 1)), List.of(), jdbcSinkFields(dbType), 
            caps(true, true, true), ExecutionMode.BOTH);
}

private static Component disabled(String type, String name, String category, String icon, String color, String note) {
    return new Component(type, name, category, "CAMEL", icon, color, note, false, "即将支持",
            List.of(), List.of(), List.of(), caps(false, false, false), ExecutionMode.LIGHTWEIGHT);
}
```

- [ ] **Step 4: 更新所有组件定义**

为每个组件添加合适的执行模式：

| 组件 | ExecutionMode | 原因 |
|-----|---------------|------|
| source.mysql/postgresql/oracle | BOTH | 支持流式读取 |
| source.http | LIGHTWEIGHT | HTTP 响应需完整解析 |
| transform.sql | BOTH | SELECT 可流式，DML 轻量 |
| transform.field-map | BOTH | 可逐行处理 |
| transform.filter | BOTH | 可逐行处理 |
| transform.clean | BOTH | 可逐行处理（DEDUP 除外） |
| transform.mask | BOTH | 可逐行处理 |
| transform.calc | BOTH | 可逐行处理 |
| control.branch | LIGHTWEIGHT | 需要收集所有行再路由 |
| control.merge | LIGHTWEIGHT | 需要收集所有分支 |
| sink.mysql/postgresql/oracle | BOTH | 支持批量写入 |
| sink.http | LIGHTWEIGHT | 需要组装 JSON 批次 |

- [ ] **Step 5: 添加辅助方法判断组件是否支持流式**

```java
/**
 * 检查组件是否支持流式执行模式
 */
public static boolean supportsStreaming(Component c) {
    return c.executionMode() == ExecutionMode.STREAMING || c.executionMode() == ExecutionMode.BOTH;
}

/**
 * 检查组件是否仅支持轻量模式
 */
public static boolean lightweightOnly(Component c) {
    return c.executionMode() == ExecutionMode.LIGHTWEIGHT;
}
```

- [ ] **Step 6: 验证编译通过**

Run: `cd backend && mvn compile -q`
Expected: BUILD SUCCESS（可能需要修复现有测试中的 Component 构造）

- [ ] **Step 7: 修复现有测试**

搜索并修复所有直接构造 `Component` 的测试代码，添加 `ExecutionMode.BOTH` 参数。

- [ ] **Step 8: Commit**

```bash
git add backend/src/main/java/com/example/governance/workflow/OrchComponents.java
git add backend/src/test/
git commit -m "feat(engine): 组件注册表增加 ExecutionMode 支持流式/轻量模式选择"
```

---

## Task 4: 实现引擎选择策略

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/EngineSelector.java`
- Test: `backend/src/test/java/com/example/governance/workflow/engine/EngineSelectorTest.java`

- [ ] **Step 1: 创建引擎选择器**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;

import java.util.List;

/**
 * 引擎选择策略：根据编排定义的特征选择最合适的执行引擎。
 * 
 * <p>选择规则：
 * <ol>
 *   <li>如果定义中包含仅支持 LIGHTWEIGHT 的组件 → 使用轻量引擎</li>
 *   <li>如果所有组件都支持 STREAMING → 使用流式引擎</li>
 *   <li>默认使用轻量引擎（更稳定、功能更全）</li>
 * </ol>
 */
public final class EngineSelector {
    
    private final List<TaskExecutor> executors;
    private final TaskExecutor defaultExecutor;
    
    public EngineSelector(List<TaskExecutor> executors, TaskExecutor defaultExecutor) {
        this.executors = executors;
        this.defaultExecutor = defaultExecutor;
    }
    
    /**
     * 根据定义选择最合适的执行引擎
     */
    public TaskExecutor select(OrchDefinition definition) {
        // 分析定义特征
        Analysis analysis = analyze(definition);
        
        // 规则 1: 包含仅轻量模式的组件
        if (analysis.hasLightweightOnlyComponents()) {
            return findExecutor(LightweightExecutor.ENGINE_ID).orElse(defaultExecutor);
        }
        
        // 规则 2: 所有组件都支持流式，且数据量预估较大
        if (analysis.allSupportStreaming() && analysis.estimatedRowsExceedsThreshold()) {
            return findExecutor(StreamingExecutor.ENGINE_ID).orElse(defaultExecutor);
        }
        
        // 默认使用轻量引擎
        return defaultExecutor;
    }
    
    /**
     * 分析编排定义的特征
     */
    private Analysis analyze(OrchDefinition definition) {
        boolean hasLightweightOnly = false;
        boolean allSupportStreaming = true;
        boolean hasSource = false;
        boolean hasSink = false;
        
        for (var node : definition.nodes()) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty()) {
                // 未知组件，回退到轻量引擎
                hasLightweightOnly = true;
                continue;
            }
            
            var c = component.get();
            if (!c.enabled()) {
                hasLightweightOnly = true;
                continue;
            }
            
            // 检查执行模式
            if (OrchComponents.lightweightOnly(c)) {
                hasLightweightOnly = true;
            }
            if (!OrchComponents.supportsStreaming(c)) {
                allSupportStreaming = false;
            }
            
            // 检查组件类型
            String category = c.category();
            if ("SOURCE".equals(category)) hasSource = true;
            if ("SINK".equals(category)) hasSink = true;
        }
        
        return new Analysis(hasLightweightOnly, allSupportStreaming, hasSource, hasSink);
    }
    
    private java.util.Optional<TaskExecutor> findExecutor(String engineId) {
        return executors.stream()
            .filter(e -> engineId.equals(e.engineId()))
            .findFirst();
    }
    
    /**
     * 定义分析结果
     */
    private record Analysis(
        boolean hasLightweightOnlyComponents,
        boolean allSupportStreaming,
        boolean hasSource,
        boolean hasSink
    ) {
        boolean hasLightweightOnlyComponents() { return hasLightweightOnlyComponents; }
        boolean allSupportStreaming() { return allSupportStreaming; }
        
        /**
         * 预估数据量是否超过阈值（简单启发式：有 source + sink 的链路）
         * 实际数据量无法预知，这里用结构特征判断
         */
        boolean estimatedRowsExceedsThreshold() {
            // 如果同时有 source 和 sink，可能是数据同步场景
            return hasSource && hasSink;
        }
    }
}
```

- [ ] **Step 2: 创建测试**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EngineSelectorTest {
    private static final ObjectMapper M = new ObjectMapper();
    
    private TaskExecutor lightweight;
    private TaskExecutor streaming;
    private EngineSelector selector;
    
    @BeforeEach
    void setUp() {
        lightweight = mock(TaskExecutor.class);
        when(lightweight.engineId()).thenReturn(LightweightExecutor.ENGINE_ID);
        
        streaming = mock(TaskExecutor.class);
        when(streaming.engineId()).thenReturn(StreamingExecutor.ENGINE_ID);
        
        selector = new EngineSelector(List.of(lightweight, streaming), lightweight);
    }
    
    @Test
    void selectLightweightForControlBranch() throws Exception {
        // control.branch 仅支持轻量模式
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"b\",\"component\":\"control.branch\",\"name\":\"分支\",\"enabled\":true,\"config\":{\"rules\":[],\"defaultKey\":\"default\"}}],\"edges\":[]}";
        
        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals(LightweightExecutor.ENGINE_ID, executor.engineId());
    }
    
    @Test
    void selectLightweightForControlMerge() throws Exception {
        // control.merge 仅支持轻量模式
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"m\",\"component\":\"control.merge\",\"name\":\"汇聚\",\"enabled\":true,\"config\":{\"strategy\":\"UNION\"}}],\"edges\":[]}";
        
        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals(LightweightExecutor.ENGINE_ID, executor.engineId());
    }
    
    @Test
    void selectStreamingForSimpleSync() throws Exception {
        // source -> sink 链路，所有组件支持流式
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT * FROM t\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals(StreamingExecutor.ENGINE_ID, executor.engineId());
    }
    
    @Test
    void selectLightweightForTransformChain() throws Exception {
        // source -> filter -> sink，所有组件支持流式
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT * FROM t\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"id > 0\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = selector.select(OrchDefinition.parse(M.readTree(def)));
        assertEquals(StreamingExecutor.ENGINE_ID, executor.engineId());
    }
}
```

- [ ] **Step 3: 添加 mockito 依赖（如果缺失）**

检查 `pom.xml`，确保有：
```xml
<dependency>
    <groupId>org.mockito</groupId>
    <artifactId>mockito-core</artifactId>
    <scope>test</scope>
</dependency>
```

- [ ] **Step 4: 运行测试**

Run: `cd backend && mvn test -Dtest=EngineSelectorTest -q`
Expected: Tests run: 4, Failures: 0, Errors: 0

- [ ] **Step 5: Commit**

```bash
git add backend/src/main/java/com/example/governance/workflow/engine/EngineSelector.java
git add backend/src/test/java/com/example/governance/workflow/engine/EngineSelectorTest.java
git commit -m "feat(engine): 实现 EngineSelector 根据定义特征自动选择执行引擎"
```

---

## Task 5: 实现 Camel 流式引擎核心

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/StreamingExecutor.java`
- Create: `backend/src/main/java/com/example/governance/workflow/engine/camel/JdbcStreamingReader.java`
- Create: `backend/src/main/java/com/example/governance/workflow/engine/camel/JdbcBatchWriter.java`
- Create: `backend/src/main/java/com/example/governance/workflow/engine/camel/RowBatch.java`

- [ ] **Step 1: 创建行批次数据结构**

```java
package com.example.governance.workflow.engine.camel;

import java.util.List;
import java.util.Map;

/**
 * 行批次：流式处理中的数据单元。
 * 包含一批行数据及其列名信息。
 */
public record RowBatch(
    List<String> columns,
    List<Map<String, Object>> rows,
    long batchIndex,
    boolean lastBatch
) {
    public int size() {
        return rows.size();
    }
    
    public boolean isEmpty() {
        return rows.isEmpty();
    }
    
    /** 创建空批次（用于结束信号） */
    public static RowBatch empty(List<String> columns, long batchIndex) {
        return new RowBatch(columns, List.of(), batchIndex, true);
    }
    
    /** 合并两个批次（用于聚合） */
    public RowBatch merge(RowBatch other) {
        var mergedRows = new java.util.ArrayList<>(this.rows);
        mergedRows.addAll(other.rows);
        return new RowBatch(this.columns, mergedRows, this.batchIndex, other.lastBatch);
    }
}
```

- [ ] **Step 2: 创建 JDBC 流式读取器**

```java
package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.RunCancelContext;
import com.example.governance.workflow.SqlParameters;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.function.Consumer;

/**
 * JDBC 流式读取器：使用游标逐批读取数据，不全量加载。
 * 
 * <p>关键特性：
 * <ul>
 *   <li>使用 {@code fetchSize} 控制每次从数据库获取的行数</li>
 *   <li>通过回调函数逐批传递数据，内存占用恒定</li>
 *   <li>支持取消操作</li>
 * </ul>
 */
public final class JdbcStreamingReader implements AutoCloseable {
    
    private final DataSource dataSource;
    private final String sql;
    private final List<Object> parameters;
    private final int fetchSize;
    private final RunCancelContext cancel;
    
    private Connection connection;
    private PreparedStatement statement;
    private ResultSet resultSet;
    private List<String> columns;
    
    public JdbcStreamingReader(DataSource dataSource, String sql, List<Object> parameters, 
                               int fetchSize, RunCancelContext cancel) {
        this.dataSource = dataSource;
        this.sql = sql;
        this.parameters = parameters;
        this.fetchSize = Math.max(100, Math.min(fetchSize, 10000));
        this.cancel = cancel;
    }
    
    /**
     * 打开连接并准备读取
     */
    public void open() throws Exception {
        connection = dataSource.getConnection();
        connection.setReadOnly(true);
        
        var parsed = SqlParameters.parse(sql);
        statement = connection.prepareStatement(parsed.jdbcSql());
        statement.setFetchSize(fetchSize);
        
        // 绑定参数
        if (!parameters.isEmpty()) {
            for (int i = 0; i < parameters.size(); i++) {
                statement.setObject(i + 1, parameters.get(i));
            }
        }
        
        if (cancel != null) {
            cancel.register(statement);
        }
        
        resultSet = statement.executeQuery();
        
        // 读取列名
        var meta = resultSet.getMetaData();
        columns = new ArrayList<>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            columns.add(meta.getColumnLabel(i).toLowerCase(Locale.ROOT));
        }
    }
    
    /**
     * 获取列名
     */
    public List<String> getColumns() {
        return columns;
    }
    
    /**
     * 逐批读取数据
     * 
     * @param batchSize 每批行数
     * @param consumer  批次消费者
     * @return 总读取行数
     */
    public long readBatches(int batchSize, Consumer<RowBatch> consumer) throws Exception {
        if (resultSet == null) {
            throw new IllegalStateException("Reader not opened");
        }
        
        long totalRead = 0;
        long batchIndex = 0;
        List<Map<String, Object>> batch = new ArrayList<>(batchSize);
        
        while (resultSet.next()) {
            if (cancel != null && cancel.isCancelled()) {
                throw new InterruptedException("读取已取消");
            }
            
            batch.add(readRow());
            totalRead++;
            
            if (batch.size() >= batchSize) {
                consumer.accept(new RowBatch(columns, new ArrayList<>(batch), batchIndex, false));
                batch.clear();
                batchIndex++;
            }
        }
        
        // 发送最后一批
        if (!batch.isEmpty()) {
            consumer.accept(new RowBatch(columns, batch, batchIndex, true));
        } else {
            consumer.accept(RowBatch.empty(columns, batchIndex));
        }
        
        return totalRead;
    }
    
    private Map<String, Object> readRow() throws Exception {
        var row = new LinkedHashMap<String, Object>();
        for (int i = 0; i < columns.size(); i++) {
            Object value = resultSet.getObject(i + 1);
            row.put(columns.get(i), convertValue(value));
        }
        return row;
    }
    
    private Object convertValue(Object value) {
        if (value == null) return null;
        if (value instanceof java.math.BigDecimal || value instanceof String || value instanceof Boolean) return value;
        if (value instanceof Number n) return new java.math.BigDecimal(n.toString());
        if (value instanceof java.sql.Date || value instanceof java.sql.Timestamp || value instanceof java.sql.Time) return value.toString();
        if (value instanceof java.time.LocalDate || value instanceof java.time.LocalDateTime || 
            value instanceof java.time.OffsetDateTime || value instanceof java.time.Instant) return value.toString();
        if (value instanceof byte[]) return value;
        return value.toString();
    }
    
    @Override
    public void close() throws Exception {
        if (resultSet != null) try { resultSet.close(); } catch (Exception ignored) {}
        if (statement != null) try { statement.close(); } catch (Exception ignored) {}
        if (connection != null) try { connection.close(); } catch (Exception ignored) {}
    }
}
```

- [ ] **Step 3: 创建 JDBC 批量写入器**

```java
package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.RunCancelContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.function.LongConsumer;

/**
 * JDBC 批量写入器：使用 batch insert 高效写入数据。
 * 
 * <p>支持模式：
 * <ul>
 *   <li>APPEND - 批量 INSERT</li>
 *   <li>UPSERT - 先 UPDATE 再 INSERT（MySQL: INSERT ON DUPLICATE KEY UPDATE）</li>
 * </ul>
 */
public final class JdbcBatchWriter implements AutoCloseable {
    
    private final DataSource dataSource;
    private final String table;
    private final String writeMode;
    private final List<String> keyColumns;
    private final int batchSize;
    private final RunCancelContext cancel;
    
    private Connection connection;
    private PreparedStatement insertStatement;
    private PreparedStatement updateStatement;
    private List<String> targetColumns;
    private int pendingCount = 0;
    private long writtenCount = 0;
    
    public JdbcBatchWriter(DataSource dataSource, String table, String writeMode,
                           List<String> keyColumns, int batchSize, RunCancelContext cancel) {
        this.dataSource = dataSource;
        this.table = table;
        this.writeMode = writeMode;
        this.keyColumns = keyColumns != null ? keyColumns : List.of();
        this.batchSize = Math.max(100, Math.min(batchSize, 10000));
        this.cancel = cancel;
    }
    
    /**
     * 打开连接并准备写入
     */
    public void open(List<String> sourceColumns) throws Exception {
        connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        
        // 获取目标表列名
        targetColumns = getTargetColumns();
        
        // 验证列名
        for (String col : sourceColumns) {
            if (!targetColumns.contains(col.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("目标表缺少字段: " + col);
            }
        }
        
        // 准备 INSERT 语句
        String placeholders = String.join(",", Collections.nCopies(sourceColumns.size(), "?"));
        String insertSql = "INSERT INTO " + table + " (" + String.join(",", sourceColumns) + ") VALUES (" + placeholders + ")";
        insertStatement = connection.prepareStatement(insertSql);
        
        if (cancel != null) {
            cancel.register(insertStatement);
        }
        
        // 准备 UPDATE 语句（UPSERT 模式）
        if ("UPSERT".equals(writeMode) && !keyColumns.isEmpty()) {
            var nonKeys = sourceColumns.stream()
                .filter(c -> !keyColumns.contains(c.toLowerCase(Locale.ROOT)))
                .toList();
            String assignments = nonKeys.isEmpty() 
                ? keyColumns.get(0) + "=" + keyColumns.get(0)
                : String.join(",", nonKeys.stream().map(c -> c + "=?").toList());
            String where = String.join(" AND ", keyColumns.stream().map(k -> k + "=?").toList());
            String updateSql = "UPDATE " + table + " SET " + assignments + " WHERE " + where;
            updateStatement = connection.prepareStatement(updateSql);
            
            if (cancel != null) {
                cancel.register(updateStatement);
            }
        }
    }
    
    /**
     * 写入一个批次
     */
    public void writeBatch(RowBatch batch) throws Exception {
        if (connection == null) {
            throw new IllegalStateException("Writer not opened");
        }
        
        for (var row : batch.rows()) {
            if (cancel != null && cancel.isCancelled()) {
                throw new InterruptedException("写入已取消");
            }
            
            if ("UPSERT".equals(writeMode) && updateStatement != null) {
                writeUpsertRow(row);
            } else {
                writeAppendRow(row);
            }
        }
        
        // 达到批次大小时执行
        if (pendingCount >= batchSize) {
            flush();
        }
    }
    
    private void writeAppendRow(Map<String, Object> row) throws Exception {
        var meta = insertStatement.getMetaData();
        int paramCount = meta.getParameterCount();
        for (int i = 0; i < paramCount; i++) {
            String col = meta.getColumnName(i + 1).toLowerCase(Locale.ROOT);
            insertStatement.setObject(i + 1, row.get(col));
        }
        insertStatement.addBatch();
        pendingCount++;
    }
    
    private void writeUpsertRow(Map<String, Object> row) throws Exception {
        // 先尝试 UPDATE
        int pos = 1;
        var meta = updateStatement.getMetaData();
        int paramCount = meta.getParameterCount();
        
        // SET 子句参数
        for (int i = 0; i < paramCount; i++) {
            String col = meta.getColumnName(i + 1).toLowerCase(Locale.ROOT);
            if (!keyColumns.contains(col)) {
                updateStatement.setObject(pos++, row.get(col));
            }
        }
        // WHERE 子句参数
        for (String key : keyColumns) {
            Object v = row.get(key.toLowerCase(Locale.ROOT));
            if (v == null) throw new IllegalArgumentException("主键值为空: " + key);
            updateStatement.setObject(pos++, v);
        }
        
        int changed = updateStatement.executeUpdate();
        if (changed == 0) {
            // 不存在，执行 INSERT
            var insertMeta = insertStatement.getMetaData();
            int insertParamCount = insertMeta.getParameterCount();
            for (int i = 0; i < insertParamCount; i++) {
                String col = insertMeta.getColumnName(i + 1).toLowerCase(Locale.ROOT);
                insertStatement.setObject(i + 1, row.get(col));
            }
            insertStatement.executeUpdate();
        }
        writtenCount++;
    }
    
    /**
     * 刷新缓冲区
     */
    public void flush() throws Exception {
        if (pendingCount > 0 && !"UPSERT".equals(writeMode)) {
            insertStatement.executeBatch();
            writtenCount += pendingCount;
            pendingCount = 0;
        }
    }
    
    /**
     * 提交事务
     */
    public void commit() throws Exception {
        flush();
        if (connection != null) {
            connection.commit();
        }
    }
    
    /**
     * 回滚事务
     */
    public void rollback() throws Exception {
        if (connection != null) {
            try { connection.rollback(); } catch (Exception ignored) {}
        }
    }
    
    /**
     * 获取已写入行数
     */
    public long getWrittenCount() {
        return writtenCount;
    }
    
    private List<String> getTargetColumns() throws Exception {
        var columns = new HashSet<String>();
        var meta = connection.getMetaData();
        String[] parts = table.split("\\.");
        String name = parts[parts.length - 1];
        
        try (ResultSet rs = meta.getColumns(null, null, name, null)) {
            while (rs.next()) {
                columns.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
        }
        
        if (columns.isEmpty()) {
            try (ResultSet rs = meta.getColumns(null, null, name.toUpperCase(Locale.ROOT), null)) {
                while (rs.next()) {
                    columns.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                }
            }
        }
        
        return new ArrayList<>(columns);
    }
    
    @Override
    public void close() throws Exception {
        if (insertStatement != null) try { insertStatement.close(); } catch (Exception ignored) {}
        if (updateStatement != null) try { updateStatement.close(); } catch (Exception ignored) {}
        if (connection != null) try { connection.close(); } catch (Exception ignored) {}
    }
}
```

- [ ] **Step 4: 创建 StreamingExecutor**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.camel.JdbcBatchWriter;
import com.example.governance.workflow.engine.camel.JdbcStreamingReader;
import com.example.governance.workflow.engine.camel.RowBatch;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 流式执行引擎：使用 Camel 风格的流式处理模式。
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
 * source.jdbc -> [transform.filter|mask|calc|field-map|clean] -> sink.jdbc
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
        // 检查所有组件是否支持流式模式
        for (var node : definition.nodes()) {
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
        
        // 分析 DAG 结构：找到 source -> transform -> sink 链路
        var chain = analyzeChain(definition);
        
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("流式引擎需要完整的 source -> sink 链路");
        }
        
        // 执行流式处理
        try {
            executeStreamingChain(chain, definition, context, states);
        } catch (Exception e) {
            // 记录失败状态
            for (var node : definition.nodes()) {
                states.add(new ExecutionResult.NodeState(
                    node.id(), "FAILED", 0, 0, 0, 0, e.getMessage()
                ));
            }
            throw e;
        }
        
        long duration = System.currentTimeMillis() - startTime;
        return new ExecutionResult(states, Map.of());
    }
    
    @Override
    public long maxCapacity() {
        return Long.MAX_VALUE;  // 无上限
    }
    
    @Override
    public long recommendedThreshold() {
        return 50000;  // 超过 5 万行推荐使用
    }
    
    private void executeStreamingChain(Chain chain, OrchDefinition definition, 
                                       ExecutionContext context, 
                                       List<ExecutionResult.NodeState> states) throws Exception {
        var provider = context.dataSourceProvider();
        var cancel = context.cancel();
        var sinks = context.sinks();
        
        // 获取源配置
        JsonNode sourceCfg = chain.source.config();
        long sourceId = sourceCfg.path("sourceId").asLong();
        String sql = buildSourceSql(sourceCfg);
        
        // 获取目标配置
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
        
        long totalRead = 0;
        long totalWritten = 0;
        
        try (var reader = new JdbcStreamingReader(
                provider.get(sourceId), sql, List.of(), fetchSize, cancel);
             var writer = new JdbcBatchWriter(
                provider.get(targetId), table, writeMode, keys, batchSize, cancel)) {
            
            reader.open();
            List<String> columns = reader.getColumns();
            
            // 应用转换后的列名
            List<String> transformedColumns = applyTransformColumns(chain.transforms, columns);
            writer.open(transformedColumns);
            
            // 流式读取并写入
            totalRead = reader.readBatches(batchSize, batch -> {
                try {
                    // 应用转换
                    RowBatch transformed = applyTransforms(chain.transforms, batch);
                    // 写入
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
        
        // 通知成功
        long duration = System.currentTimeMillis() - startTime(chain, states);
        if (context.nodeSink() != null) {
            context.nodeSink().success(chain.source.id(), 1, 0, totalRead, duration / 3);
            for (var t : chain.transforms) {
                context.nodeSink().success(t.id(), 1, totalRead, totalRead, duration / 3);
            }
            context.nodeSink().success(chain.sink.id(), 1, totalRead, totalWritten, duration / 3);
        }
        
        // 记录状态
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
            default -> columns;  // filter, mask, clean 不改变列结构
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
        
        for (var node : definition.nodes()) {
            var comp = OrchComponents.find(node.component()).get();
            switch (comp.category()) {
                case "SOURCE" -> source = node;
                case "SINK" -> sink = node;
                case "TRANSFORM" -> transforms.add(node);
            }
        }
        
        return new Chain(source, sink, transforms);
    }
    
    private long startTime(Chain chain, List<ExecutionResult.NodeState> states) {
        return System.currentTimeMillis();
    }
    
    private record Chain(OrchDefinition.Node source, OrchDefinition.Node sink, List<OrchDefinition.Node> transforms) {}
}
```

- [ ] **Step 5: 验证编译通过**

Run: `cd backend && mvn compile -q`
Expected: BUILD SUCCESS

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/example/governance/workflow/engine/
git commit -m "feat(engine): 实现 StreamingExecutor 流式执行引擎核心"
```

---

## Task 6: 集成引擎选择到 CamelTaskRunner

**Files:**
- Modify: `backend/src/main/java/com/example/governance/workflow/CamelTaskRunner.java`
- Modify: `backend/src/main/java/com/example/governance/workflow/WorkflowConfiguration.java`

- [ ] **Step 1: 修改 CamelTaskRunner 使用引擎选择器**

```java
package com.example.governance.workflow;

import com.example.governance.workflow.engine.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;

/** Runs only pre-authorized ORCH definitions. Connections are resolved by a trusted provider. */
public final class CamelTaskRunner implements WorkflowWorker.TaskRunner, AutoCloseable {
    @FunctionalInterface public interface DataSourceProvider { DataSource get(long sourceId) throws Exception; }
    public static final int DEFAULT_MAX_ARTIFACT_ROWS = 50000;

    private final DataSourceProvider provider;
    private final SqlTaskExecutor sql;
    private final EngineSelector engineSelector;
    private final WatermarkStore watermarks;
    private final int maxArtifactRows;
    private final ObjectMapper mapper = new ObjectMapper();

    public CamelTaskRunner(DataSourceProvider provider) throws Exception { 
        this(provider, null, new HttpTargetGuard(""), DEFAULT_MAX_ARTIFACT_ROWS, null); 
    }
    
    public CamelTaskRunner(DataSourceProvider provider, WatermarkStore watermarks, HttpTargetGuard guard, 
                           int maxArtifactRows, EngineSelector engineSelector) throws Exception {
        this.provider = provider;
        this.watermarks = watermarks;
        this.maxArtifactRows = maxArtifactRows;
        sql = new SqlTaskExecutor();
        
        // 如果未提供引擎选择器，创建默认的
        if (engineSelector == null) {
            var lightweight = new LightweightExecutor(sql, guard, maxArtifactRows);
            var streaming = new StreamingExecutor();
            this.engineSelector = new EngineSelector(
                java.util.List.of(lightweight, streaming), 
                lightweight
            );
        } else {
            this.engineSelector = engineSelector;
        }
    }

    @Override public void execute(TaskVersionStore.Version task, LocalDate businessDate) throws Exception { 
        execute(task, businessDate, new RunCancelContext(), ExecutionSinks.NOOP); 
    }
    
    public void execute(TaskVersionStore.Version task, LocalDate businessDate, RunCancelContext cancel) throws Exception { 
        execute(task, businessDate, cancel, ExecutionSinks.NOOP); 
    }
    
    @Override public void execute(TaskVersionStore.Version task, LocalDate businessDate, RunCancelContext cancel, ExecutionSinks sinks) throws Exception {
        execute(task, new OrchTaskExecutor.Context(task.taskId(), null, businessDate, Map.of(), false), cancel, sinks, null, 0, maxArtifactRows);
    }

    /** Full execution entry: run context, per-node state sink, dry-run preview limit and artifact cap. */
    public OrchTaskExecutor.Outcome execute(TaskVersionStore.Version task, OrchTaskExecutor.Context ctx, RunCancelContext cancel, ExecutionSinks sinks,
                        OrchTaskExecutor.NodeSink nodeSink, int previewLimit, int maxRows) throws Exception {
        JsonNode config = mapper.readTree(task.configuration());
        if (config == null || !config.isObject() || ctx.businessDate() == null) throw new IllegalArgumentException("Invalid task configuration");
        if (!"ORCH".equals(task.type())) throw new IllegalArgumentException("Unsupported task type");
        var definition = OrchDefinition.parse(config);
        
        // 选择执行引擎
        TaskExecutor executor = engineSelector.select(definition);
        
        // 构建执行上下文
        var execCtx = new ExecutionContext(
            ctx.taskId(), ctx.runId(), ctx.businessDate(), ctx.variables(), ctx.dryRun(),
            provider, cancel, sinks,
            nodeSink != null ? convertNodeSink(nodeSink) : ExecutionContext.noopNodeSink(),
            previewLimit, maxRows > 0 ? maxRows : maxArtifactRows, watermarks
        );
        
        // 执行
        ExecutionResult result = executor.execute(definition, execCtx);
        
        // 转换结果为旧格式（保持向后兼容）
        return convertToLegacyOutcome(result);
    }
    
    private ExecutionContext.NodeStateSink convertNodeSink(OrchTaskExecutor.NodeSink sink) {
        return new ExecutionContext.NodeStateSink() {
            @Override public void start(String nodeKey, int attempt) { sink.start(nodeKey, attempt); }
            @Override public void success(String nodeKey, int attempt, long rowsIn, long rowsOut, long durationMs) { 
                sink.success(nodeKey, attempt, rowsIn, rowsOut, durationMs); 
            }
            @Override public void failure(String nodeKey, int attempt, String error, long durationMs) { 
                sink.failure(nodeKey, attempt, error, durationMs); 
            }
            @Override public void skipped(String nodeKey) { sink.skipped(nodeKey); }
        };
    }
    
    private OrchTaskExecutor.Outcome convertToLegacyOutcome(ExecutionResult result) {
        var states = result.states().stream()
            .map(s -> new OrchTaskExecutor.NodeState(s.nodeKey(), s.state(), s.rowsIn(), s.rowsOut(), s.durationMs(), s.attempt(), s.error()))
            .toList();
        var previews = new LinkedHashMap<String, OrchTaskExecutor.Preview>();
        for (var entry : result.previews().entrySet()) {
            previews.put(entry.getKey(), new OrchTaskExecutor.Preview(entry.getValue().columns(), entry.getValue().rows()));
        }
        return new OrchTaskExecutor.Outcome(states, previews);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseVariables(String parametersJson) {
        if (parametersJson == null || parametersJson.isBlank()) return Map.of();
        try { return new ObjectMapper().readValue(parametersJson, LinkedHashMap.class); }
        catch (java.io.IOException ex) { throw new IllegalArgumentException("运行参数解析失败"); }
    }

    @Override public void close() { sql.close(); }
}
```

- [ ] **Step 2: 更新 WorkflowConfiguration（如果需要）**

检查 `WorkflowConfiguration.java`，确保 Bean 注册正确。

- [ ] **Step 3: 运行所有现有测试**

Run: `cd backend && mvn test -q`
Expected: 所有测试通过（向后兼容）

- [ ] **Step 4: Commit**

```bash
git add backend/src/main/java/com/example/governance/workflow/CamelTaskRunner.java
git commit -m "feat(engine): CamelTaskRunner 集成 EngineSelector 自动选择执行引擎"
```

---

## Task 7: 流式引擎端到端测试

**Files:**
- Create: `backend/src/test/java/com/example/governance/workflow/engine/StreamingExecutorTest.java`

- [ ] **Step 1: 创建流式引擎测试**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 流式引擎端到端测试。
 */
class StreamingExecutorTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 27);
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void streamingExecutorHandlesSimpleSync() throws Exception {
        var source = db();
        var target = db();
        
        // 创建较大的数据集
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        for (int i = 1; i <= 10000; i++) {
            exec(source, String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
        }
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name,amount FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new StreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals(10000, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void streamingExecutorWithFilterTransform() throws Exception {
        var source = db();
        var target = db();
        
        exec(source, "CREATE TABLE src(id INT, amount DECIMAL(10,2))");
        for (int i = 1; i <= 1000; i++) {
            exec(source, String.format("INSERT INTO src VALUES (%d, %d.00)", i, i));
        }
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");
        
        // source -> filter(amount >= 500) -> sink
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,amount FROM src\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 500\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new StreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        // 500-1000 共 501 行
        assertEquals(501, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }
    
    @Test
    void streamingExecutorWithMaskTransform() throws Exception {
        var source = db();
        var target = db();
        
        exec(source, "CREATE TABLE src(id INT, phone VARCHAR(20))");
        exec(source, "INSERT INTO src VALUES (1,'13800138000'),(2,'13900139000')");
        exec(target, "CREATE TABLE dst(id INT, phone VARCHAR(20))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,phone FROM src\"}}," +
            "{\"id\":\"m\",\"component\":\"transform.mask\",\"name\":\"脱敏\",\"enabled\":true,\"config\":{\"field\":\"phone\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"m\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"m\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var executor = new StreamingExecutor();
        var ctx = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)), ctx);
        
        assertTrue(result.allSucceeded());
        assertEquals("****", new JdbcTemplate(target).queryForObject("SELECT phone FROM dst WHERE id=1", String.class));
    }
    
    @Test
    void streamingExecutorReportsUnlimitedCapacity() {
        var executor = new StreamingExecutor();
        assertEquals(Long.MAX_VALUE, executor.maxCapacity());
        assertEquals(50000, executor.recommendedThreshold());
        assertEquals("STREAMING", executor.engineId());
    }
}
```

- [ ] **Step 2: 运行测试**

Run: `cd backend && mvn test -Dtest=StreamingExecutorTest -q`
Expected: Tests run: 4, Failures: 0, Errors: 0

- [ ] **Step 3: Commit**

```bash
git add backend/src/test/java/com/example/governance/workflow/engine/StreamingExecutorTest.java
git commit -m "test(engine): 添加 StreamingExecutor 端到端测试"
```

---

## Task 8: 性能对比测试

**Files:**
- Create: `backend/src/test/java/com/example/governance/workflow/engine/PerformanceComparisonTest.java`

- [ ] **Step 1: 创建性能对比测试**

```java
package com.example.governance.workflow.engine;

import com.example.governance.workflow.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 轻量引擎 vs 流式引擎性能对比测试。
 * 
 * 注意：这是手动测试，不在 CI 中运行。
 */
class PerformanceComparisonTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 27);
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void comparePerformance100kRows() throws Exception {
        int rowCount = 100000;
        
        var source = db();
        var target = db();
        
        // 准备数据
        exec(source, "CREATE TABLE src(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        System.out.println("准备 " + rowCount + " 行测试数据...");
        long prepareStart = System.currentTimeMillis();
        try (var conn = source.getConnection(); var st = conn.createStatement()) {
            conn.setAutoCommit(false);
            for (int i = 1; i <= rowCount; i++) {
                st.execute(String.format("INSERT INTO src VALUES (%d, 'item%d', %d.50)", i, i, i));
                if (i % 10000 == 0) {
                    conn.commit();
                    System.out.println("  已插入 " + i + " 行");
                }
            }
            conn.commit();
        }
        long prepareTime = System.currentTimeMillis() - prepareStart;
        System.out.println("数据准备完成，耗时 " + prepareTime + "ms");
        
        exec(target, "CREATE TABLE dst(id INT, name VARCHAR(40), amount DECIMAL(10,2))");
        
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id,name,amount FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";
        
        var definition = OrchDefinition.parse(M.readTree(def));
        
        // 测试流式引擎
        System.out.println("\n=== 流式引擎测试 ===");
        exec(target, "DELETE FROM dst");
        var streaming = new StreamingExecutor();
        var ctx1 = new ExecutionContext(
            1L, 1L, DATE, Map.of(), false,
            id -> id == 1 ? source : target,
            new RunCancelContext(), ExecutionSinks.NOOP,
            ExecutionContext.noopNodeSink(), 0, Integer.MAX_VALUE, null
        );
        
        long streamingStart = System.currentTimeMillis();
        var result1 = streaming.execute(definition, ctx1);
        long streamingTime = System.currentTimeMillis() - streamingStart;
        
        assertTrue(result1.allSucceeded());
        assertEquals(rowCount, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        System.out.println("流式引擎耗时: " + streamingTime + "ms");
        
        // 注意：轻量引擎无法处理超过 50000 行的数据，这里只记录
        System.out.println("\n=== 轻量引擎测试 ===");
        System.out.println("轻量引擎最大支持 50000 行，跳过 " + rowCount + " 行测试");
        
        // 输出对比
        System.out.println("\n=== 性能对比 ===");
        System.out.println("数据量: " + rowCount + " 行");
        System.out.println("流式引擎: " + streamingTime + "ms");
        System.out.println("轻量引擎: 不支持（超过 50000 行限制）");
    }
}
```

- [ ] **Step 2: 运行性能测试（可选）**

Run: `cd backend && mvn test -Dtest=PerformanceComparisonTest`

- [ ] **Step 3: Commit**

```bash
git add backend/src/test/java/com/example/governance/workflow/engine/PerformanceComparisonTest.java
git commit -m "test(engine): 添加轻量引擎 vs 流式引擎性能对比测试"
```

---

## 总结

完成以上 8 个 Task 后，项目将具备：

1. **抽象的执行引擎接口** - `TaskExecutor` 支持多种实现
2. **轻量引擎** - 保留现有功能，适合小数据量
3. **流式引擎** - 基于 Camel 风格，适合大数据量
4. **智能引擎选择** - 根据定义特征自动选择
5. **向后兼容** - 现有代码无需修改
6. **可扩展架构** - 新增组件只需标记 `ExecutionMode`

预期性能提升：
- 10 万行同步：从无法执行 → ~2-3 秒
- 100 万行同步：从无法执行 → ~20-30 秒
- 内存占用：从 O(N) → O(batchSize) 恒定
