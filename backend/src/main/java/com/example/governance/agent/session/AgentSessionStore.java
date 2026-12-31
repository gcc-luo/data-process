package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentSession;
import com.example.governance.agent.session.AgentSessionModels.PagedSessions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import static com.example.governance.agent.session.AgentSessionModels.*;

/** User-isolated persistence store for {@code agent_sessions}. */
public class AgentSessionStore {

    public static final String DEFAULT_TITLE = "新对话";
    private static final int MAX_TITLE_LENGTH = 255;
    private static final int MAX_PAGE_SIZE = 100;

    private static final String SELECT_SESSION_WITH_PENDING =
            "SELECT s.id, s.user_id, s.title, s.pinned, s.model_id, s.context_json, s.summary_text, "
                    + "s.last_message_at, s.created_at, s.updated_at, "
                    + "(SELECT COUNT(*) FROM agent_pending_actions p "
                    + " WHERE p.session_id = s.id AND p.user_id = ? "
                    + "   AND p.status = 'PENDING' AND p.expires_at > ?) AS pending_count "
                    + "FROM agent_sessions s ";

    private final JdbcTemplate jdbc;

    public AgentSessionStore(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public AgentSession create(long userId, String title, Long modelId, String contextJson) {
        String safeTitle = normalizeTitle(title);
        Long safeModelId = (modelId != null && modelId > 0) ? modelId : null;
        Instant now = Instant.now();
        Timestamp nowTs = toTimestamp(now);

        var keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO agent_sessions(user_id, title, pinned, model_id, context_json, created_at, updated_at) "
                            + "VALUES (?, ?, FALSE, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setLong(1, userId);
            ps.setString(2, safeTitle);
            setNullableLong(ps, 3, safeModelId);
            setNullableClob(ps, 4, contextJson);
            ps.setTimestamp(5, nowTs);
            ps.setTimestamp(6, nowTs);
            return ps;
        }, keyHolder);
        long id = extractGeneratedId(keyHolder, "创建 AI 助手会话失败：未返回主键");
        return findById(id, userId)
                .orElseThrow(() -> new IllegalStateException("创建 AI 助手会话后回查失败"));
    }

    public PagedSessions list(long userId, String keyword, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(MAX_PAGE_SIZE, size));
        long offset = (long) (safePage - 1) * safeSize;
        Timestamp nowTs = toTimestamp(Instant.now());

        StringBuilder where = new StringBuilder("WHERE s.user_id = ?");
        List<Object> filterArgs = new ArrayList<>();
        filterArgs.add(userId);
        if (keyword != null && !keyword.isBlank()) {
            String escaped = keyword.trim().toLowerCase(Locale.ROOT)
                    .replace("!", "!!")
                    .replace("%", "!%")
                    .replace("_", "!_");
            where.append(" AND LOWER(s.title) LIKE ? ESCAPE '!'");
            filterArgs.add("%" + escaped + "%");
        }

        Long totalValue = jdbc.queryForObject(
                "SELECT COUNT(*) FROM agent_sessions s " + where,
                Long.class,
                filterArgs.toArray());
        long total = totalValue == null ? 0L : totalValue;
        if (total == 0L || offset >= total || offset > Integer.MAX_VALUE) {
            return new PagedSessions(List.of(), total, safePage, safeSize);
        }

        List<Object> queryArgs = new ArrayList<>();
        queryArgs.add(userId);
        queryArgs.add(nowTs);
        queryArgs.addAll(filterArgs);
        queryArgs.add(safeSize);
        queryArgs.add((int) offset);

        String sql = SELECT_SESSION_WITH_PENDING
                + where
                + " ORDER BY s.pinned DESC, COALESCE(s.last_message_at, s.created_at) DESC, s.id DESC "
                + "LIMIT ? OFFSET ?";
        List<AgentSession> items = jdbc.query(sql, sessionMapper(), queryArgs.toArray());
        return new PagedSessions(items, total, safePage, safeSize);
    }

    public Optional<AgentSession> findById(long id, long userId) {
        Timestamp nowTs = toTimestamp(Instant.now());
        String sql = SELECT_SESSION_WITH_PENDING + "WHERE s.id = ? AND s.user_id = ?";
        return jdbc.query(sql, sessionMapper(), userId, nowTs, id, userId)
                .stream()
                .findFirst();
    }

    /**
     * Updates mutable metadata on a session owned by {@code userId}.
     *
     * @param title   new title; ignored when {@code null} or blank
     * @param pinned  new pinned state; ignored when {@code null}
     * @param modelId ignored when {@code null}; cleared to SQL {@code NULL} when {@code <= 0}; updated otherwise
     * @return {@code true} if a session owned by {@code userId} was updated
     */
    public boolean update(long id, long userId, String title, Boolean pinned, Long modelId) {
        StringBuilder setClause = new StringBuilder("updated_at = ?");
        List<Object> args = new ArrayList<>();
        args.add(toTimestamp(Instant.now()));

        if (title != null && !title.isBlank()) {
            setClause.append(", title = ?");
            args.add(normalizeTitle(title));
        }
        if (pinned != null) {
            setClause.append(", pinned = ?");
            args.add(pinned);
        }
        if (modelId != null) {
            if (modelId <= 0) {
                setClause.append(", model_id = NULL");
            } else {
                setClause.append(", model_id = ?");
                args.add(modelId);
            }
        }
        args.add(id);
        args.add(userId);

        int updated = jdbc.update(
                "UPDATE agent_sessions SET " + setClause + " WHERE id = ? AND user_id = ?",
                args.toArray());
        return updated == 1;
    }

    /** 会话标题是否仍为创建时的默认占位标题。 */
    public static boolean isDefaultTitle(String title) {
        return title == null || title.isBlank() || DEFAULT_TITLE.equals(title.trim());
    }

    /**
     * 仅在会话仍使用默认占位标题时写入自动生成的标题，避免覆盖用户手动重命名。
     *
     * @return {@code true} 表示标题已更新
     */
    public boolean updateTitleIfDefault(long id, long userId, String title) {
        if (title == null || title.isBlank()) {
            return false;
        }
        String safeTitle = normalizeTitle(title);
        int updated = jdbc.update(
                "UPDATE agent_sessions SET title = ?, updated_at = ? "
                        + "WHERE id = ? AND user_id = ? "
                        + "AND (title IS NULL OR TRIM(title) = '' OR TRIM(title) = ?)",
                safeTitle,
                toTimestamp(Instant.now()),
                id,
                userId,
                DEFAULT_TITLE);
        return updated == 1;
    }

    public boolean updateSummary(long id, long userId, String summary) {
        int updated = jdbc.update(
                "UPDATE agent_sessions SET summary_text = ?, updated_at = ? WHERE id = ? AND user_id = ?",
                summary,
                toTimestamp(Instant.now()),
                id,
                userId);
        return updated == 1;
    }

    public boolean touch(long id, long userId, String contextJson) {
        Timestamp nowTs = toTimestamp(Instant.now());
        int updated;
        if (contextJson != null) {
            updated = jdbc.update(
                    "UPDATE agent_sessions SET last_message_at = ?, updated_at = ?, context_json = ? "
                            + "WHERE id = ? AND user_id = ?",
                    nowTs,
                    nowTs,
                    contextJson,
                    id,
                    userId);
        } else {
            updated = jdbc.update(
                    "UPDATE agent_sessions SET last_message_at = ?, updated_at = ? "
                            + "WHERE id = ? AND user_id = ?",
                    nowTs,
                    nowTs,
                    id,
                    userId);
        }
        return updated == 1;
    }

    public boolean delete(long id, long userId) {
        int deleted = jdbc.update(
                "DELETE FROM agent_sessions WHERE id = ? AND user_id = ?",
                id,
                userId);
        return deleted == 1;
    }

    private static String normalizeTitle(String title) {
        if (title == null || title.isBlank()) {
            return DEFAULT_TITLE;
        }
        return truncate(title.trim(), MAX_TITLE_LENGTH);
    }

    private static RowMapper<AgentSession> sessionMapper() {
        return (rs, rowNum) -> new AgentSession(
                rs.getLong(1),
                rs.getLong(2),
                rs.getString(3),
                rs.getBoolean(4),
                rs.getObject(5, Long.class),
                rs.getString(6),
                rs.getString(7),
                toInstant(rs.getTimestamp(8)),
                toInstant(rs.getTimestamp(9)),
                toInstant(rs.getTimestamp(10)),
                rs.getInt(11));
    }
}
