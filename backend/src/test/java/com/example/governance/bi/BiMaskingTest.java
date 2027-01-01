package com.example.governance.bi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.chart.BiChartModels.FieldValuesRequest;
import com.example.governance.bi.chart.BiChartQueryEngine;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewRequest;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewResult;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.dataobject.ClassificationLevel;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.MaskingStrategy;
import com.example.governance.dataobject.ObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** BI 链路结果层脱敏：分级字段默认脱敏，持 view_plaintext 权限返回明文，未命中别名原样。 */
class BiMaskingTest {
    private static final String PHONE = "13812341234";

    private record Env(javax.sql.DataSource appDs, JdbcTemplate jdbc, ObjectStore objects, BiQueryEngine engine, long sourceId) {}

    private static Env setupEnv() throws Exception {
        String db = "jdbc:h2:mem:bi_mask_src_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(db, "sa", ""); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE users (id INT PRIMARY KEY, phone VARCHAR(20))");
            s.execute("INSERT INTO users VALUES (1, '" + PHONE + "')");
        }

        var appDs = new DriverManagerDataSource(
                "jdbc:h2:mem:bi_mask_app_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(appDs).load().migrate();
        var jdbc = new JdbcTemplate(appDs);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1, '研发部')");
        jdbc.update("INSERT INTO users(id, username, password_hash, department_id, enabled, security_version) "
                + "VALUES (1, 'analyst', 'hash', 1, TRUE, 'v1')");

        var dataSourceStore = new DataSourceStore(jdbc, new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32])));
        long sourceId = dataSourceStore.create(
                new DataSourceDefinition("dsA", "H2:2.x", "db-a.internal", 9092, "dbA", "sa"), "pwA");

        var objectStore = new ObjectStore(jdbc);
        long dirId = objectStore.createDirectory("BI 分级测试", null);
        long objectId = objectStore.register(dirId,
                new ObjectStore.Identity(sourceId, null, null, "USERS", "TABLE"), "用户表", "",
                List.of(new ObjectStore.Field(1, "id", "INT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "phone", "VARCHAR", 20, null, "YES", "NO", null)));
        objectStore.saveFieldClassification(objectId, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK);

        BiQueryEngine.DataSourceLookup lookup = id -> new DriverManagerDataSource(db, "sa", "");
        var engine = new BiQueryEngine(dataSourceStore, lookup, objectStore, new DataMaskingService());
        return new Env(appDs, jdbc, objectStore, engine, sourceId);
    }

    private static PreviewResult preview(Env env, String displayName) {
        var union = new UnionNode("n_1", env.sourceId(), "DB", null, null, "USERS", null, "t1", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(null, "n_1", "ID", "id", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "PHONE", displayName, "TEXT", "DIMENSION", false, null, true, 1));
        return env.engine().preview(new PreviewRequest(union, List.of(), fields, Map.of(), 10));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void previewMasksConfidentialFieldWithoutPermission() throws Exception {
        Env env = setupEnv();
        SecurityContextHolder.clearContext();

        PreviewResult res = preview(env, "phone");
        assertEquals("1****4", res.rows().get(0).get("phone"));
    }

    @Test
    void previewReturnsPlaintextWithViewPlaintextPermission() throws Exception {
        Env env = setupEnv();
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("analyst", "pw", "data.mask.view_plaintext"));

        PreviewResult res = preview(env, "phone");
        assertEquals(PHONE, res.rows().get(0).get("phone"));
    }

    @Test
    void previewMasksRenamedDisplayNameOfConfidentialField() throws Exception {
        Env env = setupEnv();
        SecurityContextHolder.clearContext();

        PreviewResult res = preview(env, "手机号");
        assertEquals("1****4", res.rows().get(0).get("手机号"));
        assertFalse(res.rows().get(0).containsKey("phone"));
    }

    @Test
    void previewLeavesTrueAggregateAliasUntouched() throws Exception {
        Env env = setupEnv();
        SecurityContextHolder.clearContext();

        var union = new UnionNode("n_1", env.sourceId(), "DB", null, null, "USERS", null, "t1", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(null, "n_1", "ID", "id", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "PHONE", "phone", "TEXT", "DIMENSION", false, null, true, 1),
                new DatasetField(null, null, "calc_phone", "手机号", "TEXT", "DIMENSION", true, "[PHONE]", true, 2));
        var res = env.engine().preview(new PreviewRequest(union, List.of(), fields, Map.of(), 10));
        assertEquals("1****4", res.rows().get(0).get("phone"));
        assertEquals(PHONE, res.rows().get(0).get("手机号"));
    }

    @Test
    void chartFieldValuesAreMaskedWithoutPermission() throws Exception {
        Env env = setupEnv();
        SecurityContextHolder.clearContext();

        var tx = new DataSourceTransactionManager(env.appDs());
        var groupStore = new BiDatasetGroupStore(env.jdbc(), tx);
        var datasetStore = new BiDatasetStore(env.jdbc(), tx, new ObjectMapper());
        long groupId = groupStore.createFolder(null, "BI 脱敏", 1L);
        var union = new UnionNode("n_1", env.sourceId(), "DB", null, null, "USERS", null, "t1", null, List.of(), List.of());
        var fields = List.of(
                new DatasetField(null, "n_1", "ID", "id", "NUMBER", "MEASURE", false, null, true, 0),
                new DatasetField(null, "n_1", "PHONE", "phone", "TEXT", "DIMENSION", false, null, true, 1));
        long datasetId = datasetStore.create(new SaveDatasetRequest(groupId, "用户数据集", "", union, List.of(), fields), 1L);

        var chartEngine = new BiChartQueryEngine(datasetStore, env.engine());
        List<Object> values = chartEngine.queryFieldValues(
                new FieldValuesRequest(datasetId, "phone", null, Map.of(), 50));
        assertEquals(List.of("1****4"), values);
    }
}
