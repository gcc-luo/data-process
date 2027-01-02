package com.example.governance.lineage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 影响分析：从给定对象（或字段）出发，算出**全量可达集合**，供清单展示与 CSV 导出。
 *
 * <p>与 {@link LineageGraphService} 的分工：画布只渲染已加载的 N 跳节点并受节点上限约束；
 * 这里服务端算全量，不受画布上限影响，是「要一份完整清单」时的真值来源。</p>
 *
 * <p>三个必须守住的语义（改动前请先读）：</p>
 * <ol>
 *   <li><b>方向与转换类型都在「取边后、入层前」过滤</b>：不是先遍历完再筛展示。
 *       被筛掉的边不可通行——否则 {@code A --(MASK)--> B --(CALC)--> C} 在只选 CALC 时
 *       仍会把 C 列出来，那是假结论。</li>
 *   <li><b>未解析边只记录、不跨越</b>：{@code resolved=false} 的边指向的节点要出现在清单里
 *       （并标注链路可信度到此为止），但它不能成为下一层的起点。</li>
 *   <li><b>{@code total} 与 {@code limit} 分离</b>：{@code total} 是去重后的真实条数，
 *       {@code truncated} 表示 {@code rows} 被截断，前端据此决定是否允许导出。</li>
 * </ol>
 *
 * <p>表级维度的身份是「对象」，字段级是「对象 + 字段」；同一身份被多条路径命中时只出现一次，
 * {@code hops} 取最短（BFS 首次命中即为最短），其余命中累加到 {@code pathCount} 与 {@code kinds}。</p>
 */
@Service
public class ImpactAnalysisService {
    /** 单次分析最多 8 跳：更深的链路在真实项目里基本都是误连，继续走只会放大噪声。 */
    static final int MAX_DEPTH = 8;
    /** 行数硬上限，与前端导出上限一致。 */
    static final int MAX_ROWS = 10000;
    /** 单次取边上限：超过说明起点扇出异常（通常是宽表 + 多任务），直接拒绝比拖死查询好。 */
    static final int MAX_EDGES_PER_OBJECT = 5000;

    private static final Set<String> DIRECTIONS = Set.of("down", "up", "both");
    private static final Set<String> KINDS = Set.of("DIRECT", "RENAME", "CAST", "CALC", "CLEAN", "MASK", "UNRESOLVED");
    private static final Set<String> LEVELS = Set.of("table", "field");

    public record ImpactRow(int hops, LineageGraphService.NodeBrief node, String field, String viaField, long taskId,
                            String taskName, int taskVersion, Map<String, Integer> kinds, boolean resolved,
                            int pathCount, String path) {}
    public record ImpactView(long objectId, String objectName, String table, String field, String level,
                             String direction, String maxDepth, List<String> kinds, int total, boolean truncated,
                             int taskCount, int unresolvedCount, List<ImpactRow> rows) {}

    private final LineageGraphStore store;

    public ImpactAnalysisService(LineageGraphStore store) { this.store = store; }

    /** 返回 null 表示对象不存在（控制器转 404）。 */
    public ImpactView analyze(long objectId, String field, String direction, String maxDepth, List<String> kinds,
                              String level, String keyword, int limit) {
        var start = store.objectsByIds(List.of(objectId)).get(objectId);
        if (start == null) return null;

        String dim = normalizeLevel(level);
        String dir = normalizeDirection(direction);
        String depth = normalizeDepth(maxDepth);
        var kindFilter = normalizeKinds(kinds);
        String startField = field == null || field.isBlank() ? null : field.trim();
        if ("field".equals(dim) && startField == null) throw new IllegalArgumentException("字段级影响分析需要指定字段");
        int maxHops = "all".equals(depth) ? MAX_DEPTH : Integer.parseInt(depth);
        int cap = Math.max(1, Math.min(MAX_ROWS, limit));

        boolean fieldLevel = "field".equals(dim);
        var startStep = new Step(start.key(), fieldLevel ? startField : null);
        String startId = stepId(startStep);
        var labels = new HashMap<String, String>();
        labels.put(startId, label(startStep));
        var parent = new HashMap<String, String>();
        var hits = new LinkedHashMap<String, Hit>();
        hits.put(startId, new Hit(startStep, 0, null, null));
        var layer = new LinkedHashSet<Step>();
        layer.add(startStep);

        for (int hops = 1; hops <= maxHops && !layer.isEmpty(); hops++) {
            var edges = edgesAround(layer);
            var next = new LinkedHashSet<Step>();
            for (var step : layer) {
                String nodeId = LineageGraphStore.NodeKey.id(step.key());
                for (var edge : edges) {
                    boolean downward = ("down".equals(dir) || "both".equals(dir)) && edge.fromId().equals(nodeId);
                    boolean upward = ("up".equals(dir) || "both".equals(dir)) && edge.toId().equals(nodeId);
                    if (!downward && !upward) continue;
                    if (!kindFilter.isEmpty() && !kindFilter.contains(edge.kind())) continue;

                    // 表级维度只看「到哪张表」，字段名不参与身份，否则同一张表会因多个字段重复成多行。
                    // 字段级必须近端字段等于当前字段：远端字段是结果，不是通行条件。
                    if (downward && (!fieldLevel || resolvedField(edge.fromField(), step.field()))) {
                        Step target = new Step(LineageGraphStore.NodeKey.of(edge.toId()), fieldLevel ? edge.toField() : null);
                        if (!target.equals(step)) {
                            var hit = hits.get(stepId(target));
                            if (hit == null) {
                                hits.put(stepId(target), new Hit(target, hops, edge, fieldLevel ? edge.fromField() : null));
                                labels.put(stepId(target), label(target));
                                parent.put(stepId(target), stepId(step));
                                // 未解析边：记录下来，但不作为下一层起点（继续走会凭空造出不存在的链路）。
                                if (edge.resolved()) next.add(target);
                            } else {
                                // 已有更短跳数的命中时仍累加路径与类型，但 hops 不回退。
                                hit.merge(edge);
                            }
                        }
                    }
                    if (upward && (!fieldLevel || resolvedField(edge.toField(), step.field()))) {
                        Step target = new Step(LineageGraphStore.NodeKey.of(edge.fromId()), fieldLevel ? edge.fromField() : null);
                        if (!target.equals(step)) {
                            var hit = hits.get(stepId(target));
                            if (hit == null) {
                                hits.put(stepId(target), new Hit(target, hops, edge, fieldLevel ? edge.toField() : null));
                                labels.put(stepId(target), label(target));
                                parent.put(stepId(target), stepId(step));
                                if (edge.resolved()) next.add(target);
                            } else {
                                // 已有更短跳数的命中时仍累加路径与类型，但 hops 不回退。
                                hit.merge(edge);
                            }
                        }
                    }
                }
            }
            layer = next;
        }

        var keys = new LinkedHashSet<LineageGraphStore.NodeKey>();
        for (var hit : hits.values()) if (hit.hops > 0) keys.add(hit.step.key());
        var registered = store.objectsByKey(keys);

        var rows = new ArrayList<ImpactRow>();
        var tasks = new LinkedHashSet<Long>();
        int unresolved = 0;
        for (var entry : hits.entrySet()) {
            var hit = entry.getValue();
            if (hit.hops == 0) continue;
            if (hit.resolved) tasks.add(hit.taskId); else unresolved++;
            rows.add(new ImpactRow(hit.hops, brief(hit.step.key(), registered), hit.step.field(), hit.viaField,
                    hit.taskId, hit.taskName, hit.taskVersion, Map.copyOf(hit.kinds), hit.resolved,
                    hit.edgeKeys.size(), path(entry.getKey(), parent, labels)));
        }

        String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        if (!kw.isEmpty()) {
            var filtered = new ArrayList<ImpactRow>();
            for (var row : rows) if (matches(row, kw)) filtered.add(row);
            rows = filtered;
        }
        rows.sort(Comparator.comparingInt(ImpactRow::hops)
                .thenComparing(row -> row.node().name(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.field() == null ? "" : row.field(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.node().id()));

        int total = rows.size();
        boolean truncated = total > cap;
        var kept = truncated ? List.copyOf(rows.subList(0, cap)) : List.copyOf(rows);
        return new ImpactView(start.objectId(), start.name(), start.table(), startField, dim, dir, depth,
                List.copyOf(kindFilter), total, truncated, tasks.size(), unresolved, kept);
    }

    // ---------------------------------------------------------------- 内部

    /** BFS 的一层状态；字段级靠 field 区分同一张表的不同字段，表级恒为 null。 */
    private record Step(LineageGraphStore.NodeKey key, String field) {}

    /** 一个被命中的目标：跳数取首次命中（BFS 保证最短），后续命中只累加路径与转换类型。 */
    private static final class Hit {
        final Step step;
        final int hops;
        final String viaField;
        long taskId;
        String taskName = "";
        int taskVersion;
        boolean resolved;
        final Map<String, Integer> kinds = new LinkedHashMap<>();
        final Set<String> edgeKeys = new LinkedHashSet<>();

        Hit(Step step, int hops, LineageGraphStore.EdgeRow edge, String viaField) {
            this.step = step;
            this.hops = hops;
            this.viaField = viaField;
            merge(edge);
        }

        /** 同一身份可能被多条边（不同任务/不同转换类型）命中：去重按边，kinds 按命中条数累加。 */
        void merge(LineageGraphStore.EdgeRow edge) {
            if (edge == null) return;
            if (edgeKeys.add(edge.taskId() + ":" + nullSafe(edge.fromId()) + ":" + nullSafe(edge.fromField())
                    + ">" + nullSafe(edge.toId()) + ":" + nullSafe(edge.toField()))) {
                kinds.merge(edge.kind(), 1, Integer::sum);
            }
            if (edge.resolved()) resolved = true;
            // 展示的「关联任务」取首选命中边；后续命中只在 kinds / pathCount 里体现。
            if (taskName.isEmpty()) {
                taskId = edge.taskId();
                taskName = edge.taskName();
                taskVersion = edge.taskVersion();
            }
        }
    }

    private List<LineageGraphStore.EdgeRow> edgesAround(Collection<Step> layer) {
        var keys = new LinkedHashSet<LineageGraphStore.NodeKey>();
        layer.forEach(step -> keys.add(step.key()));
        var edges = store.edgesOf(keys);
        if (edges.size() > MAX_EDGES_PER_OBJECT) {
            throw new IllegalStateException("关联血缘边超过 " + MAX_EDGES_PER_OBJECT + " 条（实际 " + edges.size()
                    + " 条），请改用表级维度或缩小分析范围");
        }
        return edges;
    }

    private LineageGraphService.NodeBrief brief(LineageGraphStore.NodeKey key,
                                                Map<LineageGraphStore.NodeKey, LineageGraphStore.ObjRow> registered) {
        var row = registered.get(key);
        return new LineageGraphService.NodeBrief(LineageGraphStore.NodeKey.id(key), row == null ? null : row.objectId(),
                row == null ? key.table() : row.name(), key.table(), key.schema(), key.sourceId(),
                row == null ? "" : row.sourceName(), row != null);
    }

    private static String stepId(Step step) {
        return LineageGraphStore.NodeKey.id(step.key()) + "#" + (step.field() == null ? "" : step.field().toLowerCase(Locale.ROOT));
    }

    /** 表级用表名，字段级用 `表.字段`；路径摘要与 CSV 的「路径」列共用这个写法。 */
    private static String label(Step step) {
        return step.field() == null ? step.key().table() : step.key().table() + "." + step.field();
    }

    private static String path(String id, Map<String, String> parent, Map<String, String> labels) {
        var chain = new ArrayList<String>();
        String cursor = id;
        int guard = 0;
        while (cursor != null && guard++ <= MAX_DEPTH + 2) {
            chain.add(labels.getOrDefault(cursor, ""));
            cursor = parent.get(cursor);
        }
        var reversed = new ArrayList<String>(chain.size());
        for (int i = chain.size() - 1; i >= 0; i--) reversed.add(chain.get(i));
        return String.join(" → ", reversed);
    }

    private static boolean matches(ImpactRow row, String keyword) {
        return contains(row.node().name(), keyword) || contains(row.node().table(), keyword)
                || contains(row.field(), keyword) || contains(row.viaField(), keyword)
                || contains(row.taskName(), keyword);
    }

    private static boolean contains(String value, String keyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(keyword);
    }

    /** 字段级通行条件：边在「当前节点这一端」的字段必须就是当前字段；未解析边字段为 null，直接不通行。 */
    private static boolean resolvedField(String nearField, String current) {
        return nearField != null && current != null && nearField.equalsIgnoreCase(current);
    }

    private static String nullSafe(String value) { return value == null ? "" : value; }

    private static String normalizeLevel(String level) {
        String value = level == null || level.isBlank() ? "table" : level.trim().toLowerCase(Locale.ROOT);
        if (!LEVELS.contains(value)) throw new IllegalArgumentException("level 仅支持 table 或 field");
        return value;
    }

    private static String normalizeDirection(String direction) {
        String value = direction == null || direction.isBlank() ? "down" : direction.trim().toLowerCase(Locale.ROOT);
        if (!DIRECTIONS.contains(value)) throw new IllegalArgumentException("direction 仅支持 down、up 或 both");
        return value;
    }

    /** 只接受 1–8 或 all；「全部」在服务端落到 {@link #MAX_DEPTH}，返回值原样回显到前端。 */
    private static String normalizeDepth(String depth) {
        String value = depth == null || depth.isBlank() ? "all" : depth.trim().toLowerCase(Locale.ROOT);
        if ("all".equals(value)) return "all";
        int hops;
        try {
            hops = Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("maxDepth 仅支持 1–8 或 all");
        }
        if (hops < 1 || hops > MAX_DEPTH) throw new IllegalArgumentException("maxDepth 仅支持 1–8 或 all");
        return String.valueOf(hops);
    }

    /** 空集合 = 不筛选；未知类型直接报错，避免前端拼错字后静默返回空清单。 */
    private static Set<String> normalizeKinds(List<String> kinds) {
        if (kinds == null || kinds.isEmpty()) return Set.of();
        var normalized = new LinkedHashSet<String>();
        for (var kind : kinds) {
            if (kind == null || kind.isBlank()) continue;
            String value = kind.trim().toUpperCase(Locale.ROOT);
            if (!KINDS.contains(value)) throw new IllegalArgumentException("未知的转换类型：" + kind);
            normalized.add(value);
        }
        return normalized;
    }
}
