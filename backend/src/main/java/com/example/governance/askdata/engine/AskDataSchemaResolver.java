package com.example.governance.askdata.engine;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiDatasetSqlBuilder;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiQueryEngine;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Resolves schema prompts and virtual-view SQL for both BI datasets and raw data sources. */
public class AskDataSchemaResolver {

    private static final int MAX_INSPECTED_TABLES = 10;

    public record ResolvedSchema(
            String targetName,
            BiDialect dialect,
            String schemaPrompt,
            String virtualViewSql,
            String mode) {}

    private final BiDatasetStore biDatasetStore;
    private final BiQueryEngine biQueryEngine;
    private final DataSourceStore dataSourceStore;
    private final DatabaseInspector inspector;

    public AskDataSchemaResolver(
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine,
            DataSourceStore dataSourceStore,
            DatabaseInspector inspector) {
        this.biDatasetStore = biDatasetStore;
        this.biQueryEngine = biQueryEngine;
        this.dataSourceStore = Objects.requireNonNull(dataSourceStore, "dataSourceStore");
        this.inspector = inspector;
    }

    public ResolvedSchema resolve(String targetType, long targetId) {
        return resolve(targetType, targetId, List.of());
    }

    public ResolvedSchema resolve(String targetType, long targetId, List<String> selectedTables) {
        if ("BI_DATASET".equalsIgnoreCase(targetType)) {
            return resolveBiDataset(targetId);
        }
        if ("DATA_SOURCE".equalsIgnoreCase(targetType)) {
            return resolveDataSource(targetId, selectedTables);
        }
        throw new IllegalArgumentException("不支持的查询目标类型: " + targetType);
    }

    public BiDialect resolveDataSourceDialect(long sourceId) {
        DataSourceDefinition def = dataSourceStore.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + sourceId));
        return BiDialect.fromSourceType(def.type());
    }

    /** Resolves the effective SQL dialect for either a BI_DATASET or DATA_SOURCE target. */
    public BiDialect resolveDialect(String targetType, long targetId) {
        if ("DATA_SOURCE".equalsIgnoreCase(targetType)) {
            return resolveDataSourceDialect(targetId);
        }
        if ("BI_DATASET".equalsIgnoreCase(targetType)) {
            if (biDatasetStore == null || biQueryEngine == null) {
                throw new IllegalStateException("BI 数据集解析组件未配置");
            }
            DatasetDetail dataset = biDatasetStore.find(targetId)
                    .orElseThrow(() -> new IllegalArgumentException("数据集不存在: " + targetId));
            String mode = BiDatasetModels.resolveMode(dataset.union());
            if ("FEDERATED".equals(mode)) {
                return BiDialect.CALCITE;
            }
            BiQueryEngine.SourceContext context = biQueryEngine.resolveSourceContext(dataset.union());
            return context.dialects().getOrDefault(dataset.union().sourceId(), BiDialect.POSTGRESQL);
        }
        throw new IllegalArgumentException("不支持的查询目标类型: " + targetType);
    }

    /** Returns all referenced data source definitions for host/credential sanitization. */
    public List<DataSourceDefinition> resolveSourceDefinitions(String targetType, long targetId) {
        if ("DATA_SOURCE".equalsIgnoreCase(targetType)) {
            return dataSourceStore.find(targetId).map(List::of).orElse(List.of());
        }
        if ("BI_DATASET".equalsIgnoreCase(targetType) && biDatasetStore != null) {
            return biDatasetStore.find(targetId)
                    .map(ds -> BiDatasetModels.flattenNodes(ds.union()).stream()
                            .map(BiDatasetModels.UnionNode::sourceId)
                            .filter(Objects::nonNull)
                            .distinct()
                            .map(id -> dataSourceStore.find(id).orElse(null))
                            .filter(Objects::nonNull)
                            .toList())
                    .orElse(List.of());
        }
        return List.of();
    }

    private ResolvedSchema resolveBiDataset(long datasetId) {
        if (biDatasetStore == null || biQueryEngine == null) {
            throw new IllegalStateException("BI 数据集解析组件未配置");
        }
        DatasetDetail dataset = biDatasetStore.find(datasetId)
                .orElseThrow(() -> new IllegalArgumentException("数据集不存在: " + datasetId));
        String mode = BiDatasetModels.resolveMode(dataset.union());
        boolean federated = "FEDERATED".equals(mode);
        BiQueryEngine.SourceContext context = biQueryEngine.resolveSourceContext(dataset.union());
        BiDialect dialect = federated
                ? BiDialect.CALCITE
                : context.dialects().getOrDefault(dataset.union().sourceId(), BiDialect.POSTGRESQL);

        BiDatasetSqlBuilder.CompiledQuery compiled = BiDatasetSqlBuilder.build(
                dataset.union(),
                dataset.sqlParams(),
                dataset.fields(),
                Map.of(),
                context.dialects(),
                federated);

        StringBuilder prompt = new StringBuilder();
        prompt.append("-- 数据集: ").append(dataset.name())
                .append(" (模式: ").append(mode)
                .append(", 方言: ").append(dialect.name()).append(")\n");
        if (dataset.description() != null && !dataset.description().isBlank()) {
            prompt.append("-- 描述: ").append(dataset.description().trim()).append("\n");
        }
        prompt.append("-- 请统一查询逻辑表 `dataset_view` (兼容别名 `bi_ds_").append(datasetId).append("`)\n");
        prompt.append("CREATE TABLE dataset_view (\n");

        List<DatasetField> checked = dataset.fields() == null
                ? List.of()
                : dataset.fields().stream().filter(f -> f != null && f.checked()).toList();
        for (int i = 0; i < checked.size(); i++) {
            DatasetField f = checked.get(i);
            String colName = (f.displayName() == null || f.displayName().isBlank())
                    ? f.originName()
                    : f.displayName().trim();
            prompt.append("  ").append(dialect.quote(colName))
                    .append(" ").append(f.dataType() != null ? f.dataType() : "TEXT");
            if (i < checked.size() - 1) {
                prompt.append(",");
            }
            prompt.append(" -- 分组: ").append(f.fieldGroup() != null ? f.fieldGroup() : "DIMENSION");
            if (f.originName() != null && !f.originName().isBlank() && !colName.equals(f.originName())) {
                prompt.append(", 原字段: ").append(f.originName());
            }
            if (f.isCalculated() && f.expression() != null && !f.expression().isBlank()) {
                prompt.append(", 计算表达式: ").append(f.expression().trim());
            }
            prompt.append("\n");
        }
        prompt.append(");");

        return new ResolvedSchema(dataset.name(), dialect, prompt.toString(), compiled.sql(), mode);
    }

    private ResolvedSchema resolveDataSource(long sourceId, List<String> selectedTables) {
        DataSourceDefinition def = dataSourceStore.find(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + sourceId));
        BiDialect dialect = BiDialect.fromSourceType(def.type());

        if (inspector == null) {
            return new ResolvedSchema(def.name(), dialect, "-- 数据源: " + def.name(), null, "DATA_SOURCE");
        }

        String password;
        try {
            password = dataSourceStore.passwordForExecution(sourceId);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("获取数据源凭据失败", ex);
        }

        List<DatabaseInspector.Table> discoveredTables;
        try {
            discoveredTables = inspector.tables(def, password, null, null);
        } catch (DatabaseInspector.InspectionException ex) {
            throw new IllegalStateException("读取数据源表列表失败: " + def.name(), ex);
        }

        List<DatabaseInspector.Table> targetTables = selectTargetTables(discoveredTables, selectedTables);
        StringBuilder prompt = new StringBuilder();
        prompt.append("-- 数据源: ").append(def.name())
                .append(" (类型: ").append(def.type())
                .append(", 数据库: ").append(def.database())
                .append(", 方言: ").append(dialect.name()).append(")\n");

        for (DatabaseInspector.Table table : targetTables) {
            List<DatabaseInspector.Column> cols = inspectColumnsQuietly(def, password, table);
            String tableRef = formatTableRef(dialect, table);
            prompt.append("CREATE TABLE ").append(tableRef).append(" (\n");
            for (int i = 0; i < cols.size(); i++) {
                DatabaseInspector.Column col = cols.get(i);
                prompt.append("  ").append(dialect.quote(col.name()))
                        .append(" ").append(col.type());
                if (col.size() > 0) {
                    prompt.append("(").append(col.size()).append(")");
                }
                if (!col.nullable()) {
                    prompt.append(" NOT NULL");
                }
                if (i < cols.size() - 1) {
                    prompt.append(",");
                }
                prompt.append("\n");
            }
            prompt.append(");\n");
        }

        return new ResolvedSchema(def.name(), dialect, prompt.toString().trim(), null, "DATA_SOURCE");
    }

    private List<DatabaseInspector.Table> selectTargetTables(
            List<DatabaseInspector.Table> discovered,
            List<String> selectedTables) {
        if (selectedTables == null || selectedTables.isEmpty()) {
            return discovered.stream().limit(MAX_INSPECTED_TABLES).toList();
        }
        Map<String, DatabaseInspector.Table> byName = new LinkedHashMap<>();
        Map<String, DatabaseInspector.Table> byQualified = new LinkedHashMap<>();
        for (DatabaseInspector.Table t : discovered) {
            byName.putIfAbsent(t.name().toLowerCase(Locale.ROOT), t);
            if (t.schema() != null && !t.schema().isBlank()) {
                byQualified.putIfAbsent((t.schema() + "." + t.name()).toLowerCase(Locale.ROOT), t);
            }
        }
        List<DatabaseInspector.Table> selected = new ArrayList<>();
        for (String req : selectedTables) {
            if (req == null || req.isBlank()) {
                continue;
            }
            String key = req.trim().toLowerCase(Locale.ROOT);
            DatabaseInspector.Table match = byQualified.get(key);
            if (match == null) {
                match = byName.get(key);
            }
            if (match == null) {
                int dot = req.indexOf('.');
                if (dot > 0 && dot < req.length() - 1) {
                    match = new DatabaseInspector.Table(null, req.substring(0, dot).trim(), req.substring(dot + 1).trim(), "TABLE");
                } else {
                    match = new DatabaseInspector.Table(null, null, req.trim(), "TABLE");
                }
            }
            selected.add(match);
            if (selected.size() >= MAX_INSPECTED_TABLES) {
                break;
            }
        }
        return selected;
    }

    private List<DatabaseInspector.Column> inspectColumnsQuietly(
            DataSourceDefinition def,
            String password,
            DatabaseInspector.Table table) {
        try {
            return inspector.columns(def, password, table.catalog(), table.schema(), table.name());
        } catch (DatabaseInspector.InspectionException ex) {
            return List.of();
        }
    }

    private static String formatTableRef(BiDialect dialect, DatabaseInspector.Table table) {
        if (table.schema() != null && !table.schema().isBlank()) {
            return dialect.qualifyTable(table.schema(), table.name());
        }
        return dialect.quote(table.name());
    }
}
