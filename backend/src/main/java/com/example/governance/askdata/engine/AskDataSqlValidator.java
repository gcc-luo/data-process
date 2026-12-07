package com.example.governance.askdata.engine;

import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiSqlGuard;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only NL2SQL validator, markdown fence cleaner, and outer LIMIT injector. */
public class AskDataSqlValidator {

    public static final int DEFAULT_MAX_ROWS = 1000;

    private static final Pattern FENCE_OPEN_PATTERN = Pattern.compile("^```(?:sql)?\\s*(?:\\r?\\n)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern FENCE_CLOSE_PATTERN = Pattern.compile("(?:\\r?\\n)?\\s*```$");
    private static final Pattern OUTFILE_PATTERN = Pattern.compile("\\bINTO\\s+(OUTFILE|DUMPFILE)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FORBIDDEN_LEADING_KEYWORD = Pattern.compile(
            "^(?:INSERT|UPDATE|DELETE|MERGE|REPLACE|DROP|ALTER|TRUNCATE|CREATE|RENAME|GRANT|REVOKE|CALL|EXEC|EXECUTE|LOAD|COPY|LOCK|UNLOCK)\\b",
            Pattern.CASE_INSENSITIVE);

    /** Strips markdown code fences and trailing semicolons from LLM-generated SQL. */
    public static String stripMarkdownAndSemicolons(String rawSql) {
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
        while (trimmed.endsWith(";")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    /** Validates that the SQL is a single read-only SELECT/WITH query without injecting LIMIT. */
    public static String validateReadOnly(String rawSql, BiDialect dialect) {
        String clean = stripMarkdownAndSemicolons(rawSql);
        if (clean.isBlank()) {
            throw new IllegalArgumentException("SQL 语句不能为空");
        }
        BiDialect effectiveDialect = dialect != null ? dialect : BiDialect.POSTGRESQL;
        parseSingleReadOnlySelect(clean);
        try {
            return BiSqlGuard.validateAndBindSql(clean, effectiveDialect, List.of(), Map.of());
        } catch (IllegalArgumentException ex) {
            if (ex.getMessage() != null && ex.getMessage().startsWith("Calcite SQL 语法校验未通过")) {
                throw ex;
            }
            throw new SecurityException(ex.getMessage(), ex);
        }
    }

    /** Validates read-only SQL and injects an outer row limit if none is present. */
    public static String validateAndWrapLimit(String rawSql, BiDialect dialect, int maxRows) {
        BiDialect effectiveDialect = dialect != null ? dialect : BiDialect.POSTGRESQL;
        int safeMaxRows = maxRows > 0 ? Math.min(DEFAULT_MAX_ROWS, maxRows) : DEFAULT_MAX_ROWS;
        String clean = validateReadOnly(rawSql, effectiveDialect);
        Select select = parseSingleReadOnlySelect(clean);
        if (hasOuterRowLimit(select)) {
            return clean;
        }
        return effectiveDialect.wrapLimit(clean, safeMaxRows);
    }

    /** Convenience overload using the default 1000-row limit. */
    public static String validateAndWrapLimit(String rawSql, BiDialect dialect) {
        return validateAndWrapLimit(rawSql, dialect, DEFAULT_MAX_ROWS);
    }

    /** Returns true if the outer query already specifies LIMIT, FETCH, or TOP. */
    public static boolean hasOuterRowLimit(String sql) {
        if (sql == null || sql.isBlank()) {
            return false;
        }
        return hasOuterRowLimit(parseSingleReadOnlySelect(sql));
    }

    /** Instance helper delegating to {@link #validateAndWrapLimit(String, BiDialect, int)}. */
    public String validate(String rawSql, BiDialect dialect, int maxRows) {
        return validateAndWrapLimit(rawSql, dialect, maxRows);
    }

    private static Select parseSingleReadOnlySelect(String cleanSql) {
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(cleanSql);
        } catch (JSQLParserException ex) {
            if (OUTFILE_PATTERN.matcher(cleanSql).find()) {
                throw new SecurityException("禁止文件导出类 SQL 语法");
            }
            if (FORBIDDEN_LEADING_KEYWORD.matcher(cleanSql).find() || containsTopLevelSemicolon(cleanSql)) {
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

    private static boolean containsTopLevelSemicolon(String sql) {
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' && !inDouble && !inBacktick) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && !inBacktick) {
                inDouble = !inDouble;
            } else if (c == '`' && !inSingle && !inDouble) {
                inBacktick = !inBacktick;
            } else if (c == ';' && !inSingle && !inDouble && !inBacktick) {
                return true;
            }
        }
        return false;
    }
}
