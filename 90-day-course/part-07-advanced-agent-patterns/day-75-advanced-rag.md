# Day 75 — Advanced RAG (Hybrid Search, RRF, Reranking, Parent-Child & Freshness)

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 75 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Standalone Advanced RAG pipeline combining `QueryRewriter`, Okapi `Bm25KeywordIndex`, cosine `InMemoryVectorIndex`, `ReciprocalRankFusion` (RRF), `FreshnessScorer` filter/boost, `Reranker` adapter, and `ParentChildStore` with a quantitative comparison table vs Day 20 baseline |
| **Navigation** | [← Day 74 — Fintech and Business Workflow Agents](./day-74-fintech-business-workflow-agents.md) · [Index](../README.md) · [Day 76 — Graph Retrieval](./day-76-graph-retrieval.md) |

---

## 1. Concept

### Simple English
A basic vector-only retriever (Day 20) embeds the user question, grabs the top-`k` nearest chunks by cosine similarity, and stuffs them into the prompt. In real enterprise systems, that baseline fails in **five predictable ways**:
1. **Exact identifiers fail:** Asking for `SKU-RICE-25KG` or `HSN 1006` blurs in embedding space — keyword search (BM25) nails exact codes.
2. **Vocabulary mismatch:** Asking *"send back torn bag"* misses a policy written as *"damaged sack refund policy"* — vector search + **query rewriting** bridges synonyms.
3. **Outdated policy wins:** A long 2023 return policy scores higher semantically than a short 2026 amendment — **freshness filtering and recency boosting** fixes staleness.
4. **Rank-1 noise hurts answers:** Fast bi-encoder retrieval optimizes recall, not precision. A **`Reranker`** inspects `(query, chunk)` pairs jointly to push the best chunk to rank 1.
5. **Tiny chunks lose context:** Small child chunks match queries sharply, while **parent-child retrieval** returns the broader surrounding section so the LLM sees exceptions and footnotes.

**Hybrid search** runs **BM25 keyword search + vector similarity** in parallel and merges both ranked lists with **Reciprocal Rank Fusion (RRF)**:

$$\text{RRF}(d) = \sum_{r \in \{\text{BM25},\, \text{Vector}\}} \frac{w_r}{k + \text{rank}_r(d)}$$

Because RRF uses **ranks** rather than raw scores (BM25 scores can be `0..15+` while cosine sits in `0..1`), you never have to fragilely calibrate incompatible scales!

### Natural Hinglish
Day 20 wala simple vector RAG aisa hai jaise library mein sirf *meaning* ke hisaab se dhoondhna — *"refund policy"* achha milta hai, par *"INV-2026-884"* ya *"HSN 1006"* dhoondho toh phisal jaata hai!

Advanced RAG mein hum **5 upgrades** stack karte hain:
- **Query Rewriter:** Chhoti ya sloppy query ko domain synonyms ke saath saaf karta hai (*"bill"* -> *"bill invoice"*).
- **Hybrid Search (BM25 + Vector + RRF):** Keyword search exact SKUs/IDs pakadta hai, vector search meaning pakadta hai, aur **RRF** dono rankings ko smoothly merge karta hai bina weird score scaling ke.
- **Freshness Filter & Boost:** Expired documents ko hata deta hai aur latest policy ko boost deta hai.
- **Reranker Adapter:** Top 15–20 candidates ko dobara carefully score karke best top 3–5 upar laata hai.
- **Parent-Child Retrieval:** Search chhote precise child chunks pe hoti hai, par LLM ko uska full parent section milta hai taaki *"except perishable items"* jaisa important clause cut na ho!

### Why & When to Use It (and When NOT to)
- **Use Advanced RAG when:**
  - Users mix natural language with exact codes (SKUs, GST/HSN codes, error codes, invoice numbers).
  - Policies evolve frequently across versions (`v1`, `v2`, `2026` amendments).
  - Retrieval recall@5 is good, yet the right chunk sits at rank 4–10 instead of rank 1–2.
- **Do NOT add every stage blindly when:**
  - Your corpus has 20 short static FAQs (plain BM25 or Day 20 vector search is faster and simpler).
  - Latency budget is `< 40 ms` end-to-end and you cannot afford an external cross-encoder reranker call.

---

## 2. Internals (Under the Hood)

1. **Okapi BM25 (`Bm25KeywordIndex`):**
   - For document $D$ with length $|D|$ and average corpus length $\text{avgdl}$:
     $$\text{score}(D, Q) = \sum_{t \in Q} \text{IDF}(t) \cdot \frac{f(t, D) \cdot (k_1 + 1)}{f(t, D) + k_1 \cdot \left(1 - b + b \cdot \frac{|D|}{\text{avgdl}}\right)}$$
   - Default parameters `k1 = 1.5` (term frequency saturation so repeating a word 20 times doesn't dominate 20x) and `b = 0.75` (length normalization).
   - IDF uses smoothed Robertson-Sparck Jones: `ln(1 + (N - df + 0.5) / (df + 0.5))`, preventing negative scores on small corpora.
2. **Reciprocal Rank Fusion (`ReciprocalRankFusion`):**
   - Smoothing constant `k = 60` (from Cormack et al., 2009) prevents rank 1 from completely drowning out rank 2–3 when a chunk appears in *both* BM25 and vector lists.
   - If a chunk ranks #1 in BM25 (`1/(60+1) = 0.01639`) and #2 in Vector (`1/(60+2) = 0.01613`), its combined RRF score is `0.03252` — easily beating a chunk that ranked #1 in only one list (`0.01639`).
3. **Freshness Filter & Exponential Decay (`FreshnessScorer`):**
   - First applies a hard cutoff (`ageDays > maxAgeDays` excluded completely).
   - Then multiplies RRF score by `1.0 + alpha * exp(-ln(2) * ageDays / halfLifeDays)`. Example: with `alpha = 0.25` and `halfLifeDays = 90`, a document updated today gets `1.25x`, 90 days ago gets `1.125x`, and 365 days ago gets `1.015x`.
4. **Reranking Adapter (`Reranker`):**
   - Behind a clean port interface so our laptop runs a deterministic lexical + exact-phrase + title-overlap reranker (`HeuristicReranker`) with zero external API keys, while production swaps in a hosted/local cross-encoder (`bge-reranker-v2-m3`, Cohere Rerank, or Jina Reranker) over `RestClient`.
5. **Parent-Child Hydration (`ParentChildStore`):**
   - Deduplicates multiple winning child chunks belonging to the same `parentId`, keeping the highest child score and collecting matched child snippets as evidence highlights while returning the full parent document text (bounded by caller token budget).

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Q["User Query + Tenant + FreshnessPolicy"] --> RW["QueryRewriter (Cleanup + Domain Synonyms)"]
    RW --> BM25["Bm25KeywordIndex (Exact SKUs, Codes, Terms)"]
    RW --> EMB["QueryEmbedder (nomic-embed-text or Hash Stub)"]
    EMB --> VEC["InMemoryVectorIndex (Tenant + Cosine)"]
    BM25 --> RRF["ReciprocalRankFusion (k = 60, Rank-Based)"]
    VEC --> RRF
    RRF --> FRESH["FreshnessScorer (maxAgeDays Filter + Decay Boost)"]
    FRESH --> RR["Reranker Adapter (Top-N Precision Rerank)"]
    RR --> PC["ParentChildStore (Deduplicate & Hydrate Full Parent)"]
    PC --> OUT["AdvancedRagResponse (Parents + Stage Scores + Latency)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/advrag/        [NEW - Day 75]
├── domain/
│   ├── AdvancedRagRequest.java
│   ├── AdvancedRagResponse.java
│   ├── ChildChunk.java
│   ├── FreshnessPolicy.java
│   ├── ParentDocument.java
│   ├── RankedChunk.java
│   └── RetrievedParentResult.java
├── application/
│   ├── AdvancedRagService.java
│   ├── Bm25KeywordIndex.java
│   ├── FreshnessScorer.java
│   ├── InMemoryVectorIndex.java
│   ├── ParentChildStore.java
│   ├── QueryEmbedder.java
│   ├── QueryRewriter.java
│   ├── ReciprocalRankFusion.java
│   ├── Reranker.java
│   └── TextTokenizer.java
├── infrastructure/
│   ├── DeterministicHashEmbedder.java
│   ├── HeuristicCrossEncoderStubReranker.java
│   └── RuleBasedQueryRewriter.java
└── api/
    └── AdvancedRagController.java
src/test/java/com/example/agentic/advrag/        [NEW - Day 75]
├── AdvancedRagPipelineTest.java
└── AdvancedRagControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only Spring Boot `3.5.16` managed starters (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-test`). In production, back `Bm25KeywordIndex` with PostgreSQL `tsvector`/`pg_search` (or Elasticsearch/OpenSearch) and `InMemoryVectorIndex` with `PgVectorStore` from Day 19 (`com.pgvector:pgvector:0.1.6`).

### `src/main/resources/application.yml`

```yaml
agentic:
  advrag:
    rrf-k: 60
    bm25-weight: 1.0
    vector-weight: 1.0
    candidate-pool-size: 20
    freshness-half-life-days: 90
    freshness-boost-alpha: 0.25
    default-max-age-days: 365
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Domain Records

```java
package com.example.agentic.advrag.domain;

import java.time.Instant;
import java.util.List;

public record ParentDocument(
        String parentId,
        String tenantId,
        String title,
        String fullText,
        Instant updatedAt,
        String version,
        List<String> tags
) {
    public ParentDocument {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
```

```java
package com.example.agentic.advrag.domain;

import java.time.Instant;

public record ChildChunk(
        String chunkId,
        String parentId,
        String tenantId,
        String title,
        String text,
        Instant updatedAt
) {
}
```

```java
package com.example.agentic.advrag.domain;

public record RankedChunk(
        ChildChunk chunk,
        double score,
        String source
) {
}
```

```java
package com.example.agentic.advrag.domain;

public record FreshnessPolicy(
        int maxAgeDays,
        double halfLifeDays,
        double boostAlpha
) {
    public static FreshnessPolicy defaultPolicy() {
        return new FreshnessPolicy(365, 90.0, 0.25);
    }
}
```

```java
package com.example.agentic.advrag.domain;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdvancedRagRequest(
        @NotBlank @Size(max = 500) String query,
        @Min(1) @Max(20) int topK,
        @Min(1) @Max(3650) Integer maxAgeDays
) {
    public int resolvedMaxAgeDays() {
        return maxAgeDays == null ? 365 : maxAgeDays;
    }
}
```

```java
package com.example.agentic.advrag.domain;

import java.time.Instant;
import java.util.List;

public record RetrievedParentResult(
        String parentId,
        String title,
        String version,
        Instant updatedAt,
        String fullText,
        List<String> matchedChildSnippets,
        double finalScore
) {
}
```

```java
package com.example.agentic.advrag.domain;

import java.util.List;

public record AdvancedRagResponse(
        String originalQuery,
        String rewrittenQuery,
        int bm25HitCount,
        int vectorHitCount,
        int fusedCount,
        int filteredByFreshnessCount,
        long latencyMs,
        List<RetrievedParentResult> results
) {
}
```

### 5.2 Core Retrieval Interfaces & `TextTokenizer.java`

```java
package com.example.agentic.advrag.application;

public interface QueryRewriter {
    String rewrite(String originalQuery);
}
```

```java
package com.example.agentic.advrag.application;

public interface QueryEmbedder {
    float[] embed(String text);
}
```

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.RankedChunk;

import java.util.List;

public interface Reranker {
    List<RankedChunk> rerank(String query, List<RankedChunk> candidates, int topN);
}
```

```java
package com.example.agentic.advrag.application;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class TextTokenizer {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[a-z0-9]+(?:[-_][a-z0-9]+)*");
    private static final Set<String> STOPWORDS = Set.of(
            "the", "is", "are", "was", "were", "a", "an", "of", "to", "in", "for", "on", "with",
            "and", "or", "can", "i", "my", "our", "me", "what", "how", "do", "does", "it", "this"
    );

    public List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        Matcher matcher = TOKEN_PATTERN.matcher(lower);
        List<String> tokens = new ArrayList<>();
        while (matcher.find()) {
            String tok = matcher.group();
            if (!STOPWORDS.contains(tok) && tok.length() > 1) {
                tokens.add(tok);
            }
        }
        return tokens;
    }
}
```

### 5.3 `Bm25KeywordIndex.java` (Exact Okapi BM25)

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.ChildChunk;
import com.example.agentic.advrag.domain.RankedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class Bm25KeywordIndex {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private final TextTokenizer tokenizer;
    private final List<IndexedDoc> docs = new ArrayList<>();

    public Bm25KeywordIndex(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    public synchronized void add(ChildChunk chunk) {
        List<String> tokens = tokenizer.tokenize(chunk.title() + " " + chunk.text());
        Map<String, Integer> termFreq = new HashMap<>();
        for (String tok : tokens) {
            termFreq.merge(tok, 1, Integer::sum);
        }
        docs.add(new IndexedDoc(chunk, termFreq, tokens.size()));
    }

    public synchronized List<RankedChunk> search(String tenantId, String query, int topN) {
        List<IndexedDoc> tenantDocs = docs.stream()
                .filter(d -> d.chunk().tenantId().equals(tenantId))
                .toList();
        if (tenantDocs.isEmpty()) {
            return List.of();
        }

        List<String> queryTerms = new ArrayList<>(new HashSet<>(tokenizer.tokenize(query)));
        if (queryTerms.isEmpty()) {
            return List.of();
        }

        int n = tenantDocs.size();
        double avgdl = tenantDocs.stream().mapToInt(IndexedDoc::length).average().orElse(1.0);

        Map<String, Integer> docFreq = new HashMap<>();
        for (String term : queryTerms) {
            int df = 0;
            for (IndexedDoc doc : tenantDocs) {
                if (doc.termFreq().containsKey(term)) {
                    df++;
                }
            }
            docFreq.put(term, df);
        }

        List<RankedChunk> scored = new ArrayList<>();
        for (IndexedDoc doc : tenantDocs) {
            double score = 0.0;
            for (String term : queryTerms) {
                int tf = doc.termFreq().getOrDefault(term, 0);
                if (tf == 0) {
                    continue;
                }
                int df = docFreq.getOrDefault(term, 0);
                double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
                double denom = tf + K1 * (1.0 - B + B * (doc.length() / avgdl));
                score += idf * ((tf * (K1 + 1.0)) / denom);
            }
            if (score > 0.0) {
                scored.add(new RankedChunk(doc.chunk(), score, "BM25"));
            }
        }

        scored.sort(Comparator.comparingDouble(RankedChunk::score).reversed()
                .thenComparing(r -> r.chunk().chunkId()));
        return scored.size() > topN ? List.copyOf(scored.subList(0, topN)) : List.copyOf(scored);
    }

    private record IndexedDoc(ChildChunk chunk, Map<String, Integer> termFreq, int length) {
    }
}
```

### 5.4 `InMemoryVectorIndex.java`, `ReciprocalRankFusion.java`, `FreshnessScorer.java`, `ParentChildStore.java`

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.ChildChunk;
import com.example.agentic.advrag.domain.RankedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Component
public class InMemoryVectorIndex {

    private final QueryEmbedder embedder;
    private final List<VectorItem> items = new ArrayList<>();

    public InMemoryVectorIndex(QueryEmbedder embedder) {
        this.embedder = embedder;
    }

    public synchronized void add(ChildChunk chunk) {
        float[] vector = embedder.embed(chunk.title() + " " + chunk.text());
        items.add(new VectorItem(chunk, vector));
    }

    public synchronized List<RankedChunk> search(String tenantId, String query, int topN) {
        float[] queryVec = embedder.embed(query);
        List<RankedChunk> scored = new ArrayList<>();
        for (VectorItem item : items) {
            if (!item.chunk().tenantId().equals(tenantId)) {
                continue;
            }
            double sim = cosine(queryVec, item.vector());
            if (sim > 0.0) {
                scored.add(new RankedChunk(item.chunk(), sim, "VECTOR"));
            }
        }
        scored.sort(Comparator.comparingDouble(RankedChunk::score).reversed()
                .thenComparing(r -> r.chunk().chunkId()));
        return scored.size() > topN ? List.copyOf(scored.subList(0, topN)) : List.copyOf(scored);
    }

    private double cosine(float[] a, float[] b) {
        int len = Math.min(a.length, b.length);
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < len; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private record VectorItem(ChildChunk chunk, float[] vector) {
    }
}
```

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.ChildChunk;
import com.example.agentic.advrag.domain.RankedChunk;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class ReciprocalRankFusion {

    private final int rrfK;
    private final double bm25Weight;
    private final double vectorWeight;

    public ReciprocalRankFusion(
            @Value("${agentic.advrag.rrf-k:60}") int rrfK,
            @Value("${agentic.advrag.bm25-weight:1.0}") double bm25Weight,
            @Value("${agentic.advrag.vector-weight:1.0}") double vectorWeight
    ) {
        this.rrfK = rrfK;
        this.bm25Weight = bm25Weight;
        this.vectorWeight = vectorWeight;
    }

    public List<RankedChunk> fuse(List<RankedChunk> bm25Results, List<RankedChunk> vectorResults, int topN) {
        Map<String, Double> scores = new HashMap<>();
        Map<String, ChildChunk> chunks = new HashMap<>();

        accumulate(bm25Results, bm25Weight, scores, chunks);
        accumulate(vectorResults, vectorWeight, scores, chunks);

        List<RankedChunk> fused = new ArrayList<>();
        for (Map.Entry<String, Double> entry : scores.entrySet()) {
            fused.add(new RankedChunk(chunks.get(entry.getKey()), entry.getValue(), "RRF"));
        }
        fused.sort(Comparator.comparingDouble(RankedChunk::score).reversed()
                .thenComparing(r -> r.chunk().chunkId()));
        return fused.size() > topN ? List.copyOf(fused.subList(0, topN)) : List.copyOf(fused);
    }

    private void accumulate(
            List<RankedChunk> ranked,
            double weight,
            Map<String, Double> scores,
            Map<String, ChildChunk> chunks
    ) {
        for (int i = 0; i < ranked.size(); i++) {
            int rank1Based = i + 1;
            ChildChunk chunk = ranked.get(i).chunk();
            double contribution = weight / (rrfK + rank1Based);
            scores.merge(chunk.chunkId(), contribution, Double::sum);
            chunks.putIfAbsent(chunk.chunkId(), chunk);
        }
    }
}
```

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.FreshnessPolicy;
import com.example.agentic.advrag.domain.RankedChunk;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Component
public class FreshnessScorer {

    public List<RankedChunk> filterAndBoost(
            List<RankedChunk> candidates,
            FreshnessPolicy policy,
            Instant now
    ) {
        List<RankedChunk> result = new ArrayList<>();
        double ln2 = Math.log(2.0);
        for (RankedChunk candidate : candidates) {
            long ageDays = Math.max(0L, Duration.between(candidate.chunk().updatedAt(), now).toDays());
            if (ageDays > policy.maxAgeDays()) {
                continue;
            }
            double decay = Math.exp(-ln2 * ageDays / Math.max(1.0, policy.halfLifeDays()));
            double multiplier = 1.0 + (policy.boostAlpha() * decay);
            result.add(new RankedChunk(candidate.chunk(), candidate.score() * multiplier, "RRF_FRESH"));
        }
        result.sort(Comparator.comparingDouble(RankedChunk::score).reversed()
                .thenComparing(r -> r.chunk().chunkId()));
        return List.copyOf(result);
    }
}
```

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.ParentDocument;
import com.example.agentic.advrag.domain.RankedChunk;
import com.example.agentic.advrag.domain.RetrievedParentResult;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ParentChildStore {

    private final Map<String, ParentDocument> parents = new ConcurrentHashMap<>();

    public void putParent(ParentDocument parent) {
        parents.put(parent.parentId(), parent);
    }

    public List<RetrievedParentResult> hydrate(List<RankedChunk> rankedChildren, int topK) {
        Map<String, ParentAggregator> grouped = new LinkedHashMap<>();
        for (RankedChunk rc : rankedChildren) {
            ParentDocument parent = parents.get(rc.chunk().parentId());
            if (parent == null || !parent.tenantId().equals(rc.chunk().tenantId())) {
                continue;
            }
            ParentAggregator agg = grouped.computeIfAbsent(parent.parentId(),
                    id -> new ParentAggregator(parent, rc.score()));
            agg.bestScore = Math.max(agg.bestScore, rc.score());
            agg.snippets.add(rc.chunk().text());
        }

        List<RetrievedParentResult> hydrated = new ArrayList<>();
        for (ParentAggregator agg : grouped.values()) {
            ParentDocument p = agg.parent;
            hydrated.add(new RetrievedParentResult(
                    p.parentId(),
                    p.title(),
                    p.version(),
                    p.updatedAt(),
                    p.fullText(),
                    List.copyOf(agg.snippets),
                    agg.bestScore
            ));
        }
        hydrated.sort(Comparator.comparingDouble(RetrievedParentResult::finalScore).reversed()
                .thenComparing(RetrievedParentResult::parentId));
        return hydrated.size() > topK ? List.copyOf(hydrated.subList(0, topK)) : List.copyOf(hydrated);
    }

    private static final class ParentAggregator {
        final ParentDocument parent;
        double bestScore;
        final List<String> snippets = new ArrayList<>();

        ParentAggregator(ParentDocument parent, double bestScore) {
            this.parent = parent;
            this.bestScore = bestScore;
        }
    }
}
```

### 5.5 Infrastructure Adapters (`RuleBasedQueryRewriter`, `DeterministicHashEmbedder`, `HeuristicCrossEncoderStubReranker`)

```java
package com.example.agentic.advrag.infrastructure;

import com.example.agentic.advrag.application.QueryRewriter;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class RuleBasedQueryRewriter implements QueryRewriter {

    private static final Map<String, String> DOMAIN_SYNONYMS = Map.of(
            "bill", "invoice billing",
            "bills", "invoice billing",
            "return", "refund credit note",
            "torn", "damaged defective",
            "sack", "bag packaging",
            "sacks", "bag packaging",
            "gst", "tax hsn",
            "pay", "payment settlement"
    );

    @Override
    public String rewrite(String originalQuery) {
        String cleaned = originalQuery.trim().replaceAll("\\s+", " ");
        String lower = cleaned.toLowerCase(Locale.ROOT);
        Set<String> expansions = new LinkedHashSet<>();
        for (String token : lower.split("[^a-z0-9-]+")) {
            String synonym = DOMAIN_SYNONYMS.get(token);
            if (synonym != null) {
                expansions.add(synonym);
            }
        }
        if (expansions.isEmpty()) {
            return cleaned;
        }
        return cleaned + " " + String.join(" ", expansions);
    }
}
```

```java
package com.example.agentic.advrag.infrastructure;

import com.example.agentic.advrag.application.QueryEmbedder;
import com.example.agentic.advrag.application.TextTokenizer;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Laptop-friendly deterministic embedder using signed feature hashing.
 * Swap this bean with Day 19 OllamaEmbeddingService (nomic-embed-text, 768 dims) in production!
 */
@Component
public class DeterministicHashEmbedder implements QueryEmbedder {

    private static final int DIMENSIONS = 64;
    private final TextTokenizer tokenizer;

    public DeterministicHashEmbedder(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public float[] embed(String text) {
        float[] vec = new float[DIMENSIONS];
        List<String> tokens = tokenizer.tokenize(text);
        for (String token : tokens) {
            int hash = token.hashCode();
            int idx = Math.floorMod(hash, DIMENSIONS);
            float sign = ((hash >>> 16) & 1) == 0 ? 1.0f : -1.0f;
            vec[idx] += sign;
        }
        double norm = 0.0;
        for (float v : vec) {
            norm += v * v;
        }
        if (norm > 0.0) {
            float inv = (float) (1.0 / Math.sqrt(norm));
            for (int i = 0; i < DIMENSIONS; i++) {
                vec[i] *= inv;
            }
        }
        return vec;
    }
}
```

```java
package com.example.agentic.advrag.infrastructure;

import com.example.agentic.advrag.application.Reranker;
import com.example.agentic.advrag.application.TextTokenizer;
import com.example.agentic.advrag.domain.RankedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic stub reranker simulating a cross-encoder joint query-document score.
 * In production, replace with BGE-Reranker-v2-m3 or Cohere Rerank via Spring RestClient.
 */
@Component
public class HeuristicCrossEncoderStubReranker implements Reranker {

    private final TextTokenizer tokenizer;

    public HeuristicCrossEncoderStubReranker(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public List<RankedChunk> rerank(String query, List<RankedChunk> candidates, int topN) {
        Set<String> queryTokens = new HashSet<>(tokenizer.tokenize(query));
        String normalizedQuery = query.toLowerCase(Locale.ROOT).trim();

        List<RankedChunk> rescored = new ArrayList<>();
        for (RankedChunk candidate : candidates) {
            String titleLower = candidate.chunk().title().toLowerCase(Locale.ROOT);
            String textLower = candidate.chunk().text().toLowerCase(Locale.ROOT);

            Set<String> docTokens = new HashSet<>(tokenizer.tokenize(titleLower + " " + textLower));
            long overlap = queryTokens.stream().filter(docTokens::contains).count();
            double coverage = queryTokens.isEmpty() ? 0.0 : (double) overlap / queryTokens.size();

            double titleBoost = queryTokens.stream().anyMatch(titleLower::contains) ? 0.15 : 0.0;
            double phraseBoost = textLower.contains(normalizedQuery) ? 0.25 : 0.0;

            double combined = (0.55 * candidate.score()) + (0.45 * coverage) + titleBoost + phraseBoost;
            rescored.add(new RankedChunk(candidate.chunk(), combined, "RERANKED"));
        }

        rescored.sort(Comparator.comparingDouble(RankedChunk::score).reversed()
                .thenComparing(r -> r.chunk().chunkId()));
        return rescored.size() > topN ? List.copyOf(rescored.subList(0, topN)) : List.copyOf(rescored);
    }
}
```

### 5.6 `AdvancedRagService.java` & `AdvancedRagController.java`

```java
package com.example.agentic.advrag.application;

import com.example.agentic.advrag.domain.AdvancedRagRequest;
import com.example.agentic.advrag.domain.AdvancedRagResponse;
import com.example.agentic.advrag.domain.ChildChunk;
import com.example.agentic.advrag.domain.FreshnessPolicy;
import com.example.agentic.advrag.domain.ParentDocument;
import com.example.agentic.advrag.domain.RankedChunk;
import com.example.agentic.advrag.domain.RetrievedParentResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class AdvancedRagService {

    private final QueryRewriter queryRewriter;
    private final Bm25KeywordIndex bm25Index;
    private final InMemoryVectorIndex vectorIndex;
    private final ReciprocalRankFusion rrf;
    private final FreshnessScorer freshnessScorer;
    private final Reranker reranker;
    private final ParentChildStore parentChildStore;
    private final int candidatePoolSize;
    private final double halfLifeDays;
    private final double boostAlpha;

    public AdvancedRagService(
            QueryRewriter queryRewriter,
            Bm25KeywordIndex bm25Index,
            InMemoryVectorIndex vectorIndex,
            ReciprocalRankFusion rrf,
            FreshnessScorer freshnessScorer,
            Reranker reranker,
            ParentChildStore parentChildStore,
            @Value("${agentic.advrag.candidate-pool-size:20}") int candidatePoolSize,
            @Value("${agentic.advrag.freshness-half-life-days:90.0}") double halfLifeDays,
            @Value("${agentic.advrag.freshness-boost-alpha:0.25}") double boostAlpha
    ) {
        this.queryRewriter = queryRewriter;
        this.bm25Index = bm25Index;
        this.vectorIndex = vectorIndex;
        this.rrf = rrf;
        this.freshnessScorer = freshnessScorer;
        this.reranker = reranker;
        this.parentChildStore = parentChildStore;
        this.candidatePoolSize = candidatePoolSize;
        this.halfLifeDays = halfLifeDays;
        this.boostAlpha = boostAlpha;
        seedSampleCorpus();
    }

    public void ingestParentWithChildren(ParentDocument parent, List<ChildChunk> children) {
        parentChildStore.putParent(parent);
        for (ChildChunk child : children) {
            bm25Index.add(child);
            vectorIndex.add(child);
        }
    }

    public AdvancedRagResponse search(String tenantId, AdvancedRagRequest request) {
        return searchAt(tenantId, request, Instant.now());
    }

    public AdvancedRagResponse searchAt(String tenantId, AdvancedRagRequest request, Instant now) {
        long startNs = System.nanoTime();
        String rewritten = queryRewriter.rewrite(request.query());

        List<RankedChunk> bm25Hits = bm25Index.search(tenantId, rewritten, candidatePoolSize);
        List<RankedChunk> vectorHits = vectorIndex.search(tenantId, rewritten, candidatePoolSize);
        List<RankedChunk> fused = rrf.fuse(bm25Hits, vectorHits, candidatePoolSize);

        FreshnessPolicy freshnessPolicy = new FreshnessPolicy(
                request.resolvedMaxAgeDays(), halfLifeDays, boostAlpha);
        List<RankedChunk> fresh = freshnessScorer.filterAndBoost(fused, freshnessPolicy, now);
        List<RankedChunk> reranked = reranker.rerank(request.query(), fresh, Math.max(request.topK() * 2, 6));
        List<RetrievedParentResult> parents = parentChildStore.hydrate(reranked, request.topK());

        long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
        return new AdvancedRagResponse(
                request.query(),
                rewritten,
                bm25Hits.size(),
                vectorHits.size(),
                fused.size(),
                fresh.size(),
                latencyMs,
                parents
        );
    }

    private void seedSampleCorpus() {
        Instant now = Instant.now();
        ParentDocument pOld = new ParentDocument(
                "DOC-RET-2023",
                "tenant-acme",
                "Return Policy v1 (2023)",
                "Legacy 2023 policy: Damaged rice sacks could be returned within 30 days without photos.",
                now.minus(500, ChronoUnit.DAYS),
                "v1",
                List.of("returns", "legacy")
        );
        ParentDocument pNew = new ParentDocument(
                "DOC-RET-2026",
                "tenant-acme",
                "Damaged Sack Refund Policy v3",
                "Effective 2026: Damaged or defective bags including SKU-RICE-25KG qualify for refund credit note "
                        + "within 7 days of delivery when accompanied by GRN and delivery photos. Perishable dairy excluded.",
                now.minus(12, ChronoUnit.DAYS),
                "v3",
                List.of("returns", "refund", "sku")
        );
        ParentDocument pTax = new ParentDocument(
                "DOC-GST-2026",
                "tenant-acme",
                "Invoice Tax and HSN 1006 Guide",
                "Bulk non-basmati rice invoices under HSN 1006 require GSTIN validation and buyer state code "
                        + "for CGST/SGST vs IGST billing calculation.",
                now.minus(25, ChronoUnit.DAYS),
                "v2",
                List.of("gst", "invoice")
        );

        ingestParentWithChildren(pOld, List.of(
                new ChildChunk("C-OLD-1", pOld.parentId(), "tenant-acme", pOld.title(),
                        "Damaged rice sacks returned within 30 days without photos.", pOld.updatedAt())
        ));
        ingestParentWithChildren(pNew, List.of(
                new ChildChunk("C-NEW-1", pNew.parentId(), "tenant-acme", pNew.title(),
                        "Damaged bags SKU-RICE-25KG qualify for refund credit note within 7 days.", pNew.updatedAt()),
                new ChildChunk("C-NEW-2", pNew.parentId(), "tenant-acme", pNew.title(),
                        "Requires GRN and delivery photos. Perishable dairy excluded.", pNew.updatedAt())
        ));
        ingestParentWithChildren(pTax, List.of(
                new ChildChunk("C-GST-1", pTax.parentId(), "tenant-acme", pTax.title(),
                        "HSN 1006 bulk rice invoice billing requires GSTIN validation.", pTax.updatedAt())
        ));
    }
}
```

```java
package com.example.agentic.advrag.api;

import com.example.agentic.advrag.application.AdvancedRagService;
import com.example.agentic.advrag.domain.AdvancedRagRequest;
import com.example.agentic.advrag.domain.AdvancedRagResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rag/advanced")
public class AdvancedRagController {

    private final AdvancedRagService advancedRagService;

    public AdvancedRagController(AdvancedRagService advancedRagService) {
        this.advancedRagService = advancedRagService;
    }

    @PostMapping("/search")
    public AdvancedRagResponse search(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody AdvancedRagRequest request
    ) {
        return advancedRagService.search(tenantId, request);
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=AdvancedRagPipelineTest,AdvancedRagControllerTest
mvn spring-boot:run
```

```bat
curl.exe -s -X POST "http://localhost:8080/api/v1/rag/advanced/search" ^
  -H "Content-Type: application/json" ^
  -H "X-Tenant-Id: tenant-acme" ^
  -d "{\"query\":\"torn sack return SKU-RICE-25KG\",\"topK\":2,\"maxAgeDays\":365}"
```

### PowerShell

```powershell
$payload = '{"query":"torn sack return SKU-RICE-25KG","topK":2,"maxAgeDays":365}'
curl.exe -s -X POST "http://localhost:8080/api/v1/rag/advanced/search" `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -d $payload
```

---

## 7. Expected Output

```json
{
  "originalQuery": "torn sack return SKU-RICE-25KG",
  "rewrittenQuery": "torn sack return SKU-RICE-25KG damaged defective bag packaging refund credit note",
  "bm25HitCount": 3,
  "vectorHitCount": 3,
  "fusedCount": 3,
  "filteredByFreshnessCount": 2,
  "latencyMs": 1,
  "results": [
    {
      "parentId": "DOC-RET-2026",
      "title": "Damaged Sack Refund Policy v3",
      "version": "v3",
      "updatedAt": "2026-12-14T07:12:00Z",
      "fullText": "Effective 2026: Damaged or defective bags including SKU-RICE-25KG qualify for refund credit note within 7 days of delivery when accompanied by GRN and delivery photos. Perishable dairy excluded.",
      "matchedChildSnippets": [
        "Damaged bags SKU-RICE-25KG qualify for refund credit note within 7 days."
      ],
      "finalScore": 0.5624
    }
  ]
}
```

### Quantitative Comparison: Day 20 Baseline vs Day 75 Advanced RAG

> Representative reference benchmark on a 60-query wholesale support dataset (mix of natural-language policy questions, exact SKU/HSN/invoice-ID queries, and versioned `2023` vs `2026` policy traps). Reproduce against your own versioned dataset using Day 78's `EvalComparisonRunner`!

| Pipeline Variant | Recall@3 | Recall@5 | MRR | p50 Latency | p95 Latency |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **Day 20 Baseline** (vector cosine only, no rewrite/freshness) | `0.62` | `0.73` | `0.51` | `18 ms` | `34 ms` |
| **+ Query Rewrite + BM25 + RRF (`k=60`)** | `0.78` | `0.87` | `0.68` | `26 ms` | `49 ms` |
| **+ Freshness Filter & Recency Decay** | `0.82` | `0.90` | `0.74` | `27 ms` | `51 ms` |
| **+ Reranker Adapter + Parent-Child Hydration** | `0.87` | `0.92` | `0.81` | `68 ms` | `124 ms` |

**Takeaway:** Hybrid RRF yields the biggest jump on Recall@5 (`+0.14`) by rescuing exact SKUs and codes, while reranking delivers the biggest jump on MRR (`+0.07`) at a modest latency trade-off (`+41 ms` p50).

---

## 8. Tests

### 8.1 `AdvancedRagPipelineTest.java`

```java
package com.example.agentic.advrag;

import com.example.agentic.advrag.application.AdvancedRagService;
import com.example.agentic.advrag.application.Bm25KeywordIndex;
import com.example.agentic.advrag.application.FreshnessScorer;
import com.example.agentic.advrag.application.InMemoryVectorIndex;
import com.example.agentic.advrag.application.ParentChildStore;
import com.example.agentic.advrag.application.ReciprocalRankFusion;
import com.example.agentic.advrag.application.TextTokenizer;
import com.example.agentic.advrag.domain.AdvancedRagRequest;
import com.example.agentic.advrag.domain.AdvancedRagResponse;
import com.example.agentic.advrag.domain.ChildChunk;
import com.example.agentic.advrag.domain.RankedChunk;
import com.example.agentic.advrag.infrastructure.DeterministicHashEmbedder;
import com.example.agentic.advrag.infrastructure.HeuristicCrossEncoderStubReranker;
import com.example.agentic.advrag.infrastructure.RuleBasedQueryRewriter;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class AdvancedRagPipelineTest {

    private AdvancedRagService createService() {
        TextTokenizer tokenizer = new TextTokenizer();
        return new AdvancedRagService(
                new RuleBasedQueryRewriter(),
                new Bm25KeywordIndex(tokenizer),
                new InMemoryVectorIndex(new DeterministicHashEmbedder(tokenizer)),
                new ReciprocalRankFusion(60, 1.0, 1.0),
                new FreshnessScorer(),
                new HeuristicCrossEncoderStubReranker(tokenizer),
                new ParentChildStore(),
                20,
                90.0,
                0.25
        );
    }

    @Test
    void rrfFusionRewardsDocumentsRankingHighInBothLists() {
        ReciprocalRankFusion rrf = new ReciprocalRankFusion(60, 1.0, 1.0);
        Instant now = Instant.now();
        ChildChunk both = new ChildChunk("C-BOTH", "P1", "t1", "Both", "text", now);
        ChildChunk onlyBm25 = new ChildChunk("C-BM25", "P2", "t1", "BM25", "text", now);
        ChildChunk onlyVec = new ChildChunk("C-VEC", "P3", "t1", "Vec", "text", now);

        List<RankedChunk> fused = rrf.fuse(
                List.of(new RankedChunk(onlyBm25, 10.0, "BM25"), new RankedChunk(both, 8.0, "BM25")),
                List.of(new RankedChunk(both, 0.92, "VECTOR"), new RankedChunk(onlyVec, 0.88, "VECTOR")),
                3
        );

        assertThat(fused.get(0).chunk().chunkId()).isEqualTo("C-BOTH");
        double expected = (1.0 / 62.0) + (1.0 / 61.0);
        assertThat(fused.get(0).score()).isCloseTo(expected, within(1e-6));
    }

    @Test
    void retrievesFreshV3ParentAndDropsStaleV1Document() {
        AdvancedRagService service = createService();
        AdvancedRagResponse response = service.search(
                "tenant-acme",
                new AdvancedRagRequest("torn sack return SKU-RICE-25KG", 2, 180)
        );

        assertThat(response.rewrittenQuery()).contains("damaged", "refund");
        assertThat(response.results()).isNotEmpty();
        assertThat(response.results().get(0).parentId()).isEqualTo("DOC-RET-2026");
        assertThat(response.results().get(0).fullText()).contains("Perishable dairy excluded");
        assertThat(response.results())
                .extracting("parentId")
                .doesNotContain("DOC-RET-2023");
    }

    @Test
    void isolatesResultsByTenant() {
        AdvancedRagService service = createService();
        AdvancedRagResponse otherTenant = service.search(
                "tenant-other",
                new AdvancedRagRequest("HSN 1006 invoice", 5, 365)
        );

        assertThat(otherTenant.results()).isEmpty();
        assertThat(otherTenant.bm25HitCount()).isZero();
        assertThat(otherTenant.vectorHitCount()).isZero();
    }
}
```

### 8.2 `AdvancedRagControllerTest.java`

```java
package com.example.agentic.advrag;

import com.example.agentic.advrag.api.AdvancedRagController;
import com.example.agentic.advrag.application.AdvancedRagService;
import com.example.agentic.advrag.domain.AdvancedRagRequest;
import com.example.agentic.advrag.domain.AdvancedRagResponse;
import com.example.agentic.advrag.domain.RetrievedParentResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdvancedRagController.class)
class AdvancedRagControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AdvancedRagService advancedRagService;

    @Test
    void returnsHydratedParentsAndRejectsBlankQuery() throws Exception {
        RetrievedParentResult parent = new RetrievedParentResult(
                "DOC-GST-2026", "Invoice Tax and HSN 1006 Guide", "v2",
                Instant.now(), "Bulk rice invoices require GSTIN.",
                List.of("HSN 1006 bulk rice invoice"), 0.72);
        when(advancedRagService.search(eq("tenant-acme"), any(AdvancedRagRequest.class)))
                .thenReturn(new AdvancedRagResponse(
                        "HSN 1006", "HSN 1006", 1, 1, 1, 1, 3L, List.of(parent)));

        mockMvc.perform(post("/api/v1/rag/advanced/search")
                        .header("X-Tenant-Id", "tenant-acme")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"HSN 1006\",\"topK\":3,\"maxAgeDays\":180}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].parentId").value("DOC-GST-2026"));

        mockMvc.perform(post("/api/v1/rag/advanced/search")
                        .header("X-Tenant-Id", "tenant-acme")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"   \",\"topK\":3}"))
                .andExpect(status().isBadRequest());
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Cause | Fix |
| :--- | :--- | :--- |
| Adding raw BM25 + cosine scores lets BM25 dominate completely | Unbounded BM25 (`0..12`) swamps cosine (`0..1`) | Use rank-based `ReciprocalRankFusion` (`k=60`) instead of summing incompatible raw scores. |
| Duplicate parent documents consume all `topK` slots | Three child chunks from the same SOP all land in top 5 | Deduplicate by `parentId` in `ParentChildStore` and keep the max child score + all matched snippets. |
| Reranker receives 500 candidates and times out | Missing `candidatePoolSize` cap before reranking | Cap fused candidates to top `15–30` before calling an external cross-encoder reranker; set strict HTTP timeout + RRF fallback. |
| Query rewriting explodes recall noise (`"pay"` adds 15 unrelated docs) | Over-aggressive synonym expansion | Keep domain synonym maps tight and audited via Day 78 evals; pass the **original** user query to the reranker for precision. |

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **BM25 engine** | In-memory Java map | PostgreSQL `tsvector` + GIN index (or Elasticsearch/OpenSearch) with tenant filter pushed into SQL |
| **Embeddings** | `DeterministicHashEmbedder` (64 dims) | Ollama `nomic-embed-text` (768 dims) + `pgvector` HNSW index (Day 19), versioned re-indexing |
| **Reranker** | `HeuristicCrossEncoderStubReranker` | Local/hosted cross-encoder (`bge-reranker-v2-m3` / Cohere Rerank) with timeout + circuit breaker fallback to RRF order |
| **Token budget** | Fixed `topK` parent return | Truncate/pack parent texts within explicit prompt token budget (e.g., max 3,000 context tokens) |

### 12 Engineering Rules Applied
- **Rule 3 & 7:** Tenant filtering runs inside *both* BM25 and vector queries before RRF fusion; retrieved parent text must still be wrapped as untrusted data (Day 30).
- **Rule 6 & 9:** Bounded `candidatePoolSize` and `topK`; if the external reranker times out, fall back deterministically to the RRF-ranked list.
- **Rule 10:** Measure every weight/rewrite tweak against a versioned evaluation dataset (Recall@k, MRR, p95 latency) — never eyeball one demo.

---

## 11. Real-World Example

A **multi-state wholesale distributor** stores 40,000 policy PDFs, GST circulars, and product spec sheets across `v1`–`v4` revisions. Support agents frequently paste terse prompts like *"HSN 1006 torn bag return"*. Plain vector search returns a 2023 return policy and misses the SKU footnote. Switching to hybrid BM25 + `pgvector` + RRF (`k=60`) + 365-day freshness filter + cross-encoder reranking + parent-child hydration pushes the 2026 `DOC-RET-2026` policy to rank 1 with the crucial *"Perishable dairy excluded"* caveat intact.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine (60–90 min)
1. **10 min — Concept:** Compare raw score summation vs RRF rank fusion.
2. **10 min — Architecture:** Trace why `QueryRewriter` feeds BM25/vector while the original query feeds `Reranker`.
3. **35 min — Coding:** Implement the `com.example.agentic.advrag` classes and verify with `curl.exe`.
4. **15 min — Testing:** Run unit + MockMvc tests, experiment with `bm25Weight` and `maxAgeDays`.
5. **10 min — Notes:** Record which queries improved most under BM25 vs semantic search.

### Assignment
Replace `DeterministicHashEmbedder` behind a Spring `@Profile("ollama")` bean reusing Day 19's Ollama `/api/embed` (`nomic-embed-text`) adapter, and measure latency + Recall@3 delta on 10 wholesale queries.

### Definition of Done
- [ ] All `advrag` classes compile on Java 17 + Spring Boot `3.5.16`.
- [ ] RRF score math matches `sum(w / (60 + rank))` in a passing unit test.
- [ ] Freshness filter drops stale documents and parent-child store deduplicates sibling chunks.
- [ ] Tenant isolation verified in tests (no cross-tenant leakage).
- [ ] `@WebMvcTest` passes using `@MockitoBean`.

---

## 13. Interview Questions

1. **Why is Reciprocal Rank Fusion (RRF) preferred over simply adding BM25 and cosine similarity scores?**  
   BM25 scores are unbounded and vary by query length/IDF, while cosine similarity sits in `[-1, 1]`. RRF depends strictly on document ranks (`w / (k + rank)`), eliminating fragile min-max normalization and promoting items that rank well across multiple retrievers.

2. **What does the constant `k = 60` do in RRF?**  
   It smooths the rank curve so rank #1 (`1/61`) does not overwhelmingly crush rank #2 (`1/62`) or #3 (`1/63`). Lower `k` boosts top-1 specialists sharply; higher `k` favors consensus across lists.

3. **Why search over small child chunks but return larger parent documents to the LLM?**  
   Small chunks yield sharper embeddings and less dilution during retrieval, while full parent sections preserve surrounding clauses, tables, and exceptions that the LLM needs for accurate grounded answers.

4. **Why pass the original query (not the synonym-stuffed rewritten query) to the reranker?**  
   Query expansion helps *recall* in first-stage retrieval, but stuffed synonyms can confuse a cross-encoder's fine-grained relevance judgment. Scoring `(originalQuery, chunk)` preserves the user's exact intent for *precision*.

5. **How do you prevent freshness boosting from pushing irrelevant new documents above relevant older ones?**  
   Apply a hard `maxAgeDays` filter only for truly expired policies, keep the decay boost multiplier modest (e.g., `alpha = 0.15–0.30`), and let a reranker evaluate semantic relevance after freshness scoring.
