package com.example.governance.bi.dataset;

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
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.JoinField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.engine.BiQueryEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiDatasetStoreTest {

    private record TestEnv(
            JdbcTemplate jdbc,
            DataSourceTransactionManager tx,
            BiDatasetGroupStore groupStore,
            BiDatasetStore datasetStore,
            long source1Id,
            long source2Id) {}

    private TestEnv setupEnv() throws Exception {
        var db = new DriverManagerDataSource(
                "jdbc:h2:mem:bi_store_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        var tx = new DataSourceTransactionManager(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) "
                + "VALUES (1,'analyst','hash',1,TRUE,'v1')");

        var sources = new DataSourceStore(jdbc, new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32])));
        long source1Id = sources.create(
                new DataSourceDefinition("pg_orders", "POSTGRESQL:15", "127.0.0.1", 5432, "app", "postgres"),
                "secret");
        long source2Id = sources.create(
                new DataSourceDefinition("mysql_users", "MYSQL:8.x", "127.0.0.1", 3306, "crm", "root"),
                "secret");

        var groupStore = new BiDatasetGroupStore(jdbc, tx);
        var datasetStore = new BiDatasetStore(jdbc, tx, new ObjectMapper());
        return new TestEnv(jdbc, tx, groupStore, datasetStore, source1Id, source2Id);
    }

    @Test
    void folderLifecycleDuplicateSiblingCycleAndNonEmptyDelete() throws Exception {
        TestEnv env = setupEnv();
        long rootFinance = env.groupStore().createFolder(null, "财务域", 1L);
        long rootMarketing = env.groupStore().createFolder(null, "营销域", 1L);
        long childOrders = env.groupStore().createFolder(rootFinance, "订单明细", 1L);

        // Duplicate sibling folder rejected under same parent, allowed under different parent
        assertThrows(IllegalStateException.class,
                () -> env.groupStore().createFolder(rootFinance, "订单明细", 1L));
        long otherChild = env.groupStore().createFolder(rootMarketing, "订单明细", 1L);
        assertTrue(otherChild > 0);

        // Keyword filtering preserves matching nodes and their ancestor folders
        List<TreeNode> filtered = env.groupStore().listTree("订单");
        assertEquals(4, filtered.size());
        assertTrue(filtered.stream().anyMatch(n -> n.id() == rootFinance));
        assertTrue(filtered.stream().anyMatch(n -> n.id() == childOrders));
        assertTrue(filtered.stream().anyMatch(n -> n.id() == rootMarketing));
        assertTrue(filtered.stream().anyMatch(n -> n.id() == otherChild));

        // Self-parenting and cycle detection on updateFolder
        assertThrows(IllegalArgumentException.class,
                () -> env.groupStore().updateFolder(rootFinance, rootFinance, "财务域"));
        assertThrows(IllegalArgumentException.class,
                () -> env.groupStore().updateFolder(rootFinance, childOrders, "财务域"));

        // Non-empty folder delete rejected with exact IllegalStateException message
        IllegalStateException nonEmpty = assertThrows(IllegalStateException.class,
                () -> env.groupStore().deleteFolder(rootFinance));
        assertEquals("目录非空，请先移除子目录或数据集", nonEmpty.getMessage());

        // Delete leaves then parents
        assertTrue(env.groupStore().deleteFolder(childOrders));
        assertTrue(env.groupStore().deleteFolder(rootFinance));
        assertFalse(env.groupStore().deleteFolder(rootFinance));
    }

    @Test
    void datasetCreateFindUpdateAndDelete() throws Exception {
        TestEnv env = setupEnv();
        long folderA = env.groupStore().createFolder(null, "交易分析", 1L);
        long folderB = env.groupStore().createFolder(null, "用户分析", 1L);

        UnionNode rootNode = new UnionNode(
                "n_1", env.source1Id(), "DB", null, "public", "orders", null, "t1", null, List.of(), List.of());
        List<DatasetField> fields = List.of(
                new DatasetField(null, "n_1", "id", "订单ID", "NUMBER", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_1", "amount", "订单金额", "NUMBER", "MEASURE", false, null, true, 1),
                new DatasetField(null, null, "tax", "预估税费", "NUMBER", "MEASURE", true, "[订单金额] * 0.1", true, 2));
        List<SqlParam> params = List.of(new SqlParam("min_amt", "NUMBER", "0", "最小金额"));

        long datasetId = env.datasetStore().create(
                new SaveDatasetRequest(folderA, "订单宽表", "包含订单基础信息", rootNode, params, fields), 1L);
        assertTrue(datasetId > 0);

        // Duplicate dataset sibling rejected
        assertThrows(IllegalStateException.class, () -> env.datasetStore().create(
                new SaveDatasetRequest(folderA, "订单宽表", "", rootNode, List.of(), fields), 1L));

        Optional<DatasetDetail> foundOpt = env.datasetStore().find(datasetId);
        assertTrue(foundOpt.isPresent());
        DatasetDetail detail = foundOpt.get();
        assertEquals(folderA, detail.parentId());
        assertEquals("订单宽表", detail.name());
        assertEquals("SINGLE_SOURCE", detail.mode());
        assertEquals("n_1", detail.union().nodeKey());
        assertEquals(1, detail.sqlParams().size());
        assertEquals(3, detail.fields().size());

        // Non-folder (DATASET) group node returns false on folder update/delete
        assertFalse(env.groupStore().updateFolder(detail.groupId(), folderA, "订单宽表"));
        assertFalse(env.groupStore().deleteFolder(detail.groupId()));

        // Tree includes dataset under folderA
        List<TreeNode> tree = env.groupStore().listTree("订单宽表");
        assertEquals(2, tree.size());
        assertTrue(tree.stream().anyMatch(n -> "FOLDER".equals(n.nodeType()) && n.id() == folderA));
        assertTrue(tree.stream().anyMatch(n -> "DATASET".equals(n.nodeType())
                && Long.valueOf(datasetId).equals(n.datasetId())
                && "SINGLE_SOURCE".equals(n.mode())));

        // Update to federated dataset and move to folderB
        UnionNode childUser = new UnionNode(
                "n_2", env.source2Id(), "DB", null, null, "users", null, "t2",
                "LEFT", List.of(new JoinField("user_id", "id")), List.of());
        UnionNode federatedUnion = new UnionNode(
                "n_1", env.source1Id(), "DB", null, "public", "orders", null, "t1",
                null, List.of(), List.of(childUser));
        List<DatasetField> updatedFields = List.of(
                new DatasetField(null, "n_1", "id", "订单ID", "NUMBER", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_2", "name", "客户姓名", "TEXT", "DIMENSION", false, null, true, 1));

        assertTrue(env.datasetStore().update(datasetId,
                new SaveDatasetRequest(folderB, "订单用户联合表", "联邦数据集", federatedUnion, List.of(), updatedFields)));

        DatasetDetail updated = env.datasetStore().find(datasetId).orElseThrow();
        assertEquals(folderB, updated.parentId());
        assertEquals("订单用户联合表", updated.name());
        assertEquals("FEDERATED", updated.mode());
        assertEquals(1, updated.union().children().size());
        assertEquals(2, updated.fields().size());

        // Duplicate displayName rejected on update
        List<DatasetField> dupFields = List.of(
                new DatasetField(null, "n_1", "id", "重复名", "NUMBER", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_2", "name", "重复名", "TEXT", "DIMENSION", false, null, true, 1));
        assertThrows(IllegalArgumentException.class, () -> env.datasetStore().update(datasetId,
                new SaveDatasetRequest(folderB, "订单用户联合表", "", federatedUnion, List.of(), dupFields)));

        // Non-empty folderB cannot be deleted while dataset is inside
        assertThrows(IllegalStateException.class, () -> env.groupStore().deleteFolder(folderB));

        // Missing dataset update/delete return false
        assertFalse(env.datasetStore().update(99999L,
                new SaveDatasetRequest(folderB, "不存在", "", federatedUnion, List.of(), updatedFields)));
        assertFalse(env.datasetStore().delete(99999L));

        // Delete dataset removes both bi_datasets and bi_dataset_groups entry, allowing folderB delete
        assertTrue(env.datasetStore().delete(datasetId));
        assertTrue(env.datasetStore().find(datasetId).isEmpty());
        assertTrue(env.groupStore().deleteFolder(folderB));
        assertTrue(env.groupStore().deleteFolder(folderA));
    }

    @Test
    void syncNodeFieldsPreservesExistingAndDisambiguatesCollisions() throws Exception {
        TestEnv env = setupEnv();
        UnionNode child = new UnionNode(
                "n_2", env.source2Id(), "DB", null, null, "users", null, "t2",
                "LEFT", List.of(new JoinField("user_id", "id")), List.of());
        UnionNode root = new UnionNode(
                "n_1", env.source1Id(), "DB", null, "public", "orders", null, "t1",
                null, List.of(), List.of(child));

        List<DatasetField> initial = List.of(
                new DatasetField(null, "n_1", "id", "订单ID", "NUMBER", "DIMENSION", false, null, true, 0),
                new DatasetField(null, "n_1", "amount", "金额", "NUMBER", "MEASURE", false, null, false, 1),
                new DatasetField(null, "n_2", "name", "客户名", "TEXT", "DIMENSION", false, null, true, 2),
                new DatasetField(null, null, "calc_amt", "含税金额", "NUMBER", "MEASURE", true, "[金额] * 1.13", true, 3));

        long datasetId = env.datasetStore().create(
                new SaveDatasetRequest(null, "订单同步测试", "", root, List.of(), initial), 1L);

        // Sync discovered columns for n_1:
        // - id & amount already exist -> displayName, fieldGroup, checked must be preserved
        // - name collides with n_2's displayName "客户名" -> must be disambiguated with nodeKey / suffix
        // - status is brand new -> added directly
        List<DatasetField> discovered = List.of(
                new DatasetField(null, "n_1", "id", "id", "NUMBER", "MEASURE", false, null, false, 0),
                new DatasetField(null, "n_1", "amount", "amount", "NUMBER", "DIMENSION", false, null, true, 1),
                new DatasetField(null, "n_1", "name", "客户名", "TEXT", "DIMENSION", false, null, true, 2),
                new DatasetField(null, "n_1", "status", "订单状态", "TEXT", "DIMENSION", false, null, true, 3));

        int added = env.datasetStore().syncNodeFields(datasetId, "n_1", discovered);
        assertEquals(2, added);

        List<DatasetField> fields = env.datasetStore().fields(datasetId);
        assertEquals(6, fields.size());

        DatasetField idField = fields.stream()
                .filter(f -> "n_1".equals(f.tableNodeKey()) && "id".equals(f.originName()))
                .findFirst().orElseThrow();
        assertEquals("订单ID", idField.displayName());
        assertEquals("DIMENSION", idField.fieldGroup());
        assertTrue(idField.checked());

        DatasetField amountField = fields.stream()
                .filter(f -> "n_1".equals(f.tableNodeKey()) && "amount".equals(f.originName()))
                .findFirst().orElseThrow();
        assertEquals("金额", amountField.displayName());
        assertEquals("MEASURE", amountField.fieldGroup());
        assertFalse(amountField.checked());

        DatasetField calcField = fields.stream().filter(DatasetField::isCalculated).findFirst().orElseThrow();
        assertEquals("含税金额", calcField.displayName());

        DatasetField newNameField = fields.stream()
                .filter(f -> "n_1".equals(f.tableNodeKey()) && "name".equals(f.originName()))
                .findFirst().orElseThrow();
        assertNotEquals("客户名", newNameField.displayName());
        assertTrue(newNameField.displayName().contains("n_1"));

        DatasetField statusField = fields.stream()
                .filter(f -> "n_1".equals(f.tableNodeKey()) && "status".equals(f.originName()))
                .findFirst().orElseThrow();
        assertEquals("订单状态", statusField.displayName());
    }

    @Test
    void folderRenameMoveSqlNodeAndBiConfigurationBeans() throws Exception {
        TestEnv env = setupEnv();
        long dir1 = env.groupStore().createFolder(null, "主题域一", 1L);
        long dir2 = env.groupStore().createFolder(null, "主题域二", 1L);
        assertTrue(env.groupStore().updateFolder(dir2, dir1, "二级主题"));
        List<TreeNode> tree = env.groupStore().listTree(null);
        TreeNode moved = tree.stream().filter(n -> n.id() == dir2).findFirst().orElseThrow();
        assertEquals(dir1, moved.parentId());
        assertEquals("二级主题", moved.name());

        UnionNode sqlNode = new UnionNode(
                "sql_1", env.source1Id(), "SQL", null, null, null, "SELECT id, total FROM orders", "q1",
                null, List.of(), List.of());
        List<DatasetField> badTypeFields = List.of(
                new DatasetField(null, "sql_1", "id", "ID", "INVALID", "DIMENSION", false, null, true, 0));
        assertThrows(IllegalArgumentException.class, () -> env.datasetStore().create(
                new SaveDatasetRequest(dir2, "SQL数据集", "", sqlNode, List.of(), badTypeFields), 1L));

        List<DatasetField> validFields = List.of(
                new DatasetField(null, "sql_1", "id", "ID", "NUMBER", "DIMENSION", false, null, true, 0));
        long sqlDsId = env.datasetStore().create(
                new SaveDatasetRequest(dir2, "SQL数据集", "", sqlNode, List.of(), validFields), 1L);
        assertEquals("SQL", env.jdbc().queryForObject(
                "SELECT table_type FROM bi_dataset_tables WHERE dataset_id=?", String.class, sqlDsId));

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
                });
    }
}
