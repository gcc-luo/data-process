package com.example.governance.agent;

import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.checkpoint.Checkpoint;
import com.example.governance.agent.runtime.AgentEventSink;
import com.example.governance.agent.runtime.AgentExecutionEngine;
import com.example.governance.agent.runtime.DynamicChatModelFactory;
import com.example.governance.agent.runtime.MysqlCheckpointSaver;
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
import com.example.governance.agent.spi.AgentDomainRouter;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolPreview;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.askdata.model.AskDataModelModels.SaveModelRequest;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.assets.CredentialCipher;
import com.example.governance.security.AuditLog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import reactor.core.publisher.Flux;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class AgentExecutionEngineTest {

    private static final long USER_A = 1L;
    private static final long USER_B = 2L;
    private static final String PERM_COPILOT = "agent.copilot.use";
    private static final String PERM_DELETE = "datasource.delete";

    @TempDir
    java.nio.file.Path tempDir;

    private ObjectMapper objectMapper;
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager txManager;
    private AgentSessionStore sessionStore;
    private AgentMessageStore messageStore;
    private AgentRunStore runStore;
    private AgentPendingActionStore pendingActionStore;
    private AuditLog auditLog;
    private ContextWindowCompactor compactor;
    private MysqlCheckpointSaver checkpointSaver;
    private AgentExecutionEngine engine;

    private AtomicInteger readToolCalls;
    private AtomicInteger deleteToolCalls;
    private AtomicInteger writeToolCalls;
    private AtomicBoolean blockReadTool;
    private CountDownLatch readToolEntered;
    private CountDownLatch readToolRelease;

    private volatile Function<Prompt, ChatResponse> modelBehavior;
    private volatile Function<Prompt, Flux<ChatResponse>> streamBehavior;

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        jdbc = new JdbcTemplate(db);
        txManager = new DataSourceTransactionManager(db);

        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES "
                + "(1,'alice','h',1,TRUE,'v'),(2,'bob','h',1,TRUE,'v')");

        objectMapper = new ObjectMapper();
        sessionStore = new AgentSessionStore(jdbc);
        messageStore = new AgentMessageStore(jdbc, txManager);
        runStore = new AgentRunStore(jdbc, txManager);
        pendingActionStore = new AgentPendingActionStore(jdbc);
        auditLog = new AuditLog(jdbc);
        compactor = new ContextWindowCompactor();
        checkpointSaver = new MysqlCheckpointSaver(runStore, objectMapper);

        readToolCalls = new AtomicInteger();
        deleteToolCalls = new AtomicInteger();
        writeToolCalls = new AtomicInteger();
        blockReadTool = new AtomicBoolean(false);
        readToolEntered = new CountDownLatch(1);
        readToolRelease = new CountDownLatch(1);

        PlatformAgentTool readTool = new PlatformAgentTool() {
            @Override public String name() { return "assets.list_sources"; }
            @Override public String domain() { return "core"; }
            @Override public String description() { return "列出数据源"; }
            @Override public String inputSchemaJson() { return "{\"type\":\"object\",\"properties\":{}}"; }
            @Override public Set<String> requiredPermissions() { return Set.of(PERM_COPILOT); }
            @Override public RiskLevel riskLevel() { return RiskLevel.READ; }
            @Override public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                readToolCalls.incrementAndGet();
                if (blockReadTool.get()) {
                    readToolEntered.countDown();
                    try {
                        readToolRelease.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return ToolResult.fail("cancelled");
                    }
                }
                return ToolResult.ok("共 2 个数据源", Map.of("count", 2));
            }
        };

        PlatformAgentTool writeTool = new PlatformAgentTool() {
            @Override public String name() { return "assets.create_tag"; }
            @Override public String domain() { return "core"; }
            @Override public String description() { return "创建标签"; }
            @Override public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{\"name\":{\"type\":\"string\"}},\"required\":[\"name\"]}";
            }
            @Override public Set<String> requiredPermissions() { return Set.of(PERM_COPILOT); }
            @Override public RiskLevel riskLevel() { return RiskLevel.WRITE; }
            @Override public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                writeToolCalls.incrementAndGet();
                return ToolResult.ok("已创建标签 " + args.path("name").asText(), Map.of("name", args.path("name").asText()));
            }
        };

        PlatformAgentTool highRiskTool = new PlatformAgentTool() {
            @Override public String name() { return "datasource.delete"; }
            @Override public String domain() { return "core"; }
            @Override public String description() { return "删除指定数据源"; }
            @Override public String inputSchemaJson() {
                return "{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"integer\"}},\"required\":[\"id\"]}";
            }
            @Override public Set<String> requiredPermissions() { return Set.of(PERM_COPILOT, PERM_DELETE); }
            @Override public RiskLevel riskLevel() { return RiskLevel.HIGH_RISK; }
            @Override public ToolPreview preview(JsonNode args, AgentRunContext ctx) {
                return new ToolPreview(
                        "删除数据源",
                        "将永久删除数据源 ID=" + args.path("id").asLong(),
                        List.of("字段", "值"),
                        List.of(Map.of("字段", "id", "值", args.path("id").asLong())),
                        List.of("此操作不可撤销"));
            }
            @Override public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                deleteToolCalls.incrementAndGet();
                return ToolResult.okWithUi(
                        "已删除数据源 " + args.path("id").asLong(),
                        Map.of("deletedId", args.path("id").asLong()),
                        List.of(Map.of("type", "navigate", "route", "/sources")));
            }
        };

        var registry = new AgentToolRegistry(List.of(readTool, writeTool, highRiskTool));
        var router = new AgentDomainRouter(registry);

        ChatModel stubModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return modelBehavior.apply(prompt);
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                if (streamBehavior != null) {
                    return streamBehavior.apply(prompt);
                }
                return Flux.just(modelBehavior.apply(prompt));
            }
        };

        var modelFactory = new DynamicChatModelFactory(modelId -> stubModel);
        engine = new AgentExecutionEngine(
                modelFactory,
                router,
                registry,
                sessionStore,
                messageStore,
                runStore,
                pendingActionStore,
                compactor,
                checkpointSaver,
                auditLog,
                objectMapper,
                new AgentAttachmentStore(jdbc),
                tempDir.toString());
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.destroy();
        }
    }

    @Test
    void readToolExecutesAutomaticallyAndPersistsMessages() {
        modelBehavior = prompt -> {
            if (hasToolResponse(prompt, "assets.list_sources")) {
                return textResponse("当前共有 2 个数据源。");
            }
            return toolCallResponse("call-read-1", "assets.list_sources", "{}");
        };

        AgentSession session = sessionStore.create(USER_A, "数据源查询", null, null);
        RecordingSink sink = new RecordingSink();

        AgentRun run = engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "有哪些数据源？",
                Set.of(PERM_COPILOT),
                Map.of("activePage", "sources"),
                List.of(),
                null,
                sink);

        assertTrue(sink.awaitEvent("run_completed", 10), "Expected run_completed event, got: " + sink.eventNames());
        assertEquals(1, readToolCalls.get());
        assertEquals(1, sink.eventNames().stream().filter("tool_start"::equals).count());
        assertEquals(1, sink.eventNames().stream().filter("tool_result"::equals).count());
        String startId = String.valueOf(((Map<?, ?>) sink.payloadFor("tool_start")).get("toolCallId"));
        String resultId = String.valueOf(((Map<?, ?>) sink.payloadFor("tool_result")).get("toolCallId"));
        assertFalse(startId.isBlank());
        assertEquals(startId, resultId);

        List<String> names = sink.eventNames();
        assertTrue(names.contains("run_started"), "events: " + names);
        assertTrue(names.contains("tool_start"), "events: " + names);
        assertTrue(names.contains("tool_result"), "events: " + names);
        assertTrue(names.contains("content_delta"), "events: " + names);
        assertTrue(names.contains("run_completed"), "events: " + names);

        assertTrue(names.indexOf("run_started") < names.indexOf("tool_start"));
        assertTrue(names.indexOf("tool_start") < names.indexOf("tool_result"));
        assertTrue(names.indexOf("tool_result") < names.indexOf("content_delta"));
        assertTrue(names.indexOf("content_delta") < names.indexOf("run_completed"));

        AgentRun finished = runStore.findById(run.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.RUN_COMPLETED, finished.status());

        List<AgentMessage> messages = messageStore.listBySession(session.id(), USER_A, null, 20);
        assertTrue(messages.stream().anyMatch(m -> AgentSessionModels.ROLE_USER.equals(m.role())));
        assertTrue(messages.stream().anyMatch(m -> AgentSessionModels.ROLE_TOOL.equals(m.role())));
        assertTrue(messages.stream().anyMatch(m -> AgentSessionModels.ROLE_ASSISTANT.equals(m.role())
                && m.content() != null && m.content().contains("2 个数据源")));
    }

    @Test
    void highRiskToolSuspendsThenApproveExecutesOnceAndAudits() {
        modelBehavior = prompt -> {
            if (hasToolResponse(prompt, "datasource.delete")) {
                return textResponse("数据源 42 已成功删除。");
            }
            return toolCallResponse("call-del-1", "datasource.delete", "{\"id\":42}");
        };

        AgentSession session = sessionStore.create(USER_A, "删除数据源", null, null);
        RecordingSink initialSink = new RecordingSink();

        AgentRun run = engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "删除 ID 为 42 的数据源",
                Set.of(PERM_COPILOT, PERM_DELETE),
                Map.of("activePage", "sources"),
                List.of(),
                null,
                initialSink);

        assertTrue(initialSink.awaitEvent("confirm_required", 10),
                "Expected confirm_required event, got: " + initialSink.eventNames());
        assertEquals(0, deleteToolCalls.get(), "HIGH_RISK tool must NOT execute before approval");

        AgentRun waiting = runStore.findById(run.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.RUN_WAITING_CONFIRM, waiting.status());
        assertNotNull(waiting.checkpointJson(), "Checkpoint must be persisted when waiting confirm");

        List<AgentPendingAction> pending = pendingActionStore.listPendingByUser(USER_A);
        assertEquals(1, pending.size());
        AgentPendingAction action = pending.get(0);
        assertEquals(AgentSessionModels.PENDING_PENDING, action.status());
        assertEquals("datasource.delete", action.toolName());
        assertEquals("HIGH_RISK", action.riskLevel());

        // Cross-user approve must fail without executing
        assertThrows(IllegalStateException.class, () ->
                engine.resumePendingAction(action.id(), USER_B, "APPROVE",
                        Set.of(PERM_COPILOT, PERM_DELETE), "bob", new RecordingSink()));
        assertEquals(0, deleteToolCalls.get());

        // Owner approves
        RecordingSink resumeSink = new RecordingSink();
        engine.resumePendingAction(action.id(), USER_A, "APPROVE",
                Set.of(PERM_COPILOT, PERM_DELETE), "alice", resumeSink);

        assertTrue(resumeSink.awaitEvent("run_completed", 10),
                "Expected run_completed on resume, got: " + resumeSink.eventNames());
        assertEquals(1, deleteToolCalls.get(), "Approved HIGH_RISK tool must execute exactly once");

        AgentPendingAction executed = pendingActionStore.findById(action.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.PENDING_EXECUTED, executed.status());

        AgentRun completed = runStore.findById(run.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.RUN_COMPLETED, completed.status());

        assertTrue(resumeSink.eventNames().contains("tool_result"));
        assertTrue(resumeSink.eventNames().contains("ui_action"));

        assertEquals(1, auditLog.count("agent.tool.datasource.delete"));

        // Duplicate approve must fail
        assertThrows(IllegalStateException.class, () ->
                engine.resumePendingAction(action.id(), USER_A, "APPROVE",
                        Set.of(PERM_COPILOT, PERM_DELETE), "alice", new RecordingSink()));
        assertEquals(1, deleteToolCalls.get());
    }

    @Test
    void highRiskToolRejectNeverExecutesAndFinalizesRun() {
        modelBehavior = prompt -> toolCallResponse("call-del-2", "datasource.delete", "{\"id\":7}");

        AgentSession session = sessionStore.create(USER_A, "拒绝删除", null, null);
        RecordingSink initialSink = new RecordingSink();

        AgentRun run = engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "删除 ID 为 7 的数据源",
                Set.of(PERM_COPILOT, PERM_DELETE),
                Map.of(),
                List.of(),
                null,
                initialSink);

        assertTrue(initialSink.awaitEvent("confirm_required", 10),
                "Expected confirm_required, got: " + initialSink.eventNames());
        assertEquals(0, deleteToolCalls.get());

        AgentPendingAction action = pendingActionStore.listPendingByUser(USER_A).get(0);
        RecordingSink rejectSink = new RecordingSink();
        engine.resumePendingAction(action.id(), USER_A, "REJECT",
                Set.of(PERM_COPILOT, PERM_DELETE), "alice", rejectSink);

        assertTrue(rejectSink.awaitEvent("run_completed", 10),
                "Expected run_completed on reject, got: " + rejectSink.eventNames());
        assertEquals(0, deleteToolCalls.get(), "Rejected HIGH_RISK tool must never execute");

        AgentPendingAction rejected = pendingActionStore.findById(action.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.PENDING_REJECTED, rejected.status());

        AgentRun finalized = runStore.findById(run.id(), USER_A).orElseThrow();
        assertTrue(AgentSessionModels.TERMINAL_RUN_STATUSES.contains(finalized.status()),
                "Run must be finalized, got: " + finalized.status());
    }

    @Test
    void cancelStopsOwnRunAndIgnoresOtherUser() throws Exception {
        blockReadTool.set(true);
        modelBehavior = prompt -> {
            if (hasToolResponse(prompt, "assets.list_sources")) {
                return textResponse("完成");
            }
            return toolCallResponse("call-slow-1", "assets.list_sources", "{}");
        };

        AgentSession session = sessionStore.create(USER_A, "取消测试", null, null);
        RecordingSink sink = new RecordingSink();

        AgentRun run = engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "慢查询",
                Set.of(PERM_COPILOT),
                Map.of(),
                List.of(),
                null,
                sink);

        assertTrue(readToolEntered.await(5, TimeUnit.SECONDS), "Read tool should have started");

        // User B cannot cancel User A's run
        assertFalse(engine.cancel(run.id(), USER_B));
        assertEquals(AgentSessionModels.RUN_RUNNING, runStore.findById(run.id(), USER_A).orElseThrow().status());

        // User A cancels own run
        assertTrue(engine.cancel(run.id(), USER_A));
        readToolRelease.countDown();

        assertTrue(sink.awaitEvent("run_completed", 10) || sink.awaitEvent("run_error", 10),
                "Expected terminal event after cancel, got: " + sink.eventNames());
        assertEquals(AgentSessionModels.RUN_CANCELLED, runStore.findById(run.id(), USER_A).orElseThrow().status());
    }

    @Test
    void writeToolWritesAuditLog() {
        modelBehavior = prompt -> {
            if (hasToolResponse(prompt, "assets.create_tag")) {
                return textResponse("标签已创建。");
            }
            return toolCallResponse("call-write-1", "assets.create_tag", "{\"name\":\"核心\"}");
        };

        AgentSession session = sessionStore.create(USER_A, "写工具审计", null, null);
        RecordingSink sink = new RecordingSink();

        engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "创建核心标签",
                Set.of(PERM_COPILOT),
                Map.of(),
                List.of(),
                null,
                sink);

        assertTrue(sink.awaitEvent("run_completed", 10));
        assertEquals(1, writeToolCalls.get());
        assertEquals(1, auditLog.count("agent.tool.assets.create_tag"));
    }

    @Test
    void approveDeniedIfPermissionRevokedDuringSuspension() {
        modelBehavior = prompt -> toolCallResponse("call-del-3", "datasource.delete", "{\"id\":99}");

        AgentSession session = sessionStore.create(USER_A, "权限收回测试", null, null);
        RecordingSink initialSink = new RecordingSink();

        AgentRun run = engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "删除 ID 为 99 的数据源",
                Set.of(PERM_COPILOT, PERM_DELETE),
                Map.of(),
                List.of(),
                null,
                initialSink);

        assertTrue(initialSink.awaitEvent("confirm_required", 10));
        AgentPendingAction action = pendingActionStore.listPendingByUser(USER_A).get(0);

        RecordingSink resumeSink = new RecordingSink();
        assertThrows(IllegalStateException.class, () ->
                engine.resumePendingAction(action.id(), USER_A, "APPROVE",
                        Set.of(PERM_COPILOT), "alice", resumeSink));

        assertEquals(0, deleteToolCalls.get(), "Tool must NOT execute when permission was revoked");
        assertEquals(AgentSessionModels.RUN_FAILED, runStore.findById(run.id(), USER_A).orElseThrow().status());
        assertTrue(resumeSink.eventNames().contains("run_error"));
    }

    @Test
    void jsonFallbackParsesWrappedJsonAndStringArgsWithoutDoubleStepCount() {
        AtomicInteger callSeq = new AtomicInteger();
        modelBehavior = prompt -> {
            int n = callSeq.incrementAndGet();
            if (n == 1) {
                throw new RuntimeException("This model does not support tools");
            }
            if (n == 2) {
                return textResponse("好的，我先查询数据源：{\"tool\":\"assets.list_sources\",\"args\":\"{}\"} 请稍候。");
            }
            return textResponse("查询完毕：{\"final\":\"当前共 2 个数据源。\"}");
        };

        AgentSession session = sessionStore.create(USER_A, "JSON降级测试", null, null);
        RecordingSink sink = new RecordingSink();

        AgentRun run = engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "查一下数据源",
                Set.of(PERM_COPILOT),
                Map.of(),
                List.of(),
                null,
                sink);

        assertTrue(sink.awaitEvent("run_completed", 10), "events: " + sink.eventNames());
        assertEquals(1, readToolCalls.get());
        AgentRun finished = runStore.findById(run.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.RUN_COMPLETED, finished.status());
        assertEquals(1, finished.stepCount(), "JSON fallback must not double-increment step_count");
    }

    @Test
    void dynamicChatModelFactoryInvalidatesOnSameSecondFingerprintChange() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        AskDataModelStore modelStore = new AskDataModelStore(jdbc, txManager, new CredentialCipher(key));
        long modelId = modelStore.create(new SaveModelRequest(
                "测试模型", "CHAT", "CUSTOM", "https://example.com/v1", "gpt-test-1",
                "sk-initial-secret", null, 0.2, 2048, 30, 6, 0.35, true), USER_A);

        DynamicChatModelFactory factory = new DynamicChatModelFactory(modelStore);
        ChatModel first = factory.resolveChatModel(modelId);
        ChatModel second = factory.resolveChatModel(modelId);
        assertSame(first, second, "Unchanged model configuration must reuse cached instance");

        // Update within the same second (changing apiKey and modelName without relying on timestamp granularity)
        modelStore.update(modelId, new SaveModelRequest(
                "测试模型", "CHAT", "CUSTOM", "https://example.com/v1", "gpt-test-2",
                "sk-rotated-secret", null, 0.2, 2048, 30, 6, 0.35, true));
        ChatModel third = factory.resolveChatModel(modelId);
        assertNotSame(first, third, "Config fingerprint change must invalidate cache even within same second");
    }

    @Test
    void mysqlCheckpointSaverRejectsCorruptedBase64CapsHistoryAndOversizedState() throws Exception {
        AgentSession session = sessionStore.create(USER_A, "检查点测试", null, null);
        AgentRun run = runStore.create(session.id(), USER_A);
        String threadId = MysqlCheckpointSaver.threadIdFor(run.id(), USER_A);
        RunnableConfig cfg = RunnableConfig.builder().threadId(threadId).build();

        // Cap at MAX_CHECKPOINTS (5)
        for (int i = 1; i <= 7; i++) {
            Checkpoint cp = Checkpoint.builder()
                    .id("cp-" + i)
                    .nodeId("model")
                    .nextNodeId("tool")
                    .state(Map.of("seq", i))
                    .build();
            checkpointSaver.put(cfg, cp);
        }
        assertEquals(MysqlCheckpointSaver.MAX_CHECKPOINTS, checkpointSaver.list(cfg).size());
        assertEquals("cp-7", checkpointSaver.get(cfg).orElseThrow().getId());

        // Oversized checkpoint (> 4MB) must be rejected
        String huge = "x".repeat(MysqlCheckpointSaver.MAX_CHECKPOINT_BYTES + 1024);
        Checkpoint oversized = Checkpoint.builder()
                .id("cp-huge")
                .nodeId("model")
                .nextNodeId("tool")
                .state(Map.of("blob", huge))
                .build();
        assertThrows(IllegalStateException.class, () -> checkpointSaver.put(cfg, oversized));

        // Corrupted Base64 must fail loudly with IllegalStateException
        runStore.saveCheckpoint(run.id(), USER_A,
                "{\"version\":1,\"threadId\":\"" + threadId + "\","
                        + "\"checkpoints\":[{\"id\":\"bad\",\"stateBase64\":\"!!!not-base64!!!\"}]}");
        assertThrows(IllegalStateException.class, () -> checkpointSaver.get(cfg));
    }

    @Test
    void redactsNestedSensitiveArgsInAuditEventsAndMessages() throws Exception {
        String sensitiveArgs = "{\"name\":\"核心\","
                + "\"x-api-key\":\"sk-top-secret\","
                + "\"jdbcUrl\":\"jdbc:mysql://user:pass@db/app\","
                + "\"nested\":{\"password\":\"p@ss\",\"Authorization\":\"Bearer xyz\"},"
                + "\"normalField\":\"visible\"}";
        modelBehavior = prompt -> {
            if (hasToolResponse(prompt, "assets.create_tag")) {
                return textResponse("已创建。");
            }
            return toolCallResponse("call-redact-1", "assets.create_tag", sensitiveArgs);
        };

        AgentSession session = sessionStore.create(USER_A, "脱敏测试", null, null);
        RecordingSink sink = new RecordingSink();

        engine.startRun(
                session.id(),
                USER_A,
                "alice",
                "创建带参数的标签",
                Set.of(PERM_COPILOT),
                Map.of(),
                List.of(),
                null,
                sink);

        assertTrue(sink.awaitEvent("run_completed", 10));

        // Check AuditLog redaction
        List<AuditLog.Event> auditEvents = auditLog.list("agent.tool.assets.create_tag", null, 5);
        assertFalse(auditEvents.isEmpty());
        String auditMsg = auditEvents.get(0).message();
        assertFalse(auditMsg.contains("sk-top-secret"), auditMsg);
        assertFalse(auditMsg.contains("jdbc:mysql"), auditMsg);
        assertFalse(auditMsg.contains("p@ss"), auditMsg);
        assertFalse(auditMsg.contains("Bearer xyz"), auditMsg);

        // Check SSE tool_start redaction
        String toolStartJson = objectMapper.writeValueAsString(sink.payloadFor("tool_start"));
        assertFalse(toolStartJson.contains("sk-top-secret"), toolStartJson);
        assertFalse(toolStartJson.contains("jdbc:mysql"), toolStartJson);
        assertFalse(toolStartJson.contains("p@ss"), toolStartJson);
        assertFalse(toolStartJson.contains("Bearer xyz"), toolStartJson);
        assertTrue(toolStartJson.contains("visible"), toolStartJson);

        // Check persisted agent_messages.tool_calls_json redaction
        AgentMessage toolMsg = messageStore.listBySession(session.id(), USER_A, null, 20).stream()
                .filter(m -> AgentSessionModels.ROLE_TOOL.equals(m.role()))
                .findFirst()
                .orElseThrow();
        String toolCallsJson = toolMsg.toolCallsJson();
        assertNotNull(toolCallsJson);
        assertFalse(toolCallsJson.contains("sk-top-secret"), toolCallsJson);
        assertFalse(toolCallsJson.contains("jdbc:mysql"), toolCallsJson);
        assertFalse(toolCallsJson.contains("p@ss"), toolCallsJson);
        assertFalse(toolCallsJson.contains("Bearer xyz"), toolCallsJson);
        assertTrue(toolCallsJson.contains("visible"), toolCallsJson);
    }


    @Test
    void autoNamesDefaultSessionFromFirstExchangeAndNeverOverwritesManualRename() throws Exception {
        modelBehavior = prompt -> {
            if (promptHasText(prompt, "请直接输出会话标题")) {
                return textResponse("标题：「数据源清单查询」。");
            }
            return textResponse("当前共有 2 个数据源。");
        };

        AgentSession session = sessionStore.create(USER_A, null, null, null);
        assertEquals(AgentSessionStore.DEFAULT_TITLE, session.title());
        RecordingSink sink = new RecordingSink();
        engine.startRun(
                session.id(), USER_A, "alice", "有哪些数据源？",
                Set.of(PERM_COPILOT), Map.of(), List.of(), null, sink);
        assertTrue(sink.awaitEvent("run_completed", 10), "events: " + sink.eventNames());

        String title = session.title();
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            title = sessionStore.findById(session.id(), USER_A).map(AgentSession::title).orElse(session.title());
            if ("数据源清单查询".equals(title)) break;
            Thread.sleep(30);
        }
        assertEquals("数据源清单查询", title);

        AgentSession manual = sessionStore.create(USER_A, null, null, null);
        assertTrue(sessionStore.update(manual.id(), USER_A, "手动会话标题", null, null));
        assertFalse(sessionStore.updateTitleIfDefault(manual.id(), USER_A, "自动覆盖标题"));
        assertEquals("手动会话标题", sessionStore.findById(manual.id(), USER_A).orElseThrow().title());
    }

    @Test
    void fallsBackToUserQuestionWhenTitleModelFails() throws Exception {
        modelBehavior = prompt -> {
            if (promptHasText(prompt, "请直接输出会话标题")) {
                throw new IllegalStateException("title model unavailable");
            }
            return textResponse("当前共有 2 个数据源。");
        };
        AgentSession session = sessionStore.create(USER_A, null, null, null);
        RecordingSink sink = new RecordingSink();
        engine.startRun(
                session.id(), USER_A, "alice", "统计近七天失败任务数量",
                Set.of(PERM_COPILOT), Map.of(), List.of(), null, sink);
        assertTrue(sink.awaitEvent("run_completed", 10), "events: " + sink.eventNames());

        String title = session.title();
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            title = sessionStore.findById(session.id(), USER_A).map(AgentSession::title).orElse(session.title());
            if (!AgentSessionStore.DEFAULT_TITLE.equals(title)) break;
            Thread.sleep(30);
        }
        assertEquals("统计近七天失败任务数量", title);
    }

    @Test
    void visionImageIsSentAsMediaAllowingBlankMessage() throws Exception {
        byte[] png = pngBytes(24, 24);
        AgentSession session = sessionStore.create(USER_A, "图片识别测试", null, null);
        Path userDir = Files.createDirectories(tempDir.resolve(String.valueOf(USER_A)));
        Files.write(userDir.resolve("shot.png"), png);
        AgentAttachment attachment = new AgentAttachmentStore(jdbc).create(
                session.id(), USER_A, "shot.png", "image/png", png.length, USER_A + "/shot.png",
                "{\"kind\":\"image\",\"format\":\"png\",\"contentType\":\"image/png\",\"width\":24,\"height\":24}",
                Instant.now().plusSeconds(3600));

        AtomicReference<List<Media>> captured = new AtomicReference<>();
        modelBehavior = prompt -> {
            for (Message m : prompt.getInstructions()) {
                if (m instanceof UserMessage um && !um.getMedia().isEmpty()) {
                    captured.set(um.getMedia());
                }
            }
            return textResponse("图片中是蓝色方块。");
        };

        RecordingSink sink = new RecordingSink();
        engine.startRun(session.id(), USER_A, "alice", "", Set.of(PERM_COPILOT), Map.of(),
                List.of(attachment.id()), null, sink);
        assertTrue(sink.awaitEvent("run_completed", 10), "events: " + sink.eventNames());

        List<Media> media = captured.get();
        assertNotNull(media, "Vision model must receive image media");
        assertEquals(1, media.size());
        assertEquals("image/png", media.get(0).getMimeType().toString());
        assertArrayEquals(png, media.get(0).getDataAsByteArray());

        AgentMessage userMessage = messageStore.listBySession(session.id(), USER_A, null, 20).stream()
                .filter(m -> AgentSessionModels.ROLE_USER.equals(m.role()))
                .findFirst()
                .orElseThrow();
        assertEquals("", userMessage.content());
        assertTrue(userMessage.attachmentsJson().contains(String.valueOf(attachment.id())));
    }

    @Test
    void followUpTextReusesRecentImageContext() throws Exception {
        byte[] png = pngBytes(20, 20);
        AgentSession session = sessionStore.create(USER_A, "图片追问测试", null, null);
        Path userDir = Files.createDirectories(tempDir.resolve(String.valueOf(USER_A)));
        Files.write(userDir.resolve("followup.png"), png);
        AgentAttachment attachment = new AgentAttachmentStore(jdbc).create(
                session.id(), USER_A, "followup.png", "image/png", png.length, USER_A + "/followup.png",
                "{\"kind\":\"image\",\"format\":\"png\",\"contentType\":\"image/png\",\"width\":20,\"height\":20}",
                Instant.now().plusSeconds(3600));

        modelBehavior = prompt -> textResponse("图片中是蓝色方块。");
        RecordingSink firstSink = new RecordingSink();
        engine.startRun(session.id(), USER_A, "alice", "看看这张图", Set.of(PERM_COPILOT), Map.of(),
                List.of(attachment.id()), null, firstSink);
        assertTrue(firstSink.awaitEvent("run_completed", 10), "events: " + firstSink.eventNames());

        AtomicInteger mediaCount = new AtomicInteger();
        modelBehavior = prompt -> {
            for (Message m : prompt.getInstructions()) {
                if (m instanceof UserMessage um && !um.getMedia().isEmpty()) {
                    mediaCount.addAndGet(um.getMedia().size());
                }
            }
            return textResponse("图里是蓝色。");
        };
        RecordingSink secondSink = new RecordingSink();
        engine.startRun(session.id(), USER_A, "alice", "图里是什么颜色？", Set.of(PERM_COPILOT), Map.of(),
                List.of(), null, secondSink);
        assertTrue(secondSink.awaitEvent("run_completed", 10), "events: " + secondSink.eventNames());
        assertTrue(mediaCount.get() >= 1, "Follow-up text turn should carry recent image media");
    }

    @Test
    void visionModelRoutingRequiresEnabledVisionModel() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        AskDataModelStore modelStore = new AskDataModelStore(jdbc, txManager, new CredentialCipher(key));
        modelStore.create(new SaveModelRequest(
                "txt", "CHAT", "CUSTOM", "https://example.com/v1", "gpt-text",
                "sk-text", null, 0.2, 1024, 30, 6, 0.35, true), USER_A);
        DynamicChatModelFactory factory = new DynamicChatModelFactory(modelStore);
        assertFalse(factory.visionAvailable());
        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> factory.resolveChatModel(null, true));
        assertTrue(missing.getMessage().contains("多模态模型"), missing.getMessage());
        assertTrue(missing.getMessage().contains("模型管理"), missing.getMessage());
        assertNotNull(factory.resolveChatModel(null, false));

        long visionId = modelStore.create(new SaveModelRequest(
                "Qwen-VL", "VISION", "QWEN", "https://dashscope.aliyuncs.com/compatible-mode/v1",
                "qwen-vl-max", "sk-vision", null, 0.2, 4096, 60, 6, 0.35, true), USER_A);
        assertTrue(factory.visionAvailable());
        assertEquals("Qwen-VL", factory.defaultVisionModelName());
        assertNotNull(factory.resolveChatModel(null, true));
        assertNotNull(factory.resolveChatModel(visionId, true));
    }

    @Test
    void imageOnlyMessageAutoNamesSessionFallback() throws Exception {
        byte[] png = pngBytes(16, 16);
        AgentSession session = sessionStore.create(USER_A, null, null, null);
        Path userDir = Files.createDirectories(tempDir.resolve(String.valueOf(USER_A)));
        Files.write(userDir.resolve("title.png"), png);
        AgentAttachment attachment = new AgentAttachmentStore(jdbc).create(
                session.id(), USER_A, "title.png", "image/png", png.length, USER_A + "/title.png",
                "{\"kind\":\"image\",\"format\":\"png\",\"contentType\":\"image/png\",\"width\":16,\"height\":16}",
                Instant.now().plusSeconds(3600));

        modelBehavior = prompt -> {
            if (promptHasText(prompt, "请直接输出会话标题")) {
                throw new IllegalStateException("title model unavailable");
            }
            return textResponse("这是一张蓝色图片。");
        };
        RecordingSink sink = new RecordingSink();
        engine.startRun(session.id(), USER_A, "alice", "", Set.of(PERM_COPILOT), Map.of(),
                List.of(attachment.id()), null, sink);
        assertTrue(sink.awaitEvent("run_completed", 10), "events: " + sink.eventNames());

        String title = session.title();
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            title = sessionStore.findById(session.id(), USER_A).map(AgentSession::title).orElse(title);
            if (!AgentSessionStore.DEFAULT_TITLE.equals(title)) {
                break;
            }
            Thread.sleep(30);
        }
        assertEquals("图片识别", title);
    }

    private static byte[] pngBytes(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(22, 119, 255));
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static boolean promptHasText(Prompt prompt, String text) {
        if (prompt == null || prompt.getInstructions() == null) {
            return false;
        }
        for (Message msg : prompt.getInstructions()) {
            String content = msg.getText();
            if (content != null && content.contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasToolResponse(Prompt prompt, String toolName) {
        if (prompt == null || prompt.getInstructions() == null) {
            return false;
        }
        for (Message msg : prompt.getInstructions()) {
            if (msg instanceof ToolResponseMessage trm) {
                for (ToolResponseMessage.ToolResponse resp : trm.getResponses()) {
                    if (toolName.equals(resp.name())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static ChatResponse toolCallResponse(String callId, String toolName, String argsJson) {
        AssistantMessage assistant = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(callId, "function", toolName, argsJson)))
                .build();
        return new ChatResponse(List.of(new Generation(assistant)));
    }

    private static ChatResponse textResponse(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static final class RecordingSink implements AgentEventSink {
        record EventRecord(String event, Object payload) {}
        private final List<EventRecord> events = new CopyOnWriteArrayList<>();

        @Override
        public void emit(String event, Object payload) {
            events.add(new EventRecord(event, payload));
        }

        List<String> eventNames() {
            List<String> names = new ArrayList<>();
            for (EventRecord r : events) {
                names.add(r.event());
            }
            return Collections.unmodifiableList(names);
        }

        List<Object> payloads(String eventName) {
            List<Object> out = new ArrayList<>();
            for (EventRecord r : events) {
                if (eventName.equals(r.event())) {
                    out.add(r.payload());
                }
            }
            return out;
        }

        Object payloadFor(String eventName) {
            for (EventRecord r : events) {
                if (eventName.equals(r.event())) {
                    return r.payload();
                }
            }
            return null;
        }

        boolean awaitEvent(String eventName, int timeoutSeconds) {
            long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
            while (System.currentTimeMillis() < deadline) {
                for (EventRecord r : events) {
                    if (eventName.equals(r.event())) {
                        return true;
                    }
                }
                try {
                    Thread.sleep(25);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return false;
        }
    }
}
