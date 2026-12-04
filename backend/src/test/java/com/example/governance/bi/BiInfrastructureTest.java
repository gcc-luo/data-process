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
        assertEquals("bi.dashboard", PermissionCatalog.moduleForComponent("bi/dashboards"));
        assertEquals("bi.dashboard", PermissionCatalog.moduleForComponent("bi"));
        assertEquals(Set.of("bi.dashboard", "bi.dataset", "bi.screen"), PermissionCatalog.modulesForComponent("bi"));
        assertEquals("bi.dataset.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/datasets/tree"));
        assertEquals("bi.dataset.create", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/folders"));
        assertEquals("bi.dataset.update", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/datasets/12"));
        assertEquals("bi.dataset.delete", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/datasets/12"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/preview"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/sql/parse-fields"));
        assertEquals("bi.dataset.preview", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/datasets/calc-field/validate"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/dashboards/tree"));
        assertEquals("bi.dashboard.create", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/dashboards/folders"));
        assertEquals("bi.dashboard.update", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/dashboards/folders/5"));
        assertEquals("bi.dashboard.delete", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/dashboards/folders/5"));
        assertEquals("bi.dashboard.publish", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/dashboards/9/publish"));
        assertEquals("bi.dashboard.publish", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/dashboards/9/unpublish"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/dashboards/9"));
        assertEquals("bi.dashboard.create", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/dashboards"));
        assertEquals("bi.dashboard.update", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/dashboards/9"));
        assertEquals("bi.dashboard.delete", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/dashboards/9"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/charts/dashboard/9"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/charts/data"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/charts/field-values"));
        assertEquals("bi.screen.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/screens/chart-data"));
        assertEquals("bi.screen.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/screens/field-values"));
        assertEquals("bi.screen.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/screens/9/share"));
        assertEquals("bi.screen.publish", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/screens/9/share"));
        assertEquals("bi.screen.publish", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/screens/9/share"));
        assertEquals("bi.screen.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/screens/export/excel"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/bi/dashboards/9/share"));
        assertEquals("bi.dashboard.publish", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/dashboards/9/share"));
        assertEquals("bi.dashboard.publish", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/dashboards/9/share"));
        assertEquals("bi.dashboard.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/charts/export/excel"));
        assertEquals("配置BI大屏分享", AuditCatalog.actionLabel("bi.screen.share.save"));
        assertEquals("配置BI仪表板分享", AuditCatalog.actionLabel("bi.dashboard.share.save"));
        assertEquals("bi.dashboard.update", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/bi/charts"));
        assertEquals("bi.dashboard.update", PermissionCatalog.permissionFor(HttpMethod.PUT, "/api/bi/charts/15"));
        assertEquals("bi.dashboard.update", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/bi/charts/15"));
        assertEquals("新增BI数据集", AuditCatalog.actionLabel("bi.dataset.create"));
        assertEquals("BI数据集", AuditCatalog.objectTypeLabel("bi_dataset"));
        assertEquals("新增BI仪表板目录", AuditCatalog.actionLabel("bi.dashboard.folder.create"));
        assertEquals("修改BI仪表板目录", AuditCatalog.actionLabel("bi.dashboard.folder.update"));
        assertEquals("删除BI仪表板目录", AuditCatalog.actionLabel("bi.dashboard.folder.delete"));
        assertEquals("新增BI仪表板", AuditCatalog.actionLabel("bi.dashboard.create"));
        assertEquals("修改BI仪表板", AuditCatalog.actionLabel("bi.dashboard.update"));
        assertEquals("删除BI仪表板", AuditCatalog.actionLabel("bi.dashboard.delete"));
        assertEquals("发布BI仪表板", AuditCatalog.actionLabel("bi.dashboard.publish"));
        assertEquals("撤回BI仪表板", AuditCatalog.actionLabel("bi.dashboard.unpublish"));
        assertEquals("新增BI图表", AuditCatalog.actionLabel("bi.chart.create"));
        assertEquals("修改BI图表", AuditCatalog.actionLabel("bi.chart.update"));
        assertEquals("删除BI图表", AuditCatalog.actionLabel("bi.chart.delete"));
        assertEquals("BI仪表板目录", AuditCatalog.objectTypeLabel("bi_dashboard_folder"));
        assertEquals("BI仪表板", AuditCatalog.objectTypeLabel("bi_dashboard"));
        assertEquals("BI图表", AuditCatalog.objectTypeLabel("bi_chart"));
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
