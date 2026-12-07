package com.example.governance.askdata.knowledge;

import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.ChunkDraft;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.Directory;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.KnowledgeItem;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.PagedKnowledgeItems;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.SaveKnowledgeRequest;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.StoredChunk;
import com.example.governance.askdata.model.AskDataModelModels;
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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Storage and indexing state management for AskData knowledge items and vector chunks. */
public class AskDataKnowledgeStore {

    private static final Set<String> VALID_ITEM_TYPES = Set.of("TERM", "SQL_EXAMPLE", "RULE", "DOCUMENT");
    private static final Set<String> VALID_SCOPE_TYPES = Set.of("GLOBAL", "BI_DATASET", "DATA_SOURCE");
    private static final Set<String> VALID_INDEX_STATUSES = Set.of("PENDING", "INDEXING", "READY", "FAILED");
    private static final Set<String> VALID_SOURCE_TYPES = Set.of("MANUAL", "DOC_IMPORT", "LOG_PROMOTED");
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<Double>> DOUBLE_LIST_TYPE = new TypeReference<>() {};

    private static final String ITEM_COLS =
            "id,dir_id,item_type,title,content,synonyms_json,sql_text,scope_type,scope_id,scope_name,"
                    + "chunk_size,chunk_overlap,chunk_count,index_status,index_error,embedding_model_id,"
                    + "indexed_at,source_type,enabled,created_at,updated_at";
    private static final String STORED_CHUNK_SELECT =
            "SELECT c.id, c.item_id, i.item_type, i.title, i.scope_type, i.scope_id, i.scope_name, "
                    + "i.enabled, c.chunk_index, c.chunk_text, c.token_count, c.embedding_model_id, "
                    + "c.embedding_dim, c.embedding_json "
                    + "FROM askdata_knowledge_chunks c "
                    + "JOIN askdata_knowledge_items i ON c.item_id = i.id";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;

    public AskDataKnowledgeStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.mapper = mapper;
    }

    public long create(SaveKnowledgeRequest req, long userId) {
        ValidatedItem item = validate(req);
        String synonymsJson = writeJson(item.synonyms());
        Long id = tx.execute(status -> {
            ensureDirExists(item.dirId());
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO askdata_knowledge_items(dir_id,item_type,title,content,synonyms_json,"
                                + "sql_text,scope_type,scope_id,scope_name,chunk_size,chunk_overlap,"
                                + "chunk_count,index_status,source_type,enabled,created_by) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,0,'PENDING',?,?,?)",
                        new String[]{"id"});
                bindSaveParams(ps, item, synonymsJson);
                ps.setLong(14, userId);
                return ps;
            }, keyHolder);
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new IllegalStateException("生成知识条目ID失败");
            }
            return key.longValue();
        });
        if (id == null) {
            throw new IllegalStateException("创建知识条目失败");
        }
        return id;
    }

    public void update(long id, SaveKnowledgeRequest req) {
        ValidatedItem item = validate(req);
        String synonymsJson = writeJson(item.synonyms());
        tx.executeWithoutResult(status -> {
            ensureItemExists(id);
            ensureDirExists(item.dirId());
            jdbc.update(
                    "UPDATE askdata_knowledge_items SET dir_id=?,item_type=?,title=?,content=?,synonyms_json=?,"
                            + "sql_text=?,scope_type=?,scope_id=?,scope_name=?,chunk_size=?,chunk_overlap=?,"
                            + "source_type=?,enabled=?,index_status='PENDING',index_error=NULL,"
                            + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    ps -> {
                        bindSaveParams(ps, item, synonymsJson);
                        ps.setLong(14, id);
                    });
        });
    }

    public Optional<KnowledgeItem> find(long id) {
        return jdbc.query("SELECT " + ITEM_COLS + " FROM askdata_knowledge_items WHERE id=?", itemMapper(), id)
                .stream()
                .findFirst();
    }

    public PagedKnowledgeItems list(
            Long dirId,
            String itemType,
            String scopeType,
            String indexStatus,
            Boolean enabled,
            String keyword,
            int page,
            int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();

        if (dirId != null) {
            List<Directory> allDirs = jdbc.query(
                    "SELECT id, parent_id, name, sort_order FROM askdata_knowledge_dirs ORDER BY sort_order, id",
                    (rs, row) -> new Directory(rs.getLong(1), rs.getObject(2, Long.class), rs.getString(3), rs.getInt(4)));
            Set<Long> subtreeIds = AskDataKnowledgeDirStore.collectSubtreeIds(allDirs, dirId);
            String placeholders = String.join(",", Collections.nCopies(subtreeIds.size(), "?"));
            where.append(" AND dir_id IN (").append(placeholders).append(")");
            args.addAll(subtreeIds);
        }
        if (itemType != null && !itemType.isBlank()) {
            where.append(" AND item_type=?");
            args.add(normalizeEnum(itemType, VALID_ITEM_TYPES, "不支持的知识类型"));
        }
        if (scopeType != null && !scopeType.isBlank()) {
            where.append(" AND scope_type=?");
            args.add(normalizeEnum(scopeType, VALID_SCOPE_TYPES, "不支持的作用域类型"));
        }
        if (indexStatus != null && !indexStatus.isBlank()) {
            where.append(" AND index_status=?");
            args.add(normalizeEnum(indexStatus, VALID_INDEX_STATUSES, "不支持的索引状态"));
        }
        if (enabled != null) {
            where.append(" AND enabled=?");
            args.add(enabled);
        }
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(title) LIKE ? OR LOWER(content) LIKE ? OR LOWER(synonyms_json) LIKE ? OR LOWER(COALESCE(sql_text,'')) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM askdata_knowledge_items" + where,
                Long.class,
                args.toArray());
        long totalCount = total == null ? 0L : total;

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(safeSize);
        queryArgs.add(offset);
        List<KnowledgeItem> items = jdbc.query(
                "SELECT " + ITEM_COLS + " FROM askdata_knowledge_items" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                itemMapper(),
                queryArgs.toArray());
        return new PagedKnowledgeItems(items, totalCount);
    }

    public void setEnabled(long id, boolean enabled) {
        int updated = jdbc.update(
                "UPDATE askdata_knowledge_items SET enabled=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                enabled,
                id);
        if (updated == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public void deleteBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        List<Long> distinctIds = ids.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (distinctIds.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(distinctIds.size(), "?"));
        tx.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM askdata_knowledge_chunks WHERE item_id IN (" + placeholders + ")", distinctIds.toArray());
            jdbc.update("DELETE FROM askdata_knowledge_items WHERE id IN (" + placeholders + ")", distinctIds.toArray());
        });
    }

    public void replaceChunks(
            long itemId,
            List<ChunkDraft> chunks,
            Long embeddingModelId,
            String indexStatus,
            String indexError) {
        String status = normalizeEnum(indexStatus, VALID_INDEX_STATUSES, "不支持的索引状态");
        String error = indexError == null || indexError.isBlank()
                ? null
                : AskDataModelModels.truncate(indexError, 1000);
        List<ChunkDraft> safeChunks = chunks == null ? List.of() : chunks;

        tx.executeWithoutResult(txStatus -> {
            if (jdbc.queryForList("SELECT id FROM askdata_knowledge_items WHERE id=? FOR UPDATE", Long.class, itemId).isEmpty()) {
                throw new EmptyResultDataAccessException(1);
            }
            jdbc.update("DELETE FROM askdata_knowledge_chunks WHERE item_id=?", itemId);
            for (ChunkDraft draft : safeChunks) {
                String embeddingJson = draft.embedding() == null ? null : writeJson(draft.embedding());
                jdbc.update(con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO askdata_knowledge_chunks(item_id,chunk_index,chunk_text,token_count,"
                                    + "embedding_model_id,embedding_dim,embedding_json) VALUES (?,?,?,?,?,?,?)");
                    ps.setLong(1, itemId);
                    ps.setInt(2, draft.chunkIndex());
                    ps.setString(3, draft.chunkText());
                    ps.setInt(4, Math.max(0, draft.tokenCount()));
                    Long chunkModelId = draft.embeddingModelId() != null ? draft.embeddingModelId() : embeddingModelId;
                    if (chunkModelId == null) {
                        ps.setNull(5, Types.BIGINT);
                    } else {
                        ps.setLong(5, chunkModelId);
                    }
                    if (draft.embeddingDim() == null) {
                        ps.setNull(6, Types.INTEGER);
                    } else {
                        ps.setInt(6, draft.embeddingDim());
                    }
                    if (embeddingJson == null) {
                        ps.setNull(7, Types.VARCHAR);
                    } else {
                        ps.setString(7, embeddingJson);
                    }
                    return ps;
                });
            }
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "UPDATE askdata_knowledge_items SET chunk_count=?, index_status=?, index_error=?, "
                                + "embedding_model_id=?, indexed_at=CASE WHEN ?='READY' THEN CURRENT_TIMESTAMP ELSE indexed_at END, "
                                + "updated_at=CURRENT_TIMESTAMP WHERE id=?");
                ps.setInt(1, safeChunks.size());
                ps.setString(2, status);
                if (error == null) {
                    ps.setNull(3, Types.VARCHAR);
                } else {
                    ps.setString(3, error);
                }
                if (embeddingModelId == null) {
                    ps.setNull(4, Types.BIGINT);
                } else {
                    ps.setLong(4, embeddingModelId);
                }
                ps.setString(5, status);
                ps.setLong(6, itemId);
                return ps;
            });
        });
    }

    public void updateIndexStatus(long itemId, String status, String error) {
        String validStatus = normalizeEnum(status, VALID_INDEX_STATUSES, "不支持的索引状态");
        String cleanError = error == null || error.isBlank() ? null : AskDataModelModels.truncate(error, 1000);
        int updated = jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "UPDATE askdata_knowledge_items SET index_status=?, index_error=?, updated_at=CURRENT_TIMESTAMP WHERE id=?");
            ps.setString(1, validStatus);
            if (cleanError == null) {
                ps.setNull(2, Types.VARCHAR);
            } else {
                ps.setString(2, cleanError);
            }
            ps.setLong(3, itemId);
            return ps;
        });
        if (updated == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public List<String> buildIndexableTexts(KnowledgeItem item) {
        if (item == null) {
            return List.of();
        }
        return switch (item.itemType()) {
            case "DOCUMENT" -> DocumentChunker.chunk(item.content(), item.chunkSize(), item.chunkOverlap());
            case "TERM" -> List.of(formatTermText(item));
            case "SQL_EXAMPLE" -> List.of(formatSqlExampleText(item));
            case "RULE" -> List.of(formatRuleText(item));
            default -> List.of(item.title() + "\n" + item.content());
        };
    }

    public List<StoredChunk> listAllStoredChunks() {
        return jdbc.query(
                STORED_CHUNK_SELECT + " ORDER BY c.item_id ASC, c.chunk_index ASC",
                storedChunkMapper());
    }

    public List<StoredChunk> listStoredChunksByItem(long itemId) {
        return jdbc.query(
                STORED_CHUNK_SELECT + " WHERE c.item_id=? ORDER BY c.chunk_index ASC",
                storedChunkMapper(),
                itemId);
    }

    public List<Long> listAllEnabledIds() {
        return jdbc.queryForList(
                "SELECT id FROM askdata_knowledge_items WHERE enabled=TRUE ORDER BY id ASC",
                Long.class);
    }

    private static String formatTermText(KnowledgeItem item) {
        var sb = new StringBuilder();
        sb.append("业务术语：").append(item.title());
        if (item.synonyms() != null && !item.synonyms().isEmpty()) {
            sb.append("\n同义词：").append(String.join("、", item.synonyms()));
        }
        sb.append("\n口径定义：").append(item.content());
        return sb.toString();
    }

    private static String formatSqlExampleText(KnowledgeItem item) {
        var sb = new StringBuilder();
        sb.append("SQL样例：").append(item.title());
        if (item.synonyms() != null && !item.synonyms().isEmpty()) {
            sb.append("\n同义表达：").append(String.join("、", item.synonyms()));
        }
        sb.append("\n业务说明：").append(item.content());
        if (item.sqlText() != null && !item.sqlText().isBlank()) {
            sb.append("\n参考SQL：\n").append(item.sqlText().trim());
        }
        return sb.toString();
    }

    private static String formatRuleText(KnowledgeItem item) {
        var sb = new StringBuilder();
        sb.append("口径规则：").append(item.title());
        sb.append("\n规则说明：").append(item.content());
        if (item.sqlText() != null && !item.sqlText().isBlank()) {
            sb.append("\n约束条件：").append(item.sqlText().trim());
        }
        return sb.toString();
    }

    private void ensureDirExists(Long dirId) {
        if (dirId != null && jdbc.queryForList(
                "SELECT id FROM askdata_knowledge_dirs WHERE id=?", Long.class, dirId).isEmpty()) {
            throw new IllegalArgumentException("所属知识目录不存在");
        }
    }

    private void ensureItemExists(long id) {
        if (jdbc.queryForList("SELECT id FROM askdata_knowledge_items WHERE id=?", Long.class, id).isEmpty()) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    private RowMapper<KnowledgeItem> itemMapper() {
        return (rs, row) -> new KnowledgeItem(
                rs.getLong("id"),
                rs.getObject("dir_id", Long.class),
                rs.getString("item_type"),
                rs.getString("title"),
                rs.getString("content"),
                readStringList(rs.getString("synonyms_json")),
                rs.getString("sql_text"),
                rs.getString("scope_type"),
                rs.getObject("scope_id", Long.class),
                rs.getString("scope_name"),
                rs.getInt("chunk_size"),
                rs.getInt("chunk_overlap"),
                rs.getInt("chunk_count"),
                rs.getString("index_status"),
                rs.getString("index_error"),
                rs.getObject("embedding_model_id", Long.class),
                formatTimestamp(rs.getTimestamp("indexed_at")),
                rs.getString("source_type"),
                rs.getBoolean("enabled"),
                formatTimestamp(rs.getTimestamp("created_at")),
                formatTimestamp(rs.getTimestamp("updated_at")));
    }

    private RowMapper<StoredChunk> storedChunkMapper() {
        return (rs, row) -> new StoredChunk(
                rs.getLong("id"),
                rs.getLong("item_id"),
                rs.getString("item_type"),
                rs.getString("title"),
                rs.getString("scope_type"),
                rs.getObject("scope_id", Long.class),
                rs.getString("scope_name"),
                rs.getBoolean("enabled"),
                rs.getInt("chunk_index"),
                rs.getString("chunk_text"),
                rs.getInt("token_count"),
                rs.getObject("embedding_model_id", Long.class),
                nullableInt(rs, "embedding_dim"),
                readDoubleList(rs.getString("embedding_json")));
    }

    private static void bindSaveParams(PreparedStatement ps, ValidatedItem item, String synonymsJson)
            throws SQLException {
        if (item.dirId() == null) {
            ps.setNull(1, Types.BIGINT);
        } else {
            ps.setLong(1, item.dirId());
        }
        ps.setString(2, item.itemType());
        ps.setString(3, item.title());
        ps.setString(4, item.content());
        ps.setString(5, synonymsJson);
        if (item.sqlText() == null) {
            ps.setNull(6, Types.VARCHAR);
        } else {
            ps.setString(6, item.sqlText());
        }
        ps.setString(7, item.scopeType());
        if (item.scopeId() == null) {
            ps.setNull(8, Types.BIGINT);
        } else {
            ps.setLong(8, item.scopeId());
        }
        ps.setString(9, item.scopeName());
        ps.setInt(10, item.chunkSize());
        ps.setInt(11, item.chunkOverlap());
        ps.setString(12, item.sourceType());
        ps.setBoolean(13, item.enabled());
    }

    private ValidatedItem validate(SaveKnowledgeRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("知识条目参数不能为空");
        }
        String itemType = normalizeEnum(req.itemType(), VALID_ITEM_TYPES, "不支持的知识类型");
        String title = req.title() == null ? "" : req.title().trim();
        if (title.isEmpty() || title.length() > 255) {
            throw new IllegalArgumentException("标题不能为空且长度不能超过255字符");
        }
        String content = req.content() == null ? "" : req.content().trim();
        if (content.isEmpty()) {
            throw new IllegalArgumentException("知识内容不能为空");
        }
        List<String> synonyms = req.synonyms() == null
                ? List.of()
                : req.synonyms().stream()
                        .filter(s -> s != null && !s.isBlank())
                        .map(String::trim)
                        .distinct()
                        .toList();
        String sqlText = req.sqlText() == null || req.sqlText().isBlank() ? null : req.sqlText().trim();
        String scopeType = req.scopeType() == null || req.scopeType().isBlank()
                ? "GLOBAL"
                : normalizeEnum(req.scopeType(), VALID_SCOPE_TYPES, "不支持的作用域类型");
        Long scopeId = "GLOBAL".equals(scopeType) ? null : req.scopeId();
        String rawScopeName = req.scopeName() == null ? "" : req.scopeName().trim();
        String scopeName = rawScopeName.isEmpty()
                ? ("GLOBAL".equals(scopeType) ? "全局通用" : "")
                : AskDataModelModels.truncate(rawScopeName, 160);
        int chunkSize = DocumentChunker.clampChunkSize(req.chunkSize());
        int chunkOverlap = DocumentChunker.clampOverlap(req.chunkOverlap(), chunkSize);
        String sourceType = req.sourceType() == null || req.sourceType().isBlank()
                ? "MANUAL"
                : normalizeEnum(req.sourceType(), VALID_SOURCE_TYPES, "不支持的来源类型");
        boolean enabled = req.enabled() == null || req.enabled();

        return new ValidatedItem(
                req.dirId(),
                itemType,
                title,
                content,
                synonyms,
                sqlText,
                scopeType,
                scopeId,
                scopeName,
                chunkSize,
                chunkOverlap,
                sourceType,
                enabled);
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String errorMsg) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(errorMsg);
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(upper)) {
            throw new IllegalArgumentException(errorMsg + ": " + raw);
        }
        return upper;
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化JSON失败", e);
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = mapper.readValue(json, STRING_LIST_TYPE);
            return list == null ? List.of() : list;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private List<Double> readDoubleList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Double> list = mapper.readValue(json, DOUBLE_LIST_TYPE);
            return list == null ? List.of() : list;
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private static Integer nullableInt(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    private static String formatTimestamp(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().format(DISPLAY_TIME);
    }

    private record ValidatedItem(
            Long dirId,
            String itemType,
            String title,
            String content,
            List<String> synonyms,
            String sqlText,
            String scopeType,
            Long scopeId,
            String scopeName,
            int chunkSize,
            int chunkOverlap,
            String sourceType,
            boolean enabled) {}
}
