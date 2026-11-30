package com.example.governance.workflow.engine.camel;

import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Test-only model of in-flight generation switching; it is not a production plugin manager. */
class GenerationSwitchPrototypeTest {
    @Test
    void inFlightOldGenerationSurvivesSwitchUntilItsReferenceIsReleased() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cleaned = new AtomicInteger();
        var pool = Executors.newSingleThreadExecutor();
        try (var context = new DefaultCamelContext()) {
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:switch-old").routeId("switch-old").process(exchange -> {
                        entered.countDown();
                        if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("old run was not released");
                        exchange.getMessage().setBody("old");
                    });
                    from("direct:switch-new").routeId("switch-new").setBody(constant("new"));
                }
            });
            context.start();
            try (var template = context.createProducerTemplate()) {
                var old = new Generation("direct:switch-old");
                var newer = new Generation("direct:switch-new");
                var switcher = new Switcher(old);
                var oldResult = pool.submit(() -> {
                    Lease selected = switcher.acquire();
                    try {
                        return template.requestBody(selected.generation.endpoint, null, String.class);
                    } finally {
                        if (switcher.release(selected)) {
                            context.getRouteController().stopRoute("switch-old");
                            if (!context.removeRoute("switch-old")) throw new IllegalStateException("old route removal failed");
                            cleaned.incrementAndGet();
                        }
                    }
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertFalse(switcher.swap(newer), "an in-flight generation cannot be cleaned up");
                assertEquals(1, switcher.references(old));
                assertNotNull(context.getRoute("switch-old"));

                Lease selected = switcher.acquire();
                try {
                    assertSame(newer, selected.generation);
                    assertEquals("new", template.requestBody(selected.generation.endpoint, null, String.class));
                } finally {
                    assertFalse(switcher.release(selected));
                }
                assertEquals(0, cleaned.get());
                release.countDown();
                assertEquals("old", oldResult.get(10, TimeUnit.SECONDS));
                assertEquals(0, switcher.references(old));
                assertEquals(1, cleaned.get());
                assertNull(context.getRoute("switch-old"));
                assertEquals("new", template.requestBody(newer.endpoint, null, String.class));
            } finally {
                release.countDown();
            }
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void failedExecutionReleasesLeaseAndOnlyLastReleaseClaimsCleanup() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:switch-fail").routeId("switch-fail").process(exchange -> {
                        throw new IllegalStateException("failure for prototype test");
                    });
                }
            });
            context.start();
            try (var template = context.createProducerTemplate()) {
                var old = new Generation("direct:switch-fail");
                var switcher = new Switcher(old);
                Lease failing = switcher.acquire();
                Lease remaining = switcher.acquire();
                assertFalse(switcher.swap(new Generation("direct:switch-new")));
                try {
                    assertThrows(org.apache.camel.CamelExecutionException.class,
                        () -> template.requestBody(failing.generation.endpoint, null, String.class));
                } finally {
                    assertFalse(switcher.release(failing), "another lease still holds the old generation");
                }
                assertEquals(1, switcher.references(old));
                assertThrows(IllegalStateException.class, () -> switcher.release(failing));
                assertEquals(1, switcher.references(old), "duplicate release must not consume another lease");
                assertTrue(switcher.release(remaining), "last release is the only cleanup claimant");
                assertEquals(0, switcher.references(old));
                assertThrows(IllegalStateException.class, () -> switcher.release(remaining));
            }
        }
    }

    @Test
    void concurrentReleasesHaveExactlyOneCleanupClaimant() throws Exception {
        var old = new Generation("direct:old");
        var switcher = new Switcher(old);
        Lease first = switcher.acquire();
        Lease second = switcher.acquire();
        assertFalse(switcher.swap(new Generation("direct:new")));
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var result1 = workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("release gate timed out");
                return switcher.release(first);
            });
            var result2 = workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("release gate timed out");
                return switcher.release(second);
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertNotEquals(result1.get(5, TimeUnit.SECONDS), result2.get(5, TimeUnit.SECONDS),
                "exactly one release must claim cleanup");
            assertEquals(0, switcher.references(old));
            assertThrows(IllegalStateException.class, () -> switcher.release(first));
            assertThrows(IllegalStateException.class, () -> switcher.release(second));
        } finally {
            start.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void concurrentAcquireAndSwapPreserveGenerationAndReferenceCounts() throws Exception {
        int workerCount = 4;
        var workers = Executors.newFixedThreadPool(workerCount + 1);
        try {
            for (int round = 0; round < 25; round++) {
                var old = new Generation("direct:old");
                var newer = new Generation("direct:new");
                var switcher = new Switcher(old);
                var ready = new CountDownLatch(workerCount + 1);
                var start = new CountDownLatch(1);
                var cleanupClaims = new AtomicInteger();
                var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
                try {
                    for (int i = 0; i < workerCount; i++) {
                        futures.add(workers.submit(() -> {
                            ready.countDown();
                            if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("start gate timed out");
                            for (int attempt = 0; attempt < 80; attempt++) {
                                Lease lease = switcher.acquire();
                                try {
                                    assertTrue(lease.generation == old || lease.generation == newer);
                                    assertFalse(lease.acquiredRetired, "acquire must never select a retired generation");
                                } finally {
                                    if (switcher.release(lease)) cleanupClaims.incrementAndGet();
                                }
                            }
                            return null;
                        }));
                    }
                    futures.add(workers.submit(() -> {
                        ready.countDown();
                        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("start gate timed out");
                        if (switcher.swap(newer)) cleanupClaims.incrementAndGet();
                        return null;
                    }));
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    start.countDown();
                    for (var future : futures) future.get(10, TimeUnit.SECONDS);
                    assertEquals(0, switcher.references(old));
                    assertEquals(0, switcher.references(newer));
                    assertEquals(1, cleanupClaims.get(), "exactly one caller claims old generation cleanup");
                    Lease current = switcher.acquire();
                    assertSame(newer, current.generation);
                    assertFalse(switcher.release(current));
                } finally {
                    start.countDown();
                }
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void cleanupFailureRemainsBlockedUntilExplicitRetrySucceeds() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:cleanup-old").routeId("cleanup-old").setBody(constant("old"));
                    from("direct:cleanup-new").routeId("cleanup-new").setBody(constant("new"));
                }
            });
            context.start();
            var old = new Generation("direct:cleanup-old");
            var newer = new Generation("direct:cleanup-new");
            var switcher = new Switcher(old);
            assertTrue(switcher.swap(newer), "old generation is idle and cleanup can begin");

            assertThrows(IllegalStateException.class, () -> runCleanup(switcher, old, () -> {
                throw new IllegalStateException("cleanup failed");
            }));
            assertTrue(switcher.isCleanupBlocked(old));
            assertFalse(switcher.isCleaned(old));
            assertNotNull(context.getRoute("cleanup-old"), "failed cleanup must not be reported as removal");
            assertThrows(IllegalArgumentException.class, () -> switcher.swap(old),
                "a retired generation cannot become current again");
            Lease lease = switcher.acquire();
            assertSame(newer, lease.generation);
            assertFalse(switcher.release(lease));

            assertTrue(switcher.retryCleanup(old));
            assertFalse(switcher.retryCleanup(old), "cleanup has only one claimant");
            runCleanup(switcher, old, () -> {
                context.getRouteController().stopRoute("cleanup-old");
                if (!context.removeRoute("cleanup-old")) throw new IllegalStateException("route removal failed");
            });
            assertFalse(switcher.isCleanupBlocked(old));
            assertTrue(switcher.isCleaned(old));
            assertNull(context.getRoute("cleanup-old"));
            assertFalse(switcher.retryCleanup(old));
            try (var template = context.createProducerTemplate()) {
                assertEquals("new", template.requestBody("direct:cleanup-new", null, String.class));
            }
        }
    }

    @FunctionalInterface
    private interface Cleanup { void run() throws Exception; }

    private static void runCleanup(Switcher switcher, Generation generation, Cleanup cleanup) throws Exception {
        try {
            cleanup.run();
            switcher.cleanupSucceeded(generation);
        } catch (Exception error) {
            switcher.cleanupFailed(generation);
            throw error;
        }
    }

    private static final class Lease {
        private final Generation generation;
        private final boolean acquiredRetired;
        private boolean released;
        private Lease(Generation generation) {
            this.generation = generation;
            this.acquiredRetired = generation.retired;
        }
    }

    private static final class Generation {
        private final String endpoint;
        private int references;
        private boolean retired;
        private boolean cleanupClaimed;
        private boolean cleanupFailed;
        private boolean cleaned;
        private Generation(String endpoint) { this.endpoint = endpoint; }
    }

    /** Synchronizes selection, retirement and claiming cleanup; performs no Camel operations. */
    private static final class Switcher {
        private Generation current;
        private Switcher(Generation current) { this.current = current; }

        private synchronized Lease acquire() {
            current.references++;
            return new Lease(current);
        }

        private synchronized boolean swap(Generation next) {
            if (next == null || next == current || next.retired) throw new IllegalArgumentException("invalid next generation");
            Generation previous = current;
            current = next;
            previous.retired = true;
            return claimCleanup(previous);
        }

        private synchronized boolean release(Lease lease) {
            if (lease.released) throw new IllegalStateException("reference already released");
            lease.released = true;
            Generation generation = lease.generation;
            generation.references--;
            return claimCleanup(generation);
        }

        private synchronized int references(Generation generation) { return generation.references; }

        private synchronized void cleanupFailed(Generation generation) {
            if (!generation.cleanupClaimed || generation.cleaned) throw new IllegalStateException("cleanup not in progress");
            generation.cleanupClaimed = false;
            generation.cleanupFailed = true;
        }

        private synchronized boolean retryCleanup(Generation generation) {
            if (!generation.cleanupFailed || generation.cleanupClaimed || generation.cleaned) return false;
            generation.cleanupFailed = false;
            generation.cleanupClaimed = true;
            return true;
        }

        private synchronized void cleanupSucceeded(Generation generation) {
            if (!generation.cleanupClaimed || generation.cleanupFailed) throw new IllegalStateException("cleanup not in progress");
            generation.cleaned = true;
        }

        private synchronized boolean isCleanupBlocked(Generation generation) { return generation.cleanupFailed; }
        private synchronized boolean isCleaned(Generation generation) { return generation.cleaned; }

        private boolean claimCleanup(Generation generation) {
            if (!generation.retired || generation.references != 0 || generation.cleanupClaimed) return false;
            generation.cleanupClaimed = true;
            return true;
        }
    }
}
