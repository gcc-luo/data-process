package com.example.governance.agent.tools.bi;

import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiSqlGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** BI dataset query and creation tools. */
@Configuration
public class BiDatasetTools {

    private static final String DOMAIN = "bi";
    private static final String PERM_READ = "bi.dataset.read";
    private static final String PERM_CREATE = "bi.dataset.create";

    private static final String LIST_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"keyword\":{\"type\":\"string\",\"description\":\"可选的关键字，按数据集或目录名称筛选\"},"
                    + "\"includeFolders\":{\"type\":\"boolean\",\"description\":\"是否包含目录节点，默认 false\",\"default\":false}"
                    + "}}";

    private static final String GET_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"数据集 ID\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String CREATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"name\":{\"type\":\"string\",\"description\":\"数据集名称（1-160字）\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"可选描述（不超过1000字）\"},"
                    + "\"parentId\":{\"type\":\"integer\",\"description\":\"可选的目标目录 ID\"},"
                    + "\"sourceId\":{\"type\":\"integer\",\"description\":\"单表/SQL 快捷模式的数据源 ID\"},"
                    + "\"tableName\":{\"type\":\"string\",\"description\":\"单表模式物理表名\"},"
                    + "\"sqlText\":{\"type\":\"string\",\"description\":\"SQL 模式查询语句\"},"
                    + "\"catalogName\":{\"type\":\"string\",\"description\":\"可选 catalog 名称\"},"
                    + "\"schemaName\":{\"type\":\"string\",\"description\":\"可选 schema 名称\"},"
                    + "\"union\":{\"type\":\"object\",\"description\":\"完整关联节点定义（与快捷模式二选一）\"},"
                    + "\"sqlParams\":{\"type\":\"array\",\"description\":\"可选 SQL 参数定义列表\",\"items\":{\"type\":\"object\"}},"
                    + "\"fields\":{\"type\":\"array\",\"description\":\"字段定义列表（至少 1 个）\",\"items\":{\"type\":\"object\",\"properties\":{"
                    + "\"tableNodeKey\":{\"type\":\"string\"},"
                    + "\"originName\":{\"type\":\"string\"},"
                    + "\"displayName\":{\"type\":\"string\"},"
                    + "\"dataType\":{\"type\":\"string\",\"description\":\"TEXT/NUMBER/TIME/BOOLEAN\"},"
                    + "\"fieldGroup\":{\"type\":\"string\",\"description\":\"DIMENSION/MEASURE\"},"
                    + "\"isCalculated\":{\"type\":\"boolean\"},"
                    + "\"expression\":{\"type\":\"string\"},"
                    + "\"checked\":{\"type\":\"boolean\"}"
                    + "}}}"
                    + "},"
                    + "\"required\":[\"name\",\"fields\"]}";

    private final BiDatasetGroupStore groupStore;
    private final BiDatasetStore datasetStore;
    private final DataSourceStore dataSourceStore;
    private final ObjectMapper objectMapper;

    public BiDatasetTools(
            BiDatasetGroupStore groupStore,
            BiDatasetStore datasetStore,
            DataSourceStore dataSourceStore,
            ObjectMapper objectMapper) {
        this.groupStore = groupStore;
        this.datasetStore = datasetStore;
        this.dataSourceStore = dataSourceStore;
        this.objectMapper = objectMapper;
    }

    @Bean
    public PlatformAgentTool biDatasetListTool() {
        return new BiDatasetListTool();
    }

    @Bean
    public PlatformAgentTool biDatasetGetTool() {
        return new BiDatasetGetTool();
    }

    @Bean
    public PlatformAgentTool biDatasetCreateTool() {
        return new BiDatasetCreateTool();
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

    private static boolean isInvalidLongField(JsonNode args, String field) {
        return args != null && args.hasNonNull(field) && parsePositiveLong(args, field) == null;
    }

    private static String optionalText(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field) || !args.get(field).isTextual()) {
            return null;
        }
        String value = args.get(field).asText().trim();
        return value.isEmpty() ? null : value;
    }

    private static Map<String, String> buildCalcRefMap(List<DatasetField> fields) {
        Map<String, String> refs = new HashMap<>();
        if (fields == null) {
            return refs;
        }
        for (DatasetField f : fields) {
            if (f != null && !f.isCalculated() && f.originName() != null && !f.originName().isBlank()) {
                String origin = f.originName().trim();
                String qualified = calcSqlRef(f.tableNodeKey(), origin);
                if (f.tableNodeKey() != null && !f.tableNodeKey().isBlank()) {
                    refs.putIfAbsent(f.tableNodeKey().trim() + "." + origin, qualified);
                }
                refs.putIfAbsent(origin, qualified);
            }
        }
        for (DatasetField f : fields) {
            if (f != null && !f.isCalculated() && f.displayName() != null && !f.displayName().isBlank()) {
                String origin = (f.originName() != null && !f.originName().isBlank())
                        ? f.originName().trim()
                        : f.displayName().trim();
                refs.putIfAbsent(f.displayName().trim(), calcSqlRef(f.tableNodeKey(), origin));
            }
        }
        return refs;
    }

    private static String calcSqlRef(String tableNodeKey, String origin) {
        String quoted = BiDialect.CALCITE.quote(origin);
        return (tableNodeKey != null && !tableNodeKey.isBlank()) ? "t." + quoted : quoted;
    }

    private final class BiDatasetListTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dataset.list";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查询 BI 数据集列表，可按关键字过滤并选择是否包含目录节点";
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
                if (!includeFolders && !"DATASET".equals(node.nodeType())) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("groupId", node.id());
                item.put("parentId", node.parentId());
                item.put("id", node.datasetId());
                item.put("name", node.name());
                item.put("nodeType", node.nodeType());
                item.put("mode", node.mode());
                item.put("updatedAt", node.updatedAt() == null ? null : node.updatedAt().toString());
                items.add(item);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("items", items);
            data.put("total", items.size());
            return ToolResult.ok("共查询到 " + items.size() + " 条数据集记录", data);
        }
    }

    private final class BiDatasetGetTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dataset.get";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "查看指定 BI 数据集的详情，包括关联结构、SQL 参数与维度/指标字段元数据";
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
            Optional<DatasetDetail> found = datasetStore.find(id);
            if (found.isEmpty()) {
                return ToolResult.fail("数据集不存在: " + id);
            }
            return ToolResult.ok("已读取数据集: " + found.get().name(), found.get());
        }
    }

    private final class BiDatasetCreateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "bi.dataset.create";
        }

        @Override
        public String domain() {
            return DOMAIN;
        }

        @Override
        public String description() {
            return "创建新的 BI 数据集（支持传入完整 union 结构，或单表/SQL 快捷参数；SQL 节点与计算字段经安全护栏 fail-fast 校验）";
        }

        @Override
        public String inputSchemaJson() {
            return CREATE_SCHEMA;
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
                return ToolResult.fail("缺少有效的数据集名称 name");
            }
            if (isInvalidLongField(args, "parentId")) {
                return ToolResult.fail("parentId 必须为正整数");
            }
            Long parentId = parsePositiveLong(args, "parentId");
            String description = optionalText(args, "description");
            if (description == null) {
                description = "";
            }

            List<SqlParam> sqlParams = new ArrayList<>();
            if (args.hasNonNull("sqlParams")) {
                JsonNode paramsNode = args.get("sqlParams");
                if (!paramsNode.isArray()) {
                    return ToolResult.fail("sqlParams 必须为数组");
                }
                for (JsonNode pn : paramsNode) {
                    try {
                        sqlParams.add(objectMapper.treeToValue(pn, SqlParam.class));
                    } catch (JsonProcessingException ex) {
                        return ToolResult.fail("解析 sqlParams 失败: " + ex.getMessage());
                    }
                }
            }

            UnionNode union;
            try {
                union = resolveUnion(args);
            } catch (IllegalArgumentException | JsonProcessingException ex) {
                return ToolResult.fail("解析数据集关联配置失败: " + ex.getMessage());
            }

            // Validate referenced data sources exist and fail-fast guard every SQL node
            List<UnionNode> flattened;
            try {
                flattened = BiDatasetModels.flattenNodes(union);
            } catch (IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            }
            for (UnionNode node : flattened) {
                if (node.sourceId() == null || node.sourceId() < 1) {
                    return ToolResult.fail("数据节点缺少有效的 sourceId");
                }
                Optional<DataSourceDefinition> dsOpt = dataSourceStore.find(node.sourceId());
                if (dsOpt.isEmpty()) {
                    return ToolResult.fail("数据源不存在: " + node.sourceId());
                }
                if ("SQL".equalsIgnoreCase(node.tableType())) {
                    BiDialect dialect = BiDialect.fromSourceType(dsOpt.get().type());
                    try {
                        BiSqlGuard.validateAndBindSql(node.sqlText(), dialect, sqlParams, Map.of());
                    } catch (IllegalArgumentException ex) {
                        return ToolResult.fail("SQL 节点安全校验未通过: " + ex.getMessage());
                    }
                }
            }

            JsonNode fieldsNode = args.get("fields");
            if (fieldsNode == null || !fieldsNode.isArray() || fieldsNode.isEmpty()) {
                return ToolResult.fail("fields 必须为非空数组");
            }
            String defaultNodeKey = union.nodeKey();
            List<DatasetField> fields = new ArrayList<>();
            for (int i = 0; i < fieldsNode.size(); i++) {
                JsonNode fn = fieldsNode.get(i);
                if (fn == null || !fn.isObject()) {
                    return ToolResult.fail("fields 第 " + (i + 1) + " 项必须为对象");
                }
                boolean isCalc = fn.hasNonNull("isCalculated") && fn.get("isCalculated").isBoolean()
                        && fn.get("isCalculated").asBoolean();
                String tableNodeKey = optionalText(fn, "tableNodeKey");
                if (!isCalc && tableNodeKey == null) {
                    tableNodeKey = defaultNodeKey;
                }
                String originName = optionalText(fn, "originName");
                String displayName = optionalText(fn, "displayName");
                if (!isCalc && originName == null) {
                    return ToolResult.fail("fields 第 " + (i + 1) + " 项缺少 originName");
                }
                String rawType = optionalText(fn, "dataType");
                String dataType = rawType == null ? "TEXT" : rawType.toUpperCase(Locale.ROOT);
                String rawGroup = optionalText(fn, "fieldGroup");
                String fieldGroup = rawGroup == null
                        ? BiDatasetModels.inferFieldGroup(dataType)
                        : rawGroup.toUpperCase(Locale.ROOT);
                String expression = optionalText(fn, "expression");
                boolean checked = !fn.hasNonNull("checked") || !fn.get("checked").isBoolean()
                        || fn.get("checked").asBoolean();
                int sortOrder = fn.hasNonNull("sortOrder") && fn.get("sortOrder").isIntegralNumber()
                        && fn.get("sortOrder").canConvertToInt()
                        ? fn.get("sortOrder").asInt()
                        : i;
                fields.add(new DatasetField(
                        null, tableNodeKey, originName,
                        displayName == null ? originName : displayName,
                        dataType, fieldGroup, isCalc, expression, checked, sortOrder));
            }

            // Fail-fast validate every calculated field expression via BiSqlGuard
            Map<String, String> calcRefs = buildCalcRefMap(fields);
            for (DatasetField field : fields) {
                if (field.isCalculated()) {
                    try {
                        BiSqlGuard.compileCalcExpression(field.expression(), calcRefs, BiDialect.CALCITE);
                    } catch (IllegalArgumentException ex) {
                        String label = field.displayName() != null ? field.displayName() : field.originName();
                        return ToolResult.fail("计算字段「" + label + "」校验未通过: " + ex.getMessage());
                    }
                }
            }

            try {
                SaveDatasetRequest req = new SaveDatasetRequest(parentId, name, description, union, sqlParams, fields);
                long id = datasetStore.create(req, ctx.userId());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("id", id);
                data.put("name", name);
                data.put("fieldCount", fields.size());
                return ToolResult.okWithUi(
                        "已创建 BI 数据集: " + name + " (ID=" + id + ")",
                        data,
                        List.of(Map.of("type", "refresh", "target", "bi-dataset", "id", id)));
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return ToolResult.fail(ex.getMessage());
            }
        }

        private UnionNode resolveUnion(JsonNode args) throws JsonProcessingException {
            if (args.hasNonNull("union")) {
                JsonNode u = args.get("union");
                if (!u.isObject()) {
                    throw new IllegalArgumentException("union 必须为 JSON 对象");
                }
                return objectMapper.treeToValue(u, UnionNode.class);
            }
            if (isInvalidLongField(args, "sourceId")) {
                throw new IllegalArgumentException("sourceId 必须为正整数");
            }
            Long sourceId = parsePositiveLong(args, "sourceId");
            if (sourceId == null) {
                throw new IllegalArgumentException("请提供 union 对象，或提供快捷模式必填参数 sourceId 与 tableName/sqlText");
            }
            String tableName = optionalText(args, "tableName");
            String sqlText = optionalText(args, "sqlText");
            if (tableName == null && sqlText == null) {
                throw new IllegalArgumentException("快捷模式必须提供 tableName 或 sqlText");
            }
            String tableType = sqlText != null ? "SQL" : "DB";
            String catalogName = optionalText(args, "catalogName");
            String schemaName = optionalText(args, "schemaName");
            return new UnionNode(
                    "t1", sourceId, tableType, catalogName, schemaName, tableName, sqlText,
                    "t1", null, List.of(), List.of());
        }
    }
}
