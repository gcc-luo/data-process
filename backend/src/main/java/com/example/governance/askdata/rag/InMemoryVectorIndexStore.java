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

/** Thread-safe in-memory cosine vector index backed by atomic immutable snapshots and lazy loading. */
public class InMemoryVectorIndexStore implements VectorIndexStore {

    private final AskDataKnowledgeStore kbStore;
    private final Object writeLock = new Object();
    private volatile Map<Long, List<StoredChunk>> indexSnapshot = Map.of();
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
        Map<Long, List<StoredChunk>> snapshot = ensureLoaded();
        if (queryVector == null || queryVector.isEmpty() || topK <= 0
                || allowedChunkIds == null || allowedChunkIds.isEmpty()) {
            return List.of();
        }
        double queryNorm = l2Norm(queryVector);
        if (queryNorm == 0.0) {
            return List.of();
        }

        List<ScoredChunk> hits = new ArrayList<>();
        for (List<StoredChunk> itemChunks : snapshot.values()) {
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
        synchronized (writeLock) {
            if (!initialized) {
                reloadAllLocked();
            }
            Map<Long, List<StoredChunk>> next = new HashMap<>(indexSnapshot);
            if (chunks == null || chunks.isEmpty()) {
                next.remove(itemId);
            } else {
                next.put(itemId, List.copyOf(chunks));
            }
            indexSnapshot = Map.copyOf(next);
        }
    }

    @Override
    public void removeItems(Collection<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return;
        }
        synchronized (writeLock) {
            if (!initialized) {
                reloadAllLocked();
            }
            Map<Long, List<StoredChunk>> next = new HashMap<>(indexSnapshot);
            boolean changed = false;
            for (Long itemId : itemIds) {
                if (itemId != null && next.remove(itemId) != null) {
                    changed = true;
                }
            }
            if (changed) {
                indexSnapshot = Map.copyOf(next);
            }
        }
    }

    @Override
    public void reloadAll() {
        synchronized (writeLock) {
            reloadAllLocked();
        }
    }

    private Map<Long, List<StoredChunk>> ensureLoaded() {
        if (!initialized) {
            synchronized (writeLock) {
                if (!initialized) {
                    reloadAllLocked();
                }
            }
        }
        return indexSnapshot;
    }

    private void reloadAllLocked() {
        List<StoredChunk> all = kbStore.listAllStoredChunks();
        Map<Long, List<StoredChunk>> grouped = new HashMap<>();
        for (StoredChunk chunk : all) {
            grouped.computeIfAbsent(chunk.itemId(), k -> new ArrayList<>()).add(chunk);
        }
        Map<Long, List<StoredChunk>> next = new HashMap<>(grouped.size());
        for (Map.Entry<Long, List<StoredChunk>> entry : grouped.entrySet()) {
            next.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        indexSnapshot = Map.copyOf(next);
        initialized = true;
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
