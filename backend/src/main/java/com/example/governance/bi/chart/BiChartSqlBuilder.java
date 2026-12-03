package com.example.governance.bi.chart;

import com.example.governance.bi.chart.BiChartModels.ChartDataColumn;
import com.example.governance.bi.chart.BiChartModels.ChartQueryConfig;
import com.example.governance.bi.chart.BiChartModels.DimensionField;
import com.example.governance.bi.chart.BiChartModels.DrillStep;
import com.example.governance.bi.chart.BiChartModels.FilterCondition;
import com.example.governance.bi.chart.BiChartModels.MeasureField;
import com.example.governance.bi.chart.BiChartModels.SortRule;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewColumn;
import com.example.governance.bi.engine.BiDatasetSqlBuilder;
import com.example.governance.bi.engine.BiDialect;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Compiles dataset definitions and chart query configs into safe, dialect-aware SQL. */
public final class BiChartSqlBuilder {
    private BiChartSqlBuilder() {}

    private static final int DEFAULT_CHART_LIMIT = 1000;
    private static final int MAX_CHART_LIMIT = 5000;
    private static final int DEFAULT_FIELD_VALUES_LIMIT = 200;
    private static final int MAX_FIELD_VALUES_LIMIT = 200;
    private static final int DIALECT_WRAP_LIMIT_CAP = 1000;
    private static final Pattern NUMBER_PATTERN = Pattern.compile("-?\\d+(\\.\\d+)?");
    private static final Pattern TIME_PATTERN = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}([ T]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,6})?)?)?$");

    public record CompiledChartQuery(
            String sql,
            List<ChartDataColumn> columns,
            Set<Long> sourceIds,
            String mode,
            List<BiDatasetSqlBuilder.CompiledSqlNode> sqlNodes,
            int drillDepth,
            String activeDrillField) {}

    private record DrillResolution(
            List<DimensionField> dimensions,
            List<FilterCondition> drillFilters,
            int drillDepth,
            String activeDrillField) {}

    public static CompiledChartQuery build(
            DatasetDetail dataset,
            ChartQueryConfig queryConfig,
            Map<String, String> sqlParamValues,
            List<FilterCondition> extraFilters,
            List<DrillStep> drillPath,
            Map<Long, BiDialect> sourceDialects,
            boolean federated) {
        if (dataset == null) {
            throw new IllegalArgumentException("数据集不能为空");
        }
        if (queryConfig == null) {
            throw new IllegalArgumentException("图表查询配置不能为空");
        }

        BiDatasetSqlBuilder.CompiledQuery datasetCompiled = BiDatasetSqlBuilder.build(
                dataset.union(),
                dataset.sqlParams(),
                dataset.fields(),
                sqlParamValues,
                sourceDialects,
                federated);
        BiDialect outerDialect = federated
                ? BiDialect.CALCITE
                : resolveDialect(sourceDialects, dataset.union().sourceId());
        Map<String, DatasetField> whitelist = buildWhitelist(dataset.fields(), datasetCompiled.columns());

        DrillResolution drill = resolveDrillDown(
                queryConfig.dimensions(), queryConfig.drillFields(), drillPath, whitelist);

        List<DimensionField> dimensions = drill.dimensions();
        List<DimensionField> seriesFields = queryConfig.seriesFields();
        List<MeasureField> measures = queryConfig.measures();
        if (dimensions.isEmpty() && seriesFields.isEmpty() && measures.isEmpty()) {
            throw new IllegalArgumentException("请至少配置一个维度或指标字段");
        }

        boolean rawMode = Boolean.TRUE.equals(queryConfig.rawMode()) || measures.isEmpty();

        List<String> selectExprs = new ArrayList<>();
        List<String> groupByExprs = new ArrayList<>();
        List<ChartDataColumn> columns = new ArrayList<>();
        Set<String> usedAliases = new LinkedHashSet<>();
        Map<String, String> aliasToColAlias = new LinkedHashMap<>();
        Map<String, String> fieldToColAlias = new LinkedHashMap<>();

        appendDimensionSelects(dimensions, "DIMENSION", rawMode, outerDialect, whitelist,
                selectExprs, groupByExprs, columns, usedAliases, aliasToColAlias, fieldToColAlias);
        appendDimensionSelects(seriesFields, "SERIES", rawMode, outerDialect, whitelist,
                selectExprs, groupByExprs, columns, usedAliases, aliasToColAlias, fieldToColAlias);
        appendMeasureSelects(measures, rawMode, outerDialect, whitelist,
                selectExprs, columns, usedAliases, aliasToColAlias, fieldToColAlias);

        List<String> whereClauses = new ArrayList<>();
        appendFilters(queryConfig.filters(), outerDialect, whitelist, whereClauses);
        appendFilters(extraFilters, outerDialect, whitelist, whereClauses);
        appendFilters(drill.drillFilters(), outerDialect, whitelist, whereClauses);

        List<String> orderByClauses = compileSorts(
                queryConfig.sorts(), rawMode, outerDialect, whitelist, aliasToColAlias, fieldToColAlias);

        StringBuilder sql = new StringBuilder();
        sql.append("SELECT ").append(String.join(", ", selectExprs))
                .append(" FROM (").append(datasetCompiled.sql()).append(") _bi_ds");
        if (!whereClauses.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", whereClauses));
        }
        if (!rawMode && !groupByExprs.isEmpty()) {
            sql.append(" GROUP BY ").append(String.join(", ", groupByExprs));
        }
        if (!orderByClauses.isEmpty()) {
            sql.append(" ORDER BY ").append(String.join(", ", orderByClauses));
        }

        int limit = clampChartLimit(queryConfig.limit());
        String wrappedSql = wrapChartLimit(outerDialect, sql.toString(), limit);

        return new CompiledChartQuery(
                wrappedSql,
                List.copyOf(columns),
                datasetCompiled.sourceIds(),
                datasetCompiled.mode(),
                datasetCompiled.sqlNodes(),
                drill.drillDepth(),
                drill.activeDrillField());
    }

    public static CompiledChartQuery buildFieldValuesQuery(
            DatasetDetail dataset,
            String field,
            String keyword,
            Map<String, String> sqlParamValues,
            Integer limit,
            Map<Long, BiDialect> sourceDialects,
            boolean federated) {
        if (dataset == null) {
            throw new IllegalArgumentException("数据集不能为空");
        }
        BiDatasetSqlBuilder.CompiledQuery datasetCompiled = BiDatasetSqlBuilder.build(
                dataset.union(),
                dataset.sqlParams(),
                dataset.fields(),
                sqlParamValues,
                sourceDialects,
                federated);
        BiDialect outerDialect = federated
                ? BiDialect.CALCITE
                : resolveDialect(sourceDialects, dataset.union().sourceId());
        Map<String, DatasetField> whitelist = buildWhitelist(dataset.fields(), datasetCompiled.columns());
        DatasetField df = requireWhitelistedField(whitelist, field);
        String canonicalField = field.trim();

        String quotedCol = outerDialect.quote(canonicalField);
        String colRef = "_bi_ds." + quotedCol;
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT DISTINCT ").append(colRef).append(" AS ").append(quotedCol)
                .append(" FROM (").append(datasetCompiled.sql()).append(") _bi_ds")
                .append(" WHERE ").append(colRef).append(" IS NOT NULL");
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND ").append(buildLikePredicate(outerDialect, colRef, df.dataType(), keyword.trim(), canonicalField));
        }
        sql.append(" ORDER BY ").append(quotedCol).append(" ASC");

        int safeLimit = clampFieldValuesLimit(limit);
        String wrappedSql = outerDialect.wrapLimit(sql.toString(), safeLimit);
        List<ChartDataColumn> columns = List.of(
                new ChartDataColumn(canonicalField, canonicalField, df.dataType(), "DIMENSION"));

        return new CompiledChartQuery(
                wrappedSql,
                columns,
                datasetCompiled.sourceIds(),
                datasetCompiled.mode(),
                datasetCompiled.sqlNodes(),
                0,
                null);
    }

    public static String buildFieldValuesSql(
            DatasetDetail dataset,
            String field,
            String keyword,
            Map<String, String> sqlParamValues,
            Integer limit,
            Map<Long, BiDialect> sourceDialects,
            boolean federated) {
        return buildFieldValuesQuery(dataset, field, keyword, sqlParamValues, limit, sourceDialects, federated).sql();
    }

    private static BiDialect resolveDialect(Map<Long, BiDialect> sourceDialects, Long sourceId) {
        if (sourceDialects == null || sourceId == null) {
            return BiDialect.POSTGRESQL;
        }
        return sourceDialects.getOrDefault(sourceId, BiDialect.POSTGRESQL);
    }

    private static Map<String, DatasetField> buildWhitelist(List<DatasetField> fields, List<PreviewColumn> columns) {
        Map<String, DatasetField> checkedByDisplay = new LinkedHashMap<>();
        if (fields != null) {
            for (DatasetField f : fields) {
                if (f == null || !f.checked()) continue;
                String display = (f.displayName() == null || f.displayName().isBlank())
                        ? f.originName()
                        : f.displayName().trim();
                if (display != null && !display.isBlank()) {
                    checkedByDisplay.put(display, f);
                }
            }
        }
        Map<String, DatasetField> whitelist = new LinkedHashMap<>();
        for (PreviewColumn col : columns) {
            DatasetField matched = checkedByDisplay.get(col.displayName());
            if (matched == null) {
                matched = new DatasetField(
                        null, null, col.name(), col.displayName(), col.dataType(), col.fieldGroup(),
                        false, null, true, whitelist.size());
            }
            whitelist.put(col.displayName(), matched);
        }
        return whitelist;
    }

    private static DatasetField requireWhitelistedField(Map<String, DatasetField> whitelist, String fieldName) {
        if (fieldName == null || fieldName.isBlank()) {
            throw new IllegalArgumentException("字段不存在或未启用: " + fieldName);
        }
        DatasetField found = whitelist.get(fieldName.trim());
        if (found == null) {
            throw new IllegalArgumentException("字段不存在或未启用: " + fieldName);
        }
        return found;
    }

    private static DrillResolution resolveDrillDown(
            List<DimensionField> configuredDims,
            List<String> drillFields,
            List<DrillStep> drillPath,
            Map<String, DatasetField> whitelist) {
        List<String> validDrillFields = new ArrayList<>();
        if (drillFields != null) {
            for (String df : drillFields) {
                requireWhitelistedField(whitelist, df);
                validDrillFields.add(df.trim());
            }
        }

        List<DimensionField> effectiveDims = new ArrayList<>(configuredDims);
        List<FilterCondition> drillFilters = new ArrayList<>();

        if (drillPath == null || drillPath.isEmpty()) {
            String activeField = validDrillFields.isEmpty() ? null : validDrillFields.get(0);
            return new DrillResolution(effectiveDims, drillFilters, 0, activeField);
        }

        if (validDrillFields.isEmpty()) {
            throw new IllegalArgumentException("当前图表未配置下钻维度");
        }
        if (drillPath.size() > validDrillFields.size()) {
            throw new IllegalArgumentException("下钻层级超出配置范围");
        }

        for (int i = 0; i < drillPath.size(); i++) {
            DrillStep step = drillPath.get(i);
            if (step == null) {
                throw new IllegalArgumentException("下钻步骤不能为空");
            }
            requireWhitelistedField(whitelist, step.field());
            String expectedField = validDrillFields.get(i);
            if (!expectedField.equals(step.field())) {
                throw new IllegalArgumentException("下钻字段与配置顺序不匹配: " + step.field());
            }
            if (step.value() == null) {
                throw new IllegalArgumentException("下钻条件值不能为空: " + step.field());
            }
            drillFilters.add(new FilterCondition(step.field(), "EQ", List.of(step.value())));
        }

        int drillDepth = Math.min(drillPath.size(), validDrillFields.size() - 1);
        String activeDrillField = validDrillFields.get(drillDepth);
        if (validDrillFields.size() > 1) {
            DimensionField replacement = new DimensionField(activeDrillField, activeDrillField, "RAW");
            if (effectiveDims.isEmpty()) {
                effectiveDims.add(replacement);
            } else {
                effectiveDims.set(0, replacement);
            }
        }
        return new DrillResolution(effectiveDims, drillFilters, drillDepth, activeDrillField);
    }

    private static void appendDimensionSelects(
            List<DimensionField> dims,
            String role,
            boolean rawMode,
            BiDialect dialect,
            Map<String, DatasetField> whitelist,
            List<String> selectExprs,
            List<String> groupByExprs,
            List<ChartDataColumn> columns,
            Set<String> usedAliases,
            Map<String, String> aliasToColAlias,
            Map<String, String> fieldToColAlias) {
        for (DimensionField dim : dims) {
            if (dim == null) {
                throw new IllegalArgumentException("维度配置不能为空");
            }
            DatasetField df = requireWhitelistedField(whitelist, dim.field());
            String granularity = dim.dateGranularity();
            if (!BiChartModels.DATE_GRANULARITIES.contains(granularity)) {
                throw new IllegalArgumentException("不支持的日期粒度: " + granularity);
            }
            String expr = formatDimensionExpr(dialect, dim.field(), df.dataType(), granularity);
            String label = (dim.alias() == null || dim.alias().isBlank()) ? dim.field() : dim.alias();
            String colAlias = uniqueAlias(label, usedAliases);
            String colType = "RAW".equals(granularity) ? df.dataType() : "TEXT";

            selectExprs.add(expr + " AS " + dialect.quote(colAlias));
            if (!rawMode) {
                groupByExprs.add(expr);
            }
            columns.add(new ChartDataColumn(colAlias, label, colType, role));
            aliasToColAlias.putIfAbsent(colAlias, colAlias);
            aliasToColAlias.putIfAbsent(label, colAlias);
            fieldToColAlias.putIfAbsent(dim.field(), colAlias);
        }
    }

    private static void appendMeasureSelects(
            List<MeasureField> measures,
            boolean rawMode,
            BiDialect dialect,
            Map<String, DatasetField> whitelist,
            List<String> selectExprs,
            List<ChartDataColumn> columns,
            Set<String> usedAliases,
            Map<String, String> aliasToColAlias,
            Map<String, String> fieldToColAlias) {
        for (MeasureField m : measures) {
            if (m == null) {
                throw new IllegalArgumentException("指标配置不能为空");
            }
            DatasetField df = requireWhitelistedField(whitelist, m.field());
            String agg = m.resolveAggregation(df.dataType());
            if (!BiChartModels.AGGREGATIONS.contains(agg)) {
                throw new IllegalArgumentException("不支持的聚合方式: " + agg);
            }
            String expr;
            String colType;
            if (rawMode) {
                if ("COUNT_DISTINCT".equals(m.aggregation())) {
                    throw new IllegalArgumentException("明细模式不支持去重计数聚合");
                }
                expr = colRef(dialect, m.field());
                colType = df.dataType();
            } else {
                expr = formatMeasureExpr(dialect, m.field(), agg);
                colType = ("COUNT".equals(agg) || "COUNT_DISTINCT".equals(agg)
                        || "SUM".equals(agg) || "AVG".equals(agg))
                        ? "NUMBER"
                        : df.dataType();
            }
            String label = (m.alias() == null || m.alias().isBlank()) ? m.field() : m.alias();
            String colAlias = uniqueAlias(label, usedAliases);

            selectExprs.add(expr + " AS " + dialect.quote(colAlias));
            columns.add(new ChartDataColumn(colAlias, label, colType, "MEASURE"));
            aliasToColAlias.putIfAbsent(colAlias, colAlias);
            aliasToColAlias.putIfAbsent(label, colAlias);
            fieldToColAlias.putIfAbsent(m.field(), colAlias);
        }
    }

    private static String formatDimensionExpr(BiDialect dialect, String fieldName, String dataType, String granularity) {
        String col = colRef(dialect, fieldName);
        int len = switch (granularity) {
            case "YEAR" -> 4;
            case "MONTH" -> 7;
            case "DAY" -> 10;
            default -> 0;
        };
        if (len == 0) {
            return col;
        }
        return switch (dialect) {
            case MYSQL -> "LEFT(CAST(" + col + " AS CHAR(32)), " + len + ")";
            case ORACLE -> "TIME".equalsIgnoreCase(dataType)
                    ? "SUBSTR(TO_CHAR(" + col + ", 'YYYY-MM-DD HH24:MI:SS'), 1, " + len + ")"
                    : "SUBSTR(CAST(" + col + " AS VARCHAR2(32)), 1, " + len + ")";
            default -> "SUBSTRING(CAST(" + col + " AS VARCHAR(32)), 1, " + len + ")";
        };
    }

    private static String formatMeasureExpr(BiDialect dialect, String fieldName, String aggregation) {
        String col = colRef(dialect, fieldName);
        return switch (aggregation) {
            case "SUM" -> "SUM(" + col + ")";
            case "AVG" -> "AVG(" + col + ")";
            case "COUNT" -> "COUNT(" + col + ")";
            case "COUNT_DISTINCT" -> "COUNT(DISTINCT " + col + ")";
            case "MIN" -> "MIN(" + col + ")";
            case "MAX" -> "MAX(" + col + ")";
            default -> throw new IllegalArgumentException("不支持的聚合方式: " + aggregation);
        };
    }

    private static void appendFilters(
            List<FilterCondition> filters,
            BiDialect dialect,
            Map<String, DatasetField> whitelist,
            List<String> out) {
        if (filters == null) return;
        for (FilterCondition filter : filters) {
            if (filter == null) continue;
            out.add(compileFilter(dialect, whitelist, filter));
        }
    }

    private static String compileFilter(
            BiDialect dialect,
            Map<String, DatasetField> whitelist,
            FilterCondition filter) {
        DatasetField df = requireWhitelistedField(whitelist, filter.field());
        String op = filter.operator();
        if (op == null || !BiChartModels.FILTER_OPS.contains(op)) {
            throw new IllegalArgumentException("不支持的过滤操作符: " + filter.operator());
        }
        String col = colRef(dialect, filter.field());
        List<String> values = filter.values();

        return switch (op) {
            case "IS_NULL" -> col + " IS NULL";
            case "IS_NOT_NULL" -> col + " IS NOT NULL";
            case "EQ", "NE", "GT", "GTE", "LT", "LTE" -> {
                if (values.isEmpty() || values.get(0) == null) {
                    throw new IllegalArgumentException("过滤条件缺少比较值: " + filter.field());
                }
                String sqlOp = switch (op) {
                    case "EQ" -> "=";
                    case "NE" -> "<>";
                    case "GT" -> ">";
                    case "GTE" -> ">=";
                    case "LT" -> "<";
                    default -> "<=";
                };
                yield col + " " + sqlOp + " " + toSqlLiteral(dialect, df.dataType(), values.get(0), filter.field());
            }
            case "IN", "NOT_IN" -> {
                if (values.isEmpty()) {
                    throw new IllegalArgumentException("IN 过滤条件至少需要一个值: " + filter.field());
                }
                List<String> literals = new ArrayList<>(values.size());
                for (String v : values) {
                    if (v == null) {
                        throw new IllegalArgumentException("IN 过滤值不能为空: " + filter.field());
                    }
                    literals.add(toSqlLiteral(dialect, df.dataType(), v, filter.field()));
                }
                yield col + ("IN".equals(op) ? " IN (" : " NOT IN (") + String.join(", ", literals) + ")";
            }
            case "BETWEEN" -> {
                if (values.size() != 2 || values.get(0) == null || values.get(1) == null) {
                    throw new IllegalArgumentException("BETWEEN 过滤条件需要两个值: " + filter.field());
                }
                String start = toSqlLiteral(dialect, df.dataType(), values.get(0), filter.field());
                String end = toSqlLiteral(dialect, df.dataType(), values.get(1), filter.field());
                yield col + " BETWEEN " + start + " AND " + end;
            }
            case "LIKE" -> {
                if (values.isEmpty() || values.get(0) == null) {
                    throw new IllegalArgumentException("LIKE 过滤条件缺少匹配值: " + filter.field());
                }
                yield buildLikePredicate(dialect, col, df.dataType(), values.get(0), filter.field());
            }
            default -> throw new IllegalArgumentException("不支持的过滤操作符: " + filter.operator());
        };
    }

    private static String buildLikePredicate(
            BiDialect dialect,
            String colExpr,
            String dataType,
            String rawKeyword,
            String fieldName) {
        String target = "TEXT".equalsIgnoreCase(dataType)
                ? colExpr
                : switch (dialect) {
                    case MYSQL -> "CAST(" + colExpr + " AS CHAR(64))";
                    case ORACLE -> "CAST(" + colExpr + " AS VARCHAR2(64))";
                    default -> "CAST(" + colExpr + " AS VARCHAR(64))";
                };
        boolean hasWildcards = rawKeyword.indexOf('%') >= 0
                || rawKeyword.indexOf('_') >= 0
                || rawKeyword.indexOf('!') >= 0;
        String escapedKeyword = hasWildcards
                ? rawKeyword.replace("!", "!!").replace("%", "!%").replace("_", "!_")
                : rawKeyword;
        String patternLiteral = formatTextLiteral(dialect, "%" + escapedKeyword + "%", fieldName);
        return hasWildcards
                ? target + " LIKE " + patternLiteral + " ESCAPE '!'"
                : target + " LIKE " + patternLiteral;
    }

    private static List<String> compileSorts(
            List<SortRule> sorts,
            boolean rawMode,
            BiDialect dialect,
            Map<String, DatasetField> whitelist,
            Map<String, String> aliasToColAlias,
            Map<String, String> fieldToColAlias) {
        List<String> clauses = new ArrayList<>();
        if (sorts == null) return clauses;
        for (SortRule sort : sorts) {
            if (sort == null || sort.field() == null || sort.field().isBlank()) {
                throw new IllegalArgumentException("排序字段不能为空");
            }
            String dir = sort.direction();
            if (!BiChartModels.SORT_DIRECTIONS.contains(dir)) {
                throw new IllegalArgumentException("不支持的排序方向: " + sort.direction());
            }
            String targetExpr;
            if (aliasToColAlias.containsKey(sort.field())) {
                targetExpr = dialect.quote(aliasToColAlias.get(sort.field()));
            } else if (fieldToColAlias.containsKey(sort.field())) {
                targetExpr = dialect.quote(fieldToColAlias.get(sort.field()));
            } else if (rawMode && whitelist.containsKey(sort.field())) {
                targetExpr = colRef(dialect, sort.field());
            } else if (!whitelist.containsKey(sort.field())) {
                throw new IllegalArgumentException("字段不存在或未启用: " + sort.field());
            } else {
                throw new IllegalArgumentException("聚合模式下排序字段必须在已选维度或指标中: " + sort.field());
            }
            clauses.add(targetExpr + " " + dir);
        }
        return clauses;
    }

    private static String toSqlLiteral(BiDialect dialect, String type, String value, String fieldName) {
        String normalizedType = type == null ? "TEXT" : type.toUpperCase(Locale.ROOT);
        return switch (normalizedType) {
            case "NUMBER" -> {
                String v = value.trim();
                if (!NUMBER_PATTERN.matcher(v).matches()) {
                    throw new IllegalArgumentException("数值过滤值格式错误: " + fieldName);
                }
                yield v;
            }
            case "BOOLEAN" -> {
                String v = value.trim().toLowerCase(Locale.ROOT);
                if (!"true".equals(v) && !"false".equals(v)) {
                    throw new IllegalArgumentException("布尔过滤值仅支持 true/false: " + fieldName);
                }
                yield v.toUpperCase(Locale.ROOT);
            }
            case "TIME" -> {
                String v = value.trim();
                if (!TIME_PATTERN.matcher(v).matches()) {
                    throw new IllegalArgumentException("时间过滤值格式不合法: " + fieldName);
                }
                validateCalendarTime(v, fieldName);
                yield "'" + v + "'";
            }
            default -> formatTextLiteral(dialect, value, fieldName);
        };
    }

    private static String formatTextLiteral(BiDialect dialect, String value, String fieldName) {
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("文本过滤值包含非法空字符: " + fieldName);
        }
        if (dialect == BiDialect.MYSQL) {
            String escaped = value
                    .replace("\\", "\\\\")
                    .replace("'", "''")
                    .replace("\r", "\\r")
                    .replace("\n", "\\n")
                    .replace("\u001a", "\\Z");
            return "'" + escaped + "'";
        }
        return "'" + value.replace("'", "''") + "'";
    }

    private static void validateCalendarTime(String v, String fieldName) {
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
            throw new IllegalArgumentException("时间过滤值日期或时间无效: " + fieldName);
        }
    }

    private static String colRef(BiDialect dialect, String fieldName) {
        return "_bi_ds." + dialect.quote(fieldName.trim());
    }

    private static String uniqueAlias(String base, Set<String> usedAliases) {
        String candidate = base;
        int suffix = 2;
        while (!usedAliases.add(candidate)) {
            candidate = base + "_" + suffix++;
        }
        return candidate;
    }

    private static int clampChartLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_CHART_LIMIT;
        }
        return Math.max(1, Math.min(MAX_CHART_LIMIT, limit));
    }

    private static int clampFieldValuesLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_FIELD_VALUES_LIMIT;
        }
        return Math.max(1, Math.min(MAX_FIELD_VALUES_LIMIT, limit));
    }

    private static String wrapChartLimit(BiDialect dialect, String selectSql, int limit) {
        if (limit <= DIALECT_WRAP_LIMIT_CAP) {
            return dialect.wrapLimit(selectSql, limit);
        }
        return switch (dialect) {
            case SQLSERVER -> "SELECT TOP " + limit + " * FROM (" + selectSql + ") _bi_lim";
            case ORACLE -> "SELECT * FROM (" + selectSql + ") _bi_lim WHERE ROWNUM <= " + limit;
            default -> "SELECT * FROM (" + selectSql + ") _bi_lim LIMIT " + limit;
        };
    }
}
