package com.example.governance.bi.dashboard;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.assets.driver.ConnectionFactory;
import com.example.governance.assets.driver.DatabaseProfileRegistry;
import com.example.governance.assets.driver.DriverStore;
import com.example.governance.assets.driver.IsolatedDriverLoader;
import com.example.governance.bi.BiConfiguration;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartModels.SaveChartRequest;
import com.example.governance.bi.chart.BiChartModels.SaveDashboardRequest;
import com.example.governance.bi.chart.BiChartModels.TreeNode;
import com.example.governance.bi.chart.BiChartQueryEngine;
import com.example.governance.bi.chart.BiChartStore;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiDashboardStoreTest {

    private record TestEnv(
            JdbcTemplate jdbc,
            DataSourceTransactionManager tx,
            ObjectMapper mapper,
            BiDashboardGroupStore groupStore,
            BiDashboardStore dashboardStore,
            BiChartStore chartStore,
            BiDatasetStore datasetStore,
            long datasetId) {}

    private TestEnv setupEnv() throws Exception {
        var db = new DriverManagerDataSource(
                "jdbc:h2:mem:bi_dashboard_store_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        var tx = new DataSourceTransactionManager(db);
        var mapper = new ObjectMapper();

        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) "
                + "VALUES (1,'analyst','hash',1,TRUE,'v1')");

        var sources = new DataSourceStore(jdbc, new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32])));
        long sourceId = sources.create(
                new DataSourceDefinition("pg_orders", "POSTGRESQL:15", "127.0.0.1", 5432, "app", "postgres"),
                "secret");

        var dsGroupStore = new BiDatasetGroupStore(jdbc, tx);
        var datasetStore = new BiDatasetStore(jdbc, tx, mapper, dsGroupStore);
        UnionNode rootNode = new UnionNode(
                "n_1", sourceId, "DB", null, "public", "orders", null, "t1", null, List.of(), List.of());
        List<DatasetField> fields = List.of(
                new DatasetField(null, "n_1", "region", "地区", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_1", "amount", "金额", "NUMBER", "MEASURE", false, null, true, 1));
        long datasetId = datasetStore.create(
                new SaveDatasetRequest(null, "订单数据集", "测试数据集", rootNode, List.of(), fields), 1L);

        var groupStore = new BiDashboardGroupStore(jdbc, tx);
        var chartStore = new BiChartStore(jdbc, tx, mapper);
        var dashboardStore = new BiDashboardStore(jdbc, tx, mapper, groupStore, chartStore);

        return new TestEnv(jdbc, tx, mapper, groupStore, dashboardStore, chartStore, datasetStore, datasetId);
    }

    @Test
    void folderLifecycleDuplicateSiblingCycleAndNonEmptyDelete() throws Exception {
        TestEnv env = setupEnv();
        long rootOps = env.groupStore().createFolder(null, "运营看板", 1L);
        long rootSales = env.groupStore().createFolder(null, "销售看板", 1L);
        long childDaily = env.groupStore().createFolder(rootOps, "日报监控", 1L);

        assertThrows(IllegalStateException.class,
                () -> env.groupStore().createFolder(rootOps, "日报监控", 1L));
        long otherChild = env.groupStore().createFolder(rootSales, "日报监控", 1L);
        assertTrue(otherChild > 0);

        // Case-insensitive keyword filtering preserving ancestor folders
        List<TreeNode> filtered = env.groupStore().listTree("日报");
        assertEquals(4, filtered.size());
        assertTrue(filtered.stream().anyMatch(n -> n.id() == rootOps));
        assertTrue(filtered.stream().anyMatch(n -> n.id() == childDaily));
        assertTrue(filtered.stream().anyMatch(n -> n.id() == rootSales));
        assertTrue(filtered.stream().anyMatch(n -> n.id() == otherChild));

        // Update folder rename & move
        assertTrue(env.groupStore().updateFolder(otherChild, rootSales, "销售日报"));
        assertTrue(env.groupStore().listTree("销售日报").stream()
                .anyMatch(n -> n.id() == otherChild && "销售日报".equals(n.name())));

        // Self-parenting and cycle rejected
        assertThrows(IllegalArgumentException.class,
                () -> env.groupStore().updateFolder(rootOps, rootOps, "运营看板"));
        assertThrows(IllegalArgumentException.class,
                () -> env.groupStore().updateFolder(rootOps, childDaily, "运营看板"));

        // Non-empty folder delete rejected
        assertThrows(IllegalStateException.class,
                () -> env.groupStore().deleteFolder(rootOps));

        assertTrue(env.groupStore().deleteFolder(childDaily));
        assertTrue(env.groupStore().deleteFolder(rootOps));
        assertFalse(env.groupStore().deleteFolder(rootOps));
    }

    @Test
    void dashboardAndChartLifecycleDatasetFkAndConfigurationBeans() throws Exception {
        TestEnv env = setupEnv();
        long folderA = env.groupStore().createFolder(null, "经营分析", 1L);
        long folderB = env.groupStore().createFolder(null, "专题驾驶舱", 1L);

        long dashboardId = env.dashboardStore().create(
                new SaveDashboardRequest(folderA, "GMV 总览", "核心经营指标", null, null), 1L);
        assertTrue(dashboardId > 0);

        // Duplicate sibling dashboard rejected
        assertThrows(IllegalStateException.class, () -> env.dashboardStore().create(
                new SaveDashboardRequest(folderA, "GMV 总览", "", null, null), 1L));

        DashboardDetail initial = env.dashboardStore().find(dashboardId).orElseThrow();
        assertEquals(folderA, initial.parentId());
        assertEquals("GMV 总览", initial.name());
        assertEquals("核心经营指标", initial.description());
        assertEquals("DRAFT", initial.status());
        assertTrue(initial.canvasStyle().isObject());
        assertTrue(initial.layout().isArray());
        assertTrue(initial.charts().isEmpty());

        // Non-folder (DASHBOARD) group node returns false on folder update/delete
        assertFalse(env.groupStore().updateFolder(initial.groupId(), folderA, "GMV 总览"));
        assertFalse(env.groupStore().deleteFolder(initial.groupId()));

        // Update dashboard metadata, layout, and move to folderB
        JsonNode canvasStyle = env.mapper().readTree("{\"background\":\"#f5f7fa\",\"cols\":12}");
        JsonNode layout = env.mapper().readTree("[{\"i\":\"chart-1\",\"x\":0,\"y\":0,\"w\":6,\"h\":4}]");
        assertTrue(env.dashboardStore().update(dashboardId,
                new SaveDashboardRequest(folderB, "GMV 经营总览", "更新后描述", canvasStyle, layout)));

        // Publish and unpublish
        assertTrue(env.dashboardStore().setStatus(dashboardId, "PUBLISHED"));
        DashboardDetail published = env.dashboardStore().find(dashboardId).orElseThrow();
        assertEquals(folderB, published.parentId());
        assertEquals("GMV 经营总览", published.name());
        assertEquals("PUBLISHED", published.status());
        assertEquals(12, published.canvasStyle().get("cols").asInt());
        assertEquals(1, published.layout().size());

        List<TreeNode> tree = env.groupStore().listTree("gmv");
        assertEquals(2, tree.size());
        assertTrue(tree.stream().anyMatch(n -> "FOLDER".equals(n.nodeType()) && n.id() == folderB));
        assertTrue(tree.stream().anyMatch(n -> "DASHBOARD".equals(n.nodeType())
                && Long.valueOf(dashboardId).equals(n.dashboardId())
                && "PUBLISHED".equals(n.status())));

        assertTrue(env.dashboardStore().setStatus(dashboardId, "DRAFT"));
        assertEquals("DRAFT", env.dashboardStore().find(dashboardId).orElseThrow().status());
        assertThrows(IllegalArgumentException.class,
                () -> env.dashboardStore().setStatus(dashboardId, "ARCHIVED"));

        // Chart validation & CRUD
        JsonNode queryCfg = env.mapper().readTree("{\"dimensions\":[{\"field\":\"地区\"}],\"measures\":[{\"field\":\"金额\",\"aggregation\":\"SUM\"}]}");
        JsonNode styleCfg = env.mapper().readTree("{\"showLegend\":true}");
        assertThrows(IllegalArgumentException.class, () -> env.chartStore().create(
                new SaveChartRequest(99999L, env.datasetId(), "不存在看板", "BAR", queryCfg, null)));
        assertThrows(IllegalArgumentException.class, () -> env.chartStore().create(
                new SaveChartRequest(dashboardId, 99999L, "不存在数据集", "BAR", queryCfg, null)));
        assertThrows(IllegalArgumentException.class, () -> env.chartStore().create(
                new SaveChartRequest(dashboardId, env.datasetId(), "非法类型", "UNKNOWN_TYPE", queryCfg, null)));

        long chart1Id = env.chartStore().create(
                new SaveChartRequest(dashboardId, env.datasetId(), "各区金额柱图", "BAR", queryCfg, null));
        long chart2Id = env.chartStore().create(
                new SaveChartRequest(dashboardId, env.datasetId(), "各区金额饼图", "PIE", null, styleCfg));
        assertTrue(chart1Id > 0);
        assertTrue(chart2Id > chart1Id);

        ChartDetail chart1 = env.chartStore().find(chart1Id).orElseThrow();
        assertEquals(dashboardId, chart1.dashboardId());
        assertEquals(env.datasetId(), chart1.datasetId());
        assertEquals("BAR", chart1.chartType());
        assertTrue(chart1.styleConfig().isObject());

        assertTrue(env.chartStore().update(chart1Id,
                new SaveChartRequest(dashboardId, env.datasetId(), "各区金额折线", "LINE", queryCfg, styleCfg)));
        ChartDetail updatedChart = env.chartStore().find(chart1Id).orElseThrow();
        assertEquals("各区金额折线", updatedChart.name());
        assertEquals("LINE", updatedChart.chartType());
        assertTrue(updatedChart.styleConfig().get("showLegend").asBoolean());

        List<ChartDetail> dashboardCharts = env.chartStore().listByDashboard(dashboardId);
        assertEquals(2, dashboardCharts.size());
        assertEquals(chart1Id, dashboardCharts.get(0).id());
        assertEquals(chart2Id, dashboardCharts.get(1).id());

        DashboardDetail withCharts = env.dashboardStore().find(dashboardId).orElseThrow();
        assertEquals(2, withCharts.charts().size());

        // Delete one chart; chart2 still references datasetId
        assertTrue(env.chartStore().delete(chart1Id));
        assertTrue(env.chartStore().find(chart1Id).isEmpty());
        assertFalse(env.chartStore().delete(chart1Id));
        assertFalse(env.chartStore().update(99999L,
                new SaveChartRequest(dashboardId, env.datasetId(), "不存在", "BAR", queryCfg, styleCfg)));

        // Dataset deletion blocked by FK while referenced by remaining chart2 in bi_charts
        assertThrows(DataIntegrityViolationException.class,
                () -> env.datasetStore().delete(env.datasetId()));

        // Missing dashboard operations return false / empty
        assertTrue(env.dashboardStore().find(99999L).isEmpty());
        assertFalse(env.dashboardStore().update(99999L,
                new SaveDashboardRequest(folderB, "不存在", "", null, null)));
        assertFalse(env.dashboardStore().setStatus(99999L, "PUBLISHED"));
        assertFalse(env.dashboardStore().delete(99999L));

        // Delete dashboard cascades to bi_charts, unblocking dataset deletion and folderB deletion
        assertTrue(env.dashboardStore().delete(dashboardId));
        assertTrue(env.dashboardStore().find(dashboardId).isEmpty());
        assertTrue(env.chartStore().listByDashboard(dashboardId).isEmpty());
        assertTrue(env.groupStore().deleteFolder(folderB));
        assertTrue(env.groupStore().deleteFolder(folderA));
        assertTrue(env.datasetStore().delete(env.datasetId()));

        // BiConfiguration wiring check
        new ApplicationContextRunner()
                .withUserConfiguration(BiConfiguration.class)
                .withBean(JdbcTemplate.class, env::jdbc)
                .withBean(PlatformTransactionManager.class, env::tx)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(ObjectStore.class, () -> new ObjectStore(env.jdbc()))
                .withBean(DataMaskingService.class, DataMaskingService::new)
                .withBean(DataSourceStore.class, () -> new DataSourceStore(
                        env.jdbc(), new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32]))))
                .withBean(ExecutionDataSourceProvider.class, () -> new ExecutionDataSourceProvider(
                        new DataSourceStore(env.jdbc(), new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32]))),
                        new ConnectionFactory(
                                new DatabaseProfileRegistry(List.of()),
                                new DriverStore(env.jdbc(), new IsolatedDriverLoader(), java.nio.file.Path.of("target/test-drivers")))))
                .run(ctx -> {
                    assertNotNull(ctx.getBean(BiDatasetGroupStore.class));
                    assertNotNull(ctx.getBean(BiDatasetStore.class));
                    assertNotNull(ctx.getBean(BiQueryEngine.class));
                    assertNotNull(ctx.getBean(BiDashboardGroupStore.class));
                    assertNotNull(ctx.getBean(BiChartStore.class));
                    assertNotNull(ctx.getBean(BiDashboardStore.class));
                    assertNotNull(ctx.getBean(BiChartQueryEngine.class));
                });
    }
}
