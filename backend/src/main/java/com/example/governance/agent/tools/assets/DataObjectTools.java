package com.example.governance.agent.tools.assets;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectPreviewService;
import com.example.governance.dataobject.ObjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Data object discovery, preview, and registration tools. */
@Configuration
public class DataObjectTools {

    private static final Logger log = LoggerFactory.getLogger(DataObjectTools.class);

    private static final Set<String> ALLOWED_FILTER_OPERATORS = Set.of(
            "CONTAINS", "STARTS_WITH", "EQ", "NE", "GT", "GTE", "LT", "LTE", "IS_NULL", "NOT_NULL");

    private static final String PERMISSION_OBJECT_READ = "datasource.object.read";
    private static final String PERMISSION_OBJECT_PREVIEW = "datasource.object.preview";
    private static final String PERMISSION_OBJECT_REGISTER = "datasource.object.register";
    private static final String PERMISSION_SOURCE_READ = "datasource.source.read";
    private static final String PERMISSION_SOURCE_TEST = "datasource.source.test";

    private static final List<Map<String, Object>> REFRESH_OBJECTS =
            List.of(Map.of("type", "refresh", "target", "object"));

    private static final String LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"directoryId\":{\"type\":\"integer\",\"description\":\"可选的数据对象目录 ID（含子目录）\"},"
                    + "\"table\":{\"type\":\"string\",\"description\":\"按物理表名模糊筛选\"},"
                    + "\"name\":{\"type\":\"string\",\"description\":\"按对象中文名模糊筛选\"},"
                    + "\"page\":{\"type\":\"integer\",\"description\":\"页码，从 1 开始，默认 1\",\"default\":1},"
                    + "\"size\":{\"type\":\"integer\",\"description\":\"每页条数，1~100，默认 20\",\"default\":20}"
                    + "}}";

    private static final String PREVIEW_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"objectId\":{\"type\":\"integer\",\"description\":\"已登记数据对象 ID\"},"
                    + "\"fields\":{\"type\":\"array\",\"description\":\"可选的字段名列表\",\"items\":{\"type\":\"string\"}},"
                    + "\"page\":{\"type\":\"integer\",\"description\":\"页码，从 1 开始，默认 1\",\"default\":1},"
                    + "\"size\":{\"type\":\"integer\",\"description\":\"每页条数，1~100，默认 20\",\"default\":20},"
                    + "\"filters\":{\"type\":\"array\",\"description\":\"可选的筛选条件数组\",\"items\":{\"type\":\"object\",\"properties\":{"
                    + "\"field\":{\"type\":\"string\"},"
                    + "\"operator\":{\"type\":\"string\",\"description\":\"EQ/NE/GT/GTE/LT/LTE/CONTAINS/STARTS_WITH/IS_NULL/NOT_NULL\"},"
                    + "\"value\":{\"type\":\"string\"}"
                    + "}}}"
                    + "},"
                    + "\"required\":[\"objectId\"]}";

    private static final String REGISTER_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"directoryId\":{\"type\":\"integer\",\"description\":\"目标数据对象目录 ID\"},"
                    + "\"sourceId\":{\"type\":\"integer\",\"description\":\"数据源 ID\"},"
                    + "\"catalog\":{\"type\":\"string\",\"description\":\"数据库/catalog 名称（如适用）\"},"
                    + "\"schema\":{\"type\":\"string\",\"description\":\"模式/schema 名称（如适用）\"},"
                    + "\"table\":{\"type\":\"string\",\"description\":\"物理表或视图名称\"},"
                    + "\"type\":{\"type\":\"string\",\"description\":\"TABLE 或 VIEW，默认 TABLE\",\"default\":\"TABLE\"},"
                    + "\"name\":{\"type\":\"string\",\"description\":\"数据对象中文显示名\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"可选的对象描述\"}"
                    + "},"
                    + "\"required\":[\"directoryId\",\"sourceId\",\"table\",\"name\"]}";

    private final ObjectStore objectStore;
    private final ObjectMetadata objectMetadata;
    private final ObjectPreviewService objectPreviewService;

    public DataObjectTools(
            ObjectStore objectStore,
            ObjectMetadata objectMetadata,
            ObjectPreviewService objectPreviewService) {
        this.objectStore = objectStore;
        this.objectMetadata = objectMetadata;
        this.objectPreviewService = objectPreviewService;
    }

    @Bean
    public PlatformAgentTool objectListTool() {
        return new ObjectListTool();
    }

    @Bean
    public PlatformAgentTool objectPreviewTool() {
        return new ObjectPreviewTool();
    }

    @Bean
    public PlatformAgentTool objectRegisterTool() {
        return new ObjectRegisterTool();
    }

    private static Long optionalLong(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            return null;
        }
        return node.asLong();
    }

    private static int parseIntWithDefault(JsonNode args, String field, int defaultValue) {
        if (args == null || !args.hasNonNull(field)) {
            return defaultValue;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            return defaultValue;
        }
        return node.asInt();
    }

    private static String optionalText(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isTextual()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isEmpty() ? null : value;
    }

    private final class ObjectListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "object.list";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "分页查询已登记的数据对象列表，可按目录、物理表名或中文名筛选";
        }

        @Override
        public String inputSchemaJson() {
            return LIST_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_OBJECT_READ);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long directoryId = optionalLong(args, "directoryId");
            String table = optionalText(args, "table");
            String name = optionalText(args, "name");
            int page = parseIntWithDefault(args, "page", 1);
            int size = Math.min(Math.max(parseIntWithDefault(args, "size", 20), 1), 100);
            if (page < 1) {
                return ToolResult.fail("page 必须大于 0");
            }
            ObjectStore.Page result = objectStore.page(directoryId, table, name, page, size);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("rows", result.rows());
            data.put("total", result.total());
            data.put("page", page);
            data.put("size", size);
            return ToolResult.ok("共查询到 " + result.total() + " 个数据对象（当前返回 " + result.rows().size() + " 个）", data);
        }
    }

    private final class ObjectPreviewTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "object.preview";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "分页预览已登记数据对象的物理表数据，支持指定字段和筛选条件";
        }

        @Override
        public String inputSchemaJson() {
            return PREVIEW_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_OBJECT_PREVIEW);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long objectId = optionalLong(args, "objectId");
            if (objectId == null || objectId <= 0) {
                return ToolResult.fail("缺少有效的 objectId 参数");
            }
            int page = parseIntWithDefault(args, "page", 1);
            int size = Math.min(Math.max(parseIntWithDefault(args, "size", 20), 1), 100);
            if (page < 1) {
                return ToolResult.fail("page 必须大于 0");
            }
            List<String> fields = null;
            if (args.hasNonNull("fields") && args.get("fields").isArray()) {
                fields = new ArrayList<>();
                for (JsonNode n : args.get("fields")) {
                    if (n.isTextual() && !n.asText().isBlank()) {
                        fields.add(n.asText().trim());
                    }
                }
            }
            List<ObjectPreviewService.Filter> filters = null;
            if (args.hasNonNull("filters") && args.get("filters").isArray()) {
                filters = new ArrayList<>();
                for (JsonNode f : args.get("filters")) {
                    if (f == null || !f.isObject()) {
                        return ToolResult.fail("filters 项必须为 JSON 对象");
                    }
                    String field = optionalText(f, "field");
                    String rawOp = optionalText(f, "operator");
                    if (field == null) {
                        return ToolResult.fail("筛选条件缺少有效的 field 参数");
                    }
                    if (rawOp == null) {
                        return ToolResult.fail("筛选条件缺少有效的 operator 参数");
                    }
                    String operator = rawOp.toUpperCase(Locale.ROOT);
                    if (!ALLOWED_FILTER_OPERATORS.contains(operator)) {
                        return ToolResult.fail("不支持的筛选操作符: " + rawOp);
                    }
                    filters.add(new ObjectPreviewService.Filter(
                            field,
                            operator,
                            f.hasNonNull("value") ? f.get("value").asText() : null));
                }
            }
            try {
                ObjectPreviewService.PreviewPage preview =
                        objectPreviewService.preview(ctx.userId(), objectId, fields, page, size, filters);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("objectId", objectId);
                data.put("rows", preview.rows());
                data.put("total", preview.total());
                data.put("page", preview.page());
                data.put("size", preview.size());
                return ToolResult.ok("已预览对象 " + objectId + " 的 " + preview.rows().size() + " 行数据（共 " + preview.total() + " 行）", data);
            } catch (IllegalArgumentException | SecurityException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (Exception ex) {
                log.warn("Failed to preview data object {}: {}", objectId, ex.getMessage(), ex);
                return ToolResult.fail("预览数据对象失败，请检查数据源连接或筛选条件");
            }
        }
    }

    private final class ObjectRegisterTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "object.register";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "从指定数据源读取物理表或视图元数据，并将其登记为平台数据对象";
        }

        @Override
        public String inputSchemaJson() {
            return REGISTER_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_OBJECT_REGISTER, PERMISSION_SOURCE_READ, PERMISSION_SOURCE_TEST);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long directoryId = optionalLong(args, "directoryId");
            Long sourceId = optionalLong(args, "sourceId");
            String table = optionalText(args, "table");
            String name = optionalText(args, "name");
            if (directoryId == null || directoryId <= 0 || sourceId == null || sourceId <= 0
                    || table == null || name == null) {
                return ToolResult.fail("缺少必填参数：directoryId、sourceId、table、name");
            }
            String catalog = optionalText(args, "catalog");
            String schema = optionalText(args, "schema");
            String rawType = optionalText(args, "type");
            String type = rawType == null ? "TABLE" : rawType.toUpperCase(Locale.ROOT);
            if (!Set.of("TABLE", "VIEW").contains(type)) {
                return ToolResult.fail("type 参数仅支持 TABLE 或 VIEW");
            }
            String description = optionalText(args, "description");
            ObjectStore.Identity identity = new ObjectStore.Identity(sourceId, catalog, schema, table, type);
            try {
                List<ObjectStore.Field> fields = objectMetadata.fields(identity);
                long id = objectStore.register(directoryId, identity, name, description, fields);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("directoryId", directoryId);
                data.put("sourceId", sourceId);
                data.put("table", table);
                data.put("type", type);
                data.put("name", name);
                data.put("fieldCount", fields.size());
                return ToolResult.okWithUi("已登记数据对象 " + name + " (" + table + ", " + fields.size() + " 个字段)", data, REFRESH_OBJECTS);
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (Exception ex) {
                return ToolResult.fail("读取或登记数据对象失败");
            }
        }
    }
}
