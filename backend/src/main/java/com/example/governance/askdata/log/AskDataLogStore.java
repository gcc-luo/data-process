package com.example.governance.askdata.log;

import com.example.governance.askdata.chat.AskDataSessionStore;
import com.example.governance.askdata.chat.AskDataSessionStore.MessageView;
import com.example.governance.askdata.engine.AskDataSchemaResolver;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.SaveKnowledgeRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;
import com.example.governance.askdata.model.AskDataModelModels;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.bi.engine.BiDialect;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Storage, statistics, filtering, and knowledge-promotion closure for AskData Q&A logs. */
public class AskDataLogStore {

    private static final int MAX_BATCH_DELETE = 200;
    private static final Set<String> VALID_STATUSES = Set.of("SUCCESS", "SQL_ERROR", "LLM_ERROR", "BLOCKED");
    private static final Set<String> VALID_FEEDBACK = Set.of("UP", "DOWN");
    private static final Set<String> VALID_FEEDBACK_STATUSES = Set.of("NONE", "PENDING", "PROMOTED", "IGNORED");
    private static final Set<String> UPDATABLE_FEEDBACK_STATUSES = Set.of("IGNORED", "PENDING", "PROMOTED");
    private static final Set<String> VALID_SCOPE_TYPES = Set.of("GLOBAL", "BI_DATASET", "DATA_SOURCE");

    public record LogStats(
            long todayCount,
            double successRate,
            int avgTotalMs,
            int avgRagMs,
            int avgLlmMs,
            int avgSqlMs,
            long pendingDownvotes) {}

    public record PagedLogs(List<MessageView> items, long total) {}

    public record PromoteResult(long knowledgeId, String indexStatus) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final AskDataKnowledgeStore kbStore;
    private final AskDataRagPipeline ragPipeline;
    private final AskDataSchemaResolver schemaResolver;

    public AskDataLogStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            AskDataKnowledgeStore kbStore,
            AskDataRagPipeline ragPipeline) {
        this(jdbc, txManager, mapper, kbStore, ragPipeline, null);
    }

    public AskDataLogStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            AskDataKnowledgeStore kbStore,
            AskDataRagPipeline ragPipeline,
            AskDataSchemaResolver schemaResolver) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager"));
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.kbStore = Objects.requireNonNull(kbStore, "kbStore");
        this.ragPipeline = Objects.requireNonNull(ragPipeline, "ragPipeline");
        this.schemaResolver = schemaResolver;
    }

    public LogStats stats() {
        return jdbc.queryForObject(
                "SELECT "
                        + "COALESCE(SUM(CASE WHEN created_at >= CURRENT_DATE THEN 1 ELSE 0 END), 0) AS today_cnt, "
                        + "COUNT(*) AS total_cnt, "
                        + "COALESCE(SUM(CASE WHEN status = 'SUCCESS' THEN 1 ELSE 0 END), 0) AS ok_cnt, "
                        + "COALESCE(ROUND(AVG(total_ms)), 0) AS avg_total, "
                        + "COALESCE(ROUND(AVG(rag_ms)), 0) AS avg_rag, "
                        + "COALESCE(ROUND(AVG(llm_ms)), 0) AS avg_llm, "
                        + "COALESCE(ROUND(AVG(sql_ms)), 0) AS avg_sql, "
                        + "COALESCE(SUM(CASE WHEN feedback = 'DOWN' AND feedback_status = 'PENDING' THEN 1 ELSE 0 END), 0) AS pending_down "
                        + "FROM askdata_messages",
                (rs, rowNum) -> {
                    long today = rs.getLong(1);
                    long total = rs.getLong(2);
                    long ok = rs.getLong(3);
                    double rate = total == 0 ? 0.0 : Math.round((ok * 1000.0) / total) / 10.0;
                    return new LogStats(
                            today,
                            rate,
                            rs.getInt(4),
                            rs.getInt(5),
                            rs.getInt(6),
                            rs.getInt(7),
                            rs.getLong(8));
                });
    }

    public PagedLogs list(
            String keyword,
            String status,
            String feedback,
            String feedbackStatus,
            String startTime,
            String endTime,
            int page,
            int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();

        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(question) LIKE ? OR LOWER(username) LIKE ? "
                    + "OR LOWER(target_name) LIKE ? OR LOWER(COALESCE(generated_sql, '')) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status=?");
            args.add(normalizeEnum(status, VALID_STATUSES, "不支持的问答状态"));
        }
        if (feedback != null && !feedback.isBlank()) {
            where.append(" AND feedback=?");
            args.add(normalizeEnum(feedback, VALID_FEEDBACK, "不支持的反馈类型"));
        }
        if (feedbackStatus != null && !feedbackStatus.isBlank()) {
            where.append(" AND feedback_status=?");
            args.add(normalizeEnum(feedbackStatus, VALID_FEEDBACK_STATUSES, "不支持的反馈处理状态"));
        }
        Timestamp startTs = parseTimestamp(startTime, false);
        if (startTs != null) {
            where.append(" AND created_at >= ?");
            args.add(startTs);
        }
        Timestamp endTs = parseTimestamp(endTime, true);
        if (endTs != null) {
            where.append(" AND created_at <= ?");
            args.add(endTs);
        }

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM askdata_messages" + where,
                Long.class,
                args.toArray());
        long totalCount = total == null ? 0L : total;

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(safeSize);
        queryArgs.add(offset);
        List<MessageView> items = jdbc.query(
                "SELECT " + AskDataSessionStore.MESSAGE_COLS + " FROM askdata_messages" + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                AskDataSessionStore.messageMapper(mapper),
                queryArgs.toArray());
        return new PagedLogs(items, totalCount);
    }

    public Optional<MessageView> find(long id) {
        return jdbc.query(
                "SELECT " + AskDataSessionStore.MESSAGE_COLS + " FROM askdata_messages WHERE id=?",
                AskDataSessionStore.messageMapper(mapper),
                id)
                .stream()
                .findFirst();
    }

    public PromoteResult promoteToKnowledge(
            long logId,
            String title,
            String sqlText,
            String scopeType,
            Long scopeId,
            String scopeName,
            long operatorUserId) {
        MessageView log = find(logId).orElseThrow(() -> new EmptyResultDataAccessException(1));
        String candidateSql = (sqlText != null && !sqlText.isBlank()) ? sqlText.trim() : log.effectiveSql();
        if (candidateSql == null || candidateSql.isBlank()) {
            throw new IllegalArgumentException("该日志缺少可沉淀的 SQL 语句");
        }

        String effectiveTitle = (title != null && !title.isBlank())
                ? AskDataModelModels.truncate(title.trim(), 255)
                : AskDataModelModels.truncate(log.question(), 255);
        String effectiveScopeType = (scopeType != null && !scopeType.isBlank())
                ? normalizeEnum(scopeType, VALID_SCOPE_TYPES, "不支持的作用域类型")
                : log.targetType();
        Long effectiveScopeId;
        String effectiveScopeName;
        if ("GLOBAL".equals(effectiveScopeType)) {
            effectiveScopeId = null;
            effectiveScopeName = null;
        } else {
            effectiveScopeId = scopeId != null ? scopeId : log.targetId();
            effectiveScopeName = (scopeName != null && !scopeName.isBlank())
                    ? scopeName.trim()
                    : log.targetName();
        }

        BiDialect dialect = resolveTargetDialect(effectiveScopeType, effectiveScopeId);
        String validatedSql = AskDataSqlValidator.validateReadOnly(candidateSql, dialect);

        long kbId = kbStore.create(new SaveKnowledgeRequest(
                null,
                "SQL_EXAMPLE",
                effectiveTitle,
                log.question(),
                List.of(),
                validatedSql,
                effectiveScopeType,
                effectiveScopeId,
                effectiveScopeName,
                500,
                50,
                "LOG_PROMOTED",
                true), operatorUserId);

        String indexStatus = ragPipeline.reindexItem(kbId);
        tx.executeWithoutResult(status -> jdbc.update(
                "UPDATE askdata_messages SET feedback_status='PROMOTED', promoted_knowledge_id=? WHERE id=?",
                kbId,
                logId));
        return new PromoteResult(kbId, indexStatus);
    }

    public void setFeedbackStatus(long logId, String status) {
        String normalized = normalizeEnum(status, UPDATABLE_FEEDBACK_STATUSES, "不支持的反馈处理状态");
        int updated = jdbc.update(
                "UPDATE askdata_messages SET feedback_status=? WHERE id=?",
                normalized,
                logId);
        if (updated == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public void delete(long id) {
        int deleted = jdbc.update("DELETE FROM askdata_messages WHERE id=?", id);
        if (deleted == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public int deleteBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("请选择要删除的日志记录");
        }
        List<Long> cleanIds = ids.stream()
                .filter(id -> id != null && id > 0)
                .distinct()
                .toList();
        if (cleanIds.isEmpty() || cleanIds.size() > MAX_BATCH_DELETE) {
            throw new IllegalArgumentException("批量删除数量需在 1 到 " + MAX_BATCH_DELETE + " 条之间");
        }
        Integer deleted = tx.execute(status -> {
            String placeholders = String.join(",", Collections.nCopies(cleanIds.size(), "?"));
            return jdbc.update(
                    "DELETE FROM askdata_messages WHERE id IN (" + placeholders + ")",
                    cleanIds.toArray());
        });
        return deleted == null ? 0 : deleted;
    }

    private BiDialect resolveTargetDialect(String scopeType, Long scopeId) {
        if (scopeId == null || "GLOBAL".equalsIgnoreCase(scopeType)) {
            return null;
        }
        if (schemaResolver != null) {
            try {
                return schemaResolver.resolveDialect(scopeType, scopeId);
            } catch (RuntimeException ignored) {
                // Fall back to direct lookup or default dialect below.
            }
        }
        if ("DATA_SOURCE".equalsIgnoreCase(scopeType)) {
            return jdbc.query(
                    "SELECT source_type FROM data_sources WHERE id=?",
                    (rs, row) -> BiDialect.fromSourceType(rs.getString(1)),
                    scopeId)
                    .stream()
                    .findFirst()
                    .orElse(null);
        }
        return null;
    }

    private static String normalizeEnum(String value, Set<String> allowed, String errorMsg) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(errorMsg);
        }
        String norm = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(norm)) {
            throw new IllegalArgumentException(errorMsg + ": " + value);
        }
        return norm;
    }

    private static Timestamp parseTimestamp(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        try {
            return Timestamp.from(Instant.parse(text));
        } catch (DateTimeParseException ignored) {}
        try {
            return Timestamp.valueOf(LocalDateTime.parse(text.replace(' ', 'T')));
        } catch (DateTimeParseException ignored) {}
        try {
            LocalDate date = LocalDate.parse(text);
            LocalDateTime ldt = endOfDay ? date.atTime(23, 59, 59, 999_000_000) : date.atStartOfDay();
            return Timestamp.valueOf(ldt.atZone(ZoneId.systemDefault()).toLocalDateTime());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("时间格式无效: " + raw);
        }
    }
}
