package com.example.governance.bi.share;

import com.example.governance.bi.share.BiShareModels.SaveShareRequest;
import com.example.governance.bi.share.BiShareModels.ShareRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Persists and validates BI public share links, optional passwords, and access tokens. */
public class BiShareStore {
    public static final Set<String> RESOURCE_TYPES = Set.of("SCREEN", "DASHBOARD");
    private static final long ACCESS_TOKEN_TTL_HOURS = 12L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final PasswordEncoder passwordEncoder;
    private final byte[] hmacKey;

    public BiShareStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            PasswordEncoder passwordEncoder) {
        this(jdbc, txManager, passwordEncoder, "bi-share-default-signing-key");
    }

    public BiShareStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            PasswordEncoder passwordEncoder,
            String signingSecret) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager"));
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder");
        this.hmacKey = sha256((signingSecret == null || signingSecret.isBlank()
                ? "bi-share-default-signing-key"
                : signingSecret).getBytes(StandardCharsets.UTF_8));
    }

    public Optional<ShareRecord> findByResource(String resourceType, long resourceId) {
        String type = normalizeResourceType(resourceType);
        if (resourceId < 1) {
            return Optional.empty();
        }
        List<ShareRecord> rows = jdbc.query(
                "SELECT id, token, resource_type, resource_id, password_hash, expires_at, enabled, "
                        + "created_by, created_at, updated_at "
                        + "FROM bi_shares WHERE resource_type=? AND resource_id=?",
                (rs, row) -> mapRow(rs),
                type, resourceId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<ShareRecord> findByToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        List<ShareRecord> rows = jdbc.query(
                "SELECT id, token, resource_type, resource_id, password_hash, expires_at, enabled, "
                        + "created_by, created_at, updated_at "
                        + "FROM bi_shares WHERE token=?",
                (rs, row) -> mapRow(rs),
                token.trim());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public ShareRecord saveOrUpdate(String resourceType, long resourceId, SaveShareRequest req, long actorId) {
        String type = normalizeResourceType(resourceType);
        if (resourceId < 1) {
            throw new IllegalArgumentException("资源 ID 无效");
        }
        SaveShareRequest safeReq = req == null ? new SaveShareRequest(true, null, false, null, false) : req;
        if (safeReq.password() != null && safeReq.password().length() > 64) {
            throw new IllegalArgumentException("访问密码长度不能超过 64 位");
        }

        return Objects.requireNonNull(tx.execute(status -> {
            Optional<ShareRecord> existingOpt = findByResourceForUpdate(type, resourceId);
            boolean enabled = safeReq.enabled() == null
                    ? existingOpt.map(ShareRecord::enabled).orElse(true)
                    : safeReq.enabled();
            Instant expiresAt = safeReq.expiresAt();

            String nextPasswordHash = existingOpt.map(ShareRecord::passwordHash).orElse(null);
            if (Boolean.TRUE.equals(safeReq.clearPassword())) {
                nextPasswordHash = null;
            } else if (safeReq.password() != null && !safeReq.password().isBlank()) {
                nextPasswordHash = passwordEncoder.encode(safeReq.password().trim());
            }

            if (existingOpt.isEmpty()) {
                String token = generateToken();
                var key = new GeneratedKeyHolder();
                final String pwdHash = nextPasswordHash;
                jdbc.update(conn -> {
                    var st = conn.prepareStatement(
                            "INSERT INTO bi_shares(token, resource_type, resource_id, password_hash, expires_at, enabled, created_by) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                            new String[]{"id"});
                    st.setString(1, token);
                    st.setString(2, type);
                    st.setLong(3, resourceId);
                    if (pwdHash == null) {
                        st.setNull(4, Types.VARCHAR);
                    } else {
                        st.setString(4, pwdHash);
                    }
                    if (expiresAt == null) {
                        st.setNull(5, Types.TIMESTAMP);
                    } else {
                        st.setTimestamp(5, Timestamp.from(expiresAt));
                    }
                    st.setBoolean(6, enabled);
                    st.setLong(7, actorId);
                    return st;
                }, key);
            } else {
                ShareRecord existing = existingOpt.get();
                String token = Boolean.TRUE.equals(safeReq.regenerateToken()) ? generateToken() : existing.token();
                Timestamp expiresTs = expiresAt == null ? null : Timestamp.from(expiresAt);
                jdbc.update(
                        "UPDATE bi_shares SET token=?, password_hash=?, expires_at=?, enabled=?, "
                                + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                        token, nextPasswordHash, expiresTs, enabled, existing.id());
            }
            return findByResource(type, resourceId)
                    .orElseThrow(() -> new IllegalStateException("保存分享配置失败"));
        }));
    }

    public boolean deleteByResource(String resourceType, long resourceId) {
        String type = normalizeResourceType(resourceType);
        if (resourceId < 1) {
            return false;
        }
        return jdbc.update("DELETE FROM bi_shares WHERE resource_type=? AND resource_id=?", type, resourceId) > 0;
    }

    public boolean matchesPassword(ShareRecord record, String rawPassword) {
        if (record == null || !record.hasPassword()) {
            return true;
        }
        if (rawPassword == null || rawPassword.isBlank()) {
            return false;
        }
        return passwordEncoder.matches(rawPassword.trim(), record.passwordHash());
    }

    public record IssuedAccessToken(String accessToken, Instant expiresAt) {}

    public IssuedAccessToken issueAccessToken(ShareRecord record) {
        Instant exp = Instant.now().plus(ACCESS_TOKEN_TTL_HOURS, ChronoUnit.HOURS);
        long expSec = exp.getEpochSecond();
        byte[] mac = signAccessToken(record, expSec);
        String token = expSec + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac);
        return new IssuedAccessToken(token, exp);
    }

    public boolean verifyAccessToken(ShareRecord record, String accessToken) {
        if (record == null || !record.enabled()) {
            return false;
        }
        if (!record.hasPassword()) {
            return true;
        }
        if (accessToken == null || accessToken.isBlank()) {
            return false;
        }
        int dot = accessToken.indexOf('.');
        if (dot <= 0 || dot == accessToken.length() - 1) {
            return false;
        }
        long expSec;
        byte[] providedMac;
        try {
            expSec = Long.parseLong(accessToken.substring(0, dot));
            providedMac = Base64.getUrlDecoder().decode(accessToken.substring(dot + 1));
        } catch (IllegalArgumentException ex) {
            return false;
        }
        if (Instant.now().getEpochSecond() > expSec) {
            return false;
        }
        byte[] expectedMac = signAccessToken(record, expSec);
        return MessageDigest.isEqual(expectedMac, providedMac);
    }

    private byte[] signAccessToken(ShareRecord record, long expSec) {
        String payload = record.id() + ":" + record.token() + ":"
                + (record.passwordHash() == null ? "" : record.passwordHash()) + ":" + expSec;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("生成访问令牌失败", ex);
        }
    }

    private Optional<ShareRecord> findByResourceForUpdate(String resourceType, long resourceId) {
        List<ShareRecord> rows = jdbc.query(
                "SELECT id, token, resource_type, resource_id, password_hash, expires_at, enabled, "
                        + "created_by, created_at, updated_at "
                        + "FROM bi_shares WHERE resource_type=? AND resource_id=? FOR UPDATE",
                (rs, row) -> mapRow(rs),
                resourceType, resourceId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private static ShareRecord mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp exp = rs.getTimestamp(6);
        Timestamp created = rs.getTimestamp(9);
        Timestamp updated = rs.getTimestamp(10);
        return new ShareRecord(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getLong(4),
                rs.getString(5),
                exp == null ? null : exp.toInstant(),
                rs.getBoolean(7),
                rs.getLong(8),
                created == null ? null : created.toInstant(),
                updated == null ? null : updated.toInstant());
    }

    private static String normalizeResourceType(String resourceType) {
        String clean = resourceType == null ? "" : resourceType.trim().toUpperCase(Locale.ROOT);
        if (!RESOURCE_TYPES.contains(clean)) {
            throw new IllegalArgumentException("不支持的分享资源类型: " + resourceType);
        }
        return clean;
    }

    private static String generateToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC 密钥初始化失败", ex);
        }
    }
}
