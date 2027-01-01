package com.example.governance.askdata;

import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataSchemaResolver;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.engine.ChartRecommender;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.askdata.engine.AskDataQueryExecutor.MaterializedDatasetTable;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewColumn;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiQueryEngine;
import org.apache.calcite.jdbc.CalciteConnection;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AskDataSqlValidatorAndChartTest {

    @Test
    void allowsSingleSelectOrWithAndInjectsLimit() {
        String sql = AskDataSqlValidator.validateAndWrapLimit(
                "SELECT region, SUM(amount) AS total FROM orders GROUP BY region;",
                BiDialect.MYSQL,
                1000);
        assertTrue(sql.contains("LIMIT 1000"));

        String cte = AskDataSqlValidator.validateAndWrapLimit(
                "WITH t AS (SELECT id FROM orders) SELECT * FROM t LIMIT 50",
                BiDialect.MYSQL,
                1000);
        assertFalse(cte.endsWith("LIMIT 1000"));
        assertTrue(cte.contains("LIMIT 50"));
    }

    @Test
    void stripsMarkdownFencesAndTrailingSemicolons() {
        String fenced = """
                ```sql
                SELECT region, COUNT(*) AS cnt FROM orders GROUP BY region;
                ```
                """;
        String validated = AskDataSqlValidator.validateAndWrapLimit(fenced, BiDialect.POSTGRESQL, 500);
        assertFalse(validated.contains("```"));
        assertFalse(validated.contains(";"));
        assertTrue(validated.contains("LIMIT 500"));

        String plainFence = "```\nSELECT 1 AS ok\n```";
        String clean = AskDataSqlValidator.validateReadOnly(plainFence, BiDialect.MYSQL);
        assertEquals("SELECT 1 AS ok", clean);
    }

    @Test
    void blocksWritesDdlMultiStatementsAndDangerousFunctions() {
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("DELETE FROM orders WHERE id=1", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("DROP TABLE orders", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("SELECT 1; DELETE FROM orders", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("SELECT SLEEP(10)", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("INSERT INTO orders(id) VALUES (1)", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("UPDATE orders SET amount = 0", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("TRUNCATE TABLE orders", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("CALL sys_proc()", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit("SELECT * FROM orders INTO OUTFILE '/tmp/x.csv'", BiDialect.MYSQL, 1000));
    }

    @Test
    void recommendsLineBarPieKpiAndTableCharts() {
        var kpi = ChartRecommender.recommend(
                List.of(new ChartRecommender.ColumnMeta("gmv", "NUMBER")),
                List.of(Map.of("gmv", 12345)));
        assertEquals("KPI", kpi.chartType());
        assertEquals(List.of("gmv"), kpi.yFields());

        var line = ChartRecommender.recommend(
                List.of(
                        new ChartRecommender.ColumnMeta("stat_month", "TIME"),
                        new ChartRecommender.ColumnMeta("gmv", "NUMBER")),
                List.of(
                        Map.of("stat_month", "2026-01", "gmv", 100),
                        Map.of("stat_month", "2026-02", "gmv", 120)));
        assertEquals("LINE", line.chartType());
        assertEquals("stat_month", line.xField());
        assertEquals(List.of("gmv"), line.yFields());

        var pie = ChartRecommender.recommend(
                List.of(
                        new ChartRecommender.ColumnMeta("region", "TEXT"),
                        new ChartRecommender.ColumnMeta("gmv", "NUMBER")),
                List.of(
                        Map.of("region", "华东", "gmv", 100),
                        Map.of("region", "华北", "gmv", 80)));
        assertEquals("PIE", pie.chartType());
        assertEquals("region", pie.xField());

        var manyRows = java.util.stream.IntStream.rangeClosed(1, 10)
                .<Map<String, Object>>mapToObj(i -> Map.of("region", "R" + i, "gmv", i * 10))
                .toList();
        var bar = ChartRecommender.recommend(
                List.of(
                        new ChartRecommender.ColumnMeta("region", "TEXT"),
                        new ChartRecommender.ColumnMeta("gmv", "NUMBER")),
                manyRows);
        assertEquals("BAR", bar.chartType());
        assertEquals("region", bar.xField());

        var table = ChartRecommender.recommend(
                List.of(
                        new ChartRecommender.ColumnMeta("region", "TEXT"),
                        new ChartRecommender.ColumnMeta("city", "TEXT")),
                List.of(Map.of("region", "华东", "city", "上海")));
        assertEquals("TABLE", table.chartType());
    }

    @Test
    void executorExecutesStubbedReadOnlyQueryEnforcesLimitAndWrapsDatasetCte() throws Exception {
        var dsStore = mock(DataSourceStore.class);
        when(dsStore.find(1L)).thenReturn(Optional.of(
                new DataSourceDefinition("demo-mysql", "MYSQL:8.x", "127.0.0.1", 3306, "demo", "sa")));
        when(dsStore.passwordForExecution(1L)).thenReturn("secret");

        var inspector = mock(DatabaseInspector.class);
        when(inspector.tables(any(), eq("secret"), isNull(), isNull())).thenReturn(List.of());

        var biStore = mock(BiDatasetStore.class);
        var rootNode = new UnionNode("n1", 1L, "DB", null, "demo", "orders", null, "orders", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(1L, "n1", "region", "region", "TEXT", "DIMENSION", false, null, true, 0),
                new DatasetField(2L, "n1", "amount", "gmv", "NUMBER", "MEASURE", false, null, true, 1));
        var dataset = new DatasetDetail(
                9L, 10L, null, "订单分析数据集", "订单宽表", "SINGLE_SOURCE",
                rootNode, List.of(), fields, Instant.now(), Instant.now());
        when(biStore.find(9L)).thenReturn(Optional.of(dataset));

        var biQueryEngine = new BiQueryEngine(dsStore, id -> {
            throw new IllegalStateException("unused");
        }, null, null);

        var resolver = new AskDataSchemaResolver(biStore, biQueryEngine, dsStore, inspector);
        var capturedSql = new AtomicReference<String>();
        AskDataQueryExecutor.SqlRunner runner = (sourceId, sql) -> {
            capturedSql.set(sql);
            return List.of(Map.of("region", "华东", "total", 500));
        };
        var executor = new AskDataQueryExecutor(resolver, runner, biStore, biQueryEngine, null, null);

        // 1. DATA_SOURCE execution injects LIMIT
        var dsResult = executor.execute("DATA_SOURCE", 1L, "```sql\nSELECT region, SUM(amount) AS total FROM orders GROUP BY region;\n```", 200);
        assertEquals(1, dsResult.rowCount());
        assertTrue(capturedSql.get().contains("LIMIT 200"));
        assertEquals(2, dsResult.columns().size());

        // 2. BI_DATASET SINGLE_SOURCE execution wraps virtualViewSql as dataset_view CTE
        var dsViewResult = executor.execute("BI_DATASET", 9L, "SELECT region, SUM(gmv) AS total FROM dataset_view GROUP BY region", 100);
        assertEquals(1, dsViewResult.rowCount());
        assertTrue(capturedSql.get().contains("WITH dataset_view AS ("));
        assertTrue(capturedSql.get().contains("LIMIT 100"));

        // 3. Blocked SQL never reaches runner
        capturedSql.set(null);
        assertThrows(SecurityException.class,
                () -> executor.execute("DATA_SOURCE", 1L, "DELETE FROM orders", 100));
        assertNull(capturedSql.get());
    }

    @Test
    void blocksConditionalCommentsAndCommentSmuggledWrites() {
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit(
                        "SELECT 1 LIMIT 1 /*!50000 INTO OUTFILE '/tmp/x' */", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit(
                        "SELECT 1 /*!50000 UNION SELECT SLEEP(10) */", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit(
                        "SELECT 1 /*!50000 ; DELETE FROM orders */", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit(
                        "/* c */ DELETE FROM orders", BiDialect.MYSQL, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit(
                        "/* x */ EXEC sp_executesql", BiDialect.SQLSERVER, 1000));
        assertThrows(SecurityException.class,
                () -> AskDataSqlValidator.validateAndWrapLimit(
                        "SELECT * FROM orders INTO /*x*/ OUTFILE '/tmp/x'", BiDialect.MYSQL, 1000));

        // String literal containing /*! should remain permitted
        String safeLiteral = AskDataSqlValidator.validateReadOnly(
                "SELECT '/*!50000 literal */' AS note", BiDialect.MYSQL);
        assertEquals("SELECT '/*!50000 literal */' AS note", safeLiteral);
    }

    @Test
    void stripsCommentsBeforeCteCompositionAndHandlesSqlServerTopLimit() {
        String rawCteWithComments = "-- comment\nWITH m AS (SELECT id FROM orders) SELECT * FROM m -- tail";
        String validatedMysql = AskDataSqlValidator.validateAndWrapLimit(rawCteWithComments, BiDialect.MYSQL, 100);
        assertFalse(validatedMysql.contains("--"));
        assertTrue(validatedMysql.contains("LIMIT 100"));

        String composed = AskDataQueryExecutor.composeDatasetViewSql(
                5L, "SELECT id FROM orders", rawCteWithComments, BiDialect.MYSQL);
        assertFalse(composed.contains("--"));
        assertTrue(composed.startsWith("WITH dataset_view AS (SELECT id FROM orders), m AS ("));
        assertTrue(composed.endsWith("SELECT * FROM m"));

        // SQL Server CTE must inject TOP on outer SELECT rather than placing WITH inside FROM (...)
        String sqlServerCte = AskDataSqlValidator.validateAndWrapLimit(
                "WITH m AS (SELECT id FROM orders) SELECT id FROM m ORDER BY id DESC",
                BiDialect.SQLSERVER,
                50);
        assertTrue(sqlServerCte.startsWith("WITH m AS"));
        assertTrue(sqlServerCte.contains("SELECT TOP 50"));
        assertFalse(sqlServerCte.contains("FROM (WITH"));
    }

    @Test
    void materializedDatasetTableConvertsTimeStringsWithoutClassCastException() throws Exception {
        assertNotNull(MaterializedDatasetTable.convertValue("2026-12-07 10:00:00", "TIME"));
        assertNotNull(MaterializedDatasetTable.convertValue("2026-12-07", "TIME"));
        assertNotNull(MaterializedDatasetTable.convertValue("2026-12-07T10:00:00Z", "TIME"));
        assertNull(MaterializedDatasetTable.convertValue("not-a-date", "TIME"));

        var cols = List.of(
                new PreviewColumn("created_at", "created_at", "TIME", "DIMENSION"),
                new PreviewColumn("amount", "amount", "NUMBER", "MEASURE"));
        var rows = List.of(
                Map.<String, Object>of("created_at", "2026-12-07 10:00:00", "amount", 100),
                Map.<String, Object>of("created_at", "2026-12-07", "amount", 200));
        var table = new MaterializedDatasetTable(cols, rows);

        Properties props = new Properties();
        props.setProperty("caseSensitive", "false");
        props.setProperty("unquotedCasing", "TO_LOWER");
        try (var raw = DriverManager.getConnection("jdbc:calcite:", props);
             var calcite = raw.unwrap(CalciteConnection.class)) {
            calcite.getRootSchema().add("dataset_view", table);
            try (var stmt = calcite.createStatement();
                 var rs = stmt.executeQuery("SELECT created_at, amount FROM dataset_view ORDER BY amount")) {
                int count = 0;
                while (rs.next()) {
                    assertNotNull(rs.getTimestamp(1));
                    count++;
                }
                assertEquals(2, count);
            }
        }
    }

    @Test
    void sanitizesHostAndSecretsInBiDatasetExecutionErrors() throws Exception {
        var dsStore = mock(DataSourceStore.class);
        when(dsStore.find(1L)).thenReturn(Optional.of(
                new DataSourceDefinition("prod-pg", "POSTGRESQL:16", "10.20.30.40", 5432, "analytics", "sa")));
        var biStore = mock(BiDatasetStore.class);
        var rootNode = new UnionNode("n1", 1L, "DB", null, "public", "orders", null, "orders", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(1L, "n1", "id", "id", "NUMBER", "MEASURE", false, null, true, 0));
        when(biStore.find(7L)).thenReturn(Optional.of(new DatasetDetail(
                7L, 10L, null, "ds", "desc", "SINGLE_SOURCE",
                rootNode, List.of(), fields, Instant.now(), Instant.now())));
        var biQueryEngine = new BiQueryEngine(dsStore, id -> {
            throw new IllegalStateException("unused");
        }, null, null);
        var resolver = new AskDataSchemaResolver(biStore, biQueryEngine, dsStore, null);
        AskDataQueryExecutor.SqlRunner failingRunner = (sourceId, sql) -> {
            throw new SQLException("Connection to jdbc:postgresql://10.20.30.40:5432/analytics failed with password=supersecret");
        };
        var executor = new AskDataQueryExecutor(resolver, failingRunner, biStore, biQueryEngine, null, null);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> executor.execute("BI_DATASET", 7L, "SELECT id FROM dataset_view", 10));
        assertFalse(ex.getMessage().contains("10.20.30.40"));
        assertFalse(ex.getMessage().contains("supersecret"));
        assertTrue(ex.getMessage().contains("[host]"));
        assertTrue(ex.getMessage().contains("password=******"));
    }
}
