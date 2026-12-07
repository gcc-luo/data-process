package com.example.governance.askdata.engine;

import com.example.governance.bi.dataset.BiDatasetModels;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Recommends a visualization chart type and field mapping from query result shape and column types. */
public final class ChartRecommender {

    private ChartRecommender() {}

    /** Normalized column metadata (`TEXT`, `NUMBER`, `TIME`, `BOOLEAN`). */
    public record ColumnMeta(String name, String type) {}

    /** Recommended chart type and axis/series bindings. */
    public record ChartSpec(String chartType, String xField, List<String> yFields, String title) {}

    /** Recommends KPI, LINE, PIE, BAR, or TABLE based on column semantics and row cardinality. */
    public static ChartSpec recommend(List<ColumnMeta> columns, List<Map<String, Object>> rows) {
        List<ColumnMeta> safeCols = columns == null ? List.of() : columns;
        List<Map<String, Object>> safeRows = rows == null ? List.of() : rows;
        if (safeRows.isEmpty() || safeCols.isEmpty()) {
            return new ChartSpec("TABLE", null, List.of(), "数据明细");
        }

        List<ColumnMeta> timeCols = new ArrayList<>();
        List<ColumnMeta> numericCols = new ArrayList<>();
        List<ColumnMeta> textCols = new ArrayList<>();
        for (ColumnMeta col : safeCols) {
            if (col == null || col.name() == null || col.name().isBlank()) {
                continue;
            }
            String normalized = normalizeType(col.type());
            switch (normalized) {
                case "TIME" -> timeCols.add(col);
                case "NUMBER" -> numericCols.add(col);
                default -> textCols.add(col);
            }
        }

        if (safeRows.size() == 1 && numericCols.size() == 1 && timeCols.isEmpty() && textCols.isEmpty()) {
            String metric = numericCols.get(0).name();
            return new ChartSpec("KPI", null, List.of(metric), metric);
        }

        List<String> yFields = numericCols.stream().map(ColumnMeta::name).toList();
        if (!timeCols.isEmpty() && !yFields.isEmpty()) {
            String xField = timeCols.get(0).name();
            return new ChartSpec("LINE", xField, yFields, xField + " 趋势");
        }
        if (textCols.size() == 1 && yFields.size() == 1 && safeRows.size() <= 8) {
            String xField = textCols.get(0).name();
            return new ChartSpec("PIE", xField, yFields, yFields.get(0) + " 占比");
        }
        if (textCols.size() == 1 && !yFields.isEmpty()) {
            String xField = textCols.get(0).name();
            return new ChartSpec("BAR", xField, yFields, String.join(" / ", yFields));
        }
        return new ChartSpec("TABLE", null, List.of(), "数据明细");
    }

    private static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return "TEXT";
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        if (BiDatasetModels.DATA_TYPES.contains(upper)) {
            return upper;
        }
        return BiDatasetModels.inferDataType(upper);
    }
}
