package com.example.governance.askdata.log;

import com.example.governance.askdata.chat.AskDataSessionStore.MessageView;
import com.example.governance.askdata.log.AskDataLogStore.LogStats;
import com.example.governance.askdata.log.AskDataLogStore.PagedLogs;
import com.example.governance.askdata.log.AskDataLogStore.PromoteResult;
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

import java.util.List;
import java.util.Map;

/** REST API for AskData Q&A audit logs, statistics, feedback handling, and knowledge promotion. */
@RestController
@RequestMapping("/api/askdata/logs")
public class AskDataLogController {

    public record PromoteRequest(
            String title,
            String sqlText,
            String scopeType,
            Long scopeId,
            String scopeName) {}

    public record FeedbackStatusRequest(String status) {}

    public record BatchDeleteRequest(List<Long> ids) {}

    private final AskDataLogStore store;
    private final AuditLog audit;

    public AskDataLogController(AskDataLogStore store, AuditLog audit) {
        this.store = store;
        this.audit = audit;
    }

    @GetMapping("/stats")
    public LogStats stats() {
        return store.stats();
    }

    @GetMapping
    public PagedLogs list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String feedback,
            @RequestParam(required = false) String feedbackStatus,
            @RequestParam(required = false) String startTime,
            @RequestParam(required = false) String endTime,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return store.list(keyword, status, feedback, feedbackStatus, startTime, endTime, page, size);
    }

    @GetMapping("/{id}")
    public MessageView get(@PathVariable long id) {
        return store.find(id).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    @PostMapping("/{id}/promote")
    public ResponseEntity<PromoteResult> promote(
            @PathVariable long id,
            @RequestBody(required = false) PromoteRequest req,
            Authentication auth) {
        long uid = userId(auth);
        PromoteRequest safeReq = req == null ? new PromoteRequest(null, null, null, null, null) : req;
        PromoteResult result = store.promoteToKnowledge(
                id,
                safeReq.title(),
                safeReq.sqlText(),
                safeReq.scopeType(),
                safeReq.scopeId(),
                safeReq.scopeName(),
                uid);
        audit.success(auth, "askdata.log.promote", "askdata_log", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @PutMapping("/{id}/feedback-status")
    public ResponseEntity<Void> updateFeedbackStatus(
            @PathVariable long id,
            @RequestBody(required = false) FeedbackStatusRequest req,
            Authentication auth) {
        userId(auth);
        if (req == null) {
            throw new IllegalArgumentException("反馈状态参数不能为空");
        }
        store.setFeedbackStatus(id, req.status());
        audit.success(auth, "askdata.log.feedback_status", "askdata_log", id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/batch-delete")
    public Map<String, Object> batchDeletePost(
            @RequestBody(required = false) BatchDeleteRequest req,
            Authentication auth) {
        return executeBatchDelete(req == null ? null : req.ids(), auth);
    }

    @DeleteMapping
    public Map<String, Object> batchDeleteQuery(
            @RequestParam(required = false) List<Long> ids,
            @RequestBody(required = false) BatchDeleteRequest req,
            Authentication auth) {
        List<Long> targetIds = (ids != null && !ids.isEmpty()) ? ids : (req == null ? null : req.ids());
        return executeBatchDelete(targetIds, auth);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id, Authentication auth) {
        userId(auth);
        store.delete(id);
        audit.success(auth, "askdata.log.delete", "askdata_log", id);
        return ResponseEntity.noContent().build();
    }

    private Map<String, Object> executeBatchDelete(List<Long> ids, Authentication auth) {
        userId(auth);
        int deleted = store.deleteBatch(ids);
        String summaryId = ids == null ? "batch" : ids.size() + "-items";
        audit.success(auth, "askdata.log.delete", "askdata_log", summaryId);
        return Map.of("deleted", deleted);
    }

    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<Map<String, String>> notFound(EmptyResultDataAccessException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "问答日志记录不存在"));
    }

    @ExceptionHandler({IllegalArgumentException.class, SecurityException.class})
    ResponseEntity<Map<String, String>> badRequest(RuntimeException ex) {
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
