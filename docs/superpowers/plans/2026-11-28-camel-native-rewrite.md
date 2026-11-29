# Camel 原生组件完全重写计划

> **目标**：用 Apache Camel 原生组件完全替代手写逻辑，充分利用 Camel 生态

## 改造清单

### 1. 数据库读写 → camel-sql 组件

**改造前（手写）：**
```java
try (var reader = new JdbcStreamingReader(ds, sql, params, fetchSize, cancel)) {
    reader.open();
    reader.readBatches(2000, batches::add);
}
```

**改造后（Camel 原生）：**
```java
from("direct:source")
    .to("sql:${header.sql}?dataSource=#ds&outputType=StreamList&fetchSize=5000")
    .split(body()).streaming()  // Camel 内置流式拆分
```

### 2. 流式处理 → Camel StreamCaching + streaming()

**改造前（手写）：**
```java
reader.readBatches(batchSize, batch -> { ... });
```

**改造后（Camel 原生）：**
```java
.split(body()).streaming()  // 自动流式处理，内存恒定
```

### 3. 并发 → Camel threads() EIP

**改造前（手写）：**
```java
ExecutorService pool = Executors.newFixedThreadPool(4);
pool.submit(() -> { ... });
```

**改造后（Camel 原生）：**
```java
.threads(4)  // Camel 内置线程池
```

### 4. 背压 → Camel throttle() + 有界队列

**改造前（手写）：**
```java
BatchQueue queue = new BatchQueue(8);
queue.put(batch);  // 阻塞
```

**改造后（Camel 原生）：**
```java
.throttle(100).timePeriodMillis(1000)  // 限速
```

### 5. 表达式 → Camel Simple/OGNL 语言

**改造前（手写）：**
```java
if (expression.contains(">=")) {
    // 手写解析
}
```

**改造后（Camel 原生）：**
```java
.filter(simple("${body.amount} >= 1000"))  // Camel Simple 语言
```

### 6. 类型转换 → Camel TypeConverter

**改造前（手写）：**
```java
if (value instanceof BigDecimal bd) { ... }
```

**改造后（Camel 原生）：**
```java
exchange.getIn().getBody(Integer.class);  // 自动转换
```

### 7. 错误处理 → Camel onException + DLQ

**改造前（手写）：**
```java
try { ... } catch (Exception e) { ... }
```

**改造后（Camel 原生）：**
```java
onException(SQLException.class)
    .maximumRedeliveries(3)
    .to("log:error");
```

---

## 实施步骤

### Phase 1: camel-sql 集成（核心）
1. 重写 Source 节点：用 `camel-sql` + `outputType=StreamList`
2. 重写 Sink 节点：用 `camel-sql` + `batch=true`
3. 验证流式读取和批量写入

### Phase 2: Camel EIP 集成
4. 用 `.split().streaming()` 替代手写流式
5. 用 `.threads()` 替代手写线程池
6. 用 `.aggregate()` 替代手写批次聚合

### Phase 3: Camel 表达式语言
7. 用 Simple 语言替代手写 FlowExpression
8. 支持过滤、计算等表达式

### Phase 4: 完整测试
9. 端到端测试
10. 性能对比测试

---

## 验收标准

1. **完全移除手写组件**：
   - 删除 `JdbcStreamingReader.java`
   - 删除 `JdbcBatchWriter.java`
   - 删除 `RangeSplitter.java`
   - 删除 `BatchQueue.java`

2. **完全使用 Camel 原生**：
   - 数据库读写：camel-sql
   - 流式处理：streaming()
   - 并发：threads()
   - 表达式：Simple/OGNL

3. **功能完整**：
   - Source → Transform → Sink 完整链路
   - 支持过滤、脱敏、计算等转换
   - 支持大批量数据（10万行+）

4. **性能达标**：
   - 10万行同步 < 30秒
   - 内存占用恒定
