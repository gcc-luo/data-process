package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;

import java.util.List;
import java.util.Optional;

/**
 * 引擎选择策略：根据编排定义的特征选择最合适的执行引擎。
 * 
 * <p>选择规则：
 * <ol>
 *   <li>如果定义中包含仅支持 LIGHTWEIGHT 的组件 → 使用轻量引擎</li>
 *   <li>如果所有组件都有 Camel 实现 → 使用 CamelRoute 引擎（推荐）</li>
 *   <li>默认使用轻量引擎（兼容旧场景）</li>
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
        
        // 规则 2: 所有组件都有 Camel 实现 → CamelRouteExecutor（推荐）
        if (analysis.allHaveCamelImplementation()) {
            return findExecutor(CamelRouteExecutor.ENGINE_ID).orElse(defaultExecutor);
        }
        
        // 默认使用轻量引擎
        return defaultExecutor;
    }
    
    /**
     * 分析编排定义的特征
     */
    private Analysis analyze(OrchDefinition definition) {
        boolean hasLightweightOnly = false;
        boolean allHaveCamel = true;
        
        for (var node : definition.nodes) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty()) {
                hasLightweightOnly = true;
                allHaveCamel = false;
                continue;
            }
            
            var c = component.get();
            if (!c.enabled()) {
                hasLightweightOnly = true;
                allHaveCamel = false;
                continue;
            }
            
            // 检查执行模式
            if (OrchComponents.lightweightOnly(c)) {
                hasLightweightOnly = true;
            }
            
            // 检查是否有 Camel 实现
            if (!hasCamelImplementation(c)) {
                allHaveCamel = false;
            }
        }
        
        return new Analysis(hasLightweightOnly, allHaveCamel);
    }
    
    /**
     * 检查组件是否有 Camel 实现
     */
    private boolean hasCamelImplementation(OrchComponents.Component component) {
        String type = component.type();
        return switch (type) {
            case "source.mysql", "source.postgresql", "source.oracle" -> true;
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> true;
            case "transform.filter", "transform.mask", "transform.calc", "transform.field-map" -> true;
            default -> false;
        };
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
        boolean allHaveCamelImplementation
    ) {}
}
