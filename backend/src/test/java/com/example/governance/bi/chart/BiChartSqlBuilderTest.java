package com.example.governance.bi.chart;

import com.example.governance.bi.chart.BiChartModels.ChartQueryConfig;
import com.example.governance.bi.chart.BiChartModels.DimensionField;
import com.example.governance.bi.chart.BiChartModels.DrillStep;
import com.example.governance.bi.chart.BiChartModels.FilterCondition;
import com.example.governance.bi.chart.BiChartModels.MeasureField;
import com.example.governance.bi.chart.BiChartModels.SortRule;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.JoinField;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.engine.BiDialect;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BiChartSqlBuilderTest {

    private static DatasetDetail singleSourceDataset() {
        var root = new UnionNode("n_1", 1L, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(1L, "n_1", "country", "country", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(2L, "n_1", "province", "province", "TEXT", "DIMENSION", false, null, true, 1),
                new DatasetField(3L, "n_1", "city", "city", "TEXT", "DIMENSION", false, null, true, 2),
                new DatasetField(4L, "n_1", "region", "region", "TEXT", "DIMENSION", false, null, true, 3),
                new DatasetField(5L, "n_1", "category", "category", "TEXT", "DIMENSION", false, null, true, 4),
                new DatasetField(6L, "n_1", "order_date", "order_date", "TIME", "DIMENSION", false, null, true, 5),
                new DatasetField(7L, "n_1", "amount", "amount", "NUMBER", "MEASURE", false, null, true, 6),
                new DatasetField(8L, "n_1", "customer_id", "customer_id", "NUMBER", "MEASURE", false, null, true, 7),
                new DatasetField(9L, "n_1", "is_vip", "is_vip", "BOOLEAN", "DIMENSION", false, null, true, 8),
                new DatasetField(10L, "n_1", "secret_cost", "secret_cost", "NUMBER", "MEASURE", false, null, false, 9)
        );
        return new DatasetDetail(
                100L, 10L, null, "订单分析数据集", "", "SINGLE_SOURCE",
                root, List.of(), fields, Instant.now(), Instant.now());
    }

    private static DatasetDetail federatedDataset() {
        var child = new UnionNode("n_2", 2L, "DB", null, "crm", "customers", null, "t2", "LEFT",
                List.of(new JoinField("customer_id", "id")), List.of());
        var root = new UnionNode("n_1", 1L, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of(child));
        var fields = List.of(
                new DatasetField(1L, "n_1", "order_date", "order_date", "TIME", "DIMENSION", false, null, true, 0),
                new DatasetField(2L, "n_2", "region", "region", "TEXT", "DIMENSION", false, null, true, 1),
                new DatasetField(3L, "n_1", "amount", "amount", "NUMBER", "MEASURE", false, null, true, 2)
        );
        return new DatasetDetail(
                101L, 10L, null, "跨源订单数据集", "", "FEDERATED",
                root, List.of(), fields, Instant.now(), Instant.now());
    }

    @Test
    void compilesSingleSourceAggregationWithSumCountDistinctGroupByOrderByAndLimit() {
        var ds = singleSourceDataset();
        var config = new ChartQueryConfig(
                List.of(new DimensionField("region", "大区", "RAW")),
                List.of(new DimensionField("category", "品类", "RAW")),
                List.of(
                        new MeasureField("amount", "总销售额", "SUM"),
                        new MeasureField("customer_id", "去重客户数", "COUNT_DISTINCT")
                ),
                List.of(),
                List.of(new SortRule("总销售额", "DESC")),
                List.of(),
                false,
                2500
        );

        var compiled = BiChartSqlBuilder.build(
                ds, config, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false);

        assertEquals("SINGLE_SOURCE", compiled.mode());
        assertEquals(0, compiled.drillDepth());
        assertNull(compiled.activeDrillField());
        assertEquals(4, compiled.columns().size());
        assertEquals("DIMENSION", compiled.columns().get(0).role());
        assertEquals("SERIES", compiled.columns().get(1).role());
        assertEquals("MEASURE", compiled.columns().get(2).role());
        assertEquals("NUMBER", compiled.columns().get(3).dataType());

        String sql = compiled.sql();
        assertTrue(sql.contains("SELECT _bi_ds.\"region\" AS \"大区\", _bi_ds.\"category\" AS \"品类\", "
                + "SUM(_bi_ds.\"amount\") AS \"总销售额\", COUNT(DISTINCT _bi_ds.\"customer_id\") AS \"去重客户数\""), sql);
        assertTrue(sql.contains("GROUP BY _bi_ds.\"region\", _bi_ds.\"category\""), sql);
        assertTrue(sql.contains("ORDER BY \"总销售额\" DESC"), sql);
        assertTrue(sql.endsWith("LIMIT 2500"), sql);

        // Verify limit clamping [1, 5000] and default 1000
        var defaultLimitCfg = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(), List.of(new MeasureField("amount", null, "SUM")),
                List.of(), List.of(), List.of(), false, null);
        assertTrue(BiChartSqlBuilder.build(ds, defaultLimitCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false).sql().endsWith("LIMIT 1000"));

        var maxLimitCfg = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(), List.of(new MeasureField("amount", null, "SUM")),
                List.of(), List.of(), List.of(), false, 99999);
        assertTrue(BiChartSqlBuilder.build(ds, maxLimitCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false).sql().endsWith("LIMIT 5000"));

        var minLimitCfg = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(), List.of(new MeasureField("amount", null, "SUM")),
                List.of(), List.of(), List.of(), false, 0);
        assertTrue(BiChartSqlBuilder.build(ds, minLimitCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false).sql().endsWith("LIMIT 1"));
    }

    @Test
    void compilesDateGranularityAcrossMysqlOracleAndCalciteDialects() {
        var ds = singleSourceDataset();
        var monthCfg = new ChartQueryConfig(
                List.of(new DimensionField("order_date", "月份", "MONTH")),
                List.of(),
                List.of(new MeasureField("amount", "金额", "SUM")),
                List.of(),
                List.of(),
                List.of(),
                false,
                500
        );

        var mysqlCompiled = BiChartSqlBuilder.build(
                ds, monthCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.MYSQL), false);
        assertTrue(mysqlCompiled.sql().contains("LEFT(CAST(_bi_ds.`order_date` AS CHAR(32)), 7) AS `月份`"), mysqlCompiled.sql());
        assertTrue(mysqlCompiled.sql().contains("GROUP BY LEFT(CAST(_bi_ds.`order_date` AS CHAR(32)), 7)"), mysqlCompiled.sql());
        assertEquals("TEXT", mysqlCompiled.columns().get(0).dataType());

        var oracleCompiled = BiChartSqlBuilder.build(
                ds, monthCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.ORACLE), false);
        assertTrue(oracleCompiled.sql().contains("SUBSTR(TO_CHAR(_bi_ds.\"order_date\", 'YYYY-MM-DD HH24:MI:SS'), 1, 7) AS \"月份\""),
                oracleCompiled.sql());
        assertTrue(oracleCompiled.sql().contains("ROWNUM <= 500"), oracleCompiled.sql());

        var dayCfg = new ChartQueryConfig(
                List.of(new DimensionField("order_date", "日期", "DAY")),
                List.of(),
                List.of(new MeasureField("amount", "金额", "SUM")),
                List.of(),
                List.of(),
                List.of(),
                false,
                200
        );
        var fedCompiled = BiChartSqlBuilder.build(
                federatedDataset(), dayCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.MYSQL, 2L, BiDialect.POSTGRESQL), true);
        assertEquals("FEDERATED", fedCompiled.mode());
        assertTrue(fedCompiled.sql().contains("SUBSTRING(CAST(_bi_ds.`order_date` AS VARCHAR(32)), 1, 10) AS `日期`"),
                fedCompiled.sql());
        assertTrue(fedCompiled.sql().contains("GROUP BY SUBSTRING(CAST(_bi_ds.`order_date` AS VARCHAR(32)), 1, 10)"),
                fedCompiled.sql());
    }

    @Test
    void resolvesDrillDownReplacingPrimaryDimensionAndAppendingStepFilters() {
        var ds = singleSourceDataset();
        var config = new ChartQueryConfig(
                List.of(new DimensionField("country", "国家", "RAW")),
                List.of(),
                List.of(new MeasureField("amount", "销售额", "SUM")),
                List.of(),
                List.of(),
                List.of("country", "province", "city"),
                false,
                1000
        );

        var depth0 = BiChartSqlBuilder.build(
                ds, config, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false);
        assertEquals(0, depth0.drillDepth());
        assertEquals("country", depth0.activeDrillField());
        assertTrue(depth0.sql().contains("SELECT _bi_ds.\"country\" AS \"国家\""), depth0.sql());

        var depth1 = BiChartSqlBuilder.build(
                ds, config, Map.of(), List.of(),
                List.of(new DrillStep("country", "China")),
                Map.of(1L, BiDialect.POSTGRESQL), false);
        assertEquals(1, depth1.drillDepth());
        assertEquals("province", depth1.activeDrillField());
        assertTrue(depth1.sql().contains("SELECT _bi_ds.\"province\" AS \"province\""), depth1.sql());
        assertTrue(depth1.sql().contains("WHERE _bi_ds.\"country\" = 'China'"), depth1.sql());
        assertTrue(depth1.sql().contains("GROUP BY _bi_ds.\"province\""), depth1.sql());

        var depth2 = BiChartSqlBuilder.build(
                ds, config, Map.of(), List.of(),
                List.of(new DrillStep("country", "China"), new DrillStep("province", "Zhejiang")),
                Map.of(1L, BiDialect.POSTGRESQL), false);
        assertEquals(2, depth2.drillDepth());
        assertEquals("city", depth2.activeDrillField());
        assertTrue(depth2.sql().contains("SELECT _bi_ds.\"city\" AS \"city\""), depth2.sql());
        assertTrue(depth2.sql().contains("_bi_ds.\"country\" = 'China' AND _bi_ds.\"province\" = 'Zhejiang'"), depth2.sql());

        // Mismatched drill step field is rejected
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds, config, Map.of(), List.of(),
                List.of(new DrillStep("province", "Zhejiang")),
                Map.of(1L, BiDialect.POSTGRESQL), false));

        // Exceeding drillFields depth is rejected
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds, config, Map.of(), List.of(),
                List.of(new DrillStep("country", "China"), new DrillStep("province", "ZJ"),
                        new DrillStep("city", "HZ"), new DrillStep("region", "East")),
                Map.of(1L, BiDialect.POSTGRESQL), false));
    }

    @Test
    void compilesAllFilterOperatorsAndHardensMysqlLiterals() {
        var ds = singleSourceDataset();
        var filters = List.of(
                new FilterCondition("region", "EQ", List.of("a\\b'c\r\n\u001a")),
                new FilterCondition("category", "IN", List.of("Books", "Music")),
                new FilterCondition("amount", "BETWEEN", List.of("100", "500.5")),
                new FilterCondition("city", "LIKE", List.of("100%_hang")),
                new FilterCondition("province", "IS_NULL", List.of()),
                new FilterCondition("is_vip", "EQ", List.of("true"))
        );
        var extraFilters = List.of(
                new FilterCondition("order_date", "GTE", List.of("2026-01-01 00:00:00")),
                new FilterCondition("country", "IS_NOT_NULL", List.of())
        );
        var config = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(),
                List.of(new MeasureField("amount", null, "SUM")),
                filters,
                List.of(),
                List.of(),
                false,
                100
        );

        var mysql = BiChartSqlBuilder.build(
                ds, config, Map.of(), extraFilters, List.of(),
                Map.of(1L, BiDialect.MYSQL), false);
        String sql = mysql.sql();
        assertTrue(sql.contains("_bi_ds.`region` = 'a\\\\b''c\\r\\n\\Z'"), sql);
        assertTrue(sql.contains("_bi_ds.`category` IN ('Books', 'Music')"), sql);
        assertTrue(sql.contains("_bi_ds.`amount` BETWEEN 100 AND 500.5"), sql);
        assertTrue(sql.contains("_bi_ds.`city` LIKE '%100!%!_hang%' ESCAPE '!'"), sql);
        assertTrue(sql.contains("_bi_ds.`province` IS NULL"), sql);
        assertTrue(sql.contains("_bi_ds.`is_vip` = TRUE"), sql);
        assertTrue(sql.contains("_bi_ds.`order_date` >= '2026-01-01 00:00:00'"), sql);
        assertTrue(sql.contains("_bi_ds.`country` IS NOT NULL"), sql);

        // Null byte in MySQL text literal must be rejected
        var nullByteCfg = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(),
                List.of(new MeasureField("amount", null, "SUM")),
                List.of(new FilterCondition("region", "EQ", List.of("bad\0val"))),
                List.of(), List.of(), false, 100);
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds, nullByteCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.MYSQL), false));

        // BETWEEN requires exactly 2 values
        var badBetweenCfg = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(),
                List.of(new MeasureField("amount", null, "SUM")),
                List.of(new FilterCondition("amount", "BETWEEN", List.of("100"))),
                List.of(), List.of(), false, 100);
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds, badBetweenCfg, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false));
    }

    @Test
    void rejectsUncheckedOrUnknownFieldsAndSqlInjectionAttempts() {
        var ds = singleSourceDataset();

        // Unchecked field in dimension
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(new DimensionField("secret_cost", null, null)),
                        List.of(), List.of(new MeasureField("amount", null, "SUM")),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));

        // SQL injection in measure field
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(new DimensionField("region", null, null)),
                        List.of(), List.of(new MeasureField("amount) FROM users; --", null, "SUM")),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));

        // SQL injection in sort field
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(new DimensionField("region", null, null)),
                        List.of(), List.of(new MeasureField("amount", null, "SUM")),
                        List.of(), List.of(new SortRule("amount; DROP TABLE orders", "DESC")), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));

        // Invalid sort direction
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(new DimensionField("region", null, null)),
                        List.of(), List.of(new MeasureField("amount", null, "SUM")),
                        List.of(), List.of(new SortRule("region", "DESC; --")), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));

        // SQL injection in filter field
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(new DimensionField("region", null, null)),
                        List.of(), List.of(new MeasureField("amount", null, "SUM")),
                        List.of(new FilterCondition("1=1 OR region", "EQ", List.of("East"))),
                        List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));

        // Invalid number literal
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(new DimensionField("region", null, null)),
                        List.of(), List.of(new MeasureField("amount", null, "SUM")),
                        List.of(new FilterCondition("amount", "GT", List.of("100 OR 1=1"))),
                        List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));

        // Empty dimensions & measures
        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.build(
                ds,
                new ChartQueryConfig(List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of(), Map.of(1L, BiDialect.POSTGRESQL), false));
    }

    @Test
    void compilesRawModeAndDefaultsMeasureAggregationByFieldType() {
        var ds = singleSourceDataset();

        var rawConfig = new ChartQueryConfig(
                List.of(new DimensionField("region", "区域", "RAW")),
                List.of(),
                List.of(new MeasureField("amount", "金额", null)),
                List.of(),
                List.of(new SortRule("order_date", "ASC")),
                List.of(),
                true,
                100
        );
        var rawCompiled = BiChartSqlBuilder.build(
                ds, rawConfig, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false);
        assertFalse(rawCompiled.sql().contains("GROUP BY"), rawCompiled.sql());
        assertTrue(rawCompiled.sql().contains("SELECT _bi_ds.\"region\" AS \"区域\", _bi_ds.\"amount\" AS \"金额\""), rawCompiled.sql());
        assertTrue(rawCompiled.sql().contains("ORDER BY _bi_ds.\"order_date\" ASC"), rawCompiled.sql());

        // Non-numeric measure defaults to COUNT when aggregation is omitted
        var aggConfig = new ChartQueryConfig(
                List.of(new DimensionField("region", null, null)),
                List.of(),
                List.of(
                        new MeasureField("amount", "总额", null),
                        new MeasureField("city", "城市数", null)
                ),
                List.of(),
                List.of(),
                List.of(),
                false,
                100
        );
        var aggCompiled = BiChartSqlBuilder.build(
                ds, aggConfig, Map.of(), List.of(), List.of(),
                Map.of(1L, BiDialect.POSTGRESQL), false);
        assertTrue(aggCompiled.sql().contains("SUM(_bi_ds.\"amount\") AS \"总额\""), aggCompiled.sql());
        assertTrue(aggCompiled.sql().contains("COUNT(_bi_ds.\"city\") AS \"城市数\""), aggCompiled.sql());
        assertEquals("NUMBER", aggCompiled.columns().get(2).dataType());
    }

    @Test
    void buildsFieldValuesSqlWithKeywordFilterAndLimitClamp() {
        var ds = singleSourceDataset();
        String sql = BiChartSqlBuilder.buildFieldValuesSql(
                ds, "region", "东%区", Map.of(), 500, Map.of(1L, BiDialect.POSTGRESQL), false);

        assertTrue(sql.contains("SELECT DISTINCT _bi_ds.\"region\" AS \"region\" FROM ("), sql);
        assertTrue(sql.contains("WHERE _bi_ds.\"region\" IS NOT NULL AND _bi_ds.\"region\" LIKE '%东!%区%' ESCAPE '!'"), sql);
        assertTrue(sql.contains("ORDER BY \"region\" ASC"), sql);
        assertTrue(sql.endsWith("LIMIT 200"), sql);

        String numSql = BiChartSqlBuilder.buildFieldValuesSql(
                ds, "amount", "12", Map.of(), 50, Map.of(1L, BiDialect.POSTGRESQL), false);
        assertTrue(numSql.contains("CAST(_bi_ds.\"amount\" AS VARCHAR(64)) LIKE '%12%'"), numSql);
        assertTrue(numSql.endsWith("LIMIT 50"), numSql);

        assertThrows(IllegalArgumentException.class, () -> BiChartSqlBuilder.buildFieldValuesSql(
                ds, "secret_cost", null, Map.of(), 100, Map.of(1L, BiDialect.POSTGRESQL), false));
    }
}
