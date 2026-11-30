package com.example.governance.workflow.plugin;

import com.example.governance.workflow.plugin.spi.HostPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.apache.camel.impl.DefaultCamelContext;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class PluginClassLoaderTest {
    @TempDir Path temp;

    @Test void isolatesPrivateClassesAndSharesOnlyPlatformCamelAndSpi() throws Exception {
        byte[] archive = packageBytes(false);
        var verified = new PluginCompatibility("4.18.5", new PluginPackageValidator()).verify(archive);
        try (var context = new DefaultCamelContext(); var loader = PluginClassLoader.open(verified, context, getClass().getClassLoader())) {
            assertSame(HostPlugin.class, loader.loadClass(HostPlugin.class.getName()));
            assertSame(String.class, loader.loadClass(String.class.getName()));
            Class<?> collision = loader.loadClass(PluginCompatibility.class.getName());
            assertNotSame(PluginCompatibility.class, collision);
            assertSame(loader, collision.getClassLoader());
            assertEquals("plugin", collision.getMethod("source").invoke(null));
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass(PluginPackageStaging.class.getName()));
            var originalTccl = Thread.currentThread().getContextClassLoader();
            try (var plugin = loader.createPlugin()) {
                assertTrue(plugin.getClass().getField("constructorTccl").getBoolean(null));
                assertTrue(plugin.getClass().getField("descriptorTccl").getBoolean(null));
                assertEquals("demo", plugin.descriptor().id());
                assertEquals("plugin", plugin.getClass().getMethod("source").invoke(plugin));
            }
            assertSame(originalTccl, Thread.currentThread().getContextClassLoader());
            assertNotNull(loader.getResource("sample.txt"));
            assertEquals("payload", new String(loader.getResource("sample.txt").openStream().readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test void rejectsMismatchedDescriptorAndClosesCreatedPlugin() throws Exception {
        var verified = new PluginCompatibility("4.18.5", new PluginPackageValidator()).verify(packageBytes(true));
        try (var context = new DefaultCamelContext(); var loader = PluginClassLoader.open(verified, context, getClass().getClassLoader())) {
            var type = loader.loadClass("demo.Entry");
            var originalTccl = Thread.currentThread().getContextClassLoader();
            assertThrows(IllegalArgumentException.class, loader::createPlugin);
            assertSame(originalTccl, Thread.currentThread().getContextClassLoader());
            assertTrue(type.getField("closed").getBoolean(null));
            loader.close();
            assertThrows(ClassNotFoundException.class, () -> loader.loadClass("demo.Entry"));
            assertNull(loader.getResource("sample.txt"));
        }
    }

    @Test void refusesPackageVerifiedAgainstDifferentCamelRuntime() throws Exception {
        var verified = new PluginCompatibility("4.18.5", new PluginPackageValidator()).verify(packageBytes(false));
        var context = org.mockito.Mockito.mock(org.apache.camel.CamelContext.class);
        org.mockito.Mockito.when(context.getVersion()).thenReturn("4.18.6");
        assertThrows(java.io.IOException.class, () -> PluginClassLoader.open(verified, context, getClass().getClassLoader()));
    }

    @Test void closeWaitsForEntryConstructionAndPreventsFurtherLoading() throws Exception {
        var verified = new PluginCompatibility("4.18.5", new PluginPackageValidator()).verify(packageBytes(false));
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try (var context = new DefaultCamelContext(); var loader = PluginClassLoader.open(verified, context, getClass().getClassLoader())) {
            Class<?> type = loader.loadClass("demo.Entry");
            type.getField("block").setBoolean(null, true);
            var entered = (java.util.concurrent.CountDownLatch) type.getField("entered").get(null);
            var release = (java.util.concurrent.CountDownLatch) type.getField("release").get(null);
            try {
                var creation = pool.submit(loader::createPlugin);
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                var closing = pool.submit(loader::close);
                assertThrows(java.util.concurrent.TimeoutException.class, () -> closing.get(200, java.util.concurrent.TimeUnit.MILLISECONDS));
                release.countDown();
                creation.get(5, java.util.concurrent.TimeUnit.SECONDS).close();
                closing.get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertThrows(IllegalStateException.class, loader::createPlugin);
                assertThrows(ClassNotFoundException.class, () -> loader.loadClass("demo.Entry"));
            } finally { release.countDown(); }
        } finally { pool.shutdownNow(); }
    }

    @Test void restoresTcclWhenConstructorThrows() throws Exception {
        var verified = new PluginCompatibility("4.18.5", new PluginPackageValidator()).verify(packageBytes(false));
        try (var context = new DefaultCamelContext(); var loader = PluginClassLoader.open(verified, context, getClass().getClassLoader())) {
            loader.loadClass("demo.Entry").getField("failConstructor").setBoolean(null, true);
            var before = Thread.currentThread().getContextClassLoader();
            assertThrows(java.lang.reflect.InvocationTargetException.class, loader::createPlugin);
            assertSame(before, Thread.currentThread().getContextClassLoader());
        }
    }

    private byte[] packageBytes(boolean mismatch) throws Exception {
        Path source = Files.createDirectories(temp.resolve("src"));
        Path demo = Files.createDirectories(source.resolve("demo"));
        Path conflict = Files.createDirectories(source.resolve("com/example/governance/workflow/plugin"));
        Path entry = demo.resolve("Entry.java");
        Files.writeString(entry, """
            package demo;
            import com.example.governance.workflow.plugin.spi.*;
            public class Entry implements HostPlugin {
              public static boolean closed;
              public static boolean constructorTccl;
              public static boolean descriptorTccl;
              public static volatile boolean block;
              public static volatile boolean failConstructor;
              public static java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
              public static java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
              public Entry() { constructorTccl = Thread.currentThread().getContextClassLoader() == getClass().getClassLoader(); if (failConstructor) throw new IllegalStateException("test"); if (block) { entered.countDown(); try { release.await(); } catch (InterruptedException ex) { throw new IllegalStateException(ex); } } }
              public PluginDescriptor descriptor() { descriptorTccl = Thread.currentThread().getContextClassLoader() == getClass().getClassLoader(); return new PluginDescriptor("%s", "1", HostPlugin.API_VERSION, "4.18.5", java.util.List.of("source.demo")); }
              public void start() {}
              public void close() { closed = true; }
              public String source() { return com.example.governance.workflow.plugin.PluginCompatibility.source(); }
            }
            """.formatted(mismatch ? "wrong" : "demo"));
        Path privateDependency = conflict.resolve("PluginCompatibility.java");
        Files.writeString(privateDependency, "package com.example.governance.workflow.plugin; public class PluginCompatibility { public static String source() { return \"plugin\"; } }");
        Path classes = Files.createDirectories(temp.resolve("classes"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler);
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        assertEquals(0, compiler.run(null, null, null, "-classpath", cp, "-d", classes.toString(), entry.toString(), privateDependency.toString()));
        var jar = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(jar); var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                zip.putNextEntry(new ZipEntry(classes.relativize(file).toString().replace('\\', '/'))); Files.copy(file, zip); zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("sample.txt")); zip.write("payload".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
        }
        var result = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(result)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(("{\"id\":\"demo\",\"version\":\"1\",\"hostApiVersion\":\"" + HostPlugin.API_VERSION
                + "\",\"camelVersion\":\"4.18.5\",\"entryClass\":\"demo.Entry\",\"components\":[\"source.demo\"]}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry(); zip.putNextEntry(new ZipEntry("plugin.jar")); zip.write(jar.toByteArray()); zip.closeEntry();
        }
        return result.toByteArray();
    }
}
