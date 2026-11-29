package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.ExecutionContext;

/** One attempt budget shared by source datasource resolution and Camel SQL redelivery. */
final class SourceRetryTracker {
    private final OrchDefinition.Node node;
    private final ExecutionContext context;
    private int attempt = 1;
    private long started;

    SourceRetryTracker(OrchDefinition.Node node, ExecutionContext context) { this.node = node; this.context = context; }
    int attempt() { return attempt; }
    int remaining() { return Math.max(0, node.retry().maxAttempts() - attempt); }
    void start() {
        started = System.nanoTime();
        if (context.nodeSink() != null) context.nodeSink().start(node.id(), attempt);
    }
    void fail(Exception ex) {
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (context.nodeSink() != null) context.nodeSink().failure(node.id(), attempt, message, elapsed);
        if (context.sinks() != null) context.sinks().logFor(node.id()).log("WARN", "节点 " + node.id() + " 第 " + attempt + " 次尝试失败: " + message);
    }
    void next(Exception ex) { fail(ex); advance(); }
    void advance() { attempt++; start(); }
    void waitBeforeNext() throws InterruptedException {
        long seconds = node.retry().intervalSeconds();
        if ("EXPONENTIAL".equals(node.retry().backoff())) seconds = (long) (seconds * Math.pow(2, attempt - 1));
        seconds = Math.min(seconds, node.retry().maxIntervalSeconds());
        long deadline = System.currentTimeMillis() + seconds * 1000;
        while (System.currentTimeMillis() < deadline) {
            if (context.cancel() != null && context.cancel().isCancelled()) throw new InterruptedException("手动停止");
            Thread.sleep(Math.min(200, Math.max(1, deadline - System.currentTimeMillis())));
        }
        if (context.cancel() != null && context.cancel().isCancelled()) throw new InterruptedException("手动停止");
    }
}
