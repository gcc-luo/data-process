package com.example.governance.bi.dataset;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetDetail;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewRequest;
import com.example.governance.bi.dataset.BiDatasetModels.PreviewResult;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.TreeNode;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.bi.engine.BiSqlGuard;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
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

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REST API for BI dataset folders, definitions, metadata inspection, and query preview. */
@RestController
@RequestMapping("/api/bi/datasets")
public class BiDatasetController {

    public record FolderRequest(Long parentId, String name) {}
    public record SourceSummary(long id, String name, String type, String database) {}
    public record ParseSqlFieldsRequest(Long sourceId, String sqlText, List<SqlParam> sqlParams, Map<String, String> paramValues) {}
    public record CalcFieldValidateRequest(String expression, List<DatasetField> fields) {}

    private final BiDatasetGroupStore groups;
    private final BiDatasetStore datasets;
    private final BiQueryEngine engine;
    private final DataSourceStore dataSources;
    private final DatabaseInspector inspector;
    private final AuditLog audit;

    public BiDatasetController(
            BiDatasetGroupStore groups,
            BiDatasetStore datasets,
            BiQueryEngine engine,
            DataSourceStore dataSources,
            DatabaseInspector inspector,
            AuditLog audit) {
        this.groups = groups;
        this.datasets = datasets;
        this.engine = engine;
        this.dataSources = dataSources;
        this.inspector = inspector;
        this.audit = audit;
    }

    @GetMapping("/tree")
    public List<TreeNode> tree(@RequestParam(required = false) String keyword) {
        return groups.listTree(keyword);
    }

    @PostMapping("/folders")
    public ResponseEntity<Map<String, Object>> createFolder(
            @RequestBody(required = false) FolderRequest req,
            Authentication auth) {
        if (req == null) {
            throw new IllegalArgumentException("目录请求不能为空");
        }
        long id = groups.createFolder(req.parentId(), req.name(), userId(auth));
        audit.success(auth, "bi.dataset.folder.create", "bi_dataset_folder", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/folders/{id}")
    public ResponseEntity<Void> updateFolder(
            @PathVariable long id,
            @RequestBody(required = false) FolderRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("目录请求不能为空");
        }
        if (!groups.updateFolder(id, req.parentId(), req.name())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dataset.folder.update", "bi_dataset_folder", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/folders/{id}")
    public ResponseEntity<Void> deleteFolder(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!groups.deleteFolder(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dataset.folder.delete", "bi_dataset_folder", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sources")
    public List<SourceSummary> sources() {
        return dataSources.list().stream()
                .map(entry -> {
                    DataSourceDefinition d = entry.definition();
                    return new SourceSummary(entry.id(), d.name(), d.type(), d.database());
                })
                .toList();
    }

    @GetMapping("/sources/{sourceId}/tables")
    public List<DatabaseInspector.Table> tables(
            @PathVariable long sourceId,
            @RequestParam(required = false) String catalog,
            @RequestParam(required = false) String schema) {
        DataSourceDefinition def = dataSources.find(sourceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return withSourcePassword(
                sourceId,
                password -> inspector.tables(def, password, catalog, schema),
                "读取数据源表列表失败");
    }

    @GetMapping("/sources/{sourceId}/columns")
    public List<DatasetField> columns(
            @PathVariable long sourceId,
            @RequestParam(required = false) String catalog,
            @RequestParam(required = false) String schema,
            @RequestParam String table) {
        DataSourceDefinition def = dataSources.find(sourceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return inspectDbColumns(def, sourceId, catalog, schema, table);
    }

    @GetMapping("/{id}")
    public DatasetDetail detail(@PathVariable long id) {
        return datasets.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody(required = false) SaveDatasetRequest req,
            Authentication auth) {
        long id = datasets.create(req, userId(auth));
        audit.success(auth, "bi.dataset.create", "bi_dataset", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(
            @PathVariable long id,
            @RequestBody(required = false) SaveDatasetRequest req,
            Authentication auth) {
        userId(auth);
        if (!datasets.update(id, req)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dataset.update", "bi_dataset", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!datasets.delete(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dataset.delete", "bi_dataset", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/sync-fields")
    public Map<String, Integer> syncFields(@PathVariable long id, Authentication auth) {
        userId(auth);
        DatasetDetail detail = datasets.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<UnionNode> nodes = BiDatasetModels.flattenNodes(detail.union());
        Map<String, List<DatasetField>> discoveredByNode = new LinkedHashMap<>();
        for (UnionNode node : nodes) {
            List<DatasetField> discovered;
            if ("DB".equalsIgnoreCase(node.tableType())) {
                DataSourceDefinition def = dataSources.find(node.sourceId())
                        .orElseThrow(() -> new IllegalArgumentException("数据源不存在: " + node.sourceId()));
                discovered = inspectDbColumns(
                        def, node.sourceId(), node.catalogName(), node.schemaName(), node.tableName());
            } else if ("SQL".equalsIgnoreCase(node.tableType())) {
                discovered = engine.parseSqlFields(node.sourceId(), node.sqlText(), detail.sqlParams(), Map.of());
            } else {
                throw new IllegalArgumentException("不支持的数据节点类型: " + node.tableType());
            }
            discoveredByNode.put(node.nodeKey(), discovered);
        }
        int added = 0;
        for (Map.Entry<String, List<DatasetField>> entry : discoveredByNode.entrySet()) {
            added += datasets.syncNodeFields(id, entry.getKey(), entry.getValue());
        }
        audit.success(auth, "bi.dataset.sync", "bi_dataset", id);
        return Map.of("added", added);
    }

    @PostMapping("/preview")
    public ResponseEntity<?> preview(@RequestBody(required = false) PreviewRequest req) {
        try {
            PreviewResult result = engine.preview(req);
            return ResponseEntity.ok(result);
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("error", safeMessage(ex.getMessage(), "查询预览失败")));
        }
    }

    @PostMapping("/sql/parse-fields")
    public List<DatasetField> parseSqlFields(@RequestBody(required = false) ParseSqlFieldsRequest req) {
        if (req == null || req.sourceId() == null) {
            throw new IllegalArgumentException("请选择数据源");
        }
        return engine.parseSqlFields(req.sourceId(), req.sqlText(), req.sqlParams(), req.paramValues());
    }

    @PostMapping("/calc-field/validate")
    public Map<String, Object> validateCalcField(@RequestBody(required = false) CalcFieldValidateRequest req) {
        if (req == null || req.expression() == null) {
            return Map.of("valid", false, "error", "计算字段表达式不能为空");
        }
        try {
            BiSqlGuard.compileCalcExpression(req.expression(), buildCalcRefMap(req.fields()), BiDialect.CALCITE);
            return Map.of("valid", true, "dataType", "NUMBER");
        } catch (IllegalArgumentException ex) {
            return Map.of("valid", false, "error", safeMessage(ex.getMessage(), "计算字段表达式无效"));
        }
    }

    @ExceptionHandler(BiQueryEngine.BiQueryTimeoutException.class)
    ResponseEntity<Map<String, String>> timeout(BiQueryEngine.BiQueryTimeoutException ex) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(Map.of("error", safeMessage(ex.getMessage(), "查询执行超时")));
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

    private List<DatasetField> inspectDbColumns(
            DataSourceDefinition def,
            long sourceId,
            String catalog,
            String schema,
            String table) {
        List<DatabaseInspector.Column> cols = withSourcePassword(
                sourceId,
                password -> inspector.columns(def, password, catalog, schema, table),
                "读取数据表字段失败");
        List<DatasetField> fields = new ArrayList<>(cols.size());
        for (int i = 0; i < cols.size(); i++) {
            DatabaseInspector.Column col = cols.get(i);
            String dataType = BiDatasetModels.inferDataType(col.type());
            String fieldGroup = BiDatasetModels.inferFieldGroup(dataType);
            fields.add(new DatasetField(
                    null, null, col.name(), col.name(), dataType, fieldGroup, false, null, true, i));
        }
        return List.copyOf(fields);
    }

    private <T> T withSourcePassword(long sourceId, SourcePasswordAction<T> action, String errorMessage) {
        try {
            return action.run(dataSources.passwordForExecution(sourceId));
        } catch (DatabaseInspector.InspectionException | GeneralSecurityException ex) {
            throw new IllegalArgumentException(errorMessage);
        } catch (EmptyResultDataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    @FunctionalInterface
    private interface SourcePasswordAction<T> {
        T run(String password) throws DatabaseInspector.InspectionException, GeneralSecurityException;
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
