package com.example.governance.bi.dashboard;

import com.example.governance.bi.chart.BiChartModels.DashboardDetail;
import com.example.governance.bi.chart.BiChartModels.SaveDashboardRequest;
import com.example.governance.bi.chart.BiChartModels.TreeNode;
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

/** REST API for BI dashboard folders, definitions, and publish lifecycle. */
@RestController
@RequestMapping("/api/bi/dashboards")
public class BiDashboardController {

    public record FolderRequest(Long parentId, String name) {}

    private final BiDashboardGroupStore groups;
    private final BiDashboardStore dashboards;
    private final AuditLog audit;

    public BiDashboardController(
            BiDashboardGroupStore groups,
            BiDashboardStore dashboards,
            AuditLog audit) {
        this.groups = groups;
        this.dashboards = dashboards;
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
        audit.success(auth, "bi.dashboard.folder.create", "bi_dashboard_folder", id);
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
        audit.success(auth, "bi.dashboard.folder.update", "bi_dashboard_folder", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/folders/{id}")
    public ResponseEntity<Void> deleteFolder(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!groups.deleteFolder(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dashboard.folder.delete", "bi_dashboard_folder", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}")
    public DashboardDetail detail(@PathVariable long id) {
        return dashboards.find(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @RequestBody(required = false) SaveDashboardRequest req,
            Authentication auth) {
        long ownerId = userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("仪表板请求不能为空");
        }
        long id = dashboards.create(req, ownerId);
        audit.success(auth, "bi.dashboard.create", "bi_dashboard", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> update(
            @PathVariable long id,
            @RequestBody(required = false) SaveDashboardRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("仪表板请求不能为空");
        }
        if (!dashboards.update(id, req)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dashboard.update", "bi_dashboard", id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!dashboards.delete(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dashboard.delete", "bi_dashboard", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/publish")
    public ResponseEntity<Void> publish(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!dashboards.setStatus(id, "PUBLISHED")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dashboard.publish", "bi_dashboard", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/unpublish")
    public ResponseEntity<Void> unpublish(@PathVariable long id, Authentication auth) {
        userId(auth);
        if (!dashboards.setStatus(id, "DRAFT")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        audit.success(auth, "bi.dashboard.unpublish", "bi_dashboard", id);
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
