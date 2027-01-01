package com.example.governance.askdata.chat;

import com.example.governance.askdata.chat.AskDataChatOrchestrator.ChatRequest;
import com.example.governance.askdata.chat.AskDataSessionStore.MessageView;
import com.example.governance.askdata.chat.AskDataSessionStore.ResultPreview;
import com.example.governance.askdata.chat.AskDataSessionStore.SessionView;
import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataQueryExecutor.QueryExecutionResult;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.engine.ChartRecommender.ColumnMeta;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** REST and SSE endpoints for AskData target discovery, session history, streaming Q&A, feedback, and Excel export. */
@RestController
@RequestMapping("/api/askdata")
public class AskDataChatController {

    private static final long SSE_TIMEOUT_MS = 120_000L;
    private static final int EXPORT_MAX_ROWS = AskDataSqlValidator.MAX_EXPORT_ROWS;
    private static final int MAX_QUESTION_LENGTH = 2000;
    private static final Set<String> VALID_TARGET_TYPES = Set.of("BI_DATASET", "DATA_SOURCE");
    private static final int MAX_COL_WIDTH = 44;
    private static final int MIN_COL_WIDTH = 10;
    private static final Pattern INVALID_FILE_CHARS = Pattern.compile("[\\\\/:*?\"<>|]");
    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    public record DataSourceTarget(long id, String name, String type, String database) {}

    public record ChatModelOption(long id, String name, String modelName, boolean isDefault, String modelType) {}

    public record TargetsResponse(
            List<TreeNode> datasets,
            List<DataSourceTarget> dataSources,
            List<ChatModelOption> chatModels) {}

    public record TableTarget(String schema, String name, String type, String fullName) {}

    public record SaveSessionRequest(
            String title,
            String targetType,
            Long targetId,
            List<String> tables,
            Long modelId) {}

    public record FeedbackRequest(String feedback, String note) {}

    private final AskDataSessionStore sessionStore;
    private final AskDataChatOrchestrator orchestrator;
    private final AskDataQueryExecutor queryExecutor;
    private final AskDataModelStore modelStore;
    private final BiDatasetGroupStore biDatasetGroupStore;
    private final DataSourceStore dataSourceStore;
    private final DatabaseInspector databaseInspector;
    private final ObjectMapper mapper;
    private final AuditLog audit;
    private final ExecutorService sseExecutor;

    public AskDataChatController(
            AskDataSessionStore sessionStore,
            AskDataChatOrchestrator orchestrator,
            AskDataQueryExecutor queryExecutor,
            AskDataModelStore modelStore,
            BiDatasetGroupStore biDatasetGroupStore,
            DataSourceStore dataSourceStore,
            DatabaseInspector databaseInspector,
            ObjectMapper mapper,
            AuditLog audit) {
        this.sessionStore = sessionStore;
        this.orchestrator = orchestrator;
        this.queryExecutor = queryExecutor;
        this.modelStore = modelStore;
        this.biDatasetGroupStore = biDatasetGroupStore;
        this.dataSourceStore = dataSourceStore;
        this.databaseInspector = databaseInspector;
        this.mapper = mapper;
        this.audit = audit;
        this.sseExecutor = new ThreadPoolExecutor(
                4,
                16,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(64),
                runnable -> {
                    Thread t = new Thread(runnable, "askdata-sse");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdownExecutor() {
        sseExecutor.shutdownNow();
    }

    @GetMapping("/targets")
    public TargetsResponse listTargets(Authentication auth) {
        principal(auth);
        List<TreeNode> datasets = biDatasetGroupStore == null ? List.of() : biDatasetGroupStore.listTree(null);
        List<DataSourceTarget> sources = dataSourceStore.list().stream()
                .map(e -> {
                    DataSourceDefinition d = e.definition();
                    return new DataSourceTarget(e.id(), d.name(), d.type(), d.database());
                })
                .toList();
        List<ChatModelOption> models = modelStore.listEnabledChatCapable().stream()
                .map(m -> new ChatModelOption(m.id(), m.name(), m.modelName(), m.isDefault(), m.modelType()))
                .toList();
        return new TargetsResponse(datasets, sources, models);
    }

    @GetMapping("/targets/sources/{id}/tables")
    public List<TableTarget> listSourceTables(@PathVariable long id, Authentication auth) {
        principal(auth);
        DataSourceDefinition def = dataSourceStore.find(id)
                .orElseThrow(() -> new EmptyResultDataAccessException(1));
        try {
            String password = dataSourceStore.passwordForExecution(id);
            return databaseInspector.tables(def, password, null, null).stream()
                    .map(t -> {
                        String fullName = (t.schema() != null && !t.schema().isBlank())
                                ? t.schema() + "." + t.name()
                                : t.name();
                        return new TableTarget(t.schema(), t.name(), t.type(), fullName);
                    })
                    .toList();
        } catch (GeneralSecurityException | DatabaseInspector.InspectionException ex) {
            throw new IllegalStateException(
                    AskDataQueryExecutor.sanitizeErrorMessage("读取数据源表列表失败: " + ex.getMessage(), List.of(def)));
        }
    }

    @GetMapping("/sessions")
    public List<SessionView> listSessions(
            @RequestParam(required = false) String keyword,
            Authentication auth) {
        return sessionStore.list(principal(auth).id(), keyword);
    }

    @PostMapping("/sessions")
    public ResponseEntity<SessionView> createSession(
            @RequestBody(required = false) SaveSessionRequest req,
            Authentication auth) {
        if (req == null || req.targetId() == null) {
            throw new IllegalArgumentException("会话目标不能为空");
        }
        long uid = principal(auth).id();
        SessionView created = sessionStore.create(
                uid, req.title(), req.targetType(), req.targetId(), req.tables(), req.modelId());
        audit.success(auth, "askdata.chat.session_create", "askdata_session", created.id());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/sessions/{id}")
    public SessionView updateSession(
            @PathVariable long id,
            @RequestBody(required = false) SaveSessionRequest req,
            Authentication auth) {
        if (req == null) {
            throw new IllegalArgumentException("更新参数不能为空");
        }
        long uid = principal(auth).id();
        SessionView updated = sessionStore.update(
                id, uid, req.title(), req.targetType(), req.targetId(), req.tables(), req.modelId());
        audit.success(auth, "askdata.chat.session_update", "askdata_session", id);
        return updated;
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> deleteSession(@PathVariable long id, Authentication auth) {
        sessionStore.delete(id, principal(auth).id());
        audit.success(auth, "askdata.chat.session_delete", "askdata_session", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sessions/{id}/messages")
    public List<MessageView> listSessionMessages(@PathVariable long id, Authentication auth) {
        return sessionStore.listMessages(id, principal(auth).id());
    }

    @PostMapping(path = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(
            @RequestBody(required = false) ChatRequest req,
            Authentication auth) {
        AccountPrincipal user = principal(auth);
        if (req == null || req.question() == null || req.question().isBlank()) {
            throw new IllegalArgumentException("提问内容不能为空");
        }
        if (req.question().trim().length() > MAX_QUESTION_LENGTH) {
            throw new IllegalArgumentException("提问内容不能超过 " + MAX_QUESTION_LENGTH + " 个字符");
        }
        SessionView ownedSession = null;
        if (req.sessionId() != null) {
            if (req.sessionId() < 1) {
                throw new IllegalArgumentException("会话 ID 无效");
            }
            ownedSession = sessionStore.findOwned(req.sessionId(), user.id())
                    .orElseThrow(() -> new EmptyResultDataAccessException(1));
        } else {
            if (req.targetType() == null || req.targetType().isBlank()) {
                throw new IllegalArgumentException("查询目标类型不能为空");
            }
            String normTarget = req.targetType().trim().toUpperCase(Locale.ROOT);
            if (!VALID_TARGET_TYPES.contains(normTarget)) {
                throw new IllegalArgumentException("不支持的查询目标类型: " + req.targetType());
            }
            if (req.targetId() == null || req.targetId() < 1) {
                throw new IllegalArgumentException("查询目标 ID 无效");
            }
        }
        final String effectiveTargetType = (req.targetType() != null && !req.targetType().isBlank())
                ? req.targetType().trim().toUpperCase(Locale.ROOT)
                : ownedSession.targetType();
        final long effectiveTargetId = req.targetId() != null ? req.targetId() : ownedSession.targetId();

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> {
            closed.set(true);
            emitter.complete();
        });
        emitter.onError(ex -> closed.set(true));

        try {
            sseExecutor.execute(() -> {
                try {
                    MessageView result = orchestrator.run(
                            req,
                            user.id(),
                            user.getUsername(),
                            (event, data) -> sendSse(emitter, closed, event, data));
                    if ("SUCCESS".equals(result.status())) {
                        audit.success(auth, "askdata.chat.ask", "askdata_message", result.id());
                    } else {
                        audit.failure(auth, "askdata.chat.ask", "askdata_message", Long.toString(result.id()), result.status());
                    }
                    if (!closed.get()) {
                        emitter.complete();
                    }
                } catch (Exception ex) {
                    String safeErr = sanitizeAsyncError(ex, effectiveTargetType, effectiveTargetId);
                    audit.failure(
                            auth,
                            "askdata.chat.ask",
                            "askdata_session",
                            req.sessionId() == null ? "new" : Long.toString(req.sessionId()),
                            safeErr);
                    if (!closed.get()) {
                        sendSse(emitter, closed, "error", Map.of(
                                "code", "LLM_ERROR",
                                "message", safeErr));
                        try {
                            emitter.complete();
                        } catch (Exception ignored) {
                            // Emitter already closed.
                        }
                    }
                }
            });
        } catch (RejectedExecutionException ex) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "当前问数并发请求过多，请稍后重试");
        }
        return emitter;
    }

    @PostMapping("/messages/{id}/feedback")
    public MessageView submitFeedback(
            @PathVariable long id,
            @RequestBody(required = false) FeedbackRequest req,
            Authentication auth) {
        if (req == null) {
            throw new IllegalArgumentException("反馈参数不能为空");
        }
        MessageView updated = sessionStore.submitFeedback(id, principal(auth).id(), req.feedback(), req.note());
        audit.success(auth, "askdata.chat.feedback", "askdata_message", id);
        return updated;
    }

    @GetMapping("/messages/{id}/export")
    public ResponseEntity<byte[]> exportMessageExcel(@PathVariable long id, Authentication auth) {
        long uid = principal(auth).id();
        MessageView msg = sessionStore.findOwnedMessage(id, uid)
                .orElseThrow(() -> new EmptyResultDataAccessException(1));

        List<ColumnMeta> columns = List.of();
        List<Map<String, Object>> rows = List.of();

        String sql = msg.effectiveSql();
        if (sql != null && !sql.isBlank()) {
            try {
                BiDialect dialect = queryExecutor.resolveDialect(msg.targetType(), msg.targetId());
                AskDataSqlValidator.validateReadOnly(sql, dialect);
                QueryExecutionResult fresh = queryExecutor.executeForExport(
                        msg.targetType(), msg.targetId(), sql, EXPORT_MAX_ROWS);
                columns = fresh.columns();
                rows = fresh.rows();
            } catch (RuntimeException ex) {
                // Fall back to stored preview if target is temporarily unavailable.
            }
        }
        if (columns.isEmpty() && msg.resultPreview() != null) {
            ResultPreview preview = msg.resultPreview();
            columns = preview.columns() == null ? List.of() : preview.columns();
            rows = preview.rows() == null ? List.of() : preview.rows();
        }
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("该消息暂无可导出的查询结果");
        }

        byte[] bytes = buildExcelBytes(columns, rows);
        audit.success(auth, "askdata.chat.export", "askdata_message", id);

        String baseTitle = (msg.question() == null || msg.question().isBlank())
                ? "askdata-export-" + id
                : INVALID_FILE_CHARS.matcher(msg.question().trim()).replaceAll("_");
        if (baseTitle.length() > 40) {
            baseTitle = baseTitle.substring(0, 40);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(XLSX_MEDIA_TYPE);
        headers.setContentDisposition(
                ContentDisposition.attachment()
                        .filename(baseTitle + ".xlsx", StandardCharsets.UTF_8)
                        .build());
        headers.setContentLength(bytes.length);
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    private void sendSse(SseEmitter emitter, AtomicBoolean closed, String event, Object data) {
        if (closed.get()) {
            return;
        }
        try {
            String json = mapper.writeValueAsString(data);
            emitter.send(SseEmitter.event().name(event).data(json, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ex) {
            closed.set(true);
        }
    }

    private static byte[] buildExcelBytes(List<ColumnMeta> columns, List<Map<String, Object>> rows) {
        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("问数结果");
            CellStyle headerStyle = createHeaderStyle(workbook);
            int[] widths = new int[columns.size()];

            Row header = sheet.createRow(0);
            for (int c = 0; c < columns.size(); c++) {
                String name = columns.get(c).name();
                Cell cell = header.createCell(c);
                cell.setCellValue(name);
                cell.setCellStyle(headerStyle);
                widths[c] = Math.max(MIN_COL_WIDTH, displayLength(name));
            }

            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                Map<String, Object> rowData = rows.get(r);
                for (int c = 0; c < columns.size(); c++) {
                    Object val = rowData == null ? null : rowData.get(columns.get(c).name());
                    Cell cell = row.createCell(c);
                    int len = writeCellValue(cell, val);
                    if (len > widths[c]) {
                        widths[c] = len;
                    }
                }
            }

            for (int c = 0; c < widths.length; c++) {
                int bounded = Math.min(MAX_COL_WIDTH, Math.max(MIN_COL_WIDTH, widths[c] + 3));
                sheet.setColumnWidth(c, bounded * 256);
            }

            workbook.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("生成 Excel 导出文件失败", ex);
        }
    }

    private static CellStyle createHeaderStyle(XSSFWorkbook workbook) {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderBottom(BorderStyle.THIN);
        return style;
    }

    private static int writeCellValue(Cell cell, Object val) {
        if (val == null) {
            cell.setBlank();
            return 0;
        }
        if (val instanceof Number num) {
            double d = num.doubleValue();
            if (Double.isFinite(d)) {
                cell.setCellValue(d);
                return num.toString().length();
            }
        }
        if (val instanceof Boolean b) {
            cell.setCellValue(b);
            return 5;
        }
        String text = neutralizeFormula(String.valueOf(val));
        if (text.length() > 32767) {
            text = text.substring(0, 32767);
        }
        cell.setCellValue(text);
        return displayLength(text);
    }

    private static String neutralizeFormula(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        char first = text.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + text;
        }
        return text;
    }

    private String sanitizeAsyncError(Exception ex, String targetType, long targetId) {
        if (ex instanceof IllegalArgumentException || ex instanceof IllegalStateException) {
            List<DataSourceDefinition> defs = List.of();
            try {
                defs = queryExecutor.resolveSourceDefinitions(targetType, targetId);
            } catch (RuntimeException ignored) {
                // Best-effort source definition resolution for sanitization.
            }
            return AskDataQueryExecutor.sanitizeErrorMessage(ex.getMessage(), defs);
        }
        return "智能问数请求处理失败";
    }

    private static int displayLength(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int len = 0;
        for (int i = 0; i < text.length(); i++) {
            len += text.charAt(i) > 127 ? 2 : 1;
        }
        return len;
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Map<String, String>> notFound(EmptyResultDataAccessException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "会话、消息或数据源不存在"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", safeMessage(ex.getMessage(), "请求参数无效")));
    }

    @ExceptionHandler({IllegalStateException.class, DataIntegrityViolationException.class})
    ResponseEntity<Map<String, String>> conflict(RuntimeException ex) {
        String message = ex instanceof IllegalStateException
                ? safeMessage(ex.getMessage(), "操作失败")
                : "操作与现有数据冲突";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", message));
    }

    private static AccountPrincipal principal(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return principal;
    }

    private static String safeMessage(String message, String fallback) {
        return (message == null || message.isBlank()) ? fallback : message;
    }
}
