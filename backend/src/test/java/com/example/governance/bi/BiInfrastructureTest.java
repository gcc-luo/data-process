package com.example.governance.bi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.security.AuditCatalog;
import com.example.governance.security.PermissionCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Base64;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiInfrastructureTest {
    @Test void permissionAndAuditCatalogIncludeBiDatasetEntries() {
        assertEquals("bi.dataset", PermissionCatalog.moduleForComponent("bi/datasets"));
        assertEquals(Set.of("bi.dataset"), PermissionCatalog.modulesForComponent("bi"));
        assertEquals("bi.dataset.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/datasets/tree"));
        assertEquals("bi.dataset.create", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/folders"));
        assertEquals("bi.dataset.update", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/datasets/12"));
        assertEquals("bi.dataset.delete", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/datasets/12"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/preview"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/sql/parse-fields"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/calc-field/validate"));
        assertEquals("新增BI数据集", AuditCatalog.actionLabel("bi.dataset.create"));
        assertEquals("BI数据集", AuditCatalog.objectTypeLabel("bi_dataset"));
    }

    @Test void dataSourceDeleteRejectsSourceReferencedByBiDataset() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:bi_ref_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE data_sources (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(120), source_type VARCHAR(32), version_profile VARCHAR(64), host VARCHAR(255), port INT, database_name VARCHAR(128), username VARCHAR(128), driver_id BIGINT, extra_options TEXT, password_cipher TEXT)");
        jdbc.execute("CREATE TABLE processing_tasks (id BIGINT PRIMARY KEY, task_type VARCHAR(16))");
        jdbc.execute("CREATE TABLE processing_task_versions (task_id BIGINT, version INT, configuration TEXT)");
        jdbc.execute("CREATE TABLE object_service_draft_refs (source_id BIGINT)");
        jdbc.execute("CREATE TABLE object_service_refs (source_id BIGINT)");
        jdbc.execute("CREATE TABLE bi_dataset_tables (id BIGINT AUTO_INCREMENT PRIMARY KEY, dataset_id BIGINT, node_key VARCHAR(64), source_id BIGINT)");

        var store = new DataSourceStore(jdbc, new CredentialCipher(Base64.getEncoder().encodeToString(new byte[32])));
        long id = store.create(new DataSourceDefinition("demo", "MYSQL:8.x", "127.0.0.1", 3306, "demo", "root"), "secret");
        jdbc.update("INSERT INTO bi_dataset_tables(dataset_id, node_key, source_id) VALUES (1, 'n_1', ?)", id);

        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        assertThrows(IllegalStateException.class, () -> tx.execute(status -> store.deleteUnused(id)));
    }
}
