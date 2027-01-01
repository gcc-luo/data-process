package com.example.governance.bi.engine;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewColumn;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewRequest;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewResult;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.FieldClassification;
import com.example.governance.dataobject.ObjectStore;
import org.apache.calcite.DataContext;
import org.apache.calcite.adapter.jdbc.JdbcSchema;
import org.apache.calcite.jdbc.CalciteConnection;
import org.apache.calcite.linq4j.Enumerable;
import org.apache.calcite.linq4j.Linq4j;
import org.apache.calcite.rel.type.RelDataType;
import org.apache.calcite.rel.type.RelDataTypeFactory;
import org.apache.calcite.schema.ScannableTable;
import org.apache.calcite.schema.SchemaPlus;
import org.apache.calcite.schema.Table;
import org.apache.calcite.schema.impl.AbstractSchema;
import org.apache.calcite.schema.impl.AbstractTable;
import org.apache.calcite.sql.type.SqlTypeName;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/** Dual-path query engine: single-source pushdown and Apache Calcite federated execution. */
public class BiQueryEngine {
    @FunctionalInterface
    public interface DataSourceLookup {
        DataSource get(long sourceId) throws GeneralSecurityException;
    }

    /** Resolved datasource dialects and definitions for a dataset union tree. */
    public record SourceContext(Map<Long, BiDialect> dialects, List<DataSourceDefinition> definitions) {
        public SourceContext {
            dialects = dialects == null ? Map.of() : Map.copyOf(dialects);
            definitions = definitions == null ? List.of() : List.copyOf(definitions);
        }
    }

    /** Dedicated timeout exception so HTTP controllers can map execution timeouts to 504. */
    public static final class BiQueryTimeoutException extends RuntimeException {
        public BiQueryTimeoutException(String message) {
            super(message);
        }
    }

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;
    private static final int FEDERATED_SQL_NODE_LIMIT = 10000;
    private static final int QUERY_TIMEOUT_SECONDS = 30;
    private static final String TIMEOUT_MESSAGE = "查询执行超时（超过 30 秒）";

    private final DataSourceStore dataSourceStore;
    private final DataSourceLookup dataSourceProvider;
    private final ObjectStore objectStore;
    private final DataMaskingService masking;

    public BiQueryEngine(DataSourceStore dataSourceStore, ExecutionDataSourceProvider dataSourceProvider,
                         ObjectStore objectStore, DataMaskingService masking) {
        this(dataSourceStore, dataSourceProvider::get, objectStore, masking);
    }

    public BiQueryEngine(DataSourceStore dataSourceStore, DataSourceLookup dataSourceProvider,
                         ObjectStore objectStore, DataMaskingService masking) {
        this.dataSourceStore = dataSourceStore;
        this.dataSourceProvider = dataSourceProvider;
        this.objectStore = objectStore;
        this.masking = masking;
    }

    static int clampLimit(Integer limit) {
        if (limit == null) return DEFAULT_LIMIT;
        return Math.max(1, Math.min(MAX_LIMIT, limit));
    }

    public SourceContext resolveSourceContext(UnionNode root) {
        List<UnionNode> nodes = BiDatasetModels.flattenNodes(root);
        Map<Long, DataSourceDefinition> definitionById = new LinkedHashMap<>();
        Map<Long, BiDialect> dialects = new HashMap<>();
        for (UnionNode node : nodes) {
            if (node.sourceId() == null || node.sourceId() < 1) {
                throw new IllegalArgumentException("节点缺少有效数据源");
            }
            DataSourceDefinition def = definitionById.computeIfAbsent(node.sourceId(), id ->
                    dataSourceStore.find(id)
                            .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + id)));
            dialects.computeIfAbsent(node.sourceId(), id -> BiDialect.fromSourceType(def.type()));
        }
        return new SourceContext(dialects, List.copyOf(definitionById.values()));
    }

    public PreviewResult preview(PreviewRequest request) {
        if (request == null || request.union() == null) {
            throw new IllegalArgumentException("预览请求缺少数据集关联定义");
        }
        int limit = clampLimit(request.limit());
        String mode = BiDatasetModels.resolveMode(request.union());
        boolean federated = "FEDERATED".equals(mode);

        SourceContext context = resolveSourceContext(request.union());

        BiDatasetSqlBuilder.CompiledQuery compiled = BiDatasetSqlBuilder.build(
                request.union(),
                request.sqlParams(),
                request.fields(),
                request.paramValues(),
                context.dialects(),
                federated);

        BiDialect outerDialect = federated
                ? BiDialect.CALCITE
                : context.dialects().get(request.union().sourceId());
        String finalSql = outerDialect.wrapLimit(compiled.sql(), limit);
        List<String> outputKeys = compiled.columns().stream()
                .map(PreviewColumn::displayName)
                .toList();

        long start = System.currentTimeMillis();
        boolean canViewPlaintext = canViewPlaintext();
        List<Map<String, Object>> rows = executeRawSql(
                finalSql,
                mode,
                request.union().sourceId(),
                compiled.sourceIds(),
                compiled.sqlNodes(),
                context,
                outputKeys,
                limit,
                resolveMaskingMapping(request.union(), request.fields(), outputKeys),
                canViewPlaintext);
        return new PreviewResult(compiled.columns(), rows, System.currentTimeMillis() - start, mode);
    }

    public List<Map<String, Object>> executeRawSql(
            String finalSql,
            String mode,
            long primarySourceId,
            Set<Long> sourceIds,
            List<BiDatasetSqlBuilder.CompiledSqlNode> sqlNodes,
            SourceContext context,
            List<String> outputKeys,
            int maxRows) {
        return executeRawSql(finalSql, mode, primarySourceId, sourceIds, sqlNodes, context, outputKeys, maxRows, null, false);
    }

    /** 带脱敏上下文的执行入口：maskingMapping 为 null 时不对结果做任何改写（best-effort）。 */
    public List<Map<String, Object>> executeRawSql(
            String finalSql,
            String mode,
            long primarySourceId,
            Set<Long> sourceIds,
            List<BiDatasetSqlBuilder.CompiledSqlNode> sqlNodes,
            SourceContext context,
            List<String> outputKeys,
            int maxRows,
            DataMaskingService.ColumnMapping maskingMapping,
            boolean canViewPlaintext) {
        if (finalSql == null || finalSql.isBlank()) {
            throw new IllegalArgumentException("执行 SQL 不能为空");
        }
        List<String> keys = outputKeys == null ? List.of() : outputKeys;
        int safeMaxRows = Math.max(1, maxRows);
        boolean federated = "FEDERATED".equals(mode);
        Map<Long, BiDialect> dialects = context == null ? Map.of() : context.dialects();
        List<DataSourceDefinition> definitions = context == null ? List.of() : context.definitions();

        try {
            List<Map<String, Object>> rows = federated
                    ? executeFederated(finalSql, sourceIds, sqlNodes, dialects, keys, safeMaxRows)
                    : executeSingleSource(primarySourceId, finalSql, keys, safeMaxRows);
            return applyMasking(rows, maskingMapping, canViewPlaintext);
        } catch (IllegalArgumentException | BiQueryTimeoutException ex) {
            throw ex;
        } catch (Exception ex) {
            if (isTimeoutException(ex)) {
                throw new BiQueryTimeoutException(TIMEOUT_MESSAGE);
            }
            throw new IllegalStateException(sanitizeMessage(ex.getMessage(), definitions));
        }
    }

    private List<Map<String, Object>> applyMasking(
            List<Map<String, Object>> rows,
            DataMaskingService.ColumnMapping mapping,
            boolean canViewPlaintext) {
        if (masking == null || mapping == null) return rows;
        return masking.mask(rows, mapping, canViewPlaintext).rows();
    }

    /** 与数据服务链路一致：仅当前用户持有 data.mask.view_plaintext 权限才返回明文，未认证默认脱敏。 */
    public static boolean canViewPlaintext() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "data.mask.view_plaintext".equals(a.getAuthority()));
    }

    /** 由数据集 DB 节点的物理表身份反查已登记对象的分级配置，构造输出列脱敏映射；未登记对象不产生分级（best-effort）。 */
    public DataMaskingService.ColumnMapping resolveMaskingMapping(UnionNode root, List<DatasetField> fields, List<String> outputKeys) {
        if (objectStore == null || masking == null || root == null) return null;
        List<String> keys = outputKeys == null ? List.of() : outputKeys;
        Map<String, String> physicalToOutput = resolveOutputNames(fields, keys);
        Set<ObjectStore.Identity> identities = new LinkedHashSet<>();
        for (UnionNode node : BiDatasetModels.flattenNodes(root)) {
            if (!"DB".equals(node.tableType()) || node.sourceId() == null
                    || node.tableName() == null || node.tableName().isBlank()) continue;
            identities.add(new ObjectStore.Identity(
                    node.sourceId(), node.catalogName(), node.schemaName(), node.tableName(), null));
        }
        Map<String, FieldClassification> byOutputName = new HashMap<>();
        for (ObjectStore.Identity identity : identities) {
            Long objectId = objectStore.findIdByIdentity(identity).orElse(null);
            if (objectId == null) continue;
            for (FieldClassification fc : objectStore.findFieldClassifications(objectId)) {
                if (fc == null || fc.fieldName() == null) continue;
                String renamed = physicalToOutput.get(fc.fieldName().toLowerCase(java.util.Locale.ROOT));
                if (renamed != null) {
                    byOutputName.merge(renamed, fc, DataMaskingService::stricter);
                } else {
                    for (String key : keys) {
                        if (key != null && key.equalsIgnoreCase(fc.fieldName())) byOutputName.merge(key, fc, DataMaskingService::stricter);
                    }
                }
            }
        }
        return new DataMaskingService.ColumnMapping(Map.copyOf(byOutputName));
    }

    /** 经数据集字段定义把物理字段名解析为输出列名（displayName），使改名/中文名列同样命中分级；无匹配的字段走物理名兜底。 */
    private static Map<String, String> resolveOutputNames(List<DatasetField> fields, List<String> outputKeys) {
        Map<String, String> physicalToOutput = new HashMap<>();
        if (fields == null) return physicalToOutput;
        for (DatasetField f : fields) {
            if (f == null || f.originName() == null || f.displayName() == null) continue;
            for (String key : outputKeys) {
                if (key != null && key.equalsIgnoreCase(f.displayName())) {
                    physicalToOutput.putIfAbsent(f.originName().toLowerCase(java.util.Locale.ROOT), key);
                }
            }
        }
        return physicalToOutput;
    }

    public List<DatasetField> parseSqlFields(long sourceId, String sqlText, List<SqlParam> sqlParams, Map<String, String> paramValues) {
        DataSourceDefinition def = dataSourceStore.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + sourceId));
        BiDialect dialect = BiDialect.fromSourceType(def.type());
        String bound = BiSqlGuard.validateAndBindSql(sqlText, dialect, sqlParams, paramValues);
        String limitedSql = dialect.wrapLimit(bound, 1);

        try (Connection conn = dataSourceProvider.get(sourceId).getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(1);
            try (ResultSet rs = stmt.executeQuery(limitedSql)) {
                ResultSetMetaData meta = rs.getMetaData();
                List<DatasetField> fields = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    String colName = meta.getColumnLabel(i);
                    if (colName == null || colName.isBlank()) {
                        colName = meta.getColumnName(i);
                    }
                    String type = BiDatasetModels.inferDataType(meta.getColumnTypeName(i));
                    String group = BiDatasetModels.inferFieldGroup(type);
                    fields.add(new DatasetField(null, null, colName, colName, type, group, false, null, true, i - 1));
                }
                return List.copyOf(fields);
            }
        } catch (Exception ex) {
            if (isTimeoutException(ex)) {
                throw new BiQueryTimeoutException(TIMEOUT_MESSAGE);
            }
            throw new IllegalArgumentException("解析 SQL 字段失败: " + sanitizeMessage(ex.getMessage(), List.of(def)));
        }
    }

    private List<Map<String, Object>> executeSingleSource(
            long sourceId,
            String finalSql,
            List<String> outputKeys,
            int maxRows) throws Exception {
        try (Connection conn = dataSourceProvider.get(sourceId).getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(maxRows);
            try (ResultSet rs = stmt.executeQuery(finalSql)) {
                return readRows(rs, outputKeys, maxRows);
            }
        }
    }

    private List<Map<String, Object>> executeFederated(
            String finalSql,
            Set<Long> sourceIds,
            List<BiDatasetSqlBuilder.CompiledSqlNode> sqlNodes,
            Map<Long, BiDialect> dialects,
            List<String> outputKeys,
            int maxRows) throws Exception {
        Properties props = new Properties();
        props.setProperty("caseSensitive", "false");
        props.setProperty("unquotedCasing", "TO_LOWER");
        props.setProperty("quoting", "BACK_TICK");
        try (Connection raw = DriverManager.getConnection("jdbc:calcite:", props);
             CalciteConnection calcite = raw.unwrap(CalciteConnection.class)) {
            SchemaPlus root = calcite.getRootSchema();
            if (sourceIds != null) {
                for (Long sourceId : sourceIds) {
                    DataSource ds = dataSourceProvider.get(sourceId);
                    String schemaName = "DS_" + sourceId;
                    root.add(schemaName, JdbcSchema.create(root, schemaName, ds, null, null));
                }
            }
            if (sqlNodes != null && !sqlNodes.isEmpty()) {
                SchemaPlus biSqlSchema = root.add("BI_SQL", new AbstractSchema());
                for (BiDatasetSqlBuilder.CompiledSqlNode sqlNode : sqlNodes) {
                    BiDialect nodeDialect = dialects.getOrDefault(sqlNode.sourceId(), BiDialect.POSTGRESQL);
                    biSqlSchema.add(sqlNode.nodeKey(), loadSqlNodeTable(sqlNode, nodeDialect));
                }
            }
            try (Statement stmt = calcite.createStatement()) {
                stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                stmt.setMaxRows(maxRows);
                try (ResultSet rs = stmt.executeQuery(finalSql)) {
                    return readRows(rs, outputKeys, maxRows);
                }
            }
        }
    }

    private Table loadSqlNodeTable(BiDatasetSqlBuilder.CompiledSqlNode sqlNode, BiDialect nodeDialect) throws Exception {
        String nodeSql = nodeDialect.wrapLimit(sqlNode.boundSql(), FEDERATED_SQL_NODE_LIMIT);
        try (Connection conn = dataSourceProvider.get(sqlNode.sourceId()).getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(FEDERATED_SQL_NODE_LIMIT);
            try (ResultSet rs = stmt.executeQuery(nodeSql)) {
                ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<ColumnSpec> specs = new ArrayList<>(colCount);
                for (int i = 1; i <= colCount; i++) {
                    String name = meta.getColumnLabel(i);
                    if (name == null || name.isBlank()) {
                        name = meta.getColumnName(i);
                    }
                    specs.add(new ColumnSpec(name, meta.getColumnType(i), meta.getPrecision(i), meta.getScale(i)));
                }
                List<Object[]> materialized = new ArrayList<>();
                while (rs.next()) {
                    Object[] row = new Object[colCount];
                    for (int i = 0; i < colCount; i++) {
                        row[i] = convertForCalcite(rs.getObject(i + 1), specs.get(i).jdbcType());
                    }
                    materialized.add(row);
                }
                return new MaterializedSqlTable(List.copyOf(specs), List.copyOf(materialized));
            }
        }
    }

    private record ColumnSpec(String name, int jdbcType, int precision, int scale) {}

    private static final class MaterializedSqlTable extends AbstractTable implements ScannableTable {
        private final List<ColumnSpec> columns;
        private final List<Object[]> rows;

        MaterializedSqlTable(List<ColumnSpec> columns, List<Object[]> rows) {
            this.columns = columns;
            this.rows = rows;
        }

        @Override
        public RelDataType getRowType(RelDataTypeFactory typeFactory) {
            RelDataTypeFactory.Builder builder = typeFactory.builder();
            for (ColumnSpec col : columns) {
                builder.add(col.name(), toRelDataType(typeFactory, col));
            }
            return builder.build();
        }

        @Override
        public Enumerable<Object[]> scan(DataContext root) {
            return Linq4j.asEnumerable(rows);
        }

        private static RelDataType toRelDataType(RelDataTypeFactory typeFactory, ColumnSpec col) {
            RelDataType base = switch (col.jdbcType()) {
                case Types.TINYINT -> typeFactory.createSqlType(SqlTypeName.TINYINT);
                case Types.SMALLINT -> typeFactory.createSqlType(SqlTypeName.SMALLINT);
                case Types.INTEGER -> typeFactory.createSqlType(SqlTypeName.INTEGER);
                case Types.BIGINT -> typeFactory.createSqlType(SqlTypeName.BIGINT);
                case Types.FLOAT, Types.REAL -> typeFactory.createSqlType(SqlTypeName.REAL);
                case Types.DOUBLE -> typeFactory.createSqlType(SqlTypeName.DOUBLE);
                case Types.DECIMAL, Types.NUMERIC -> col.precision() > 0
                        ? typeFactory.createSqlType(SqlTypeName.DECIMAL, col.precision(), Math.max(0, col.scale()))
                        : typeFactory.createSqlType(SqlTypeName.DECIMAL);
                case Types.BOOLEAN, Types.BIT -> typeFactory.createSqlType(SqlTypeName.BOOLEAN);
                case Types.DATE -> typeFactory.createSqlType(SqlTypeName.DATE);
                case Types.TIME, Types.TIME_WITH_TIMEZONE -> typeFactory.createSqlType(SqlTypeName.TIME);
                case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> typeFactory.createSqlType(SqlTypeName.TIMESTAMP);
                default -> typeFactory.createSqlType(SqlTypeName.VARCHAR);
            };
            return typeFactory.createTypeWithNullability(base, true);
        }
    }

    private static Object convertForCalcite(Object value, int jdbcType) {
        if (value == null) return null;
        return switch (jdbcType) {
            case Types.TINYINT -> value instanceof Number n ? n.byteValue() : Byte.valueOf(value.toString());
            case Types.SMALLINT -> value instanceof Number n ? n.shortValue() : Short.valueOf(value.toString());
            case Types.INTEGER -> value instanceof Number n ? n.intValue() : Integer.valueOf(value.toString());
            case Types.BIGINT -> value instanceof Number n ? n.longValue() : Long.valueOf(value.toString());
            case Types.FLOAT, Types.REAL -> value instanceof Number n ? n.floatValue() : Float.valueOf(value.toString());
            case Types.DOUBLE -> value instanceof Number n ? n.doubleValue() : Double.valueOf(value.toString());
            case Types.DECIMAL, Types.NUMERIC -> value instanceof BigDecimal bd ? bd : new BigDecimal(value.toString());
            case Types.BOOLEAN, Types.BIT -> value instanceof Boolean b ? b : Boolean.valueOf(value.toString());
            case Types.DATE -> {
                if (value instanceof Date d) yield (int) d.toLocalDate().toEpochDay();
                yield value;
            }
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> {
                if (value instanceof Time t) yield (int) (t.toLocalTime().toNanoOfDay() / 1_000_000L);
                yield value;
            }
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> {
                if (value instanceof Timestamp ts) yield ts.getTime();
                yield value;
            }
            default -> value instanceof String s ? s : value.toString();
        };
    }

    private static List<Map<String, Object>> readRows(ResultSet rs, List<String> outputKeys, int limit) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next() && rows.size() < limit) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < outputKeys.size(); i++) {
                row.put(outputKeys.get(i), rs.getObject(i + 1));
            }
            rows.add(row);
        }
        return List.copyOf(rows);
    }

    private static boolean isTimeoutException(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof SQLTimeoutException || cur instanceof TimeoutException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    static String sanitizeMessage(String message, List<DataSourceDefinition> defs) {
        if (message == null || message.isBlank()) {
            return "查询执行失败，请检查数据集配置或数据源连接";
        }
        String out = message
                .replaceAll("(?i)(password|passwd|pass|pwd|secret|token)\\s*[:=]\\s*('[^']*'|\"[^\"]*\"|[^;&\\s,)]+)", "$1=******")
                .replaceAll("://([^:/@\\s]+):([^/@\\s]+)@", "://$1:******@");
        if (defs != null) {
            for (DataSourceDefinition d : defs) {
                if (d != null && d.host() != null && d.host().length() >= 4) {
                    out = out.replace(d.host(), "[host]");
                }
            }
        }
        return out;
    }
}
