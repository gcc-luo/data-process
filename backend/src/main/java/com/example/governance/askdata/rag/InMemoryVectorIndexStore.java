package com.example.governance.askdata.rag;

import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.StoredChunk;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Thread-safe in-memory cosine vector index backed by AskDataKnowledgeStore with lazy loading. */
public class InMemoryVectorIndexStore implements VectorIndexStore {

    private final AskDataKnowledgeStore kbStore;
    private final ConcurrentHashMap<Long, List<StoredChunk>> chunksByItem = new ConcurrentHashMap<>();
    private volatile boolean initialized;

    public InMemoryVectorIndexStore(AskDataKnowledgeStore kbStore) {
        this.kbStore = kbStore;
    }

    @Override
    public List<ScoredChunk> search(
            List<Double> queryVector,
            Long embeddingModelId,
            Set<Long> allowedChunkIds,
            int topK) {
        ensureLoaded();
        if (queryVector == null || queryVector.isEmpty() || topK <= 0
                || allowedChunkIds == null || allowedChunkIds.isEmpty()) {
            return List.of();
        }
        double queryNorm = l2Norm(queryVector);
        if (queryNorm == 0.0) {
            return List.of();
        }

        List<ScoredChunk> hits = new ArrayList<>();
        for (List<StoredChunk> itemChunks : chunksByItem.values()) {
            for (StoredChunk chunk : itemChunks) {
                if (!allowedChunkIds.contains(chunk.id())) {
                    continue;
                }
                if (embeddingModelId != null && !Objects.equals(embeddingModelId, chunk.embeddingModelId())) {
                    continue;
                }
                List<Double> vec = chunk.embedding();
                if (vec == null || vec.size() != queryVector.size()) {
                    continue;
                }
                double sim = cosineSimilarity(queryVector, queryNorm, vec);
                if (Double.isFinite(sim)) {
                    hits.add(new ScoredChunk(chunk, sim));
                }
            }
        }
        hits.sort(Comparator.comparingDouble(ScoredChunk::score)
                .reversed()
                .thenComparingLong(sc -> sc.chunk().id()));
        return hits.size() <= topK ? List.copyOf(hits) : List.copyOf(hits.subList(0, topK));
    }

    @Override
    public void upsertItem(long itemId, List<StoredChunk> chunks) {
        ensureLoaded();
        if (chunks == null || chunks.isEmpty()) {
            chunksByItem.remove(itemId);
            return;
        }
        chunksByItem.put(itemId, List.copyOf(chunks));
    }

    @Override
    public void removeItems(Collection<Long> itemIds) {
        ensureLoaded();
        if (itemIds == null || itemIds.isEmpty()) {
            return;
        }
        for (Long itemId : itemIds) {
            if (itemId != null) {
                chunksByItem.remove(itemId);
            }
        }
    }

    @Override
    public synchronized void reloadAll() {
        List<StoredChunk> all = kbStore.listAllStoredChunks();
        Map<Long, List<StoredChunk>> grouped = new HashMap<>();
        for (StoredChunk chunk : all) {
            grouped.computeIfAbsent(chunk.itemId(), k -> new ArrayList<>()).add(chunk);
        }
        chunksByItem.clear();
        for (Map.Entry<Long, List<StoredChunk>> entry : grouped.entrySet()) {
            chunksByItem.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        initialized = true;
    }

    private void ensureLoaded() {
        if (!initialized) {
            synchronized (this) {
                if (!initialized) {
                    reloadAll();
                }
            }
        }
    }

    private static double l2Norm(List<Double> vector) {
        double sum = 0.0;
        for (Double val : vector) {
            if (val == null || !Double.isFinite(val)) {
                return 0.0;
            }
            sum += val * val;
        }
        return Math.sqrt(sum);
    }

    private static double cosineSimilarity(List<Double> query, double queryNorm, List<Double> doc) {
        double dot = 0.0;
        double docSq = 0.0;
        for (int i = 0; i < query.size(); i++) {
            Double q = query.get(i);
            Double d = doc.get(i);
            if (q == null || d == null || !Double.isFinite(q) || !Double.isFinite(d)) {
                return Double.NaN;
            }
            dot += q * d;
            docSq += d * d;
        }
        double docNorm = Math.sqrt(docSq);
        if (docNorm == 0.0) {
            return Double.NaN;
        }
        return dot / (queryNorm * docNorm);
    }
}
