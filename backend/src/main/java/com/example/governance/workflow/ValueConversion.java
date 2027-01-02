package com.example.governance.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;

/** Shared JDBC/JSON value conversion used by the Camel execution path. */
public final class ValueConversion {
    private static final java.util.regex.Pattern DATE_ONLY = java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private ValueConversion() {}

    public static Object convertType(Object value, String targetType) {
        if (value == null) return null;
        return switch (targetType) {
            case "STRING" -> value instanceof String s ? s : String.valueOf(value);
            case "INTEGER" -> new BigDecimal(String.valueOf(value)).longValueExact();
            case "DECIMAL" -> new BigDecimal(String.valueOf(value));
            case "BOOLEAN" -> {
                if (value instanceof Boolean b) yield b;
                String s = String.valueOf(value);
                if ("true".equalsIgnoreCase(s) || "1".equals(s)) yield Boolean.TRUE;
                if ("false".equalsIgnoreCase(s) || "0".equals(s)) yield Boolean.FALSE;
                throw new IllegalArgumentException("非法布尔值: " + s);
            }
            case "DATETIME" -> {
                if (value instanceof java.sql.Timestamp t) yield t;
                // DATE 列只带日期不含时刻，LocalDateTime.parse 会失败，先提升为当日零点
                if (value instanceof java.sql.Date d) yield new java.sql.Timestamp(d.toLocalDate().atStartOfDay().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
                if (value instanceof java.time.LocalDate ld) yield java.sql.Timestamp.valueOf(ld.atStartOfDay());
                String s = String.valueOf(value).trim().replace(' ', 'T');
                // 上游 source 已把 DATE 转成字符串（"2026-02-01"），只有日期时补齐零点
                if (DATE_ONLY.matcher(s).matches()) yield java.sql.Timestamp.valueOf(java.time.LocalDate.parse(s).atStartOfDay());
                try { yield java.sql.Timestamp.valueOf(java.time.LocalDateTime.parse(s)); }
                catch (java.time.format.DateTimeParseException ex) { yield java.sql.Timestamp.from(java.time.OffsetDateTime.parse(s).toInstant()); }
            }
            case "JSON" -> value instanceof String s ? s : new ObjectMapper().valueToTree(value).toString();
            default -> throw new IllegalArgumentException("不支持的目标类型: " + targetType);
        };
    }

    public static Object convert(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal || value instanceof String || value instanceof Boolean) return value;
        if (value instanceof Number n) return new BigDecimal(n.toString());
        if (value instanceof java.sql.Date || value instanceof java.sql.Timestamp || value instanceof java.sql.Time) return value.toString();
        if (value instanceof java.time.LocalDate || value instanceof java.time.LocalDateTime || value instanceof java.time.LocalTime
                || value instanceof java.time.OffsetDateTime || value instanceof java.time.OffsetTime || value instanceof java.time.Instant) return value.toString();
        if (value instanceof byte[]) return value;
        throw new IllegalArgumentException("不支持的字段类型: " + value.getClass().getSimpleName());
    }
}
