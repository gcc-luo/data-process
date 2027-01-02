package com.example.governance.lineage;

import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 从处理任务（ORCH）定义自动推导字段级血缘：
 * 沿 DATA 连线遍历 来源 → 加工（字段映射/计算/清洗/脱敏/SQL）→ 写入，输出「来源字段 → 目标字段」及转换说明。
 * 无法解析字段的节点降级为表级边（resolved=false），不阻断发布。
 */
public final class TaskLineageParser {
    public record Edge(long sourceSourceId, String sourceSchema, String sourceTable, String sourceField,
                       long targetSourceId, String targetSchema, String targetTable, String targetField,
                       String kind, String detail, boolean resolved) {}

    @FunctionalInterface
    public interface FieldLookup {
        List<String> columns(long sourceId, String schema, String table);
    }

    public static final FieldLookup NO_COLUMNS = (sourceId, schema, table) -> List.of();
    private static final int MAX_EDGES = 3000;
    private static final int MAX_DETAIL = 900;
    private static final Set<String> JDBC_SOURCES = Set.of("source.mysql", "source.postgresql", "source.sqlserver", "source.oracle", "source.dameng", "source.kingbase");
    private static final Set<String> JDBC_SINKS = Set.of("sink.mysql", "sink.postgresql", "sink.sqlserver", "sink.oracle", "sink.dameng", "sink.kingbase");

    private record TableRef(long sourceId, String schema, String table) {}
    private record Origin(TableRef table, String field) {}
    private record Step(String kind, String text) {}
    private record Prov(Origin origin, List<Step> steps, boolean resolved) {
        Prov withStep(Step step) {
            if (steps.contains(step)) return this;
            var next = new ArrayList<>(steps); next.add(step);
            return new Prov(origin, List.copyOf(next), resolved);
        }
    }

    private static final class Stream {
        final Map<String, List<Prov>> fields = new LinkedHashMap<>();
        final List<Prov> wildcards = new ArrayList<>();

        void put(String name, Prov prov) {
            if (name == null || name.isBlank()) return;
            var list = fields.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new ArrayList<>());
            if (!list.contains(prov)) list.add(prov);
        }

        void addWildcard(Prov prov) { if (!wildcards.contains(prov)) wildcards.add(prov); }

        void mergeFrom(Stream other) {
            other.fields.forEach((key, value) -> {
                var list = fields.computeIfAbsent(key, k -> new ArrayList<>());
                for (var prov : value) if (!list.contains(prov)) list.add(prov);
            });
            for (var prov : other.wildcards) if (!wildcards.contains(prov)) wildcards.add(prov);
        }

        boolean isEmpty() { return fields.isEmpty() && wildcards.isEmpty(); }
    }

    private TaskLineageParser() {}

    public static List<Edge> parse(OrchDefinition definition, FieldLookup lookup) {
        if (definition == null) return List.of();
        FieldLookup columns = lookup == null ? NO_COLUMNS : lookup;
        Map<String, OrchDefinition.Node> nodes = new LinkedHashMap<>();
        for (var node : definition.nodes) if (node.enabled()) nodes.put(node.id(), node);
        Map<String, List<String>> next = new HashMap<>();
        Map<String, Integer> indegree = new HashMap<>();
        for (String id : nodes.keySet()) indegree.put(id, 0);
        for (var edge : definition.edges) {
            if ("CONTROL".equals(edge.kind())) continue;
            if (!nodes.containsKey(edge.from()) || !nodes.containsKey(edge.to())) continue;
            next.computeIfAbsent(edge.from(), k -> new ArrayList<>()).add(edge.to());
            indegree.merge(edge.to(), 1, Integer::sum);
        }
        var queue = new ArrayDeque<String>();
        indegree.forEach((id, degree) -> { if (degree == 0) queue.add(id); });
        var streams = new HashMap<String, Stream>();
        var collected = new LinkedHashSet<Edge>();
        while (!queue.isEmpty()) {
            String id = queue.poll();
            Stream input = streams.getOrDefault(id, new Stream());
            Stream output = process(nodes.get(id), input, columns, collected);
            for (String target : next.getOrDefault(id, List.of())) {
                if (output != null) streams.computeIfAbsent(target, k -> new Stream()).mergeFrom(output);
                if (indegree.merge(target, -1, Integer::sum) == 0) queue.add(target);
            }
        }
        return List.copyOf(collected);
    }

    private static Stream process(OrchDefinition.Node node, Stream input, FieldLookup lookup, Set<Edge> edges) {
        JsonNode cfg = node.config();
        String component = node.component() == null ? "" : node.component();
        if (JDBC_SOURCES.contains(component)) return sourceStream(cfg, lookup);
        if (JDBC_SINKS.contains(component)) { sink(cfg, input, edges); return null; }
        return switch (component) {
            case "transform.field-map" -> fieldMap(input, cfg);
            case "transform.calc" -> calc(input, cfg);
            case "transform.clean" -> clean(input, cfg);
            case "transform.mask" -> mask(input, cfg);
            case "transform.sql" -> sqlNode(input, cfg, lookup, edges);
            case "transform.filter" -> copyOf(input);
            default -> {
                if (component.startsWith("sink.")) yield null;
                if (component.startsWith("source.")) yield new Stream();
                yield copyOf(input);
            }
        };
    }

    private static Stream sourceStream(JsonNode cfg, FieldLookup lookup) {
        long sourceId = sourceId(cfg);
        if (sourceId < 1) return new Stream();
        if ("SQL".equals(cfg.path("readMode").asText("TABLE"))) return sqlStream(sourceId, cfg.path("sql").asText(""), lookup);
        var ref = SqlSelectParser.tableRef(cfg.path("table").asText(""));
        if (ref == null) return new Stream();
        return tableStream(sourceId, ref, lookup);
    }

    private static Stream tableStream(long sourceId, SqlSelectParser.TableRef ref, FieldLookup lookup) {
        var output = new Stream();
        var table = new TableRef(sourceId, ref.schema(), ref.table());
        var cols = lookup.columns(sourceId, ref.schema(), ref.table());
        if (cols != null && !cols.isEmpty()) {
            for (String column : cols) output.put(column, new Prov(new Origin(table, column), List.of(), true));
        } else {
            output.addWildcard(new Prov(new Origin(table, null), List.of(), false));
        }
        return output;
    }

    private static Stream sqlStream(long sourceId, String sql, FieldLookup lookup) {
        var result = SqlSelectParser.parse(sql);
        var output = new Stream();
        for (var star : result.stars()) output.mergeFrom(tableStream(sourceId, star, lookup));
        for (var field : result.fields().values()) {
            var steps = "DIRECT".equals(field.kind()) ? List.<Step>of() : List.of(new Step(field.kind(), field.detail()));
            for (var origin : field.origins()) {
                var table = new TableRef(sourceId, origin.table().schema(), origin.table().table());
                output.put(field.name(), new Prov(new Origin(table, origin.column()), steps, true));
            }
        }
        if (result.unresolved()) {
            String note = result.note() == null || result.note().isBlank() ? "SQL 未能解析字段" : result.note();
            for (var table : result.tables()) {
                output.addWildcard(new Prov(new Origin(new TableRef(sourceId, table.schema(), table.table()), null), List.of(new Step("UNRESOLVED", note)), false));
            }
        }
        return output;
    }

    private static Stream fieldMap(Stream input, JsonNode cfg) {
        var output = new Stream();
        for (JsonNode mapping : cfg.path("mappings")) {
            if (!mapping.isObject()) continue;
            String from = mapping.path("from").asText("").trim(), to = mapping.path("to").asText("").trim();
            if (from.isEmpty() || to.isEmpty()) continue;
            String type = mapping.path("targetType").asText("");
            boolean renamed = !from.equalsIgnoreCase(to);
            String kind = renamed ? "RENAME" : "CAST";
            String text = "字段映射 " + from + " → " + to + (type.isBlank() ? "" : "（" + type + "）");
            for (var prov : resolve(input, from)) output.put(to, prov.withStep(new Step(kind, text)));
        }
        return output;
    }

    private static Stream calc(Stream input, JsonNode cfg) {
        var output = copyOf(input);
        String field = cfg.path("field").asText("").trim(), expression = cfg.path("expression").asText("").trim();
        if (field.isEmpty() || expression.isEmpty()) return output;
        String detail = "字段计算 " + field + " = " + trim(expression, 160);
        var provs = new ArrayList<Prov>();
        for (String identifier : identifiers(expression)) {
            for (var prov : resolve(input, identifier)) provs.add(prov.withStep(new Step("CALC", detail)));
        }
        if (!provs.isEmpty()) {
            output.fields.remove(field.toLowerCase(Locale.ROOT));
            for (var prov : provs) output.put(field, prov);
        }
        return output;
    }

    private static Stream clean(Stream input, JsonNode cfg) {
        var output = copyOf(input);
        for (JsonNode op : cfg.path("operations")) {
            String kind = op.path("op").asText("");
            if (Set.of("TRIM", "DROP_NULL", "DEDUP").contains(kind)) {
                for (JsonNode field : op.path("fields")) {
                    String name = field.asText("");
                    if (!name.isBlank()) annotate(output, name, new Step("CLEAN", "数据清洗 " + kind + "(" + name + ")"));
                }
            } else if ("REGEX_REPLACE".equals(kind)) {
                String name = op.path("field").asText("");
                if (!name.isBlank()) annotate(output, name, new Step("CLEAN", "数据清洗 正则替换(" + name + ")"));
            }
        }
        return output;
    }

    private static Stream mask(Stream input, JsonNode cfg) {
        var output = copyOf(input);
        String field = cfg.path("field").asText("").trim();
        if (!field.isEmpty()) annotate(output, field, new Step("MASK", "字段脱敏 " + field));
        return output;
    }

    private static void annotate(Stream stream, String field, Step step) {
        var list = stream.fields.get(field.toLowerCase(Locale.ROOT));
        if (list == null) return;
        var updated = new ArrayList<Prov>(list.size());
        for (var prov : list) updated.add(prov.withStep(step));
        stream.fields.put(field.toLowerCase(Locale.ROOT), updated);
    }

    private static Stream sqlNode(Stream input, JsonNode cfg, FieldLookup lookup, Set<Edge> edges) {
        long sourceId = sourceId(cfg);
        String sql = cfg.path("sql").asText("");
        if (!"DML".equals(cfg.path("sqlMode").asText("SELECT"))) {
            return sourceId < 1 ? copyOf(input) : sqlStream(sourceId, sql, lookup);
        }
        if (sourceId >= 1) {
            var ref = SqlSelectParser.tableRef(dmlTarget(sql));
            if (ref != null) {
                var target = new TableRef(sourceId, ref.schema(), ref.table());
                for (var table : inputTables(input)) {
                    addEdge(new Edge(table.sourceId(), nullToEmpty(table.schema()), table.table(), null,
                            target.sourceId(), nullToEmpty(target.schema()), target.table(), null,
                            "UNRESOLVED", "SQL 脚本写入（未解析字段映射）", false), edges);
                }
            }
        }
        return null;
    }

    private static void sink(JsonNode cfg, Stream input, Set<Edge> edges) {
        long targetSourceId = sourceId(cfg);
        var ref = SqlSelectParser.tableRef(cfg.path("table").asText(""));
        if (targetSourceId < 1 || ref == null) return;
        var target = new TableRef(targetSourceId, ref.schema(), ref.table());
        for (var entry : input.fields.entrySet()) {
            for (var prov : entry.getValue()) {
                if (prov.origin().table() == null || prov.origin().field() == null) continue;
                var source = prov.origin().table();
                String kind = dominant(prov.steps());
                if (!prov.resolved() && "DIRECT".equals(kind)) kind = "UNRESOLVED";
                addEdge(new Edge(source.sourceId(), nullToEmpty(source.schema()), source.table(), prov.origin().field(),
                        targetSourceId, nullToEmpty(target.schema()), target.table(), entry.getKey(),
                        kind, stepsText(prov.steps()), prov.resolved()), edges);
            }
        }
        if (input.fields.isEmpty()) {
            for (var wildcard : input.wildcards) {
                if (wildcard.origin().table() == null) continue;
                var source = wildcard.origin().table();
                String detail = stepsText(wildcard.steps());
                addEdge(new Edge(source.sourceId(), nullToEmpty(source.schema()), source.table(), null,
                        targetSourceId, nullToEmpty(target.schema()), target.table(), null,
                        "UNRESOLVED", detail.isBlank() ? "未解析字段映射，仅记录表级流向" : detail, false), edges);
            }
        }
    }

    private static List<Prov> resolve(Stream input, String name) {
        var result = new ArrayList<Prov>();
        var named = input.fields.get(name.toLowerCase(Locale.ROOT));
        if (named != null) for (var prov : named) if (prov.origin().field() != null) result.add(prov);
        if (result.isEmpty()) {
            for (var wildcard : input.wildcards) {
                if (wildcard.origin().table() != null) result.add(new Prov(new Origin(wildcard.origin().table(), name.trim()), wildcard.steps(), true));
            }
        }
        return result;
    }

    private static List<TableRef> inputTables(Stream input) {
        var tables = new ArrayList<TableRef>();
        for (var list : input.fields.values()) for (var prov : list) if (prov.origin().table() != null && !tables.contains(prov.origin().table())) tables.add(prov.origin().table());
        for (var wildcard : input.wildcards) if (wildcard.origin().table() != null && !tables.contains(wildcard.origin().table())) tables.add(wildcard.origin().table());
        return tables;
    }

    private static void addEdge(Edge edge, Set<Edge> edges) {
        if (edges.size() >= MAX_EDGES) return;
        if (edge.sourceTable().equalsIgnoreCase(edge.targetTable()) && java.util.Objects.equals(edge.sourceField(), edge.targetField())
                && edge.sourceSourceId() == edge.targetSourceId()) return;
        edges.add(edge);
    }

    private static Stream copyOf(Stream input) {
        var copy = new Stream();
        input.fields.forEach((key, value) -> copy.fields.put(key, new ArrayList<>(value)));
        copy.wildcards.addAll(input.wildcards);
        return copy;
    }

    private static long sourceId(JsonNode cfg) {
        JsonNode node = cfg.path("sourceId");
        return node.isIntegralNumber() && node.canConvertToLong() ? node.asLong() : -1;
    }

    private static String dmlTarget(String sql) {
        if (sql == null) return null;
        var matcher = java.util.regex.Pattern.compile("(?is)^\\s*(?:INSERT\\s+(?:INTO|OVERWRITE)\\s+|REPLACE\\s+INTO\\s+|UPDATE\\s+|DELETE\\s+FROM\\s+)([A-Za-z0-9_$.\"`\\[\\]]+)").matcher(sql);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String dominant(List<Step> steps) {
        String best = "DIRECT";
        int rank = 0;
        for (var step : steps) {
            int current = switch (step.kind()) {
                case "CALC" -> 6; case "MASK" -> 5; case "CLEAN" -> 4; case "CAST" -> 3; case "RENAME" -> 2; case "UNRESOLVED" -> 7; default -> 0;
            };
            if (current > rank) { rank = current; best = step.kind(); }
        }
        return best;
    }

    private static String stepsText(List<Step> steps) {
        var parts = new ArrayList<String>();
        for (var step : steps) if (step.text() != null && !step.text().isBlank() && !parts.contains(step.text())) parts.add(step.text());
        return trim(String.join(" → ", parts), MAX_DETAIL);
    }

    private static List<String> identifiers(String expression) {
        String cleaned = expression.replaceAll("'(?:[^']|'')*'", " ");
        var result = new ArrayList<String>();
        var matcher = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*").matcher(cleaned);
        while (matcher.find()) {
            int end = matcher.end();
            while (end < cleaned.length() && Character.isWhitespace(cleaned.charAt(end))) end++;
            if (end < cleaned.length() && cleaned.charAt(end) == '(') continue;
            String token = matcher.group();
            if (SqlSelectParser.KEYWORDS.contains(token.toUpperCase(Locale.ROOT))) continue;
            if (!result.contains(token)) result.add(token);
        }
        return result;
    }

    private static String nullToEmpty(String value) { return value == null ? "" : value; }

    private static String trim(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
