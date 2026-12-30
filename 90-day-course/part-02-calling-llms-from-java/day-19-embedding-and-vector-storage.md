# Day 19 — Embedding and Vector Storage (Ollama + H2 & pgvector)

| Field | Value |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 19 of 90 |
| **Duration** | 60–90 min |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama /api/embed \| H2 & PostgreSQL pgvector 0.1.6` |
| **Deliverable** | `EmbeddingService` (Ollama `/api/embed` adapter with model & version tracking) + `VectorStore` port with **both** zero-Docker H2 cosine implementation AND production PostgreSQL `pgvector` implementation + safe re-indexing |
| **Navigation** | [Prev: Day 18 — Document Parsing and Chunking](./day-18-document-parsing-and-chunking.md) \| [Index](../README.md) \| [Next: Day 20 — Retrieval and Grounded Answers](./day-20-retrieval-and-grounded-answers.md) |

---

## 1. Concept (Simple English + Hinglish)

Keyword search (`LIKE '%refund%'`) fails when a user asks *"Can I send back a torn sack?"* and the policy says *"Damaged bags are eligible for return within 7 days."* Zero shared words — yet the **meaning** is identical!

**Embeddings** convert text into a list of floating-point numbers (a **vector**), such as `768` numbers for `nomic-embed-text`. Sentences with similar meaning land close together in vector space. A **Vector Store** saves those vectors alongside metadata (`tenantId`, `category`, `documentId`, `pageNumber`, `embeddingModel`, `embeddingVersion`) and finds the nearest vectors quickly.

**Hinglish mein samjho:** Socho embedding ek GPS coordinate hai *meaning* ke map par! *"Torn rice sack return"* aur *"Damaged bag refund"* ke coordinates paas-paas honge. **Ek golden rule yaad rakhna:** chat model (`qwen3:4b`) se answer generate karo, aur **dedicated embedding model** (`nomic-embed-text`, 768 dims — laptop RAM-friendly!) se vectors banao. Aur **kabhi bhi** do alag embedding models ke vectors ko ek hi search mein mix mat karna — jaise Delhi ke latitude ko Mumbai ke grid se compare karna bilkul galat hota hai!

### Dual VectorStore Strategy (Laptop First, Prod Ready)
- **Laptop (`!postgres` profile, default):** `H2CosineVectorStore` persists embeddings inside H2 SQL as JSON and computes exact cosine similarity in pure Java 17. **Runs immediately with zero Docker!**
- **Production (`postgres` profile):** `PgVectorStore` uses PostgreSQL + `pgvector` (`com.pgvector:pgvector:0.1.6`) with `<=>` cosine distance and an HNSW index for fast approximate nearest-neighbor search!

### When NOT to Use Vector Search
- Exact lookups by SKU, invoice number, phone number, or GSTIN (use SQL B-tree indexes — vector search blurs exact IDs!).

---

## 2. Internals (Under the Hood)

### 2.1 Ollama `/api/embed` vs. Legacy `/api/embeddings`
- **`POST /api/embed` (recommended, modern):** Accepts `"input": ["text 1", "text 2"]` (supports **batching**!), returns `"embeddings": [[...], [...]]` **L2-normalized** (unit length).
- **`POST /api/embeddings` (legacy):** Accepts only a single `"prompt"` string and returns `"embedding": [...]`. Always prefer `/api/embed` for new Java code!
- **Recommended laptop model:** `nomic-embed-text` (`768` native dimensions; supports Matryoshka truncation down to 512/256 if needed). You can also use `qwen3-embedding:4b` (`2560` native dims) on stronger machines — just keep `agentic.embedding.model`, `dimensions`, and your SQL `vector(N)` column **strictly aligned**!

### 2.2 Similarity Metrics
- **Cosine similarity** (`dot(a,b) / (||a|| * ||b||)`): Range `[-1, 1]`, ignores vector magnitude differences, standard for text embeddings. In `pgvector`, `embedding <=> query` returns **cosine distance** (`1 - cosine_similarity`), so `similarity = 1.0 - (embedding <=> query)`.
- **Euclidean (L2)** (`<->`): Straight-line distance; identical ranking to cosine *only* when vectors are unit-normalized.
- **Dot product** (`<#>`, negative inner product in pgvector): Fastest when all vectors are already L2-normalized.

### 2.3 Model Consistency & Re-Embedding / Versioning
Every stored vector carries:
- `embeddingModel` (e.g., `"nomic-embed-text"`)
- `embeddingVersion` (e.g., `"v1"`)

If you later upgrade to a better model or change chunking strategy (`"v2"`):
1. **Never overwrite `"v1"` vectors in place while live queries use `"v1"`!**
2. Run `ReindexingService` to embed all chunks under `"v2"` alongside `"v1"` (or into a shadow table).
3. Flip config `embedding.version: v2` only after all documents are re-embedded and eval passes (Day 29).
4. Delete stale `"v1"` rows once traffic is stable.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Chunks["DocumentChunks (Day 18)"] --> EmbedSvc["EmbeddingService (OllamaEmbeddingService)"]
    EmbedSvc --> Ollama["Ollama POST /api/embed (Batched, L2-Normalized)"]
    Ollama --> Vecs["EmbeddingVector (float[], model, version, dims)"]
    Vecs --> Port["VectorStore Interface (Port)"]
    Port -- "Default profile (!postgres)" --> H2["H2CosineVectorStore (Pure Java Cosine, Zero Docker)"]
    Port -- "Profile: postgres" --> PG["PgVectorStore (com.pgvector:pgvector:0.1.6, HNSW <=> )"]
    Query["VectorSearchQuery (tenantId, category, minScore, model, version)"] --> Port
    Port --> Results["List of ScoredChunk (Filtered + Ranked)"]
```

### Package Tree Diff (Additions on Day 19)

```text
src/main/java/com/example/agentic
├── application/
│   └── rag/
│       ├── ReindexingService.java                 # NEW
│       └── port/
│           ├── EmbeddingService.java              # NEW
│           └── VectorStore.java                   # NEW
├── config/
│   └── OllamaEmbeddingProperties.java             # NEW
├── domain/
│   └── rag/
│       ├── EmbeddingVector.java                   # NEW
│       ├── ScoredChunk.java                       # NEW
│       ├── VectorRecord.java                      # NEW
│       └── VectorSearchQuery.java                 # NEW
└── infrastructure/
    ├── embedding/
    │   └── OllamaEmbeddingService.java            # NEW
    └── vector/
        ├── H2CosineVectorStore.java               # NEW (@Profile("!postgres"))
        ├── PgVectorStore.java                     # NEW (@Profile("postgres"))
        ├── VectorEmbeddingEntity.java             # NEW
        ├── VectorEmbeddingJpaRepository.java      # NEW
        └── VectorMath.java                        # NEW
src/main/resources/db/
└── schema-pgvector.sql                            # NEW (Reference DDL for PostgreSQL)
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

```xml
<dependencies>
    <!-- pgvector Java driver (used when postgres profile is active) -->
    <dependency>
        <groupId>com.pgvector</groupId>
        <artifactId>pgvector</artifactId>
        <version>0.1.6</version>
    </dependency>

    <!-- PostgreSQL JDBC driver (version managed by Spring Boot 3.5.16) -->
    <dependency>
        <groupId>org.postgresql</groupId>
        <artifactId>postgresql</artifactId>
        <scope>runtime</scope>
    </dependency>
</dependencies>
```

### `src/main/resources/application.yml`

```yaml
agentic:
  embedding:
    base-url: http://localhost:11434
    model: nomic-embed-text
    version: v1
    dimensions: 768
    batch-size: 16
    connect-timeout-ms: 3000
    read-timeout-ms: 30000
```

### `src/main/resources/application-postgres.yml` (Activate with `--spring.profiles.active=postgres`)

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/agentic
    username: agentic
    password: ${DB_PASSWORD}
    driver-class-name: org.postgresql.Driver
  jpa:
    hibernate:
      ddl-auto: validate
```

### `src/main/resources/db/schema-pgvector.sql`

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS chunk_embeddings (
    chunk_id           VARCHAR(80)  NOT NULL,
    embedding_model    VARCHAR(100) NOT NULL,
    embedding_version  VARCHAR(32)  NOT NULL,
    document_id        VARCHAR(64)  NOT NULL,
    tenant_id          VARCHAR(64)  NOT NULL,
    category           VARCHAR(64)  NOT NULL,
    page_number        INT          NOT NULL,
    heading            VARCHAR(200) NOT NULL,
    content            TEXT         NOT NULL,
    embedding          vector(768)  NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (chunk_id, embedding_model, embedding_version)
);

CREATE INDEX IF NOT EXISTS idx_chunk_emb_tenant_model_ver
    ON chunk_embeddings (tenant_id, embedding_model, embedding_version, category);

CREATE INDEX IF NOT EXISTS idx_chunk_emb_doc_tenant
    ON chunk_embeddings (tenant_id, document_id);

-- HNSW cosine index for fast approximate nearest neighbor search
CREATE INDEX IF NOT EXISTS idx_chunk_emb_hnsw_cosine
    ON chunk_embeddings USING hnsw (embedding vector_cosine_ops);
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Domain Records (`domain/rag/`)

**`EmbeddingVector.java`**
```java
package com.example.agentic.domain.rag;

public record EmbeddingVector(float[] values, String model, String version, int dimensions) {
    public EmbeddingVector {
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("Embedding values cannot be empty");
        }
        if (values.length != dimensions) {
            throw new IllegalArgumentException(
                    "Vector dimension mismatch: expected " + dimensions + " but got " + values.length
            );
        }
    }
}
```

**`VectorRecord.java`**
```java
package com.example.agentic.domain.rag;

public record VectorRecord(
        String chunkId,
        String documentId,
        String tenantId,
        String category,
        int pageNumber,
        String heading,
        String content,
        float[] embedding,
        String embeddingModel,
        String embeddingVersion
) {
}
```

**`VectorSearchQuery.java`**
```java
package com.example.agentic.domain.rag;

public record VectorSearchQuery(
        String tenantId,
        float[] queryEmbedding,
        int topK,
        double minScore,
        String categoryFilter,
        String requiredModel,
        String requiredVersion
) {
    public VectorSearchQuery {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required for vector search");
        }
        if (queryEmbedding == null || queryEmbedding.length == 0) {
            throw new IllegalArgumentException("queryEmbedding cannot be empty");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be > 0");
        }
        if (requiredModel == null || requiredModel.isBlank()
                || requiredVersion == null || requiredVersion.isBlank()) {
            throw new IllegalArgumentException("requiredModel and requiredVersion must be set");
        }
    }
}
```

**`ScoredChunk.java`**
```java
package com.example.agentic.domain.rag;

public record ScoredChunk(
        String chunkId,
        String documentId,
        int pageNumber,
        String heading,
        String category,
        String content,
        double score,
        String embeddingModel,
        String embeddingVersion
) {
}
```

### 5.2 Port Interfaces (`application/rag/port/`)

**`EmbeddingService.java`**
```java
package com.example.agentic.application.rag.port;

import com.example.agentic.domain.rag.EmbeddingVector;

import java.util.List;

public interface EmbeddingService {
    EmbeddingVector embed(String text);
    List<EmbeddingVector> embedBatch(List<String> texts);
    String model();
    String version();
    int dimensions();
}
```

**`VectorStore.java`**
```java
package com.example.agentic.application.rag.port;

import com.example.agentic.domain.rag.ScoredChunk;
import com.example.agentic.domain.rag.VectorRecord;
import com.example.agentic.domain.rag.VectorSearchQuery;

import java.util.List;

public interface VectorStore {
    void upsertAll(List<VectorRecord> records);
    List<ScoredChunk> search(VectorSearchQuery query);
    int deleteByDocument(String tenantId, String documentId);
}
```

### 5.3 Ollama Embedding Properties & Adapter

**`OllamaEmbeddingProperties.java`**
```java
package com.example.agentic.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentic.embedding")
public class OllamaEmbeddingProperties {

    private String baseUrl = "http://localhost:11434";
    private String model = "nomic-embed-text";
    private String version = "v1";
    private int dimensions = 768;
    private int batchSize = 16;
    private int connectTimeoutMs = 3000;
    private int readTimeoutMs = 30000;

    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public int getDimensions() { return dimensions; }
    public void setDimensions(int dimensions) { this.dimensions = dimensions; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
    public int getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }
}
```

**`OllamaEmbeddingService.java`**
```java
package com.example.agentic.infrastructure.embedding;

import com.example.agentic.application.rag.port.EmbeddingService;
import com.example.agentic.config.OllamaEmbeddingProperties;
import com.example.agentic.domain.rag.EmbeddingVector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

@Service
public class OllamaEmbeddingService implements EmbeddingService {

    public record OllamaEmbedRequest(String model, List<String> input, boolean truncate) {}
    public record OllamaEmbedResponse(String model, List<float[]> embeddings) {}

    private final RestClient restClient;
    private final OllamaEmbeddingProperties properties;

    @Autowired
    public OllamaEmbeddingService(OllamaEmbeddingProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.getConnectTimeoutMs());
        factory.setReadTimeout(properties.getReadTimeoutMs());
        this.restClient = RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(factory)
                .build();
        this.properties = properties;
    }

    // Constructor for unit testing with MockRestServiceServer
    public OllamaEmbeddingService(RestClient restClient, OllamaEmbeddingProperties properties) {
        this.restClient = restClient;
        this.properties = properties;
    }

    @Override
    public EmbeddingVector embed(String text) {
        List<EmbeddingVector> vectors = embedBatch(List.of(text));
        return vectors.get(0);
    }

    @Override
    public List<EmbeddingVector> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        int batchSize = Math.max(1, properties.getBatchSize());
        List<EmbeddingVector> allResults = new ArrayList<>(texts.size());

        for (int start = 0; start < texts.size(); start += batchSize) {
            int end = Math.min(start + batchSize, texts.size());
            List<String> slice = texts.subList(start, end);
            allResults.addAll(callOllamaEmbed(slice));
        }
        return allResults;
    }

    private List<EmbeddingVector> callOllamaEmbed(List<String> batch) {
        for (String text : batch) {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("Cannot embed blank text");
            }
        }
        OllamaEmbedRequest payload = new OllamaEmbedRequest(properties.getModel(), batch, true);
        OllamaEmbedResponse response = restClient.post()
                .uri("/api/embed")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(OllamaEmbedResponse.class);

        if (response == null || response.embeddings() == null) {
            throw new IllegalStateException("Ollama /api/embed returned empty response");
        }
        if (response.embeddings().size() != batch.size()) {
            throw new IllegalStateException(
                    "Ollama returned " + response.embeddings().size() + " vectors for " + batch.size() + " inputs"
            );
        }

        List<EmbeddingVector> vectors = new ArrayList<>(batch.size());
        for (float[] raw : response.embeddings()) {
            vectors.add(new EmbeddingVector(
                    raw, properties.getModel(), properties.getVersion(), properties.getDimensions()
            ));
        }
        return vectors;
    }

    @Override
    public String model() { return properties.getModel(); }

    @Override
    public String version() { return properties.getVersion(); }

    @Override
    public int dimensions() { return properties.getDimensions(); }
}
```

### 5.4 Vector Math & Dual Implementations (`infrastructure/vector/`)

**`VectorMath.java`**
```java
package com.example.agentic.infrastructure.vector;

public final class VectorMath {

    private VectorMath() {
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            throw new IllegalArgumentException("Vectors cannot be null or empty");
        }
        if (a.length != b.length) {
            throw new IllegalArgumentException(
                    "Cannot compute cosine similarity for mismatched dimensions: " + a.length + " vs " + b.length
            );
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
}
```

**`VectorEmbeddingEntity.java`** (H2 persistence — zero Docker!)
```java
package com.example.agentic.infrastructure.vector;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(
        name = "chunk_embeddings_h2",
        indexes = {
                @Index(name = "idx_h2_emb_scope", columnList = "tenantId,embeddingModel,embeddingVersion,category"),
                @Index(name = "idx_h2_emb_doc", columnList = "tenantId,documentId")
        }
)
public class VectorEmbeddingEntity {

    @Id
    @Column(length = 220)
    private String compositeId;

    @Column(nullable = false, length = 80)
    private String chunkId;

    @Column(nullable = false, length = 64)
    private String documentId;

    @Column(nullable = false, length = 64)
    private String tenantId;

    @Column(nullable = false, length = 64)
    private String category;

    @Column(nullable = false)
    private int pageNumber;

    @Column(nullable = false, length = 200)
    private String heading;

    @Column(nullable = false, columnDefinition = "CLOB")
    private String content;

    @Column(nullable = false, columnDefinition = "CLOB")
    private String embeddingJson;

    @Column(nullable = false, length = 100)
    private String embeddingModel;

    @Column(nullable = false, length = 32)
    private String embeddingVersion;

    @Column(nullable = false)
    private Instant createdAt;

    protected VectorEmbeddingEntity() {
    }

    public VectorEmbeddingEntity(String compositeId, String chunkId, String documentId,
                                 String tenantId, String category, int pageNumber,
                                 String heading, String content, String embeddingJson,
                                 String embeddingModel, String embeddingVersion, Instant createdAt) {
        this.compositeId = compositeId;
        this.chunkId = chunkId;
        this.documentId = documentId;
        this.tenantId = tenantId;
        this.category = category;
        this.pageNumber = pageNumber;
        this.heading = heading;
        this.content = content;
        this.embeddingJson = embeddingJson;
        this.embeddingModel = embeddingModel;
        this.embeddingVersion = embeddingVersion;
        this.createdAt = createdAt;
    }

    public static String buildKey(String chunkId, String model, String version) {
        return chunkId + "|" + model + "|" + version;
    }

    public String getChunkId() { return chunkId; }
    public String getDocumentId() { return documentId; }
    public String getTenantId() { return tenantId; }
    public String getCategory() { return category; }
    public int getPageNumber() { return pageNumber; }
    public String getHeading() { return heading; }
    public String getContent() { return content; }
    public String getEmbeddingJson() { return embeddingJson; }
    public String getEmbeddingModel() { return embeddingModel; }
    public String getEmbeddingVersion() { return embeddingVersion; }
}
```

**`VectorEmbeddingJpaRepository.java`**
```java
package com.example.agentic.infrastructure.vector;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface VectorEmbeddingJpaRepository extends JpaRepository<VectorEmbeddingEntity, String> {

    List<VectorEmbeddingEntity> findByTenantIdAndEmbeddingModelAndEmbeddingVersion(
            String tenantId, String embeddingModel, String embeddingVersion);

    List<VectorEmbeddingEntity> findByTenantIdAndEmbeddingModelAndEmbeddingVersionAndCategory(
            String tenantId, String embeddingModel, String embeddingVersion, String category);

    int deleteByTenantIdAndDocumentId(String tenantId, String documentId);
}
```

**`H2CosineVectorStore.java`** (Default laptop profile — zero Docker!)
```java
package com.example.agentic.infrastructure.vector;

import com.example.agentic.application.rag.port.VectorStore;
import com.example.agentic.domain.rag.ScoredChunk;
import com.example.agentic.domain.rag.VectorRecord;
import com.example.agentic.domain.rag.VectorSearchQuery;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Component
@Profile("!postgres")
public class H2CosineVectorStore implements VectorStore {

    private final VectorEmbeddingJpaRepository repository;
    private final ObjectMapper objectMapper;

    public H2CosineVectorStore(VectorEmbeddingJpaRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public void upsertAll(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        List<VectorEmbeddingEntity> entities = new ArrayList<>(records.size());
        for (VectorRecord rec : records) {
            String key = VectorEmbeddingEntity.buildKey(rec.chunkId(), rec.embeddingModel(), rec.embeddingVersion());
            String category = rec.category() == null ? "GENERAL" : rec.category().trim().toUpperCase(Locale.ROOT);
            entities.add(new VectorEmbeddingEntity(
                    key,
                    rec.chunkId(),
                    rec.documentId(),
                    rec.tenantId(),
                    category,
                    rec.pageNumber(),
                    rec.heading(),
                    rec.content(),
                    serializeVector(rec.embedding()),
                    rec.embeddingModel(),
                    rec.embeddingVersion(),
                    now
            ));
        }
        repository.saveAll(entities);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ScoredChunk> search(VectorSearchQuery query) {
        List<VectorEmbeddingEntity> candidates;
        if (query.categoryFilter() != null && !query.categoryFilter().isBlank()) {
            String cat = query.categoryFilter().trim().toUpperCase(Locale.ROOT);
            candidates = repository.findByTenantIdAndEmbeddingModelAndEmbeddingVersionAndCategory(
                    query.tenantId(), query.requiredModel(), query.requiredVersion(), cat
            );
        } else {
            candidates = repository.findByTenantIdAndEmbeddingModelAndEmbeddingVersion(
                    query.tenantId(), query.requiredModel(), query.requiredVersion()
            );
        }

        List<ScoredChunk> scored = new ArrayList<>();
        for (VectorEmbeddingEntity entity : candidates) {
            float[] candidateVector = deserializeVector(entity.getEmbeddingJson());
            double similarity = VectorMath.cosineSimilarity(query.queryEmbedding(), candidateVector);
            if (similarity >= query.minScore()) {
                scored.add(new ScoredChunk(
                        entity.getChunkId(),
                        entity.getDocumentId(),
                        entity.getPageNumber(),
                        entity.getHeading(),
                        entity.getCategory(),
                        entity.getContent(),
                        similarity,
                        entity.getEmbeddingModel(),
                        entity.getEmbeddingVersion()
                ));
            }
        }

        scored.sort(Comparator.comparingDouble(ScoredChunk::score).reversed());
        return scored.size() <= query.topK() ? scored : scored.subList(0, query.topK());
    }

    @Override
    @Transactional
    public int deleteByDocument(String tenantId, String documentId) {
        return repository.deleteByTenantIdAndDocumentId(tenantId, documentId);
    }

    private String serializeVector(float[] vector) {
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize embedding vector", ex);
        }
    }

    private float[] deserializeVector(String json) {
        try {
            return objectMapper.readValue(json, float[].class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize embedding vector", ex);
        }
    }
}
```

**`PgVectorStore.java`** (Production PostgreSQL + `com.pgvector:pgvector:0.1.6`)
```java
package com.example.agentic.infrastructure.vector;

import com.example.agentic.application.rag.port.VectorStore;
import com.example.agentic.domain.rag.ScoredChunk;
import com.example.agentic.domain.rag.VectorRecord;
import com.example.agentic.domain.rag.VectorSearchQuery;
import com.pgvector.PGvector;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

@Component
@Profile("postgres")
public class PgVectorStore implements VectorStore {

    private static final String UPSERT_SQL = """
            INSERT INTO chunk_embeddings (
                chunk_id, embedding_model, embedding_version,
                document_id, tenant_id, category,
                page_number, heading, content, embedding
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (chunk_id, embedding_model, embedding_version) DO UPDATE SET
                category = EXCLUDED.category,
                page_number = EXCLUDED.page_number,
                heading = EXCLUDED.heading,
                content = EXCLUDED.content,
                embedding = EXCLUDED.embedding
            """;

    private static final String SEARCH_SQL = """
            SELECT chunk_id, document_id, page_number, heading, category, content,
                   embedding_model, embedding_version,
                   (1 - (embedding <=> ?)) AS cosine_similarity
            FROM chunk_embeddings
            WHERE tenant_id = ?
              AND embedding_model = ?
              AND embedding_version = ?
              AND (? IS NULL OR category = ?)
              AND (1 - (embedding <=> ?)) >= ?
            ORDER BY embedding <=> ? ASC
            LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;

    public PgVectorStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void upsertAll(List<VectorRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        jdbcTemplate.execute((java.sql.Connection conn) -> {
            PGvector.addVectorType(conn);
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_SQL)) {
                for (VectorRecord rec : records) {
                    String cat = rec.category() == null ? "GENERAL" : rec.category().trim().toUpperCase(Locale.ROOT);
                    ps.setString(1, rec.chunkId());
                    ps.setString(2, rec.embeddingModel());
                    ps.setString(3, rec.embeddingVersion());
                    ps.setString(4, rec.documentId());
                    ps.setString(5, rec.tenantId());
                    ps.setString(6, cat);
                    ps.setInt(7, rec.pageNumber());
                    ps.setString(8, rec.heading());
                    ps.setString(9, rec.content());
                    ps.setObject(10, new PGvector(rec.embedding()));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    @Override
    public List<ScoredChunk> search(VectorSearchQuery query) {
        String normalizedCategory = (query.categoryFilter() == null || query.categoryFilter().isBlank())
                ? null
                : query.categoryFilter().trim().toUpperCase(Locale.ROOT);
        PGvector qVec = new PGvector(query.queryEmbedding());

        return jdbcTemplate.query(SEARCH_SQL, ps -> {
            ensureVectorType(ps);
            ps.setObject(1, qVec);
            ps.setString(2, query.tenantId());
            ps.setString(3, query.requiredModel());
            ps.setString(4, query.requiredVersion());
            ps.setString(5, normalizedCategory);
            ps.setString(6, normalizedCategory);
            ps.setObject(7, qVec);
            ps.setDouble(8, query.minScore());
            ps.setObject(9, qVec);
            ps.setInt(10, query.topK());
        }, (rs, rowNum) -> new ScoredChunk(
                rs.getString("chunk_id"),
                rs.getString("document_id"),
                rs.getInt("page_number"),
                rs.getString("heading"),
                rs.getString("category"),
                rs.getString("content"),
                rs.getDouble("cosine_similarity"),
                rs.getString("embedding_model"),
                rs.getString("embedding_version")
        ));
    }

    @Override
    public int deleteByDocument(String tenantId, String documentId) {
        return jdbcTemplate.update(
                "DELETE FROM chunk_embeddings WHERE tenant_id = ? AND document_id = ?",
                tenantId, documentId
        );
    }

    private void ensureVectorType(PreparedStatement ps) throws SQLException {
        PGvector.addVectorType(ps.getConnection());
    }
}
```

### 5.5 Re-Indexing Service (`application/rag/ReindexingService.java`)

```java
package com.example.agentic.application.rag;

import com.example.agentic.application.rag.port.EmbeddingService;
import com.example.agentic.application.rag.port.VectorStore;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.EmbeddingVector;
import com.example.agentic.domain.rag.VectorRecord;
import com.example.agentic.infrastructure.persistence.DocumentChunkRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class ReindexingService {

    private final DocumentChunkRepository chunkRepository;
    private final EmbeddingService embeddingService;
    private final VectorStore vectorStore;

    public ReindexingService(DocumentChunkRepository chunkRepository,
                             EmbeddingService embeddingService,
                             VectorStore vectorStore) {
        this.chunkRepository = chunkRepository;
        this.embeddingService = embeddingService;
        this.vectorStore = vectorStore;
    }

    public int indexDocumentChunks(String tenantId, String documentId) {
        List<DocumentChunk> chunks = chunkRepository.findByDocumentIdAndTenantIdOrderByChunkIndexAsc(documentId, tenantId);
        return indexChunks(chunks);
    }

    public int reindexTenant(String tenantId) {
        List<DocumentChunk> chunks = chunkRepository.findByTenantId(tenantId);
        return indexChunks(chunks);
    }

    private int indexChunks(List<DocumentChunk> chunks) {
        if (chunks.isEmpty()) {
            return 0;
        }
        List<String> texts = chunks.stream().map(DocumentChunk::getContent).toList();
        List<EmbeddingVector> vectors = embeddingService.embedBatch(texts);
        List<VectorRecord> records = new ArrayList<>(chunks.size());

        for (int i = 0; i < chunks.size(); i++) {
            DocumentChunk c = chunks.get(i);
            EmbeddingVector v = vectors.get(i);
            records.add(new VectorRecord(
                    c.getId(), c.getDocumentId(), c.getTenantId(), c.getCategory(),
                    c.getPageNumber(), c.getHeading(), c.getContent(),
                    v.values(), v.model(), v.version()
            ));
        }
        vectorStore.upsertAll(records);
        return records.size();
    }
}
```

---

## 6. Windows Commands (`cmd.exe` & PowerShell)

### Pull & Verify `nomic-embed-text` in Ollama (Local Laptop)
```bat
ollama pull nomic-embed-text
curl.exe -X POST http://localhost:11434/api/embed -H "Content-Type: application/json" -d "{\"model\":\"nomic-embed-text\",\"input\":[\"Damaged rice bags can be returned within 7 days.\"]}"
```

### Run Unit & Integration Tests (No Ollama / No Docker Required!)
```powershell
mvn test -Dtest=EmbeddingAndVectorStoreTest
```

### Run PostgreSQL + pgvector Only When Ready (Optional Docker Command)
```powershell
docker run --name pgvector-dev -e POSTGRES_DB=agentic -e POSTGRES_USER=agentic -e POSTGRES_PASSWORD=devpass -p 5432:5432 -d pgvector/pgvector:pg16
```

---

## 7. Expected Output

Sample response from Ollama `/api/embed` (showing abbreviated 4-number example for readability; real `nomic-embed-text` returns `768` floats):
```json
{
  "model": "nomic-embed-text",
  "embeddings": [
    [0.0412, -0.0287, 0.0954, -0.0119]
  ]
}
```

`H2CosineVectorStore.search(...)` output order:
```text
1. chunkId=DOC-1-c0000 score=0.989 model=nomic-embed-text version=v1 category=REFUND
2. chunkId=DOC-1-c0001 score=0.612 model=nomic-embed-text version=v1 category=REFUND
```

---

## 8. Tests (`EmbeddingAndVectorStoreTest.java`)

```java
package com.example.agentic.infrastructure.vector;

import com.example.agentic.config.OllamaEmbeddingProperties;
import com.example.agentic.domain.rag.EmbeddingVector;
import com.example.agentic.domain.rag.ScoredChunk;
import com.example.agentic.domain.rag.VectorRecord;
import com.example.agentic.domain.rag.VectorSearchQuery;
import com.example.agentic.infrastructure.embedding.OllamaEmbeddingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest
class EmbeddingAndVectorStoreTest {

    @Autowired
    private H2CosineVectorStore vectorStore;

    @Autowired
    private VectorEmbeddingJpaRepository jpaRepository;

    @BeforeEach
    void clean() {
        jpaRepository.deleteAll();
    }

    @Test
    void vectorMathComputesExactCosineAndRejectsMismatch() {
        assertThat(VectorMath.cosineSimilarity(new float[]{1f, 0f, 0f}, new float[]{1f, 0f, 0f})).isEqualTo(1.0);
        assertThat(VectorMath.cosineSimilarity(new float[]{1f, 0f, 0f}, new float[]{0f, 1f, 0f})).isEqualTo(0.0);
        assertThat(VectorMath.cosineSimilarity(new float[]{1f, 0f}, new float[]{-1f, 0f})).isEqualTo(-1.0);
        assertThat(VectorMath.cosineSimilarity(new float[]{0f, 0f}, new float[]{1f, 0f})).isEqualTo(0.0);

        assertThatThrownBy(() -> VectorMath.cosineSimilarity(new float[]{1f, 0f}, new float[]{1f, 0f, 0f}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("mismatched dimensions");
    }

    @Test
    void ollamaEmbeddingServiceCallsModernEmbedEndpointAndValidatesDims() {
        OllamaEmbeddingProperties props = new OllamaEmbeddingProperties();
        props.setBaseUrl("http://localhost:11434");
        props.setModel("nomic-embed-text");
        props.setVersion("v1");
        props.setDimensions(3);

        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:11434");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OllamaEmbeddingService service = new OllamaEmbeddingService(builder.build(), props);

        server.expect(requestTo("http://localhost:11434/api/embed"))
                .andRespond(withSuccess(
                        "{\"model\":\"nomic-embed-text\",\"embeddings\":[[1.0,0.0,0.0],[0.0,1.0,0.0]]}",
                        MediaType.APPLICATION_JSON
                ));

        List<EmbeddingVector> vectors = service.embedBatch(List.of("refund policy", "leave policy"));
        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0).dimensions()).isEqualTo(3);
        server.verify();

        server.reset();
        server.expect(requestTo("http://localhost:11434/api/embed"))
                .andRespond(withSuccess(
                        "{\"model\":\"nomic-embed-text\",\"embeddings\":[[1.0,0.0]]}",
                        MediaType.APPLICATION_JSON
                ));

        assertThatThrownBy(() -> service.embed("wrong dim"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dimension mismatch");
    }

    @Test
    void h2VectorStoreIsolatesTenantsFiltersCategoryAndVersion() {
        vectorStore.upsertAll(List.of(
                new VectorRecord("c1", "d1", "tenant-a", "REFUND", 1, "Returns", "7 day refund",
                        new float[]{0.9f, 0.1f, 0.0f}, "nomic-embed-text", "v1"),
                new VectorRecord("c2", "d2", "tenant-a", "LEAVE", 1, "Leave", "18 annual leaves",
                        new float[]{0.95f, 0.05f, 0.0f}, "nomic-embed-text", "v1"),
                new VectorRecord("c3", "d3", "tenant-a", "REFUND", 1, "Old model", "old vector",
                        new float[]{1.0f, 0.0f, 0.0f}, "other-model", "v1"),
                new VectorRecord("c4", "d4", "tenant-b", "REFUND", 1, "Secret", "tenant b only",
                        new float[]{1.0f, 0.0f, 0.0f}, "nomic-embed-text", "v1")
        ));

        List<ScoredChunk> hits = vectorStore.search(new VectorSearchQuery(
                "tenant-a", new float[]{1.0f, 0.0f, 0.0f}, 5, 0.80,
                "REFUND", "nomic-embed-text", "v1"
        ));

        assertThat(hits).extracting(ScoredChunk::chunkId).containsExactly("c1");
        assertThat(vectorStore.deleteByDocument("tenant-a", "d1")).isEqualTo(1);
        assertThat(vectorStore.search(new VectorSearchQuery(
                "tenant-a", new float[]{1.0f, 0.0f, 0.0f}, 5, 0.50,
                "REFUND", "nomic-embed-text", "v1"
        ))).isEmpty();
    }
}
```

---

## 9. Common Errors & Debugging

1. **Error:** `PSQLException: ERROR: type "vector" does not exist` or `operator does not exist: vector <=> unknown`.  
   **Fix:** Run `CREATE EXTENSION IF NOT EXISTS vector;` in PostgreSQL and call `PGvector.addVectorType(conn)` on the JDBC connection before binding `new PGvector(...)`.
2. **Error:** `Cannot bind MockRestServiceServer to RestClient`.  
   **Fix:** Call `MockRestServiceServer.bindTo(builder).build()` **before** calling `builder.build()` to construct `RestClient`.
3. **Error:** Retrieval scores suddenly become garbage after pulling a new embedding model.  
   **Fix:** You mixed incompatible vector spaces! Always store `embedding_model` + `embedding_version`, filter strictly on both during search, and run `ReindexingService` before switching versions.
4. **Error:** H2 console shows slow search at 50,000+ chunks.  
   **Fix:** `H2CosineVectorStore` does a linear scan (`O(N)`) intentionally for laptop learning! Switch to `postgres` profile (`pgvector` HNSW index) once your corpus grows past a few thousand chunks.

---

## 10. Production Considerations & Engineering Rules

| Area | Laptop Prototype (`H2CosineVectorStore`) | Production (`PgVectorStore`) |
| :--- | :--- | :--- |
| **Search Algorithm** | Exact linear cosine scan in Java | HNSW approximate nearest-neighbor index (`vector_cosine_ops`) |
| **Storage Scale** | Hundreds–few thousand chunks | Millions of chunks (or dedicated Qdrant/OpenSearch/Milvus) |
| **Model Migration** | Manual call | Shadow table / dual-version (`v1` -> `v2`) zero-downtime re-indexing |
| **Batching & Backoff** | Basic `RestClient` batches | Resilience4j retry/timeout (Day 13) + async Kafka ingestion (Day 49) |

### Engineering Rules Applied
- **Rule 3:** `tenant_id` is mandatory in `VectorSearchQuery` and pushed straight into SQL `WHERE`.
- **Rule 6:** `batchSize`, timeouts, and `topK` bound memory and Ollama latency.
- **Rule 10:** Versioned `embeddingVersion` enables controlled side-by-side RAG evaluation.
- **Rule 12:** Verified `/api/embed` contract and `com.pgvector:pgvector:0.1.6` JDBC usage.

---

## 11. Real-World Example (Wholesale Policy Search Upgrade)

A distributor switches from `nomic-embed-text` (`768` dims, `v1`) to `qwen3-embedding:4b` (truncated to `768` or new `vector(2560)` column, `v2`) to improve Hindi/Hinglish semantic matching. Because every row stores `(embedding_model, embedding_version)`, live traffic stays smoothly on `v1` while `ReindexingService` populates `v2` in the background. Zero mixed vectors, zero downtime!

---

## 12. Daily Study Routine, Assignment & Definition of Done

- **10 min:** Explain cosine similarity and why embedding models must stay separate from chat models.
- **10 min:** Compare `H2CosineVectorStore` vs. `PgVectorStore` and `/api/embed` vs. `/api/embeddings`.
- **40 min:** Implement Day 19 code and verify `EmbeddingAndVectorStoreTest`.
- **15 min:** Pull `nomic-embed-text` in Ollama and test `/api/embed` via `curl.exe`.
- **10 min:** Write one lesson learned about embedding version drift.

### Assignment
Add a `POST /api/documents/{id}/index` endpoint that calls `ReindexingService.indexDocumentChunks(tenantId, id)` and flips `DocumentRecord.markIndexed()`.

### Definition of Done
- [ ] `OllamaEmbeddingService` calls `/api/embed` with batching and validates returned dimensions.
- [ ] `H2CosineVectorStore` works with zero Docker and enforces `tenantId`, `category`, `model`, `version`.
- [ ] `PgVectorStore` + `schema-pgvector.sql` ready for PostgreSQL profile (`com.pgvector:pgvector:0.1.6`).
- [ ] `EmbeddingAndVectorStoreTest` passes all 3 tests offline.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why must query embeddings and document embeddings come from the exact same model and version?**  
   **A:** Different models (or versions) map text into completely different coordinate spaces; cosine similarity across two different vector spaces is mathematically meaningless.
2. **Q: What is the difference between Ollama `/api/embed` and `/api/embeddings`?**  
   **A:** `/api/embed` is the modern endpoint supporting batched string arrays (`input`) and returning L2-normalized vectors (`embeddings`). `/api/embeddings` is legacy and handles only one `prompt` at a time.
3. **Q: Why does `pgvector` use `<=>` with `ORDER BY embedding <=> ? ASC`?**  
   **A:** `<=>` computes cosine **distance** (`1 - cosine_similarity`), where smaller distance means higher similarity — so ascending order yields the most similar matches first.
4. **Q: How do you safely upgrade an embedding model in production without downtime?**  
   **A:** Key vectors by `(chunk_id, embedding_model, embedding_version)`, dual-write/backfill the new version in the background, validate on an eval dataset, switch query config to the new version, then clean up old vectors.
5. **Q: Why does hybrid metadata filtering (`tenant_id`, `category`) matter in vector search?**  
   **A:** It enforces tenant isolation, cuts noise from irrelevant categories (e.g., `LEAVE` vs. `REFUND`), and prevents wasting top-k slots on documents the user shouldn't see.
