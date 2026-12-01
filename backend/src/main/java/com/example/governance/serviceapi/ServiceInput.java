package com.example.governance.serviceapi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Normalizes scalar values only; never embeds them into a SQL string. */
public final class ServiceInput {
    public record Parameter(String name, String type, boolean required) {}
    public record Parsed(int page, int size, Map<String, Object> values) {}
    private static final Set<String> TYPES = Set.of("STRING", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "DATETIME");
    private ServiceInput() {}

    public static Parsed parse(List<Parameter> specs, Map<String, ?> raw, int maxSize) {
        if (specs == null || raw == null || maxSize < 1 || maxSize > 1000 || specs.size() > 100)
            throw invalid();
        Map<String, Parameter> declarations = new HashMap<>();
        for (Parameter p : specs) {
            if (p == null || p.name() == null || !p.name().matches("[A-Za-z][A-Za-z0-9_]{0,63}") ||
                    p.type() == null || !TYPES.contains(p.type()) || Set.of("page", "size").contains(p.name()) ||
                    declarations.putIfAbsent(p.name(), p) != null) throw invalid();
        }
        Set<String> allowed = new HashSet<>(declarations.keySet());
        allowed.add("page"); allowed.add("size");
        if (!allowed.containsAll(raw.keySet())) throw invalid();
        int page = positiveInt(raw.containsKey("page") ? raw.get("page") : 1);
        int size = positiveInt(raw.containsKey("size") ? raw.get("size") : Math.min(20, maxSize));
        if (size > maxSize) throw invalid();
        Map<String, Object> converted = new HashMap<>();
        for (Parameter p : specs) {
            Object value = raw.get(p.name());
            if (value == null) {
                if (p.required()) throw invalid();
                continue;
            }
            converted.put(p.name(), convert(p.type(), value));
        }
        return new Parsed(page, size, Map.copyOf(converted));
    }

    private static int positiveInt(Object value) {
        if (!(value instanceof String || value instanceof Number)) throw invalid();
        try {
            int result = Integer.parseInt(value.toString());
            if (result < 1) throw invalid();
            return result;
        } catch (NumberFormatException e) { throw invalid(); }
    }

    private static Object convert(String type, Object value) {
        if (!(value instanceof String || value instanceof Number || value instanceof Boolean)) throw invalid();
        String text = value.toString();
        if (text.length() > 4096) throw invalid();
        try {
            return switch (type) {
                case "STRING" -> {
                    if (!(value instanceof String)) throw invalid();
                    yield text;
                }
                case "INTEGER" -> Long.valueOf(text);
                case "DECIMAL" -> {
                    BigDecimal decimal = new BigDecimal(text);
                    if (decimal.precision() > 38 || decimal.scale() < -38 || decimal.scale() > 38) throw invalid();
                    yield decimal;
                }
                case "BOOLEAN" -> {
                    if (!"true".equals(text) && !"false".equals(text)) throw invalid();
                    yield Boolean.valueOf(text);
                }
                case "DATE" -> LocalDate.parse(text);
                case "DATETIME" -> LocalDateTime.parse(text);
                default -> throw invalid();
            };
        } catch (java.time.DateTimeException | NumberFormatException e) { throw invalid(); }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid service request parameters");
    }
}
