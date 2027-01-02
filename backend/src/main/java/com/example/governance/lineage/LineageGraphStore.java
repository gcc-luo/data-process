package com.example.governance.lineage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 血缘图查询：把 task_field_lineage 读成「节点 + 边」的原始行。
 *
 * <p>只读、不做业务聚合（跳数、表级合并、截断都在 {@link LineageGraphService}）。
 * 节点身份统一为 {@link NodeKey}（sourceId + schema + 小写表名），因为同一数据源下
 * 不同 schema 可能有同名表，只按表名匹配会把 {@code a.orders} 与 {@code b.orders} 混在一起。</p>
 *
 * <p>只取任务「当前版本」的边：旧版本行保留在表里供审计，但画布展示的是当下生效的血缘。</p>
 */
@Service
public class LineageGraphStore {
    /** 图节点身份；schema 为空串（不是 null）以便参与等值匹配。 */
    public record NodeKey(long sourceId, String schema, String table) {
        public NodeKey {
            schema = schema == null ? "" : schema.toLowerCase(Locale.ROOT);
            table = table == null ? "" : table.toLowerCase(Locale.ROOT);
        }
        public static String id(NodeKey key) { return key.sourceId() + ":" + key.schema() + ":" + key.table(); }
        public static NodeKey of(String id) {
            int first = id.indexOf(':');
            int second = id.indexOf(':', first + 1);
            if (first < 0 || second < 0) throw new IllegalArgumentException("节点 id 需为 sourceId:schema:table: " + id);
            return new NodeKey(Long.parseLong(id.substring(0, first)), id.substring(first + 1, second), id.substring(second + 1));
        }
    }

    /** 已登记数据对象的一行；schema 与表名来自登记信息，用于与边对齐。 */
    public record ObjRow(Long objectId, String name, String objectType, long sourceId, String sourceName, String schema, String table) {
        public NodeKey key() { return new NodeKey(sourceId, schema, table); }
    }

    /** 一条字段级血缘边；未解析边（UNRESOLVED）的字段名为 null，必须照原样返回。 */
    public record EdgeRow(String fromId, String fromField, String toId, String toField, long taskId, String taskName,
                          int taskVersion, String kind, String detail, boolean resolved) {}

    public record FieldRow(String name, String type, boolean primaryKey) {}

    /** 节点对（用于影响面统计，只关心「哪两个对象之间有流转」）。 */
    public record Link(NodeKey from, NodeKey to) {}

    private final JdbcTemplate jdbc;

    public LineageGraphStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 左侧定位栏的对象清单：按显示名或表名模糊匹配。 */
    public List<ObjRow> objects(String keyword, int limit) {
        var sql = new StringBuilder("SELECT o.id,o.display_name,o.object_type,o.source_id,COALESCE(s.name,''),o.schema_name,o.table_name " +
                "FROM data_objects o LEFT JOIN data_sources s ON s.id=o.source_id");
        var args = new ArrayList<Object>();
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" WHERE LOWER(o.display_name) LIKE ? OR LOWER(o.table_name) LIKE ?");
            String like = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            args.add(like); args.add(like);
        }
        sql.append(" ORDER BY o.id LIMIT ?");
        args.add(Math.max(1, limit));
        return jdbc.query(sql.toString(), (r, n) -> new ObjRow(r.getLong(1), r.getString(2), r.getString(3), r.getLong(4),
                r.getString(5), r.getString(6), r.getString(7)), args.toArray());
    }

    /** 按节点身份反查已登记对象；查不到的（边指向未登记表）不出现在结果里。 */
    public Map<NodeKey, ObjRow> objectsByKey(Set<NodeKey> keys) {
        if (keys == null || keys.isEmpty()) return Map.of();
        var args = new ArrayList<Object>();
        var sql = new StringBuilder("SELECT o.id,o.display_name,o.object_type,o.source_id,COALESCE(s.name,''),o.schema_name,o.table_name " +
                "FROM data_objects o LEFT JOIN data_sources s ON s.id=o.source_id WHERE ");
        appendKeyMatch(sql, args, keys, "o.source_id", "o.schema_name", "o.table_name");
        var rows = new LinkedHashMap<NodeKey, ObjRow>();
        jdbc.query(sql.toString(), rs -> {
            var row = new ObjRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), rs.getString(7));
            rows.putIfAbsent(row.key(), row);
        }, args.toArray());
        return rows;
    }

    public Map<Long, ObjRow> objectsByIds(Collection<Long> objectIds) {
        if (objectIds == null || objectIds.isEmpty()) return Map.of();
        var sql = "SELECT o.id,o.display_name,o.object_type,o.source_id,COALESCE(s.name,''),o.schema_name,o.table_name " +
                "FROM data_objects o LEFT JOIN data_sources s ON s.id=o.source_id WHERE o.id IN (" + placeholders(objectIds.size()) + ")";
        var rows = new LinkedHashMap<Long, ObjRow>();
        jdbc.query(sql, rs -> {
            var row = new ObjRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5), rs.getString(6), rs.getString(7));
            rows.put(row.objectId(), row);
        }, objectIds.toArray());
        return rows;
    }

    /** 一端或另一端命中给定节点的当前版本血缘边；未解析边也会返回。 */
    public List<EdgeRow> edgesOf(Set<NodeKey> keys) {
        if (keys == null || keys.isEmpty()) return List.of();
        var args = new ArrayList<Object>();
        var sql = new StringBuilder("SELECT l.source_source_id,l.source_schema,LOWER(l.source_table),l.source_field," +
                "l.target_source_id,l.target_schema,LOWER(l.target_table),l.target_field," +
                "l.task_id,COALESCE(t.name,''),l.task_version,l.transform_kind,l.detail,l.resolved " +
                "FROM task_field_lineage l JOIN processing_tasks t ON t.id=l.task_id AND t.current_version=l.task_version WHERE (");
        var fromMatch = new StringBuilder();
        appendKeyMatch(fromMatch, args, keys, "l.source_source_id", "l.source_schema", "l.source_table");
        var toMatch = new StringBuilder();
        appendKeyMatch(toMatch, args, keys, "l.target_source_id", "l.target_schema", "l.target_table");
        sql.append(fromMatch).append(" OR ").append(toMatch).append(") ORDER BY l.task_id,l.source_source_id,l.source_table,l.target_source_id,l.target_table,l.source_field,l.target_field");
        return jdbc.query(sql.toString(), (r, n) -> new EdgeRow(
                id(r.getLong(1), r.getString(2), r.getString(3)), r.getString(4),
                id(r.getLong(5), r.getString(6), r.getString(7)), r.getString(8),
                r.getLong(9), r.getString(10), r.getInt(11), r.getString(12), r.getString(13), r.getBoolean(14)), args.toArray());
    }

    /** 全量当前版本边的「节点对」集合，供对象清单算上下游对象数；不加载字段。 */
    public List<Link> links() {
        var seen = new LinkedHashSet<Link>();
        jdbc.query("SELECT DISTINCT l.source_source_id,l.source_schema,LOWER(l.source_table),l.target_source_id,l.target_schema,LOWER(l.target_table) " +
                        "FROM task_field_lineage l JOIN processing_tasks t ON t.id=l.task_id AND t.current_version=l.task_version",
                rs -> { seen.add(new Link(new NodeKey(rs.getLong(1), rs.getString(2), rs.getString(3)),
                        new NodeKey(rs.getLong(4), rs.getString(5), rs.getString(6)))); });
        return List.copyOf(seen);
    }

    /** 已登记对象的字段清单，按对象分组；未登记对象查不到就返回空，不抛错。 */
    public Map<Long, List<FieldRow>> fieldsOf(Collection<Long> objectIds) {
        if (objectIds == null || objectIds.isEmpty()) return Map.of();
        var grouped = new LinkedHashMap<Long, List<FieldRow>>();
        jdbc.query("SELECT object_id,field_name,native_type,primary_key_state FROM data_object_fields WHERE object_id IN (" +
                        placeholders(objectIds.size()) + ") ORDER BY object_id,ordinal_position",
                rs -> {
                    grouped.computeIfAbsent(rs.getLong(1), ignored -> new ArrayList<>())
                            .add(new FieldRow(rs.getString(2), rs.getString(3), "YES".equalsIgnoreCase(rs.getString(4))));
                }, objectIds.toArray());
        var result = new LinkedHashMap<Long, List<FieldRow>>();
        grouped.forEach((id, fields) -> result.put(id, List.copyOf(fields)));
        return result;
    }

    /** 未登记表没有 data_object_fields，只能从边里取字段名。 */
    public Set<String> fieldsInEdges(Set<NodeKey> keys) {
        var names = new LinkedHashSet<String>();
        for (var edge : edgesOf(keys)) {
            if (edge.fromField() != null && keys.contains(NodeKey.of(edge.fromId()))) names.add(edge.fromField());
            if (edge.toField() != null && keys.contains(NodeKey.of(edge.toId()))) names.add(edge.toField());
        }
        return names;
    }

    private void appendKeyMatch(StringBuilder sql, List<Object> args, Set<NodeKey> keys, String sourceCol, String schemaCol, String tableCol) {
        boolean first = true;
        for (var key : keys) {
            if (!first) sql.append(" OR ");
            first = false;
            sql.append('(').append(sourceCol).append("=? AND LOWER(").append(schemaCol).append(")=? AND LOWER(").append(tableCol).append(")=?)");
            args.add(key.sourceId()); args.add(key.schema()); args.add(key.table());
        }
    }

    private static String id(long sourceId, String schema, String table) {
        return NodeKey.id(new NodeKey(sourceId, schema, table));
    }

    private static String placeholders(int count) { return String.join(",", java.util.Collections.nCopies(count, "?")); }
}
