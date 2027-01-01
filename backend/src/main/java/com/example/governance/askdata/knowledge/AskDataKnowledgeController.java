package com.example.governance.askdata.knowledge;

import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataQueryExecutor.QueryExecutionResult;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.engine.ChartRecommender;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.DirSortItem;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.Directory;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.KnowledgeItem;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.PagedKnowledgeItems;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.SaveKnowledgeRequest;
import com.example.governance.askdata.model.AskDataModelModels;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.askdata.rag.AskDataRagPipeline.ReindexSummary;
import com.example.governance.askdata.rag.AskDataRagPipeline.RetrievalResult;
import com.example.governance.askdata.rag.VectorIndexStore;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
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
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** REST API for AskData knowledge directories, items, document import, reindexing, SQL validation, and RAG debug. */
@RestController
@RequestMapping("/api/askdata/knowledge")
public class AskDataKnowledgeController {

    private static final long MAX_IMPORT_BYTES = 2L * 1024L * 1024L;
    private static final int SQL_TEST_MAX_ROWS = 20;

    public record SaveDirRequest(String name, Long parentId) {}

    public record BatchDeleteRequest(List<Long> ids) {}

    public record TestSqlRequest(String sqlText, String scopeType, Long scopeId) {}

    public record SqlTestResult(
            boolean valid,
            String message,
            List<String> columns,
            List<Map<String, Object>> rows) {}

    public record RetrievalDebugRequest(String query, String scopeType, Long scopeId, Integer topN) {}

    public record DataSourceTarget(long id, String name, String type, String database) {}

    public record KnowledgeTargetsResponse(List<TreeNode> datasets, List<DataSourceTarget> dataSources) {}

    private final AskDataKnowledgeDirStore dirStore;
    private final AskDataKnowledgeStore kbStore;
    private final AskDataRagPipeline ragPipeline;
    private final VectorIndexStore vectorIndex;
    private final DataSourceStore dataSourceStore;
    private final BiDatasetGroupStore biDatasetGroupStore;
    private final AskDataSqlValidator sqlValidator;
    private final AskDataQueryExecutor queryExecutor;
    private final AuditLog audit;

    @Autowired
    public AskDataKnowledgeController(
            AskDataKnowledgeDirStore dirStore,
            AskDataKnowledgeStore kbStore,
            AskDataRagPipeline ragPipeline,
            VectorIndexStore vectorIndex,
            DataSourceStore dataSourceStore,
            @Nullable BiDatasetGroupStore biDatasetGroupStore,
            AskDataSqlValidator sqlValidator,
            AskDataQueryExecutor queryExecutor,
            AuditLog audit) {
        this.dirStore = dirStore;
        this.kbStore = kbStore;
        this.ragPipeline = ragPipeline;
        this.vectorIndex = vectorIndex;
        this.dataSourceStore = dataSourceStore;
        this.biDatasetGroupStore = biDatasetGroupStore;
        this.sqlValidator = sqlValidator;
        this.queryExecutor = queryExecutor;
        this.audit = audit;
    }

    public AskDataKnowledgeController(
            AskDataKnowledgeDirStore dirStore,
            AskDataKnowledgeStore kbStore,
            AskDataRagPipeline ragPipeline,
            VectorIndexStore vectorIndex,
            DataSourceStore dataSourceStore,
            AskDataSqlValidator sqlValidator,
            AskDataQueryExecutor queryExecutor,
            AuditLog audit) {
        this(
                dirStore,
                kbStore,
                ragPipeline,
                vectorIndex,
                dataSourceStore,
                null,
                sqlValidator,
                queryExecutor,
                audit);
    }

    public AskDataKnowledgeController(
            AskDataKnowledgeDirStore dirStore,
            AskDataKnowledgeStore kbStore,
            AskDataRagPipeline ragPipeline,
            VectorIndexStore vectorIndex,
            DataSourceStore dataSourceStore,
            ExecutionDataSourceProvider dataSourceProvider,
            ObjectStore objectStore,
            DataMaskingService masking,
            AuditLog audit) {
        this(
                dirStore,
                kbStore,
                ragPipeline,
                vectorIndex,
                dataSourceStore,
                null,
                new AskDataSqlValidator(),
                AskDataQueryExecutor.forDataSourceOnly(dataSourceStore, dataSourceProvider, objectStore, masking),
                audit);
    }

    @GetMapping("/targets")
    public KnowledgeTargetsResponse listTargets() {
        List<TreeNode> datasets = biDatasetGroupStore == null ? List.of() : biDatasetGroupStore.listTree(null);
        List<DataSourceTarget> dataSources = dataSourceStore.list().stream()
                .map(e -> {
                    DataSourceDefinition d = e.definition();
                    return new DataSourceTarget(e.id(), d.name(), d.type(), d.database());
                })
                .toList();
        return new KnowledgeTargetsResponse(datasets, dataSources);
    }

    @GetMapping("/dirs")
    public List<Directory> listDirs() {
        return dirStore.list();
    }

    @PostMapping("/dirs")
    public ResponseEntity<Map<String, Object>> createDir(
            @RequestBody(required = false) SaveDirRequest req,
            Authentication auth) {
        if (req == null) {
            throw new IllegalArgumentException("目录参数不能为空");
        }
        long id = dirStore.create(req.name(), req.parentId(), userId(auth));
        audit.success(auth, "askdata.knowledge_dir.create", "askdata_knowledge_dir", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/dirs/{id}")
    public ResponseEntity<Void> renameDir(
            @PathVariable long id,
            @RequestBody(required = false) SaveDirRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("目录名称不能为空");
        }
        dirStore.rename(id, req.name());
        audit.success(auth, "askdata.knowledge_dir.update", "askdata_knowledge_dir", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/dirs/{id}")
    public ResponseEntity<Void> deleteDir(@PathVariable long id, Authentication auth) {
        userId(auth);
        dirStore.delete(id);
        audit.success(auth, "askdata.knowledge_dir.delete", "askdata_knowledge_dir", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/dirs/sort")
    public ResponseEntity<Void> sortDirs(
            @RequestBody(required = false) List<DirSortItem> items,
            Authentication auth) {
        userId(auth);
        dirStore.sort(items);
        audit.success(auth, "askdata.knowledge_dir.sort", "askdata_knowledge_dir", "sort");
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public PagedKnowledgeItems list(
            @RequestParam(required = false) Long dirId,
            @RequestParam(required = false) String itemType,
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) String indexStatus,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return kbStore.list(dirId, itemType, scopeType, indexStatus, enabled, keyword, page, size);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody(required = false) SaveKnowledgeRequest req,
            Authentication auth) {
        long id = kbStore.create(req, userId(auth));
        ragPipeline.reindexItem(id);
        audit.success(auth, "askdata.knowledge.create", "askdata_knowledge", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(
            @PathVariable long id,
            @RequestBody(required = false) SaveKnowledgeRequest req,
            Authentication auth) {
        userId(auth);
        kbStore.update(id, req);
        ragPipeline.reindexItem(id);
        audit.success(auth, "askdata.knowledge.update", "askdata_knowledge", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        kbStore.find(id).orElseThrow(() -> new EmptyResultDataAccessException(1));
        kbStore.deleteBatch(List.of(id));
        vectorIndex.removeItems(List.of(id));
        audit.success(auth, "askdata.knowledge.delete", "askdata_knowledge", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/batch-delete")
    public ResponseEntity<Void> batchDelete(
            @RequestBody(required = false) BatchDeleteRequest req,
            Authentication auth) {
        userId(auth);
        List<Long> ids = req == null || req.ids() == null
                ? List.of()
                : req.ids().stream().filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) {
            kbStore.deleteBatch(ids);
            vectorIndex.removeItems(ids);
        }
        audit.success(auth, "askdata.knowledge.delete", "askdata_knowledge", "batch:" + ids.size());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/import-doc")
    public ResponseEntity<Map<String, Object>> importDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) Long dirId,
            @RequestParam(required = false) String title,
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) Long scopeId,
            @RequestParam(required = false) String scopeName,
            @RequestParam(required = false) Integer chunkSize,
            @RequestParam(required = false) Integer chunkOverlap,
            Authentication auth) {
        long uid = userId(auth);
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要导入的文档文件");
        }
        if (file.getSize() > MAX_IMPORT_BYTES) {
            throw new IllegalArgumentException("文档大小不能超过 2MB");
        }
        String filename = file.getOriginalFilename();
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException("文档文件名不能为空，仅支持 .md 或 .txt 文本文件");
        }
        String lower = filename.trim().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".md") && !lower.endsWith(".markdown") && !lower.endsWith(".txt")) {
            throw new IllegalArgumentException("仅支持导入 .md 或 .txt 文本文件");
        }
        String content = readUtf8Content(file);
        if (content.isBlank()) {
            throw new IllegalArgumentException("文档内容不能为空");
        }
        String effectiveTitle = resolveDocumentTitle(title, filename);
        var req = new SaveKnowledgeRequest(
                dirId,
                "DOCUMENT",
                effectiveTitle,
                content,
                List.of(),
                null,
                scopeType,
                scopeId,
                scopeName,
                chunkSize,
                chunkOverlap,
                "DOC_IMPORT",
                true);
        long id = kbStore.create(req, uid);
        ragPipeline.reindexItem(id);
        KnowledgeItem created = kbStore.find(id).orElseThrow(() -> new EmptyResultDataAccessException(1));
        audit.success(auth, "askdata.knowledge.import", "askdata_knowledge", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", id,
                "chunkCount", created.chunkCount(),
                "indexStatus", created.indexStatus()));
    }

    @PostMapping("/{id}/reindex")
    public KnowledgeItem reindexItem(@PathVariable long id, Authentication auth) {
        userId(auth);
        ragPipeline.reindexItem(id);
        KnowledgeItem item = kbStore.find(id).orElseThrow(() -> new EmptyResultDataAccessException(1));
        audit.success(auth, "askdata.knowledge.reindex", "askdata_knowledge", id);
        return item;
    }

    @PostMapping("/reindex-all")
    public ReindexSummary reindexAll(Authentication auth) {
        userId(auth);
        ReindexSummary summary = ragPipeline.reindexAll();
        audit.success(auth, "askdata.knowledge.reindex_all", "askdata_knowledge", "all");
        return summary;
    }

    @PostMapping("/test-sql")
    public SqlTestResult testSql(@RequestBody(required = false) TestSqlRequest req) {
        if (req == null || req.sqlText() == null || req.sqlText().isBlank()) {
            return new SqlTestResult(false, "SQL 语句不能为空", List.of(), List.of());
        }
        boolean hasExecutionScope = req.scopeId() != null
                && ("DATA_SOURCE".equalsIgnoreCase(req.scopeType()) || "BI_DATASET".equalsIgnoreCase(req.scopeType()));
        if (hasExecutionScope) {
            try {
                QueryExecutionResult result = queryExecutor.execute(
                        req.scopeType(), req.scopeId(), req.sqlText(), SQL_TEST_MAX_ROWS);
                List<String> columns = result.columns().stream()
                        .map(ChartRecommender.ColumnMeta::name)
                        .toList();
                return new SqlTestResult(
                        true,
                        "SQL 校验及预览执行成功，返回 " + result.rowCount() + " 行",
                        columns,
                        result.rows());
            } catch (SecurityException | IllegalArgumentException ex) {
                return new SqlTestResult(false, safeMessage(ex.getMessage(), "SQL 只读校验失败"), List.of(), List.of());
            } catch (Exception ex) {
                List<DataSourceDefinition> defs = safeResolveSourceDefs(req.scopeType(), req.scopeId());
                return new SqlTestResult(
                        false,
                        AskDataQueryExecutor.sanitizeErrorMessage(ex.getMessage(), defs),
                        List.of(),
                        List.of());
            }
        }
        try {
            sqlValidator.validate(req.sqlText(), BiDialect.MYSQL, SQL_TEST_MAX_ROWS);
            return new SqlTestResult(true, "SQL 语法及只读校验通过", List.of(), List.of());
        } catch (SecurityException | IllegalArgumentException ex) {
            return new SqlTestResult(false, safeMessage(ex.getMessage(), "SQL 只读校验失败"), List.of(), List.of());
        }
    }

    @PostMapping("/retrieval-debug")
    public RetrievalResult retrievalDebug(@RequestBody(required = false) RetrievalDebugRequest req) {
        if (req == null || req.query() == null || req.query().isBlank()) {
            throw new IllegalArgumentException("请输入检索测试问题");
        }
        return ragPipeline.retrieve(req.query().trim(), req.scopeType(), req.scopeId(), req.topN());
    }

    private static String readUtf8Content(MultipartFile file) {
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("读取导入文档失败: " + safeMessage(ex.getMessage(), "文件不可读"));
        }
        if (bytes.length > MAX_IMPORT_BYTES) {
            throw new IllegalArgumentException("文档大小不能超过 2MB");
        }
        String text;
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            text = decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("仅支持 UTF-8 编码的文本/Markdown 文件");
        }
        if (text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("文档包含非法空字符，仅支持纯文本/Markdown 文件");
        }
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text.trim();
    }

    private static String resolveDocumentTitle(String requestedTitle, String filename) {
        if (requestedTitle != null && !requestedTitle.isBlank()) {
            return AskDataModelModels.truncate(requestedTitle.trim(), 255);
        }
        if (filename != null && !filename.isBlank()) {
            String base = filename.trim();
            int slash = Math.max(base.lastIndexOf('/'), base.lastIndexOf('\\'));
            if (slash >= 0) {
                base = base.substring(slash + 1);
            }
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
            if (!base.isBlank()) {
                return AskDataModelModels.truncate(base.trim(), 255);
            }
        }
        return "导入参考文档";
    }

    private List<DataSourceDefinition> safeResolveSourceDefs(String scopeType, Long scopeId) {
        if (scopeId == null) {
            return List.of();
        }
        try {
            List<DataSourceDefinition> defs = queryExecutor.resolveSourceDefinitions(scopeType, scopeId);
            if (!defs.isEmpty()) {
                return defs;
            }
        } catch (RuntimeException ignored) {
            // Fall back to direct lookup for DATA_SOURCE below.
        }
        if ("DATA_SOURCE".equalsIgnoreCase(scopeType)) {
            return dataSourceStore.find(scopeId).map(List::of).orElse(List.of());
        }
        return List.of();
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Map<String, String>> notFound(EmptyResultDataAccessException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "知识目录或条目不存在"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", safeMessage(ex.getMessage(), "请求参数无效")));
    }

    @ExceptionHandler({IllegalStateException.class, DataIntegrityViolationException.class})
    ResponseEntity<Map<String, String>> conflict(RuntimeException ex) {
        String message = ex instanceof IllegalStateException
                ? safeMessage(ex.getMessage(), "操作与现有数据冲突")
                : "操作与现有数据冲突";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", message));
    }

    private static long userId(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return principal.id();
    }

    private static String safeMessage(String message, String fallback) {
        return (message == null || message.isBlank()) ? fallback : message;
    }
}
