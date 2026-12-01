package com.example.governance.workflow;

import com.example.governance.workflow.engine.*;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;
import com.example.governance.workflow.catalog.ComponentCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.CamelContext;
import org.apache.camel.impl.DefaultCamelContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/** Runs only pre-authorized ORCH definitions. Connections are resolved by a trusted provider. */
public final class CamelTaskRunner implements WorkflowWorker.TaskRunner, AutoCloseable {
    @FunctionalInterface public interface DataSourceProvider { DataSource get(long sourceId) throws Exception; }
    public static final int DEFAULT_MAX_ARTIFACT_ROWS = 50000;
    public record RunRequest(long taskId, Long runId, LocalDate businessDate, Map<String, Object> variables, boolean dryRun) {}

    private final DataSourceProvider provider;
    private final EngineSelector engineSelector;
    private final WatermarkStore watermarks;
    private final int maxArtifactRows;
    private final ComponentCatalog componentCatalog;
    private final CamelContext camelContext;
    private final boolean ownsCamelContext;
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

        if (camelContext == null) {
            var owned = new DefaultCamelContext();
            owned.start();
            this.camelContext = owned;
            this.ownsCamelContext = true;
        } else {
            this.camelContext = camelContext;
            this.ownsCamelContext = false;
        }

        // 生产路径只允许 Camel：Camel 不支持的定义在校验/启动阶段明确拒绝。
        if (engineSelector == null) {
            var camelRoute = new CamelRouteExecutor(this.camelContext, provider, guard);
            this.engineSelector = new EngineSelector(List.<TaskExecutor>of(camelRoute));
        } else {
            this.engineSelector = engineSelector;
        }
    }

    @Override public void execute(TaskVersionStore.Version task, LocalDate businessDate) throws Exception { execute(task, businessDate, new RunCancelContext(), ExecutionSinks.NOOP); }
    public void execute(TaskVersionStore.Version task, LocalDate businessDate, RunCancelContext cancel) throws Exception { execute(task, businessDate, cancel, ExecutionSinks.NOOP); }
    @Override public void execute(TaskVersionStore.Version task, LocalDate businessDate, RunCancelContext cancel, ExecutionSinks sinks) throws Exception {
        execute(task, new RunRequest(task.taskId(), null, businessDate, Map.of(), false), cancel, sinks, null, 0, maxArtifactRows);
    }

    /** The same selector used by execution, exposed for validated editor definitions. */
    public String executionEngine(OrchDefinition definition) { return executionSelection(definition).explanation().engineId(); }

    /** 校验/运行时共用：同时返回实际执行器和未选择 Camel 的原因。 */
    public EngineSelector.Selection executionSelection(OrchDefinition definition) {
        return engineSelector.selectDetailed(definition);
    }

    /** Cheap preflight for pinned tasks; execution repeats it using a fresh snapshot. */
    public void requireExecutableComponents(TaskVersionStore.Version task) {
        if (task == null || !"ORCH".equals(task.type())) throw new IllegalArgumentException("Unsupported task type");
        try {
            var definition = OrchDefinition.parse(mapper.readTree(task.configuration()));
            definition.requireExecutableComponents(componentCatalog == null ? null : componentCatalog.snapshot());
            var selection = engineSelector.selectDetailed(definition);
            if (selection.executor() == null) {
                throw new IllegalArgumentException("当前任务暂不支持 Camel 执行：" + selection.explanation().reasonText());
            }
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("Invalid task configuration", ex);
        }
    }

    /** Full execution entry: run context, per-node state sink, dry-run preview limit and artifact cap. */
    public ExecutionResult execute(TaskVersionStore.Version task, RunRequest ctx, RunCancelContext cancel, ExecutionSinks sinks,
                        ExecutionContext.NodeStateSink nodeSink, int previewLimit, int maxRows) throws Exception {
        JsonNode config = mapper.readTree(task.configuration());
        if (config == null || !config.isObject() || ctx.businessDate() == null) throw new IllegalArgumentException("Invalid task configuration");
        if (!"ORCH".equals(task.type())) throw new IllegalArgumentException("Unsupported task type");
        var definition = OrchDefinition.parse(config);
        definition.requireExecutableComponents(componentCatalog == null ? null : componentCatalog.snapshot());

        // 选择执行引擎，并把选择原因写进本次运行日志，避免静默回退难以排查。
        var selected = engineSelector.selectDetailed(definition);
        TaskExecutor executor = selected.executor();
        if (executor == null) {
            throw new IllegalArgumentException("当前任务暂不支持 Camel 执行：" + selected.explanation().reasonText());
        }
        if (sinks.log() != null) {
            var explanation = selected.explanation();
            sinks.log().log("INFO", "执行引擎：" + engineName(explanation) + "；" + explanation.reasonText());
        }

        // 构建执行上下文
        var execCtx = new ExecutionContext(
            ctx.taskId(), ctx.runId(), ctx.businessDate(), ctx.variables(), ctx.dryRun(),
            provider, cancel, sinks,
            nodeSink != null ? nodeSink : ExecutionContext.noopNodeSink(),
            previewLimit, maxRows > 0 ? maxRows : maxArtifactRows, watermarks
        );

        // 执行
        ExecutionResult result = executor.execute(definition, execCtx);

        return result;
    }

    private static String engineName(EngineSelection explanation) {
        return "CAMEL_ROUTE".equals(explanation.engineId()) ? "Apache Camel" : "不支持";
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseVariables(String parametersJson) {
        if (parametersJson == null || parametersJson.isBlank()) return Map.of();
        try { return new ObjectMapper().readValue(parametersJson, LinkedHashMap.class); }
        catch (java.io.IOException ex) { throw new IllegalArgumentException("运行参数解析失败"); }
    }

    @Override public void close() throws Exception {
        if (ownsCamelContext && camelContext != null) camelContext.stop();
    }
}
