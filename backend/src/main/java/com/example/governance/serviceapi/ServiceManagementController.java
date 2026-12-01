package com.example.governance.serviceapi;

import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/data-service-admin")
public class ServiceManagementController {
    public record ListResponse(List<ServiceDefinitionStore.Summary> rows, long total,
            Map<ServiceQueryCompiler.Engine, String> sqlDialects) {}
    public record UpdateDraftRequest(long revision, ServiceDraftInput definition) {}
    public record PublishRequest(long revision) {}
    public record DebugRequest(long revision, Map<String, Object> params, Integer page, Integer size) {}
    public record CredentialRequest(String username, String password) {}
    public record AttestRequest(long revision) {}
    public record CredentialResponse(boolean configured, long sourceId, String username, long revision, boolean attested) {}
    public record DebugResponse(List<Map<String, Object>> data, Map<String, Object> page, long durationMs) {}

    private final ServiceDefinitionStore definitions;
    private final ServiceDefinitionValidator validator;
    private final ServiceCredentialStore credentials;
    private final ServiceQueryExecutor executor;
    private final SpaceStore spaces;
    private final SqlDialectSupport dialectSupport;
    private final AuditLog audit;

    public ServiceManagementController(
            ServiceDefinitionStore definitions,
            ServiceDefinitionValidator validator,
            ServiceCredentialStore credentials,
            ServiceQueryExecutor executor,
            SpaceStore spaces,
            SqlDialectSupport dialectSupport,
            AuditLog audit) {
        this.definitions = definitions;
        this.validator = validator;
        this.credentials = credentials;
        this.executor = executor;
        this.spaces = spaces;
        this.dialectSupport = dialectSupport;
        this.audit = audit;
    }

    @GetMapping("/services")
    public ListResponse list(
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "") String state,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        var result = definitions.list(keyword, state, page, size);
        return new ListResponse(result.rows(), result.total(), dialectSupport.matrix());
    }

    @PostMapping("/services")
    public ResponseEntity<Map<String, Object>> create(@RequestBody ServiceDraftInput input, Authentication auth) {
        requireObjectAccess(auth);
        long userId = actorId(auth);
        ServiceDefinition def = validator.buildDefinition(input, false);
        long id = definitions.create(userId, def);
        audit.success(auth, "service.create", "service", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id, "revision", 1L));
    }

    @GetMapping("/services/{id}")
    public ServiceDefinitionStore.Draft detail(@PathVariable long id) {
        return definitions.find(id);
    }

    @PutMapping("/services/{id}/draft")
    public Map<String, Object> saveDraft(
            @PathVariable long id,
            @RequestBody UpdateDraftRequest request,
            Authentication auth) {
        requireObjectAccess(auth);
        if (request == null || request.revision() < 1) throw new IllegalArgumentException("草稿版本无效");
        ServiceDefinition def = validator.buildDefinition(request.definition(), false);
        long nextRevision = definitions.save(id, request.revision(), def);
        audit.success(auth, "service.draft", "service", id);
        return Map.of("id", id, "revision", nextRevision);
    }

    @PostMapping("/services/{id}/debug")
    public DebugResponse debug(
            @PathVariable long id,
            @RequestBody(required = false) DebugRequest request,
            Authentication auth) {
        requireObjectAccess(auth);
        ServiceDefinitionStore.Draft draft = definitions.find(id);
        if (request != null && request.revision() > 0 && request.revision() != draft.revision()) {
            throw new IllegalStateException("草稿已被修改，请先保存或刷新后再调试");
        }
        Map<String, Object> raw = new LinkedHashMap<>();
        if (request != null && request.params() != null) raw.putAll(request.params());
        if (request != null && request.page() != null) raw.put("page", request.page());
        if (request != null && request.size() != null) raw.put("size", request.size());
        ServiceDefinition def = draft.definition();
        ServiceInput.Parsed parsed = ServiceInput.parse(def.parameters(), raw, def.maxPageSize());
        long start = System.nanoTime();
        ServiceQueryExecutor.Result result = executor.execute(def, parsed);
        long durationMs = Math.max(0L, (System.nanoTime() - start) / 1_000_000);
        audit.success(auth, "service.debug", "service", id);
        Map<String, Object> pageMeta = new LinkedHashMap<>();
        pageMeta.put("number", result.page());
        pageMeta.put("size", result.size());
        pageMeta.put("total", result.total());
        return new DebugResponse(result.data(), pageMeta, durationMs);
    }

    @PostMapping("/services/{id}/publish")
    public Map<String, Object> publish(
            @PathVariable long id,
            @RequestBody PublishRequest request,
            Authentication auth) {
        requireObjectAccess(auth);
        if (request == null || request.revision() < 1) throw new IllegalArgumentException("发布版本参数无效");
        long version = definitions.publish(id, request.revision(), actorId(auth));
        audit.success(auth, "service.publish", "service", Long.toString(id), "v" + version);
        return Map.of("version", version);
    }

    @PostMapping("/services/{id}/offline")
    public ResponseEntity<Void> offline(@PathVariable long id, Authentication auth) {
        definitions.offline(id);
        audit.success(auth, "service.offline", "service", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/services/{id}/grants")
    public List<SpaceStore.ServiceGrantView> serviceGrants(@PathVariable long id) {
        return spaces.listGrantsForService(id);
    }

    @GetMapping("/sources/{sourceId}/credential")
    public CredentialResponse getCredential(@PathVariable long sourceId, Authentication auth) {
        requirePermission(auth, "datasource.source.read");
        return credentials.view(sourceId)
                .map(v -> new CredentialResponse(true, v.sourceId(), v.username(), v.revision(), v.attested()))
                .orElseGet(() -> new CredentialResponse(false, sourceId, "", 0L, false));
    }

    @PutMapping("/sources/{sourceId}/credential")
    public ResponseEntity<Void> putCredential(
            @PathVariable long sourceId,
            @RequestBody CredentialRequest request,
            Authentication auth) throws GeneralSecurityException {
        requirePermission(auth, "datasource.source.read");
        if (request == null) throw new IllegalArgumentException("凭据参数不能为空");
        credentials.put(sourceId, request.username(), request.password());
        audit.success(auth, "service.credential.put", "service_credential", sourceId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/sources/{sourceId}/credential/attest")
    public ResponseEntity<Void> attestCredential(
            @PathVariable long sourceId,
            @RequestBody AttestRequest request,
            Authentication auth) {
        requirePermission(auth, "datasource.source.read");
        if (request == null || request.revision() < 1) throw new IllegalArgumentException("凭据版本号无效");
        credentials.attest(sourceId, request.revision(), actorId(auth));
        audit.success(auth, "service.credential.attest", "service_credential", Long.toString(sourceId), "rev=" + request.revision());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/sources/{sourceId}/credential")
    public ResponseEntity<Void> deleteCredential(@PathVariable long sourceId, Authentication auth) {
        requirePermission(auth, "datasource.source.read");
        credentials.delete(sourceId);
        audit.success(auth, "service.credential.delete", "service_credential", sourceId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(SqlDialectSupport.SqlDialectUnverifiedException.class)
    ResponseEntity<Map<String, String>> unverifiedDialect(SqlDialectSupport.SqlDialectUnverifiedException ex) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(Map.of("code", "SQL_DIALECT_UNVERIFIED", "error", "当前数据源方言尚未完成 SQL 安全验证，暂不允许发布或执行 SQL 服务"));
    }

    @ExceptionHandler(ServiceQueryExecutor.QueryTimeoutException.class)
    ResponseEntity<Map<String, String>> timeout(ServiceQueryExecutor.QueryTimeoutException ex) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(Map.of("code", "QUERY_TIMEOUT", "error", ex.getMessage()));
    }

    @ExceptionHandler(ServiceQueryExecutor.QueryExecutionException.class)
    ResponseEntity<Map<String, String>> queryFailure(ServiceQueryExecutor.QueryExecutionException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("code", "QUERY_FAILED", "error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler({IllegalStateException.class, DataIntegrityViolationException.class})
    ResponseEntity<Map<String, String>> conflict(RuntimeException ex) {
        String message = ex instanceof IllegalStateException ? ex.getMessage() : "服务路由或配置冲突";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", message));
    }

    private static long actorId(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return principal.id();
    }

    private static void requireObjectAccess(Authentication auth) {
        requirePermission(auth, "datasource.source.read");
        requirePermission(auth, "datasource.object.read");
        requirePermission(auth, "datasource.object.preview");
    }

    private static void requirePermission(Authentication auth, String permission) {
        if (auth == null || auth.getAuthorities().stream().noneMatch(a -> permission.equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
