package com.example.governance.serviceapi;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Manages enterprise service spaces, hashed API keys, service grants, and invocation stats. */
public final class SpaceStore {
    public record SpaceView(long id, String name, String contactName, String contactInfo,
            boolean enabled, String createdAt, String updatedAt) {}
    public record SpacePage(List<SpaceView> rows, long total) {}
    public record KeyView(long id, long spaceId, String name, boolean enabled, String createdAt, String disabledAt) {}
    public record KeyCreated(long id, String token) {}
    public record GrantView(long spaceId, long serviceId, String serviceName, String method, String path,
            String serviceState, int limitPerMinute) {}
    public record ServiceGrantView(long spaceId, String spaceName, boolean spaceEnabled, int limitPerMinute) {}
    public record UsageRow(long serviceId, String serviceName, long totalCalls, long successCalls,
            long failedCalls, Long avgDurationMs, String lastCalledAt) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SpaceStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
    }

    public SpacePage list(String keyword, Boolean enabled, int page, int size) {
        if (page < 1 || page > 100000 || size < 1 || size > 100) {
            throw new IllegalArgumentException("分页参数无效");
        }
        String cleanKeyword = keyword == null ? "" : keyword.trim();
        if (cleanKeyword.length() > 160) throw new IllegalArgumentException("查询条件过长");
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE deleted=FALSE");
        if (!cleanKeyword.isEmpty()) {
            String like = "%" + cleanKeyword.toLowerCase(Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            where.append(" AND (LOWER(name) LIKE ? ESCAPE '!' OR LOWER(contact_name) LIKE ? ESCAPE '!')");
            args.add(like);
            args.add(like);
        }
        if (enabled != null) {
            where.append(" AND enabled=?");
            args.add(enabled);
        }
        long total = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT COUNT(*) FROM service_spaces" + where, Long.class, args.toArray()));
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        var rows = jdbc.query(
                "SELECT id,name,contact_name,contact_info,enabled,created_at,updated_at FROM service_spaces"
                        + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new SpaceView(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getBoolean(5), rs.getString(6), rs.getString(7)),
                pageArgs.toArray());
        return new SpacePage(rows, total);
    }

    public SpaceView find(long spaceId) {
        return jdbc.query(
                "SELECT id,name,contact_name,contact_info,enabled,created_at,updated_at FROM service_spaces WHERE id=? AND deleted=FALSE",
                (rs, row) -> new SpaceView(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getBoolean(5), rs.getString(6), rs.getString(7)),
                spaceId).stream().findFirst().orElseThrow(() -> new IllegalArgumentException("服务空间不存在"));
    }

    public long create(String name, String contactName, String contactInfo) {
        String cleanName = cleanName(name);
        String contact = cleanOptional(contactName, 128);
        String info = cleanOptional(contactInfo, 255);
        try {
            Long id = tx.execute(status -> {
                var key = new GeneratedKeyHolder();
                jdbc.update(conn -> {
                    var st = conn.prepareStatement(
                            "INSERT INTO service_spaces(name,contact_name,contact_info,enabled) VALUES (?,?,?,TRUE)",
                            new String[]{"id"});
                    st.setString(1, cleanName);
                    st.setString(2, contact);
                    st.setString(3, info);
                    return st;
                }, key);
                return Objects.requireNonNull(key.getKey()).longValue();
            });
            return Objects.requireNonNull(id);
        } catch (DataIntegrityViolationException dup) {
            throw new IllegalStateException("服务空间名称已存在", dup);
        }
    }

    public void update(long spaceId, String name, String contactName, String contactInfo) {
        String cleanName = cleanName(name);
        String contact = cleanOptional(contactName, 128);
        String info = cleanOptional(contactInfo, 255);
        try {
            tx.executeWithoutResult(status -> {
                lockSpace(spaceId);
                jdbc.update("UPDATE service_spaces SET name=?,contact_name=?,contact_info=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        cleanName, contact, info, spaceId);
            });
        } catch (DataIntegrityViolationException dup) {
            throw new IllegalStateException("服务空间名称已存在", dup);
        }
    }

    public void disable(long spaceId) {
        tx.executeWithoutResult(status -> {
            lockSpace(spaceId);
            jdbc.update("UPDATE service_spaces SET enabled=FALSE,updated_at=CURRENT_TIMESTAMP WHERE id=?", spaceId);
        });
    }

    public void delete(long spaceId) {
        tx.executeWithoutResult(status -> {
            if (lockSpace(spaceId)) throw new IllegalStateException("请先停用服务空间再删除");
            jdbc.update("DELETE FROM service_space_grants WHERE space_id=?", spaceId);
            jdbc.update("DELETE FROM service_space_quota_windows WHERE space_id=?", spaceId);
            jdbc.update("UPDATE service_space_keys SET enabled=FALSE,disabled_at=COALESCE(disabled_at,CURRENT_TIMESTAMP) WHERE space_id=?", spaceId);
            jdbc.update("UPDATE service_spaces SET deleted=TRUE,updated_at=CURRENT_TIMESTAMP WHERE id=?", spaceId);
        });
    }

    public List<KeyView> listKeys(long spaceId) {
        find(spaceId);
        return jdbc.query(
                "SELECT id,space_id,name,enabled,created_at,disabled_at FROM service_space_keys WHERE space_id=? ORDER BY id DESC",
                (rs, row) -> new KeyView(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        rs.getBoolean(4), rs.getString(5), rs.getString(6)),
                spaceId);
    }

    public KeyCreated createKey(long spaceId, String name) {
        String cleanName = cleanName(name);
        ServiceToken.Issued issued = ServiceToken.issue();
        Long keyId = tx.execute(status -> {
            boolean enabled = lockSpace(spaceId);
            if (!enabled) throw new IllegalStateException("服务空间已停用，不能创建密钥");
            var key = new GeneratedKeyHolder();
            jdbc.update(conn -> {
                var st = conn.prepareStatement(
                        "INSERT INTO service_space_keys(space_id,name,token_hash,enabled) VALUES (?,?,?,TRUE)",
                        new String[]{"id"});
                st.setLong(1, spaceId);
                st.setString(2, cleanName);
                st.setString(3, issued.digest());
                return st;
            }, key);
            return Objects.requireNonNull(key.getKey()).longValue();
        });
        return new KeyCreated(Objects.requireNonNull(keyId), issued.token());
    }

    public void disableKey(long spaceId, long keyId) {
        tx.executeWithoutResult(status -> {
            lockSpace(spaceId);
            int changed = jdbc.update(
                    "UPDATE service_space_keys SET enabled=FALSE,disabled_at=CURRENT_TIMESTAMP WHERE id=? AND space_id=?",
                    keyId, spaceId);
            if (changed != 1) throw new IllegalArgumentException("空间密钥不存在");
        });
    }

    public List<GrantView> listGrants(long spaceId) {
        find(spaceId);
        return jdbc.query(
                "SELECT g.space_id,g.service_id,s.name,v.method,v.path,s.state,g.limit_per_minute "
                        + "FROM service_space_grants g "
                        + "JOIN object_services s ON s.id=g.service_id "
                        + "LEFT JOIN object_service_versions v ON v.service_id=s.id AND v.version=s.published_version "
                        + "WHERE g.space_id=? ORDER BY g.service_id DESC",
                (rs, row) -> new GrantView(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7)),
                spaceId);
    }

    public List<ServiceGrantView> listGrantsForService(long serviceId) {
        if (jdbc.queryForList("SELECT id FROM object_services WHERE id=? AND deleted=FALSE", Long.class, serviceId).isEmpty()) {
            throw new IllegalArgumentException("服务不存在");
        }
        return jdbc.query(
                "SELECT sp.id,sp.name,sp.enabled,g.limit_per_minute "
                        + "FROM service_space_grants g JOIN service_spaces sp ON sp.id=g.space_id "
                        + "WHERE g.service_id=? ORDER BY sp.id DESC",
                (rs, row) -> new ServiceGrantView(rs.getLong(1), rs.getString(2), rs.getBoolean(3), rs.getInt(4)),
                serviceId);
    }

    public void putGrant(long spaceId, long serviceId, int limitPerMinute) {
        if (limitPerMinute < 1 || limitPerMinute > 10000) {
            throw new IllegalArgumentException("每分钟限额须在 1 至 10000 之间");
        }
        tx.executeWithoutResult(status -> {
            boolean spaceEnabled = lockSpace(spaceId);
            if (!spaceEnabled) throw new IllegalStateException("服务空间已停用");
            var states = jdbc.queryForList(
                    "SELECT state FROM object_services WHERE id=? AND deleted=FALSE FOR UPDATE", String.class, serviceId);
            if (states.isEmpty()) throw new IllegalArgumentException("服务不存在");
            if (!"PUBLISHED".equals(states.get(0))) throw new IllegalStateException("仅允许授权已发布服务");
            int updated = jdbc.update(
                    "UPDATE service_space_grants SET limit_per_minute=? WHERE space_id=? AND service_id=?",
                    limitPerMinute, spaceId, serviceId);
            if (updated == 0) {
                jdbc.update(
                        "INSERT INTO service_space_grants(space_id,service_id,limit_per_minute) VALUES (?,?,?)",
                        spaceId, serviceId, limitPerMinute);
            }
        });
    }

    public void revokeGrant(long spaceId, long serviceId) {
        tx.executeWithoutResult(status -> {
            lockSpace(spaceId);
            jdbc.queryForList("SELECT id FROM object_services WHERE id=? FOR UPDATE", Long.class, serviceId);
            jdbc.update("DELETE FROM service_space_grants WHERE space_id=? AND service_id=?", spaceId, serviceId);
        });
    }

    public void completeInvocation(long invocationId, boolean success, long durationMs) {
        jdbc.update(
                "UPDATE object_service_invocations SET outcome=?,duration_ms=? WHERE id=?",
                success ? "SUCCESS" : "FAILED", Math.max(0L, durationMs), invocationId);
    }

    public List<UsageRow> usage(long spaceId) {
        find(spaceId);
        return jdbc.query(
                "SELECT i.service_id,s.name,COUNT(*) AS total_calls,"
                        + "SUM(CASE WHEN i.outcome='SUCCESS' THEN 1 ELSE 0 END) AS ok_calls,"
                        + "SUM(CASE WHEN i.outcome='FAILED' THEN 1 ELSE 0 END) AS fail_calls,"
                        + "CAST(AVG(i.duration_ms) AS BIGINT) AS avg_ms,MAX(i.started_at) AS last_at "
                        + "FROM object_service_invocations i JOIN object_services s ON s.id=i.service_id "
                        + "WHERE i.space_id=? GROUP BY i.service_id,s.name ORDER BY total_calls DESC,i.service_id DESC",
                (rs, row) -> {
                    long avg = rs.getLong(6);
                    Long avgObj = rs.wasNull() ? null : avg;
                    return new UsageRow(rs.getLong(1), rs.getString(2), rs.getLong(3),
                            rs.getLong(4), rs.getLong(5), avgObj, rs.getString(7));
                },
                spaceId);
    }

    public int purgeExpiredQuotaWindows(Instant now, Duration retention) {
        Instant effective = Objects.requireNonNull(now);
        Duration keep = retention == null || retention.toMinutes() < 1 ? Duration.ofHours(24) : retention;
        long currentMinute = Math.floorDiv(effective.getEpochSecond(), 60);
        long cutoffMinute = Math.min(currentMinute - 1, Math.floorDiv(effective.minus(keep).getEpochSecond(), 60));
        return jdbc.update("DELETE FROM service_space_quota_windows WHERE minute_epoch < ?", cutoffMinute);
    }

    private boolean lockSpace(long spaceId) {
        var rows = jdbc.queryForList(
                "SELECT enabled FROM service_spaces WHERE id=? AND deleted=FALSE FOR UPDATE", Boolean.class, spaceId);
        if (rows.isEmpty()) throw new IllegalArgumentException("服务空间不存在");
        return Boolean.TRUE.equals(rows.get(0));
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 160) throw new IllegalArgumentException("名称不能为空且不超过 160 字");
        return clean;
    }

    private static String cleanOptional(String text, int max) {
        String clean = text == null ? "" : text.trim();
        if (clean.length() > max) throw new IllegalArgumentException("字段长度超出限制");
        return clean;
    }
}
