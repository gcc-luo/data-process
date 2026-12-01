package com.example.governance.mysql;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "governance.mysql.test", matches = "true")
class MySqlServiceMigrationTest {
    @Test void migratesFromV42ToV43AndVerifiesNewSchema() {
        String url = System.getProperty("governance.mysql.url");
        String user = System.getProperty("governance.mysql.user");
        String password = System.getProperty("governance.mysql.password", "");
        var db = new DriverManagerDataSource(url, user, password);
        var jdbc = new JdbcTemplate(db);

        Flyway.configure().dataSource(db).locations("classpath:db/mysql").target("42").load().migrate();
        Flyway.configure().dataSource(db).locations("classpath:db/mysql").load().migrate();

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM object_services", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM service_spaces", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services/manage'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services/spaces'", Integer.class));
        assertEquals(15, jdbc.queryForObject("SELECT COUNT(*) FROM permission_catalog WHERE module_code IN ('service.definition','service.space')", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM data_services", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM service_source_credentials", Integer.class));
    }
}
