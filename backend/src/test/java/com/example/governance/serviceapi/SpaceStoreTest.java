package com.example.governance.serviceapi;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class SpaceStoreTest {
    @Test void managesKeysGrantsIsolationAndQuotaPurge() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        var tx = new DataSourceTransactionManager(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'owner','hash',1,TRUE,'v')");
        jdbc.update("INSERT INTO object_services(id,name,owner_id,draft_json,draft_revision,published_version,state) VALUES (1,'svc',1,'{}',1,1,'PUBLISHED')");
        jdbc.update("INSERT INTO object_service_versions(service_id,version,method,path,definition_json,credential_revision,created_by) VALUES (1,1,'GET','customer','{}',1,1)");
        jdbc.update("INSERT INTO object_service_routes(method,path,service_id,version) VALUES ('GET','customer',1,1)");

        var store = new SpaceStore(jdbc, tx);
        var access = new SpaceAccess(jdbc, tx);
        Instant now = Instant.parse("2026-12-01T10:00:00Z");

        long spaceA = store.create("企业A", "张三", "a@corp.test");
        long spaceB = store.create("企业B", "李四", "b@corp.test");
        var keyA1 = store.createKey(spaceA, "主密钥");
        var keyA2 = store.createKey(spaceA, "备用密钥");
        var keyB1 = store.createKey(spaceB, "B密钥");

        store.putGrant(spaceA, 1L, 10);
        assertEquals(1, store.listGrantsForService(1L).size());
        assertThrows(IllegalStateException.class, () -> store.delete(spaceA));

        // Space A authorized; Space B denied
        var adm1 = access.begin(keyA1.token(), "GET", "customer", "req-1", now);
        store.completeInvocation(adm1.invocationId(), true, 12);
        assertThrows(SpaceAccess.Forbidden.class, () -> access.begin(keyB1.token(), "GET", "customer", "req-b", now));

        // Rotate key: disable key 1, key 2 still works
        store.disableKey(spaceA, keyA1.id());
        assertThrows(SpaceAccess.Unauthenticated.class, () -> access.begin(keyA1.token(), "GET", "customer", "req-2", now));
        var adm2 = access.begin(keyA2.token(), "GET", "customer", "req-3", now);
        store.completeInvocation(adm2.invocationId(), false, 5);

        // Usage summary reflects 2 invocations (1 success, 1 failed)
        var usage = store.usage(spaceA);
        assertEquals(1, usage.size());
        assertEquals(2, usage.get(0).totalCalls());
        assertEquals(1, usage.get(0).successCalls());
        assertEquals(1, usage.get(0).failedCalls());

        // Quota window purge removes >24h old rows but keeps current minute
        long oldEpoch = Math.floorDiv(now.minus(Duration.ofHours(25)).getEpochSecond(), 60);
        jdbc.update("INSERT INTO service_space_quota_windows(space_id,service_id,minute_epoch,used) VALUES (?,?,?,5)", spaceA, 1L, oldEpoch);
        int purged = store.purgeExpiredQuotaWindows(now, Duration.ofHours(24));
        assertEquals(1, purged);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM service_space_quota_windows", Integer.class));

        // Revoke grant & disable space take immediate effect
        store.revokeGrant(spaceA, 1L);
        assertThrows(SpaceAccess.Forbidden.class, () -> access.begin(keyA2.token(), "GET", "customer", "req-4", now));
        store.putGrant(spaceA, 1L, 10);
        store.disable(spaceA);
        assertThrows(SpaceAccess.Unauthenticated.class, () -> access.begin(keyA2.token(), "GET", "customer", "req-5", now));
        store.delete(spaceA);
        assertThrows(IllegalArgumentException.class, () -> store.find(spaceA));
        assertThrows(IllegalArgumentException.class, () -> store.createKey(spaceA, "new"));
        assertEquals(0, store.listGrantsForService(1L).size());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM object_service_invocations WHERE space_id=?", Integer.class, spaceA));
        assertThrows(SpaceAccess.Unauthenticated.class, () -> access.begin(keyA2.token(), "GET", "customer", "req-6", now));
    }
}
