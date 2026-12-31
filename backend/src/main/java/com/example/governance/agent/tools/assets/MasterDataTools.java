package com.example.governance.agent.tools.assets;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.masterdata.MasterDataRecordService;
import com.example.governance.masterdata.MasterDataService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Master data query and record mutation tools delegating to {@link MasterDataRecordService}. */
@Configuration
public class MasterDataTools {

    private static final String PERMISSION_READ = "datasource.master_data.read";
    private static final String PERMISSION_CREATE = "datasource.master_data.create";
    private static final String PERMISSION_UPDATE = "datasource.master_data.update";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String QUERY_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"objectId\":{\"type\":\"integer\",\"description\":\"已登记主数据对象 ID\"},"
                    + "\"page\":{\"type\":\"integer\",\"description\":\"页码，从 1 开始，默认 1\",\"default\":1},"
                    + "\"size\":{\"type\":\"integer\",\"description\":\"每页条数，1~100，默认 20\",\"default\":20},"
                    + "\"filters\":{\"type\":\"array\",\"description\":\"可选的筛选条件数组\",\"items\":{\"type\":\"object\",\"properties\":{"
                    + "\"field\":{\"type\":\"string\"},"
                    + "\"operator\":{\"type\":\"string\",\"description\":\"EQ/NE/GT/GTE/LT/LTE/CONTAINS/STARTS_WITH/IS_NULL/NOT_NULL\"},"
                    + "\"value\":{\"description\":\"筛选值\"}"
                    + "}}}"
                    + "},"
                    + "\"required\":[\"objectId\"]}";

    private static final String CREATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"objectId\":{\"type\":\"integer\",\"description\":\"已登记主数据对象 ID\"},"
                    + "\"values\":{\"type\":\"object\",\"description\":\"新记录的字段名与取值映射\",\"additionalProperties\":true}"
                    + "},"
                    + "\"required\":[\"objectId\",\"values\"]}";

    private static final String UPDATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"objectId\":{\"type\":\"integer\",\"description\":\"已登记主数据对象 ID\"},"
                    + "\"key\":{\"type\":\"object\",\"description\":\"待修改记录的主键字段名与取值映射\",\"additionalProperties\":true},"
                    + "\"values\":{\"type\":\"object\",\"description\":\"待更新的非主键字段名与取值映射\",\"additionalProperties\":true}"
                    + "},"
                    + "\"required\":[\"objectId\",\"key\",\"values\"]}";

    private final MasterDataService masterDataService;
    private final MasterDataRecordService recordService;

    public MasterDataTools(MasterDataService masterDataService, MasterDataRecordService recordService) {
        this.masterDataService = masterDataService;
        this.recordService = recordService;
    }

    @Bean
    public PlatformAgentTool masterdataQueryTool() {
        return new MasterDataQueryTool();
    }

    @Bean
    public PlatformAgentTool masterdataCreateTool() {
        return new MasterDataCreateTool();
    }

    @Bean
    public PlatformAgentTool masterdataUpdateTool() {
        return new MasterDataUpdateTool();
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return MAPPER.convertValue(node, Map.class);
    }

    private static List<Map<String, Object>> refreshAction(long objectId) {
        return List.of(Map.of("type", "refresh", "target", "master_data", "id", objectId));
    }

    private final class MasterDataQueryTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "masterdata.query";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "分页查询指定主数据对象的记录，支持按字段条件筛选";
        }

        @Override
        public String inputSchemaJson() {
            return QUERY_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_READ);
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
            List<MasterDataRecordService.Filter> filters = new ArrayList<>();
            if (args.hasNonNull("filters") && args.get("filters").isArray()) {
                for (JsonNode f : args.get("filters")) {
                    if (f != null && f.isObject()) {
                        String field = f.hasNonNull("field") ? f.get("field").asText().trim() : null;
                        String operator = f.hasNonNull("operator") ? f.get("operator").asText().trim() : null;
                        Object value = f.has("value") && !f.get("value").isNull()
                                ? MAPPER.convertValue(f.get("value"), Object.class)
                                : null;
                        filters.add(new MasterDataRecordService.Filter(field, operator, value));
                    }
                }
            }
            try {
                MasterDataRecordService.Page result = recordService.query(
                        objectId, new MasterDataRecordService.QueryRequest(page, size, filters));
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("objectId", objectId);
                data.put("rows", result.rows());
                data.put("total", result.total());
                data.put("page", result.page());
                data.put("size", result.size());
                return ToolResult.ok("共查询到 " + result.total() + " 条主数据记录（当前返回 " + result.rows().size() + " 条）", data);
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (GeneralSecurityException ex) {
                return ToolResult.fail("访问数据源凭据失败");
            }
        }
    }

    private final class MasterDataCreateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "masterdata.create";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "在指定主数据对象中新增一条记录，并校验表结构与必填字段";
        }

        @Override
        public String inputSchemaJson() {
            return CREATE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_CREATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long objectId = optionalLong(args, "objectId");
            Map<String, Object> values = toMap(args == null ? null : args.get("values"));
            if (objectId == null || objectId <= 0 || values == null || values.isEmpty()) {
                return ToolResult.fail("缺少必填参数：objectId、values");
            }
            try {
                MasterDataRecordService.Mutation mutation = recordService.create(
                        objectId, new MasterDataRecordService.RecordInput(null, values));
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("objectId", objectId);
                data.put("affected", mutation.affected());
                data.put("key", mutation.key());
                data.put("after", mutation.after());
                return ToolResult.okWithUi("已在主数据对象 " + objectId + " 中新增记录", data, refreshAction(objectId));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (GeneralSecurityException ex) {
                return ToolResult.fail("访问数据源凭据失败");
            }
        }
    }

    private final class MasterDataUpdateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "masterdata.update";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "按主键修改指定主数据对象中的单条记录";
        }

        @Override
        public String inputSchemaJson() {
            return UPDATE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_UPDATE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.WRITE;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long objectId = optionalLong(args, "objectId");
            Map<String, Object> key = toMap(args == null ? null : args.get("key"));
            Map<String, Object> values = toMap(args == null ? null : args.get("values"));
            if (objectId == null || objectId <= 0 || key == null || key.isEmpty() || values == null || values.isEmpty()) {
                return ToolResult.fail("缺少必填参数：objectId、key、values");
            }
            try {
                MasterDataRecordService.Mutation mutation = recordService.update(
                        objectId, new MasterDataRecordService.RecordInput(key, values));
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("objectId", objectId);
                data.put("affected", mutation.affected());
                data.put("key", mutation.key());
                data.put("before", mutation.before());
                data.put("after", mutation.after());
                return ToolResult.okWithUi("已更新主数据对象 " + objectId + " 中的记录", data, refreshAction(objectId));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (GeneralSecurityException ex) {
                return ToolResult.fail("访问数据源凭据失败");
            }
        }
    }
}
