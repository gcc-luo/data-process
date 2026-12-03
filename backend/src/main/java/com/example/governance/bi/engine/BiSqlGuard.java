package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.FromItemVisitorAdapter;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.LateralView;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SelectVisitorAdapter;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.TableFunction;
import net.sf.jsqlparser.statement.select.TableStatement;
import net.sf.jsqlparser.statement.select.Values;
import net.sf.jsqlparser.statement.select.WithItem;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.parser.SqlParser;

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
            "SLEEP", "BENCHMARK", "LOAD_FILE", "PG_SLEEP", "XP_CMDSHELL", "UTL_HTTP",
            "DBMS_PIPE", "SYSTEM", "EXEC", "EVAL", "WAITFOR");
    private static final Set<String> CALC_ALLOWED_FUNCTIONS = Set.of(
            "COALESCE", "NULLIF", "IFNULL", "ROUND", "ABS", "CEIL", "CEILING", "FLOOR", "MOD", "POWER",
            "UPPER", "LOWER", "SUBSTRING", "SUBSTR", "TRIM", "LTRIM", "RTRIM", "CONCAT", "LENGTH", "CHAR_LENGTH",
            "CAST", "SUM", "AVG", "COUNT", "MIN", "MAX");

    public static String validateAndBindSql(String rawSql, BiDialect dialect, List<SqlParam> declaredParams, Map<String, String> paramValues) {
        if (rawSql == null || rawSql.isBlank()) throw new IllegalArgumentException("SQL 语句不能为空");
        String trimmed = rawSql.trim();
        while (trimmed.endsWith(";")) trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("SQL 语句不能为空");

        String bound = bindParameters(trimmed, declaredParams, paramValues);
        assertReadOnlyByJsqlParser(bound);
        assertReadOnlyByCalcite(bound, dialect != null ? dialect : BiDialect.POSTGRESQL);
        return bound;
    }

    private static String bindParameters(String sql, List<SqlParam> declaredParams, Map<String, String> paramValues) {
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
            String literal = toSqlLiteral(def.type(), val, name);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(literal));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String toSqlLiteral(String type, String value, String paramName) {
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
                yield "'" + v + "'";
            }
            default -> "'" + value.replace("'", "''") + "'";
        };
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
            // Allow valid native dialect queries that JSqlParser already verified as read-only SELECT,
            // except reject obvious multi-statement markers.
            if (sql.contains(";")) {
                throw new IllegalArgumentException("禁止多语句 SQL");
            }
        }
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

    private static void checkDangerousFunction(Function function) {
        if (function == null) return;
        String name = function.getName() == null ? "" : function.getName().toUpperCase(Locale.ROOT);
        if (DANGEROUS_FUNCTIONS.contains(name)) {
            throw new IllegalArgumentException("禁止调用危险函数: " + name);
        }
        if (function.getMultipartName() != null) {
            for (String part : function.getMultipartName()) {
                String upperPart = part == null ? "" : part.toUpperCase(Locale.ROOT);
                if (DANGEROUS_FUNCTIONS.contains(upperPart)) {
                    throw new IllegalArgumentException("禁止调用危险函数: " + String.join(".", function.getMultipartName()));
                }
            }
        }
    }

    private static void checkCalcFunction(Function function) {
        if (function == null) return;
        if (function.getMultipartName() != null && function.getMultipartName().size() > 1) {
            throw new IllegalArgumentException("计算字段不支持带命名空间的函数: " + String.join(".", function.getMultipartName()));
        }
        String fn = function.getName() == null ? "" : function.getName().toUpperCase(Locale.ROOT);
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
                    // Safe table reference
                }
                @Override public void visit(ParenthesedSelect parenthesedSelect) {
                    inspectSelect(parenthesedSelect);
                }
                @Override public void visit(LateralSubSelect lateralSubSelect) {
                    inspectSelect(lateralSubSelect);
                }
                @Override public void visit(TableFunction tableFunction) {
                    checkDangerousFunction(tableFunction);
                    if (tableFunction.getFunction() != null) {
                        tableFunction.getFunction().accept(exprVisitor);
                    } else {
                        tableFunction.accept(exprVisitor);
                    }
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
            if (select.getLimit() != null) {
                visitExpr(select.getLimit().getRowCount());
                visitExpr(select.getLimit().getOffset());
            }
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
            if (ps.getSelectItems() != null) {
                for (SelectItem<?> item : ps.getSelectItems()) {
                    if (item != null && item.getExpression() != null) {
                        item.getExpression().accept(exprVisitor);
                    }
                }
            }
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
            if (groupBy != null && groupBy.getGroupByExpressionList() != null) {
                groupBy.getGroupByExpressionList().accept(exprVisitor);
            }
            visitExpr(ps.getHaving());
            visitExpr(ps.getQualify());
            if (ps.getOracleHierarchical() != null) {
                visitExpr(ps.getOracleHierarchical().getStartExpression());
                visitExpr(ps.getOracleHierarchical().getConnectExpression());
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
