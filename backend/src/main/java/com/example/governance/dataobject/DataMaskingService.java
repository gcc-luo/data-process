package com.example.governance.dataobject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/** 查询结果层脱敏服务：按输出列名的分级映射对行内值做脱敏，只改单元格值，不改列结构与行数。 */
public class DataMaskingService {

    /** 输出列名 → 命中的分级配置；未分级的列不出现在映射中。 */
    public record ColumnMapping(Map<String, FieldClassification> byOutputName) {}

    /** 脱敏后的结果行与是否发生过改写。 */
    public record MaskResult(List<Map<String, Object>> rows, boolean anyMasked) {}

    public static MaskResult mask(List<Map<String, Object>> rows, ColumnMapping mapping, boolean canViewPlaintext) {
        if (canViewPlaintext || rows == null || rows.isEmpty() || mapping == null || mapping.byOutputName().isEmpty()) {
            return new MaskResult(rows, false);
        }
        boolean anyMasked = false;
        for (Map<String, Object> row : rows) {
            for (Map.Entry<String, FieldClassification> e : mapping.byOutputName().entrySet()) {
                if (row.containsKey(e.getKey())) {
                    Object masked = maskValue(row.get(e.getKey()), e.getValue().strategy());
                    if (!java.util.Objects.equals(masked, row.get(e.getKey()))) anyMasked = true;
                    row.put(e.getKey(), masked);
                }
            }
        }
        return new MaskResult(rows, anyMasked);
    }

    public static String maskValue(Object value, MaskingStrategy strategy) {
        if (value == null) return null;
        String s = String.valueOf(value);
        return switch (strategy) {
            case NONE -> s;
            case EMPTY -> null;
            case HASH -> sha256Hex(s);
            case MASK -> s.length() >= 4 ? s.substring(0, 1) + "****" + s.substring(s.length() - 1) : s;
            case PARTIAL -> s.length() >= 4 ? s.substring(0, 2) + "****" + s.substring(s.length() - 1) : s;
        };
    }

    private static String sha256Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
