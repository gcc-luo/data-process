package com.example.governance.lineage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量 SELECT 解析：提取输出字段与来源表/字段（单表、多表 JOIN、别名、表达式）。
 * 复杂 SQL（子查询、UNION、CTE、多语句）返回 unresolved，由调用方降级为表级血缘。
 */
final class SqlSelectParser {
    record TableRef(String schema, String table) {}
    record ColOrigin(TableRef table, String column) {}
    record FieldDef(String name, List<ColOrigin> origins, String kind, String detail) {}
    record Result(Map<String, FieldDef> fields, List<TableRef> tables, List<TableRef> stars, boolean unresolved, String note) {}

    static final Set<String> KEYWORDS = Set.of("AND", "OR", "NOT", "NULL", "TRUE", "FALSE", "CASE", "WHEN", "THEN", "ELSE", "END", "AS", "DISTINCT", "ALL",
            "FROM", "SELECT", "WHERE", "GROUP", "BY", "ORDER", "HAVING", "LIMIT", "OFFSET", "JOIN", "INNER", "LEFT", "RIGHT", "FULL", "OUTER", "CROSS", "ON",
            "UNION", "INTO", "UPDATE", "DELETE", "INSERT", "REPLACE", "SET", "VALUES", "IS", "IN", "LIKE", "BETWEEN", "EXISTS", "ASC", "DESC");
    private static final Pattern TABLE_TOKEN = Pattern.compile("[A-Za-z0-9_$.\"`\\[\\]]+");
    private static final Pattern JOIN = Pattern.compile("(?i)\\bJOIN\\s+([A-Za-z0-9_$.\"`\\[\\]]+)(?:\\s+(?:AS\\s+)?([A-Za-z_][A-Za-z0-9_$]*))?");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*(?:\\s*\\.\\s*[A-Za-z_][A-Za-z0-9_$]*)*");
    private static final String STRING_LITERAL = "'(?:[^']|'')*'";
    private static final Set<String> CLAUSE_STOPS = Set.of("WHERE", "GROUP", "ORDER", "HAVING", "LIMIT", "UNION");
    private static final int MAX_ITEMS = 200;

    private SqlSelectParser() {}

    static Result parse(String sql) {
        if (sql == null || sql.isBlank()) return fallback(sql, "SQL 为空");
        String cleaned = stripComments(sql).trim();
        while (cleaned.endsWith(";")) cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        if (!balanced(cleaned) || hasTopLevel(cleaned, ';') || startsWithWord(cleaned, "WITH") || containsKeyword(cleaned, "UNION"))
            return fallback(cleaned, "SQL 结构复杂，未能解析字段");
        if (!startsWithWord(cleaned, "SELECT")) return fallback(cleaned, "非 SELECT 查询，未能解析字段");
        int fromIdx = keywordIndex(cleaned, "FROM", 6);
        if (fromIdx < 0) return fallback(cleaned, "缺少 FROM 子句");
        String selectList = cleaned.substring(6, fromIdx).trim();
        if (startsWithWord(selectList, "DISTINCT")) selectList = selectList.substring(8).trim();
        else if (startsWithWord(selectList, "ALL")) selectList = selectList.substring(3).trim();
        String fromClause = cleaned.substring(fromIdx + 4).trim();
        int stop = clauseStop(fromClause);
        if (stop >= 0) fromClause = fromClause.substring(0, stop).trim();
        if (fromClause.isEmpty() || fromClause.indexOf('(') >= 0) return fallback(cleaned, "FROM 含子查询，未能解析字段");

        var tables = new ArrayList<TableRef>();
        var aliases = new LinkedHashMap<String, TableRef>();
        if (!parseFrom(fromClause, tables, aliases)) return fallback(cleaned, "未能识别来源表");

        var fields = new LinkedHashMap<String, FieldDef>();
        var stars = new ArrayList<TableRef>();
        boolean unresolved = false;
        var items = splitTopLevel(selectList, ',');
        if (items.isEmpty() || items.size() > MAX_ITEMS) return fallback(cleaned, "字段列表无法解析");
        for (String raw : items) {
            String item = raw.trim();
            if (item.isEmpty()) { unresolved = true; continue; }
            if (item.matches("\\*")) { stars.addAll(tables); continue; }
            Matcher starMatcher = Pattern.compile("^([A-Za-z_][A-Za-z0-9_$]*)\\s*\\.\\s*\\*$").matcher(item);
            if (starMatcher.matches()) {
                TableRef table = resolveTable(starMatcher.group(1), tables, aliases);
                if (table == null) { unresolved = true; continue; }
                stars.add(table);
                continue;
            }
            String alias = null, expr = item;
            Matcher as = Pattern.compile("(?is)^(.*\\S)\\s+AS\\s+([A-Za-z_][A-Za-z0-9_$]*)$").matcher(item);
            if (as.matches()) { expr = as.group(1).trim(); alias = as.group(2); }
            else {
                int sp = lastTopLevelSpace(item);
                if (sp > 0) {
                    String tail = item.substring(sp + 1).trim();
                    String head = item.substring(0, sp).trim();
                    if (tail.matches("[A-Za-z_][A-Za-z0-9_$]*") && !KEYWORDS.contains(tail.toUpperCase(Locale.ROOT)) && !endsWithOperator(head)) {
                        expr = head; alias = tail;
                    }
                }
            }
            FieldDef def = simpleColumn(expr, alias, tables, aliases);
            if (def == null) def = expression(expr, alias, tables, aliases);
            if (def == null) { unresolved = true; continue; }
            fields.put(def.name().toLowerCase(Locale.ROOT), def);
        }
        if (fields.isEmpty() && stars.isEmpty() && !unresolved) unresolved = true;
        return new Result(fields, List.copyOf(tables), List.copyOf(stars), unresolved, unresolved ? "部分字段未能解析" : "");
    }

    private static FieldDef simpleColumn(String expr, String alias, List<TableRef> tables, Map<String, TableRef> aliases) {
        if (!expr.matches("(?:[A-Za-z_][A-Za-z0-9_$]*\\s*\\.\\s*)?[A-Za-z_][A-Za-z0-9_$]*")) return null;
        String cleaned = expr.replaceAll("\\s+", "");
        int dot = cleaned.indexOf('.');
        TableRef table;
        String column;
        if (dot < 0) {
            column = cleaned;
            if (tables.size() != 1) return null;
            table = tables.get(0);
        } else {
            column = cleaned.substring(dot + 1);
            table = resolveTable(cleaned.substring(0, dot), tables, aliases);
            if (table == null) return null;
        }
        String name = alias == null ? column : alias;
        if (name.length() > 255) return null;
        String upper = name.toUpperCase(Locale.ROOT);
        if (alias != null && KEYWORDS.contains(upper)) return null;
        boolean renamed = !name.equalsIgnoreCase(column);
        return new FieldDef(name, List.of(new ColOrigin(table, column)), renamed ? "RENAME" : "DIRECT",
                renamed ? "SQL 改名 " + column + " AS " + name : "");
    }

    private static FieldDef expression(String expr, String alias, List<TableRef> tables, Map<String, TableRef> aliases) {
        if (alias == null || alias.length() > 255 || KEYWORDS.contains(alias.toUpperCase(Locale.ROOT))) return null;
        var origins = new ArrayList<ColOrigin>();
        for (String token : identifiers(expr)) {
            String cleaned = token.replaceAll("\\s+", "");
            int dot = cleaned.indexOf('.');
            if (dot < 0) {
                if (tables.size() != 1) return null;
                origins.add(new ColOrigin(tables.get(0), cleaned));
            } else {
                TableRef table = resolveTable(cleaned.substring(0, dot), tables, aliases);
                if (table == null) return null;
                origins.add(new ColOrigin(table, cleaned.substring(dot + 1)));
            }
        }
        if (origins.isEmpty()) return null;
        String detail = "SQL 表达式 " + alias + " = " + (expr.length() > 160 ? expr.substring(0, 160) + "…" : expr);
        return new FieldDef(alias, origins.stream().distinct().toList(), "CALC", detail);
    }

    private static List<String> identifiers(String expr) {
        String cleaned = expr.replaceAll(STRING_LITERAL, " ");
        var out = new ArrayList<String>();
        Matcher m = IDENT.matcher(cleaned);
        while (m.find()) {
            String token = m.group();
            int p = m.end();
            while (p < cleaned.length() && Character.isWhitespace(cleaned.charAt(p))) p++;
            if (p < cleaned.length() && cleaned.charAt(p) == '(') continue;
            if (KEYWORDS.contains(token.toUpperCase(Locale.ROOT))) continue;
            out.add(token);
        }
        return out;
    }

    private static boolean parseFrom(String fromClause, List<TableRef> tables, Map<String, TableRef> aliases) {
        var seen = new LinkedHashSet<String>();
        for (String raw : splitTopLevel(fromClause, ',')) {
            String segment = raw.trim();
            if (segment.isEmpty() || segment.startsWith("(")) return false;
            String[] parts = segment.split("\\s+");
            TableRef table = tableRef(parts[0]);
            if (table == null) return false;
            String alias = null;
            if (parts.length > 1 && !parts[1].contains("(") && !KEYWORDS.contains(parts[1].toUpperCase(Locale.ROOT))) alias = stripQuotes(parts[1]);
            addTable(tables, seen, table);
            registerAlias(aliases, table, alias);
        }
        Matcher jm = JOIN.matcher(fromClause);
        while (jm.find()) {
            TableRef joined = tableRef(jm.group(1));
            if (joined == null) return false;
            String joinedAlias = jm.group(2);
            if (joinedAlias != null && KEYWORDS.contains(joinedAlias.toUpperCase(Locale.ROOT))) joinedAlias = null;
            addTable(tables, seen, joined);
            registerAlias(aliases, joined, joinedAlias == null ? null : stripQuotes(joinedAlias));
        }
        return !tables.isEmpty();
    }

    private static void addTable(List<TableRef> tables, Set<String> seen, TableRef ref) {
        if (seen.add((ref.schema() + "." + ref.table()).toLowerCase(Locale.ROOT))) tables.add(ref);
    }

    private static void registerAlias(Map<String, TableRef> aliases, TableRef table, String alias) {
        aliases.putIfAbsent(table.table().toLowerCase(Locale.ROOT), table);
        aliases.putIfAbsent((table.schema().isEmpty() ? table.table() : table.schema() + "." + table.table()).toLowerCase(Locale.ROOT), table);
        if (alias != null && !alias.isBlank()) aliases.putIfAbsent(alias.toLowerCase(Locale.ROOT), table);
    }

    private static TableRef resolveTable(String qualifier, List<TableRef> tables, Map<String, TableRef> aliases) {
        String key = stripQuotes(qualifier).toLowerCase(Locale.ROOT);
        TableRef byAlias = aliases.get(key);
        if (byAlias != null) return byAlias;
        for (TableRef table : tables) if (table.table().equalsIgnoreCase(stripQuotes(qualifier))) return table;
        return null;
    }

    static TableRef tableRef(String raw) {
        if (raw == null) return null;
        String token = stripQuotes(raw);
        if (token.isBlank()) return null;
        String[] parts = token.split("\\.");
        if (parts.length == 0 || parts.length > 3) return null;
        String table = parts[parts.length - 1].trim();
        if (!table.matches("[A-Za-z_][A-Za-z0-9_$]*")) return null;
        String schema = "";
        if (parts.length >= 2) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length - 1; i++) { if (i > 0) sb.append('.'); sb.append(parts[i].trim()); }
            schema = sb.toString();
        }
        return new TableRef(schema, table);
    }

    private static String stripQuotes(String value) {
        if (value == null) return "";
        String v = value.trim();
        if (v.length() >= 2) {
            char first = v.charAt(0), last = v.charAt(v.length() - 1);
            if ((first == '"' && last == '"') || (first == '`' && last == '`') || (first == '[' && last == ']')) return v.substring(1, v.length() - 1).trim();
        }
        return v;
    }

    private static Result fallback(String sql, String note) {
        var tables = new ArrayList<TableRef>();
        if (sql != null && !sql.isBlank()) {
            Matcher m = Pattern.compile("(?i)\\b(?:FROM|JOIN)\\s+([A-Za-z0-9_$.\"`\\[\\]]+)").matcher(sql);
            var seen = new LinkedHashSet<String>();
            while (m.find()) {
                TableRef ref = tableRef(m.group(1));
                if (ref != null && seen.add((ref.schema() + "." + ref.table()).toLowerCase(Locale.ROOT))) tables.add(ref);
            }
        }
        return new Result(Map.of(), List.copyOf(tables), List.of(), true, note);
    }

    private static String stripComments(String sql) {
        return sql.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("--[^\\n]*", " ");
    }

    private static boolean balanced(String sql) {
        int depth = 0; boolean quote = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') { quote = !quote; continue; }
            if (quote) continue;
            if (c == '(') depth++;
            else if (c == ')') { depth--; if (depth < 0) return false; }
        }
        return depth == 0 && !quote;
    }

    private static boolean hasTopLevel(String sql, char target) {
        int depth = 0; boolean quote = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') { quote = !quote; continue; }
            if (quote) continue;
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == target && depth == 0) return true;
        }
        return false;
    }

    private static boolean startsWithWord(String text, String word) {
        String t = text.trim().toUpperCase(Locale.ROOT);
        return t.startsWith(word) && (t.length() == word.length() || !Character.isLetterOrDigit(t.charAt(word.length())));
    }

    private static boolean containsKeyword(String sql, String word) {
        Matcher m = Pattern.compile("(?i)\\b" + word + "\\b").matcher(stripLiteral(sql));
        return m.find();
    }

    /**
     * 把字符串字面量的内容替换为空格，但保持长度不变。
     *
     * <p>关键字定位（{@link #keywordIndex}）在返回值上取下标，该下标随后用于截取**原始** SQL；
     * 若替换成变长的 {@code ''}，含 {@code '%Y%m'} 这类字面量的 SQL 会整体错位，
     * FROM 位置偏移导致来源表被解析成关键字本身。</p>
     */
    private static String stripLiteral(String sql) {
        var masked = new StringBuilder(sql.length());
        boolean quote = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') { quote = !quote; masked.append(c); continue; }
            masked.append(quote ? ' ' : c);
        }
        return masked.toString();
    }

    private static int keywordIndex(String sql, String word, int from) {
        String masked = stripLiteral(sql);
        Matcher m = Pattern.compile("(?i)\\b" + word + "\\b").matcher(masked);
        int start = from;
        while (m.find(start)) {
            if (depthAt(masked, m.start()) == 0) return m.start();
            start = m.start() + 1;
        }
        return -1;
    }

    private static int clauseStop(String fromClause) {
        int best = -1;
        for (String stop : CLAUSE_STOPS) {
            int idx = keywordIndex(fromClause, stop, 0);
            if (idx >= 0 && (best < 0 || idx < best)) best = idx;
        }
        return best;
    }

    private static int depthAt(String sql, int index) {
        int depth = 0; boolean quote = false;
        for (int i = 0; i < index && i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'') { quote = !quote; continue; }
            if (quote) continue;
            if (c == '(') depth++;
            else if (c == ')') depth--;
        }
        return depth;
    }

    private static List<String> splitTopLevel(String text, char delimiter) {
        var parts = new ArrayList<String>();
        int depth = 0; boolean quote = false; int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'') { quote = !quote; continue; }
            if (quote) continue;
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == delimiter && depth == 0) { parts.add(text.substring(start, i)); start = i + 1; }
        }
        parts.add(text.substring(start));
        return parts;
    }

    private static int lastTopLevelSpace(String item) {
        int depth = 0; boolean quote = false; int last = -1;
        for (int i = 0; i < item.length(); i++) {
            char c = item.charAt(i);
            if (c == '\'') { quote = !quote; continue; }
            if (quote) continue;
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (Character.isWhitespace(c) && depth == 0) last = i;
        }
        return last;
    }

    private static boolean endsWithOperator(String head) {
        if (head.isEmpty()) return true;
        char c = head.charAt(head.length() - 1);
        if (Set.of('+', '-', '*', '/', '=', '<', '>', '%', '.', ',').contains(c)) return true;
        String upper = head.toUpperCase(Locale.ROOT);
        for (String kw : List.of("AND", "OR", "NOT", "CASE", "WHEN", "THEN", "ELSE")) if (upper.endsWith(" " + kw) || upper.equals(kw)) return true;
        return false;
    }
}
