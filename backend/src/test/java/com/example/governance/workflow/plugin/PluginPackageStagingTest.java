package com.example.governance.workflow.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class PluginPackageStagingTest {
    @TempDir Path temp;

    @Test void stagesVerifiedSnapshotAndDetectsSubsequentChanges() throws Exception {
        var staging = new PluginPackageStaging(temp.resolve("packages"), PluginPackageValidator.Limits.defaults());
        byte[] source = validPackage();
        var staged = staging.stage(new ByteArrayInputStream(source));
        assertEquals(temp.resolve("packages").toRealPath(), staged.path().getParent());
        assertArrayEquals(source, staged.readVerified());
        assertEquals(64, staged.validated().sha256().length());
        byte[] returned = staged.readVerified(); returned[0] = 0;
        assertArrayEquals(source, staged.readVerified());
        Files.write(staged.path(), new byte[]{1, 2, 3});
        assertThrows(IOException.class, staged::readVerified);
    }

    @Test void invalidOrOversizedInputLeavesNoStagedFiles() throws Exception {
        Path directory = temp.resolve("packages");
        var staging = new PluginPackageStaging(directory, new PluginPackageValidator.Limits(1000, 10000, 1000, 30));
        assertThrows(IOException.class, () -> staging.stage(new ByteArrayInputStream(new byte[1001])));
        assertThrows(IOException.class, () -> staging.stage(new ByteArrayInputStream(new byte[]{1, 2, 3})));
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }

    @Test void inputFailureLeavesNoPartialFile() throws Exception {
        Path directory = temp.resolve("packages");
        var staging = new PluginPackageStaging(directory, PluginPackageValidator.Limits.defaults());
        InputStream broken = new InputStream() { @Override public int read() throws IOException { throw new IOException("interrupted"); } };
        assertThrows(IOException.class, () -> staging.stage(broken));
        try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
    }

    private static byte[] validPackage() throws IOException {
        var jar = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(jar)) { zip.putNextEntry(new ZipEntry("resource.txt")); zip.write(42); zip.closeEntry(); }
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write("""
                {"id":"demo","version":"1","hostApiVersion":"1","camelVersion":"4.18.5",
                 "entryClass":"demo.Entry","components":["source.demo"]}
                """.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry(); zip.putNextEntry(new ZipEntry("plugin.jar")); zip.write(jar.toByteArray()); zip.closeEntry();
        }
        return bytes.toByteArray();
    }
}
