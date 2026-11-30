package com.example.governance.workflow.plugin;

import com.example.governance.workflow.plugin.spi.HostPlugin;
import com.example.governance.workflow.plugin.spi.PluginDescriptor;
import org.apache.camel.CamelContext;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.security.SecureClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** In-memory isolation for trusted packages; this is not a security sandbox. */
public final class PluginClassLoader extends SecureClassLoader implements AutoCloseable {
    private static final String SPI = "com.example.governance.workflow.plugin.spi.";
    private static final String CAMEL = "org.apache.camel.";
    private static final AtomicLong RESOURCE_IDS = new AtomicLong();
    private final PluginPackageValidator.Descriptor descriptor;
    private final Map<String, byte[]> classes;
    private final Map<String, List<byte[]>> resources;
    private volatile boolean closed;

    private PluginClassLoader(ClassLoader parent, PluginPackageValidator.Descriptor descriptor,
                              Map<String, byte[]> classes, Map<String, List<byte[]>> resources) {
        super(parent);
        this.descriptor = descriptor;
        this.classes = classes;
        this.resources = resources;
    }

    String pluginId() { return descriptor.id(); }

    /** Loads only the already verified byte snapshot, with no extraction or JAR URL classpath expansion. */
    public static PluginClassLoader open(PluginCompatibility.VerifiedPackage verified, CamelContext context, ClassLoader parent) throws IOException {
        Objects.requireNonNull(verified, "verified");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(parent, "parent");
        var descriptor = verified.metadata().descriptor();
        if (!HostPlugin.API_VERSION.equals(descriptor.hostApiVersion()) || !Objects.equals(context.getVersion(), descriptor.camelVersion()))
            throw new IOException("Plugin version does not match actual runtime context");
        try {
            if (parent.loadClass(HostPlugin.class.getName()) != HostPlugin.class
                || parent.loadClass(CamelContext.class.getName()) != CamelContext.class)
                throw new IllegalArgumentException("Parent must provide the host SPI and Camel API classes");
        } catch (ClassNotFoundException ex) { throw new IllegalArgumentException("Parent cannot access host API", ex); }
        Map<String, byte[]> classes = new LinkedHashMap<>();
        Map<String, List<byte[]>> resources = new LinkedHashMap<>();
        try (var archive = new ZipInputStream(new ByteArrayInputStream(verified.bytes()))) {
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if ("plugin.jar".equals(entry.getName()) || entry.getName().startsWith("lib/") && !entry.isDirectory()) {
                    readJar(archive.readAllBytes(), classes, resources);
                }
            }
        }
        return new PluginClassLoader(parent, verified.metadata().descriptor(), classes, resources);
    }

    private static void readJar(byte[] bytes, Map<String, byte[]> classes, Map<String, List<byte[]>> resources) throws IOException {
        try (var jar = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = jar.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (name.startsWith("META-INF/versions/") && name.endsWith(".class"))
                    throw new IOException("Multi-release class entries are not supported");
                byte[] data = jar.readAllBytes();
                if (name.endsWith(".class") && !name.equals("module-info.class")) {
                    String className = name.substring(0, name.length() - 6).replace('/', '.');
                    if (classes.putIfAbsent(className, data) != null) throw new IOException("Duplicate plugin class: " + className);
                }
                resources.computeIfAbsent(name, ignored -> new ArrayList<>()).add(data);
            }
        }
    }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (this) {
            if (closed) throw new ClassNotFoundException("Plugin loader is closed: " + name);
            Class<?> result = findLoadedClass(name);
            if (result == null) {
                if (name.startsWith(SPI) || name.startsWith(CAMEL)) result = getParent().loadClass(name);
                else {
                    try { result = ClassLoader.getPlatformClassLoader().loadClass(name); }
                    catch (ClassNotFoundException notPlatform) { result = findClass(name); }
                }
            }
            if (resolve) resolveClass(result);
            return result;
        }
    }

    @Override protected synchronized Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] data = classes.get(name);
        if (data == null || closed) throw new ClassNotFoundException(name);
        return defineClass(name, data, 0, data.length);
    }

    @Override public synchronized URL getResource(String name) {
        if (closed) return null;
        if (name.startsWith("org/apache/camel/") || name.startsWith("com/example/governance/workflow/plugin/spi/"))
            return getParent().getResource(name);
        URL platform = ClassLoader.getPlatformClassLoader().getResource(name);
        if (platform != null) return platform;
        List<byte[]> values = resources.get(name);
        return values == null || values.isEmpty() ? null : resource(values.get(0));
    }

    @Override public synchronized Enumeration<URL> getResources(String name) throws IOException {
        if (closed) return Collections.emptyEnumeration();
        if (name.startsWith("org/apache/camel/") || name.startsWith("com/example/governance/workflow/plugin/spi/"))
            return getParent().getResources(name);
        List<URL> result = new ArrayList<>();
        ClassLoader.getPlatformClassLoader().getResources(name).asIterator().forEachRemaining(result::add);
        for (byte[] bytes : resources.getOrDefault(name, List.of())) result.add(resource(bytes));
        return Collections.enumeration(result);
    }

    private static URL resource(byte[] bytes) {
        try {
            return new URL(null, "plugin-memory:/" + RESOURCE_IDS.incrementAndGet(), new URLStreamHandler() {
                @Override protected URLConnection openConnection(URL url) {
                    return new URLConnection(url) {
                        @Override public void connect() { connected = true; }
                        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
                    };
                }
            });
        } catch (java.net.MalformedURLException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Constructor and descriptor must be side-effect free; acquire resources only in start(). */
    public synchronized HostPlugin createPlugin() throws ReflectiveOperationException {
        if (closed) throw new IllegalStateException("Plugin loader is closed");
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        thread.setContextClassLoader(this);
        try {
            Class<? extends HostPlugin> type = loadClass(descriptor.entryClass()).asSubclass(HostPlugin.class);
            if (type.getClassLoader() != this) throw new IllegalArgumentException("Entry must belong to the plugin");
            HostPlugin plugin = type.getConstructor().newInstance();
            try {
                PluginDescriptor actual = Objects.requireNonNull(plugin.descriptor(), "plugin descriptor");
                if (!descriptor.id().equals(actual.id()) || !descriptor.version().equals(actual.version())
                    || !descriptor.hostApiVersion().equals(actual.hostApiVersion()) || !descriptor.camelVersion().equals(actual.camelVersion())
                    || !new HashSet<>(descriptor.components()).equals(new HashSet<>(actual.componentIds())))
                    throw new IllegalArgumentException("Plugin descriptor does not match manifest");
                return plugin;
            } catch (RuntimeException | Error ex) {
                try { plugin.close(); } catch (Exception close) { ex.addSuppressed(close); }
                throw ex;
            }
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /** Releases stored class/resource bytes. Existing objects, threads and URLs must be released by the host. */
    @Override public synchronized void close() { closed = true; classes.clear(); resources.clear(); }
}
