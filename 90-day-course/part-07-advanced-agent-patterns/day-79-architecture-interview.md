# Day 79 — Architecture Interview: Designing a Multi-Tenant AI Support Platform

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 79 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Complete HLD + LLD design pack for a **multi-tenant AI support platform** (API Gateway, Orchestration, Tools, RAG, Kafka, PostgreSQL/pgvector, Redis, Security, Monitoring), explicit capacity math, API & DB contracts, failure-mode matrix, design review checklist, and runnable Java 17 `CapacityEstimator` utility + unit tests |
| **Navigation** | [← Day 78 — Advanced Evaluation](./day-78-advanced-evaluation.md) · [Index](../README.md) · [Day 80 — Advanced Integration](./day-80-advanced-integration.md) |

---

## 1. Concept

### Simple English
Senior backend and AI-platform interviews rarely stop at *"What is RAG?"*. They hand you a blank whiteboard and ask:

> **"Design a multi-tenant AI customer support platform handling 1,000 B2B tenants, 500,000 chats/day, document ingestion, tool execution (order status, refund requests), strict tenant isolation, and human approvals."**

A winning architecture answer follows a repeatable **6-step engineering frame**:
1. **Requirements & Non-Functional Targets:** Exact functional flows, SLA (`p95 <= 2.5 s` time-to-first-token or `<= 4 s` non-streaming), availability (`99.9%`), strict zero cross-tenant leakage.
2. **Back-of-the-Envelope Capacity Math:** Average/peak QPS, concurrent LLM streams, input/output tokens per second, PostgreSQL row growth, and `pgvector` HNSW index RAM/disk sizing.
3. **High-Level Design (HLD):** Gateway -> Orchestrator -> Hybrid RAG / Authorized Tools / Approval Workflow -> PostgreSQL+pgvector, Redis, Kafka, Model Router, Observability.
4. **Low-Level Design (LLD):** Sequence diagram for a chat turn, concrete REST contracts, and relational + vector DDL schemas with `tenant_id` everywhere.
5. **Failure Modes & Degradations:** What happens when the LLM stalls, Redis dies, Kafka lags, or a document injects a jailbreak?
6. **Trade-Offs & Review Checklist:** Why `pgvector` first instead of a separate vector DB, why Kafka for ingestion, and why backend RBAC owns every tool call.

### Natural Hinglish
System design interview mein interviewer **buzwords** se nahi, **clarity + numbers + failure handling** se impress hota hai!

Jab bolna ho *"Hum PostgreSQL + pgvector, Redis, aur Kafka use karenge"*, toh uske saath **kyun aur kitna** bhi bolo:
- *"100k DAU, 5 chats/day = 500k requests/day = ~5.8 avg QPS, 5x peak = ~29 QPS."*
- *"50M chunks × 768 dims × 4 bytes = ~153 GB raw vectors (+ ~1.5x HNSW index overhead = ~230 GB RAM/SSD planning)."*
- *"Redis sirf hot session cache, rate limits aur FAQ cache ke liye — Redis down ho toh DB pe fallback, service band nahi!"*
- *"Kafka document ingestion aur audit events ko async decouple karta hai taaki 50 MB PDF upload user chat ko slow na kare."*

### Why & When to Use This Design (and When NOT to)
- **Use this full multi-tenant platform architecture when:**
  - Serving dozens to thousands of isolated B2B organizations with strict RBAC, auditability, and mixed sync chat + async ingestion workloads.
- **Do NOT over-engineer Day 1 when:**
  - You have 1 internal team and 50 documents — start with a modular monolith (Spring Boot + PostgreSQL/pgvector + Caffeine cache), then split out Kafka workers and dedicated model pools once measured load demands it!

---

## 2. Internals (Under the Hood): Explicit Capacity Estimates

### Baseline Assumptions (Multi-Tenant Wholesale Support Platform)
- **Tenants:** `1,000` B2B organizations
- **Daily Active Users (DAU):** `100,000`
- **Requests per DAU per day:** `5` chat turns (`500,000` turns/day)
- **Peak traffic multiplier:** `5x` average (morning billing rush, 09:00–11:00 IST)
- **Tokens per chat turn:** `1,800` input tokens (system prompt + history + RAG chunks), `300` output tokens
- **Knowledge corpus:** `1,000` tenants × `5,000` documents × `10` chunks = `50,000,000` chunks? Let's keep realistic mid-scale numbers for our first tier: `1,000` tenants × `500` docs × `10` chunks = **`5,000,000` chunks**
- **Embedding model:** `768` dimensions (`float32`, 4 bytes/dim — matches `nomic-embed-text`)
- **Average metadata/text bytes per chunk:** `1,500` bytes
- **HNSW index + PostgreSQL overhead factor:** `1.6x` raw vector size

### Step-by-Step Math
1. **Average QPS:** `500,000 / 86,400 s = 5.79 req/s`
2. **Peak QPS (5x):** `5.79 × 5 = 28.94 req/s` (design for **30 req/s**, ~60 req/s headroom at 2x safety factor!)
3. **Peak Token Throughput:**
   - Input tokens/s: `28.94 × 1,800 = 52,083 tokens/s`
   - Output tokens/s: `28.94 × 300 = 8,681 tokens/s`
   - Total tokens/s at peak: **`60,764 tokens/s`** -> guides GPU replica sizing or hosted TPM quota!
4. **Latency Budget (`p95 <= 3,500 ms` total):**
   - API Gateway + JWT auth + Redis rate limit: `40 ms`
   - Guardrail + memory load (PostgreSQL/Redis): `60 ms`
   - Query embedding (`nomic-embed-text`): `80 ms`
   - Hybrid search (BM25 + `pgvector` HNSW, tenant-filtered): `90 ms`
   - Cross-encoder reranker (top 20 -> top 5): `120 ms`
   - Authorized read tool lookup (DB/ERP): `150 ms`
   - LLM generation (300 tokens streaming / non-stream): `2,800 ms`
   - Output redaction + async audit enqueue (Kafka): `40 ms`
   - Safety margin: `120 ms`
   - **Total p95 budget:** `3,500 ms`
5. **Storage Math (5M chunks, 768 dims):**
   - Raw vectors: `5,000,000 × 768 × 4 bytes = 15,360,000,000 bytes ≈ 14.31 GiB`
   - Raw vectors + HNSW index (`1.6x`): `≈ 22.89 GiB`
   - Chunk text + metadata: `5,000,000 × 1,500 bytes ≈ 6.98 GiB`
   - **Total vector + chunk footprint:** **`≈ 29.87 GiB`** -> fits comfortably on a single `64 GiB RAM` PostgreSQL primary + read replica! *(Compare with 50M chunks: ~299 GiB, which triggers partitioning by `tenant_id` or dedicated Qdrant/Milvus shards.)*
6. **Chat History Storage (180-day retention):**
   - `500,000 turns/day × 180 days = 90,000,000 rows × ~2,500 bytes/row ≈ 209.55 GiB` -> partition `chat_messages` monthly by `created_at` and archive >180 days to cold object storage!

---

## 3. Architecture & Request Flow

### High-Level Design (HLD)

```mermaid
flowchart TD
    Client["Web / Mobile / WhatsApp Clients"] --> GW["API Gateway (TLS, JWT Auth, Rate Limit)"]
    GW --> Orch["AI Orchestrator Service (Spring Boot 3.5)"]

    Orch --> Sec["Guardrails & PII Redactor"]
    Orch --> Redis["Redis Cluster (Rate Limit, Hot Session, Idempotency)"]
    Orch --> RAG["Hybrid RAG Service (BM25 + pgvector)"]
    Orch --> Tools["Authorized Tool Gateway (RBAC + BigDecimal Ledger)"]
    Orch --> Router["LLM Model Router (Primary / Fallback / Cost Tier)"]
    Orch --> PG["PostgreSQL + pgvector (Runs, Approvals, RLS, Vectors)"]
    Orch --> Kafka["Apache Kafka (doc-ingest, audit-events, approval-events)"]

    Kafka --> Ingest["Async Document Ingestion Worker (Tika, OCR, Chunk, Embed)"]
    Ingest --> PG
    Kafka --> AuditWorker["Immutable Audit & Analytics Consumer"]
    AuditWorker --> Cold["Object Storage (WORM Audit Archive & Raw Docs)"]

    Orch --> Obs["OpenTelemetry + Prometheus + Grafana + Alertmanager"]
    RAG --> Obs
    Router --> Obs
```

### Low-Level Design (LLD) — Chat Turn Sequence

```mermaid
sequenceDiagram
    participant C as Client
    participant G as API Gateway
    participant O as Orchestrator
    participant R as Redis
    participant V as Hybrid RAG
    participant T as Tool Gateway
    participant L as LLM Router
    participant P as PostgreSQL
    participant K as Kafka

    C->>G: POST /api/v1/support/chat (JWT + Idempotency-Key)
    G->>O: Forward verified tenantId, userId, roles
    O->>R: Check rate limit & idempotency cache
    O->>O: Run Input Guardrail (injection + size + PII mask)
    O->>P: Load AgentRun state & tenant conversation memory
    O->>V: Hybrid search (BM25 + pgvector WHERE tenant_id = X)
    V-->>O: Top 5 grounded parent passages
    O->>L: Generate structured plan / tool call (bounded timeout)
    L-->>O: ToolCall (e.g. request_refund or get_payment)
    O->>T: Verify RBAC + validate args + check approval threshold
    T-->>O: Fact result OR PENDING_APPROVAL token
    O->>P: Commit AgentRunEntity + ApprovalRequestEntity (Tx)
    O->>K: Publish audit-event (async, transactional outbox)
    O->>O: Run Output Guardrail + Secret/PII Redaction
    O-->>C: 200 OK (answer) OR 202 Accepted (WAITING_APPROVAL)
```

### API Contracts

| Endpoint | Method | Purpose | Key Headers / Controls |
| :--- | :--- | :--- | :--- |
| `/api/v1/support/chat` | `POST` | Execute or resume a tenant-scoped agent turn | `Authorization: Bearer <JWT>`, `Idempotency-Key`, returns `200` or `202` |
| `/api/v1/support/runs/{runId}` | `GET` | Poll durable run state and citations | Tenant-scoped lookup (`404` for other tenants) |
| `/api/v1/support/approvals/{approvalId}/decision` | `POST` | Human approver approves or rejects pending action | Requires `FINANCE_APPROVER` role + `requestedBy != approvedBy` |
| `/api/v1/documents/ingest` | `POST` | Upload PDF/PNG to object storage + emit Kafka event | Magic-byte check, size cap, returns `202 Accepted` + `jobId` |

### PostgreSQL + `pgvector` Schema Contract

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE document_chunks (
    chunk_id          UUID PRIMARY KEY,
    tenant_id         VARCHAR(64) NOT NULL,
    parent_doc_id     UUID NOT NULL,
    version           VARCHAR(16) NOT NULL,
    embedding_model   VARCHAR(64) NOT NULL,
    content           TEXT NOT NULL,
    search_tsv        TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', content)) STORED,
    embedding         vector(768) NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_chunks_tenant_tsv ON document_chunks USING GIN (search_tsv);
CREATE INDEX idx_chunks_embedding_hnsw ON document_chunks USING hnsw (embedding vector_cosine_ops);

CREATE TABLE agent_runs (
    run_id            UUID PRIMARY KEY,
    tenant_id         VARCHAR(64) NOT NULL,
    conversation_id   VARCHAR(64) NOT NULL,
    actor_id          VARCHAR(64) NOT NULL,
    status            VARCHAR(32) NOT NULL,
    version           BIGINT NOT NULL DEFAULT 0,
    state_json        TEXT NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL,
    updated_at        TIMESTAMPTZ NOT NULL
);

CREATE TABLE approval_requests (
    approval_id       UUID PRIMARY KEY,
    tenant_id         VARCHAR(64) NOT NULL,
    run_id            UUID NOT NULL REFERENCES agent_runs(run_id),
    idempotency_key   VARCHAR(128) NOT NULL,
    action_type       VARCHAR(64) NOT NULL,
    amount            NUMERIC(19, 2),
    requested_by      VARCHAR(64) NOT NULL,
    approved_by       VARCHAR(64),
    status            VARCHAR(32) NOT NULL,
    UNIQUE (tenant_id, idempotency_key)
);
```

### Failure Modes & Mitigation Matrix

| Failure Mode | Impact | Detection | Mitigation |
| :--- | :--- | :--- | :--- |
| **Primary LLM timeout / 429** | Slow or failed chat turns | Micrometer timeout/error counter | Circuit breaker -> secondary model tier -> deterministic read-only template fallback |
| **Redis outage** | Lost hot cache & rate-limit state | Health probe + connection errors | Fail open for response caching (read DB), fail closed with conservative local Bucket4j limits for auth endpoints |
| **Kafka consumer lag / poison PDF** | Delayed index freshness | Consumer lag alert (`> 5,000` msgs) | Bounded retries + Dead Letter Queue (DLQ) topic + quarantine alert |
| **`pgvector` CPU spike** | Hybrid search `p95 > 1 s` | Slow-query log + DB CPU alarm | Read replicas, pre-filter by `tenant_id` (partition large tenants), cache top FAQs in Redis |
| **Prompt injection in ticket/PDF** | Unauthorized tool attempt | Guardrail block counter + audit alert | Untrusted data delimiters + backend RBAC + human approval gate (never rely on prompts) |
| **Duplicate retry on refund action** | Double payout risk | Conflict metric | `UNIQUE(tenant_id, idempotency_key)` + transactional outbox + ledger reconciliation |
| **Cross-tenant leak bug** | Critical security breach | Security tests + audit anomaly | JWT-derived `tenant_id` + PostgreSQL Row-Level Security (RLS) + automated tenant-isolation CI suite |

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/arch/          [NEW - Day 79]
├── CapacityInput.java
├── CapacityEstimate.java
└── CapacityEstimator.java
src/test/java/com/example/agentic/arch/          [NEW - Day 79]
└── CapacityEstimatorTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only standard Java 17 + JUnit 5 / AssertJ managed by Spring Boot `3.5.16`.

### `src/main/resources/application.yml`

No runtime configuration required for the standalone `CapacityEstimator` utility.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

To keep every day hands-on, implement a reusable `CapacityEstimator` utility that computes exact QPS, token throughput, vector storage (including HNSW index overhead), relational history storage, and estimated monthly LLM cost for design reviews!

### 5.1 `CapacityInput.java`

```java
package com.example.agentic.arch;

public record CapacityInput(
        long tenants,
        long dailyActiveUsers,
        double requestsPerUserPerDay,
        double peakMultiplier,
        int avgInputTokens,
        int avgOutputTokens,
        long docsPerTenant,
        int chunksPerDoc,
        int embeddingDimensions,
        int avgMetadataBytesPerChunk,
        double hnswOverheadMultiplier,
        int chatRetentionDays,
        int avgChatRowBytes,
        double inputCostPerMillionTokensUsd,
        double outputCostPerMillionTokensUsd
) {
    public CapacityInput {
        if (tenants <= 0 || dailyActiveUsers <= 0 || requestsPerUserPerDay <= 0) {
            throw new IllegalArgumentException("Traffic parameters must be strictly positive");
        }
        if (peakMultiplier < 1.0) {
            throw new IllegalArgumentException("Peak multiplier must be at least 1.0");
        }
        if (embeddingDimensions <= 0 || hnswOverheadMultiplier < 1.0) {
            throw new IllegalArgumentException("Vector sizing parameters are invalid");
        }
    }
}
```

### 5.2 `CapacityEstimate.java`

```java
package com.example.agentic.arch;

public record CapacityEstimate(
        long totalRequestsPerDay,
        double avgQps,
        double peakQps,
        double peakInputTokensPerSec,
        double peakOutputTokensPerSec,
        double peakTotalTokensPerSec,
        long totalChunks,
        double rawVectorStorageGiB,
        double indexedVectorStorageGiB,
        double chunkMetadataStorageGiB,
        double totalVectorDbGiB,
        double chatHistoryStorageGiB,
        double estimatedMonthlyTokenCostUsd
) {
}
```

### 5.3 `CapacityEstimator.java`

```java
package com.example.agentic.arch;

import java.math.BigDecimal;
import java.math.RoundingMode;

public class CapacityEstimator {

    private static final double SECONDS_PER_DAY = 86_400.0;
    private static final double BYTES_PER_FLOAT32 = 4.0;
    private static final double BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0;
    private static final double DAYS_PER_MONTH = 30.0;

    public CapacityEstimate estimate(CapacityInput input) {
        long requestsPerDay = Math.round(input.dailyActiveUsers() * input.requestsPerUserPerDay());
        double avgQps = requestsPerDay / SECONDS_PER_DAY;
        double peakQps = avgQps * input.peakMultiplier();

        double peakInputTps = peakQps * input.avgInputTokens();
        double peakOutputTps = peakQps * input.avgOutputTokens();
        double peakTotalTps = peakInputTps + peakOutputTps;

        long totalChunks = Math.multiplyExact(
                Math.multiplyExact(input.tenants(), input.docsPerTenant()),
                input.chunksPerDoc()
        );
        double rawVectorBytes = totalChunks * (double) input.embeddingDimensions() * BYTES_PER_FLOAT32;
        double rawVectorGiB = rawVectorBytes / BYTES_PER_GIB;
        double indexedVectorGiB = rawVectorGiB * input.hnswOverheadMultiplier();
        double metadataGiB = (totalChunks * (double) input.avgMetadataBytesPerChunk()) / BYTES_PER_GIB;
        double totalVectorDbGiB = indexedVectorGiB + metadataGiB;

        double chatRows = requestsPerDay * (double) input.chatRetentionDays();
        double chatHistoryGiB = (chatRows * input.avgChatRowBytes()) / BYTES_PER_GIB;

        double monthlyInputTokens = requestsPerDay * DAYS_PER_MONTH * input.avgInputTokens();
        double monthlyOutputTokens = requestsPerDay * DAYS_PER_MONTH * input.avgOutputTokens();
        double monthlyCost = ((monthlyInputTokens / 1_000_000.0) * input.inputCostPerMillionTokensUsd())
                + ((monthlyOutputTokens / 1_000_000.0) * input.outputCostPerMillionTokensUsd());

        return new CapacityEstimate(
                requestsPerDay,
                round2(avgQps),
                round2(peakQps),
                round2(peakInputTps),
                round2(peakOutputTps),
                round2(peakTotalTps),
                totalChunks,
                round2(rawVectorGiB),
                round2(indexedVectorGiB),
                round2(metadataGiB),
                round2(totalVectorDbGiB),
                round2(chatHistoryGiB),
                round2(monthlyCost)
        );
    }

    private double round2(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=CapacityEstimatorTest
```

### PowerShell

```powershell
mvn test -Dtest="CapacityEstimatorTest"
```

---

## 7. Expected Output

Running `CapacityEstimator` on our baseline (`1,000` tenants, `100,000` DAU, `5` req/user/day, `5x` peak, `500` docs/tenant, `10` chunks/doc, `768` dims, `1,800` in / `300` out tokens, `180` days chat retention):

```text
totalRequestsPerDay   = 500000
avgQps                = 5.79
peakQps               = 28.94
peakInputTokensPerSec = 52083.33
peakOutputTokensPerSec= 8680.56
peakTotalTokensPerSec = 60763.89
totalChunks           = 5000000
rawVectorStorageGiB   = 14.31
indexedVectorStorageGiB = 22.89
chunkMetadataStorageGiB = 6.98
totalVectorDbGiB      = 29.87
chatHistoryStorageGiB = 209.55
```

---

## 8. Tests

### `CapacityEstimatorTest.java`

```java
package com.example.agentic.arch;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CapacityEstimatorTest {

    private final CapacityEstimator estimator = new CapacityEstimator();

    @Test
    void computesExpectedMultiTenantSupportPlatformCapacity() {
        CapacityInput input = new CapacityInput(
                1_000L,
                100_000L,
                5.0,
                5.0,
                1_800,
                300,
                500L,
                10,
                768,
                1_500,
                1.6,
                180,
                2_500,
                0.15,
                0.60
        );

        CapacityEstimate estimate = estimator.estimate(input);

        assertThat(estimate.totalRequestsPerDay()).isEqualTo(500_000L);
        assertThat(estimate.avgQps()).isEqualTo(5.79);
        assertThat(estimate.peakQps()).isEqualTo(28.94);
        assertThat(estimate.peakTotalTokensPerSec()).isEqualTo(60_763.89);
        assertThat(estimate.totalChunks()).isEqualTo(5_000_000L);
        assertThat(estimate.rawVectorStorageGiB()).isEqualTo(14.31);
        assertThat(estimate.totalVectorDbGiB()).isEqualTo(29.87);
        assertThat(estimate.chatHistoryStorageGiB()).isEqualTo(209.55);
        assertThat(estimate.estimatedMonthlyTokenCostUsd()).isEqualTo(6_750.00);
    }

    @Test
    void rejectsInvalidCapacityInputs() {
        assertThatThrownBy(() -> new CapacityInput(
                0L, 1_000L, 2.0, 3.0, 500, 100, 10L, 5, 768, 500, 1.5, 30, 1000, 0.1, 0.2))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new CapacityInput(
                10L, 1_000L, 2.0, 0.5, 500, 100, 10L, 5, 768, 500, 1.5, 30, 1000, 0.1, 0.2))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
```

---

## 9. Common Errors & Debugging

| Mistake in Interviews | Why It Fails | Better Approach |
| :--- | :--- | :--- |
| Sizing DB storage only for text and ignoring embeddings | `5M × 768 × 4B ≈ 14.3 GiB` (plus HNSW index) surprises teams | Always calculate `chunks × dims × 4 bytes × hnswMultiplier` explicitly! |
| Quoting only average QPS without peak multiplier | Morning/billing spikes overload LLM rate limits immediately | Calculate `avgQps`, `peakQps` (`3x–5x`), and peak `tokens/sec`. |
| Saying "tenant ID in prompt keeps customers isolated" | Prompt leakage or hallucination mixes tenant data | Enforce `tenant_id` from verified JWT + PostgreSQL RLS + tenant-scoped Redis keys. |
| Running 20 MB PDF parsing inline inside chat HTTP thread | Starves Tomcat threads and breaks SLAs | Push uploads to object storage + emit Kafka job for async ingestion workers. |

---

## 10. Production Considerations & Engineering Rules

### Architecture Design Review Checklist
- [ ] **Tenant Isolation:** JWT-derived `tenant_id` enforced on PostgreSQL (RLS), `pgvector`, Redis key prefixes, Kafka event payloads, and S3 prefixes.
- [ ] **Authoritative Systems:** Balances, invoices, stock, and permissions read from transactional DB — never from LLM memory.
- [ ] **Idempotency & Approvals:** `UNIQUE(tenant_id, idempotency_key)` + separation of duties + outbox pattern for writes.
- [ ] **Resilience:** Timeouts, circuit breakers, DLQ on Kafka, Redis fallback, deterministic template fallback when LLM fails.
- [ ] **Bounds:** Max loop steps, max tokens/turn, max upload size, rate limits per tenant (no noisy-neighbor starvation!).
- [ ] **Security:** Zero secrets in prompts/logs, PII redaction before external LLM calls, untrusted data delimiters.
- [ ] **Observability & Evals:** End-to-end trace IDs, token/cost metrics per tenant, CI eval regression gates before deploy.

### Key Architectural Trade-Offs
- **`pgvector` vs Dedicated Vector DB (Qdrant/Milvus):** Start with `pgvector` inside PostgreSQL (`< 30 GiB` vectors) for ACID joins, single backup/DR pipeline, and simpler ops; migrate/shard to a dedicated vector cluster once vector RAM exceeds ~100–150 GiB or P99 filtered ANN lags.
- **Kafka vs `@Async` Spring Threads:** `@Async` drops in-flight tasks on container restart; Kafka provides durable replay, consumer backpressure, and DLQs for ingestion and audit fan-out.
- **Tiered Model Routing:** Route simple FAQ classification to small/fast models (`qwen3:4b`) and complex synthesis to larger models — cuts monthly token cost by 50–75% without hurting quality (verified via Day 78 evals!).

### 12 Engineering Rules Applied
Every rule (Rules 1–12) maps directly onto the HLD components above: Rule 1 (Ledger), Rule 2–3 (Tool Gateway), Rule 4–5 (Approvals + Outbox), Rule 6 (Rate Limits + Timeouts), Rule 7–8 (Guardrails + Secret Manager), Rule 9 (Model Router Fallback), Rule 10 (CI Eval Gate), Rule 11–12 (Modular Monolith First + Version-Pinned Stack).

---

## 11. Real-World Example

A SaaS ERP company serves `1,000` wholesale distributors with one shared AI support platform. Peak traffic hits `29 QPS` every morning as warehouse managers check invoices and file damaged-stock claims. Using tiered routing + Redis FAQ caching (`35%` hit rate), effective peak LLM load drops to `~19 QPS`. Kafka ingests nightly supplier PDFs without impacting daytime chat latency, and PostgreSQL RLS guarantees Distributor A never retrieves Distributor B's pricing sheet.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine (60–90 min)
1. **15 min — Concept & Math:** Reproduce QPS, `tokens/sec`, and `pgvector` GiB math on paper without peeking.
2. **15 min — Diagrams:** Redraw both HLD and LLD sequence diagrams from memory.
3. **25 min — Coding:** Implement `CapacityEstimator` and run `CapacityEstimatorTest`.
4. **15 min — Mock Drill:** Deliver a 10-minute verbal walkthrough covering failure modes and trade-offs.
5. **10 min — Notes:** Adjust inputs for `10x` scale (`10,000` tenants) and note which bottleneck breaks first.

### Assignment
Add a `recommendArchitectureTier(CapacityEstimate estimate)` method to `CapacityEstimator` returning `"MODULAR_MONOLITH_PGVECTOR"` (`<= 50 GiB` vectors & `<= 40` peak QPS), `"SHARDED_POSTGRES_MULTI_REPLICA"`, or `"DEDICATED_VECTOR_CLUSTER"` with unit tests covering all three tiers.

### Definition of Done
- [ ] `CapacityEstimator` and `CapacityEstimatorTest` pass on Java 17 + Spring Boot `3.5.16`.
- [ ] You can recite QPS, token throughput, latency budget, and vector storage formulas cleanly.
- [ ] HLD, LLD, API contracts, DDL schema, failure-mode table, and review checklist are complete.

---

## 13. Interview Questions

1. **How do you prevent a noisy tenant from starving other tenants on a shared AI platform?**  
   Enforce per-tenant rate limits and token budgets in Redis at the API gateway, isolate heavy ingestion onto tenant-fair Kafka partitions/queues, and cap concurrent LLM calls per tenant via bulkheads.

2. **Why choose `pgvector` over a separate vector database for the first 5M–10M chunks?**  
   You keep structured metadata, permissions, and vectors inside one ACID transaction, avoid dual-write sync drift, and simplify backups and DR. You only pay the operational cost of a dedicated vector DB once scale/latency benchmarks justify it.

3. **Why is the transactional outbox pattern important with Kafka in an approval/audit flow?**  
   Updating PostgreSQL and publishing to Kafka are two separate systems. Writing the event to an `outbox` table inside the same DB transaction prevents lost events if the pod crashes right after committing the approval.

4. **How do you estimate GPU or API quota requirements from traffic numbers?**  
   Multiply `peakQps × (avgInputTokens + avgOutputTokens)` to obtain peak tokens/second, paying extra attention to **output** tokens/s (decode-bound and slower/costlier than prefill). Add a `2x` headroom factor for retries and bursts.

5. **What is your fallback if Redis goes down during peak traffic?**  
   Bypass Redis for response/session caching and read authoritative state from PostgreSQL (slightly higher latency, zero outage), while switching rate limiting to a conservative in-process token bucket so the LLM backend stays protected.
