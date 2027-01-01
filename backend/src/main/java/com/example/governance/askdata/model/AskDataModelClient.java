package com.example.governance.askdata.model;

import com.example.governance.askdata.model.AskDataModelModels.ChatMessage;
import com.example.governance.askdata.model.AskDataModelModels.ChatResult;
import com.example.governance.askdata.model.AskDataModelModels.ModelTestResult;
import com.example.governance.askdata.model.AskDataModelModels.RerankScore;
import com.example.governance.askdata.model.AskDataModelModels.RuntimeModel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** HTTP client for OpenAI-compatible Chat (sync & SSE), Embedding, and Rerank endpoints. */
public class AskDataModelClient {

    private static final String VISION_PROBE_PROMPT = "请识别这张测试图片的主色调，并用一句简短的话回复。";
    private static final String VISION_PROBE_DATA_URL = buildVisionProbeDataUrl();

    private final ObjectMapper mapper;
    private final HttpClient http;

    public AskDataModelClient(ObjectMapper mapper) {
        this.mapper = mapper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public ChatResult chatCompletion(RuntimeModel model, List<ChatMessage> messages) {
        String url = resolveEndpoint(model.baseUrl(), "/chat/completions");
        Map<String, Object> payload = buildChatPayload(model, messages, false);
        JsonNode root = postJson(url, model, payload);
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new IllegalStateException("模型未返回有效 choices 内容");
        }
        String content = choices.get(0).path("message").path("content").asText("");
        JsonNode usage = root.path("usage");
        int promptTokens = usage.path("prompt_tokens").asInt(0);
        int completionTokens = usage.path("completion_tokens").asInt(0);
        return new ChatResult(content, promptTokens, completionTokens);
    }

    public ChatResult chatStream(RuntimeModel model, List<ChatMessage> messages, Consumer<String> onDelta) {
        String url = resolveEndpoint(model.baseUrl(), "/chat/completions");
        Map<String, Object> payload = buildChatPayload(model, messages, true);
        HttpRequest req = buildPostRequest(url, model, payload);
        try {
            HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = resp.body()) {
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    String errBody = readBounded(body, 16 * 1024);
                    throw new IllegalStateException(formatHttpError(resp.statusCode(), errBody));
                }
                StringBuilder full = new StringBuilder();
                int promptTokens = 0;
                int completionTokens = 0;
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(body, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isBlank() || line.startsWith(":")) {
                            continue;
                        }
                        if (!line.startsWith("data:")) {
                            continue;
                        }
                        String data = line.substring(5).trim();
                        if ("[DONE]".equals(data)) {
                            break;
                        }
                        JsonNode chunk = mapper.readTree(data);
                        if (chunk.has("error") && !chunk.get("error").isNull()) {
                            String errMsg = extractErrorMessage(chunk);
                            throw new IllegalStateException("模型流式返回错误: " + AskDataModelModels.truncate(
                                    errMsg != null ? errMsg : chunk.get("error").toString(), 300));
                        }
                        JsonNode choices = chunk.path("choices");
                        if (choices.isArray() && !choices.isEmpty()) {
                            JsonNode first = choices.get(0);
                            JsonNode deltaNode = first.path("delta").path("content");
                            String delta = deltaNode.isTextual()
                                    ? deltaNode.asText()
                                    : first.path("message").path("content").asText(null);
                            if (delta != null && !delta.isEmpty()) {
                                full.append(delta);
                                if (onDelta != null) {
                                    onDelta.accept(delta);
                                }
                            }
                        }
                        JsonNode usage = chunk.path("usage");
                        if (usage.isObject()) {
                            if (usage.has("prompt_tokens")) {
                                promptTokens = usage.path("prompt_tokens").asInt(promptTokens);
                            }
                            if (usage.has("completion_tokens")) {
                                completionTokens = usage.path("completion_tokens").asInt(completionTokens);
                            }
                        }
                    }
                }
                return new ChatResult(full.toString(), promptTokens, completionTokens);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("流式模型请求被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("流式模型请求失败: " + safeMsg(ex), ex);
        }
    }

    public List<List<Double>> embed(RuntimeModel model, List<String> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }
        String url = resolveEndpoint(model.baseUrl(), "/embeddings");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model.modelName());
        payload.put("input", inputs);

        JsonNode root = postJson(url, model, payload);
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            throw new IllegalStateException("Embedding 模型未返回向量数据");
        }
        record IndexedVec(int index, List<Double> vec) {}
        List<IndexedVec> indexed = new ArrayList<>(data.size());
        for (int i = 0; i < data.size(); i++) {
            JsonNode item = data.get(i);
            int idx = item.has("index") ? item.path("index").asInt(i) : i;
            JsonNode embNode = item.path("embedding");
            if (!embNode.isArray() || embNode.isEmpty()) {
                throw new IllegalStateException("Embedding 响应缺少 embedding 数组");
            }
            List<Double> vec = new ArrayList<>(embNode.size());
            for (JsonNode val : embNode) {
                vec.add(val.asDouble());
            }
            indexed.add(new IndexedVec(idx, List.copyOf(vec)));
        }
        indexed.sort(Comparator.comparingInt(IndexedVec::index));
        return indexed.stream().map(IndexedVec::vec).toList();
    }

    public List<RerankScore> rerank(RuntimeModel model, String query, List<String> documents, int topN) {
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        int effectiveTopN = Math.min(Math.max(1, topN), documents.size());
        String url = resolveEndpoint(model.baseUrl(), "/rerank");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model.modelName());
        payload.put("query", query == null ? "" : query);
        payload.put("documents", documents);
        payload.put("top_n", effectiveTopN);

        JsonNode root = postJson(url, model, payload);
        JsonNode results = root.has("results") ? root.path("results") : root.path("data");
        if (!results.isArray()) {
            throw new IllegalStateException("Rerank 模型未返回 results 数组");
        }
        List<RerankScore> scores = new ArrayList<>(results.size());
        for (JsonNode item : results) {
            int idx = item.path("index").asInt(-1);
            double score = item.has("relevance_score")
                    ? item.path("relevance_score").asDouble(0.0)
                    : item.path("score").asDouble(0.0);
            if (idx >= 0 && idx < documents.size()) {
                scores.add(new RerankScore(idx, score));
            }
        }
        scores.sort(Comparator.comparingDouble(RerankScore::score).reversed());
        return List.copyOf(scores);
    }

    public ModelTestResult probe(RuntimeModel model) {
        long start = System.nanoTime();
        try {
            return switch (model.modelType()) {
                case "CHAT" -> {
                    ChatResult res = chatCompletion(model, List.of(new ChatMessage("user", "Reply OK.")));
                    int ms = elapsedMs(start);
                    String snippet = res.content() == null ? "" : res.content().trim();
                    if (snippet.length() > 60) {
                        snippet = snippet.substring(0, 60) + "...";
                    }
                    yield new ModelTestResult(true, ms, null,
                            snippet.isEmpty() ? "连接成功" : "连接成功，回复: " + snippet);
                }
                case "VISION" -> {
                    ChatResult res = visionCompletion(model, VISION_PROBE_PROMPT);
                    int ms = elapsedMs(start);
                    String snippet = res.content() == null ? "" : res.content().trim();
                    if (snippet.length() > 60) {
                        snippet = snippet.substring(0, 60) + "...";
                    }
                    yield new ModelTestResult(true, ms, null,
                            snippet.isEmpty() ? "连接成功，已验证图片输入" : "连接成功，图片识别回复: " + snippet);
                }
                case "EMBEDDING" -> {
                    List<List<Double>> vecs = embed(model, List.of("askdata connectivity probe"));
                    int ms = elapsedMs(start);
                    int dim = vecs.get(0).size();
                    yield new ModelTestResult(true, ms, dim, "连接成功，向量维度 " + dim);
                }
                case "RERANK" -> {
                    List<RerankScore> scores = rerank(
                            model,
                            "销售额",
                            List.of("本月有效成交销售额统计", "系统后台登录审计日志"),
                            2);
                    int ms = elapsedMs(start);
                    yield new ModelTestResult(true, ms, null, "连接成功，返回 " + scores.size() + " 条重排结果");
                }
                default -> new ModelTestResult(false, elapsedMs(start), null, "不支持的模型类型: " + model.modelType());
            };
        } catch (Exception ex) {
            return new ModelTestResult(false, elapsedMs(start), null, AskDataModelModels.truncate(safeMsg(ex), 450));
        }
    }

    /** Sends one text+image user message to verify the endpoint accepts multimodal input. */
    public ChatResult visionCompletion(RuntimeModel model, String prompt) {
        String url = resolveEndpoint(model.baseUrl(), "/chat/completions");
        Map<String, Object> payload = buildVisionPayload(model, prompt == null ? VISION_PROBE_PROMPT : prompt);
        JsonNode root = postJson(url, model, payload);
        JsonNode choices = root.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw new IllegalStateException("模型未返回有效 choices 内容");
        }
        JsonNode message = choices.get(0).path("message");
        String content = extractContentText(message.path("content"));
        JsonNode usage = root.path("usage");
        return new ChatResult(
                content,
                usage.path("prompt_tokens").asInt(0),
                usage.path("completion_tokens").asInt(0));
    }

    static String extractContentText(JsonNode contentNode) {
        if (contentNode == null || contentNode.isNull() || contentNode.isMissingNode()) {
            return "";
        }
        if (contentNode.isTextual()) {
            return contentNode.asText("");
        }
        if (contentNode.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : contentNode) {
                if (part.isTextual()) {
                    sb.append(part.asText(""));
                } else if (part.has("text") && part.path("text").isTextual()) {
                    sb.append(part.path("text").asText(""));
                }
            }
            return sb.toString();
        }
        return contentNode.toString();
    }

    private static Map<String, Object> buildVisionPayload(RuntimeModel model, String prompt) {
        Map<String, Object> imageUrl = new LinkedHashMap<>();
        imageUrl.put("url", VISION_PROBE_DATA_URL);
        imageUrl.put("detail", "low");
        Map<String, Object> imagePart = new LinkedHashMap<>();
        imagePart.put("type", "image_url");
        imagePart.put("image_url", imageUrl);
        Map<String, Object> textPart = new LinkedHashMap<>();
        textPart.put("type", "text");
        textPart.put("text", prompt);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "user");
        message.put("content", List.of(textPart, imagePart));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model.modelName());
        payload.put("messages", List.of(message));
        payload.put("temperature", Math.min(model.temperature(), 0.3));
        payload.put("max_tokens", Math.min(Math.max(model.maxTokens(), 64), 256));
        payload.put("stream", false);
        return payload;
    }

    private static String buildVisionProbeDataUrl() {
        try {
            BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.setColor(new Color(22, 119, 255));
            g.fillRect(0, 0, 64, 64);
            g.setColor(Color.WHITE);
            g.fillRect(16, 16, 32, 32);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (IOException ex) {
            throw new IllegalStateException("无法生成视觉能力测试图片", ex);
        }
    }

    private JsonNode postJson(String url, RuntimeModel model, Map<String, Object> payload) {
        HttpRequest req = buildPostRequest(url, model, payload);
        try {
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IllegalStateException(formatHttpError(resp.statusCode(), resp.body()));
            }
            return mapper.readTree(resp.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("模型请求被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("模型请求失败: " + safeMsg(ex), ex);
        }
    }

    private HttpRequest buildPostRequest(String url, RuntimeModel model, Map<String, Object> payload) {
        try {
            String json = mapper.writeValueAsString(payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(Math.max(5, model.timeoutSeconds())))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            if (model.apiKey() != null && !model.apiKey().isBlank()) {
                builder.header("Authorization", "Bearer " + model.apiKey().trim());
            }
            return builder.build();
        } catch (IOException ex) {
            throw new IllegalStateException("序列化模型请求失败", ex);
        }
    }

    private static Map<String, Object> buildChatPayload(
            RuntimeModel model,
            List<ChatMessage> messages,
            boolean stream) {
        List<Map<String, String>> wireMessages = new ArrayList<>(messages == null ? 0 : messages.size());
        if (messages != null) {
            for (ChatMessage msg : messages) {
                wireMessages.add(Map.of(
                        "role", msg.role() == null ? "user" : msg.role(),
                        "content", msg.content() == null ? "" : msg.content()));
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model.modelName());
        payload.put("messages", wireMessages);
        payload.put("temperature", model.temperature());
        payload.put("max_tokens", model.maxTokens());
        payload.put("stream", stream);
        return payload;
    }

    private String formatHttpError(int status, String body) {
        if (body != null && !body.isBlank()) {
            try {
                JsonNode node = mapper.readTree(body);
                String msg = extractErrorMessage(node);
                if (msg != null) {
                    return "HTTP " + status + ": " + AskDataModelModels.truncate(msg, 300);
                }
            } catch (Exception ignored) {
                // Fall back to raw snippet below.
            }
            return "HTTP " + status + ": " + AskDataModelModels.truncate(body, 300);
        }
        return "HTTP " + status;
    }

    private static String extractErrorMessage(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        JsonNode err = node.path("error");
        String msg = err.isTextual() ? err.asText() : err.path("message").asText(null);
        if (msg == null || msg.isBlank()) {
            msg = node.path("message").asText(null);
        }
        if (msg == null || msg.isBlank()) {
            msg = node.path("detail").asText(null);
        }
        return (msg == null || msg.isBlank()) ? null : msg;
    }

    private static String resolveEndpoint(String baseUrl, String suffix) {
        String normalized = baseUrl == null ? "" : baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.endsWith(suffix)) {
            return normalized;
        }
        return normalized + suffix;
    }

    private static String readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int remaining = maxBytes;
        int n;
        while (remaining > 0 && (n = in.read(buf, 0, Math.min(buf.length, remaining))) != -1) {
            out.write(buf, 0, n);
            remaining -= n;
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static int elapsedMs(long startNano) {
        return (int) Math.max(1L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private static String safeMsg(Throwable ex) {
        String msg = ex.getMessage();
        return (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg;
    }
}
