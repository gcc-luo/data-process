package com.example.governance.askdata.engine;

import com.example.governance.askdata.engine.AskDataSchemaResolver.ResolvedSchema;
import com.example.governance.askdata.engine.ChartRecommender.ColumnMeta;
import com.example.governance.assets.DataSourceDefinition;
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
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.FieldClassification;
import com.example.governance.dataobject.ObjectStore;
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

import org.springframework.security.core.context.SecurityContextHolder;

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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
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
    private final ObjectStore objectStore;
    private final DataMaskingService masking;

    public AskDataQueryExecutor(
            AskDataSchemaResolver schemaResolver,
            ExecutionDataSourceProvider dataSourceProvider,
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine,
            ObjectStore objectStore,
            DataMaskingService masking) {
        this.schemaResolver = Objects.requireNonNull(schemaResolver, "schemaResolver");
        this.dataSourceProvider = Objects.requireNonNull(dataSourceProvider, "dataSourceProvider");
        this.sqlRunner = null;
        this.biDatasetStore = biDatasetStore;
        this.biQueryEngine = biQueryEngine;
        this.objectStore = objectStore;
        this.masking = masking;
    }

    public AskDataQueryExecutor(
            AskDataSchemaResolver schemaResolver,
            SqlRunner sqlRunner,
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine,
            ObjectStore objectStore,
            DataMaskingService masking) {
        this.schemaResolver = Objects.requireNonNull(schemaResolver, "schemaResolver");
        this.dataSourceProvider = null;
        this.sqlRunner = Objects.requireNonNull(sqlRunner, "sqlRunner");
        this.biDatasetStore = biDatasetStore;
        this.biQueryEngine = biQueryEngine;
        this.objectStore = objectStore;
        this.masking = masking;
    }

    /** Creates an executor supporting DATA_SOURCE queries when BI dataset beans are absent. */
    public static AskDataQueryExecutor forDataSourceOnly(
            DataSourceStore dataSourceStore,
            ExecutionDataSourceProvider dataSourceProvider,
            ObjectStore objectStore,
            DataMaskingService masking) {
        var resolver = new AskDataSchemaResolver(null, null, dataSourceStore, null);
        return new AskDataQueryExecutor(resolver, dataSourceProvider, null, null, objectStore, masking);
    }

    public QueryExecutionResult execute(String targetType, long targetId, String sql) {
        return execute(targetType, targetId, sql, AskDataSqlValidator.DEFAULT_MAX_ROWS);
    }

    public QueryExecutionResult execute(String targetType, long targetId, String sql, int maxRows) {
        return executeWithCap(targetType, targetId, sql, maxRows, AskDataSqlValidator.DEFAULT_MAX_ROWS);
    }

    /** Executes a validated read-only query for export, supporting up to {@link AskDataSqlValidator#MAX_EXPORT_ROWS}. */
    public QueryExecutionResult executeForExport(String targetType, long targetId, String sql, int maxRows) {
        return executeWithCap(targetType, targetId, sql, maxRows, AskDataSqlValidator.MAX_EXPORT_ROWS);
    }

    public BiDialect resolveDialect(String targetType, long targetId) {
        return schemaResolver.resolveDialect(targetType, targetId);
    }

    private QueryExecutionResult executeWithCap(String targetType, long targetId, String sql, int maxRows, int maxCap) {
        boolean canViewPlaintext = canViewPlaintext();
        if ("BI_DATASET".equalsIgnoreCase(targetType)) {
            return executeOnDatasetWithCap(targetId, sql, maxRows, maxCap, canViewPlaintext);
        }
        if ("DATA_SOURCE".equalsIgnoreCase(targetType)) {
            BiDialect dialect = schemaResolver.resolveDataSourceDialect(targetId);
            return executeOnSourceWithCap(targetId, dialect, sql, maxRows, maxCap, canViewPlaintext);
        }
        throw new IllegalArgumentException("不支持的查询目标类型: " + targetType);
    }

    public QueryExecutionResult executeOnSource(long sourceId, BiDialect dialect, String sql, int maxRows) {
        return executeOnSourceWithCap(sourceId, dialect, sql, maxRows, AskDataSqlValidator.DEFAULT_MAX_ROWS, canViewPlaintext());
    }

    private QueryExecutionResult executeOnSourceWithCap(
            long sourceId, BiDialect dialect, String sql, int maxRows, int maxCap, boolean canViewPlaintext) {
        int safeMaxRows = clampMaxRows(maxRows, maxCap);
        String finalSql = AskDataSqlValidator.validateAndWrapLimit(sql, dialect, safeMaxRows, maxCap);
        List<DataSourceDefinition> defs = schemaResolver.resolveSourceDefinitions("DATA_SOURCE", sourceId);
        Map<String, FieldClassification> classified = resolveDataSourceClassifiedFields(sourceId);
        return runOnSource(sourceId, finalSql, safeMaxRows, defs, classified, Map.of(), canViewPlaintext);
    }

    public QueryExecutionResult executeOnDataset(long datasetId, String sql, int maxRows) {
        return executeOnDatasetWithCap(datasetId, sql, maxRows, AskDataSqlValidator.DEFAULT_MAX_ROWS, canViewPlaintext());
    }

    private QueryExecutionResult executeOnDatasetWithCap(
            long datasetId, String sql, int maxRows, int maxCap, boolean canViewPlaintext) {
        if (biDatasetStore == null) {
            throw new IllegalStateException("BI 数据集查询组件未配置");
        }
        int safeMaxRows = clampMaxRows(maxRows, maxCap);
        DatasetDetail dataset = biDatasetStore.find(datasetId)
                .orElseThrow(() -> new IllegalArgumentException("数据集不存在: " + datasetId));
        ResolvedSchema schema = schemaResolver.resolve("BI_DATASET", datasetId, List.of());
        List<DataSourceDefinition> defs = schemaResolver.resolveSourceDefinitions("BI_DATASET", datasetId);
        Map<String, FieldClassification> classified = resolveDatasetClassifiedFields(dataset);
        Map<String, FieldClassification> classifiedByDisplayName = resolveDisplayNameClassifiedFields(dataset, classified);

        String cleanUserSql = AskDataSqlValidator.validateReadOnly(sql, schema.dialect());
        boolean hasLimit = AskDataSqlValidator.hasOuterRowLimit(cleanUserSql);
        if ("FEDERATED".equals(schema.mode())) {
            String candidateSql = hasLimit
                    ? cleanUserSql
                    : AskDataSqlValidator.wrapWithLimit(cleanUserSql, schema.dialect(), safeMaxRows, maxCap);
            String finalSql = AskDataSqlValidator.validateReadOnly(candidateSql, schema.dialect());
            return runFederatedDataset(
                    dataset, datasetId, finalSql, safeMaxRows, defs,
                    classified, classifiedByDisplayName, canViewPlaintext);
        }
        String combinedSql = composeDatasetViewSql(datasetId, schema.virtualViewSql(), cleanUserSql, schema.dialect());
        String candidateSql = hasLimit
                ? combinedSql
                : AskDataSqlValidator.wrapWithLimit(combinedSql, schema.dialect(), safeMaxRows, maxCap);
        String finalSql = AskDataSqlValidator.validateReadOnly(candidateSql, schema.dialect());
        long primarySourceId = dataset.union().sourceId();
        return runOnSource(
                primarySourceId, finalSql, safeMaxRows, defs,
                classified, classifiedByDisplayName, canViewPlaintext);
    }

    public List<DataSourceDefinition> resolveSourceDefinitions(String targetType, long targetId) {
        return schemaResolver.resolveSourceDefinitions(targetType, targetId);
    }

    public static String composeDatasetViewSql(long datasetId, String virtualViewSql, String userSql) {
        return composeDatasetViewSql(datasetId, virtualViewSql, userSql, BiDialect.MYSQL);
    }

    public static String composeDatasetViewSql(
            long datasetId,
            String virtualViewSql,
            String userSql,
            BiDialect dialect) {
        String cleanUserSql = AskDataSqlValidator.stripMarkdownAndComments(userSql, dialect);
        String aliasName = "bi_ds_" + datasetId;
        boolean usesAlias = cleanUserSql.toLowerCase(Locale.ROOT).contains(aliasName);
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

    public static String sanitizeErrorMessage(String message, List<DataSourceDefinition> defs) {
        if (message == null || message.isBlank()) {
            return "SQL 执行失败";
        }
        String out = message
                .replaceAll("(?i)(password|passwd|pass|pwd|secret|token)\\s*[:=]\\s*('[^']*'|\"[^\"]*\"|[^;&\\s,)]+)", "$1=******")
                .replaceAll("://([^:/@\\s]+):([^/@\\s]+)@", "://$1:******@")
                .replaceAll("(?i)(jdbc:[a-z0-9:]+//)([^:/@?\\s]+)", "$1[host]");
        if (defs != null) {
            for (DataSourceDefinition def : defs) {
                if (def != null && def.host() != null && def.host().length() >= 4) {
                    out = out.replace(def.host(), "[host]");
                }
            }
        }
        return out.length() > 400 ? out.substring(0, 400) : out;
    }

    private QueryExecutionResult runOnSource(
            long sourceId,
            String finalSql,
            int safeMaxRows,
            List<DataSourceDefinition> defs,
            Map<String, FieldClassification> classified,
            Map<String, FieldClassification> classifiedByDisplayName,
            boolean canViewPlaintext) {
        long start = System.currentTimeMillis();
        try {
            if (sqlRunner != null) {
                List<Map<String, Object>> rows = sqlRunner.run(sourceId, finalSql);
                List<Map<String, Object>> bounded = rows == null ? List.of() : rows.stream().limit(safeMaxRows).toList();
                List<ColumnMeta> cols = inferColumnsFromRows(bounded);
                List<Map<String, Object>> masked = applyMasking(
                        bounded,
                        buildOutputMapping(collectRowKeys(bounded), classified, classifiedByDisplayName),
                        canViewPlaintext);
                int elapsed = (int) Math.max(0L, System.currentTimeMillis() - start);
                return new QueryExecutionResult(cols, masked, masked.size(), elapsed);
            }
            DataSource ds = dataSourceProvider.get(sourceId);
            try (Connection conn = ds.getConnection()) {
                try {
                    conn.setReadOnly(true);
                } catch (SQLException ignored) {
                    // Some drivers or connection pools disallow toggling readOnly on pooled connections.
                }
                return executeWithStatement(conn, finalSql, safeMaxRows, start, classified, classifiedByDisplayName, canViewPlaintext);
            }
        } catch (SecurityException | IllegalArgumentException ex) {
            throw ex;
        } catch (SQLException | GeneralSecurityException ex) {
            throw new IllegalStateException("查询执行失败: " + sanitizeErrorMessage(ex.getMessage(), defs), ex);
        }
    }

    private QueryExecutionResult runFederatedDataset(
            DatasetDetail dataset,
            long datasetId,
            String finalSql,
            int safeMaxRows,
            List<DataSourceDefinition> defs,
            Map<String, FieldClassification> classified,
            Map<String, FieldClassification> classifiedByDisplayName,
            boolean canViewPlaintext) {
        if (biQueryEngine == null) {
            throw new IllegalStateException("联邦查询引擎未配置");
        }
        long start = System.currentTimeMillis();
        PreviewResult preview;
        try {
            preview = biQueryEngine.preview(new PreviewRequest(
                    dataset.union(),
                    dataset.sqlParams(),
                    dataset.fields(),
                    Map.of(),
                    safeMaxRows));
        } catch (RuntimeException ex) {
            throw new IllegalStateException("联邦数据集查询执行失败: " + sanitizeErrorMessage(ex.getMessage(), defs), ex);
        }

        Properties props = new Properties();
        props.setProperty("caseSensitive", "false");
        props.setProperty("unquotedCasing", "TO_LOWER");
        props.setProperty("quoting", "BACK_TICK");
        try (Connection raw = DriverManager.getConnection("jdbc:calcite:", props);
             CalciteConnection calcite = raw.unwrap(CalciteConnection.class)) {
            try {
                calcite.setReadOnly(true);
            } catch (SQLException ignored) {
                // Best-effort read-only enforcement on Calcite connection.
            }
            SchemaPlus root = calcite.getRootSchema();
            var viewTable = new MaterializedDatasetTable(preview.columns(), preview.rows());
            root.add("dataset_view", viewTable);
            root.add("bi_ds_" + datasetId, viewTable);
            return executeWithStatement(calcite, finalSql, safeMaxRows, start, classified, classifiedByDisplayName, canViewPlaintext);
        } catch (SQLException ex) {
            throw new IllegalStateException("联邦数据集查询执行失败: " + sanitizeErrorMessage(ex.getMessage(), defs), ex);
        }
    }

    private QueryExecutionResult executeWithStatement(
            Connection conn,
            String finalSql,
            int maxRows,
            long startMs,
            Map<String, FieldClassification> classified,
            Map<String, FieldClassification> classifiedByDisplayName,
            boolean canViewPlaintext) throws SQLException {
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
                List<String> outputNames = columns.stream().map(ColumnMeta::name).toList();
                List<Map<String, Object>> masked = applyMasking(
                        rows,
                        buildOutputMapping(outputNames, classified, classifiedByDisplayName),
                        canViewPlaintext);
                int elapsed = (int) Math.max(0L, System.currentTimeMillis() - startMs);
                return new QueryExecutionResult(List.copyOf(columns), List.copyOf(masked), masked.size(), elapsed);
            }
        }
    }

    /** 与 BI/数据服务链路一致：仅当前用户持有 data.mask.view_plaintext 权限才返回明文，未认证默认脱敏。 */
    private static boolean canViewPlaintext() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "data.mask.view_plaintext".equals(a.getAuthority()));
    }

    /** 数据源直连目标：收集该数据源下所有已登记数据对象的非公开字段分级（best-effort，key 为小写物理字段名）。 */
    private Map<String, FieldClassification> resolveDataSourceClassifiedFields(long sourceId) {
        if (objectStore == null || masking == null) {
            return Map.of();
        }
        Map<String, FieldClassification> byLower = new HashMap<>();
        for (ObjectStore.Item item : objectStore.all()) {
            if (item == null || item.identity() == null || item.identity().sourceId() != sourceId) {
                continue;
            }
            collectClassifications(objectStore.findFieldClassifications(item.id()), byLower);
        }
        return byLower;
    }

    /** BI 数据集目标：由数据集 DB 节点的物理表身份反查已登记对象的非公开字段分级（best-effort，同 Task 6 语义）。 */
    private Map<String, FieldClassification> resolveDatasetClassifiedFields(DatasetDetail dataset) {
        if (objectStore == null || masking == null || dataset == null) {
            return Map.of();
        }
        Set<ObjectStore.Identity> identities = new LinkedHashSet<>();
        for (UnionNode node : BiDatasetModels.flattenNodes(dataset.union())) {
            if (!"DB".equals(node.tableType()) || node.sourceId() == null
                    || node.tableName() == null || node.tableName().isBlank()) {
                continue;
            }
            identities.add(new ObjectStore.Identity(
                    node.sourceId(), node.catalogName(), node.schemaName(), node.tableName(), null));
        }
        Map<String, FieldClassification> byLower = new HashMap<>();
        for (ObjectStore.Identity identity : identities) {
            Long objectId = objectStore.findIdByIdentity(identity).orElse(null);
            if (objectId == null) {
                continue;
            }
            collectClassifications(objectStore.findFieldClassifications(objectId), byLower);
        }
        return byLower;
    }

    /** 经数据集字段定义把物理字段分级映射到输出 displayName（改名/中文名列同样命中分级），key 为小写 displayName。 */
    private static Map<String, FieldClassification> resolveDisplayNameClassifiedFields(
            DatasetDetail dataset, Map<String, FieldClassification> classified) {
        Map<String, FieldClassification> byDisplayLower = new HashMap<>();
        if (dataset.fields() == null || classified.isEmpty()) {
            return byDisplayLower;
        }
        for (BiDatasetModels.DatasetField f : dataset.fields()) {
            if (f == null || f.originName() == null || f.displayName() == null) {
                continue;
            }
            FieldClassification fc = classified.get(f.originName().toLowerCase(Locale.ROOT));
            if (fc != null) {
                byDisplayLower.merge(f.displayName().toLowerCase(Locale.ROOT), fc, DataMaskingService::stricter);
            }
        }
        return byDisplayLower;
    }

    private static void collectClassifications(List<FieldClassification> list, Map<String, FieldClassification> byLower) {
        if (list == null) {
            return;
        }
        for (FieldClassification fc : list) {
            if (fc == null || fc.fieldName() == null || fc.fieldName().isBlank()) {
                continue;
            }
            byLower.merge(fc.fieldName().toLowerCase(Locale.ROOT), fc, DataMaskingService::stricter);
        }
    }

    /** 由输出列名构造脱敏映射：先按物理字段名（忽略大小写）匹配，未命中再按数据集 displayName 匹配；别名列不命中即原样。 */
    private static DataMaskingService.ColumnMapping buildOutputMapping(
            List<String> outputNames,
            Map<String, FieldClassification> classified,
            Map<String, FieldClassification> classifiedByDisplayName) {
        Map<String, FieldClassification> byOutputName = new LinkedHashMap<>();
        for (String name : outputNames) {
            if (name == null || name.isBlank()) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            FieldClassification fc = classified.containsKey(lower)
                    ? classified.get(lower)
                    : classifiedByDisplayName.get(lower);
            if (fc != null) {
                byOutputName.put(name, fc);
            }
        }
        return new DataMaskingService.ColumnMapping(Map.copyOf(byOutputName));
    }

    private static List<String> collectRowKeys(List<Map<String, Object>> rows) {
        Set<String> keys = new LinkedHashSet<>();
        if (rows != null) {
            for (Map<String, Object> row : rows) {
                if (row != null) {
                    keys.addAll(row.keySet());
                }
            }
        }
        return List.copyOf(keys);
    }

    /** 应用结果层脱敏：不改变列结构与行数；仅在需要改写时拷贝行，避免改动调用方不可变 Map。 */
    private List<Map<String, Object>> applyMasking(
            List<Map<String, Object>> rows,
            DataMaskingService.ColumnMapping mapping,
            boolean canViewPlaintext) {
        if (masking == null || mapping == null || mapping.byOutputName().isEmpty() || canViewPlaintext) {
            return rows;
        }
        List<Map<String, Object>> copy = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            copy.add(row == null ? null : new LinkedHashMap<>(row));
        }
        return masking.mask(copy, mapping, canViewPlaintext).rows();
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

    private static int clampMaxRows(int maxRows, int maxCap) {
        int cap = maxCap > 0 ? maxCap : AskDataSqlValidator.DEFAULT_MAX_ROWS;
        if (maxRows <= 0) {
            return Math.min(cap, AskDataSqlValidator.DEFAULT_MAX_ROWS);
        }
        return Math.min(cap, maxRows);
    }

    /** In-memory Calcite scannable table backing materialized federated dataset previews. */
    public static final class MaterializedDatasetTable extends AbstractTable implements ScannableTable {
        private final List<PreviewColumn> columns;
        private final List<Object[]> materialized;

        public MaterializedDatasetTable(List<PreviewColumn> columns, List<Map<String, Object>> rows) {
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

        public static Object convertValue(Object value, String dataType) {
            if (value == null) return null;
            return switch (dataType == null ? "TEXT" : dataType) {
                case "NUMBER" -> value instanceof BigDecimal bd ? bd : new BigDecimal(value.toString());
                case "BOOLEAN" -> value instanceof Boolean b ? b : Boolean.valueOf(value.toString());
                case "TIME" -> convertTimeToMillis(value);
                default -> value.toString();
            };
        }

        private static Long convertTimeToMillis(Object value) {
            if (value instanceof Timestamp ts) return ts.getTime();
            if (value instanceof Time t) return t.getTime();
            if (value instanceof Date d) return d.getTime();
            if (value instanceof Instant inst) return inst.toEpochMilli();
            if (value instanceof OffsetDateTime odt) return odt.toInstant().toEpochMilli();
            if (value instanceof ZonedDateTime zdt) return zdt.toInstant().toEpochMilli();
            if (value instanceof LocalDateTime ldt) return Timestamp.valueOf(ldt).getTime();
            if (value instanceof LocalDate ld) return Timestamp.valueOf(ld.atStartOfDay()).getTime();
            if (value instanceof Number n) return n.longValue();
            if (value instanceof String s) return parseTimeString(s);
            return null;
        }

        private static Long parseTimeString(String raw) {
            String s = raw.trim();
            if (s.isEmpty()) return null;
            try {
                return Instant.parse(s).toEpochMilli();
            } catch (DateTimeParseException ignored) {}
            try {
                return OffsetDateTime.parse(s).toInstant().toEpochMilli();
            } catch (DateTimeParseException ignored) {}
            String iso = s.replace(' ', 'T');
            try {
                return Timestamp.valueOf(LocalDateTime.parse(iso)).getTime();
            } catch (DateTimeParseException ignored) {}
            try {
                return Timestamp.valueOf(LocalDate.parse(s).atStartOfDay()).getTime();
            } catch (DateTimeParseException ignored) {}
            if (s.matches("-?\\d+")) {
                try {
                    return Long.parseLong(s);
                } catch (NumberFormatException ignored) {}
            }
            return null;
        }
    }
}
