package com.example.governance.serviceapi;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ServiceMigrationTest {
    private DriverManagerDataSource database() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    @Test void upgradesOldServiceAndKeepsObjectWhileDroppingLegacyDatasets() {
        var db = database();
        Flyway.configure().locations("classpath:db/migration").dataSource(db).target("41").load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1701,'migration-dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1701,'migration-user','hash',1701,TRUE,'v')");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (1701,'migration-source','MYSQL','MYSQL:8.x','localhost',3306,'db','u','cipher')");
        jdbc.update("INSERT INTO datasets(id,source_id,name,table_name) VALUES (1701,1701,'migration-dataset','customer')");
        jdbc.update("INSERT INTO object_directories(id,name) VALUES (1701,'migration-directory')");
        jdbc.update("INSERT INTO data_objects(id,directory_id,source_id,catalog_name,schema_name,table_name,object_type,identity_hash,display_name) VALUES (1701,1701,1701,'db','','customer','TABLE',?,'migration-object')", "a".repeat(64));
        jdbc.update("INSERT INTO data_services(id,creator_id,dataset_id,name,fields_json,row_limit,state,created_at) VALUES (1701,1701,1701,'legacy','[]',10,'PUBLISHED',CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO service_callers(id,name,user_id,token_hash,enabled,limit_per_minute,window_epoch,window_count,user_security_version) VALUES (1701,'legacy-caller',1701,?,TRUE,60,0,0,'v')", "b".repeat(64));
        jdbc.update("INSERT INTO service_grants(service_id,caller_id) VALUES (1701,1701)");
        jdbc.update("INSERT INTO service_invocations(id,service_id,caller_id,started_at,outcome) VALUES (1701,1701,1701,CURRENT_TIMESTAMP,'SUCCESS')");

        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();

        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM datasets", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM data_objects WHERE id=1701", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM object_services", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM service_space_keys", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services' AND menu_type='D' AND parent_id IS NULL", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services/manage' AND menu_type='M'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services/spaces' AND menu_type='M'", Integer.class));
        assertEquals(15, jdbc.queryForObject("SELECT COUNT(*) FROM permission_catalog WHERE module_code IN ('service.definition','service.space')", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM permission_catalog WHERE module_code IN ('service.service','service.caller','service.credential')", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM data_services", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM service_callers", Integer.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.queryForObject("SELECT COUNT(*) FROM service_source_credentials", Integer.class));
    }

    @Test void migratesEmptyInstallation() {
        var db = database();
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM object_services", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM service_spaces", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services/manage'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM menus WHERE component='services/spaces'", Integer.class));
    }
}
