package com.example.governance.askdata.chat;

import com.example.governance.askdata.engine.ChartRecommender.ChartSpec;
import com.example.governance.askdata.engine.ChartRecommender.ColumnMeta;
import com.example.governance.askdata.model.AskDataModelModels;
import com.example.governance.askdata.rag.AskDataRagPipeline.RetrievedChunk;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Storage and ownership enforcement for AskData chat sessions, turns, and user feedback. */
public class AskDataSessionStore {

    public static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> VALID_TARGET_TYPES = Set.of("BI_DATASET", "DATA_SOURCE");
    private static final Set<String> VALID_STATUSES = Set.of("SUCCESS", "SQL_ERROR", "LLM_ERROR", "BLOCKED");
    private static final Set<String> VALID_FEEDBACK = Set.of("UP", "DOWN");
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<RetrievedChunk>> CHUNK_LIST_TYPE = new TypeReference<>() {};

    private static final String SESSION_COLS =
            "id,title,target_type,target_id,target_tables_json,model_id,user_id,created_at,updated_at";

    public static final String MESSAGE_COLS =
            "id,session_id,user_id,username,target_type,target_id,target_name,model_name,"
                    + "question,rewritten_question,retrieved_chunks_json,generated_sql,retried_sql,"
                    + "chart_spec_json,result_preview_json,answer_summary,followup_questions_json,"
                    + "row_count,rag_ms,llm_ms,sql_ms,total_ms,prompt_tokens,completion_tokens,"
                    + "status,error_message,feedback,feedback_note,feedback_status,"
                    + "promoted_knowledge_id,created_at";

    public record SessionView(
            long id,
            String title,
            String targetType,
            long targetId,
            List<String> tables,
            Long modelId,
            long userId,
            String createdAt,
            String updatedAt) {}

    public record ResultPreview(List<ColumnMeta> columns, List<Map<String, Object>> rows) {}

    public record MessageView(
            long id,
            long sessionId,
            long userId,
            String username,
            String targetType,
            long targetId,
            String targetName,
            String modelName,
            String question,
            String rewrittenQuestion,
            List<RetrievedChunk> retrievedChunks,
            String generatedSql,
            String retriedSql,
            ChartSpec chartSpec,
            ResultPreview resultPreview,
            String answerSummary,
            List<String> followupQuestions,
            int rowCount,
            int ragMs,
            int llmMs,
            int sqlMs,
            int totalMs,
            int promptTokens,
            int completionTokens,
            String status,
            String errorMessage,
            String feedback,
            String feedbackNote,
            String feedbackStatus,
            Long promotedKnowledgeId,
            String createdAt) {

        public String effectiveSql() {
            if (retriedSql != null && !retriedSql.isBlank()) {
                return retriedSql;
            }
            return generatedSql;
        }
    }

    public record MessageSaveDraft(
            long sessionId,
            long userId,
            String username,
            String targetType,
            long targetId,
            String targetName,
            String modelName,
            String question,
            String rewrittenQuestion,
            List<RetrievedChunk> retrievedChunks,
            String generatedSql,
            String retriedSql,
            ChartSpec chartSpec,
            ResultPreview resultPreview,
            String answerSummary,
            List<String> followupQuestions,
            int rowCount,
            int ragMs,
            int llmMs,
            int sqlMs,
            int totalMs,
            int promptTokens,
            int completionTokens,
            String status,
            String errorMessage) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;

    public AskDataSessionStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager"));
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    public List<SessionView> list(long userId, String keyword) {
        StringBuilder sql = new StringBuilder("SELECT ").append(SESSION_COLS)
                .append(" FROM askdata_sessions WHERE user_id=?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND LOWER(title) LIKE ?");
            args.add("%" + keyword.trim().toLowerCase(Locale.ROOT) + "%");
        }
        sql.append(" ORDER BY updated_at DESC, id DESC");
        return jdbc.query(sql.toString(), sessionMapper(), args.toArray());
    }

    public Optional<SessionView> findOwned(long sessionId, long userId) {
        return jdbc.query(
                "SELECT " + SESSION_COLS + " FROM askdata_sessions WHERE id=? AND user_id=?",
                sessionMapper(),
                sessionId,
                userId)
                .stream()
                .findFirst();
    }

    public SessionView create(
            long userId,
            String title,
            String targetType,
            long targetId,
            List<String> tables,
            Long modelId) {
        String safeTitle = normalizeTitle(title);
        String safeTargetType = normalizeTargetType(targetType);
        if (targetId < 1) {
            throw new IllegalArgumentException("查询目标 ID 无效");
        }
        String tablesJson = writeJson(normalizeTables(tables));
        Long id = tx.execute(status -> {
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO askdata_sessions(title,target_type,target_id,target_tables_json,model_id,user_id) "
                                + "VALUES (?,?,?,?,?,?)",
                        new String[]{"id"});
                ps.setString(1, safeTitle);
                ps.setString(2, safeTargetType);
                ps.setLong(3, targetId);
                ps.setString(4, tablesJson);
                if (modelId == null || modelId < 1) {
                    ps.setNull(5, Types.BIGINT);
                } else {
                    ps.setLong(5, modelId);
                }
                ps.setLong(6, userId);
                return ps;
            }, keyHolder);
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new IllegalStateException("生成会话 ID 失败");
            }
            return key.longValue();
        });
        if (id == null) {
            throw new IllegalStateException("创建会话失败");
        }
        return findOwned(id, userId).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    public SessionView update(
            long sessionId,
            long userId,
            String title,
            String targetType,
            Long targetId,
            List<String> tables,
            Long modelId) {
        return tx.execute(status -> {
            SessionView existing = findOwned(sessionId, userId)
                    .orElseThrow(() -> new EmptyResultDataAccessException(1));
            String nextTitle = (title != null && !title.isBlank())
                    ? normalizeTitle(title)
                    : existing.title();
            String nextTargetType = (targetType != null && !targetType.isBlank())
                    ? normalizeTargetType(targetType)
                    : existing.targetType();
            if (targetId != null && targetId < 1) {
                throw new IllegalArgumentException("查询目标 ID 无效");
            }
            long nextTargetId = targetId != null ? targetId : existing.targetId();
            List<String> nextTables = tables != null ? normalizeTables(tables) : existing.tables();
            Long nextModelId = (modelId != null && modelId < 1) ? null : modelId;

            jdbc.update(
                    "UPDATE askdata_sessions SET title=?, target_type=?, target_id=?, target_tables_json=?, "
                            + "model_id=?, updated_at=CURRENT_TIMESTAMP WHERE id=? AND user_id=?",
                    ps -> {
                        ps.setString(1, nextTitle);
                        ps.setString(2, nextTargetType);
                        ps.setLong(3, nextTargetId);
                        ps.setString(4, writeJson(nextTables));
                        if (nextModelId == null) {
                            ps.setNull(5, Types.BIGINT);
                        } else {
                            ps.setLong(5, nextModelId);
                        }
                        ps.setLong(6, sessionId);
                        ps.setLong(7, userId);
                    });
            return findOwned(sessionId, userId).orElseThrow(() -> new EmptyResultDataAccessException(1));
        });
    }

    public void delete(long sessionId, long userId) {
        int deleted = jdbc.update("DELETE FROM askdata_sessions WHERE id=? AND user_id=?", sessionId, userId);
        if (deleted == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public List<MessageView> listMessages(long sessionId, long userId) {
        if (findOwned(sessionId, userId).isEmpty()) {
            throw new EmptyResultDataAccessException(1);
        }
        return jdbc.query(
                "SELECT " + MESSAGE_COLS + " FROM askdata_messages WHERE session_id=? AND user_id=? "
                        + "ORDER BY created_at ASC, id ASC",
                messageMapper(mapper),
                sessionId,
                userId);
    }

    public List<MessageView> recentHistory(long sessionId, int limit) {
        int safeLimit = Math.max(1, Math.min(20, limit));
        List<MessageView> desc = jdbc.query(
                "SELECT " + MESSAGE_COLS + " FROM askdata_messages WHERE session_id=? "
                        + "ORDER BY created_at DESC, id DESC LIMIT ?",
                messageMapper(mapper),
                sessionId,
                safeLimit);
        if (desc.isEmpty()) {
            return List.of();
        }
        List<MessageView> asc = new ArrayList<>(desc);
        Collections.reverse(asc);
        return List.copyOf(asc);
    }

    public MessageView saveMessage(MessageSaveDraft draft) {
        if (draft == null) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        String safeStatus = normalizeStatus(draft.status());
        String safeTargetType = normalizeTargetType(draft.targetType());
        String chunksJson = writeJson(draft.retrievedChunks() == null ? List.of() : draft.retrievedChunks());
        String chartJson = draft.chartSpec() == null ? null : writeJson(draft.chartSpec());
        String previewJson = draft.resultPreview() == null ? null : writeJson(draft.resultPreview());
        String followupsJson = writeJson(draft.followupQuestions() == null ? List.of() : draft.followupQuestions());

        Long id = tx.execute(status -> {
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO askdata_messages(session_id,user_id,username,target_type,target_id,target_name,"
                                + "model_name,question,rewritten_question,retrieved_chunks_json,generated_sql,retried_sql,"
                                + "chart_spec_json,result_preview_json,answer_summary,followup_questions_json,"
                                + "row_count,rag_ms,llm_ms,sql_ms,total_ms,prompt_tokens,completion_tokens,"
                                + "status,error_message,feedback_status) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'NONE')",
                        new String[]{"id"});
                ps.setLong(1, draft.sessionId());
                ps.setLong(2, draft.userId());
                ps.setString(3, AskDataModelModels.truncate(draft.username(), 64));
                ps.setString(4, safeTargetType);
                ps.setLong(5, draft.targetId());
                ps.setString(6, AskDataModelModels.truncate(draft.targetName(), 160));
                ps.setString(7, AskDataModelModels.truncate(draft.modelName(), 160));
                ps.setString(8, draft.question());
                setNullableString(ps, 9, draft.rewrittenQuestion());
                ps.setString(10, chunksJson);
                setNullableString(ps, 11, draft.generatedSql());
                setNullableString(ps, 12, draft.retriedSql());
                setNullableString(ps, 13, chartJson);
                setNullableString(ps, 14, previewJson);
                setNullableString(ps, 15, draft.answerSummary());
                ps.setString(16, followupsJson);
                ps.setInt(17, Math.max(0, draft.rowCount()));
                ps.setInt(18, Math.max(0, draft.ragMs()));
                ps.setInt(19, Math.max(0, draft.llmMs()));
                ps.setInt(20, Math.max(0, draft.sqlMs()));
                ps.setInt(21, Math.max(0, draft.totalMs()));
                ps.setInt(22, Math.max(0, draft.promptTokens()));
                ps.setInt(23, Math.max(0, draft.completionTokens()));
                ps.setString(24, safeStatus);
                setNullableString(ps, 25, draft.errorMessage());
                return ps;
            }, keyHolder);
            jdbc.update(
                    "UPDATE askdata_sessions SET updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    draft.sessionId());
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new IllegalStateException("生成消息 ID 失败");
            }
            return key.longValue();
        });
        if (id == null) {
            throw new IllegalStateException("保存问数消息失败");
        }
        return findOwnedMessage(id, draft.userId()).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    public Optional<MessageView> findOwnedMessage(long messageId, long userId) {
        return jdbc.query(
                "SELECT " + MESSAGE_COLS + " FROM askdata_messages WHERE id=? AND user_id=?",
                messageMapper(mapper),
                messageId,
                userId)
                .stream()
                .findFirst();
    }

    public MessageView submitFeedback(long messageId, long userId, String feedback, String note) {
        if (feedback == null || feedback.isBlank()) {
            throw new IllegalArgumentException("反馈类型不能为空");
        }
        String normalized = feedback.trim().toUpperCase(Locale.ROOT);
        if (!VALID_FEEDBACK.contains(normalized)) {
            throw new IllegalArgumentException("不支持的反馈类型: " + feedback);
        }
        String feedbackStatus = "DOWN".equals(normalized) ? "PENDING" : "NONE";
        String safeNote = (note == null || note.isBlank()) ? null : AskDataModelModels.truncate(note.trim(), 500);
        int updated = jdbc.update(
                "UPDATE askdata_messages SET feedback=?, feedback_note=?, feedback_status=? "
                        + "WHERE id=? AND user_id=?",
                normalized,
                safeNote,
                feedbackStatus,
                messageId,
                userId);
        if (updated == 0) {
            throw new EmptyResultDataAccessException(1);
        }
        return findOwnedMessage(messageId, userId).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    public static RowMapper<MessageView> messageMapper(ObjectMapper mapper) {
        return (rs, rowNum) -> mapMessageRow(rs, mapper);
    }

    private RowMapper<SessionView> sessionMapper() {
        return (rs, rowNum) -> new SessionView(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getLong(4),
                readJson(mapper, rs.getString(5), STRING_LIST_TYPE, List.of()),
                rs.getObject(6, Long.class),
                rs.getLong(7),
                formatTimestamp(rs.getTimestamp(8)),
                formatTimestamp(rs.getTimestamp(9)));
    }

    private static MessageView mapMessageRow(ResultSet rs, ObjectMapper mapper) throws SQLException {
        return new MessageView(
                rs.getLong(1),
                rs.getLong(2),
                rs.getLong(3),
                rs.getString(4),
                rs.getString(5),
                rs.getLong(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                readJson(mapper, rs.getString(11), CHUNK_LIST_TYPE, List.of()),
                rs.getString(12),
                rs.getString(13),
                readNullableJson(mapper, rs.getString(14), ChartSpec.class),
                readNullableJson(mapper, rs.getString(15), ResultPreview.class),
                rs.getString(16),
                readJson(mapper, rs.getString(17), STRING_LIST_TYPE, List.of()),
                rs.getInt(18),
                rs.getInt(19),
                rs.getInt(20),
                rs.getInt(21),
                rs.getInt(22),
                rs.getInt(23),
                rs.getInt(24),
                rs.getString(25),
                rs.getString(26),
                rs.getString(27),
                rs.getString(28),
                rs.getString(29),
                rs.getObject(30, Long.class),
                formatTimestamp(rs.getTimestamp(31)));
    }

    private static String normalizeTitle(String title) {
        if (title == null || title.isBlank()) {
            return "新对话";
        }
        return AskDataModelModels.truncate(title.trim(), 255);
    }

    private static String normalizeTargetType(String targetType) {
        if (targetType == null || targetType.isBlank()) {
            throw new IllegalArgumentException("查询目标类型不能为空");
        }
        String norm = targetType.trim().toUpperCase(Locale.ROOT);
        if (!VALID_TARGET_TYPES.contains(norm)) {
            throw new IllegalArgumentException("不支持的查询目标类型: " + targetType);
        }
        return norm;
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("消息状态不能为空");
        }
        String norm = status.trim().toUpperCase(Locale.ROOT);
        if (!VALID_STATUSES.contains(norm)) {
            throw new IllegalArgumentException("不支持的消息状态: " + status);
        }
        return norm;
    }

    private static List<String> normalizeTables(List<String> tables) {
        if (tables == null || tables.isEmpty()) {
            return List.of();
        }
        return tables.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(String::trim)
                .distinct()
                .limit(50)
                .toList();
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化会话数据失败", ex);
        }
    }

    private static <T> T readJson(ObjectMapper mapper, String json, TypeReference<T> type, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            T parsed = mapper.readValue(json, type);
            return parsed != null ? parsed : fallback;
        } catch (JsonProcessingException ex) {
            return fallback;
        }
    }

    private static <T> T readNullableJson(ObjectMapper mapper, String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private static void setNullableString(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }

    public static String formatTimestamp(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().format(DISPLAY_TIME);
    }
}
