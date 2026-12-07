package com.example.governance.askdata.model;

import java.util.List;

/** DTOs and domain records for AskData model configuration and OpenAI-compatible inference. */
public final class AskDataModelModels {

    private AskDataModelModels() {}

    public record SaveModelRequest(
            String name,
            String modelType,
            String providerPreset,
            String baseUrl,
            String modelName,
            String apiKey,
            Integer embeddingDim,
            Double temperature,
            Integer maxTokens,
            Integer timeoutSeconds,
            Integer topN,
            Double scoreThreshold,
            Boolean enabled) {}

    public record ModelView(
            long id,
            String name,
            String modelType,
            String providerPreset,
            String baseUrl,
            String modelName,
            boolean hasApiKey,
            String apiKeyMasked,
            Integer embeddingDim,
            double temperature,
            int maxTokens,
            int timeoutSeconds,
            int topN,
            double scoreThreshold,
            boolean isDefault,
            boolean enabled,
            String lastTestStatus,
            Integer lastTestLatencyMs,
            String lastTestMessage,
            String createdAt,
            String updatedAt) {}

    public record RuntimeModel(
            long id,
            String name,
            String modelType,
            String baseUrl,
            String modelName,
            String apiKey,
            Integer embeddingDim,
            double temperature,
            int maxTokens,
            int timeoutSeconds,
            int topN,
            double scoreThreshold) {}

    public record ChatMessage(String role, String content) {}

    public record ChatResult(String content, int promptTokens, int completionTokens) {}

    public record RerankScore(int index, double score) {}

    public record ModelTestResult(boolean success, int latencyMs, Integer embeddingDim, String message) {}

    public record PagedModels(List<ModelView> items, long total) {}

    public record DefaultSwitchResult(boolean reindexRecommended) {}

    public static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        String trimmed = s.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
