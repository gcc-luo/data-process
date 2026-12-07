package com.example.governance.askdata.rag;

import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.StoredChunk;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Abstraction for dense vector storage and cosine similarity search over knowledge chunks. */
public interface VectorIndexStore {

    record ScoredChunk(StoredChunk chunk, double score) {}

    List<ScoredChunk> search(
            List<Double> queryVector,
            Long embeddingModelId,
            Set<Long> allowedChunkIds,
            int topK);

    void upsertItem(long itemId, List<StoredChunk> chunks);

    void removeItems(Collection<Long> itemIds);

    void reloadAll();
}
