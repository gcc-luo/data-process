package com.example.governance.workflow.engine.camel;

import org.apache.camel.Component;
import org.apache.camel.Endpoint;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies separate externally loaded component generations, not full plugin lifecycle safety. */
public class ExternalCamelComponentPrototypeTest {
    public interface PluginService { String execute(); }
    @FunctionalInterface public interface PluginGate { void await() throws Exception; }
    private static volatile PluginGate gate;
    public static void awaitPluginGate() throws Exception {
        PluginGate current = gate;
        if (current == null) throw new IllegalStateException("plugin gate not installed");
        current.await();
    }
    @TempDir Path temp;

    @Test
    void externalComponentGenerationsRemainIsolatedAndCanReleaseJarHandles() throws Exception {
        ClassLoader originalTccl = Thread.currentThread().getContextClassLoader();
        Path oldJar = buildComponent("old");
        Path newJar = buildComponent("new");
        try (var oldLoader = new URLClassLoader(new URL[]{oldJar.toUri().toURL()}, Component.class.getClassLoader());
             var newLoader = new URLClassLoader(new URL[]{newJar.toUri().toURL()}, Component.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component oldComponent = loadComponent(oldLoader);
            Component newComponent = loadComponent(newLoader);
            assertNotSame(oldComponent.getClass(), newComponent.getClass());
            assertSame(oldLoader, oldComponent.getClass().getClassLoader());
            assertSame(newLoader, newComponent.getClass().getClassLoader());
            context.addComponent("externalold", oldComponent);
            context.addComponent("externalnew", newComponent);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:external-old").routeId("external-old").to("externalold:item");
                    from("direct:external-new").routeId("external-new").to("externalnew:item");
                }
            });
            context.start();
            Endpoint oldEndpoint = context.getEndpoint("externalold:item");
            Endpoint newEndpoint = context.getEndpoint("externalnew:item");
            assertNotSame(oldEndpoint, newEndpoint);
            assertSame(oldComponent, oldEndpoint.getComponent());
            assertSame(newComponent, newEndpoint.getComponent());
            try (var producer = context.createProducerTemplate()) {
                assertEquals("old", producer.requestBody("direct:external-old", null, String.class));
                assertEquals("new", producer.requestBody("direct:external-new", null, String.class));
                context.getRouteController().stopRoute("external-old");
                assertTrue(context.removeRoute("external-old"));
                context.removeEndpoint(oldEndpoint);
                assertSame(oldComponent, context.removeComponent("externalold"));
                oldComponent.stop();
                assertFalse(context.getEndpoints().contains(oldEndpoint));
                assertNull(context.hasComponent("externalold"));
                // Closing and deleting prove the file handle was released, not that classes were unloaded.
                oldLoader.close();
                Files.delete(oldJar);
                assertFalse(Files.exists(oldJar));
                assertNull(context.getRoute("external-old"));
                assertNull(context.hasComponent("externalold"));
                assertTrue(context.getEndpoints().stream().noneMatch(endpoint -> endpoint.getEndpointUri().startsWith("externalold:")));
                assertSame(originalTccl, Thread.currentThread().getContextClassLoader());
                assertEquals("new", producer.requestBody("direct:external-new", null, String.class));
                context.getRouteController().stopRoute("external-new");
                assertTrue(context.removeRoute("external-new"));
                context.removeEndpoint(newEndpoint);
                assertSame(newComponent, context.removeComponent("externalnew"));
                newComponent.stop();
            }
        }
        // This verifies file handle release, not class unloading or absence of retained references.
        Files.delete(newJar);
        assertSame(originalTccl, Thread.currentThread().getContextClassLoader());
    }

    @Test
    void candidateStartupFailureLeavesOldRouteAvailable() throws Exception {
        Path oldJar = buildComponent("old");
        Path badJar = buildComponent("bad");
        try (var oldLoader = new URLClassLoader(new URL[]{oldJar.toUri().toURL()}, Component.class.getClassLoader());
             var badLoader = new URLClassLoader(new URL[]{badJar.toUri().toURL()}, Component.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component oldComponent = loadComponent(oldLoader);
            Component candidate = loadComponent(badLoader);
            context.addComponent("externalold", oldComponent);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:stable").routeId("stable").to("externalold:item");
                }
            });
            context.start();
            Endpoint oldEndpoint = context.getEndpoint("externalold:item");
            try (var producer = context.createProducerTemplate()) {
                assertEquals("old", producer.requestBody("direct:stable", null, String.class));
                Exception failure = assertThrows(Exception.class, () -> {
                    context.addComponent("externalcandidate", candidate);
                    candidate.start();
                });
                assertTrue(failure.toString().contains("candidate startup failed"), failure.toString());
                // The failed generation is never published as current; explicitly remove its registration.
                if (context.hasComponent("externalcandidate") != null) context.removeComponent("externalcandidate");
                candidate.stop();
                assertNull(context.hasComponent("externalcandidate"));
                assertTrue(context.getEndpoints().stream().noneMatch(endpoint -> endpoint.getEndpointUri().startsWith("externalcandidate:")));
                assertSame(oldComponent, context.hasComponent("externalold"));
                assertTrue(context.getEndpoints().contains(oldEndpoint));
                assertEquals("old", producer.requestBody("direct:stable", null, String.class));
            }
        }
        Files.delete(oldJar);
        Files.delete(badJar);
    }

    @Test
    void candidateClosesAcquiredConnectionWhenStartupFails() throws Exception {
        Path oldJar = buildComponent("old");
        Path badJar = buildComponent("resourcefail");
        try (var oldLoader = new URLClassLoader(new URL[]{oldJar.toUri().toURL()}, Component.class.getClassLoader());
             var badLoader = new URLClassLoader(new URL[]{badJar.toUri().toURL()}, Component.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component oldComponent = loadComponent(oldLoader);
            Component candidate = loadComponent(badLoader);
            context.addComponent("externalold", oldComponent);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:stable-resource").routeId("stable-resource").to("externalold:item");
                }
            });
            context.start();
            try (var producer = context.createProducerTemplate()) {
                assertEquals("old", producer.requestBody("direct:stable-resource", null, String.class));
                Exception failure = assertThrows(Exception.class, () -> {
                    context.addComponent("externalcandidate", candidate);
                    candidate.start();
                });
                assertTrue(failure.toString().contains("failure after connection opened"), failure.toString());
                assertEquals(java.util.List.of("connection opened", "connection closed"),
                    candidate.getClass().getMethod("resourceEvents").invoke(candidate));
                if (context.hasComponent("externalcandidate") != null) context.removeComponent("externalcandidate");
                candidate.stop();
                assertEquals(java.util.List.of("connection opened", "connection closed"),
                    candidate.getClass().getMethod("resourceEvents").invoke(candidate), "resource must close exactly once");
                assertNull(context.hasComponent("externalcandidate"));
                assertEquals("old", producer.requestBody("direct:stable-resource", null, String.class));
            }
        }
        Files.delete(oldJar);
        Files.delete(badJar);
    }

    @Test
    void candidateProcessingFailureAfterEndpointCreationCanBeCleanedUp() throws Exception {
        Path oldJar = buildComponent("old");
        Path failedJar = buildComponent("endpointfail");
        try (var oldLoader = new URLClassLoader(new URL[]{oldJar.toUri().toURL()}, Component.class.getClassLoader());
             var failedLoader = new URLClassLoader(new URL[]{failedJar.toUri().toURL()}, Component.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component oldComponent = loadComponent(oldLoader);
            Component candidate = loadComponent(failedLoader);
            context.addComponent("externalold", oldComponent);
            context.addComponent("externalcandidate", candidate);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:stable").routeId("stable").to("externalold:item");
                    from("direct:candidate").routeId("candidate").to("externalcandidate:item");
                }
            });
            context.start();
            Endpoint candidateEndpoint = context.getEndpoint("externalcandidate:item");
            assertSame(candidate, candidateEndpoint.getComponent());
            try (var producer = context.createProducerTemplate()) {
                assertEquals("old", producer.requestBody("direct:stable", null, String.class));
                assertThrows(Exception.class, () -> producer.requestBody("direct:candidate", null, String.class));
                context.getRouteController().stopRoute("candidate");
                assertTrue(context.removeRoute("candidate"));
                context.removeEndpoint(candidateEndpoint);
                assertSame(candidate, context.removeComponent("externalcandidate"));
                candidate.stop();
                assertNull(context.getRoute("candidate"));
                assertNull(context.hasComponent("externalcandidate"));
                assertFalse(context.getEndpoints().contains(candidateEndpoint));
                assertEquals("old", producer.requestBody("direct:stable", null, String.class));
            }
        }
        Files.delete(oldJar);
        Files.delete(failedJar);
    }

    @Test
    void pluginWorkerIsStoppedAndItsContextLoaderCleared() throws Exception {
        verifyWorkerCleanup("thread", false);
    }

    @Test
    void stopFailureIsVisibleAndWorkerMustNotBeTreatedAsCleaned() throws Exception {
        verifyWorkerCleanup("stopfail", true);
    }

    @Test
    void pluginWorkerDiscoversOwnServiceAndRestoresContextLoader() throws Exception {
        Path oldJar = buildComponent("serviceold");
        Path newJar = buildComponent("servicenew");
        ClassLoader callerLoader = Thread.currentThread().getContextClassLoader();
        try (var oldLoader = new URLClassLoader(new URL[]{oldJar.toUri().toURL()}, PluginService.class.getClassLoader());
             var newLoader = new URLClassLoader(new URL[]{newJar.toUri().toURL()}, PluginService.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component oldComponent = loadComponent(oldLoader);
            Component newComponent = loadComponent(newLoader);
            context.addComponent("serviceold", oldComponent);
            context.addComponent("servicenew", newComponent);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:service-old").routeId("service-old").to("serviceold:item");
                    from("direct:service-new").routeId("service-new").to("servicenew:item");
                }
            });
            context.start();
            try (var producer = context.createProducerTemplate()) {
                assertEquals("serviceold", producer.requestBody("direct:service-old", null, String.class));
                assertEquals("servicenew", producer.requestBody("direct:service-new", null, String.class));
                assertEquals(true, oldComponent.getClass().getMethod("serviceTcclRestored").invoke(oldComponent));
                assertEquals(true, newComponent.getClass().getMethod("serviceTcclRestored").invoke(newComponent));
                assertSame(callerLoader, Thread.currentThread().getContextClassLoader());
            }
        }
        Files.delete(oldJar);
        Files.delete(newJar);
    }

    @Test
    void oldInFlightExternalComponentSurvivesSwitchBeforeRetirement() throws Exception {
        Path oldJar = buildComponent("blockingold");
        Path newJar = buildComponent("new");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        gate = () -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("old generation timed out");
        };
        try (var oldLoader = new URLClassLoader(new URL[]{oldJar.toUri().toURL()}, Component.class.getClassLoader());
             var newLoader = new URLClassLoader(new URL[]{newJar.toUri().toURL()}, Component.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component oldComponent = loadComponent(oldLoader);
            Component newComponent = loadComponent(newLoader);
            context.addComponent("externalold", oldComponent);
            context.addComponent("externalnew", newComponent);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:switch-external-old").routeId("switch-external-old").to("externalold:item");
                    from("direct:switch-external-new").routeId("switch-external-new").to("externalnew:item");
                }
            });
            context.start();
            Endpoint oldEndpoint = context.getEndpoint("externalold:item");
            var current = new AtomicReference<>("direct:switch-external-old");
            try (var producer = context.createProducerTemplate()) {
                var oldResult = executor.submit(() -> {
                    String selected = current.get();
                    return producer.requestBody(selected, null, String.class);
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                current.set("direct:switch-external-new");
                assertEquals("new", producer.requestBody(current.get(), null, String.class));
                assertFalse(oldResult.isDone());
                assertSame(oldComponent, context.hasComponent("externalold"));
                release.countDown();
                assertEquals("blockingold", oldResult.get(5, TimeUnit.SECONDS));
                context.getRouteController().stopRoute("switch-external-old");
                assertTrue(context.removeRoute("switch-external-old"));
                context.removeEndpoint(oldEndpoint);
                assertSame(oldComponent, context.removeComponent("externalold"));
                oldComponent.stop();
                oldLoader.close();
                Files.delete(oldJar);
                assertNull(context.hasComponent("externalold"));
                assertEquals("new", producer.requestBody(current.get(), null, String.class));
            } finally {
                release.countDown();
            }
        } finally {
            release.countDown();
            gate = null;
            executor.shutdownNow();
        }
        Files.delete(newJar);
    }

    @Test
    void retiredLoaderCanBeDiagnosedWhileCamelContextRemainsRunning() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.start();
            LoaderProbe probe = installAndRetireForDiagnosis(context);
            boolean observed = false;
            for (int attempt = 0; attempt < 5; attempt++) {
                System.gc();
                if (probe.queue().remove(100) == probe.reference()) {
                    observed = true;
                    break;
                }
            }
            // GC is nondeterministic: an absent notification is diagnostic, not proof of a leak.
            System.out.println(observed ? "Retired plugin loader collection observed"
                : "Retired plugin loader collection not observed within diagnostic window");
            assertTrue(context.isStarted(), "diagnosis should keep the Camel context running");
        }
    }

    private record LoaderProbe(ReferenceQueue<ClassLoader> queue, WeakReference<ClassLoader> reference) {}

    private LoaderProbe installAndRetireForDiagnosis(DefaultCamelContext context) throws Exception {
        Path jar = buildComponent("thread");
        ReferenceQueue<ClassLoader> queue = new ReferenceQueue<>();
        WeakReference<ClassLoader> reference;
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, Component.class.getClassLoader())) {
            reference = new WeakReference<>(loader, queue);
            Component component = loadComponent(loader);
            context.addComponent("externaldiagnostic", component);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:diagnostic").routeId("diagnostic").to("externaldiagnostic:item");
                }
            });
            try (var producer = context.createProducerTemplate()) {
                assertEquals("thread", producer.requestBody("direct:diagnostic", null, String.class));
            }
            Thread worker = (Thread) component.getClass().getMethod("worker").invoke(component);
            Endpoint endpoint = context.getEndpoint("externaldiagnostic:item");
            context.getRouteController().stopRoute("diagnostic");
            assertTrue(context.removeRoute("diagnostic"));
            context.removeEndpoint(endpoint);
            assertSame(component, context.removeComponent("externaldiagnostic"));
            component.stop();
            assertFalse(worker.isAlive());
            assertNull(worker.getContextClassLoader());
            assertNull(context.getRoute("diagnostic"));
            assertNull(context.hasComponent("externaldiagnostic"));
            assertTrue(context.getEndpoints().stream().noneMatch(e -> e.getEndpointUri().startsWith("externaldiagnostic:")));
        }
        Files.delete(jar);
        return new LoaderProbe(queue, reference);
    }

    private void verifyWorkerCleanup(String value, boolean stopFails) throws Exception {
        Path jar = buildComponent(value);
        ClassLoader originalTccl = Thread.currentThread().getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, Component.class.getClassLoader());
             var context = new DefaultCamelContext()) {
            Component component = loadComponent(loader);
            context.addComponent("threadplugin", component);
            context.start();
            component.start();
            Thread worker = (Thread) component.getClass().getMethod("worker").invoke(component);
            assertNotNull(worker);
            try {
                assertTrue(worker.isAlive());
                assertSame(loader, worker.getContextClassLoader());
                if (stopFails) {
                    assertThrows(Exception.class, component::stop);
                    assertTrue(worker.isAlive(), "failed stop cannot be considered successful cleanup");
                    assertSame(loader, worker.getContextClassLoader());
                } else {
                    component.stop();
                    assertFalse(worker.isAlive());
                    assertNull(worker.getContextClassLoader());
                }
                assertSame(originalTccl, Thread.currentThread().getContextClassLoader());
            } finally {
                // A failed plugin stop requires external containment. Prevent the test leaking a thread.
                worker.interrupt();
                worker.join(5000);
                worker.setContextClassLoader(null);
                context.removeComponent("threadplugin");
            }
        }
        Files.delete(jar);
    }

    private Component loadComponent(ClassLoader loader) throws Exception {
        return Component.class.cast(loader.loadClass("example.external.ExternalComponent").getConstructor().newInstance());
    }

    private Path buildComponent(String value) throws Exception {
        Path root = Files.createDirectories(temp.resolve(value));
        Path source = Files.createDirectories(root.resolve("src/example/external")).resolve("ExternalComponent.java");
        Path serviceSource = source.resolveSibling("ExternalService.java");
        Path classes = Files.createDirectories(root.resolve("classes"));
        Files.writeString(source, """
            package example.external;
            import java.util.ArrayList;
            import java.util.List;
            import java.util.Map;
            import java.util.ServiceLoader;
            import java.util.concurrent.atomic.AtomicReference;
            import org.apache.camel.*;
            import org.apache.camel.support.*;
            import com.example.governance.workflow.engine.camel.ExternalCamelComponentPrototypeTest;
            import com.example.governance.workflow.engine.camel.ExternalCamelComponentPrototypeTest.PluginService;
            public class ExternalComponent extends DefaultComponent {
                private static final String MODE = "%s";
                private Thread worker;
                private volatile boolean serviceTcclRestored;
                private final List<String> resourceEvents = new ArrayList<>();
                private AutoCloseable connection;
                public Thread worker() { return worker; }
                public boolean serviceTcclRestored() { return serviceTcclRestored; }
                public List<String> resourceEvents() { return List.copyOf(resourceEvents); }
                private void closeConnection() throws Exception {
                    if (connection != null) {
                        AutoCloseable open = connection;
                        connection = null;
                        open.close();
                    }
                }
                private String executeService() throws Exception {
                    AtomicReference<String> result = new AtomicReference<>();
                    AtomicReference<Throwable> failure = new AtomicReference<>();
                    Thread serviceThread = new Thread(() -> {
                        Thread current = Thread.currentThread();
                        ClassLoader previous = current.getContextClassLoader();
                        try {
                            current.setContextClassLoader(getClass().getClassLoader());
                            result.set(ServiceLoader.load(PluginService.class).findFirst().orElseThrow().execute());
                        } catch (Throwable error) { failure.set(error); }
                        finally {
                            current.setContextClassLoader(previous);
                            serviceTcclRestored = current.getContextClassLoader() == previous;
                        }
                    }, "plugin-service-worker");
                    serviceThread.setDaemon(true);
                    serviceThread.start();
                    serviceThread.join(5000);
                    if (serviceThread.isAlive()) { serviceThread.interrupt(); throw new IllegalStateException("service worker did not finish"); }
                    if (failure.get() != null) throw new IllegalStateException("service discovery failed", failure.get());
                    return result.get();
                }
                @Override protected void doStart() throws Exception {
                    super.doStart();
                    if ("bad".equals(MODE)) throw new IllegalStateException("candidate startup failed");
                    if ("resourcefail".equals(MODE)) {
                        resourceEvents.add("connection opened");
                        connection = () -> resourceEvents.add("connection closed");
                        try { throw new IllegalStateException("failure after connection opened"); }
                        catch (Exception error) { closeConnection(); throw error; }
                    }
                    if ("thread".equals(MODE) || "stopfail".equals(MODE)) {
                        worker = new Thread(() -> {
                            try { while (!Thread.currentThread().isInterrupted()) Thread.sleep(1000); }
                            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                        }, "plugin-worker");
                        worker.setDaemon(true);
                        worker.setContextClassLoader(getClass().getClassLoader());
                        worker.start();
                    }
                }
                @Override protected void doStop() throws Exception {
                    if ("stopfail".equals(MODE)) throw new IllegalStateException("plugin stop failed");
                    closeConnection();
                    if (worker != null) {
                        worker.interrupt();
                        worker.join(5000);
                        if (worker.isAlive()) throw new IllegalStateException("worker did not stop");
                        worker.setContextClassLoader(null);
                    }
                    super.doStop();
                }
                @Override protected Endpoint createEndpoint(String uri, String remaining, Map<String,Object> parameters) {
                    return new DefaultEndpoint(uri, this) {
                        @Override public Producer createProducer() {
                            return new DefaultProducer(this) {
                                @Override public void process(Exchange exchange) throws Exception {
                                    if ("endpointfail".equals(MODE)) throw new IllegalStateException("candidate processing failed");
                                    if ("blockingold".equals(MODE)) ExternalCamelComponentPrototypeTest.awaitPluginGate();
                                    String value = MODE;
                                    exchange.getMessage().setBody(value.startsWith("service") ? executeService() : value);
                                }
                            };
                        }
                        @Override public Consumer createConsumer(Processor processor) { throw new UnsupportedOperationException(); }
                    };
                }
            }
            """.formatted(value), StandardCharsets.UTF_8);
        Files.writeString(serviceSource, """
            package example.external;
            import com.example.governance.workflow.engine.camel.ExternalCamelComponentPrototypeTest.PluginService;
            public class ExternalService implements PluginService {
                public String execute() { return "%s"; }
            }
            """.formatted(value), StandardCharsets.UTF_8);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "External component prototype requires a JDK");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        assertEquals(0, compiler.run(null, null, null, "-classpath", classpath, "-d", classes.toString(), source.toString(), serviceSource.toString()));
        Path jar = root.resolve("plugin.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar)); var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                output.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, output);
                output.closeEntry();
            }
            output.putNextEntry(new JarEntry("META-INF/services/" + PluginService.class.getName()));
            output.write("example.external.ExternalService\n".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        return jar;
    }
}
