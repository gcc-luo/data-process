package com.example.governance.workflow.plugin;

import org.junit.jupiter.api.Test;
import com.example.governance.workflow.plugin.spi.HostPlugin;
import org.apache.camel.impl.DefaultCamelContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class PluginCompatibilityTest {
    private final PluginCompatibility compatibility = new PluginCompatibility("4.18.5", new PluginPackageValidator());

    @Test void acceptsOnlyIdenticalVersionsAndRetainsVerifiedSnapshot() throws Exception {
        byte[] input = archive(HostPlugin.API_VERSION, "4.18.5", "demo/Entry.class", false);
        byte[] original = input.clone();
        var verified = compatibility.verify(input);
        assertEquals("demo.Entry", verified.metadata().descriptor().entryClass());
        Arrays.fill(input, (byte) 0);
        byte[] first = verified.bytes();
        assertArrayEquals(original, first);
        first[0] = 0;
        assertArrayEquals(original, verified.bytes());
    }

    @Test void rejectsDifferentOrRangeVersions() throws Exception {
        assertThrows(IOException.class, () -> compatibility.verify(archive(HostPlugin.API_VERSION + ".0", "4.18.5", "demo/Entry.class", false)));
        assertThrows(IOException.class, () -> compatibility.verify(archive(HostPlugin.API_VERSION, "4.18.6", "demo/Entry.class", false)));
        assertThrows(IOException.class, () -> compatibility.verify(archive("1.*", "4.18.5", "demo/Entry.class", false)));
        assertThrows(IllegalArgumentException.class, () -> new PluginCompatibility("[4,5)", new PluginPackageValidator()));
    }

    @Test void entryMustExistAtRootOfMainJar() throws Exception {
        assertThrows(IOException.class, () -> compatibility.verify(archive(HostPlugin.API_VERSION, "4.18.5", "other/Entry.class", false)));
        assertThrows(IOException.class, () -> compatibility.verify(archive(HostPlugin.API_VERSION, "4.18.5", "META-INF/versions/17/demo/Entry.class", false)));
        assertThrows(IOException.class, () -> compatibility.verify(archive(HostPlugin.API_VERSION, "4.18.5", "demo/Entry.class", true)));
    }

    @Test void contextVersionComesFromRunningCamelApi() throws Exception {
        try (var context = new DefaultCamelContext()) {
            var fromContext = PluginCompatibility.forContext(context, new PluginPackageValidator());
            assertNotNull(fromContext.verify(archive(HostPlugin.API_VERSION, context.getVersion(), "demo/Entry.class", false)));
        }
    }

    private static byte[] archive(String api, String camel, String classPath, boolean classInLibrary) throws IOException {
        var main = jar(classInLibrary ? "other/Other.class" : classPath);
        var library = jar(classPath);
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(("{\"id\":\"demo\",\"version\":\"1\",\"hostApiVersion\":\"" + api
                + "\",\"camelVersion\":\"" + camel + "\",\"entryClass\":\"demo.Entry\",\"components\":[\"source.demo\"]}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("plugin.jar")); zip.write(main); zip.closeEntry();
            if (classInLibrary) { zip.putNextEntry(new ZipEntry("lib/other.jar")); zip.write(library); zip.closeEntry(); }
        }
        return bytes.toByteArray();
    }

    private static byte[] jar(String path) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) { zip.putNextEntry(new ZipEntry(path)); zip.write(42); zip.closeEntry(); }
        return bytes.toByteArray();
    }
}
