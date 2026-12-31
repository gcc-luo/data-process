package com.example.governance.agent.tools.assets;

import com.example.governance.agent.file.ExcelInspectionService;
import com.example.governance.agent.file.ExcelInspectionService.SheetPage;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.dictionary.DictionaryStore;
import com.example.governance.dictionary.DictionaryStore.Directory;
import com.example.governance.dictionary.DictionaryStore.Entry;
import com.example.governance.dictionary.DictionaryStore.Input;
import com.example.governance.dictionary.DictionaryStore.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Data dictionary management and Excel/CSV batch import tools. */
@Configuration
public class DictionaryTools {

    private static final String PERMISSION_READ = "datasource.dictionary.read";
    private static final String PERMISSION_CREATE = "datasource.dictionary.create";
    private static final String PERMISSION_UPDATE = "datasource.dictionary.update";
    private static final String PERMISSION_IMPORT = "datasource.dictionary.import";
    private static final String PERMISSION_DELETE = "datasource.dictionary.delete";

    private static final List<Map<String, Object>> REFRESH_DICTIONARY =
            List.of(Map.of("type", "refresh", "target", "dictionary"));

    private static final int READ_CHUNK_SIZE = 500;
    private static final int MAX_PREVIEW_ROWS = 200;

    private static final String LIST_DIRS_SCHEMA =
            "{\"type\":\"object\",\"properties\":{}}";

    private static final String SEARCH_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"directoryId\":{\"type\":\"integer\",\"description\":\"可选的目录 ID（含子目录）\"},"
                    + "\"search\":{\"type\":\"string\",\"description\":\"按字典标识、字典名或含义模糊搜索\"},"
                    + "\"page\":{\"type\":\"integer\",\"description\":\"页码，从 1 开始，默认 1\",\"default\":1},"
                    + "\"size\":{\"type\":\"integer\",\"description\":\"每页条数，1~100，默认 20\",\"default\":20}"
                    + "}}";

    private static final String CREATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"directoryId\":{\"type\":\"integer\",\"description\":\"目录 ID（与 directoryPath 二选一）\"},"
                    + "\"directoryPath\":{\"type\":\"string\",\"description\":\"目录全路径，如 基础数据/用户信息\"},"
                    + "\"code\":{\"type\":\"string\",\"description\":\"全局唯一字典标识，字母或下划线开头\"},"
                    + "\"name\":{\"type\":\"string\",\"description\":\"字典中文名\"},"
                    + "\"meaning\":{\"type\":\"string\",\"description\":\"字典含义\"},"
                    + "\"dataType\":{\"type\":\"string\",\"description\":\"数据类型：varchar/char/integer/bigint/decimal/double/date/datetime/boolean\"},"
                    + "\"length\":{\"type\":\"integer\",\"description\":\"可选字段长度（正整数）\"},"
                    + "\"precision\":{\"type\":\"integer\",\"description\":\"可选字段精度（仅 decimal/double）\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"可选补充描述\"}"
                    + "},"
                    + "\"required\":[\"code\",\"name\",\"meaning\",\"dataType\"]}";

    private static final String UPDATE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"待修改的字典 ID\"},"
                    + "\"directoryId\":{\"type\":\"integer\",\"description\":\"可选的新目录 ID\"},"
                    + "\"directoryPath\":{\"type\":\"string\",\"description\":\"可选的新目录路径\"},"
                    + "\"code\":{\"type\":\"string\",\"description\":\"字典标识（不允许修改，省略时自动保留原值）\"},"
                    + "\"name\":{\"type\":\"string\",\"description\":\"新的字典中文名\"},"
                    + "\"meaning\":{\"type\":\"string\",\"description\":\"新的字典含义\"},"
                    + "\"dataType\":{\"type\":\"string\",\"description\":\"新的数据类型\"},"
                    + "\"length\":{\"type\":\"integer\",\"description\":\"新的字段长度\"},"
                    + "\"precision\":{\"type\":\"integer\",\"description\":\"新的字段精度\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"新的描述\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String BATCH_IMPORT_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"items\":{\"type\":\"array\",\"description\":\"直接传入的字典条目数组\",\"items\":{\"type\":\"object\",\"properties\":{"
                    + "\"directoryId\":{\"type\":\"integer\"},"
                    + "\"directoryPath\":{\"type\":\"string\"},"
                    + "\"code\":{\"type\":\"string\"},"
                    + "\"name\":{\"type\":\"string\"},"
                    + "\"meaning\":{\"type\":\"string\"},"
                    + "\"dataType\":{\"type\":\"string\"},"
                    + "\"length\":{\"type\":\"integer\"},"
                    + "\"precision\":{\"type\":\"integer\"},"
                    + "\"description\":{\"type\":\"string\"}"
                    + "}}},"
                    + "\"attachmentId\":{\"type\":\"integer\",\"description\":\"已上传 Excel/CSV 附件 ID（与 items 二选一）\"},"
                    + "\"sheetName\":{\"type\":\"string\",\"description\":\"可选的工作表名，默认第一个工作表\"},"
                    + "\"columnMapping\":{\"type\":\"object\",\"description\":\"字段到 Excel 列名的映射，例如 {\\\"code\\\":\\\"编码\\\",\\\"name\\\":\\\"名称\\\"}\",\"additionalProperties\":{\"type\":\"string\"}},"
                    + "\"defaultDirectoryId\":{\"type\":\"integer\",\"description\":\"当行内未指定目录时使用的默认目录 ID\"},"
                    + "\"defaultDirectoryPath\":{\"type\":\"string\",\"description\":\"当行内未指定目录时使用的默认目录路径\"},"
                    + "\"defaultDataType\":{\"type\":\"string\",\"description\":\"当行内未指定类型时使用的默认类型\"}"
                    + "}}";

    private static final String DELETE_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"id\":{\"type\":\"integer\",\"description\":\"单个待删除字典 ID\"},"
                    + "\"ids\":{\"type\":\"array\",\"description\":\"多个待删除字典 ID 列表\",\"items\":{\"type\":\"integer\"}},"
                    + "\"code\":{\"type\":\"string\",\"description\":\"按字典标识删除（单条）\"},"
                    + "\"codes\":{\"type\":\"array\",\"description\":\"按字典标识批量删除\",\"items\":{\"type\":\"string\"}}"
                    + "}}";

    private final DictionaryStore dictionaryStore;
    private final AgentAttachmentStore attachmentStore;
    private final ExcelInspectionService inspectionService;
    private final ObjectMapper objectMapper;
    private final Path uploadBaseDir;

    public DictionaryTools(
            DictionaryStore dictionaryStore,
            AgentAttachmentStore attachmentStore,
            ExcelInspectionService inspectionService,
            ObjectMapper objectMapper,
            @Value("${governance.agent.upload-dir:./data/agent-uploads}") String uploadDir) {
        this.dictionaryStore = dictionaryStore;
        this.attachmentStore = attachmentStore;
        this.inspectionService = inspectionService;
        this.objectMapper = objectMapper;
        this.uploadBaseDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    @Bean
    public PlatformAgentTool dictListDirsTool() {
        return new DictListDirsTool();
    }

    @Bean
    public PlatformAgentTool dictSearchTool() {
        return new DictSearchTool();
    }

    @Bean
    public PlatformAgentTool dictCreateTool() {
        return new DictCreateTool();
    }

    @Bean
    public PlatformAgentTool dictUpdateTool() {
        return new DictUpdateTool();
    }

    @Bean
    public PlatformAgentTool dictBatchImportTool() {
        return new DictBatchImportTool();
    }

    @Bean
    public PlatformAgentTool dictDeleteTool() {
        return new DictDeleteTool();
    }

    private record CandidateRow(
            int rowNumber,
            Long directoryId,
            String directoryPath,
            String code,
            String name,
            String meaning,
            String dataType,
            String rawLength,
            String rawPrecision,
            String description
    ) {}

    private record DeleteSelection(List<Entry> targets, List<String> missing) {}

    private Map<Long, String> buildDirectoryPaths(List<Directory> dirs) {
        Map<Long, Directory> byId = new HashMap<>();
        for (Directory d : dirs) {
            byId.put(d.id(), d);
        }
        Map<Long, String> paths = new LinkedHashMap<>();
        for (Directory d : dirs) {
            paths.put(d.id(), computePath(d, byId));
        }
        return paths;
    }

    private String computePath(Directory dir, Map<Long, Directory> byId) {
        List<String> parts = new ArrayList<>();
        Directory cursor = dir;
        Set<Long> visited = new HashSet<>();
        while (cursor != null && visited.add(cursor.id())) {
            parts.add(0, cursor.name());
            cursor = cursor.parentId() == null ? null : byId.get(cursor.parentId());
        }
        return String.join("/", parts);
    }

    private Long resolveDirectoryId(Long explicitId, String path, Long defaultId, String defaultPath,
                                    List<Directory> dirs, Map<String, Long> pathToId) {
        if (explicitId != null) {
            return explicitId;
        }
        if (path != null && !path.isBlank()) {
            String trimmed = path.trim();
            Long mapped = pathToId.get(trimmed);
            if (mapped != null) {
                return mapped;
            }
            return dictionaryStore.directoryByPath(trimmed);
        }
        if (defaultId != null) {
            return defaultId;
        }
        if (defaultPath != null && !defaultPath.isBlank()) {
            String trimmed = defaultPath.trim();
            Long mapped = pathToId.get(trimmed);
            if (mapped != null) {
                return mapped;
            }
            return dictionaryStore.directoryByPath(trimmed);
        }
        throw new IllegalArgumentException("缺少目录 ID 或目录路径");
    }

    private Map<String, Long> buildPathToIdMap(List<Directory> dirs) {
        Map<Long, String> idToPath = buildDirectoryPaths(dirs);
        Map<String, Long> pathToId = new HashMap<>();
        for (Map.Entry<Long, String> entry : idToPath.entrySet()) {
            pathToId.put(entry.getValue(), entry.getKey());
        }
        return pathToId;
    }

    private List<CandidateRow> loadCandidates(JsonNode args, AgentRunContext ctx) throws IOException {
        if (args == null || !args.isObject()) {
            throw new IllegalArgumentException("参数必须为 JSON 对象");
        }
        String defaultDataType = optionalText(args, "defaultDataType");
        if (args.hasNonNull("items")) {
            JsonNode itemsNode = args.get("items");
            if (!itemsNode.isArray()) {
                throw new IllegalArgumentException("items 参数必须为数组");
            }
            if (itemsNode.isEmpty()) {
                throw new IllegalArgumentException("items 数组不能为空");
            }
            List<CandidateRow> candidates = new ArrayList<>(itemsNode.size());
            for (int i = 0; i < itemsNode.size(); i++) {
                JsonNode item = itemsNode.get(i);
                if (item == null || !item.isObject()) {
                    candidates.add(new CandidateRow(i + 1, null, null, "", "", "", "", "", "", ""));
                    continue;
                }
                Long dirId = optionalLong(item, "directoryId");
                String dirPath = optionalText(item, "directoryPath");
                String code = nonNullTrim(item.get("code"));
                String name = nonNullTrim(item.get("name"));
                String meaning = nonNullTrim(item.get("meaning"));
                String dataType = nonNullTrim(item.get("dataType"));
                if (dataType.isEmpty() && defaultDataType != null) {
                    dataType = defaultDataType;
                }
                String rawLen = nonNullTrim(item.get("length"));
                String rawPrec = nonNullTrim(item.get("precision"));
                String desc = nonNullTrim(item.get("description"));
                candidates.add(new CandidateRow(i + 1, dirId, dirPath, code, name, meaning, dataType, rawLen, rawPrec, desc));
            }
            return candidates;
        }
        if (args.hasNonNull("attachmentId")) {
            Long attachmentId = optionalLong(args, "attachmentId");
            if (attachmentId == null || attachmentId <= 0) {
                throw new IllegalArgumentException("缺少有效的 attachmentId 参数");
            }
            Optional<AgentAttachment> found = attachmentStore.findById(attachmentId, ctx.userId());
            if (found.isEmpty()) {
                throw new SecurityException("附件不存在或无权访问");
            }
            AgentAttachment attachment = found.get();
            if (attachment.expiresAt() != null && attachment.expiresAt().isBefore(Instant.now())) {
                throw new IllegalArgumentException("附件已过期");
            }
            Path safePath = inspectionService.resolveSafePath(uploadBaseDir, attachment.storagePath());
            if (!Files.isRegularFile(safePath)) {
                throw new IllegalArgumentException("附件文件不存在");
            }
            String sheetName = optionalText(args, "sheetName");
            Map<String, String> mapping = resolveColumnMapping(args.get("columnMapping"));
            List<CandidateRow> candidates = new ArrayList<>();
            int offset = 0;
            while (true) {
                SheetPage page = inspectionService.readPage(safePath, sheetName, offset, READ_CHUNK_SIZE);
                List<Map<String, Object>> rows = page.rows();
                for (int i = 0; i < rows.size(); i++) {
                    Map<String, Object> row = rows.get(i);
                    int rowNumber = offset + i + 2; // 1-based Excel row assuming header is row 1
                    String dirPath = cellText(row, mapping.get("directoryPath"));
                    Long dirId = parseOptionalLongValue(cellText(row, mapping.get("directoryId")));
                    String code = cellText(row, mapping.get("code"));
                    String name = cellText(row, mapping.get("name"));
                    String meaning = cellText(row, mapping.get("meaning"));
                    String dataType = cellText(row, mapping.get("dataType"));
                    if (dataType.isEmpty() && defaultDataType != null) {
                        dataType = defaultDataType;
                    }
                    String rawLen = cellText(row, mapping.get("length"));
                    String rawPrec = cellText(row, mapping.get("precision"));
                    String desc = cellText(row, mapping.get("description"));
                    candidates.add(new CandidateRow(rowNumber, dirId, dirPath, code, name, meaning, dataType, rawLen, rawPrec, desc));
                }
                if (!page.hasMore() || rows.isEmpty()) {
                    break;
                }
                offset += rows.size();
            }
            if (candidates.isEmpty()) {
                throw new IllegalArgumentException("附件中没有可导入的数据行");
            }
            return candidates;
        }
        throw new IllegalArgumentException("请提供 items 数组或 attachmentId 参数");
    }

    private Map<String, String> resolveColumnMapping(JsonNode mappingNode) {
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put("directoryPath", "目录路径");
        mapping.put("directoryId", "目录ID");
        mapping.put("code", "字典标识");
        mapping.put("name", "字典名");
        mapping.put("meaning", "字典含义");
        mapping.put("dataType", "类型");
        mapping.put("length", "长度");
        mapping.put("precision", "精度");
        mapping.put("description", "描述");
        if (mappingNode != null && mappingNode.isObject()) {
            mappingNode.fields().forEachRemaining(entry -> {
                if (entry.getValue() != null && entry.getValue().isTextual() && !entry.getValue().asText().isBlank()) {
                    mapping.put(entry.getKey(), entry.getValue().asText().trim());
                }
            });
        }
        return mapping;
    }

    private static String cellText(Map<String, Object> row, String header) {
        if (row == null || header == null || header.isBlank()) {
            return "";
        }
        Object val = row.get(header);
        return val == null ? "" : val.toString().trim();
    }

    private static Long parseOptionalLongValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer parseOptionalIntValue(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + "必须为整数: " + raw);
        }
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

    private static String nonNullTrim(JsonNode node) {
        if (node == null || node.isNull()) {
            return "";
        }
        return node.asText("").trim();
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

    private static Integer optionalInt(JsonNode args, String field) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            return null;
        }
        return node.asInt();
    }

    private static Integer parseIntWithDefault(JsonNode args, String field, int defaultValue) {
        Integer parsed = optionalInt(args, field);
        return parsed == null ? defaultValue : parsed;
    }

    private DeleteSelection resolveDeleteTargets(JsonNode args) {
        Set<Long> targetIds = new LinkedHashSet<>();
        Set<String> targetCodes = new LinkedHashSet<>();
        if (args != null && args.isObject()) {
            Long singleId = optionalLong(args, "id");
            if (singleId != null) {
                targetIds.add(singleId);
            }
            if (args.hasNonNull("ids") && args.get("ids").isArray()) {
                for (JsonNode n : args.get("ids")) {
                    if (n.isIntegralNumber() && n.canConvertToLong()) {
                        targetIds.add(n.asLong());
                    }
                }
            }
            String singleCode = optionalText(args, "code");
            if (singleCode != null) {
                targetCodes.add(singleCode);
            }
            if (args.hasNonNull("codes") && args.get("codes").isArray()) {
                for (JsonNode n : args.get("codes")) {
                    if (n.isTextual() && !n.asText().isBlank()) {
                        targetCodes.add(n.asText().trim());
                    }
                }
            }
        }
        if (targetIds.isEmpty() && targetCodes.isEmpty()) {
            return new DeleteSelection(List.of(), List.of("未指定待删除的字典 ID 或字典标识"));
        }
        List<Entry> all = dictionaryStore.entries();
        Map<Long, Entry> byId = new HashMap<>();
        Map<String, Entry> byCode = new HashMap<>();
        for (Entry e : all) {
            byId.put(e.id(), e);
            byCode.put(e.code(), e);
        }
        List<Entry> targets = new ArrayList<>();
        Set<Long> addedIds = new LinkedHashSet<>();
        List<String> missing = new ArrayList<>();
        for (Long id : targetIds) {
            Entry e = byId.get(id);
            if (e == null) {
                missing.add("ID=" + id);
            } else if (addedIds.add(e.id())) {
                targets.add(e);
            }
        }
        for (String code : targetCodes) {
            Entry e = byCode.get(code);
            if (e == null) {
                missing.add("code=" + code);
            } else if (addedIds.add(e.id())) {
                targets.add(e);
            }
        }
        return new DeleteSelection(targets, missing);
    }

    private final class DictListDirsTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "dict.list_dirs";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "查询数据字典目录树列表，包含每个目录的 ID、父目录 ID、名称和完整路径";
        }

        @Override
        public String inputSchemaJson() {
            return LIST_DIRS_SCHEMA;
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
            List<Directory> dirs = dictionaryStore.directories();
            Map<Long, String> paths = buildDirectoryPaths(dirs);
            List<Map<String, Object>> items = new ArrayList<>(dirs.size());
            for (Directory d : dirs) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", d.id());
                item.put("parentId", d.parentId());
                item.put("name", d.name());
                item.put("path", paths.get(d.id()));
                item.put("sortOrder", d.sortOrder());
                items.add(item);
            }
            return ToolResult.ok("共查询到 " + items.size() + " 个字典目录", Map.of("items", items, "total", items.size()));
        }
    }

    private final class DictSearchTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "dict.search";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "分页搜索数据字典条目，可按目录或关键字（标识/名称/含义）筛选";
        }

        @Override
        public String inputSchemaJson() {
            return SEARCH_SCHEMA;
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
            Long directoryId = optionalLong(args, "directoryId");
            String search = optionalText(args, "search");
            int page = parseIntWithDefault(args, "page", 1);
            int size = Math.min(Math.max(parseIntWithDefault(args, "size", 20), 1), 100);
            if (page < 1) {
                return ToolResult.fail("page 必须大于 0");
            }
            Page result = dictionaryStore.page(directoryId, search, page, size);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("rows", result.rows());
            data.put("total", result.total());
            data.put("page", page);
            data.put("size", size);
            return ToolResult.ok("共查询到 " + result.total() + " 条数据字典（当前返回 " + result.rows().size() + " 条）", data);
        }
    }

    private final class DictCreateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "dict.create";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "新增单条数据字典条目并刷新前端字典视图";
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
            List<Directory> dirs = dictionaryStore.directories();
            Map<String, Long> pathToId = buildPathToIdMap(dirs);
            Long directoryId = resolveDirectoryId(
                    optionalLong(args, "directoryId"),
                    optionalText(args, "directoryPath"),
                    null, null, dirs, pathToId);
            String code = optionalText(args, "code");
            String name = optionalText(args, "name");
            String meaning = optionalText(args, "meaning");
            String dataType = optionalText(args, "dataType");
            Integer length = optionalInt(args, "length");
            Integer precision = optionalInt(args, "precision");
            String description = optionalText(args, "description");
            if (code == null || name == null || meaning == null || dataType == null) {
                return ToolResult.fail("缺少必填参数：code、name、meaning、dataType");
            }
            Input input = new Input(directoryId, code, name, meaning, dataType, length, precision, description);
            long id = dictionaryStore.create(input);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("directoryId", directoryId);
            data.put("code", code);
            data.put("name", name);
            data.put("meaning", meaning);
            data.put("dataType", dataType.toLowerCase(Locale.ROOT));
            data.put("length", length);
            data.put("precision", precision);
            return ToolResult.okWithUi("已新增数据字典 " + name + " (" + code + ")", data, REFRESH_DICTIONARY);
        }
    }

    private final class DictUpdateTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "dict.update";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "修改已有数据字典条目（字典标识不可修改）并刷新前端字典视图";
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
            Long id = optionalLong(args, "id");
            if (id == null || id <= 0) {
                return ToolResult.fail("缺少有效的 id 参数");
            }
            Optional<Entry> existingOpt = dictionaryStore.entries().stream()
                    .filter(e -> e.id() == id)
                    .findFirst();
            if (existingOpt.isEmpty()) {
                return ToolResult.fail("字典不存在: " + id);
            }
            Entry existing = existingOpt.get();
            List<Directory> dirs = dictionaryStore.directories();
            Map<String, Long> pathToId = buildPathToIdMap(dirs);
            Long directoryId = (args.hasNonNull("directoryId") || args.hasNonNull("directoryPath"))
                    ? resolveDirectoryId(optionalLong(args, "directoryId"), optionalText(args, "directoryPath"),
                    existing.directoryId(), null, dirs, pathToId)
                    : existing.directoryId();
            String code = args.hasNonNull("code") ? optionalText(args, "code") : existing.code();
            String name = args.hasNonNull("name") ? optionalText(args, "name") : existing.name();
            String meaning = args.hasNonNull("meaning") ? optionalText(args, "meaning") : existing.meaning();
            String dataType = args.hasNonNull("dataType") ? optionalText(args, "dataType") : existing.dataType();
            Integer length = args.has("length") ? optionalInt(args, "length") : existing.length();
            Integer precision = args.has("precision") ? optionalInt(args, "precision") : existing.precision();
            String description = args.has("description") ? nonNullTrim(args.get("description")) : existing.description();
            Input merged = new Input(directoryId, code, name, meaning, dataType, length, precision, description);
            dictionaryStore.update(id, merged);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", id);
            data.put("directoryId", directoryId);
            data.put("code", code);
            data.put("name", name);
            data.put("meaning", meaning);
            data.put("dataType", dataType);
            data.put("length", length);
            data.put("precision", precision);
            data.put("description", description);
            return ToolResult.okWithUi("已更新数据字典 " + name + " (" + code + ")", data, REFRESH_DICTIONARY);
        }
    }

    private final class DictBatchImportTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "dict.batch_import";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "批量导入数据字典（支持直接传入 items 数组，或从用户已上传的 Excel/CSV 附件映射读取）；自动跳过已存在标识并刷新前端字典视图";
        }

        @Override
        public String inputSchemaJson() {
            return BATCH_IMPORT_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_IMPORT);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.HIGH_RISK;
        }

        @Override
        public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
            List<String> columns = List.of("行号", "字典标识", "字典名", "字典含义", "类型", "长度", "精度", "目录", "状态");
            List<CandidateRow> candidates;
            try {
                candidates = loadCandidates(args, ctx);
            } catch (Exception ex) {
                return new ToolPreview(
                        "批量导入数据字典预览",
                        "无法解析导入内容：" + ex.getMessage(),
                        columns,
                        List.of(),
                        List.of(ex.getMessage() == null ? "解析失败" : ex.getMessage()));
            }

            List<Directory> dirs = dictionaryStore.directories();
            Map<Long, String> idToPath = buildDirectoryPaths(dirs);
            Map<String, Long> pathToId = buildPathToIdMap(dirs);
            Long defaultDirId = optionalLong(args, "defaultDirectoryId");
            String defaultDirPath = optionalText(args, "defaultDirectoryPath");

            Set<String> existingCodes = new HashSet<>();
            for (Entry e : dictionaryStore.entries()) {
                existingCodes.add(e.code());
            }
            Set<String> seenInBatch = new HashSet<>();

            int toCreate = 0;
            int skipExisting = 0;
            int skipDuplicate = 0;
            int skipInvalid = 0;
            List<Map<String, Object>> previewRows = new ArrayList<>();
            List<String> warnings = new ArrayList<>();

            for (CandidateRow c : candidates) {
                String status;
                String dirLabel = c.directoryPath() != null && !c.directoryPath().isBlank()
                        ? c.directoryPath()
                        : c.directoryId() != null
                        ? idToPath.getOrDefault(c.directoryId(), "ID:" + c.directoryId())
                        : defaultDirPath != null && !defaultDirPath.isBlank()
                        ? defaultDirPath
                        : defaultDirId != null ? idToPath.getOrDefault(defaultDirId, "ID:" + defaultDirId) : "";

                if (!c.code().isEmpty() && existingCodes.contains(c.code())) {
                    status = "已存在跳过";
                    skipExisting++;
                    warnings.add("第 " + c.rowNumber() + " 行字典标识 \"" + c.code() + "\" 已存在，将跳过");
                } else if (!c.code().isEmpty() && !seenInBatch.add(c.code())) {
                    status = "批次内重复跳过";
                    skipDuplicate++;
                    warnings.add("第 " + c.rowNumber() + " 行字典标识 \"" + c.code() + "\" 在本批次内重复，将跳过");
                } else {
                    try {
                        Long dirId = resolveDirectoryId(c.directoryId(), c.directoryPath(), defaultDirId, defaultDirPath, dirs, pathToId);
                        Integer len = parseOptionalIntValue(c.rawLength(), "长度");
                        Integer prec = parseOptionalIntValue(c.rawPrecision(), "精度");
                        Input input = new Input(dirId, c.code(), c.name(), c.meaning(), c.dataType(), len, prec, c.description());
                        dictionaryStore.validate(input);
                        status = "待新增";
                        toCreate++;
                        dirLabel = idToPath.getOrDefault(dirId, dirLabel);
                    } catch (IllegalArgumentException ex) {
                        status = "校验失败跳过";
                        skipInvalid++;
                        warnings.add("第 " + c.rowNumber() + " 行校验失败：" + ex.getMessage());
                    }
                }

                if (previewRows.size() < MAX_PREVIEW_ROWS) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("行号", c.rowNumber());
                    row.put("字典标识", c.code());
                    row.put("字典名", c.name());
                    row.put("字典含义", c.meaning());
                    row.put("类型", c.dataType());
                    row.put("长度", c.rawLength());
                    row.put("精度", c.rawPrecision());
                    row.put("目录", dirLabel);
                    row.put("状态", status);
                    previewRows.add(row);
                }
            }

            if (candidates.size() > MAX_PREVIEW_ROWS) {
                warnings.add("总计 " + candidates.size() + " 行，预览仅展示前 " + MAX_PREVIEW_ROWS + " 行");
            }
            String summary = "共 " + candidates.size() + " 条：待新增 " + toCreate
                    + " 条，已存在跳过 " + skipExisting + " 条，批次内重复跳过 " + skipDuplicate
                    + " 条，校验失败跳过 " + skipInvalid + " 条";
            return new ToolPreview("批量导入数据字典预览", summary, columns, previewRows, warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            List<CandidateRow> candidates;
            try {
                candidates = loadCandidates(args, ctx);
            } catch (SecurityException | IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (IOException ex) {
                return ToolResult.fail("读取导入文件失败: " + ex.getMessage());
            }

            List<Directory> dirs = dictionaryStore.directories();
            Map<String, Long> pathToId = buildPathToIdMap(dirs);
            Long defaultDirId = optionalLong(args, "defaultDirectoryId");
            String defaultDirPath = optionalText(args, "defaultDirectoryPath");

            Set<String> existingCodes = new HashSet<>();
            for (Entry e : dictionaryStore.entries()) {
                existingCodes.add(e.code());
            }
            Set<String> seenInBatch = new HashSet<>();

            List<Map<String, Object>> created = new ArrayList<>();
            List<Map<String, Object>> skipped = new ArrayList<>();
            List<Map<String, Object>> failed = new ArrayList<>();

            for (CandidateRow c : candidates) {
                if (!c.code().isEmpty() && existingCodes.contains(c.code())) {
                    skipped.add(Map.of("row", c.rowNumber(), "code", c.code(), "reason", "已存在跳过"));
                    continue;
                }
                if (!c.code().isEmpty() && !seenInBatch.add(c.code())) {
                    skipped.add(Map.of("row", c.rowNumber(), "code", c.code(), "reason", "批次内重复跳过"));
                    continue;
                }
                try {
                    Long dirId = resolveDirectoryId(c.directoryId(), c.directoryPath(), defaultDirId, defaultDirPath, dirs, pathToId);
                    Integer len = parseOptionalIntValue(c.rawLength(), "长度");
                    Integer prec = parseOptionalIntValue(c.rawPrecision(), "精度");
                    Input input = new Input(dirId, c.code(), c.name(), c.meaning(), c.dataType(), len, prec, c.description());
                    long id = dictionaryStore.create(input);
                    existingCodes.add(c.code());
                    created.add(Map.of("row", c.rowNumber(), "id", id, "code", c.code(), "name", c.name()));
                } catch (IllegalArgumentException ex) {
                    failed.add(Map.of("row", c.rowNumber(), "code", c.code(), "reason", ex.getMessage()));
                }
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("createdCount", created.size());
            data.put("skippedCount", skipped.size());
            data.put("failedCount", failed.size());
            data.put("created", created);
            data.put("skipped", skipped);
            data.put("failed", failed);
            String summary = "批量导入完成：新增 " + created.size() + " 条，跳过 " + skipped.size() + " 条，失败 " + failed.size() + " 条";
            return ToolResult.okWithUi(summary, data, REFRESH_DICTIONARY);
        }
    }

    private final class DictDeleteTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "dict.delete";
        }

        @Override
        public String domain() {
            return "assets";
        }

        @Override
        public String description() {
            return "删除一个或多个数据字典条目（高危操作，执行前需用户确认）并刷新前端字典视图";
        }

        @Override
        public String inputSchemaJson() {
            return DELETE_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_DELETE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.HIGH_RISK;
        }

        @Override
        public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
            DeleteSelection selection = resolveDeleteTargets(args);
            List<String> columns = List.of("ID", "字典标识", "字典名", "字典含义", "类型");
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Entry e : selection.targets()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("ID", e.id());
                row.put("字典标识", e.code());
                row.put("字典名", e.name());
                row.put("字典含义", e.meaning());
                row.put("类型", e.dataType());
                rows.add(row);
            }
            List<String> warnings = new ArrayList<>();
            if (!selection.targets().isEmpty()) {
                warnings.add("删除后无法恢复，请确认相关业务不再引用这些数据字典");
            }
            if (!selection.missing().isEmpty()) {
                warnings.add("未找到以下字典：" + String.join("、", selection.missing()));
            }
            String summary = "将删除 " + selection.targets().size() + " 条数据字典"
                    + (selection.missing().isEmpty() ? "" : "（另有 " + selection.missing().size() + " 项未找到）");
            return new ToolPreview("删除数据字典确认", summary, columns, rows, warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            DeleteSelection selection = resolveDeleteTargets(args);
            if (selection.targets().isEmpty()) {
                return ToolResult.fail("未找到可删除的数据字典: " + String.join("、", selection.missing()));
            }
            List<Map<String, Object>> deleted = new ArrayList<>();
            for (Entry e : selection.targets()) {
                dictionaryStore.delete(e.id());
                deleted.add(Map.of("id", e.id(), "code", e.code(), "name", e.name()));
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("deletedCount", deleted.size());
            data.put("deleted", deleted);
            if (!selection.missing().isEmpty()) {
                data.put("missing", selection.missing());
            }
            return ToolResult.okWithUi("已删除 " + deleted.size() + " 条数据字典", data, REFRESH_DICTIONARY);
        }
    }
}
