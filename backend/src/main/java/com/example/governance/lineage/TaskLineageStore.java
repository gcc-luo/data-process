package com.example.governance.lineage;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 任务驱动的字段级血缘：按任务版本整体替换，按数据对象（数据源 + 表名）查询上下游。 */
@Service
public class TaskLineageStore {
    public record Upstream(String field, String sourceField, long sourceSourceId, String sourceSourceName, String sourceSchema, String sourceTable,
                           Long sourceObjectId, String sourceObjectName, long taskId, String taskName, int taskVersion,
                           String transformKind, String detail, boolean resolved) {}
    public record Downstream(String field, String targetField, long targetSourceId, String targetSourceName, String targetSchema, String targetTable,
                             Long targetObjectId, String targetObjectName, long taskId, String taskName, int taskVersion,
                             String transformKind, String detail, boolean resolved) {}
    public record TaskMeta(long id, String name, int version) {}
    public record TaskEdge(long sourceSourceId, String sourceSourceName, String sourceSchema, String sourceTable, String sourceField,
                           long targetSourceId, String targetSourceName, String targetSchema, String targetTable, String targetField,
                           String transformKind, String detail, boolean resolved) {}
    private record ObjectRef(Long id, String name) {}
    private final JdbcTemplate jdbc;

    public TaskLineageStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public TaskMeta taskMeta(long taskId) {
        return jdbc.query("SELECT id,name,current_version FROM processing_tasks WHERE id=?", (r, n) -> new TaskMeta(r.getLong(1), r.getString(2), r.getInt(3)), taskId)
                .stream().findFirst().orElse(null);
    }

    @Transactional public void replaceTask(long taskId, int taskVersion, List<TaskLineageParser.Edge> edges) {
        jdbc.update("DELETE FROM task_field_lineage WHERE task_id=?", taskId);
        if (edges == null || edges.isEmpty()) return;
        var sql = "INSERT INTO task_field_lineage(task_id,task_version,source_source_id,source_schema,source_table,source_field,target_source_id,target_schema,target_table,target_field,transform_kind,detail,resolved) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)";
        jdbc.batchUpdate(sql, edges, 500, (ps, edge) -> {
            ps.setLong(1, taskId); ps.setInt(2, taskVersion);
            ps.setLong(3, edge.sourceSourceId()); ps.setString(4, blank(edge.sourceSchema())); ps.setString(5, edge.sourceTable()); ps.setString(6, edge.sourceField());
            ps.setLong(7, edge.targetSourceId()); ps.setString(8, blank(edge.targetSchema())); ps.setString(9, edge.targetTable()); ps.setString(10, edge.targetField());
            ps.setString(11, edge.kind() == null || edge.kind().isBlank() ? "DIRECT" : edge.kind());
            ps.setString(12, detail(edge.detail())); ps.setBoolean(13, edge.resolved());
        });
    }

    @Transactional public void deleteTask(long taskId) { jdbc.update("DELETE FROM task_field_lineage WHERE task_id=?", taskId); }

    public List<Upstream> upstream(long sourceId, String schema, String table) {
        return jdbc.query("SELECT l.target_field,l.source_field,l.source_source_id,COALESCE(ds.name,''),l.source_schema,l.source_table,l.task_id,COALESCE(t.name,''),l.task_version,l.transform_kind,l.detail,l.resolved " +
                        "FROM task_field_lineage l JOIN processing_tasks t ON t.id=l.task_id LEFT JOIN data_sources ds ON ds.id=l.source_source_id " +
                        "WHERE l.target_source_id=? AND LOWER(l.target_schema)=LOWER(?) AND LOWER(l.target_table)=LOWER(?) ORDER BY l.target_field,l.task_id,l.source_table,l.source_field",
                (r, n) -> {
                    var ref = objectRef(r.getLong(3), r.getString(5), r.getString(6));
                    return new Upstream(r.getString(1), r.getString(2), r.getLong(3), r.getString(4), r.getString(5), r.getString(6),
                            ref == null ? null : ref.id(), ref == null ? null : ref.name(), r.getLong(7), r.getString(8), r.getInt(9),
                            r.getString(10), r.getString(11), r.getBoolean(12));
                }, sourceId, blank(schema), table);
    }

    public List<Downstream> downstream(long sourceId, String schema, String table) {
        return jdbc.query("SELECT l.source_field,l.target_field,l.target_source_id,COALESCE(ds.name,''),l.target_schema,l.target_table,l.task_id,COALESCE(t.name,''),l.task_version,l.transform_kind,l.detail,l.resolved " +
                        "FROM task_field_lineage l JOIN processing_tasks t ON t.id=l.task_id LEFT JOIN data_sources ds ON ds.id=l.target_source_id " +
                        "WHERE l.source_source_id=? AND LOWER(l.source_schema)=LOWER(?) AND LOWER(l.source_table)=LOWER(?) ORDER BY l.source_field,l.task_id,l.target_table,l.target_field",
                (r, n) -> {
                    var ref = objectRef(r.getLong(3), r.getString(5), r.getString(6));
                    return new Downstream(r.getString(1), r.getString(2), r.getLong(3), r.getString(4), r.getString(5), r.getString(6),
                            ref == null ? null : ref.id(), ref == null ? null : ref.name(), r.getLong(7), r.getString(8), r.getInt(9),
                            r.getString(10), r.getString(11), r.getBoolean(12));
                }, sourceId, blank(schema), table);
    }

    public List<TaskEdge> taskEdges(long taskId) {
        return jdbc.query("SELECT l.source_source_id,COALESCE(s1.name,''),l.source_schema,l.source_table,l.source_field,l.target_source_id,COALESCE(s2.name,''),l.target_schema,l.target_table,l.target_field,l.transform_kind,l.detail,l.resolved " +
                        "FROM task_field_lineage l LEFT JOIN data_sources s1 ON s1.id=l.source_source_id LEFT JOIN data_sources s2 ON s2.id=l.target_source_id " +
                        "WHERE l.task_id=? ORDER BY l.source_table,l.source_field,l.target_table,l.target_field",
                (r, n) -> new TaskEdge(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getLong(6), r.getString(7),
                        r.getString(8), r.getString(9), r.getString(10), r.getString(11), r.getString(12), r.getBoolean(13)), taskId);
    }

    private ObjectRef objectRef(long sourceId, String schema, String table) {
        var rows = jdbc.query("SELECT id,display_name FROM data_objects WHERE source_id=? AND LOWER(schema_name)=LOWER(?) AND LOWER(table_name)=LOWER(?) ORDER BY id LIMIT 1",
                (r, n) -> new ObjectRef(r.getLong(1), r.getString(2)), sourceId, blank(schema), table);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String blank(String value) { return value == null ? "" : value; }

    private static String detail(String value) {
        if (value == null) return "";
        return value.length() <= 1000 ? value : value.substring(0, 999) + "…";
    }
}
