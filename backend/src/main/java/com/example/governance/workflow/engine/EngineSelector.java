package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;

import java.util.List;
import java.util.Optional;

/**
 * 引擎选择策略：根据编排定义的特征选择最合适的执行引擎。
 * 
 * <p>选择规则：
 * <ol>
 *   <li>如果定义中包含仅支持 LIGHTWEIGHT 的组件 → 使用轻量引擎</li>
 *   <li>如果所有组件都支持 STREAMING 且有 source + sink → 使用流式引擎</li>
 *   <li>默认使用轻量引擎（更稳定、功能更全）</li>
 * </ol>
 */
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
        Analysis analysis = analyze(definition);
        
        // 规则 1: 包含仅轻量模式的组件
        if (analysis.hasLightweightOnlyComponents()) {
            return findExecutor(LightweightExecutor.ENGINE_ID).orElse(defaultExecutor);
        }
        
        // 规则 2: 所有组件都支持流式，且有 source + sink（数据同步场景）
        if (analysis.allSupportStreaming() && analysis.hasSourceAndSink()) {
            return findExecutor("STREAMING").orElse(defaultExecutor);
        }
        
        // 默认使用轻量引擎
        return defaultExecutor;
    }
    
    /**
     * 分析编排定义的特征
     */
    private Analysis analyze(OrchDefinition definition) {
        boolean hasLightweightOnly = false;
        boolean allSupportStreaming = true;
        boolean hasSource = false;
        boolean hasSink = false;
        
        for (var node : definition.nodes) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty()) {
                hasLightweightOnly = true;
                continue;
            }
            
            var c = component.get();
            if (!c.enabled()) {
                hasLightweightOnly = true;
                continue;
            }
            
            // 检查执行模式
            if (OrchComponents.lightweightOnly(c)) {
                hasLightweightOnly = true;
            }
            if (!OrchComponents.supportsStreaming(c)) {
                allSupportStreaming = false;
            }
            
            // 检查组件类型
            String category = c.category();
            if (OrchComponents.CATEGORY_SOURCE.equals(category)) hasSource = true;
            if (OrchComponents.CATEGORY_SINK.equals(category)) hasSink = true;
        }
        
        return new Analysis(hasLightweightOnly, allSupportStreaming, hasSource, hasSink);
    }
    
    private Optional<TaskExecutor> findExecutor(String engineId) {
        return executors.stream()
            .filter(e -> engineId.equals(e.engineId()))
            .findFirst();
    }
    
    /**
     * 定义分析结果
     */
    private record Analysis(
        boolean hasLightweightOnlyComponents,
        boolean allSupportStreaming,
        boolean hasSource,
        boolean hasSink
    ) {
        boolean hasSourceAndSink() { return hasSource && hasSink; }
    }
}
