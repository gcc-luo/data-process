package com.example.governance.agent.file;

import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Service;

/** Validates uploaded chat images by magic bytes and inspects their dimensions. */
@Service
public class ImageInspectionService {

    public static final long MAX_IMAGE_SIZE_BYTES = 10L * 1024 * 1024;
    public static final Set<String> SUPPORTED_IMAGE_EXTENSIONS = Set.of("png", "jpg", "jpeg", "webp");

    private static final int HEADER_SIZE = 32;

    public record ImageMeta(
            String kind,
            String format,
            String contentType,
            Integer width,
            Integer height
    ) {}

    public boolean supportsExtension(String ext) {
        return ext != null && SUPPORTED_IMAGE_EXTENSIONS.contains(ext.toLowerCase(Locale.ROOT));
    }

    public ImageMeta inspect(Path file, String ext) throws IOException {
        String normalizedExt = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        byte[] header = readHeader(file);
        String format = detectFormat(header);
        if (format == null) {
            throw new IllegalArgumentException("图片文件内容无效，仅支持 PNG、JPG、WEBP 图片");
        }
        boolean extMatches = switch (format) {
            case "png" -> "png".equals(normalizedExt);
            case "jpeg" -> "jpg".equals(normalizedExt) || "jpeg".equals(normalizedExt);
            case "webp" -> "webp".equals(normalizedExt);
            default -> false;
        };
        if (!extMatches) {
            throw new IllegalArgumentException("图片文件内容与扩展名不匹配");
        }
        int[] dimensions = switch (format) {
            case "webp" -> readWebpDimensions(header);
            default -> readImageIoDimensions(file);
        };
        if (dimensions == null) {
            if ("webp".equals(format)) {
                // Dimensions unavailable in the first bytes: still accept the valid WebP header.
                return new ImageMeta("image", format, "image/webp", null, null);
            }
            throw new IllegalArgumentException("无法解析图片文件，请确认图片完整有效");
        }
        return new ImageMeta("image", format, "image/" + format, dimensions[0], dimensions[1]);
    }

    public static boolean isImageAttachment(AgentAttachment attachment) {
        if (attachment == null) {
            return false;
        }
        String contentType = attachment.contentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            return true;
        }
        String meta = attachment.parsedMetaJson();
        if (meta != null && meta.contains("\"kind\"") && meta.contains("\"image\"")) {
            return true;
        }
        return isImageFileName(attachment.fileName());
    }

    public static boolean isImageFileName(String fileName) {
        if (fileName == null) {
            return false;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return false;
        }
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return SUPPORTED_IMAGE_EXTENSIONS.contains(ext);
    }

    public static String contentTypeForFormat(String format) {
        if (format == null) {
            return "application/octet-stream";
        }
        return "image/" + format.toLowerCase(Locale.ROOT);
    }

    static String detectFormat(byte[] header) {
        if (header == null) {
            return null;
        }
        if (header.length >= 8
                && (header[0] & 0xFF) == 0x89 && header[1] == 0x50
                && header[2] == 0x4E && header[3] == 0x47
                && header[4] == 0x0D && header[5] == 0x0A
                && header[6] == 0x1A && header[7] == 0x0A) {
            return "png";
        }
        if (header.length >= 3
                && (header[0] & 0xFF) == 0xFF
                && (header[1] & 0xFF) == 0xD8
                && (header[2] & 0xFF) == 0xFF) {
            return "jpeg";
        }
        if (header.length >= 12
                && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') {
            return "webp";
        }
        return null;
    }

    private static byte[] readHeader(Path file) throws IOException {
        byte[] buffer = new byte[HEADER_SIZE];
        try (InputStream in = Files.newInputStream(file)) {
            int read = 0;
            while (read < buffer.length) {
                int n = in.read(buffer, read, buffer.length - read);
                if (n == -1) {
                    break;
                }
                read += n;
            }
            if (read == buffer.length) {
                return buffer;
            }
            byte[] shorter = new byte[read];
            System.arraycopy(buffer, 0, shorter, 0, read);
            return shorter;
        }
    }

    private static int[] readImageIoDimensions(Path file) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(file.toFile())) {
            if (input == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    return null;
                }
                return new int[]{width, height};
            } finally {
                reader.dispose();
            }
        }
    }

    /** Parses width/height from the first bytes of VP8 (lossy), VP8L (lossless) or VP8X (extended) WebP. */
    static int[] readWebpDimensions(byte[] header) {
        if (header == null || header.length < 30) {
            return null;
        }
        String chunk = new String(header, 12, 4, java.nio.charset.StandardCharsets.US_ASCII);
        if ("VP8 ".equals(chunk)) {
            if (header.length < 30 || (header[23] & 0xFF) != 0x9D || (header[24] & 0xFF) != 0x01
                    || (header[25] & 0xFF) != 0x2A) {
                return null;
            }
            int width = ((header[26] & 0xFF) | ((header[27] & 0xFF) << 8)) & 0x3FFF;
            int height = ((header[28] & 0xFF) | ((header[29] & 0xFF) << 8)) & 0x3FFF;
            return width > 0 && height > 0 ? new int[]{width, height} : null;
        }
        if ("VP8L".equals(chunk)) {
            if ((header[20] & 0xFF) != 0x2F) {
                return null;
            }
            long bits = (header[21] & 0xFFL)
                    | ((header[22] & 0xFFL) << 8)
                    | ((header[23] & 0xFFL) << 16)
                    | ((header[24] & 0xFFL) << 24);
            int width = (int) (bits & 0x3FFF) + 1;
            int height = (int) ((bits >> 14) & 0x3FFF) + 1;
            return new int[]{width, height};
        }
        if ("VP8X".equals(chunk)) {
            int width = ((header[24] & 0xFF)) | ((header[25] & 0xFF) << 8) | ((header[26] & 0xFF) << 16);
            int height = ((header[27] & 0xFF)) | ((header[28] & 0xFF) << 8) | ((header[29] & 0xFF) << 16);
            return new int[]{width + 1, height + 1};
        }
        return null;
    }
}
