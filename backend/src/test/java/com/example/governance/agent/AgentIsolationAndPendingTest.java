package com.example.governance.agent;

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
import com.example.governance.agent.session.AgentSessionModels.PagedSessions;
import com.example.governance.agent.session.AgentSessionStore;
import com.example.governance.agent.session.ContextWindowCompactor;
import com.example.governance.agent.session.ContextWindowCompactor.CompactionPlan;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AgentIsolationAndPendingTest {

    private static final long USER_A = 1L;
    private static final long USER_B = 2L;

    private AgentSessionStore sessionStore;
    private AgentMessageStore messageStore;
    private AgentRunStore runStore;
    private AgentPendingActionStore pendingActionStore;
    private AgentAttachmentStore attachmentStore;

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        var txManager = new DataSourceTransactionManager(db);

        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES "
                + "(1,'alice','h',1,TRUE,'v'),(2,'bob','h',1,TRUE,'v')");

        sessionStore = new AgentSessionStore(jdbc);
        messageStore = new AgentMessageStore(jdbc);
        runStore = new AgentRunStore(jdbc, txManager);
        pendingActionStore = new AgentPendingActionStore(jdbc);
        attachmentStore = new AgentAttachmentStore(jdbc);
    }

    @Test
    void enforcesStrictUserIsolationAcrossAllFiveStores() {
        AgentSession session = sessionStore.create(USER_A, "Alice 会话", null, "{\"route\":\"/sources\"}");
        AgentRun run = runStore.create(session.id(), USER_A);
        AgentMessage msg = messageStore.append(
                session.id(), USER_A, run.id(), AgentSessionModels.ROLE_USER,
                "帮我查一下数据源", null, null, null, "{\"prompt\":12}");
        AgentPendingAction action = pendingActionStore.create(
                run.id(), session.id(), USER_A, "datasource.delete", "HIGH_RISK",
                "{\"id\":99}", "{\"summary\":\"删除数据源\"}");
        AgentAttachment attachment = attachmentStore.create(
                null, USER_A, "schema.csv", "text/csv", 128L,
                "/tmp/schema.csv", "{\"rows\":10}", Instant.now().plus(Duration.ofHours(1)));

        // Session isolation
        assertTrue(sessionStore.findById(session.id(), USER_B).isEmpty());
        assertEquals(0L, sessionStore.list(USER_B, null, 1, 20).total());
        assertFalse(sessionStore.update(session.id(), USER_B, "Hacked", true, null));
        assertFalse(sessionStore.updateSummary(session.id(), USER_B, "hacked summary"));
        assertFalse(sessionStore.touch(session.id(), USER_B, "{\"route\":\"/hack\"}"));
        assertFalse(sessionStore.delete(session.id(), USER_B));

        AgentSession stillAlice = sessionStore.findById(session.id(), USER_A).orElseThrow();
        assertEquals("Alice 会话", stillAlice.title());
        assertFalse(stillAlice.pinned());
        assertNull(stillAlice.summaryText());
        assertEquals("{\"route\":\"/sources\"}", stillAlice.contextJson());
        assertEquals(1, stillAlice.pendingCount());

        // Message isolation
        assertTrue(messageStore.listBySession(session.id(), USER_B, null, 20).isEmpty());
        assertTrue(messageStore.listRecent(session.id(), USER_B, 10).isEmpty());
        assertThrows(IllegalArgumentException.class, () ->
                messageStore.append(session.id(), USER_B, null, AgentSessionModels.ROLE_USER, "越权消息", null, null, null, null));
        assertEquals(1, messageStore.listBySession(session.id(), USER_A, null, 20).size());
        assertEquals(msg.id(), messageStore.listRecent(session.id(), USER_A, 1).get(0).id());

        // Run isolation
        assertTrue(runStore.findById(run.id(), USER_B).isEmpty());
        assertTrue(runStore.findActiveBySession(session.id(), USER_B).isEmpty());
        assertFalse(runStore.markStatus(run.id(), USER_B, AgentSessionModels.RUN_CANCELLED, "hijack"));
        assertFalse(runStore.saveCheckpoint(run.id(), USER_B, "{\"evil\":true}"));
        assertTrue(runStore.loadCheckpoint(run.id(), USER_B).isEmpty());
        assertEquals(-1, runStore.incrementStep(run.id(), USER_B));
        assertThrows(IllegalArgumentException.class, () -> runStore.create(session.id(), USER_B));

        AgentRun aliceRun = runStore.findById(run.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.RUN_RUNNING, aliceRun.status());
        assertEquals(0, aliceRun.stepCount());
        assertNull(aliceRun.checkpointJson());

        // Pending action isolation
        assertTrue(pendingActionStore.findById(action.id(), USER_B).isEmpty());
        assertTrue(pendingActionStore.listBySession(session.id(), USER_B).isEmpty());
        assertTrue(pendingActionStore.listPendingByUser(USER_B).isEmpty());
        assertFalse(pendingActionStore.claimDecision(action.id(), USER_B, AgentSessionModels.PENDING_APPROVED));
        assertFalse(pendingActionStore.claimForExecution(action.id(), USER_B));
        assertFalse(pendingActionStore.markExecuted(action.id(), USER_B));
        assertThrows(IllegalArgumentException.class, () ->
                pendingActionStore.create(run.id(), session.id(), USER_B, "t", "WRITE", "{}", "{}"));
        assertEquals(AgentSessionModels.PENDING_PENDING,
                pendingActionStore.findById(action.id(), USER_A).orElseThrow().status());

        // Attachment isolation
        assertTrue(attachmentStore.findById(attachment.id(), USER_B).isEmpty());
        assertFalse(attachmentStore.bindSession(attachment.id(), USER_B, session.id()));
        // Alice cannot bind her attachment to a non-existent session, and Bob's session cannot be bound by Alice either
        AgentSession bobSession = sessionStore.create(USER_B, "Bob 会话", null, null);
        assertFalse(attachmentStore.bindSession(attachment.id(), USER_A, bobSession.id()));
        assertTrue(attachmentStore.bindSession(attachment.id(), USER_A, session.id()));
        assertEquals(session.id(), attachmentStore.findById(attachment.id(), USER_A).orElseThrow().sessionId());

        // Alice can update, list with pending badge, sort by pinned, and delete her own session
        assertTrue(sessionStore.update(session.id(), USER_A, "Alice 置顶会话", true, null));
        assertTrue(sessionStore.updateSummary(session.id(), USER_A, "已总结"));
        assertTrue(sessionStore.touch(session.id(), USER_A, "{\"route\":\"/tasks\"}"));
        PagedSessions aliceList = sessionStore.list(USER_A, "置顶", 1, 10);
        assertEquals(1L, aliceList.total());
        assertEquals("Alice 置顶会话", aliceList.items().get(0).title());
        assertTrue(aliceList.items().get(0).pinned());
        assertEquals(1, aliceList.items().get(0).pendingCount());

        assertTrue(sessionStore.delete(session.id(), USER_A));
        assertTrue(sessionStore.findById(session.id(), USER_A).isEmpty());
    }

    @Test
    void enforcesAtomicIdempotentClaimAndExpirationForPendingActions() {
        AgentSession session = sessionStore.create(USER_A, "审批测试", null, null);
        AgentRun run = runStore.create(session.id(), USER_A);

        AgentPendingAction validAction = pendingActionStore.create(
                run.id(), session.id(), USER_A, "task.publish", "WRITE", "{\"id\":1}", "{}");
        AgentPendingAction expiredAction = pendingActionStore.create(
                run.id(), session.id(), USER_A, "task.delete", "HIGH_RISK", "{\"id\":2}", "{}",
                Instant.now().minus(Duration.ofMinutes(1)));

        // Invalid target status rejected
        assertThrows(IllegalArgumentException.class, () ->
                pendingActionStore.claimDecision(validAction.id(), USER_A, AgentSessionModels.PENDING_EXECUTED));

        // Other user cannot claim
        assertFalse(pendingActionStore.claimDecision(validAction.id(), USER_B, AgentSessionModels.PENDING_APPROVED));

        // Expired action cannot be claimed and does not appear in listPendingByUser
        assertFalse(pendingActionStore.claimDecision(expiredAction.id(), USER_A, AgentSessionModels.PENDING_APPROVED));
        assertEquals(1, pendingActionStore.listPendingByUser(USER_A).size());
        assertEquals(validAction.id(), pendingActionStore.listPendingByUser(USER_A).get(0).id());

        // Cannot markExecuted while still PENDING
        assertFalse(pendingActionStore.markExecuted(validAction.id(), USER_A));

        // First claim succeeds, second claim (double-click) fails
        assertTrue(pendingActionStore.claimForExecution(validAction.id(), USER_A));
        assertFalse(pendingActionStore.claimDecision(validAction.id(), USER_A, AgentSessionModels.PENDING_APPROVED));
        assertFalse(pendingActionStore.claimDecision(validAction.id(), USER_A, AgentSessionModels.PENDING_REJECTED));

        AgentPendingAction approved = pendingActionStore.findById(validAction.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.PENDING_APPROVED, approved.status());
        assertNotNull(approved.decidedAt());

        // markExecuted succeeds once, then fails on repeat
        assertTrue(pendingActionStore.markExecuted(validAction.id(), USER_A));
        assertFalse(pendingActionStore.markExecuted(validAction.id(), USER_A));
        assertEquals(AgentSessionModels.PENDING_EXECUTED,
                pendingActionStore.findById(validAction.id(), USER_A).orElseThrow().status());

        // expireOverdue marks expired PENDING actions as EXPIRED
        int expiredCount = pendingActionStore.expireOverdue();
        assertEquals(1, expiredCount);
        assertEquals(AgentSessionModels.PENDING_EXPIRED,
                pendingActionStore.findById(expiredAction.id(), USER_A).orElseThrow().status());
    }

    @Test
    void enforcesSingleActiveRunPerSessionAndTracksLifecycleAndCheckpoints() {
        AgentSession session = sessionStore.create(USER_A, "并发互斥", null, null);
        AgentRun firstRun = runStore.create(session.id(), USER_A);
        assertEquals(AgentSessionModels.RUN_RUNNING, firstRun.status());
        assertNotNull(firstRun.startedAt());
        assertNull(firstRun.finishedAt());

        // Second concurrent create on same session must fail
        assertThrows(IllegalStateException.class, () -> runStore.create(session.id(), USER_A));

        // Another session for the same user can run independently
        AgentSession otherSession = sessionStore.create(USER_A, "另一会话", null, null);
        AgentRun otherRun = runStore.create(otherSession.id(), USER_A);
        assertNotEquals(firstRun.id(), otherRun.id());

        // Checkpoint and step increment work
        assertTrue(runStore.saveCheckpoint(firstRun.id(), USER_A, "{\"step\":2,\"node\":\"confirm\"}"));
        assertEquals("{\"step\":2,\"node\":\"confirm\"}", runStore.loadCheckpoint(firstRun.id(), USER_A).orElseThrow());
        assertEquals(1, runStore.incrementStep(firstRun.id(), USER_A));
        assertEquals(2, runStore.incrementStep(firstRun.id(), USER_A));

        // WAITING_CONFIRM still shows as active
        assertTrue(runStore.markStatus(firstRun.id(), USER_A, AgentSessionModels.RUN_WAITING_CONFIRM, null));
        assertEquals(firstRun.id(), runStore.findActiveBySession(session.id(), USER_A).orElseThrow().id());
        assertNull(runStore.findById(firstRun.id(), USER_A).orElseThrow().finishedAt());

        // Completing sets finishedAt and allows a new run on the same session
        assertTrue(runStore.markStatus(firstRun.id(), USER_A, AgentSessionModels.RUN_COMPLETED, null));
        AgentRun completed = runStore.findById(firstRun.id(), USER_A).orElseThrow();
        assertEquals(AgentSessionModels.RUN_COMPLETED, completed.status());
        assertNotNull(completed.finishedAt());
        assertTrue(runStore.findActiveBySession(session.id(), USER_A).isEmpty());

        AgentRun secondRun = runStore.create(session.id(), USER_A);
        assertNotEquals(firstRun.id(), secondRun.id());
        assertTrue(runStore.markStatus(secondRun.id(), USER_A, AgentSessionModels.RUN_FAILED, "timeout"));
        AgentRun failed = runStore.findById(secondRun.id(), USER_A).orElseThrow();
        assertEquals("timeout", failed.errorMessage());
        assertNotNull(failed.finishedAt());
    }

    @Test
    void listsAndDeletesExpiredAttachmentsAndSupportsMessageCursorPaging() {
        Instant now = Instant.now();
        AgentAttachment expired = attachmentStore.create(
                null, USER_A, "old.txt", "text/plain", 10L, "/tmp/old.txt", null, now.minus(Duration.ofMinutes(5)));
        AgentAttachment active = attachmentStore.create(
                null, USER_B, "new.txt", "text/plain", 20L, "/tmp/new.txt", null, now.plus(Duration.ofMinutes(30)));

        List<AgentAttachment> expiredList = attachmentStore.listExpired(now);
        assertEquals(1, expiredList.size());
        assertEquals(expired.id(), expiredList.get(0).id());
        assertEquals(0, attachmentStore.deleteByIds(List.of()));
        assertEquals(1, attachmentStore.deleteByIds(List.of(expired.id())));
        assertTrue(attachmentStore.findById(expired.id(), USER_A).isEmpty());
        assertTrue(attachmentStore.findById(active.id(), USER_B).isPresent());

        // Cursor pagination for messages
        AgentSession session = sessionStore.create(USER_A, "分页测试", null, null);
        List<Long> ids = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            ids.add(messageStore.append(
                    session.id(), USER_A, null,
                    i % 2 == 1 ? AgentSessionModels.ROLE_USER : AgentSessionModels.ROLE_ASSISTANT,
                    "msg-" + i, null, null, null, null).id());
        }
        List<AgentMessage> latestTwo = messageStore.listRecent(session.id(), USER_A, 2);
        assertEquals(List.of("msg-4", "msg-5"), latestTwo.stream().map(AgentMessage::content).toList());

        List<AgentMessage> beforeFour = messageStore.listBySession(session.id(), USER_A, ids.get(3), 2);
        assertEquals(List.of("msg-2", "msg-3"), beforeFour.stream().map(AgentMessage::content).toList());
    }

    @Test
    void compactsContextWhenEstimatedTokensExceedSeventyPercentAndKeepsLastSix() {
        var compactor = new ContextWindowCompactor();
        List<AgentMessage> messages = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            messages.add(new AgentMessage(
                    i, 1L, USER_A, null,
                    i % 2 == 1 ? AgentSessionModels.ROLE_USER : AgentSessionModels.ROLE_ASSISTANT,
                    "第" + i + "条测试消息内容".repeat(4),
                    null, null, null, null, Instant.now()));
        }

        // Large budget: no compaction needed
        assertFalse(compactor.needsCompaction(null, messages, 5000));
        CompactionPlan noPlan = compactor.planCompaction(messages, 5000);
        assertFalse(noPlan.needed());
        assertEquals(10, noPlan.keptMessages().size());
        assertEquals("", noPlan.textToSummarize());

        // Budget where estimated tokens > 70% of maxTokens
        int totalEstimated = compactor.estimateTotalTokens(null, messages);
        int tightBudget = (int) Math.floor(totalEstimated / 0.75);
        assertTrue(compactor.needsCompaction(null, messages, tightBudget));

        CompactionPlan plan = compactor.planCompaction(messages, tightBudget);
        assertTrue(plan.needed());
        assertEquals(6, plan.keptMessages().size());
        assertEquals(5L, plan.keptMessages().get(0).id());
        assertEquals(10L, plan.keptMessages().get(5).id());
        assertTrue(plan.textToSummarize().contains("第1条"));
        assertTrue(plan.textToSummarize().contains("第4条"));
        assertFalse(plan.textToSummarize().contains("第5条"));

        // Existing summary pushes over threshold even with few messages
        String longSummary = "历史摘要".repeat(200);
        assertTrue(compactor.needsCompaction(longSummary, List.of(), 400));
    }
}
