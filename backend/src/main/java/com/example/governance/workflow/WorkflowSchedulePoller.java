package com.example.governance.workflow;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/** Single-node poller. Missed scheduled times are processed one per schedule per poll. */
public final class WorkflowSchedulePoller {
    private static final Logger log = LoggerFactory.getLogger(WorkflowSchedulePoller.class);
    private final WorkflowScheduleStore schedules;
    private final WorkflowDispatcher dispatcher;
    private final AtomicBoolean ready = new AtomicBoolean();
    private Long afterEpoch;
    private long afterId;
    private long upperId;
    private long nextComponentWarning;
    public WorkflowSchedulePoller(WorkflowScheduleStore schedules, WorkflowDispatcher dispatcher) { this.schedules = schedules; this.dispatcher = dispatcher; }
    @EventListener(ApplicationReadyEvent.class) public void ready() { ready.set(true); }
    @Scheduled(fixedDelayString = "${governance.schedule-poll-ms:10000}", initialDelayString = "${governance.schedule-poll-ms:10000}")
    public synchronized void poll() {
        if (!ready.get()) return;
        Instant now = Instant.now();
        if (upperId == 0) upperId = schedules.maxScheduleId();
        if (upperId == 0) return;
        var page = schedules.dueAfter(now, afterEpoch, afterId, 100, upperId);
        if (page.isEmpty() && afterEpoch != null) {
            afterEpoch = null; afterId = 0;
            upperId = schedules.maxScheduleId();
            if (upperId == 0) return;
            page = schedules.dueAfter(now, null, 0, 100, upperId);
        }
        if (page.isEmpty()) { upperId = 0; return; }
        for (var due : page) {
            afterEpoch = due.nextFireEpoch(); afterId = due.id();
            try { schedules.fireDue(due.id(), now).ifPresent(dispatcher::dispatch); }
            catch (OrchDefinition.ComponentUnavailableException ex) {
                if (now.toEpochMilli() >= nextComponentWarning) {
                    log.warn("Some schedules are blocked by unavailable components; schedule {}: {}", due.id(), ex.getMessage());
                    nextComponentWarning = now.plusSeconds(300).toEpochMilli();
                }
            }
            catch (RuntimeException ex) { log.error("Schedule {} could not be dispatched; inspect scheduler and run status", due.id()); }
        }
    }
}
