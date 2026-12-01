package com.example.governance.serviceapi;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

public final class SpaceAccess {
    public static final class Unauthenticated extends RuntimeException {}
    public static final class Forbidden extends RuntimeException {}
    public static final class NotFound extends RuntimeException {}
    public static final class MethodNotAllowed extends RuntimeException {}
    public static final class RateLimited extends RuntimeException {}
    public record Admission(long invocationId, long serviceId, long version, long spaceId, long keyId) {}
    private record Key(long id, long spaceId) {}
    private record Service(long version, String state) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SpaceAccess(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
    }

    public Admission begin(String token, String method, String path, String requestId, Instant now) {
        String digest;
        try { digest = ServiceToken.digest(token); }
        catch (IllegalArgumentException invalid) { throw new Unauthenticated(); }
        ServicePath.require(path);
        if (method == null || !List.of("GET", "POST").contains(method) || now == null || requestId == null || requestId.isBlank() || requestId.length() > 36)
            throw new IllegalArgumentException("Invalid request metadata");
        Admission result = tx.execute(status -> {
            var candidates = jdbc.query("SELECT id,space_id FROM service_space_keys WHERE token_hash=?",
                (rs, row) -> new Key(rs.getLong(1), rs.getLong(2)), digest);
            if (candidates.isEmpty()) throw new Unauthenticated();
            Key key = candidates.get(0);
            var spaces = jdbc.query("SELECT enabled FROM service_spaces WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getBoolean(1), key.spaceId());
            if (spaces.isEmpty() || !spaces.get(0)) throw new Unauthenticated();
            var keys = jdbc.query("SELECT enabled FROM service_space_keys WHERE id=? AND space_id=? AND token_hash=? FOR UPDATE",
                (rs, row) -> rs.getBoolean(1), key.id(), key.spaceId(), digest);
            if (keys.isEmpty() || !keys.get(0)) throw new Unauthenticated();

            var ids = jdbc.queryForList("SELECT service_id FROM object_service_routes WHERE method=? AND path=?",
                Long.class, method, path);
            if (ids.isEmpty()) {
                if (!jdbc.queryForList("SELECT service_id FROM object_service_routes WHERE path=?", Long.class, path).isEmpty())
                    throw new MethodNotAllowed();
                throw new NotFound();
            }
            long serviceId = ids.get(0);
            var services = jdbc.query("SELECT published_version,state FROM object_services WHERE id=? FOR UPDATE",
                (rs, row) -> new Service(rs.getLong(1), rs.getString(2)), serviceId);
            if (services.isEmpty() || !"PUBLISHED".equals(services.get(0).state())) throw new NotFound();
            long version = services.get(0).version();
            var routes = jdbc.queryForList("SELECT version FROM object_service_routes WHERE method=? AND path=? AND service_id=? FOR UPDATE",
                Long.class, method, path, serviceId);
            if (routes.size() != 1 || routes.get(0) != version) throw new NotFound();

            var grants = jdbc.queryForList("SELECT limit_per_minute FROM service_space_grants WHERE space_id=? AND service_id=? FOR UPDATE",
                Integer.class, key.spaceId(), serviceId);
            if (grants.size() != 1) throw new Forbidden();
            int limit = grants.get(0);
            long minute = Math.floorDiv(now.getEpochSecond(), 60);
            var windows = jdbc.queryForList("SELECT used FROM service_space_quota_windows WHERE space_id=? AND service_id=? AND minute_epoch=? FOR UPDATE",
                Integer.class, key.spaceId(), serviceId, minute);
            int used = windows.isEmpty() ? 0 : windows.get(0);
            if (used >= limit) throw new RateLimited();
            if (windows.isEmpty()) {
                jdbc.update("INSERT INTO service_space_quota_windows(space_id,service_id,minute_epoch,used) VALUES (?,?,?,1)", key.spaceId(), serviceId, minute);
            } else {
                jdbc.update("UPDATE service_space_quota_windows SET used=used+1 WHERE space_id=? AND service_id=? AND minute_epoch=?", key.spaceId(), serviceId, minute);
            }
            var generated = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                var st = connection.prepareStatement("INSERT INTO object_service_invocations(service_id,version,space_id,key_id,request_id,started_at,outcome) VALUES (?,?,?,?,?,?,'PENDING')", new String[]{"id"});
                st.setLong(1, serviceId); st.setLong(2, version); st.setLong(3, key.spaceId()); st.setLong(4, key.id());
                st.setString(5, requestId); st.setTimestamp(6, Timestamp.from(now)); return st;
            }, generated);
            if (generated.getKey() == null) throw new IllegalStateException("Invocation ID unavailable");
            return new Admission(generated.getKey().longValue(), serviceId, version, key.spaceId(), key.id());
        });
        if (result == null) throw new IllegalStateException("Admission transaction unavailable");
        return result;
    }
}
