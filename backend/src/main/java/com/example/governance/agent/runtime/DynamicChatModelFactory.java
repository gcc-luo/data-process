package com.example.governance.agent.runtime;

import com.example.governance.askdata.model.AskDataModelModels.ModelView;
import com.example.governance.askdata.model.AskDataModelModels.RuntimeModel;
import com.example.governance.askdata.model.AskDataModelStore;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Dynamically builds and caches OpenAI-compatible {@link ChatModel} instances
 * backed by {@link AskDataModelStore} configuration.
 */
public class DynamicChatModelFactory {

    public static final String NO_MODEL_MESSAGE =
            "尚未配置可用的对话模型，请前往「智能问数 → 模型管理」添加并启用 CHAT 模型";

    public static final String NO_VISION_MODEL_MESSAGE =
            "尚未配置可用的多模态模型，请前往「智能问数 → 模型管理」添加并启用 VISION 多模态模型";

    private static final String COMPLETIONS_SUFFIX = "/chat/completions";

    private final AskDataModelStore modelStore;
    private final Function<Long, ChatModel> testProvider;
    private final HttpClient sharedHttpClient;
    private final ConcurrentHashMap<Long, CachedModel> cache = new ConcurrentHashMap<>();

    public DynamicChatModelFactory(AskDataModelStore modelStore) {
        this.modelStore = Objects.requireNonNull(modelStore, "modelStore");
        this.testProvider = null;
        this.sharedHttpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    /** Test constructor allowing injection of stub/mock {@link ChatModel} instances. */
    public DynamicChatModelFactory(Function<Long, ChatModel> testProvider) {
        this.modelStore = null;
        this.testProvider = Objects.requireNonNull(testProvider, "testProvider");
        this.sharedHttpClient = null;
    }

    public ChatModel resolveChatModel(Long modelId) {
        return resolveChatModel(modelId, false);
    }

    public ChatModel resolveChatModel(Long modelId, boolean visionRequired) {
        if (testProvider != null) {
            ChatModel model = testProvider.apply(modelId);
            if (model == null) {
                throw new IllegalStateException(visionRequired ? NO_VISION_MODEL_MESSAGE : NO_MODEL_MESSAGE);
            }
            return model;
        }

        RuntimeModel runtime;
        Optional<ModelView> viewOpt = Optional.empty();
        String requiredType = visionRequired ? "VISION" : "CHAT";
        if (modelId != null && modelId > 0) {
            Optional<ModelView> explicit = modelStore.findView(modelId);
            if (explicit.isPresent()) {
                ModelView view = explicit.get();
                boolean usable = visionRequired
                        ? "VISION".equalsIgnoreCase(view.modelType())
                        : ("CHAT".equalsIgnoreCase(view.modelType()) || "VISION".equalsIgnoreCase(view.modelType()));
                if (usable) {
                    if (!view.enabled()) {
                        throw new IllegalStateException("所选" + (visionRequired ? "多模态" : "对话")
                                + "模型已停用（" + view.name() + "），请先启用或切换其他模型");
                    }
                    try {
                        runtime = modelStore.resolveRuntime(modelId);
                        viewOpt = explicit;
                        return cachedModel(runtime, viewOpt);
                    } catch (EmptyResultDataAccessException ex) {
                        throw new IllegalStateException("指定的对话模型不存在（ID=" + modelId + "）", ex);
                    }
                }
            }
        }
        runtime = modelStore.findDefaultRuntime(requiredType)
                .orElseThrow(() -> new IllegalStateException(visionRequired ? NO_VISION_MODEL_MESSAGE : NO_MODEL_MESSAGE));
        viewOpt = modelStore.findView(runtime.id());
        return cachedModel(runtime, viewOpt);
    }

    private ChatModel cachedModel(RuntimeModel runtime, Optional<ModelView> viewOpt) {
        String updatedAt = viewOpt.map(ModelView::updatedAt).orElse("");
        String fingerprint = computeFingerprint(runtime, updatedAt);

        CachedModel entry = cache.compute(runtime.id(), (id, existing) -> {
            if (existing != null && fingerprint.equals(existing.fingerprint())) {
                return existing;
            }
            return new CachedModel(fingerprint, buildOpenAiChatModel(runtime));
        });
        return entry.model();
    }

    public int resolveMaxContextTokens(Long modelId) {
        return resolveMaxContextTokens(modelId, false);
    }

    public int resolveMaxContextTokens(Long modelId, boolean visionRequired) {
        if (testProvider != null || modelStore == null) {
            return 8192;
        }
        try {
            if (modelId != null && modelId > 0) {
                Optional<ModelView> view = modelStore.findView(modelId);
                boolean usable = view.isPresent() && (visionRequired
                        ? "VISION".equalsIgnoreCase(view.get().modelType())
                        : ("CHAT".equalsIgnoreCase(view.get().modelType()) || "VISION".equalsIgnoreCase(view.get().modelType())));
                if (usable) {
                    return Math.max(2048, modelStore.resolveRuntime(modelId).maxTokens() * 2);
                }
            }
            return modelStore.findDefaultRuntime(visionRequired ? "VISION" : "CHAT")
                    .map(m -> Math.max(2048, m.maxTokens() * 2))
                    .orElse(8192);
        } catch (RuntimeException ex) {
            return 8192;
        }
    }

    public boolean visionAvailable() {
        if (testProvider != null) {
            return true;
        }
        if (modelStore == null) {
            return false;
        }
        try {
            return modelStore.findDefaultRuntime("VISION").isPresent();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public String defaultVisionModelName() {
        if (testProvider != null || modelStore == null) {
            return null;
        }
        try {
            return modelStore.findDefaultRuntime("VISION").map(RuntimeModel::name).orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public void evictAll() {
        cache.clear();
    }

    static String computeFingerprint(RuntimeModel runtime, String updatedAt) {
        String safeUpdatedAt = updatedAt == null ? "" : updatedAt;
        String safeBaseUrl = runtime.baseUrl() == null ? "" : runtime.baseUrl().trim();
        String safeModelName = runtime.modelName() == null ? "" : runtime.modelName().trim();
        String apiKeyHash = sha256Hex(runtime.apiKey() == null ? "" : runtime.apiKey().trim());
        return safeUpdatedAt
                + "|" + safeBaseUrl
                + "|" + safeModelName
                + "|" + runtime.temperature()
                + "|" + runtime.maxTokens()
                + "|" + runtime.timeoutSeconds()
                + "|" + apiKeyHash;
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private ChatModel buildOpenAiChatModel(RuntimeModel runtime) {
        String normalizedBaseUrl = normalizeBaseUrl(runtime.baseUrl());
        Duration timeout = Duration.ofSeconds(Math.max(5, Math.min(300, runtime.timeoutSeconds())));
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(sharedHttpClient);
        requestFactory.setReadTimeout(timeout);

        RestClient.Builder restClientBuilder = RestClient.builder().requestFactory(requestFactory);

        String apiKey = runtime.apiKey() == null ? "" : runtime.apiKey().trim();
        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(normalizedBaseUrl)
                .apiKey(apiKey)
                .completionsPath(COMPLETIONS_SUFFIX)
                .restClientBuilder(restClientBuilder)
                .build();

        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .model(runtime.modelName())
                .temperature(runtime.temperature())
                .maxTokens(runtime.maxTokens())
                .build();

        return OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(options)
                .build();
    }

    static String normalizeBaseUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            throw new IllegalStateException("对话模型 Base URL 不能为空");
        }
        String normalized = rawBaseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.endsWith(COMPLETIONS_SUFFIX)) {
            normalized = normalized.substring(0, normalized.length() - COMPLETIONS_SUFFIX.length());
        }
        return normalized;
    }

    private record CachedModel(String fingerprint, ChatModel model) {}
}
