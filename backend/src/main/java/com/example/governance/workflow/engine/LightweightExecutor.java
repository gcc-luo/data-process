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
        return definition.nodes.stream()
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
