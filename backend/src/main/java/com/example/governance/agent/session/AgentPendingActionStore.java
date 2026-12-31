package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentPendingAction;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static com.example.governance.agent.session.AgentSessionModels.*;

/** User-isolated persistence store for {@code agent_pending_actions} with atomic idempotent claims. */
public class AgentPendingActionStore {

    public static final Duration DEFAULT_EXPIRES_DURATION = Duration.ofMinutes(15);

    private static final String ACTION_COLS =
            "id, run_id, session_id, user_id, tool_name, risk_level, args_json, preview_json, "
                    + "status, idempotency_key, expires_at, decided_at, created_at";

    private final JdbcTemplate jdbc;

    public AgentPendingActionStore(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public AgentPendingAction create(
            long runId,
            long sessionId,
            long userId,
            String toolName,
            String riskLevel,
            String argsJson,
            String previewJson) {
        return create(
                runId,
                sessionId,
                userId,
                toolName,
                riskLevel,
                argsJson,
                previewJson,
                Instant.now().plus(DEFAULT_EXPIRES_DURATION));
    }

    public AgentPendingAction create(
            long runId,
            long sessionId,
            long userId,
            String toolName,
            String riskLevel,
            String argsJson,
            String previewJson,
            Instant expiresAt) {
        if (toolName == null || toolName.isBlank()) {
            throw new IllegalArgumentException("工具名称不能为空");
        }
        if (riskLevel == null || riskLevel.isBlank()) {
            throw new IllegalArgumentException("风险级别不能为空");
        }
        Objects.requireNonNull(expiresAt, "expiresAt");

        Integer runOwned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM agent_runs WHERE id = ? AND session_id = ? AND user_id = ?",
                Integer.class,
                runId,
                sessionId,
                userId);
        if (runOwned == null || runOwned == 0) {
            throw new IllegalArgumentException("关联的运行记录不存在或无权访问");
        }

        String idempotencyKey = UUID.randomUUID().toString();
        String safeToolName = truncate(toolName.trim(), 128);
        String safeRiskLevel = truncate(riskLevel.trim(), 24);
        Timestamp nowTs = toTimestamp(Instant.now());
        Timestamp expiresTs = toTimestamp(expiresAt);

        var keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO agent_pending_actions("
                            + "run_id, session_id, user_id, tool_name, risk_level, args_json, preview_json, "
                            + "status, idempotency_key, expires_at, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setLong(1, runId);
            ps.setLong(2, sessionId);
            ps.setLong(3, userId);
            ps.setString(4, safeToolName);
            ps.setString(5, safeRiskLevel);
            setNullableClob(ps, 6, argsJson);
            setNullableClob(ps, 7, previewJson);
            ps.setString(8, PENDING_PENDING);
            ps.setString(9, idempotencyKey);
            ps.setTimestamp(10, expiresTs);
            ps.setTimestamp(11, nowTs);
            return ps;
        }, keyHolder);
        long id = extractGeneratedId(keyHolder, "创建待确认动作失败：未返回主键");
        return findById(id, userId)
                .orElseThrow(() -> new IllegalStateException("创建待确认动作后回查失败"));
    }

    public Optional<AgentPendingAction> findById(long actionId, long userId) {
        return jdbc.query(
                        "SELECT " + ACTION_COLS + " FROM agent_pending_actions WHERE id = ? AND user_id = ?",
                        actionMapper(),
                        actionId,
                        userId)
                .stream()
                .findFirst();
    }

    public List<AgentPendingAction> listBySession(long sessionId, long userId) {
        return jdbc.query(
                "SELECT " + ACTION_COLS + " FROM agent_pending_actions "
                        + "WHERE session_id = ? AND user_id = ? ORDER BY id DESC",
                actionMapper(),
                sessionId,
                userId);
    }

    public List<AgentPendingAction> listPendingByUser(long userId) {
        Timestamp nowTs = toTimestamp(Instant.now());
        return jdbc.query(
                "SELECT " + ACTION_COLS + " FROM agent_pending_actions "
                        + "WHERE user_id = ? AND status = ? AND expires_at > ? "
                        + "ORDER BY expires_at ASC, id ASC",
                actionMapper(),
                userId,
                PENDING_PENDING,
                nowTs);
    }

    /**
     * Atomically transitions an unexpired {@code PENDING} action owned by {@code userId}
     * to {@code APPROVED} or {@code REJECTED}. Prevents duplicate decisions and cross-user claims.
     */
    public boolean claimDecision(long actionId, long userId, String nextStatus) {
        String safeStatus = normalizeDecisionStatus(nextStatus);
        Timestamp nowTs = toTimestamp(Instant.now());
        int updated = jdbc.update(
                "UPDATE agent_pending_actions SET status = ?, decided_at = ? "
                        + "WHERE id = ? AND user_id = ? AND status = ? AND expires_at > ?",
                safeStatus,
                nowTs,
                actionId,
                userId,
                PENDING_PENDING,
                nowTs);
        return updated == 1;
    }

    /** Convenience alias for {@link #claimDecision(long, long, String)} with {@code APPROVED}. */
    public boolean claimForExecution(long actionId, long userId) {
        return claimDecision(actionId, userId, PENDING_APPROVED);
    }

    /** Atomically marks an {@code APPROVED} action owned by {@code userId} as {@code EXECUTED}. */
    public boolean markExecuted(long actionId, long userId) {
        int updated = jdbc.update(
                "UPDATE agent_pending_actions SET status = ? "
                        + "WHERE id = ? AND user_id = ? AND status = ?",
                PENDING_EXECUTED,
                actionId,
                userId,
                PENDING_APPROVED);
        return updated == 1;
    }

    /** Batch-marks overdue {@code PENDING} actions as {@code EXPIRED}. */
    public int expireOverdue() {
        return jdbc.update(
                "UPDATE agent_pending_actions SET status = ? WHERE status = ? AND expires_at <= ?",
                PENDING_EXPIRED,
                PENDING_PENDING,
                toTimestamp(Instant.now()));
    }

    private static RowMapper<AgentPendingAction> actionMapper() {
        return (rs, rowNum) -> new AgentPendingAction(
                rs.getLong(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getLong(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                toInstant(rs.getTimestamp(11)),
                toInstant(rs.getTimestamp(12)),
                toInstant(rs.getTimestamp(13)));
    }
}
