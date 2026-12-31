package com.example.governance.agent.session;

import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static com.example.governance.agent.session.AgentSessionModels.*;

/** User-isolated persistence store for {@code agent_attachments}, plus system cleanup methods. */
public class AgentAttachmentStore {

    private static final int DEFAULT_EXPIRED_LIMIT = 500;
    private static final int MAX_EXPIRED_LIMIT = 5000;
    private static final int DELETE_BATCH_SIZE = 500;

    private static final String ATTACHMENT_COLS =
            "id, session_id, user_id, file_name, content_type, file_size, "
                    + "storage_path, parsed_meta_json, expires_at, created_at";

    private final JdbcTemplate jdbc;

    public AgentAttachmentStore(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    public AgentAttachment create(
            Long sessionId,
            long userId,
            String fileName,
            String contentType,
            long fileSize,
            String storagePath,
            String parsedMetaJson,
            Instant expiresAt) {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("附件文件名不能为空");
        }
        if (storagePath == null || storagePath.isBlank()) {
            throw new IllegalArgumentException("附件存储路径不能为空");
        }
        Objects.requireNonNull(expiresAt, "expiresAt");

        if (sessionId != null) {
            Integer sessionOwned = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM agent_sessions WHERE id = ? AND user_id = ?",
                    Integer.class,
                    sessionId,
                    userId);
            if (sessionOwned == null || sessionOwned == 0) {
                throw new IllegalArgumentException("关联的会话不存在或无权访问");
            }
        }

        String safeFileName = truncate(fileName.trim(), 255);
        String safeContentType = contentType == null ? null : truncate(contentType.trim(), 160);
        String safeStoragePath = truncate(storagePath.trim(), 512);
        long safeFileSize = Math.max(0L, fileSize);
        Timestamp expiresTs = toTimestamp(expiresAt);
        Timestamp nowTs = toTimestamp(Instant.now());

        var keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO agent_attachments("
                            + "session_id, user_id, file_name, content_type, file_size, "
                            + "storage_path, parsed_meta_json, expires_at, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[]{"id"});
            setNullableLong(ps, 1, sessionId);
            ps.setLong(2, userId);
            ps.setString(3, safeFileName);
            setNullableString(ps, 4, safeContentType);
            ps.setLong(5, safeFileSize);
            ps.setString(6, safeStoragePath);
            setNullableClob(ps, 7, parsedMetaJson);
            ps.setTimestamp(8, expiresTs);
            ps.setTimestamp(9, nowTs);
            return ps;
        }, keyHolder);
        long id = extractGeneratedId(keyHolder, "创建附件记录失败：未返回主键");
        return findById(id, userId)
                .orElseThrow(() -> new IllegalStateException("创建附件记录后回查失败"));
    }

    public Optional<AgentAttachment> findById(long id, long userId) {
        return jdbc.query(
                        "SELECT " + ATTACHMENT_COLS + " FROM agent_attachments WHERE id = ? AND user_id = ?",
                        attachmentMapper(),
                        id,
                        userId)
                .stream()
                .findFirst();
    }

    public boolean bindSession(long id, long userId, long sessionId) {
        int updated = jdbc.update(
                "UPDATE agent_attachments SET session_id = ? "
                        + "WHERE id = ? AND user_id = ? "
                        + "AND EXISTS (SELECT 1 FROM agent_sessions s WHERE s.id = ? AND s.user_id = ?)",
                sessionId,
                id,
                userId,
                sessionId,
                userId);
        return updated == 1;
    }

    /** System background cleanup: lists up to default limit of attachments expired at or before {@code now}. */
    public List<AgentAttachment> listExpired(Instant now) {
        return listExpired(now, DEFAULT_EXPIRED_LIMIT);
    }

    /** System background cleanup: lists up to {@code limit} attachments expired at or before {@code now}. */
    public List<AgentAttachment> listExpired(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        int safeLimit = Math.max(1, Math.min(MAX_EXPIRED_LIMIT, limit));
        return jdbc.query(
                "SELECT " + ATTACHMENT_COLS + " FROM agent_attachments "
                        + "WHERE expires_at <= ? ORDER BY id ASC LIMIT ?",
                attachmentMapper(),
                toTimestamp(now),
                safeLimit);
    }

    /** System background cleanup: deletes non-null, deduplicated attachment IDs in batches of 500. */
    public int deleteByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        List<Long> uniqueIds = new ArrayList<>(new LinkedHashSet<>(ids.stream().filter(Objects::nonNull).toList()));
        if (uniqueIds.isEmpty()) {
            return 0;
        }
        int totalDeleted = 0;
        for (int from = 0; from < uniqueIds.size(); from += DELETE_BATCH_SIZE) {
            int to = Math.min(from + DELETE_BATCH_SIZE, uniqueIds.size());
            List<Long> batch = uniqueIds.subList(from, to);
            String placeholders = String.join(",", Collections.nCopies(batch.size(), "?"));
            totalDeleted += jdbc.update(
                    "DELETE FROM agent_attachments WHERE id IN (" + placeholders + ")",
                    batch.toArray());
        }
        return totalDeleted;
    }

    private static RowMapper<AgentAttachment> attachmentMapper() {
        return (rs, rowNum) -> new AgentAttachment(
                rs.getLong(1),
                rs.getObject(2, Long.class),
                rs.getLong(3),
                rs.getString(4),
                rs.getString(5),
                rs.getLong(6),
                rs.getString(7),
                rs.getString(8),
                toInstant(rs.getTimestamp(9)),
                toInstant(rs.getTimestamp(10)));
    }
}
