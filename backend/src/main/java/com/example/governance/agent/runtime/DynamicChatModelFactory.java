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
import java.time.Duration;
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

    private static final String COMPLETIONS_SUFFIX = "/chat/completions";

    private final AskDataModelStore modelStore;
    private final Function<Long, ChatModel> testProvider;
    private final ConcurrentHashMap<String, ChatModel> cache = new ConcurrentHashMap<>();

    public DynamicChatModelFactory(AskDataModelStore modelStore) {
        this.modelStore = Objects.requireNonNull(modelStore, "modelStore");
        this.testProvider = null;
    }

    /** Test constructor allowing injection of stub/mock {@link ChatModel} instances. */
    public DynamicChatModelFactory(Function<Long, ChatModel> testProvider) {
        this.modelStore = null;
        this.testProvider = Objects.requireNonNull(testProvider, "testProvider");
    }

    public ChatModel resolveChatModel(Long modelId) {
        if (testProvider != null) {
            ChatModel model = testProvider.apply(modelId);
            if (model == null) {
                throw new IllegalStateException(NO_MODEL_MESSAGE);
            }
            return model;
        }

        RuntimeModel runtime;
        Optional<ModelView> viewOpt;
        if (modelId != null && modelId > 0) {
            viewOpt = modelStore.findView(modelId);
            if (viewOpt.isEmpty()) {
                throw new IllegalStateException("指定的对话模型不存在（ID=" + modelId + "），请重新选择");
            }
            ModelView view = viewOpt.get();
            if (!"CHAT".equalsIgnoreCase(view.modelType())) {
                throw new IllegalStateException("所选模型不是 CHAT 对话模型（ID=" + modelId + "）");
            }
            if (!view.enabled()) {
                throw new IllegalStateException("所选对话模型已停用（" + view.name() + "），请先启用或切换其他模型");
            }
            try {
                runtime = modelStore.resolveRuntime(modelId);
            } catch (EmptyResultDataAccessException ex) {
                throw new IllegalStateException("指定的对话模型不存在（ID=" + modelId + "）", ex);
            }
        } else {
            runtime = modelStore.findDefaultRuntime("CHAT")
                    .orElseThrow(() -> new IllegalStateException(NO_MODEL_MESSAGE));
            viewOpt = modelStore.findView(runtime.id());
        }

        String updatedAt = viewOpt.map(ModelView::updatedAt).orElse("");
        String cacheKey = runtime.id() + ":" + (updatedAt == null ? "" : updatedAt);
        ChatModel cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        ChatModel built = buildOpenAiChatModel(runtime);
        String prefix = runtime.id() + ":";
        cache.keySet().removeIf(k -> k.startsWith(prefix) && !k.equals(cacheKey));
        cache.put(cacheKey, built);
        return built;
    }

    public int resolveMaxContextTokens(Long modelId) {
        if (testProvider != null || modelStore == null) {
            return 8192;
        }
        try {
            if (modelId != null && modelId > 0) {
                return Math.max(2048, modelStore.resolveRuntime(modelId).maxTokens() * 2);
            }
            return modelStore.findDefaultRuntime("CHAT")
                    .map(m -> Math.max(2048, m.maxTokens() * 2))
                    .orElse(8192);
        } catch (RuntimeException ex) {
            return 8192;
        }
    }

    public void evictAll() {
        cache.clear();
    }

    private ChatModel buildOpenAiChatModel(RuntimeModel runtime) {
        String normalizedBaseUrl = normalizeBaseUrl(runtime.baseUrl());
        Duration timeout = Duration.ofSeconds(Math.max(5, Math.min(300, runtime.timeoutSeconds())));
        HttpClient jdkClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(15, timeout.toSeconds())))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(jdkClient);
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
}
