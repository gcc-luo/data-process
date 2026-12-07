package com.example.governance.askdata.engine;

import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiSqlGuard;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.Top;
import net.sf.jsqlparser.statement.select.WithItem;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Read-only NL2SQL validator, comment/fence sanitizer, and outer LIMIT injector. */
public class AskDataSqlValidator {

    public static final int DEFAULT_MAX_ROWS = 1000;
    public static final int MAX_EXPORT_ROWS = 5000;

    private static final Pattern FENCE_OPEN_PATTERN = Pattern.compile("^```(?:sql)?\\s*(?:\\r?\\n)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCE_CLOSE_PATTERN = Pattern.compile("(?:\\r?\\n)?\\s*```$");
    private static final Pattern OUTFILE_PATTERN = Pattern.compile("\\bINTO\\s+(OUTFILE|DUMPFILE)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORBIDDEN_LEADING_KEYWORD = Pattern.compile(
            "^(?:INSERT|UPDATE|DELETE|MERGE|REPLACE|DROP|ALTER|TRUNCATE|CREATE|RENAME|GRANT|REVOKE|CALL|EXEC|EXECUTE|LOAD|COPY|LOCK|UNLOCK)\\b",
            Pattern.CASE_INSENSITIVE);

    /** Strips markdown code fences, SQL comments (blocking MySQL /*! conditional comments), and trailing semicolons. */
    public static String stripMarkdownAndComments(String rawSql, BiDialect dialect) {
        if (rawSql == null) {
            return "";
        }
        String trimmed = rawSql.trim();
        if (trimmed.startsWith("```")) {
            Matcher open = FENCE_OPEN_PATTERN.matcher(trimmed);
            if (open.find()) {
                trimmed = trimmed.substring(open.end()).trim();
            }
            Matcher close = FENCE_CLOSE_PATTERN.matcher(trimmed);
            if (close.find()) {
                trimmed = trimmed.substring(0, close.start()).trim();
            }
        }
        String clean = stripCommentsAndRejectConditional(trimmed, dialect).trim();
        while (clean.endsWith(";")) {
            clean = clean.substring(0, clean.length() - 1).trim();
        }
        return clean;
    }

    /** Backwards-compatible overload using default dialect rules. */
    public static String stripMarkdownAndSemicolons(String rawSql) {
        return stripMarkdownAndComments(rawSql, BiDialect.MYSQL);
    }

    /** Validates that the SQL is a single read-only SELECT/WITH query and returns comment-free SQL. */
    public static String validateReadOnly(String rawSql, BiDialect dialect) {
        BiDialect effectiveDialect = dialect != null ? dialect : BiDialect.POSTGRESQL;
        String clean = stripMarkdownAndComments(rawSql, effectiveDialect);
        if (clean.isBlank()) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
        if (containsTopLevelSemicolon(clean, effectiveDialect)) {
            throw new SecurityException("禁止多语句 SQL");
        }
        parseSingleReadOnlySelect(clean, effectiveDialect);
        try {
            return BiSqlGuard.validateAndBindSql(clean, effectiveDialect, List.of(), Map.of());
        } catch (IllegalArgumentException ex) {
            if (ex.getMessage() != null && ex.getMessage().startsWith("Calcite SQL 语法校验未通过")) {
                throw ex;
            }
            throw new SecurityException(ex.getMessage(), ex);
        }
    }

    /** Validates read-only SQL, injects an outer row limit if missing, and re-validates the wrapped SQL. */
    public static String validateAndWrapLimit(String rawSql, BiDialect dialect, int maxRows) {
        return validateAndWrapLimit(rawSql, dialect, maxRows, DEFAULT_MAX_ROWS);
    }

    /** Validates read-only SQL and injects an outer row limit capped at {@code maxCap}. */
    public static String validateAndWrapLimit(String rawSql, BiDialect dialect, int maxRows, int maxCap) {
        BiDialect effectiveDialect = dialect != null ? dialect : BiDialect.POSTGRESQL;
        String clean = validateReadOnly(rawSql, effectiveDialect);
        String wrapped = wrapWithLimit(clean, effectiveDialect, maxRows, maxCap);
        if (!wrapped.equals(clean)) {
            return validateReadOnly(wrapped, effectiveDialect);
        }
        return wrapped;
    }

    /** Convenience overload using the default 1000-row limit. */
    public static String validateAndWrapLimit(String rawSql, BiDialect dialect) {
        return validateAndWrapLimit(rawSql, dialect, DEFAULT_MAX_ROWS);
    }

    /** Wraps a validated SQL statement with an outer row limit if none is present. */
    public static String wrapWithLimit(String cleanSql, BiDialect dialect, int maxRows) {
        return wrapWithLimit(cleanSql, dialect, maxRows, DEFAULT_MAX_ROWS);
    }

    /** Wraps a validated SQL statement with an outer row limit capped at {@code maxCap}. */
    public static String wrapWithLimit(String cleanSql, BiDialect dialect, int maxRows, int maxCap) {
        BiDialect effectiveDialect = dialect != null ? dialect : BiDialect.POSTGRESQL;
        int effectiveCap = maxCap > 0 ? maxCap : DEFAULT_MAX_ROWS;
        int safeMaxRows = maxRows > 0 ? Math.min(effectiveCap, maxRows) : Math.min(effectiveCap, DEFAULT_MAX_ROWS);
        Select select = parseSingleReadOnlySelect(cleanSql, effectiveDialect);
        if (hasOuterRowLimit(select)) {
            return cleanSql;
        }
        if (effectiveDialect == BiDialect.SQLSERVER
                && select.getWithItemsList() != null
                && !select.getWithItemsList().isEmpty()) {
            return wrapSqlServerCteLimit(select, safeMaxRows);
        }
        if (safeMaxRows <= DEFAULT_MAX_ROWS) {
            return effectiveDialect.wrapLimit(cleanSql, safeMaxRows);
        }
        return switch (effectiveDialect) {
            case SQLSERVER -> "SELECT TOP " + safeMaxRows + " * FROM (" + cleanSql + ") _bi_lim";
            case ORACLE -> "SELECT * FROM (" + cleanSql + ") _bi_lim WHERE ROWNUM <= " + safeMaxRows;
            default -> "SELECT * FROM (" + cleanSql + ") _bi_lim LIMIT " + safeMaxRows;
        };
    }

    /** Returns true if the outer query already specifies LIMIT, FETCH, or TOP. */
    public static boolean hasOuterRowLimit(String sql) {
        if (sql == null || sql.isBlank()) {
            return false;
        }
        String clean = stripMarkdownAndComments(sql, BiDialect.MYSQL);
        if (clean.isBlank()) {
            return false;
        }
        return hasOuterRowLimit(parseSingleReadOnlySelect(clean, BiDialect.MYSQL));
    }

    /** Instance helper delegating to {@link #validateAndWrapLimit(String, BiDialect, int)}. */
    public String validate(String rawSql, BiDialect dialect, int maxRows) {
        return validateAndWrapLimit(rawSql, dialect, maxRows);
    }

    private static String wrapSqlServerCteLimit(Select select, int safeMaxRows) {
        if (select instanceof PlainSelect ps) {
            Top top = new Top();
            top.setExpression(new LongValue(safeMaxRows));
            ps.setTop(top);
            return ps.toString();
        }
        List<WithItem> withItems = select.getWithItemsList();
        String withClause = withItems.stream()
                .map(Object::toString)
                .collect(Collectors.joining(", "));
        select.setWithItemsList(null);

        List<OrderByElement> outerOrderBy = null;
        if (select instanceof SetOperationList sol && sol.getOrderByElements() != null && !sol.getOrderByElements().isEmpty()) {
            outerOrderBy = List.copyOf(sol.getOrderByElements());
            sol.setOrderByElements(null);
        }
        StringBuilder sb = new StringBuilder();
        sb.append("WITH ").append(withClause)
                .append(" SELECT TOP ").append(safeMaxRows)
                .append(" * FROM (").append(select).append(") _bi_lim");
        if (outerOrderBy != null && !outerOrderBy.isEmpty()) {
            sb.append(" ORDER BY ").append(
                    outerOrderBy.stream().map(Object::toString).collect(Collectors.joining(", ")));
        }
        return sb.toString();
    }

    private static Select parseSingleReadOnlySelect(String cleanSql, BiDialect dialect) {
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(cleanSql);
        } catch (JSQLParserException ex) {
            if (OUTFILE_PATTERN.matcher(cleanSql).find()) {
                throw new SecurityException("禁止文件导出类 SQL 语法");
            }
            if (FORBIDDEN_LEADING_KEYWORD.matcher(cleanSql).find() || containsTopLevelSemicolon(cleanSql, dialect)) {
                throw new SecurityException("仅允许执行单条只读 SELECT 查询");
            }
            throw new IllegalArgumentException("SQL 语法校验未通过: " + ex.getMessage(), ex);
        }
        if (statements.getStatements() == null || statements.getStatements().size() != 1) {
            throw new SecurityException("仅允许执行单条只读 SELECT 查询");
        }
        Statement stmt = statements.getStatements().get(0);
        if (!(stmt instanceof Select select)) {
            throw new SecurityException("仅允许 SELECT / WITH 只读查询");
        }
        return select;
    }

    private static boolean hasOuterRowLimit(Select select) {
        if (select == null) {
            return false;
        }
        if (select.getLimit() != null || select.getFetch() != null) {
            return true;
        }
        if (select instanceof PlainSelect ps && ps.getTop() != null) {
            return true;
        }
        if (select instanceof ParenthesedSelect ps && ps.getSelect() != null) {
            return hasOuterRowLimit(ps.getSelect());
        }
        return false;
    }

    /**
     * Strips `-- ...`, `# ...` (MySQL), and `/* ... * /` comments outside string literals and quoted identifiers,
     * rejecting MySQL executable conditional comments (`/*!...* /`) and unclosed block comments.
     */
    private static String stripCommentsAndRejectConditional(String sql, BiDialect dialect) {
        StringBuilder out = new StringBuilder(sql.length());
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inBacktick = false;
        boolean inBracket = false;
        int len = sql.length();

        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            char next = i + 1 < len ? sql.charAt(i + 1) : '\0';

            if (inSingleQuote) {
                out.append(c);
                if (dialect == BiDialect.MYSQL && c == '\\' && i + 1 < len) {
                    out.append(sql.charAt(++i));
                } else if (c == '\'' && next == '\'') {
                    out.append(sql.charAt(++i));
                } else if (c == '\'') {
                    inSingleQuote = false;
                }
                continue;
            }
            if (inDoubleQuote) {
                out.append(c);
                if (c == '"' && next == '"') {
                    out.append(sql.charAt(++i));
                } else if (c == '"') {
                    inDoubleQuote = false;
                }
                continue;
            }
            if (inBacktick) {
                out.append(c);
                if (c == '`' && next == '`') {
                    out.append(sql.charAt(++i));
                } else if (c == '`') {
                    inBacktick = false;
                }
                continue;
            }
            if (inBracket) {
                out.append(c);
                if (c == ']' && next == ']') {
                    out.append(sql.charAt(++i));
                } else if (c == ']') {
                    inBracket = false;
                }
                continue;
            }

            if (c == '\'') {
                inSingleQuote = true;
                out.append(c);
            } else if (c == '"') {
                inDoubleQuote = true;
                out.append(c);
            } else if (c == '`') {
                inBacktick = true;
                out.append(c);
            } else if (dialect == BiDialect.SQLSERVER && c == '[') {
                inBracket = true;
                out.append(c);
            } else if (c == '/' && next == '*') {
                if (i + 2 < len && sql.charAt(i + 2) == '!') {
                    throw new SecurityException("禁止 MySQL 条件执行注释语法");
                }
                int closeIdx = sql.indexOf("*/", i + 2);
                if (closeIdx < 0) {
                    throw new SecurityException("SQL 块注释未闭合");
                }
                out.append(' ');
                i = closeIdx + 1;
            } else if ((c == '-' && next == '-') || (dialect == BiDialect.MYSQL && c == '#')) {
                int j = i + (c == '-' ? 2 : 1);
                while (j < len && sql.charAt(j) != '\n' && sql.charAt(j) != '\r') {
                    j++;
                }
                out.append(' ');
                i = j - 1;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean containsTopLevelSemicolon(String sql, BiDialect dialect) {
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inBacktick = false;
        boolean inBracket = false;
        int len = sql.length();

        for (int i = 0; i < len; i++) {
            char c = sql.charAt(i);
            char next = i + 1 < len ? sql.charAt(i + 1) : '\0';

            if (inSingleQuote) {
                if (dialect == BiDialect.MYSQL && c == '\\' && i + 1 < len) {
                    i++;
                } else if (c == '\'' && next == '\'') {
                    i++;
                } else if (c == '\'') {
                    inSingleQuote = false;
                }
                continue;
            }
            if (inDoubleQuote) {
                if (c == '"' && next == '"') i++;
                else if (c == '"') inDoubleQuote = false;
                continue;
            }
            if (inBacktick) {
                if (c == '`' && next == '`') i++;
                else if (c == '`') inBacktick = false;
                continue;
            }
            if (inBracket) {
                if (c == ']' && next == ']') i++;
                else if (c == ']') inBracket = false;
                continue;
            }

            if (c == '\'') inSingleQuote = true;
            else if (c == '"') inDoubleQuote = true;
            else if (c == '`') inBacktick = true;
            else if (dialect == BiDialect.SQLSERVER && c == '[') inBracket = true;
            else if (c == ';') return true;
        }
        return false;
    }
}
