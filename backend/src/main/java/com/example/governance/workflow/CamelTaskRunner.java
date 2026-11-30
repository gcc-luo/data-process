package com.example.governance.workflow;

import com.example.governance.workflow.engine.*;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;
import com.example.governance.workflow.catalog.ComponentCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.CamelContext;
import java.time.LocalDate;
import java.util.ArrayList;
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
    private final ComponentCatalog componentCatalog;
    private final ObjectMapper mapper = new ObjectMapper();

    public CamelTaskRunner(DataSourceProvider provider) throws Exception {
        this(provider, null, new HttpTargetGuard(""), DEFAULT_MAX_ARTIFACT_ROWS, null);
    }

    public CamelTaskRunner(DataSourceProvider provider, WatermarkStore watermarks, HttpTargetGuard guard, int maxArtifactRows) throws Exception {
        this(provider, watermarks, guard, maxArtifactRows, null);
    }

    public CamelTaskRunner(DataSourceProvider provider, WatermarkStore watermarks, HttpTargetGuard guard,
                           int maxArtifactRows, EngineSelector engineSelector) throws Exception {
        this(provider, watermarks, guard, maxArtifactRows, engineSelector, null);
    }

    public CamelTaskRunner(DataSourceProvider provider, WatermarkStore watermarks, HttpTargetGuard guard,
                           int maxArtifactRows, EngineSelector engineSelector, CamelContext camelContext) throws Exception {
        this(provider, watermarks, guard, maxArtifactRows, engineSelector, camelContext, null);
    }

    public CamelTaskRunner(DataSourceProvider provider, WatermarkStore watermarks, HttpTargetGuard guard,
                           int maxArtifactRows, EngineSelector engineSelector, CamelContext camelContext,
                           ComponentCatalog componentCatalog) throws Exception {
        this.provider = provider;
        this.watermarks = watermarks;
        this.maxArtifactRows = maxArtifactRows;
        this.componentCatalog = componentCatalog;
        sql = new SqlTaskExecutor();

        // 如果未提供引擎选择器，创建默认的（包含所有引擎）
        if (engineSelector == null) {
            var lightweight = new LightweightExecutor(sql, guard, maxArtifactRows);
            var camelRoute = camelContext != null 
                ? new CamelRouteExecutor(camelContext, provider, guard)
                : null;
            
            var executors = new ArrayList<TaskExecutor>();
            executors.add(lightweight);
            if (camelRoute != null) {
                executors.add(camelRoute);
            }
            
            this.engineSelector = new EngineSelector(executors, lightweight);
        } else {
            this.engineSelector = engineSelector;
        }
    }

    @Override public void execute(TaskVersionStore.Version task, LocalDate businessDate) throws Exception { execute(task, businessDate, new RunCancelContext(), ExecutionSinks.NOOP); }
    public void execute(TaskVersionStore.Version task, LocalDate businessDate, RunCancelContext cancel) throws Exception { execute(task, businessDate, cancel, ExecutionSinks.NOOP); }
    @Override public void execute(TaskVersionStore.Version task, LocalDate businessDate, RunCancelContext cancel, ExecutionSinks sinks) throws Exception {
        execute(task, new OrchTaskExecutor.Context(task.taskId(), null, businessDate, Map.of(), false), cancel, sinks, null, 0, maxArtifactRows);
    }

    /** The same selector used by execution, exposed for validated editor definitions. */
    public String executionEngine(OrchDefinition definition) { return engineSelector.select(definition).engineId(); }

    /** Cheap preflight for pinned tasks; execution repeats it using a fresh snapshot. */
    public void requireExecutableComponents(TaskVersionStore.Version task) {
        if (task == null || !"ORCH".equals(task.type())) throw new IllegalArgumentException("Unsupported task type");
        try {
            var definition = OrchDefinition.parse(mapper.readTree(task.configuration()));
            definition.requireExecutableComponents(componentCatalog == null ? null : componentCatalog.snapshot());
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("Invalid task configuration", ex);
        }
    }

    /** Full execution entry: run context, per-node state sink, dry-run preview limit and artifact cap. */
    public OrchTaskExecutor.Outcome execute(TaskVersionStore.Version task, OrchTaskExecutor.Context ctx, RunCancelContext cancel, ExecutionSinks sinks,
                        OrchTaskExecutor.NodeSink nodeSink, int previewLimit, int maxRows) throws Exception {
        JsonNode config = mapper.readTree(task.configuration());
        if (config == null || !config.isObject() || ctx.businessDate() == null) throw new IllegalArgumentException("Invalid task configuration");
        if (!"ORCH".equals(task.type())) throw new IllegalArgumentException("Unsupported task type");
        var definition = OrchDefinition.parse(config);
        definition.requireExecutableComponents(componentCatalog == null ? null : componentCatalog.snapshot());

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
