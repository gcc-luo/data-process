package com.example.governance.workflow.engine.camel;

import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.Consumer;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultComponent;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultProducer;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class DynamicRouteLifecycleTest {
    @Test
    void repeatedGenerationRemovalDoesNotAccumulateRoutesEndpointsOrComponents() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.start();
            context.getComponent("direct");
            var baselineComponents = java.util.Set.copyOf(context.getComponentNames());
            int baselineEndpoints = context.getEndpoints().size();
            int baselineRoutes = context.getRoutesSize();
            for (int generation = 0; generation < 12; generation++) {
                String scheme = "pluginrepeat" + generation;
                String routeId = "repeat-route-" + generation;
                String inputUri = "direct:repeat-" + generation;
                String outputUri = scheme + ":item";
                String expected = "generation-" + generation;
                var component = new GenerationComponent(expected);
                context.addComponent(scheme, component);
                context.addRoutes(new RouteBuilder() {
                    @Override public void configure() {
                        from(inputUri).routeId(routeId).to(outputUri);
                    }
                });
                try (var template = context.createProducerTemplate()) {
                    assertEquals(expected, template.requestBody(inputUri, null, String.class));
                }
                context.getRouteController().stopRoute(routeId);
                assertTrue(context.removeRoute(routeId));
                Endpoint output = context.hasEndpoint(outputUri);
                if (output != null) context.removeEndpoint(output);
                Endpoint input = context.hasEndpoint(inputUri);
                if (input != null) context.removeEndpoint(input);
                assertSame(component, context.removeComponent(scheme));
                component.stop();
                assertNull(context.getRoute(routeId));
                assertNull(context.hasEndpoint(outputUri));
                assertNull(context.hasEndpoint(inputUri));
                assertNull(context.hasComponent(scheme));
                assertTrue(component.producersStopped.get() > 0);
                assertEquals(baselineRoutes, context.getRoutesSize(), "routes after generation " + generation);
                assertEquals(baselineEndpoints, context.getEndpoints().size(), "endpoints after generation " + generation);
                assertEquals(baselineComponents, context.getComponentNames(), "components after generation " + generation);
            }
        }
    }

    @Test
    void closingGenerationTemplateReleasesCachedPluginProducerWithoutAffectingNewGeneration() throws Exception {
        var oldComponent = new GenerationComponent("old");
        var newComponent = new GenerationComponent("new");
        try (var context = new DefaultCamelContext()) {
            context.addComponent("pluginold", oldComponent);
            context.addComponent("pluginnew", newComponent);
            context.start();
            try (var oldTemplate = context.createProducerTemplate();
                 var newTemplate = context.createProducerTemplate()) {
                assertEquals("old", oldTemplate.requestBody("pluginold:item", "input", String.class));
                assertEquals("new", newTemplate.requestBody("pluginnew:item", "input", String.class));
                assertTrue(oldTemplate.getCurrentCacheSize() > 0, "old producer should be cached");
                assertTrue(newTemplate.getCurrentCacheSize() > 0, "new producer should be cached");
                Endpoint oldEndpoint = context.hasEndpoint("pluginold:item");
                assertNotNull(oldEndpoint);

                oldTemplate.stop();
                assertEquals(0, oldTemplate.getCurrentCacheSize());
                assertTrue(oldComponent.producersStopped.get() > 0, "cached old producer should stop");
                assertEquals(0, newComponent.producersStopped.get());
                context.removeEndpoint(oldEndpoint);
                assertNull(context.hasEndpoint("pluginold:item"));
                assertTrue(oldComponent.endpointsStopped.get() > 0);
                assertSame(oldComponent, context.removeComponent("pluginold"));
                oldComponent.stop();
                assertEquals("new", newTemplate.requestBody("pluginnew:item", "input", String.class));
                assertSame(newComponent, context.hasComponent("pluginnew"));
            }
        }
    }

    @Test
    void customComponentGenerationsUseSeparateEndpointsAndReleaseOldResources() throws Exception {
        var oldComponent = new GenerationComponent("old");
        var newComponent = new GenerationComponent("new");
        try (var context = new DefaultCamelContext()) {
            context.addComponent("pluginold", oldComponent);
            context.addComponent("pluginnew", newComponent);
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:old-generation").routeId("old-generation").to("pluginold:item");
                    from("direct:new-generation").routeId("new-generation").to("pluginnew:item");
                }
            });
            context.start();
            Endpoint oldEndpoint = context.getEndpoint("pluginold:item");
            Endpoint newEndpoint = context.getEndpoint("pluginnew:item");
            assertNotSame(oldEndpoint, newEndpoint);
            assertSame(oldComponent, oldEndpoint.getComponent());
            assertSame(newComponent, newEndpoint.getComponent());
            try (var producer = context.createProducerTemplate()) {
                assertEquals("old", producer.requestBody("direct:old-generation", "input", String.class));
                assertEquals("new", producer.requestBody("direct:new-generation", "input", String.class));
                assertEquals("old", producer.requestBody("direct:old-generation", "input", String.class));
                context.getRouteController().stopRoute("old-generation");
                assertTrue(context.removeRoute("old-generation"));
                context.removeEndpoint(oldEndpoint);
                assertSame(oldComponent, context.removeComponent("pluginold"));
                oldComponent.stop();
                assertFalse(context.getEndpoints().contains(oldEndpoint));
                assertNull(context.hasComponent("pluginold"));
                assertTrue(oldComponent.producersStopped.get() > 0);
                assertTrue(oldComponent.endpointsStopped.get() > 0);
                assertEquals(1, oldComponent.componentsStopped.get());
                assertEquals(0, newComponent.componentsStopped.get());
                assertSame(newComponent, context.hasComponent("pluginnew"));
                assertTrue(context.getEndpoints().contains(newEndpoint));
                assertEquals("new", producer.requestBody("direct:new-generation", "input", String.class));
            }
        }
    }

    /** A minimal real Camel component, not the eventual external plugin loader. */
    private static final class GenerationComponent extends DefaultComponent {
        private final String value;
        private final AtomicInteger producersStopped = new AtomicInteger();
        private final AtomicInteger endpointsStopped = new AtomicInteger();
        private final AtomicInteger componentsStopped = new AtomicInteger();

        private GenerationComponent(String value) { this.value = value; }

        @Override protected void doStop() throws Exception {
            super.doStop();
            componentsStopped.incrementAndGet();
        }

        @Override protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) {
            return new DefaultEndpoint(uri, this) {
                @Override public Producer createProducer() {
                    return new DefaultProducer(this) {
                        @Override public void process(Exchange exchange) { exchange.getMessage().setBody(value); }
                        @Override protected void doStop() throws Exception {
                            super.doStop();
                            producersStopped.incrementAndGet();
                        }
                    };
                }
                @Override public Consumer createConsumer(Processor processor) {
                    throw new UnsupportedOperationException("producer only");
                }
                @Override protected void doStop() throws Exception {
                    super.doStop();
                    endpointsStopped.incrementAndGet();
                }
            };
        }
    }

    @Test
    void routeCanBeInstalledReplacedAndRemovedWhileContextRuns() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.start();
            try (var producer = context.createProducerTemplate()) {
                install(context, "first");
                assertEquals("first", producer.requestBody("direct:dynamic", "input", String.class));
                context.getRouteController().stopRoute("dynamic-test");
                assertTrue(context.removeRoute("dynamic-test"));
                install(context, "second");
                assertEquals("second", producer.requestBody("direct:dynamic", "input", String.class));
                context.getRouteController().stopRoute("dynamic-test");
                assertTrue(context.removeRoute("dynamic-test"));
                assertNull(context.getRoute("dynamic-test"));
            }
        }
    }

    @Test
    void generationSpecificEndpointsKeepCachedProducersIsolated() throws Exception {
        try (var context = new DefaultCamelContext()) {
            context.start();
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:plugin-v1").routeId("plugin-v1").setBody(constant("old"));
                    from("direct:plugin-v2").routeId("plugin-v2").setBody(constant("new"));
                }
            });
            try (var producer = context.createProducerTemplate()) {
                assertEquals("old", producer.requestBody("direct:plugin-v1", "input", String.class));
                assertEquals("new", producer.requestBody("direct:plugin-v2", "input", String.class));
                assertEquals("old", producer.requestBody("direct:plugin-v1", "input", String.class));
                context.getRouteController().stopRoute("plugin-v1");
                assertTrue(context.removeRoute("plugin-v1"));
                assertEquals("new", producer.requestBody("direct:plugin-v2", "input", String.class));
            }
        }
    }

    @Test
    void stoppingRouteWaitsForInFlightExchange() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var stopping = new CountDownLatch(1);
        var stopThread = new AtomicReference<Thread>();
        var workers = Executors.newFixedThreadPool(2);
        try (var context = new DefaultCamelContext()) {
            context.addRoutes(new RouteBuilder() {
                @Override public void configure() {
                    from("direct:inflight").routeId("inflight").process(exchange -> {
                        entered.countDown();
                        if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("exchange was not released");
                        exchange.getMessage().setBody("completed");
                    });
                }
            });
            context.start();
            try (var producer = context.createProducerTemplate()) {
                var exchange = workers.submit(() -> producer.requestBody("direct:inflight", "input", String.class));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var stopped = workers.submit(() -> {
                    stopThread.set(Thread.currentThread());
                    stopping.countDown();
                    context.getRouteController().stopRoute("inflight");
                    return null;
                });
                assertTrue(stopping.await(5, TimeUnit.SECONDS));
                assertTrue(awaitStopRouteCall(stopThread.get(), 5, TimeUnit.SECONDS),
                    "stopRoute was not observed in the stopping thread");
                assertThrows(TimeoutException.class, () -> stopped.get(200, TimeUnit.MILLISECONDS));
                release.countDown();
                assertEquals("completed", exchange.get(5, TimeUnit.SECONDS));
                stopped.get(5, TimeUnit.SECONDS);
                assertTrue(context.removeRoute("inflight"));
            } finally {
                release.countDown();
            }
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    private static boolean awaitStopRouteCall(Thread thread, long timeout, TimeUnit unit) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        do {
            for (StackTraceElement frame : thread.getStackTrace()) {
                if (frame.getMethodName().equals("stopRoute") && frame.getClassName().startsWith("org.apache.camel.")) return true;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        } while (System.nanoTime() < deadline);
        return false;
    }

    private static void install(DefaultCamelContext context, String result) throws Exception {
        context.addRoutes(new RouteBuilder() {
            @Override public void configure() {
                from("direct:dynamic").routeId("dynamic-test").setBody(constant(result));
            }
        });
    }
}
