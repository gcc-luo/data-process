package com.example.governance.workflow;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

/** Single-node task schedule poller; a busy task skips the fire and retries on the next poll. */
public final class TaskSchedulePoller {
    private static final Logger log = LoggerFactory.getLogger(TaskSchedulePoller.class);
    private final TaskScheduleStore schedules;
    private final AtomicBoolean ready = new AtomicBoolean();
    private Long afterEpoch;
    private long afterId;
    private long upperId;
    private long nextComponentWarning;
    public TaskSchedulePoller(TaskScheduleStore schedules) { this.schedules = schedules; }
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
            try { schedules.fireDue(due.id(), now); }
            catch (OrchDefinition.ComponentUnavailableException ex) {
                if (now.toEpochMilli() >= nextComponentWarning) {
                    log.warn("Some task schedules are blocked by unavailable components; schedule {}: {}", due.id(), ex.getMessage());
                    nextComponentWarning = now.plusSeconds(300).toEpochMilli();
                }
            }
            catch (RuntimeException ex) { log.warn("Task schedule {} fire skipped: {}", due.id(), ex.getMessage()); }
        }
    }
}
