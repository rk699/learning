# Day 11 — Vector Stores with `pgvector` (Spring AI `VectorStore` vs LangChain4j `EmbeddingStore`)

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 11 of 30 |
| **Estimated Study Time** | 2.5–3 hours (pgvector internals + Docker Compose + dual-framework filters + offline tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `PostgreSQL 17 + pgvector` · `Ollama (nomic-embed-text)` |
| **Deliverable** | Production-ready `pgvector` schema + Docker Compose + dual-framework **Tenant & ACL Pre-Filtered Vector Repositories** (`PgVectorStore` + `FilterExpressionBuilder` vs `PgVectorEmbeddingStore` + `MetadataFilterBuilder`) |
| **Navigation** | [← Day 10](./day-10-document-ingestion-and-chunking-apache-tika.md) · [Course Index](./README.md) · [Day 12 →](./day-12-grounded-rag-citations-thresholding-hallucination.md) |

---

## Learning Objectives

By the end of Day 11, you will be able to:

1. Explain **`pgvector` internals**: `vector(768)` storage, distance operators (`<=>`, `<->`, `<#>`), **exact sequential scan vs ANN**, and **IVFFlat vs HNSW** (`m`, `ef_construction`, `ef_search`).
2. Stand up PostgreSQL + `pgvector` cleanly using **Docker Compose** and manage DDL safely with Flyway-style SQL instead of `initialize-schema: true` in production.
3. Configure **Spring AI 1.1.8** (`spring-ai-starter-vector-store-pgvector`, `PgVectorStore.builder`, `FilterExpressionBuilder`) and **LangChain4j 1.25.0-beta35** (`PgVectorEmbeddingStore`, `MetadataFilterBuilder`).
4. Enforce **non-bypassable multi-tenant ACL metadata filtering** (`tenantId` + `aclRole`) to eliminate cross-tenant RAG leakage — and understand the **filtered-HNSW starvation pitfall**!

---

## 1. Core Concepts

### 1.1 Why `pgvector` First for Enterprise Java Teams?

Before adding a dedicated vector database (Pinecone, Qdrant, Milvus, Weaviate), remember what PostgreSQL + `pgvector` buys you:

- **ACID consistency:** Update order/policy metadata and its vector embedding in the **same database transaction** (no dual-write drift!).
- **Zero new infrastructure:** Existing DBA backups, PITR, RBAC, TLS, monitoring, and Spring JDBC pools just work.
- **Native relational joins + FTS:** Combine `vector(768)` with `tenant_id` B-tree indexes, `effective_date` filters, and `tsvector` full-text search (Day 13 Hybrid Search!).
- **Scale envelope:** Handles millions of vectors cleanly on properly sized RAM/SSD (revisit a dedicated vector DB only past tens of millions of vectors or extreme multi-region write QPS).

### 1.2 `pgvector` Distance Operators

| Operator | Metric | Index Operator Class | Note |
| :--- | :--- | :--- | :--- |
| **`<=>`** | **Cosine distance** (`1 - cosine_similarity`) | `vector_cosine_ops` | Course default! Lower distance = higher similarity (`0.0` identical) |
| `<->` | L2 Euclidean distance | `vector_l2_ops` | Matches unnormalized spatial distance |
| `<#>` | Negative inner product (`-dot`) | `vector_ip_ops` | Fastest for **unit-normalized** vectors (matches Postgres ascending index order) |

> [!TIP]
> **Watch the Sign / Direction!** Spring AI converts cosine distance (`d`) back into **similarity score** `1 - d` (so `0.85` is a strong match). Raw SQL queries using `ORDER BY embedding <=> $1::vector LIMIT 5` sort **ascending** (smallest distance first)!

### 1.3 Exact Scan vs IVFFlat vs HNSW

| Index Type | How It Works | Build Speed | Query Latency | Recall | Memory Footprint | When to Use |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Exact (No Index)** | Full sequential scan comparing query against every row | Instant | Fast `< 50K` rows; slow at `> 200K` | **100%** | Minimal | Small corpora (`< 20K` chunks), CI tests |
| **IVFFlat** | K-means partitions vectors into `lists` Voronoi cells; searches nearest `probes` cells | Fast | Good | Good (drops if built before data load!) | Low | Large static dumps with tight RAM |
| **HNSW** | Multi-layer navigable small-world proximity graph | Slower & RAM-heavy | **Best (`1–10 ms`)** | **Highest (`95–99%+`)** | High (~1.5–2× raw vectors) | **Production default for online RAG** |

#### Critical HNSW Tuning Knobs

- **`m` (default `16`):** Max bi-directional links per node per layer. Higher `m` (`24–32`) improves recall on dense high-dim spaces at the cost of RAM & build time.
- **`ef_construction` (default `64`):** Candidate list size while **building** the graph. Higher (`128–200`) produces a better graph (one-time build cost) with zero query penalty.
- **`ef_search` (runtime default `40`):** Candidate list size while **querying** (`SET LOCAL hnsw.ef_search = 100;`). Higher = better recall, slightly more CPU milliseconds.

### 1.4 Multi-Tenant ACL Pre-Filtering & The Filtered-HNSW Trap

**Never do post-filtering in Java like this:**

```java
// CATASTROPHIC BUG: leaks tenants & returns empty results!
List<Document> top5 = vectorStore.similaritySearch(query, 5);
return top5.stream().filter(d -> d.getMetadata().get("tenantId").equals(callerTenant)).toList();
```

If Tenant A has 1,000 docs and Tenant B has 5 docs, global `topK=5` returns **5 docs from Tenant A** — filtering in Java leaves Tenant B with **0 results** (and wastes search cycles on forbidden rows!).

**Always filter inside PostgreSQL (`WHERE metadata->>'tenantId' = ? AND metadata->>'aclRole' = ANY(?)`)**.

> [!WARNING]
> **Filtered-HNSW Starvation Pitfall:** Standard HNSW searches the global graph for `ef_search` (`40`) nearest neighbors *and applies the `WHERE tenant_id = 'tiny-tenant'` filter afterward*. If `tiny-tenant` owns only 0.5% of rows, HNSW may examine 40 neighbors and find **zero** rows for that tenant!
>
> **Fixes in PostgreSQL + `pgvector` 0.8+:**
> 1. Enable **iterative index scans**: `SET LOCAL hnsw.iterative_scan = relaxed_order;` (automatically expands graph search until `LIMIT K` matching rows are found!).
> 2. Or use **partial HNSW indexes / list partitioning** (`PARTITION BY LIST (tenant_id)`) for large enterprise tenants with strong SLA isolation.
> 3. Raise `hnsw.ef_search` per transaction (`100–200`) when selectivity is tight.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 How Spring AI `PgVectorStore` Maps Your Documents

Spring AI 1.1.8 (`spring-ai-starter-vector-store-pgvector`) creates/uses:

```sql
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS hstore;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

CREATE TABLE IF NOT EXISTS vector_store (
    id        uuid DEFAULT uuid_generate_v4() PRIMARY KEY,
    content   text,
    metadata  jsonb,   -- Spring AI supports JSON/JSONB; GIN index speeds metadata filtering!
    embedding vector(768)
);

CREATE INDEX IF NOT EXISTS vector_store_hnsw_idx
    ON vector_store USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

CREATE INDEX IF NOT EXISTS vector_store_metadata_gin_idx
    ON vector_store USING gin (metadata jsonb_path_ops);
```

When you pass `FilterExpressionBuilder`:

```java
Filter.Expression expr = b.and(
        b.eq("tenantId", tenantId),
        b.in("aclRole", allowedRoles)
).build();
```

Spring AI's `PgVectorFilterExpressionConverter` translates that AST into parameterized/JSONPath PostgreSQL SQL (`metadata::jsonb @> ...` / `->>` checks) so **only authorized tenant rows** qualify in the query!

### 2.2 How LangChain4j `PgVectorEmbeddingStore` Differs

`dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore` uses the same `pgvector` extension (`com.pgvector:pgvector:0.1.6` transitively) with columns `(embedding_id uuid, embedding vector(768), text text, metadata json)`. Notice two practical differences:

| Aspect | Spring AI `PgVectorStore` | LangChain4j `PgVectorEmbeddingStore` |
| :--- | :--- | :--- |
| **Auto-config Starter** | `spring-ai-starter-vector-store-pgvector` | Manual `@Bean` builder (`langchain4j-pgvector`) |
| **Filter DSL** | `FilterExpressionBuilder` (`b.eq(...)`, `b.in(...)`) | `MetadataFilterBuilder.metadataKey(...)` |
| **Schema Management** | `initializeSchema(false)` in prod + Flyway | `createTable(false)` in prod + Flyway |
| **Score Returned** | Similarity `0..1` (`1 - cosine_distance`) | Normalized relevance score `(1 + cos) / 2` in LC4j (verify threshold!) |
| **Default Index** | Configurable (`HNSW`, `IVFFLAT`, `NONE`) | `useIndex(true)`, `indexListSize(...)` (IVFFlat) — **for HNSW, create index explicitly via Flyway SQL!** |

> [!IMPORTANT]
> **Score Scale Difference!** Always calibrate similarity thresholds (Day 12) **per framework & embedding model**! Do not blindly copy `minScore = 0.70` from OpenAI `text-embedding-3-small` to Ollama `nomic-embed-text` or between Spring AI (`1 - distance`) and LangChain4j (`(1 + cos) / 2`).

---

## 3. Real-World Enterprise Examples

### Example 1: Multi-Tenant SaaS Customer Support Platform
- **Deterministic Java:** Extracts `(tenantId, allowedRoles)` from Spring Security JWT, builds mandatory `Filter.Expression` / `Filter`, rejects any blank `tenantId` before touching PostgreSQL, runs `SET LOCAL hnsw.iterative_scan = relaxed_order` on filtered queries.
- **PostgreSQL + `pgvector`:** Stores all chunks partitioned by `tenant_id` (or `jsonb` + GIN index for small tenants) with `vector(768)` HNSW index.
- **Optional RLS Layer:** Adds PostgreSQL **Row-Level Security (RLS)** (`ALTER TABLE vector_store ENABLE ROW LEVEL SECURITY;`) as defense-in-depth so even a buggy SQL query cannot read another tenant's rows!

### Example 2: Internal Finance + HR Copilot
- **Deterministic Java:** Maps AD/Okta groups to `aclRole` allow-list (`["ALL_STAFF"]` vs `["ALL_STAFF", "HR_ONLY"]`). Finance executives see `FINANCE_CONFIDENTIAL`; contractors see only `PUBLIC`.
- **`pgvector`:** Single physical index with pre-filtered metadata avoids maintaining 12 separate vector databases.
- **Human Gate:** New document ACL tags are audited during upload review.

### Example 3: E-Commerce Policy + Effective-Date Versioning
- **Deterministic Java:** Filters `effectiveDate <= CURRENT_DATE` and `status == "ACTIVE"` alongside `tenantId` so superseded 2024 return rules never surface in 2026 answers.
- **`pgvector`:** Executes ACID delete-by-`docId` + insert-new-chunks when Day 10's SHA-256 hash changes.

---

## 4. Architecture

### 4.1 Multi-Tenant Filtered `pgvector` Retrieval

```mermaid
flowchart LR
    JWT["Authenticated Caller (tenantId + roles)"] --> Guard["TenantAclGuard (Reject Missing Claims)"]
    Guard --> Filter["Filter Builder (tenantId == X AND aclRole IN roles AND effectiveDate <= today)"]
    Query["User Query"] --> Embed["Ollama /api/embed (nomic-embed-text, 768d)"]
    Filter --> PG["PostgreSQL 17 + pgvector (HNSW cosine_ops + GIN metadata + Iterative Scan)"]
    Embed --> PG
    PG --> Hits["Authorized Top-K Chunks + Similarity Scores"]
```

### 4.2 Docker Compose Topology

```text
code/day-11/
├── docker-compose.yml              (PostgreSQL 17 + pgvector:pg17 + init SQL)
├── init/01-pgvector-schema.sql     (vector_store + lc4j_embeddings + HNSW + GIN + RLS example)
├── pom.xml
├── day11-spring-ai/
│   ├── pom.xml
│   └── src/
│       ├── main/resources/application.yml
│       ├── main/java/com/agentic/day11/springai/
│       │   ├── Day11SpringAiApplication.java
│       │   ├── security/AccessContext.java
│       │   ├── store/PgVectorConfig.java
│       │   └── store/TenantVectorSearchService.java
│       └── test/java/com/agentic/day11/springai/
│           └── TenantVectorSearchServiceTest.java
└── day11-langchain4j/
    ├── pom.xml
    └── src/
        ├── main/resources/application.yml
        ├── main/java/com/agentic/day11/lc4j/
        │   ├── Day11LangChain4jApplication.java
        │   ├── security/AccessContext.java
        │   ├── store/PgVectorConfig.java
        │   └── store/TenantEmbeddingSearchService.java
        └── test/java/com/agentic/day11/lc4j/
            └── TenantEmbeddingSearchServiceTest.java
```

---

## 5. Complete Runnable Code

### 5.1 `code/day-11/docker-compose.yml`

```yaml
services:
  pgvector:
    image: pgvector/pgvector:pg17
    container_name: agentic-pgvector
    restart: unless-stopped
    environment:
      POSTGRES_DB: agentic_rag
      POSTGRES_USER: rag_user
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:-rag_local_dev_only}
    ports:
      - "5432:5432"
    volumes:
      - pgvector_data:/var/lib/postgresql/data
      - ./init:/docker-entrypoint-initdb.d:ro
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U rag_user -d agentic_rag"]
      interval: 5s
      timeout: 5s
      retries: 10

volumes:
  pgvector_data:
```

### 5.2 `code/day-11/init/01-pgvector-schema.sql`

```sql
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS hstore;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- Spring AI PgVectorStore table (768 dims for nomic-embed-text)
CREATE TABLE IF NOT EXISTS vector_store (
    id        uuid DEFAULT uuid_generate_v4() PRIMARY KEY,
    content   text NOT NULL,
    metadata  jsonb NOT NULL DEFAULT '{}'::jsonb,
    embedding vector(768) NOT NULL
);

CREATE INDEX IF NOT EXISTS vector_store_hnsw_cos_idx
    ON vector_store USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 128);

CREATE INDEX IF NOT EXISTS vector_store_metadata_gin_idx
    ON vector_store USING gin (metadata jsonb_path_ops);

-- Optional B-tree expression index for high-selectivity tenant lookups
CREATE INDEX IF NOT EXISTS vector_store_tenant_idx
    ON vector_store ((metadata ->> 'tenantId'));

-- LangChain4j PgVectorEmbeddingStore table
CREATE TABLE IF NOT EXISTS lc4j_embeddings (
    embedding_id uuid PRIMARY KEY,
    embedding    vector(768) NOT NULL,
    text         text NOT NULL,
    metadata     jsonb NOT NULL DEFAULT '{}'::jsonb
);

CREATE INDEX IF NOT EXISTS lc4j_embeddings_hnsw_cos_idx
    ON lc4j_embeddings USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 128);

CREATE INDEX IF NOT EXISTS lc4j_embeddings_metadata_gin_idx
    ON lc4j_embeddings USING gin (metadata jsonb_path_ops);

-- Example defense-in-depth SQL query with iterative HNSW scan (pgvector 0.8+):
-- BEGIN;
-- SET LOCAL hnsw.ef_search = 100;
-- SET LOCAL hnsw.iterative_scan = relaxed_order;
-- SELECT id, content, 1 - (embedding <=> $1::vector) AS cosine_similarity
-- FROM vector_store
-- WHERE metadata ->> 'tenantId' = $2
--   AND metadata ->> 'aclRole' = ANY($3)
-- ORDER BY embedding <=> $1::vector
-- LIMIT 5;
-- COMMIT;
```

### 5.3 Parent `code/day-11/pom.xml`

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
    <artifactId>day-11-parent</artifactId>
    <version>1.0.0</version>
    <packaging>pom</packaging>

    <modules>
        <module>day11-spring-ai</module>
        <module>day11-langchain4j</module>
    </modules>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
        <langchain4j.version>1.25.0-beta35</langchain4j.version>
        <pgvector.version>0.1.6</pgvector.version>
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

### 5.4 Module A — Spring AI (`day11-spring-ai`)

#### `day11-spring-ai/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-11-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day11-spring-ai</artifactId>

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
            <artifactId>spring-ai-starter-vector-store-pgvector</artifactId>
        </dependency>
        <dependency>
            <groupId>com.pgvector</groupId>
            <artifactId>pgvector</artifactId>
            <version>${pgvector.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `day11-spring-ai/src/main/resources/application.yml`

```yaml
server:
  port: 8081

spring:
  datasource:
    url: jdbc:postgresql://${PG_HOST:localhost}:${PG_PORT:5432}/${PG_DB:agentic_rag}
    username: ${PG_USER:rag_user}
    password: ${PG_PASSWORD:rag_local_dev_only}
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      embedding:
        options:
          model: ${OLLAMA_EMBED_MODEL:nomic-embed-text}
    vectorstore:
      pgvector:
        initialize-schema: false  # Managed explicitly via init SQL / Flyway!
        index-type: HNSW
        distance-type: COSINE_DISTANCE
        dimensions: 768
```

#### `Day11SpringAiApplication.java`

```java
package com.agentic.day11.springai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day11SpringAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day11SpringAiApplication.class, args);
    }
}
```

#### `security/AccessContext.java`

```java
package com.agentic.day11.springai.security;

import java.util.Set;

/**
 * Verified caller identity used to build non-bypassable vector store pre-filters.
 */
public record AccessContext(String tenantId, Set<String> allowedRoles) {

    public AccessContext {
        if (tenantId == null || tenantId.isBlank()) {
            throw new SecurityException("Missing tenantId — vector search denied");
        }
        if (allowedRoles == null || allowedRoles.isEmpty()) {
            throw new SecurityException("Missing allowedRoles — vector search denied");
        }
        allowedRoles = Set.copyOf(allowedRoles);
    }
}
```

#### `store/PgVectorConfig.java`

```java
package com.agentic.day11.springai.store;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class PgVectorConfig {

    @Bean
    public VectorStore pgVectorStore(JdbcTemplate jdbcTemplate, EmbeddingModel embeddingModel) {
        return PgVectorStore.builder(jdbcTemplate, embeddingModel)
                .schemaName("public")
                .vectorTableName("vector_store")
                .dimensions(768)
                .distanceType(PgVectorStore.PgDistanceType.COSINE_DISTANCE)
                .indexType(PgVectorStore.PgIndexType.HNSW)
                .initializeSchema(false)
                .build();
    }
}
```

#### `store/TenantVectorSearchService.java`

```java
package com.agentic.day11.springai.store;

import com.agentic.day11.springai.security.AccessContext;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * Enforces mandatory tenantId + aclRole metadata pre-filtering inside VectorStore queries.
 * Post-LLM or Java-only filtering is forbidden because it causes empty-result starvation and leakage.
 */
@Service
public class TenantVectorSearchService {

    private final VectorStore vectorStore;

    public TenantVectorSearchService(VectorStore vectorStore) {
        this.vectorStore = Objects.requireNonNull(vectorStore, "vectorStore required");
    }

    public Filter.Expression buildTenantAclFilter(AccessContext ctx) {
        Objects.requireNonNull(ctx, "AccessContext required");
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        Object[] roles = ctx.allowedRoles().stream().sorted().toArray();
        return b.and(
                b.eq("tenantId", ctx.tenantId()),
                b.in("aclRole", roles)
        ).build();
    }

    public List<Document> search(AccessContext ctx, String query, int topK, double similarityThreshold) {
        Filter.Expression filter = buildTenantAclFilter(ctx);
        SearchRequest request = SearchRequest.builder()
                .query("search_query: " + query)
                .topK(topK)
                .similarityThreshold(similarityThreshold)
                .filterExpression(filter)
                .build();

        List<Document> hits = vectorStore.similaritySearch(request);
        // Defense-in-depth assertion: verify DB never returned a foreign tenant row.
        for (Document doc : hits) {
            Object docTenant = doc.getMetadata().get("tenantId");
            Object docRole = doc.getMetadata().get("aclRole");
            if (!ctx.tenantId().equals(docTenant) || !ctx.allowedRoles().contains(String.valueOf(docRole))) {
                throw new SecurityException("Vector store violated tenant/ACL filter!");
            }
        }
        return hits;
    }
}
```

#### Spring AI Offline Test (`TenantVectorSearchServiceTest.java`)

```java
package com.agentic.day11.springai;

import com.agentic.day11.springai.security.AccessContext;
import com.agentic.day11.springai.store.TenantVectorSearchService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TenantVectorSearchServiceTest {

    @Test
    void injectsMandatoryTenantAndAclFilterIntoSearchRequest() {
        VectorStore store = mock(VectorStore.class);
        Document allowed = new Document("doc-1", "Refund within 14 days",
                Map.of("tenantId", "tenant-acme", "aclRole", "SUPPORT_AGENT"));
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(allowed));

        TenantVectorSearchService service = new TenantVectorSearchService(store);
        AccessContext ctx = new AccessContext("tenant-acme", Set.of("PUBLIC", "SUPPORT_AGENT"));

        List<Document> result = service.search(ctx, "refund policy", 4, 0.65);
        assertThat(result).hasSize(1);

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(store).similaritySearch(captor.capture());
        String expr = captor.getValue().getFilterExpression().toString();
        assertThat(expr).contains("tenantId").contains("tenant-acme");
        assertThat(expr).contains("aclRole").contains("SUPPORT_AGENT").contains("PUBLIC");
        assertThat(captor.getValue().getQuery()).startsWith("search_query: ");
    }

    @Test
    void rejectsBlankTenantOrCrossTenantLeakFromStore() {
        assertThatThrownBy(() -> new AccessContext("   ", Set.of("PUBLIC")))
                .isInstanceOf(SecurityException.class);

        VectorStore leakyStore = mock(VectorStore.class);
        when(leakyStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("leak", "Confidential Globex pricing",
                        Map.of("tenantId", "tenant-globex", "aclRole", "PUBLIC"))
        ));

        TenantVectorSearchService service = new TenantVectorSearchService(leakyStore);
        AccessContext acme = new AccessContext("tenant-acme", Set.of("PUBLIC"));

        assertThatThrownBy(() -> service.search(acme, "pricing", 3, 0.5))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("violated tenant/ACL filter");
    }
}
```

---

### 5.5 Module B — LangChain4j (`day11-langchain4j`)

#### `day11-langchain4j/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-11-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day11-langchain4j</artifactId>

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
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-pgvector</artifactId>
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

#### `day11-langchain4j/src/main/resources/application.yml`

```yaml
server:
  port: 8082

app:
  ollama:
    base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
    embed-model: ${OLLAMA_EMBED_MODEL:nomic-embed-text}
  pgvector:
    host: ${PG_HOST:localhost}
    port: ${PG_PORT:5432}
    database: ${PG_DB:agentic_rag}
    user: ${PG_USER:rag_user}
    password: ${PG_PASSWORD:rag_local_dev_only}
    table: lc4j_embeddings
    dimension: 768
```

#### `Day11LangChain4jApplication.java` & `security/AccessContext.java`

```java
package com.agentic.day11.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day11LangChain4jApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day11LangChain4jApplication.class, args);
    }
}
```

```java
package com.agentic.day11.lc4j.security;

import java.util.Set;

public record AccessContext(String tenantId, Set<String> allowedRoles) {

    public AccessContext {
        if (tenantId == null || tenantId.isBlank()) {
            throw new SecurityException("tenantId must not be blank");
        }
        if (allowedRoles == null || allowedRoles.isEmpty()) {
            throw new SecurityException("allowedRoles must not be empty");
        }
        allowedRoles = Set.copyOf(allowedRoles);
    }
}
```

#### `store/PgVectorConfig.java`

```java
package com.agentic.day11.lc4j.store;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class PgVectorConfig {

    @Bean
    public EmbeddingModel embeddingModel(
            @Value("${app.ollama.base-url}") String baseUrl,
            @Value("${app.ollama.embed-model}") String modelName) {
        return OllamaEmbeddingModel.builder()
                .baseUrl(baseUrl)
                .modelName(modelName)
                .timeout(Duration.ofSeconds(60))
                .build();
    }

    @Bean
    public EmbeddingStore<TextSegment> pgVectorEmbeddingStore(
            @Value("${app.pgvector.host}") String host,
            @Value("${app.pgvector.port}") int port,
            @Value("${app.pgvector.database}") String database,
            @Value("${app.pgvector.user}") String user,
            @Value("${app.pgvector.password}") String password,
            @Value("${app.pgvector.table}") String table,
            @Value("${app.pgvector.dimension}") int dimension) {
        // createTable(false): schema + HNSW + GIN indexes are owned by SQL migrations!
        return PgVectorEmbeddingStore.builder()
                .host(host)
                .port(port)
                .database(database)
                .user(user)
                .password(password)
                .table(table)
                .dimension(dimension)
                .createTable(false)
                .dropTableFirst(false)
                .build();
    }
}
```

#### `store/TenantEmbeddingSearchService.java`

```java
package com.agentic.day11.lc4j.store;

import com.agentic.day11.lc4j.security.AccessContext;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import org.springframework.stereotype.Service;

import java.util.List;

import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

@Service
public class TenantEmbeddingSearchService {

    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingModel embeddingModel;

    public TenantEmbeddingSearchService(
            EmbeddingStore<TextSegment> embeddingStore,
            EmbeddingModel embeddingModel) {
        this.embeddingStore = embeddingStore;
        this.embeddingModel = embeddingModel;
    }

    public Filter buildTenantAclFilter(AccessContext ctx) {
        return metadataKey("tenantId").isEqualTo(ctx.tenantId())
                .and(metadataKey("aclRole").isIn(ctx.allowedRoles()));
    }

    public List<EmbeddingMatch<TextSegment>> search(
            AccessContext ctx, String query, int maxResults, double minScore) {
        Embedding queryEmbedding = embeddingModel.embed("search_query: " + query).content();
        EmbeddingSearchRequest request = EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .filter(buildTenantAclFilter(ctx))
                .maxResults(maxResults)
                .minScore(minScore)
                .build();
        return embeddingStore.search(request).matches();
    }
}
```

#### LangChain4j Offline Test (`TenantEmbeddingSearchServiceTest.java`)

```java
package com.agentic.day11.lc4j;

import com.agentic.day11.lc4j.security.AccessContext;
import com.agentic.day11.lc4j.store.TenantEmbeddingSearchService;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TenantEmbeddingSearchServiceTest {

    @Test
    void enforcesTenantAndRolePreFilteringAcrossInMemoryStore() {
        InMemoryEmbeddingStore<TextSegment> store = new InMemoryEmbeddingStore<>();
        Embedding sameVector = Embedding.from(new float[]{1.0f, 0.0f, 0.0f});

        store.add(sameVector, TextSegment.from("ACME public shipping SLA",
                Metadata.from(Map.of("tenantId", "tenant-acme", "aclRole", "PUBLIC"))));
        store.add(sameVector, TextSegment.from("ACME executive salary bands",
                Metadata.from(Map.of("tenantId", "tenant-acme", "aclRole", "HR_ONLY"))));
        store.add(sameVector, TextSegment.from("Globex private terms",
                Metadata.from(Map.of("tenantId", "tenant-globex", "aclRole", "PUBLIC"))));

        EmbeddingModel fixedStub = new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
                return Response.from(segments.stream().map(s -> sameVector).toList());
            }

            @Override
            public Response<Embedding> embed(String text) {
                return Response.from(sameVector);
            }
        };

        TenantEmbeddingSearchService service = new TenantEmbeddingSearchService(store, fixedStub);
        List<EmbeddingMatch<TextSegment>> matches = service.search(
                new AccessContext("tenant-acme", Set.of("PUBLIC")), "shipping", 5, 0.5);

        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).embedded().text()).isEqualTo("ACME public shipping SLA");
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

### Step 1 — Run Offline Tests (No Docker Needed)

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-11"
mvn test
```

### Step 2 — Start `pgvector` with Docker Compose & Inspect Indexes

```powershell
docker compose up -d
docker exec -it agentic-pgvector psql -U rag_user -d agentic_rag -c "\dt"
docker exec -it agentic-pgvector psql -U rag_user -d agentic_rag -c "\di"
```

Expected: `vector_store` and `lc4j_embeddings` tables exist with `vector_store_hnsw_cos_idx` and `vector_store_metadata_gin_idx`.

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `ERROR: type "vector" does not exist` | `pgvector` extension missing on DB | Use `pgvector/pgvector:pg17` image and run `CREATE EXTENSION vector;` |
| `ERROR: expected 768 dimensions, not 1536` | Wrong model or table DDL mismatch | Align `nomic-embed-text` (`768`) with `vector(768)` |
| Filtered HNSW returns `0` rows for small tenant | Filtered-HNSW starvation (`ef_search = 40`) | Set `SET LOCAL hnsw.iterative_scan = relaxed_order;` (`pgvector 0.8+`) or partition by tenant |
| `pgvector` port `5432` already in use | Local PostgreSQL installed | Map `"5433:5432"` in Compose and set `PG_PORT=5433` |

---

## 7. Interview Questions & Model Answers (10 Questions)

**Q1. Why is `pgvector` often the best starting choice over a standalone vector database?**  
You get ACID transactions spanning relational rows + vectors, zero new ops infrastructure, native joins/GIN filtering, and hybrid `tsvector` search in one database.

**Q2. What do `<=>`, `<->`, and `<#>` mean in `pgvector`?**  
`<=>` = cosine distance (`1 - cos`), `<->` = L2 Euclidean distance, `<#>` = negative inner product (`-dot`). Match index ops (`vector_cosine_ops`, `vector_l2_ops`, `vector_ip_ops`) to the exact operator you query!

**Q3. Compare IVFFlat and HNSW indexes.**  
IVFFlat partitions vectors into k-means lists (faster build, less RAM, needs representative data *before* building). HNSW builds a multi-layer proximity graph (higher RAM/build time, dramatically better latency and recall for live updates).

**Q4. Explain `m`, `ef_construction`, and `ef_search` in HNSW.**  
`m` = max neighbors per node (recall vs RAM); `ef_construction` = candidate pool during index build (index quality vs build time); `ef_search` = runtime candidate pool per query (recall vs query latency).

**Q5. What is filtered-HNSW starvation and how do you fix it?**  
A selective `WHERE tenant_id = 'small'` filter applied after traversing only `ef_search=40` global neighbors can yield zero matching rows. Fix with `pgvector 0.8+` iterative scans (`hnsw.iterative_scan = relaxed_order`), higher `ef_search`, or `PARTITION BY LIST (tenant_id)`.

**Q6. Why is filtering `tenantId` in Java after `vectorStore.similaritySearch(query, 5)` a critical bug?**  
Other tenants' rows consume the top-K slots (causing missing legitimate answers) AND unauthorized data briefly crosses the DB→App boundary (increasing breach blast radius).

**Q7. Why must `initialize-schema` / `createTable` be `false` in production?**  
So schema, HNSW tuning parameters (`m`, `ef_construction`), GIN indexes, and PostgreSQL Row-Level Security policies are versioned and reviewed safely via Flyway/Liquibase.

**Q8. How does PostgreSQL Row-Level Security (RLS) strengthen multi-tenant RAG?**  
Binding `SET LOCAL app.tenant_id = '...'` per connection lets PostgreSQL enforce tenant isolation at the storage engine layer even if an application query forgets a metadata filter.

**Q9. What score-scale gotcha occurs when migrating thresholds between Spring AI and LangChain4j?**  
Spring AI exposes cosine similarity (`1 - distance`, range `[0, 1]` typically), while LangChain4j's `RelevanceScore` maps cosine `[-1, 1]` via `(1 + cos) / 2`. Always recalibrate thresholds per stack and embedding model.

**Q10. When would you move beyond `pgvector` to a dedicated vector DB?**  
When vector count enters the tens/hundreds of millions, ingestion throughput saturates primary OLTP PostgreSQL IOPS, or you require distributed horizontal sharding and specialized quantization out of the box.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Add Effective-Date Expiration Filter
Extend `AccessContext` and both `buildTenantAclFilter` methods to also exclude expired policies (`effectiveDate <= LocalDate.now().toString()`). Note: lexicographical comparison works cleanly only because ISO-8601 `yyyy-MM-dd` strings sort chronologically!

### Assignment 2 — Core *(45 min)*: Compare Exact Scan vs HNSW `EXPLAIN ANALYZE`
Seed 10,000 synthetic `768`-dim vectors into `docker-compose` PostgreSQL, run `EXPLAIN ANALYZE` with `SET enable_indexscan = off;` (exact scan) vs default HNSW (`ef_search = 40` and `120`), and record execution ms + top-10 overlap (recall!).

### Assignment 3 — Architect Stretch *(60 min)*: PostgreSQL RLS Defense-in-Depth Migration
Write `init/02-enable-rls.sql` enabling `ROW LEVEL SECURITY` on `vector_store` with a policy `USING (metadata ->> 'tenantId' = current_setting('app.current_tenant', true))`. Prove via `psql` that omitting `app.current_tenant` returns `0` rows even without a `WHERE` clause.

### Self-Check Rubric
- [ ] I ran `mvn test` in `code/day-11/` and all offline tests pass.
- [ ] I brought up `pgvector/pgvector:pg17` via Docker Compose and verified HNSW + GIN indexes with `\di`.
- [ ] I can explain filtered-HNSW starvation and `hnsw.iterative_scan`.
- [ ] My code rejects missing `tenantId`/`allowedRoles` and verifies returned rows defense-in-depth.

---

## 9. Day 11 Cheat Sheet & What's Next

```text
Distance Ops:   <=> cosine (1-cos, default)  |  <-> L2  |  <#> neg inner product
HNSW Knobs:     m (RAM/recall), ef_construction (build quality), ef_search (query recall/ms)
Prod Hygiene:   initialize-schema=false + Flyway + GIN(metadata) + RLS + iterative_scan
Spring AI:      PgVectorStore.builder + FilterExpressionBuilder (b.and(b.eq(...), b.in(...)))
LangChain4j:    PgVectorEmbeddingStore + MetadataFilterBuilder (metadataKey(...).isEqualTo(...))
Zero Trust:     Filter tenantId + aclRole IN DB — NEVER post-filter in Java!
```

**Coming up on Day 12:** *Grounded RAG: Citations, Thresholding & Hallucination Prevention — `QuestionAnswerAdvisor`, modular `RetrievalAugmentationAdvisor`, LangChain4j `DefaultRetrievalAugmentor`, "I don't know" abstention, post-LLM citation verification (`[docId#chunk]`), and defending against indirect prompt injection inside retrieved PDFs.*
