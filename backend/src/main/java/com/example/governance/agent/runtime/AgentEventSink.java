package com.example.governance.agent.runtime;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Event callback sink for streaming AI Agent Copilot lifecycle and tool events. */
@FunctionalInterface
public interface AgentEventSink {

    void emit(String event, Object payload);

    static AgentEventSink noOp() {
        return (event, payload) -> {};
    }

    default void runStarted(long runId, long sessionId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("sessionId", sessionId);
        emit("run_started", payload);
    }

    default void contentDelta(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("delta", delta);
        emit("content_delta", payload);
    }

    default void toolStart(String toolCallId, String toolName, String riskLevel, Object args) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", toolCallId == null ? "" : toolCallId);
        payload.put("toolName", toolName);
        payload.put("riskLevel", riskLevel);
        payload.put("args", args == null ? Map.of() : args);
        emit("tool_start", payload);
    }

    default void toolResult(String toolCallId, String toolName, boolean ok, String summary, Object data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("toolCallId", toolCallId == null ? "" : toolCallId);
        payload.put("toolName", toolName);
        payload.put("ok", ok);
        payload.put("summary", summary == null ? "" : summary);
        payload.put("data", data == null ? Map.of() : data);
        emit("tool_result", payload);
    }

    default void confirmRequired(
            long actionId,
            String toolName,
            String riskLevel,
            Object preview,
            Instant expiresAt,
            String status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("actionId", actionId);
        payload.put("toolName", toolName);
        payload.put("riskLevel", riskLevel);
        payload.put("preview", preview == null ? Map.of() : preview);
        payload.put("expiresAt", expiresAt == null ? null : expiresAt.toString());
        payload.put("status", status);
        emit("confirm_required", payload);
    }

    default void uiAction(Map<String, Object> action) {
        if (action == null || action.isEmpty()) {
            return;
        }
        emit("ui_action", action);
    }

    default void runCompleted(long runId, long sessionId, String status, String content) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("sessionId", sessionId);
        payload.put("status", status);
        payload.put("content", content == null ? "" : content);
        emit("run_completed", payload);
    }

    default void runError(long runId, long sessionId, String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("runId", runId);
        payload.put("sessionId", sessionId);
        payload.put("message", message == null ? "执行失败" : message);
        emit("run_error", payload);
    }
}
