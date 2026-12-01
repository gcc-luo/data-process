package com.example.governance.serviceapi;

import com.example.governance.dataobject.ObjectMetadata.Column;
import java.io.*;
import java.security.*;
import java.util.*;

public final class ServiceColumnFingerprint {
    private ServiceColumnFingerprint() {}

    public static String of(List<Column> columns) {
        if (columns == null || columns.isEmpty() || columns.size() > 1000)
            throw new IllegalArgumentException("物理列数量无效");
        var names = new HashSet<String>();
        var positions = new HashSet<Integer>();
        for (Column c : columns) {
            if (c == null || c.ordinal() < 1 || c.name() == null || c.name().isBlank()
                    || c.type() == null || c.type().isBlank() || !names.add(c.name())
                    || !positions.add(c.ordinal()) || !known(c.nullable()) || !known(c.primaryKey()))
                throw new IllegalArgumentException("物理列身份或属性无法确认");
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(1);
            out.writeInt(columns.size());
            for (Column c : columns.stream().sorted(Comparator.comparingInt(Column::ordinal)).toList()) {
                out.writeInt(c.ordinal());
                out.writeUTF(c.name());
                out.writeUTF(c.type());
                out.writeInt(c.jdbcType());
                number(out, c.length());
                number(out, c.scale());
                out.writeBoolean("YES".equals(c.nullable()));
                out.writeBoolean("YES".equals(c.primaryKey()));
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法生成物理列摘要", e);
        }
    }

    private static boolean known(String flag) {
        return "YES".equals(flag) || "NO".equals(flag);
    }

    private static void number(DataOutputStream out, Integer value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) out.writeInt(value);
    }
}