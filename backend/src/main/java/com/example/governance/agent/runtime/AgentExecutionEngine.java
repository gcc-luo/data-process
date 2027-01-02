package com.example.governance.agent.runtime;

import com.alibaba.cloud.ai.graph.CompileConfig;
import com.alibaba.cloud.ai.graph.NodeOutput;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.action.InterruptionMetadata;
import com.alibaba.cloud.ai.graph.action.InterruptionMetadata.ToolFeedback;
import com.alibaba.cloud.ai.graph.action.InterruptionMetadata.ToolFeedback.FeedbackResult;
import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import com.alibaba.cloud.ai.graph.agent.hook.Hook;
import com.alibaba.cloud.ai.graph.agent.hook.hip.HumanInTheLoopHook;
import com.alibaba.cloud.ai.graph.agent.hook.toolcalllimit.ToolCallLimitHook;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.streaming.StreamingOutput;
import com.example.governance.agent.file.ImageInspectionService;
import com.example.governance.agent.manual.ManualLibrary;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentMessageStore;
import com.example.governance.agent.session.AgentPendingActionStore;
import com.example.governance.agent.session.AgentRunStore;
import com.example.governance.agent.session.AgentSessionModels;
import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import com.example.governance.agent.session.AgentSessionModels.AgentMessage;
import com.example.governance.agent.session.AgentSessionModels.AgentPendingAction;
import com.example.governance.agent.session.AgentSessionModels.AgentRun;
import com.example.governance.agent.session.AgentSessionModels.AgentSession;
import com.example.governance.agent.session.AgentSessionStore;
import com.example.governance.agent.session.ContextWindowCompactor;
import com.example.governance.agent.session.ContextWindowCompactor.CompactionPlan;
import com.example.governance.agent.spi.AgentDomainRouter;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolCallbackAdapter;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.security.AccountPrincipal;
import com.example.governance.security.AuditLog;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.content.Media;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.util.MimeType;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Isolated execution engine for the AI Agent Copilot.
 * Orchestrates Spring AI Alibaba {@link ReactAgent}, Human-in-the-Loop confirmation,
 * MySQL-backed checkpoints, context compaction, JSON ReAct fallback, cancellation,
 * timeout watchdog, and redacted audit logging.
 */
public class AgentExecutionEngine implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AgentExecutionEngine.class);

    public static final int MAX_STEPS = 10;
    public static final long RUN_TIMEOUT_SECONDS = 180L;
    private static final int EXECUTOR_THREADS = 16;
    private static final int RECENT_MESSAGE_LIMIT = 40;
    private static final int AUDIT_SUMMARY_MAX = 220;
    private static final String MULTI_ACTION_REJECT_REASON =
            "每次仅支持确认一个高危操作，请逐个重新发起";
    private static final int MAX_IMAGES_PER_MESSAGE = 4;
    private static final int MAX_CONTEXT_IMAGES = 4;
    private static final int MAX_HISTORY_IMAGE_MESSAGES = 2;
    private static final String IMAGE_ONLY_PROMPT = "请识别并说明这张图片的内容";

    private static final Set<String> SENSITIVE_KEYS_NORMALIZED = Set.of(
            "password", "passwd", "pwd", "secret", "token",
            "apikey", "accesskey", "privatekey", "authheader",
            "passphrase", "bearer", "cookie", "signature",
            "jdbcurl", "connectionstring", "authorization", "credential");

    private final DynamicChatModelFactory modelFactory;
    private final AgentDomainRouter domainRouter;
    private final AgentToolRegistry registry;
    private final AgentSessionStore sessionStore;
    private final AgentMessageStore messageStore;
    private final AgentRunStore runStore;
    private final AgentPendingActionStore pendingActionStore;
    private final ContextWindowCompactor compactor;
    private final MysqlCheckpointSaver checkpointSaver;
    private final AuditLog auditLog;
    private final ObjectMapper objectMapper;
    private final AgentAttachmentStore attachmentStore;
    private final ManualLibrary manualLibrary;
    private final Path uploadBaseDir;
    private final ExecutorService executor;
    private final ScheduledExecutorService timeoutScheduler;
    private final ConcurrentHashMap<Long, RunHandle> activeRuns = new ConcurrentHashMap<>();
    private final Set<Long> titleNamingSessions = ConcurrentHashMap.newKeySet();

    public AgentExecutionEngine(
            DynamicChatModelFactory modelFactory,
            AgentDomainRouter domainRouter,
            AgentToolRegistry registry,
            AgentSessionStore sessionStore,
            AgentMessageStore messageStore,
            AgentRunStore runStore,
            AgentPendingActionStore pendingActionStore,
            ContextWindowCompactor compactor,
            MysqlCheckpointSaver checkpointSaver,
            AuditLog auditLog,
            ObjectMapper objectMapper,
            AgentAttachmentStore attachmentStore,
            ManualLibrary manualLibrary,
            String uploadDir) {
        this.modelFactory = Objects.requireNonNull(modelFactory, "modelFactory");
        this.domainRouter = Objects.requireNonNull(domainRouter, "domainRouter");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.sessionStore = Objects.requireNonNull(sessionStore, "sessionStore");
        this.messageStore = Objects.requireNonNull(messageStore, "messageStore");
        this.runStore = Objects.requireNonNull(runStore, "runStore");
        this.pendingActionStore = Objects.requireNonNull(pendingActionStore, "pendingActionStore");
        this.compactor = Objects.requireNonNull(compactor, "compactor");
        this.checkpointSaver = Objects.requireNonNull(checkpointSaver, "checkpointSaver");
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.attachmentStore = Objects.requireNonNull(attachmentStore, "attachmentStore");
        this.manualLibrary = Objects.requireNonNull(manualLibrary, "manualLibrary");
        this.uploadBaseDir = Path.of(uploadDir == null || uploadDir.isBlank() ? "./data/agent-uploads" : uploadDir)
                .toAbsolutePath().normalize();

        AtomicInteger threadSeq = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(EXECUTOR_THREADS, runnable -> {
            Thread t = new Thread(runnable, "agent-run-" + threadSeq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.timeoutScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "agent-timeout");
            t.setDaemon(true);
            return t;
        });
    }

    public AgentRun startRun(
            long sessionId,
            long userId,
            String username,
            String userMessage,
            Set<String> permissions,
            Map<String, Object> pageContext,
            List<Long> attachmentIds,
            Long modelId,
            AgentEventSink eventSink) {
        String safeMessage = userMessage == null ? "" : userMessage.trim();
        List<Long> safeAttachments = attachmentIds == null ? List.of() : List.copyOf(attachmentIds);
        if (safeMessage.isBlank()) {
            boolean hasImage = safeAttachments.stream()
                    .map(id -> id == null ? Optional.<AgentAttachment>empty() : attachmentStore.findById(id, userId))
                    .flatMap(Optional::stream)
                    .anyMatch(ImageInspectionService::isImageAttachment);
            if (!hasImage) {
                throw new IllegalArgumentException("消息内容不能为空");
            }
        }
        AgentSession session = sessionStore.findById(sessionId, userId)
                .orElseThrow(() -> new IllegalArgumentException("会话不存在或无权访问"));
        AgentEventSink sink = eventSink == null ? AgentEventSink.noOp() : eventSink;
        Set<String> safePerms = permissions == null ? Set.of() : Set.copyOf(permissions);
        Map<String, Object> safePageContext = pageContext == null ? Map.of() : new LinkedHashMap<>(pageContext);
        Long effectiveModelId = (modelId != null && modelId > 0) ? modelId : session.modelId();

        AgentRun run = runStore.create(sessionId, userId);

        String attachmentsJson = safeAttachments.isEmpty() ? null : toJsonQuietly(safeAttachments);
        messageStore.append(
                sessionId,
                userId,
                run.id(),
                AgentSessionModels.ROLE_USER,
                safeMessage,
                null,
                attachmentsJson,
                null,
                null);
        if (!safePageContext.isEmpty()) {
            sessionStore.touch(sessionId, userId, toJsonQuietly(safePageContext));
        }

        RunHandle handle = new RunHandle();
        submitRun(run.id(), sessionId, userId, sink, handle, () -> executeInitialRun(
                run.id(),
                session,
                userId,
                username,
                safeMessage,
                safePerms,
                safePageContext,
                safeAttachments,
                effectiveModelId,
                handle,
                sink));
        return run;
    }

    public void resumePendingAction(
            long actionId,
            long userId,
            String decision,
            Set<String> permissions,
            String username,
            AgentEventSink eventSink) {
        AgentEventSink sink = eventSink == null ? AgentEventSink.noOp() : eventSink;
        String normalizedDecision = decision == null ? "" : decision.trim().toUpperCase(Locale.ROOT);
        if (!"APPROVE".equals(normalizedDecision) && !"REJECT".equals(normalizedDecision)) {
            throw new IllegalArgumentException("decision 必须为 APPROVE 或 REJECT");
        }

        // Pre-validate existence, status, expiration, tool availability, and current permissions before claiming.
        AgentPendingAction action = pendingActionStore.findById(actionId, userId)
                .orElseThrow(() -> new IllegalStateException("待确认操作不存在或无权访问"));
        if (!AgentSessionModels.PENDING_PENDING.equals(action.status())) {
            throw new IllegalStateException("该待确认操作已处理或状态不可操作");
        }
        if (action.expiresAt() != null && action.expiresAt().isBefore(Instant.now())) {
            throw new IllegalStateException("该待确认操作已过期，请重新发起");
        }

        if ("REJECT".equals(normalizedDecision)) {
            boolean claimed = pendingActionStore.claimDecision(
                    actionId, userId, AgentSessionModels.PENDING_REJECTED);
            if (!claimed) {
                throw new IllegalStateException("该待确认操作已处理、已过期或无权操作");
            }
            handleRejectedAction(action, userId, sink);
            return;
        }

        PlatformAgentTool tool = registry.find(action.toolName())
                .orElseThrow(() -> {
                    String msg = "工具不存在或已下线: " + action.toolName();
                    if (runStore.markStatus(action.runId(), userId, AgentSessionModels.RUN_FAILED, msg)) {
                        sink.runError(action.runId(), action.sessionId(), msg);
                    }
                    return new IllegalStateException(msg);
                });

        Set<String> safePerms = permissions == null ? Set.of() : Set.copyOf(permissions);
        Set<String> requiredPerms = tool.requiredPermissions() == null ? Set.of() : tool.requiredPermissions();
        if (!safePerms.containsAll(requiredPerms)) {
            String msg = "当前权限已变更，无权执行高风险工具: " + tool.name();
            recordToolAudit(userId, username, tool.name(), false, msg);
            if (runStore.markStatus(action.runId(), userId, AgentSessionModels.RUN_FAILED, msg)) {
                messageStore.append(
                        action.sessionId(), userId, action.runId(),
                        AgentSessionModels.ROLE_ASSISTANT, msg, null, null, null, null);
                sink.runError(action.runId(), action.sessionId(), msg);
            }
            throw new IllegalStateException(msg);
        }

        boolean claimed = pendingActionStore.claimDecision(
                actionId, userId, AgentSessionModels.PENDING_APPROVED);
        if (!claimed) {
            throw new IllegalStateException("该待确认操作已处理、已过期或无权操作");
        }

        boolean resumed = runStore.markStatus(
                action.runId(), userId, AgentSessionModels.RUN_RUNNING, null);
        if (!resumed) {
            String msg = "关联的运行任务已结束或状态不可恢复";
            sink.runError(action.runId(), action.sessionId(), msg);
            throw new IllegalStateException(msg);
        }

        RunHandle handle = new RunHandle();
        submitRun(action.runId(), action.sessionId(), userId, sink, handle, () -> executeApprovedResume(
                action, tool, userId, username, safePerms, handle, sink));
    }

    public boolean cancel(long runId, long userId) {
        if (runStore.findById(runId, userId).isEmpty()) {
            return false;
        }
        RunHandle handle = activeRuns.get(runId);
        if (handle != null) {
            handle.cancelFlag.set(true);
            handle.cancelTimeout();
            Future<?> future = handle.future;
            if (future != null) {
                future.cancel(true);
            }
        }
        return runStore.markStatus(runId, userId, AgentSessionModels.RUN_CANCELLED, "用户主动取消");
    }

    @Override
    public void destroy() {
        timeoutScheduler.shutdownNow();
        executor.shutdownNow();
        try {
            if (!timeoutScheduler.awaitTermination(2, TimeUnit.SECONDS)) {
                log.warn("Agent timeout scheduler did not terminate within 2 seconds");
            }
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("Agent execution pool did not terminate within 5 seconds");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void submitRun(
            long runId,
            long sessionId,
            long userId,
            AgentEventSink sink,
            RunHandle handle,
            Runnable task) {
        activeRuns.put(runId, handle);
        handle.timeoutFuture = timeoutScheduler.schedule(
                () -> onRunTimeout(runId, sessionId, userId, handle, sink),
                RUN_TIMEOUT_SECONDS,
                TimeUnit.SECONDS);
        try {
            handle.future = executor.submit(task);
        } catch (RuntimeException ex) {
            handle.cancelTimeout();
            activeRuns.remove(runId, handle);
            String msg = "任务提交失败: " + safeErrorMessage(ex);
            if (runStore.markStatus(runId, userId, AgentSessionModels.RUN_FAILED, msg)
                    && handle.terminalEmitted.compareAndSet(false, true)) {
                sink.runError(runId, sessionId, msg);
            }
            throw ex;
        }
    }

    private void onRunTimeout(
            long runId,
            long sessionId,
            long userId,
            RunHandle handle,
            AgentEventSink sink) {
        if (!handle.timedOut.compareAndSet(false, true)) {
            return;
        }
        handle.cancelFlag.set(true);
        Future<?> future = handle.future;
        if (future != null) {
            future.cancel(true);
        }
        String msg = "执行超时（超过 " + RUN_TIMEOUT_SECONDS + " 秒）";
        if (runStore.markStatus(runId, userId, AgentSessionModels.RUN_FAILED, msg)
                && handle.terminalEmitted.compareAndSet(false, true)) {
            sink.runError(runId, sessionId, msg);
        }
    }

    private void executeInitialRun(
            long runId,
            AgentSession session,
            long userId,
            String username,
            String userMessage,
            Set<String> permissions,
            Map<String, Object> pageContext,
            List<Long> attachmentIds,
            Long modelId,
            RunHandle handle,
            AgentEventSink sink) {
        long sessionId = session.id();
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(RUN_TIMEOUT_SECONDS);
        try {
            sink.runStarted(runId, sessionId);
            if (isCancelledOrExpired(handle, deadlineNanos, runId, sessionId, userId, sink)) {
                return;
            }

            List<AgentAttachment> currentImages = resolveImageAttachments(userId, attachmentIds);
            List<AgentMessage> recent = messageStore.listRecent(sessionId, userId, RECENT_MESSAGE_LIMIT);
            boolean visionRequired = !currentImages.isEmpty() || hasRecentImageContext(recent, userId);
            ChatModel chatModel = modelFactory.resolveChatModel(modelId, visionRequired);
            int maxContextTokens = modelFactory.resolveMaxContextTokens(modelId, visionRequired);
            String summaryText = maybeCompactContext(session, userId, recent, chatModel, maxContextTokens);

            String activePage = extractActivePage(pageContext);
            String routingText = userMessage.isBlank() && visionRequired ? IMAGE_ONLY_PROMPT : userMessage;
            List<PlatformAgentTool> routedTools = domainRouter.route(routingText, permissions, activePage);
            List<String> routedToolNames = routedTools.stream().map(PlatformAgentTool::name).toList();
            AgentRunContext ctx = new AgentRunContext(runId, sessionId, userId, username, permissions, pageContext);

            List<Message> initialMessages = buildInitialMessages(
                    recent, summaryText, userMessage, attachmentIds, pageContext, userId,
                    currentImages, visionRequired);
            saveRunMeta(runId, userId, modelId, pageContext, routedToolNames,
                    null, null, null, null, "NATIVE", List.of(), visionRequired);

            try {
                runWithReactAgent(
                        runId, sessionId, userId, chatModel, routedTools, routedToolNames, ctx,
                        initialMessages, null, null, modelId, pageContext,
                        handle, deadlineNanos, sink);
            } catch (RuntimeException ex) {
                if (handle.cancelFlag.get() || Thread.currentThread().isInterrupted() || hasInterruptedCause(ex)) {
                    throw ex;
                }
                if (isToolCallUnsupported(ex)) {
                    log.info("Model does not support native tool_calls, falling back to JSON ReAct: runId={}", runId);
                    saveRunMeta(runId, userId, modelId, pageContext, routedToolNames,
                            null, null, null, null, "JSON_FALLBACK", List.of());
                    runWithJsonFallback(
                            runId, sessionId, userId, chatModel, routedTools, routedToolNames, ctx,
                            initialMessages, modelId, pageContext,
                            handle, deadlineNanos, sink);
                } else {
                    throw ex;
                }
            }
        } catch (Throwable ex) {
            handleRunFailure(runId, sessionId, userId, handle, ex, sink);
        } finally {
            handle.cancelTimeout();
            activeRuns.remove(runId, handle);
        }
    }

    private void executeApprovedResume(
            AgentPendingAction action,
            PlatformAgentTool tool,
            long userId,
            String username,
            Set<String> permissions,
            RunHandle handle,
            AgentEventSink sink) {
        long runId = action.runId();
        long sessionId = action.sessionId();
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(RUN_TIMEOUT_SECONDS);
        try {
            if (isCancelledOrExpired(handle, deadlineNanos, runId, sessionId, userId, sink)) {
                return;
            }
            JsonNode meta = checkpointSaver.loadMeta(runId, userId).orElse(null);
            Long modelId = (meta != null && meta.hasNonNull("modelId")) ? meta.get("modelId").asLong() : null;
            Map<String, Object> pageContext = parsePageContext(meta);
            String toolCallId = (meta != null && meta.hasNonNull("pendingToolCallId"))
                    ? meta.get("pendingToolCallId").asText()
                    : "call-" + action.id();
            String hookNodeId = (meta != null && meta.hasNonNull("hookNodeId"))
                    ? meta.get("hookNodeId").asText()
                    : HumanInTheLoopHook.HITL_NODE_NAME;
            String reactMode = (meta != null && meta.hasNonNull("reactMode"))
                    ? meta.get("reactMode").asText()
                    : "NATIVE";
            List<String> routedToolNames = parseStringList(meta, "routedToolNames");
            List<RejectedToolCall> extraRejected = parseRejectedToolCalls(meta);

            boolean visionRequired = meta != null && meta.path("visionRequired").asBoolean(false);
            ChatModel chatModel = modelFactory.resolveChatModel(modelId, visionRequired);
            AgentRunContext ctx = new AgentRunContext(runId, sessionId, userId, username, permissions, pageContext);

            if ("JSON_FALLBACK".equals(reactMode)) {
                executeFallbackApprovedResume(
                        action, tool, ctx, chatModel, handle, deadlineNanos, sink);
                return;
            }

            List<PlatformAgentTool> routedTools = reconstructRoutedTools(routedToolNames, tool, permissions);
            List<String> effectiveToolNames = routedTools.stream().map(PlatformAgentTool::name).toList();

            ApprovedExecution approved = new ApprovedExecution(action.id(), tool.name(), toolCallId);
            InterruptionMetadata.Builder feedbackBuilder = InterruptionMetadata.builder()
                    .nodeId(hookNodeId)
                    .addToolFeedback(ToolFeedback.builder()
                            .id(toolCallId)
                            .name(tool.name())
                            .arguments(action.argsJson() == null ? "{}" : action.argsJson())
                            .result(FeedbackResult.APPROVED)
                            .description("用户已确认执行")
                            .build());
            for (RejectedToolCall extra : extraRejected) {
                feedbackBuilder.addToolFeedback(ToolFeedback.builder()
                        .id(extra.id())
                        .name(extra.name())
                        .arguments(extra.arguments())
                        .result(FeedbackResult.REJECTED)
                        .description(MULTI_ACTION_REJECT_REASON)
                        .build());
            }

            runWithReactAgent(
                    runId, sessionId, userId, chatModel, routedTools, effectiveToolNames, ctx,
                    null, feedbackBuilder.build(), approved, modelId, pageContext,
                    handle, deadlineNanos, sink);
        } catch (Throwable ex) {
            handleRunFailure(runId, sessionId, userId, handle, ex, sink);
        } finally {
            handle.cancelTimeout();
            activeRuns.remove(runId, handle);
        }
    }

    private void executeFallbackApprovedResume(
            AgentPendingAction action,
            PlatformAgentTool tool,
            AgentRunContext ctx,
            ChatModel chatModel,
            RunHandle handle,
            long deadlineNanos,
            AgentEventSink sink) {
        JsonNode args = parseArgsJson(action.argsJson());
        ToolResult result = invokeToolWithAudit(
                tool, args, ctx, action.id(), handle, sink);
        pendingActionStore.markExecuted(action.id(), ctx.userId());

        if (isCancelledOrExpired(handle, deadlineNanos, ctx.runId(), ctx.sessionId(), ctx.userId(), sink)) {
            return;
        }
        String summaryPrompt = "用户已确认并执行了操作 " + tool.name()
                + "，执行结果如下：" + toJsonQuietly(result)
                + "。请用简洁中文向用户汇报执行结果。";
        ChatResponse response = chatModel.call(new Prompt(List.of(
                new SystemMessage("你是平台 AI 助手，请简洁、准确地用中文汇报工具执行结果。"),
                new UserMessage(summaryPrompt))));
        String content = extractAssistantText(response);
        if (content.isBlank()) {
            content = result.summary();
        }
        if (handle.cancelFlag.get()) {
            isCancelledOrExpired(handle, deadlineNanos, ctx.runId(), ctx.sessionId(), ctx.userId(), sink);
            return;
        }
        sink.contentDelta(content);
        persistAssistantAndComplete(ctx.runId(), ctx.sessionId(), ctx.userId(), content, chatModel, handle, sink);
    }

    private void handleRejectedAction(AgentPendingAction action, long userId, AgentEventSink sink) {
        String message = "已取消执行高风险操作：" + action.toolName() + "（用户未确认）。";
        messageStore.append(
                action.sessionId(),
                userId,
                action.runId(),
                AgentSessionModels.ROLE_ASSISTANT,
                message,
                null,
                null,
                null,
                null);
        runStore.markStatus(
                action.runId(), userId, AgentSessionModels.RUN_CANCELLED, "用户拒绝执行: " + action.toolName());
        sink.contentDelta(message);
        sink.runCompleted(action.runId(), action.sessionId(), AgentSessionModels.RUN_CANCELLED, message);
    }

    private void runWithReactAgent(
            long runId,
            long sessionId,
            long userId,
            ChatModel chatModel,
            List<PlatformAgentTool> routedTools,
            List<String> routedToolNames,
            AgentRunContext ctx,
            List<Message> initialMessages,
            InterruptionMetadata resumeFeedback,
            ApprovedExecution approved,
            Long modelId,
            Map<String, Object> pageContext,
            RunHandle handle,
            long deadlineNanos,
            AgentEventSink sink) throws Exception {
        List<ToolCallback> callbacks = new ArrayList<>(routedTools.size());
        HumanInTheLoopHook.Builder hitlBuilder = HumanInTheLoopHook.builder();
        boolean hasHighRisk = false;
        for (PlatformAgentTool tool : routedTools) {
            callbacks.add(new InstrumentedToolCallback(tool, ctx, approved, handle, sink));
            if (tool.riskLevel() == RiskLevel.HIGH_RISK) {
                hitlBuilder.approvalOn(tool.name(), tool.description());
                hasHighRisk = true;
            }
        }

        List<Hook> hooks = new ArrayList<>();
        hooks.add(ToolCallLimitHook.builder()
                .runLimit(MAX_STEPS)
                .exitBehavior(ToolCallLimitHook.ExitBehavior.END)
                .build());
        if (hasHighRisk) {
            hooks.add(hitlBuilder.build());
        }

        SaverConfig saverConfig = SaverConfig.builder().register(checkpointSaver).build();
        CompileConfig compileConfig = CompileConfig.builder()
                .saverConfig(saverConfig)
                .recursionLimit(MAX_STEPS * 3 + 5)
                .build();

        String systemPrompt = buildSystemPrompt(pageContext);
        ReactAgent agent = ReactAgent.builder()
                .name("governance_copilot")
                .description("数据治理平台全局 AI 助手")
                .systemPrompt(systemPrompt)
                .model(chatModel)
                .tools(callbacks)
                .hooks(hooks)
                .compileConfig(compileConfig)
                .build();

        String threadId = MysqlCheckpointSaver.threadIdFor(runId, userId);
        RunnableConfig.Builder cfgBuilder = RunnableConfig.builder().threadId(threadId);
        if (resumeFeedback != null) {
            cfgBuilder.addHumanFeedback(resumeFeedback);
        }
        RunnableConfig runnableConfig = cfgBuilder.build();

        Flux<NodeOutput> stream = (resumeFeedback != null)
                ? agent.stream(Map.of(), runnableConfig)
                : agent.stream(initialMessages, runnableConfig);

        StringBuilder streamedContent = new StringBuilder();
        AssistantMessage lastAssistantMessage = null;
        InterruptionMetadata interruption = null;

        Iterator<NodeOutput> iterator = stream.toIterable().iterator();
        while (iterator.hasNext()) {
            if (isCancelledOrExpired(handle, deadlineNanos, runId, sessionId, userId, sink)) {
                return;
            }
            NodeOutput output = iterator.next();
            if (output instanceof InterruptionMetadata im) {
                interruption = im;
                break;
            }
            if (output instanceof StreamingOutput<?> so) {
                String chunk = so.chunk();
                if (chunk != null && !chunk.isEmpty()) {
                    streamedContent.append(chunk);
                    sink.contentDelta(chunk);
                }
                if (so.message() instanceof AssistantMessage am) {
                    lastAssistantMessage = am;
                }
            } else if (output != null && output.state() != null) {
                AssistantMessage am = findLastAssistantMessage(output.state());
                if (am != null) {
                    lastAssistantMessage = am;
                }
            }
        }

        if (isCancelledOrExpired(handle, deadlineNanos, runId, sessionId, userId, sink)) {
            return;
        }

        if (interruption != null) {
            if (interruption.toolFeedbacks().isEmpty()) {
                String msg = "高风险工具拦截异常：未返回待确认工具详情";
                if (runStore.markStatus(runId, userId, AgentSessionModels.RUN_FAILED, msg)
                        && handle.terminalEmitted.compareAndSet(false, true)) {
                    sink.runError(runId, sessionId, msg);
                }
                return;
            }
            handleInterruption(
                    runId, sessionId, userId, interruption, ctx, modelId, pageContext,
                    routedToolNames, "NATIVE", handle, sink);
            return;
        }

        String finalContent = streamedContent.toString();
        if (finalContent.isBlank() && lastAssistantMessage != null && lastAssistantMessage.getText() != null) {
            finalContent = lastAssistantMessage.getText();
            if (!finalContent.isBlank() && !handle.cancelFlag.get()) {
                sink.contentDelta(finalContent);
            }
        }
        persistAssistantAndComplete(runId, sessionId, userId, finalContent, chatModel, handle, sink);
    }

    private void runWithJsonFallback(
            long runId,
            long sessionId,
            long userId,
            ChatModel chatModel,
            List<PlatformAgentTool> routedTools,
            List<String> routedToolNames,
            AgentRunContext ctx,
            List<Message> initialMessages,
            Long modelId,
            Map<String, Object> pageContext,
            RunHandle handle,
            long deadlineNanos,
            AgentEventSink sink) {
        Map<String, PlatformAgentTool> toolMap = new LinkedHashMap<>();
        for (PlatformAgentTool tool : routedTools) {
            toolMap.put(tool.name(), tool);
        }
        List<Message> conversation = new ArrayList<>();
        conversation.add(new SystemMessage(buildJsonFallbackSystemPrompt(routedTools, pageContext)));
        conversation.addAll(initialMessages);

        for (int step = 0; step < MAX_STEPS; step++) {
            if (isCancelledOrExpired(handle, deadlineNanos, runId, sessionId, userId, sink)) {
                return;
            }
            ChatResponse response = chatModel.call(new Prompt(conversation));
            if (isCancelledOrExpired(handle, deadlineNanos, runId, sessionId, userId, sink)) {
                return;
            }
            String rawText = extractAssistantText(response);
            JsonNode parsed = tryParseJsonObject(rawText);
            if (parsed != null && parsed.hasNonNull("tool")) {
                String toolName = parsed.get("tool").asText();
                JsonNode args = parseFallbackArgs(parsed.get("args"));
                PlatformAgentTool tool = toolMap.get(toolName);
                if (tool == null) {
                    conversation.add(new AssistantMessage(rawText));
                    conversation.add(new UserMessage("工具不可用或无权限: " + toolName + "，请直接用中文回复用户或选择其他工具。"));
                    continue;
                }
                if (tool.riskLevel() == RiskLevel.HIGH_RISK) {
                    String callId = "fallback-" + System.nanoTime();
                    suspendHighRiskTool(
                            runId, sessionId, userId, tool, callId, args, ctx,
                            modelId, pageContext, routedToolNames,
                            HumanInTheLoopHook.HITL_NODE_NAME, "JSON_FALLBACK", List.of(), handle, sink);
                    return;
                }
                ToolResult result = invokeToolWithAudit(tool, args, ctx, null, handle, sink);
                conversation.add(new AssistantMessage(rawText));
                conversation.add(new UserMessage("工具 " + toolName + " 返回结果：" + toJsonQuietly(result)));
                continue;
            }

            String finalAnswer = (parsed != null && parsed.hasNonNull("final"))
                    ? parsed.get("final").asText()
                    : rawText;
            if (!finalAnswer.isBlank() && !handle.cancelFlag.get()) {
                sink.contentDelta(finalAnswer);
            }
            persistAssistantAndComplete(runId, sessionId, userId, finalAnswer, chatModel, handle, sink);
            return;
        }

        String limitMsg = "已达到最大执行步数（" + MAX_STEPS + " 步），任务自动结束。";
        if (!handle.cancelFlag.get()) {
            sink.contentDelta(limitMsg);
        }
        persistAssistantAndComplete(runId, sessionId, userId, limitMsg, chatModel, handle, sink);
    }

    private void handleInterruption(
            long runId,
            long sessionId,
            long userId,
            InterruptionMetadata interruption,
            AgentRunContext ctx,
            Long modelId,
            Map<String, Object> pageContext,
            List<String> routedToolNames,
            String reactMode,
            RunHandle handle,
            AgentEventSink sink) {
        List<ToolFeedback> allFeedbacks = interruption.toolFeedbacks();
        ToolFeedback first = allFeedbacks.get(0);
        PlatformAgentTool tool = registry.find(first.getName())
                .orElseThrow(() -> new IllegalStateException("拦截到的工具不存在: " + first.getName()));
        JsonNode args = parseArgsJson(first.getArguments());
        String callId = first.getId() == null ? "call-" + System.nanoTime() : first.getId();
        String hookNodeId = interruption.node() == null ? HumanInTheLoopHook.HITL_NODE_NAME : interruption.node();

        List<RejectedToolCall> extraRejected = new ArrayList<>();
        for (int i = 1; i < allFeedbacks.size(); i++) {
            ToolFeedback extra = allFeedbacks.get(i);
            extraRejected.add(new RejectedToolCall(
                    extra.getId() == null ? "call-extra-" + i : extra.getId(),
                    extra.getName(),
                    extra.getArguments() == null ? "{}" : extra.getArguments()));
        }

        suspendHighRiskTool(
                runId, sessionId, userId, tool, callId, args, ctx,
                modelId, pageContext, routedToolNames, hookNodeId, reactMode, extraRejected, handle, sink);
    }

    private void suspendHighRiskTool(
            long runId,
            long sessionId,
            long userId,
            PlatformAgentTool tool,
            String toolCallId,
            JsonNode args,
            AgentRunContext ctx,
            Long modelId,
            Map<String, Object> pageContext,
            List<String> routedToolNames,
            String hookNodeId,
            String reactMode,
            List<RejectedToolCall> extraRejected,
            RunHandle handle,
            AgentEventSink sink) {
        // Transition state BEFORE creating the pending action so a racing cancel() never leaves an orphan PENDING row.
        if (handle.cancelFlag.get()
                || !runStore.markStatus(runId, userId, AgentSessionModels.RUN_WAITING_CONFIRM, null)) {
            return;
        }

        ToolPreview preview = tool.preview(args, ctx);
        String argsJson = toJsonQuietly(args);
        String previewJson = toJsonQuietly(preview);
        Instant expiresAt = Instant.now().plus(AgentPendingActionStore.DEFAULT_EXPIRES_DURATION);

        AgentPendingAction pending = pendingActionStore.create(
                runId, sessionId, userId, tool.name(), tool.riskLevel().name(), argsJson, previewJson, expiresAt);

        saveRunMeta(runId, userId, modelId, pageContext, routedToolNames,
                pending.id(), toolCallId, tool.name(), hookNodeId, reactMode, extraRejected);

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("type", "confirm_card");
        card.put("actionId", pending.id());
        card.put("toolName", tool.name());
        card.put("riskLevel", tool.riskLevel().name());
        card.put("preview", preview);
        card.put("expiresAt", expiresAt.toString());
        card.put("status", pending.status());

        String promptText = extraRejected.isEmpty()
                ? "需要您确认执行高风险操作：" + tool.name()
                : "需要您确认执行高风险操作：" + tool.name()
                + "（其余 " + extraRejected.size() + " 个并发高风险请求已暂缓，" + MULTI_ACTION_REJECT_REASON + "）";

        messageStore.append(
                sessionId,
                userId,
                runId,
                AgentSessionModels.ROLE_ASSISTANT,
                promptText,
                null,
                null,
                toJsonQuietly(List.of(card)),
                null);

        if (!handle.cancelFlag.get() && handle.terminalEmitted.compareAndSet(false, true)) {
            sink.confirmRequired(pending.id(), tool.name(), tool.riskLevel().name(), preview, expiresAt, pending.status());
        }
    }

    private ToolResult invokeToolWithAudit(
            PlatformAgentTool tool,
            JsonNode args,
            AgentRunContext ctx,
            Long approvedActionId,
            RunHandle handle,
            AgentEventSink sink) {
        if (handle.cancelFlag.get()) {
            return ToolResult.fail("任务已取消");
        }
        String toolCallId = "tc-" + ctx.runId() + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        if (!ctx.hasAllPermissions(tool.requiredPermissions())) {
            ToolResult denied = ToolResult.fail("无权限执行工具: " + tool.name());
            sink.toolStart(toolCallId, tool.name(), tool.riskLevel().name(), redactNode(args));
            sink.toolResult(toolCallId, tool.name(), false, denied.summary(), denied.data());
            return denied;
        }
        JsonNode redactedArgs = redactNode(args);
        runStore.incrementStep(ctx.runId(), ctx.userId());
        sink.toolStart(toolCallId, tool.name(), tool.riskLevel().name(), redactedArgs);

        ToolResult result;
        Throwable failure = null;
        try {
            result = tool.execute(args, ctx);
            if (result == null) {
                result = ToolResult.fail("工具未返回结果: " + tool.name());
            }
        } catch (RuntimeException ex) {
            failure = ex;
            String errMsg = safeErrorMessage(ex);
            log.warn("Agent tool failed: runId={}, tool={}, error={}", ctx.runId(), tool.name(), errMsg, ex);
            result = ToolResult.fail("工具执行失败: " + errMsg);
        }

        if (approvedActionId != null) {
            pendingActionStore.markExecuted(approvedActionId, ctx.userId());
        }

        if (tool.riskLevel() == RiskLevel.WRITE || tool.riskLevel() == RiskLevel.HIGH_RISK) {
            String auditMsg = result.summary() + " | args="
                    + AgentSessionModels.truncate(toJsonQuietly(redactedArgs), 160);
            recordToolAudit(ctx.userId(), ctx.username(), tool.name(), failure == null && result.ok(), auditMsg);
        }

        Map<String, Object> toolCallRecord = new LinkedHashMap<>();
        toolCallRecord.put("toolName", tool.name());
        toolCallRecord.put("riskLevel", tool.riskLevel().name());
        toolCallRecord.put("args", redactedArgs);
        toolCallRecord.put("ok", result.ok());
        toolCallRecord.put("summary", result.summary());

        String cardsJson = result.uiActions().isEmpty() ? null : toJsonQuietly(result.uiActions());
        messageStore.append(
                ctx.sessionId(),
                ctx.userId(),
                ctx.runId(),
                AgentSessionModels.ROLE_TOOL,
                result.summary(),
                toJsonQuietly(toolCallRecord),
                null,
                cardsJson,
                null);

        sink.toolResult(toolCallId, tool.name(), result.ok(), result.summary(), result.data());
        for (Map<String, Object> uiAction : result.uiActions()) {
            sink.uiAction(uiAction);
        }
        return result;
    }

    private void persistAssistantAndComplete(
            long runId,
            long sessionId,
            long userId,
            String finalContent,
            ChatModel chatModel,
            RunHandle handle,
            AgentEventSink sink) {
        if (handle.cancelFlag.get()) {
            runStore.markStatus(runId, userId, AgentSessionModels.RUN_CANCELLED, "用户主动取消");
            if (handle.terminalEmitted.compareAndSet(false, true)) {
                sink.runCompleted(runId, sessionId, AgentSessionModels.RUN_CANCELLED, "任务已取消");
            }
            return;
        }
        if (!runStore.markStatus(runId, userId, AgentSessionModels.RUN_COMPLETED, null)) {
            return;
        }
        String safeContent = finalContent == null ? "" : finalContent;
        messageStore.append(
                sessionId,
                userId,
                runId,
                AgentSessionModels.ROLE_ASSISTANT,
                safeContent,
                null,
                null,
                null,
                null);
        if (handle.terminalEmitted.compareAndSet(false, true)) {
            sink.runCompleted(runId, sessionId, AgentSessionModels.RUN_COMPLETED, safeContent);
        }
        scheduleSessionAutoTitle(sessionId, userId, safeContent, chatModel);
    }

    /** 首轮问答完成后，为仍使用默认标题的会话异步生成简洁标题（不阻塞回复收尾）。 */
    private void scheduleSessionAutoTitle(
            long sessionId,
            long userId,
            String assistantAnswer,
            ChatModel chatModel) {
        AgentSession session = sessionStore.findById(sessionId, userId).orElse(null);
        if (session == null || !AgentSessionStore.isDefaultTitle(session.title())) {
            return;
        }
        if (!titleNamingSessions.add(sessionId)) {
            return;
        }
        try {
            executor.submit(() -> {
                try {
                    generateAndApplySessionTitle(sessionId, userId, assistantAnswer, chatModel);
                } catch (RuntimeException ex) {
                    log.debug("Automatic session title generation failed: sessionId={}, error={}", sessionId, ex.getMessage());
                } finally {
                    titleNamingSessions.remove(sessionId);
                }
            });
        } catch (RuntimeException ex) {
            titleNamingSessions.remove(sessionId);
            log.debug("Unable to schedule automatic session title: sessionId={}, error={}", sessionId, ex.getMessage());
        }
    }

    private void generateAndApplySessionTitle(
            long sessionId,
            long userId,
            String assistantAnswer,
            ChatModel chatModel) {
        AgentSession session = sessionStore.findById(sessionId, userId).orElse(null);
        if (session == null || !AgentSessionStore.isDefaultTitle(session.title())) {
            return;
        }
        List<AgentMessage> recent = messageStore.listRecent(sessionId, userId, 6);
        String question = "";
        for (AgentMessage message : recent) {
            if (AgentSessionModels.ROLE_USER.equals(message.role())
                    && message.content() != null && !message.content().isBlank()) {
                question = message.content().strip();
                break;
            }
        }
        if (question.isBlank()) {
            for (AgentMessage message : recent) {
                if (AgentSessionModels.ROLE_USER.equals(message.role())
                        && !parseAttachmentIds(message.attachmentsJson()).isEmpty()
                        && !resolveImageAttachments(userId, parseAttachmentIds(message.attachmentsJson())).isEmpty()) {
                    question = "图片识别";
                    break;
                }
            }
        }
        if (question.isBlank()) {
            return;
        }
        String generated;
        try {
            generated = requestSessionTitle(chatModel, question, assistantAnswer);
        } catch (RuntimeException ex) {
            log.debug("Session title model call failed: sessionId={}, error={}", sessionId, ex.getMessage());
            generated = "";
        }
        String title = sanitizeGeneratedTitle(generated);
        if (title.isBlank()) {
            title = fallbackTitleFromQuestion(question);
        }
        if (title.isBlank()) {
            return;
        }
        if (sessionStore.updateTitleIfDefault(sessionId, userId, title)) {
            log.debug("Auto-named agent session: sessionId={}, title={}", sessionId, title);
        }
    }

    private String requestSessionTitle(ChatModel chatModel, String question, String answer) {
        String safeQuestion = AgentSessionModels.truncate(stripForTitle(question), 600);
        String safeAnswer = AgentSessionModels.truncate(stripForTitle(answer), 900);
        String systemPrompt = "你是会话标题生成助手。请根据用户的问题和助手回答，提炼一个简洁、具体的会话标题。要求："
                + "1) 优先使用中文，长度 4 到 16 个字，最多不超过 20 个字；2) 概括对话主题或用户核心诉求，不要照抄整句；"
                + "3) 不要使用引号、书名号、感叹号、句号等标点，不要以「关于」「会话」「标题」开头；"
                + "4) 只输出标题本身，不要解释。若对话主要使用英文，则输出不超过 8 个英文单词的标题。";
        String userPrompt = "用户问题：\n" + safeQuestion + "\n\n助手回答：\n" + safeAnswer
                + "\n\n请直接输出会话标题：";
        ChatResponse response = chatModel.call(new Prompt(List.of(
                new SystemMessage(systemPrompt),
                new UserMessage(userPrompt))));
        return extractAssistantText(response);
    }

    private static String stripForTitle(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String cleaned = text.replaceAll("(?s)```[a-zA-Z0-9_-]*\\s.*?```", " ");
        cleaned = cleaned.replaceAll("\\s+", " ").strip();
        return cleaned;
    }

    static String sanitizeGeneratedTitle(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String firstLine = "";
        for (String line : raw.split("\\R")) {
            if (!line.isBlank()) {
                firstLine = line.strip();
                break;
            }
        }
        String title = firstLine
                .replaceFirst("^(?:会话)?标题\\s*[:：]\\s*", "")
                .replaceFirst("^Title\\s*[:：]\\s*", "")
                .replaceFirst("^[\\s\"'“”‘’「」『』《》【】#*`]+", "")
                .replaceAll("[\\s\"'“”‘’「」『』《》【】。！？!?，,；;：:]+$", "")
                .replaceAll("\\s+", " ")
                .strip();
        if (title.length() > 24) {
            title = title.substring(0, 24).strip();
        }
        return title;
    }

    private static String fallbackTitleFromQuestion(String question) {
        if (question == null || question.isBlank()) {
            return "";
        }
        String cleaned = stripForTitle(question)
                .replaceAll("[#>*_`~|]+", " ")
                .replaceAll("\\s+", " ")
                .strip();
        return sanitizeGeneratedTitle(cleaned);
    }

    private boolean isCancelledOrExpired(
            RunHandle handle,
            long deadlineNanos,
            long runId,
            long sessionId,
            long userId,
            AgentEventSink sink) {
        if (handle.timedOut.get() || System.nanoTime() > deadlineNanos) {
            handle.timedOut.set(true);
            handle.cancelFlag.set(true);
            String msg = "执行超时（超过 " + RUN_TIMEOUT_SECONDS + " 秒）";
            runStore.markStatus(runId, userId, AgentSessionModels.RUN_FAILED, msg);
            if (handle.terminalEmitted.compareAndSet(false, true)) {
                sink.runError(runId, sessionId, msg);
            }
            return true;
        }
        if (handle.cancelFlag.get() || Thread.currentThread().isInterrupted()) {
            runStore.markStatus(runId, userId, AgentSessionModels.RUN_CANCELLED, "用户主动取消");
            if (handle.terminalEmitted.compareAndSet(false, true)) {
                sink.runCompleted(runId, sessionId, AgentSessionModels.RUN_CANCELLED, "任务已取消");
            }
            return true;
        }
        return false;
    }

    private void handleRunFailure(
            long runId,
            long sessionId,
            long userId,
            RunHandle handle,
            Throwable ex,
            AgentEventSink sink) {
        if (handle.timedOut.get()) {
            String msg = "执行超时（超过 " + RUN_TIMEOUT_SECONDS + " 秒）";
            runStore.markStatus(runId, userId, AgentSessionModels.RUN_FAILED, msg);
            if (handle.terminalEmitted.compareAndSet(false, true)) {
                sink.runError(runId, sessionId, msg);
            }
            return;
        }
        if (ex instanceof InterruptedException
                || Thread.currentThread().isInterrupted()
                || hasInterruptedCause(ex)
                || handle.cancelFlag.get()) {
            Thread.currentThread().interrupt();
            runStore.markStatus(runId, userId, AgentSessionModels.RUN_CANCELLED, "用户主动取消");
            if (handle.terminalEmitted.compareAndSet(false, true)) {
                sink.runCompleted(runId, sessionId, AgentSessionModels.RUN_CANCELLED, "任务已取消");
            }
            return;
        }
        String msg = safeErrorMessage(ex);
        log.warn("Agent run failed: runId={}, userId={}, error={}", runId, userId, msg, ex);
        if (runStore.markStatus(runId, userId, AgentSessionModels.RUN_FAILED, msg)
                && handle.terminalEmitted.compareAndSet(false, true)) {
            sink.runError(runId, sessionId, msg);
        }
    }

    private List<PlatformAgentTool> reconstructRoutedTools(
            List<String> routedToolNames,
            PlatformAgentTool approvedTool,
            Set<String> permissions) {
        List<PlatformAgentTool> result = new ArrayList<>();
        if (routedToolNames != null && !routedToolNames.isEmpty()) {
            for (String name : routedToolNames) {
                registry.find(name).ifPresent(t -> {
                    Set<String> req = t.requiredPermissions() == null ? Set.of() : t.requiredPermissions();
                    if (permissions.containsAll(req)) {
                        result.add(t);
                    }
                });
            }
        }
        if (result.stream().noneMatch(t -> t.name().equals(approvedTool.name()))) {
            result.add(approvedTool);
        }
        return result;
    }

    private String maybeCompactContext(
            AgentSession session,
            long userId,
            List<AgentMessage> recent,
            ChatModel chatModel,
            int maxContextTokens) {
        String existingSummary = session.summaryText();
        CompactionPlan plan = compactor.planCompaction(existingSummary, recent, maxContextTokens);
        if (!plan.needed() || plan.textToSummarize().isBlank()) {
            return existingSummary;
        }
        String compacted;
        try {
            ChatResponse resp = chatModel.call(new Prompt(List.of(
                    new SystemMessage("请将以下历史对话压缩为不超过 400 字的简洁中文摘要，保留关键实体、ID 与用户目标。"),
                    new UserMessage(plan.textToSummarize()))));
            compacted = extractAssistantText(resp);
        } catch (RuntimeException ex) {
            compacted = AgentSessionModels.truncate(plan.textToSummarize(), 800);
        }
        if (compacted != null && !compacted.isBlank()) {
            sessionStore.updateSummary(session.id(), userId, compacted);
            return compacted;
        }
        return existingSummary;
    }

    private List<Message> buildInitialMessages(
            List<AgentMessage> recent,
            String summaryText,
            String currentUserMessage,
            List<Long> attachmentIds,
            Map<String, Object> pageContext,
            long userId,
            List<AgentAttachment> currentImages,
            boolean visionRequired) {
        List<Message> messages = new ArrayList<>();
        if (summaryText != null && !summaryText.isBlank()) {
            messages.add(new UserMessage("【历史对话摘要】\n" + summaryText.trim()));
        }
        int historyEnd = recent.size();
        if (historyEnd > 0 && AgentSessionModels.ROLE_USER.equals(recent.get(historyEnd - 1).role())
                && currentUserMessage.equals(recent.get(historyEnd - 1).content())) {
            historyEnd--;
        }
        int start = Math.max(0, historyEnd - ContextWindowCompactor.DEFAULT_KEEP_RECENT);

        List<AgentAttachment> safeCurrentImages = currentImages == null ? List.of() : currentImages;
        int remainingImageBudget = Math.max(0, MAX_CONTEXT_IMAGES - safeCurrentImages.size());
        Map<Integer, List<Media>> historyMedia = new HashMap<>();
        if (visionRequired && remainingImageBudget > 0) {
            int historyImageMessages = 0;
            for (int i = historyEnd - 1;
                 i >= start && historyImageMessages < MAX_HISTORY_IMAGE_MESSAGES && remainingImageBudget > 0;
                 i--) {
                AgentMessage m = recent.get(i);
                if (!AgentSessionModels.ROLE_USER.equals(m.role())) {
                    continue;
                }
                List<Long> ids = parseAttachmentIds(m.attachmentsJson());
                if (ids.isEmpty()) {
                    continue;
                }
                List<AgentAttachment> images = resolveImageAttachments(userId, ids);
                if (images.isEmpty()) {
                    continue;
                }
                List<AgentAttachment> selected = images.subList(0, Math.min(images.size(), remainingImageBudget));
                List<Media> media = buildMedia(selected);
                if (!media.isEmpty()) {
                    historyMedia.put(i, media);
                    remainingImageBudget -= media.size();
                    historyImageMessages++;
                }
            }
        }

        for (int i = start; i < historyEnd; i++) {
            AgentMessage m = recent.get(i);
            if (m.content() == null || m.content().isBlank()) {
                continue;
            }
            if (AgentSessionModels.ROLE_USER.equals(m.role())) {
                List<Media> media = historyMedia.get(i);
                if (media != null && !media.isEmpty()) {
                    messages.add(UserMessage.builder().text(m.content()).media(media).build());
                } else {
                    messages.add(new UserMessage(m.content()));
                }
            } else if (AgentSessionModels.ROLE_ASSISTANT.equals(m.role())) {
                messages.add(new AssistantMessage(m.content()));
            }
        }
        StringBuilder current = new StringBuilder(
                currentUserMessage == null || currentUserMessage.isBlank() ? "" : currentUserMessage);
        if (visionRequired && current.length() == 0) {
            current.append(IMAGE_ONLY_PROMPT);
        }
        if (attachmentIds != null && !attachmentIds.isEmpty()) {
            current.append("\n（本次附带附件 ID：").append(attachmentIds).append("）");
        }
        if (pageContext != null && !pageContext.isEmpty()) {
            current.append("\n（当前页面上下文：").append(toJsonQuietly(pageContext)).append("）");
        }
        List<Media> currentMedia = visionRequired ? buildMedia(safeCurrentImages) : List.of();
        if (!currentMedia.isEmpty()) {
            messages.add(UserMessage.builder().text(current.toString()).media(currentMedia).build());
        } else {
            messages.add(new UserMessage(current.toString()));
        }
        return messages;
    }

    private List<Long> parseAttachmentIds(String attachmentsJson) {
        if (attachmentsJson == null || attachmentsJson.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(attachmentsJson);
            if (!node.isArray()) {
                return List.of();
            }
            List<Long> ids = new ArrayList<>();
            for (JsonNode item : node) {
                if (item.isNumber()) {
                    ids.add(item.asLong());
                } else if (item.isTextual()) {
                    try {
                        ids.add(Long.parseLong(item.asText().trim()));
                    } catch (NumberFormatException ignored) {
                        // Ignore malformed attachment id entries.
                    }
                } else if (item.isObject() && item.hasNonNull("id")) {
                    ids.add(item.path("id").asLong());
                }
            }
            return ids;
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    private boolean hasRecentImageContext(List<AgentMessage> recent, long userId) {
        if (recent == null || recent.isEmpty()) {
            return false;
        }
        int start = Math.max(0, recent.size() - ContextWindowCompactor.DEFAULT_KEEP_RECENT);
        for (int i = recent.size() - 1; i >= start; i--) {
            AgentMessage message = recent.get(i);
            if (!AgentSessionModels.ROLE_USER.equals(message.role())) {
                continue;
            }
            List<Long> ids = parseAttachmentIds(message.attachmentsJson());
            if (ids.isEmpty()) {
                continue;
            }
            if (!resolveImageAttachments(userId, ids).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private List<AgentAttachment> resolveImageAttachments(long userId, List<Long> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        List<AgentAttachment> result = new ArrayList<>();
        Instant now = Instant.now();
        for (Long id : attachmentIds) {
            if (id == null || id <= 0 || result.size() >= MAX_IMAGES_PER_MESSAGE) {
                continue;
            }
            AgentAttachment attachment = attachmentStore.findById(id, userId).orElse(null);
            if (attachment == null) {
                continue;
            }
            if (attachment.expiresAt() != null && !attachment.expiresAt().isAfter(now)) {
                continue;
            }
            if (ImageInspectionService.isImageAttachment(attachment)) {
                result.add(attachment);
            }
        }
        return result;
    }

    private List<Media> buildMedia(List<AgentAttachment> images) {
        List<Media> media = new ArrayList<>();
        for (AgentAttachment attachment : images) {
            try {
                Path path = resolveUploadPath(attachment.storagePath());
                if (path == null || !Files.isRegularFile(path)) {
                    log.warn("图片附件文件不存在，跳过: attachmentId={}", attachment.id());
                    continue;
                }
                byte[] bytes = Files.readAllBytes(path);
                if (bytes.length == 0) {
                    continue;
                }
                String contentType = attachment.contentType();
                if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
                    contentType = contentTypeFromName(attachment.fileName());
                }
                media.add(Media.builder()
                        .mimeType(MimeType.valueOf(contentType))
                        .data(new ByteArrayResource(bytes))
                        .build());
            } catch (IOException | RuntimeException ex) {
                log.warn("读取图片附件失败，已跳过: attachmentId={}, reason={}", attachment.id(), ex.getMessage());
            }
        }
        return media;
    }

    private Path resolveUploadPath(String storagePath) {
        if (storagePath == null || storagePath.isBlank() || storagePath.indexOf('\0') >= 0) {
            return null;
        }
        Path resolved = uploadBaseDir.resolve(storagePath.trim()).normalize();
        if (!resolved.startsWith(uploadBaseDir)) {
            return null;
        }
        return resolved;
    }

    private static String contentTypeFromName(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return "image/png";
    }

    private void saveRunMeta(
            long runId,
            long userId,
            Long modelId,
            Map<String, Object> pageContext,
            List<String> routedToolNames,
            Long pendingActionId,
            String pendingToolCallId,
            String pendingToolName,
            String hookNodeId,
            String reactMode,
            List<RejectedToolCall> rejectedToolCalls) {
        saveRunMeta(runId, userId, modelId, pageContext, routedToolNames, pendingActionId,
                pendingToolCallId, pendingToolName, hookNodeId, reactMode, rejectedToolCalls, false);
    }

    private void saveRunMeta(
            long runId,
            long userId,
            Long modelId,
            Map<String, Object> pageContext,
            List<String> routedToolNames,
            Long pendingActionId,
            String pendingToolCallId,
            String pendingToolName,
            String hookNodeId,
            String reactMode,
            List<RejectedToolCall> rejectedToolCalls,
            boolean visionRequired) {
        ObjectNode meta = objectMapper.createObjectNode();
        boolean keepVision = visionRequired;
        if (!keepVision) {
            JsonNode existingMeta = checkpointSaver.loadMeta(runId, userId).orElse(null);
            keepVision = existingMeta != null && existingMeta.path("visionRequired").asBoolean(false);
        }
        if (keepVision) {
            meta.put("visionRequired", true);
        }
        if (modelId != null && modelId > 0) {
            meta.put("modelId", modelId);
        }
        if (pageContext != null && !pageContext.isEmpty()) {
            meta.set("pageContext", objectMapper.valueToTree(pageContext));
        }
        if (routedToolNames != null && !routedToolNames.isEmpty()) {
            ArrayNode names = meta.putArray("routedToolNames");
            for (String n : routedToolNames) {
                names.add(n);
            }
        }
        if (pendingActionId != null) {
            meta.put("pendingActionId", pendingActionId);
        }
        if (pendingToolCallId != null) {
            meta.put("pendingToolCallId", pendingToolCallId);
        }
        if (pendingToolName != null) {
            meta.put("pendingToolName", pendingToolName);
        }
        if (hookNodeId != null) {
            meta.put("hookNodeId", hookNodeId);
        }
        meta.put("reactMode", reactMode == null ? "NATIVE" : reactMode);
        if (rejectedToolCalls != null && !rejectedToolCalls.isEmpty()) {
            ArrayNode rejected = meta.putArray("rejectedToolCalls");
            for (RejectedToolCall rc : rejectedToolCalls) {
                ObjectNode item = rejected.addObject();
                item.put("id", rc.id());
                item.put("name", rc.name());
                item.put("arguments", rc.arguments());
            }
        }
        checkpointSaver.saveMeta(runId, userId, meta);
    }

    private Map<String, Object> parsePageContext(JsonNode meta) {
        if (meta == null || !meta.has("pageContext") || !meta.get("pageContext").isObject()) {
            return Map.of();
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = objectMapper.treeToValue(meta.get("pageContext"), Map.class);
            return map == null ? Map.of() : map;
        } catch (JsonProcessingException ex) {
            return Map.of();
        }
    }

    private static List<String> parseStringList(JsonNode meta, String field) {
        if (meta == null || !meta.has(field) || !meta.get(field).isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (JsonNode n : meta.get(field)) {
            if (n != null && n.isTextual()) {
                list.add(n.asText());
            }
        }
        return list;
    }

    private static List<RejectedToolCall> parseRejectedToolCalls(JsonNode meta) {
        if (meta == null || !meta.has("rejectedToolCalls") || !meta.get("rejectedToolCalls").isArray()) {
            return List.of();
        }
        List<RejectedToolCall> list = new ArrayList<>();
        for (JsonNode n : meta.get("rejectedToolCalls")) {
            if (n != null && n.isObject() && n.hasNonNull("name")) {
                list.add(new RejectedToolCall(
                        n.path("id").asText(""),
                        n.path("name").asText(),
                        n.path("arguments").asText("{}")));
            }
        }
        return list;
    }

    private void recordToolAudit(
            long userId,
            String username,
            String toolName,
            boolean success,
            String summary) {
        String action = "agent.tool." + toolName;
        String safeUser = (username == null || username.isBlank()) ? "user-" + userId : username;
        Authentication auth = new UsernamePasswordAuthenticationToken(
                new AccountPrincipal(userId, "", safeUser, "", true, List.of()),
                null,
                List.of());
        String msg = AgentSessionModels.truncate(summary == null ? "" : summary, AUDIT_SUMMARY_MAX);
        if (success) {
            auditLog.success(auth, action, "agent_tool", toolName, msg);
        } else {
            auditLog.failure(auth, action, "agent_tool", toolName, msg);
        }
    }

    JsonNode redactNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode copy = objectMapper.createObjectNode();
            node.fields().forEachRemaining(entry -> {
                String key = entry.getKey();
                if (isSensitiveKey(key)) {
                    copy.put(key, "***");
                } else {
                    copy.set(key, redactNode(entry.getValue()));
                }
            });
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = objectMapper.createArrayNode();
            for (JsonNode child : node) {
                copy.add(redactNode(child));
            }
            return copy;
        }
        return node;
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String normalized = key.toLowerCase(Locale.ROOT)
                .replace("-", "")
                .replace("_", "");
        for (String sensitive : SENSITIVE_KEYS_NORMALIZED) {
            if (normalized.contains(sensitive)) {
                return true;
            }
        }
        return false;
    }

    private String buildSystemPrompt(Map<String, Object> pageContext) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是企业级数据治理平台的全局 AI 助手（Copilot）。请使用简洁、准确的中文回答用户问题。\n");
        sb.append("只允许调用已提供的工具，禁止捏造不存在的 ID、表名或执行结果。\n");
        appendManualGuide(sb);
        appendRichAnswerGuide(sb);
        if (pageContext != null && !pageContext.isEmpty()) {
            sb.append("当前用户所在页面上下文：").append(pageContext).append('\n');
        }
        return sb.toString();
    }

    /**
     * 手册引导约定与目录清单。
     *
     * <p>这里只注入「有什么、在哪」（约 440 token），不注入正文：绝大多数提问与操作手册无关，
     * 每轮都塞进 2 万 token 的全文既慢又贵。由模型自己判断该读哪一页，再用 manual.read 按需取整页。
     *
     * <p>目录每次对话都重新生成，所以在挂外部手册目录的部署下，改完 md 下一轮对话即读到新内容。
     */
    private void appendManualGuide(StringBuilder sb) {
        String catalog;
        try {
            catalog = manualLibrary.catalog();
        } catch (RuntimeException e) {
            log.warn("Failed to build manual catalog", e);
            catalog = "";
        }
        if (catalog.isBlank()) {
            return;
        }
        sb.append("\n关于平台怎么用（面向不熟悉数据治理的新手）：\n");
        sb.append("- 遇到「这个功能怎么用」「在哪里操作」「步骤是什么」「我不懂数据治理，该怎么开始」这类问题时，"
                + "必须先调用 manual.read 读取对应的手册页面，依据手册内容作答，不要凭通用常识泛泛而谈。\n");
        sb.append("- 回答要写成可照做的有序步骤，保留手册里的真实菜单路径与按钮名称，不要改写或杜撰；"
                + "手册没写的操作，明确说手册暂未覆盖，不要推测。\n");
        sb.append("- 回答末尾用 Markdown 链接给出手册原文地址，例如 [查看手册](/manual/guide/quickstart/)。\n");
        sb.append("- 与平台使用无关的问题（如查询业务数据、执行操作）不需要读手册，直接用工具处理。\n\n");
        sb.append(catalog).append('\n');
    }

    /**
     * 富交互回复排版约定：客户端会解析 ```answer-ui 围栏中的 JSON 行并渲染为行内富数据块
     * （指标 / 折线柱状图 / 表格 / 下一步选择），其余内容仍按 Markdown 渲染。
     */
    private static void appendRichAnswerGuide(StringBuilder sb) {
        sb.append("回答排版规则：\n");
        sb.append("- 默认使用简洁的中文 Markdown。需要展示关键指标、趋势、明细表或可点击的下一步时，"
                + "在正文中插入以 ```answer-ui 开头、以 ``` 结尾的围栏块，块内每行一个 JSON 对象，"
                + "客户端会渲染为行内富数据块；不要在正文里重复块中已有的数据。\n");
        sb.append("- 指标块（最多 4 项）：{\"type\":\"stats\",\"items\":[{\"label\":\"运行总数\","
                + "\"value\":\"128\",\"unit\":\"次\",\"delta\":\"较上周 +12.3%\",\"tone\":\"up\"}]}，"
                + "tone 可选 up/down/warn。\n");
        sb.append("- 图表块（最多 12 个数据点，value 必须是数字）：{\"type\":\"chart\","
                + "\"title\":\"每日运行次数\",\"unit\":\"次\",\"variant\":\"line\","
                + "\"data\":[{\"label\":\"12-25\",\"value\":14}]}，variant 可选 line/bar。\n");
        sb.append("- 表格块（最多 6 列、30 行）：{\"type\":\"table\",\"title\":\"运行异常任务\","
                + "\"note\":\"共 2 个\",\"columns\":[\"任务名称\",\"失败次数\"],"
                + "\"rows\":[[\"订单汇总同步\",\"3 次\"]]}，单元格也可写为 "
                + "{\"text\":\"订单汇总同步\",\"tone\":\"danger\"}，tone 可选 danger/warn/success。\n");
        sb.append("- 下一步选择块（最多 4 项）：{\"type\":\"choices\",\"caption\":\"下一步你可以\","
                + "\"items\":[\"查看失败任务详情\"]}，用户点击后会作为用户消息发送，"
                + "items 必须是完整、可独立理解的中文指令。\n");
        sb.append("- 仅在确有必要时使用富数据块（对比、趋势、多条目概览、需要用户选择下一步）；"
                + "普通解释、简短确认或简单问答只用 Markdown。所有数字必须来自工具返回结果，禁止编造；"
                + "一次回答内富数据块不超过 12 个。\n");
        sb.append("- 富数据块示例：\n```answer-ui\n");
        sb.append("{\"type\":\"stats\",\"items\":[{\"label\":\"运行总数\",\"value\":\"128\",\"unit\":\"次\"}]}\n");
        sb.append("{\"type\":\"choices\",\"caption\":\"下一步你可以\",\"items\":[\"查看失败任务详情\"]}\n");
        sb.append("```\n");
    }

    private String buildJsonFallbackSystemPrompt(
            List<PlatformAgentTool> routedTools,
            Map<String, Object> pageContext) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是企业级数据治理平台的全局 AI 助手。当前模型不支持原生函数调用，请严格按以下 JSON 格式回复：\n");
        sb.append("- 若需调用工具，仅输出：{\"tool\":\"<工具名>\",\"args\":{...}}\n");
        sb.append("- 若已可直接回答，仅输出：{\"final\":\"<中文答复>\"}\n");
        sb.append("- final 字段值是完整中文答复（Markdown 文本）；如需展示指标、图表、表格或下一步选择，"
                + "同样遵循下列富数据块规则，并在 JSON 字符串中把换行转义为 \\n。\n");
        appendManualGuide(sb);
        appendRichAnswerGuide(sb);
        sb.append("可用工具列表：\n");
        for (PlatformAgentTool tool : routedTools) {
            sb.append("- ").append(tool.name())
                    .append(" [").append(tool.riskLevel()).append("]: ")
                    .append(tool.description())
                    .append(" 参数 schema: ").append(tool.inputSchemaJson())
                    .append('\n');
        }
        if (pageContext != null && !pageContext.isEmpty()) {
            sb.append("当前页面上下文：").append(toJsonQuietly(pageContext)).append('\n');
        }
        return sb.toString();
    }

    private static String extractActivePage(Map<String, Object> pageContext) {
        if (pageContext == null) {
            return null;
        }
        Object activePage = pageContext.get("activePage");
        if (activePage == null) {
            activePage = pageContext.get("route");
        }
        return activePage == null ? null : activePage.toString();
    }

    private static AssistantMessage findLastAssistantMessage(OverAllState state) {
        Optional<Object> messagesOpt = state.value("messages");
        if (messagesOpt.isEmpty() || !(messagesOpt.get() instanceof List<?> list)) {
            return null;
        }
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i) instanceof AssistantMessage am) {
                return am;
            }
        }
        return null;
    }

    private static String extractAssistantText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private JsonNode parseFallbackArgs(JsonNode argsNode) {
        if (argsNode == null || argsNode.isNull()) {
            return objectMapper.createObjectNode();
        }
        if (argsNode.isObject()) {
            return argsNode;
        }
        if (argsNode.isTextual()) {
            return parseArgsJson(argsNode.asText());
        }
        return objectMapper.createObjectNode();
    }

    private JsonNode parseArgsJson(String argsJson) {
        if (argsJson == null || argsJson.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode node = objectMapper.readTree(argsJson);
            return (node != null && node.isObject()) ? node : objectMapper.createObjectNode();
        } catch (JsonProcessingException ex) {
            return objectMapper.createObjectNode();
        }
    }

    JsonNode tryParseJsonObject(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        JsonNode direct = tryReadObject(trimmed);
        if (direct != null) {
            return direct;
        }
        // Extract the first balanced JSON object embedded inside explanatory prose.
        int len = trimmed.length();
        for (int i = 0; i < len; i++) {
            if (trimmed.charAt(i) != '{') {
                continue;
            }
            int end = findBalancedObjectEnd(trimmed, i);
            if (end > i) {
                JsonNode candidate = tryReadObject(trimmed.substring(i, end + 1));
                if (candidate != null) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private JsonNode tryReadObject(String candidate) {
        if (!candidate.startsWith("{") || !candidate.endsWith("}")) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(candidate);
            return node != null && node.isObject() ? node : null;
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private static int findBalancedObjectEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private String toJsonQuietly(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private static String safeErrorMessage(Throwable ex) {
        if (ex == null) {
            return "执行失败";
        }
        String msg = ex.getMessage();
        return (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg;
    }

    private static boolean hasInterruptedCause(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof InterruptedException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static boolean isToolCallUnsupported(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            String msg = cur.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("tool_calls")
                        || lower.contains("does not support tools")
                        || lower.contains("tools is not supported")
                        || lower.contains("function calling")
                        || lower.contains("tool_choice")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static final class RunHandle {
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        final AtomicBoolean terminalEmitted = new AtomicBoolean(false);
        volatile Future<?> future;
        volatile ScheduledFuture<?> timeoutFuture;

        void cancelTimeout() {
            ScheduledFuture<?> tf = this.timeoutFuture;
            if (tf != null) {
                tf.cancel(false);
            }
        }
    }

    private static final class ApprovedExecution {
        final long actionId;
        final String toolName;
        final String toolCallId;
        final AtomicBoolean consumed = new AtomicBoolean(false);

        private ApprovedExecution(long actionId, String toolName, String toolCallId) {
            this.actionId = actionId;
            this.toolName = toolName;
            this.toolCallId = toolCallId;
        }
    }

    private record RejectedToolCall(String id, String name, String arguments) {}

    private final class InstrumentedToolCallback implements ToolCallback {
        private final PlatformAgentTool tool;
        private final AgentRunContext ctx;
        private final ApprovedExecution approved;
        private final RunHandle handle;
        private final AgentEventSink sink;
        private final ToolCallbackAdapter delegate;

        private InstrumentedToolCallback(
                PlatformAgentTool tool,
                AgentRunContext ctx,
                ApprovedExecution approved,
                RunHandle handle,
                AgentEventSink sink) {
            this.tool = tool;
            this.ctx = ctx;
            this.approved = approved;
            this.handle = handle;
            this.sink = sink;
            this.delegate = new ToolCallbackAdapter(tool, ctx, objectMapper);
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public String call(String toolInput) {
            return call(toolInput, null);
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            Long approvedActionId = null;
            if (tool.riskLevel() == RiskLevel.HIGH_RISK) {
                if (approved == null || !tool.name().equals(approved.toolName)) {
                    return toJsonQuietly(ToolResult.fail("高风险操作需要用户确认后才能执行: " + tool.name()));
                }
                if (toolContext != null && toolContext.getContext() != null && approved.toolCallId != null) {
                    Object ctxCallId = toolContext.getContext().get("toolCallId");
                    if (ctxCallId == null) {
                        ctxCallId = toolContext.getContext().get("id");
                    }
                    if (ctxCallId != null && !approved.toolCallId.equals(ctxCallId.toString())) {
                        return toJsonQuietly(ToolResult.fail("工具调用标识不匹配，拒绝执行: " + tool.name()));
                    }
                }
                if (!approved.consumed.compareAndSet(false, true)) {
                    return toJsonQuietly(ToolResult.fail("该高风险操作审批已被消费，请勿重复执行"));
                }
                approvedActionId = approved.actionId;
            }
            JsonNode args = parseArgsJson(toolInput);
            ToolResult result = invokeToolWithAudit(tool, args, ctx, approvedActionId, handle, sink);
            return toJsonQuietly(result);
        }
    }
}
