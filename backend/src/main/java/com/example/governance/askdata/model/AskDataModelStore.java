package com.example.governance.askdata.model;

import com.example.governance.askdata.model.AskDataModelModels.DefaultSwitchResult;
import com.example.governance.askdata.model.AskDataModelModels.ModelTestResult;
import com.example.governance.askdata.model.AskDataModelModels.ModelView;
import com.example.governance.askdata.model.AskDataModelModels.PagedModels;
import com.example.governance.askdata.model.AskDataModelModels.RuntimeModel;
import com.example.governance.askdata.model.AskDataModelModels.SaveModelRequest;
import com.example.governance.assets.CredentialCipher;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.security.GeneralSecurityException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** Storage and credential encryption for AskData Chat/Embedding/Rerank models. */
public class AskDataModelStore {

    private static final Set<String> VALID_TYPES = Set.of("CHAT", "VISION", "EMBEDDING", "RERANK");
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String SELECT_COLS =
            "id,name,model_type,provider_preset,base_url,model_name,api_key_encrypted,embedding_dim,"
                    + "temperature,max_tokens,timeout_seconds,top_n,score_threshold,is_default,enabled,"
                    + "last_test_status,last_test_latency_ms,last_test_message,created_at,updated_at";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final CredentialCipher cipher;

    public AskDataModelStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, CredentialCipher cipher) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.cipher = cipher;
    }

    public long create(SaveModelRequest req, long userId) {
        ValidatedModel m = validate(req);
        String encrypted = encryptApiKey(m.apiKey());
        Long id = tx.execute(status -> {
            Integer defaults = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM askdata_models WHERE model_type=? AND is_default=TRUE",
                    Integer.class,
                    m.modelType());
            boolean isDefault = m.enabled() && (defaults == null || defaults == 0);
            var keyHolder = new GeneratedKeyHolder();
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO askdata_models(name,model_type,provider_preset,base_url,model_name,"
                                + "api_key_encrypted,embedding_dim,temperature,max_tokens,timeout_seconds,"
                                + "top_n,score_threshold,is_default,enabled,created_by) "
                                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        new String[]{"id"});
                bindSaveParams(ps, m, encrypted, isDefault);
                ps.setLong(15, userId);
                return ps;
            }, keyHolder);
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new IllegalStateException("生成模型ID失败");
            }
            return key.longValue();
        });
        if (id == null) {
            throw new IllegalStateException("创建模型配置失败");
        }
        return id;
    }

    public void update(long id, SaveModelRequest req) {
        ValidatedModel m = validate(req);
        tx.executeWithoutResult(status -> {
            ExistingMeta existing = loadExistingMeta(id);
            String encrypted = (m.apiKey() == null || m.apiKey().isBlank())
                    ? existing.encryptedKey()
                    : encryptApiKey(m.apiKey());
            boolean keepDefault = existing.isDefault()
                    && existing.modelType().equals(m.modelType())
                    && m.enabled();
            jdbc.update(
                    "UPDATE askdata_models SET name=?,model_type=?,provider_preset=?,base_url=?,model_name=?,"
                            + "api_key_encrypted=?,embedding_dim=?,temperature=?,max_tokens=?,timeout_seconds=?,"
                            + "top_n=?,score_threshold=?,is_default=?,enabled=?,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    ps -> {
                        bindSaveParams(ps, m, encrypted, keepDefault);
                        ps.setLong(15, id);
                    });
        });
    }

    public DefaultSwitchResult setDefault(long id) {
        DefaultSwitchResult result = tx.execute(status -> {
            ExistingMeta existing = loadExistingMeta(id);
            jdbc.update(
                    "UPDATE askdata_models SET is_default=FALSE, updated_at=CURRENT_TIMESTAMP WHERE model_type=? AND is_default=TRUE",
                    existing.modelType());
            jdbc.update(
                    "UPDATE askdata_models SET is_default=TRUE, enabled=TRUE, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    id);
            return new DefaultSwitchResult("EMBEDDING".equals(existing.modelType()));
        });
        if (result == null) {
            throw new IllegalStateException("切换默认模型失败");
        }
        return result;
    }

    public void updateTestStatus(long id, ModelTestResult result) {
        if (result == null) {
            throw new IllegalArgumentException("测试结果不能为空");
        }
        String status = result.success() ? "SUCCESS" : "FAILED";
        String message = AskDataModelModels.truncate(result.message(), 500);
        int updated;
        if (result.embeddingDim() != null && result.embeddingDim() > 0) {
            updated = jdbc.update(
                    "UPDATE askdata_models SET last_test_status=?, last_test_latency_ms=?, last_test_message=?, "
                            + "embedding_dim=?, updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    status, result.latencyMs(), message, result.embeddingDim(), id);
        } else {
            updated = jdbc.update(
                    "UPDATE askdata_models SET last_test_status=?, last_test_latency_ms=?, last_test_message=?, "
                            + "updated_at=CURRENT_TIMESTAMP WHERE id=?",
                    status, result.latencyMs(), message, id);
        }
        if (updated == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public void delete(long id) {
        int deleted = jdbc.update("DELETE FROM askdata_models WHERE id=?", id);
        if (deleted == 0) {
            throw new EmptyResultDataAccessException(1);
        }
    }

    public Optional<ModelView> findView(long id) {
        return jdbc.query("SELECT " + SELECT_COLS + " FROM askdata_models WHERE id=?", viewMapper(), id)
                .stream()
                .findFirst();
    }

    public PagedModels list(String keyword, String modelType, Boolean enabled, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
            where.append(" AND (LOWER(name) LIKE ? OR LOWER(model_name) LIKE ? OR LOWER(provider_preset) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (modelType != null && !modelType.isBlank()) {
            where.append(" AND model_type=?");
            args.add(normalizeType(modelType));
        }
        if (enabled != null) {
            where.append(" AND enabled=?");
            args.add(enabled);
        }

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM askdata_models" + where,
                Long.class,
                args.toArray());
        long totalCount = total == null ? 0L : total;

        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(safeSize);
        queryArgs.add(offset);
        List<ModelView> items = jdbc.query(
                "SELECT " + SELECT_COLS + " FROM askdata_models" + where
                        + " ORDER BY is_default DESC, id DESC LIMIT ? OFFSET ?",
                viewMapper(),
                queryArgs.toArray());
        return new PagedModels(items, totalCount);
    }

    public List<ModelView> listEnabledByType(String modelType) {
        String type = normalizeType(modelType);
        return jdbc.query(
                "SELECT " + SELECT_COLS + " FROM askdata_models WHERE model_type=? AND enabled=TRUE ORDER BY is_default DESC, id ASC",
                viewMapper(),
                type);
    }

    /**
     * 可用于对话的模型：CHAT 与 VISION 都具备文本生成能力。
     * 排序为默认模型优先、CHAT 优先于 VISION、其次按 id 升序，保证下拉里默认项在最前。
     */
    public List<ModelView> listEnabledChatCapable() {
        return jdbc.query(
                "SELECT " + SELECT_COLS + " FROM askdata_models WHERE model_type IN ('CHAT','VISION') AND enabled=TRUE"
                        + " ORDER BY is_default DESC, CASE WHEN model_type='CHAT' THEN 0 ELSE 1 END, id ASC",
                viewMapper());
    }

    /**
     * 默认对话模型：优先取默认的 CHAT 模型，没有则回退到默认的 VISION 模型。
     */
    public Optional<RuntimeModel> findDefaultChatCapable() {
        return jdbc.query(
                "SELECT " + SELECT_COLS + " FROM askdata_models WHERE model_type IN ('CHAT','VISION') AND enabled=TRUE"
                        + " ORDER BY is_default DESC, CASE WHEN model_type='CHAT' THEN 0 ELSE 1 END, id ASC LIMIT 1",
                runtimeMapper())
                .stream()
                .findFirst();
    }

    /** 是否为可承担对话/文本生成的模型类型。 */
    public static boolean isChatCapable(String modelType) {
        return "CHAT".equalsIgnoreCase(modelType) || "VISION".equalsIgnoreCase(modelType);
    }

    public RuntimeModel resolveRuntime(long id) {
        return jdbc.query("SELECT " + SELECT_COLS + " FROM askdata_models WHERE id=?", runtimeMapper(), id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    public Optional<RuntimeModel> findDefaultRuntime(String modelType) {
        String type = normalizeType(modelType);
        return jdbc.query(
                "SELECT " + SELECT_COLS + " FROM askdata_models WHERE model_type=? AND enabled=TRUE ORDER BY is_default DESC, id ASC LIMIT 1",
                runtimeMapper(),
                type)
                .stream()
                .findFirst();
    }

    public RuntimeModel resolveDraftRuntime(Long existingId, SaveModelRequest req) {
        ValidatedModel m = validate(req);
        String apiKey = m.apiKey();
        if ((apiKey == null || apiKey.isBlank()) && existingId != null) {
            ExistingMeta meta = loadExistingMeta(existingId);
            apiKey = decryptApiKey(meta.encryptedKey());
        }
        return new RuntimeModel(
                existingId == null ? 0L : existingId,
                m.name(),
                m.modelType(),
                m.baseUrl(),
                m.modelName(),
                apiKey == null ? "" : apiKey.trim(),
                m.embeddingDim(),
                m.temperature(),
                m.maxTokens(),
                m.timeoutSeconds(),
                m.topN(),
                m.scoreThreshold());
    }

    private ExistingMeta loadExistingMeta(long id) {
        return jdbc.query(
                "SELECT model_type, api_key_encrypted, is_default FROM askdata_models WHERE id=?",
                (rs, row) -> new ExistingMeta(rs.getString(1), rs.getString(2), rs.getBoolean(3)),
                id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    private RowMapper<ModelView> viewMapper() {
        return (rs, row) -> {
            String encrypted = rs.getString("api_key_encrypted");
            boolean hasApiKey = encrypted != null && !encrypted.isBlank();
            return new ModelView(
                    rs.getLong("id"),
                    rs.getString("name"),
                    rs.getString("model_type"),
                    rs.getString("provider_preset"),
                    rs.getString("base_url"),
                    rs.getString("model_name"),
                    hasApiKey,
                    maskApiKey(encrypted),
                    nullableInt(rs, "embedding_dim"),
                    rs.getDouble("temperature"),
                    rs.getInt("max_tokens"),
                    rs.getInt("timeout_seconds"),
                    rs.getInt("top_n"),
                    rs.getDouble("score_threshold"),
                    rs.getBoolean("is_default"),
                    rs.getBoolean("enabled"),
                    rs.getString("last_test_status"),
                    nullableInt(rs, "last_test_latency_ms"),
                    rs.getString("last_test_message"),
                    formatTimestamp(rs.getTimestamp("created_at")),
                    formatTimestamp(rs.getTimestamp("updated_at")));
        };
    }

    private RowMapper<RuntimeModel> runtimeMapper() {
        return (rs, row) -> new RuntimeModel(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("model_type"),
                rs.getString("base_url"),
                rs.getString("model_name"),
                decryptApiKey(rs.getString("api_key_encrypted")),
                nullableInt(rs, "embedding_dim"),
                rs.getDouble("temperature"),
                rs.getInt("max_tokens"),
                rs.getInt("timeout_seconds"),
                rs.getInt("top_n"),
                rs.getDouble("score_threshold"));
    }

    private static void bindSaveParams(
            PreparedStatement ps,
            ValidatedModel m,
            String encryptedKey,
            boolean isDefault) throws SQLException {
        ps.setString(1, m.name());
        ps.setString(2, m.modelType());
        ps.setString(3, m.providerPreset());
        ps.setString(4, m.baseUrl());
        ps.setString(5, m.modelName());
        if (encryptedKey == null) {
            ps.setNull(6, Types.VARCHAR);
        } else {
            ps.setString(6, encryptedKey);
        }
        if (m.embeddingDim() == null) {
            ps.setNull(7, Types.INTEGER);
        } else {
            ps.setInt(7, m.embeddingDim());
        }
        ps.setDouble(8, m.temperature());
        ps.setInt(9, m.maxTokens());
        ps.setInt(10, m.timeoutSeconds());
        ps.setInt(11, m.topN());
        ps.setDouble(12, m.scoreThreshold());
        ps.setBoolean(13, isDefault);
        ps.setBoolean(14, m.enabled());
    }

    private String encryptApiKey(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        try {
            return cipher.encrypt(apiKey.trim());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("加密模型密钥失败", ex);
        }
    }

    private String decryptApiKey(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) {
            return "";
        }
        try {
            return cipher.decrypt(encrypted);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("解密模型密钥失败", ex);
        }
    }

    private String maskApiKey(String encrypted) {
        if (encrypted == null || encrypted.isBlank()) {
            return "";
        }
        try {
            String plain = cipher.decrypt(encrypted).trim();
            boolean sk = plain.startsWith("sk-");
            if (plain.length() <= 8 || (sk && plain.length() <= 10)) {
                return sk ? "sk-****" : "****";
            }
            String tail = plain.substring(plain.length() - 4);
            return (sk ? "sk-****" : "****") + tail;
        } catch (GeneralSecurityException | RuntimeException ex) {
            return "****";
        }
    }

    private static ValidatedModel validate(SaveModelRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("模型配置不能为空");
        }
        String name = requireText(req.name(), "模型名称不能为空", 128);
        String modelType = normalizeType(req.modelType());
        String preset = (req.providerPreset() == null || req.providerPreset().isBlank())
                ? "CUSTOM"
                : requireText(req.providerPreset(), "服务商预设无效", 64);
        String baseUrl = validateBaseUrl(req.baseUrl());
        String modelName = requireText(req.modelName(), "模型标识不能为空", 160);
        Integer embeddingDim = req.embeddingDim();
        if (embeddingDim != null && embeddingDim < 1) {
            throw new IllegalArgumentException("向量维度必须大于 0");
        }
        double temperature = req.temperature() == null ? 0.1 : req.temperature();
        if (Double.isNaN(temperature) || temperature < 0.0 || temperature > 2.0) {
            throw new IllegalArgumentException("Temperature 必须在 0 到 2 之间");
        }
        int maxTokens = req.maxTokens() == null ? 4096 : req.maxTokens();
        if (maxTokens < 1) {
            throw new IllegalArgumentException("Max Tokens 必须大于 0");
        }
        int timeoutSeconds = req.timeoutSeconds() == null ? 60 : req.timeoutSeconds();
        if (timeoutSeconds < 5 || timeoutSeconds > 300) {
            throw new IllegalArgumentException("超时时间必须在 5 到 300 秒之间");
        }
        int topN = req.topN() == null ? 6 : req.topN();
        if (topN < 1 || topN > 50) {
            throw new IllegalArgumentException("Top N 必须在 1 到 50 之间");
        }
        double scoreThreshold = req.scoreThreshold() == null ? 0.35 : req.scoreThreshold();
        if (Double.isNaN(scoreThreshold) || scoreThreshold < 0.0 || scoreThreshold > 1.0) {
            throw new IllegalArgumentException("分数阈值必须在 0 到 1 之间");
        }
        boolean enabled = req.enabled() == null || req.enabled();
        String apiKey = req.apiKey() == null ? "" : req.apiKey().trim();
        return new ValidatedModel(
                name, modelType, preset, baseUrl, modelName, apiKey,
                embeddingDim, temperature, maxTokens, timeoutSeconds, topN, scoreThreshold, enabled);
    }

    private static String normalizeType(String modelType) {
        if (modelType == null || modelType.isBlank()) {
            throw new IllegalArgumentException("模型类型不能为空");
        }
        String upper = modelType.trim().toUpperCase(Locale.ROOT);
        if (!VALID_TYPES.contains(upper)) {
            throw new IllegalArgumentException("模型类型必须为 CHAT、VISION、EMBEDDING 或 RERANK");
        }
        return upper;
    }

    private static String validateBaseUrl(String rawUrl) {
        String url = requireText(rawUrl, "Base URL 不能为空", 512);
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((!"http".equals(scheme) && !"https".equals(scheme))
                    || uri.getHost() == null || uri.getHost().isBlank()) {
                throw new IllegalArgumentException("Base URL 必须是有效的 HTTP/HTTPS 地址");
            }
            return url;
        } catch (IllegalArgumentException ex) {
            if ("Base URL 必须是有效的 HTTP/HTTPS 地址".equals(ex.getMessage())) {
                throw ex;
            }
            throw new IllegalArgumentException("Base URL 必须是有效的 HTTP/HTTPS 地址");
        }
    }

    private static String requireText(String value, String message, int maxLen) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLen) {
            throw new IllegalArgumentException(message + "（长度不能超过 " + maxLen + "）");
        }
        return trimmed;
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int val = rs.getInt(column);
        return rs.wasNull() ? null : val;
    }

    private static String formatTimestamp(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime().format(DISPLAY_TIME);
    }

    private record ExistingMeta(String modelType, String encryptedKey, boolean isDefault) {}

    private record ValidatedModel(
            String name,
            String modelType,
            String providerPreset,
            String baseUrl,
            String modelName,
            String apiKey,
            Integer embeddingDim,
            double temperature,
            int maxTokens,
            int timeoutSeconds,
            int topN,
            double scoreThreshold,
            boolean enabled) {}
}
