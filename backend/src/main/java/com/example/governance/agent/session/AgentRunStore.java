package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentRun;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static com.example.governance.agent.session.AgentSessionModels.*;

/** User-isolated persistence store for {@code agent_runs} with per-session concurrency mutual exclusion. */
public class AgentRunStore {

    private static final String RUN_COLS =
            "id, session_id, user_id, status, checkpoint_json, step_count, error_message, started_at, finished_at";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public AgentRunStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager"));
    }

    /**
     * Starts a new run for the given session under a transactional row lock.
     *
     * @throws IllegalArgumentException if the session does not exist or does not belong to {@code userId}
     * @throws IllegalStateException    if another run on the same session is currently {@code RUNNING}
     */
    public AgentRun create(long sessionId, long userId) {
        AgentRun created = tx.execute(status -> {
            List<Long> ownedIds = jdbc.queryForList(
                    "SELECT id FROM agent_sessions WHERE id = ? AND user_id = ? FOR UPDATE",
                    Long.class,
                    sessionId,
                    userId);
            if (ownedIds.isEmpty()) {
                throw new IllegalArgumentException("会话不存在或无权访问");
            }

            Integer runningCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM agent_runs WHERE session_id = ? AND user_id = ? AND status = ?",
                    Integer.class,
                    sessionId,
                    userId,
                    RUN_RUNNING);
            if (runningCount != null && runningCount > 0) {
                throw new IllegalStateException("当前会话已有正在运行的任务");
            }

            Timestamp nowTs = toTimestamp(Instant.now());
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO agent_runs(session_id, user_id, status, step_count, started_at) "
                                + "VALUES (?, ?, ?, 0, ?)",
                        new String[]{"id"});
                ps.setLong(1, sessionId);
                ps.setLong(2, userId);
                ps.setString(3, RUN_RUNNING);
                ps.setTimestamp(4, nowTs);
                return ps;
            }, keyHolder);
            long runId = extractGeneratedId(keyHolder, "创建 AI 助手运行记录失败：未返回主键");
            return findById(runId, userId)
                    .orElseThrow(() -> new IllegalStateException("创建 AI 助手运行记录后回查失败"));
        });
        if (created == null) {
            throw new IllegalStateException("创建 AI 助手运行记录失败");
        }
        return created;
    }

    public Optional<AgentRun> findById(long runId, long userId) {
        return jdbc.query(
                        "SELECT " + RUN_COLS + " FROM agent_runs WHERE id = ? AND user_id = ?",
                        runMapper(),
                        runId,
                        userId)
                .stream()
                .findFirst();
    }

    public Optional<AgentRun> findActiveBySession(long sessionId, long userId) {
        return jdbc.query(
                        "SELECT " + RUN_COLS + " FROM agent_runs "
                                + "WHERE session_id = ? AND user_id = ? AND status IN (?, ?) "
                                + "ORDER BY id DESC LIMIT 1",
                        runMapper(),
                        sessionId,
                        userId,
                        RUN_RUNNING,
                        RUN_WAITING_CONFIRM)
                .stream()
                .findFirst();
    }

    /**
     * Transitions a non-terminal run owned by {@code userId} to {@code status}.
     * Terminal states ({@code COMPLETED}, {@code CANCELLED}, {@code FAILED}) are immutable.
     * Transitioning back to {@code RUNNING} is only allowed from {@code WAITING_CONFIRM}.
     */
    public boolean markStatus(long runId, long userId, String status, String errorMsg) {
        String safeStatus = normalizeRunStatus(status);
        int updated;
        if (TERMINAL_RUN_STATUSES.contains(safeStatus)) {
            updated = jdbc.update(
                    "UPDATE agent_runs SET status = ?, error_message = ?, finished_at = ? "
                            + "WHERE id = ? AND user_id = ? AND status NOT IN (?, ?, ?)",
                    safeStatus,
                    errorMsg,
                    toTimestamp(Instant.now()),
                    runId,
                    userId,
                    RUN_COMPLETED,
                    RUN_CANCELLED,
                    RUN_FAILED);
        } else if (RUN_RUNNING.equals(safeStatus)) {
            updated = jdbc.update(
                    "UPDATE agent_runs SET status = ?, error_message = ?, finished_at = NULL "
                            + "WHERE id = ? AND user_id = ? AND status = ?",
                    safeStatus,
                    errorMsg,
                    runId,
                    userId,
                    RUN_WAITING_CONFIRM);
        } else {
            updated = jdbc.update(
                    "UPDATE agent_runs SET status = ?, error_message = ?, finished_at = NULL "
                            + "WHERE id = ? AND user_id = ? AND status NOT IN (?, ?, ?)",
                    safeStatus,
                    errorMsg,
                    runId,
                    userId,
                    RUN_COMPLETED,
                    RUN_CANCELLED,
                    RUN_FAILED);
        }
        return updated == 1;
    }

    public boolean saveCheckpoint(long runId, long userId, String checkpointJson) {
        int updated = jdbc.update(
                "UPDATE agent_runs SET checkpoint_json = ? WHERE id = ? AND user_id = ?",
                checkpointJson,
                runId,
                userId);
        return updated == 1;
    }

    public Optional<String> loadCheckpoint(long runId, long userId) {
        List<String> rows = jdbc.query(
                "SELECT checkpoint_json FROM agent_runs WHERE id = ? AND user_id = ?",
                (rs, rowNum) -> rs.getString(1),
                runId,
                userId);
        if (rows.isEmpty() || rows.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(rows.get(0));
    }

    /**
     * Atomically increments {@code step_count} for a run owned by {@code userId}.
     *
     * @return the updated {@code step_count}, or {@code -1} if the run does not exist or is not owned by {@code userId}
     */
    public int incrementStep(long runId, long userId) {
        Integer result = tx.execute(status -> {
            int updated = jdbc.update(
                    "UPDATE agent_runs SET step_count = step_count + 1 WHERE id = ? AND user_id = ?",
                    runId,
                    userId);
            if (updated != 1) {
                return -1;
            }
            Integer count = jdbc.queryForObject(
                    "SELECT step_count FROM agent_runs WHERE id = ? AND user_id = ?",
                    Integer.class,
                    runId,
                    userId);
            return count == null ? -1 : count;
        });
        return result == null ? -1 : result;
    }

    private static RowMapper<AgentRun> runMapper() {
        return (rs, rowNum) -> new AgentRun(
                rs.getLong(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getString(4),
                rs.getString(5),
                rs.getInt(6),
                rs.getString(7),
                toInstant(rs.getTimestamp(8)),
                toInstant(rs.getTimestamp(9)));
    }
}
