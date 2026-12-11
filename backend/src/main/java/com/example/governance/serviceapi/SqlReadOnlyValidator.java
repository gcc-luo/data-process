package com.example.governance.serviceapi;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.DateValue;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JdbcNamedParameter;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.Parenthesis;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TimestampValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.NotEqualsTo;
import net.sf.jsqlparser.expression.operators.relational.OldOracleJoinBinaryExpression;
import net.sf.jsqlparser.expression.operators.relational.SupportsOldOracleJoinSyntax;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;

/**
 * Positive-whitelist SQL validator backed by JSqlParser 4.9.
 * Rejects any AST node, attribute, join type, function, subquery, CTE, or unapproved table/column.
 */
public final class SqlReadOnlyValidator {
    public static final int MAX_SQL_BYTES = 64 * 1024;
    public static final int MAX_AST_NODES = 2000;
    public static final int MAX_JOINS = 8;
    public static final int MAX_PARAMETERS = 100;

    public record AllowedTable(
            ServiceQueryCompiler.Engine engine,
            String catalog,
            String schema,
            String table,
            Set<String> fields) {}

    public record ValidatedSql(
            String baseSql,
            List<String> parameterNames,
            List<String> outputColumns) {}

    public record CompiledQuery(
            String pageSql,
            List<Object> pageValues,
            List<String> columns) {}

    private SqlReadOnlyValidator() {}

    public static ValidatedSql validate(
            String sql,
            ServiceQueryCompiler.Engine engine,
            String defaultNamespace,
            List<AllowedTable> allowedTables,
            Set<String> declaredParameters) {
        if (sql == null || sql.isBlank() || engine == null || allowedTables == null || allowedTables.isEmpty()) {
            throw reject("SQL 或允许对象不能为空");
        }
        if (sql.getBytes(StandardCharsets.UTF_8).length > MAX_SQL_BYTES) {
            throw reject("SQL 长度超出 64 KiB 限制");
        }
        Set<String> allowedParams = declaredParameters == null ? Set.of() : declaredParameters;
        if (allowedParams.contains("page") || allowedParams.contains("size") || allowedParams.size() > MAX_PARAMETERS) {
            throw reject("参数声明无效");
        }
        for (AllowedTable table : allowedTables) {
            if (table == null || table.engine() != engine || table.table() == null || table.table().isBlank()
                    || table.fields() == null || table.fields().isEmpty()) {
                throw reject("允许对象配置无效");
            }
        }

        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException ex) {
            throw reject("SQL 语法解析失败");
        }
        if (statements == null || statements.size() != 1) {
            throw reject("仅允许单条只读 SELECT 语句");
        }
        Statement statement = statements.get(0);
        if (!(statement instanceof PlainSelect plain)) {
            throw reject("仅允许简单 SELECT 查询");
        }

        NodeBudget budget = new NodeBudget(MAX_AST_NODES);
        budget.consume();
        rejectUnsupportedSelectClauses(plain);

        Map<String, AllowedTable> tablesInScope = new LinkedHashMap<>();
        List<AllowedTable> orderedTables = new ArrayList<>();

        if (!(plain.getFromItem() instanceof Table fromTable)) {
            throw reject("FROM 子句只允许已登记的物理表或视图");
        }
        budget.consume();
        AllowedTable rootResolved = resolveTable(fromTable, engine, defaultNamespace, allowedTables);
        registerTableScope(fromTable, rootResolved, engine, tablesInScope, orderedTables);

        List<String> paramOrder = new ArrayList<>();
        List<Join> joins = plain.getJoins();
        if (joins != null) {
            if (joins.size() > MAX_JOINS) {
                throw reject("JOIN 数量超出限制");
            }
            for (Join join : joins) {
                budget.consume();
                validateJoin(join);
                if (!(join.getFromItem() instanceof Table joinTable)) {
                    throw reject("JOIN 目标只允许已登记的物理表或视图");
                }
                budget.consume();
                AllowedTable joinedResolved = resolveTable(joinTable, engine, defaultNamespace, allowedTables);
                registerTableScope(joinTable, joinedResolved, engine, tablesInScope, orderedTables);
                for (Expression onExpr : join.getOnExpressions()) {
                    Expression rewritten = rewriteAndValidateExpression(
                            onExpr, engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget);
                    if (rewritten != onExpr) {
                        join.setOnExpressions(List.of(rewritten));
                    }
                }
            }
        }

        List<SelectItem<?>> selectItems = plain.getSelectItems();
        if (selectItems == null || selectItems.isEmpty() || selectItems.size() > 100) {
            throw reject("SELECT 输出列无效");
        }
        List<String> outputColumns = new ArrayList<>();
        Set<String> seenOutputNames = new HashSet<>();
        for (SelectItem<?> item : selectItems) {
            budget.consume();
            if (item == null || !(item.getExpression() instanceof Column col)) {
                throw reject("SELECT 仅允许明确列引用，不允许 *、函数或表达式");
            }
            budget.consume();
            String resolvedCol = resolveColumn(col, engine, tablesInScope, orderedTables);
            String outName = resolvedCol;
            Alias alias = item.getAlias();
            if (alias != null) {
                if (alias.getName() == null) throw reject("列别名无效");
                String cleanAlias = unquoteIdentifier(alias.getName(), engine);
                if (!cleanAlias.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")) {
                    throw reject("列别名格式无效");
                }
                outName = cleanAlias;
            }
            if (!seenOutputNames.add(outName.toLowerCase(Locale.ROOT))) {
                throw reject("输出列名重复，请使用别名区分");
            }
            outputColumns.add(outName);
        }

        if (plain.getWhere() != null) {
            plain.setWhere(rewriteAndValidateExpression(
                    plain.getWhere(), engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget));
        }

        List<OrderByElement> orderBy = plain.getOrderByElements();
        if (orderBy != null) {
            if (orderBy.size() > 100) throw reject("ORDER BY 列数量超出限制");
            for (OrderByElement elem : orderBy) {
                budget.consume();
                if (elem == null || elem.isMysqlWithRollup() || elem.getNullOrdering() != null
                        || !(elem.getExpression() instanceof Column col)) {
                    throw reject("ORDER BY 仅允许明确列引用和 ASC/DESC");
                }
                budget.consume();
                resolveColumn(col, engine, tablesInScope, orderedTables);
            }
        }

        if (paramOrder.size() > MAX_PARAMETERS) {
            throw reject("SQL 参数数量超出限制");
        }
        return new ValidatedSql(plain.toString(), List.copyOf(paramOrder), List.copyOf(outputColumns));
    }

    public static CompiledQuery compilePaged(
            ValidatedSql validated,
            ServiceQueryCompiler.Engine engine,
            ServiceInput.Parsed request) {
        if (validated == null || engine == null || request == null || request.values() == null
                || request.page() < 1 || request.size() < 1 || request.size() > 1000) {
            throw reject("分页参数无效");
        }
        long offset = Math.multiplyExact((long) request.page() - 1, request.size());
        if (offset > 100000) throw reject("分页偏移量超出上限");

        List<Object> values = new ArrayList<>(validated.parameterNames().size() + 2);
        for (String paramName : validated.parameterNames()) {
            if (!request.values().containsKey(paramName)) {
                throw reject("缺少 SQL 参数: " + paramName);
            }
            values.add(request.values().get(paramName));
        }
        String base = validated.baseSql();
        String paged;
        switch (engine) {
            case MYSQL, POSTGRESQL, DAMENG, KINGBASE -> {
                paged = base + " LIMIT ? OFFSET ?";
                values.add(request.size());
                values.add(offset);
            }
            case SQLSERVER -> {
                boolean hasOrder = base.toUpperCase(Locale.ROOT).contains(" ORDER BY ");
                paged = base + (hasOrder ? "" : " ORDER BY (SELECT NULL)") + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY";
                values.add(offset);
                values.add(request.size());
            }
            case ORACLE -> {
                int suffix = 0;
                String alias;
                do {
                    alias = "__svc_page_" + suffix++;
                } while (containsIgnoreCase(validated.outputColumns(), alias));
                String quotedAlias = "\"" + alias + "\"";
                paged = "SELECT * FROM (SELECT service_inner_.*, ROWNUM " + quotedAlias + " FROM (" + base
                        + ") service_inner_ WHERE ROWNUM <= ?) WHERE " + quotedAlias + " > ?";
                values.add(Math.addExact(offset, request.size()));
                values.add(offset);
            }
            default -> throw reject("不支持的数据库类型");
        }
        return new CompiledQuery(paged, List.copyOf(values), validated.outputColumns());
    }

    private static boolean containsIgnoreCase(List<String> fields, String value) {
        return fields.stream().anyMatch(value::equalsIgnoreCase);
    }

    private static void rejectUnsupportedSelectClauses(PlainSelect plain) {
        if (nonEmpty(plain.getWithItemsList()) || plain.isOracleSiblings() || plain.getForClause() != null
                || plain.getLimit() != null || plain.getLimitBy() != null || plain.getOffset() != null
                || plain.getFetch() != null || plain.getIsolation() != null
                || plain.isUseBrackets() || nonEmpty(plain.getIntoTables()) || plain.getIntoTempTable() != null
                || nonEmpty(plain.getLateralViews()) || plain.isUsingFinal() || plain.isUsingOnly()
                || plain.isUseWithNoLog() || plain.getOptimizeFor() != null || plain.getTop() != null
                || plain.getSkip() != null || plain.getMySqlHintStraightJoin() || plain.getFirst() != null
                || plain.getDistinct() != null || plain.getHaving() != null || plain.getQualify() != null
                || plain.getGroupBy() != null || plain.getOracleHierarchical() != null || plain.getForMode() != null
                || plain.getForUpdateTable() != null || plain.getOracleHint() != null || plain.getWait() != null
                || plain.getForXmlPath() != null || plain.getKsqlWindow() != null || plain.isEmitChanges()
                || nonEmpty(plain.getWindowDefinitions()) || plain.isSkipLocked()
                || plain.getMySqlSqlCalcFoundRows() || plain.getMySqlSqlCacheFlag() != null || plain.isNoWait()) {
            throw reject("SQL 包含首版不支持的只读子集之外的语法（如 CTE、分页、分组、锁定或 hint）");
        }
    }

    private static void validateJoin(Join join) {
        if (join == null || join.isSimple() || join.isRight() || join.isFull() || join.isCross()
                || join.isNatural() || join.isStraight() || join.isApply() || join.isSemi()
                || join.isGlobal() || join.isWindowJoin() || join.getJoinWindow() != null
                || join.getJoinHint() != null || nonEmpty(join.getUsingColumns())) {
            throw reject("仅允许显式 ON 条件的 INNER JOIN 或 LEFT JOIN");
        }
        if (join.isOuter() && !join.isLeft()) {
            throw reject("仅允许 INNER JOIN 或 LEFT JOIN");
        }
        if (join.getOnExpressions() == null || join.getOnExpressions().size() != 1) {
            throw reject("JOIN 必须包含单个显式 ON 条件");
        }
    }

    private static AllowedTable resolveTable(
            Table table,
            ServiceQueryCompiler.Engine engine,
            String defaultNamespace,
            List<AllowedTable> allowedTables) {
        if ((table.getFullyQualifiedName() != null && table.getFullyQualifiedName().contains("@"))
                || (table.getDBLinkName() != null && !Objects.equals(table.getDBLinkName(), table.getName()))
                || table.getPivot() != null || table.getUnPivot() != null || table.getIndexHint() != null
                || table.getSqlServerHints() != null || table.getSampleClause() != null) {
            throw reject("表引用包含不支持的扩展语法");
        }
        String dbRaw = table.getDatabase() == null ? null : table.getDatabase().getDatabaseName();
        String schemaRaw = table.getSchemaName();
        String nameRaw = table.getName();
        if (nameRaw == null || nameRaw.isBlank()) throw reject("表名无效");

        List<AllowedTable> matches = new ArrayList<>();
        for (AllowedTable candidate : allowedTables) {
            if (!matchesIdentifier(nameRaw, candidate.table(), engine)) continue;
            if (engine == ServiceQueryCompiler.Engine.MYSQL) {
                if (dbRaw != null) continue;
                if (schemaRaw != null) {
                    if (!matchesIdentifier(schemaRaw, candidate.catalog(), engine)) continue;
                } else {
                    if (defaultNamespace == null || !Objects.equals(defaultNamespace, candidate.catalog())) continue;
                }
            } else {
                if (dbRaw != null) {
                    if (candidate.catalog() == null || candidate.catalog().isBlank()
                            || !matchesIdentifier(dbRaw, candidate.catalog(), engine)) continue;
                }
                if (schemaRaw != null) {
                    if (!matchesIdentifier(schemaRaw, candidate.schema(), engine)) continue;
                } else {
                    if (defaultNamespace == null || !Objects.equals(defaultNamespace, candidate.schema())) continue;
                }
            }
            matches.add(candidate);
        }
        if (matches.size() != 1) {
            throw reject("表未登记、跨库或归属不明确: " + table.getFullyQualifiedName());
        }
        return matches.get(0);
    }

    private static void registerTableScope(
            Table table,
            AllowedTable resolved,
            ServiceQueryCompiler.Engine engine,
            Map<String, AllowedTable> tablesInScope,
            List<AllowedTable> orderedTables) {
        orderedTables.add(resolved);
        String key;
        if (table.getAlias() != null && table.getAlias().getName() != null) {
            key = canonicalKey(unquoteIdentifier(table.getAlias().getName(), engine), engine);
        } else {
            key = canonicalKey(unquoteIdentifier(table.getName(), engine), engine);
        }
        if (tablesInScope.putIfAbsent(key, resolved) != null) {
            throw reject("表别名或引用名重复: " + key);
        }
    }

    private static String resolveColumn(
            Column col,
            ServiceQueryCompiler.Engine engine,
            Map<String, AllowedTable> tablesInScope,
            List<AllowedTable> orderedTables) {
        if (col.getArrayConstructor() != null) {
            throw reject("不支持数组下标表达式");
        }
        String colRaw = col.getColumnName();
        if (colRaw == null || colRaw.isBlank()) throw reject("列名无效");

        Table qualifier = col.getTable();
        if (qualifier != null && qualifier.getName() != null && !qualifier.getName().isBlank()) {
            if (qualifier.getDatabase() != null && qualifier.getDatabase().getDatabaseName() != null) {
                throw reject("列限定符不支持三段名称");
            }
            if (qualifier.getSchemaName() != null) {
                // Allow schema.table.col only if matching unambiguous table; reject ambiguous schema refs
                List<AllowedTable> matches = orderedTables.stream()
                        .filter(t -> matchesIdentifier(qualifier.getName(), t.table(), engine)
                                && (engine == ServiceQueryCompiler.Engine.MYSQL
                                ? matchesIdentifier(qualifier.getSchemaName(), t.catalog(), engine)
                                : matchesIdentifier(qualifier.getSchemaName(), t.schema(), engine)))
                        .toList();
                if (matches.size() != 1) throw reject("列限定表不存在或不唯一");
                return findExactField(colRaw, matches.get(0).fields(), engine);
            }
            String key = canonicalKey(unquoteIdentifier(qualifier.getName(), engine), engine);
            AllowedTable target = tablesInScope.get(key);
            if (target == null) {
                throw reject("未知表别名: " + qualifier.getName());
            }
            return findExactField(colRaw, target.fields(), engine);
        }

        String matchedField = null;
        int hitCount = 0;
        for (AllowedTable candidate : orderedTables) {
            String hit = tryFindField(colRaw, candidate.fields(), engine);
            if (hit != null) {
                matchedField = hit;
                hitCount++;
            }
        }
        if (hitCount != 1) {
            throw reject("字段不存在或归属不明确: " + colRaw);
        }
        return matchedField;
    }

    private static Expression rewriteAndValidateExpression(
            Expression expr,
            ServiceQueryCompiler.Engine engine,
            Map<String, AllowedTable> tablesInScope,
            List<AllowedTable> orderedTables,
            Set<String> allowedParams,
            List<String> paramOrder,
            NodeBudget budget) {
        if (expr == null) throw reject("表达式不能为空");
        budget.consume();

        if (expr instanceof Parenthesis p) {
            p.setExpression(rewriteAndValidateExpression(
                    p.getExpression(), engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget));
            return p;
        }
        if (expr instanceof AndExpression and) {
            return validateBinary(and, engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget);
        }
        if (expr instanceof OrExpression or) {
            return validateBinary(or, engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget);
        }
        if (expr instanceof NotExpression not) {
            not.setExpression(rewriteAndValidateExpression(
                    not.getExpression(), engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget));
            return not;
        }
        if (expr instanceof EqualsTo || expr instanceof NotEqualsTo
                || expr instanceof GreaterThan || expr instanceof GreaterThanEquals
                || expr instanceof MinorThan || expr instanceof MinorThanEquals) {
            ComparisonOperator cmp = (ComparisonOperator) expr;
            checkNoOracleJoin(cmp);
            return validateBinary(cmp, engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget);
        }
        if (expr instanceof LikeExpression like) {
            if (like.getLikeKeyWord() != LikeExpression.KeyWord.LIKE || like.isUseBinary()) {
                throw reject("仅允许标准 LIKE 运算符");
            }
            if (like.getEscape() != null && !(like.getEscape() instanceof StringValue)) {
                throw reject("LIKE ESCAPE 仅允许字符串字面量");
            }
            return validateBinary(like, engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget);
        }
        if (expr instanceof IsNullExpression isNull) {
            isNull.setLeftExpression(rewriteAndValidateExpression(
                    isNull.getLeftExpression(), engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget));
            return isNull;
        }
        if (expr instanceof Column col) {
            resolveColumn(col, engine, tablesInScope, orderedTables);
            return col;
        }
        if (expr instanceof JdbcNamedParameter named) {
            if (!":".equals(named.getParameterCharacter())) {
                throw reject("仅允许使用 :name 形式的命名参数");
            }
            String name = named.getName();
            if (name == null || !allowedParams.contains(name)) {
                throw reject("使用了未声明的参数: " + name);
            }
            paramOrder.add(name);
            return new JdbcParameter();
        }
        if (expr instanceof StringValue || expr instanceof LongValue || expr instanceof DoubleValue
                || expr instanceof NullValue || expr instanceof DateValue || expr instanceof TimestampValue) {
            return expr;
        }
        if (expr instanceof SignedExpression signed) {
            if ((signed.getSign() == '+' || signed.getSign() == '-')
                    && (signed.getExpression() instanceof LongValue || signed.getExpression() instanceof DoubleValue)) {
                budget.consume();
                return signed;
            }
            throw reject("仅允许带正负号的数字字面量");
        }
        throw reject("SQL 表达式包含不允许的节点类型: " + expr.getClass().getSimpleName());
    }

    private static Expression validateBinary(
            BinaryExpression bin,
            ServiceQueryCompiler.Engine engine,
            Map<String, AllowedTable> tablesInScope,
            List<AllowedTable> orderedTables,
            Set<String> allowedParams,
            List<String> paramOrder,
            NodeBudget budget) {
        bin.setLeftExpression(rewriteAndValidateExpression(
                bin.getLeftExpression(), engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget));
        bin.setRightExpression(rewriteAndValidateExpression(
                bin.getRightExpression(), engine, tablesInScope, orderedTables, allowedParams, paramOrder, budget));
        return bin;
    }

    private static void checkNoOracleJoin(OldOracleJoinBinaryExpression expr) {
        if (expr.getOldOracleJoinSyntax() != SupportsOldOracleJoinSyntax.NO_ORACLE_JOIN
                || expr.getOraclePriorPosition() != SupportsOldOracleJoinSyntax.NO_ORACLE_PRIOR) {
            throw reject("不允许旧式 Oracle (+) 或 PRIOR 语法");
        }
    }

    private static String findExactField(String rawCol, Set<String> fields, ServiceQueryCompiler.Engine engine) {
        String hit = tryFindField(rawCol, fields, engine);
        if (hit == null) throw reject("字段未在所选对象中登记: " + rawCol);
        return hit;
    }

    private static String tryFindField(String rawCol, Set<String> fields, ServiceQueryCompiler.Engine engine) {
        for (String field : fields) {
            if (matchesIdentifier(rawCol, field, engine)) return field;
        }
        return null;
    }

    private static boolean matchesIdentifier(String raw, String expected, ServiceQueryCompiler.Engine engine) {
        if (raw == null || expected == null) return false;
        boolean quoted = isQuoted(raw, engine);
        String name = unquoteIdentifier(raw, engine);
        if (quoted) return name.equals(expected);
        return switch (engine) {
            case ORACLE, DAMENG -> name.toUpperCase(Locale.ROOT).equals(expected);
            case POSTGRESQL, KINGBASE -> name.toLowerCase(Locale.ROOT).equals(expected);
            case MYSQL -> name.equals(expected);
            case SQLSERVER -> name.equalsIgnoreCase(expected);
        };
    }

    private static String canonicalKey(String name, ServiceQueryCompiler.Engine engine) {
        return switch (engine) {
            case ORACLE, DAMENG -> name.toUpperCase(Locale.ROOT);
            case POSTGRESQL, SQLSERVER, KINGBASE -> name.toLowerCase(Locale.ROOT);
            case MYSQL -> name;
        };
    }

    private static boolean isQuoted(String raw, ServiceQueryCompiler.Engine engine) {
        if (raw.length() < 2) return false;
        return switch (engine) {
            case MYSQL -> raw.startsWith("`") && raw.endsWith("`");
            case SQLSERVER -> (raw.startsWith("[") && raw.endsWith("]")) || (raw.startsWith("\"") && raw.endsWith("\""));
            case POSTGRESQL, ORACLE, DAMENG, KINGBASE -> raw.startsWith("\"") && raw.endsWith("\"");
        };
    }

    private static String unquoteIdentifier(String raw, ServiceQueryCompiler.Engine engine) {
        if (raw == null) return "";
        if (!isQuoted(raw, engine)) return raw;
        String inner = raw.substring(1, raw.length() - 1);
        if (raw.startsWith("`")) return inner.replace("``", "`");
        if (raw.startsWith("[")) return inner.replace("]]", "]");
        return inner.replace("\"\"", "\"");
    }

    private static boolean nonEmpty(List<?> list) {
        return list != null && !list.isEmpty();
    }

    private static IllegalArgumentException reject(String message) {
        return new IllegalArgumentException(message);
    }

    private static final class NodeBudget {
        private int remaining;
        NodeBudget(int max) { this.remaining = max; }
        void consume() {
            if (--remaining < 0) throw reject("SQL 复杂度超出节点上限");
        }
    }
}
