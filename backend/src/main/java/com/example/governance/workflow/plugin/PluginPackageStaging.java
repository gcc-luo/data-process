package com.example.governance.workflow.plugin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.UUID;

/** Stages packages in an administrator-controlled directory; no archive entries are extracted. */
public final class PluginPackageStaging {
    private final Path directory;
    private final long maxBytes;
    private final PluginPackageValidator validator;

    public PluginPackageStaging(Path directory, PluginPackageValidator.Limits limits) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(limits, "limits");
        if (limits.packageBytes() > Integer.MAX_VALUE) throw new IllegalArgumentException("Package limit exceeds snapshot capacity");
        Files.createDirectories(directory);
        this.directory = directory.toRealPath();
        if (!Files.isDirectory(this.directory)) throw new IOException("Staging path is not a directory");
        this.maxBytes = limits.packageBytes();
        this.validator = new PluginPackageValidator(limits);
    }

    /** Caller retains ownership of the stream. A successful result points at a fully written package. */
    public StagedPackage stage(InputStream input) throws IOException {
        Objects.requireNonNull(input, "input");
        byte[] bytes = readSnapshot(input, maxBytes);
        var validated = validator.validate(bytes);
        Path temp = Files.createTempFile(directory, ".plugin-", ".tmp");
        Path destination = directory.resolve(UUID.randomUUID() + ".zip");
        boolean installed = false;
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE);
            installed = true;
            StagedPackage result = new StagedPackage(destination, validated, validator, maxBytes);
            result.readVerified();
            return result;
        } catch (IOException | RuntimeException ex) {
            if (installed) try { Files.deleteIfExists(destination); } catch (IOException cleanup) { ex.addSuppressed(cleanup); }
            throw ex;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static final class StagedPackage {
        private final Path path;
        private final PluginPackageValidator.ValidatedPackage validated;
        private final PluginPackageValidator validator;
        private final long maxBytes;

        private StagedPackage(Path path, PluginPackageValidator.ValidatedPackage validated,
                              PluginPackageValidator validator, long maxBytes) {
            this.path = path; this.validated = validated; this.validator = validator; this.maxBytes = maxBytes;
        }
        public Path path() { return path; }
        public PluginPackageValidator.ValidatedPackage validated() { return validated; }

        /** Returns the verified snapshot itself, avoiding a later open of a changed path. */
        public byte[] readVerified() throws IOException {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Staged package is missing or invalid");
            byte[] snapshot;
            try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                snapshot = readSnapshot(in, maxBytes);
            }
            var checked = validator.validate(snapshot);
            if (!checked.sha256().equals(validated.sha256())) throw new IOException("Staged package digest changed");
            return snapshot;
        }
    }

    private static byte[] readSnapshot(InputStream input, long max) throws IOException {
        var out = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; long count = 0; int n;
        while ((n = input.read(buffer)) != -1) {
            count += n;
            if (count > max) throw new IOException("Package exceeds size limit");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
