package com.example.governance.bi.chart;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Domain records and constants for BI charts and dashboards. */
public final class BiChartModels {
    private BiChartModels() {}

    public static final Set<String> CHART_TYPES = Set.of(
            "BAR", "STACKED_BAR", "HORIZONTAL_BAR",
            "LINE", "AREA",
            "PIE", "DONUT",
            "SCATTER", "RADAR", "FUNNEL", "GAUGE", "DUAL_AXIS",
            "KPI", "TABLE", "PIVOT",
            "SCROLL_TABLE", "LIQUID", "MAP");

    public static final Set<String> AGGREGATIONS = Set.of(
            "SUM", "AVG", "COUNT", "COUNT_DISTINCT", "MIN", "MAX");

    public static final Set<String> DATE_GRANULARITIES = Set.of(
            "RAW", "YEAR", "MONTH", "DAY");

    public static final Set<String> FILTER_OPS = Set.of(
            "EQ", "NE", "GT", "GTE", "LT", "LTE",
            "IN", "NOT_IN", "LIKE", "BETWEEN",
            "IS_NULL", "IS_NOT_NULL");

    public static final Set<String> SORT_DIRECTIONS = Set.of("ASC", "DESC");
    public static final Set<String> COLUMN_ROLES = Set.of("DIMENSION", "SERIES", "MEASURE");
    public static final Set<String> DASHBOARD_STATUSES = Set.of("DRAFT", "PUBLISHED");

    public record DimensionField(String field, String alias, String dateGranularity) {
        public DimensionField {
            field = field == null ? null : field.trim();
            alias = (alias == null || alias.isBlank()) ? field : alias.trim();
            dateGranularity = (dateGranularity == null || dateGranularity.isBlank())
                    ? "RAW"
                    : dateGranularity.trim().toUpperCase(Locale.ROOT);
        }
    }

    public record MeasureField(String field, String alias, String aggregation) {
        public MeasureField {
            field = field == null ? null : field.trim();
            alias = (alias == null || alias.isBlank()) ? field : alias.trim();
            aggregation = (aggregation == null || aggregation.isBlank())
                    ? null
                    : aggregation.trim().toUpperCase(Locale.ROOT);
        }

        /** Resolve effective aggregation, defaulting to SUM for numeric fields and COUNT otherwise. */
        public String resolveAggregation(String fieldDataType) {
            if (aggregation != null) {
                return aggregation;
            }
            return "NUMBER".equalsIgnoreCase(fieldDataType) ? "SUM" : "COUNT";
        }
    }

    public record FilterCondition(String field, String operator, List<String> values) {
        public FilterCondition {
            field = field == null ? null : field.trim();
            operator = operator == null ? null : operator.trim().toUpperCase(Locale.ROOT);
            values = values == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(values));
        }
    }

    public record SortRule(String field, String direction) {
        public SortRule {
            field = field == null ? null : field.trim();
            direction = (direction == null || direction.isBlank())
                    ? "ASC"
                    : direction.trim().toUpperCase(Locale.ROOT);
        }
    }

    public record DrillStep(String field, String value) {
        public DrillStep {
            field = field == null ? null : field.trim();
        }
    }

    public record ChartQueryConfig(
            List<DimensionField> dimensions,
            List<DimensionField> seriesFields,
            List<MeasureField> measures,
            List<FilterCondition> filters,
            List<SortRule> sorts,
            List<String> drillFields,
            Boolean rawMode,
            Integer limit) {
        public ChartQueryConfig {
            dimensions = safeList(dimensions);
            seriesFields = safeList(seriesFields);
            measures = safeList(measures);
            filters = safeList(filters);
            sorts = safeList(sorts);
            drillFields = safeList(drillFields);
        }
    }

    public record ChartDataRequest(
            Long datasetId,
            ChartQueryConfig queryConfig,
            Map<String, String> sqlParamValues,
            List<FilterCondition> extraFilters,
            List<DrillStep> drillPath) {
        public ChartDataRequest {
            sqlParamValues = sqlParamValues == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(sqlParamValues));
            extraFilters = safeList(extraFilters);
            drillPath = safeList(drillPath);
        }
    }

    public record ChartDataColumn(String key, String label, String dataType, String role) {}

    public record ChartDataResult(
            List<ChartDataColumn> columns,
            List<Map<String, Object>> rows,
            long totalElapsedMs,
            String executedMode,
            int drillDepth,
            String activeDrillField) {
        public ChartDataResult {
            columns = safeList(columns);
            rows = safeList(rows);
        }
    }

    public record FieldValuesRequest(
            Long datasetId,
            String field,
            String keyword,
            Map<String, String> sqlParamValues,
            Integer limit) {
        public FieldValuesRequest {
            sqlParamValues = sqlParamValues == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(sqlParamValues));
        }
    }

    public record TreeNode(
            long id,
            Long parentId,
            String name,
            String nodeType,
            int sortOrder,
            Long dashboardId,
            String status,
            Instant updatedAt) {}

    public record ChartDetail(
            long id,
            long dashboardId,
            long datasetId,
            String name,
            String chartType,
            JsonNode queryConfig,
            JsonNode styleConfig,
            Instant createdAt,
            Instant updatedAt) {}

    public record SaveChartRequest(
            Long dashboardId,
            Long datasetId,
            String name,
            String chartType,
            JsonNode queryConfig,
            JsonNode styleConfig) {}

    public record DashboardDetail(
            long id,
            long groupId,
            Long parentId,
            String name,
            String description,
            String status,
            JsonNode canvasStyle,
            JsonNode layout,
            List<ChartDetail> charts,
            Instant createdAt,
            Instant updatedAt) {
        public DashboardDetail {
            charts = safeList(charts);
        }
    }

    public record SaveDashboardRequest(
            Long parentId,
            String name,
            String description,
            JsonNode canvasStyle,
            JsonNode layout) {}

    private static <T> List<T> safeList(List<T> input) {
        return input == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(input));
    }
}
