package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static com.example.governance.agent.session.AgentSessionModels.*;

/** User-isolated persistence store for {@code agent_messages}. */
public class AgentMessageStore {

    private static final int MAX_LIST_LIMIT = 200;

    private static final String MESSAGE_COLS =
            "id, session_id, user_id, run_id, role, content, tool_calls_json, "
                    + "attachments_json, cards_json, token_usage_json, created_at";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public AgentMessageStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager"));
    }

    public AgentMessage append(
            long sessionId,
            long userId,
            Long runId,
            String role,
            String content,
            String toolCallsJson,
            String attachmentsJson,
            String cardsJson,
            String tokenUsageJson) {
        String safeRole = normalizeRole(role);
        AgentMessage saved = tx.execute(status -> {
            Integer sessionOwned = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM agent_sessions WHERE id = ? AND user_id = ?",
                    Integer.class,
                    sessionId,
                    userId);
            if (sessionOwned == null || sessionOwned == 0) {
                throw new IllegalArgumentException("会话不存在或无权访问");
            }
            if (runId != null) {
                Integer runOwned = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM agent_runs WHERE id = ? AND session_id = ? AND user_id = ?",
                        Integer.class,
                        runId,
                        sessionId,
                        userId);
                if (runOwned == null || runOwned == 0) {
                    throw new IllegalArgumentException("运行记录不存在或无权访问");
                }
            }

            Timestamp nowTs = toTimestamp(Instant.now());
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO agent_messages(session_id, user_id, run_id, role, content, "
                                + "tool_calls_json, attachments_json, cards_json, token_usage_json, created_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        new String[]{"id"});
                ps.setLong(1, sessionId);
                ps.setLong(2, userId);
                setNullableLong(ps, 3, runId);
                ps.setString(4, safeRole);
                setNullableClob(ps, 5, content);
                setNullableClob(ps, 6, toolCallsJson);
                setNullableClob(ps, 7, attachmentsJson);
                setNullableClob(ps, 8, cardsJson);
                setNullableClob(ps, 9, tokenUsageJson);
                ps.setTimestamp(10, nowTs);
                return ps;
            }, keyHolder);
            long id = extractGeneratedId(keyHolder, "保存 AI 助手消息失败：未返回主键");

            jdbc.update(
                    "UPDATE agent_sessions "
                            + "SET last_message_at = GREATEST(COALESCE(last_message_at, ?), ?), "
                            + "    updated_at = GREATEST(updated_at, ?) "
                            + "WHERE id = ? AND user_id = ?",
                    nowTs,
                    nowTs,
                    nowTs,
                    sessionId,
                    userId);

            return jdbc.query(
                            "SELECT " + MESSAGE_COLS + " FROM agent_messages WHERE id = ? AND user_id = ?",
                            messageMapper(),
                            id,
                            userId)
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("保存 AI 助手消息后回查失败"));
        });
        if (saved == null) {
            throw new IllegalStateException("保存 AI 助手消息失败");
        }
        return saved;
    }

    /**
     * Lists messages for a session owned by {@code userId} in ascending chronological order ({@code id ASC}).
     * When {@code beforeId} is provided, returns up to {@code limit} messages immediately preceding {@code beforeId}.
     */
    public List<AgentMessage> listBySession(long sessionId, long userId, Long beforeId, int limit) {
        int safeLimit = Math.max(1, Math.min(MAX_LIST_LIMIT, limit));
        List<AgentMessage> desc;
        if (beforeId != null) {
            desc = jdbc.query(
                    "SELECT " + MESSAGE_COLS + " FROM agent_messages "
                            + "WHERE session_id = ? AND user_id = ? AND id < ? "
                            + "ORDER BY id DESC LIMIT ?",
                    messageMapper(),
                    sessionId,
                    userId,
                    beforeId,
                    safeLimit);
        } else {
            desc = jdbc.query(
                    "SELECT " + MESSAGE_COLS + " FROM agent_messages "
                            + "WHERE session_id = ? AND user_id = ? "
                            + "ORDER BY id DESC LIMIT ?",
                    messageMapper(),
                    sessionId,
                    userId,
                    safeLimit);
        }
        return reverseToAscending(desc);
    }

    /** Returns the most recent {@code limit} messages for the session in ascending chronological order. */
    public List<AgentMessage> listRecent(long sessionId, long userId, int limit) {
        return listBySession(sessionId, userId, null, limit);
    }

    private static List<AgentMessage> reverseToAscending(List<AgentMessage> desc) {
        if (desc.isEmpty()) {
            return List.of();
        }
        List<AgentMessage> asc = new ArrayList<>(desc);
        Collections.reverse(asc);
        return List.copyOf(asc);
    }

    private static RowMapper<AgentMessage> messageMapper() {
        return (rs, rowNum) -> new AgentMessage(
                rs.getLong(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getObject(4, Long.class),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                toInstant(rs.getTimestamp(11)));
    }
}
