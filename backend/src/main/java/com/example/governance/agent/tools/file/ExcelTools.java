package com.example.governance.agent.tools.file;

import com.example.governance.agent.file.ExcelInspectionService;
import com.example.governance.agent.file.ExcelInspectionService.ExcelInspection;
import com.example.governance.agent.file.ExcelInspectionService.SheetPage;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Factory for user-isolated file inspection and paginated reading tools.
 * Task 5 {@code AgentConfiguration} registers {@link #inspectExcelTool()} and {@link #readRowsTool()}
 * as Spring {@code @Bean}s for discovery by {@link com.example.governance.agent.spi.AgentToolRegistry}.
 */
public class ExcelTools {

    private static final String PERMISSION_COPILOT_USE = "agent.copilot.use";
    private static final int DEFAULT_READ_LIMIT = 50;
    private static final int MAX_READ_LIMIT = 200;

    private static final String INSPECT_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{\"attachmentId\":{\"type\":\"integer\",\"description\":\"已上传附件的 ID\"}},"
                    + "\"required\":[\"attachmentId\"]}";

    private static final String READ_ROWS_SCHEMA =
            "{\"type\":\"object\","
                    + "\"properties\":{"
                    + "\"attachmentId\":{\"type\":\"integer\",\"description\":\"已上传附件的 ID\"},"
                    + "\"sheetName\":{\"type\":\"string\",\"description\":\"工作表名称，默认读取第一个工作表\"},"
                    + "\"offset\":{\"type\":\"integer\",\"description\":\"起始行偏移量（从 0 开始），默认 0\",\"default\":0},"
                    + "\"limit\":{\"type\":\"integer\",\"description\":\"每页读取行数，默认 50，最大 200\",\"default\":50}"
                    + "},"
                    + "\"required\":[\"attachmentId\"]}";

    private final AgentAttachmentStore attachmentStore;
    private final ExcelInspectionService inspectionService;
    private final ObjectMapper objectMapper;
    private final Path uploadBaseDir;

    public ExcelTools(
            AgentAttachmentStore attachmentStore,
            ExcelInspectionService inspectionService,
            ObjectMapper objectMapper,
            String uploadDir) {
        this.attachmentStore = attachmentStore;
        this.inspectionService = inspectionService;
        this.objectMapper = objectMapper;
        this.uploadBaseDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    public PlatformAgentTool inspectExcelTool() {
        return new InspectExcelTool();
    }

    public PlatformAgentTool readRowsTool() {
        return new ReadRowsTool();
    }

    private Optional<AgentAttachment> loadOwnedAttachment(long attachmentId, long userId) {
        return attachmentStore.findById(attachmentId, userId);
    }

    private static Long parseAttachmentId(JsonNode args) {
        if (args == null || !args.hasNonNull("attachmentId")) {
            return null;
        }
        JsonNode node = args.get("attachmentId");
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            return null;
        }
        long id = node.asLong();
        return id > 0 ? id : null;
    }

    private static Integer parseOptionalInt(JsonNode args, String field, int defaultValue) {
        if (args == null || !args.hasNonNull(field)) {
            return defaultValue;
        }
        JsonNode node = args.get(field);
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            return null;
        }
        return node.asInt();
    }

    private static boolean isExpired(AgentAttachment attachment) {
        return attachment.expiresAt() != null && attachment.expiresAt().isBefore(Instant.now());
    }

    private final class InspectExcelTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "file.inspect_excel";
        }

        @Override
        public String domain() {
            return "file";
        }

        @Override
        public String description() {
            return "解析用户已上传的 Excel (.xlsx/.xls) 或 CSV 附件，返回工作表列表、表头、行数、推断字段类型及前 3 行样本数据";
        }

        @Override
        public String inputSchemaJson() {
            return INSPECT_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_COPILOT_USE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long attachmentId = parseAttachmentId(args);
            if (attachmentId == null) {
                return ToolResult.fail("缺少有效的 attachmentId 参数");
            }
            Optional<AgentAttachment> found = loadOwnedAttachment(attachmentId, ctx.userId());
            if (found.isEmpty()) {
                return ToolResult.fail("附件不存在或无权访问");
            }
            AgentAttachment attachment = found.get();
            if (isExpired(attachment)) {
                return ToolResult.fail("附件已过期");
            }
            try {
                if (attachment.parsedMetaJson() != null && !attachment.parsedMetaJson().isBlank()) {
                    JsonNode meta = objectMapper.readTree(attachment.parsedMetaJson());
                    return ToolResult.ok("已返回附件 " + attachment.fileName() + " 的解析元数据", meta);
                }
                Path safePath = inspectionService.resolveSafePath(uploadBaseDir, attachment.storagePath());
                if (!Files.isRegularFile(safePath)) {
                    return ToolResult.fail("附件文件不存在");
                }
                ExcelInspection inspection = inspectionService.inspect(safePath);
                return ToolResult.ok("已解析附件 " + attachment.fileName(), inspection);
            } catch (SecurityException | IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (IOException ex) {
                return ToolResult.fail("解析附件失败: " + ex.getMessage());
            }
        }
    }

    private final class ReadRowsTool implements PlatformAgentTool {
        @Override
        public String name() {
            return "file.read_rows";
        }

        @Override
        public String domain() {
            return "file";
        }

        @Override
        public String description() {
            return "分页读取用户已上传的 Excel (.xlsx/.xls) 或 CSV 附件指定工作表的数据行";
        }

        @Override
        public String inputSchemaJson() {
            return READ_ROWS_SCHEMA;
        }

        @Override
        public Set<String> requiredPermissions() {
            return Set.of(PERMISSION_COPILOT_USE);
        }

        @Override
        public RiskLevel riskLevel() {
            return RiskLevel.READ;
        }

        @Override
        public ToolResult execute(JsonNode args, AgentRunContext ctx) {
            Long attachmentId = parseAttachmentId(args);
            if (attachmentId == null) {
                return ToolResult.fail("缺少有效的 attachmentId 参数");
            }
            String sheetName = null;
            if (args.hasNonNull("sheetName")) {
                JsonNode sheetNode = args.get("sheetName");
                if (!sheetNode.isTextual()) {
                    return ToolResult.fail("sheetName 参数必须为字符串");
                }
                sheetName = sheetNode.asText();
            }
            Integer offset = parseOptionalInt(args, "offset", 0);
            if (offset == null) {
                return ToolResult.fail("offset 参数必须为整数");
            }
            Integer requestedLimit = parseOptionalInt(args, "limit", DEFAULT_READ_LIMIT);
            if (requestedLimit == null) {
                return ToolResult.fail("limit 参数必须为整数");
            }
            if (offset < 0) {
                return ToolResult.fail("offset 不能为负数");
            }
            if (requestedLimit <= 0) {
                return ToolResult.fail("limit 必须大于 0");
            }
            int safeLimit = Math.min(requestedLimit, MAX_READ_LIMIT);

            Optional<AgentAttachment> found = loadOwnedAttachment(attachmentId, ctx.userId());
            if (found.isEmpty()) {
                return ToolResult.fail("附件不存在或无权访问");
            }
            AgentAttachment attachment = found.get();
            if (isExpired(attachment)) {
                return ToolResult.fail("附件已过期");
            }
            try {
                Path safePath = inspectionService.resolveSafePath(uploadBaseDir, attachment.storagePath());
                if (!Files.isRegularFile(safePath)) {
                    return ToolResult.fail("附件文件不存在");
                }
                SheetPage page = inspectionService.readPage(safePath, sheetName, offset, safeLimit);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("sheetName", page.sheetName());
                data.put("headers", page.headers());
                data.put("offset", page.offset());
                data.put("limit", page.limit());
                data.put("totalRows", page.totalRows());
                data.put("rows", page.rows());
                data.put("hasMore", page.hasMore());
                data.put("truncated", page.truncated());
                return ToolResult.ok(
                        "已读取工作表 " + page.sheetName() + " 的 " + page.rows().size() + " 行数据",
                        data);
            } catch (SecurityException | IllegalArgumentException ex) {
                return ToolResult.fail(ex.getMessage());
            } catch (IOException ex) {
                return ToolResult.fail("读取附件数据失败: " + ex.getMessage());
            }
        }
    }
}
