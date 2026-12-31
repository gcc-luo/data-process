package com.example.governance.agent;

import com.example.governance.agent.runtime.AgentEventSink;
import com.example.governance.agent.runtime.AgentExecutionEngine;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentMessageStore;
import com.example.governance.agent.session.AgentPendingActionStore;
import com.example.governance.agent.session.AgentRunStore;
import com.example.governance.agent.session.AgentSessionModels;
import com.example.governance.agent.session.AgentSessionModels.AgentMessage;
import com.example.governance.agent.session.AgentSessionModels.AgentPendingAction;
import com.example.governance.agent.session.AgentSessionModels.AgentRun;
import com.example.governance.agent.session.AgentSessionModels.AgentSession;
import com.example.governance.agent.session.AgentSessionModels.PagedSessions;
import com.example.governance.agent.session.AgentSessionStore;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.security.AccountPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** User-isolated REST and SSE controller for the AI Agent Copilot. */
@RestController
@RequestMapping("/api/agent")
public class AgentSessionController {

    private static final Logger log = LoggerFactory.getLogger(AgentSessionController.class);
    private static final long SSE_TIMEOUT_MS = 180_000L;
    private static final Set<String> TERMINAL_EVENTS = Set.of(
            "run_completed", "run_error", "confirm_required");

    public record ToolSummary(
            String name,
            String domain,
            String description,
            String riskLevel,
            List<String> requiredPermissions) {}

    public record CreateSessionRequest(
            String title,
            Long modelId,
            Map<String, Object> context,
            String contextJson) {}

    public record UpdateSessionRequest(
            String title,
            Boolean pinned,
            Long modelId) {}

    public record ChatStreamRequest(
            String message,
            Map<String, Object> pageContext,
            List<Long> attachmentIds,
            List<Long> attachments,
            Long modelId) {}

    public record PendingDecisionRequest(String decision) {}

    private final AgentToolRegistry toolRegistry;
    private final AgentSessionStore sessionStore;
    private final AgentMessageStore messageStore;
    private final AgentRunStore runStore;
    private final AgentPendingActionStore pendingActionStore;
    private final AgentAttachmentStore attachmentStore;
    private final AgentExecutionEngine executionEngine;
    private final ObjectMapper objectMapper;

    public AgentSessionController(
            AgentToolRegistry toolRegistry,
            AgentSessionStore sessionStore,
            AgentMessageStore messageStore,
            AgentRunStore runStore,
            AgentPendingActionStore pendingActionStore,
            AgentAttachmentStore attachmentStore,
            AgentExecutionEngine executionEngine,
            ObjectMapper objectMapper) {
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.messageStore = Objects.requireNonNull(messageStore, "messageStore");
        this.runStore = Objects.requireNonNull(runStore, "runStore");
        this.pendingActionStore = Objects.requireNonNull(pendingActionStore, "pendingActionStore");
        this.attachmentStore = Objects.requireNonNull(attachmentStore, "attachmentStore");
        this.executionEngine = Objects.requireNonNull(executionEngine, "executionEngine");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @GetMapping("/tools")
    public List<ToolSummary> listTools(Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        Set<String> permissions = extractPermissions(principal);
        return toolRegistry.availableFor(permissions).stream()
                .map(tool -> new ToolSummary(
                        tool.name(),
                        tool.domain(),
                        tool.description(),
                        tool.riskLevel().name(),
                        tool.requiredPermissions() == null
                                ? List.of()
                                : tool.requiredPermissions().stream().sorted().toList()))
                .toList();
    }

    @GetMapping("/sessions")
    public PagedSessions listSessions(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        return sessionStore.list(principal.id(), keyword, page, size);
    }

    @PostMapping("/sessions")
    public ResponseEntity<AgentSession> createSession(
            @RequestBody(required = false) CreateSessionRequest req,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        String title = req == null ? null : req.title();
        Long modelId = req == null ? null : req.modelId();
        String contextJson = resolveContextJson(req);
        AgentSession created = sessionStore.create(principal.id(), title, modelId, contextJson);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PatchMapping("/sessions/{id}")
    public AgentSession updateSession(
            @PathVariable long id,
            @RequestBody(required = false) UpdateSessionRequest req,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        String title = req == null ? null : req.title();
        Boolean pinned = req == null ? null : req.pinned();
        Long modelId = req == null ? null : req.modelId();
        boolean updated = sessionStore.update(id, principal.id(), title, pinned, modelId);
        if (!updated) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
        return sessionStore.findById(id, principal.id())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在"));
    }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<Void> deleteSession(
            @PathVariable long id,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        boolean deleted = sessionStore.delete(id, principal.id());
        if (!deleted) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sessions/{id}/messages")
    public List<AgentMessage> listMessages(
            @PathVariable long id,
            @RequestParam(value = "beforeId", required = false) Long beforeId,
            @RequestParam(value = "limit", defaultValue = "50") int limit,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        if (sessionStore.findById(id, principal.id()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }
        return messageStore.listBySession(id, principal.id(), beforeId, limit);
    }

    @PostMapping("/runs/{runId}/cancel")
    public Map<String, Object> cancelRun(
            @PathVariable long runId,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        if (runStore.findById(runId, principal.id()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行记录不存在");
        }
        boolean cancelled = executionEngine.cancel(runId, principal.id());
        return Map.of("runId", runId, "cancelled", cancelled);
    }

    @PostMapping(path = "/sessions/{id}/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(
            @PathVariable long id,
            @RequestBody(required = false) ChatStreamRequest req,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        long userId = principal.id();
        String username = principal.getUsername();
        Set<String> permissions = extractPermissions(principal);

        if (req == null || req.message() == null || req.message().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "消息内容不能为空");
        }
        if (sessionStore.findById(id, userId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "会话不存在");
        }

        Optional<AgentRun> active = runStore.findActiveBySession(id, userId);
        if (active.isPresent() && AgentSessionModels.RUN_RUNNING.equals(active.get().status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话已有正在运行的任务");
        }

        List<Long> attachmentIds = collectAttachmentIds(req);
        for (Long attachmentId : attachmentIds) {
            if (attachmentId <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件 ID 无效");
            }
            if (attachmentStore.findById(attachmentId, userId).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "附件不存在或无权访问");
            }
            attachmentStore.bindSession(attachmentId, userId, id);
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicBoolean anyEventSent = new AtomicBoolean(false);
        registerEmitterCallbacks(emitter, closed);
        AgentEventSink sink = createSseSink(emitter, closed, anyEventSent);

        try {
            executionEngine.startRun(
                    id,
                    userId,
                    username,
                    req.message().trim(),
                    permissions,
                    req.pageContext(),
                    attachmentIds,
                    req.modelId(),
                    sink);
        } catch (IllegalStateException ex) {
            if (!anyEventSent.get()) {
                closeQuietly(emitter, closed);
                throw new ResponseStatusException(HttpStatus.CONFLICT, safeMessage(ex.getMessage(), "当前会话已有正在运行的任务"));
            }
        } catch (IllegalArgumentException ex) {
            if (!anyEventSent.get()) {
                closeQuietly(emitter, closed);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, safeMessage(ex.getMessage(), "请求参数无效"));
            }
        }
        return emitter;
    }

    @PostMapping(path = "/pending-actions/{actionId}/decision", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter decidePendingAction(
            @PathVariable long actionId,
            @RequestBody(required = false) PendingDecisionRequest req,
            Authentication authentication) {
        AccountPrincipal principal = requirePrincipal(authentication);
        long userId = principal.id();
        String username = principal.getUsername();
        Set<String> permissions = extractPermissions(principal);

        String decision = (req == null || req.decision() == null)
                ? ""
                : req.decision().trim().toUpperCase(Locale.ROOT);
        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "decision 必须为 APPROVE 或 REJECT");
        }

        AgentPendingAction action = pendingActionStore.findById(actionId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "待确认操作不存在"));
        if (!AgentSessionModels.PENDING_PENDING.equals(action.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该待确认操作已处理或状态不可操作");
        }
        if (action.expiresAt() != null && !action.expiresAt().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该待确认操作已过期，请重新发起");
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicBoolean anyEventSent = new AtomicBoolean(false);
        registerEmitterCallbacks(emitter, closed);
        AgentEventSink sink = createSseSink(emitter, closed, anyEventSent);

        try {
            executionEngine.resumePendingAction(actionId, userId, decision, permissions, username, sink);
        } catch (IllegalArgumentException ex) {
            if (!anyEventSent.get()) {
                closeQuietly(emitter, closed);
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, safeMessage(ex.getMessage(), "请求参数无效"));
            }
        } catch (IllegalStateException ex) {
            if (!anyEventSent.get()) {
                closeQuietly(emitter, closed);
                throw new ResponseStatusException(HttpStatus.CONFLICT, safeMessage(ex.getMessage(), "待确认操作冲突或已过期"));
            }
        }
        return emitter;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> handleResponseStatus(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", safeMessage(ex.getReason(), "请求失败")));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest()
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", safeMessage(ex.getMessage(), "请求参数无效")));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> handleConflict(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", safeMessage(ex.getMessage(), "操作状态冲突")));
    }

    private String resolveContextJson(CreateSessionRequest req) {
        if (req == null) {
            return null;
        }
        if (req.contextJson() != null && !req.contextJson().isBlank()) {
            return req.contextJson();
        }
        if (req.context() != null && !req.context().isEmpty()) {
            try {
                return objectMapper.writeValueAsString(req.context());
            } catch (JsonProcessingException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "context 序列化失败");
            }
        }
        return null;
    }

    private static List<Long> collectAttachmentIds(ChatStreamRequest req) {
        Set<Long> ids = new LinkedHashSet<>();
        if (req.attachmentIds() != null) {
            for (Long id : req.attachmentIds()) {
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        if (req.attachments() != null) {
            for (Long id : req.attachments()) {
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        return new ArrayList<>(ids);
    }

    private static void registerEmitterCallbacks(SseEmitter emitter, AtomicBoolean closed) {
        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> closeQuietly(emitter, closed));
        emitter.onError(ex -> closed.set(true));
    }

    private static AgentEventSink createSseSink(
            SseEmitter emitter,
            AtomicBoolean closed,
            AtomicBoolean anyEventSent) {
        return (event, payload) -> {
            if (closed.get() || event == null || event.isBlank()) {
                return;
            }
            synchronized (emitter) {
                if (closed.get()) {
                    return;
                }
                try {
                    Object safePayload = payload == null ? Map.of() : payload;
                    emitter.send(SseEmitter.event()
                            .name(event)
                            .data(safePayload, MediaType.APPLICATION_JSON));
                    anyEventSent.set(true);
                    if (TERMINAL_EVENTS.contains(event)) {
                        closed.set(true);
                        emitter.complete();
                    }
                } catch (IOException | IllegalStateException ex) {
                    log.debug("SSE client disconnected or emitter closed during event={}: {}", event, ex.getMessage());
                    closeQuietly(emitter, closed);
                }
            }
        };
    }

    private static void closeQuietly(SseEmitter emitter, AtomicBoolean closed) {
        if (closed.compareAndSet(false, true)) {
            try {
                emitter.complete();
            } catch (IllegalStateException ignored) {
                // Emitter already completed or closed.
            }
        }
    }

    private static AccountPrincipal requirePrincipal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AccountPrincipal principal)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return principal;
    }

    private static Set<String> extractPermissions(AccountPrincipal principal) {
        if (principal.getAuthorities() == null) {
            return Set.of();
        }
        return principal.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(a -> a != null && !a.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String safeMessage(String message, String fallback) {
        return (message == null || message.isBlank()) ? fallback : message;
    }
}
