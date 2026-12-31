# Day 13 — Hybrid Search, Reranking & Query Rewriting

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 13 of 30 |
| **Estimated Study Time** | 2.5–3 hours (BM25 + RRF math + query rewriting + reranking + offline tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `PostgreSQL (tsvector + pgvector)` |
| **Deliverable** | Production **Hybrid Retrieval Engine** combining **exact Java BM25**, **dense similarity**, **Reciprocal Rank Fusion (RRF)**, **SQL `tsvector` + `pgvector` single-CTE query**, **query rewriting / multi-query expansion** (Spring AI & LC4j), **deterministic reranking**, and **contextual compression** |
| **Navigation** | [← Day 12](./day-12-grounded-rag-citations-thresholding-hallucination.md) · [Course Index](./README.md) · [Day 14 →](./day-14-week-2-mini-project-policy-grounded-support-agent.md) |

---

## Learning Objectives

By the end of Day 13, you will be able to:

1. Explain precisely **why pure dense vector search misses SKUs, order codes, error codes, and acronyms** — and why hybrid lexical + dense search solves it.
2. Pair **PostgreSQL `tsvector` (`GIN` index)** with **`pgvector` HNSW** and fuse rankings mathematically using **Reciprocal Rank Fusion (`1 / (k + rank)`)** without incompatible score normalization bugs.
3. Implement **query rewriting & multi-query expansion** in both **Spring AI 1.1.8** (`RewriteQueryTransformer`, `MultiQueryExpander`) and **LangChain4j 1.25.0-beta35** (`CompressingQueryTransformer`, `ExpandingQueryTransformer`).
4. Distinguish **bi-encoders vs cross-encoders vs deterministic Java rerankers vs LLM-as-reranker** — and trim chunk noise with **contextual compression**.

---

## 1. Core Concepts

### 1.1 The Dense-Only Blind Spot

Dense embedding models compress meaning into a smooth geometric vector, which **blurs exact rare tokens**:

| Query | Pure Dense (`nomic-embed-text`) | Lexical (`BM25` / `tsvector`) | Winner |
| :--- | :--- | :--- | :--- |
| `"How do I send back a broken laptop?"` | Hits *"defective hardware returns"* | Misses (zero overlap) | **Dense** |
| `"Warranty for SKU-AX9-442?"` | Confuses `SKU-AX9-442` with `SKU-AX9-108`! | **Exact token match** | **Lexical** |
| `"What causes ORA-00942 in batch sync?"` | Clusters all database errors together | **Exact error code match** | **Lexical** |
| `"Section 4.2 restocking exception"` | Misses exact clause number | **Exact phrase/number match** | **Lexical** |

**Hybrid search** runs **both** retrievers in parallel on the same tenant-ACL slice and fuses the two ranked lists into one superior top-K list.

### 1.2 Why Reciprocal Rank Fusion (RRF) Beats Naive Score Averaging

You **cannot** safely compute `0.5 * bm25Score + 0.5 * cosineScore`:

- BM25 scores are **unbounded** (`0.0` to `35.0+` depending on corpus IDF).
- Cosine similarity lives in `[-1.0, +1.0]`.
- Adding them lets BM25 dominate on long documents or requires fragile min-max scaling per query.

**Reciprocal Rank Fusion (RRF)** ignores raw scores and fuses **only ordinal 1-based ranks**:

$$\text{RRF}(d) = \sum_{r \in \text{retrievers}} \frac{w_r}{k + \text{rank}_r(d)}$$

- Standard smoothing constant: **`k = 60`** (prevents rank #1 from crushing rank #2 excessively, while rewarding documents that appear high in **both** dense and lexical lists!).
- Example (`k = 60`, equal weights `w = 1.0`):
  - Doc A: rank `1` in Dense, absent in BM25 → `1/61 = 0.01639`
  - Doc B: rank `3` in Dense, rank `2` in BM25 → `1/63 + 1/62 = 0.01587 + 0.01613 = 0.03200` (**Doc B wins!**)

### 1.3 Query Rewriting & Multi-Query Expansion

Users write messy follow-ups and vague questions:

- **Follow-up rewriting:** Turn `"What about international ones?"` (given prior turn about laptops) into `"international hardware return policy"`.
- **Multi-query expansion:** Generate `2–3` phrasing variants for ambiguous queries, retrieve for each, and merge via RRF!

> [!WARNING]
> **Latency Budget Check (CPU Laptops!):** Every query rewrite or expansion adds **one extra LLM call** (`+1–4 seconds` on local CPU `qwen3:4b`)! Reserve LLM query rewriting for vague/multi-turn queries (gate with a cheap heuristic like `wordCount < 5 || containsPronoun`) instead of burning an LLM call on every crisp query.

### 1.4 Reranking Options Compared (Bi-Encoder vs Cross-Encoder vs Deterministic vs LLM)

| Reranker Type | Mechanism | Latency (top-20) | Quality | Operational Cost |
| :--- | :--- | :--- | :--- | :--- |
| **Bi-Encoder (Vector Search)** | Encodes query & doc *separately* | `1–10 ms` | Good (misses token cross-attention) | Already paid |
| **Deterministic Java Reranker** | Exact SKU/code boost + term coverage + recency decay | **`< 1 ms`** | Strong precision lift on enterprise codes | Zero |
| **Cross-Encoder (ONNX / sidecar)** | Scores `(query, doc)` *jointly* with full token attention | `50–250 ms` | **Best accuracy-per-ms** (`bge-reranker-base` / MiniLM) | Extra ~500 MB model |
| **LLM-as-Reranker** | Prompts `qwen3:4b` to score relevance `0–10` per chunk | `2–10 s` (CPU!) | Strong if large model | Expensive / high tail latency |

### 1.5 Contextual Compression

If 4 chunks total `1,800` tokens but only `4` sentences directly answer the user's question, **contextual compression** drops irrelevant boilerplate sentences inside each chunk *before* feeding Ollama — cutting `prompt_eval_duration` dramatically and eliminating "lost-in-the-middle" distraction!

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Single-Round-Trip PostgreSQL Hybrid SQL (`pgvector` + `tsvector` + RRF)

PostgreSQL executes **dense + full-text + tenant ACL + RRF** in a **single ACID query** using CTEs:

```sql
ALTER TABLE vector_store
    ADD COLUMN IF NOT EXISTS content_tsv tsvector
        GENERATED ALWAYS AS (to_tsvector('english', coalesce(content, ''))) STORED;

CREATE INDEX IF NOT EXISTS vector_store_tsv_gin_idx
    ON vector_store USING gin (content_tsv);

-- Single-round-trip Hybrid RRF Query (tenantId + aclRole pre-filtered in BOTH CTEs!)
WITH dense AS (
    SELECT id,
           row_number() OVER (ORDER BY embedding <=> $1::vector) AS rank_pos
    FROM vector_store
    WHERE metadata ->> 'tenantId' = $2
      AND metadata ->> 'aclRole' = ANY($3)
    ORDER BY embedding <=> $1::vector
    LIMIT 20
),
lexical AS (
    SELECT id,
           row_number() OVER (ORDER BY ts_rank_cd(content_tsv, websearch_to_tsquery('english', $4)) DESC) AS rank_pos
    FROM vector_store
    WHERE metadata ->> 'tenantId' = $2
      AND metadata ->> 'aclRole' = ANY($3)
      AND content_tsv @@ websearch_to_tsquery('english', $4)
    ORDER BY ts_rank_cd(content_tsv, websearch_to_tsquery('english', $4)) DESC
    LIMIT 20
),
fused AS (
    SELECT COALESCE(d.id, l.id) AS id,
           COALESCE(1.0 / (60 + d.rank_pos), 0.0)
             + COALESCE(1.0 / (60 + l.rank_pos), 0.0) AS rrf_score
    FROM dense d
    FULL OUTER JOIN lexical l ON d.id = l.id
)
SELECT v.id, v.content, v.metadata, f.rrf_score
FROM fused f
JOIN vector_store v ON v.id = f.id
ORDER BY f.rrf_score DESC
LIMIT 5;
```

> [!TIP]
> **Watch `'english'` Stemming on SKUs!** PostgreSQL's `english` dictionary can split/alter punctuation-heavy error codes or model numbers. Pair `english` with `'simple'` config (or normalize hyphens/keep raw token column) when exact alphanumeric SKU matching (`SKU-AX9-442`) is mission-critical!

### 2.2 BM25 Mechanics (Exact Formula)

Our pure-Java `Bm25Index` implements **Okapi BM25** with standard tuning parameters `k1 = 1.5`, `b = 0.75`:

$$\text{BM25}(D, Q) = \sum_{t \in Q} \text{IDF}(t) \cdot \frac{f(t, D) \cdot (k_1 + 1)}{f(t, D) + k_1 \cdot \left(1 - b + b \cdot \frac{|D|}{\text{avgdl}}\right)}$$

$$\text{IDF}(t) = \ln\left(\frac{N - n(t) + 0.5}{n(t) + 0.5} + 1\right)$$

Using `+ 1` inside $\ln(\dots)$ guarantees IDF stays **non-negative** even for common terms appearing in more than half of the corpus.

### 2.3 Query Transformation APIs in Spring AI 1.1.8 vs LangChain4j 1.25.0-beta35

| Feature | Spring AI 1.1.8 (`spring-ai-rag`) | LangChain4j 1.25.0-beta35 |
| :--- | :--- | :--- |
| **Rewrite / Standalone** | `RewriteQueryTransformer.builder().chatClientBuilder(...).build()` | `new CompressingQueryTransformer(chatModel)` |
| **Multi-Query Expansion** | `MultiQueryExpander.builder().chatClientBuilder(...).numberOfQueries(3).build()` | `ExpandingQueryTransformer.builder().chatModel(chatModel).n(3).build()` |
| **Pipeline Hook** | `RetrievalAugmentationAdvisor.builder().queryTransformers(...).queryExpander(...)` | `DefaultRetrievalAugmentor.builder().queryTransformer(...)` |

---

## 3. Real-World Enterprise Examples

### Example 1: Industrial Parts & Hardware Support Portal
- **Problem:** Customers search both `"motor overheating noise"` (semantic) and `"bearing SKU-BRG-902K"` (exact code).
- **Hybrid Solution:** `pgvector` + `tsvector` (`simple` + `english`) merged via RRF (`k = 60`), followed by a deterministic Java reranker boosting exact SKU token matches `+0.02`.
- **Compression:** Keeps only sentences referencing specs/warranty terms before sending to `qwen3:4b`.

### Example 2: Cloud Incident Runbook Copilot
- **Problem:** SRE pastes `"ERR_TLS_HANDSHAKE_RESET after cert rotation"`.
- **Hybrid Solution:** Pure dense vectors ranked generic networking guides above the exact TLS runbook; adding BM25 + RRF vaulted the exact `ERR_TLS_HANDSHAKE_RESET` runbook to rank `#1`.
- **Query Rewrite:** Gated via heuristic — skips rewriting when error codes are present (avoiding LLM hallucinating a modified error code!).

### Example 3: Enterprise Policy Agent (Day 14 Preview)
- **Problem:** Vague user follow-up: `"Does that cover contractor laptops too?"`
- **Solution:** `CompressingQueryTransformer` / `RewriteQueryTransformer` resolves `"that"` into a standalone query, hybrid RRF fetches exact clauses across policy PDFs, deterministic reranker boosts active effective dates, and Day 12's citation verifier checks `[docId#cN]`!

---

## 4. Architecture

### 4.1 Hybrid Retrieval + RRF + Rerank + Compression Pipeline

```mermaid
flowchart LR
    U["User Query + History"] --> Gate{"Vague / Pronoun?"}
    Gate -->|"Yes"| RW["Query Rewriter / Multi-Query Expander (LLM)"]
    Gate -->|"No (e.g. SKU / Error Code)"| Raw["Keep Exact Query"]
    RW --> Dense["Dense Retriever (pgvector / cosine, top-20)"]
    RW --> Lex["Lexical Retriever (BM25 / tsvector GIN, top-20)"]
    Raw --> Dense
    Raw --> Lex
    Dense --> RRF["Reciprocal Rank Fusion (1 / (60 + rank))"]
    Lex --> RRF
    RRF --> Rerank["Deterministic Reranker (Exact Code Boost + Coverage)"]
    Rerank --> Comp["Contextual Compressor (Keep Relevant Sentences)"]
    Comp --> Out["Top-K Compact Chunks to Grounded LLM (Day 12)"]
```

### 4.2 Multi-Module Package Layout

```text
code/day-13/
├── pom.xml
├── day13-spring-ai/
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/agentic/day13/springai/
│       │   ├── Day13SpringAiApplication.java
│       │   └── hybrid/
│       │       ├── ChunkRecord.java
│       │       ├── RankedCandidate.java
│       │       ├── Bm25Index.java
│       │       ├── ReciprocalRankFusion.java
│       │       ├── DeterministicReranker.java
│       │       ├── ContextualCompressor.java
│       │       └── SpringAiQueryTransformConfig.java
│       └── test/java/com/agentic/day13/springai/
│           └── HybridSearchPipelineTest.java
└── day13-langchain4j/
    ├── pom.xml
    └── src/
        ├── main/java/com/agentic/day13/lc4j/
        │   ├── Day13LangChain4jApplication.java
        │   └── hybrid/
        │       └── LangChain4jQueryTransformConfig.java
        └── test/java/com/agentic/day13/lc4j/
            └── LangChain4jQueryTransformTest.java
```

---

## 5. Complete Runnable Code

### 5.1 Parent `code/day-13/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>

    <groupId>com.agentic.course</groupId>
    <artifactId>day-13-parent</artifactId>
    <version>1.0.0</version>
    <packaging>pom</packaging>

    <modules>
        <module>day13-spring-ai</module>
        <module>day13-langchain4j</module>
    </modules>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
        <langchain4j.version>1.25.0-beta35</langchain4j.version>
    </properties>

    <dependencyManagement>
        <dependencies>
            <dependency>
                <groupId>org.springframework.ai</groupId>
                <artifactId>spring-ai-bom</artifactId>
                <version>${spring-ai.version}</version>
                <type>pom</type>
                <scope>import</scope>
            </dependency>
        </dependencies>
    </dependencyManagement>
</project>
```

---

### 5.2 Module A — Spring AI (`day13-spring-ai`)

#### `day13-spring-ai/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-13-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day13-spring-ai</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-rag</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `Day13SpringAiApplication.java`

```java
package com.agentic.day13.springai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day13SpringAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day13SpringAiApplication.class, args);
    }
}
```

#### `hybrid/ChunkRecord.java` & `hybrid/RankedCandidate.java`

```java
package com.agentic.day13.springai.hybrid;

public record ChunkRecord(String id, String tenantId, String text) {}
```

```java
package com.agentic.day13.springai.hybrid;

public record RankedCandidate(ChunkRecord chunk, double score) {}
```

#### `hybrid/Bm25Index.java`

```java
package com.agentic.day13.springai.hybrid;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java Okapi BM25 lexical index preserving hyphenated SKUs, order IDs, and error codes.
 */
public class Bm25Index {

    private static final double K1 = 1.5;
    private static final double B = 0.75;
    // Keep letters, digits, hyphens, and underscores together so SKU-AX9-442 stays ONE exact token!
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-zA-Z0-9_-]+");

    private final List<IndexedDoc> docs = new ArrayList<>();
    private final Map<String, Integer> docFreq = new HashMap<>();
    private double totalLength = 0.0;

    public synchronized void add(ChunkRecord chunk) {
        List<String> tokens = tokenize(chunk.text());
        Map<String, Integer> tf = new HashMap<>();
        for (String tok : tokens) {
            tf.merge(tok, 1, Integer::sum);
        }
        Set<String> uniqueTerms = new HashSet<>(tf.keySet());
        for (String term : uniqueTerms) {
            docFreq.merge(term, 1, Integer::sum);
        }
        docs.add(new IndexedDoc(chunk, tf, tokens.size()));
        totalLength += tokens.size();
    }

    public synchronized List<RankedCandidate> search(String tenantId, String query, int topK) {
        if (docs.isEmpty()) {
            return List.of();
        }
        List<String> queryTokens = tokenize(query);
        if (queryTokens.isEmpty()) {
            return List.of();
        }
        double avgdl = totalLength / docs.size();
        int totalDocs = docs.size();

        List<RankedCandidate> scored = new ArrayList<>();
        for (IndexedDoc doc : docs) {
            if (!doc.chunk().tenantId().equals(tenantId)) {
                continue;
            }
            double score = 0.0;
            for (String term : queryTokens) {
                int freq = doc.tf().getOrDefault(term, 0);
                if (freq == 0) {
                    continue;
                }
                int df = docFreq.getOrDefault(term, 0);
                double idf = Math.log(((totalDocs - df + 0.5) / (df + 0.5)) + 1.0);
                double numerator = freq * (K1 + 1.0);
                double denominator = freq + K1 * (1.0 - B + B * (doc.length() / avgdl));
                score += idf * (numerator / denominator);
            }
            if (score > 0.0) {
                scored.add(new RankedCandidate(doc.chunk(), score));
            }
        }
        scored.sort(Comparator.comparingDouble(RankedCandidate::score).reversed()
                .thenComparing(c -> c.chunk().id()));
        return scored.stream().limit(topK).toList();
    }

    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] raw = TOKEN_SPLIT.split(text.toLowerCase(Locale.ROOT));
        List<String> tokens = new ArrayList<>(raw.length);
        for (String r : raw) {
            if (r.length() >= 2) {
                tokens.add(r);
            }
        }
        return tokens;
    }

    private record IndexedDoc(ChunkRecord chunk, Map<String, Integer> tf, int length) {}
}
```

#### `hybrid/ReciprocalRankFusion.java`

```java
package com.agentic.day13.springai.hybrid;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Exact Reciprocal Rank Fusion (RRF): sum(weight / (k + rank)) with 1-based ranks.
 * Completely immune to incomparable BM25 vs cosine score scales.
 */
public final class ReciprocalRankFusion {

    public static final int DEFAULT_K = 60;

    private ReciprocalRankFusion() {}

    public static List<RankedCandidate> fuse(
            List<RankedCandidate> denseResults,
            List<RankedCandidate> lexicalResults,
            int k,
            double denseWeight,
            double lexicalWeight,
            int topN) {
        if (k <= 0) {
            throw new IllegalArgumentException("RRF k must be > 0");
        }
        Map<String, Double> scores = new HashMap<>();
        Map<String, ChunkRecord> chunks = new LinkedHashMap<>();

        accumulate(denseResults, k, denseWeight, scores, chunks);
        accumulate(lexicalResults, k, lexicalWeight, scores, chunks);

        return scores.entrySet().stream()
                .map(e -> new RankedCandidate(chunks.get(e.getKey()), e.getValue()))
                .sorted(Comparator.comparingDouble(RankedCandidate::score).reversed()
                        .thenComparing(c -> c.chunk().id()))
                .limit(topN)
                .toList();
    }

    private static void accumulate(
            List<RankedCandidate> list,
            int k,
            double weight,
            Map<String, Double> scores,
            Map<String, ChunkRecord> chunks) {
        for (int i = 0; i < list.size(); i++) {
            RankedCandidate candidate = list.get(i);
            String id = candidate.chunk().id();
            int rank1Based = i + 1;
            double contribution = weight / (double) (k + rank1Based);
            scores.merge(id, contribution, Double::sum);
            chunks.putIfAbsent(id, candidate.chunk());
        }
    }
}
```

#### `hybrid/DeterministicReranker.java` & `hybrid/ContextualCompressor.java`

```java
package com.agentic.day13.springai.hybrid;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight zero-latency Java reranker mimicking cross-encoder precision signals:
 * boosts exact identifier codes (SKU-*, ORD-*, ORA-*) and query-term coverage.
 */
public final class DeterministicReranker {

    private static final Pattern CODE_PATTERN = Pattern.compile("\\b[A-Z]{2,6}-[A-Z0-9-]+\\b");

    private DeterministicReranker() {}

    public static List<RankedCandidate> rerank(String query, List<RankedCandidate> candidates, int topK) {
        Set<String> queryCodes = extractCodes(query);
        Set<String> queryTerms = new HashSet<>(Bm25Index.tokenize(query));

        return candidates.stream()
                .map(candidate -> {
                    String text = candidate.chunk().text();
                    String lower = text.toLowerCase(Locale.ROOT);
                    double boost = 0.0;

                    for (String code : queryCodes) {
                        if (text.contains(code)) {
                            boost += 0.025; // Strong lift for exact SKU / error / order code
                        }
                    }
                    if (!queryTerms.isEmpty()) {
                        long matched = queryTerms.stream().filter(lower::contains).count();
                        double coverage = (double) matched / queryTerms.size();
                        boost += 0.01 * coverage;
                    }
                    return new RankedCandidate(candidate.chunk(), candidate.score() + boost);
                })
                .sorted(Comparator.comparingDouble(RankedCandidate::score).reversed()
                        .thenComparing(c -> c.chunk().id()))
                .limit(topK)
                .toList();
    }

    private static Set<String> extractCodes(String query) {
        Set<String> codes = new HashSet<>();
        Matcher m = CODE_PATTERN.matcher(query == null ? "" : query);
        while (m.find()) {
            codes.add(m.group());
        }
        return codes;
    }
}
```

```java
package com.agentic.day13.springai.hybrid;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Extractive contextual compressor keeping only sentences with query-term overlap
 * (plus the chunk header line if present) so small local context windows stay crisp.
 */
public final class ContextualCompressor {

    private ContextualCompressor() {}

    public static String compress(String query, String chunkText, int maxSentences) {
        if (chunkText == null || chunkText.isBlank() || maxSentences <= 0) {
            return "";
        }
        Set<String> queryTerms = new HashSet<>(Bm25Index.tokenize(query));
        String[] sentences = chunkText.split("(?<=[.!?])\\s+|\\n+");
        List<ScoredSentence> scored = new ArrayList<>();

        for (int i = 0; i < sentences.length; i++) {
            String s = sentences[i].trim();
            if (s.isEmpty()) {
                continue;
            }
            String lower = s.toLowerCase(Locale.ROOT);
            int hits = 0;
            for (String term : queryTerms) {
                if (lower.contains(term)) {
                    hits++;
                }
            }
            if (hits > 0 || s.startsWith("[")) {
                scored.add(new ScoredSentence(i, s, s.startsWith("[") ? Integer.MAX_VALUE : hits));
            }
        }
        if (scored.isEmpty()) {
            return sentences[0].trim(); // safe fallback: keep leading sentence
        }
        return scored.stream()
                .sorted((a, b) -> Integer.compare(b.hits(), a.hits()))
                .limit(maxSentences)
                .sorted((a, b) -> Integer.compare(a.index(), b.index())) // restore reading order!
                .map(ScoredSentence::text)
                .reduce((a, b) -> a + " " + b)
                .orElse("");
    }

    private record ScoredSentence(int index, String text, int hits) {}
}
```

#### `hybrid/SpringAiQueryTransformConfig.java`

```java
package com.agentic.day13.springai.hybrid;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.rag.preretrieval.query.expansion.MultiQueryExpander;
import org.springframework.ai.rag.preretrieval.query.transformation.RewriteQueryTransformer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SpringAiQueryTransformConfig {

    @Bean
    public RewriteQueryTransformer rewriteQueryTransformer(ChatClient.Builder chatClientBuilder) {
        return RewriteQueryTransformer.builder()
                .chatClientBuilder(chatClientBuilder)
                .build();
    }

    @Bean
    public MultiQueryExpander multiQueryExpander(ChatClient.Builder chatClientBuilder) {
        return MultiQueryExpander.builder()
                .chatClientBuilder(chatClientBuilder)
                .numberOfQueries(3)
                .build();
    }
}
```

#### Spring AI Offline Test (`HybridSearchPipelineTest.java`)

```java
package com.agentic.day13.springai;

import com.agentic.day13.springai.hybrid.Bm25Index;
import com.agentic.day13.springai.hybrid.ChunkRecord;
import com.agentic.day13.springai.hybrid.ContextualCompressor;
import com.agentic.day13.springai.hybrid.DeterministicReranker;
import com.agentic.day13.springai.hybrid.RankedCandidate;
import com.agentic.day13.springai.hybrid.ReciprocalRankFusion;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class HybridSearchPipelineTest {

    @Test
    void bm25HitsExactSkuMissedByGenericDenseRanking() {
        Bm25Index bm25 = new Bm25Index();
        ChunkRecord generic = new ChunkRecord("d1", "tenant-acme", "General hardware warranty covers 12 months.");
        ChunkRecord exactSku = new ChunkRecord("d2", "tenant-acme", "SKU-AX9-442 carries an extended 36 month replacement warranty.");
        ChunkRecord otherTenant = new ChunkRecord("d3", "tenant-globex", "SKU-AX9-442 special Globex terms.");

        bm25.add(generic);
        bm25.add(exactSku);
        bm25.add(otherTenant);

        List<RankedCandidate> hits = bm25.search("tenant-acme", "warranty SKU-AX9-442", 5);
        assertThat(hits).extracting(c -> c.chunk().id()).containsExactly("d2", "d1");
    }

    @Test
    void rrfPromotesConsensusDocumentWithExactFormula() {
        ChunkRecord a = new ChunkRecord("doc-a", "t1", "alpha");
        ChunkRecord b = new ChunkRecord("doc-b", "t1", "beta");

        List<RankedCandidate> dense = List.of(
                new RankedCandidate(a, 0.91), // rank 1
                new RankedCandidate(b, 0.85)  // rank 2
        );
        List<RankedCandidate> lexical = List.of(
                new RankedCandidate(b, 12.4)  // rank 1 (a missing!)
        );

        List<RankedCandidate> fused = ReciprocalRankFusion.fuse(dense, lexical, 60, 1.0, 1.0, 5);
        assertThat(fused.get(0).chunk().id()).isEqualTo("doc-b");
        assertThat(fused.get(0).score()).isCloseTo((1.0 / 62.0) + (1.0 / 61.0), within(1e-9));
        assertThat(fused.get(1).score()).isCloseTo(1.0 / 61.0, within(1e-9));
    }

    @Test
    void rerankerBoostsExactCodeAndCompressorTrimsFluff() {
        ChunkRecord weak = new ChunkRecord("c1", "t1", "Standard warranty FAQ. Call support for help. Hours are 9-5.");
        ChunkRecord strong = new ChunkRecord("c2", "t1",
                "[POL#c2] Our headquarters are in Pune. Cafeteria opens at 8 AM. "
                        + "ORA-00942 indicates a missing table grant in batch sync. Contact DBA.");

        List<RankedCandidate> reranked = DeterministicReranker.rerank(
                "ORA-00942 batch sync",
                List.of(new RankedCandidate(weak, 0.016), new RankedCandidate(strong, 0.016)),
                2);
        assertThat(reranked.get(0).chunk().id()).isEqualTo("c2");

        String compressed = ContextualCompressor.compress("ORA-00942 batch sync", strong.text(), 2);
        assertThat(compressed).contains("ORA-00942");
        assertThat(compressed).doesNotContain("Cafeteria");
    }
}
```

---

### 5.3 Module B — LangChain4j (`day13-langchain4j`)

#### `day13-langchain4j/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-13-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day13-langchain4j</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-ollama-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `Day13LangChain4jApplication.java` & `hybrid/LangChain4jQueryTransformConfig.java`

```java
package com.agentic.day13.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day13LangChain4jApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day13LangChain4jApplication.class, args);
    }
}
```

```java
package com.agentic.day13.lc4j.hybrid;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.transformer.CompressingQueryTransformer;
import dev.langchain4j.rag.query.transformer.ExpandingQueryTransformer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class LangChain4jQueryTransformConfig {

    @Bean("compressingAugmentor")
    public RetrievalAugmentor compressingAugmentor(ChatModel chatModel, ContentRetriever retriever) {
        return DefaultRetrievalAugmentor.builder()
                .queryTransformer(new CompressingQueryTransformer(chatModel))
                .contentRetriever(retriever)
                .build();
    }

    @Bean("expandingAugmentor")
    public RetrievalAugmentor expandingAugmentor(ChatModel chatModel, ContentRetriever retriever) {
        return DefaultRetrievalAugmentor.builder()
                .queryTransformer(ExpandingQueryTransformer.builder()
                        .chatModel(chatModel)
                        .n(3)
                        .build())
                .contentRetriever(retriever)
                .build();
    }
}
```

#### LangChain4j Offline Test (`LangChain4jQueryTransformTest.java`)

```java
package com.agentic.day13.lc4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.rag.query.Metadata;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.transformer.CompressingQueryTransformer;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LangChain4jQueryTransformTest {

    @Test
    void compressesPronounFollowUpUsingChatHistory() {
        ChatModel stub = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("international laptop return policy"))
                        .build();
            }
        };

        CompressingQueryTransformer transformer = new CompressingQueryTransformer(stub);
        Metadata metadata = Metadata.from(
                UserMessage.from("Does that cover international orders?"),
                "tenant-acme:u1:s1",
                List.of(UserMessage.from("What is the laptop return policy?"),
                        AiMessage.from("Domestic returns take 14 days.")));

        Collection<Query> rewritten = transformer.transform(Query.from("Does that cover international orders?", metadata));
        assertThat(rewritten).hasSize(1);
        assertThat(rewritten.iterator().next().text()).isEqualTo("international laptop return policy");
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-13"
mvn test
```

Expected: `HybridSearchPipelineTest` and `LangChain4jQueryTransformTest` pass completely offline.

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| PostgreSQL `tsvector` misses `SKU-AX9-442` | `'english'` stemmer splits tokens differently | Index raw identifiers with `'simple'` dictionary or regex token preserve |
| Query rewriting doubles response time on CPU | Rewriting runs on every crisp query | Gate rewriter via heuristic (skip short exact SKU/code queries) |
| RRF gives identical top ranks across tie scores | Non-deterministic map iteration | Break ties deterministically by `chunk.id()` |

---

## 7. Interview Questions & Model Answers (10 Questions)

**Q1. Why does pure dense vector search struggle with SKUs, invoice IDs, and error codes?**  
Subword embedding encoders map unseen alphanumeric codes into approximate regions representing general categories (`"product code"`, `"SQL error"`), losing exact character discrimination.

**Q2. Write and explain the Reciprocal Rank Fusion (RRF) formula.**  
$\text{RRF}(d) = \sum_r \frac{w_r}{k + \text{rank}_r(d)}$ with 1-based rank and $k = 60$. It requires zero score normalization and rewards documents ranking well across *both* dense and lexical retrievers.

**Q3. Why not just compute `0.5 * bm25 + 0.5 * cosine`?**  
BM25 is unbounded (depends on corpus size/IDF and doc length), whereas cosine lives in `[-1, 1]`. Linearly blending incompatible scales skews rankings arbitrarily.

**Q4. Explain the difference between a bi-encoder and a cross-encoder reranker.**  
A bi-encoder embeds query and document independently into vectors (fast ANN search, no token-level cross-attention). A cross-encoder feeds `[query, doc]` jointly through a transformer (much higher precision, slower — used only to rerank top-20 candidates).

**Q5. When does `MultiQueryExpander` / `ExpandingQueryTransformer` hurt production SLA?**  
When called unconditionally on local CPU or tight latency budgets — adding an LLM call *plus* 3× retrieval calls can push p95 latency past SLOs with little benefit on crisp SKU lookups.

**Q6. What is PostgreSQL's `GIN` index role in hybrid search?**  
A Generalized Inverted Index accelerates `content_tsv @@ websearch_to_tsquery(...)` lookups from full table scans to sub-millisecond inverted-list intersections.

**Q7. Why must `tenantId` and `aclRole` be filtered in *both* CTEs (`dense` and `lexical`) of a hybrid SQL query?**  
Omitting ACL filtering in either CTE allows unauthorized tenant documents to enter the RRF fusion pool and leak into final results (plus distort ranks).

**Q8. What is contextual compression and why does it help small local LLMs?**  
Extracting only query-relevant sentences (preserving source headings) cuts prompt tokens, reduces `prompt_eval_duration`, and improves faithfulness by removing distracting boilerplate.

**Q9. Why did `Bm25Index` preserve hyphens (`-`) inside tokens?**  
Splitting on hyphens turns `SKU-AX9-442` into noisy fragments (`sku`, `ax9`, `442`) that collide with unrelated codes like `SKU-BX2-442`.

**Q10. How do you evaluate whether hybrid search actually beat dense-only?**  
Run a golden evaluation set (20–100 queries mixing paraphrases + exact codes) measuring Recall@5 and MRR for dense-only vs BM25-only vs hybrid RRF before shipping (covered deeply on Day 27!).

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Heuristic Rewrite Gate
Write `ShouldRewritePolicy.needsRewrite(String query, boolean hasHistory)` that returns `false` when a query contains an exact SKU/error code (`[A-Z]{2,6}-[A-Z0-9-]+`) and `true` when it has history and contains pronouns (`it`, `that`, `those`, `they`, `same`).

### Assignment 2 — Core *(45 min)*: Weighted RRF Sweep
Add a unit test evaluating 10 mixed queries (5 paraphrased, 5 SKU-heavy) across `(denseWeight, lexicalWeight)` pairs `(1.0, 1.0)`, `(1.5, 1.0)`, and `(1.0, 1.5)` — log MRR (Mean Reciprocal Rank) for each weight tuple.

### Assignment 3 — Architect Stretch *(60 min)*: PostgreSQL Hybrid SQL Adapter
Implement `PgHybridRetriever` using `JdbcTemplate` running the exact single-CTE `pgvector` + `tsvector` RRF query from Section 2.1 against Day 11's Docker Compose database (add the `content_tsv` generated column and GIN index via SQL migration!).

### Self-Check Rubric
- [ ] I ran `mvn test` in `code/day-13/` and all offline tests pass.
- [ ] I can implement RRF (`1 / (k + rank)`) on a whiteboard in 2 minutes.
- [ ] I verified exact SKU matching wins via BM25 + RRF + `DeterministicReranker`.
- [ ] I know when to skip LLM query rewriting to protect CPU latency.

---

## 9. Day 13 Cheat Sheet & What's Next

```text
Why Hybrid:     Dense = paraphrases  |  BM25/tsvector = SKUs, order IDs, error codes
RRF Formula:    sum(w / (60 + rank_1_based))  — zero scale mismatch, deterministic tie-break
PG Hybrid SQL:  CTE dense (<=>) FULL OUTER JOIN CTE lexical (GIN tsvector) + ACL in BOTH!
Query Rewrites: Spring AI RewriteQueryTransformer / MultiQueryExpander | LC4j Compressing / Expanding
Rerank & Trim:  Deterministic code boost (<1ms) + ContextualCompressor -> crisp prompt context
```

**Coming up on Day 14 (Week 2 Capstone):** *Policy-Grounded Support Agent — bringing together Day 8 memory, Day 9 embeddings, Day 10 Tika ingestion + SHA-256 dedup, Day 11 tenant ACL filters, Day 12 citation verification + abstention + injection guard, and Day 13 hybrid RRF search into one cohesive Spring AI + LangChain4j capstone!*
