package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.HttpSourceFetcher;
import com.example.governance.workflow.HttpTargetGuard;
import com.example.governance.workflow.RunCancelContext;
import com.example.governance.workflow.DatabaseSyncExecutor;
import com.example.governance.workflow.FlowExpression;
import com.example.governance.workflow.SqlParameters;
import com.example.governance.workflow.WatermarkStore;
import com.example.governance.workflow.ExecutionSinks;
import com.example.governance.workflow.ValueConversion;
import com.example.governance.workflow.engine.ExecutionResult;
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
    private SourceRetryTracker sourceRetry;
    void setSourceRetry(SourceRetryTracker retry) { this.sourceRetry = retry; }
    private ExecutionSinks sinks;
    void setSinks(ExecutionSinks sinks) { this.sinks = sinks; }
    private final Set<String> startedNodes = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile String failureNode;
    public String failureNode() { return failureNode; }
    private void logStart(String id, String name) {
        if (sinks == null || !startedNodes.add(id)) return;
        sinks.logFor(id).log("INFO", "节点 " + id + " (" + name + ") 开始");
    }
    private void captureFailure(Exchange exchange) {
        Object current = exchange.getProperty("orch.currentNode");
        if (current != null) failureNode = String.valueOf(current);
    }
    private final java.util.concurrent.atomic.AtomicReference<Exception> failure = new java.util.concurrent.atomic.AtomicReference<>();
    public Exception failure() { return failure.get(); }
    private final List<String> boundDataSources = new ArrayList<>();
    public void unbindDataSources() {
        for (String name : boundDataSources) getContext().getRegistry().unbind(name);
        boundDataSources.clear();
    }
    public void verifyTarget() {
        var sink = definition.nodes.stream().filter(n -> OrchComponents.find(n.component()).map(c -> "SINK".equals(c.category())).orElse(false)).findFirst().orElseThrow();
        JsonNode cfg = sink.config();
        String table = cfg.path("table").asText();
        if (!table.matches(OrchDefinition.QUALIFIED)) throw new IllegalArgumentException("目标表名非法: " + table);
        var keys = new ArrayList<String>();
        for (JsonNode key : cfg.path("keyColumns")) keys.add(key.asText().toLowerCase(Locale.ROOT));
        DataSource ds = dataSources.get(cfg.path("sourceId").asLong());
        var connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(ds);
        try {
            var meta = connection.getMetaData();
            String[] parts = table.split("\\.");
            boolean mysql = meta.getDatabaseProductName().toLowerCase(Locale.ROOT).contains("mysql");
            String catalog = mysql ? (parts.length == 2 ? parts[0] : connection.getCatalog()) : null;
            String schema = mysql ? null : (parts.length == 2 ? parts[0] : connection.getSchema());
            String name = parts[parts.length - 1];
            if (meta.storesUpperCaseIdentifiers()) { name = name.toUpperCase(Locale.ROOT); if (schema != null) schema = schema.toUpperCase(Locale.ROOT); }
            else if (meta.storesLowerCaseIdentifiers()) { name = name.toLowerCase(Locale.ROOT); if (schema != null) schema = schema.toLowerCase(Locale.ROOT); }
            boolean found;
            try (var columns = meta.getColumns(catalog, schema, name, null)) { found = columns.next(); }
            if (!found) throw new IllegalArgumentException("目标表不存在或无法读取列信息: " + table);
            if ("UPSERT".equals(cfg.path("writeMode").asText("APPEND"))) DatabaseSyncExecutor.verifyUniqueKey(connection, table, keys);
        } catch (Exception ex) { throw new IllegalArgumentException("目标表校验失败: " + ex.getMessage(), ex); }
        finally { org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection, ds); }
    }
    private JdbcBatchSink batchSink;
    private HttpBatchSink httpSink;
    public void flushTarget() throws Exception {
        if (batchSink != null) batchSink.flush();
        if (httpSink != null) httpSink.flush();
    }
    private final RunCancelContext cancel;
    private void checkCancelled() throws InterruptedException {
        if (cancel != null && cancel.isCancelled()) throw new InterruptedException("手动停止");
    }
    private final Map<String, String[]> watermarkMax = new LinkedHashMap<>();
    public Map<String, String[]> watermarkMax() { return watermarkMax; }
    private final Map<String, long[]> cleanStats = new HashMap<>();
    public long[] cleanStats(String nodeId) { return cleanStats.get(nodeId); }
    private final int maxArtifactRows;
    private final boolean dryRun;
    private final int previewLimit;
    private final HttpTargetGuard httpTargetGuard;
    private long taskId;
    private String executionToken;
    public void setTaskIdentity(long taskId, String executionToken) {
        this.taskId = taskId;
        this.executionToken = executionToken;
    }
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
    private final Map<String, java.util.concurrent.atomic.AtomicLong> outputRows = new java.util.concurrent.ConcurrentHashMap<>();
    public long outputRows(String id) { return outputRows.getOrDefault(id, new java.util.concurrent.atomic.AtomicLong()).get(); }
    private void countOutput(String id) { outputRows.computeIfAbsent(id, key -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet(); }
    private final Map<String, java.util.concurrent.atomic.AtomicLong> rows = new java.util.concurrent.ConcurrentHashMap<>();
    public long rows(String nodeId) { return rows.getOrDefault(nodeId, new java.util.concurrent.atomic.AtomicLong()).get(); }
    private void count(String nodeId) { rows.computeIfAbsent(nodeId, k -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet(); }

    public OrchRouteBuilder(OrchDefinition definition,
                            Map<Long, DataSource> dataSources,
                            Map<String, Object> variables, boolean dryRun, int previewLimit) {
        this(definition, dataSources, variables, dryRun, previewLimit, null);
    }

    public OrchRouteBuilder(OrchDefinition definition, Map<Long, DataSource> dataSources,
                            Map<String, Object> variables, boolean dryRun, int previewLimit, RunCancelContext cancel) {
        this(definition, dataSources, variables, dryRun, previewLimit, cancel, 50000);
    }

    public OrchRouteBuilder(OrchDefinition definition, Map<Long, DataSource> dataSources,
                            Map<String, Object> variables, boolean dryRun, int previewLimit, RunCancelContext cancel, int maxArtifactRows) {
        this(definition, dataSources, variables, dryRun, previewLimit, cancel, maxArtifactRows, new HttpTargetGuard(""));
    }

    public OrchRouteBuilder(OrchDefinition definition, Map<Long, DataSource> dataSources,
                            Map<String, Object> variables, boolean dryRun, int previewLimit, RunCancelContext cancel,
                            int maxArtifactRows, HttpTargetGuard httpTargetGuard) {
        this.maxArtifactRows = maxArtifactRows > 0 ? maxArtifactRows : 50000;
        this.cancel = cancel;
        this.definition = definition;
        this.dataSources = dataSources;
        this.variables = variables;
        this.dryRun = dryRun;
        this.previewLimit = Math.max(0, Math.min(previewLimit, 1000));
        this.httpTargetGuard = httpTargetGuard == null ? new HttpTargetGuard("") : httpTargetGuard;
        this.routeId = "orch-" + UUID.randomUUID();
    }

    public String getRouteId() {
        return routeId;
    }

    @Override
    public void configure() throws Exception {
        // 分析 DAG 结构
        BranchPlan branchPlan = analyzeBranch();
        Chain chain = branchPlan == null ? analyzeChain() : new Chain(branchPlan.source(), branchPlan.sink(), List.of());
        if (sourceRetry != null && sourceRetry.remaining() > 0) {
            var policy = onException(Exception.class)
                .onWhen(exchange -> chain.source.id().equals(exchange.getProperty("orch.currentNode")) && Boolean.TRUE.equals(exchange.getProperty("orch.sourceQueryActive")) && (cancel == null || !cancel.isCancelled()))
                .maximumRedeliveries(sourceRetry.remaining())
                .redeliveryDelay(chain.source.retry().intervalSeconds() * 1000L)
                .maximumRedeliveryDelay(chain.source.retry().maxIntervalSeconds() * 1000L)
                .onRedelivery(exchange -> {
                    checkCancelled();
                    Exception cause = exchange.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);
                    if (cause == null) cause = new IllegalStateException("来源节点执行失败");
                    sourceRetry.next(cause);
                });
            if ("EXPONENTIAL".equals(chain.source.retry().backoff())) policy.useExponentialBackOff().backOffMultiplier(2);
            policy.process(exchange -> {
                Exception cause = exchange.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);
                if (cause != null) failure.compareAndSet(null, cause);
                captureFailure(exchange);
            }).log("处理失败：${exception.message}");
        }
        onException(Exception.class)
            .maximumRedeliveries(0)
            .process(exchange -> {
                Exception cause = exchange.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);
                if (cause != null) failure.compareAndSet(null, cause);
                captureFailure(exchange);
            })
            .log("处理失败：${exception.message}");

        if (chain.source == null || chain.sink == null) {
            throw new IllegalArgumentException("需要完整的 source -> sink 链路");
        }

        // 构建路由
        ProcessorDefinition<?> route = from("direct:" + routeId)
            .routeId(routeId);

        // Source 节点：使用 camel-sql 组件读取
        route = applySource(route, chain.source);

        if (branchPlan == null) {
            for (var transform : chain.transforms) route = addTransform(route, transform);
        } else {
            for (var transform : branchPlan.before()) route = addTransform(route, transform);
            var branch = branchPlan.branch();
            route = route.process(exchange -> {
                exchange.setProperty("orch.currentNode", branch.id());
                logStart(branch.id(), branch.name());
                count(branch.id()); countOutput(branch.id());
            });
            var choice = route.choice();
            boolean firstBranch = true;
            for (JsonNode rule : branch.config().path("rules")) {
                var expression = FlowExpression.parse(rule.path("expression").asText());
                boolean sampleThisBranch = firstBranch;
                firstBranch = false;
                ProcessorDefinition<?> path = choice.when(exchange -> Boolean.TRUE.equals(expression.eval(exchange.getIn().getBody(Map.class))))
                    .process(exchange -> { if (sampleThisBranch) sample(branch.id(), exchange); });
                for (var transform : branchPlan.paths().get(rule.path("key").asText())) path = addTransform(path, transform);
                path.endChoice();
            }
            boolean sampleDefault = firstBranch;
            ProcessorDefinition<?> other = choice.otherwise().process(exchange -> { if (sampleDefault) sample(branch.id(), exchange); });
            for (var transform : branchPlan.paths().get(branch.config().path("defaultKey").asText())) other = addTransform(other, transform);
            other.endChoice();
            route = choice.end().filter(exchange -> !Boolean.TRUE.equals(exchange.getProperty("orch.filtered")));
            var merge = branchPlan.merge();
            route = route.process(exchange -> {
                exchange.setProperty("orch.currentNode", merge.id());
                logStart(merge.id(), merge.name());
                count(merge.id()); countOutput(merge.id()); sample(merge.id(), exchange);
            });
            for (var transform : branchPlan.after()) route = addTransform(route, transform);
        }
        applySink(route, chain.sink);
    }

    private ProcessorDefinition<?> addTransform(ProcessorDefinition<?> route, OrchDefinition.Node transform) {
        var result = applyTransform(route.process(exchange -> {
            exchange.setProperty("orch.currentNode", transform.id());
            logStart(transform.id(), transform.name());
            count(transform.id());
        }), transform);
        return result.process(exchange -> { countOutput(transform.id()); sample(transform.id(), exchange); });
    }

    /**
     * Source 节点：使用 camel-sql 组件读取
     */
    private ProcessorDefinition<?> applySource(ProcessorDefinition<?> route, OrchDefinition.Node source) throws Exception {
        JsonNode cfg = source.config();
        String component = source.component();

        return switch (component) {
            case "source.mysql", "source.postgresql", "source.oracle", "source.sqlserver", "source.dameng", "source.kingbase" -> {
                yield applySqlRead(route, source, buildSourceSql(cfg), cfg.path("sourceId").asLong(),
                    cfg.path("fetchSize").asInt(500), true);
            }
            case "transform.sql" -> {
                String sql = cfg.path("sql").asText("");
                if (sql.isBlank()) throw new IllegalArgumentException("节点 " + source.id() + " 的 SQL 不能为空");
                if (!"SELECT".equals(cfg.path("sqlMode").asText("SELECT")))
                    throw new IllegalArgumentException("节点 " + source.id() + " 的 SQL 脚本不是 SELECT 模式，不能作为 Camel 来源");
                if (SqlParameters.hasMultipleStatements(sql))
                    throw new IllegalArgumentException("节点 " + source.id() + " 的 SQL 不允许多语句");
                if (!Set.of("SELECT", "WITH").contains(SqlParameters.firstKeyword(sql)))
                    throw new IllegalArgumentException("节点 " + source.id() + " 的查询 SQL 必须以 SELECT/WITH 开头");
                yield applySqlRead(route, source, sql, cfg.path("sourceId").asLong(), cfg.path("fetchSize").asInt(500), false);
            }
            case "source.http" -> {
                var fetcher = new HttpSourceFetcher(httpTargetGuard);
                var fetchCancel = cancel == null ? new RunCancelContext() : cancel;
                yield route
                    .process(exchange -> {
                        checkCancelled();
                        exchange.setProperty("orch.currentNode", source.id());
                        logStart(source.id(), source.name());
                        var fetched = fetcher.fetch(cfg, fetchCancel);
                        if (fetched.size() > maxArtifactRows) {
                            throw new IllegalArgumentException("节点 " + source.id() + " 输出超过内存交接上限 " + maxArtifactRows + " 行");
                        }
                        var normalized = new ArrayList<Map<String, Object>>(fetched.size());
                        for (var row : fetched) {
                            var lower = new LinkedHashMap<String, Object>();
                            row.forEach((key, value) -> lower.put(String.valueOf(key).toLowerCase(Locale.ROOT), value));
                            normalized.add(lower);
                        }
                        exchange.getIn().setBody(normalized);
                    })
                    .split(body()).streaming().stopOnException()
                    .process(exchange -> {
                        checkCancelled();
                        exchange.setProperty("orch.currentNode", source.id());
                        count(source.id()); countOutput(source.id()); sample(source.id(), exchange);
                    });
            }
            default -> throw new IllegalArgumentException("不支持的 Source 组件：" + component);
        };
    }

    /**
     * JDBC 读取流水线：source.* 与 SELECT 模式 transform.sql 共用。
     * trackWatermark=false 时不读取 transform.sql 不支持的增量水位配置。
     */
    private ProcessorDefinition<?> applySqlRead(ProcessorDefinition<?> route, OrchDefinition.Node source,
                                                String sql, long sourceId, int fetchSize,
                                                boolean trackWatermark) throws Exception {
        JsonNode cfg = source.config();
        DataSource ds = dataSources.get(sourceId);
        if (ds == null) {
            throw new IllegalArgumentException("数据源不存在：" + sourceId);
        }

        // 注册 DataSource 到 Camel 注册表
        String dsRef = routeId + "_source_" + sourceId;
        getContext().getRegistry().bind(dsRef, new CancellableDataSource(ds, cancel, source.timeoutSeconds(), fetchSize));
        boundDataSources.add(dsRef);

        var parsed = SqlParameters.parse(sql);
        Map<String, String> types = new HashMap<>();
        for (var variable : definition.variables) types.put(variable.name(), variable.type());
        types.put(OrchDefinition.BUILTIN_BUSINESS_DATE, "DATE");
        types.put("last_tie_breaker", "STRING");
        List<Object> parameters = new ArrayList<>();
        for (String name : parsed.names()) {
            if (!variables.containsKey(name)) throw new IllegalArgumentException("缺少参数值: " + name);
            parameters.add(SqlParameters.convert(types.get(name), variables.get(name), name));
        }

        // 使用 camel-sql 组件流式读取
        // outputType=StreamList: 返回 Stream<List<Map>>，支持大数据流式处理
        return route
            .log("Source: 执行 SQL: " + sql)
            .process(exchange -> {
                exchange.setProperty("orch.currentNode", source.id());
                exchange.setProperty("orch.sourceQueryActive", true);
                logStart(source.id(), source.name());
                exchange.getIn().setHeader("CamelSqlQuery", parsed.jdbcSql());
                exchange.getIn().setBody(parameters);
            })
            .to("sql:dummy?dataSource=#" + dsRef + "&outputType=StreamList&usePlaceholder=false")
            .process(exchange -> exchange.setProperty("orch.sourceQueryActive", false))
            .log("Source: 读取完成，结果类型：${body.getClass().getName}")
            // 流式拆分：每行一个 Exchange，内存恒定
            .split(body()).streaming().stopOnException()
            .process(exchange -> {
                checkCancelled();
                Map<?, ?> row = exchange.getIn().getBody(Map.class);
                if (row != null) {
                    Map<String, Object> normalized = new LinkedHashMap<>();
                    row.forEach((key, value) -> normalized.put(String.valueOf(key).toLowerCase(Locale.ROOT), ValueConversion.convert(value)));
                    exchange.getIn().setBody(normalized);
                    if (trackWatermark && cfg.path("incremental").asBoolean(false)) {
                        String field = cfg.path("watermarkColumn").asText("").toLowerCase(Locale.ROOT);
                        String tieField = cfg.path("tieBreakerColumn").asText("").toLowerCase(Locale.ROOT);
                        Object raw = normalized.get(field), rawTie = normalized.get(tieField);
                        String watermark = raw == null ? null : String.valueOf(raw);
                        String tie = rawTie == null ? null : String.valueOf(rawTie);
                        String[] current = watermarkMax.get(source.id());
                        if (watermark != null && (current == null || WatermarkStore.greater(watermark, tie, current[0], current[1]))) watermarkMax.put(source.id(), new String[]{watermark, tie});
                    }
                }
                count(source.id()); countOutput(source.id()); sample(source.id(), exchange);
            });
    }

    /**
     * Transform 节点：使用 Camel EIP
     */
    private ProcessorDefinition<?> applyTransform(ProcessorDefinition<?> route, OrchDefinition.Node transform) {
        String component = transform.component();
        JsonNode cfg = transform.config();

        return switch (component) {
            case "transform.filter" -> {
                var expression = FlowExpression.parse(cfg.path("expression").asText());
                // 使用与其他执行路径相同的表达式语义
                yield route.filter(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    boolean accepted = row != null && Boolean.TRUE.equals(expression.eval(row));
                    if (!accepted) exchange.setProperty("orch.filtered", true);
                    return accepted;
                });
            }
            case "transform.mask" -> {
                String field = cfg.path("field").asText().toLowerCase();
                // 使用 Camel process EIP
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        if (!row.containsKey(field)) throw new IllegalArgumentException("节点 " + transform.id() + " 上游缺少字段 " + field);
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
                var expression = FlowExpression.parse(cfg.path("expression").asText());
                yield route.process(exchange -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    if (row != null) {
                        if (row.containsKey(field)) throw new IllegalArgumentException("节点 " + transform.id() + " 计算字段已存在 " + field);
                        Map<String, Object> newRow = new LinkedHashMap<>(row);
                        Object value = expression.eval(row);
                        newRow.put(field, value);
                        exchange.getIn().setBody(newRow);
                    }
                });
            }
            case "transform.clean" -> {
                String skipKey = "orch.clean.skip." + transform.id();
                var seen = new HashMap<Integer, Set<List<Object>>>();
                long[] stats = new long[4];
                cleanStats.put(transform.id(), stats);
                yield route.process(exchange -> {
                    checkCancelled();
                    Map<String, Object> row = new LinkedHashMap<>(exchange.getIn().getBody(Map.class));
                    boolean skip = false;
                    int index = 0;
                    for (JsonNode op : cfg.path("operations")) {
                        List<String> fields = new ArrayList<>();
                        for (JsonNode field : op.path("fields")) fields.add(field.asText().toLowerCase(Locale.ROOT));
                        switch (op.path("op").asText()) {
                            case "TRIM" -> {
                                for (String field : fields) if (row.get(field) instanceof String value) {
                                    String trimmed = value.trim();
                                    if (!trimmed.equals(value)) { row.put(field, trimmed); stats[0]++; }
                                }
                            }
                            case "DROP_NULL" -> {
                                if (fields.stream().anyMatch(field -> row.get(field) == null)) { stats[1]++; skip = true; }
                            }
                            case "DEDUP" -> {
                                List<Object> key = fields.stream().map(row::get).toList();
                                Set<List<Object>> keys = seen.computeIfAbsent(index, ignored -> new HashSet<>());
                                if (!keys.add(key)) { stats[2]++; skip = true; }
                                else if (keys.size() > maxArtifactRows) throw new IllegalArgumentException("节点 " + transform.id() + " 去重状态超过内存上限 " + maxArtifactRows + " 行");
                            }
                            case "REGEX_REPLACE" -> {
                                String field = op.path("field").asText().toLowerCase(Locale.ROOT);
                                if (row.get(field) instanceof String value) {
                                    String replaced = java.util.regex.Pattern.compile(op.path("pattern").asText()).matcher(value).replaceAll(op.path("replacement").asText(""));
                                    if (!replaced.equals(value)) { row.put(field, replaced); stats[3]++; }
                                }
                            }
                            default -> throw new IllegalArgumentException("未知清洗步骤: " + op.path("op").asText());
                        }
                        if (skip) break;
                        index++;
                    }
                    exchange.setProperty(skipKey, skip);
                    if (skip) exchange.setProperty("orch.filtered", true);
                    if (!skip) exchange.getIn().setBody(row);
                }).filter(exchange -> !Boolean.TRUE.equals(exchange.getProperty(skipKey)));
            }
            case "transform.field-map" -> {
                String skipKey = "orch.mapping.skip." + transform.id();
                yield route.process(exchange -> {
                    Map<String, Object> row = exchange.getIn().getBody(Map.class);
                    Map<String, Object> mapped = new LinkedHashMap<>();
                    boolean skip = false;
                    for (JsonNode m : cfg.path("mappings")) {
                        String from = m.path("from").textValue().toLowerCase(Locale.ROOT);
                        String to = m.path("to").textValue().toLowerCase(Locale.ROOT);
                        Object value = row.get(from);
                        if (value == null && m.has("defaultValue") && !m.path("defaultValue").isNull()) value = m.path("defaultValue").asText();
                        try {
                            mapped.put(to, ValueConversion.convertType(value, m.path("targetType").asText("STRING")));
                        } catch (RuntimeException ex) {
                            String onError = m.path("onError").asText("FAIL");
                            if ("FAIL".equals(onError)) throw new IllegalArgumentException("节点 " + transform.id() + " 字段 " + from + " 转换失败: " + ex.getMessage(), ex);
                            if ("SKIP_ROW".equals(onError)) { skip = true; break; }
                            mapped.put(to, null);
                        }
                    }
                    exchange.setProperty(skipKey, skip);
                    if (skip) exchange.setProperty("orch.filtered", true);
                    if (!skip) exchange.getIn().setBody(mapped);
                }).filter(exchange -> !Boolean.TRUE.equals(exchange.getProperty(skipKey)));
            }
            default -> throw new IllegalArgumentException("不支持的 Transform 组件：" + component + "（节点 " + transform.id() + "）");
        };
    }

    /**
     * Sink 节点：在目标事务中执行有界 JDBC 批量写入。
     */
    private ProcessorDefinition<?> applySink(ProcessorDefinition<?> route, OrchDefinition.Node sink) throws Exception {
        JsonNode cfg = sink.config();
        String component = sink.component();
        route = route.process(exchange -> {
            exchange.setProperty("orch.currentNode", sink.id());
            logStart(sink.id(), sink.name());
            checkCancelled();
            count(sink.id()); sample(sink.id(), exchange);
        });
        if (dryRun) return route;

        return switch (component) {
            case "sink.mysql", "sink.postgresql", "sink.oracle", "sink.sqlserver", "sink.dameng", "sink.kingbase" -> {
                long sourceId = cfg.path("sourceId").asLong();
                DataSource ds = dataSources.get(sourceId);
                if (ds == null) {
                    throw new IllegalArgumentException("数据源不存在：" + sourceId);
                }

                // 注册 DataSource
                String dsRef = routeId + "_sink_" + sourceId;
                getContext().getRegistry().bind(dsRef, ds);
                boundDataSources.add(dsRef);

                String table = cfg.path("table").asText();
                if ("UPSERT".equals(cfg.path("writeMode").asText("APPEND"))) {
                    List<String> keys = new ArrayList<>();
                    for (JsonNode key : cfg.path("keyColumns")) keys.add(key.asText().toLowerCase(Locale.ROOT));
                    if (keys.isEmpty() || keys.stream().anyMatch(key -> !key.matches(OrchDefinition.IDENT)) || new HashSet<>(keys).size() != keys.size()) {
                        throw new IllegalArgumentException("UPSERT 唯一键字段非法");
                    }
                    var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
                    yield route.process(exchange -> {
                        checkCancelled();
                        Map<String, Object> row = exchange.getIn().getBody(Map.class);
                        List<String> columns = new ArrayList<>(row.keySet());
                        if (columns.isEmpty() || columns.stream().anyMatch(col -> !col.matches(OrchDefinition.IDENT))) throw new IllegalArgumentException("目标列名非法");
                        for (String key : keys) if (!row.containsKey(key) || row.get(key) == null) throw new IllegalArgumentException("节点 " + sink.id() + " 主键值为空或字段不存在 " + key);
                        List<String> nonKeys = columns.stream().filter(col -> !keys.contains(col)).toList();
                        String assignments = nonKeys.isEmpty() ? keys.get(0) + "=" + keys.get(0) : nonKeys.stream().map(col -> col + "=?").collect(java.util.stream.Collectors.joining(","));
                        String where = keys.stream().map(key -> key + "=?").collect(java.util.stream.Collectors.joining(" AND "));
                        List<Object> args = new ArrayList<>();
                        for (String col : nonKeys) args.add(row.get(col));
                        for (String key : keys) args.add(row.get(key));
                        int changed = jdbc.update("UPDATE " + table + " SET " + assignments + " WHERE " + where, args.toArray());
                        if (changed > 1) throw new IllegalStateException("节点 " + sink.id() + " 主键匹配多行");
                        if (changed == 0) {
                            String placeholders = String.join(",", Collections.nCopies(columns.size(), "?"));
                            jdbc.update("INSERT INTO " + table + " (" + String.join(",", columns) + ") VALUES (" + placeholders + ")", columns.stream().map(row::get).toArray());
                        }
                    });
                }

                batchSink = new JdbcBatchSink(ds, table, cfg.path("batchSize").asInt(500), sink.timeoutSeconds(), cancel);
                yield route.process(exchange -> batchSink.add(exchange.getIn().getBody(Map.class)));
            }
            case "sink.http" -> {
                httpSink = new HttpBatchSink(sink.id(), cfg, taskId, executionToken, httpTargetGuard, cancel);
                yield route.process(exchange -> httpSink.add(exchange.getIn().getBody(Map.class)));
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

    public boolean supportsChain() {
        try { if (analyzeBranch() != null) return true; analyzeChain(); return true; }
        catch (RuntimeException ex) { return false; }
    }

    /** 返回当前图不能被 Camel 路由编译的具体原因；可编译时返回 null。 */
    public String unsupportedGraphReason() {
        try { if (analyzeBranch() != null) return null; analyzeChain(); return null; }
        catch (RuntimeException ex) { return rootMessage(ex); }
    }

    /**
     * 取最内侧异常文本。Camel 把节点内异常包成
     * "Exception occurred during execution on the exchange: ..."，原始原因在 cause 链末尾，
     * 只用 getMessage() 会丢掉唯一可定位的信息。
     */
    public static String rootMessage(Throwable error) {
        if (error == null) return null;
        String message = error.getMessage();
        for (Throwable cause = error.getCause(); cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            String next = cause.getMessage();
            if (next != null && !next.isBlank()) message = next;
            else if (message == null || message.isBlank()) message = next;
        }
        if (message == null || message.isBlank()) return error.getClass().getSimpleName();
        return message;
    }

    /** Supports one branch that reconverges at one merge and one transactional sink. */
    private BranchPlan analyzeBranch() {
        var branches = definition.nodes.stream().filter(n -> "control.branch".equals(n.component())).toList();
        var merges = definition.nodes.stream().filter(n -> "control.merge".equals(n.component())).toList();
        if (branches.isEmpty() && merges.isEmpty()) return null;
        if (branches.size() != 1 || merges.size() != 1 || definition.edges.stream().anyMatch(e -> !"DATA".equals(e.kind()))) throw new IllegalArgumentException("不支持的分支结构");
        definition.topoOrder();
        var sources = definition.nodes.stream().filter(n -> OrchComponents.find(n.component()).map(c -> "SOURCE".equals(c.category())).orElse(false)).toList();
        var sinks = definition.nodes.stream().filter(n -> OrchComponents.find(n.component()).map(c -> "SINK".equals(c.category())).orElse(false)).toList();
        if (sources.size() != 1 || sinks.size() != 1) throw new IllegalArgumentException("分支路由需要单个来源和目标");
        var source = sources.get(0); var sink = sinks.get(0); var branch = branches.get(0); var merge = merges.get(0);
        if (!"UNION".equals(merge.config().path("strategy").asText("UNION"))) throw new IllegalArgumentException("不支持的汇聚策略");
        Set<String> visited = new HashSet<>(); visited.add(source.id()); visited.add(branch.id()); visited.add(merge.id()); visited.add(sink.id());
        List<OrchDefinition.Node> before = walkLinear(source.id(), branch.id(), visited);
        Map<String, List<OrchDefinition.Node>> paths = new LinkedHashMap<>();
        var ports = new ArrayList<String>();
        if (!branch.config().path("rules").isArray() || branch.config().path("rules").isEmpty()) throw new IllegalArgumentException("分支规则不能为空");
        for (JsonNode rule : branch.config().path("rules")) ports.add(rule.path("key").asText());
        ports.add(branch.config().path("defaultKey").asText());
        if (ports.stream().anyMatch(String::isBlank) || new HashSet<>(ports).size() != ports.size()) throw new IllegalArgumentException("分支端口非法");
        var branchEdges = definition.edges.stream().filter(e -> e.from().equals(branch.id())).toList();
        if (branchEdges.size() != ports.size()) throw new IllegalArgumentException("分支端口必须连接汇聚");
        List<String> signature = null;
        for (String port : ports) {
            var matching = branchEdges.stream().filter(e -> e.fromPort().equals(port)).toList();
            if (matching.size() != 1) throw new IllegalArgumentException("分支端口必须只有一条连线");
            var path = walkPath(matching.get(0).to(), merge.id(), visited);
            var current = schemaSignature(path);
            if (signature != null && !signature.equals(current)) throw new IllegalArgumentException("分支输出结构暂不一致");
            signature = current;
            paths.put(port, path);
        }
        if (definition.edges.stream().filter(e -> e.to().equals(merge.id())).count() != ports.size()) throw new IllegalArgumentException("汇聚输入不完整");
        List<OrchDefinition.Node> after = walkLinear(merge.id(), sink.id(), visited);
        if (!"APPEND".equals(sink.config().path("writeMode").asText("APPEND"))) throw new IllegalArgumentException("分支汇聚后的 UPSERT 顺序尚不兼容");
        for (var node : after) if ("transform.clean".equals(node.component())) {
            for (JsonNode op : node.config().path("operations")) if ("DEDUP".equals(op.path("op").asText())) throw new IllegalArgumentException("分支汇聚后去重顺序尚不兼容");
        }
        if (visited.size() != definition.nodes.size() || definition.edges.stream().anyMatch(e -> e.to().equals(source.id()) || e.from().equals(sink.id()))) throw new IllegalArgumentException("存在未连接节点");
        return new BranchPlan(source, sink, branch, merge, before, paths, after);
    }

    private List<OrchDefinition.Node> walkLinear(String start, String end, Set<String> visited) {
        var edges = definition.edges.stream().filter(e -> e.from().equals(start)).toList();
        if (edges.size() != 1) throw new IllegalArgumentException("链路必须只有一个下游");
        return walkPath(edges.get(0).to(), end, visited);
    }

    private List<OrchDefinition.Node> walkPath(String current, String end, Set<String> visited) {
        List<OrchDefinition.Node> nodes = new ArrayList<>();
        while (!current.equals(end)) {
            var node = definition.node(current).orElseThrow();
            if (!visited.add(current) || !OrchComponents.find(node.component()).map(c -> "TRANSFORM".equals(c.category())).orElse(false)) throw new IllegalArgumentException("分支路径非法");
            String nodeId = current;
            if (definition.edges.stream().filter(e -> e.to().equals(nodeId)).count() != 1) throw new IllegalArgumentException("分支节点输入不唯一");
            var edges = definition.edges.stream().filter(e -> e.from().equals(nodeId)).toList();
            if (edges.size() != 1) throw new IllegalArgumentException("分支节点输出不唯一");
            nodes.add(node); current = edges.get(0).to();
        }
        return nodes;
    }

    private List<String> schemaSignature(List<OrchDefinition.Node> nodes) {
        List<String> signature = new ArrayList<>();
        for (var node : nodes) {
            if ("transform.calc".equals(node.component())) signature.add("calc:" + node.config().path("field").asText().toLowerCase(Locale.ROOT));
            if ("transform.field-map".equals(node.component())) {
                var fields = new ArrayList<String>();
                for (JsonNode mapping : node.config().path("mappings")) fields.add(mapping.path("to").asText().toLowerCase(Locale.ROOT));
                signature.add("map:" + fields);
            }
        }
        return signature;
    }
    private record BranchPlan(OrchDefinition.Node source, OrchDefinition.Node sink, OrchDefinition.Node branch, OrchDefinition.Node merge,
                              List<OrchDefinition.Node> before, Map<String, List<OrchDefinition.Node>> paths, List<OrchDefinition.Node> after) {}

    private Chain analyzeChain() {
        List<OrchDefinition.Node> ordered = new ArrayList<>();
        for (String id : definition.topoOrder().keySet()) {
            ordered.add(definition.node(id).orElseThrow());
        }
        if (ordered.size() < 2 || definition.edges.size() != ordered.size() - 1) {
            throw new IllegalArgumentException("Camel 路由目前只支持单条完整链路");
        }
        for (int i = 0; i < ordered.size() - 1; i++) {
            String from = ordered.get(i).id();
            String to = ordered.get(i + 1).id();
            if (definition.edges.stream().noneMatch(e -> "DATA".equals(e.kind()) && e.from().equals(from) && e.to().equals(to))) {
                throw new IllegalArgumentException("Camel 路由目前只支持单条完整数据链路");
            }
        }
        OrchDefinition.Node source = ordered.get(0);
        OrchDefinition.Node sink = ordered.get(ordered.size() - 1);
        String sourceCategory = OrchComponents.find(source.component()).orElseThrow().category();
        if ((!"SOURCE".equals(sourceCategory) && !isSqlSelectTrigger(source)) ||
            !"SINK".equals(OrchComponents.find(sink.component()).orElseThrow().category())) {
            throw new IllegalArgumentException("需要完整的 source -> sink 链路");
        }
        List<OrchDefinition.Node> transforms = new ArrayList<>();
        for (var node : ordered.subList(1, ordered.size() - 1)) {
            if (!"TRANSFORM".equals(OrchComponents.find(node.component()).orElseThrow().category())) {
                throw new IllegalArgumentException("Camel 路由中间节点必须是转换组件");
            }
            transforms.add(node);
        }
        return new Chain(source, sink, transforms);
    }

    private static boolean isSqlSelectTrigger(OrchDefinition.Node node) {
        return "transform.sql".equals(node.component())
            && "SELECT".equals(node.config().path("sqlMode").asText("SELECT"));
    }

    private record Chain(OrchDefinition.Node source, OrchDefinition.Node sink, List<OrchDefinition.Node> transforms) {}

}
