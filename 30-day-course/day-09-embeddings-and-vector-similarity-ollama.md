# Day 9 — Embeddings & Vector Similarity from First Principles (Ollama `nomic-embed-text`)

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 9 of 30 |
| **Estimated Study Time** | 2–2.5 hours (vector math + Ollama `/api/embed` + drift guards + offline tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (nomic-embed-text)` |
| **Deliverable** | Dual-framework **Semantic Search Ranking API** with pure-Java vector math (**cosine similarity, dot product, L2 distance**, unit normalization, zero-vector & NaN guards) and **embedding version-drift protection** |
| **Navigation** | [← Day 8](./day-08-conversation-memory-windowed-token-budgeted-jdbc-redis.md) · [Course Index](./README.md) · [Day 10 →](./day-10-document-ingestion-and-chunking-apache-tika.md) |

---

## Learning Objectives

By the end of Day 9, you will be able to:

1. Explain what a **dense embedding vector** represents geometrically and why keyword search misses semantic paraphrases.
2. Compute **cosine similarity**, **dot product**, and **L2 Euclidean distance** in pure Java — including L2 normalization, dimension validation, `NaN`/`Infinity` checks, and zero-vector guards.
3. Call Ollama's `/api/embed` endpoint via both **Spring AI 1.1.8** (`OllamaEmbeddingModel` + `OllamaEmbeddingOptions`) and **LangChain4j 1.25.0-beta35** (`OllamaEmbeddingModel`) using `nomic-embed-text` (768 dimensions).
4. Explain **embedding version drift** — why silently mixing vectors from two models (or two quantizations/revisions) destroys retrieval quality — and enforce **fail-fast model fingerprinting**.
5. Know when **embeddings are the wrong tool** (exact SKUs, order IDs, amounts, boolean permissions).

---

## 1. Core Concepts

### 1.1 Sparse Keywords vs Dense Embeddings

Traditional search (SQL `LIKE`, inverted indexes, BM25) matches exact characters/stems:

- Query: `"How do I send back a broken laptop?"`
- Policy doc: `"Defective hardware returns must be initiated within 14 calendar days."`

Zero overlapping words (`send back` ≠ `returns`, `broken` ≠ `defective`, `laptop` ≠ `hardware`)!

An **embedding model** maps any text string into a fixed-length array of floating-point numbers (`float[768]` for `nomic-embed-text`). Sentences with similar **meaning** land near each other in that 768-dimensional vector space — even when they share zero keywords.

```text
"How do I send back a broken laptop?"       ──► [ 0.041, -0.118,  0.072, ... ] (768 floats)
"Defective hardware returns take 14 days."  ──► [ 0.039, -0.112,  0.068, ... ] (close angle!)
"Reset your corporate VPN password."        ──► [-0.204,  0.088, -0.151, ... ] (far angle!)
```

### 1.2 Choosing a Local Embedding Model (`nomic-embed-text`)

| Model (Ollama) | Dimensions | Context Window | Disk Size | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **`nomic-embed-text`** | **`768`** | `8192` tokens | ~274 MB | Course default: fast on CPU, strong retrieval quality, uses task prefixes |
| `mxbai-embed-large` | `1024` | `512` tokens | ~670 MB | Higher accuracy on short chunks, shorter context cap |
| `all-minilm` | `384` | `256` tokens | ~46 MB | Ultra-fast for CI/laptops, noticeably weaker on nuanced policies |
| `bge-m3` | `1024` | `8192` tokens | ~1.2 GB | Strong multilingual support if RAM permits |

> [!TIP]
> **`nomic-embed-text` Task Prefixes:** `nomic-embed-text` was trained with **asymmetric retrieval prefixes**:
> - Prefix documents/chunks at index time with `"search_document: " + text`
> - Prefix user questions at query time with `"search_query: " + query`
>
> Using consistent prefixes meaningfully boosts Recall@5 on technical and policy corpora. If you switch to a model that does not use prefixes, **treat the prefix template as part of your embedding version fingerprint!**

### 1.3 Cosine Similarity vs Dot Product vs L2 Euclidean Distance

Given two vectors $\mathbf{a}, \mathbf{b} \in \mathbb{R}^d$:

| Metric | Formula | Range | Sensitive to Magnitude? | Typical Use |
| :--- | :--- | :--- | :--- | :--- |
| **Cosine Similarity** | $\frac{\mathbf{a} \cdot \mathbf{b}}{\|\mathbf{a}\|_2 \|\mathbf{b}\|_2}$ | `[-1.0, +1.0]` (`+1` identical direction) | **No** (measures angle only) | Default for text RAG (`pgvector` cosine distance $= 1 - \cos$) |
| **Dot Product (Inner Product)** | $\sum_{i=1}^d a_i b_i$ | $(-\infty, +\infty)$ | **Yes** — unless unit-normalized! | Fastest when vectors are **pre-normalized** (`cos == dot`) |
| **L2 Euclidean Distance** | $\sqrt{\sum_{i=1}^d (a_i - b_i)^2}$ | `[0.0, +∞)` (`0` identical) | Yes | Clustering, unnormalized dense spaces (`pgvector` `<->`) |

**Key Mathematical Identity:** When both vectors are **L2-normalized** ($\|\mathbf{a}\|_2 = \|\mathbf{b}\|_2 = 1.0$):

- $\text{cosine}(\mathbf{a}, \mathbf{b}) = \mathbf{a} \cdot \mathbf{b}$
- $\|\mathbf{a} - \mathbf{b}\|_2^2 = 2 - 2(\mathbf{a} \cdot \mathbf{b})$

All three metrics produce the **exact same ranking** for unit-normalized vectors! Normalizing once at ingestion time lets dot product run with zero square roots at query time.

### 1.4 Embedding Version Drift (The Silent RAG Killer)

Vectors from two different embedding models (or even `nomic-embed-text:v1` vs `nomic-embed-text:v1.5`, or with vs without `"search_document: "` prefix) live in **completely incompatible coordinate systems** — even when both have 768 dimensions!

Comparing a `model-A` query vector against `model-B` stored document vectors does **not** throw a SQL error if dimensions match — it silently returns **garbage rankings**!

**Mandatory Production Rule:** Persist an `EmbeddingFingerprint(modelName, modelVersion, dimensions, prefixPolicy)` alongside every stored vector (and in an index metadata table). At startup and query time, **reject searches on mismatch** and trigger a blue/green re-index job into a new table/column before swapping traffic.

### 1.5 When NOT to Use Embeddings

- **Exact identifiers:** Order IDs (`ORD-1002`), SKUs (`SKU-AX9-44`), invoice numbers, error codes (`ORA-00942`). Use SQL/BM25 (see Day 13 hybrid search).
- **Monetary & numeric comparisons:** `"invoices > 5000.00 INR"` belongs in SQL `WHERE amount > 5000.00`, never cosine similarity!
- **Authorization & ACL checks:** Never embed user roles and hope cosine similarity keeps Tenant B out — always apply hard deterministic filters (`WHERE tenant_id = ?`).
- **Tiny exact catalogs (< 200 items)** where structured dropdowns or full-text search already hit 100% precision in 1 ms.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Ollama `/api/embed` Wire Format

Modern Ollama exposes **`POST /api/embed`** (replacing legacy single-prompt `/api/embeddings`) and supports **batched string arrays** in one HTTP call:

```json
POST http://localhost:11434/api/embed
{
  "model": "nomic-embed-text",
  "input": [
    "search_document: Returns are accepted within 14 days of delivery.",
    "search_document: Standard freight takes 3 to 5 business days."
  ],
  "keep_alive": "10m",
  "options": {
    "num_ctx": 2048
  }
}
```

Response:

```json
{
  "model": "nomic-embed-text",
  "embeddings": [
    [0.02184, -0.04491, 0.01307, "... 768 floats total ..."],
    [-0.00912, 0.03144, 0.05218, "... 768 floats total ..."]
  ],
  "total_duration": 184231000,
  "load_duration": 12054000,
  "prompt_eval_count": 29
}
```

Notice the **RAM math** for storing raw `float32` vectors:

- `1` vector of `768` dims = `768 × 4 bytes = 3,072 bytes (~3 KB)`
- `100,000` chunks = `~307 MB` raw vectors (roughly `~450–600 MB` in PostgreSQL once HNSW graph edges and heap metadata are added!)
- `1,000,000` chunks = `~3.07 GB` raw vectors (plus HNSW index RAM — plan sizing carefully on Day 11!).

### 2.2 Spring AI 1.1.8 vs LangChain4j 1.25.0-beta35 Internals

| Aspect | Spring AI 1.1.8 | LangChain4j 1.25.0-beta35 |
| :--- | :--- | :--- |
| **Core Interface** | `org.springframework.ai.embedding.EmbeddingModel` | `dev.langchain4j.model.embedding.EmbeddingModel` |
| **Ollama Impl** | `org.springframework.ai.ollama.OllamaEmbeddingModel` | `dev.langchain4j.model.ollama.OllamaEmbeddingModel` |
| **Options Class** | `OllamaEmbeddingOptions` (NEVER deprecated `OllamaOptions`) | Builder methods (`.baseUrl(...)`, `.modelName(...)`, `.timeout(...)`) |
| **Batch Call** | `call(new EmbeddingRequest(texts, options))` → `EmbeddingResponse` | `embedAll(List<TextSegment>)` → `Response<List<Embedding>>` |
| **Vector Type** | `float[]` (`Embedding.getOutput()`) | `float[]` (`Embedding.vector()`, `vectorAsList()`) |
| **Auto-config YAML** | `spring.ai.ollama.embedding.options.model` | Explicit `@Bean` via `OllamaEmbeddingModel.builder()` or starter props |

### 2.3 Floating-Point Stability & Zero-Vector Pitfalls in Java

Three subtle bugs break naive Java similarity functions:

1. **Zero vector division (`0.0 / 0.0`):** An empty string or corrupted embedding produces `norm == 0.0`. Naive cosine returns `NaN`, and `Double.compare(NaN, 0.8)` breaks `List.sort(...)` (even throwing `IllegalArgumentException: Comparison method violates its general contract!` in TimSort!).
2. **Accumulation precision:** Accumulate dot products and squared norms in **`double`** (53-bit mantissa), not `float` (24-bit mantissa), to minimize rounding drift across 768–3,072 dimensions.
3. **Dimension mismatch:** Never silently loop up to `Math.min(a.length, b.length)`! Always throw `IllegalArgumentException` immediately — silent truncation hides model drift.

---

## 3. Real-World Enterprise Examples

### Example 1: Policy FAQ Semantic Finder (Zero-Miss Paraphrase Matching)
- **Deterministic Java:** Validates `EmbeddingFingerprint` on boot; maintains pre-normalized `float[768]` vectors with document IDs, tenant IDs, and effective dates; filters out expired policies **before** ranking.
- **Embedding Model (`nomic-embed-text`):** Converts `"Can I swap a defective charger?"` with `"search_query: "` prefix into a 768-dim vector.
- **LLM (Optional):** Not even required if returning the top-1 verified policy card directly!
- **Human Gate:** Support agents review edge-case appeals flagged below the confidence threshold (`< 0.60`).

### Example 2: Duplicate Support Ticket Detector
- **Deterministic Java:** On every new ticket submission, embeds title + description, computes cosine similarity against the last 30 days of open tickets **within the same `tenantId`**, and flags potential duplicates if `score >= 0.88`.
- **LLM:** Not called during triage (saves cost and latency — pure embedding math runs in `< 40 ms`!).
- **Tool:** Links ticket IDs only after validation.
- **Human Gate:** Queue lead confirms merge before closing duplicate tickets.

### Example 3: Enterprise Glossary & Runbook Search
- **Deterministic Java:** Stores `modelVersion = "nomic-embed-text:v1.5-prefix-v1"` in metadata. During model upgrade, runs a shadow backfill job into a new index and switches via config flag only after verifying Recall@5 improves on a golden test set.
- **Embedding Model:** Generates vectors in batches of 32 texts (staying well inside CPU memory spikes).
- **Human Gate:** Platform engineer signs off on the shadow benchmark before dropping the old vector table.

---

## 4. Architecture

### 4.1 Semantic Ranking & Drift-Protection Flow

```mermaid
flowchart LR
    Ingest["Policy Texts + Metadata"] --> PrefixDoc["Prefix 'search_document: '"]
    PrefixDoc --> Embed["Ollama /api/embed (nomic-embed-text, 768d)"]
    Embed --> Norm["Validate Finite & L2-Normalize (double acc)"]
    Norm --> Store["In-Memory Index (+ EmbeddingFingerprint)"]

    Query["User Query"] --> PrefixQ["Prefix 'search_query: '"]
    PrefixQ --> EmbedQ["Ollama /api/embed"]
    EmbedQ --> Guard["Drift Guard (Model + Version + Dim Check)"]
    Guard --> Rank["Exact Similarity Rank (Cosine / Dot / L2)"]
    Store --> Rank
    Rank --> Out["Top-K Ranked Results + Scores"]
```

### 4.2 Multi-Module Package Layout

```text
code/day-09/
├── pom.xml
├── day09-spring-ai/
│   ├── pom.xml
│   └── src/
│       ├── main/resources/application.yml
│       ├── main/java/com/agentic/day09/springai/
│       │   ├── Day09SpringAiApplication.java
│       │   ├── vector/
│       │   │   ├── EmbeddingFingerprint.java
│       │   │   ├── SimilarityMetric.java
│       │   │   ├── VectorMath.java
│       │   │   └── SemanticSearchIndex.java
│       │   ├── service/
│       │   │   └── SpringAiSemanticSearchService.java
│       │   └── api/
│       │       └── SemanticSearchController.java
│       └── test/java/com/agentic/day09/springai/
│           ├── VectorMathTest.java
│           └── SemanticSearchIndexTest.java
└── day09-langchain4j/
    ├── pom.xml
    └── src/
        ├── main/resources/application.yml
        ├── main/java/com/agentic/day09/lc4j/
        │   ├── Day09LangChain4jApplication.java
        │   ├── config/
        │   │   └── EmbeddingConfig.java
        │   ├── vector/
        │   │   ├── EmbeddingFingerprint.java
        │   │   ├── VectorMath.java
        │   │   └── SemanticSearchIndex.java
        │   ├── service/
        │   │   └── LangChain4jSemanticSearchService.java
        │   └── api/
        │       └── SemanticSearchController.java
        └── test/java/com/agentic/day09/lc4j/
            └── LangChain4jSemanticSearchServiceTest.java
```

---

## 5. Complete Runnable Code

### 5.1 Parent `code/day-09/pom.xml`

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
    <artifactId>day-09-parent</artifactId>
    <version>1.0.0</version>
    <packaging>pom</packaging>

    <modules>
        <module>day09-spring-ai</module>
        <module>day09-langchain4j</module>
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

### 5.2 Module A — Spring AI (`day09-spring-ai`)

#### `day09-spring-ai/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-09-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day09-spring-ai</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `day09-spring-ai/src/main/resources/application.yml`

```yaml
server:
  port: 8081

spring:
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      embedding:
        options:
          model: ${OLLAMA_EMBED_MODEL:nomic-embed-text}
          num-ctx: 2048
          keep-alive: 10m

app:
  embedding:
    model-name: ${OLLAMA_EMBED_MODEL:nomic-embed-text}
    model-version: v1.5
    dimensions: 768
    document-prefix: "search_document: "
    query-prefix: "search_query: "
```

#### `Day09SpringAiApplication.java`

```java
package com.agentic.day09.springai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day09SpringAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day09SpringAiApplication.class, args);
    }
}
```

#### `vector/EmbeddingFingerprint.java`

```java
package com.agentic.day09.springai.vector;

import java.util.Objects;

/**
 * Immutable provenance tag identifying the exact vector space.
 * Changing ANY field invalidates previously stored vectors and requires re-indexing.
 */
public record EmbeddingFingerprint(
        String modelName,
        String modelVersion,
        int dimensions,
        String documentPrefix,
        String queryPrefix) {

    public EmbeddingFingerprint {
        Objects.requireNonNull(modelName, "modelName must not be null");
        Objects.requireNonNull(modelVersion, "modelVersion must not be null");
        Objects.requireNonNull(documentPrefix, "documentPrefix must not be null");
        Objects.requireNonNull(queryPrefix, "queryPrefix must not be null");
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be > 0");
        }
    }

    public void assertCompatibleWith(EmbeddingFingerprint other) {
        if (!this.equals(other)) {
            throw new IllegalStateException(
                    "Embedding version drift detected! Stored=" + this + " vs Incoming=" + other
                            + ". Re-index into a new vector namespace before querying.");
        }
    }
}
```

#### `vector/SimilarityMetric.java`

```java
package com.agentic.day09.springai.vector;

public enum SimilarityMetric {
    COSINE,
    DOT_PRODUCT,
    EUCLIDEAN_DISTANCE
}
```

#### `vector/VectorMath.java`

```java
package com.agentic.day09.springai.vector;

/**
 * Precision-safe vector similarity math using double accumulators.
 * Guards against dimension mismatch, NaN/Infinity, and zero-norm vectors.
 */
public final class VectorMath {

    private static final double EPSILON = 1e-12;

    private VectorMath() {}

    public static void validateFinite(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Vector must not be null or empty");
        }
        for (int i = 0; i < vector.length; i++) {
            if (!Float.isFinite(vector[i])) {
                throw new IllegalArgumentException("Vector contains non-finite value at index " + i);
            }
        }
    }

    public static void requireSameDimension(float[] a, float[] b) {
        validateFinite(a);
        validateFinite(b);
        if (a.length != b.length) {
            throw new IllegalArgumentException(
                    "Vector dimension mismatch: " + a.length + " vs " + b.length);
        }
    }

    public static double l2Norm(float[] vector) {
        validateFinite(vector);
        double sumSquares = 0.0;
        for (float v : vector) {
            sumSquares += (double) v * (double) v;
        }
        return Math.sqrt(sumSquares);
    }

    public static float[] normalize(float[] vector) {
        double norm = l2Norm(vector);
        if (norm < EPSILON) {
            throw new IllegalArgumentException("Cannot L2-normalize a zero-magnitude vector");
        }
        float[] unit = new float[vector.length];
        for (int i = 0; i < vector.length; i++) {
            unit[i] = (float) ((double) vector[i] / norm);
        }
        return unit;
    }

    public static double dotProduct(float[] a, float[] b) {
        requireSameDimension(a, b);
        double dot = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * (double) b[i];
        }
        return dot;
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        requireSameDimension(a, b);
        double dot = 0.0;
        double normASq = 0.0;
        double normBSq = 0.0;
        for (int i = 0; i < a.length; i++) {
            double da = a[i];
            double db = b[i];
            dot += da * db;
            normASq += da * da;
            normBSq += db * db;
        }
        double denom = Math.sqrt(normASq) * Math.sqrt(normBSq);
        if (denom < EPSILON) {
            return 0.0; // Zero-vector guard prevents NaN breaking sort contracts
        }
        double raw = dot / denom;
        return Math.max(-1.0, Math.min(1.0, raw));
    }

    public static double euclideanDistance(float[] a, float[] b) {
        requireSameDimension(a, b);
        double sumSq = 0.0;
        for (int i = 0; i < a.length; i++) {
            double diff = (double) a[i] - (double) b[i];
            sumSq += diff * diff;
        }
        return Math.sqrt(sumSq);
    }
}
```

#### `vector/SemanticSearchIndex.java`

```java
package com.agentic.day09.springai.vector;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thread-safe in-memory semantic index with strict tenant filtering
 * and embedding version-drift checks.
 */
public class SemanticSearchIndex {

    private final EmbeddingFingerprint indexFingerprint;
    private final List<StoredEntry> entries = new CopyOnWriteArrayList<>();

    public SemanticSearchIndex(EmbeddingFingerprint indexFingerprint) {
        this.indexFingerprint = Objects.requireNonNull(indexFingerprint, "indexFingerprint required");
    }

    public void add(String id, String tenantId, String text, float[] rawVector, EmbeddingFingerprint fingerprint) {
        indexFingerprint.assertCompatibleWith(fingerprint);
        if (rawVector.length != indexFingerprint.dimensions()) {
            throw new IllegalArgumentException(
                    "Expected " + indexFingerprint.dimensions() + " dims, got " + rawVector.length);
        }
        float[] normalized = VectorMath.normalize(rawVector);
        entries.add(new StoredEntry(id, tenantId, text, normalized));
    }

    public List<RankedHit> search(
            String tenantId,
            float[] rawQueryVector,
            EmbeddingFingerprint queryFingerprint,
            SimilarityMetric metric,
            int topK) {
        indexFingerprint.assertCompatibleWith(queryFingerprint);
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be > 0");
        }
        float[] queryNorm = VectorMath.normalize(rawQueryVector);

        Comparator<RankedHit> comparator = metric == SimilarityMetric.EUCLIDEAN_DISTANCE
                ? Comparator.comparingDouble(RankedHit::score)
                : Comparator.comparingDouble(RankedHit::score).reversed();

        return entries.stream()
                .filter(entry -> entry.tenantId().equals(tenantId))
                .map(entry -> new RankedHit(
                        entry.id(),
                        entry.text(),
                        score(metric, queryNorm, entry.unitVector())))
                .sorted(comparator)
                .limit(topK)
                .toList();
    }

    public int size() {
        return entries.size();
    }

    public EmbeddingFingerprint fingerprint() {
        return indexFingerprint;
    }

    private double score(SimilarityMetric metric, float[] queryUnit, float[] docUnit) {
        return switch (metric) {
            case COSINE -> VectorMath.cosineSimilarity(queryUnit, docUnit);
            case DOT_PRODUCT -> VectorMath.dotProduct(queryUnit, docUnit);
            case EUCLIDEAN_DISTANCE -> VectorMath.euclideanDistance(queryUnit, docUnit);
        };
    }

    private record StoredEntry(String id, String tenantId, String text, float[] unitVector) {}

    public record RankedHit(String id, String text, double score) {}
}
```

#### `service/SpringAiSemanticSearchService.java`

```java
package com.agentic.day09.springai.service;

import com.agentic.day09.springai.vector.EmbeddingFingerprint;
import com.agentic.day09.springai.vector.SemanticSearchIndex;
import com.agentic.day09.springai.vector.SimilarityMetric;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SpringAiSemanticSearchService {

    private final EmbeddingModel embeddingModel;
    private final EmbeddingFingerprint fingerprint;
    private final SemanticSearchIndex index;

    public SpringAiSemanticSearchService(
            EmbeddingModel embeddingModel,
            @Value("${app.embedding.model-name:nomic-embed-text}") String modelName,
            @Value("${app.embedding.model-version:v1.5}") String modelVersion,
            @Value("${app.embedding.dimensions:768}") int dimensions,
            @Value("${app.embedding.document-prefix:search_document: }") String docPrefix,
            @Value("${app.embedding.query-prefix:search_query: }") String queryPrefix) {
        this.embeddingModel = embeddingModel;
        this.fingerprint = new EmbeddingFingerprint(modelName, modelVersion, dimensions, docPrefix, queryPrefix);
        this.index = new SemanticSearchIndex(this.fingerprint);
    }

    public int indexDocuments(String tenantId, List<DocInput> documents) {
        if (documents == null || documents.isEmpty()) {
            return 0;
        }
        List<String> prefixed = documents.stream()
                .map(d -> fingerprint.documentPrefix() + d.text())
                .toList();

        // Explicit OllamaEmbeddingOptions (never deprecated OllamaOptions!)
        OllamaEmbeddingOptions options = OllamaEmbeddingOptions.builder()
                .model(fingerprint.modelName())
                .build();
        EmbeddingResponse response = embeddingModel.call(new EmbeddingRequest(prefixed, options));
        List<Embedding> results = response.getResults();
        if (results.size() != documents.size()) {
            throw new IllegalStateException("Embedding count mismatch: expected "
                    + documents.size() + ", got " + results.size());
        }
        for (int i = 0; i < documents.size(); i++) {
            DocInput doc = documents.get(i);
            index.add(doc.id(), tenantId, doc.text(), results.get(i).getOutput(), fingerprint);
        }
        return documents.size();
    }

    public List<SemanticSearchIndex.RankedHit> search(
            String tenantId, String query, SimilarityMetric metric, int topK) {
        OllamaEmbeddingOptions options = OllamaEmbeddingOptions.builder()
                .model(fingerprint.modelName())
                .build();
        EmbeddingResponse response = embeddingModel.call(
                new EmbeddingRequest(List.of(fingerprint.queryPrefix() + query), options));
        float[] queryVector = response.getResults().get(0).getOutput();
        return index.search(tenantId, queryVector, fingerprint, metric, topK);
    }

    public EmbeddingFingerprint fingerprint() {
        return fingerprint;
    }

    public record DocInput(String id, String text) {}
}
```

#### `api/SemanticSearchController.java`

```java
package com.agentic.day09.springai.api;

import com.agentic.day09.springai.service.SpringAiSemanticSearchService;
import com.agentic.day09.springai.vector.EmbeddingFingerprint;
import com.agentic.day09.springai.vector.SemanticSearchIndex;
import com.agentic.day09.springai.vector.SimilarityMetric;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/spring-ai/embeddings")
public class SemanticSearchController {

    private final SpringAiSemanticSearchService service;

    public SemanticSearchController(SpringAiSemanticSearchService service) {
        this.service = service;
    }

    @GetMapping("/fingerprint")
    public EmbeddingFingerprint fingerprint() {
        return service.fingerprint();
    }

    @PostMapping("/index")
    public IndexResponse index(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody IndexRequest request) {
        int count = service.indexDocuments(tenantId, request.documents());
        return new IndexResponse(count, service.fingerprint().modelName());
    }

    @PostMapping("/search")
    public SearchResponse search(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody SearchRequest request) {
        SimilarityMetric metric = request.metric() == null ? SimilarityMetric.COSINE : request.metric();
        int topK = request.topK() == null ? 3 : request.topK();
        List<SemanticSearchIndex.RankedHit> hits = service.search(tenantId, request.query(), metric, topK);
        return new SearchResponse(metric, hits);
    }

    public record IndexRequest(@NotEmpty List<SpringAiSemanticSearchService.DocInput> documents) {}
    public record IndexResponse(int indexedCount, String modelName) {}
    public record SearchRequest(
            @NotBlank String query,
            SimilarityMetric metric,
            @Min(1) @Max(20) Integer topK) {}
    public record SearchResponse(SimilarityMetric metric, List<SemanticSearchIndex.RankedHit> hits) {}
}
```

#### Spring AI Offline Tests

**`VectorMathTest.java`**

```java
package com.agentic.day09.springai;

import com.agentic.day09.springai.vector.VectorMath;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class VectorMathTest {

    @Test
    void cosineEqualsDotProductForUnitNormalizedVectors() {
        float[] a = VectorMath.normalize(new float[]{3f, 4f, 0f});
        float[] b = VectorMath.normalize(new float[]{4f, 3f, 0f});

        double cosine = VectorMath.cosineSimilarity(a, b);
        double dot = VectorMath.dotProduct(a, b);
        double l2 = VectorMath.euclideanDistance(a, b);

        assertThat(cosine).isCloseTo(0.96, within(1e-6));
        assertThat(dot).isCloseTo(cosine, within(1e-6));
        assertThat(l2 * l2).isCloseTo(2.0 - 2.0 * dot, within(1e-6));
    }

    @Test
    void zeroVectorReturnsZeroInsteadOfNaN() {
        double sim = VectorMath.cosineSimilarity(new float[]{0f, 0f, 0f}, new float[]{1f, 2f, 3f});
        assertThat(sim).isEqualTo(0.0);
        assertThat(Double.isNaN(sim)).isFalse();
    }

    @Test
    void rejectsDimensionMismatchAndNonFiniteValues() {
        assertThatThrownBy(() -> VectorMath.cosineSimilarity(new float[]{1f, 2f}, new float[]{1f, 2f, 3f}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dimension mismatch");

        assertThatThrownBy(() -> VectorMath.normalize(new float[]{Float.NaN, 1f}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-finite");

        assertThatThrownBy(() -> VectorMath.normalize(new float[]{0f, 0f}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("zero-magnitude");
    }
}
```

**`SemanticSearchIndexTest.java`**

```java
package com.agentic.day09.springai;

import com.agentic.day09.springai.vector.EmbeddingFingerprint;
import com.agentic.day09.springai.vector.SemanticSearchIndex;
import com.agentic.day09.springai.vector.SimilarityMetric;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SemanticSearchIndexTest {

    private static final EmbeddingFingerprint FP_V1 =
            new EmbeddingFingerprint("nomic-embed-text", "v1.5", 3, "search_document: ", "search_query: ");

    @Test
    void ranksEquivalentlyAcrossMetricsAndEnforcesTenantFilter() {
        SemanticSearchIndex index = new SemanticSearchIndex(FP_V1);
        index.add("returns-14d", "tenant-acme", "Defective returns within 14 days", new float[]{0.9f, 0.2f, 0.0f}, FP_V1);
        index.add("vpn-reset", "tenant-acme", "Corporate VPN password reset", new float[]{-0.8f, 0.3f, 0.5f}, FP_V1);
        index.add("secret-globex", "tenant-globex", "Globex private terms", new float[]{1.0f, 0.0f, 0.0f}, FP_V1);

        float[] query = new float[]{1.0f, 0.1f, 0.0f};
        List<SemanticSearchIndex.RankedHit> cos = index.search("tenant-acme", query, FP_V1, SimilarityMetric.COSINE, 2);
        List<SemanticSearchIndex.RankedHit> l2 = index.search("tenant-acme", query, FP_V1, SimilarityMetric.EUCLIDEAN_DISTANCE, 2);

        assertThat(cos).extracting(SemanticSearchIndex.RankedHit::id)
                .containsExactly("returns-14d", "vpn-reset");
        assertThat(l2).extracting(SemanticSearchIndex.RankedHit::id)
                .containsExactly("returns-14d", "vpn-reset");
    }

    @Test
    void failsFastOnEmbeddingVersionDrift() {
        SemanticSearchIndex index = new SemanticSearchIndex(FP_V1);
        EmbeddingFingerprint drifted =
                new EmbeddingFingerprint("mxbai-embed-large", "v1.0", 3, "", "");

        assertThatThrownBy(() -> index.add("d1", "tenant-acme", "Policy", new float[]{1f, 0f, 0f}, drifted))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("version drift");
    }
}
```

---

### 5.3 Module B — LangChain4j (`day09-langchain4j`)

#### `day09-langchain4j/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-09-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day09-langchain4j</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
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

#### `day09-langchain4j/src/main/resources/application.yml`

```yaml
server:
  port: 8082

app:
  ollama:
    base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
  embedding:
    model-name: ${OLLAMA_EMBED_MODEL:nomic-embed-text}
    model-version: v1.5
    dimensions: 768
    document-prefix: "search_document: "
    query-prefix: "search_query: "
```

#### `Day09LangChain4jApplication.java`

```java
package com.agentic.day09.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day09LangChain4jApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day09LangChain4jApplication.class, args);
    }
}
```

#### `config/EmbeddingConfig.java`

```java
package com.agentic.day09.lc4j.config;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class EmbeddingConfig {

    @Bean
    public EmbeddingModel ollamaEmbeddingModel(
            @Value("${app.ollama.base-url:http://localhost:11434}") String baseUrl,
            @Value("${app.embedding.model-name:nomic-embed-text}") String modelName) {
        return OllamaEmbeddingModel.builder()
                .baseUrl(baseUrl)
                .modelName(modelName)
                .timeout(Duration.ofSeconds(60))
                .build();
    }
}
```

#### `vector/EmbeddingFingerprint.java`, `vector/VectorMath.java`, `vector/SemanticSearchIndex.java`

```java
package com.agentic.day09.lc4j.vector;

import java.util.Objects;

public record EmbeddingFingerprint(
        String modelName,
        String modelVersion,
        int dimensions,
        String documentPrefix,
        String queryPrefix) {

    public EmbeddingFingerprint {
        Objects.requireNonNull(modelName, "modelName must not be null");
        Objects.requireNonNull(modelVersion, "modelVersion must not be null");
        Objects.requireNonNull(documentPrefix, "documentPrefix must not be null");
        Objects.requireNonNull(queryPrefix, "queryPrefix must not be null");
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be > 0");
        }
    }

    public void assertCompatibleWith(EmbeddingFingerprint other) {
        if (!this.equals(other)) {
            throw new IllegalStateException("Embedding version drift: " + this + " vs " + other);
        }
    }
}
```

```java
package com.agentic.day09.lc4j.vector;

public final class VectorMath {

    private static final double EPSILON = 1e-12;

    private VectorMath() {}

    public static float[] normalize(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("Vector must not be null or empty");
        }
        double sumSq = 0.0;
        for (int i = 0; i < vector.length; i++) {
            if (!Float.isFinite(vector[i])) {
                throw new IllegalArgumentException("Non-finite float at index " + i);
            }
            sumSq += (double) vector[i] * (double) vector[i];
        }
        double norm = Math.sqrt(sumSq);
        if (norm < EPSILON) {
            throw new IllegalArgumentException("Cannot normalize zero vector");
        }
        float[] out = new float[vector.length];
        for (int i = 0; i < vector.length; i++) {
            out[i] = (float) ((double) vector[i] / norm);
        }
        return out;
    }

    public static double dotProduct(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("Dimension mismatch: " + a.length + " vs " + b.length);
        }
        double sum = 0.0;
        for (int i = 0; i < a.length; i++) {
            sum += (double) a[i] * (double) b[i];
        }
        return sum;
    }
}
```

```java
package com.agentic.day09.lc4j.vector;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

public class SemanticSearchIndex {

    private final EmbeddingFingerprint fingerprint;
    private final List<Entry> entries = new CopyOnWriteArrayList<>();

    public SemanticSearchIndex(EmbeddingFingerprint fingerprint) {
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint required");
    }

    public void add(String id, String tenantId, String text, float[] vector, EmbeddingFingerprint incoming) {
        fingerprint.assertCompatibleWith(incoming);
        if (vector.length != fingerprint.dimensions()) {
            throw new IllegalArgumentException("Dimension mismatch: " + vector.length);
        }
        entries.add(new Entry(id, tenantId, text, VectorMath.normalize(vector)));
    }

    public List<RankedHit> search(String tenantId, float[] queryVector, EmbeddingFingerprint incoming, int topK) {
        fingerprint.assertCompatibleWith(incoming);
        float[] queryNorm = VectorMath.normalize(queryVector);
        return entries.stream()
                .filter(e -> e.tenantId().equals(tenantId))
                .map(e -> new RankedHit(e.id(), e.text(), VectorMath.dotProduct(queryNorm, e.unit())))
                .sorted(Comparator.comparingDouble(RankedHit::score).reversed())
                .limit(topK)
                .toList();
    }

    private record Entry(String id, String tenantId, String text, float[] unit) {}
    public record RankedHit(String id, String text, double score) {}
}
```

#### `service/LangChain4jSemanticSearchService.java`

```java
package com.agentic.day09.lc4j.service;

import com.agentic.day09.lc4j.vector.EmbeddingFingerprint;
import com.agentic.day09.lc4j.vector.SemanticSearchIndex;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class LangChain4jSemanticSearchService {

    private final EmbeddingModel embeddingModel;
    private final EmbeddingFingerprint fingerprint;
    private final SemanticSearchIndex index;

    public LangChain4jSemanticSearchService(
            EmbeddingModel embeddingModel,
            @Value("${app.embedding.model-name:nomic-embed-text}") String modelName,
            @Value("${app.embedding.model-version:v1.5}") String modelVersion,
            @Value("${app.embedding.dimensions:768}") int dimensions,
            @Value("${app.embedding.document-prefix:search_document: }") String docPrefix,
            @Value("${app.embedding.query-prefix:search_query: }") String queryPrefix) {
        this.embeddingModel = embeddingModel;
        this.fingerprint = new EmbeddingFingerprint(modelName, modelVersion, dimensions, docPrefix, queryPrefix);
        this.index = new SemanticSearchIndex(this.fingerprint);
    }

    public int indexDocuments(String tenantId, List<DocInput> documents) {
        List<TextSegment> segments = documents.stream()
                .map(d -> TextSegment.from(fingerprint.documentPrefix() + d.text()))
                .toList();
        List<Embedding> embeddings = embeddingModel.embedAll(segments).content();
        for (int i = 0; i < documents.size(); i++) {
            DocInput doc = documents.get(i);
            index.add(doc.id(), tenantId, doc.text(), embeddings.get(i).vector(), fingerprint);
        }
        return documents.size();
    }

    public List<SemanticSearchIndex.RankedHit> search(String tenantId, String query, int topK) {
        Embedding queryEmbedding = embeddingModel.embed(fingerprint.queryPrefix() + query).content();
        return index.search(tenantId, queryEmbedding.vector(), fingerprint, topK);
    }

    public record DocInput(String id, String text) {}
}
```

#### `api/SemanticSearchController.java`

```java
package com.agentic.day09.lc4j.api;

import com.agentic.day09.lc4j.service.LangChain4jSemanticSearchService;
import com.agentic.day09.lc4j.vector.SemanticSearchIndex;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/langchain4j/embeddings")
public class SemanticSearchController {

    private final LangChain4jSemanticSearchService service;

    public SemanticSearchController(LangChain4jSemanticSearchService service) {
        this.service = service;
    }

    @PostMapping("/index")
    public IndexResponse index(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody IndexRequest request) {
        return new IndexResponse(service.indexDocuments(tenantId, request.documents()));
    }

    @PostMapping("/search")
    public List<SemanticSearchIndex.RankedHit> search(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody SearchRequest request) {
        return service.search(tenantId, request.query(), request.topK() == null ? 3 : request.topK());
    }

    public record IndexRequest(@NotEmpty List<LangChain4jSemanticSearchService.DocInput> documents) {}
    public record IndexResponse(int indexedCount) {}
    public record SearchRequest(@NotBlank String query, @Min(1) @Max(20) Integer topK) {}
}
```

#### LangChain4j Offline Test (`LangChain4jSemanticSearchServiceTest.java`)

```java
package com.agentic.day09.lc4j;

import com.agentic.day09.lc4j.service.LangChain4jSemanticSearchService;
import com.agentic.day09.lc4j.vector.SemanticSearchIndex;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LangChain4jSemanticSearchServiceTest {

    @Test
    void appliesAsymmetricPrefixesAndRanksSemanticMatchFirst() {
        EmbeddingModel stub = new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
                List<Embedding> list = segments.stream().map(seg -> {
                    String t = seg.text();
                    assertThat(t).startsWith("search_document: ");
                    return t.contains("defective")
                            ? Embedding.from(new float[]{0.95f, 0.05f, 0.0f})
                            : Embedding.from(new float[]{0.0f, 0.1f, 0.99f});
                }).toList();
                return Response.from(list);
            }

            @Override
            public Response<Embedding> embed(String text) {
                assertThat(text).startsWith("search_query: ");
                return Response.from(Embedding.from(new float[]{1.0f, 0.0f, 0.0f}));
            }
        };

        LangChain4jSemanticSearchService service = new LangChain4jSemanticSearchService(
                stub, "nomic-embed-text", "v1.5", 3, "search_document: ", "search_query: ");

        service.indexDocuments("tenant-acme", List.of(
                new LangChain4jSemanticSearchService.DocInput("ret-1", "Returns for defective hardware take 14 days."),
                new LangChain4jSemanticSearchService.DocInput("vpn-1", "How to reset corporate VPN MFA tokens.")
        ));

        List<SemanticSearchIndex.RankedHit> hits = service.search("tenant-acme", "broken laptop return", 2);
        assertThat(hits.get(0).id()).isEqualTo("ret-1");
        assertThat(hits.get(0).score()).isGreaterThan(hits.get(1).score());
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

### Step 1 — Pull `nomic-embed-text` & Verify `/api/embed`

```powershell
ollama pull nomic-embed-text

# Quick raw check directly against Ollama:
curl.exe -X POST http://localhost:11434/api/embed `
  -H "Content-Type: application/json" `
  -d "{\"model\":\"nomic-embed-text\",\"input\":[\"search_query: broken laptop return\"]}"
```

Expected: JSON containing `"embeddings":[[... 768 floats ...]]`.

### Step 2 — Run Offline Unit Tests

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-09"
mvn test
```

### Step 3 — Index & Query Both Spring AI (`:8081`) and LangChain4j (`:8082`)

```powershell
# Index sample docs into Spring AI (:8081)
curl.exe -X POST http://localhost:8081/api/spring-ai/embeddings/index `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -d "{\"documents\":[{\"id\":\"p-return\",\"text\":\"Defective hardware returns must be opened within 14 calendar days.\"},{\"id\":\"p-ship\",\"text\":\"Express freight delivers in 2 business days.\"},{\"id\":\"p-vpn\",\"text\":\"Reset corporate VPN tokens through IT Helpdesk.\"}]}"

# Paraphrase query with ZERO keyword overlap!
curl.exe -X POST http://localhost:8081/api/spring-ai/embeddings/search `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -d "{\"query\":\"How do I send back a broken laptop?\",\"metric\":\"COSINE\",\"topK\":2}"
```

Expected: `p-return` ranks #1 with noticeably higher cosine score than `p-ship` or `p-vpn`.

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `model 'nomic-embed-text' not found` | Embedding model not pulled | Run `ollama pull nomic-embed-text` |
| `Vector dimension mismatch: 768 vs 1024` | Config says `768` but `OLLAMA_EMBED_MODEL=mxbai-embed-large` | Match `app.embedding.dimensions` and re-index |
| `IllegalArgumentException: Comparison method violates its general contract` | Unchecked `NaN` in custom sort | Always use `VectorMath` zero-vector + `Float.isFinite` guards |
| Low recall on `nomic-embed-text` | Forgot `search_document:` / `search_query:` prefixes | Ensure both index and query go through `EmbeddingFingerprint` prefixes |

---

## 7. Interview Questions & Model Answers (10 Questions)

**Q1. Why do dense embeddings match paraphrases that SQL `LIKE` and BM25 miss?**  
Dense embeddings project text into a continuous geometric space trained on semantic co-occurrence, so `"broken laptop"` and `"defective hardware"` map to nearby vectors despite sharing zero tokens.

**Q2. When are cosine similarity, dot product, and L2 distance mathematically equivalent for ranking?**  
When **all vectors are L2-normalized** ($\|\mathbf{v}\|_2 = 1$). Then $\cos(\mathbf{a},\mathbf{b}) = \mathbf{a}\cdot\mathbf{b}$ and $\|\mathbf{a}-\mathbf{b}\|_2^2 = 2 - 2(\mathbf{a}\cdot\mathbf{b})$.

**Q3. Why should you accumulate dot products and norms in `double` instead of `float` in Java?**  
`float` has only ~7 decimal digits of precision; summing 768–3,072 products increases cancellation/rounding error. Using `double` accumulators eliminates drift with negligible CPU cost.

**Q4. What happens if you divide by zero in cosine similarity and sort the results in Java?**  
`0.0 / 0.0` yields `NaN`. Java's TimSort breaks transitivity on `NaN` comparisons and can throw `IllegalArgumentException` or corrupt ranking order. Guard with an epsilon threshold and return `0.0`.

**Q5. Why does `nomic-embed-text` use `search_document:` and `search_query:` prefixes?**  
It is trained as an asymmetric bi-encoder so short interrogative queries align more tightly with longer declarative passages. Omitting or swapping prefixes degrades retrieval recall.

**Q6. What is embedding version drift and why is it harder to spot than a schema bug?**  
Two models (or revisions) can emit the exact same dimension (`768`), so database inserts and `<=>` queries succeed with zero exceptions while silently returning random similarity scores. Fix: tag every index with `(modelName, modelVersion, dimensions, prefixes)` and fail fast on mismatch.

**Q7. How much raw storage do 1 million `768`-dim `float32` vectors consume?**  
$1{,}000{,}000 \times 768 \times 4\text{ bytes} \approx 3.07\text{ GB}$ raw (plus ~1.5–2× overhead once HNSW graph edges and Postgres row headers are added).

**Q8. How do you migrate a production RAG index from `nomic-embed-text` to a newer embedding model with zero downtime?**  
Dual-index (blue/green): create a new table/namespace tagged with the new `EmbeddingFingerprint`, backfill all chunks offline, validate Recall@K on a golden eval set, flip read traffic atomically, and keep the old table briefly for rollback.

**Q9. What class replaces deprecated `OllamaOptions` for embeddings in Spring AI 1.1.8?**  
`org.springframework.ai.ollama.api.OllamaEmbeddingOptions`.

**Q10. Name three enterprise queries where dense embeddings perform poorly compared to deterministic code.**  
Exact order/SKU lookups (`ORD-1002`), numeric range filters (`amount > 5000.00`), and multi-tenant authorization checks (`tenant_id = ?`).

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(25 min)*: Batch Chunking to Cap Peak HTTP Payload
Update `SpringAiSemanticSearchService.indexDocuments` to slice incoming lists into batches of `32` texts per `embeddingModel.call(...)` request (protecting Ollama CPU memory on bulk loads of 500+ policy chunks). Add a unit test verifying 70 docs trigger exactly `3` calls (`32, 32, 6`).

### Assignment 2 — Core *(45 min)*: Cosine Similarity Benchmark & Quantized Int8 Exploration
Write a pure-Java test comparing cosine similarity ranking vs normalized dot product vs L2 distance across 10,000 random `768`-dim vectors. Measure elapsed milliseconds (`System.nanoTime()`) and confirm top-10 IDs match 100% identically across all three metrics.

### Assignment 3 — Architect Stretch *(60 min)*: Golden Recall@3 Evaluation Harness
Create a small JSON/record dataset of 12 enterprise policy snippets and 10 paraphrased questions (with expected `docId`). Run it against live Ollama using `nomic-embed-text` **with** vs **without** task prefixes and record Recall@1 / Recall@3 plus mean query latency.

### Self-Check Rubric
- [ ] I pulled `nomic-embed-text` and verified `/api/embed` returns 768 floats.
- [ ] I ran `mvn test` in `code/day-09/` and all offline tests pass.
- [ ] I can prove mathematically why `cos == dot` on unit vectors.
- [ ] I can explain how `EmbeddingFingerprint` prevents silent vector drift.

---

## 9. Day 9 Cheat Sheet & What's Next

```text
Ollama Embed:      POST /api/embed with nomic-embed-text (768-dim, batch array, 3 KB/vector raw)
Task Prefixes:     Index -> "search_document: ", Query -> "search_query: "
Metrics (unit):    cos(a,b) == dot(a,b); ||a-b||^2 == 2 - 2*dot(a,b)
Java Safety:       double accumulator + Finite check + Epsilon zero-vector guard + Dim check
Version Drift:     Persist (modelName, modelVersion, dims, prefixes) — NEVER mix spaces!
```

**Coming up on Day 10:** *Document Ingestion & Chunking Strategies — Apache Tika (`TikaDocumentReader` & `ApacheTikaDocumentParser`), SHA-256 deduplication, fixed vs recursive vs markdown-heading chunking, overlap tradeoffs, metadata ACL enrichment, and `TokenCountBatchingStrategy`.*
