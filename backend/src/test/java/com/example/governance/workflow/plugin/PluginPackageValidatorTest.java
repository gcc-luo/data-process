package com.example.governance.workflow.plugin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class PluginPackageValidatorTest {
    @TempDir Path temp;
    private static final String MANIFEST = """
        {"id":"demo-plugin","version":"1.0.0","hostApiVersion":"1","camelVersion":"4.18.5",
         "entryClass":"demo.plugin.Entry","components":["source.demo","sink.demo"]}
        """;

    @Test void validatesStructureAndComputesStableDigest() throws Exception {
        var file = archive(Map.of("manifest.json", MANIFEST, "plugin.jar", "jar-content", "lib/dependency.jar", "dependency"));
        var result = new PluginPackageValidator().validate(file);
        assertEquals("demo-plugin", result.descriptor().id());
        assertEquals(2, result.descriptor().components().size());
        assertEquals(64, result.sha256().length());
        assertEquals(result.sha256(), new PluginPackageValidator().validate(file).sha256());
    }

    @Test void rejectsTraversalAbsolutePathsAndUnexpectedFiles() throws Exception {
        for (String entry : new String[]{"../evil.jar", "/evil.jar", "lib/../evil.jar", "lib\\evil.jar", "notes.txt",
            "lib/CON.jar", "lib/con.extra.jar", "lib/AUX.jar", "lib/com1.jar", "lib/LPT9.jar", "lib/name.jar.", "lib/name.jar "}) {
            var content = new LinkedHashMap<String, String>();
            content.put("manifest.json", MANIFEST); content.put("plugin.jar", "jar"); content.put(entry, "bad");
            assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archive(content)), entry);
        }
    }

    @Test void rejectsNamesThatCollideUnderWindowsCaseFolding() throws Exception {
        var content = new LinkedHashMap<String, String>();
        content.put("manifest.json", MANIFEST); content.put("plugin.jar", "main");
        content.put("lib/driver.jar", "first"); content.put("lib/DRIVER.jar", "second");
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archive(content)));
    }

    @Test void rejectsMissingFilesAndInvalidManifest() throws Exception {
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archive(Map.of("manifest.json", MANIFEST))));
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archive(Map.of("manifest.json", MANIFEST.replace("source.demo", "../unsafe"), "plugin.jar", "jar"))));
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archive(Map.of("manifest.json", MANIFEST.replace("sink.demo", "source.demo"), "plugin.jar", "jar"))));
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archive(Map.of("manifest.json", MANIFEST.replace("\"id\":", "\"id\":\"a\",\"id\":"), "plugin.jar", "jar"))));
    }

    @Test void enforcesCompressedAndExpandedLimits() throws Exception {
        var file = archive(Map.of("manifest.json", MANIFEST, "plugin.jar", "x".repeat(1000)));
        assertThrows(IOException.class, () -> new PluginPackageValidator(new PluginPackageValidator.Limits(10, 10000, 10000, 10)).validate(file));
        assertThrows(IOException.class, () -> new PluginPackageValidator(new PluginPackageValidator.Limits(10000, 300, 1000, 10)).validate(file));
        assertThrows(IOException.class, () -> new PluginPackageValidator(new PluginPackageValidator.Limits(10000, 10000, 10, 10)).validate(file));
    }

    @Test void rejectsInvalidJarsSharedClassesAndOversizedNestedContent() throws Exception {
        var manifest = MANIFEST.getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archiveBytes(Map.of("manifest.json", manifest, "plugin.jar", "not a jar".getBytes(StandardCharsets.UTF_8)))));
        for (String forbidden : new String[]{"org/apache/camel/Evil.class", "META-INF/versions/17/org/apache/camel/Evil.class", "com/example/governance/workflow/plugin/spi/Fake.class", "../escape", "dir//file", "dir/\u0001file", "dir/\u007ffile"}) {
            assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archiveBytes(Map.of("manifest.json", manifest, "plugin.jar", jar(Map.of(forbidden, "x"))))), forbidden);
        }
        byte[] bomb = jar(Map.of("resource.txt", "x".repeat(10000)));
        var zip = archiveBytes(Map.of("manifest.json", manifest, "plugin.jar", bomb));
        assertThrows(IOException.class, () -> new PluginPackageValidator(new PluginPackageValidator.Limits(100000, 2000, 10000, 20)).validate(zip));
        byte[] duplicate = jar(Map.of("sameA.txt", "one", "sameB.txt", "two"));
        for (int i = 0; i + 9 <= duplicate.length; i++) {
            if (new String(duplicate, i, 9, StandardCharsets.US_ASCII).equals("sameB.txt")) duplicate[i + 4] = 'A';
        }
        assertThrows(IOException.class, () -> new PluginPackageValidator().validate(archiveBytes(Map.of("manifest.json", manifest, "plugin.jar", duplicate))));
    }

    private Path archive(Map<String, String> files) throws IOException {
        var bytes = new LinkedHashMap<String, byte[]>();
        for (var entry : files.entrySet()) bytes.put(entry.getKey(), entry.getKey().endsWith(".jar") ? jar(Map.of("resource.txt", entry.getValue())) : entry.getValue().getBytes(StandardCharsets.UTF_8));
        return archiveBytes(bytes);
    }

    private Path archiveBytes(Map<String, byte[]> files) throws IOException {
        Path file = Files.createTempFile(temp, "plugin-", ".zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue()); zip.closeEntry();
            }
        }
        return file;
    }

    private static byte[] jar(Map<String, String> entries) throws IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
