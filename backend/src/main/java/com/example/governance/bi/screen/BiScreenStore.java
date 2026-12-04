package com.example.governance.bi.screen;

import com.example.governance.bi.screen.BiScreenModels.SaveScreenRequest;
import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BiScreenStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final BiScreenGroupStore groups;

    public BiScreenStore(JdbcTemplate jdbc, PlatformTransactionManager txManager,
                         ObjectMapper mapper, BiScreenGroupStore groups) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.mapper = mapper;
        this.groups = groups;
    }

    public Optional<ScreenDetail> find(long id, boolean published) {
        String definition = published
                ? "s.published_name, s.published_description, s.published_config_json, s.published_pages_json"
                : "s.name, s.description, s.config_json, s.pages_json";
        String sql = "SELECT s.id, s.group_id, g.parent_id, s.status, s.created_at, s.updated_at, "
                + definition + " FROM bi_screens s JOIN bi_screen_groups g ON g.id=s.group_id WHERE s.id=?"
                + (published ? " AND s.status='PUBLISHED'" : "");
        return jdbc.query(sql, (rs, row) -> new ScreenDetail(rs.getLong(1), rs.getLong(2),
                rs.getObject(3, Long.class), rs.getString(7), rs.getString(8), rs.getString(4),
                parse(rs.getString(9)), parse(rs.getString(10)),
                rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()), id).stream().findFirst();
    }

    public long create(SaveScreenRequest req, long ownerId) {
        String name = validate(req);
        return Objects.requireNonNull(tx.execute(status -> {
            checkParent(req.parentId(), name, null);
            long groupId = insert("""
                    INSERT INTO bi_screen_groups(parent_id, name, node_type, sort_order, owner_id)
                    VALUES (?, ?, 'SCREEN', ?, ?)
                    """, req.parentId(), name, groups.nextSortOrder(req.parentId()), ownerId);
            long id = insert("""
                    INSERT INTO bi_screens(group_id, name, description, config_json, pages_json, created_by)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, groupId, name, description(req), req.config().toString(), req.pages().toString(), ownerId);
            syncDatasets(id);
            return id;
        }));
    }

    public boolean update(long id, SaveScreenRequest req) {
        String name = validate(req);
        return Boolean.TRUE.equals(tx.execute(status -> {
            List<Long> ids = lockedGroup(id);
            if (ids.isEmpty()) return false;
            long groupId = ids.get(0);
            checkParent(req.parentId(), name, groupId);
            jdbc.update("""
                    UPDATE bi_screen_groups SET parent_id=?, name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """, req.parentId(), name, groupId);
            jdbc.update("""
                    UPDATE bi_screens SET name=?, description=?, config_json=?, pages_json=?,
                    updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """, name, description(req), req.config().toString(), req.pages().toString(), id);
            syncDatasets(id);
            return true;
        }));
    }

    public boolean delete(long id) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            List<Long> ids = lockedGroup(id);
            return !ids.isEmpty() && jdbc.update("DELETE FROM bi_screen_groups WHERE id=?", ids.get(0)) == 1;
        }));
    }

    public boolean publish(long id, boolean publish) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            if (lockedGroup(id).isEmpty()) return false;
            String sql = publish ? """
                    UPDATE bi_screens SET status='PUBLISHED', published_name=name,
                    published_description=description, published_config_json=config_json,
                    published_pages_json=pages_json, updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """ : """
                    UPDATE bi_screens SET status='DRAFT', published_name=NULL,
                    published_description=NULL, published_config_json=NULL,
                    published_pages_json=NULL, updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """;
            jdbc.update(sql, id);
            syncDatasets(id);
            return true;
        }));
    }

    public boolean restore(long id) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            List<Long> groupIds = lockedGroup(id);
            if (groupIds.isEmpty()) return false;
            var published = find(id, true);
            if (published.isEmpty()) throw new IllegalStateException("大屏尚未发布");
            ScreenDetail detail = published.get();
            checkParent(detail.parentId(), detail.name(), detail.groupId());
            jdbc.update("""
                    UPDATE bi_screen_groups SET name=?, updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """, detail.name(), detail.groupId());
            jdbc.update("""
                    UPDATE bi_screens SET name=published_name, description=published_description,
                    config_json=published_config_json, pages_json=published_pages_json,
                    updated_at=CURRENT_TIMESTAMP WHERE id=?
                    """, id);
            syncDatasets(id);
            return true;
        }));
    }

    private List<Long> lockedGroup(long id) {
        return jdbc.queryForList("SELECT group_id FROM bi_screens WHERE id=? FOR UPDATE", Long.class, id);
    }

    private void checkParent(Long parentId, String name, Long groupId) {
        if (parentId != null) groups.assertFolderExists(parentId);
        groups.assertSiblingUnique(parentId, name, "SCREEN", groupId);
    }

    private void syncDatasets(long id) {
        Set<Long> ids = new HashSet<>();
        jdbc.query("SELECT pages_json, published_pages_json FROM bi_screens WHERE id=?", rs -> {
            collectDatasets(parse(rs.getString(1)), ids);
            String published = rs.getString(2);
            if (published != null) collectDatasets(parse(published), ids);
        }, id);
        jdbc.update("DELETE FROM bi_screen_datasets WHERE screen_id=?", id);
        for (long datasetId : ids.stream().sorted().toList()) {
            jdbc.update("INSERT INTO bi_screen_datasets(screen_id, dataset_id) VALUES (?, ?)", id, datasetId);
        }
    }

    public static Set<Long> extractDatasetIds(JsonNode pages) {
        Set<Long> ids = new HashSet<>();
        collectDatasets(pages, ids);
        return Set.copyOf(ids);
    }

    private static void collectDatasets(JsonNode pages, Set<Long> ids) {
        if (pages == null || !pages.isArray()) return;
        for (JsonNode page : pages) {
            for (JsonNode item : page.path("items")) {
                String type = item.path("type").asText();
                if ("chart".equals(type)) {
                    long id = item.path("chart").path("datasetId").longValue();
                    if (id > 0) ids.add(id);
                } else if ("filter".equals(type)) {
                    long id = item.path("widget").path("datasetId").longValue();
                    if (id > 0) ids.add(id);
                } else if (("kpi-badge".equals(type) || "ring".equals(type))
                        && "dataset".equals(item.path("dataMode").asText())) {
                    long id = item.path("datasetId").longValue();
                    if (id > 0) ids.add(id);
                }
            }
        }
    }

    private long insert(String sql, Object... values) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, new String[]{"id"});
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            return statement;
        }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    private static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    private static final Pattern DATA_IMAGE_URL = Pattern.compile(
            "^data:image/(png|jpe?g|webp);base64,([A-Za-z0-9+/=]+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTTP_IMAGE_URL = Pattern.compile(
            "^https?://[^\\s\"'()<>]+$", Pattern.CASE_INSENSITIVE);

    private static final Set<String> ALLOWED_ITEM_TYPES = Set.of(
            "text", "frame", "line", "chart", "image", "clock", "filter",
            "header", "section-title", "screen-border", "kpi-badge", "ring");

    private static String validate(SaveScreenRequest req) {
        String name = req.name() == null ? "" : req.name().trim();
        if (name.isEmpty() || name.length() > 128 || description(req).length() > 1000) {
            throw new IllegalArgumentException("大屏名称须为 1–128 字，描述不超过 1000 字");
        }
        if (req.config() == null || !req.config().isObject()
                || req.pages() == null || !req.pages().isArray() || req.pages().isEmpty()) {
            throw new IllegalArgumentException("请配置画布和至少一个页面");
        }
        for (String key : List.of("width", "height")) {
            if (!integerBetween(req.config().path(key), 320, 7680)) {
                throw new IllegalArgumentException("画布尺寸须为 320–7680 像素");
            }
        }
        String bgImage = req.config().path("background").path("image").asText("");
        if (!bgImage.isBlank()) {
            validateImageSource(bgImage, "背景图");
        }
        Set<String> pageIds = new HashSet<>();
        for (JsonNode page : req.pages()) {
            if (!validIdentity(page, pageIds) || !page.path("items").isArray()) {
                throw new IllegalArgumentException("大屏页面配置无效");
            }
            Set<String> itemIds = new HashSet<>();
            for (JsonNode item : page.path("items")) {
                String itemType = item.path("type").asText();
                if (!validIdentity(item, itemIds)
                        || !ALLOWED_ITEM_TYPES.contains(itemType)
                        || !integerBetween(item.path("x"), 0, 7680)
                        || !integerBetween(item.path("y"), 0, 7680)
                        || !integerBetween(item.path("width"), 1, 7680)
                        || !integerBetween(item.path("height"), 1, 7680)) {
                    throw new IllegalArgumentException("大屏组件配置无效");
                }
                if ("chart".equals(itemType)) {
                    JsonNode datasetId = item.path("chart").path("datasetId");
                    if (!datasetId.isIntegralNumber() || !datasetId.canConvertToLong() || datasetId.longValue() < 1
                            || !item.path("chart").path("queryConfig").isObject()) {
                        throw new IllegalArgumentException("图表组件须配置数据集和查询条件");
                    }
                } else if ("image".equals(itemType)) {
                    String src = item.path("src").asText("");
                    if (!src.isBlank()) {
                        validateImageSource(src, "图片组件");
                    }
                }
            }
        }
        return name;
    }

    private static void validateImageSource(String raw, String label) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return;
        if (value.regionMatches(true, 0, "data:", 0, 5)) {
            Matcher matcher = DATA_IMAGE_URL.matcher(value);
            if (!matcher.matches()) {
                throw new IllegalArgumentException(label + "仅支持 png/jpg/webp 格式");
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(matcher.group(2));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(label + " Base64 数据无效", ex);
            }
            if (decoded.length > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException(label + "大小不能超过 2 MB");
            }
            return;
        }
        if (!HTTP_IMAGE_URL.matcher(value).matches()) {
            throw new IllegalArgumentException(label + "仅支持 http/https 地址或本地图片上传");
        }
    }

    private static boolean integerBetween(JsonNode node, int min, int max) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= min && node.intValue() <= max;
    }

    private static boolean validIdentity(JsonNode node, Set<String> ids) {
        return node.path("id").isTextual() && !node.path("id").asText().isBlank()
                && ids.add(node.path("id").asText())
                && node.path("name").isTextual() && !node.path("name").asText().isBlank();
    }

    private static String description(SaveScreenRequest req) {
        return req.description() == null ? "" : req.description().trim();
    }

    private JsonNode parse(String value) {
        try {
            return mapper.readTree(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("读取大屏配置失败", ex);
        }
    }
}
