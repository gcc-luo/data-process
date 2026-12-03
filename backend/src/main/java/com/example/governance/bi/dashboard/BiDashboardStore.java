package com.example.governance.bi.dashboard;

import com.example.governance.bi.chart.BiChartModels;
import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartModels.SaveDashboardRequest;
import com.example.governance.bi.chart.BiChartStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** Persists BI dashboard definitions, layout metadata, and publish states. */
public class BiDashboardStore {
    private static final int MAX_DASHBOARD_NAME_LENGTH = 160;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final BiDashboardGroupStore groupStore;
    private final BiChartStore chartStore;

    public BiDashboardStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        this(
                jdbc,
                txManager,
                mapper,
                new BiDashboardGroupStore(jdbc, txManager),
                new BiChartStore(jdbc, txManager, mapper));
    }

    public BiDashboardStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            BiDashboardGroupStore groupStore,
            BiChartStore chartStore) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager));
        this.mapper = Objects.requireNonNull(mapper);
        this.groupStore = Objects.requireNonNull(groupStore);
        this.chartStore = Objects.requireNonNull(chartStore);
    }

    public long create(SaveDashboardRequest req, long ownerId) {
        ValidatedDashboard validated = validateRequest(req);
        Long dashboardId = tx.execute(status -> {
            if (req.parentId() != null) {
                groupStore.assertFolderExists(req.parentId());
            }
            groupStore.assertSiblingUnique(req.parentId(), validated.name(), "DASHBOARD", null);

            int sortOrder = groupStore.nextSortOrder(req.parentId());
            var groupKey = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO bi_dashboard_groups(parent_id, name, node_type, sort_order, owner_id) "
                                + "VALUES (?, ?, 'DASHBOARD', ?, ?)",
                        new String[]{"id"});
                if (req.parentId() == null) {
                    st.setNull(1, Types.BIGINT);
                } else {
                    st.setLong(1, req.parentId());
                }
                st.setString(2, validated.name());
                st.setInt(3, sortOrder);
                st.setLong(4, ownerId);
                return st;
            }, groupKey);
            Number groupNum = groupKey.getKey();
            if (groupNum == null) {
                throw new IllegalStateException("仪表板目录节点 ID 生成失败");
            }
            long groupId = groupNum.longValue();

            var dashKey = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO bi_dashboards(group_id, name, description, status, "
                                + "canvas_style_json, layout_json, created_by) "
                                + "VALUES (?, ?, ?, 'DRAFT', ?, ?, ?)",
                        new String[]{"id"});
                st.setLong(1, groupId);
                st.setString(2, validated.name());
                st.setString(3, validated.description());
                st.setString(4, validated.canvasStyleJson());
                st.setString(5, validated.layoutJson());
                st.setLong(6, ownerId);
                return st;
            }, dashKey);
            Number dashNum = dashKey.getKey();
            if (dashNum == null) {
                throw new IllegalStateException("仪表板 ID 生成失败");
            }
            return dashNum.longValue();
        });
        return Objects.requireNonNull(dashboardId);
    }

    public boolean update(long dashboardId, SaveDashboardRequest req) {
        if (dashboardId < 1) {
            throw new IllegalArgumentException("仪表板 ID 无效");
        }
        ValidatedDashboard validated = validateRequest(req);
        Boolean updated = tx.execute(status -> {
            List<Long> groupIds = jdbc.queryForList(
                    "SELECT group_id FROM bi_dashboards WHERE id=? FOR UPDATE", Long.class, dashboardId);
            if (groupIds.isEmpty()) {
                return false;
            }
            long groupId = groupIds.get(0);
            if (req.parentId() != null) {
                groupStore.assertFolderExists(req.parentId());
            }
            groupStore.assertSiblingUnique(req.parentId(), validated.name(), "DASHBOARD", groupId);

            jdbc.update(
                    "UPDATE bi_dashboard_groups SET parent_id=?, name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    req.parentId(), validated.name(), groupId);
            jdbc.update(
                    "UPDATE bi_dashboards SET name=?, description=?, canvas_style_json=?, layout_json=?, "
                            + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    validated.name(),
                    validated.description(),
                    validated.canvasStyleJson(),
                    validated.layoutJson(),
                    dashboardId);
            return true;
        });
        return Boolean.TRUE.equals(updated);
    }

    public boolean setStatus(long dashboardId, String status) {
        if (dashboardId < 1) {
            throw new IllegalArgumentException("仪表板 ID 无效");
        }
        String cleanStatus = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!BiChartModels.DASHBOARD_STATUSES.contains(cleanStatus)) {
            throw new IllegalArgumentException("不支持的仪表板状态: " + status);
        }
        return jdbc.update(
                "UPDATE bi_dashboards SET status=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                cleanStatus, dashboardId) == 1;
    }

    public boolean delete(long dashboardId) {
        if (dashboardId < 1) {
            throw new IllegalArgumentException("仪表板 ID 无效");
        }
        Boolean deleted = tx.execute(status -> {
            List<Long> groupIds = jdbc.queryForList(
                    "SELECT group_id FROM bi_dashboards WHERE id=? FOR UPDATE", Long.class, dashboardId);
            if (groupIds.isEmpty()) {
                return false;
            }
            long groupId = groupIds.get(0);
            jdbc.update("DELETE FROM bi_dashboards WHERE id=?", dashboardId);
            jdbc.update("DELETE FROM bi_dashboard_groups WHERE id=?", groupId);
            return true;
        });
        return Boolean.TRUE.equals(deleted);
    }

    public Optional<DashboardDetail> find(long dashboardId) {
        if (dashboardId < 1) {
            return Optional.empty();
        }
        List<DashboardDetail> rows = jdbc.query(
                "SELECT d.id, d.group_id, g.parent_id, d.name, d.description, d.status, "
                        + "d.canvas_style_json, d.layout_json, d.created_at, d.updated_at "
                        + "FROM bi_dashboards d "
                        + "JOIN bi_dashboard_groups g ON g.id = d.group_id "
                        + "WHERE d.id=?",
                (rs, row) -> {
                    Timestamp createdTs = rs.getTimestamp(9);
                    Timestamp updatedTs = rs.getTimestamp(10);
                    return new DashboardDetail(
                            rs.getLong(1),
                            rs.getLong(2),
                            rs.getObject(3, Long.class),
                            rs.getString(4),
                            rs.getString(5),
                            rs.getString(6),
                            readJson(rs.getString(7), false, "画布样式配置"),
                            readJson(rs.getString(8), true, "仪表板布局配置"),
                            List.of(),
                            createdTs == null ? null : createdTs.toInstant(),
                            updatedTs == null ? null : updatedTs.toInstant());
                },
                dashboardId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        DashboardDetail row = rows.get(0);
        List<ChartDetail> charts = chartStore.listByDashboard(row.id());
        return Optional.of(new DashboardDetail(
                row.id(),
                row.groupId(),
                row.parentId(),
                row.name(),
                row.description(),
                row.status(),
                row.canvasStyle(),
                row.layout(),
                charts,
                row.createdAt(),
                row.updatedAt()));
    }

    private record ValidatedDashboard(
            String name,
            String description,
            String canvasStyleJson,
            String layoutJson) {}

    private ValidatedDashboard validateRequest(SaveDashboardRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("仪表板请求不能为空");
        }
        String cleanName = req.name() == null ? "" : req.name().trim();
        if (cleanName.isEmpty() || cleanName.length() > MAX_DASHBOARD_NAME_LENGTH) {
            throw new IllegalArgumentException("仪表板名称不能为空且不超过 " + MAX_DASHBOARD_NAME_LENGTH + " 字");
        }
        String cleanDescription = req.description() == null ? "" : req.description().trim();
        if (cleanDescription.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException("仪表板描述不能超过 " + MAX_DESCRIPTION_LENGTH + " 字");
        }
        return new ValidatedDashboard(
                cleanName,
                cleanDescription,
                writeJsonOrDefault(req.canvasStyle(), "{}"),
                writeJsonOrDefault(req.layout(), "[]"));
    }

    private String writeJsonOrDefault(JsonNode node, String defaultJson) {
        if (node == null || node.isNull()) {
            return defaultJson;
        }
        try {
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("序列化仪表板配置失败", ex);
        }
    }

    private JsonNode readJson(String json, boolean arrayFallback, String label) {
        if (json == null || json.isBlank()) {
            return arrayFallback ? mapper.createArrayNode() : mapper.createObjectNode();
        }
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("解析" + label + "失败", ex);
        }
    }
}
