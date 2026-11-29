# Camel Route 执行器改造实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task.

**Goal:** 将手写执行器改造为基于 Apache Camel Route 的执行器，充分利用 Camel 生态。

**Architecture:** 
- 创建 `CamelRouteExecutor` 作为新的执行引擎
- 将 `OrchDefinition` 转换为 Camel Route DSL
- 使用 Camel 内置组件（camel-sql、camel-kafka 等）替代手写 JDBC
- 保留现有 `LightweightExecutor` 作为兼容层
- 用户界面和配置方式完全不变

**Tech Stack:** Apache Camel 4.18 (camel-core, camel-sql, camel-spring-boot), Spring Boot 3.5, Java 21

---

## 架构对比

### 改造前（手写执行器）
```
OrchDefinition → StreamingExecutor → JdbcStreamingReader → JDBC
                                  → JdbcBatchWriter → JDBC
```

### 改造后（Camel Route）
```
OrchDefinition → CamelRouteExecutor → Camel Route → camel-sql
                                                    camel-kafka
                                                    camel-mail
                                                    ...
```

---

## 文件结构

### 新增文件

| 文件路径 | 职责 |
|---------|------|
| `engine/camel/CamelRouteExecutor.java` | Camel Route 执行器 |
| `engine/camel/RouteBuilder.java` | OrchDefinition → Camel Route 转换器 |
| `engine/camel/RowBatchProcessor.java` | RowBatch 与 Camel Exchange 适配 |
| `engine/camel/CamelComponentRegistry.java` | Camel 组件注册表 |
| `config/CamelConfiguration.java` | Camel 上下文配置 |

### 修改文件

| 文件路径 | 修改内容 |
|---------|---------|
| `pom.xml` | 添加 camel-sql、camel-spring-boot 依赖 |
| `OrchComponents.java` | 组件标记支持的 Camel 组件 |
| `EngineSelector.java` | 支持选择 CamelRouteExecutor |
| `WorkflowConfiguration.java` | 注册 Camel 相关 Bean |

---

## Task 1: 添加 Camel 依赖和配置

**Files:**
- Modify: `backend/pom.xml`
- Create: `backend/src/main/java/com/example/governance/workflow/config/CamelConfiguration.java`

### pom.xml 添加依赖

```xml
<!-- Apache Camel 组件 -->
<dependency>
    <groupId>org.apache.camel.springboot</groupId>
    <artifactId>camel-spring-boot-starter</artifactId>
    <version>4.18.5</version>
</dependency>
<dependency>
    <groupId>org.apache.camel</groupId>
    <artifactId>camel-sql</artifactId>
    <version>4.18.5</version>
</dependency>
<dependency>
    <groupId>org.apache.camel</groupId>
    <artifactId>camel-jackson</artifactId>
    <version>4.18.5</version>
</dependency>
```

### CamelConfiguration.java

```java
package com.example.governance.workflow.config;

import org.apache.camel.CamelContext;
import org.apache.camel.spring.boot.CamelContextConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Apache Camel 配置
 */
@Configuration
public class CamelConfiguration {
    
    @Bean
    public CamelContextConfiguration camelContextConfiguration() {
        return new CamelContextConfiguration() {
            @Override
            public void beforeApplicationStart(CamelContext context) {
                // 配置 Camel 上下文
                context.setStreamCaching(true);  // 启用流缓存
                context.disableJMX();            // 禁用 JMX（生产环境可选）
            }
            
            @Override
            public void afterApplicationStart(CamelContext context) {
                // 启动后回调
            }
        };
    }
}
```

### 验收标准
1. pom.xml 修改完成
2. CamelConfiguration.java 创建完成
3. 编译通过
4. 提交代码

---

## Task 2: 创建 Camel Route 构建器

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/camel/RouteBuilder.java`

### RouteBuilder.java

```java
package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.JsonNode;

import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.model.RouteDefinition;

import java.util.*;

/**
 * 将 OrchDefinition 转换为 Camel Route
 */
public class OrchRouteBuilder extends RouteBuilder {
    
    private final OrchDefinition definition;
    private final Map<Long, javax.sql.DataSource> dataSources;
    private final Map<String, Object> variables;
    
    public OrchRouteBuilder(OrchDefinition definition, 
                            Map<Long, javax.sql.DataSource> dataSources,
                            Map<String, Object> variables) {
        this.definition = definition;
        this.dataSources = dataSources;
        this.variables = variables;
    }
    
    @Override
    public void configure() throws Exception {
        // 错误处理
        errorHandler(deadLetterChannel("log:dead?level=ERROR")
            .maximumRedeliveries(3)
            .redeliveryDelay(1000));
        
        // 分析 DAG 结构
        var chain = analyzeChain();
        
        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("需要完整的 source -> sink 链路");
        }
        
        // 构建路由
        String routeId = "orch-" + System.currentTimeMillis();
        
        RouteDefinition route = from("direct:" + routeId)
            .routeId(routeId);
        
        // Source 节点
        route = applySource(route, chain.source);
        
        // Transform 节点
        for (var transform : chain.transforms) {
            route = applyTransform(route, transform);
        }
        
        // Sink 节点
        route = applySink(route, chain.sink);
    }
    
    private RouteDefinition applySource(RouteDefinition route, OrchDefinition.Node source) {
        JsonNode cfg = source.config();
        String component = source.component();
        
        return switch (component) {
            case "source.mysql", "source.postgresql", "source.oracle" -> {
                long sourceId = cfg.path("sourceId").asLong();
                javax.sql.DataSource ds = dataSources.get(sourceId);
                
                String sql = buildSourceSql(cfg);
                
                // 使用 camel-sql 组件
                // 注册 DataSource 到 Camel 注册表
                String dsRef = "dataSource_" + sourceId;
                
                yield route
                    .to("sql:" + sql + "?dataSource=#" + dsRef + "&outputType=StreamList&fetchSize=5000")
                    .split(body()).streaming()  // 流式拆分
                    .aggregate(constant(true), new GroupedExchangeAggregationStrategy())
                        .completionSize(2000)   // 每 2000 行一批
                        .completionTimeout(5000)
                    .process(exchange -> {
                        // 转换为 RowBatch
                        List<Map<String, Object>> rows = exchange.getIn().getBody(List.class);
                        exchange.getIn().setBody(new RowBatch(extractColumns(rows), rows, 0, false));
                    });
            }
            default -> route;
        };
    }
    
    private RouteDefinition applyTransform(RouteDefinition route, OrchDefinition.Node transform) {
        String component = transform.component();
        JsonNode cfg = transform.config();
        
        return switch (component) {
            case "transform.filter" -> {
                String expression = cfg.path("expression").asText();
                yield route.filter(exchange -> {
                    RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                    // 应用过滤表达式
                    // ...
                    return true;
                });
            }
            case "transform.mask" -> route.process(exchange -> {
                RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                String field = cfg.path("field").asText();
                // 脱敏处理
                // ...
            });
            default -> route;
        };
    }
    
    private RouteDefinition applySink(RouteDefinition route, OrchDefinition.Node sink) {
        JsonNode cfg = sink.config();
        String component = sink.component();
        
        return switch (component) {
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> {
                long sourceId = cfg.path("sourceId").asLong();
                String table = cfg.path("table").asText();
                String writeMode = cfg.path("writeMode").asText("APPEND");
                
                // 构建 INSERT SQL
                String insertSql = buildInsertSql(table, writeMode);
                
                yield route
                    .process(exchange -> {
                        RowBatch batch = exchange.getIn().getBody(RowBatch.class);
                        // 转换为 camel-sql 需要的格式
                        exchange.getIn().setBody(batch.rows());
                    })
                    .to("sql:" + insertSql + "?dataSource=#dataSource_" + sourceId + "&batch=true");
            }
            default -> route;
        };
    }
    
    private String buildSourceSql(JsonNode cfg) {
        String readMode = cfg.path("readMode").asText("TABLE");
        if ("TABLE".equals(readMode)) {
            return "SELECT * FROM " + cfg.path("table").asText();
        }
        return cfg.path("sql").asText();
    }
    
    private String buildInsertSql(String table, String writeMode) {
        // 动态构建 INSERT SQL
        return "INSERT INTO " + table + " (:${headers.columns}) VALUES (:${body})";
    }
    
    private List<String> extractColumns(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) return List.of();
        return new ArrayList<>(rows.get(0).keySet());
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
```

### 验收标准
1. RouteBuilder.java 创建完成
2. 编译通过
3. 提交代码

---

## Task 3: 创建 CamelRouteExecutor

**Files:**
- Create: `backend/src/main/java/com/example/governance/workflow/engine/camel/CamelRouteExecutor.java`

### CamelRouteExecutor.java

```java
package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.*;

import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultRegistry;

import java.util.*;

/**
 * 基于 Camel Route 的执行器
 */
public final class CamelRouteExecutor implements TaskExecutor {
    
    public static final String ENGINE_ID = "CAMEL_ROUTE";
    
    private final CamelContext camelContext;
    
    public CamelRouteExecutor(CamelContext camelContext) {
        this.camelContext = camelContext;
    }
    
    @Override
    public String engineId() {
        return ENGINE_ID;
    }
    
    @Override
    public boolean canExecute(OrchDefinition definition) {
        // 检查所有组件是否有对应的 Camel 实现
        for (var node : definition.nodes) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty() || !hasCamelImplementation(component.get())) {
                return false;
            }
        }
        return true;
    }
    
    @Override
    public ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception {
        long startTime = System.currentTimeMillis();
        
        // 准备 DataSources
        Map<Long, javax.sql.DataSource> dataSources = new HashMap<>();
        // 从 context 获取 dataSources
        
        // 创建 RouteBuilder
        var routeBuilder = new OrchRouteBuilder(definition, dataSources, context.variables());
        
        // 添加路由到 CamelContext
        camelContext.addRoutes(routeBuilder);
        
        // 执行路由
        try (ProducerTemplate template = camelContext.createProducerTemplate()) {
            String routeId = "orch-" + startTime;
            template.sendBody("direct:" + routeId, null);
        }
        
        long duration = System.currentTimeMillis() - startTime;
        
        // 构建结果
        return new ExecutionResult(List.of(), Map.of());
    }
    
    @Override
    public long maxCapacity() {
        return Long.MAX_VALUE;
    }
    
    @Override
    public long recommendedThreshold() {
        return 10000;  // 1 万行以上推荐使用 Camel Route
    }
    
    private boolean hasCamelImplementation(OrchComponents.Component component) {
        String type = component.type();
        return switch (type) {
            case "source.mysql", "source.postgresql", "source.oracle" -> true;
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> true;
            case "transform.filter", "transform.mask", "transform.calc" -> true;
            // 未来可以添加更多
            // case "source.kafka" -> true;
            // case "sink.kafka" -> true;
            // case "sink.email" -> true;
            default -> false;
        };
    }
}
```

### 验收标准
1. CamelRouteExecutor.java 创建完成
2. 编译通过
3. 提交代码

---

## Task 4: 更新 EngineSelector

**Files:**
- Modify: `backend/src/main/java/com/example/governance/workflow/engine/EngineSelector.java`

### 修改要点

添加新的选择规则：
1. 如果包含仅轻量模式的组件 → `LightweightExecutor`
2. 如果所有组件都有 Camel 实现 → `CamelRouteExecutor`
3. 如果配置了 splitPk → `ParallelStreamingExecutor`
4. 如果所有组件支持流式 → `StreamingExecutor`
5. 默认 → `LightweightExecutor`

---

## Task 5: 集成测试

**Files:**
- Create: `backend/src/test/java/com/example/governance/workflow/engine/camel/CamelRouteExecutorTest.java`

### 测试内容

1. 简单 MySQL → MySQL 同步
2. 带过滤转换
3. 带脱敏转换
4. 性能对比

---

## Task 6: 更新 WorkflowConfiguration

**Files:**
- Modify: `backend/src/main/java/com/example/governance/workflow/WorkflowConfiguration.java`

### 修改要点

注册 `CamelRouteExecutor` Bean，更新 `CamelTaskRunner` 使用新的引擎选择器。

---

## 总结

完成以上 6 个 Task 后：

1. **Camel Route 执行器** - 基于 Camel 的执行引擎
2. **组件可扩展** - 添加新组件只需实现对应的 Camel Route
3. **生态利用** - 可使用 camel-kafka、camel-mail 等 300+ 组件
4. **向后兼容** - 现有 LightweightExecutor 保留

### 架构优势

| 特性 | 改造前 | 改造后 |
|-----|-------|-------|
| 新增 JDBC 组件 | 需要写 JdbcReader/Writer | 只需配置 Camel Route |
| 新增 Kafka 组件 | 不支持 | 添加 camel-kafka 依赖即可 |
| 新增邮件组件 | 不支持 | 添加 camel-mail 依赖即可 |
| 流式处理 | 手写 | Camel 内置 |
| 并发处理 | 手写 | Camel EIP 内置 |
| 错误处理 | 手写 | Camel DLQ 内置 |
