package com.example.governance.serviceapi;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class SpaceAccessTest {
    @Test void spacesAreIsolatedAndRevocationTakesEffect() {
        var f = fixture();
        assertThrows(SpaceAccess.Unauthenticated.class, () -> f.access.begin("bad", "GET", "customer", "r-invalid", f.now));
        assertThrows(SpaceAccess.Forbidden.class, () -> f.access.begin(f.b.token(), "GET", "customer", "r-b", f.now));
        var accepted = f.access.begin(f.a.token(), "GET", "customer", "r-a", f.now);
        assertEquals(1, accepted.serviceId());
        assertEquals(1, accepted.version());
        assertEquals(1, accepted.spaceId());
        assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_invocations", Integer.class));
        f.jdbc.update("DELETE FROM service_space_grants WHERE space_id=1 AND service_id=1");
        assertThrows(SpaceAccess.Forbidden.class, () -> f.access.begin(f.a.token(), "GET", "customer", "r-revoked", f.now));
    }

    @Test void concurrentRequestsCannotExceedLimit() throws Exception {
        var f = fixture();
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            Callable<Boolean> request = () -> {
                start.await();
                try {
                    f.access.begin(f.a.token(), "GET", "customer", UUID.randomUUID().toString(), f.now);
                    return true;
                } catch (SpaceAccess.RateLimited e) { return false; }
            };
            var first = pool.submit(request);
            var second = pool.submit(request);
            start.countDown();
            assertNotEquals(first.get(), second.get());
            assertEquals(1, f.jdbc.queryForObject("SELECT COUNT(*) FROM object_service_invocations", Integer.class));
            assertEquals(1, f.jdbc.queryForObject("SELECT used FROM service_space_quota_windows", Integer.class));
        } finally { pool.shutdownNow(); }
    }

    private static Fixture fixture() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration", "classpath:service-schema").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (1,'owner','hash',1,TRUE,'v')");
        jdbc.update("INSERT INTO object_services(id,name,owner_id,draft_json,draft_revision,published_version,state) VALUES (1,'customer',1,'{}',1,1,'PUBLISHED')");
        jdbc.update("INSERT INTO object_service_versions(service_id,version,method,path,definition_json,credential_revision,created_by) VALUES (1,1,'GET','customer','{}',1,1)");
        jdbc.update("INSERT INTO object_service_routes(method,path,service_id,version) VALUES ('GET','customer',1,1)");
        jdbc.update("INSERT INTO service_spaces(id,name,enabled) VALUES (1,'A',TRUE),(2,'B',TRUE)");
        var a = ServiceToken.issue(); var b = ServiceToken.issue();
        jdbc.update("INSERT INTO service_space_keys(id,space_id,name,token_hash,enabled) VALUES (1,1,'A key',?,TRUE),(2,2,'B key',?,TRUE)", a.digest(), b.digest());
        jdbc.update("INSERT INTO service_space_grants(space_id,service_id,limit_per_minute) VALUES (1,1,1)");
        return new Fixture(jdbc, new SpaceAccess(jdbc, new DataSourceTransactionManager(db)), a, b, Instant.parse("2026-12-01T00:00:00Z"));
    }
    private record Fixture(JdbcTemplate jdbc, SpaceAccess access, ServiceToken.Issued a,
            ServiceToken.Issued b, Instant now) {}
}
