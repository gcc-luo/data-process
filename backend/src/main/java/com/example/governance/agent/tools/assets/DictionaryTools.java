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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
import java.util.Optional;
import java.util.Set;

/** Data dictionary management and Excel/CSV batch import tools. */
@Configuration
public class DictionaryTools {

    public static final int MAX_IMPORT_ROWS = 5000;
    private static final int MAX_DETAIL_ITEMS = 100;
    private static final int MAX_PREVIEW_WARNINGS = 100;
    private static final int MAX_PREVIEW_ROWS = 200;
    private static final int READ_CHUNK_SIZE = 500;

    private static final String PERMISSION_READ = "datasource.dictionary.read";
    private static final String PERMISSION_CREATE = "datasource.dictionary.create";
    private static final String PERMISSION_UPDATE = "datasource.dictionary.update";
    private static final String PERMISSION_IMPORT = "datasource.dictionary.import";
    private static final String PERMISSION_DELETE = "datasource.dictionary.delete";

    private static final List<Map<String, Object>> REFRESH_DICTIONARY =
            List.of(Map.of("type", "refresh", "target", "dictionary"));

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
                    + "\"length\":{\"type\":\"integer\",\"description\":\"新的字段长度（传 null 清空，省略保留原值）\"},"
                    + "\"precision\":{\"type\":\"integer\",\"description\":\"新的字段精度（传 null 清空，省略保留原值）\"},"
                    + "\"description\":{\"type\":\"string\",\"description\":\"新的描述\"}"
                    + "},"
                    + "\"required\":[\"id\"]}";

    private static final String BATCH_IMPORT_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"items\":{\"type\":\"array\",\"description\":\"直接传入的字典条目数组（最多 5000 条）\",\"items\":{\"type\":\"object\",\"properties\":{"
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
    private final TransactionTemplate transactionTemplate;
    private final Path uploadBaseDir;

    public DictionaryTools(
            DictionaryStore dictionaryStore,
            AgentAttachmentStore attachmentStore,
            ExcelInspectionService inspectionService,
            PlatformTransactionManager transactionManager,
            @Value("${governance.agent.upload-dir:./data/agent-uploads}") String uploadDir) {
        this.dictionaryStore = dictionaryStore;
        this.attachmentStore = attachmentStore;
        this.inspectionService = inspectionService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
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
            String rawDirectoryId,
            String directoryPath,
            String code,
            String name,
            String meaning,
            String dataType,
            String rawLength,
            String rawPrecision,
            String description
    ) {}

    private record LoadResult(List<CandidateRow> candidates, boolean truncated) {}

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

    private Map<String, Long> buildPathToIdMap(List<Directory> dirs) {
        Map<Long, String> idToPath = buildDirectoryPaths(dirs);
        Map<String, Long> pathToId = new HashMap<>();
        for (Map.Entry<Long, String> entry : idToPath.entrySet()) {
            pathToId.put(entry.getValue(), entry.getKey());
        }
        return pathToId;
    }

    private Set<Long> buildValidDirectoryIds(List<Directory> dirs) {
        Set<Long> ids = new HashSet<>();
        for (Directory d : dirs) {
            ids.add(d.id());
        }
        return ids;
    }

    private Long resolveDirectoryId(
            Long explicitId,
            String rawExplicitId,
            String path,
            Long defaultId,
            String defaultPath,
            Set<Long> validDirIds,
            Map<String, Long> pathToId) {
        if (explicitId != null) {
            if (!validDirIds.contains(explicitId)) {
                throw new IllegalArgumentException("目录不存在: " + explicitId);
            }
            return explicitId;
        }
        if (rawExplicitId != null && !rawExplicitId.isBlank()) {
            long parsed = parseStrictLongText(rawExplicitId, "目录 ID");
            if (!validDirIds.contains(parsed)) {
                throw new IllegalArgumentException("目录不存在: " + parsed);
            }
            return parsed;
        }
        if (path != null && !path.isBlank()) {
            String trimmed = path.trim();
            Long mapped = pathToId.get(trimmed);
            if (mapped != null) {
                return mapped;
            }
            Long resolved = dictionaryStore.directoryByPath(trimmed);
            if (resolved == null || !validDirIds.contains(resolved)) {
                throw new IllegalArgumentException("目录路径不存在: " + trimmed);
            }
            return resolved;
        }
        if (defaultId != null) {
            if (!validDirIds.contains(defaultId)) {
                throw new IllegalArgumentException("默认目录不存在: " + defaultId);
            }
            return defaultId;
        }
        if (defaultPath != null && !defaultPath.isBlank()) {
            String trimmed = defaultPath.trim();
            Long mapped = pathToId.get(trimmed);
            if (mapped != null) {
                return mapped;
            }
            Long resolved = dictionaryStore.directoryByPath(trimmed);
            if (resolved == null || !validDirIds.contains(resolved)) {
                throw new IllegalArgumentException("默认目录路径不存在: " + trimmed);
            }
            return resolved;
        }
        throw new IllegalArgumentException("缺少目录 ID 或目录路径");
    }

    private LoadResult loadCandidates(JsonNode args, AgentRunContext ctx) throws IOException {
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
            if (itemsNode.size() > MAX_IMPORT_ROWS) {
                throw new IllegalArgumentException(
                        "单次批量导入最多支持 " + MAX_IMPORT_ROWS + " 条记录，当前传入 " + itemsNode.size() + " 条");
            }
            List<CandidateRow> candidates = new ArrayList<>(itemsNode.size());
            for (int i = 0; i < itemsNode.size(); i++) {
                JsonNode item = itemsNode.get(i);
                if (item == null || !item.isObject()) {
                    candidates.add(new CandidateRow(i + 1, null, null, null, "", "", "", "", "", "", ""));
                    continue;
                }
                Long dirId = null;
                String rawDirId = null;
                if (item.hasNonNull("directoryId")) {
                    JsonNode dirNode = item.get("directoryId");
                    if (dirNode.isIntegralNumber() && dirNode.canConvertToLong()) {
                        dirId = dirNode.asLong();
                        rawDirId = dirNode.asText();
                    } else {
                        rawDirId = dirNode.asText();
                    }
                }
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
                candidates.add(new CandidateRow(i + 1, dirId, rawDirId, dirPath, code, name, meaning, dataType, rawLen, rawPrec, desc));
            }
            return new LoadResult(candidates, false);
        }
        if (args.hasNonNull("attachmentId")) {
            Long attachmentId = parseStrictOptionalLong(args, "attachmentId", "attachmentId");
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
            boolean truncated = false;
            int offset = 0;
            while (true) {
                SheetPage page = inspectionService.readPage(safePath, sheetName, offset, READ_CHUNK_SIZE);
                if (page.truncated()) {
                    truncated = true;
                }
                List<Map<String, Object>> rows = page.rows();
                for (int i = 0; i < rows.size(); i++) {
                    if (candidates.size() >= MAX_IMPORT_ROWS) {
                        truncated = true;
                        break;
                    }
                    Map<String, Object> row = rows.get(i);
                    int rowNumber = offset + i + 2; // 1-based Excel row assuming header is row 1
                    String dirPath = cellText(row, mapping.get("directoryPath"));
                    String rawDirId = cellText(row, mapping.get("directoryId"));
                    Long dirId = null;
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
                    candidates.add(new CandidateRow(rowNumber, dirId, rawDirId, dirPath, code, name, meaning, dataType, rawLen, rawPrec, desc));
                }
                if (!page.hasMore() || rows.isEmpty() || candidates.size() >= MAX_IMPORT_ROWS) {
                    break;
                }
                offset += rows.size();
            }
            if (candidates.isEmpty()) {
                throw new IllegalArgumentException("附件中没有可导入的数据行");
            }
            return new LoadResult(candidates, truncated);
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

    private static long parseStrictLongText(String raw, String label) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + "必须为整数: " + raw);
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

    private static Long parseStrictOptionalLong(JsonNode args, String field, String label) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new IllegalArgumentException(label + "必须为整数");
        }
        return node.asLong();
    }

    private static Integer parseStrictOptionalInt(JsonNode args, String field, String label) {
        if (args == null || !args.hasNonNull(field)) {
            return null;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException(label + "必须为整数");
        }
        return node.asInt();
    }

    private static Integer resolveUpdateOptionalInt(JsonNode args, String field, Integer existingValue, String label) {
        if (args == null || !args.has(field)) {
            return existingValue;
        }
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException(label + "必须为整数或 null");
        }
        return node.asInt();
    }

    private static String resolveUpdateRequiredText(JsonNode args, String field, String existingValue, String label) {
        if (args == null || !args.has(field)) {
            return existingValue;
        }
        JsonNode node = args.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new IllegalArgumentException(label + "必须为非空字符串");
        }
        return node.asText().trim();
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

    private static String normalizeCodeKey(String code) {
        return code == null ? "" : code.toLowerCase(Locale.ROOT);
    }

    private static void addBoundedWarning(List<String> warnings, int[] omittedCount, String message) {
        if (warnings.size() < MAX_PREVIEW_WARNINGS) {
            warnings.add(message);
        } else {
            omittedCount[0]++;
        }
    }

    private static <T> void addBoundedDetail(List<T> target, boolean[] truncated, T item) {
        if (target.size() < MAX_DETAIL_ITEMS) {
            target.add(item);
        } else {
            truncated[0] = true;
        }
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
            byCode.put(normalizeCodeKey(e.code()), e);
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
            Entry e = byCode.get(normalizeCodeKey(code));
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
            try {
                List<Directory> dirs = dictionaryStore.directories();
                Set<Long> validDirIds = buildValidDirectoryIds(dirs);
                Map<String, Long> pathToId = buildPathToIdMap(dirs);
                Long explicitDirId = parseStrictOptionalLong(args, "directoryId", "directoryId");
                Long directoryId = resolveDirectoryId(
                        explicitDirId,
                        null,
                        optionalText(args, "directoryPath"),
                        null, null, validDirIds, pathToId);
                String code = optionalText(args, "code");
                String name = optionalText(args, "name");
                String meaning = optionalText(args, "meaning");
                String dataType = optionalText(args, "dataType");
                Integer length = parseStrictOptionalInt(args, "length", "length");
                Integer precision = parseStrictOptionalInt(args, "precision", "precision");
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
            } catch (IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            }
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
            try {
                Long id = parseStrictOptionalLong(args, "id", "id");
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
                Set<Long> validDirIds = buildValidDirectoryIds(dirs);
                Map<String, Long> pathToId = buildPathToIdMap(dirs);

                Long directoryId = existing.directoryId();
                if (args.has("directoryId")) {
                    JsonNode dirIdNode = args.get("directoryId");
                    if (dirIdNode == null || dirIdNode.isNull()) {
                        return ToolResult.fail("directoryId 不能为空");
                    }
                    if (!dirIdNode.isIntegralNumber() || !dirIdNode.canConvertToLong()) {
                        return ToolResult.fail("directoryId 必须为整数");
                    }
                    long requestedDirId = dirIdNode.asLong();
                    if (!validDirIds.contains(requestedDirId)) {
                        return ToolResult.fail("目录不存在: " + requestedDirId);
                    }
                    directoryId = requestedDirId;
                } else if (args.has("directoryPath")) {
                    JsonNode pathNode = args.get("directoryPath");
                    if (pathNode == null || !pathNode.isTextual() || pathNode.asText().isBlank()) {
                        return ToolResult.fail("directoryPath 必须为非空字符串");
                    }
                    directoryId = resolveDirectoryId(null, null, pathNode.asText().trim(), null, null, validDirIds, pathToId);
                }

                String code = resolveUpdateRequiredText(args, "code", existing.code(), "code");
                String name = resolveUpdateRequiredText(args, "name", existing.name(), "name");
                String meaning = resolveUpdateRequiredText(args, "meaning", existing.meaning(), "meaning");
                String dataType = resolveUpdateRequiredText(args, "dataType", existing.dataType(), "dataType");
                Integer length = resolveUpdateOptionalInt(args, "length", existing.length(), "length");
                Integer precision = resolveUpdateOptionalInt(args, "precision", existing.precision(), "precision");
                String description;
                if (!args.has("description")) {
                    description = existing.description();
                } else {
                    JsonNode descNode = args.get("description");
                    if (descNode == null || descNode.isNull()) {
                        description = "";
                    } else if (!descNode.isTextual()) {
                        return ToolResult.fail("description 必须为字符串或 null");
                    } else {
                        description = descNode.asText().trim();
                    }
                }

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
            } catch (IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            }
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
            return "批量导入数据字典（支持直接传入 items 数组或从用户已上传的 Excel/CSV 附件映射读取，最多 5000 条）；自动跳过已存在标识并刷新前端字典视图";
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
            LoadResult loadResult;
            Long defaultDirId;
            try {
                defaultDirId = parseStrictOptionalLong(args, "defaultDirectoryId", "defaultDirectoryId");
                loadResult = loadCandidates(args, ctx);
            } catch (Exception ex) {
                return new ToolPreview(
                        "批量导入数据字典预览",
                        "无法解析导入内容：" + ex.getMessage(),
                        columns,
                        List.of(),
                        List.of(ex.getMessage() == null ? "解析失败" : ex.getMessage()));
            }

            List<CandidateRow> candidates = loadResult.candidates();
            List<Directory> dirs = dictionaryStore.directories();
            Set<Long> validDirIds = buildValidDirectoryIds(dirs);
            Map<Long, String> idToPath = buildDirectoryPaths(dirs);
            Map<String, Long> pathToId = buildPathToIdMap(dirs);
            String defaultDirPath = optionalText(args, "defaultDirectoryPath");

            Set<String> existingCodes = new HashSet<>();
            for (Entry e : dictionaryStore.entries()) {
                existingCodes.add(normalizeCodeKey(e.code()));
            }
            Set<String> seenInBatch = new HashSet<>();

            int toCreate = 0;
            int skipExisting = 0;
            int skipDuplicate = 0;
            int skipInvalid = 0;
            List<Map<String, Object>> previewRows = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            int[] omittedWarnings = {0};

            if (loadResult.truncated()) {
                addBoundedWarning(warnings, omittedWarnings,
                        "文件超过 " + MAX_IMPORT_ROWS + " 行，已截断仅读取前 " + MAX_IMPORT_ROWS + " 行");
            }

            for (CandidateRow c : candidates) {
                String status;
                String codeKey = normalizeCodeKey(c.code());
                String dirLabel = c.directoryPath() != null && !c.directoryPath().isBlank()
                        ? c.directoryPath()
                        : c.directoryId() != null
                        ? idToPath.getOrDefault(c.directoryId(), "ID:" + c.directoryId())
                        : c.rawDirectoryId() != null && !c.rawDirectoryId().isBlank()
                        ? "ID:" + c.rawDirectoryId()
                        : defaultDirPath != null && !defaultDirPath.isBlank()
                        ? defaultDirPath
                        : defaultDirId != null ? idToPath.getOrDefault(defaultDirId, "ID:" + defaultDirId) : "";

                if (!codeKey.isEmpty() && existingCodes.contains(codeKey)) {
                    status = "已存在跳过";
                    skipExisting++;
                    addBoundedWarning(warnings, omittedWarnings,
                            "第 " + c.rowNumber() + " 行字典标识 \"" + c.code() + "\" 已存在，将跳过");
                } else if (!codeKey.isEmpty() && !seenInBatch.add(codeKey)) {
                    status = "批次内重复跳过";
                    skipDuplicate++;
                    addBoundedWarning(warnings, omittedWarnings,
                            "第 " + c.rowNumber() + " 行字典标识 \"" + c.code() + "\" 在本批次内重复，将跳过");
                } else {
                    try {
                        Long dirId = resolveDirectoryId(
                                c.directoryId(), c.rawDirectoryId(), c.directoryPath(),
                                defaultDirId, defaultDirPath, validDirIds, pathToId);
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
                        addBoundedWarning(warnings, omittedWarnings,
                                "第 " + c.rowNumber() + " 行校验失败：" + ex.getMessage());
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
                warnings.add("总计 " + candidates.size() + " 行，预览表格仅展示前 " + MAX_PREVIEW_ROWS + " 行");
            }
            if (omittedWarnings[0] > 0) {
                warnings.add("告警过多，已省略 " + omittedWarnings[0] + " 条告警");
            }
            String summary = "共 " + candidates.size() + " 条：待新增 " + toCreate
                    + " 条，已存在跳过 " + skipExisting + " 条，批次内重复跳过 " + skipDuplicate
                    + " 条，校验失败跳过 " + skipInvalid + " 条"
                    + (loadResult.truncated() ? "（文件超限，仅读取前 " + MAX_IMPORT_ROWS + " 行）" : "");
            return new ToolPreview("批量导入数据字典预览", summary, columns, previewRows, warnings);
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            LoadResult loadResult;
            Long defaultDirId;
            try {
                defaultDirId = parseStrictOptionalLong(args, "defaultDirectoryId", "defaultDirectoryId");
                loadResult = loadCandidates(args, ctx);
            } catch (SecurityException | IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (IOException ex) {
                return ToolResult.fail("读取导入文件失败: " + ex.getMessage());
            }

            List<CandidateRow> candidates = loadResult.candidates();
            List<Directory> dirs = dictionaryStore.directories();
            Set<Long> validDirIds = buildValidDirectoryIds(dirs);
            Map<String, Long> pathToId = buildPathToIdMap(dirs);
            String defaultDirPath = optionalText(args, "defaultDirectoryPath");

            Set<String> existingCodes = new HashSet<>();
            for (Entry e : dictionaryStore.entries()) {
                existingCodes.add(normalizeCodeKey(e.code()));
            }
            Set<String> seenInBatch = new HashSet<>();

            int createdCount = 0;
            int skippedCount = 0;
            int failedCount = 0;
            List<Map<String, Object>> created = new ArrayList<>();
            List<Map<String, Object>> skipped = new ArrayList<>();
            List<Map<String, Object>> failed = new ArrayList<>();
            boolean[] detailsTruncated = {false};

            for (CandidateRow c : candidates) {
                String codeKey = normalizeCodeKey(c.code());
                if (!codeKey.isEmpty() && existingCodes.contains(codeKey)) {
                    skippedCount++;
                    addBoundedDetail(skipped, detailsTruncated,
                            Map.of("row", c.rowNumber(), "code", c.code(), "reason", "已存在跳过"));
                    continue;
                }
                if (!codeKey.isEmpty() && !seenInBatch.add(codeKey)) {
                    skippedCount++;
                    addBoundedDetail(skipped, detailsTruncated,
                            Map.of("row", c.rowNumber(), "code", c.code(), "reason", "批次内重复跳过"));
                    continue;
                }
                try {
                    Long dirId = resolveDirectoryId(
                            c.directoryId(), c.rawDirectoryId(), c.directoryPath(),
                            defaultDirId, defaultDirPath, validDirIds, pathToId);
                    Integer len = parseOptionalIntValue(c.rawLength(), "长度");
                    Integer prec = parseOptionalIntValue(c.rawPrecision(), "精度");
                    Input input = new Input(dirId, c.code(), c.name(), c.meaning(), c.dataType(), len, prec, c.description());
                    long id = dictionaryStore.create(input);
                    existingCodes.add(codeKey);
                    createdCount++;
                    addBoundedDetail(created, detailsTruncated,
                            Map.of("row", c.rowNumber(), "id", id, "code", c.code(), "name", c.name()));
                } catch (IllegalArgumentException ex) {
                    failedCount++;
                    addBoundedDetail(failed, detailsTruncated,
                            Map.of("row", c.rowNumber(), "code", c.code(), "reason", ex.getMessage()));
                }
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("createdCount", createdCount);
            data.put("skippedCount", skippedCount);
            data.put("failedCount", failedCount);
            data.put("created", created);
            data.put("skipped", skipped);
            data.put("failed", failed);
            if (detailsTruncated[0]) {
                data.put("detailsTruncated", true);
            }
            if (loadResult.truncated()) {
                data.put("truncated", true);
                data.put("warning", "文件超过 " + MAX_IMPORT_ROWS + " 行，已截断仅读取前 " + MAX_IMPORT_ROWS + " 行");
            }
            String summary = "批量导入完成：新增 " + createdCount + " 条，跳过 " + skippedCount + " 条，失败 " + failedCount + " 条"
                    + (loadResult.truncated() ? "（注意：文件超过 " + MAX_IMPORT_ROWS + " 行，仅读取前 " + MAX_IMPORT_ROWS + " 行）" : "");
            if (createdCount == 0 && failedCount > 0) {
                return new ToolResult(false, summary, data, List.of());
            }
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
            List<Map<String, Object>> deleted = transactionTemplate.execute(status -> {
                List<Map<String, Object>> items = new ArrayList<>(selection.targets().size());
                for (Entry e : selection.targets()) {
                    dictionaryStore.delete(e.id());
                    items.add(Map.of("id", e.id(), "code", e.code(), "name", e.name()));
                }
                return items;
            });
            List<Map<String, Object>> deletedList = deleted == null ? List.of() : deleted;
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("deletedCount", deletedList.size());
            data.put("deleted", deletedList);
            if (!selection.missing().isEmpty()) {
                data.put("missing", selection.missing());
            }
            return ToolResult.okWithUi("已删除 " + deletedList.size() + " 条数据字典", data, REFRESH_DICTIONARY);
        }
    }
}
