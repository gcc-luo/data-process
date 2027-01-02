package com.example.governance.lineage;

import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 数据血缘只读查询接口。
 *
 * <p>本模块没有写接口：血缘由已发布任务自动解析，任何人对血缘的修改都应回到「处理任务」。
 * 权限由 {@code PermissionCatalog} 的 {@code GET /api/lineage/** → data.lineage.read} 统一拦截。</p>
 */
@RestController
public class LineageController {
    private static final Set<String> LEVELS = Set.of("field", "table");

    private final LineageGraphService graph;
    private final ImpactAnalysisService impact;

    public LineageController(LineageGraphService graph, ImpactAnalysisService impact) {
        this.graph = graph;
        this.impact = impact;
    }

    @GetMapping("/api/lineage/objects")
    public List<LineageGraphService.ObjectView> objects(@RequestParam(defaultValue = "") String keyword,
                                                        @RequestParam(defaultValue = "300") int limit) {
        int size = Math.max(1, Math.min(500, limit));
        var rows = graph.objects(keyword);
        return rows.size() <= size ? rows : rows.subList(0, size);
    }

    @GetMapping("/api/lineage/graph")
    public LineageGraphService.GraphView graph(@RequestParam long objectId,
                                               @RequestParam(defaultValue = "field") String level,
                                               @RequestParam(defaultValue = "1") String depth) {
        if (!LEVELS.contains(level)) throw new IllegalArgumentException("level 仅支持 field 或 table");
        var view = graph.graph(objectId, level, graphDepth(depth));
        if (view == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据对象不存在");
        return view;
    }

    @GetMapping("/api/lineage/objects/{objectId}/fields/{field}")
    public LineageGraphService.FieldDetailView field(@PathVariable long objectId, @PathVariable String field,
                                                     @RequestParam(defaultValue = "1") String depth) {
        var view = graph.field(objectId, field, fieldDepth(depth));
        if (view == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据对象不存在");
        return view;
    }

    @GetMapping("/api/lineage/tasks/{taskId}")
    public LineageGraphService.TaskView task(@PathVariable long taskId) {
        var view = graph.task(taskId);
        if (view == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "处理任务不存在");
        return view;
    }

    /**
     * 影响分析：全量可达清单。
     *
     * <p>{@code kinds} 用逗号分隔（空 = 全部）；{@code maxDepth} 支持 1–8 或 all；
     * {@code limit} 夹在 1..10000，服务端始终返回真实 {@code total} 与 {@code truncated}。</p>
     */
    @GetMapping("/api/lineage/impact")
    public ImpactAnalysisService.ImpactView impact(@RequestParam long objectId,
                                                   @RequestParam(required = false) String field,
                                                   @RequestParam(defaultValue = "down") String direction,
                                                   @RequestParam(defaultValue = "all") String maxDepth,
                                                   @RequestParam(required = false) List<String> kinds,
                                                   @RequestParam(defaultValue = "table") String level,
                                                   @RequestParam(defaultValue = "") String keyword,
                                                   @RequestParam(defaultValue = "10000") int limit) {
        var view = impact.analyze(objectId, field, direction, maxDepth, kinds, level, keyword, limit);
        if (view == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据对象不存在");
        return view;
    }

    /** 画布只开放 1 / 2 / all：更深的展开由「影响分析」承担，避免画布被拉成一张蛛网。 */
    private static String graphDepth(String depth) {
        String value = normalize(depth);
        if ("all".equals(value) || "1".equals(value) || "2".equals(value)) return value;
        throw new IllegalArgumentException("depth 仅支持 1、2 或 all");
    }

    /** 字段详情只有两档：直接（1）与全部（all）。 */
    private static String fieldDepth(String depth) {
        String value = normalize(depth);
        if ("all".equals(value) || "1".equals(value)) return value;
        throw new IllegalArgumentException("depth 仅支持 1 或 all");
    }

    private static String normalize(String depth) {
        if (depth == null || depth.isBlank()) return "1";
        return depth.trim().toLowerCase(java.util.Locale.ROOT);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public java.util.Map<String, String> invalid(IllegalArgumentException ex) {
        return java.util.Map.of("error", ex.getMessage() == null ? "请求参数不合法" : ex.getMessage());
    }

    /** 规模保护：单对象关联边过多时不硬算，给用户可执行的建议。 */
    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public java.util.Map<String, String> tooLarge(IllegalStateException ex) {
        return java.util.Map.of("error", ex.getMessage() == null ? "分析范围过大" : ex.getMessage());
    }
}
