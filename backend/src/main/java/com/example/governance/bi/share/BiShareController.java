package com.example.governance.bi.share;

import com.example.governance.bi.dashboard.BiDashboardStore;
import com.example.governance.bi.screen.BiScreenStore;
import com.example.governance.bi.share.BiShareModels.SaveShareRequest;
import com.example.governance.bi.share.BiShareModels.ShareRecord;
import com.example.governance.bi.share.BiShareModels.ShareView;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Authenticated API to configure public share links for BI screens and dashboards. */
@RestController
@RequestMapping("/api/bi")
public class BiShareController {
    private final BiShareStore shares;
    private final BiScreenStore screens;
    private final BiDashboardStore dashboards;
    private final AuditLog audit;

    public BiShareController(
            BiShareStore shares,
            BiScreenStore screens,
            BiDashboardStore dashboards,
            AuditLog audit) {
        this.shares = shares;
        this.screens = screens;
        this.dashboards = dashboards;
        this.audit = audit;
    }

    @GetMapping("/screens/{id}/share")
    public ResponseEntity<?> getScreenShare(@PathVariable long id) {
        ensureScreenExists(id);
        return shares.findByResource("SCREEN", id)
                .<ResponseEntity<?>>map(r -> ResponseEntity.ok(ShareView.from(r)))
                .orElseGet(() -> ResponseEntity.ok(Map.of("configured", false)));
    }

    @PutMapping("/screens/{id}/share")
    public ShareView saveScreenShare(
            @PathVariable long id,
            @RequestBody(required = false) SaveShareRequest req,
            Authentication auth) {
        long actorId = userId(auth);
        ensureScreenExists(id);
        ShareRecord saved = shares.saveOrUpdate("SCREEN", id, req, actorId);
        audit.success(auth, "bi.screen.share.save", "bi_screen", id);
        return ShareView.from(saved);
    }

    @DeleteMapping("/screens/{id}/share")
    public ResponseEntity<Void> deleteScreenShare(@PathVariable long id, Authentication auth) {
        userId(auth);
        ensureScreenExists(id);
        shares.deleteByResource("SCREEN", id);
        audit.success(auth, "bi.screen.share.delete", "bi_screen", id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/dashboards/{id}/share")
    public ResponseEntity<?> getDashboardShare(@PathVariable long id) {
        ensureDashboardExists(id);
        return shares.findByResource("DASHBOARD", id)
                .<ResponseEntity<?>>map(r -> ResponseEntity.ok(ShareView.from(r)))
                .orElseGet(() -> ResponseEntity.ok(Map.of("configured", false)));
    }

    @PutMapping("/dashboards/{id}/share")
    public ShareView saveDashboardShare(
            @PathVariable long id,
            @RequestBody(required = false) SaveShareRequest req,
            Authentication auth) {
        long actorId = userId(auth);
        ensureDashboardExists(id);
        ShareRecord saved = shares.saveOrUpdate("DASHBOARD", id, req, actorId);
        audit.success(auth, "bi.dashboard.share.save", "bi_dashboard", id);
        return ShareView.from(saved);
    }

    @DeleteMapping("/dashboards/{id}/share")
    public ResponseEntity<Void> deleteDashboardShare(@PathVariable long id, Authentication auth) {
        userId(auth);
        ensureDashboardExists(id);
        shares.deleteByResource("DASHBOARD", id);
        audit.success(auth, "bi.dashboard.share.delete", "bi_dashboard", id);
        return ResponseEntity.noContent().build();
    }

    private void ensureScreenExists(long id) {
        if (screens.find(id, false).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "大屏不存在");
        }
    }

    private void ensureDashboardExists(long id) {
        if (dashboards.find(id).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "仪表板不存在");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error",
                ex.getMessage() == null || ex.getMessage().isBlank() ? "分享配置无效" : ex.getMessage()));
    }

    private static long userId(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return principal.id();
    }
}
