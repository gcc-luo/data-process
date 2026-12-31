package com.example.governance.agent.tools.bi;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.bi.chart.BiChartModels;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.screen.BiScreenGroupStore;
import com.example.governance.bi.screen.BiScreenModels.SaveScreenRequest;
import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;
import com.example.governance.bi.screen.BiScreenModels.TreeNode;
import com.example.governance.bi.screen.BiScreenStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** BI data screen lifecycle, widget layout, and theme management tools. */
@Configuration
public class BiScreenTools {

    public static final Set<String> VALID_THEME_IDS = Set.of(
            "deep-space", "tech-cyan", "night-violet", "graphite-gold",
            "business-white", "fresh-green", "warm-orange", "minimal-gray");

    private static final String DOMAIN = "bi";
    private static final String PERM_READ = "bi.screen.read";
    private static final String PERM_CREATE = "bi.screen.create";
    private static final String PERM_UPDATE = "bi.screen.update";
    private static final String PERM_PUBLISH = "bi.screen.publish";
    private static final String PERM_DELETE = "bi.screen.delete";

    private static final Set<String> ALLOWED_WIDGET_TYPES = Set.of(
            "text", "frame", "line", "chart", "image", "clock", "filter",
            "header", "section-title", "screen-border", "kpi-badge", "ring");

    private static final String LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"keyword\":{\"type\":\"string\",\"description\":\"可选的关键字，按大屏或目录名称筛选\"},"
                    + "\"includeFolders\":{\"type\":\"boolean\",\"description\":\"是否包含目录节点，默认 false\",\"default\":false}"
                    + "}}";

    private static final String GET_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"大屏 ID\"},"
                    + "\"published\":{\"type\":\"boolean\",\"description\":\"true 读取已发布快照，false 读取草稿，默认 false\",\"default\":false}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String CREATE_DRAFT_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"name\":{\"type\":\"string\",\"description\":\"大屏名称（1-128字）\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"可选描述（不超过1000字）\"},"
                    + "\"parentId\":{\"type\":\"integer\",\"description\":\"可选的目标目录 ID\"},"
                    + "\"themeId\":{\"type\":\"string\",\"description\":\"合法主题 ID，默认 deep-space\"},"
                    + "\"width\":{\"type\":\"integer\",\"description\":\"画布宽度 (320-7680)，默认 1920\",\"default\":1920},"
                    + "\"height\":{\"type\":\"integer\",\"description\":\"画布高度 (320-7680)，默认 1080\",\"default\":1080}"
                    + "},"
                    + "\"required\":[\"name\"]}";

    private static final String UPSERT_WIDGET_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"screenId\":{\"type\":\"integer\",\"description\":\"大屏 ID\"},"
                    + "\"pageId\":{\"type\":\"string\",\"description\":\"目标页面 ID，省略时若传入 widgetId 会跨页定位已有组件，否则使用第 1 页\"},"
                    + "\"widgetId\":{\"type\":\"string\",\"description\":\"可选组件 ID；若与已有组件匹配则原地局部更新（未传字段保留原值）\"},"
                    + "\"title\":{\"type\":\"string\",\"description\":\"组件标题（新增必填，更新省略保留原值）\"},"
                    + "\"widgetType\":{\"type\":\"string\",\"description\":\"组件类型，新增默认 chart，更新省略保留原值\"},"
                    + "\"chartType\":{\"type\":\"string\",\"description\":\"图表类型（新增 chart 组件必填），如 BAR/LINE/PIE/KPI/TABLE/MAP 等\"},"
                    + "\"datasetId\":{\"type\":\"integer\",\"description\":\"数据集 ID（新增 chart 组件必填）\"},"
                    + "\"dimensions\":{\"type\":\"array\",\"description\":\"维度字段列表（支持字符串或 {field,alias,dateGranularity} 对象）\"},"
                    + "\"seriesFields\":{\"type\":\"array\",\"description\":\"系列字段列表\"},"
                    + "\"measures\":{\"type\":\"array\",\"description\":\"指标字段列表（支持字符串或 {field,alias,aggregation} 对象）\"},"
                    + "\"metrics\":{\"type\":\"array\",\"description\":\"measures 的兼容别名\"},"
                    + "\"filters\":{\"type\":\"array\",\"description\":\"筛选条件列表\"},"
                    + "\"sorts\":{\"type\":\"array\",\"description\":\"排序规则列表\"},"
                    + "\"limit\":{\"type\":\"integer\",\"description\":\"结果行数上限，默认 1000\"},"
                    + "\"queryConfig\":{\"type\":\"object\",\"description\":\"可选完整查询配置\"},"
                    + "\"styleConfig\":{\"type\":\"object\",\"description\":\"可选样式配置（更新时与原样式浅合并）\"},"
                    + "\"text\":{\"type\":\"string\",\"description\":\"text 组件文本内容\"},"
                    + "\"x\":{\"type\":\"integer\",\"description\":\"组件左上角 X 坐标 (0-7680)\"},"
                    + "\"y\":{\"type\":\"integer\",\"description\":\"组件左上角 Y 坐标 (0-7680)\"},"
                    + "\"width\":{\"type\":\"integer\",\"description\":\"组件宽度 (1-7680)\"},"
                    + "\"height\":{\"type\":\"integer\",\"description\":\"组件高度 (1-7680)\"}"
                    + "},"
                    + "\"required\":[\"screenId\"]}";

    private static final String SET_THEME_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"screenId\":{\"type\":\"integer\",\"description\":\"大屏 ID\"},"
                    + "\"themeId\":{\"type\":\"string\",\"description\":\"主题 ID：deep-space/tech-cyan/night-violet/graphite-gold/business-white/fresh-green/warm-orange/minimal-gray\"}"
                    + "},"
                    + "\"required\":[\"screenId\",\"themeId\"]}";

    private static final String PUBLISH_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"大屏 ID\"},"
                    + "\"publish\":{\"type\":\"boolean\",\"description\":\"true 发布，false 撤回为草稿，默认 true\",\"default\":true}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String DELETE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"要删除的大屏 ID\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private final BiScreenGroupStore groupStore;
    private final BiScreenStore screenStore;
    private final BiDatasetStore datasetStore;
    private final ObjectMapper objectMapper;

    public BiScreenTools(
            BiScreenGroupStore groupStore,
            BiScreenStore screenStore,
            BiDatasetStore datasetStore,
            ObjectMapper objectMapper) {
        this.groupStore = groupStore;
        this.screenStore = screenStore;
        this.datasetStore = datasetStore;
        this.objectMapper = objectMapper;
    }

    @Bean
    public PlatformAgentTool biScreenListTool() {
        return new BiScreenListTool();
    }

    @Bean
    public PlatformAgentTool biScreenGetTool() {
        return new BiScreenGetTool();
    }

    @Bean
    public PlatformAgentTool biScreenCreateDraftTool() {
        return new BiScreenCreateDraftTool();
    }

    @Bean
    public PlatformAgentTool biScreenUpsertWidgetTool() {
        return new BiScreenUpsertWidgetTool();
    }

    @Bean
    public PlatformAgentTool biScreenSetThemeTool() {
        return new BiScreenSetThemeTool();
    }

    @Bean
    public PlatformAgentTool biScreenPublishTool() {
        return new BiScreenPublishTool();
    }

    @Bean
    public PlatformAgentTool biScreenDeleteTool() {
        return new BiScreenDeleteTool();
    }

    static boolean hasQueryPatch(JsonNode args) {
        return args.hasNonNull("queryConfig")
                || args.hasNonNull("dimensions")
                || args.hasNonNull("seriesFields")
                || args.hasNonNull("measures")
                || args.hasNonNull("metrics")
                || args.hasNonNull("filters")
                || args.hasNonNull("sorts")
                || args.hasNonNull("limit");
    }

    static ObjectNode mergeQueryConfig(ObjectMapper mapper, JsonNode existingQuery, JsonNode args) {
        if (args.hasNonNull("queryConfig") && args.get("queryConfig").isObject()) {
            return ((ObjectNode) args.get("queryConfig")).deepCopy();
        }
        ObjectNode qc = (existingQuery != null && existingQuery.isObject())
                ? ((ObjectNode) existingQuery).deepCopy()
                : mapper.createObjectNode();

        if (args.hasNonNull("dimensions")) {
            ArrayNode dims = qc.putArray("dimensions");
            copyDimensionArray(args.get("dimensions"), dims);
        } else if (!qc.has("dimensions")) {
            qc.putArray("dimensions");
        }

        if (args.hasNonNull("seriesFields")) {
            ArrayNode series = qc.putArray("seriesFields");
            copyDimensionArray(args.get("seriesFields"), series);
        } else if (!qc.has("seriesFields")) {
            qc.putArray("seriesFields");
        }

        if (args.hasNonNull("measures") || args.hasNonNull("metrics")) {
            ArrayNode measures = qc.putArray("measures");
            JsonNode rawMeasures = args.hasNonNull("measures") ? args.get("measures") : args.get("metrics");
            copyMeasureArray(rawMeasures, measures);
        } else if (!qc.has("measures")) {
            qc.putArray("measures");
        }

        if (args.hasNonNull("filters") && args.get("filters").isArray()) {
            qc.set("filters", args.get("filters").deepCopy());
        } else if (!qc.has("filters")) {
            qc.putArray("filters");
        }

        if (args.hasNonNull("sorts") && args.get("sorts").isArray()) {
            qc.set("sorts", args.get("sorts").deepCopy());
        } else if (!qc.has("sorts")) {
            qc.putArray("sorts");
        }

        if (!qc.has("drillFields")) {
            qc.putArray("drillFields");
        }
        if (!qc.has("rawMode")) {
            qc.put("rawMode", false);
        }

        if (args.hasNonNull("limit") && args.get("limit").isIntegralNumber() && args.get("limit").canConvertToInt()) {
            qc.put("limit", Math.max(1, Math.min(args.get("limit").asInt(), 10000)));
        } else if (!qc.has("limit")) {
            qc.put("limit", 1000);
        }
        return qc;
    }

    private static void copyDimensionArray(JsonNode src, ArrayNode target) {
        if (src == null || !src.isArray()) {
            return;
        }
        for (JsonNode n : src) {
            if (n.isTextual() && !n.asText().isBlank()) {
                String f = n.asText().trim();
                ObjectNode obj = target.addObject();
                obj.put("field", f);
                obj.put("alias", f);
                obj.put("dateGranularity", "RAW");
            } else if (n.isObject() && n.hasNonNull("field") && n.get("field").isTextual()) {
                String f = n.get("field").asText().trim();
                if (f.isEmpty()) continue;
                ObjectNode obj = target.addObject();
                obj.put("field", f);
                obj.put("alias", n.hasNonNull("alias") ? n.get("alias").asText().trim() : f);
                obj.put("dateGranularity", n.hasNonNull("dateGranularity")
                        ? n.get("dateGranularity").asText().trim().toUpperCase(Locale.ROOT)
                        : "RAW");
            }
        }
    }

    private static void copyMeasureArray(JsonNode src, ArrayNode target) {
        if (src == null || !src.isArray()) {
            return;
        }
        for (JsonNode n : src) {
            if (n.isTextual() && !n.asText().isBlank()) {
                String f = n.asText().trim();
                ObjectNode obj = target.addObject();
                obj.put("field", f);
                obj.put("alias", f);
                obj.put("aggregation", "SUM");
            } else if (n.isObject() && n.hasNonNull("field") && n.get("field").isTextual()) {
                String f = n.get("field").asText().trim();
                if (f.isEmpty()) continue;
                ObjectNode obj = target.addObject();
                obj.put("field", f);
                obj.put("alias", n.hasNonNull("alias") ? n.get("alias").asText().trim() : f);
                String agg = n.hasNonNull("aggregation")
                        ? n.get("aggregation").asText().trim().toUpperCase(Locale.ROOT)
                        : "SUM";
                obj.put("aggregation", BiChartModels.AGGREGATIONS.contains(agg) ? agg : "SUM");
            }
        }
    }

    private static int countWidgets(JsonNode pages) {
        if (pages == null || !pages.isArray()) {
            return 0;
        }
        int total = 0;
        for (JsonNode page : pages) {
            JsonNode items = page.path("items");
            if (items.isArray()) {
                total += items.size();
            }
        }
        return total;
    }

    private static Long parsePositiveLong(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            return null;
        }
        long val = node.asLong();
        return val >= 1 ? val : null;
    }

    private static boolean isInvalidPositiveLong(JsonNode args, String field) {
        return args != null && args.hasNonNull(field) && parsePositiveLong(args, field) == null;
    }

    private static Integer parseIntInRange(JsonNode args, String field, int min, int max) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            return null;
        }
        int val = node.asInt();
        return (val >= min && val <= max) ? val : null;
    }

    private static String optionalText(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field) || !args.get(field).isTextual()) {
            return null;
        }
        String value = args.get(field).asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static List<Map<String, Object>> refreshScreen(long screenId) {
        return List.of(Map.of("type", "refresh", "target", "bi-screen", "id", screenId));
    }

    private static String randomHexId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private final class BiScreenListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.list";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查询 BI 数据大屏列表，可按关键字过滤并选择是否包含目录节点";
        }

        @Override
        public String inputSchemaJson() {
            return LIST_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            String keyword = optionalText(args, "keyword");
            boolean includeFolders = args != null && args.hasNonNull("includeFolders")
                    && args.get("includeFolders").isBoolean() && args.get("includeFolders").asBoolean();
            List<TreeNode> nodes = groupStore.listTree(keyword);
            List<Map<String, Object>> items = new ArrayList<>();
            for (TreeNode node : nodes) {
                if (!includeFolders && !"SCREEN".equals(node.nodeType())) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("groupId", node.id());
                item.put("parentId", node.parentId());
                item.put("id", node.screenId());
                item.put("name", node.name());
                item.put("nodeType", node.nodeType());
                item.put("status", node.status());
                item.put("updatedAt", node.updatedAt() == null ? null : node.updatedAt().toString());
                items.add(item);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 条大屏记录", data);
        }
    }

    private final class BiScreenGetTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.get";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查看指定 BI 数据大屏的画布配置、页面与组件明细";
        }

        @Override
        public String inputSchemaJson() {
            return GET_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数（正整数）");
            }
            boolean published = args.hasNonNull("published") && args.get("published").isBoolean()
                    && args.get("published").asBoolean();
            Optional<ScreenDetail> found = screenStore.find(id, published);
            if (found.isEmpty()) {
                return ToolResult.fail((published ? "已发布大屏不存在: " : "大屏不存在: ") + id);
            }
            return ToolResult.ok("已读取大屏: " + found.get().name(), found.get());
        }
    }

    private final class BiScreenCreateDraftTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.create_draft";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "创建一个新的 BI 数据大屏草稿";
        }

        @Override
        public String inputSchemaJson() {
            return CREATE_DRAFT_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_CREATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            if (args == null || !args.isObject()) {
                return ToolResult.fail("参数必须为 JSON 对象");
            }
            String name = optionalText(args, "name");
            if (name == null) {
                return ToolResult.fail("缺少有效的大屏名称 name");
            }
            if (isInvalidPositiveLong(args, "parentId")) {
                return ToolResult.fail("parentId 必须为正整数");
            }
            Long parentId = parsePositiveLong(args, "parentId");
            String description = optionalText(args, "description");
            String themeId = "deep-space";
            if (args.hasNonNull("themeId")) {
                if (!args.get("themeId").isTextual() || !VALID_THEME_IDS.contains(args.get("themeId").asText())) {
                    return ToolResult.fail("不支持的主题 ID，合法值为: " + VALID_THEME_IDS);
                }
                themeId = args.get("themeId").asText();
            }
            int width = 1920;
            int height = 1080;
            if (args.hasNonNull("width")) {
                Integer w = parseIntInRange(args, "width", 320, 7680);
                if (w == null) {
                    return ToolResult.fail("画布宽度必须为 320-7680 的整数");
                }
                width = w;
            }
            if (args.hasNonNull("height")) {
                Integer h = parseIntInRange(args, "height", 320, 7680);
                if (h == null) {
                    return ToolResult.fail("画布高度必须为 320-7680 的整数");
                }
                height = h;
            }

            ObjectNode config = objectMapper.createObjectNode();
            config.put("width", width);
            config.put("height", height);
            config.put("themeId", themeId);
            config.put("frameId", "corner");
            config.putObject("background").put("mode", "theme");
            config.put("carouselSeconds", 0);
            config.put("refreshSeconds", 0);
            config.put("enableLinkage", true);

            ArrayNode pages = objectMapper.createArrayNode();
            ObjectNode page = pages.addObject();
            page.put("id", randomHexId());
            page.put("name", "页面 1");
            page.putArray("items");
            ObjectNode guides = page.putObject("guides");
            guides.putArray("x");
            guides.putArray("y");

            try {
                long id = screenStore.create(
                        new SaveScreenRequest(parentId, name, description == null ? "" : description, config, pages),
                        ctx.userId());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("name", name);
                data.put("themeId", themeId);
                data.put("width", width);
                data.put("height", height);
                data.put("status", "DRAFT");
                return ToolResult.okWithUi(
                        "已创建大屏草稿: " + name + " (ID=" + id + ")",
                        data,
                        refreshScreen(id));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
        }
    }

    private final class BiScreenUpsertWidgetTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.upsert_widget";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "在指定 BI 大屏草稿页面中新增或原地局部更新组件（默认 chart 图表组件；未传字段保留原值，省略 pageId 时支持跨页定位）";
        }

        @Override
        public String inputSchemaJson() {
            return UPSERT_WIDGET_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_UPDATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            if (args == null || !args.isObject()) {
                return ToolResult.fail("参数必须为 JSON 对象");
            }
            Long screenId = parsePositiveLong(args, "screenId");
            if (screenId == null) {
                return ToolResult.fail("缺少有效的 screenId 参数");
            }

            // Pre-validate explicitly supplied coordinate/size fields before reading store
            if (args.hasNonNull("x") && parseIntInRange(args, "x", 0, 7680) == null) {
                return ToolResult.fail("坐标 x 必须为 0-7680 的整数");
            }
            if (args.hasNonNull("y") && parseIntInRange(args, "y", 0, 7680) == null) {
                return ToolResult.fail("坐标 y 必须为 0-7680 的整数");
            }
            if (args.hasNonNull("width") && parseIntInRange(args, "width", 1, 7680) == null) {
                return ToolResult.fail("宽度 width 必须为 1-7680 的整数");
            }
            if (args.hasNonNull("height") && parseIntInRange(args, "height", 1, 7680) == null) {
                return ToolResult.fail("高度 height 必须为 1-7680 的整数");
            }
            if (args.hasNonNull("styleConfig") && !args.get("styleConfig").isObject()) {
                return ToolResult.fail("styleConfig 必须为 JSON 对象");
            }

            Optional<ScreenDetail> screenOpt = screenStore.find(screenId, false);
            if (screenOpt.isEmpty()) {
                return ToolResult.fail("大屏不存在: " + screenId);
            }
            ScreenDetail screen = screenOpt.get();
            if (screen.pages() == null || !screen.pages().isArray() || screen.pages().isEmpty()) {
                return ToolResult.fail("大屏没有可编辑的页面");
            }

            ArrayNode pages = ((ArrayNode) screen.pages()).deepCopy();
            String pageId = optionalText(args, "pageId");
            String widgetId = optionalText(args, "widgetId");

            ObjectNode targetPage;
            ObjectNode existingItem = null;
            if (pageId != null) {
                targetPage = findPageById(pages, pageId);
                if (targetPage == null) {
                    return ToolResult.fail("未找到目标页面: " + pageId);
                }
                if (widgetId != null) {
                    existingItem = findItemOnPage(targetPage, widgetId);
                }
            } else {
                LocatedWidget located = widgetId == null ? null : locateAcrossPages(pages, widgetId);
                if (located != null) {
                    targetPage = located.page();
                    existingItem = located.item();
                } else {
                    targetPage = pages.get(0).isObject() ? (ObjectNode) pages.get(0) : null;
                }
            }
            if (targetPage == null) {
                return ToolResult.fail("大屏没有可编辑的页面");
            }

            String title;
            if (args.has("title")) {
                title = optionalText(args, "title");
                if (title == null) {
                    return ToolResult.fail("title 必须为非空字符串");
                }
            } else if (existingItem != null && existingItem.hasNonNull("name") && existingItem.get("name").isTextual()) {
                title = existingItem.get("name").asText();
            } else {
                return ToolResult.fail("缺少有效的 title 参数");
            }

            String widgetType;
            if (args.hasNonNull("widgetType")) {
                String rawType = optionalText(args, "widgetType");
                if (rawType == null) {
                    return ToolResult.fail("widgetType 必须为非空字符串");
                }
                widgetType = rawType.toLowerCase(Locale.ROOT);
            } else if (existingItem != null && existingItem.hasNonNull("type") && existingItem.get("type").isTextual()) {
                widgetType = existingItem.get("type").asText().toLowerCase(Locale.ROOT);
            } else {
                widgetType = "chart";
            }
            if (!ALLOWED_WIDGET_TYPES.contains(widgetType)) {
                return ToolResult.fail("不支持的大屏组件类型: " + widgetType);
            }

            int x = args.hasNonNull("x")
                    ? args.get("x").asInt()
                    : (existingItem != null && existingItem.path("x").isIntegralNumber() ? existingItem.path("x").asInt() : 40);
            int y = args.hasNonNull("y")
                    ? args.get("y").asInt()
                    : (existingItem != null && existingItem.path("y").isIntegralNumber() ? existingItem.path("y").asInt() : 40);
            int defaultW = "chart".equals(widgetType) ? 480 : 360;
            int defaultH = "chart".equals(widgetType) ? 280 : 80;
            int width = args.hasNonNull("width")
                    ? args.get("width").asInt()
                    : (existingItem != null && existingItem.path("width").isIntegralNumber() ? existingItem.path("width").asInt() : defaultW);
            int height = args.hasNonNull("height")
                    ? args.get("height").asInt()
                    : (existingItem != null && existingItem.path("height").isIntegralNumber() ? existingItem.path("height").asInt() : defaultH);

            Long datasetId = null;
            String chartType = null;
            ObjectNode existingChart = (existingItem != null && existingItem.path("chart").isObject())
                    ? (ObjectNode) existingItem.path("chart")
                    : null;

            if ("chart".equals(widgetType)) {
                if (args.has("chartType")) {
                    String rawChartType = optionalText(args, "chartType");
                    if (rawChartType == null) {
                        return ToolResult.fail("图表组件 chartType 必须为非空字符串");
                    }
                    chartType = rawChartType.toUpperCase(Locale.ROOT);
                } else if (existingChart != null && existingChart.path("chartType").isTextual()) {
                    chartType = existingChart.path("chartType").asText().toUpperCase(Locale.ROOT);
                } else {
                    return ToolResult.fail("图表组件缺少有效的 chartType 参数");
                }
                if (!BiChartModels.CHART_TYPES.contains(chartType)) {
                    return ToolResult.fail("不支持的图表类型: " + chartType);
                }

                if (args.has("datasetId")) {
                    datasetId = parsePositiveLong(args, "datasetId");
                    if (datasetId == null) {
                        return ToolResult.fail("图表组件 datasetId 必须为正整数");
                    }
                } else if (existingChart != null && existingChart.path("datasetId").isIntegralNumber()) {
                    datasetId = existingChart.path("datasetId").asLong();
                } else {
                    return ToolResult.fail("图表组件缺少有效的 datasetId 参数");
                }
                if (datasetStore.find(datasetId).isEmpty()) {
                    return ToolResult.fail("数据集不存在: " + datasetId);
                }
            }

            ArrayNode items = targetPage.has("items") && targetPage.get("items").isArray()
                    ? (ArrayNode) targetPage.get("items")
                    : targetPage.putArray("items");

            boolean updated = existingItem != null;
            ObjectNode item = updated ? existingItem : items.addObject();
            String finalWidgetId = widgetId != null ? widgetId : randomHexId();

            item.put("id", finalWidgetId);
            item.put("type", widgetType);
            item.put("name", title);
            item.put("x", x);
            item.put("y", y);
            item.put("width", width);
            item.put("height", height);

            if ("chart".equals(widgetType)) {
                item.remove("text");
                ObjectNode chart = existingChart != null ? existingChart.deepCopy() : objectMapper.createObjectNode();
                chart.put("name", title);
                chart.put("datasetId", datasetId);
                chart.put("chartType", chartType);

                JsonNode existingQuery = existingChart != null ? existingChart.path("queryConfig") : null;
                if (hasQueryPatch(args) || existingQuery == null || !existingQuery.isObject()) {
                    chart.set("queryConfig", mergeQueryConfig(objectMapper, existingQuery, args));
                }

                ObjectNode style;
                if (existingChart != null && existingChart.path("styleConfig").isObject()) {
                    style = ((ObjectNode) existingChart.path("styleConfig")).deepCopy();
                } else {
                    style = objectMapper.createObjectNode();
                    style.put("showTitle", true);
                    style.put("showLegend", true);
                    style.put("legendPosition", "top");
                }
                if (args.hasNonNull("styleConfig") && args.get("styleConfig").isObject()) {
                    args.get("styleConfig").fields().forEachRemaining(
                            entry -> style.set(entry.getKey(), entry.getValue().deepCopy()));
                }
                chart.set("styleConfig", style);
                item.set("chart", chart);
            } else if ("text".equals(widgetType)) {
                item.remove("chart");
                if (args.has("text")) {
                    String text = optionalText(args, "text");
                    item.put("text", text == null ? title : text);
                } else if (!item.has("text")) {
                    item.put("text", title);
                }
                if (!item.has("fontSize")) {
                    item.put("fontSize", 36);
                }
            } else {
                item.remove("chart");
                item.remove("text");
            }

            try {
                boolean saved = screenStore.update(screenId, new SaveScreenRequest(
                        screen.parentId(), screen.name(), screen.description(), screen.config(), pages));
                if (!saved) {
                    return ToolResult.fail("保存大屏组件失败: " + screenId);
                }
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("screenId", screenId);
            data.put("pageId", targetPage.path("id").asText());
            data.put("widgetId", finalWidgetId);
            data.put("title", title);
            data.put("widgetType", widgetType);
            if (chartType != null) data.put("chartType", chartType);
            if (datasetId != null) data.put("datasetId", datasetId);
            data.put("x", x);
            data.put("y", y);
            data.put("width", width);
            data.put("height", height);
            data.put("updated", updated);
            return ToolResult.okWithUi(
                    (updated ? "已更新大屏组件: " : "已在大屏新增组件: ") + title,
                    data,
                    refreshScreen(screenId));
        }

        private record LocatedWidget(ObjectNode page, ObjectNode item) {}

        private ObjectNode findPageById(ArrayNode pages, String pageId) {
            for (JsonNode p : pages) {
                if (p.isObject() && pageId.equals(p.path("id").asText())) {
                    return (ObjectNode) p;
                }
            }
            return null;
        }

        private ObjectNode findItemOnPage(ObjectNode page, String id) {
            JsonNode items = page.path("items");
            if (!items.isArray()) {
                return null;
            }
            for (JsonNode n : items) {
                if (n.isObject() && id.equals(n.path("id").asText())) {
                    return (ObjectNode) n;
                }
            }
            return null;
        }

        private LocatedWidget locateAcrossPages(ArrayNode pages, String id) {
            for (JsonNode p : pages) {
                if (!p.isObject()) continue;
                ObjectNode pageObj = (ObjectNode) p;
                ObjectNode found = findItemOnPage(pageObj, id);
                if (found != null) {
                    return new LocatedWidget(pageObj, found);
                }
            }
            return null;
        }
    }

    private final class BiScreenSetThemeTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.set_theme";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "设置 BI 数据大屏主题（仅支持 8 个预置主题 ID）";
        }

        @Override
        public String inputSchemaJson() {
            return SET_THEME_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_UPDATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            if (args == null || !args.isObject()) {
                return ToolResult.fail("参数必须为 JSON 对象");
            }
            Long screenId = parsePositiveLong(args, "screenId");
            if (screenId == null) {
                return ToolResult.fail("缺少有效的 screenId 参数");
            }
            if (!args.hasNonNull("themeId") || !args.get("themeId").isTextual()) {
                return ToolResult.fail("缺少有效的 themeId 参数");
            }
            String themeId = args.get("themeId").asText();
            if (!VALID_THEME_IDS.contains(themeId)) {
                return ToolResult.fail("不支持的大屏主题 ID: " + themeId + "，合法值为: " + VALID_THEME_IDS);
            }
            Optional<ScreenDetail> screenOpt = screenStore.find(screenId, false);
            if (screenOpt.isEmpty()) {
                return ToolResult.fail("大屏不存在: " + screenId);
            }
            ScreenDetail screen = screenOpt.get();
            ObjectNode config = screen.config() != null && screen.config().isObject()
                    ? ((ObjectNode) screen.config()).deepCopy()
                    : objectMapper.createObjectNode();
            config.put("themeId", themeId);
            config.remove("theme");
            try {
                boolean saved = screenStore.update(screenId, new SaveScreenRequest(
                        screen.parentId(), screen.name(), screen.description(), config, screen.pages()));
                if (!saved) {
                    return ToolResult.fail("更新大屏主题失败: " + screenId);
                }
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("screenId", screenId);
            data.put("themeId", themeId);
            return ToolResult.okWithUi(
                    "已将大屏「" + screen.name() + "」主题切换为: " + themeId,
                    data,
                    refreshScreen(screenId));
        }
    }

    private final class BiScreenPublishTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.publish";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "发布 BI 数据大屏草稿或撤回已发布状态（高风险操作，需确认）";
        }

        @Override
        public String inputSchemaJson() {
            return PUBLISH_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_PUBLISH);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.HIGH_RISK;
        }

        @Override
        public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            boolean publish = args == null || !args.hasNonNull("publish") || !args.get("publish").isBoolean()
                    || args.get("publish").asBoolean();
            String actionLabel = publish ? "发布" : "撤回发布";
            if (id == null) {
                return new ToolPreview(actionLabel + "大屏", "缺少有效的大屏 ID",
                        List.of(), List.of(), List.of("请提供有效的正整数 id"));
            }
            Optional<ScreenDetail> found = screenStore.find(id, false);
            if (found.isEmpty()) {
                return new ToolPreview(actionLabel + "大屏", "大屏不存在: " + id,
                        List.of(), List.of(), List.of("未找到 ID 为 " + id + " 的大屏"));
            }
            ScreenDetail screen = found.get();
            int pageCount = screen.pages() != null && screen.pages().isArray() ? screen.pages().size() : 0;
            int widgetCount = countWidgets(screen.pages());
            String targetStatus = publish ? "PUBLISHED" : "DRAFT";
            List<String> warnings = new ArrayList<>();
            if (publish && widgetCount == 0) {
                warnings.add("该大屏草稿当前不包含任何组件");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ID", screen.id());
            row.put("大屏名称", screen.name());
            row.put("页面数", pageCount);
            row.put("组件总数", widgetCount);
            row.put("当前状态", screen.status());
            row.put("目标状态", targetStatus);
            return new ToolPreview(
                    actionLabel + "大屏：" + screen.name(),
                    "即将" + actionLabel + "大屏「" + screen.name() + "」（" + pageCount + " 页，共 " + widgetCount + " 个组件）",
                    List.of("ID", "大屏名称", "页面数", "组件总数", "当前状态", "目标状态"),
                    List.of(row),
                    warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            boolean publish = !args.hasNonNull("publish") || !args.get("publish").isBoolean()
                    || args.get("publish").asBoolean();
            if (screenStore.find(id, false).isEmpty()) {
                return ToolResult.fail("大屏不存在: " + id);
            }
            if (!screenStore.publish(id, publish)) {
                return ToolResult.fail("更新大屏发布状态失败: " + id);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("status", publish ? "PUBLISHED" : "DRAFT");
            return ToolResult.okWithUi(
                    (publish ? "已发布大屏: " : "已撤回大屏至草稿: ") + id,
                    data,
                    refreshScreen(id));
        }
    }

    private final class BiScreenDeleteTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.screen.delete";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "永久删除指定的 BI 数据大屏（高风险不可逆操作，需确认）";
        }

        @Override
        public String inputSchemaJson() {
            return DELETE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERM_DELETE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.HIGH_RISK;
        }

        @Override
        public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return new ToolPreview("删除大屏", "缺少有效的大屏 ID",
                        List.of(), List.of(), List.of("请提供有效的正整数 id"));
            }
            Optional<ScreenDetail> found = screenStore.find(id, false);
            if (found.isEmpty()) {
                return new ToolPreview("删除大屏", "大屏不存在: " + id,
                        List.of(), List.of(), List.of("未找到 ID 为 " + id + " 的大屏"));
            }
            ScreenDetail screen = found.get();
            int pageCount = screen.pages() != null && screen.pages().isArray() ? screen.pages().size() : 0;
            int widgetCount = countWidgets(screen.pages());
            List<String> warnings = new ArrayList<>();
            warnings.add("删除后无法恢复，草稿及已发布版本均会被永久删除");
            if ("PUBLISHED".equals(screen.status())) {
                warnings.add("该大屏当前处于已发布状态，删除后公开分享链接将立即失效");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ID", screen.id());
            row.put("大屏名称", screen.name());
            row.put("页面数", pageCount);
            row.put("组件总数", widgetCount);
            row.put("当前状态", screen.status());
            return new ToolPreview(
                    "删除大屏：" + screen.name(),
                    "即将永久删除大屏「" + screen.name() + "」（" + pageCount + " 页，共 " + widgetCount + " 个组件）",
                    List.of("ID", "大屏名称", "页面数", "组件总数", "当前状态"),
                    List.of(row),
                    warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            if (!screenStore.delete(id)) {
                return ToolResult.fail("大屏不存在: " + id);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("deleted", true);
            return ToolResult.okWithUi("已删除大屏: " + id, data, refreshScreen(id));
        }
    }
}
