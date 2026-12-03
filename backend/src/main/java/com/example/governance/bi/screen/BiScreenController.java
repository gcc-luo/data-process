package com.example.governance.bi.screen;

import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;
import com.example.governance.bi.screen.BiScreenModels.SaveScreenRequest;
import com.example.governance.bi.screen.BiScreenModels.TreeNode;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import org.springframework.dao.DataIntegrityViolationException;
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

import java.util.List;
import java.util.Map;

/** REST API for BI screen folders, definitions, and publish lifecycle. */
@RestController
@RequestMapping("/api/bi/screens")
public class BiScreenController {

    public record FolderRequest(Long parentId, String name) {}

    private final BiScreenGroupStore groups;
    private final BiScreenStore screens;
    private final AuditLog audit;

    public BiScreenController(
            BiScreenGroupStore groups,
            BiScreenStore screens,
            AuditLog audit) {
        this.groups = groups;
        this.screens = screens;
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
        long ownerId = userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("目录请求不能为空");
        }
        long id = groups.createFolder(req.parentId(), req.name(), ownerId);
        audit.success(auth, "bi.screen.folder.create", "bi_screen_folder", id);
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
        audit.success(auth, "bi.screen.folder.update", "bi_screen_folder", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/folders/{id}")
    public ResponseEntity<Void> deleteFolder(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!groups.deleteFolder(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.screen.folder.delete", "bi_screen_folder", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}")
    public ScreenDetail detail(@PathVariable long id) {
        return screens.find(id, false)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody(required = false) SaveScreenRequest req,
            Authentication auth) {
        long ownerId = userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("大屏请求不能为空");
        }
        long id = screens.create(req, ownerId);
        audit.success(auth, "bi.screen.create", "bi_screen", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(
            @PathVariable long id,
            @RequestBody(required = false) SaveScreenRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("大屏请求不能为空");
        }
        if (!screens.update(id, req)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.screen.update", "bi_screen", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!screens.delete(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.screen.delete", "bi_screen", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/published")
    public ScreenDetail published(@PathVariable long id) {
        return screens.find(id, true)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping("/{id}/restore")
    public ResponseEntity<Void> restore(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!screens.restore(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.screen.restore", "bi_screen", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/publish")
    public ResponseEntity<Void> publish(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!screens.publish(id, true)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.screen.publish", "bi_screen", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/unpublish")
    public ResponseEntity<Void> unpublish(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!screens.publish(id, false)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.screen.unpublish", "bi_screen", id);
        return ResponseEntity.noContent().build();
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
