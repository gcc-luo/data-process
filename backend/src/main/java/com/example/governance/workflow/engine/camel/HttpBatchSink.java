package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.HttpTargetGuard;
import com.example.governance.workflow.RunCancelContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 按 batchSize 聚合行并推送 JSON 数组；不足一批的数据由调用方在路由结束时刷出。
 *
 * <p>HTTP 目标采用至少一次语义：已成功推送的批次无法回滚；后续批次失败或重试时，
 * 已成功批次可能被重复推送，不提供恰好一次保证。
 */
final class HttpBatchSink {
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final String nodeId;
    private final URI uri;
    private final String method;
    private final String bodyTemplate;
    private final String idempotencyKeyHeader;
    private final List<Map<String, String>> headers = new ArrayList<>();
    private final int batchSize;
    private final int timeoutSeconds;
    private final long taskId;
    private final String executionToken;
    private final HttpTargetGuard guard;
    private final RunCancelContext cancel;
    private final List<Map<String, Object>> pending = new ArrayList<>();
    private int batchNo;

    HttpBatchSink(String nodeId, JsonNode cfg, long taskId, String executionToken, HttpTargetGuard guard, RunCancelContext cancel) {
        this.nodeId = nodeId;
        this.uri = URI.create(cfg.path("url").asText(""));
        this.method = cfg.path("method").asText("POST").toUpperCase(Locale.ROOT);
        this.bodyTemplate = cfg.path("bodyTemplate").asText("");
        this.idempotencyKeyHeader = cfg.path("idempotencyKeyHeader").asText("");
        for (JsonNode header : cfg.path("headers")) {
            String name = header.path("name").asText("");
            if (!name.isBlank()) headers.add(Map.of(name, header.path("value").asText("")));
        }
        this.batchSize = cfg.path("batchSize").asInt(100);
        if (batchSize < 1 || batchSize > 10000) throw new IllegalArgumentException("批次大小必须在 1 到 10000 之间");
        this.timeoutSeconds = Math.max(1, Math.min(cfg.path("timeoutSeconds").asInt(30), 3600));
        this.taskId = taskId;
        this.executionToken = executionToken == null || executionToken.isBlank() ? UUID.randomUUID().toString() : executionToken;
        this.guard = guard == null ? new HttpTargetGuard("") : guard;
        this.cancel = cancel;
    }

    void add(Map<String, Object> row) throws Exception {
        checkCancelled();
        if (row == null || row.isEmpty()) throw new IllegalArgumentException("节点 " + nodeId + " 没有可推送的字段");
        pending.add(new LinkedHashMap<>(row));
        if (pending.size() >= batchSize) flush();
    }

    void flush() throws Exception {
        checkCancelled();
        if (pending.isEmpty()) return;
        var batch = new ArrayList<>(pending);
        String rowsJson = mapper.writeValueAsString(batch);
        String body = bodyTemplate.isBlank() ? rowsJson : bodyTemplate.replace("{{rows}}", rowsJson);
        try {
            mapper.readTree(body);
        } catch (Exception ex) {
            throw new IllegalArgumentException("节点 " + nodeId + " Body 模板必须生成合法 JSON", ex);
        }
        guard.check(uri);
        var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Content-Type", "application/json");
        for (var header : headers) {
            for (var entry : header.entrySet()) builder.header(entry.getKey(), entry.getValue());
        }
        if (!idempotencyKeyHeader.isBlank()) {
            builder.header(idempotencyKeyHeader, taskId + "-" + nodeId + "-" + executionToken + "-" + batchNo);
        }
        builder.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try {
            response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ex;
        }
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("节点 " + nodeId + " HTTP 推送返回状态 " + response.statusCode()
                + "；已成功推送 " + batchNo + " 批；已推送批次不可回滚，重试可能重复推送");
        }
        pending.clear();
        batchNo++;
    }

    private void checkCancelled() throws InterruptedException {
        if (cancel != null && cancel.isCancelled()) throw new InterruptedException("手动停止");
    }
}
