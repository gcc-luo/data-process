package com.example.governance.askdata.rag;

import com.example.governance.askdata.knowledge.AskDataKnowledgeModels.StoredChunk;
import com.example.governance.askdata.rag.VectorIndexStore.ScoredChunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** BM25 sparse retriever supporting CJK unigrams/bigrams and lowercase ASCII alphanumeric tokens. */
public final class SparseBm25Retriever {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private SparseBm25Retriever() {}

    public static List<ScoredChunk> search(String query, List<StoredChunk> corpus, int topK) {
        if (query == null || query.isBlank() || corpus == null || corpus.isEmpty() || topK <= 0) {
            return List.of();
        }
        Set<String> queryTerms = new LinkedHashSet<>(tokenize(query));
        if (queryTerms.isEmpty()) {
            return List.of();
        }

        int docCount = corpus.size();
        List<DocStats> docs = new ArrayList<>(docCount);
        Map<String, Integer> df = new HashMap<>();
        long totalLen = 0L;

        for (StoredChunk chunk : corpus) {
            List<String> tokens = tokenize(chunk.chunkText());
            int dl = tokens.size();
            totalLen += dl;
            Map<String, Integer> tf = new HashMap<>();
            for (String token : tokens) {
                if (queryTerms.contains(token)) {
                    tf.merge(token, 1, Integer::sum);
                }
            }
            for (String matchedTerm : tf.keySet()) {
                df.merge(matchedTerm, 1, Integer::sum);
            }
            docs.add(new DocStats(chunk, dl, tf));
        }

        double avgdl = totalLen / (double) docCount;
        if (avgdl <= 0.0) {
            return List.of();
        }

        List<ScoredChunk> scored = new ArrayList<>();
        for (DocStats doc : docs) {
            if (doc.tf().isEmpty()) {
                continue;
            }
            double score = 0.0;
            for (Map.Entry<String, Integer> entry : doc.tf().entrySet()) {
                int termDf = df.getOrDefault(entry.getKey(), 0);
                double idf = Math.log(1.0 + (docCount - termDf + 0.5) / (termDf + 0.5));
                double tf = entry.getValue();
                double denom = tf + K1 * (1.0 - B + B * (doc.dl() / avgdl));
                score += idf * (tf * (K1 + 1.0)) / denom;
            }
            if (score > 0.0) {
                scored.add(new ScoredChunk(doc.chunk(), score));
            }
        }

        scored.sort(Comparator.comparingDouble(ScoredChunk::score)
                .reversed()
                .thenComparingLong(sc -> sc.chunk().id()));
        return scored.size() <= topK ? List.copyOf(scored) : List.copyOf(scored.subList(0, topK));
    }

    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder asciiBuf = new StringBuilder();
        String prevCjk = null;

        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);

            if (isAsciiAlnum(cp)) {
                asciiBuf.append((char) Character.toLowerCase(cp));
                prevCjk = null;
                continue;
            }
            flushAscii(asciiBuf, tokens);

            if (isCjk(cp)) {
                String cur = new String(Character.toChars(cp));
                tokens.add(cur);
                if (prevCjk != null) {
                    tokens.add(prevCjk + cur);
                }
                prevCjk = cur;
            } else {
                prevCjk = null;
            }
        }
        flushAscii(asciiBuf, tokens);
        return tokens;
    }

    private static void flushAscii(StringBuilder asciiBuf, List<String> tokens) {
        if (!asciiBuf.isEmpty()) {
            tokens.add(asciiBuf.toString());
            asciiBuf.setLength(0);
        }
    }

    private static boolean isAsciiAlnum(int cp) {
        return (cp >= 'a' && cp <= 'z')
                || (cp >= 'A' && cp <= 'Z')
                || (cp >= '0' && cp <= '9');
    }

    private static boolean isCjk(int cp) {
        return Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;
    }

    private record DocStats(StoredChunk chunk, int dl, Map<String, Integer> tf) {}
}
