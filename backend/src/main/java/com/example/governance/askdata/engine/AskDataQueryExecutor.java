package com.example.governance.askdata.engine;

import com.example.governance.askdata.engine.AskDataSchemaResolver.ResolvedSchema;
import com.example.governance.askdata.engine.ChartRecommender.ColumnMeta;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewColumn;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewRequest;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewResult;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiQueryEngine;
import org.apache.calcite.DataContext;
import org.apache.calcite.jdbc.CalciteConnection;
import org.apache.calcite.linq4j.Enumerable;
import org.apache.calcite.linq4j.Linq4j;
import org.apache.calcite.rel.type.RelDataType;
import org.apache.calcite.rel.type.RelDataTypeFactory;
import org.apache.calcite.schema.SchemaPlus;
import org.apache.calcite.schema.ScannableTable;
import org.apache.calcite.schema.impl.AbstractTable;
import org.apache.calcite.sql.type.SqlTypeName;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only query executor supporting both raw data sources and BI datasets (single-source CTE & federated Calcite). */
public class AskDataQueryExecutor {

    public static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 30;
    private static final Pattern LEADING_WITH_PATTERN = Pattern.compile("^(?is)WITH\\s+(RECURSIVE\\s+)?");

    @FunctionalInterface
    public interface SqlRunner {
        List<Map<String, Object>> run(long sourceId, String sql) throws SQLException, GeneralSecurityException;
    }

    public record QueryExecutionResult(
            List<ColumnMeta> columns,
            List<Map<String, Object>> rows,
            int rowCount,
            int executionMs) {}

    private final AskDataSchemaResolver schemaResolver;
    private final ExecutionDataSourceProvider dataSourceProvider;
    private final SqlRunner sqlRunner;
    private final BiDatasetStore biDatasetStore;
    private final BiQueryEngine biQueryEngine;

    public AskDataQueryExecutor(
            AskDataSchemaResolver schemaResolver,
            ExecutionDataSourceProvider dataSourceProvider,
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine) {
        this.schemaResolver = Objects.requireNonNull(schemaResolver, "schemaResolver");
        this.dataSourceProvider = Objects.requireNonNull(dataSourceProvider, "dataSourceProvider");
        this.sqlRunner = null;
        this.biDatasetStore = biDatasetStore;
        this.biQueryEngine = biQueryEngine;
    }

    public AskDataQueryExecutor(
            AskDataSchemaResolver schemaResolver,
            SqlRunner sqlRunner,
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine) {
        this.schemaResolver = Objects.requireNonNull(schemaResolver, "schemaResolver");
        this.dataSourceProvider = null;
        this.sqlRunner = Objects.requireNonNull(sqlRunner, "sqlRunner");
        this.biDatasetStore = biDatasetStore;
        this.biQueryEngine = biQueryEngine;
    }

    /** Creates an executor supporting DATA_SOURCE queries when BI dataset beans are absent. */
    public static AskDataQueryExecutor forDataSourceOnly(
            DataSourceStore dataSourceStore,
            ExecutionDataSourceProvider dataSourceProvider) {
        var resolver = new AskDataSchemaResolver(null, null, dataSourceStore, null);
        return new AskDataQueryExecutor(resolver, dataSourceProvider, null, null);
    }

    public QueryExecutionResult execute(String targetType, long targetId, String sql) {
        return execute(targetType, targetId, sql, AskDataSqlValidator.DEFAULT_MAX_ROWS);
    }

    public QueryExecutionResult execute(String targetType, long targetId, String sql, int maxRows) {
        if ("BI_DATASET".equalsIgnoreCase(targetType)) {
            return executeOnDataset(targetId, sql, maxRows);
        }
        if ("DATA_SOURCE".equalsIgnoreCase(targetType)) {
            BiDialect dialect = schemaResolver.resolveDataSourceDialect(targetId);
            return executeOnSource(targetId, dialect, sql, maxRows);
        }
        throw new IllegalArgumentException("不支持的查询目标类型: " + targetType);
    }

    public QueryExecutionResult executeOnSource(long sourceId, BiDialect dialect, String sql, int maxRows) {
        int safeMaxRows = clampMaxRows(maxRows);
        String finalSql = AskDataSqlValidator.validateAndWrapLimit(sql, dialect, safeMaxRows);
        return runOnSource(sourceId, finalSql, safeMaxRows);
    }

    public QueryExecutionResult executeOnDataset(long datasetId, String sql, int maxRows) {
        if (biDatasetStore == null) {
            throw new IllegalStateException("BI 数据集查询组件未配置");
        }
        int safeMaxRows = clampMaxRows(maxRows);
        DatasetDetail dataset = biDatasetStore.find(datasetId)
                .orElseThrow(() -> new IllegalArgumentException("数据集不存在: " + datasetId));
        ResolvedSchema schema = schemaResolver.resolve("BI_DATASET", datasetId, List.of());

        String cleanUserSql = AskDataSqlValidator.validateReadOnly(sql, schema.dialect());
        boolean hasLimit = AskDataSqlValidator.hasOuterRowLimit(cleanUserSql);
        if ("FEDERATED".equals(schema.mode())) {
            String finalSql = hasLimit ? cleanUserSql : schema.dialect().wrapLimit(cleanUserSql, safeMaxRows);
            return runFederatedDataset(dataset, datasetId, finalSql, safeMaxRows);
        }
        String combinedSql = composeDatasetViewSql(datasetId, schema.virtualViewSql(), cleanUserSql);
        String finalSql = hasLimit ? combinedSql : schema.dialect().wrapLimit(combinedSql, safeMaxRows);
        long primarySourceId = dataset.union().sourceId();
        return runOnSource(primarySourceId, finalSql, safeMaxRows);
    }

    static String composeDatasetViewSql(long datasetId, String virtualViewSql, String cleanUserSql) {
        String aliasName = "bi_ds_" + datasetId;
        boolean usesAlias = cleanUserSql.toLowerCase(java.util.Locale.ROOT).contains(aliasName);
        StringBuilder cte = new StringBuilder();
        Matcher withMatcher = LEADING_WITH_PATTERN.matcher(cleanUserSql);
        if (withMatcher.find()) {
            String recursive = withMatcher.group(1) != null ? withMatcher.group(1) : "";
            cte.append("WITH ").append(recursive)
                    .append("dataset_view AS (").append(virtualViewSql).append(")");
            if (usesAlias) {
                cte.append(", ").append(aliasName).append(" AS (SELECT * FROM dataset_view)");
            }
            cte.append(", ").append(cleanUserSql.substring(withMatcher.end()));
            return cte.toString();
        }
        cte.append("WITH dataset_view AS (").append(virtualViewSql).append(")");
        if (usesAlias) {
            cte.append(", ").append(aliasName).append(" AS (SELECT * FROM dataset_view)");
        }
        cte.append(" ").append(cleanUserSql);
        return cte.toString();
    }

    private QueryExecutionResult runOnSource(long sourceId, String finalSql, int safeMaxRows) {
        long start = System.currentTimeMillis();
        try {
            if (sqlRunner != null) {
                List<Map<String, Object>> rows = sqlRunner.run(sourceId, finalSql);
                List<Map<String, Object>> bounded = rows == null ? List.of() : rows.stream().limit(safeMaxRows).toList();
                List<ColumnMeta> cols = inferColumnsFromRows(bounded);
                int elapsed = (int) Math.max(0L, System.currentTimeMillis() - start);
                return new QueryExecutionResult(cols, bounded, bounded.size(), elapsed);
            }
            DataSource ds = dataSourceProvider.get(sourceId);
            try (Connection conn = ds.getConnection()) {
                try {
                    conn.setReadOnly(true);
                } catch (SQLException ignored) {
                    // Some drivers or connection pools disallow toggling readOnly on pooled connections.
                }
                return executeWithStatement(conn, finalSql, safeMaxRows, start);
            }
        } catch (SecurityException | IllegalArgumentException ex) {
            throw ex;
        } catch (SQLException | GeneralSecurityException ex) {
            throw new IllegalStateException("查询执行失败: " + ex.getMessage(), ex);
        }
    }

    private QueryExecutionResult runFederatedDataset(
            DatasetDetail dataset,
            long datasetId,
            String finalSql,
            int safeMaxRows) {
        if (biQueryEngine == null) {
            throw new IllegalStateException("联邦查询引擎未配置");
        }
        long start = System.currentTimeMillis();
        PreviewResult preview = biQueryEngine.preview(new PreviewRequest(
                dataset.union(),
                dataset.sqlParams(),
                dataset.fields(),
                Map.of(),
                AskDataSqlValidator.DEFAULT_MAX_ROWS));

        Properties props = new Properties();
        props.setProperty("caseSensitive", "false");
        props.setProperty("unquotedCasing", "TO_LOWER");
        props.setProperty("quoting", "BACK_TICK");
        try (Connection raw = DriverManager.getConnection("jdbc:calcite:", props);
             CalciteConnection calcite = raw.unwrap(CalciteConnection.class)) {
            SchemaPlus root = calcite.getRootSchema();
            var viewTable = new MaterializedDatasetTable(preview.columns(), preview.rows());
            root.add("dataset_view", viewTable);
            root.add("bi_ds_" + datasetId, viewTable);
            return executeWithStatement(calcite, finalSql, safeMaxRows, start);
        } catch (SQLException ex) {
            throw new IllegalStateException("联邦数据集查询执行失败: " + ex.getMessage(), ex);
        }
    }

    private static QueryExecutionResult executeWithStatement(
            Connection conn,
            String finalSql,
            int maxRows,
            long startMs) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(DEFAULT_QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(maxRows);
            try (ResultSet rs = stmt.executeQuery(finalSql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<ColumnMeta> columns = new ArrayList<>(colCount);
                for (int i = 1; i <= colCount; i++) {
                    String label = meta.getColumnLabel(i);
                    String name = (label == null || label.isBlank()) ? meta.getColumnName(i) : label;
                    String type = BiDatasetModels.inferDataType(meta.getColumnTypeName(i));
                    columns.add(new ColumnMeta(name, type));
                }
                List<Map<String, Object>> rows = new ArrayList<>();
                while (rs.next() && rows.size() < maxRows) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 0; i < colCount; i++) {
                        row.put(columns.get(i).name(), rs.getObject(i + 1));
                    }
                    rows.add(row);
                }
                int elapsed = (int) Math.max(0L, System.currentTimeMillis() - startMs);
                return new QueryExecutionResult(List.copyOf(columns), List.copyOf(rows), rows.size(), elapsed);
            }
        }
    }

    private static List<ColumnMeta> inferColumnsFromRows(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        Map<String, Object> first = rows.get(0);
        List<ColumnMeta> cols = new ArrayList<>(first.size());
        for (String key : first.keySet()) {
            String type = "TEXT";
            for (Map<String, Object> row : rows) {
                Object val = row.get(key);
                if (val != null) {
                    type = inferValueType(val);
                    break;
                }
            }
            cols.add(new ColumnMeta(key, type));
        }
        return List.copyOf(cols);
    }

    private static String inferValueType(Object val) {
        if (val instanceof Boolean) return "BOOLEAN";
        if (val instanceof Number) return "NUMBER";
        if (val instanceof Date || val instanceof Temporal) return "TIME";
        return "TEXT";
    }

    private static int clampMaxRows(int maxRows) {
        if (maxRows <= 0) {
            return AskDataSqlValidator.DEFAULT_MAX_ROWS;
        }
        return Math.min(AskDataSqlValidator.DEFAULT_MAX_ROWS, maxRows);
    }

    private static final class MaterializedDatasetTable extends AbstractTable implements ScannableTable {
        private final List<PreviewColumn> columns;
        private final List<Object[]> materialized;

        MaterializedDatasetTable(List<PreviewColumn> columns, List<Map<String, Object>> rows) {
            this.columns = columns == null ? List.of() : columns;
            List<Object[]> converted = new ArrayList<>(rows == null ? 0 : rows.size());
            if (rows != null) {
                for (Map<String, Object> row : rows) {
                    Object[] arr = new Object[this.columns.size()];
                    for (int i = 0; i < this.columns.size(); i++) {
                        PreviewColumn col = this.columns.get(i);
                        arr[i] = convertValue(row.get(col.displayName()), col.dataType());
                    }
                    converted.add(arr);
                }
            }
            this.materialized = List.copyOf(converted);
        }

        @Override
        public RelDataType getRowType(RelDataTypeFactory typeFactory) {
            RelDataTypeFactory.Builder builder = typeFactory.builder();
            for (PreviewColumn col : columns) {
                SqlTypeName typeName = switch (col.dataType() == null ? "TEXT" : col.dataType()) {
                    case "NUMBER" -> SqlTypeName.DECIMAL;
                    case "BOOLEAN" -> SqlTypeName.BOOLEAN;
                    case "TIME" -> SqlTypeName.TIMESTAMP;
                    default -> SqlTypeName.VARCHAR;
                };
                builder.add(col.displayName(), typeFactory.createTypeWithNullability(typeFactory.createSqlType(typeName), true));
            }
            return builder.build();
        }

        @Override
        public Enumerable<Object[]> scan(DataContext root) {
            return Linq4j.asEnumerable(materialized);
        }

        private static Object convertValue(Object value, String dataType) {
            if (value == null) return null;
            return switch (dataType == null ? "TEXT" : dataType) {
                case "NUMBER" -> value instanceof BigDecimal bd ? bd : new BigDecimal(value.toString());
                case "BOOLEAN" -> value instanceof Boolean b ? b : Boolean.valueOf(value.toString());
                case "TIME" -> {
                    if (value instanceof Timestamp ts) yield ts.getTime();
                    if (value instanceof Time t) yield t.getTime();
                    if (value instanceof Date d) yield d.getTime();
                    if (value instanceof LocalDateTime ldt) yield Timestamp.valueOf(ldt).getTime();
                    if (value instanceof LocalDate ld) yield Timestamp.valueOf(ld.atStartOfDay()).getTime();
                    yield value.toString();
                }
                default -> value.toString();
            };
        }
    }
}
