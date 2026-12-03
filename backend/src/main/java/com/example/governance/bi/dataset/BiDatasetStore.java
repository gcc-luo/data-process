package com.example.governance.bi.dataset;

import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Persists BI dataset definitions, lineage tables, and field metadata. */
public class BiDatasetStore {
    private static final int MAX_DATASET_NAME_LENGTH = 160;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;
    private static final int MAX_NODE_KEY_LENGTH = 64;
    private static final int MAX_ALIAS_LENGTH = 64;
    private static final int MAX_FIELD_NAME_LENGTH = 255;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final BiDatasetGroupStore groupStore;

    public BiDatasetStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        this(jdbc, txManager, mapper, new BiDatasetGroupStore(jdbc, txManager));
    }

    public BiDatasetStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            BiDatasetGroupStore groupStore) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager));
        this.mapper = Objects.requireNonNull(mapper);
        this.groupStore = Objects.requireNonNull(groupStore);
    }

    public long create(SaveDatasetRequest req, long ownerId) {
        ValidatedRequest validated = validateRequest(req);
        Long datasetId = tx.execute(status -> {
            if (req.parentId() != null) {
                groupStore.assertFolderExists(req.parentId());
            }
            groupStore.assertSiblingUnique(req.parentId(), validated.name(), "DATASET", null);

            int sortOrder = groupStore.nextSortOrder(req.parentId());
            var groupKey = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO bi_dataset_groups(parent_id, name, node_type, sort_order, owner_id) "
                                + "VALUES (?, ?, 'DATASET', ?, ?)",
                        new String[]{"id"});
                if (req.parentId() == null) {
                    st.setNull(1, Types.BIGINT);
                } else {
                    st.setLong(1, req.parentId());
                }
                st.setString(2, validated.name());
                st.setInt(3, sortOrder);
                st.setLong(4, ownerId);
                return st;
            }, groupKey);
            Number groupNum = groupKey.getKey();
            if (groupNum == null) {
                throw new IllegalStateException("数据集目录节点 ID 生成失败");
            }
            long groupId = groupNum.longValue();

            var dsKey = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO bi_datasets(group_id, name, description, mode, union_json, sql_params_json, created_by) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                        new String[]{"id"});
                st.setLong(1, groupId);
                st.setString(2, validated.name());
                st.setString(3, validated.description());
                st.setString(4, validated.mode());
                st.setString(5, validated.unionJson());
                st.setString(6, validated.sqlParamsJson());
                st.setLong(7, ownerId);
                return st;
            }, dsKey);
            Number dsNum = dsKey.getKey();
            if (dsNum == null) {
                throw new IllegalStateException("数据集 ID 生成失败");
            }
            long id = dsNum.longValue();
            replaceTablesAndFields(id, req.union(), req.fields());
            return id;
        });
        return Objects.requireNonNull(datasetId);
    }

    public boolean update(long datasetId, SaveDatasetRequest req) {
        if (datasetId < 1) {
            throw new IllegalArgumentException("数据集 ID 无效");
        }
        ValidatedRequest validated = validateRequest(req);
        Boolean updated = tx.execute(status -> {
            List<Long> groupIds = jdbc.queryForList(
                    "SELECT group_id FROM bi_datasets WHERE id=? FOR UPDATE", Long.class, datasetId);
            if (groupIds.isEmpty()) {
                return false;
            }
            long groupId = groupIds.get(0);
            if (req.parentId() != null) {
                groupStore.assertFolderExists(req.parentId());
            }
            groupStore.assertSiblingUnique(req.parentId(), validated.name(), "DATASET", groupId);

            jdbc.update(
                    "UPDATE bi_dataset_groups SET parent_id=?, name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    req.parentId(), validated.name(), groupId);
            jdbc.update(
                    "UPDATE bi_datasets SET name=?, description=?, mode=?, union_json=?, sql_params_json=?, "
                            + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    validated.name(), validated.description(), validated.mode(),
                    validated.unionJson(), validated.sqlParamsJson(), datasetId);
            replaceTablesAndFields(datasetId, req.union(), req.fields());
            return true;
        });
        return Boolean.TRUE.equals(updated);
    }

    public boolean delete(long datasetId) {
        if (datasetId < 1) {
            throw new IllegalArgumentException("数据集 ID 无效");
        }
        Boolean deleted = tx.execute(status -> {
            List<Long> groupIds = jdbc.queryForList(
                    "SELECT group_id FROM bi_datasets WHERE id=? FOR UPDATE", Long.class, datasetId);
            if (groupIds.isEmpty()) {
                return false;
            }
            long groupId = groupIds.get(0);
            jdbc.update("DELETE FROM bi_datasets WHERE id=?", datasetId);
            jdbc.update("DELETE FROM bi_dataset_groups WHERE id=?", groupId);
            return true;
        });
        return Boolean.TRUE.equals(deleted);
    }

    public Optional<DatasetDetail> find(long datasetId) {
        if (datasetId < 1) {
            return Optional.empty();
        }
        List<DatasetDetail> rows = jdbc.query(
                "SELECT d.id, d.group_id, g.parent_id, d.name, d.description, d.mode, "
                        + "d.union_json, d.sql_params_json, d.created_at, d.updated_at "
                        + "FROM bi_datasets d "
                        + "JOIN bi_dataset_groups g ON g.id = d.group_id "
                        + "WHERE d.id=?",
                (rs, row) -> {
                    long id = rs.getLong(1);
                    Timestamp createdTs = rs.getTimestamp(9);
                    Timestamp updatedTs = rs.getTimestamp(10);
                    return new DatasetDetail(
                            id,
                            rs.getLong(2),
                            rs.getObject(3, Long.class),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getString(6),
                            readUnion(rs.getString(7)),
                            readSqlParams(rs.getString(8)),
                            List.of(),
                            createdTs == null ? null : createdTs.toInstant(),
                            updatedTs == null ? null : updatedTs.toInstant());
                },
                datasetId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        DatasetDetail row = rows.get(0);
        List<DatasetField> loadedFields = fields(row.id());
        return Optional.of(new DatasetDetail(
                row.id(),
                row.groupId(),
                row.parentId(),
                row.name(),
                row.description(),
                row.mode(),
                row.union(),
                row.sqlParams(),
                loadedFields,
                row.createdAt(),
                row.updatedAt()));
    }

    public int syncNodeFields(long datasetId, String nodeKey, List<DatasetField> discovered) {
        if (datasetId < 1) {
            throw new IllegalArgumentException("数据集 ID 无效");
        }
        String cleanNodeKey = requireNonBlank(nodeKey, MAX_NODE_KEY_LENGTH, "节点标识");
        Integer count = tx.execute(status -> {
            List<Long> groupIds = jdbc.queryForList(
                    "SELECT group_id FROM bi_datasets WHERE id=? FOR UPDATE", Long.class, datasetId);
            if (groupIds.isEmpty()) {
                throw new IllegalArgumentException("数据集不存在: " + datasetId);
            }
            long groupId = groupIds.get(0);
            Integer nodeCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM bi_dataset_tables WHERE dataset_id=? AND node_key=?",
                    Integer.class, datasetId, cleanNodeKey);
            if (nodeCount == null || nodeCount == 0) {
                throw new IllegalArgumentException("数据集节点不存在: " + cleanNodeKey);
            }

            List<DatasetField> existing = fields(datasetId);
            Set<String> existingOriginsForNode = new HashSet<>();
            Set<String> usedDisplayNames = new HashSet<>();
            int nextSort = 0;
            for (DatasetField field : existing) {
                if (field.displayName() != null && !field.displayName().isBlank()) {
                    usedDisplayNames.add(field.displayName().trim());
                }
                if (!field.isCalculated()
                        && cleanNodeKey.equals(field.tableNodeKey())
                        && field.originName() != null) {
                    existingOriginsForNode.add(field.originName().trim().toLowerCase(Locale.ROOT));
                }
                if (field.sortOrder() >= nextSort) {
                    nextSort = field.sortOrder() + 1;
                }
            }

            int added = 0;
            if (discovered != null) {
                for (DatasetField col : discovered) {
                    if (col == null || col.isCalculated()) {
                        continue;
                    }
                    String origin = requireNonBlank(col.originName(), MAX_FIELD_NAME_LENGTH, "字段原名");
                    String originKey = origin.toLowerCase(Locale.ROOT);
                    if (!existingOriginsForNode.add(originKey)) {
                        continue;
                    }
                    String dataType = normalizeOrInferDataType(col.dataType());
                    String fieldGroup = normalizeOrInferFieldGroup(col.fieldGroup(), dataType);
                    String baseDisplay = (col.displayName() == null || col.displayName().isBlank())
                            ? origin
                            : trimMax(col.displayName(), MAX_FIELD_NAME_LENGTH, "字段展示名");
                    String displayName = disambiguateDisplayName(baseDisplay, cleanNodeKey, usedDisplayNames);
                    usedDisplayNames.add(displayName);

                    jdbc.update(
                            "INSERT INTO bi_dataset_fields(dataset_id, table_node_key, origin_name, display_name, "
                                    + "data_type, field_group, is_calculated, expression, checked, sort_order) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, FALSE, NULL, ?, ?)",
                            datasetId, cleanNodeKey, origin, displayName, dataType, fieldGroup, col.checked(), nextSort++);
                    added++;
                }
            }

            jdbc.update("UPDATE bi_datasets SET updated_at=CURRENT_TIMESTAMP WHERE id=?", datasetId);
            jdbc.update("UPDATE bi_dataset_groups SET updated_at=CURRENT_TIMESTAMP WHERE id=?", groupId);
            return added;
        });
        return count == null ? 0 : count;
    }

    public List<DatasetField> fields(long datasetId) {
        return jdbc.query(
                "SELECT id, table_node_key, origin_name, display_name, data_type, field_group, "
                        + "is_calculated, expression, checked, sort_order "
                        + "FROM bi_dataset_fields "
                        + "WHERE dataset_id=? "
                        + "ORDER BY sort_order ASC, id ASC",
                (rs, row) -> new DatasetField(
                        rs.getLong(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getBoolean(7),
                        rs.getString(8),
                        rs.getBoolean(9),
                        rs.getInt(10)),
                datasetId);
    }

    private void replaceTablesAndFields(long datasetId, UnionNode union, List<DatasetField> fields) {
        jdbc.update("DELETE FROM bi_dataset_tables WHERE dataset_id=?", datasetId);
        jdbc.update("DELETE FROM bi_dataset_fields WHERE dataset_id=?", datasetId);

        List<UnionNode> nodes = BiDatasetModels.flattenNodes(union);
        Set<String> nodeKeys = new HashSet<>();
        for (int i = 0; i < nodes.size(); i++) {
            UnionNode node = nodes.get(i);
            String nodeKey = requireNonBlank(node.nodeKey(), MAX_NODE_KEY_LENGTH, "节点标识");
            if (!nodeKeys.add(nodeKey)) {
                throw new IllegalArgumentException("重复的节点标识: " + nodeKey);
            }
            if (node.sourceId() == null || node.sourceId() < 1) {
                throw new IllegalArgumentException("节点缺少有效数据源");
            }
            String tableType = node.tableType() == null ? "" : node.tableType().trim().toUpperCase(Locale.ROOT);
            if (!"DB".equals(tableType) && !"SQL".equals(tableType)) {
                throw new IllegalArgumentException("不支持的数据节点类型: " + node.tableType());
            }
            String tableName = trimOptional(node.tableName(), 255);
            String sqlText = node.sqlText() == null ? null : node.sqlText().trim();
            if ("DB".equals(tableType) && (tableName == null || tableName.isBlank())) {
                throw new IllegalArgumentException("数据表节点缺少表名");
            }
            if ("SQL".equals(tableType) && (sqlText == null || sqlText.isBlank())) {
                throw new IllegalArgumentException("SQL 节点缺少 SQL 语句");
            }
            String alias = (node.alias() == null || node.alias().isBlank())
                    ? truncate(nodeKey, MAX_ALIAS_LENGTH)
                    : trimMax(node.alias(), MAX_ALIAS_LENGTH, "节点别名");

            jdbc.update(
                    "INSERT INTO bi_dataset_tables(dataset_id, node_key, source_id, table_type, "
                            + "catalog_name, schema_name, table_name, sql_text, alias) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    datasetId,
                    nodeKey,
                    node.sourceId(),
                    tableType,
                    trimOptional(node.catalogName(), 255),
                    trimOptional(node.schemaName(), 255),
                    tableName,
                    sqlText,
                    alias);
        }

        Set<String> usedDisplayNames = new HashSet<>();
        for (int i = 0; i < fields.size(); i++) {
            DatasetField f = fields.get(i);
            if (f == null) {
                throw new IllegalArgumentException("字段定义不能为空");
            }
            String dataType = normalizeEnum(f.dataType(), BiDatasetModels.DATA_TYPES, "字段类型");
            String fieldGroup = normalizeEnum(f.fieldGroup(), BiDatasetModels.FIELD_GROUPS, "字段分组");

            String nodeKey;
            String originName;
            String expression;
            if (f.isCalculated()) {
                nodeKey = (f.tableNodeKey() == null || f.tableNodeKey().isBlank())
                        ? null
                        : trimMax(f.tableNodeKey(), MAX_NODE_KEY_LENGTH, "节点标识");
                expression = f.expression() == null ? "" : f.expression().trim();
                if (expression.isEmpty()) {
                    throw new IllegalArgumentException("计算字段表达式不能为空");
                }
                String fallbackDisplay = trimOptional(f.displayName(), MAX_FIELD_NAME_LENGTH);
                originName = (f.originName() == null || f.originName().isBlank())
                        ? (fallbackDisplay == null ? "calc_" + i : fallbackDisplay)
                        : trimMax(f.originName(), MAX_FIELD_NAME_LENGTH, "字段原名");
            } else {
                nodeKey = requireNonBlank(f.tableNodeKey(), MAX_NODE_KEY_LENGTH, "字段所属节点");
                if (!nodeKeys.contains(nodeKey)) {
                    throw new IllegalArgumentException("字段所属节点不存在: " + nodeKey);
                }
                originName = requireNonBlank(f.originName(), MAX_FIELD_NAME_LENGTH, "字段原名");
                expression = null;
            }

            String displayName = (f.displayName() == null || f.displayName().isBlank())
                    ? originName
                    : trimMax(f.displayName(), MAX_FIELD_NAME_LENGTH, "字段展示名");
            if (!usedDisplayNames.add(displayName)) {
                throw new IllegalArgumentException("字段展示名称重复: " + displayName);
            }

            jdbc.update(
                    "INSERT INTO bi_dataset_fields(dataset_id, table_node_key, origin_name, display_name, "
                            + "data_type, field_group, is_calculated, expression, checked, sort_order) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    datasetId,
                    nodeKey,
                    originName,
                    displayName,
                    dataType,
                    fieldGroup,
                    f.isCalculated(),
                    expression,
                    f.checked(),
                    f.sortOrder());
        }
    }

    private record ValidatedRequest(
            String name,
            String description,
            String mode,
            String unionJson,
            String sqlParamsJson) {}

    private ValidatedRequest validateRequest(SaveDatasetRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("数据集请求不能为空");
        }
        String cleanName = requireNonBlank(req.name(), MAX_DATASET_NAME_LENGTH, "数据集名称");
        String cleanDescription = req.description() == null ? "" : req.description().trim();
        if (cleanDescription.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException("数据集描述不能超过 " + MAX_DESCRIPTION_LENGTH + " 字");
        }
        if (req.union() == null) {
            throw new IllegalArgumentException("数据集必须包含数据关联定义");
        }
        if (req.fields() == null || req.fields().isEmpty()) {
            throw new IllegalArgumentException("数据集至少需要包含一个字段");
        }
        String mode = BiDatasetModels.resolveMode(req.union());
        List<SqlParam> params = req.sqlParams() == null ? List.of() : req.sqlParams();
        validateSqlParams(params);
        return new ValidatedRequest(
                cleanName,
                cleanDescription,
                mode,
                writeJson(req.union()),
                writeJson(params));
    }

    private static void validateSqlParams(List<SqlParam> params) {
        Set<String> names = new HashSet<>();
        for (SqlParam p : params) {
            if (p == null || p.name() == null || !p.name().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("SQL 参数名不合法");
            }
            if (!names.add(p.name())) {
                throw new IllegalArgumentException("SQL 参数名重复: " + p.name());
            }
            normalizeEnum(p.type(), BiDatasetModels.PARAM_TYPES, "SQL 参数类型");
        }
    }

    private String writeJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("序列化数据集配置失败", ex);
        }
    }

    private UnionNode readUnion(String json) {
        try {
            return mapper.readValue(json, UnionNode.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析数据集关联配置失败", ex);
        }
    }

    private List<SqlParam> readSqlParams(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<SqlParam> parsed = mapper.readValue(json, new TypeReference<List<SqlParam>>() {});
            return parsed == null ? List.of() : parsed;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析数据集 SQL 参数配置失败", ex);
        }
    }

    private static String normalizeOrInferDataType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "TEXT";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return BiDatasetModels.DATA_TYPES.contains(upper) ? upper : BiDatasetModels.inferDataType(raw);
    }

    private static String normalizeOrInferFieldGroup(String raw, String dataType) {
        if (raw == null || raw.isBlank()) {
            return BiDatasetModels.inferFieldGroup(dataType);
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return BiDatasetModels.FIELD_GROUPS.contains(upper)
                ? upper
                : BiDatasetModels.inferFieldGroup(dataType);
    }

    private static String normalizeEnum(String raw, Set<String> allowed, String label) {
        String clean = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(clean)) {
            throw new IllegalArgumentException("不支持的" + label + ": " + raw);
        }
        return clean;
    }

    private static String disambiguateDisplayName(String baseDisplay, String nodeKey, Set<String> usedDisplayNames) {
        if (!usedDisplayNames.contains(baseDisplay)) {
            return baseDisplay;
        }
        String withNode = truncate(baseDisplay, MAX_FIELD_NAME_LENGTH - nodeKey.length() - 1) + "_" + nodeKey;
        if (!usedDisplayNames.contains(withNode)) {
            return withNode;
        }
        for (int suffix = 2; ; suffix++) {
            String tail = "_" + nodeKey + "_" + suffix;
            String candidate = truncate(baseDisplay, MAX_FIELD_NAME_LENGTH - tail.length()) + tail;
            if (!usedDisplayNames.contains(candidate)) {
                return candidate;
            }
        }
    }

    private static String requireNonBlank(String value, int maxLen, String label) {
        String clean = value == null ? "" : value.trim();
        if (clean.isEmpty() || clean.length() > maxLen) {
            throw new IllegalArgumentException(label + "不能为空且不超过 " + maxLen + " 字");
        }
        return clean;
    }

    private static String trimMax(String value, int maxLen, String label) {
        String clean = value == null ? "" : value.trim();
        if (clean.length() > maxLen) {
            throw new IllegalArgumentException(label + "不能超过 " + maxLen + " 字");
        }
        return clean;
    }

    private static String trimOptional(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String clean = value.trim();
        if (clean.length() > maxLen) {
            throw new IllegalArgumentException("字段长度不能超过 " + maxLen + " 字");
        }
        return clean;
    }

    private static String truncate(String s, int maxLen) {
        if (maxLen <= 0) {
            return "";
        }
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }
}
