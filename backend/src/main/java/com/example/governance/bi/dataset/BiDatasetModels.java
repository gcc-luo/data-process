package com.example.governance.bi.dataset;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Domain records and type-inference helpers for BI datasets. */
public final class BiDatasetModels {
    private BiDatasetModels() {}

    public static final int MAX_NODES = 16;
    public static final Set<String> JOIN_TYPES = Set.of("INNER", "LEFT", "RIGHT");
    public static final Set<String> DATA_TYPES = Set.of("TEXT", "NUMBER", "TIME", "BOOLEAN");
    public static final Set<String> FIELD_GROUPS = Set.of("DIMENSION", "MEASURE");
    public static final Set<String> PARAM_TYPES = Set.of("TEXT", "NUMBER", "TIME", "BOOLEAN");

    public record JoinField(String leftField, String rightField) {}

    public record UnionNode(
            String nodeKey,
            Long sourceId,
            String tableType,
            String catalogName,
            String schemaName,
            String tableName,
            String sqlText,
            String alias,
            String joinType,
            List<JoinField> joinFields,
            List<UnionNode> children) {}

    public record SqlParam(String name, String type, String defaultValue, String description) {}

    public record DatasetField(
            Long id,
            String tableNodeKey,
            String originName,
            String displayName,
            String dataType,
            String fieldGroup,
            boolean isCalculated,
            String expression,
            boolean checked,
            int sortOrder) {}

    public record TreeNode(
            long id,
            Long parentId,
            String name,
            String nodeType,
            int sortOrder,
            Long datasetId,
            String mode,
            Instant updatedAt) {}

    public record DatasetDetail(
            long id,
            long groupId,
            Long parentId,
            String name,
            String description,
            String mode,
            UnionNode union,
            List<SqlParam> sqlParams,
            List<DatasetField> fields,
            Instant createdAt,
            Instant updatedAt) {}

    public record SaveDatasetRequest(
            Long parentId,
            String name,
            String description,
            UnionNode union,
            List<SqlParam> sqlParams,
            List<DatasetField> fields) {}

    public record PreviewRequest(
            UnionNode union,
            List<SqlParam> sqlParams,
            List<DatasetField> fields,
            Map<String, String> paramValues,
            Integer limit) {}

    public record PreviewColumn(String name, String displayName, String dataType, String fieldGroup) {}

    public record PreviewResult(
            List<PreviewColumn> columns,
            List<Map<String, Object>> rows,
            long totalElapsedMs,
            String executedMode) {}

    public static List<UnionNode> flattenNodes(UnionNode root) {
        if (root == null) throw new IllegalArgumentException("数据集必须至少包含一个数据节点");
        var list = new ArrayList<UnionNode>();
        collectNodes(root, list);
        if (list.size() > MAX_NODES) throw new IllegalArgumentException("关联节点数量不能超过 " + MAX_NODES + " 个");
        return List.copyOf(list);
    }

    private static void collectNodes(UnionNode node, List<UnionNode> out) {
        out.add(node);
        if (node.children() != null) {
            for (UnionNode child : node.children()) {
                if (child == null) throw new IllegalArgumentException("关联子节点不能为空");
                collectNodes(child, out);
            }
        }
    }

    public static String resolveMode(UnionNode root) {
        var sourceIds = new LinkedHashSet<Long>();
        for (UnionNode node : flattenNodes(root)) {
            if (node.sourceId() == null || node.sourceId() < 1) throw new IllegalArgumentException("节点缺少有效数据源");
            sourceIds.add(node.sourceId());
        }
        return sourceIds.size() <= 1 ? "SINGLE_SOURCE" : "FEDERATED";
    }

    public static String inferDataType(String rawSqlType) {
        if (rawSqlType == null || rawSqlType.isBlank()) return "TEXT";
        String upper = rawSqlType.toUpperCase(Locale.ROOT);
        if (upper.contains("BOOL") || upper.startsWith("BIT")) return "BOOLEAN";
        if (upper.contains("DATE") || upper.contains("TIME") || upper.contains("YEAR")) return "TIME";
        if (upper.contains("INT") || upper.contains("DECIMAL") || upper.contains("NUMERIC")
                || upper.contains("FLOAT") || upper.contains("DOUBLE") || upper.contains("REAL")
                || upper.contains("NUMBER") || upper.contains("MONEY")) return "NUMBER";
        return "TEXT";
    }

    public static String inferFieldGroup(String dataType) {
        return "NUMBER".equals(dataType) ? "MEASURE" : "DIMENSION";
    }
}
