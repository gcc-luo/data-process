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
