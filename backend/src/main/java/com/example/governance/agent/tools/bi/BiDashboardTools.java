package com.example.governance.agent.tools.bi;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.bi.chart.BiChartModels;
import com.example.governance.bi.chart.BiChartModels.ChartDetail;
import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartModels.SaveChartRequest;
import com.example.governance.bi.chart.BiChartModels.SaveDashboardRequest;
import com.example.governance.bi.chart.BiChartModels.TreeNode;
import com.example.governance.bi.chart.BiChartStore;
import com.example.governance.bi.dashboard.BiDashboardGroupStore;
import com.example.governance.bi.dashboard.BiDashboardStore;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** BI dashboard lifecycle and chart management tools. */
@Configuration
public class BiDashboardTools {

    private static final String DOMAIN = "bi";
    private static final String PERM_READ = "bi.dashboard.read";
    private static final String PERM_CREATE = "bi.dashboard.create";
    private static final String PERM_UPDATE = "bi.dashboard.update";
    private static final String PERM_PUBLISH = "bi.dashboard.publish";
    private static final String PERM_DELETE = "bi.dashboard.delete";

    private static final Set<String> DARK_THEMES = Set.of(
            "deep-space", "tech-cyan", "night-violet", "graphite-gold");

    private static final String LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"keyword\":{\"type\":\"string\",\"description\":\"可选的关键字，按仪表板或目录名称筛选\"},"
                    + "\"includeFolders\":{\"type\":\"boolean\",\"description\":\"是否包含目录节点，默认 false\",\"default\":false}"
                    + "}}";

    private static final String GET_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"仪表板 ID\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String CREATE_DRAFT_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"name\":{\"type\":\"string\",\"description\":\"仪表板名称（1-160字）\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"可选描述（不超过1000字）\"},"
                    + "\"parentId\":{\"type\":\"integer\",\"description\":\"可选的目标目录 ID\"},"
                    + "\"themeId\":{\"type\":\"string\",\"description\":\"主题 ID，默认 business-white\"}"
                    + "},"
                    + "\"required\":[\"name\"]}";

    private static final String UPSERT_CHART_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"dashboardId\":{\"type\":\"integer\",\"description\":\"仪表板 ID\"},"
                    + "\"chartId\":{\"type\":\"integer\",\"description\":\"可选，传入则更新已有图表（未传字段保留原值）\"},"
                    + "\"title\":{\"type\":\"string\",\"description\":\"图表标题（新增必填，更新省略保留原值）\"},"
                    + "\"chartType\":{\"type\":\"string\",\"description\":\"图表类型，如 BAR/LINE/PIE/KPI/TABLE 等（新增必填）\"},"
                    + "\"datasetId\":{\"type\":\"integer\",\"description\":\"关联数据集 ID（新增必填）\"},"
                    + "\"dimensions\":{\"type\":\"array\",\"description\":\"维度字段列表\"},"
                    + "\"seriesFields\":{\"type\":\"array\",\"description\":\"系列字段列表\"},"
                    + "\"measures\":{\"type\":\"array\",\"description\":\"指标字段列表\"},"
                    + "\"metrics\":{\"type\":\"array\",\"description\":\"measures 的兼容别名\"},"
                    + "\"filters\":{\"type\":\"array\",\"description\":\"筛选条件列表\"},"
                    + "\"sorts\":{\"type\":\"array\",\"description\":\"排序规则列表\"},"
                    + "\"limit\":{\"type\":\"integer\",\"description\":\"结果行数上限，默认 1000\"},"
                    + "\"queryConfig\":{\"type\":\"object\",\"description\":\"可选完整查询配置（覆盖简化字段）\"},"
                    + "\"styleConfig\":{\"type\":\"object\",\"description\":\"可选样式配置（更新时与原样式浅合并）\"},"
                    + "\"x\":{\"type\":\"integer\",\"description\":\"栅格 X 坐标 (0-11)\"},"
                    + "\"y\":{\"type\":\"integer\",\"description\":\"栅格 Y 坐标 (>=0)\"},"
                    + "\"w\":{\"type\":\"integer\",\"description\":\"栅格宽度 (1-12)，默认 6\"},"
                    + "\"h\":{\"type\":\"integer\",\"description\":\"栅格高度 (>=1)，默认 8\"}"
                    + "},"
                    + "\"required\":[\"dashboardId\"]}";

    private static final String PUBLISH_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"仪表板 ID\"},"
                    + "\"publish\":{\"type\":\"boolean\",\"description\":\"true 发布，false 撤回为草稿，默认 true\",\"default\":true}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String DELETE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"要删除的仪表板 ID\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private final BiDashboardGroupStore groupStore;
    private final BiDashboardStore dashboardStore;
    private final BiChartStore chartStore;
    private final BiDatasetStore datasetStore;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;

    public BiDashboardTools(
            BiDashboardGroupStore groupStore,
            BiDashboardStore dashboardStore,
            BiChartStore chartStore,
            BiDatasetStore datasetStore,
            ObjectMapper objectMapper,
            PlatformTransactionManager txManager) {
        this.groupStore = groupStore;
        this.dashboardStore = dashboardStore;
        this.chartStore = chartStore;
        this.datasetStore = datasetStore;
        this.objectMapper = objectMapper;
        this.tx = new TransactionTemplate(Objects.requireNonNull(txManager, "txManager must not be null"));
    }

    @Bean
    public PlatformAgentTool biDashboardListTool() {
        return new BiDashboardListTool();
    }

    @Bean
    public PlatformAgentTool biDashboardGetTool() {
        return new BiDashboardGetTool();
    }

    @Bean
    public PlatformAgentTool biDashboardCreateDraftTool() {
        return new BiDashboardCreateDraftTool();
    }

    @Bean
    public PlatformAgentTool biDashboardUpsertChartTool() {
        return new BiDashboardUpsertChartTool();
    }

    @Bean
    public PlatformAgentTool biDashboardPublishTool() {
        return new BiDashboardPublishTool();
    }

    @Bean
    public PlatformAgentTool biDashboardDeleteTool() {
        return new BiDashboardDeleteTool();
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

    private static List<Map<String, Object>> refreshDashboard(long id) {
        return List.of(Map.of("type", "refresh", "target", "bi-dashboard", "id", id));
    }

    private final class BiDashboardListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dashboard.list";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查询 BI 仪表板列表，可按关键字过滤并选择是否包含目录节点";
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
                if (!includeFolders && !"DASHBOARD".equals(node.nodeType())) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("groupId", node.id());
                item.put("parentId", node.parentId());
                item.put("id", node.dashboardId());
                item.put("name", node.name());
                item.put("nodeType", node.nodeType());
                item.put("status", node.status());
                item.put("updatedAt", node.updatedAt() == null ? null : node.updatedAt().toString());
                items.add(item);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 条仪表板记录", data);
        }
    }

    private final class BiDashboardGetTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dashboard.get";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查看指定 BI 仪表板详情，包括画布样式、布局和图表列表";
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
            Optional<DashboardDetail> found = dashboardStore.find(id);
            if (found.isEmpty()) {
                return ToolResult.fail("仪表板不存在: " + id);
            }
            return ToolResult.ok("已读取仪表板: " + found.get().name(), found.get());
        }
    }

    private final class BiDashboardCreateDraftTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dashboard.create_draft";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "创建一个新的 BI 仪表板草稿";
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
                return ToolResult.fail("缺少有效的仪表板名称 name");
            }
            if (isInvalidPositiveLong(args, "parentId")) {
                return ToolResult.fail("parentId 必须为正整数");
            }
            Long parentId = parsePositiveLong(args, "parentId");
            String description = optionalText(args, "description");
            String themeId = "business-white";
            if (args.hasNonNull("themeId")) {
                if (!args.get("themeId").isTextual()
                        || !BiScreenTools.VALID_THEME_IDS.contains(args.get("themeId").asText())) {
                    return ToolResult.fail("不支持的主题 ID，合法值为: " + BiScreenTools.VALID_THEME_IDS);
                }
                themeId = args.get("themeId").asText();
            }
            ObjectNode canvasStyle = objectMapper.createObjectNode();
            canvasStyle.put("themeId", themeId);
            canvasStyle.put("theme", DARK_THEMES.contains(themeId) ? "dark" : "light");
            canvasStyle.put("frameId", "plain");
            canvasStyle.putObject("background").put("mode", "theme");
            canvasStyle.putArray("linkages");
            ArrayNode layout = objectMapper.createArrayNode();
            try {
                long id = dashboardStore.create(
                        new SaveDashboardRequest(parentId, name, description == null ? "" : description, canvasStyle, layout),
                        ctx.userId());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("name", name);
                data.put("themeId", themeId);
                data.put("status", "DRAFT");
                return ToolResult.okWithUi(
                        "已创建仪表板草稿: " + name + " (ID=" + id + ")",
                        data,
                        refreshDashboard(id));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
        }
    }

    private final class BiDashboardUpsertChartTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dashboard.upsert_chart";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "在指定 BI 仪表板中新增或局部更新图表组件及其栅格布局（跨表写入在同一事务中原子提交）";
        }

        @Override
        public String inputSchemaJson() {
            return UPSERT_CHART_SCHEMA;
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
            Long dashboardId = parsePositiveLong(args, "dashboardId");
            if (dashboardId == null) {
                return ToolResult.fail("缺少有效的 dashboardId 参数");
            }
            if (isInvalidPositiveLong(args, "chartId")) {
                return ToolResult.fail("chartId 必须为正整数");
            }
            Long chartId = parsePositiveLong(args, "chartId");

            Optional<DashboardDetail> dashOpt = dashboardStore.find(dashboardId);
            if (dashOpt.isEmpty()) {
                return ToolResult.fail("仪表板不存在: " + dashboardId);
            }
            DashboardDetail dash = dashOpt.get();

            ChartDetail existing = null;
            if (chartId != null) {
                Optional<ChartDetail> existingOpt = chartStore.find(chartId);
                if (existingOpt.isEmpty() || existingOpt.get().dashboardId() != dashboardId) {
                    return ToolResult.fail("指定图表不存在或不属于该仪表板: " + chartId);
                }
                existing = existingOpt.get();
            }

            String title;
            if (args.has("title")) {
                title = optionalText(args, "title");
                if (title == null) {
                    return ToolResult.fail("title 必须为非空字符串");
                }
            } else if (existing != null) {
                title = existing.name();
            } else {
                return ToolResult.fail("缺少有效的 title 参数");
            }

            String chartType;
            if (args.has("chartType")) {
                String rawChartType = optionalText(args, "chartType");
                if (rawChartType == null) {
                    return ToolResult.fail("chartType 必须为非空字符串");
                }
                chartType = rawChartType.toUpperCase(Locale.ROOT);
                if (!BiChartModels.CHART_TYPES.contains(chartType)) {
                    return ToolResult.fail("不支持的图表类型: " + rawChartType);
                }
            } else if (existing != null) {
                chartType = existing.chartType();
            } else {
                return ToolResult.fail("缺少有效的 chartType 参数");
            }

            Long datasetId;
            if (args.has("datasetId")) {
                datasetId = parsePositiveLong(args, "datasetId");
                if (datasetId == null) {
                    return ToolResult.fail("datasetId 必须为正整数");
                }
            } else if (existing != null) {
                datasetId = existing.datasetId();
            } else {
                return ToolResult.fail("缺少有效的 datasetId 参数");
            }
            if (datasetStore.find(datasetId).isEmpty()) {
                return ToolResult.fail("数据集不存在: " + datasetId);
            }

            // Validate optional grid coordinates
            if (args.hasNonNull("x") && parseIntInRange(args, "x", 0, 11) == null) {
                return ToolResult.fail("栅格 x 必须为 0-11 的整数");
            }
            if (args.hasNonNull("y") && parseIntInRange(args, "y", 0, 1000) == null) {
                return ToolResult.fail("栅格 y 必须为非负整数");
            }
            if (args.hasNonNull("w") && parseIntInRange(args, "w", 1, 12) == null) {
                return ToolResult.fail("栅格 w 必须为 1-12 的整数");
            }
            if (args.hasNonNull("h") && parseIntInRange(args, "h", 1, 100) == null) {
                return ToolResult.fail("栅格 h 必须为正整数");
            }

            if (args.hasNonNull("styleConfig") && !args.get("styleConfig").isObject()) {
                return ToolResult.fail("styleConfig 必须为 JSON 对象");
            }

            JsonNode existingQuery = existing != null ? existing.queryConfig() : null;
            ObjectNode queryConfig = BiScreenTools.hasQueryPatch(args) || existingQuery == null
                    ? BiScreenTools.mergeQueryConfig(objectMapper, existingQuery, args)
                    : (existingQuery.isObject() ? ((ObjectNode) existingQuery).deepCopy() : objectMapper.createObjectNode());

            JsonNode existingStyle = existing != null ? existing.styleConfig() : null;
            ObjectNode styleConfig = buildStyleConfig(existingStyle, args);

            SaveChartRequest chartReq = new SaveChartRequest(
                    dashboardId, datasetId, title, chartType, queryConfig, styleConfig);

            ArrayNode layout = dash.layout() != null && dash.layout().isArray()
                    ? ((ArrayNode) dash.layout()).deepCopy()
                    : objectMapper.createArrayNode();

            final boolean updated = existing != null;
            final Long targetChartId = chartId;
            try {
                Long savedChartId = tx.execute(status -> {
                    long resolvedId;
                    if (updated) {
                        boolean chartOk = chartStore.update(targetChartId, chartReq);
                        if (!chartOk) {
                            throw new IllegalStateException("更新图表失败: " + targetChartId);
                        }
                        resolvedId = targetChartId;
                        updateLayoutIfProvided(layout, resolvedId, args);
                    } else {
                        resolvedId = chartStore.create(chartReq);
                        int nextY = 0;
                        for (JsonNode item : layout) {
                            nextY = Math.max(nextY, item.path("y").asInt(0) + item.path("h").asInt(0));
                        }
                        int x = args.hasNonNull("x") ? args.get("x").asInt() : 0;
                        int y = args.hasNonNull("y") ? args.get("y").asInt() : nextY;
                        int w = args.hasNonNull("w") ? args.get("w").asInt() : 6;
                        int h = args.hasNonNull("h") ? args.get("h").asInt() : 8;
                        ObjectNode layoutItem = layout.addObject();
                        layoutItem.put("i", "chart-" + resolvedId);
                        layoutItem.put("x", x);
                        layoutItem.put("y", y);
                        layoutItem.put("w", w);
                        layoutItem.put("h", h);
                        layoutItem.put("type", "chart");
                        layoutItem.put("chartId", resolvedId);
                        layoutItem.putNull("widget");
                        layoutItem.put("text", "");
                    }
                    boolean dashOk = dashboardStore.update(dashboardId, new SaveDashboardRequest(
                            dash.parentId(), dash.name(), dash.description(), dash.canvasStyle(), layout));
                    if (!dashOk) {
                        throw new IllegalStateException("更新仪表板布局失败: " + dashboardId);
                    }
                    return resolvedId;
                });

                long finalChartId = Objects.requireNonNull(savedChartId);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("dashboardId", dashboardId);
                data.put("chartId", finalChartId);
                data.put("title", title);
                data.put("chartType", chartType);
                data.put("datasetId", datasetId);
                data.put("updated", updated);
                return ToolResult.okWithUi(
                        (updated ? "已更新仪表板图表: " : "已在仪表板新增图表: ") + title,
                        data,
                        refreshDashboard(dashboardId));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
        }

        private ObjectNode buildStyleConfig(JsonNode existingStyle, JsonNode args) {
            ObjectNode merged;
            if (existingStyle != null && existingStyle.isObject()) {
                merged = ((ObjectNode) existingStyle).deepCopy();
            } else {
                merged = objectMapper.createObjectNode();
                merged.put("showTitle", true);
                merged.put("showLegend", true);
                merged.put("legendPosition", "top");
            }
            if (args.hasNonNull("styleConfig") && args.get("styleConfig").isObject()) {
                args.get("styleConfig").fields().forEachRemaining(
                        entry -> merged.set(entry.getKey(), entry.getValue().deepCopy()));
            }
            return merged;
        }

        private void updateLayoutIfProvided(ArrayNode layout, long chartId, JsonNode args) {
            boolean hasCoord = args.hasNonNull("x") || args.hasNonNull("y")
                    || args.hasNonNull("w") || args.hasNonNull("h");
            if (!hasCoord) {
                return;
            }
            for (JsonNode node : layout) {
                if (node.isObject() && node.path("chartId").isIntegralNumber()
                        && node.path("chartId").asLong() == chartId) {
                    ObjectNode obj = (ObjectNode) node;
                    if (args.hasNonNull("x")) obj.put("x", args.get("x").asInt());
                    if (args.hasNonNull("y")) obj.put("y", args.get("y").asInt());
                    if (args.hasNonNull("w")) obj.put("w", args.get("w").asInt());
                    if (args.hasNonNull("h")) obj.put("h", args.get("h").asInt());
                    return;
                }
            }
        }
    }

    private final class BiDashboardPublishTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dashboard.publish";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "发布 BI 仪表板或将已发布仪表板撤回为草稿（高风险操作，需确认）";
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
                return new ToolPreview(actionLabel + "仪表板", "缺少有效的仪表板 ID",
                        List.of(), List.of(), List.of("请提供有效的正整数 id"));
            }
            Optional<DashboardDetail> found = dashboardStore.find(id);
            if (found.isEmpty()) {
                return new ToolPreview(actionLabel + "仪表板", "仪表板不存在: " + id,
                        List.of(), List.of(), List.of("未找到 ID 为 " + id + " 的仪表板"));
            }
            DashboardDetail dash = found.get();
            int chartCount = dash.charts().size();
            String targetStatus = publish ? "PUBLISHED" : "DRAFT";
            List<String> warnings = new ArrayList<>();
            if (publish && chartCount == 0) {
                warnings.add("该仪表板当前不包含任何图表");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ID", dash.id());
            row.put("仪表板名称", dash.name());
            row.put("图表数", chartCount);
            row.put("当前状态", dash.status());
            row.put("目标状态", targetStatus);
            return new ToolPreview(
                    actionLabel + "仪表板：" + dash.name(),
                    "即将" + actionLabel + "仪表板「" + dash.name() + "」（共 " + chartCount + " 个图表）",
                    List.of("ID", "仪表板名称", "图表数", "当前状态", "目标状态"),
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
            String targetStatus = publish ? "PUBLISHED" : "DRAFT";
            if (dashboardStore.find(id).isEmpty()) {
                return ToolResult.fail("仪表板不存在: " + id);
            }
            boolean ok = dashboardStore.setStatus(id, targetStatus);
            if (!ok) {
                return ToolResult.fail("更新仪表板状态失败: " + id);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("status", targetStatus);
            return ToolResult.okWithUi(
                    (publish ? "已发布仪表板: " : "已撤回仪表板至草稿: ") + id,
                    data,
                    refreshDashboard(id));
        }
    }

    private final class BiDashboardDeleteTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dashboard.delete";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "永久删除指定的 BI 仪表板及其下属图表（高风险不可逆操作，需确认）";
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
                return new ToolPreview("删除仪表板", "缺少有效的仪表板 ID",
                        List.of(), List.of(), List.of("请提供有效的正整数 id"));
            }
            Optional<DashboardDetail> found = dashboardStore.find(id);
            if (found.isEmpty()) {
                return new ToolPreview("删除仪表板", "仪表板不存在: " + id,
                        List.of(), List.of(), List.of("未找到 ID 为 " + id + " 的仪表板"));
            }
            DashboardDetail dash = found.get();
            int chartCount = dash.charts().size();
            List<String> warnings = new ArrayList<>();
            warnings.add("删除后无法恢复，关联的 " + chartCount + " 个图表将被一并删除");
            if ("PUBLISHED".equals(dash.status())) {
                warnings.add("该仪表板当前处于已发布状态，删除后分享链接将失效");
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ID", dash.id());
            row.put("仪表板名称", dash.name());
            row.put("状态", dash.status());
            row.put("图表数", chartCount);
            return new ToolPreview(
                    "删除仪表板：" + dash.name(),
                    "即将永久删除仪表板「" + dash.name() + "」（包含 " + chartCount + " 个图表）",
                    List.of("ID", "仪表板名称", "状态", "图表数"),
                    List.of(row),
                    warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long id = parsePositiveLong(args, "id");
            if (id == null) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            if (!dashboardStore.delete(id)) {
                return ToolResult.fail("仪表板不存在: " + id);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("deleted", true);
            return ToolResult.okWithUi("已删除仪表板: " + id, data, refreshDashboard(id));
        }
    }
}
