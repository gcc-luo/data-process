package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;

import java.util.List;
import java.util.Optional;

/** Camel 是唯一执行引擎；不支持的完整定义返回 UNSUPPORTED，由调用方拒绝运行。 */
public final class EngineSelector {

    public record Selection(TaskExecutor executor, EngineSelection explanation) {}

    private final List<TaskExecutor> executors;

    public EngineSelector(List<TaskExecutor> executors) {
        this.executors = executors;
    }
    
    /**
     * 根据定义选择最合适的执行引擎
     */
    public TaskExecutor select(OrchDefinition definition) {
        var selection = selectDetailed(definition);
        if (selection.executor() == null) {
            throw new IllegalArgumentException("当前任务暂不支持 Camel 执行：" + selection.explanation().reasonText());
        }
        return selection.executor();
    }

    /** 选择执行器，并说明为什么没有使用 Camel。 */
    public Selection selectDetailed(OrchDefinition definition) {
        var camel = findExecutor(CamelRouteExecutor.ENGINE_ID);
        if (camel.isEmpty()) {
            return new Selection(null, new EngineSelection(
                    "UNSUPPORTED", false, "CAMEL_UNAVAILABLE", "未配置 Camel 执行器"));
        }
        var check = camel.get().inspect(definition);
        if (check.supported()) {
            return new Selection(camel.get(), check);
        }
        return new Selection(null, new EngineSelection(
                "UNSUPPORTED", false, check.reasonCode(), check.reasonText()));
    }

    private Optional<TaskExecutor> findExecutor(String engineId) {
        return executors.stream()
            .filter(e -> engineId.equals(e.engineId()))
            .findFirst();
    }
    
}
