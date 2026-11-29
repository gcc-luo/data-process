package com.example.governance.workflow.engine;

import com.example.governance.workflow.CamelTaskRunner.DataSourceProvider;
import com.example.governance.workflow.ExecutionSinks;
import com.example.governance.workflow.RunCancelContext;
import com.example.governance.workflow.WatermarkStore;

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
