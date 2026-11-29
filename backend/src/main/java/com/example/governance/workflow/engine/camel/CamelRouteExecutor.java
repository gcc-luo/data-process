package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.*;

import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;

import javax.sql.DataSource;
import java.util.*;

/**
 * 基于 Camel Route 的执行器
 * 
 * <p>特点：
 * <ul>
 *   <li>使用 Camel 生态组件（camel-sql、camel-kafka 等）</li>
 *   <li>自动流式处理和背压控制</li>
 *   <li>内置错误处理和重试机制</li>
 *   <li>可扩展支持更多组件</li>
 * </ul>
 */
public final class CamelRouteExecutor implements TaskExecutor {
    
    public static final String ENGINE_ID = "CAMEL_ROUTE";
    
    private final CamelContext camelContext;
    private final CamelTaskRunner.DataSourceProvider dataSourceProvider;
    
    public CamelRouteExecutor(CamelContext camelContext, CamelTaskRunner.DataSourceProvider dataSourceProvider) {
        this.camelContext = camelContext;
        this.dataSourceProvider = dataSourceProvider;
    }
    
    @Override
    public String engineId() {
        return ENGINE_ID;
    }
    
    @Override
    public boolean canExecute(OrchDefinition definition) {
        // 检查所有组件是否有对应的 Camel 实现
        for (var node : definition.nodes) {
            var component = OrchComponents.find(node.component());
            if (component.isEmpty() || !hasCamelImplementation(component.get())) {
                return false;
            }
        }
        return true;
    }
    
    @Override
    public ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception {
        long startTime = System.currentTimeMillis();
        var states = new ArrayList<ExecutionResult.NodeState>();
        
        // 准备 DataSources
        Map<Long, DataSource> dataSources = new HashMap<>();
        for (var node : definition.nodes) {
            var comp = OrchComponents.find(node.component());
            if (comp.isPresent()) {
                String category = comp.get().category();
                if ("SOURCE".equals(category) || "SINK".equals(category)) {
                    long sourceId = node.config().path("sourceId").asLong();
                    if (!dataSources.containsKey(sourceId)) {
                        dataSources.put(sourceId, dataSourceProvider.get(sourceId));
                    }
                }
            }
        }
        
        // 创建 RouteBuilder
        OrchRouteBuilder routeBuilder = new OrchRouteBuilder(definition, dataSources, context.variables(), context.dryRun(), context.previewLimit());
        String routeId = routeBuilder.getRouteId();
        
        // 添加路由到 CamelContext
        camelContext.addRoutes(routeBuilder);
        
        try {
            // 记录开始日志
            if (context.sinks() != null) {
                context.sinks().log().log("INFO", "开始执行 Camel Route: " + routeId);
            }
            
            // 执行路由
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                template.sendBody("direct:" + routeId, null);
            }
            
            // 等待聚合批次完成后，再报告节点处理量。
            camelContext.getRouteController().stopRoute(routeId);
            for (var node : definition.nodes) {
                long count = routeBuilder.rows(node.id());
                String suffix = context.dryRun() && node.component().startsWith("sink.") ? "；试运行，跳过目标写入" : "";
                if (context.sinks() != null) context.sinks().logFor(node.id()).log("INFO",
                    "节点 " + node.id() + " (" + node.name() + ") 处理 " + count + " 行" + suffix);
            }

            // 记录完成日志
            if (context.sinks() != null) {
                context.sinks().log().log("INFO", "Camel Route 执行完成：" + routeId);
            }
            
            // 构建成功状态
            long duration = System.currentTimeMillis() - startTime;
            for (var node : definition.nodes) {
                states.add(new ExecutionResult.NodeState(
                    node.id(), "SUCCEEDED", 0, 0, duration / definition.nodes.size(), 1, null
                ));
            }
            
        } catch (Exception e) {
            // 构建失败状态
            for (var node : definition.nodes) {
                states.add(new ExecutionResult.NodeState(
                    node.id(), "FAILED", 0, 0, 0, 0, e.getMessage()
                ));
            }
            throw e;
        } finally {
            // 清理路由
            try {
                camelContext.getRouteController().stopRoute(routeId);
                camelContext.removeRoute(routeId);
            } catch (Exception ignored) {}
        }
        
        return new ExecutionResult(states, routeBuilder.previews());
    }
    
    @Override
    public long maxCapacity() {
        return Long.MAX_VALUE;
    }
    
    @Override
    public long recommendedThreshold() {
        return 10000;  // 1 万行以上推荐使用 Camel Route
    }
    
    /**
     * 检查组件是否有 Camel 实现
     */
    private boolean hasCamelImplementation(OrchComponents.Component component) {
        String type = component.type();
        return switch (type) {
            // JDBC Source
            case "source.mysql", "source.postgresql", "source.oracle" -> true;
            // JDBC Sink
            case "sink.mysql", "sink.postgresql", "sink.oracle" -> true;
            // Transform
            case "transform.filter", "transform.mask", "transform.calc", "transform.field-map" -> true;
            // 未来可以添加更多
            // case "source.kafka" -> true;
            // case "sink.kafka" -> true;
            // case "sink.email" -> true;
            // case "source.ftp" -> true;
            default -> false;
        };
    }
}
