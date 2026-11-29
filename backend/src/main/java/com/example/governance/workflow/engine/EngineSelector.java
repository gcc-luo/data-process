package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;
import com.example.governance.workflow.engine.concurrent.ParallelStreamingExecutor;

import java.util.List;
import java.util.Optional;

/**
 * 引擎选择策略：根据编排定义的特征选择最合适的执行引擎。
 * 
 * <p>选择规则：
 * <ol>
 *   <li>如果定义中包含仅支持 LIGHTWEIGHT 的组件 → 使用轻量引擎</li>
 *   <li>如果所有组件都有 Camel 实现 → 使用 CamelRoute 引擎</li>
 *   <li>如果 source 配置了 splitPk → 使用并发流式引擎</li>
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
        
        // 规则 2: 所有组件都有 Camel 实现 → CamelRouteExecutor
        if (analysis.allHaveCamelImplementation()) {
            return findExecutor(CamelRouteExecutor.ENGINE_ID).orElse(
                findExecutor(ParallelStreamingExecutor.ENGINE_ID).orElse(
                    findExecutor(StreamingExecutor.ENGINE_ID).orElse(defaultExecutor)
                )
            );
        }
        
        // 规则 3: 配置了分片 → 并发引擎
        if (analysis.hasSplitConfiguration()) {
            return findExecutor(ParallelStreamingExecutor.ENGINE_ID).orElse(
                findExecutor(StreamingExecutor.ENGINE_ID).orElse(defaultExecutor)
            );
        }
        
        // 规则 4: 所有组件都支持流式，且有 source + sink（数据同步场景）
        if (analysis.allSupportStreaming() && analysis.hasSourceAndSink()) {
            return findExecutor(StreamingExecutor.ENGINE_ID).orElse(defaultExecutor);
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
        boolean allHaveCamel = true;
        boolean hasSource = false;
        boolean hasSink = false;
        boolean hasSplitConfig = false;
        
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
            if (!OrchComponents.supportsStreaming(c)) {
                allSupportStreaming = false;
            }
            
            // 检查是否有 Camel 实现
            if (!hasCamelImplementation(c)) {
                allHaveCamel = false;
            }
            
            // 检查组件类型
            String category = c.category();
            if (OrchComponents.CATEGORY_SOURCE.equals(category)) {
                hasSource = true;
                // 检查是否配置了 splitPk
                if (node.config().has("splitPk") && !node.config().path("splitPk").asText().isBlank()) {
                    hasSplitConfig = true;
                }
            }
            if (OrchComponents.CATEGORY_SINK.equals(category)) hasSink = true;
        }
        
        return new Analysis(hasLightweightOnly, allSupportStreaming, hasSource, hasSink, hasSplitConfig, allHaveCamel);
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
        boolean allSupportStreaming,
        boolean hasSource,
        boolean hasSink,
        boolean hasSplitConfiguration,
        boolean allHaveCamelImplementation
    ) {
        boolean hasSourceAndSink() { return hasSource && hasSink; }
    }
}
