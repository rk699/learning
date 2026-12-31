package com.example.agentic.week2.rag;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-tenant Hybrid RAG engine combining:
 * 1. SHA-256 deduplicated chunk ingestion
 * 2. Mandatory tenantId + role ACL pre-filtering (zero cross-tenant leakage!)
 * 3. Dense cosine similarity + lexical overlap ranking fused via Reciprocal Rank Fusion (RRF)
 * 4. Post-LLM citation verification + abstention threshold
 */
@Component
public class HybridPolicyStore {

    private static final int RRF_K = 60;
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9\\-]+");
    private static final Pattern CITATION_PATTERN = Pattern.compile("\\[([A-Za-z0-9_\\-]+#c\\d+)]");

    private final Map<String, RagModels.DocumentChunk> chunksById = new ConcurrentHashMap<>();
    private final Set<String> seenHashes = ConcurrentHashMap.newKeySet();

    public int ingest(RagModels.PolicyDocument doc, int maxChars, int overlapChars, RagModels.EmbeddingPort embedder) {
        int added = 0;
        for (RagModels.DocumentChunk chunk : RagModels.chunkDocument(doc, maxChars, overlapChars, embedder)) {
            if (seenHashes.add(chunk.contentHash())) {
                chunksById.put(chunk.chunkId(), chunk);
                added++;
            }
        }
        return added;
    }

    public List<RagModels.ScoredChunk> hybridSearch(
            String tenantId,
            String callerRole,
            String query,
            float[] queryEmbedding,
            int topK,
            double minDenseThreshold) {

        List<RagModels.DocumentChunk> authorized = chunksById.values().stream()
                .filter(c -> c.tenantId().equals(tenantId) && c.allowedRoles().contains(callerRole))
                .toList();

        if (authorized.isEmpty()) {
            return List.of();
        }

        List<RagModels.ScoredChunk> denseRanked = authorized.stream()
                .map(c -> new RagModels.ScoredChunk(c, RagModels.cosineSimilarity(queryEmbedding, c.embedding()), "dense"))
                .filter(s -> s.score() >= minDenseThreshold)
                .sorted(Comparator.comparingDouble(RagModels.ScoredChunk::score).reversed())
                .toList();

        Set<String> queryTerms = tokenize(query);
        List<RagModels.ScoredChunk> lexicalRanked = authorized.stream()
                .map(c -> new RagModels.ScoredChunk(c, lexicalOverlapScore(queryTerms, c.text()), "lexical"))
                .filter(s -> s.score() > 0.0)
                .sorted(Comparator.comparingDouble(RagModels.ScoredChunk::score).reversed())
                .toList();

        // Reciprocal Rank Fusion: score(d) = sum(1 / (K + rank_i))
        Map<String, Double> rrfScores = new HashMap<>();
        Map<String, RagModels.DocumentChunk> chunkIndex = new LinkedHashMap<>();

        for (int i = 0; i < denseRanked.size(); i++) {
            RagModels.DocumentChunk chunk = denseRanked.get(i).chunk();
            chunkIndex.put(chunk.chunkId(), chunk);
            rrfScores.merge(chunk.chunkId(), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        for (int i = 0; i < lexicalRanked.size(); i++) {
            RagModels.DocumentChunk chunk = lexicalRanked.get(i).chunk();
            chunkIndex.put(chunk.chunkId(), chunk);
            rrfScores.merge(chunk.chunkId(), 1.0 / (RRF_K + i + 1), Double::sum);
        }

        return rrfScores.entrySet().stream()
                .map(e -> new RagModels.ScoredChunk(chunkIndex.get(e.getKey()), e.getValue(), "rrf"))
                .sorted(Comparator.comparingDouble(RagModels.ScoredChunk::score).reversed())
                .limit(topK)
                .toList();
    }

    public RagModels.GroundedAnswer verifyCitationsAndAbstain(
            String rawModelAnswer,
            List<RagModels.ScoredChunk> retrievedChunks) {
        if (retrievedChunks.isEmpty()) {
            return new RagModels.GroundedAnswer(
                    "Insufficient authorized policy evidence to answer this question.",
                    true, List.of(), List.of());
        }
        Set<String> allowedIds = new HashSet<>();
        for (RagModels.ScoredChunk scored : retrievedChunks) {
            allowedIds.add(scored.chunk().chunkId());
        }

        List<String> verified = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        Matcher matcher = CITATION_PATTERN.matcher(rawModelAnswer == null ? "" : rawModelAnswer);
        while (matcher.find()) {
            String citedId = matcher.group(1);
            if (allowedIds.contains(citedId)) {
                if (!verified.contains(citedId)) {
                    verified.add(citedId);
                }
            } else if (!rejected.contains(citedId)) {
                rejected.add(citedId);
            }
        }

        if (verified.isEmpty()) {
            return new RagModels.GroundedAnswer(
                    "Response withheld because no valid source citation from authorized policy chunks was provided.",
                    true, List.of(), rejected);
        }
        return new RagModels.GroundedAnswer(rawModelAnswer, false, verified, rejected);
    }

    private static double lexicalOverlapScore(Set<String> queryTerms, String text) {
        if (queryTerms.isEmpty()) {
            return 0.0;
        }
        Set<String> docTerms = tokenize(text);
        long matches = queryTerms.stream().filter(docTerms::contains).count();
        return (double) matches / queryTerms.size();
    }

    private static Set<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        return new HashSet<>(Arrays.stream(TOKEN_SPLIT.split(text.toLowerCase(Locale.ROOT)))
                .filter(tok -> tok.length() >= 2)
                .toList());
    }
}
