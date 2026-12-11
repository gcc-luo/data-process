package com.example.governance.serviceapi;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public final class ServiceQueryCompiler {
    public enum Engine { MYSQL, POSTGRESQL, ORACLE, SQLSERVER, DAMENG, KINGBASE }
    public record Table(Engine engine, String catalog, String schema, String table, Set<String> fields) {}
    public record Query(String countSql, List<Object> countValues, String pageSql, List<Object> pageValues, List<String> columns) {}
    private ServiceQueryCompiler() {}

    public static Query compile(Table table, List<String> output, List<ServiceDefinition.Condition> conditions,
            List<ServiceDefinition.Sort> sort, ServiceInput.Parsed request) {
        if (table == null || table.engine() == null || table.fields() == null || output == null || output.isEmpty() || output.size() > 100 ||
                conditions == null || conditions.size() > 100 || sort == null || sort.size() > 100 || request == null ||
                request.values() == null || request.page() < 1 || request.size() < 1 || request.size() > 1000) throw invalid();
        long offset = Math.multiplyExact((long) request.page() - 1, request.size());
        if (offset > 100000) throw invalid();
        if (new HashSet<>(output).size() != output.size() || !table.fields().containsAll(output)) throw invalid();
        String namespace = table.engine() == Engine.MYSQL ? table.catalog() : table.schema();
        String qualified = quote(table.engine(), namespace) + "." + quote(table.engine(), table.table());
        String projection = output.stream().map(field -> quote(table.engine(), field)).collect(Collectors.joining(","));
        var clauses = new ArrayList<String>();
        var values = new ArrayList<Object>();
        Map<String, String> operators = Map.of("EQ", "=", "NE", "<>", "GT", ">", "GTE", ">=", "LT", "<", "LTE", "<=");
        for (var condition : conditions) {
            if (condition == null || condition.field() == null || condition.operator() == null || condition.parameter() == null ||
                    !table.fields().contains(condition.field())) throw invalid();
            String operator = condition.operator();
            if (!operators.containsKey(operator) && !Set.of("CONTAINS", "STARTS_WITH").contains(operator)) throw invalid();
            if (!request.values().containsKey(condition.parameter())) continue;
            Object value = request.values().get(condition.parameter());
            String column = quote(table.engine(), condition.field());
            if (Set.of("CONTAINS", "STARTS_WITH").contains(operator)) {
                if (!(value instanceof String text)) throw invalid();
                String escaped = text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
                if (table.engine() == Engine.SQLSERVER) escaped = escaped.replace("[", "![");
                values.add(operator.equals("CONTAINS") ? "%" + escaped + "%" : escaped + "%");
                clauses.add(column + " LIKE ? ESCAPE '!'");
            } else {
                values.add(value); clauses.add(column + " " + operators.get(operator) + " ?");
            }
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        var ordering = new ArrayList<String>();
        for (var item : sort) {
            if (item == null || item.field() == null || !table.fields().contains(item.field()) ||
                    item.direction() == null || !Set.of("ASC", "DESC").contains(item.direction())) throw invalid();
            ordering.add(quote(table.engine(), item.field()) + " " + item.direction());
        }
        String order = ordering.isEmpty() ? "" : " ORDER BY " + String.join(",", ordering);
        String base = "SELECT " + projection + " FROM " + qualified + where + order;
        String count = "SELECT COUNT(*) FROM " + qualified + where;
        var pagedValues = new ArrayList<>(values);
        String paged;
        switch (table.engine()) {
            case MYSQL, POSTGRESQL, DAMENG, KINGBASE -> {
                paged = base + " LIMIT ? OFFSET ?"; pagedValues.add(request.size()); pagedValues.add(offset);
            }
            case SQLSERVER -> {
                paged = base + (order.isEmpty() ? " ORDER BY (SELECT NULL)" : "") + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
                pagedValues.add(offset); pagedValues.add(request.size());
            }
            case ORACLE -> {
                int suffix = 0; String alias;
                do { alias = "__svc_page_" + suffix++; } while (containsIgnoreCase(output, alias));
                String quotedAlias = quote(Engine.ORACLE, alias);
                paged = "SELECT * FROM (SELECT service_inner_.*, ROWNUM " + quotedAlias + " FROM (" + base +
                    ") service_inner_ WHERE ROWNUM <= ?) WHERE " + quotedAlias + " > ?";
                pagedValues.add(Math.addExact(offset, request.size())); pagedValues.add(offset);
            }
            default -> throw invalid();
        }
        return new Query(count, List.copyOf(values), paged, List.copyOf(pagedValues), List.copyOf(output));
    }

    private static boolean containsIgnoreCase(List<String> fields, String value) {
        return fields.stream().anyMatch(value::equalsIgnoreCase);
    }
    private static String quote(Engine engine, String name) {
        if (name == null || name.isBlank() || name.length() > 255 || name.chars().anyMatch(c -> c < 32)) throw invalid();
        if (engine == Engine.MYSQL) return "`" + name.replace("`", "``") + "`";
        if (engine == Engine.SQLSERVER) return "[" + name.replace("]", "]]") + "]";
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid object query"); }
}
