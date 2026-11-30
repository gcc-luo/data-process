package com.example.governance.workflow.plugin;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import com.example.governance.workflow.plugin.spi.HostPlugin;
import org.apache.camel.CamelContext;

/**
 * Checks compatibility against this host's exact API and Camel versions.
 * Versions are case-sensitive literal identifiers; ranges and wildcards are not interpreted.
 * Entry presence is not proof of valid bytecode, SPI conformance, or successful loading.
 */
public final class PluginCompatibility {
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}");
    private final String hostApiVersion;
    private final String camelVersion;
    private final PluginPackageValidator validator;

    public static final class VerifiedPackage {
        private final PluginPackageValidator.ValidatedPackage metadata;
        private final byte[] snapshot;
        private VerifiedPackage(PluginPackageValidator.ValidatedPackage metadata, byte[] snapshot) {
            this.metadata = metadata;
            this.snapshot = snapshot;
        }
        public PluginPackageValidator.ValidatedPackage metadata() { return metadata; }
        public byte[] bytes() { return snapshot.clone(); }
    }

    public PluginCompatibility(String camelVersion, PluginPackageValidator validator) {
        this.hostApiVersion = HostPlugin.API_VERSION;
        this.camelVersion = validHostVersion(camelVersion, "Camel version");
        this.validator = Objects.requireNonNull(validator, "validator");
    }

    /** Use the version reported by the actual runtime context, rather than a duplicated constant. */
    public static PluginCompatibility forContext(CamelContext context, PluginPackageValidator validator) {
        return new PluginCompatibility(Objects.requireNonNull(context, "context").getVersion(), validator);
    }

    /** The caller must use the returned verified bytes for any subsequent loading. */
    public VerifiedPackage verify(byte[] archive) throws IOException {
        Objects.requireNonNull(archive, "archive");
        if (archive.length > validator.maxPackageBytes()) throw new IOException("Package exceeds size limit");
        byte[] snapshot = archive.clone();
        var validated = validator.validate(snapshot);
        var descriptor = validated.descriptor();
        if (!hostApiVersion.equals(descriptor.hostApiVersion())) throw new IOException("Incompatible host API version");
        if (!camelVersion.equals(descriptor.camelVersion())) throw new IOException("Incompatible Camel version");
        String classPath = descriptor.entryClass().replace('.', '/') + ".class";
        if (!containsEntry(snapshot, classPath)) throw new IOException("Entry class is absent from plugin.jar: " + descriptor.entryClass());
        return new VerifiedPackage(validated, snapshot);
    }

    private static String validHostVersion(String value, String label) {
        if (value == null || !VERSION.matcher(value).matches()) throw new IllegalArgumentException("Invalid " + label);
        return value;
    }

    private static boolean containsEntry(byte[] snapshot, String classPath) throws IOException {
        try (var archive = new ZipInputStream(new ByteArrayInputStream(snapshot))) {
            ZipEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if ("plugin.jar".equals(entry.getName())) {
                    // Structural validation has already bounded and verified the nested JAR.
                    byte[] jar = archive.readAllBytes();
                    try (var input = new ZipInputStream(new ByteArrayInputStream(jar))) {
                        ZipEntry jarEntry;
                        while ((jarEntry = input.getNextEntry()) != null) {
                            if (!jarEntry.isDirectory() && classPath.equals(jarEntry.getName())) return true;
                        }
                    }
                    return false;
                }
            }
        }
        return false;
    }
}
