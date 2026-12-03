package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.JoinField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewColumn;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Compiles structured UnionNode trees and dataset fields into executable SQL. */
public final class BiDatasetSqlBuilder {
    private BiDatasetSqlBuilder() {}

    public record CompiledSqlNode(String nodeKey, long sourceId, String boundSql) {}

    public record CompiledQuery(
            String sql,
            List<PreviewColumn> columns,
            Set<Long> sourceIds,
            String mode,
            List<CompiledSqlNode> sqlNodes) {}

    public static CompiledQuery build(
            UnionNode root,
            List<SqlParam> sqlParams,
            List<DatasetField> fields,
            Map<String, String> paramValues,
            Map<Long, BiDialect> sourceDialects,
            boolean federated) {
        List<UnionNode> nodes = BiDatasetModels.flattenNodes(root);
        Map<String, String> aliasByKey = new HashMap<>();
        Set<Long> sourceIds = new HashSet<>();
        int index = 1;
        for (UnionNode n : nodes) {
            if (n.nodeKey() == null || n.nodeKey().isBlank()) {
                throw new IllegalArgumentException("节点缺少 nodeKey");
            }
            if (aliasByKey.containsKey(n.nodeKey())) {
                throw new IllegalArgumentException("重复的节点标识: " + n.nodeKey());
            }
            if (n.sourceId() == null || n.sourceId() < 1) {
                throw new IllegalArgumentException("节点缺少有效数据源");
            }
            aliasByKey.put(n.nodeKey(), "t" + index++);
            sourceIds.add(n.sourceId());
        }

        BiDialect dialect = federated
                ? BiDialect.CALCITE
                : resolveDialect(sourceDialects, root.sourceId());

        List<CompiledSqlNode> sqlNodes = new ArrayList<>();
        StringBuilder fromClause = new StringBuilder();
        fromClause.append(renderNodeSource(
                root, aliasByKey.get(root.nodeKey()), dialect, sourceDialects, sqlParams, paramValues, federated, sqlNodes));
        appendChildJoins(
                root, aliasByKey, dialect, sourceDialects, sqlParams, paramValues, federated, sqlNodes, fromClause);

        Map<String, String> calcRefMap = buildCalcRefMap(fields, aliasByKey, dialect);

        StringBuilder selectList = new StringBuilder();
        List<PreviewColumn> columns = new ArrayList<>();
        Set<String> usedDisplay = new HashSet<>();
        if (fields != null) {
            for (DatasetField f : fields) {
                if (f == null || !f.checked()) continue;
                String display = (f.displayName() == null || f.displayName().isBlank())
                        ? f.originName()
                        : f.displayName().trim();
                if (display == null || display.isBlank()) {
                    throw new IllegalArgumentException("输出字段名称不能为空");
                }
                if (!usedDisplay.add(display)) {
                    throw new IllegalArgumentException("输出字段展示名称重复: " + display);
                }
                String expr;
                if (f.isCalculated()) {
                    expr = BiSqlGuard.compileCalcExpression(f.expression(), calcRefMap, dialect);
                } else {
                    String nodeAlias = aliasByKey.get(f.tableNodeKey());
                    if (nodeAlias == null) {
                        throw new IllegalArgumentException("字段所属节点不存在: " + f.tableNodeKey());
                    }
                    expr = nodeAlias + "." + dialect.quote(f.originName());
                }
                if (selectList.length() > 0) selectList.append(", ");
                selectList.append(expr).append(" AS ").append(dialect.quote(display));
                columns.add(new PreviewColumn(f.originName(), display, f.dataType(), f.fieldGroup()));
            }
        }
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("数据集至少需要勾选一个输出字段");
        }

        String rawSelect = "SELECT " + selectList + " FROM " + fromClause;
        return new CompiledQuery(
                rawSelect,
                List.copyOf(columns),
                Set.copyOf(sourceIds),
                federated ? "FEDERATED" : "SINGLE_SOURCE",
                List.copyOf(sqlNodes));
    }

    private static BiDialect resolveDialect(Map<Long, BiDialect> sourceDialects, Long sourceId) {
        if (sourceDialects == null || sourceId == null) return BiDialect.POSTGRESQL;
        return sourceDialects.getOrDefault(sourceId, BiDialect.POSTGRESQL);
    }

    private static Map<String, String> buildCalcRefMap(
            List<DatasetField> fields,
            Map<String, String> aliasByKey,
            BiDialect dialect) {
        Map<String, String> calcRefMap = new HashMap<>();
        if (fields == null) return calcRefMap;
        // Pass 1: register qualified and unqualified originNames so displayNames never shadow originNames
        for (DatasetField f : fields) {
            if (f != null && !f.isCalculated() && f.tableNodeKey() != null && f.originName() != null && !f.originName().isBlank()) {
                String nodeAlias = aliasByKey.get(f.tableNodeKey());
                if (nodeAlias != null) {
                    String origin = f.originName().trim();
                    String qualified = nodeAlias + "." + dialect.quote(origin);
                    calcRefMap.putIfAbsent(f.tableNodeKey() + "." + origin, qualified);
                    calcRefMap.putIfAbsent(origin, qualified);
                }
            }
        }
        // Pass 2: register displayNames as fallback references
        for (DatasetField f : fields) {
            if (f != null && !f.isCalculated() && f.tableNodeKey() != null && f.originName() != null && !f.originName().isBlank()) {
                String nodeAlias = aliasByKey.get(f.tableNodeKey());
                if (nodeAlias != null && f.displayName() != null && !f.displayName().isBlank()) {
                    String qualified = nodeAlias + "." + dialect.quote(f.originName().trim());
                    calcRefMap.putIfAbsent(f.displayName().trim(), qualified);
                }
            }
        }
        return calcRefMap;
    }

    private static String renderNodeSource(
            UnionNode node,
            String alias,
            BiDialect dialect,
            Map<Long, BiDialect> sourceDialects,
            List<SqlParam> sqlParams,
            Map<String, String> paramValues,
            boolean federated,
            List<CompiledSqlNode> sqlNodes) {
        if ("SQL".equalsIgnoreCase(node.tableType())) {
            BiDialect nodeDialect = federated ? resolveDialect(sourceDialects, node.sourceId()) : dialect;
            String boundSql = BiSqlGuard.validateAndBindSql(node.sqlText(), nodeDialect, sqlParams, paramValues);
            if (federated) {
                sqlNodes.add(new CompiledSqlNode(node.nodeKey(), node.sourceId(), boundSql));
                return dialect.qualifyTable("BI_SQL", node.nodeKey()) + " AS " + alias;
            }
            return "(" + boundSql + ") AS " + alias;
        }
        if ("DB".equalsIgnoreCase(node.tableType())) {
            String qualified = federated
                    ? dialect.qualifyTable("DS_" + node.sourceId(), node.tableName())
                    : dialect.qualifyDbTable(node.catalogName(), node.schemaName(), node.tableName());
            return qualified + " AS " + alias;
        }
        throw new IllegalArgumentException("不支持的数据节点类型: " + node.tableType());
    }

    private static void appendChildJoins(
            UnionNode parent,
            Map<String, String> aliasByKey,
            BiDialect dialect,
            Map<Long, BiDialect> sourceDialects,
            List<SqlParam> sqlParams,
            Map<String, String> paramValues,
            boolean federated,
            List<CompiledSqlNode> sqlNodes,
            StringBuilder out) {
        if (parent.children() == null) return;
        String parentAlias = aliasByKey.get(parent.nodeKey());
        for (UnionNode child : parent.children()) {
            String joinType = child.joinType() == null ? "" : child.joinType().toUpperCase(Locale.ROOT);
            if (!BiDatasetModels.JOIN_TYPES.contains(joinType)) {
                throw new IllegalArgumentException("不支持的 Join 类型: " + child.joinType());
            }
            if (child.joinFields() == null || child.joinFields().isEmpty()) {
                throw new IllegalArgumentException("关联节点必须配置至少一组关联字段");
            }
            String childAlias = aliasByKey.get(child.nodeKey());
            out.append(" ").append(joinType).append(" JOIN ")
                    .append(renderNodeSource(
                            child, childAlias, dialect, sourceDialects, sqlParams, paramValues, federated, sqlNodes))
                    .append(" ON ");
            for (int i = 0; i < child.joinFields().size(); i++) {
                JoinField jf = child.joinFields().get(i);
                if (jf == null || jf.leftField() == null || jf.leftField().isBlank()
                        || jf.rightField() == null || jf.rightField().isBlank()) {
                    throw new IllegalArgumentException("关联字段名不能为空");
                }
                if (i > 0) out.append(" AND ");
                out.append(parentAlias).append(".").append(dialect.quote(jf.leftField().trim()))
                        .append(" = ")
                        .append(childAlias).append(".").append(dialect.quote(jf.rightField().trim()));
            }
            appendChildJoins(
                    child, aliasByKey, dialect, sourceDialects, sqlParams, paramValues, federated, sqlNodes, out);
        }
    }
}
