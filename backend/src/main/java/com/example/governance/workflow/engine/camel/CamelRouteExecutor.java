package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.*;

import org.apache.camel.CamelContext;
import org.apache.camel.ProducerTemplate;

import javax.sql.DataSource;
import java.util.*;

/** Executes supported linear and constrained branch/merge graphs through Camel routes. */
public final class CamelRouteExecutor implements TaskExecutor {
    
    public static final String ENGINE_ID = "CAMEL_ROUTE";
    
    private final CamelContext camelContext;
    private final CamelTaskRunner.DataSourceProvider dataSourceProvider;
    private final HttpTargetGuard httpTargetGuard;
    
    public CamelRouteExecutor(CamelContext camelContext, CamelTaskRunner.DataSourceProvider dataSourceProvider) {
        this(camelContext, dataSourceProvider, new HttpTargetGuard(""));
    }

    public CamelRouteExecutor(CamelContext camelContext, CamelTaskRunner.DataSourceProvider dataSourceProvider, HttpTargetGuard httpTargetGuard) {
        this.camelContext = camelContext;
        this.dataSourceProvider = dataSourceProvider;
        this.httpTargetGuard = httpTargetGuard == null ? new HttpTargetGuard("") : httpTargetGuard;
    }
    
    @Override
    public String engineId() {
        return ENGINE_ID;
    }
    
    @Override
    public boolean canExecute(OrchDefinition definition) {
        return inspect(definition).supported();
    }

    @Override
    public EngineSelection inspect(OrchDefinition definition) {
        // 未实现的配置必须走兼容路径，不能悄然忽略。
        int sqlNodes = 0;
        for (var node : definition.nodes) {
            // 流式读取中途失败的节点重试尚不能安全重放，继续使用兼容路径。
            if (!node.enabled()) return reject("NODE_DISABLED", "节点「" + nodeLabel(node) + "」已禁用；Camel 路径暂不支持跳过节点");
            if (node.retry().enabled()) return reject("NODE_RETRY", "节点「" + nodeLabel(node) + "」启用了重试；Camel 路径暂不支持节点级重试");
            var cfg = node.config();
            if ("transform.sql".equals(node.component())) {
                sqlNodes++;
                // DML 是终止步骤；在终止型 DML 路由实现前拒绝。
                if (!"SELECT".equals(cfg.path("sqlMode").asText("SELECT")))
                    return reject("SQL_DML", "节点「" + nodeLabel(node) + "」是 DML 模式；Camel 路径暂不支持写操作 SQL 脚本");
                // SQL 脚本只能作为唯一的触发起点，不能接收任何上游边。
                if (sqlNodes > 1) return reject("SQL_MULTIPLE", "任务包含多个 SQL 脚本节点；Camel 路径暂只支持一个 SELECT 起点");
                if (definition.edges.stream().anyMatch(edge -> edge.to().equals(node.id())))
                    return reject("SQL_UPSTREAM", "节点「" + nodeLabel(node) + "」的 SQL 脚本存在上游节点；Camel 路径暂只支持作为链路起点");
            }
            if (node.component().startsWith("sink.") && !Set.of("APPEND", "UPSERT").contains(cfg.path("writeMode").asText("APPEND")))
                return reject("SINK_WRITE_MODE", "节点「" + nodeLabel(node) + "」的写入方式不被 Camel 路径支持");
            // 检查组件类型是否已实现。
            var component = OrchComponents.find(node.component());
            if (component.isEmpty() || !hasCamelImplementation(component.get())) {
                return reject("COMPONENT_UNSUPPORTED", "组件「" + node.component() + "」尚未实现 Camel 路径");
            }
        }
        String graphReason = new OrchRouteBuilder(definition, Map.of(), Map.of(), false, 0).unsupportedGraphReason();
        if (graphReason != null)
            return reject("GRAPH_UNSUPPORTED", "当前图结构暂不能编译为 Camel 路由：" + graphReason);
        return new EngineSelection(ENGINE_ID, true, "SUPPORTED", "当前配置可由 Camel 路由执行");
    }

    private static EngineSelection reject(String code, String text) {
        return new EngineSelection(ENGINE_ID, false, code, text);
    }

    private static String nodeLabel(OrchDefinition.Node node) {
        return node.name() == null || node.name().isBlank() ? node.id() : node.name();
    }
    
    @Override
    public ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception {
        if (context.cancel() != null && context.cancel().isCancelled()) throw new InterruptedException("手动停止");
        long startTime = System.currentTimeMillis();
        String executionToken = context.runId() != null ? String.valueOf(context.runId()) : UUID.randomUUID().toString();
        var states = new ArrayList<ExecutionResult.NodeState>();
        
        OrchDefinition.Node retrySource = definition.nodes.stream()
            .filter(n -> n.component().startsWith("source.") && n.retry().enabled()).findFirst().orElse(null);
        SourceRetryTracker sourceRetry = retrySource == null ? null : new SourceRetryTracker(retrySource, context);
        if (sourceRetry != null) sourceRetry.start();
        // 准备 DataSources
        Map<Long, DataSource> dataSources = new HashMap<>();
        DataSource targetDataSource = null;
        boolean hasJdbcSink = false;
        for (var node : definition.nodes) {
            var comp = OrchComponents.find(node.component());
            if (comp.isPresent()) {
                String category = comp.get().category();
                if (("SOURCE".equals(category) || "SINK".equals(category) || isSqlSelect(node)) && isJdbcComponent(node)) {
                    long sourceId = node.config().path("sourceId").asLong();
                    if (!dataSources.containsKey(sourceId)) {
                        if (sourceRetry != null && node.id().equals(retrySource.id())) {
                            while (true) {
                                try { dataSources.put(sourceId, dataSourceProvider.get(sourceId)); break; }
                                catch (Exception ex) {
                                    if (sourceRetry.remaining() == 0 || (context.cancel() != null && context.cancel().isCancelled())) {
                                        sourceRetry.fail(ex); throw ex;
                                    }
                                    sourceRetry.fail(ex);
                                    sourceRetry.waitBeforeNext();
                                    sourceRetry.advance();
                                }
                            }
                        } else dataSources.put(sourceId, dataSourceProvider.get(sourceId));
                    }
                    if ("SINK".equals(category)) {
                        hasJdbcSink = true;
                        targetDataSource = dataSources.get(sourceId);
                        if ("UPSERT".equals(node.config().path("writeMode").asText("APPEND"))) {
                            targetDataSource = new CancellableDataSource(targetDataSource, context.cancel(), node.timeoutSeconds(), 0);
                            dataSources.put(sourceId, targetDataSource);
                        }
                    }
                }
            }
        }
        
        // 创建 RouteBuilder
        Map<String, Object> values = new LinkedHashMap<>();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (var variable : definition.variables) {
            Object value = context.variables().get(variable.name());
            if ("WATERMARK".equals(variable.valueSource())) {
                value = null;
                for (var node : definition.nodes) if (node.config().path("watermarkVariable").asText("").equals(variable.name())) {
                    value = context.watermarks() == null ? null : context.watermarks().find(context.taskId(), node.id()).map(WatermarkStore.Watermark::value).orElse(null);
                    break;
                }
            }
            if (value == null && variable.defaultValue() != null && !variable.defaultValue().isNull()) value = mapper.convertValue(variable.defaultValue(), Object.class);
            if (value == null && "WATERMARK".equals(variable.valueSource())) value = "1970-01-01T00:00:00";
            if (value == null && variable.required()) throw new IllegalArgumentException("缺少必填变量: " + variable.name());
            values.put(variable.name(), value);
        }
        values.put(OrchDefinition.BUILTIN_BUSINESS_DATE, context.businessDate().toString());
        String tie = null;
        for (var node : definition.nodes) if (node.config().path("incremental").asBoolean(false)) {
            tie = context.watermarks() == null ? null : context.watermarks().find(context.taskId(), node.id()).map(WatermarkStore.Watermark::tieBreaker).orElse(null);
            break;
        }
        values.put("last_tie_breaker", tie);
        OrchRouteBuilder routeBuilder = new OrchRouteBuilder(definition, dataSources, values, context.dryRun(), context.previewLimit(), context.cancel(), context.maxArtifactRows(), httpTargetGuard);
        routeBuilder.setSinks(context.sinks());
        routeBuilder.setSourceRetry(sourceRetry);
        routeBuilder.setTaskIdentity(context.taskId(), executionToken);
        String routeId = routeBuilder.getRouteId();
        
        boolean nodeStatesStarted = false;
        boolean routeAdded = false;
        try {
            camelContext.addRoutes(routeBuilder);
            routeAdded = true;
            // 流式节点并发存续，统一以路由启动时间作为节点开始时间。
            if (context.nodeSink() != null) {
                for (var node : definition.nodes) if (sourceRetry == null || !node.id().equals(retrySource.id())) context.nodeSink().start(node.id(), 1);
                nodeStatesStarted = true;
            }
            if (context.cancel() != null && context.cancel().isCancelled()) throw new InterruptedException("手动停止");
            // 记录开始日志
            if (context.sinks() != null) {
                context.sinks().log().log("INFO", "开始执行 Camel Route: " + routeId);
            }
            
            // 执行路由
            try (ProducerTemplate template = camelContext.createProducerTemplate()) {
                if (context.dryRun()) {
                    template.sendBody("direct:" + routeId, null);
                } else if (hasJdbcSink) {
                    var transaction = new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(targetDataSource));
                    transaction.executeWithoutResult(status -> {
                        routeBuilder.verifyTarget();
                        template.sendBody("direct:" + routeId, null);
                        if (routeBuilder.failure() != null) throw new IllegalStateException("Camel 路由执行失败", routeBuilder.failure());
                        try { routeBuilder.flushTarget(); }
                        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new java.util.concurrent.CancellationException("手动停止"); }
                        catch (RuntimeException ex) { throw ex; }
                        catch (Exception ex) { throw new IllegalStateException("目标写入失败: " + ex.getMessage(), ex); }
                        if (context.cancel() != null && context.cancel().isCancelled()) throw new java.util.concurrent.CancellationException("手动停止");
                    });
                } else {
                    template.sendBody("direct:" + routeId, null);
                    if (routeBuilder.failure() != null) throw new IllegalStateException("Camel 路由执行失败", routeBuilder.failure());
                    try { routeBuilder.flushTarget(); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw ex; }
                }
            }
            
            if (context.cancel() != null && context.cancel().isCancelled()) throw new InterruptedException("手动停止");
            if (!context.dryRun() && context.runId() != null && context.watermarks() != null) {
                for (var entry : routeBuilder.watermarkMax().entrySet()) {
                    context.watermarks().commit(context.taskId(), entry.getKey(), entry.getValue()[0], entry.getValue()[1], context.runId());
                    if (context.sinks() != null) context.sinks().log().log("INFO", "节点 " + entry.getKey() + " 水位推进至 " + entry.getValue()[0]);
                }
            }

            // 路由已同步处理完全部行，再报告节点处理量。
            camelContext.getRouteController().stopRoute(routeId);
            if (context.cancel() != null && context.cancel().isCancelled()) throw new InterruptedException("手动停止");
            if (routeBuilder.failure() != null) throw routeBuilder.failure();
            for (var node : definition.nodes) {
                long count = routeBuilder.rows(node.id());
                long out = node.component().startsWith("sink.") ? (context.dryRun() ? 0 : count) : routeBuilder.outputRows(node.id());
                String suffix = context.dryRun() && node.component().startsWith("sink.") ? "；试运行，跳过目标写入" : "";
                if (context.sinks() != null) {
                    context.sinks().logFor(node.id()).log("INFO", "节点 " + node.id() + " (" + node.name() + ") 完成：入 " + count + " 出 " + out + suffix);
                    long[] stats = routeBuilder.cleanStats(node.id());
                    if (stats != null) context.sinks().logFor(node.id()).log("INFO", "节点 " + node.id() + " 清洗统计: trim=" + stats[0] + " 去空行=" + stats[1] + " 去重=" + stats[2] + " 正则替换=" + stats[3]);
                }
            }

            // 记录完成日志
            if (context.sinks() != null) {
                context.sinks().log().log("INFO", "Camel Route 执行完成：" + routeId);
            }
            
            // 构建成功状态
            long duration = System.currentTimeMillis() - startTime;
            for (var node : definition.nodes) {
                long rowsIn = routeBuilder.rows(node.id());
                long rowsOut = node.component().startsWith("sink.")
                    ? (context.dryRun() ? 0 : rowsIn) : routeBuilder.outputRows(node.id());
                int attempt = sourceRetry != null && node.id().equals(retrySource.id()) ? sourceRetry.attempt() : 1;
                states.add(new ExecutionResult.NodeState(node.id(), "SUCCEEDED", rowsIn, rowsOut, duration, attempt, null));
                if (context.nodeSink() != null) context.nodeSink().success(node.id(), attempt, rowsIn, rowsOut, duration);
            }
            if (!context.dryRun() && context.sinks() != null) {
                try { context.sinks().stats().accept(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(states)); }
                catch (Exception ex) {
                    try { context.sinks().log().log("WARN", "节点统计写入失败: " + ex.getMessage()); } catch (Exception ignored) { }
                }
            }

        } catch (Exception e) {
            String failedNode = routeBuilder.failureNode();
            String detail = OrchRouteBuilder.rootMessage(e);
            if (context.sinks() != null) {
                context.sinks().log().log("ERROR", "执行失败" + (failedNode == null ? "" : "（节点 " + failedNode + "）") + "：" + detail);
                if (failedNode != null) {
                    context.sinks().logFor(failedNode).log("ERROR", "节点 " + failedNode + " 失败: " + detail);
                }
            }
            // 路由失败时，所有正在运行的节点不能保留 RUNNING。
            if (nodeStatesStarted && context.nodeSink() != null) {
                for (var node : definition.nodes) {
                    int attempt = sourceRetry != null && node.id().equals(retrySource.id()) ? sourceRetry.attempt() : 1;
                    context.nodeSink().failure(node.id(), attempt, detail, System.currentTimeMillis() - startTime);
                }
            }
            // 构建失败状态
            for (var node : definition.nodes) {
                states.add(new ExecutionResult.NodeState(
                    node.id(), "FAILED", 0, 0, 0, 0, detail
                ));
            }
            throw e;
        } finally {
            // 清理路由
            try {
                if (routeAdded) {
                    camelContext.getRouteController().stopRoute(routeId);
                    camelContext.removeRoute(routeId);
                }
            } catch (Exception ignored) {
            } finally {
                routeBuilder.unbindDataSources();
            }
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

    /** 只有 JDBC 语义组件才按 sourceId 解析连接；HTTP 节点的 sourceId=0 不是连接标识。 */
    private static boolean isJdbcComponent(OrchDefinition.Node node) {
        var component = OrchComponents.find(node.component());
        if (component.isEmpty()) return false;
        if ("JDBC".equals(component.get().engine())) return true;
        return Set.of("source.mysql", "source.postgresql", "source.oracle", "source.sqlserver", "source.dameng", "source.kingbase",
                      "sink.mysql", "sink.postgresql", "sink.oracle", "sink.sqlserver", "sink.dameng", "sink.kingbase", "transform.sql").contains(node.component());
    }

    private static boolean isSqlSelect(OrchDefinition.Node node) {
        return "transform.sql".equals(node.component())
            && "SELECT".equals(node.config().path("sqlMode").asText("SELECT"));
    }
    
    /**
     * 检查组件是否有 Camel 实现
     */
    private boolean hasCamelImplementation(OrchComponents.Component component) {
        String type = component.type();
        return switch (type) {
            // JDBC Source
            case "source.mysql", "source.postgresql", "source.oracle", "source.sqlserver", "source.dameng", "source.kingbase" -> true;
            // HTTP Source
            case "source.http" -> true;
            // JDBC Sink
            case "sink.mysql", "sink.postgresql", "sink.oracle", "sink.sqlserver", "sink.dameng", "sink.kingbase" -> true;
            // HTTP Sink
            case "sink.http" -> true;
            // Transform
            case "transform.sql", "transform.filter", "transform.mask", "transform.calc", "transform.field-map", "transform.clean", "control.branch", "control.merge" -> true;
            // 未来可以添加更多
            // case "source.kafka" -> true;
            // case "sink.kafka" -> true;
            // case "sink.email" -> true;
            // case "source.ftp" -> true;
            default -> false;
        };
    }
}
