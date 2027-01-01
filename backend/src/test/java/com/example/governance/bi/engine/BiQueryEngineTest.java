package com.example.governance.bi.engine;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.JoinField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.ObjectStore;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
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

class BiQueryEngineTest {
    private static DataSourceStore createStore(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE data_sources (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(120), source_type VARCHAR(32), version_profile VARCHAR(64), host VARCHAR(255), port INT, database_name VARCHAR(128), username VARCHAR(128), driver_id BIGINT, extra_options TEXT, password_cipher TEXT)");
        jdbc.execute("CREATE TABLE object_directories (id BIGINT AUTO_INCREMENT PRIMARY KEY, parent_id BIGINT, name VARCHAR(120), sort_order INT)");
        jdbc.execute("CREATE TABLE data_objects (id BIGINT AUTO_INCREMENT PRIMARY KEY, directory_id BIGINT, source_id BIGINT, catalog_name VARCHAR(255) DEFAULT '', schema_name VARCHAR(255) DEFAULT '', table_name VARCHAR(255), object_type VARCHAR(16), identity_hash CHAR(64) UNIQUE, display_name VARCHAR(200), description VARCHAR(1000) DEFAULT '', version BIGINT DEFAULT 1)");
        jdbc.execute("CREATE TABLE data_object_fields (id BIGINT AUTO_INCREMENT PRIMARY KEY, object_id BIGINT, ordinal_position INT, field_name VARCHAR(255), native_type VARCHAR(255), field_length INT, field_scale INT, nullable_state VARCHAR(10), primary_key_state VARCHAR(10), remarks VARCHAR(1000), classification_level VARCHAR(20) DEFAULT 'PUBLIC', masking_strategy VARCHAR(20) DEFAULT 'NONE')");
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        return new DataSourceStore(jdbc, new CredentialCipher(key));
    }

    @Test
    void executesSingleSourceSqlWithParamsCalculatedFieldsAndExcludedColumns() throws Exception {
        String dbA = "jdbc:h2:mem:bi_single_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection ca = DriverManager.getConnection(dbA, "sa", ""); Statement sa = ca.createStatement()) {
            sa.execute("CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT, amount DECIMAL(10,2), cost DECIMAL(10,2))");
            sa.execute("INSERT INTO orders VALUES (1, 101, 200.00, 120.00), (2, 102, 80.00, 50.00)");
        }

        var appDs = new DriverManagerDataSource("jdbc:h2:mem:bi_app_s_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(appDs);
        var store = createStore(jdbc);
        long idA = store.create(new DataSourceDefinition("dsA", "H2:2.x", "db-a.internal", 9092, "dbA", "sa"), "pwA");

        BiQueryEngine.DataSourceLookup provider = id -> new DriverManagerDataSource(dbA, "sa", "");
        var engine = new BiQueryEngine(store, provider, new ObjectStore(jdbc), new DataMaskingService());

        var singleUnion = new UnionNode("n_1", idA, "SQL", null, null, null,
                "SELECT id, amount, cost FROM orders WHERE amount >= ${min_amt}", "t1", null, List.of(), List.of());
        var singleFields = List.of(
                new DatasetField(null, "n_1", "ID", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 1),
                new DatasetField(null, "n_1", "COST", "成本", "NUMBER", "MEASURE", false, null, false, 2),
                new DatasetField(null, null, "calc_profit", "毛利", "NUMBER", "MEASURE", true, "[AMOUNT] - [COST]", true, 3)
        );
        var res = engine.preview(new PreviewRequest(
                singleUnion,
                List.of(new SqlParam("min_amt", "NUMBER", "100", "")),
                singleFields,
                Map.of("min_amt", "100"),
                50));

        assertEquals("SINGLE_SOURCE", res.executedMode());
        assertEquals(1, res.rows().size());
        assertEquals(3, res.columns().size());
        assertFalse(res.rows().get(0).containsKey("成本"));
        assertEquals(0, new BigDecimal("80.00").compareTo(new BigDecimal(String.valueOf(res.rows().get(0).get("毛利")))));
    }

    @Test
    void executesFederatedCalciteLeftAndInnerJoinAcrossDatabases() throws Exception {
        String dbA = "jdbc:h2:mem:bi_fed_a_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        String dbB = "jdbc:h2:mem:bi_fed_b_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection ca = DriverManager.getConnection(dbA, "sa", ""); Statement sa = ca.createStatement()) {
            sa.execute("CREATE TABLE orders (id INT PRIMARY KEY, customer_id INT, amount DECIMAL(10,2), cost DECIMAL(10,2))");
            sa.execute("INSERT INTO orders VALUES (1, 101, 200.00, 120.00), (2, 102, 80.00, 50.00), (3, 999, 30.00, 10.00)");
        }
        try (Connection cb = DriverManager.getConnection(dbB, "sa", ""); Statement sb = cb.createStatement()) {
            sb.execute("CREATE TABLE customers (id INT PRIMARY KEY, name VARCHAR(64), region VARCHAR(32))");
            sb.execute("INSERT INTO customers VALUES (101, 'Alice', 'East'), (102, 'Bob', 'West')");
        }

        var appDs = new DriverManagerDataSource("jdbc:h2:mem:bi_app_f_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(appDs);
        var store = createStore(jdbc);
        long idA = store.create(new DataSourceDefinition("dsA", "H2:2.x", "db-a.internal", 9092, "dbA", "sa"), "pwA");
        long idB = store.create(new DataSourceDefinition("dsB", "H2:2.x", "db-b.internal", 9092, "dbB", "sa"), "pwB");

        BiQueryEngine.DataSourceLookup provider = id -> new DriverManagerDataSource(id == idA ? dbA : dbB, "sa", "");
        var engine = new BiQueryEngine(store, provider, new ObjectStore(jdbc), new DataMaskingService());

        var leftChild = new UnionNode("n_2", idB, "DB", null, null, "CUSTOMERS", null, "t2", "LEFT",
                List.of(new JoinField("CUSTOMER_ID", "ID")), List.of());
        var leftRoot = new UnionNode("n_1", idA, "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of(leftChild));
        var fedFields = List.of(
                new DatasetField(null, "n_1", "ID", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_2", "NAME", "客户名称", "TEXT", "DIMENSION", false, null, true, 1),
                new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 2),
                new DatasetField(null, null, "margin", "毛利", "NUMBER", "MEASURE", true, "[AMOUNT] - [COST]", true, 3),
                new DatasetField(null, "n_1", "COST", "成本", "NUMBER", "MEASURE", false, null, false, 4)
        );

        var leftRes = engine.preview(new PreviewRequest(leftRoot, List.of(), fedFields, Map.of(), 10));
        assertEquals("FEDERATED", leftRes.executedMode());
        assertEquals(3, leftRes.rows().size());
        assertTrue(leftRes.rows().stream().anyMatch(r -> "Alice".equals(r.get("客户名称"))));
        assertTrue(leftRes.rows().stream().anyMatch(r -> r.get("客户名称") == null));

        var innerChild = new UnionNode("n_2", idB, "DB", null, "PUBLIC", "CUSTOMERS", null, "t2", "INNER",
                List.of(new JoinField("CUSTOMER_ID", "ID")), List.of());
        var innerRoot = new UnionNode("n_1", idA, "DB", null, "PUBLIC", "ORDERS", null, "t1", null, List.of(), List.of(innerChild));
        var innerRes = engine.preview(new PreviewRequest(innerRoot, List.of(), fedFields, Map.of(), 10));
        assertEquals("FEDERATED", innerRes.executedMode());
        assertEquals(2, innerRes.rows().size());
        assertFalse(innerRes.rows().stream().anyMatch(r -> r.get("客户名称") == null));

        // Federated native SQL node (without DS_<id> prefix) joined with DB node
        var fedSqlChild = new UnionNode("n_2", idB, "SQL", null, null, null,
                "SELECT id, name FROM customers WHERE region = ${region}",
                "t2", "INNER", List.of(new JoinField("CUSTOMER_ID", "ID")), List.of());
        var fedSqlRoot = new UnionNode("n_1", idA, "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of(fedSqlChild));
        var fedSqlRes = engine.preview(new PreviewRequest(
                fedSqlRoot,
                List.of(new SqlParam("region", "TEXT", "East", "")),
                fedFields,
                Map.of("region", "East"),
                10));
        assertEquals("FEDERATED", fedSqlRes.executedMode());
        assertEquals(1, fedSqlRes.rows().size());
        assertEquals("Alice", fedSqlRes.rows().get(0).get("客户名称"));
        assertEquals(0, new BigDecimal("80.00").compareTo(new BigDecimal(String.valueOf(fedSqlRes.rows().get(0).get("毛利")))));
    }

    @Test
    void parsesSqlFieldsAndInfersTypes() throws Exception {
        String dbA = "jdbc:h2:mem:bi_parse_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection ca = DriverManager.getConnection(dbA, "sa", ""); Statement sa = ca.createStatement()) {
            sa.execute("CREATE TABLE metrics (id INT PRIMARY KEY, title VARCHAR(64), amount DECIMAL(12,2), created_at TIMESTAMP, active BOOLEAN)");
            sa.execute("INSERT INTO metrics VALUES (1, 'A', 10.50, TIMESTAMP '2026-01-01 00:00:00', TRUE)");
        }

        var appDs = new DriverManagerDataSource("jdbc:h2:mem:bi_app_p_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(appDs);
        var store = createStore(jdbc);
        long idA = store.create(new DataSourceDefinition("dsA", "H2:2.x", "localhost", 9092, "dbA", "sa"), "pwA");

        var engine = new BiQueryEngine(store, id -> new DriverManagerDataSource(dbA, "sa", ""), new ObjectStore(jdbc), new DataMaskingService());
        List<DatasetField> fields = engine.parseSqlFields(
                idA,
                "SELECT id, title, amount, created_at, active FROM metrics WHERE amount >= ${min_amt}",
                List.of(new SqlParam("min_amt", "NUMBER", "0", "")),
                Map.of("min_amt", "5"));

        assertEquals(5, fields.size());
        assertEquals("NUMBER", fields.get(0).dataType());
        assertEquals("MEASURE", fields.get(0).fieldGroup());
        assertEquals("TEXT", fields.get(1).dataType());
        assertEquals("DIMENSION", fields.get(1).fieldGroup());
        assertEquals("NUMBER", fields.get(2).dataType());
        assertEquals("TIME", fields.get(3).dataType());
        assertEquals("BOOLEAN", fields.get(4).dataType());
        assertTrue(fields.stream().allMatch(DatasetField::checked));
    }

    @Test
    void clampsLimitAndSanitizesPasswordsAndHosts() throws Exception {
        String dbA = "jdbc:h2:mem:bi_limit_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection ca = DriverManager.getConnection(dbA, "sa", ""); Statement sa = ca.createStatement()) {
            sa.execute("CREATE TABLE items (id INT PRIMARY KEY)");
            for (int i = 1; i <= 5; i++) {
                sa.execute("INSERT INTO items VALUES (" + i + ")");
            }
        }

        var appDs = new DriverManagerDataSource("jdbc:h2:mem:bi_app_l_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(appDs);
        var store = createStore(jdbc);
        long idA = store.create(new DataSourceDefinition("dsA", "H2:2.x", "secret-db.corp.local", 9092, "dbA", "sa"), "pwA");
        var engine = new BiQueryEngine(store, id -> new DriverManagerDataSource(dbA, "sa", ""), new ObjectStore(jdbc), new DataMaskingService());

        var union = new UnionNode("n_1", idA, "DB", null, null, "ITEMS", null, "t1", null, List.of(), List.of());
        var fields = List.of(new DatasetField(null, "n_1", "ID", "ID", "NUMBER", "MEASURE", false, null, true, 0));

        // limit <= 0 clamps to 1
        var minLimitRes = engine.preview(new PreviewRequest(union, List.of(), fields, Map.of(), 0));
        assertEquals(1, minLimitRes.rows().size());

        // limit > 1000 clamps to 1000 (verified via compiled limit wrapping as well as execution)
        var maxLimitRes = engine.preview(new PreviewRequest(union, List.of(), fields, Map.of(), 5000));
        assertEquals(5, maxLimitRes.rows().size());

        assertEquals(1, BiQueryEngine.clampLimit(0));
        assertEquals(100, BiQueryEngine.clampLimit(null));
        assertEquals(1000, BiQueryEngine.clampLimit(5000));

        String rawErr = "Connection to jdbc:mysql://admin:UriPass99@secret-db.corp.local:3306/app failed; "
                + "password='TopSecret123'&passwd=\"qPass\"&pass=p1&pwd=xyz&secret=secVal&token=tokVal";
        String sanitized = BiQueryEngine.sanitizeMessage(rawErr, List.of(
                store.find(idA).orElseThrow(),
                new DataSourceDefinition("short", "H2:2.x", "db", 9092, "dbShort", "sa")));
        assertFalse(sanitized.contains("TopSecret123"));
        assertFalse(sanitized.contains("qPass"));
        assertFalse(sanitized.contains("p1"));
        assertFalse(sanitized.contains("xyz"));
        assertFalse(sanitized.contains("secVal"));
        assertFalse(sanitized.contains("tokVal"));
        assertFalse(sanitized.contains("UriPass99"));
        assertFalse(sanitized.contains("secret-db.corp.local"));
        assertTrue(sanitized.contains("jdbc:mysql://admin:******@[host]:3306/app"));
        assertTrue(sanitized.contains("password=******"));
        assertTrue(sanitized.contains("passwd=******"));
        assertTrue(sanitized.contains("pass=******"));
        assertTrue(sanitized.contains("pwd=******"));
        assertTrue(sanitized.contains("secret=******"));
        assertTrue(sanitized.contains("token=******"));

        // Verify preview wraps execution errors with sanitized IllegalStateException and drops raw cause
        javax.sql.DataSource failingDs = new org.springframework.jdbc.datasource.AbstractDataSource() {
            @Override public Connection getConnection() throws java.sql.SQLException {
                throw new java.sql.SQLException("Connect failed to secret-db.corp.local password=LivePassword99");
            }
            @Override public Connection getConnection(String username, String password) throws java.sql.SQLException {
                return getConnection();
            }
        };
        var failingEngine = new BiQueryEngine(store, id -> failingDs, new ObjectStore(jdbc), new DataMaskingService());
        var ex = assertThrows(IllegalStateException.class,
                () -> failingEngine.preview(new PreviewRequest(union, List.of(), fields, Map.of(), 10)));
        assertNull(ex.getCause());
        assertFalse(ex.getMessage().contains("LivePassword99"));
        assertFalse(ex.getMessage().contains("secret-db.corp.local"));
        assertTrue(ex.getMessage().contains("[host]"));
        assertTrue(ex.getMessage().contains("password=******"));

        // Verify SQLTimeoutException maps to BiQueryTimeoutException without exposing raw cause
        javax.sql.DataSource timeoutDs = new org.springframework.jdbc.datasource.AbstractDataSource() {
            @Override public Connection getConnection() throws java.sql.SQLException {
                throw new java.sql.SQLException("wrapper", new java.sql.SQLTimeoutException("driver timeout password=Secret"));
            }
            @Override public Connection getConnection(String username, String password) throws java.sql.SQLException {
                return getConnection();
            }
        };
        var timeoutEngine = new BiQueryEngine(store, id -> timeoutDs, new ObjectStore(jdbc), new DataMaskingService());
        var timeoutEx = assertThrows(BiQueryEngine.BiQueryTimeoutException.class,
                () -> timeoutEngine.preview(new PreviewRequest(union, List.of(), fields, Map.of(), 10)));
        assertNull(timeoutEx.getCause());
        assertTrue(timeoutEx.getMessage().contains("超时"));
    }

    @Test
    void twoPassCalcRefMapPreventsDisplayNameShadowingOriginName() {
        var root = new UnionNode("n_1", 1L, "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(null, "n_1", "AMOUNT", "COST", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "COST", "实际成本", "NUMBER", "MEASURE", false, null, true, 1),
                new DatasetField(null, null, "calc", "差额", "NUMBER", "MEASURE", true, "[AMOUNT] - [COST]", true, 2)
        );
        var compiled = BiDatasetSqlBuilder.build(root, List.of(), fields, Map.of(), Map.of(1L, BiDialect.H2), false);
        assertTrue(compiled.sql().contains("t1.\"AMOUNT\" - t1.\"COST\" AS \"差额\""), compiled.sql());
    }
}
