package com.example.governance.agent;

import com.example.governance.agent.file.AgentAttachmentController;
import com.example.governance.agent.file.ExcelInspectionService;
import com.example.governance.agent.file.ExcelInspectionService.ExcelInspection;
import com.example.governance.agent.file.ExcelInspectionService.SheetMeta;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.agent.tools.file.ExcelTools;
import com.example.governance.security.AccountPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExcelInspectionServiceTest {

    private static final long USER_A = 1L;
    private static final long USER_B = 2L;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private ExcelInspectionService service;
    private AgentAttachmentStore attachmentStore;

    @BeforeEach
    void setUp() {
        service = new ExcelInspectionService();

        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES "
                + "(1,'alice','h',1,TRUE,'v'),(2,'bob','h',1,TRUE,'v')");
        attachmentStore = new AgentAttachmentStore(jdbc);
    }

    private Path createSampleXlsx(String fileName) throws IOException {
        Path file = tempDir.resolve(fileName);
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            Sheet s1 = workbook.createSheet("字段清单");
            Row header = s1.createRow(0);
            String[] headers = {"标识", "名称", "长度", "类型"};
            for (int i = 0; i < headers.length; i++) {
                header.createCell(i).setCellValue(headers[i]);
            }
            Object[][] rows = {
                    {"user_id", "用户ID", 20, "BIGINT"},
                    {"username", "用户名", 64, "VARCHAR"},
                    {"email", "邮箱", 128, "VARCHAR"},
                    {"status", "状态", 16, "VARCHAR"},
                    {"remark", "备注", 255, "VARCHAR"}
            };
            for (int r = 0; r < rows.length; r++) {
                Row row = s1.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    Object val = rows[r][c];
                    Cell cell = row.createCell(c);
                    if (val instanceof Number n) {
                        cell.setCellValue(n.doubleValue());
                    } else {
                        cell.setCellValue(String.valueOf(val));
                    }
                }
            }

            Sheet s2 = workbook.createSheet("扩展属性");
            Row h2 = s2.createRow(0);
            h2.createCell(0).setCellValue("编码");
            h2.createCell(1).setCellValue("启用");
            h2.createCell(2).setCellValue("权重");
            h2.createCell(3).setCellValue("生效日期");

            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy-MM-dd"));

            Row r2 = s2.createRow(1);
            r2.createCell(0).setCellValue("A01");
            r2.createCell(1).setCellValue(true);
            r2.createCell(2).setCellValue(1.5);
            Cell dateCell = r2.createCell(3);
            dateCell.setCellValue(LocalDate.of(2026, 1, 15));
            dateCell.setCellStyle(dateStyle);

            workbook.write(out);
        }
        return file;
    }

    @Test
    void inspectsMultiSheetXlsxHeadersCountSamplesAndInferredTypes() throws IOException {
        Path xlsx = createSampleXlsx("schema.xlsx");

        ExcelInspection inspection = service.inspect(xlsx);
        assertEquals("schema.xlsx", inspection.fileName());
        assertEquals("xlsx", inspection.format());
        assertEquals(2, inspection.sheets().size());

        SheetMeta first = inspection.sheets().get(0);
        assertEquals("字段清单", first.name());
        assertEquals(List.of("标识", "名称", "长度", "类型"), first.headers());
        assertEquals(5, first.totalRows());
        assertFalse(first.truncated());
        assertEquals(3, first.sampleRows().size());
        assertEquals("INTEGER", first.inferredTypes().get("长度"));
        assertEquals("STRING", first.inferredTypes().get("标识"));
        assertEquals("user_id", first.sampleRows().get(0).get("标识"));
        assertEquals("20", first.sampleRows().get(0).get("长度"));
        assertEquals("email", first.sampleRows().get(2).get("标识"));

        SheetMeta second = inspection.sheets().get(1);
        assertEquals("扩展属性", second.name());
        assertEquals(1, second.totalRows());
        assertEquals("BOOLEAN", second.inferredTypes().get("启用"));
        assertEquals("DECIMAL", second.inferredTypes().get("权重"));
        assertEquals("DATE", second.inferredTypes().get("生效日期"));
    }

    @Test
    void readsRowsWithPaginationOutOfBoundsAndMissingSheetValidation() throws IOException {
        Path xlsx = createSampleXlsx("paging.xlsx");

        List<Map<String, Object>> firstThree = service.readRows(xlsx, "字段清单", 0, 3);
        assertEquals(3, firstThree.size());
        assertEquals("user_id", firstThree.get(0).get("标识"));
        assertEquals("用户名", firstThree.get(1).get("名称"));
        assertEquals("128", firstThree.get(2).get("长度"));

        List<Map<String, Object>> tail = service.readRows(xlsx, "字段清单", 3, 10);
        assertEquals(2, tail.size());
        assertEquals("status", tail.get(0).get("标识"));
        assertEquals("remark", tail.get(1).get("标识"));

        List<Map<String, Object>> outOfBounds = service.readRows(xlsx, "字段清单", 10, 5);
        assertTrue(outOfBounds.isEmpty());

        // Blank sheetName defaults to first sheet
        List<Map<String, Object>> defaultSheet = service.readRows(xlsx, null, 0, 2);
        assertEquals(2, defaultSheet.size());
        assertEquals("user_id", defaultSheet.get(0).get("标识"));

        IllegalArgumentException missing = assertThrows(
                IllegalArgumentException.class,
                () -> service.readRows(xlsx, "不存在的Sheet", 0, 3));
        assertTrue(missing.getMessage().contains("不存在的Sheet"));

        assertThrows(IllegalArgumentException.class, () -> service.readRows(xlsx, "字段清单", -1, 3));
        assertThrows(IllegalArgumentException.class, () -> service.readRows(xlsx, "字段清单", 0, 0));
    }

    @Test
    void rejectsPathTraversalAndAbsoluteEscapeInResolveSafePath() throws IOException {
        Path baseDir = Files.createDirectories(tempDir.resolve("uploads"));
        Path valid = service.resolveSafePath(baseDir, "1/abc.xlsx");
        assertTrue(valid.startsWith(baseDir.toAbsolutePath().normalize()));

        assertThrows(SecurityException.class, () -> service.resolveSafePath(baseDir, "../secret.xlsx"));
        assertThrows(SecurityException.class, () -> service.resolveSafePath(baseDir, "1/../../etc/passwd"));
        assertThrows(SecurityException.class, () -> service.resolveSafePath(baseDir, tempDir.resolve("outside.xlsx").toAbsolutePath().toString()));
        assertThrows(IllegalArgumentException.class, () -> service.resolveSafePath(baseDir, "   "));
    }

    @Test
    void parsesCsvWithUtf8BomQuotedCommasEscapedQuotesAndEmbeddedNewlines() throws IOException {
        Path csv = tempDir.resolve("dict.csv");
        String content = "\uFEFF标识,名称,长度,类型\r\n"
                + "\r\n"
                + "\"code_1\",\"状态, \"\"核心\"\"\",10,STRING\r\n"
                + "\"code_2\",\"多行\n描述\",20,STRING\r\n"
                + "\"code_3\",\"普通名称\",30,STRING\r\n";
        Files.writeString(csv, content, StandardCharsets.UTF_8);

        ExcelInspection inspection = service.inspect(csv);
        assertEquals("csv", inspection.format());
        assertEquals(1, inspection.sheets().size());
        SheetMeta sheet = inspection.sheets().get(0);
        assertEquals(List.of("标识", "名称", "长度", "类型"), sheet.headers());
        assertEquals(3, sheet.totalRows());
        assertEquals("INTEGER", sheet.inferredTypes().get("长度"));
        assertEquals("状态, \"核心\"", sheet.sampleRows().get(0).get("名称"));
        assertEquals("多行\n描述", sheet.sampleRows().get(1).get("名称"));

        List<Map<String, Object>> page = service.readRows(csv, sheet.name(), 1, 2);
        assertEquals(2, page.size());
        assertEquals("code_2", page.get(0).get("标识"));
        assertEquals("code_3", page.get(1).get("标识"));
    }

    @Test
    void excelToolsEnforceOwnershipAndRegisterCleanlyInRegistry() throws Exception {
        Path uploadDir = Files.createDirectories(tempDir.resolve("agent-uploads"));
        Path userADir = Files.createDirectories(uploadDir.resolve(String.valueOf(USER_A)));
        Path savedFile = userADir.resolve("sample.xlsx");
        Files.copy(createSampleXlsx("tmp.xlsx"), savedFile);

        ExcelInspection inspection = service.inspect(savedFile);
        AgentAttachment aliceAttachment = attachmentStore.create(
                null,
                USER_A,
                "schema.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                Files.size(savedFile),
                USER_A + "/sample.xlsx",
                OBJECT_MAPPER.writeValueAsString(inspection),
                Instant.now().plus(Duration.ofHours(24)));

        ExcelTools excelTools = new ExcelTools(attachmentStore, service, OBJECT_MAPPER, uploadDir.toString());
        PlatformAgentTool inspectTool = excelTools.inspectExcelTool();
        PlatformAgentTool readRowsTool = excelTools.readRowsTool();

        // Registry validation passes
        AgentToolRegistry registry = new AgentToolRegistry(List.of(inspectTool, readRowsTool));
        assertEquals(2, registry.all().size());
        assertEquals("file", inspectTool.domain());
        assertEquals(RiskLevel.READ, inspectTool.riskLevel());
        assertEquals(Set.of("agent.copilot.use"), inspectTool.requiredPermissions());
        assertEquals("file", readRowsTool.domain());
        assertEquals(RiskLevel.READ, readRowsTool.riskLevel());
        assertEquals(Set.of("agent.copilot.use"), readRowsTool.requiredPermissions());

        AgentRunContext ctxA = new AgentRunContext(1L, 10L, USER_A, "alice", Set.of("agent.copilot.use"), Map.of());
        AgentRunContext ctxB = new AgentRunContext(2L, 20L, USER_B, "bob", Set.of("agent.copilot.use"), Map.of());

        // User B MUST be denied on both tools without reading file
        var argsJson = OBJECT_MAPPER.createObjectNode().put("attachmentId", aliceAttachment.id());
        ToolResult bInspect = inspectTool.execute(argsJson, ctxB);
        assertFalse(bInspect.ok());
        assertTrue(bInspect.summary().contains("无权") || bInspect.summary().contains("不存在"));

        var readArgs = OBJECT_MAPPER.createObjectNode()
                .put("attachmentId", aliceAttachment.id())
                .put("sheetName", "字段清单")
                .put("offset", 0)
                .put("limit", 2);
        ToolResult bRead = readRowsTool.execute(readArgs, ctxB);
        assertFalse(bRead.ok());
        assertTrue(bRead.summary().contains("无权") || bRead.summary().contains("不存在"));

        // User A succeeds on both tools
        ToolResult aInspect = inspectTool.execute(argsJson, ctxA);
        assertTrue(aInspect.ok());
        var inspectData = OBJECT_MAPPER.valueToTree(aInspect.data());
        assertEquals("xlsx", inspectData.path("format").asText());
        assertEquals(2, inspectData.path("sheets").size());

        ToolResult aRead = readRowsTool.execute(readArgs, ctxA);
        assertTrue(aRead.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> pageData = (Map<String, Object>) aRead.data();
        assertEquals("字段清单", pageData.get("sheetName"));
        assertEquals(5, pageData.get("totalRows"));
        assertEquals(true, pageData.get("hasMore"));
        assertEquals(false, pageData.get("truncated"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> returnedRows = (List<Map<String, Object>>) pageData.get("rows");
        assertEquals(2, returnedRows.size());
        assertEquals("user_id", returnedRows.get(0).get("标识"));

        // limit > 200 is clamped to 200
        var hugeLimitArgs = OBJECT_MAPPER.createObjectNode()
                .put("attachmentId", aliceAttachment.id())
                .put("sheetName", "字段清单")
                .put("offset", 0)
                .put("limit", 999);
        ToolResult clamped = readRowsTool.execute(hugeLimitArgs, ctxA);
        assertTrue(clamped.ok());
        @SuppressWarnings("unchecked")
        Map<String, Object> clampedData = (Map<String, Object>) clamped.data();
        assertEquals(200, clampedData.get("limit"));

        // Non-numeric parameter types must fail explicitly rather than defaulting to 0
        var strIdArgs = OBJECT_MAPPER.createObjectNode().put("attachmentId", "abc");
        assertFalse(inspectTool.execute(strIdArgs, ctxA).ok());
        assertFalse(readRowsTool.execute(strIdArgs, ctxA).ok());

        var badOffsetArgs = OBJECT_MAPPER.createObjectNode()
                .put("attachmentId", aliceAttachment.id())
                .put("offset", "oops");
        assertFalse(readRowsTool.execute(badOffsetArgs, ctxA).ok());

        var badLimitArgs = OBJECT_MAPPER.createObjectNode()
                .put("attachmentId", aliceAttachment.id())
                .put("limit", "many");
        assertFalse(readRowsTool.execute(badLimitArgs, ctxA).ok());

        // Expired attachment must be rejected by both tools
        AgentAttachment expiredAtt = attachmentStore.create(
                null, USER_A, "expired.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                Files.size(savedFile), USER_A + "/sample.xlsx",
                OBJECT_MAPPER.writeValueAsString(inspection),
                Instant.now().minus(Duration.ofMinutes(5)));
        var expiredArgs = OBJECT_MAPPER.createObjectNode().put("attachmentId", expiredAtt.id());
        assertFalse(inspectTool.execute(expiredArgs, ctxA).ok());
        assertTrue(inspectTool.execute(expiredArgs, ctxA).summary().contains("过期"));
        assertFalse(readRowsTool.execute(expiredArgs, ctxA).ok());
        assertTrue(readRowsTool.execute(expiredArgs, ctxA).summary().contains("过期"));
    }

    @Test
    void supportsGb18030CsvAndRejectsUnclosedQuotes() throws IOException {
        Path gbCsv = tempDir.resolve("legacy_gb18030.csv");
        String content = "编码,中文名称,数量\nA01,测试数据,42\nA02,另一条,7\n";
        Files.write(gbCsv, content.getBytes(Charset.forName("GB18030")));

        ExcelInspection inspection = service.inspect(gbCsv);
        assertEquals("csv", inspection.format());
        SheetMeta sheet = inspection.sheets().get(0);
        assertEquals(List.of("编码", "中文名称", "数量"), sheet.headers());
        assertEquals(2, sheet.totalRows());
        assertEquals("测试数据", sheet.sampleRows().get(0).get("中文名称"));
        assertEquals("INTEGER", sheet.inferredTypes().get("数量"));

        Path brokenCsv = tempDir.resolve("unclosed.csv");
        Files.writeString(brokenCsv, "a,b\n1,\"unclosed quote\n", StandardCharsets.UTF_8);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.inspect(brokenCsv));
        assertTrue(ex.getMessage().contains("未闭合"));
    }

    @Test
    void formatsFormulaDateCellConsistentlyWithNativeDateCell() throws IOException {
        Path file = tempDir.resolve("formula_date.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            Sheet sheet = wb.createSheet("Dates");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("基准日期");
            h.createCell(1).setCellValue("次日");

            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-MM-dd"));

            Row r = sheet.createRow(1);
            Cell base = r.createCell(0);
            base.setCellValue(LocalDate.of(2026, 5, 10));
            base.setCellStyle(dateStyle);

            Cell next = r.createCell(1);
            next.setCellFormula("A2+1");
            next.setCellStyle(dateStyle);

            wb.write(out);
        }

        ExcelInspection inspection = service.inspect(file);
        SheetMeta meta = inspection.sheets().get(0);
        assertEquals("DATE", meta.inferredTypes().get("基准日期"));
        assertEquals("DATE", meta.inferredTypes().get("次日"));
        assertEquals("2026-05-10", meta.sampleRows().get(0).get("基准日期"));
        assertEquals("2026-05-11", meta.sampleRows().get(0).get("次日"));
    }

    @Test
    void rejectsDanglingSymlinkInResolveSafePath() throws IOException {
        Path baseDir = Files.createDirectories(tempDir.resolve("sym-uploads"));
        Path link = baseDir.resolve("dangling.xlsx");
        Path missingTarget = tempDir.resolve("does-not-exist.xlsx");
        try {
            Files.createSymbolicLink(link, missingTarget);
        } catch (UnsupportedOperationException | IOException ex) {
            Assumptions.assumeTrue(false, "当前环境不支持创建符号链接: " + ex.getMessage());
        }
        assertThrows(SecurityException.class, () -> service.resolveSafePath(baseDir, "dangling.xlsx"));
    }

    @Test
    void controllerRejectsBareExtensionSanitizesControlCharsAndPreservesDbRowOnDeleteFailure() throws IOException {
        Path uploadDir = Files.createDirectories(tempDir.resolve("ctrl-uploads"));
        var controller = new AgentAttachmentController(attachmentStore, service, OBJECT_MAPPER, uploadDir.toString());
        var principal = new AccountPrincipal(
                USER_A, "v", "alice", "h", true, List.of(new SimpleGrantedAuthority("agent.copilot.use")));
        Authentication auth = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());

        // Bare extension rejected
        MockMultipartFile bareExt = new MockMultipartFile(
                "file", ".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "data".getBytes(StandardCharsets.UTF_8));
        var bareResp = controller.upload(bareExt, null, auth);
        assertEquals(HttpStatus.BAD_REQUEST, bareResp.getStatusCode());

        // Control chars and directory prefix stripped on valid CSV upload
        MockMultipartFile ctrlCsv = new MockMultipartFile(
                "file", "..\\dir\\demo\0\r\n.csv", "text/csv", "id,name\n1,alice\n".getBytes(StandardCharsets.UTF_8));
        var okResp = controller.upload(ctrlCsv, null, auth);
        assertEquals(HttpStatus.CREATED, okResp.getStatusCode());
        assertEquals("demo.csv", okResp.getBody().get("fileName"));

        // Cleanup keeps DB row when disk deletion fails (non-empty directory blocks Files.deleteIfExists)
        Path userDir = Files.createDirectories(uploadDir.resolve(String.valueOf(USER_A)));
        Path blockerDir = Files.createDirectories(userDir.resolve("blocker.csv"));
        Files.writeString(blockerDir.resolve("keep.txt"), "x", StandardCharsets.UTF_8);

        AgentAttachment stuck = attachmentStore.create(
                null, USER_A, "blocker.csv", "text/csv", 10L, USER_A + "/blocker.csv",
                null, Instant.now().minus(Duration.ofHours(2)));

        Path deletableFile = userDir.resolve("gone.csv");
        Files.writeString(deletableFile, "a\n1\n", StandardCharsets.UTF_8);
        AgentAttachment deletable = attachmentStore.create(
                null, USER_A, "gone.csv", "text/csv", 4L, USER_A + "/gone.csv",
                null, Instant.now().minus(Duration.ofHours(2)));

        controller.cleanupExpiredAttachments();

        assertTrue(attachmentStore.findById(stuck.id(), USER_A).isPresent());
        assertTrue(Files.exists(blockerDir));
        assertTrue(attachmentStore.findById(deletable.id(), USER_A).isEmpty());
        assertFalse(Files.exists(deletableFile));
    }

    @Test
    void imageAttachmentUploadInspectsDimensionsReadsContentAndEnforcesOwnership() throws IOException {
        Path uploadDir = Files.createDirectories(tempDir.resolve("image-uploads"));
        var controller = new AgentAttachmentController(attachmentStore, service, OBJECT_MAPPER, uploadDir.toString());
        var principal = new AccountPrincipal(
                USER_A, "v", "alice", "h", true, List.of(new SimpleGrantedAuthority("agent.copilot.use")));
        Authentication auth = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        var otherPrincipal = new AccountPrincipal(
                USER_B, "v", "bob", "h", true, List.of(new SimpleGrantedAuthority("agent.copilot.use")));
        Authentication otherAuth = new UsernamePasswordAuthenticationToken(otherPrincipal, null, otherPrincipal.getAuthorities());

        byte[] png = pngBytes(48, 32);
        MockMultipartFile file = new MockMultipartFile("file", "screen.png", "image/png", png);
        var resp = controller.upload(file, null, auth);
        assertEquals(HttpStatus.CREATED, resp.getStatusCode());
        assertNotNull(resp.getBody());
        assertEquals("image", resp.getBody().get("kind"));
        assertEquals(48, resp.getBody().get("width"));
        assertEquals(32, resp.getBody().get("height"));
        assertEquals("image/png", resp.getBody().get("contentType"));
        long attachmentId = ((Number) resp.getBody().get("id")).longValue();

        var meta = controller.metadata(attachmentId, auth);
        assertEquals(HttpStatus.OK, meta.getStatusCode());
        assertEquals("image", meta.getBody().get("kind"));
        assertEquals("screen.png", meta.getBody().get("fileName"));

        var content = controller.content(attachmentId, auth);
        assertEquals(HttpStatus.OK, content.getStatusCode());
        assertNotNull(content.getHeaders().getContentType());
        assertEquals("image/png", content.getHeaders().getContentType().toString());
        assertArrayEquals(png, content.getBody().getInputStream().readAllBytes());

        // Other users cannot read metadata or image content.
        assertThrows(ResponseStatusException.class, () -> controller.metadata(attachmentId, otherAuth));
        assertThrows(ResponseStatusException.class, () -> controller.content(attachmentId, otherAuth));

        // Fake image extension rejected by magic byte validation and leaves no attachment row.
        MockMultipartFile fake = new MockMultipartFile("file", "fake.png", "image/png", "<html>not an image</html>".getBytes(StandardCharsets.UTF_8));
        var fakeResp = controller.upload(fake, null, auth);
        assertEquals(HttpStatus.BAD_REQUEST, fakeResp.getStatusCode());
        assertTrue(String.valueOf(fakeResp.getBody().get("error")).contains("图片"));

        // Extension/content mismatch rejected.
        MockMultipartFile mismatch = new MockMultipartFile("file", "shot.jpg", "image/jpeg", png);
        var mismatchResp = controller.upload(mismatch, null, auth);
        assertEquals(HttpStatus.BAD_REQUEST, mismatchResp.getStatusCode());

        // Oversized image rejected at 10MB limit.
        byte[] oversized = new byte[10 * 1024 * 1024 + 1];
        MockMultipartFile big = new MockMultipartFile("file", "big.png", "image/png", oversized);
        var bigResp = controller.upload(big, null, auth);
        assertEquals(HttpStatus.BAD_REQUEST, bigResp.getStatusCode());
        assertTrue(String.valueOf(bigResp.getBody().get("error")).contains("10MB"));

        // Non-image attachment content endpoint is rejected.
        AgentAttachment document = attachmentStore.create(
                null, USER_A, "demo.csv", "text/csv", 10L, USER_A + "/demo.csv", null,
                Instant.now().plus(Duration.ofHours(1)));
        assertThrows(ResponseStatusException.class, () -> controller.content(document.id(), auth));

        // Expired image metadata is not downloadable.
        AgentAttachment expired = attachmentStore.create(
                null, USER_A, "old.png", "image/png", png.length, USER_A + "/old.png",
                "{\"kind\":\"image\",\"format\":\"png\",\"contentType\":\"image/png\",\"width\":48,\"height\":32}",
                Instant.now().minus(Duration.ofMinutes(1)));
        assertThrows(ResponseStatusException.class, () -> controller.metadata(expired.id(), auth));
    }

    private static byte[] pngBytes(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(22, 119, 255));
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

}
