package com.example.governance.askdata;

import com.example.governance.security.PermissionCatalog;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AskDataMigrationAndPermissionTest {
    @Test
    void registersSixteenAskDataPermissionsAndRoutes() {
        var codes = PermissionCatalog.entries().stream()
                .map(PermissionCatalog.Entry::code)
                .filter(c -> c.startsWith("askdata."))
                .toList();
        assertEquals(16, codes.size());
        assertEquals("askdata.chat.use", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/chat/stream"));
        assertEquals("askdata.knowledge.read", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/knowledge/retrieval-debug"));
        assertEquals("askdata.model.test", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/models/1/test"));
        assertEquals("askdata.log.promote", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/askdata/logs/1/promote"));
    }

    @Test
    void migratesAskDataTablesMenusAndPermissionsInH2() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='askdata' OR component LIKE 'askdata/%'", Integer.class));
        assertEquals(16, jdbc.queryForObject("SELECT COUNT(*) FROM permission_catalog WHERE module_code LIKE 'askdata.%'", Integer.class));
        assertDoesNotThrow(() -> jdbc.queryForObject("SELECT COUNT(*) FROM askdata_models", Integer.class));
        assertDoesNotThrow(() -> jdbc.queryForObject("SELECT COUNT(*) FROM askdata_knowledge_chunks", Integer.class));
        assertDoesNotThrow(() -> jdbc.queryForObject("SELECT COUNT(*) FROM askdata_messages", Integer.class));
    }
}
