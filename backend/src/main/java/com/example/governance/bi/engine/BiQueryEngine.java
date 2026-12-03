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
import org.apache.calcite.adapter.jdbc.JdbcSchema;
import org.apache.calcite.jdbc.CalciteConnection;
import org.apache.calcite.schema.SchemaPlus;

import javax.sql.DataSource;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Dual-path query engine: single-source pushdown and Apache Calcite federated execution. */
public class BiQueryEngine {
    @FunctionalInterface
    public interface DataSourceLookup {
        DataSource get(long sourceId) throws GeneralSecurityException;
    }

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 1000;
    private static final int QUERY_TIMEOUT_SECONDS = 30;

    private final DataSourceStore dataSourceStore;
    private final DataSourceLookup dataSourceProvider;

    public BiQueryEngine(DataSourceStore dataSourceStore, ExecutionDataSourceProvider dataSourceProvider) {
        this(dataSourceStore, dataSourceProvider::get);
    }

    public BiQueryEngine(DataSourceStore dataSourceStore, DataSourceLookup dataSourceProvider) {
        this.dataSourceStore = dataSourceStore;
        this.dataSourceProvider = dataSourceProvider;
    }

    static int clampLimit(Integer limit) {
        if (limit == null) return DEFAULT_LIMIT;
        return Math.max(1, Math.min(MAX_LIMIT, limit));
    }

    public PreviewResult preview(PreviewRequest request) {
        if (request == null || request.union() == null) {
            throw new IllegalArgumentException("预览请求缺少数据集关联定义");
        }
        int limit = clampLimit(request.limit());
        String mode = BiDatasetModels.resolveMode(request.union());
        boolean federated = "FEDERATED".equals(mode);

        List<UnionNode> nodes = BiDatasetModels.flattenNodes(request.union());
        Map<Long, BiDialect> dialects = new HashMap<>();
        List<DataSourceDefinition> definitions = new ArrayList<>();
        for (UnionNode node : nodes) {
            DataSourceDefinition def = dataSourceStore.find(node.sourceId())
                    .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + node.sourceId()));
            definitions.add(def);
            dialects.put(node.sourceId(), BiDialect.fromSourceType(def.type()));
        }

        BiDatasetSqlBuilder.CompiledQuery compiled = BiDatasetSqlBuilder.build(
                request.union(),
                request.sqlParams(),
                request.fields(),
                request.paramValues(),
                dialects,
                federated);

        long start = System.currentTimeMillis();
        try {
            List<Map<String, Object>> rows = federated
                    ? executeFederated(compiled, limit)
                    : executeSingleSource(request.union().sourceId(), dialects.get(request.union().sourceId()), compiled, limit);
            return new PreviewResult(compiled.columns(), rows, System.currentTimeMillis() - start, mode);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(sanitizeMessage(ex.getMessage(), definitions), ex);
        }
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
            throw new IllegalArgumentException("解析 SQL 字段失败: " + sanitizeMessage(ex.getMessage(), List.of(def)));
        }
    }

    private List<Map<String, Object>> executeSingleSource(
            long sourceId,
            BiDialect dialect,
            BiDatasetSqlBuilder.CompiledQuery compiled,
            int limit) throws Exception {
        String finalSql = dialect.wrapLimit(compiled.sql(), limit);
        try (Connection conn = dataSourceProvider.get(sourceId).getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            stmt.setMaxRows(limit);
            try (ResultSet rs = stmt.executeQuery(finalSql)) {
                return readRows(rs, compiled.columns(), limit);
            }
        }
    }

    private List<Map<String, Object>> executeFederated(BiDatasetSqlBuilder.CompiledQuery compiled, int limit) throws Exception {
        Properties props = new Properties();
        props.setProperty("caseSensitive", "false");
        props.setProperty("unquotedCasing", "TO_LOWER");
        props.setProperty("quoting", "BACK_TICK");
        try (Connection raw = DriverManager.getConnection("jdbc:calcite:", props);
             CalciteConnection calcite = raw.unwrap(CalciteConnection.class)) {
            SchemaPlus root = calcite.getRootSchema();
            for (Long sourceId : compiled.sourceIds()) {
                DataSource ds = dataSourceProvider.get(sourceId);
                String schemaName = "DS_" + sourceId;
                root.add(schemaName, JdbcSchema.create(root, schemaName, ds, null, null));
            }
            String finalSql = BiDialect.CALCITE.wrapLimit(compiled.sql(), limit);
            try (Statement stmt = calcite.createStatement()) {
                stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                stmt.setMaxRows(limit);
                try (ResultSet rs = stmt.executeQuery(finalSql)) {
                    return readRows(rs, compiled.columns(), limit);
                }
            }
        }
    }

    private static List<Map<String, Object>> readRows(ResultSet rs, List<PreviewColumn> columns, int limit) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next() && rows.size() < limit) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                row.put(columns.get(i).displayName(), rs.getObject(i + 1));
            }
            rows.add(row);
        }
        return List.copyOf(rows);
    }

    static String sanitizeMessage(String message, List<DataSourceDefinition> defs) {
        if (message == null || message.isBlank()) {
            return "查询执行失败，请检查数据集配置或数据源连接";
        }
        String out = message.replaceAll("(?i)(password|passwd|pwd)(\\s*[:=]\\s*)[^;&\\s,)'\"]+", "$1$2******");
        if (defs != null) {
            for (DataSourceDefinition d : defs) {
                if (d != null && d.host() != null && !d.host().isBlank()) {
                    out = out.replace(d.host(), "[host]");
                }
            }
        }
        return out;
    }
}
