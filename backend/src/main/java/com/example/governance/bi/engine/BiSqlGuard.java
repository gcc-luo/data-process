package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.AnyComparisonExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.JsonAggregateFunction;
import net.sf.jsqlparser.expression.JsonFunction;
import net.sf.jsqlparser.expression.JsonKeyValuePair;
import net.sf.jsqlparser.expression.MySQLGroupConcat;
import net.sf.jsqlparser.expression.NextValExpression;
import net.sf.jsqlparser.expression.TranscodingFunction;
import net.sf.jsqlparser.expression.TrimFunction;
import net.sf.jsqlparser.expression.UserVariable;
import net.sf.jsqlparser.expression.WindowDefinition;
import net.sf.jsqlparser.expression.WindowElement;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.FromItemVisitorAdapter;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.LateralView;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.Pivot;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SelectVisitorAdapter;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.statement.select.UnPivot;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.parser.SqlParser;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dual JSqlParser + Apache Calcite read-only SQL guard and calculated-field compiler. */
public final class BiSqlGuard {
    private BiSqlGuard() {}

    private static final Pattern PARAM_PATTERN = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final Pattern FIELD_REF_PATTERN = Pattern.compile("\\[([^\\]\\r\\n]+)]");
    private static final Pattern TIME_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}([ T]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,6})?)?)?$");
    private static final Pattern OUTFILE_PATTERN = Pattern.compile("\\bINTO\\s+(OUTFILE|DUMPFILE)\\b", Pattern.CASE_INSENSITIVE);
    private static final Set<String> DANGEROUS_FUNCTIONS = Set.of(
            "SLEEP", "BENCHMARK", "LOAD_FILE", "PG_SLEEP", "PG_SLEEP_FOR", "PG_SLEEP_UNTIL",
            "PG_READ_FILE", "PG_READ_BINARY_FILE", "PG_LS_DIR", "PG_STAT_FILE",
            "PG_TERMINATE_BACKEND", "PG_CANCEL_BACKEND", "DBLINK", "DBLINK_EXEC",
            "LO_IMPORT", "LO_EXPORT", "FILE_READ", "FILE_WRITE", "CSVREAD", "CSVWRITE", "LINK_SCHEMA",
            "GET_LOCK", "SYS_EXEC", "SYS_EVAL",
            "XP_CMDSHELL", "UTL_HTTP", "UTL_FILE", "UTL_TCP", "UTL_INADDR",
            "DBMS_PIPE", "DBMS_SQL", "DBMS_LOB", "DBMS_SCHEDULER",
            "OPENROWSET", "OPENDATASOURCE", "OPENQUERY", "SP_OACREATE", "SP_EXECUTESQL",
            "SYSTEM", "EXEC", "EVAL", "WAITFOR",
            "SYS_SLEEP", "SYS_READ_FILE", "SYS_READ_BINARY_FILE", "SYS_LS_DIR", "SYS_STAT_FILE");
    private static final Set<String> CALC_ALLOWED_FUNCTIONS = Set.of(
            "COALESCE", "NULLIF", "IFNULL", "ROUND", "ABS", "CEIL", "CEILING", "FLOOR", "MOD", "POWER",
            "UPPER", "LOWER", "SUBSTRING", "SUBSTR", "TRIM", "LTRIM", "RTRIM", "CONCAT", "LENGTH", "CHAR_LENGTH",
            "CAST", "SUM", "AVG", "COUNT", "MIN", "MAX");

    public static String validateAndBindSql(String rawSql, BiDialect dialect, List<SqlParam> declaredParams, Map<String, String> paramValues) {
        if (rawSql == null || rawSql.isBlank()) throw new IllegalArgumentException("SQL 语句不能为空");
        String trimmed = rawSql.trim();
        while (trimmed.endsWith(";")) trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("SQL 语句不能为空");

        BiDialect effectiveDialect = dialect != null ? dialect : BiDialect.POSTGRESQL;
        String bound = bindParameters(trimmed, effectiveDialect, declaredParams, paramValues);
        assertReadOnlyByJsqlParser(bound);
        assertReadOnlyByCalcite(bound, effectiveDialect);
        return bound;
    }

    private static String bindParameters(String sql, BiDialect dialect, List<SqlParam> declaredParams, Map<String, String> paramValues) {
        Map<String, SqlParam> catalog = new HashMap<>();
        if (declaredParams != null) {
            for (SqlParam p : declaredParams) {
                if (p == null || p.name() == null || !p.name().matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    throw new IllegalArgumentException("SQL 参数名不合法");
                }
                catalog.put(p.name(), p);
            }
        }
        Matcher matcher = PARAM_PATTERN.matcher(sql);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            SqlParam def = catalog.get(name);
            if (def == null) throw new IllegalArgumentException("SQL 引用了未声明的参数: " + name);
            String val = paramValues != null && paramValues.containsKey(name) ? paramValues.get(name) : def.defaultValue();
            String literal = toSqlLiteral(dialect, def.type(), val, name);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(literal));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String toSqlLiteral(BiDialect dialect, String type, String value, String paramName) {
        if (value == null) return "NULL";
        String normalizedType = type == null ? "TEXT" : type.toUpperCase(Locale.ROOT);
        return switch (normalizedType) {
            case "NUMBER" -> {
                String v = value.trim();
                if (!v.matches("-?\\d+(\\.\\d+)?")) throw new IllegalArgumentException("数值参数格式错误: " + paramName);
                yield v;
            }
            case "BOOLEAN" -> {
                String v = value.trim().toLowerCase(Locale.ROOT);
                if (!"true".equals(v) && !"false".equals(v)) throw new IllegalArgumentException("布尔参数仅支持 true/false: " + paramName);
                yield v.toUpperCase(Locale.ROOT);
            }
            case "TIME" -> {
                String v = value.trim();
                if (!TIME_PATTERN.matcher(v).matches()) throw new IllegalArgumentException("时间参数格式不合法: " + paramName);
                validateCalendarTime(v, paramName);
                yield "'" + v + "'";
            }
            default -> {
                if (value.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("文本参数包含非法空字符: " + paramName);
                }
                if (dialect == BiDialect.MYSQL) {
                    String escaped = value
                            .replace("\\", "\\\\")
                            .replace("'", "''")
                            .replace("\r", "\\r")
                            .replace("\n", "\\n")
                            .replace("\u001a", "\\Z");
                    yield "'" + escaped + "'";
                }
                yield "'" + value.replace("'", "''") + "'";
            }
        };
    }

    private static void validateCalendarTime(String v, String paramName) {
        try {
            if (v.length() == 10) {
                LocalDate.parse(v);
            } else {
                String normalized = v.replace(' ', 'T');
                if (normalized.length() == 16) {
                    normalized = normalized + ":00";
                }
                LocalDateTime.parse(normalized);
            }
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("时间参数日期或时间无效: " + paramName);
        }
    }

    private static void assertReadOnlyByJsqlParser(String sql) {
        try {
            var statements = CCJSqlParserUtil.parseStatements(sql);
            if (statements.getStatements().size() != 1) {
                throw new IllegalArgumentException("仅允许执行单条只读 SELECT 查询");
            }
            Statement stmt = statements.getStatements().get(0);
            if (!(stmt instanceof Select select)) {
                throw new IllegalArgumentException("仅允许 SELECT / WITH 只读查询");
            }
            if (OUTFILE_PATTERN.matcher(select.toString()).find()) {
                throw new IllegalArgumentException("禁止文件导出类 SQL 语法");
            }
            new ReadOnlySelectGuard().inspectSelect(select);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("SQL 语法校验未通过: " + ex.getMessage());
        }
    }

    private static void assertReadOnlyByCalcite(String sql, BiDialect dialect) {
        try {
            SqlParser parser = SqlParser.create(sql, dialect.calciteParserConfig());
            SqlNode node = parser.parseQuery();
            SqlKind kind = node.getKind();
            if (kind != SqlKind.SELECT && kind != SqlKind.UNION && kind != SqlKind.INTERSECT
                    && kind != SqlKind.EXCEPT && kind != SqlKind.ORDER_BY && kind != SqlKind.WITH
                    && kind != SqlKind.VALUES) {
                throw new IllegalArgumentException("Calcite 仅允许只读查询语句");
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            if (dialect == BiDialect.CALCITE) {
                throw new IllegalArgumentException("Calcite SQL 语法校验未通过: " + ex.getMessage());
            }
            // Allow valid native dialect queries that JSqlParser already verified as read-only SELECT,
            // except reject unquoted semicolons outside string literals / quoted identifiers.
            if (containsUnquotedSemicolon(sql, dialect)) {
                throw new IllegalArgumentException("禁止多语句 SQL");
            }
        }
    }

    private static boolean containsUnquotedSemicolon(String sql, BiDialect dialect) {
        boolean inSingleQuote = false;
        boolean inDoubleQuote = false;
        boolean inBacktick = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : '\0';
            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (inSingleQuote) {
                if (dialect == BiDialect.MYSQL && c == '\\') {
                    i++;
                    continue;
                }
                if (c == '\'' && next == '\'') {
                    i++;
                    continue;
                }
                if (c == '\'') inSingleQuote = false;
                continue;
            }
            if (inDoubleQuote) {
                if (c == '"' && next == '"') {
                    i++;
                    continue;
                }
                if (c == '"') inDoubleQuote = false;
                continue;
            }
            if (inBacktick) {
                if (c == '`' && next == '`') {
                    i++;
                    continue;
                }
                if (c == '`') inBacktick = false;
                continue;
            }
            if (c == '-' && next == '-') {
                inLineComment = true;
                i++;
            } else if (c == '/' && next == '*') {
                inBlockComment = true;
                i++;
            } else if (c == '\'') {
                inSingleQuote = true;
            } else if (c == '"') {
                inDoubleQuote = true;
            } else if (c == '`') {
                inBacktick = true;
            } else if (c == ';') {
                return true;
            }
        }
        return false;
    }

    public static String compileCalcExpression(String rawExpression, Map<String, String> fieldSqlRefs, BiDialect dialect) {
        if (rawExpression == null || rawExpression.isBlank()) {
            throw new IllegalArgumentException("计算字段表达式不能为空");
        }
        String trimmed = rawExpression.trim();
        if (trimmed.contains(";")) throw new IllegalArgumentException("计算字段表达式不能包含分号");

        Matcher matcher = FIELD_REF_PATTERN.matcher(trimmed);
        StringBuilder compiled = new StringBuilder();
        while (matcher.find()) {
            String fieldName = matcher.group(1);
            String sqlRef = fieldSqlRefs == null ? null : fieldSqlRefs.get(fieldName);
            if (sqlRef == null) throw new IllegalArgumentException("计算字段引用了不存在的字段: [" + fieldName + "]");
            matcher.appendReplacement(compiled, Matcher.quoteReplacement(sqlRef));
        }
        matcher.appendTail(compiled);
        String result = compiled.toString();

        try {
            Expression expr = CCJSqlParserUtil.parseExpression(result);
            expr.accept(new ExpressionVisitorAdapter() {
                @Override public void visit(ParenthesedSelect select) {
                    throw new IllegalArgumentException("计算字段表达式禁止包含子查询");
                }
                @Override public void visit(Select select) {
                    throw new IllegalArgumentException("计算字段表达式禁止包含子查询");
                }
                @Override public void visit(AnyComparisonExpression anyComparison) {
                    throw new IllegalArgumentException("计算字段表达式禁止包含子查询");
                }
                @Override public void visit(AnalyticExpression analytic) {
                    throw new IllegalArgumentException("计算字段表达式禁止包含窗口函数");
                }
                @Override public void visit(MySQLGroupConcat groupConcat) {
                    throw new IllegalArgumentException("计算字段不支持该函数: GROUP_CONCAT");
                }
                @Override public void visit(JsonFunction jsonFunction) {
                    throw new IllegalArgumentException("计算字段不支持 JSON 函数");
                }
                @Override public void visit(JsonAggregateFunction jsonAgg) {
                    throw new IllegalArgumentException("计算字段不支持 JSON 聚合函数");
                }
                @Override public void visit(UserVariable userVar) {
                    throw new IllegalArgumentException("计算字段禁止使用会话变量");
                }
                @Override public void visit(JdbcParameter jdbcParam) {
                    throw new IllegalArgumentException("计算字段禁止使用未绑定参数占位符");
                }
                @Override public void visit(JdbcNamedParameter jdbcNamedParam) {
                    throw new IllegalArgumentException("计算字段禁止使用未绑定参数占位符");
                }
                @Override public void visit(NextValExpression nextVal) {
                    throw new IllegalArgumentException("计算字段禁止调用序列 NEXTVAL");
                }
                @Override public void visit(TrimFunction trim) {
                    if (trim.getExpression() != null) trim.getExpression().accept(this);
                    if (trim.getFromExpression() != null) trim.getFromExpression().accept(this);
                }
                @Override public void visit(TranscodingFunction transcoding) {
                    if (transcoding.getExpression() != null) transcoding.getExpression().accept(this);
                }
                @Override public void visit(Function function) {
                    checkCalcFunction(function);
                    if (function.getNamedParameters() != null) {
                        function.getNamedParameters().accept(this);
                    }
                    super.visit(function);
                }
            });
            // Also ensure wrapping in SELECT parses cleanly in JSqlParser
            CCJSqlParserUtil.parse("SELECT " + result + " AS __calc_check FROM _bi_dummy");
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("计算字段表达式语法错误: " + ex.getMessage());
        }
        return result;
    }

    private static String normalizeIdentifier(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() >= 2) {
            if (s.startsWith("\"") && s.endsWith("\"")) {
                s = s.substring(1, s.length() - 1).replace("\"\"", "\"");
            } else if (s.startsWith("`") && s.endsWith("`")) {
                s = s.substring(1, s.length() - 1).replace("``", "`");
            } else if (s.startsWith("[") && s.endsWith("]")) {
                s = s.substring(1, s.length() - 1).replace("]]", "]");
            }
        }
        return s.toUpperCase(Locale.ROOT);
    }

    private static void checkDangerousFunctionName(String rawName, String displayName) {
        String normalized = normalizeIdentifier(rawName);
        if (!normalized.isEmpty() && DANGEROUS_FUNCTIONS.contains(normalized)) {
            throw new IllegalArgumentException("禁止调用危险函数: " + displayName);
        }
    }

    private static void checkDangerousFunction(Function function) {
        if (function == null) return;
        String display = function.getName() == null ? "" : function.getName();
        checkDangerousFunctionName(function.getName(), display);
        if (function.getMultipartName() != null) {
            String fullDisplay = String.join(".", function.getMultipartName());
            for (String part : function.getMultipartName()) {
                checkDangerousFunctionName(part, fullDisplay);
            }
        }
    }

    private static void checkCalcFunction(Function function) {
        if (function == null) return;
        if (function.getMultipartName() != null && function.getMultipartName().size() > 1) {
            throw new IllegalArgumentException("计算字段不支持带命名空间的函数: " + String.join(".", function.getMultipartName()));
        }
        String fn = normalizeIdentifier(function.getName());
        if (DANGEROUS_FUNCTIONS.contains(fn) || !CALC_ALLOWED_FUNCTIONS.contains(fn)) {
            throw new IllegalArgumentException("计算字段不支持该函数: " + fn);
        }
    }

    /** Recursive AST walker for JSqlParser 4.9 Select statements. */
    private static final class ReadOnlySelectGuard {
        private final ExpressionVisitorAdapter exprVisitor;
        private final SelectVisitorAdapter selectVisitor;
        private final FromItemVisitorAdapter fromItemVisitor;

        ReadOnlySelectGuard() {
            this.selectVisitor = new SelectVisitorAdapter() {
                @Override public void visit(PlainSelect plainSelect) {
                    inspectPlainSelect(plainSelect);
                }
                @Override public void visit(SetOperationList setOpList) {
                    inspectSetOperationList(setOpList);
                }
                @Override public void visit(ParenthesedSelect parenthesedSelect) {
                    inspectParenthesedSelect(parenthesedSelect);
                }
                @Override public void visit(WithItem withItem) {
                    inspectParenthesedSelect(withItem);
                }
                @Override public void visit(LateralSubSelect lateralSubSelect) {
                    inspectParenthesedSelect(lateralSubSelect);
                }
                @Override public void visit(Values values) {
                    if (values.getExpressions() != null) {
                        values.getExpressions().accept(exprVisitor);
                    }
                }
                @Override public void visit(TableStatement tableStatement) {
                    // Read-only TABLE <name> statement
                }
            };

            this.exprVisitor = new ExpressionVisitorAdapter() {
                @Override public void visit(Function function) {
                    checkDangerousFunction(function);
                    if (function.getNamedParameters() != null) {
                        function.getNamedParameters().accept(this);
                    }
                    super.visit(function);
                }
                @Override public void visit(TrimFunction trim) {
                    if (trim.getExpression() != null) trim.getExpression().accept(this);
                    if (trim.getFromExpression() != null) trim.getFromExpression().accept(this);
                }
                @Override public void visit(TranscodingFunction transcoding) {
                    if (transcoding.getExpression() != null) transcoding.getExpression().accept(this);
                }
                @Override public void visit(AnyComparisonExpression anyComparison) {
                    if (anyComparison.getSelect() != null) {
                        inspectSelect(anyComparison.getSelect());
                    }
                }
                @Override public void visit(AnalyticExpression analytic) {
                    checkDangerousFunctionName(analytic.getName(), analytic.getName());
                    visitExpr(analytic.getExpression());
                    visitExpr(analytic.getDefaultValue());
                    visitExpr(analytic.getOffset());
                    if (analytic.getPartitionExpressionList() != null) {
                        analytic.getPartitionExpressionList().accept(this);
                    }
                    inspectOrderBy(analytic.getOrderByElements());
                    inspectOrderBy(analytic.getFuncOrderBy());
                    visitExpr(analytic.getFilterExpression());
                    if (analytic.getKeep() != null) {
                        analytic.getKeep().accept(this);
                    }
                    inspectWindowDefinition(analytic.getWindowDefinition());
                }
                @Override public void visit(JsonFunction jsonFunction) {
                    if (jsonFunction.getKeyValuePairs() != null) {
                        for (JsonKeyValuePair kv : jsonFunction.getKeyValuePairs()) {
                            if (kv != null && kv.getValue() instanceof Expression valExpr) {
                                valExpr.accept(this);
                            }
                        }
                    }
                    super.visit(jsonFunction);
                }
                @Override public void visit(JsonAggregateFunction jsonAgg) {
                    if (jsonAgg.getValue() instanceof Expression valExpr) {
                        valExpr.accept(this);
                    }
                    inspectOrderBy(jsonAgg.getExpressionOrderByElements());
                    inspectOrderBy(jsonAgg.getOrderByElements());
                    if (jsonAgg.getPartitionExpressionList() != null) {
                        jsonAgg.getPartitionExpressionList().accept(this);
                    }
                    super.visit(jsonAgg);
                }
                @Override public void visit(ParenthesedSelect select) {
                    inspectSelect(select);
                }
                @Override public void visit(Select select) {
                    inspectSelect(select);
                }
            };
            this.exprVisitor.setSelectVisitor(this.selectVisitor);

            this.fromItemVisitor = new FromItemVisitorAdapter() {
                @Override public void visit(Table table) {
                    inspectPivotAndUnPivot(table);
                }
                @Override public void visit(ParenthesedSelect parenthesedSelect) {
                    inspectSelect(parenthesedSelect);
                    inspectPivotAndUnPivot(parenthesedSelect);
                }
                @Override public void visit(LateralSubSelect lateralSubSelect) {
                    inspectSelect(lateralSubSelect);
                    inspectPivotAndUnPivot(lateralSubSelect);
                }
                @Override public void visit(TableFunction tableFunction) {
                    checkDangerousFunction(tableFunction);
                    if (tableFunction.getFunction() != null) {
                        tableFunction.getFunction().accept(exprVisitor);
                    } else {
                        tableFunction.accept(exprVisitor);
                    }
                    inspectPivotAndUnPivot(tableFunction);
                }
                @Override public void visit(ParenthesedFromItem parenthesedFromItem) {
                    if (parenthesedFromItem.getFromItem() != null) {
                        parenthesedFromItem.getFromItem().accept(this);
                    }
                    if (parenthesedFromItem.getJoins() != null) {
                        for (Join join : parenthesedFromItem.getJoins()) {
                            inspectJoin(join);
                        }
                    }
                    inspectPivotAndUnPivot(parenthesedFromItem);
                }
            };
        }

        void inspectSelect(Select select) {
            if (select == null) return;
            if (select.getForClause() != null) {
                throw new IllegalArgumentException("禁止使用锁定子句 (FOR UPDATE/SHARE)");
            }
            if (select.getWithItemsList() != null) {
                for (WithItem withItem : select.getWithItemsList()) {
                    inspectSelect(withItem);
                }
            }
            select.accept(selectVisitor);
            inspectOrderBy(select.getOrderByElements());
            inspectLimit(select.getLimit());
            inspectLimit(select.getLimitBy());
            if (select.getOffset() != null) {
                visitExpr(select.getOffset().getOffset());
            }
            if (select.getFetch() != null) {
                visitExpr(select.getFetch().getExpression());
            }
        }

        private void inspectPlainSelect(PlainSelect ps) {
            if (ps.getIntoTables() != null && !ps.getIntoTables().isEmpty()) {
                throw new IllegalArgumentException("禁止 SELECT INTO 写入语法");
            }
            if (ps.getIntoTempTable() != null) {
                throw new IllegalArgumentException("禁止 SELECT INTO 临时表语法");
            }
            if (ps.getForUpdateTable() != null || ps.getForMode() != null || ps.getForClause() != null) {
                throw new IllegalArgumentException("禁止使用锁定子句 (FOR UPDATE/SHARE)");
            }
            if (ps.getDistinct() != null && ps.getDistinct().getOnSelectItems() != null) {
                inspectSelectItems(ps.getDistinct().getOnSelectItems());
            }
            if (ps.getTop() != null) {
                visitExpr(ps.getTop().getExpression());
            }
            inspectSelectItems(ps.getSelectItems());
            if (ps.getFromItem() != null) {
                ps.getFromItem().accept(fromItemVisitor);
            }
            if (ps.getJoins() != null) {
                for (Join join : ps.getJoins()) {
                    inspectJoin(join);
                }
            }
            if (ps.getLateralViews() != null) {
                for (LateralView lv : ps.getLateralViews()) {
                    if (lv != null && lv.getGeneratorFunction() != null) {
                        lv.getGeneratorFunction().accept(exprVisitor);
                    }
                }
            }
            visitExpr(ps.getWhere());
            GroupByElement groupBy = ps.getGroupBy();
            if (groupBy != null) {
                if (groupBy.getGroupByExpressionList() != null) {
                    groupBy.getGroupByExpressionList().accept(exprVisitor);
                }
                if (groupBy.getGroupingSets() != null) {
                    for (ExpressionList<?> set : groupBy.getGroupingSets()) {
                        if (set != null) set.accept(exprVisitor);
                    }
                }
            }
            visitExpr(ps.getHaving());
            visitExpr(ps.getQualify());
            if (ps.getWindowDefinitions() != null) {
                for (WindowDefinition wd : ps.getWindowDefinitions()) {
                    inspectWindowDefinition(wd);
                }
            }
            if (ps.getOracleHierarchical() != null) {
                visitExpr(ps.getOracleHierarchical().getStartExpression());
                visitExpr(ps.getOracleHierarchical().getConnectExpression());
            }
        }

        private void inspectSelectItems(List<SelectItem<?>> items) {
            if (items == null) return;
            for (SelectItem<?> item : items) {
                if (item != null && item.getExpression() != null) {
                    item.getExpression().accept(exprVisitor);
                }
            }
        }

        private void inspectLimit(Limit limit) {
            if (limit == null) return;
            visitExpr(limit.getRowCount());
            visitExpr(limit.getOffset());
            if (limit.getByExpressions() != null) {
                limit.getByExpressions().accept(exprVisitor);
            }
        }

        private void inspectWindowDefinition(WindowDefinition wd) {
            if (wd == null) return;
            if (wd.getPartitionExpressionList() != null) {
                wd.getPartitionExpressionList().accept(exprVisitor);
            }
            inspectOrderBy(wd.getOrderByElements());
            WindowElement we = wd.getWindowElement();
            if (we != null) {
                if (we.getOffset() != null) {
                    visitExpr(we.getOffset().getExpression());
                }
                if (we.getRange() != null) {
                    if (we.getRange().getStart() != null) visitExpr(we.getRange().getStart().getExpression());
                    if (we.getRange().getEnd() != null) visitExpr(we.getRange().getEnd().getExpression());
                }
            }
        }

        private void inspectPivotAndUnPivot(FromItem fromItem) {
            if (fromItem == null) return;
            Pivot pivot = fromItem.getPivot();
            if (pivot != null) {
                if (pivot.getFunctionItems() != null) {
                    for (SelectItem<Function> fnItem : pivot.getFunctionItems()) {
                        if (fnItem != null && fnItem.getExpression() != null) {
                            fnItem.getExpression().accept(exprVisitor);
                        }
                    }
                }
                if (pivot.getSingleInItems() != null) {
                    inspectSelectItems(pivot.getSingleInItems());
                }
                if (pivot.getMultiInItems() != null) {
                    for (SelectItem<ExpressionList> multiItem : pivot.getMultiInItems()) {
                        if (multiItem != null && multiItem.getExpression() != null) {
                            multiItem.getExpression().accept(exprVisitor);
                        }
                    }
                }
                if (pivot.getForColumns() != null) {
                    pivot.getForColumns().accept(exprVisitor);
                }
            }
            UnPivot unPivot = fromItem.getUnPivot();
            if (unPivot != null && unPivot.getUnPivotInClause() != null) {
                inspectSelectItems(unPivot.getUnPivotInClause());
            }
        }

        private void inspectSetOperationList(SetOperationList setOpList) {
            if (setOpList.getSelects() != null) {
                for (Select child : setOpList.getSelects()) {
                    inspectSelect(child);
                }
            }
        }

        private void inspectParenthesedSelect(ParenthesedSelect ps) {
            if (ps.getSelect() == null) {
                throw new IllegalArgumentException("无效的子查询或 CTE 节点");
            }
            inspectSelect(ps.getSelect());
        }

        private void inspectJoin(Join join) {
            if (join == null) return;
            if (join.getRightItem() != null) {
                join.getRightItem().accept(fromItemVisitor);
            }
            if (join.getOnExpressions() != null) {
                for (Expression onExpr : join.getOnExpressions()) {
                    visitExpr(onExpr);
                }
            }
        }

        private void inspectOrderBy(List<OrderByElement> orderByElements) {
            if (orderByElements == null) return;
            for (OrderByElement elem : orderByElements) {
                if (elem != null) {
                    visitExpr(elem.getExpression());
                }
            }
        }

        private void visitExpr(Expression expr) {
            if (expr != null) {
                expr.accept(exprVisitor);
            }
        }
    }
}
