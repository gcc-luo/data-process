package com.example.governance.bi.chart;

import com.example.governance.bi.chart.BiChartModels.ChartDataColumn;
import com.example.governance.bi.chart.BiChartModels.ChartDataRequest;
import com.example.governance.bi.chart.BiChartModels.ChartDataResult;
import com.example.governance.bi.chart.BiChartModels.FieldValuesRequest;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.dataobject.DataMaskingService;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Executes dynamic chart aggregation and field candidate-value queries against datasets. */
public class BiChartQueryEngine {
    private final BiDatasetStore datasetStore;
    private final BiQueryEngine queryEngine;

    public BiChartQueryEngine(BiDatasetStore datasetStore, BiQueryEngine queryEngine) {
        this.datasetStore = Objects.requireNonNull(datasetStore, "datasetStore");
        this.queryEngine = Objects.requireNonNull(queryEngine, "queryEngine");
    }

    public ChartDataResult queryChartData(ChartDataRequest request) {
        if (request == null || request.datasetId() == null) {
            throw new IllegalArgumentException("图表查询请求缺少数据集 ID");
        }
        if (request.queryConfig() == null) {
            throw new IllegalArgumentException("图表查询配置不能为空");
        }
        DatasetDetail dataset = loadDataset(request.datasetId());
        boolean federated = "FEDERATED".equals(BiDatasetModels.resolveMode(dataset.union()));
        BiQueryEngine.SourceContext ctx = queryEngine.resolveSourceContext(dataset.union());

        BiChartSqlBuilder.CompiledChartQuery compiled = BiChartSqlBuilder.build(
                dataset,
                request.queryConfig(),
                request.sqlParamValues(),
                request.extraFilters(),
                request.drillPath(),
                ctx.dialects(),
                federated);

        List<String> outputKeys = compiled.columns().stream()
                .map(ChartDataColumn::key)
                .toList();
        int maxRows = BiChartSqlBuilder.clampChartLimit(request.queryConfig().limit());

        long start = System.currentTimeMillis();
        DataMaskingService.ColumnMapping maskingMapping =
                queryEngine.resolveMaskingMapping(dataset.union(), dataset.fields(), outputKeys);
        List<Map<String, Object>> rows = queryEngine.executeRawSql(
                compiled.sql(),
                compiled.mode(),
                dataset.union().sourceId(),
                compiled.sourceIds(),
                compiled.sqlNodes(),
                ctx,
                outputKeys,
                maxRows,
                maskingMapping,
                BiQueryEngine.canViewPlaintext());
        return new ChartDataResult(
                compiled.columns(),
                rows,
                System.currentTimeMillis() - start,
                compiled.mode(),
                compiled.drillDepth(),
                compiled.activeDrillField());
    }

    public List<Object> queryFieldValues(FieldValuesRequest request) {
        if (request == null || request.datasetId() == null) {
            throw new IllegalArgumentException("字段候选值查询请求缺少数据集 ID");
        }
        DatasetDetail dataset = loadDataset(request.datasetId());
        boolean federated = "FEDERATED".equals(BiDatasetModels.resolveMode(dataset.union()));
        BiQueryEngine.SourceContext ctx = queryEngine.resolveSourceContext(dataset.union());

        BiChartSqlBuilder.CompiledChartQuery compiled = BiChartSqlBuilder.buildFieldValuesQuery(
                dataset,
                request.field(),
                request.keyword(),
                request.sqlParamValues(),
                request.limit(),
                ctx.dialects(),
                federated);

        String outputKey = compiled.columns().get(0).key();
        int maxRows = BiChartSqlBuilder.clampFieldValuesLimit(request.limit());

        List<Map<String, Object>> rows = queryEngine.executeRawSql(
                compiled.sql(),
                compiled.mode(),
                dataset.union().sourceId(),
                compiled.sourceIds(),
                compiled.sqlNodes(),
                ctx,
                List.of(outputKey),
                maxRows,
                queryEngine.resolveMaskingMapping(dataset.union(), dataset.fields(), List.of(outputKey)),
                BiQueryEngine.canViewPlaintext());
        return rows.stream().map(row -> row.get(outputKey)).toList();
    }

    private DatasetDetail loadDataset(long datasetId) {
        return datasetStore.find(datasetId)
                .orElseThrow(() -> new IllegalArgumentException("数据集不存在: " + datasetId));
    }
}
