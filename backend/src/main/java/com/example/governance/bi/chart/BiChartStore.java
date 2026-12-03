package com.example.governance.bi.chart;

import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.SaveChartRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Persists BI chart definitions attached to dashboards. */
public class BiChartStore {
    private static final int MAX_CHART_NAME_LENGTH = 160;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;

    public BiChartStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.tx = null;
        this.mapper = Objects.requireNonNull(mapper);
    }

    public BiChartStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager));
        this.mapper = Objects.requireNonNull(mapper);
    }

    public List<ChartDetail> listByDashboard(long dashboardId) {
        if (dashboardId < 1) {
            return List.of();
        }
        return jdbc.query(
                "SELECT id, dashboard_id, dataset_id, name, chart_type, query_config_json, style_config_json, "
                        + "created_at, updated_at "
                        + "FROM bi_charts WHERE dashboard_id=? ORDER BY id ASC",
                (rs, row) -> mapRow(
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7),
                        rs.getTimestamp(8),
                        rs.getTimestamp(9)),
                dashboardId);
    }

    public Optional<ChartDetail> find(long chartId) {
        if (chartId < 1) {
            return Optional.empty();
        }
        List<ChartDetail> rows = jdbc.query(
                "SELECT id, dashboard_id, dataset_id, name, chart_type, query_config_json, style_config_json, "
                        + "created_at, updated_at "
                        + "FROM bi_charts WHERE id=?",
                (rs, row) -> mapRow(
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getString(7),
                        rs.getTimestamp(8),
                        rs.getTimestamp(9)),
                chartId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public long create(SaveChartRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("图表请求不能为空");
        }
        if (req.dashboardId() == null || req.dashboardId() < 1) {
            throw new IllegalArgumentException("仪表板 ID 无效");
        }
        ValidatedChart validated = validateFields(req);
        long dashboardId = req.dashboardId();

        Long id = inTx(() -> {
            assertDashboardExists(dashboardId);
            assertDatasetExists(validated.datasetId());
            var key = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO bi_charts(dashboard_id, dataset_id, name, chart_type, "
                                + "query_config_json, style_config_json) VALUES (?, ?, ?, ?, ?, ?)",
                        new String[]{"id"});
                st.setLong(1, dashboardId);
                st.setLong(2, validated.datasetId());
                st.setString(3, validated.name());
                st.setString(4, validated.chartType());
                st.setString(5, validated.queryConfigJson());
                st.setString(6, validated.styleConfigJson());
                return st;
            }, key);
            Number generated = key.getKey();
            if (generated == null) {
                throw new IllegalStateException("图表 ID 生成失败");
            }
            return generated.longValue();
        });
        return Objects.requireNonNull(id);
    }

    public boolean update(long chartId, SaveChartRequest req) {
        if (chartId < 1) {
            throw new IllegalArgumentException("图表 ID 无效");
        }
        if (req == null) {
            throw new IllegalArgumentException("图表请求不能为空");
        }
        ValidatedChart validated = validateFields(req);
        Boolean updated = inTx(() -> {
            Integer existing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM bi_charts WHERE id=?", Integer.class, chartId);
            if (existing == null || existing == 0) {
                return false;
            }
            assertDatasetExists(validated.datasetId());
            return jdbc.update(
                    "UPDATE bi_charts SET dataset_id=?, name=?, chart_type=?, "
                            + "query_config_json=?, style_config_json=?, updated_at=CURRENT_TIMESTAMP "
                            + "WHERE id=?",
                    validated.datasetId(),
                    validated.name(),
                    validated.chartType(),
                    validated.queryConfigJson(),
                    validated.styleConfigJson(),
                    chartId) == 1;
        });
        return Boolean.TRUE.equals(updated);
    }

    public boolean delete(long chartId) {
        if (chartId < 1) {
            throw new IllegalArgumentException("图表 ID 无效");
        }
        return jdbc.update("DELETE FROM bi_charts WHERE id=?", chartId) == 1;
    }

    private record ValidatedChart(
            long datasetId,
            String name,
            String chartType,
            String queryConfigJson,
            String styleConfigJson) {}

    private ValidatedChart validateFields(SaveChartRequest req) {
        if (req.datasetId() == null || req.datasetId() < 1) {
            throw new IllegalArgumentException("数据集 ID 无效");
        }
        String cleanName = req.name() == null ? "" : req.name().trim();
        if (cleanName.isEmpty() || cleanName.length() > MAX_CHART_NAME_LENGTH) {
            throw new IllegalArgumentException("图表名称不能为空且不超过 " + MAX_CHART_NAME_LENGTH + " 字");
        }
        String chartType = req.chartType() == null ? "" : req.chartType().trim().toUpperCase(Locale.ROOT);
        if (!BiChartModels.CHART_TYPES.contains(chartType)) {
            throw new IllegalArgumentException("不支持的图表类型: " + req.chartType());
        }
        return new ValidatedChart(
                req.datasetId(),
                cleanName,
                chartType,
                writeJsonOrDefault(req.queryConfig()),
                writeJsonOrDefault(req.styleConfig()));
    }

    private void assertDashboardExists(long dashboardId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bi_dashboards WHERE id=?", Integer.class, dashboardId);
        if (count == null || count == 0) {
            throw new IllegalArgumentException("仪表板不存在: " + dashboardId);
        }
    }

    private void assertDatasetExists(long datasetId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bi_datasets WHERE id=?", Integer.class, datasetId);
        if (count == null || count == 0) {
            throw new IllegalArgumentException("数据集不存在: " + datasetId);
        }
    }

    private <T> T inTx(Supplier<T> action) {
        if (tx == null) {
            return action.get();
        }
        return tx.execute(status -> action.get());
    }

    private ChartDetail mapRow(
            long id,
            long dashboardId,
            long datasetId,
            String name,
            String chartType,
            String queryConfigJson,
            String styleConfigJson,
            Timestamp createdTs,
            Timestamp updatedTs) {
        return new ChartDetail(
                id,
                dashboardId,
                datasetId,
                name,
                chartType,
                readJsonObject(queryConfigJson, "图表查询配置"),
                readJsonObject(styleConfigJson, "图表样式配置"),
                createdTs == null ? null : createdTs.toInstant(),
                updatedTs == null ? null : updatedTs.toInstant());
    }

    private String writeJsonOrDefault(JsonNode node) {
        if (node == null || node.isNull()) {
            return "{}";
        }
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("序列化图表配置失败", ex);
        }
    }

    private JsonNode readJsonObject(String json, String label) {
        if (json == null || json.isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析" + label + "失败", ex);
        }
    }
}
