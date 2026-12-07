package com.example.governance.askdata.model;

import com.example.governance.askdata.model.AskDataModelModels.DefaultSwitchResult;
import com.example.governance.askdata.model.AskDataModelModels.ModelTestResult;
import com.example.governance.askdata.model.AskDataModelModels.PagedModels;
import com.example.governance.askdata.model.AskDataModelModels.RuntimeModel;
import com.example.governance.askdata.model.AskDataModelModels.SaveModelRequest;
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

import java.util.Map;

/** REST API for AskData Chat / Embedding / Rerank model management and connectivity testing. */
@RestController
@RequestMapping("/api/askdata/models")
public class AskDataModelController {

    private final AskDataModelStore store;
    private final AskDataModelClient client;
    private final AuditLog audit;

    public AskDataModelController(AskDataModelStore store, AskDataModelClient client, AuditLog audit) {
        this.store = store;
        this.client = client;
        this.audit = audit;
    }

    @GetMapping
    public PagedModels list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String modelType,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return store.list(keyword, modelType, enabled, page, size);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody(required = false) SaveModelRequest req,
            Authentication auth) {
        long id = store.create(req, userId(auth));
        audit.success(auth, "askdata.model.create", "askdata_model", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(
            @PathVariable long id,
            @RequestBody(required = false) SaveModelRequest req,
            Authentication auth) {
        userId(auth);
        store.update(id, req);
        audit.success(auth, "askdata.model.update", "askdata_model", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/default")
    public DefaultSwitchResult setDefault(@PathVariable long id, Authentication auth) {
        userId(auth);
        DefaultSwitchResult res = store.setDefault(id);
        audit.success(auth, "askdata.model.default", "askdata_model", id);
        return res;
    }

    @PostMapping("/{id}/test")
    public ModelTestResult testSaved(@PathVariable long id, Authentication auth) {
        userId(auth);
        RuntimeModel model = store.resolveRuntime(id);
        ModelTestResult res = client.probe(model);
        store.updateTestStatus(id, res);
        if (res.success()) {
            audit.success(auth, "askdata.model.test", "askdata_model", id);
        } else {
            audit.failure(auth, "askdata.model.test", "askdata_model", Long.toString(id), res.message());
        }
        return res;
    }

    @PostMapping("/test-draft")
    public ModelTestResult testDraft(
            @RequestParam(required = false) Long id,
            @RequestBody(required = false) SaveModelRequest req,
            Authentication auth) {
        userId(auth);
        RuntimeModel model = store.resolveDraftRuntime(id, req);
        ModelTestResult res = client.probe(model);
        String auditObjectId = id == null ? "draft" : Long.toString(id);
        if (res.success()) {
            audit.success(auth, "askdata.model.test", "askdata_model", auditObjectId);
        } else {
            audit.failure(auth, "askdata.model.test", "askdata_model", auditObjectId, res.message());
        }
        return res;
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        store.delete(id);
        audit.success(auth, "askdata.model.delete", "askdata_model", id);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Map<String, String>> notFound(EmptyResultDataAccessException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "模型配置不存在"));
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
