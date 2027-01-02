package com.example.governance.lineage;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 血缘图组装：把 {@link LineageGraphStore} 的原始行投影成前端可直接渲染的图。
 *
 * <p>三个关键口径，改代码前先读：</p>
 * <ol>
 *   <li><b>跳数是无向的</b>：上游下游同样的边邻接关系都算 1 跳，只沿 {@code target} 方向 BFS
 *       会让上游永远进不了画布。</li>
 *   <li><b>每轮对「已收集合」取边</b>，不是只查 frontier；否则两条层间边会漏。</li>
 *   <li><b>未解析边</b>（{@code UNRESOLVED}，字段名为 null）保留在表级并画虚线，
 *       但字段级 BFS 不跨越它——继续走会凭空造出不存在的字段链路。</li>
 * </ol>
 */
@Service
public class LineageGraphService {
    /** 画布硬上限：节点 60、字段边 800、表级边 300（spec 与前端提示文案同步）。 */
    static final int MAX_NODES = 60;
    static final int MAX_FIELD_EDGES = 800;
    static final int MAX_TABLE_EDGES = 300;
    /** 字段级 BFS 上限：单方向 500 节点 / 8 跳。 */
    static final int MAX_FIELD_NODES = 500;
    static final int MAX_FIELD_HOPS = 8;

    /** 图节点的最小信息；字段详情与任务视图里引用对端节点时用它。 */
    public record NodeBrief(String id, Long objectId, String name, String table, String schema, long sourceId,
                            String sourceName, boolean registered) {}
    public record FieldView(String name, String type, boolean primaryKey, boolean hasLineage) {}
    public record NodeView(String id, Long objectId, String name, String table, String schema, long sourceId,
                           String sourceName, boolean registered, int hops, List<FieldView> fields) {}
    public record EdgeView(String id, String from, String fromField, String to, String toField, long taskId,
                           String taskName, int taskVersion, String kind, String detail, boolean resolved,
                           Integer fieldCount, Map<String, Integer> kinds) {}
    public record GraphView(String center, String level, int depth, boolean truncated, List<NodeView> nodes, List<EdgeView> edges) {}
    public record ObjectView(Long objectId, String name, String table, String schema, long sourceId, String sourceName,
                             int fieldCount, int upstreamObjectCount, int downstreamObjectCount, boolean linked) {}
    public record SideView(String counterpartField, int hops, NodeBrief node, long taskId, String taskName,
                           int taskVersion, String kind, String detail, boolean resolved) {}
    public record FieldDetailView(String field, String type, int maxDepth, boolean truncated, boolean stoppedByUnresolved,
                                  List<SideView> upstream, List<SideView> downstream) {}
    public record TaskEdgeView(NodeBrief from, String fromField, NodeBrief to, String toField, String kind, String detail, boolean resolved) {}
    public record TaskView(long taskId, String taskName, int taskVersion, int sourceObjectCount, int targetObjectCount,
                           List<TaskEdgeView> edges) {}

    private final JdbcTemplate jdbc;
    private final LineageGraphStore store;
    private final TaskLineageStore tasks;

    public LineageGraphService(JdbcTemplate jdbc, LineageGraphStore store, TaskLineageStore tasks) {
        this.jdbc = jdbc;
        this.store = store;
        this.tasks = tasks;
    }

    /** 左侧定位栏：对象清单 + 上下游对象数（用一次全量「节点对」聚合，不逐对象查库）。 */
    public List<ObjectView> objects(String keyword) {
        var rows = store.objects(keyword, 500);
        if (rows.isEmpty()) return List.of();
        var links = store.links();
        var upstream = new LinkedHashMap<LineageGraphStore.NodeKey, Set<LineageGraphStore.NodeKey>>();
        var downstream = new LinkedHashMap<LineageGraphStore.NodeKey, Set<LineageGraphStore.NodeKey>>();
        for (var link : links) {
            if (link.from().equals(link.to())) continue;
            downstream.computeIfAbsent(link.from(), k -> new LinkedHashSet<>()).add(link.to());
            upstream.computeIfAbsent(link.to(), k -> new LinkedHashSet<>()).add(link.from());
        }
        var fields = store.fieldsOf(rows.stream().map(LineageGraphStore.ObjRow::objectId).toList());
        var views = new ArrayList<ObjectView>();
        for (var row : rows) {
            var key = row.key();
            int up = upstream.getOrDefault(key, Set.of()).size();
            int down = downstream.getOrDefault(key, Set.of()).size();
            int fieldCount = fields.getOrDefault(row.objectId(), List.of()).size();
            views.add(new ObjectView(row.objectId(), row.name(), row.table(), row.schema(), row.sourceId(), row.sourceName(),
                    fieldCount, up, down, up + down > 0));
        }
        views.sort(Comparator.comparing(ObjectView::linked).reversed()
                .thenComparing(v -> v.upstreamObjectCount() + v.downstreamObjectCount(), Comparator.reverseOrder())
                .thenComparing(ObjectView::objectId));
        return views;
    }

    /** 画布：返回 null 表示对象不存在（控制器转 404）。 */
    public GraphView graph(long objectId, String level, String depth) {
        var centerRow = store.objectsByIds(List.of(objectId)).get(objectId);
        if (centerRow == null) return null;
        boolean tableLevel = "table".equals(level);
        int maxHops = maxHops(depth);

        // 无向 BFS：每轮对「已收集合」取边，避免跨层边丢失。
        var hops = new LinkedHashMap<LineageGraphStore.NodeKey, Integer>();
        var centerKey = centerRow.key();
        hops.put(centerKey, 0);
        var edges = new LinkedHashMap<String, LineageGraphStore.EdgeRow>();
        int hop = 0;
        while (hop < maxHops && hops.size() < MAX_NODES) {
            var frontier = new LinkedHashSet<LineageGraphStore.NodeKey>();
            for (var entry : hops.entrySet()) if (entry.getValue() == hop) frontier.add(entry.getKey());
            if (frontier.isEmpty()) break;
            boolean grew = false;
            for (var edge : store.edgesOf(Set.copyOf(hops.keySet()))) {
                edges.putIfAbsent(edgeKey(edge), edge);
                var from = LineageGraphStore.NodeKey.of(edge.fromId());
                var to = LineageGraphStore.NodeKey.of(edge.toId());
                // 只有接在本轮 frontier 上的边能带来 hop+1 的节点；已有更短距离的保持原值。
                if (!frontier.contains(from) && !frontier.contains(to)) continue;
                if (!hops.containsKey(from)) { hops.put(from, hop + 1); grew = true; }
                if (!hops.containsKey(to)) { hops.put(to, hop + 1); grew = true; }
            }
            if (!grew) break;
            hop++;
        }

        // 截断：按跳数升序 + 节点 id 稳定排序，保留中心与前 60 个节点。
        var ordered = hops.entrySet().stream()
                .sorted(Map.Entry.<LineageGraphStore.NodeKey, Integer>comparingByValue()
                        .thenComparing(e -> LineageGraphStore.NodeKey.id(e.getKey())))
                .toList();
        var kept = new LinkedHashMap<LineageGraphStore.NodeKey, Integer>();
        for (var entry : ordered) {
            if (kept.size() >= MAX_NODES) break;
            kept.put(entry.getKey(), entry.getValue());
        }
        boolean truncated = kept.size() < hops.size();

        var inGraph = kept.keySet();
        var rawEdges = edges.values().stream()
                .filter(e -> inGraph.contains(LineageGraphStore.NodeKey.of(e.fromId())) && inGraph.contains(LineageGraphStore.NodeKey.of(e.toId())))
                .toList();
        int edgeLimit = tableLevel ? MAX_TABLE_EDGES : MAX_FIELD_EDGES;
        List<EdgeView> edgeViews = tableLevel ? tableEdges(rawEdges) : fieldEdges(rawEdges);
        if (edgeViews.size() > edgeLimit) { edgeViews = edgeViews.subList(0, edgeLimit); truncated = true; }

        var registered = store.objectsByKey(inGraph);
        var fieldMap = store.fieldsOf(registered.values().stream().map(LineageGraphStore.ObjRow::objectId).toList());
        var nodes = new ArrayList<NodeView>();
        for (var entry : kept.entrySet()) {
            var key = entry.getKey();
            var row = registered.get(key);
            nodes.add(nodeView(key, row, entry.getValue(), tableLevel, fieldMap, rawEdges));
        }
        return new GraphView(LineageGraphStore.NodeKey.id(centerKey), level, hopsDepth(kept), truncated, List.copyOf(nodes), List.copyOf(edgeViews));
    }

    /** 字段上下游；返回 null 表示对象不存在（控制器转 404）。 */
    public FieldDetailView field(long objectId, String field, String depth) {
        var row = store.objectsByIds(List.of(objectId)).get(objectId);
        if (row == null) return null;
        var startKey = row.key();
        List<LineageGraphStore.FieldRow> declared = store.fieldsOf(List.of(objectId)).getOrDefault(objectId, List.of());
        String type = declared.stream().filter(f -> f.name().equalsIgnoreCase(field)).map(LineageGraphStore.FieldRow::type).findFirst().orElse("");
        int maxHops = "all".equals(depth) ? MAX_FIELD_HOPS : 1;

        var upstream = new ArrayList<SideView>();
        var downstream = new ArrayList<SideView>();
        var unresolved = new boolean[]{false};
        var truncated = new boolean[]{false};

        walk(startKey, field, true, maxHops, upstream, unresolved, truncated);
        walk(startKey, field, false, maxHops, downstream, unresolved, truncated);

        var byHops = Comparator.comparingInt(SideView::hops).thenComparing(SideView::counterpartField);
        upstream.sort(byHops);
        downstream.sort(byHops);
        int maxDepth = 0;
        for (var side : upstream) maxDepth = Math.max(maxDepth, side.hops());
        for (var side : downstream) maxDepth = Math.max(maxDepth, side.hops());
        return new FieldDetailView(field, type, maxDepth, truncated[0], unresolved[0], List.copyOf(upstream), List.copyOf(downstream));
    }

    /**
     * 字段级 BFS 一趟。{@code up=true} 时沿「当前字段在目标端」的边回溯来源字段，否则沿「当前字段在来源端」的边向下游走。
     *
     * <p>未解析边（字段名为 null）不跨越——它可能代表整表写入，继续走会凭空造出不存在的字段链路；
     * 但它接在当前节点上时要把 {@code stoppedByUnresolved} 置起来，让前端能解释「链路在此中断」。</p>
     */
    private void walk(LineageGraphStore.NodeKey startKey, String startField, boolean up, int maxHops,
                      List<SideView> collected, boolean[] stoppedByUnresolved, boolean[] truncated) {
        var visited = new LinkedHashSet<String>();
        visited.add(fieldKey(startKey, startField));
        var queue = new ArrayDeque<FieldStep>();
        queue.add(new FieldStep(startKey, startField, 0));
        while (!queue.isEmpty()) {
            var step = queue.poll();
            if (step.hop() >= maxHops) continue;
            String own = LineageGraphStore.NodeKey.id(step.key());
            for (var edge : store.edgesOf(Set.of(step.key()))) {
                boolean attached = up ? edge.toId().equals(own) : edge.fromId().equals(own);
                if (!attached) continue;
                String nearField = up ? edge.toField() : edge.fromField();
                if (!edge.resolved() || nearField == null || !nearField.equalsIgnoreCase(step.field())) {
                    // 未解析边的字段名为 null，无法判断是否属于当前字段；只要边挂在本节点上就认为链路可能在此中断。
                    if (!edge.resolved() && (nearField == null || nearField.equalsIgnoreCase(step.field()))) stoppedByUnresolved[0] = true;
                    continue;
                }
                var nextKey = up ? LineageGraphStore.NodeKey.of(edge.fromId()) : LineageGraphStore.NodeKey.of(edge.toId());
                String nextField = up ? edge.fromField() : edge.toField();
                if (nextField == null) continue;
                if (!visited.add(fieldKey(nextKey, nextField))) continue;
                if (visited.size() > MAX_FIELD_NODES) { truncated[0] = true; return; }
                int hop = step.hop() + 1;
                collected.add(new SideView(nextField, hop, brief(nextKey, nextField), edge.taskId(), edge.taskName(), edge.taskVersion(),
                        edge.kind(), edge.detail(), edge.resolved()));
                queue.add(new FieldStep(nextKey, nextField, hop));
            }
        }
    }

    /** 任务视图；返回 null 表示任务不存在（控制器转 404）。 */
    public TaskView task(long taskId) {
        var meta = tasks.taskMeta(taskId);
        if (meta == null) return null;
        var edges = tasks.taskEdges(taskId);
        var keys = new LinkedHashSet<LineageGraphStore.NodeKey>();
        edges.forEach(e -> {
            keys.add(new LineageGraphStore.NodeKey(e.sourceSourceId(), e.sourceSchema(), e.sourceTable()));
            keys.add(new LineageGraphStore.NodeKey(e.targetSourceId(), e.targetSchema(), e.targetTable()));
        });
        var registered = store.objectsByKey(keys);
        var views = new ArrayList<TaskEdgeView>();
        var sources = new LinkedHashSet<LineageGraphStore.NodeKey>();
        var targets = new LinkedHashSet<LineageGraphStore.NodeKey>();
        for (var edge : edges) {
            var from = new LineageGraphStore.NodeKey(edge.sourceSourceId(), edge.sourceSchema(), edge.sourceTable());
            var to = new LineageGraphStore.NodeKey(edge.targetSourceId(), edge.targetSchema(), edge.targetTable());
            sources.add(from); targets.add(to);
            views.add(new TaskEdgeView(brief(from, edge.sourceField(), registered), edge.sourceField(),
                    brief(to, edge.targetField(), registered), edge.targetField(), edge.transformKind(), edge.detail(), edge.resolved()));
        }
        return new TaskView(meta.id(), meta.name(), meta.version(), sources.size(), targets.size(), List.copyOf(views));
    }

    // ---------------------------------------------------------------- 内部

    private record FieldStep(LineageGraphStore.NodeKey key, String field, int hop) {}

    private static String fieldKey(LineageGraphStore.NodeKey key, String field) {
        return LineageGraphStore.NodeKey.id(key) + "#" + (field == null ? "" : field.toLowerCase(Locale.ROOT));
    }

    private static String nullSafe(String value) { return value == null ? "" : value; }

    private NodeView nodeView(LineageGraphStore.NodeKey key, LineageGraphStore.ObjRow row, int hops, boolean tableLevel,
                              Map<Long, List<LineageGraphStore.FieldRow>> fieldMap, Collection<LineageGraphStore.EdgeRow> edges) {
        String name = row == null ? key.table() : row.name();
        Long objectId = row == null ? null : row.objectId();
        String sourceName = row == null ? "" : row.sourceName();
        List<FieldView> fields = List.of();
        if (!tableLevel) {
            // 小写 → 原始写法：边里的字段名大小写与 data_object_fields 可能不一致，
            // 匹配用小写但展示必须还原成边里的写法（否则 ExtName 会显示成 extname）。
            var touched = new LinkedHashMap<String, String>();
            String own = LineageGraphStore.NodeKey.id(key);
            for (var edge : edges) {
                if (edge.fromId().equals(own) && edge.fromField() != null) touched.putIfAbsent(edge.fromField().toLowerCase(Locale.ROOT), edge.fromField());
                if (edge.toId().equals(own) && edge.toField() != null) touched.putIfAbsent(edge.toField().toLowerCase(Locale.ROOT), edge.toField());
            }
            if (row == null) {
                fields = touched.values().stream().sorted()
                        .map(f -> new FieldView(f, "", false, true)).toList();
            } else {
                var declared = fieldMap.getOrDefault(objectId, List.of());
                fields = declared.stream()
                        .map(f -> new FieldView(f.name(), f.type(), f.primaryKey(), touched.containsKey(f.name().toLowerCase(Locale.ROOT))))
                        .toList();
            }
        }
        return new NodeView(LineageGraphStore.NodeKey.id(key), objectId, name, key.table(), key.schema(), key.sourceId(),
                sourceName, row != null, hops, fields);
    }

    private NodeBrief brief(LineageGraphStore.NodeKey key, String field) {
        var row = store.objectsByKey(Set.of(key)).get(key);
        return new NodeBrief(LineageGraphStore.NodeKey.id(key), row == null ? null : row.objectId(),
                row == null ? key.table() : row.name(), key.table(), key.schema(), key.sourceId(),
                row == null ? "" : row.sourceName(), row != null);
    }

    private NodeBrief brief(LineageGraphStore.NodeKey key, String field, Map<LineageGraphStore.NodeKey, LineageGraphStore.ObjRow> registered) {
        var row = registered.get(key);
        return new NodeBrief(LineageGraphStore.NodeKey.id(key), row == null ? null : row.objectId(), row == null ? key.table() : row.name(),
                key.table(), key.schema(), key.sourceId(), row == null ? "" : row.sourceName(), row != null);
    }

    /** 字段级：一条边就是一条记录，未解析边字段为 null。 */
    private static List<EdgeView> fieldEdges(List<LineageGraphStore.EdgeRow> rows) {
        return rows.stream().map(e -> new EdgeView(edgeKey(e), e.fromId(), e.fromField(), e.toId(), e.toField(), e.taskId(),
                e.taskName(), e.taskVersion(), e.kind(), e.detail(), e.resolved(), null, Map.of())).toList();
    }

    /** 表级：按 (来源表, 目的表, 任务) 合并，附字段数与各转换类型条数。 */
    private static List<EdgeView> tableEdges(List<LineageGraphStore.EdgeRow> rows) {
        var grouped = new LinkedHashMap<String, List<LineageGraphStore.EdgeRow>>();
        for (var edge : rows) {
            grouped.computeIfAbsent(edge.fromId() + ">" + edge.toId() + ">" + edge.taskId(), k -> new ArrayList<>()).add(edge);
        }
        var views = new ArrayList<EdgeView>();
        for (var group : grouped.values()) {
            var head = group.get(0);
            int fieldCount = (int) group.stream().filter(LineageGraphStore.EdgeRow::resolved).count();
            var kinds = new LinkedHashMap<String, Integer>();
            group.forEach(e -> kinds.merge(e.kind(), 1, Integer::sum));
            boolean resolved = group.stream().allMatch(LineageGraphStore.EdgeRow::resolved);
            views.add(new EdgeView(head.fromId() + ">" + head.toId() + ">" + head.taskId(), head.fromId(), null, head.toId(), null,
                    head.taskId(), head.taskName(), head.taskVersion(), head.kind(), head.detail(), resolved, fieldCount, Map.copyOf(kinds)));
        }
        views.sort(Comparator.comparing(EdgeView::from).thenComparing(EdgeView::to).thenComparingLong(EdgeView::taskId));
        return views;
    }

    private static String edgeKey(LineageGraphStore.EdgeRow edge) {
        return edge.taskId() + ":" + edge.fromId() + ":" + nullSafe(edge.fromField()) + ">" + edge.toId() + ":" + nullSafe(edge.toField());
    }

    private static int maxHops(String depth) {
        if (depth == null || depth.isBlank()) return 1;
        var value = depth.trim().toLowerCase(Locale.ROOT);
        if ("all".equals(value)) return MAX_NODES;
        return Math.max(1, Math.min(MAX_NODES, Integer.parseInt(value)));
    }

    /** 前端「深度」控件需要知道实际展开了几跳；用本次保留的最大跳数回填。 */
    private static int hopsDepth(Map<LineageGraphStore.NodeKey, Integer> kept) {
        return kept.values().stream().mapToInt(Integer::intValue).max().orElse(0);
    }
}
