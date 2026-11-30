package com.example.governance.workflow.engine.camel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Feasibility test for private classes and a parent-owned SPI, not a plugin loader implementation. */
public class PluginClassLoaderIsolationTest {
    public interface HostPlugin {
        String execute();
    }

    public static class HostDependency {
        public String value() { return "host"; }
    }

    @TempDir Path temp;

    @Test
    void pluginsWithSamePrivateClassNameUseTheirOwnImplementations() throws Exception {
        Path first = buildPlugin("first");
        Path second = buildPlugin("second");
        try (var firstLoader = new URLClassLoader(new java.net.URL[]{first.toUri().toURL()}, HostPlugin.class.getClassLoader());
             var secondLoader = new URLClassLoader(new java.net.URL[]{second.toUri().toURL()}, HostPlugin.class.getClassLoader())) {
            Class<?> firstEntry = firstLoader.loadClass("example.plugin.Entry");
            Class<?> secondEntry = secondLoader.loadClass("example.plugin.Entry");
            HostPlugin firstPlugin = (HostPlugin) firstEntry.getConstructor().newInstance();
            HostPlugin secondPlugin = (HostPlugin) secondEntry.getConstructor().newInstance();

            assertEquals("first", firstPlugin.execute());
            assertEquals("second", secondPlugin.execute());
            assertSame(HostPlugin.class, firstLoader.loadClass(HostPlugin.class.getName()));
            assertSame(HostPlugin.class, secondLoader.loadClass(HostPlugin.class.getName()));
            Class<?> firstPrivate = firstLoader.loadClass("example.plugin.PrivateDependency");
            Class<?> secondPrivate = secondLoader.loadClass("example.plugin.PrivateDependency");
            assertNotSame(firstPrivate, secondPrivate);
            assertSame(firstLoader, firstPrivate.getClassLoader());
            assertSame(secondLoader, secondPrivate.getClassLoader());
            assertEquals("first", ServiceLoader.load(HostPlugin.class, firstLoader).findFirst().orElseThrow().execute());
            assertEquals("second", ServiceLoader.load(HostPlugin.class, secondLoader).findFirst().orElseThrow().execute());
        }
        // URLClassLoader.close() releases JAR file handles; this does not prove class unloading.
        Files.delete(first);
        Files.delete(second);
        assertFalse(Files.exists(first));
        assertFalse(Files.exists(second));
    }

    @Test
    void privateDependencyOverridesHostWhileSpiRemainsShared() throws Exception {
        // Host and plugin ship the same fully-qualified dependency class. The host version is
        // compiled into its own directory and deliberately kept off the plugin compile classpath:
        // JDK 17 javac rejects a source-declared class whose binary name duplicates a class it can
        // already read from the classpath (it reports bogus "cannot find symbol" diagnostics for
        // java.lang.String). The child-first loader supplies the plugin version at runtime only for
        // that one class name, while the parent loader still provides the host version.
        String pkg = "example.plugin.collision";
        Path root = Files.createDirectories(temp.resolve("host-collision"));

        Path hostClasses = Files.createDirectories(root.resolve("host-classes"));
        Path hostSource = Files.createDirectories(root.resolve("host-src").resolve(pkg.replace('.', '/')))
            .resolve("HostDependency.java");
        Files.writeString(hostSource, "package " + pkg + "; public class HostDependency { "
            + "public String value() { return \"host\"; } }", StandardCharsets.UTF_8);
        compile(hostClasses, null, hostSource);

        Path pluginClasses = Files.createDirectories(root.resolve("plugin-classes"));
        Path pluginSources = Files.createDirectories(root.resolve("plugin-src").resolve(pkg.replace('.', '/')));
        Path pluginDependency = pluginSources.resolve("HostDependency.java");
        Path entry = pluginSources.resolve("CollisionEntry.java");
        Files.writeString(pluginDependency, "package " + pkg + "; public class HostDependency { "
            + "public String value() { return \"plugin\"; } }", StandardCharsets.UTF_8);
        Files.writeString(entry, "package " + pkg + "; public class CollisionEntry implements "
            + HostPlugin.class.getCanonicalName() + " { public String execute() { return new "
            + "HostDependency().value(); } }", StandardCharsets.UTF_8);
        compile(pluginClasses, testClasspath(), pluginDependency, entry);

        String privateName = pkg + ".HostDependency";
        try (var hostLoader = new URLClassLoader(new java.net.URL[]{hostClasses.toUri().toURL()},
                HostPlugin.class.getClassLoader())) {
            Class<?> hostPrivate = hostLoader.loadClass(privateName);
            assertSame(hostLoader, hostPrivate.getClassLoader());
            assertEquals("host", hostPrivate.getMethod("value").invoke(hostPrivate.getConstructor().newInstance()));
            assertEquals("host", new HostDependency().value());

            try (var loader = new PrivateFirstLoader(pluginClasses, hostLoader, privateName)) {
                HostPlugin plugin = (HostPlugin) loader.loadClass(pkg + ".CollisionEntry").getConstructor().newInstance();
                assertEquals("plugin", plugin.execute());
                assertSame(HostPlugin.class, loader.loadClass(HostPlugin.class.getName()));
                Class<?> pluginPrivate = loader.loadClass(privateName);
                assertNotSame(hostPrivate, pluginPrivate);
                assertSame(loader, pluginPrivate.getClassLoader());
                assertEquals("plugin", pluginPrivate.getMethod("value").invoke(pluginPrivate.getConstructor().newInstance()));
                assertEquals("host", hostPrivate.getMethod("value").invoke(hostPrivate.getConstructor().newInstance()));
            }
        }
    }

    /** Only the explicit private class is child-first; all other classes delegate to the parent. */
    private static final class PrivateFirstLoader extends URLClassLoader {
        private final String privateName;
        PrivateFirstLoader(Path classes, ClassLoader parent, String privateName) throws Exception {
            super(new java.net.URL[]{classes.toUri().toURL()}, parent);
            this.privateName = privateName;
        }
        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && name.equals(privateName)) loaded = findClass(name);
                if (loaded == null) loaded = super.loadClass(name, false);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }
    }

    private Path buildPlugin(String value) throws Exception {
        Path root = Files.createDirectories(temp.resolve(value));
        Path source = Files.createDirectories(root.resolve("src/example/plugin"));
        Path classes = Files.createDirectories(root.resolve("classes"));
        Path entry = source.resolve("Entry.java");
        Path dependency = source.resolve("PrivateDependency.java");
        Files.writeString(entry, """
            package example.plugin;
            public class Entry implements com.example.governance.workflow.engine.camel.PluginClassLoaderIsolationTest.HostPlugin {
                public String execute() { return new PrivateDependency().value(); }
            }
            """, StandardCharsets.UTF_8);
        Files.writeString(dependency, "package example.plugin; public class PrivateDependency { public String value() { return \""
            + value + "\"; } }", StandardCharsets.UTF_8);
        compile(classes, testClasspath(), entry, dependency);

        Path jar = root.resolve("plugin.jar");
        try (var output = new JarOutputStream(Files.newOutputStream(jar)); var files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                output.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, output);
                output.closeEntry();
            }
            output.putNextEntry(new JarEntry("META-INF/services/" + HostPlugin.class.getName()));
            output.write("example.plugin.Entry\n".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        return jar;
    }

    private static String testClasspath() throws Exception {
        return Path.of(HostPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    /** Compiles against the given classpath and fails with the real javac diagnostics, not just an exit code. */
    private static void compile(Path classes, String classpath, Path... sources) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Plugin prototype test requires a JDK with javax.tools.JavaCompiler");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            var options = new ArrayList<String>();
            if (classpath != null) {
                options.add("-classpath");
                options.add(classpath);
            }
            options.add("-d");
            options.add(classes.toString());
            boolean compiled = compiler.getTask(null, files, diagnostics, options, null,
                files.getJavaFileObjectsFromPaths(List.of(sources))).call();
            assertTrue(compiled, () -> "javac failed for " + List.of(sources) + ":" + System.lineSeparator()
                + diagnostics.getDiagnostics().stream().map(Object::toString).collect(Collectors.joining(System.lineSeparator())));
        }
    }
}
