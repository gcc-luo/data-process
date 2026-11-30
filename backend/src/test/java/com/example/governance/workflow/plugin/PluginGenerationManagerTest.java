package com.example.governance.workflow.plugin;

import com.example.governance.workflow.plugin.spi.HostPlugin;
import com.example.governance.workflow.plugin.spi.PluginDescriptor;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PluginGenerationManagerTest {
    @Test void newWorkUsesNewGenerationWhileOldLeaseRetiresNaturally() throws Exception {
        var manager = new PluginGenerationManager();
        var old = new Stub(); var next = new Stub();
        String oldId = manager.activateCandidate(old);
        var oldLease = manager.acquire();
        String newId = manager.activateCandidate(next);
        var newLease = manager.acquire();
        assertEquals(oldId, oldLease.generationId());
        assertEquals(newId, newLease.generationId());
        assertEquals(0, old.closes.get());
        oldLease.close(); oldLease.close();
        assertEquals(1, old.closes.get());
        assertEquals(1, old.loaderCloses.get());
        assertThrows(IllegalStateException.class, oldLease::plugin);
        manager.close();
        assertEquals(0, next.closes.get());
        assertThrows(IllegalStateException.class, manager::acquire);
        newLease.close();
        assertEquals(1, next.closes.get());
        assertTrue(manager.status().isEmpty());
        assertTrue(old.correctTccl && next.correctTccl);
    }

    @Test void failedCandidateLeavesActiveGenerationAndFailedCleanupCanBeRetried() throws Exception {
        var manager = new PluginGenerationManager();
        var original = new Stub(); var candidate = new Stub();
        String id = manager.activateCandidate(original);
        candidate.failStart = true; candidate.closeFailures.set(1);
        assertThrows(IllegalStateException.class, () -> manager.activateCandidate(candidate));
        try (var lease = manager.acquire()) { assertEquals(id, lease.generationId()); }
        var failed = manager.status().stream().filter(s -> s.state() == PluginGenerationManager.State.CLEANUP_FAILED).findFirst().orElseThrow();
        assertEquals(0, candidate.loaderCloses.get());
        manager.retryCleanup(failed.id());
        assertEquals(2, candidate.closes.get());
        assertEquals(1, candidate.loaderCloses.get());
        assertThrows(IllegalStateException.class, () -> manager.retryCleanup(failed.id()));
        manager.close();
    }

    @Test void inFlightPreparationDoesNotBlockOldAcquiresAndClosePreventsSwitch() throws Exception {
        var manager = new PluginGenerationManager();
        var old = new Stub(); var candidate = new Stub();
        String oldId = manager.activateCandidate(old);
        candidate.entered = new CountDownLatch(1); candidate.proceed = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = executor.submit(() -> manager.activateCandidate(candidate));
            assertTrue(candidate.entered.await(5, TimeUnit.SECONDS));
            try (var lease = manager.acquire()) { assertEquals(oldId, lease.generationId()); }
            assertThrows(IllegalStateException.class, () -> manager.activateCandidate(new Stub()));
            manager.close();
            candidate.proceed.countDown();
            assertThrows(java.util.concurrent.ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertEquals(1, candidate.closes.get());
            assertEquals(1, candidate.loaderCloses.get());
            assertTrue(manager.status().isEmpty());
        } finally { candidate.proceed.countDown(); executor.shutdownNow(); manager.close(); }
    }

    @Test void concurrentLastReleasesClaimCleanupOnce() throws Exception {
        var manager = new PluginGenerationManager(); var old = new Stub();
        manager.activateCandidate(old);
        var a = manager.acquire(); var b = manager.acquire();
        manager.activateCandidate(new Stub());
        var pool = Executors.newFixedThreadPool(2); var ready = new CountDownLatch(2); var go = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> { ready.countDown(); go.await(); a.close(); return null; });
            var second = pool.submit(() -> { ready.countDown(); go.await(); b.close(); return null; });
            assertTrue(ready.await(5, TimeUnit.SECONDS)); go.countDown();
            first.get(5, TimeUnit.SECONDS); second.get(5, TimeUnit.SECONDS);
            assertEquals(1, old.closes.get()); assertEquals(1, old.loaderCloses.get());
        } finally { go.countDown(); pool.shutdownNow(); manager.close(); }
    }

    @Test void refusesDifferentPluginIdentityWithoutTakingOwnership() throws Exception {
        var manager = new PluginGenerationManager(); var original = new Stub();
        String id = manager.activateCandidate(original);
        var other = new Stub(); other.id = "another";
        assertThrows(IllegalArgumentException.class, () -> manager.activateCandidate(other));
        assertEquals(0, other.loaderCloses.get());
        try (var lease = manager.acquire()) { assertEquals(id, lease.generationId()); }
        manager.close();
    }

    private static final class Stub implements PluginGenerationManager.Candidate, HostPlugin {
        final AtomicInteger closes = new AtomicInteger();
        final AtomicInteger loaderCloses = new AtomicInteger();
        final AtomicInteger closeFailures = new AtomicInteger();
        final ClassLoader loader = new ClassLoader() {};
        volatile boolean failStart, correctTccl = true;
        String id = "demo";
        CountDownLatch entered, proceed;
        @Override public String pluginId() { return id; }
        @Override public HostPlugin create() { return this; }
        @Override public ClassLoader classLoader() { return loader; }
        @Override public void closeLoader() { loaderCloses.incrementAndGet(); }
        @Override public PluginDescriptor descriptor() { return null; }
        @Override public void start() throws Exception {
            correctTccl &= Thread.currentThread().getContextClassLoader() == loader;
            if (entered != null) { entered.countDown(); if (!proceed.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout"); }
            if (failStart) throw new IllegalStateException("candidate start failed");
        }
        @Override public void close() {
            correctTccl &= Thread.currentThread().getContextClassLoader() == loader;
            closes.incrementAndGet();
            if (closeFailures.getAndUpdate(x -> Math.max(0, x - 1)) > 0) throw new IllegalStateException("cleanup failed");
        }
    }
}
