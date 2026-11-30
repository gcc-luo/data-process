package com.example.governance.workflow;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

public final class WorkflowRetryPoller {
    private static final Logger log = LoggerFactory.getLogger(WorkflowRetryPoller.class);
    private final WorkflowRunStore runs;
    private final WorkflowDispatcher dispatcher;
    private final AtomicBoolean ready = new AtomicBoolean();
    private long afterId;
    private long upperId;
    private long nextComponentWarning;
    public WorkflowRetryPoller(WorkflowRunStore runs, WorkflowDispatcher dispatcher) { this.runs = runs; this.dispatcher = dispatcher; }
    @EventListener(ApplicationReadyEvent.class) public void ready() { ready.set(true); }
    @Scheduled(fixedDelayString = "${governance.schedule-poll-ms:10000}", initialDelayString = "${governance.schedule-poll-ms:10000}")
    public synchronized void poll() {
        if (!ready.get()) return;
        Instant now = Instant.now();
        if (upperId == 0) upperId = runs.maxRunId();
        if (upperId == 0) return;
        var page = runs.dueRetriesAfter(now, afterId, 100, upperId);
        if (page.isEmpty() && afterId != 0) {
            afterId = 0;
            upperId = runs.maxRunId();
            if (upperId == 0) return;
            page = runs.dueRetriesAfter(now, 0, 100, upperId);
        }
        if (page.isEmpty()) { upperId = 0; return; }
        for (long id : page) {
            afterId = id;
            try { if (runs.activateDueRetries(id, now)) dispatcher.dispatch(id); }
            catch (OrchDefinition.ComponentUnavailableException ex) {
                if (now.toEpochMilli() >= nextComponentWarning) {
                    log.warn("Some retries are blocked by unavailable components; run {}: {}", id, ex.getMessage());
                    nextComponentWarning = now.plusSeconds(300).toEpochMilli();
                }
            }
            catch (RuntimeException ex) { log.error("Retry for run {} could not be dispatched; inspect run status", id); }
        }
    }
}
