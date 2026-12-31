package com.example.governance.agent.session;

import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Immutable models, constants, and JDBC helpers for the AI Agent Copilot persistence layer. */
public final class AgentSessionModels {

    public static final String ROLE_USER = "USER";
    public static final String ROLE_ASSISTANT = "ASSISTANT";
    public static final String ROLE_TOOL = "TOOL";
    public static final Set<String> VALID_ROLES = Set.of(ROLE_USER, ROLE_ASSISTANT, ROLE_TOOL);

    public static final String RUN_RUNNING = "RUNNING";
    public static final String RUN_WAITING_CONFIRM = "WAITING_CONFIRM";
    public static final String RUN_COMPLETED = "COMPLETED";
    public static final String RUN_CANCELLED = "CANCELLED";
    public static final String RUN_FAILED = "FAILED";
    public static final Set<String> VALID_RUN_STATUSES = Set.of(
            RUN_RUNNING, RUN_WAITING_CONFIRM, RUN_COMPLETED, RUN_CANCELLED, RUN_FAILED);
    public static final Set<String> TERMINAL_RUN_STATUSES = Set.of(
            RUN_COMPLETED, RUN_CANCELLED, RUN_FAILED);

    public static final String PENDING_PENDING = "PENDING";
    public static final String PENDING_APPROVED = "APPROVED";
    public static final String PENDING_REJECTED = "REJECTED";
    public static final String PENDING_EXPIRED = "EXPIRED";
    public static final String PENDING_EXECUTED = "EXECUTED";
    public static final Set<String> VALID_PENDING_STATUSES = Set.of(
            PENDING_PENDING, PENDING_APPROVED, PENDING_REJECTED, PENDING_EXPIRED, PENDING_EXECUTED);
    public static final Set<String> DECISION_STATUSES = Set.of(PENDING_APPROVED, PENDING_REJECTED);

    private AgentSessionModels() {}

    public record AgentSession(
            long id,
            long userId,
            String title,
            boolean pinned,
            Long modelId,
            String contextJson,
            String summaryText,
            Instant lastMessageAt,
            Instant createdAt,
            Instant updatedAt,
            int pendingCount
    ) {}

    public record PagedSessions(
            List<AgentSession> items,
            long total,
            int page,
            int size
    ) {}

    public record AgentMessage(
            long id,
            long sessionId,
            long userId,
            Long runId,
            String role,
            String content,
            String toolCallsJson,
            String attachmentsJson,
            String cardsJson,
            String tokenUsageJson,
            Instant createdAt
    ) {}

    public record AgentRun(
            long id,
            long sessionId,
            long userId,
            String status,
            String checkpointJson,
            int stepCount,
            String errorMessage,
            Instant startedAt,
            Instant finishedAt
    ) {}

    public record AgentPendingAction(
            long id,
            long runId,
            long sessionId,
            long userId,
            String toolName,
            String riskLevel,
            String argsJson,
            String previewJson,
            String status,
            String idempotencyKey,
            Instant expiresAt,
            Instant decidedAt,
            Instant createdAt
    ) {}

    public record AgentAttachment(
            long id,
            Long sessionId,
            long userId,
            String fileName,
            String contentType,
            long fileSize,
            String storagePath,
            String parsedMetaJson,
            Instant expiresAt,
            Instant createdAt
    ) {}

    static String normalizeRole(String role) {
        if (role == null || role.isBlank()) {
            throw new IllegalArgumentException("消息角色不能为空");
        }
        String normalized = role.trim().toUpperCase(Locale.ROOT);
        if (!VALID_ROLES.contains(normalized)) {
            throw new IllegalArgumentException("不支持的消息角色: " + role);
        }
        return normalized;
    }

    static String normalizeRunStatus(String status) {
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("运行状态不能为空");
        }
        String normalized = status.trim().toUpperCase(Locale.ROOT);
        if (!VALID_RUN_STATUSES.contains(normalized)) {
            throw new IllegalArgumentException("不支持的运行状态: " + status);
        }
        return normalized;
    }

    static String normalizeDecisionStatus(String nextStatus) {
        if (nextStatus == null || nextStatus.isBlank()) {
            throw new IllegalArgumentException("审批目标状态不能为空");
        }
        String normalized = nextStatus.trim().toUpperCase(Locale.ROOT);
        if (!DECISION_STATUSES.contains(normalized)) {
            throw new IllegalArgumentException("非法的审批目标状态: " + nextStatus);
        }
        return normalized;
    }

    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    static Timestamp toTimestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    static void setNullableClob(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.CLOB);
        } else {
            ps.setString(index, value);
        }
    }

    static long extractGeneratedId(GeneratedKeyHolder keyHolder, String errorMessage) {
        Map<String, Object> keys = keyHolder.getKeys();
        if (keys != null && !keys.isEmpty()) {
            Object id = keys.get("id");
            if (id == null) {
                id = keys.get("ID");
            }
            if (id instanceof Number num) {
                return num.longValue();
            }
        }
        Number key = keyHolder.getKey();
        if (key != null) {
            return key.longValue();
        }
        throw new IllegalStateException(errorMessage);
    }
}
