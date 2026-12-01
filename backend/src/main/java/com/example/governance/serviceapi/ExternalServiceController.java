package com.example.governance.serviceapi;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/** Stateless external data service gateway for GET/POST requests under /api/data-service/**. */
@RestController
public class ExternalServiceController {
    private static final String PREFIX = "/api/data-service/";
    private static final ObjectMapper STRICT_JSON = new ObjectMapper(
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    public record PageMeta(int number, int size, Long total) {}
    public record SuccessBody(List<Map<String, Object>> data, PageMeta page, String requestId) {}
    public record ErrorBody(String code, String message, String requestId) {}

    private final SpaceAccess access;
    private final ServiceDefinitionStore definitions;
    private final ServiceQueryExecutor executor;
    private final SpaceStore spaces;

    public ExternalServiceController(
            SpaceAccess access,
            ServiceDefinitionStore definitions,
            ServiceQueryExecutor executor,
            SpaceStore spaces) {
        this.access = access;
        this.definitions = definitions;
        this.executor = executor;
        this.spaces = spaces;
    }

    @RequestMapping(value = "/api/data-service/**", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<?> invoke(HttpServletRequest request) {
        String requestId = UUID.randomUUID().toString();
        String method = request.getMethod();
        String path = extractRelativePath(request);
        String header = request.getHeader("Authorization");

        SpaceAccess.Admission admission;
        try {
            if (header == null || !header.startsWith("Bearer ")) {
                return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "缺少或无效的访问密钥", requestId);
            }
            if (path == null) {
                ServiceToken.digest(header.substring(7));
                return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "服务路径不存在", requestId);
            }
            admission = access.begin(header.substring(7), method, path, requestId, Instant.now());
        } catch (IllegalArgumentException invalidTokenOrPath) {
            if (header != null && header.startsWith("Bearer ")) {
                try {
                    ServiceToken.digest(header.substring(7));
                    return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "服务路径不存在", requestId);
                } catch (IllegalArgumentException ignored) {
                    return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "访问密钥无效", requestId);
                }
            }
            return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "访问密钥无效", requestId);
        } catch (SpaceAccess.Unauthenticated ex) {
            return error(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "访问密钥无效或已停用", requestId);
        } catch (SpaceAccess.Forbidden ex) {
            return error(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前空间无权访问该服务", requestId);
        } catch (SpaceAccess.NotFound ex) {
            return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "服务未发布或路径不存在", requestId);
        } catch (SpaceAccess.MethodNotAllowed ex) {
            return error(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "请求方法与服务定义不匹配", requestId);
        } catch (SpaceAccess.RateLimited ex) {
            return error(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "请求频率超出每分钟配额限制", requestId);
        }

        long startNs = System.nanoTime();
        boolean success = false;
        try {
            ServiceDefinition definition = definitions.version(admission.serviceId(), admission.version());
            Map<String, Object> raw = "GET".equals(method) ? readGetParams(request) : readPostJson(request);
            ServiceInput.Parsed parsed = ServiceInput.parse(definition.parameters(), raw, definition.maxPageSize());
            ServiceQueryExecutor.Result result = executor.execute(definition, parsed);
            success = true;
            return ResponseEntity.ok(new SuccessBody(
                    result.data(),
                    new PageMeta(result.page(), result.size(), result.total()),
                    requestId));
        } catch (IllegalArgumentException ex) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_PARAMETERS", "请求参数无效", requestId);
        } catch (SqlDialectSupport.SqlDialectUnverifiedException ex) {
            return error(HttpStatus.BAD_GATEWAY, "SQL_DIALECT_UNVERIFIED", "当前数据源 SQL 方言尚未验证", requestId);
        } catch (ServiceQueryExecutor.QueryTimeoutException ex) {
            return error(HttpStatus.GATEWAY_TIMEOUT, "QUERY_TIMEOUT", "服务查询超时", requestId);
        } catch (ServiceQueryExecutor.MetadataDriftException | ServiceQueryExecutor.QueryExecutionException ex) {
            return error(HttpStatus.BAD_GATEWAY, "QUERY_FAILED", "服务执行失败", requestId);
        } catch (RuntimeException ex) {
            return error(HttpStatus.BAD_GATEWAY, "QUERY_FAILED", "服务执行失败", requestId);
        } finally {
            long durationMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000);
            spaces.completeInvocation(admission.invocationId(), success, durationMs);
        }
    }

    private static String extractRelativePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith(PREFIX)) return null;
        return uri.substring(PREFIX.length());
    }

    private static Map<String, Object> readGetParams(HttpServletRequest request) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            String[] values = entry.getValue();
            if (values == null || values.length != 1) {
                throw new IllegalArgumentException("Duplicate GET parameter");
            }
            result.put(entry.getKey(), values[0]);
        }
        return result;
    }

    private static Map<String, Object> readPostJson(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (contentType == null) throw new IllegalArgumentException("Missing Content-Type");
        MediaType mediaType;
        try {
            mediaType = MediaType.parseMediaType(contentType);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid Content-Type");
        }
        if (!MediaType.APPLICATION_JSON.isCompatibleWith(mediaType)) {
            throw new IllegalArgumentException("Content-Type must be application/json");
        }
        String body;
        try {
            byte[] bytes = request.getInputStream().readNBytes(1024 * 1024 + 1);
            if (bytes.length > 1024 * 1024) throw new IllegalArgumentException("Request body too large");
            body = new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Unable to read request body");
        }
        if (body.isBlank()) throw new IllegalArgumentException("Request body must be a JSON object");

        JsonNode tree;
        try {
            tree = STRICT_JSON.readTree(body);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Malformed or duplicate-key JSON");
        }
        if (tree == null || !tree.isObject()) {
            throw new IllegalArgumentException("JSON payload must be an object");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        var fields = tree.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            JsonNode val = entry.getValue();
            if (val == null || val.isNull()) {
                map.put(entry.getKey(), null);
            } else if (val.isTextual()) {
                map.put(entry.getKey(), val.asText());
            } else if (val.isNumber()) {
                map.put(entry.getKey(), val.numberValue());
            } else if (val.isBoolean()) {
                map.put(entry.getKey(), val.booleanValue());
            } else {
                throw new IllegalArgumentException("Nested objects and arrays are not allowed");
            }
        }
        return map;
    }

    private static ResponseEntity<ErrorBody> error(HttpStatus status, String code, String message, String requestId) {
        return ResponseEntity.status(status).body(new ErrorBody(code, message, requestId));
    }
}
