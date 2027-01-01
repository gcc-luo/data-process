package com.example.governance.serviceapi;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.FieldClassification;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.query.QueryLimits;
import org.springframework.security.core.context.SecurityContextHolder;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Executes read-only object and validated SQL queries over configured data source connections. */
public final class ServiceQueryExecutor {
    public static final class QueryTimeoutException extends RuntimeException {
        public QueryTimeoutException(String message, Throwable cause) { super(message, cause); }
    }
    public static final class QueryExecutionException extends RuntimeException {
        public QueryExecutionException(String message, Throwable cause) { super(message, cause); }
    }
    public static final class MetadataDriftException extends IllegalStateException {
        public MetadataDriftException(String message) { super(message); }
    }
    public record Result(List<Map<String, Object>> data, int page, int size, Long total) {}

    private final DataSourceStore sources;
    private final ObjectStore objects;
    private final ObjectMetadata metadata;
    private final ExecutionDataSourceProvider connections;
    private final SqlDialectSupport dialectSupport;
    private final QueryLimits limits;
    private final DataMaskingService masking;

    public ServiceQueryExecutor(
            DataSourceStore sources,
            ObjectStore objects,
            ObjectMetadata metadata,
            ExecutionDataSourceProvider connections,
            SqlDialectSupport dialectSupport,
            QueryLimits limits,
            DataMaskingService masking) {
        this.sources = sources;
        this.objects = objects;
        this.metadata = metadata;
        this.connections = connections;
        this.dialectSupport = dialectSupport;
        this.limits = limits;
        this.masking = masking;
    }

    public Result execute(ServiceDefinition definition, ServiceInput.Parsed request) {
        if (definition == null || request == null) throw new IllegalArgumentException("执行参数不能为空");
        DataSourceDefinition source = sources.find(definition.sourceId())
                .orElseThrow(() -> new MetadataDriftException("数据源不存在"));
        ServiceQueryCompiler.Engine engine = ServiceDefinitionValidator.engineFor(source.type());
        if ("SQL".equals(definition.mode())) dialectSupport.requireVerified(engine);

        try (QueryLimits.Permit ignored = limits.acquire();
             Connection conn = connections.get(definition.sourceId()).getConnection()) {
            conn.setReadOnly(true);
            conn.setAutoCommit(false);
            try {
                Map<Long, Set<String>> liveColumnsByObject = verifyObjectsAndMetadata(conn, definition);
                boolean canViewPlaintext = canViewPlaintext();
                if ("OBJECT".equals(definition.mode())) {
                    return executeObjectQuery(conn, engine, definition, request, liveColumnsByObject, canViewPlaintext);
                }
                return executeSqlQuery(conn, engine, source, definition, request, liveColumnsByObject, canViewPlaintext);
            } finally {
                try { conn.rollback(); } catch (SQLException ignoreRollback) {}
            }
        } catch (MetadataDriftException | IllegalArgumentException | SqlDialectSupport.SqlDialectUnverifiedException ex) {
            throw ex;
        } catch (SQLTimeoutException ex) {
            throw new QueryTimeoutException("服务查询超时", ex);
        } catch (SQLException | GeneralSecurityException ex) {
            throw new QueryExecutionException("服务查询执行失败", ex);
        } catch (IllegalStateException ex) {
            throw new MetadataDriftException(ex.getMessage());
        }
    }

    private Map<Long, Set<String>> verifyObjectsAndMetadata(Connection conn, ServiceDefinition definition) throws SQLException {
        Map<Long, Set<String>> result = new HashMap<>();
        for (ServiceDefinition.ObjectRef ref : definition.objects()) {
            ObjectStore.Item item = objects.find(ref.id());
            if (item.identity().sourceId() != definition.sourceId()
                    || !Objects.equals(ref.identityHash(), ObjectStore.identityHash(item.identity()))
                    || ref.version() != item.version()) {
                throw new MetadataDriftException("服务引用的数据对象已变更");
            }
            List<ObjectMetadata.Column> cols = metadata.columns(conn, item.identity());
            String liveHash = ServiceColumnFingerprint.of(cols);
            if (!Objects.equals(ref.metadataHash(), liveHash)) {
                throw new MetadataDriftException("物理表字段结构已变更，请重新发布服务");
            }
            result.put(ref.id(), cols.stream().map(ObjectMetadata.Column::name).collect(java.util.stream.Collectors.toUnmodifiableSet()));
        }
        return result;
    }

    private Result executeObjectQuery(
            Connection conn,
            ServiceQueryCompiler.Engine engine,
            ServiceDefinition def,
            ServiceInput.Parsed request,
            Map<Long, Set<String>> liveColumnsByObject,
            boolean canViewPlaintext) throws SQLException {
        ServiceDefinition.ObjectRef ref = def.objects().get(0);
        ObjectStore.Item item = objects.find(ref.id());
        Set<String> cols = liveColumnsByObject.get(ref.id());
        ServiceQueryCompiler.Table table = new ServiceQueryCompiler.Table(
                engine, item.identity().catalog(), item.identity().schema(), item.identity().table(), cols);
        ServiceQueryCompiler.Query query = ServiceQueryCompiler.compile(
                table, def.outputFields(), def.conditions(), def.sort(), request);

        long total;
        try (PreparedStatement countStmt = prepare(conn, query.countSql(), query.countValues());
             ResultSet rs = countStmt.executeQuery()) {
            total = rs.next() ? rs.getLong(1) : 0L;
        }
        List<Map<String, Object>> rows = runPaged(conn, query.pageSql(), query.pageValues(), query.columns());
        rows = maskRows(rows, query.columns(), def.objects(), canViewPlaintext);
        return new Result(rows, request.page(), request.size(), total);
    }

    private Result executeSqlQuery(
            Connection conn,
            ServiceQueryCompiler.Engine engine,
            DataSourceDefinition source,
            ServiceDefinition def,
            ServiceInput.Parsed request,
            Map<Long, Set<String>> liveColumnsByObject,
            boolean canViewPlaintext) throws SQLException {
        List<SqlReadOnlyValidator.AllowedTable> allowed = new ArrayList<>();
        ObjectStore.Item firstItem = null;
        for (ServiceDefinition.ObjectRef ref : def.objects()) {
            ObjectStore.Item item = objects.find(ref.id());
            if (firstItem == null) firstItem = item;
            allowed.add(new SqlReadOnlyValidator.AllowedTable(
                    engine, item.identity().catalog(), item.identity().schema(),
                    item.identity().table(), liveColumnsByObject.get(ref.id())));
        }
        String defaultNs = engine == ServiceQueryCompiler.Engine.MYSQL
                ? source.database()
                : Objects.requireNonNull(firstItem).identity().schema();
        Set<String> paramNames = def.parameters().stream()
                .map(ServiceInput.Parameter::name)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        SqlReadOnlyValidator.ValidatedSql validated = SqlReadOnlyValidator.validate(
                def.sql(), engine, defaultNs, allowed, paramNames);
        SqlReadOnlyValidator.CompiledQuery compiled = SqlReadOnlyValidator.compilePaged(validated, engine, request);
        List<Map<String, Object>> rows = runPaged(conn, compiled.pageSql(), compiled.pageValues(), compiled.columns());
        rows = maskRows(rows, compiled.columns(), def.objects(), canViewPlaintext);
        return new Result(rows, request.page(), request.size(), null);
    }

    private List<Map<String, Object>> runPaged(Connection conn, String sql, List<Object> values, List<String> columns) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = prepare(conn, sql, values);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 0; i < columns.size(); i++) {
                    row.put(columns.get(i), normalizeValue(rs.getObject(i + 1)));
                }
                rows.add(row);
            }
        }
        return List.copyOf(rows);
    }

    /** 结果层脱敏：按输出列名匹配引用对象的分级配置；未匹配列原样，列结构与行数不变。 */
    List<Map<String, Object>> maskRows(
            List<Map<String, Object>> rows, List<String> columns, List<ServiceDefinition.ObjectRef> refs, boolean canViewPlaintext) {
        Map<String, FieldClassification> byOutputName = new HashMap<>();
        for (ServiceDefinition.ObjectRef ref : refs) {
            for (FieldClassification fc : objects.findFieldClassifications(ref.id())) {
                if (fc == null || fc.fieldName() == null) continue;
                for (String column : columns) {
                    if (column != null && column.equalsIgnoreCase(fc.fieldName())) byOutputName.merge(column, fc, DataMaskingService::stricter);
                }
            }
        }
        return masking.mask(rows, new DataMaskingService.ColumnMapping(Map.copyOf(byOutputName)), canViewPlaintext).rows();
    }

    private static boolean canViewPlaintext() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> "data.mask.view_plaintext".equals(a.getAuthority()));
    }

    private PreparedStatement prepare(Connection conn, String sql, List<Object> values) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(sql);
        ps.setQueryTimeout(limits.timeoutSeconds());
        for (int i = 0; i < values.size(); i++) {
            ps.setObject(i + 1, values.get(i));
        }
        return ps;
    }

    private static Object normalizeValue(Object value) {
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().toString();
        if (value instanceof java.sql.Date d) return d.toLocalDate().toString();
        return value;
    }
}
