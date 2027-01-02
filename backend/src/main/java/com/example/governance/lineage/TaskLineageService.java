package com.example.governance.lineage;

import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 任务发布/删除时的血缘联动：解析任务定义写入 task_field_lineage；启动时为已发布任务回填。 */
@Service
public class TaskLineageService implements SmartInitializingSingleton {
    private static final Logger log = LoggerFactory.getLogger(TaskLineageService.class);
    private final JdbcTemplate jdbc;
    private final TaskLineageStore store;
    private final ObjectMapper mapper = new ObjectMapper();

    public TaskLineageService(JdbcTemplate jdbc, TaskLineageStore store) { this.jdbc = jdbc; this.store = store; }

    /** 按任务发布版本重新推导血缘；解析失败时清空该任务血缘，不阻断发布。 */
    public void refresh(long taskId, int taskVersion, String configuration) {
        try {
            OrchDefinition definition = OrchDefinition.parse(mapper.readTree(configuration));
            store.replaceTask(taskId, taskVersion, TaskLineageParser.parse(definition, this::columns));
        } catch (Exception ex) {
            log.warn("任务 {} v{} 血缘解析失败，已清空该任务血缘: {}", taskId, taskVersion, ex.getMessage());
            try { store.replaceTask(taskId, taskVersion, List.of()); } catch (Exception ignored) { }
        }
    }

    public void deleteTask(long taskId) { store.deleteTask(taskId); }

    @Override public void afterSingletonsInstantiated() { backfill(); }

    /** 启动时按各任务当前发布版本重建血缘，保证升级前已发布的任务也能看到血缘。 */
    public void backfill() {
        List<Object[]> tasks;
        try {
            tasks = jdbc.query("SELECT t.id,t.current_version,v.configuration FROM processing_tasks t JOIN processing_task_versions v ON v.task_id=t.id AND v.version=t.current_version",
                    (r, n) -> new Object[]{r.getLong(1), r.getInt(2), r.getString(3)});
        } catch (Exception ex) {
            log.warn("跳过血缘回填: {}", ex.getMessage());
            return;
        }
        for (var task : tasks) refresh((Long) task[0], (Integer) task[1], (String) task[2]);
    }

    /** 已登记对象的列名（按字段序号去重），用于整表读取时把通配字段展开成字段级血缘。 */
    List<String> columns(long sourceId, String schema, String table) {
        var rows = jdbc.query("SELECT f.field_name FROM data_object_fields f JOIN data_objects o ON o.id=f.object_id WHERE o.source_id=? AND LOWER(o.table_name)=LOWER(?) ORDER BY f.ordinal_position",
                (r, n) -> r.getString(1), sourceId, table);
        return List.copyOf(new LinkedHashSet<>(rows));
    }
}
