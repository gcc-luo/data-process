package com.example.governance.serviceapi;

import com.example.governance.security.AuditLog;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/data-service-admin/spaces")
public class SpaceManagementController {
    public record SpaceInput(String name, String contactName, String contactInfo) {}
    public record KeyInput(String name) {}
    public record GrantInput(int limitPerMinute) {}

    private final SpaceStore spaces;
    private final AuditLog audit;

    public SpaceManagementController(SpaceStore spaces, AuditLog audit) {
        this.spaces = spaces;
        this.audit = audit;
    }

    @GetMapping
    public SpaceStore.SpacePage list(
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return spaces.list(keyword, enabled, page, size);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody SpaceInput input, Authentication auth) {
        if (input == null) throw new IllegalArgumentException("空间信息不能为空");
        long id = spaces.create(input.name(), input.contactName(), input.contactInfo());
        audit.success(auth, "service.space.create", "service_space", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @GetMapping("/{id}")
    public SpaceStore.SpaceView detail(@PathVariable long id) {
        return spaces.find(id);
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(@PathVariable long id, @RequestBody SpaceInput input, Authentication auth) {
        if (input == null) throw new IllegalArgumentException("空间信息不能为空");
        spaces.update(id, input.name(), input.contactName(), input.contactInfo());
        audit.success(auth, "service.space.update", "service_space", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/disable")
    public ResponseEntity<Void> disable(@PathVariable long id, Authentication auth) {
        spaces.disable(id);
        audit.success(auth, "service.space.disable", "service_space", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/keys")
    public List<SpaceStore.KeyView> listKeys(@PathVariable long id) {
        return spaces.listKeys(id);
    }

    @PostMapping("/{id}/keys")
    public ResponseEntity<SpaceStore.KeyCreated> createKey(
            @PathVariable long id,
            @RequestBody KeyInput input,
            Authentication auth) {
        if (input == null) throw new IllegalArgumentException("密钥名称不能为空");
        SpaceStore.KeyCreated created = spaces.createKey(id, input.name());
        audit.success(auth, "service.space.key.create", "service_key", Long.toString(created.id()), "space=" + id);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(created);
    }

    @PostMapping("/{id}/keys/{keyId}/disable")
    public ResponseEntity<Void> disableKey(
            @PathVariable long id,
            @PathVariable long keyId,
            Authentication auth) {
        spaces.disableKey(id, keyId);
        audit.success(auth, "service.space.key.disable", "service_key", Long.toString(keyId), "space=" + id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/services")
    public List<SpaceStore.GrantView> listGrants(@PathVariable long id) {
        return spaces.listGrants(id);
    }

    @PutMapping("/{id}/services/{serviceId}")
    public ResponseEntity<Void> grant(
            @PathVariable long id,
            @PathVariable long serviceId,
            @RequestBody GrantInput input,
            Authentication auth) {
        if (input == null) throw new IllegalArgumentException("限流配置不能为空");
        spaces.putGrant(id, serviceId, input.limitPerMinute());
        audit.success(auth, "service.space.grant", "service_space", Long.toString(id), "service=" + serviceId + ",limit=" + input.limitPerMinute());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}/services/{serviceId}")
    public ResponseEntity<Void> revoke(
            @PathVariable long id,
            @PathVariable long serviceId,
            Authentication auth) {
        spaces.revokeGrant(id, serviceId);
        audit.success(auth, "service.space.revoke", "service_space", Long.toString(id), "service=" + serviceId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/usage")
    public List<SpaceStore.UsageRow> usage(@PathVariable long id) {
        return spaces.usage(id);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler({IllegalStateException.class, DataIntegrityViolationException.class})
    ResponseEntity<Map<String, String>> conflict(RuntimeException ex) {
        String message = ex instanceof IllegalStateException ? ex.getMessage() : "服务空间操作冲突";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", message));
    }
}
