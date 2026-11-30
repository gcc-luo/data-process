package com.example.governance.workflow.plugin;

import com.example.governance.workflow.plugin.spi.HostPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** In-memory lifecycle for one plugin identity. It does not persist or distribute state. */
public final class PluginGenerationManager implements AutoCloseable {
    public enum State { PREPARING, ACTIVE, RETIRED, CLEANING, CLEANUP_FAILED }
    public record Status(String id, State state, int references, String failure) {}

    /* Package-private seam: production callers can only supply a verified PluginClassLoader. */
    interface Candidate {
        String pluginId();
        HostPlugin create() throws Exception;
        ClassLoader classLoader();
        void closeLoader() throws Exception;
    }

    private static final class Generation {
        final String id = UUID.randomUUID().toString();
        final Candidate candidate;
        HostPlugin plugin;
        State state = State.PREPARING;
        int references;
        String failure;
        Generation(Candidate candidate) { this.candidate = candidate; }
    }

    private final Map<String, Generation> generations = new LinkedHashMap<>();
    private Generation active;
    private String pluginId;
    private boolean preparing;
    private boolean closed;

    /** Starts and validates a candidate before switching. The manager assumes ownership of loader on acceptance. */
    public String activate(PluginClassLoader loader) throws Exception {
        Objects.requireNonNull(loader, "loader");
        return activateCandidate(new Candidate() {
            @Override public String pluginId() { return loader.pluginId(); }
            @Override public HostPlugin create() throws Exception { return loader.createPlugin(); }
            @Override public ClassLoader classLoader() { return loader; }
            @Override public void closeLoader() { loader.close(); }
        });
    }

    String activateCandidate(Candidate candidate) throws Exception {
        Objects.requireNonNull(candidate, "candidate");
        Generation next = new Generation(candidate);
        synchronized (this) {
            if (closed) throw new IllegalStateException("Plugin manager is closed");
            if (preparing) throw new IllegalStateException("A candidate is already being prepared");
            if (generations.values().stream().anyMatch(g -> g.state == State.CLEANING || g.state == State.CLEANUP_FAILED))
                throw new IllegalStateException("A previous generation still requires cleanup");
            String requestedId = Objects.requireNonNull(candidate.pluginId(), "plugin ID");
            if (requestedId.isBlank()) throw new IllegalArgumentException("Plugin ID must not be blank");
            if (pluginId != null && !pluginId.equals(requestedId)) throw new IllegalArgumentException("Different plugin identity");
            preparing = true;
            generations.put(next.id, next);
        }
        try {
            next.plugin = Objects.requireNonNull(candidate.create(), "candidate plugin");
            withTccl(candidate.classLoader(), next.plugin::start);
        } catch (Exception | Error error) {
            synchronized (this) { preparing = false; next.state = State.CLEANING; }
            Exception cleanup = clean(next);
            if (cleanup != null) error.addSuppressed(cleanup);
            throw error;
        }
        Generation retired = null;
        boolean aborted;
        synchronized (this) {
            preparing = false;
            aborted = closed;
            if (aborted) next.state = State.CLEANING;
            else {
                Generation previous = active;
                active = next;
                pluginId = candidate.pluginId();
                next.state = State.ACTIVE;
                if (previous != null) {
                    previous.state = State.RETIRED;
                    retired = claimCleanup(previous);
                }
            }
        }
        if (aborted) {
            Exception cleanup = clean(next);
            var failure = new IllegalStateException("Plugin manager closed during candidate preparation");
            if (cleanup != null) failure.addSuppressed(cleanup);
            throw failure;
        }
        if (retired != null) clean(retired); // Failure is retained for inspection and explicit retry.
        return next.id;
    }

    public synchronized Lease acquire() {
        if (closed || active == null) throw new IllegalStateException("No active plugin generation");
        active.references++;
        return new Lease(this, active);
    }

    public static final class Lease implements AutoCloseable {
        private final PluginGenerationManager manager;
        private final Generation generation;
        private final AtomicBoolean released = new AtomicBoolean();
        private Lease(PluginGenerationManager manager, Generation generation) { this.manager = manager; this.generation = generation; }
        public String generationId() { return generation.id; }
        public HostPlugin plugin() {
            if (released.get()) throw new IllegalStateException("Plugin lease has been released");
            return generation.plugin;
        }
        public ClassLoader classLoader() {
            if (released.get()) throw new IllegalStateException("Plugin lease has been released");
            return generation.candidate.classLoader();
        }
        @Override public void close() { if (released.compareAndSet(false, true)) manager.release(generation); }
    }

    private void release(Generation generation) {
        Generation cleanup;
        synchronized (this) {
            if (generation.references < 1) throw new IllegalStateException("Plugin reference count underflow");
            generation.references--;
            cleanup = claimCleanup(generation);
        }
        if (cleanup != null) clean(cleanup);
    }

    private Generation claimCleanup(Generation generation) {
        if (generation.state != State.RETIRED || generation.references != 0) return null;
        generation.state = State.CLEANING;
        return generation;
    }

    /** Only one caller can claim a failed cleanup. Retrying an active generation is forbidden. */
    public void retryCleanup(String id) throws Exception {
        Generation generation;
        synchronized (this) {
            generation = generations.get(id);
            if (generation == null || generation.state != State.CLEANUP_FAILED)
                throw new IllegalStateException("Generation does not need cleanup: " + id);
            generation.state = State.CLEANING;
        }
        Exception failure = clean(generation);
        if (failure != null) throw failure;
    }

    public synchronized List<Status> status() {
        List<Status> result = new ArrayList<>();
        for (Generation g : generations.values()) result.add(new Status(g.id, g.state, g.references, g.failure));
        return List.copyOf(result);
    }

    /** Stops accepting new work. In-flight leases retire and clean themselves after release. */
    @Override public void close() {
        Generation cleanup = null;
        synchronized (this) {
            if (closed) return;
            closed = true;
            if (active != null) {
                active.state = State.RETIRED;
                cleanup = claimCleanup(active);
                active = null;
            }
        }
        if (cleanup != null) clean(cleanup);
    }

    private Exception clean(Generation generation) {
        try {
            if (generation.plugin != null) {
                withTccl(generation.candidate.classLoader(), generation.plugin::close);
                generation.plugin = null;
            }
            generation.candidate.closeLoader();
            synchronized (this) { generations.remove(generation.id); }
            return null;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            Exception reported = failure instanceof Exception ex ? ex : new IllegalStateException("Plugin cleanup failed", failure);
            synchronized (this) { generation.state = State.CLEANUP_FAILED; generation.failure = reported.toString(); }
            return reported;
        }
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }
    private static void withTccl(ClassLoader loader, Action action) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try { action.run(); } finally { thread.setContextClassLoader(previous); }
    }
}
