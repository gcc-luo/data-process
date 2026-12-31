package com.example.governance.agent.file;

import com.example.governance.agent.file.ExcelInspectionService.ExcelInspection;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentSessionModels.AgentAttachment;
import com.example.governance.security.AccountPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** User-isolated attachment upload and scheduled cleanup endpoints for the AI Agent Copilot. */
@RestController
@RequestMapping("/api/agent/attachments")
public class AgentAttachmentController {

    private static final Logger log = LoggerFactory.getLogger(AgentAttachmentController.class);
    private static final Duration DEFAULT_TTL = Duration.ofHours(24);
    private static final int CLEANUP_BATCH_SIZE = 500;
    private static final int MAX_CLEANUP_BATCHES = 10;
    private static final int COPY_BUFFER_SIZE = 8192;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x1F\\x7F]");

    private final AgentAttachmentStore attachmentStore;
    private final ExcelInspectionService inspectionService;
    private final ObjectMapper objectMapper;
    private final Path uploadBaseDir;

    public AgentAttachmentController(
            AgentAttachmentStore attachmentStore,
            ExcelInspectionService inspectionService,
            ObjectMapper objectMapper,
            @Value("${governance.agent.upload-dir:./data/agent-uploads}") String uploadDir) {
        this.attachmentStore = attachmentStore;
        this.inspectionService = inspectionService;
        this.objectMapper = objectMapper;
        this.uploadBaseDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "sessionId", required = false) Long sessionId,
            Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AccountPrincipal principal)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "未登录"));
        }
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "上传文件不能为空"));
        }
        String originalName = sanitizeBaseName(file.getOriginalFilename());
        if (originalName.isBlank() || isBareExtension(originalName)) {
            return ResponseEntity.badRequest().body(Map.of("error", "文件名不能为空或仅包含扩展名"));
        }
        String ext = ExcelInspectionService.extractExtension(originalName);
        if (!ExcelInspectionService.SUPPORTED_EXTENSIONS.contains(ext)) {
            return ResponseEntity.badRequest().body(Map.of("error", "仅支持上传 .xlsx、.xls、.csv 文件"));
        }
        if (file.getSize() > ExcelInspectionService.MAX_FILE_SIZE_BYTES) {
            return ResponseEntity.badRequest().body(Map.of("error", "文件大小不能超过 20MB"));
        }

        long userId = principal.id();
        String relativePath = userId + "/" + UUID.randomUUID() + "." + ext;
        Path savedPath = null;
        try {
            savedPath = inspectionService.resolveSafePath(uploadBaseDir, relativePath);
            Files.createDirectories(savedPath.getParent());
            long writtenBytes = copyWithLimit(file, savedPath, ExcelInspectionService.MAX_FILE_SIZE_BYTES);

            ExcelInspection inspection = inspectionService.inspect(savedPath);
            String parsedMetaJson = objectMapper.writeValueAsString(inspection);
            Instant expiresAt = Instant.now().plus(DEFAULT_TTL);

            AgentAttachment created = attachmentStore.create(
                    sessionId,
                    userId,
                    originalName,
                    file.getContentType(),
                    writtenBytes,
                    relativePath,
                    parsedMetaJson,
                    expiresAt);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", created.id());
            body.put("fileName", created.fileName());
            body.put("fileSize", created.fileSize());
            body.put("contentType", created.contentType());
            body.put("parsedMeta", inspection);
            body.put("expiresAt", created.expiresAt().toString());
            return ResponseEntity.status(HttpStatus.CREATED).body(body);
        } catch (IllegalArgumentException | SecurityException ex) {
            deleteQuietly(savedPath, ex);
            return ResponseEntity.badRequest().body(Map.of(
                    "error", Objects.requireNonNullElse(ex.getMessage(), "请求参数非法")));
        } catch (IOException ex) {
            deleteQuietly(savedPath, ex);
            return ResponseEntity.badRequest().body(Map.of("error", "附件保存或解析失败"));
        } catch (RuntimeException ex) {
            deleteQuietly(savedPath, ex);
            throw ex;
        }
    }

    /** Periodically removes expired attachment files from disk and deletes their metadata rows. */
    @Scheduled(fixedRate = 3600_000)
    public void cleanupExpiredAttachments() {
        for (int batch = 0; batch < MAX_CLEANUP_BATCHES; batch++) {
            List<AgentAttachment> expired = attachmentStore.listExpired(Instant.now(), CLEANUP_BATCH_SIZE);
            if (expired.isEmpty()) {
                return;
            }
            List<Long> idsToDelete = new ArrayList<>(expired.size());
            for (AgentAttachment attachment : expired) {
                try {
                    Path target = inspectionService.resolveSafePath(uploadBaseDir, attachment.storagePath());
                    Files.deleteIfExists(target);
                    idsToDelete.add(attachment.id());
                } catch (Exception ex) {
                    log.warn("清理过期附件文件失败，保留数据库记录等待重试: id={}, path={}, reason={}",
                            attachment.id(), attachment.storagePath(), ex.getMessage());
                }
            }
            if (idsToDelete.isEmpty()) {
                return;
            }
            int deleted = attachmentStore.deleteByIds(idsToDelete);
            log.info("已清理过期 Agent 附件记录 {} 条 (batch={})", deleted, batch + 1);
            if (expired.size() < CLEANUP_BATCH_SIZE || deleted == 0) {
                return;
            }
        }
    }

    private static long copyWithLimit(MultipartFile file, Path target, long maxBytes) throws IOException {
        long total = 0L;
        byte[] buffer = new byte[COPY_BUFFER_SIZE];
        try (InputStream in = file.getInputStream(); OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IllegalArgumentException("文件大小不能超过 20MB");
                }
                out.write(buffer, 0, read);
            }
        }
        return total;
    }

    static String sanitizeBaseName(String originalFilename) {
        if (originalFilename == null) {
            return "";
        }
        String normalized = originalFilename.replace('\\', '/').trim();
        int slash = normalized.lastIndexOf('/');
        String base = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        return CONTROL_CHARS.matcher(base).replaceAll("").trim();
    }

    static boolean isBareExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot == 0;
    }

    private static void deleteQuietly(Path path, Exception rootCause) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException cleanupEx) {
            rootCause.addSuppressed(cleanupEx);
        }
    }
}
