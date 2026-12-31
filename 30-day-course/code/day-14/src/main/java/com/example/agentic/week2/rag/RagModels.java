package com.example.agentic.week2.rag;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Core RAG domain models, recursive overlap chunker, and SHA-256 deduplication hash.
 */
public final class RagModels {

    private RagModels() {}

    public record PolicyDocument(
            String docId,
            String tenantId,
            Set<String> allowedRoles,
            String title,
            String content
    ) {}

    public record DocumentChunk(
            String chunkId,
            String docId,
            String tenantId,
            Set<String> allowedRoles,
            String contentHash,
            String text,
            float[] embedding
    ) {}

    public record ScoredChunk(DocumentChunk chunk, double score, String source) {}

    public record GroundedAnswer(
            String answer,
            boolean abstained,
            List<String> verifiedCitations,
            List<String> rejectedCitations
    ) {}

    public static List<DocumentChunk> chunkDocument(
            PolicyDocument doc,
            int maxChars,
            int overlapChars,
            EmbeddingPort embeddingPort) {
        if (maxChars <= overlapChars || maxChars < 20) {
            throw new IllegalArgumentException("maxChars must be >= 20 and strictly greater than overlapChars");
        }
        String normalized = doc.content().replaceAll("\\r\\n?", "\n").trim();
        List<DocumentChunk> chunks = new ArrayList<>();
        int start = 0;
        int index = 0;

        while (start < normalized.length()) {
            int end = Math.min(normalized.length(), start + maxChars);
            if (end < normalized.length()) {
                int lastSpace = normalized.lastIndexOf(' ', end);
                if (lastSpace > start + (maxChars / 2)) {
                    end = lastSpace;
                }
            }
            String piece = normalized.substring(start, end).trim();
            if (!piece.isEmpty()) {
                String chunkId = doc.docId() + "#c" + index;
                String hash = sha256(doc.tenantId() + "|" + piece);
                chunks.add(new DocumentChunk(
                        chunkId, doc.docId(), doc.tenantId(), Set.copyOf(doc.allowedRoles()),
                        hash, piece, embeddingPort.embed(piece)));
                index++;
            }
            if (end >= normalized.length()) {
                break;
            }
            start = Math.max(end - overlapChars, start + 1);
        }
        return chunks;
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    public static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    @FunctionalInterface
    public interface EmbeddingPort {
        float[] embed(String text);
    }
}
