package com.example.governance.lineage;

import com.example.governance.dataobject.ObjectStore;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 字段级血缘只读接口：血缘由处理任务定义自动解析生成，不再支持手工维护。 */
@RestController
public class LineageController {
    public record ObjectLineageView(String objectName, String table, List<TaskLineageStore.Upstream> upstream, List<TaskLineageStore.Downstream> downstream) {}
    public record TaskLineageView(long taskId, String taskName, int version, List<TaskLineageStore.TaskEdge> edges) {}
    private final ObjectStore objects;
    private final TaskLineageStore lineage;
    public LineageController(ObjectStore objects, TaskLineageStore lineage) { this.objects = objects; this.lineage = lineage; }

    @GetMapping("/api/data-objects/{id}/lineage")
    public ObjectLineageView objectLineage(@PathVariable long id) {
        ObjectStore.Item item;
        try { item = objects.find(id); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据对象不存在"); }
        var identity = item.identity();
        String name = item.name() == null || item.name().isBlank() ? identity.table() : item.name();
        return new ObjectLineageView(name, identity.table(), lineage.upstream(identity.sourceId(), identity.table()), lineage.downstream(identity.sourceId(), identity.table()));
    }

    @GetMapping("/api/tasks/{id}/lineage")
    public TaskLineageView taskLineage(@PathVariable long id) {
        var meta = lineage.taskMeta(id);
        if (meta == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "任务不存在");
        return new TaskLineageView(meta.id(), meta.name(), meta.version(), lineage.taskEdges(id));
    }
}
