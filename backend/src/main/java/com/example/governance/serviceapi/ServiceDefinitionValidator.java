package com.example.governance.serviceapi;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.query.QueryLimits;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Validates service definitions, binds trusted object snapshots, and checks physical metadata. */
public final class ServiceDefinitionValidator {
    private static final String UNATTESTED_HASH = "0".repeat(64);
    private static final Set<String> OPERATORS = Set.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "CONTAINS", "STARTS_WITH");
    private static final Set<String> DIRECTIONS = Set.of("ASC", "DESC");
    private static final Set<String> PARAM_TYPES = Set.of("STRING", "INTEGER", "DECIMAL", "BOOLEAN", "DATE", "DATETIME");

    private final JdbcTemplate jdbc;
    private final DataSourceStore sources;
    private final ObjectStore objects;
    private final ObjectMetadata metadata;
    private final ServiceCredentialStore credentials;
    private final SqlDialectSupport dialectSupport;
    private final QueryLimits limits;

    public ServiceDefinitionValidator(
            JdbcTemplate jdbc,
            DataSourceStore sources,
            ObjectStore objects,
            ObjectMetadata metadata,
            ServiceCredentialStore credentials,
            SqlDialectSupport dialectSupport,
            QueryLimits limits) {
        this.jdbc = jdbc;
        this.sources = sources;
        this.objects = objects;
        this.metadata = metadata;
        this.credentials = credentials;
        this.dialectSupport = dialectSupport;
        this.limits = limits;
    }

    public static ServiceQueryCompiler.Engine engineFor(String sourceType) {
        if (sourceType == null) throw new IllegalArgumentException("数据源类型无效");
        return switch (sourceType) {
            case "MYSQL" -> ServiceQueryCompiler.Engine.MYSQL;
            case "POSTGRESQL" -> ServiceQueryCompiler.Engine.POSTGRESQL;
            case "ORACLE" -> ServiceQueryCompiler.Engine.ORACLE;
            case "SQLSERVER" -> ServiceQueryCompiler.Engine.SQLSERVER;
            default -> throw new IllegalArgumentException("不支持的数据源类型: " + sourceType);
        };
    }

    public ServiceDefinition buildDefinition(ServiceDraftInput input, boolean requireLiveAttestation) {
        if (input == null) throw new IllegalArgumentException("服务配置不能为空");
        String name = input.name() == null ? "" : input.name().trim();
        String description = input.description() == null ? "" : input.description().trim();
        if (name.isEmpty() || name.length() > 160 || description.length() > 1000) {
            throw new IllegalArgumentException("服务名称或描述无效");
        }
        String method = input.method();
        if (method == null || !List.of("GET", "POST").contains(method)) {
            throw new IllegalArgumentException("请求方式仅支持 GET 或 POST");
        }
        String path = ServicePath.require(input.path());
        String mode = input.mode();
        if (mode == null || !List.of("OBJECT", "SQL").contains(mode)) {
            throw new IllegalArgumentException("查询模式仅支持 OBJECT 或 SQL");
        }
        if (input.maxPageSize() < 1 || input.maxPageSize() > limits.maxRows()) {
            throw new IllegalArgumentException("每页最大行数须在 1 至 " + limits.maxRows() + " 之间");
        }
        if (input.objectIds() == null || input.objectIds().isEmpty() || input.objectIds().size() > 32) {
            throw new IllegalArgumentException("请至少选择一个已登记数据对象");
        }
        List<Long> uniqueIds = input.objectIds().stream().distinct().toList();
        if (uniqueIds.size() != input.objectIds().size() || uniqueIds.stream().anyMatch(id -> id == null || id < 1)) {
            throw new IllegalArgumentException("所选数据对象列表无效或包含重复项");
        }

        List<ObjectStore.Item> items = loadObjectsInLockOrder(uniqueIds);
        long sourceId = items.get(0).identity().sourceId();
        if (input.sourceId() > 0 && input.sourceId() != sourceId) {
            throw new IllegalArgumentException("所选数据源与数据对象不一致");
        }
        for (ObjectStore.Item item : items) {
            if (item.identity().sourceId() != sourceId) {
                throw new IllegalArgumentException("所选数据对象必须属于同一数据源");
            }
        }
        DataSourceDefinition source = sources.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在"));
        ServiceQueryCompiler.Engine engine = engineFor(source.type());

        List<ServiceInput.Parameter> params = validateParameters(input.parameters());
        Set<String> paramNames = new HashSet<>();
        params.forEach(p -> paramNames.add(p.name()));

        Map<Long, List<ObjectStore.Field>> registeredFields = new LinkedHashMap<>();
        for (ObjectStore.Item item : items) {
            registeredFields.put(item.id(), objects.fields(item.id()));
        }

        List<String> outputFields;
        List<ServiceDefinition.Condition> conditions;
        List<ServiceDefinition.Sort> sort;
        String sql;

        if ("OBJECT".equals(mode)) {
            if (items.size() != 1) {
                throw new IllegalArgumentException("单对象模式仅支持选择一个数据对象");
            }
            if (input.sql() != null && !input.sql().isBlank()) {
                throw new IllegalArgumentException("单对象模式不允许配置 SQL");
            }
            Set<String> fieldSet = fieldSet(registeredFields.get(items.get(0).id()));
            outputFields = validateOutputFields(input.outputFields(), fieldSet);
            conditions = validateConditions(input.conditions(), fieldSet, paramNames);
            sort = validateSort(input.sort(), fieldSet);
            sql = null;
        } else {
            if (input.conditions() != null && !input.conditions().isEmpty()) {
                throw new IllegalArgumentException("SQL 模式不支持单独配置条件列表");
            }
            if (input.sort() != null && !input.sort().isEmpty()) {
                throw new IllegalArgumentException("SQL 模式不支持单独配置排序列表");
            }
            if (input.sql() == null || input.sql().isBlank()) {
                throw new IllegalArgumentException("SQL 模式必须提供只读查询语句");
            }
            String defaultNamespace = engine == ServiceQueryCompiler.Engine.MYSQL
                    ? source.database()
                    : items.get(0).identity().schema();
            List<SqlReadOnlyValidator.AllowedTable> allowedTables = items.stream()
                    .map(item -> new SqlReadOnlyValidator.AllowedTable(
                            engine,
                            item.identity().catalog(),
                            item.identity().schema(),
                            item.identity().table(),
                            fieldSet(registeredFields.get(item.id()))))
                    .toList();
            SqlReadOnlyValidator.ValidatedSql validatedSql = SqlReadOnlyValidator.validate(
                    input.sql(), engine, defaultNamespace, allowedTables, paramNames);
            if (input.outputFields() != null && !input.outputFields().isEmpty()
                    && !input.outputFields().equals(validatedSql.outputColumns())) {
                throw new IllegalArgumentException("输出字段必须与 SQL 查询列一致");
            }
            outputFields = validatedSql.outputColumns();
            conditions = List.of();
            sort = List.of();
            sql = input.sql().trim();
        }

        var credView = credentials.view(sourceId);
        boolean attested = credView.isPresent() && credView.get().attested();
        if (requireLiveAttestation && !attested) {
            throw new IllegalStateException("请先配置并核验该数据源的服务只读凭据");
        }

        Map<Long, String> metadataHashes = computeMetadataHashes(sourceId, items, attested);
        List<ServiceDefinition.ObjectRef> refs = new ArrayList<>(items.size());
        for (ObjectStore.Item item : items) {
            refs.add(new ServiceDefinition.ObjectRef(
                    item.id(),
                    item.identity().sourceId(),
                    ObjectStore.identityHash(item.identity()),
                    item.version(),
                    metadataHashes.get(item.id())));
        }

        return new ServiceDefinition(
                name, description, method, path, mode, sourceId,
                List.copyOf(refs), outputFields, params, conditions, sort, sql, input.maxPageSize());
    }

    public ServiceDefinitionStore.Validated validateDraft(ServiceDefinition definition) {
        return validateInternal(definition, false);
    }

    public ServiceDefinitionStore.Validated validatePublish(ServiceDefinition definition) {
        return validateInternal(definition, true);
    }

    private ServiceDefinitionStore.Validated validateInternal(ServiceDefinition d, boolean forPublish) {
        if (d == null || d.name() == null || d.name().isBlank() || d.name().length() > 160
                || d.description() == null || d.description().length() > 1000
                || d.objects() == null || d.objects().isEmpty() || d.objects().size() > 32) {
            throw new IllegalArgumentException("服务定义无效");
        }
        ServicePath.require(d.path());
        if (d.method() == null || !List.of("GET", "POST").contains(d.method())) {
            throw new IllegalArgumentException("请求方式无效");
        }
        if (d.mode() == null || !List.of("OBJECT", "SQL").contains(d.mode())) {
            throw new IllegalArgumentException("查询模式无效");
        }
        if (d.maxPageSize() < 1 || d.maxPageSize() > limits.maxRows()) {
            throw new IllegalArgumentException("每页最大行数超出全局上限");
        }

        List<Long> objectIds = d.objects().stream().map(ServiceDefinition.ObjectRef::id).toList();
        if (new HashSet<>(objectIds).size() != objectIds.size() || objectIds.stream().anyMatch(id -> id < 1)) {
            throw new IllegalArgumentException("引用数据对象重复或无效");
        }
        List<ObjectStore.Item> items = loadObjectsInLockOrder(objectIds);
        Map<Long, ObjectStore.Item> byId = new HashMap<>();
        for (ObjectStore.Item item : items) byId.put(item.id(), item);

        long sourceId = d.sourceId();
        DataSourceDefinition source = sources.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在"));
        ServiceQueryCompiler.Engine engine = engineFor(source.type());

        if (forPublish && "SQL".equals(d.mode())) {
            dialectSupport.requireVerified(engine);
        }

        for (ServiceDefinition.ObjectRef ref : d.objects()) {
            ObjectStore.Item item = byId.get(ref.id());
            if (item == null || item.identity().sourceId() != sourceId || ref.sourceId() != sourceId) {
                throw new IllegalArgumentException("引用对象与数据源不一致");
            }
            if (!Objects.equals(ref.identityHash(), ObjectStore.identityHash(item.identity()))
                    || ref.version() != item.version()) {
                throw new IllegalStateException("所选数据对象结构或版本已变更，请重新保存草稿");
            }
        }

        List<ServiceInput.Parameter> params = validateParameters(d.parameters());
        Set<String> paramNames = new HashSet<>();
        params.forEach(p -> paramNames.add(p.name()));

        Map<Long, List<ObjectStore.Field>> registeredFields = new LinkedHashMap<>();
        for (ObjectStore.Item item : items) registeredFields.put(item.id(), objects.fields(item.id()));

        if ("OBJECT".equals(d.mode())) {
            if (items.size() != 1 || d.sql() != null) {
                throw new IllegalArgumentException("单对象模式配置无效");
            }
            Set<String> fieldSet = fieldSet(registeredFields.get(items.get(0).id()));
            validateOutputFields(d.outputFields(), fieldSet);
            validateConditions(d.conditions(), fieldSet, paramNames);
            validateSort(d.sort(), fieldSet);
        } else {
            if ((d.conditions() != null && !d.conditions().isEmpty())
                    || (d.sort() != null && !d.sort().isEmpty())
                    || d.sql() == null || d.sql().isBlank()) {
                throw new IllegalArgumentException("SQL 模式配置无效");
            }
            String defaultNamespace = engine == ServiceQueryCompiler.Engine.MYSQL
                    ? source.database()
                    : byId.get(objectIds.get(0)).identity().schema();
            List<SqlReadOnlyValidator.AllowedTable> allowedTables = objectIds.stream()
                    .map(byId::get)
                    .map(item -> new SqlReadOnlyValidator.AllowedTable(
                            engine,
                            item.identity().catalog(),
                            item.identity().schema(),
                            item.identity().table(),
                            fieldSet(registeredFields.get(item.id()))))
                    .toList();
            SqlReadOnlyValidator.ValidatedSql validatedSql = SqlReadOnlyValidator.validate(
                    d.sql(), engine, defaultNamespace, allowedTables, paramNames);
            if (!validatedSql.outputColumns().equals(d.outputFields())) {
                throw new IllegalArgumentException("输出字段与 SQL 查询列不一致");
            }
        }

        var credView = credentials.view(sourceId);
        boolean attested = credView.isPresent() && credView.get().attested();
        if (forPublish && !attested) {
            throw new IllegalStateException("数据源服务只读凭据未配置或未核验，禁止发布");
        }
        if (!attested) {
            for (ServiceDefinition.ObjectRef ref : d.objects()) {
                if (!UNATTESTED_HASH.equals(ref.metadataHash())) {
                    throw new IllegalStateException("凭据状态已失效，请重新核验凭据或保存草稿");
                }
            }
            return new ServiceDefinitionStore.Validated(d, 0);
        }

        List<ObjectStore.Item> orderedItems = objectIds.stream().map(byId::get).toList();
        Map<Long, String> hashes = computeMetadataHashes(sourceId, orderedItems, true);
        List<ServiceDefinition.ObjectRef> rebuiltRefs = new ArrayList<>(d.objects().size());
        for (ServiceDefinition.ObjectRef ref : d.objects()) {
            rebuiltRefs.add(new ServiceDefinition.ObjectRef(
                    ref.id(), ref.sourceId(), ref.identityHash(), ref.version(), hashes.get(ref.id())));
        }
        ServiceDefinition rebuilt = new ServiceDefinition(
                d.name(), d.description(), d.method(), d.path(), d.mode(), d.sourceId(),
                List.copyOf(rebuiltRefs), d.outputFields(), d.parameters(), d.conditions(),
                d.sort(), d.sql(), d.maxPageSize());
        return new ServiceDefinitionStore.Validated(rebuilt, credView.get().revision());
    }

    private List<ObjectStore.Item> loadObjectsInLockOrder(List<Long> objectIds) {
        List<Long> sorted = objectIds.stream().sorted().toList();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            for (Long id : sorted) {
                if (jdbc.queryForList("SELECT id FROM data_objects WHERE id=? FOR UPDATE", Long.class, id).isEmpty()) {
                    throw new IllegalArgumentException("数据对象不存在: " + id);
                }
            }
        }
        Map<Long, ObjectStore.Item> loaded = new HashMap<>();
        for (Long id : sorted) loaded.put(id, objects.find(id));
        return objectIds.stream().map(loaded::get).toList();
    }

    private Map<Long, String> computeMetadataHashes(long sourceId, List<ObjectStore.Item> items, boolean attested) {
        Map<Long, String> result = new HashMap<>();
        if (!attested) {
            for (ObjectStore.Item item : items) result.put(item.id(), UNATTESTED_HASH);
            return result;
        }
        try (Connection conn = credentials.open(sourceId)) {
            conn.setReadOnly(true);
            for (ObjectStore.Item item : items) {
                List<ObjectMetadata.Column> cols = metadata.columns(conn, item.identity());
                result.put(item.id(), ServiceColumnFingerprint.of(cols));
            }
            return result;
        } catch (SQLException | GeneralSecurityException ex) {
            throw new IllegalStateException("无法使用服务只读凭据读取物理列元数据: " + ex.getMessage(), ex);
        }
    }

    private static Set<String> fieldSet(List<ObjectStore.Field> fields) {
        Set<String> names = new HashSet<>();
        for (ObjectStore.Field f : fields) names.add(f.name());
        return names;
    }

    private static List<ServiceInput.Parameter> validateParameters(List<ServiceInput.Parameter> params) {
        List<ServiceInput.Parameter> list = params == null ? List.of() : params;
        if (list.size() > 100) throw new IllegalArgumentException("参数数量不能超过 100 个");
        Set<String> names = new HashSet<>();
        for (ServiceInput.Parameter p : list) {
            if (p == null || p.name() == null || !p.name().matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                    || Set.of("page", "size").contains(p.name())
                    || p.type() == null || !PARAM_TYPES.contains(p.type())
                    || !names.add(p.name())) {
                throw new IllegalArgumentException("参数定义无效或存在保留参数名 page/size");
            }
        }
        return List.copyOf(list);
    }

    private static List<String> validateOutputFields(List<String> output, Set<String> allowed) {
        if (output == null || output.isEmpty() || output.size() > 100) {
            throw new IllegalArgumentException("请选择 1 至 100 个返回字段");
        }
        if (new HashSet<>(output).size() != output.size() || !allowed.containsAll(output)) {
            throw new IllegalArgumentException("返回字段包含未登记字段或重复字段");
        }
        return List.copyOf(output);
    }

    private static List<ServiceDefinition.Condition> validateConditions(
            List<ServiceDefinition.Condition> conditions, Set<String> allowedFields, Set<String> paramNames) {
        List<ServiceDefinition.Condition> list = conditions == null ? List.of() : conditions;
        if (list.size() > 100) throw new IllegalArgumentException("查询条件数量超出上限");
        for (ServiceDefinition.Condition c : list) {
            if (c == null || c.field() == null || !allowedFields.contains(c.field())
                    || c.operator() == null || !OPERATORS.contains(c.operator())
                    || c.parameter() == null || !paramNames.contains(c.parameter())) {
                throw new IllegalArgumentException("查询条件字段、运算符或绑定参数无效");
            }
        }
        return List.copyOf(list);
    }

    private static List<ServiceDefinition.Sort> validateSort(List<ServiceDefinition.Sort> sort, Set<String> allowedFields) {
        List<ServiceDefinition.Sort> list = sort == null ? List.of() : sort;
        if (list.size() > 100) throw new IllegalArgumentException("排序规则数量超出上限");
        for (ServiceDefinition.Sort s : list) {
            if (s == null || s.field() == null || !allowedFields.contains(s.field())
                    || s.direction() == null || !DIRECTIONS.contains(s.direction())) {
                throw new IllegalArgumentException("排序字段或方向无效");
            }
        }
        return List.copyOf(list);
    }
}
