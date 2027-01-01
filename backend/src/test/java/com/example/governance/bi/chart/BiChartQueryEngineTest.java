package com.example.governance.bi.chart;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.chart.BiChartModels.ChartDataRequest;
import com.example.governance.bi.chart.BiChartModels.ChartDataResult;
import com.example.governance.bi.chart.BiChartModels.ChartQueryConfig;
import com.example.governance.bi.chart.BiChartModels.DimensionField;
import com.example.governance.bi.chart.BiChartModels.DrillStep;
import com.example.governance.bi.chart.BiChartModels.FieldValuesRequest;
import com.example.governance.bi.chart.BiChartModels.FilterCondition;
import com.example.governance.bi.chart.BiChartModels.MeasureField;
import com.example.governance.bi.chart.BiChartModels.SortRule;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.JoinField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.ObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiChartQueryEngineTest {

    private record TestEnv(
            DataSourceStore dataSourceStore,
            BiDatasetStore datasetStore,
            long sourceAId,
            long sourceBId,
            String dbAUrl,
            String dbBUrl,
            JdbcTemplate jdbc) {}

    private static TestEnv setupEnv() throws Exception {
        String dbA = "jdbc:h2:mem:bi_chart_a_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        String dbB = "jdbc:h2:mem:bi_chart_b_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";

        try (Connection ca = DriverManager.getConnection(dbA, "sa", ""); Statement sa = ca.createStatement()) {
            sa.execute("CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT, category VARCHAR(32), amount DECIMAL(10,2))");
            sa.execute("INSERT INTO orders VALUES "
                    + "(1, 101, 'Tech', 200.00), "
                    + "(2, 101, 'Tech', 100.00), "
                    + "(3, 102, 'Tech', 80.00), "
                    + "(4, 103, 'Tech', 50.00), "
                    + "(5, 999, 'Tech', 30.00), "
                    + "(6, 102, 'Books', 40.00)");
        }

        try (Connection cb = DriverManager.getConnection(dbB, "sa", ""); Statement sb = cb.createStatement()) {
            sb.execute("CREATE TABLE customers (id INT PRIMARY KEY, name VARCHAR(64), region VARCHAR(32), city VARCHAR(32))");
            sb.execute("INSERT INTO customers VALUES "
                    + "(101, 'Alice', 'East', 'Shanghai'), "
                    + "(102, 'Bob', 'East', 'Hangzhou'), "
                    + "(103, 'Carol', 'West', 'Chengdu')");
            sb.execute("CREATE TABLE customer_tiers (customer_id INT PRIMARY KEY, tier VARCHAR(16))");
            sb.execute("INSERT INTO customer_tiers VALUES (101, 'VIP'), (102, 'NORMAL'), (103, 'VIP')");
        }

        var appDs = new DriverManagerDataSource(
                "jdbc:h2:mem:bi_chart_app_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(appDs).load().migrate();
        var jdbc = new JdbcTemplate(appDs);
        var tx = new DataSourceTransactionManager(appDs);

        jdbc.update("INSERT INTO departments(id, name) VALUES (1, '研发部')");
        jdbc.update("INSERT INTO users(id, username, password_hash, department_id, enabled, security_version) "
                + "VALUES (1, 'analyst', 'hash', 1, TRUE, 'v1')");

        String cipherKey = Base64.getEncoder().encodeToString(new byte[32]);
        var dataSourceStore = new DataSourceStore(jdbc, new CredentialCipher(cipherKey));
        long sourceAId = dataSourceStore.create(
                new DataSourceDefinition("dsA", "H2:2.x", "db-a.internal", 9092, "dbA", "sa"), "pwA");
        long sourceBId = dataSourceStore.create(
                new DataSourceDefinition("dsB", "H2:2.x", "db-b.internal", 9092, "dbB", "sa"), "pwB");

        var datasetStore = new BiDatasetStore(jdbc, tx, new ObjectMapper());
        return new TestEnv(dataSourceStore, datasetStore, sourceAId, sourceBId, dbA, dbB, jdbc);
    }

    private static BiChartQueryEngine createEngine(TestEnv env) {
        BiQueryEngine.DataSourceLookup lookup = id ->
                new DriverManagerDataSource(id == env.sourceAId() ? env.dbAUrl() : env.dbBUrl(), "sa", "");
        var queryEngine = new BiQueryEngine(env.dataSourceStore(), lookup, new ObjectStore(env.jdbc()), new DataMaskingService());
        return new BiChartQueryEngine(env.datasetStore(), queryEngine);
    }

    @Test
    void executesSingleSourceAggregationWithSumCountDistinctGroupByAndOrderBy() throws Exception {
        TestEnv env = setupEnv();
        var union = new UnionNode("n_1", env.sourceAId(), "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(null, "n_1", "ID", "id", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "CATEGORY", "category", "TEXT", "DIMENSION", false, null, true, 1),
                new DatasetField(null, "n_1", "AMOUNT", "amount", "NUMBER", "MEASURE", false, null, true, 2)
        );
        long datasetId = env.datasetStore().create(
                new SaveDatasetRequest(null, "单源订单", "", union, List.of(), fields), 1L);

        BiChartQueryEngine engine = createEngine(env);
        ChartDataResult res = engine.queryChartData(new ChartDataRequest(
                datasetId,
                new ChartQueryConfig(
                        List.of(new DimensionField("category", "品类", "RAW")),
                        List.of(),
                        List.of(
                                new MeasureField("amount", "总金额", "SUM"),
                                new MeasureField("id", "订单数", "COUNT_DISTINCT")
                        ),
                        List.of(),
                        List.of(new SortRule("总金额", "DESC")),
                        List.of(),
                        false,
                        100),
                Map.of(),
                List.of(),
                List.of()));

        assertEquals("SINGLE_SOURCE", res.executedMode());
        assertEquals(0, res.drillDepth());
        assertNull(res.activeDrillField());
        assertEquals(2, res.rows().size());

        assertEquals("Tech", res.rows().get(0).get("品类"));
        assertEquals(0, new BigDecimal("460.00").compareTo(new BigDecimal(String.valueOf(res.rows().get(0).get("总金额")))));
        assertEquals(5L, ((Number) res.rows().get(0).get("订单数")).longValue());

        assertEquals("Books", res.rows().get(1).get("品类"));
        assertEquals(0, new BigDecimal("40.00").compareTo(new BigDecimal(String.valueOf(res.rows().get(1).get("总金额")))));
        assertEquals(1L, ((Number) res.rows().get(1).get("订单数")).longValue());

        assertThrows(IllegalArgumentException.class, () -> engine.queryChartData(new ChartDataRequest(
                99999L,
                new ChartQueryConfig(List.of(new DimensionField("category", "品类", "RAW")),
                        List.of(), List.of(), List.of(), List.of(), List.of(), false, 10),
                Map.of(), List.of(), List.of())));
    }

    @Test
    void executesFederatedCrossDbAggregationWithNativeSqlNodeLinkageFiltersAndDrillDown() throws Exception {
        TestEnv env = setupEnv();
        var customersNode = new UnionNode(
                "n_2", env.sourceBId(), "DB", null, null, "CUSTOMERS", null, "t2", "LEFT",
                List.of(new JoinField("CUSTOMER_ID", "ID")), List.of());
        var tiersSqlNode = new UnionNode(
                "n_3", env.sourceBId(), "SQL", null, null, null,
                "SELECT customer_id, tier FROM customer_tiers WHERE tier = ${target_tier}",
                "t3", "LEFT",
                List.of(new JoinField("CUSTOMER_ID", "CUSTOMER_ID")), List.of());
        var root = new UnionNode(
                "n_1", env.sourceAId(), "DB", null, null, "ORDERS", null, "t1", null,
                List.of(), List.of(customersNode, tiersSqlNode));
        var fields = List.of(
                new DatasetField(null, "n_1", "CATEGORY", "category", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_1", "AMOUNT", "amount", "NUMBER", "MEASURE", false, null, true, 1),
                new DatasetField(null, "n_2", "REGION", "region", "TEXT", "DIMENSION", false, null, true, 2),
                new DatasetField(null, "n_2", "CITY", "city", "TEXT", "DIMENSION", false, null, true, 3),
                new DatasetField(null, "n_3", "TIER", "tier", "TEXT", "DIMENSION", false, null, true, 4)
        );
        long datasetId = env.datasetStore().create(
                new SaveDatasetRequest(
                        null,
                        "跨源客户订单",
                        "",
                        root,
                        List.of(new SqlParam("target_tier", "TEXT", "VIP", "")),
                        fields),
                1L);

        BiChartQueryEngine engine = createEngine(env);

        ChartQueryConfig config = new ChartQueryConfig(
                List.of(new DimensionField("region", "region", "RAW")),
                List.of(),
                List.of(new MeasureField("amount", "total_amount", "SUM")),
                List.of(),
                List.of(new SortRule("total_amount", "DESC")),
                List.of("region", "city"),
                false,
                100);

        // Depth 0: aggregated by region, filtered via linkageFilters (extraFilters) on category='Tech' and tier='VIP'
        ChartDataResult depth0 = engine.queryChartData(new ChartDataRequest(
                datasetId,
                config,
                Map.of("target_tier", "VIP"),
                List.of(
                        new FilterCondition("category", "EQ", List.of("Tech")),
                        new FilterCondition("tier", "EQ", List.of("VIP"))
                ),
                List.of()));

        assertEquals("FEDERATED", depth0.executedMode());
        assertEquals(0, depth0.drillDepth());
        assertEquals("region", depth0.activeDrillField());
        assertEquals(2, depth0.rows().size());
        assertEquals("East", depth0.rows().get(0).get("region"));
        assertEquals(0, new BigDecimal("300.00").compareTo(new BigDecimal(String.valueOf(depth0.rows().get(0).get("total_amount")))));
        assertEquals("West", depth0.rows().get(1).get("region"));
        assertEquals(0, new BigDecimal("50.00").compareTo(new BigDecimal(String.valueOf(depth0.rows().get(1).get("total_amount")))));

        // Depth 1: drill into region='East' -> grouped by city, with linkage filter category='Tech'
        ChartDataResult depth1 = engine.queryChartData(new ChartDataRequest(
                datasetId,
                config,
                Map.of("target_tier", "VIP"),
                List.of(new FilterCondition("category", "EQ", List.of("Tech"))),
                List.of(new DrillStep("region", "East"))));

        assertEquals("FEDERATED", depth1.executedMode());
        assertEquals(1, depth1.drillDepth());
        assertEquals("city", depth1.activeDrillField());
        assertEquals(2, depth1.rows().size());
        assertEquals("Shanghai", depth1.rows().get(0).get("city"));
        assertEquals(0, new BigDecimal("300.00").compareTo(new BigDecimal(String.valueOf(depth1.rows().get(0).get("total_amount")))));
        assertEquals("Hangzhou", depth1.rows().get(1).get("city"));
        assertEquals(0, new BigDecimal("80.00").compareTo(new BigDecimal(String.valueOf(depth1.rows().get(1).get("total_amount")))));
    }

    @Test
    void queriesSortedDistinctFieldValuesWithKeywordFilter() throws Exception {
        TestEnv env = setupEnv();
        var customersNode = new UnionNode(
                "n_2", env.sourceBId(), "DB", null, null, "CUSTOMERS", null, "t2", "LEFT",
                List.of(new JoinField("CUSTOMER_ID", "ID")), List.of());
        var root = new UnionNode(
                "n_1", env.sourceAId(), "DB", null, null, "ORDERS", null, "t1", null,
                List.of(), List.of(customersNode));
        var fields = List.of(
                new DatasetField(null, "n_1", "CATEGORY", "category", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_2", "CITY", "city", "TEXT", "DIMENSION", false, null, true, 1)
        );
        long datasetId = env.datasetStore().create(
                new SaveDatasetRequest(null, "候选值数据集", "", root, List.of(), fields), 1L);

        BiChartQueryEngine engine = createEngine(env);

        // Unfiltered distinct cities sorted ASC, excluding NULL from unmatched customer_id=999
        List<Object> allCities = engine.queryFieldValues(
                new FieldValuesRequest(datasetId, "city", null, Map.of(), 50));
        assertEquals(List.of("Chengdu", "Hangzhou", "Shanghai"), allCities);

        // Keyword filter matching "ang" (Hangzhou and Shanghai, sorted ASC)
        List<Object> filteredCities = engine.queryFieldValues(
                new FieldValuesRequest(datasetId, "city", "ang", Map.of(), 50));
        assertEquals(List.of("Hangzhou", "Shanghai"), filteredCities);
    }
}
