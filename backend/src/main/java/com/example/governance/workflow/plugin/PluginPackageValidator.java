package com.example.governance.workflow.plugin;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Validates archive structure only, without determining version compatibility or whether code can be loaded. */
public final class PluginPackageValidator {
    public record Limits(long packageBytes, long expandedBytes, long manifestBytes, int entries) {
        public Limits {
            if (packageBytes < 1 || expandedBytes < 1 || manifestBytes < 1 || entries < 1)
                throw new IllegalArgumentException("Package limits must be positive");
        }
        public static Limits defaults() { return new Limits(32L << 20, 128L << 20, 64L << 10, 256); }
    }
    public record Descriptor(String id, String version, String hostApiVersion, String camelVersion,
                             String entryClass, List<String> components) {}
    public record ValidatedPackage(Descriptor descriptor, String sha256, long packageBytes, long expandedBytes) {}

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern COMPONENT = Pattern.compile("[a-z][a-z0-9-]*(?:\\.[a-z][a-z0-9-]*)+");
    private static final Pattern CLASS = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}");
    private static final Pattern LIB = Pattern.compile("lib/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.jar");
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Limits limits;

    public PluginPackageValidator(Limits limits) { this.limits = java.util.Objects.requireNonNull(limits); }
    public PluginPackageValidator() { this(Limits.defaults()); }
    public long maxPackageBytes() { return limits.packageBytes(); }

    public ValidatedPackage validate(Path path) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            return validate(readBounded(input, limits.packageBytes()));
        }
    }

    /** Validates one immutable byte snapshot; callers must not mutate the input while this method runs. */
    public ValidatedPackage validate(byte[] archive) throws IOException {
        java.util.Objects.requireNonNull(archive, "archive");
        if (archive.length > limits.packageBytes()) throw invalid("Package exceeds size limit");
        byte[] bytes = archive.clone();
        if (bytes.length < 22 || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4)
            throw invalid("Invalid plugin archive");
        List<String> central = centralDirectoryNames(bytes);
        if (central == null) throw invalid("Invalid plugin central directory");
        byte[] digest;
        try { digest = MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
        Set<String> names = new HashSet<>();
        Set<String> windowsNames = new HashSet<>();
        List<String> local = new ArrayList<>();
        byte[] manifest = null;
        long expanded = 0;
        try (ZipInputStream zip = new ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                local.add(name);
                if (!names.add(name)) throw invalid("Duplicate archive entry: " + name);
                if (!windowsNames.add(name.toUpperCase(java.util.Locale.ROOT)) || !safeWindowsPackageName(name))
                    throw invalid("Windows-incompatible or conflicting archive entry: " + name);
                if (names.size() > limits.entries()) throw invalid("Too many archive entries");
                if (entry.isDirectory() && name.equals("lib/")) continue;
                if (entry.isDirectory() || !(name.equals("manifest.json") || name.equals("plugin.jar") || LIB.matcher(name).matches()))
                    throw invalid("Unsupported archive entry: " + name);
                long remaining = limits.expandedBytes() - expanded;
                if (name.equals("manifest.json")) {
                    manifest = readBounded(zip, Math.min(remaining, limits.manifestBytes()));
                    expanded += manifest.length;
                } else {
                    byte[] jar = readBounded(zip, Math.min(remaining, limits.packageBytes()));
                    expanded += jar.length;
                    expanded += validateJar(jar, limits.expandedBytes() - expanded);
                }
                zip.closeEntry();
            }
        }
        if (!local.equals(central)) throw invalid("Plugin directory does not match local entries");
        if (manifest == null || !names.contains("plugin.jar")) throw invalid("manifest.json and plugin.jar are required");
        return new ValidatedPackage(parseManifest(manifest), HexFormat.of().formatHex(digest), bytes.length, expanded);
    }

    private Descriptor parseManifest(byte[] data) throws IOException {
        JsonNode root = MAPPER.readTree(data);
        if (root == null || !root.isObject()) throw invalid("Manifest must be a JSON object");
        String id = field(root, "id", ID), version = field(root, "version", VERSION);
        String api = field(root, "hostApiVersion", VERSION), camel = field(root, "camelVersion", VERSION);
        String entry = field(root, "entryClass", CLASS);
        JsonNode items = root.get("components");
        if (items == null || !items.isArray() || items.isEmpty() || items.size() > 256) throw invalid("Invalid components");
        List<String> components = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : items) {
            if (!item.isTextual() || !COMPONENT.matcher(item.textValue()).matches() || !seen.add(item.textValue()))
                throw invalid("Invalid or duplicate component ID");
            components.add(item.textValue());
        }
        return new Descriptor(id, version, api, camel, entry, List.copyOf(components));
    }

    private static String field(JsonNode root, String name, Pattern pattern) throws IOException {
        JsonNode node = root.get(name);
        if (node == null || !node.isTextual() || !pattern.matcher(node.textValue()).matches()) throw invalid("Invalid manifest field: " + name);
        return node.textValue();
    }

    private static byte[] readBounded(InputStream in, long limit) throws IOException {
        if (limit < 0 || limit > Integer.MAX_VALUE) throw invalid("Invalid manifest limit");
        var out = new java.io.ByteArrayOutputStream(); byte[] buffer = new byte[8192]; long count = 0; int n;
        while ((n = in.read(buffer)) != -1) { count += n; if (count > limit) throw invalid("Manifest or archive exceeds size limit"); out.write(buffer, 0, n); }
        return out.toByteArray();
    }
    private long validateJar(byte[] bytes, long remaining) throws IOException {
        // Require both local header and end-of-central-directory record, not arbitrary non-empty bytes.
        if (bytes.length < 22 || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4)
            throw invalid("Invalid JAR archive");
        List<String> central = centralDirectoryNames(bytes);
        if (central == null) throw invalid("Invalid JAR central directory");
        Set<String> names = new HashSet<>();
        List<String> localNames = new ArrayList<>();
        long expanded = 0;
        try (var input = new ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                String name = entry.getName();
                localNames.add(name);
                if (!safeJarName(name, entry.isDirectory()) || !names.add(name)) throw invalid("Invalid or duplicate JAR entry: " + name);
                if (names.size() > limits.entries()) throw invalid("Too many JAR entries");
                String className = name.replaceFirst("^META-INF/versions/[0-9]+/", "");
                if (className.endsWith(".class") && (className.startsWith("org/apache/camel/")
                    || className.startsWith("com/example/governance/workflow/plugin/spi/")))
                    throw invalid("JAR bundles a shared API class: " + name);
                expanded += drain(input, remaining - expanded);
                input.closeEntry();
            }
        }
        if (names.isEmpty() || !localNames.equals(central)) throw invalid("JAR directory does not match local entries");
        return expanded;
    }
    private static boolean safeJarName(String name, boolean directory) {
        if (name.isEmpty() || name.length() > 2048 || name.startsWith("/") || name.contains("\\") || name.contains(":")) return false;
        for (int i = 0; i < name.length(); i++) if (Character.isISOControl(name.charAt(i))) return false;
        String[] parts = name.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.equals(".") || part.equals("..") || (part.isEmpty() && !(directory && i == parts.length - 1))) return false;
        }
        return true;
    }
    private static boolean safeWindowsPackageName(String name) {
        String[] parts = name.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                if (i == parts.length - 1 && name.endsWith("/")) continue;
                return false;
            }
            if (part.endsWith(".") || part.endsWith(" ")) return false;
            String base = part.split("\\.", 2)[0].toUpperCase(java.util.Locale.ROOT);
            if (base.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) return false;
        }
        return true;
    }
    private static List<String> centralDirectoryNames(byte[] bytes) {
        int lower = Math.max(0, bytes.length - 65557);
        for (int i = bytes.length - 22; i >= lower; i--) {
            if (bytes[i] == 'P' && bytes[i + 1] == 'K' && bytes[i + 2] == 5 && bytes[i + 3] == 6) {
                int commentLength = u16(bytes, i + 20), count = u16(bytes, i + 10);
                long size = u32(bytes, i + 12), offset = u32(bytes, i + 16);
                if (i + 22 + commentLength != bytes.length || u16(bytes, i + 4) != 0 || u16(bytes, i + 6) != 0
                    || count != u16(bytes, i + 8) || count == 0 || offset + size != i) return null;
                long pos = offset;
                List<String> names = new ArrayList<>();
                for (int entry = 0; entry < count; entry++) {
                    if (pos + 46 > i) return null;
                    int p = (int) pos;
                    if (bytes[p] != 'P' || bytes[p + 1] != 'K' || bytes[p + 2] != 1 || bytes[p + 3] != 2) return null;
                    int length = u16(bytes, p + 28);
                    long localOffset = u32(bytes, p + 42);
                    pos += 46L + length + u16(bytes, p + 30) + u16(bytes, p + 32);
                    if (pos > i) return null;
                    if (localOffset + 30 > offset) return null;
                    int local = (int) localOffset;
                    if (bytes[local] != 'P' || bytes[local + 1] != 'K' || bytes[local + 2] != 3 || bytes[local + 3] != 4
                        || u16(bytes, local + 26) != length || u16(bytes, local + 6) != u16(bytes, p + 8)
                        || u16(bytes, local + 8) != u16(bytes, p + 10) || localOffset + 30L + length > offset) return null;
                    for (int n = 0; n < length; n++) if (bytes[local + 30 + n] != bytes[p + 46 + n]) return null;
                    names.add(new String(bytes, p + 46, length, java.nio.charset.StandardCharsets.UTF_8));
                }
                return pos == i ? names : null;
            }
        }
        return null;
    }
    private static int u16(byte[] bytes, int p) { return (bytes[p] & 255) | ((bytes[p + 1] & 255) << 8); }
    private static long u32(byte[] bytes, int p) { return (u16(bytes, p) | ((long) u16(bytes, p + 2) << 16)); }
    private static long drain(InputStream in, long limit) throws IOException {
        byte[] buffer = new byte[8192]; long count = 0; int n;
        while ((n = in.read(buffer)) != -1) { count += n; if (count > limit) throw invalid("Archive exceeds expanded size limit"); }
        return count;
    }
    private static IOException invalid(String message) { return new IOException(message); }
}
