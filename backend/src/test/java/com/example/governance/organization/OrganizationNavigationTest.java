package com.example.governance.organization;

import com.example.governance.security.PermissionCatalog;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** Navigation exposes the Data Assets directory for datasource grants, the Processing directory (数据处理/处理任务) for workflow.task grants, plus System Management and its pages. */
class OrganizationNavigationTest {
    private record Fixture(JdbcTemplate jdbc, OrganizationService org) {}

    private Fixture fixture() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'默认部门')");
        return new Fixture(jdbc, new OrganizationService(jdbc, new DataSourceTransactionManager(db), new BCryptPasswordEncoder()));
    }

    private void grantUser(Fixture f, long userId, String username, long roleId, boolean roleEnabled, Set<String> permissions) {
        f.jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,deleted,security_version) VALUES (?,?,?,1,TRUE,FALSE,?)", userId, username, "hash", UUID.randomUUID().toString());
        f.jdbc.update("INSERT INTO roles(id,name,role_key,enabled) VALUES (?,?,?,?)", roleId, username + "-role", "role_" + roleId, roleEnabled);
        f.jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (?,?)", userId, roleId);
        for (String permission : permissions) f.jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES (?,?)", roleId, permission);
    }

    private List<String> components(Fixture f, String username) {
        return f.org.navigation(username).stream().map(OrganizationService.Menu::component).toList();
    }

    @Test void fullGrantsSeeAssetDirectoryAndSystemManagement() {
        var f = fixture();
        grantUser(f, 10, "admin", 10, true, PermissionCatalog.codes());
        var rows = f.org.navigation("admin");
        var roots = rows.stream().filter(menu -> menu.parentId() == null).map(OrganizationService.Menu::component).toList();
        assertEquals(List.of("home", "assets", "processing", "services", "bi", "askdata", "system"), roots);
        var biRoot = rows.stream().filter(menu -> menu.parentId() == null && "bi".equals(menu.component())).findFirst().orElseThrow();
        assertEquals("数据大屏", biRoot.name());
        var components = components(f, "admin");
        assertEquals(28, components.size());
        assertTrue(components.containsAll(List.of("home", "assets", "assets/sources", "assets/drivers", "assets/dictionary", "assets/objects", "assets/lineage", "processing", "processing/tasks", "services", "services/manage", "services/spaces", "bi", "bi/dashboards", "bi/datasets", "bi/screens", "askdata", "askdata/chat", "askdata/knowledge", "askdata/models", "askdata/logs", "system/departments", "system/roles", "system/users", "system/menus", "system/permissions", "system/audit")));
        assertFalse(components.contains("assets/datasets"));
    }

    @Test void singleSystemGrantOnlyOpensItsOwnPage() {
        var f = fixture();
        grantUser(f, 10, "dept", 10, true, Set.of("system.department.read"));
        var components = components(f, "dept");
        assertEquals(3, components.size());
        assertTrue(components.containsAll(List.of("home", "system", "system/departments")));
    }

    @Test void platformGrantsOpenMatchingAssetPages() {
        var f = fixture();
        grantUser(f, 10, "operator", 10, true, Set.of("datasource.source.create", "workflow.task.execute"));
        var components = components(f, "operator");
        assertEquals(5, components.size());
        assertTrue(components.containsAll(List.of("home", "assets", "assets/sources", "processing", "processing/tasks")));
    }

    @Test void taskGrantOpensProcessingPageOnly() {
        var f = fixture();
        grantUser(f, 10, "task", 10, true, Set.of("workflow.task.read"));
        var components = components(f, "task");
        assertEquals(3, components.size());
        assertTrue(components.containsAll(List.of("home", "processing", "processing/tasks")));
    }

    @Test void askDataGrantOpensCorrespondingAskDataMenu() {
        var f = fixture();
        grantUser(f, 10, "ask_kb", 10, true, Set.of("askdata.knowledge.read"));
        var components = components(f, "ask_kb");
        assertEquals(3, components.size());
        assertTrue(components.containsAll(List.of("home", "askdata", "askdata/knowledge")));
    }

    @Test void legacyDatasetMenuAndPermissionsAreRemoved() {
        var f = fixture();
        assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='assets/datasets'", Integer.class));
        assertFalse(PermissionCatalog.codes().contains("datasource.dataset.read"));
        assertFalse(PermissionCatalog.codes().contains("datasource.query.read"));
        assertFalse(PermissionCatalog.codes().contains("report.report.read"));
        assertFalse(PermissionCatalog.codes().contains("report.dashboard.read"));
    }

    @Test void noGrantsOrDisabledRoleMeansEmptyNavigation() {
        var f = fixture();
        grantUser(f, 10, "none", 10, true, Set.of());
        assertEquals(List.of(), components(f, "none"));
        grantUser(f, 11, "disabled", 11, false, PermissionCatalog.codes());
        assertEquals(List.of(), components(f, "disabled"));
    }

    @Test void menuManagementCannotRegisterPlatformPages() {
        var f = fixture();
        assertThrows(IllegalArgumentException.class, () -> f.org.createMenu("资产副本", null, "M", 0, "/assets-copy", "assets", "database", true, true));
    }
}
