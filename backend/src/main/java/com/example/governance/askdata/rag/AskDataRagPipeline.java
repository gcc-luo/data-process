package com.example.governance.askdata.rag;

import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.ChunkDraft;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.KnowledgeItem;
import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.StoredChunk;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelModels.RerankScore;
import com.example.governance.askdata.model.AskDataModelModels.RuntimeModel;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.VectorIndexStore.ScoredChunk;
import org.springframework.dao.EmptyResultDataAccessException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Enterprise hybrid RAG pipeline: scope filter + BM25 + Dense Vector + RRF + Rerank with graceful degradation. */
public class AskDataRagPipeline {

    private static final int EMBED_BATCH_SIZE = 16;
    private static final int RECALL_TOP_K = 20;
    private static final int RRF_CANDIDATE_LIMIT = 15;
    private static final int MAX_CHUNKS_PER_ITEM = 2;
    private static final double RRF_K = 60.0;
    private static final int DEFAULT_TOP_N = 6;

    public record RetrievedChunk(
            long chunkId,
            long itemId,
            String itemType,
            String title,
            String scopeType,
            String scopeName,
            String chunkText,
            double bm25Score,
            double vectorScore,
            double rrfScore,
            Double rerankScore,
            boolean kept) {}

    public record RetrievalResult(
            List<RetrievedChunk> keptChunks,
            List<RetrievedChunk> allCandidates,
            boolean vectorDegraded,
            boolean rerankDegraded,
            String degradeReason,
            int latencyMs) {}

    public record ReindexSummary(int total, int ready, int failed, int pending) {}

    private final AskDataKnowledgeStore kbStore;
    private final AskDataModelStore modelStore;
    private final AskDataModelClient modelClient;
    private final VectorIndexStore vectorIndex;

    public AskDataRagPipeline(
            AskDataKnowledgeStore kbStore,
            AskDataModelStore modelStore,
            AskDataModelClient modelClient,
            VectorIndexStore vectorIndex) {
        this.kbStore = kbStore;
        this.modelStore = modelStore;
        this.modelClient = modelClient;
        this.vectorIndex = vectorIndex;
    }

    public String reindexItem(long itemId) {
        KnowledgeItem item = kbStore.find(itemId)
                .orElseThrow(() -> new EmptyResultDataAccessException(1));
        List<String> texts = kbStore.buildIndexableTexts(item);
        if (texts.isEmpty()) {
            kbStore.replaceChunks(itemId, List.of(), null, "READY", null);
            vectorIndex.removeItems(List.of(itemId));
            return "READY";
        }

        Optional<RuntimeModel> embOpt = modelStore.findDefaultRuntime("EMBEDDING");
        if (embOpt.isEmpty()) {
            List<ChunkDraft> pendingDrafts = buildTextOnlyDrafts(texts, null);
            kbStore.replaceChunks(itemId, pendingDrafts, null, "PENDING", null);
            vectorIndex.upsertItem(itemId, kbStore.listStoredChunksByItem(itemId));
            return "PENDING";
        }

        RuntimeModel embModel = embOpt.get();
        kbStore.updateIndexStatus(itemId, "INDEXING", null);
        try {
            List<List<Double>> allEmbeddings = embedInBatches(embModel, texts);
            List<ChunkDraft> readyDrafts = new ArrayList<>(texts.size());
            for (int i = 0; i < texts.size(); i++) {
                String text = texts.get(i);
                List<Double> vec = allEmbeddings.get(i);
                readyDrafts.add(new ChunkDraft(
                        i,
                        text,
                        estimateTokenCount(text),
                        embModel.id(),
                        vec.size(),
                        vec));
            }
            kbStore.replaceChunks(itemId, readyDrafts, embModel.id(), "READY", null);
            vectorIndex.upsertItem(itemId, kbStore.listStoredChunksByItem(itemId));
            return "READY";
        } catch (Exception ex) {
            List<ChunkDraft> fallbackDrafts = buildTextOnlyDrafts(texts, embModel.id());
            kbStore.replaceChunks(itemId, fallbackDrafts, embModel.id(), "FAILED", safeMessage(ex));
            vectorIndex.upsertItem(itemId, kbStore.listStoredChunksByItem(itemId));
            return "FAILED";
        }
    }

    public ReindexSummary reindexAll() {
        List<Long> ids = kbStore.listAllEnabledIds();
        int ready = 0;
        int failed = 0;
        int pending = 0;
        for (Long id : ids) {
            String status = reindexItem(id);
            switch (status) {
                case "READY" -> ready++;
                case "FAILED" -> failed++;
                default -> pending++;
            }
        }
        return new ReindexSummary(ids.size(), ready, failed, pending);
    }

    public RetrievalResult retrieve(String query, String scopeType, Long scopeId, Integer requestedTopN) {
        long startNano = System.nanoTime();
        if (query == null || query.isBlank()) {
            return new RetrievalResult(List.of(), List.of(), false, false, null, elapsedMs(startNano));
        }
        String normalizedScope = (scopeType == null || scopeType.isBlank())
                ? "GLOBAL"
                : scopeType.trim().toUpperCase(Locale.ROOT);

        List<StoredChunk> scopedChunks = kbStore.listAllStoredChunks().stream()
                .filter(c -> c.itemEnabled() && matchesScope(c, normalizedScope, scopeId))
                .toList();
        if (scopedChunks.isEmpty()) {
            return new RetrievalResult(List.of(), List.of(), false, false, null, elapsedMs(startNano));
        }

        // 1. Sparse BM25 top 20
        List<ScoredChunk> bm25Hits = SparseBm25Retriever.search(query, scopedChunks, RECALL_TOP_K);
        Map<Long, Double> bm25Scores = new HashMap<>();
        Map<Long, Integer> bm25Ranks = new HashMap<>();
        Map<Long, StoredChunk> chunkById = new LinkedHashMap<>();
        for (int i = 0; i < bm25Hits.size(); i++) {
            ScoredChunk hit = bm25Hits.get(i);
            long cid = hit.chunk().id();
            bm25Scores.put(cid, hit.score());
            bm25Ranks.put(cid, i + 1);
            chunkById.putIfAbsent(cid, hit.chunk());
        }

        // 2. Dense Vector top 20
        boolean vectorDegraded = false;
        List<String> degradeReasons = new ArrayList<>();
        Map<Long, Double> vectorScores = new HashMap<>();
        Map<Long, Integer> vectorRanks = new HashMap<>();

        Optional<RuntimeModel> embOpt = modelStore.findDefaultRuntime("EMBEDDING");
        if (embOpt.isEmpty()) {
            vectorDegraded = true;
            degradeReasons.add("未配置启用的 Embedding 模型，已降级为 BM25 稀疏检索");
        } else {
            RuntimeModel embModel = embOpt.get();
            try {
                List<List<Double>> qVecs = modelClient.embed(embModel, List.of(query));
                if (qVecs.isEmpty()) {
                    throw new IllegalStateException("Embedding 模型未返回查询向量");
                }
                Set<Long> allowedIds = scopedChunks.stream().map(StoredChunk::id).collect(Collectors.toSet());
                List<ScoredChunk> vecHits = vectorIndex.search(qVecs.get(0), embModel.id(), allowedIds, RECALL_TOP_K);
                if (vecHits.isEmpty()) {
                    vectorDegraded = true;
                    degradeReasons.add("向量索引缺失或维度与当前向量模型不匹配，已退回 BM25 词法检索");
                } else {
                    for (int i = 0; i < vecHits.size(); i++) {
                        ScoredChunk hit = vecHits.get(i);
                        long cid = hit.chunk().id();
                        vectorScores.put(cid, hit.score());
                        vectorRanks.put(cid, i + 1);
                        chunkById.putIfAbsent(cid, hit.chunk());
                    }
                }
            } catch (Exception ex) {
                vectorDegraded = true;
                degradeReasons.add("向量检索降级: " + safeMessage(ex));
            }
        }

        // 3. RRF fusion with per-document diversity cap
        List<Candidate> fused = fuseWithRrf(chunkById, bm25Scores, bm25Ranks, vectorScores, vectorRanks);
        if (fused.isEmpty()) {
            String reason = degradeReasons.isEmpty() ? null : String.join("；", degradeReasons);
            return new RetrievalResult(List.of(), List.of(), vectorDegraded, false, reason, elapsedMs(startNano));
        }

        // 4. Rerank + threshold filtering with graceful fallback to RRF
        Optional<RuntimeModel> rerankOpt = modelStore.findDefaultRuntime("RERANK");
        int effectiveTopN = resolveEffectiveTopN(requestedTopN, rerankOpt.orElse(null));
        boolean rerankDegraded = false;
        List<RetrievedChunk> allCandidates;

        if (rerankOpt.isEmpty()) {
            rerankDegraded = true;
            degradeReasons.add("未配置启用的 Rerank 模型，已降级为 RRF 融合排序");
            allCandidates = buildRrfOnlyResults(fused, effectiveTopN);
        } else {
            RuntimeModel rerankModel = rerankOpt.get();
            try {
                List<String> docs = fused.stream().map(c -> c.chunk().chunkText()).toList();
                List<RerankScore> scores = modelClient.rerank(rerankModel, query, docs, docs.size());
                if (scores == null || scores.isEmpty()) {
                    throw new IllegalStateException("Rerank 模型返回空结果");
                }
                allCandidates = applyRerankScores(fused, scores, rerankModel.scoreThreshold(), effectiveTopN);
            } catch (Exception ex) {
                rerankDegraded = true;
                degradeReasons.add("Rerank 重排降级: " + safeMessage(ex));
                allCandidates = buildRrfOnlyResults(fused, effectiveTopN);
            }
        }

        List<RetrievedChunk> keptChunks = allCandidates.stream().filter(RetrievedChunk::kept).toList();
        String degradeReason = degradeReasons.isEmpty() ? null : String.join("；", degradeReasons);
        return new RetrievalResult(keptChunks, allCandidates, vectorDegraded, rerankDegraded, degradeReason, elapsedMs(startNano));
    }

    private List<List<Double>> embedInBatches(RuntimeModel model, List<String> texts) {
        List<List<Double>> result = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += EMBED_BATCH_SIZE) {
            int end = Math.min(texts.size(), start + EMBED_BATCH_SIZE);
            List<String> batch = texts.subList(start, end);
            List<List<Double>> vecs = modelClient.embed(model, batch);
            if (vecs.size() != batch.size()) {
                throw new IllegalStateException("Embedding 返回向量数量与请求切片数量不匹配");
            }
            result.addAll(vecs);
        }
        return result;
    }

    private static List<ChunkDraft> buildTextOnlyDrafts(List<String> texts, Long modelId) {
        List<ChunkDraft> drafts = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            drafts.add(new ChunkDraft(i, text, estimateTokenCount(text), modelId, null, null));
        }
        return drafts;
    }

    private static boolean matchesScope(StoredChunk chunk, String scopeType, Long scopeId) {
        if ("GLOBAL".equals(chunk.scopeType())) {
            return true;
        }
        if ("GLOBAL".equals(scopeType)) {
            return false;
        }
        return scopeType.equals(chunk.scopeType())
                && (scopeId == null || Objects.equals(scopeId, chunk.scopeId()));
    }

    private static List<Candidate> fuseWithRrf(
            Map<Long, StoredChunk> chunkById,
            Map<Long, Double> bm25Scores,
            Map<Long, Integer> bm25Ranks,
            Map<Long, Double> vectorScores,
            Map<Long, Integer> vectorRanks) {
        List<Candidate> all = new ArrayList<>(chunkById.size());
        for (Map.Entry<Long, StoredChunk> entry : chunkById.entrySet()) {
            long cid = entry.getKey();
            double rrf = 0.0;
            Integer bRank = bm25Ranks.get(cid);
            if (bRank != null) {
                rrf += 1.0 / (RRF_K + bRank);
            }
            Integer vRank = vectorRanks.get(cid);
            if (vRank != null) {
                rrf += 1.0 / (RRF_K + vRank);
            }
            all.add(new Candidate(
                    entry.getValue(),
                    bm25Scores.getOrDefault(cid, 0.0),
                    vectorScores.getOrDefault(cid, 0.0),
                    rrf));
        }
        all.sort(Comparator.comparingDouble(Candidate::rrfScore).reversed()
                .thenComparing(Comparator.<Candidate>comparingDouble(c -> Math.max(c.bm25Score(), c.vectorScore())).reversed())
                .thenComparingLong(c -> c.chunk().id()));

        List<Candidate> selected = new ArrayList<>(Math.min(RRF_CANDIDATE_LIMIT, all.size()));
        List<Candidate> overflow = new ArrayList<>();
        Map<Long, Integer> perItemCount = new HashMap<>();

        for (Candidate candidate : all) {
            if (selected.size() >= RRF_CANDIDATE_LIMIT) {
                break;
            }
            long itemId = candidate.chunk().itemId();
            int count = perItemCount.getOrDefault(itemId, 0);
            if (count < MAX_CHUNKS_PER_ITEM) {
                selected.add(candidate);
                perItemCount.put(itemId, count + 1);
            } else {
                overflow.add(candidate);
            }
        }
        for (Candidate extra : overflow) {
            if (selected.size() >= RRF_CANDIDATE_LIMIT) {
                break;
            }
            selected.add(extra);
        }
        return selected;
    }

    private static List<RetrievedChunk> buildRrfOnlyResults(List<Candidate> fused, int effectiveTopN) {
        List<RetrievedChunk> out = new ArrayList<>(fused.size());
        for (int i = 0; i < fused.size(); i++) {
            out.add(toRetrievedChunk(fused.get(i), null, i < effectiveTopN));
        }
        return List.copyOf(out);
    }

    private static List<RetrievedChunk> applyRerankScores(
            List<Candidate> fused,
            List<RerankScore> scores,
            double threshold,
            int effectiveTopN) {
        Map<Integer, Double> scoreByIndex = new HashMap<>();
        if (scores != null) {
            for (RerankScore rs : scores) {
                scoreByIndex.putIfAbsent(rs.index(), rs.score());
            }
        }
        record Ranked(Candidate candidate, Double rerankScore) {}
        List<Ranked> ranked = new ArrayList<>(fused.size());
        for (int i = 0; i < fused.size(); i++) {
            ranked.add(new Ranked(fused.get(i), scoreByIndex.get(i)));
        }
        ranked.sort((a, b) -> {
            if (a.rerankScore() == null && b.rerankScore() == null) {
                return Double.compare(b.candidate().rrfScore(), a.candidate().rrfScore());
            }
            if (a.rerankScore() == null) {
                return 1;
            }
            if (b.rerankScore() == null) {
                return -1;
            }
            int cmp = Double.compare(b.rerankScore(), a.rerankScore());
            return cmp != 0 ? cmp : Double.compare(b.candidate().rrfScore(), a.candidate().rrfScore());
        });

        List<RetrievedChunk> out = new ArrayList<>(ranked.size());
        int keptCount = 0;
        for (Ranked r : ranked) {
            boolean passes = r.rerankScore() != null
                    && r.rerankScore() >= threshold
                    && keptCount < effectiveTopN;
            if (passes) {
                keptCount++;
            }
            out.add(toRetrievedChunk(r.candidate(), r.rerankScore(), passes));
        }
        return List.copyOf(out);
    }

    private static RetrievedChunk toRetrievedChunk(Candidate c, Double rerankScore, boolean kept) {
        StoredChunk s = c.chunk();
        return new RetrievedChunk(
                s.id(),
                s.itemId(),
                s.itemType(),
                s.title(),
                s.scopeType(),
                s.scopeName(),
                s.chunkText(),
                c.bm25Score(),
                c.vectorScore(),
                c.rrfScore(),
                rerankScore,
                kept);
    }

    private static int resolveEffectiveTopN(Integer requestedTopN, RuntimeModel rerankModel) {
        if (requestedTopN != null && requestedTopN > 0) {
            return Math.min(50, requestedTopN);
        }
        if (rerankModel != null && rerankModel.topN() > 0) {
            return rerankModel.topN();
        }
        return DEFAULT_TOP_N;
    }

    private static int estimateTokenCount(String text) {
        return text == null ? 0 : SparseBm25Retriever.tokenize(text).size();
    }

    private static int elapsedMs(long startNano) {
        return (int) Math.max(1L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private static String safeMessage(Throwable ex) {
        String msg = ex.getMessage();
        return (msg == null || msg.isBlank()) ? ex.getClass().getSimpleName() : msg;
    }

    private record Candidate(StoredChunk chunk, double bm25Score, double vectorScore, double rrfScore) {}
}
