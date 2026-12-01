package com.example.governance.serviceapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ServiceDefinitionStoreTest {
    @Test void deletesDraftAndOfflineServiceWhilePreservingPublishedHistory() {
        var f = fixture();
        long draft = f.store.create(1, definition("draft", "draft"));
        f.store.delete(draft);
        assertThrows(IllegalArgumentException.class, () -> f.store.find(draft));
        assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_draft_refs WHERE service_id=?", Integer.class, draft));

        long id = f.store.create(1, definition("published", "published"));
        f.store.publish(id, 1, 1);
        assertThrows(IllegalStateException.class, () -> f.store.delete(id));
        f.jdbc.update("INSERT INTO service_spaces(id,name) VALUES (1,'space')");
        f.jdbc.update("INSERT INTO service_space_grants(space_id,service_id,limit_per_minute) VALUES (1,?,10)", id);
        f.store.offline(id);
        f.store.delete(id);
        assertEquals(0, f.store.list("", "", 1, 10).total());
        assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM service_space_grants WHERE service_id=?", Integer.class, id));
        assertEquals("published", f.store.version(id, 1).name());
        assertThrows(IllegalArgumentException.class, () -> f.store.publish(id, 1, 1));
    }
    @Test void publishedSnapshotRemainsStableUntilRepublished() {
        var f = fixture();
        long id = f.store.create(1, definition("original", "customer"));
        assertEquals(1, f.store.find(id).revision());
        assertEquals(1, f.store.publish(id, 1, 1));
        assertEquals("original", f.store.published(id).name());
        assertEquals(2, f.store.save(id, 1, definition("changed", "customer")));
        assertEquals("original", f.store.published(id).name());
        assertThrows(IllegalStateException.class, () -> f.store.save(id, 1, definition("stale", "customer")));
        assertEquals(2, f.store.publish(id, 2, 1));
        assertEquals("changed", f.store.published(id).name());
        assertEquals("original", f.store.version(id, 1).name());
        assertEquals(2, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_versions WHERE service_id=?", Integer.class, id));
        f.store.offline(id);
        assertThrows(IllegalStateException.class, () -> f.store.published(id));
        assertEquals(0, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_routes WHERE service_id=?", Integer.class, id));
    }

    @Test void routeConflictRollsBackAndPreservesOriginalRoute() {
        var f = fixture();
        long first = f.store.create(1, definition("first", "first"));
        long second = f.store.create(1, definition("second", "second"));
        f.store.publish(first, 1, 1); f.store.publish(second, 1, 1);
        f.store.save(second, 1, definition("second", "first", "POST"));
        assertThrows(IllegalStateException.class, () -> f.store.publish(second, 2, 1));
        assertEquals("second", f.store.published(second).path());
        assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_routes WHERE service_id=? AND path='second'", Integer.class, second));
    }

    private static ServiceDefinition definition(String name, String path) {
        return definition(name, path, "GET");
    }

    private static ServiceDefinition definition(String name, String path, String method) {
        return new ServiceDefinition(name, "", method, path, "OBJECT", 1,
            List.of(new ServiceDefinition.ObjectRef(1, 1, "a".repeat(64), 1, "b".repeat(64))),
            List.of("customer_id"), List.of(), List.of(), List.of(), null, 100);
    }

    private static Fixture fixture() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'owner','hash',1,TRUE,'v')");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (1,'source','MYSQL','MYSQL:8.x','localhost',3306,'db','u','cipher')");
        jdbc.update("INSERT INTO object_directories(id,name) VALUES (1,'directory')");
        jdbc.update("INSERT INTO data_objects(id,directory_id,source_id,catalog_name,schema_name,table_name,object_type,identity_hash,display_name) VALUES (1,1,1,'db','','customer','TABLE',?,'customer')", "a".repeat(64));
        var validator = (ServiceDefinitionStore.Validator) definition -> new ServiceDefinitionStore.Validated(definition, 1);
        return new Fixture(jdbc, new ServiceDefinitionStore(jdbc, new DataSourceTransactionManager(db), new ObjectMapper(), validator));
    }
    private record Fixture(JdbcTemplate jdbc, ServiceDefinitionStore store) {}
}
