package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;

import java.util.List;
import java.util.Optional;

/** 迁移期间优先选择能够完整执行当前定义的 Camel 引擎，否则使用兼容执行器。 */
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
        return findExecutor(CamelRouteExecutor.ENGINE_ID)
            .filter(executor -> executor.canExecute(definition))
            .orElse(defaultExecutor);
    }

    private Optional<TaskExecutor> findExecutor(String engineId) {
        return executors.stream()
            .filter(e -> engineId.equals(e.engineId()))
            .findFirst();
    }
    
}
