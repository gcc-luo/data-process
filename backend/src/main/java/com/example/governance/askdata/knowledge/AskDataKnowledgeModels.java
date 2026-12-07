package com.example.governance.askdata.knowledge;

import java.util.List;

/** DTOs and domain records for AskData knowledge directories, items, and vector chunks. */
public final class AskDataKnowledgeModels {

    private AskDataKnowledgeModels() {}

    public record Directory(long id, Long parentId, String name, int sortOrder) {}

    public record DirSortItem(long id, Long parentId, int sortOrder) {}

    public record SaveKnowledgeRequest(
            Long dirId,
            String itemType,
            String title,
            String content,
            List<String> synonyms,
            String sqlText,
            String scopeType,
            Long scopeId,
            String scopeName,
            Integer chunkSize,
            Integer chunkOverlap,
            String sourceType,
            Boolean enabled) {}

    public record KnowledgeItem(
            long id,
            Long dirId,
            String itemType,
            String title,
            String content,
            List<String> synonyms,
            String sqlText,
            String scopeType,
            Long scopeId,
            String scopeName,
            int chunkSize,
            int chunkOverlap,
            int chunkCount,
            String indexStatus,
            String indexError,
            Long embeddingModelId,
            String indexedAt,
            String sourceType,
            boolean enabled,
            String createdAt,
            String updatedAt) {}

    public record PagedKnowledgeItems(List<KnowledgeItem> items, long total) {}

    public record ChunkDraft(
            int chunkIndex,
            String chunkText,
            int tokenCount,
            Long embeddingModelId,
            Integer embeddingDim,
            List<Double> embedding) {}

    public record StoredChunk(
            long id,
            long itemId,
            String itemType,
            String title,
            String scopeType,
            Long scopeId,
            String scopeName,
            boolean itemEnabled,
            int chunkIndex,
            String chunkText,
            int tokenCount,
            Long embeddingModelId,
            Integer embeddingDim,
            List<Double> embedding) {}
}
