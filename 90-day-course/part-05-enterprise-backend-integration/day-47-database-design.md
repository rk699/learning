# Day 47 — Enterprise Database Design for Agentic AI

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 47 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| PostgreSQL \| Flyway \| Maven |
| **Deliverable** | Versioned PostgreSQL Flyway migrations (`V1__init_agentic_schema.sql`, `V2__add_indexes_and_retention.sql`), tenant-scoped JPA entities/repositories, and a batched `RetentionCleanupService` |
| **Navigation** | [← Prev: Day 46](./day-46-ai-microservices.md) · [Index](../README.md) · [Next: Day 48 →](./day-48-redis-caching.md) |

---

## 1. Concept

AI prototypes dump everything into an in-memory `HashMap` or a single `chat_logs` table. In enterprise systems, regulators, auditors, and incident responders ask hard questions: *"Which tenant owned this conversation? Which exact document version produced chunk #14? Which tool executed during run `run-882`, how many tokens were spent, and when must we delete this record for retention compliance?"*

A production Agentic AI schema models **six core entities**, every single one anchored by `tenant_id`:
1. **`conversations`** — session container owned by `(tenant_id, user_id)`.
2. **`messages`** — ordered turns (`USER`, `ASSISTANT`, `SYSTEM`, `TOOL`) belonging to a conversation.
3. **`documents`** — uploaded source metadata (`version`, `checksum`, `status`, `retention_until`).
4. **`document_chunks`** — extracted text segments linked to `(document_id, version)` for RAG traceability.
5. **`agent_runs`** — durable state machine row per execution (`QUEUED`, `RUNNING`, `WAITING_APPROVAL`, `SUCCEEDED`, `FAILED`) with `idempotency_key` and token counts.
6. **`tool_executions`** — immutable audit rows for every tool call (`tool_name`, `args_hash`, `status`, `latency_ms`) — hashing raw args avoids storing raw secrets.

**Hinglish intuition:** *Har enterprise AI system ko ek disciplined diary chahiye — sirf "chat text" ka kachra nahi. `conversations` aur `messages` batate hain user ne kya poocha, `documents` aur `document_chunks` batate hain RAG ne kahan se padha, aur `agent_runs` + `tool_executions` batate hain agent ne kaunse tools chalaye aur kitne tokens kharch hue. Aur sabse zaroori rule: har table mein `tenant_id` column aur index hona chahiye taaki Tenant A ka data kabhi Tenant B ko leak na ho!*

### When to Use Relational Tables + Flyway vs When NOT to

| Use PostgreSQL + Flyway When | Do NOT Use Pure Relational Tables For |
| :--- | :--- |
| Auditability, tenant isolation, transactional integrity, and versioned schema evolution matter | Raw multi-GB PDF binaries (store binaries in S3/Blob storage; store only `storage_uri` and checksum in PostgreSQL) |
| You must trace agent runs, tool executions, and idempotency keys reliably | High-churn ephemeral cache entries (use Redis on Day 48) |
| Compliance demands deterministic retention purging (`retention_until`) | Unstructured debug stack dumps (route to centralized log storage with redaction) |

---

## 2. Internals (Under the Hood)

1. **Flyway versioned migrations (never `ddl-auto: update` in prod):** Hibernate's `ddl-auto: update` silently skips destructive fixes, cannot safely create partial indexes, and creates schema drift across environments. Flyway executes `V1__...sql`, `V2__...sql` once each, checksums them in `flyway_schema_history`, and fails startup loudly if a migration was modified after deployment.
2. **PostgreSQL driver split in Spring Boot 3.5:** Since Flyway 10 (managed by Spring Boot `3.5.16`), PostgreSQL support lives in a dedicated module: `org.flywaydb:flyway-database-postgresql`. Including only `flyway-core` throws `Unsupported Database: PostgreSQL` at startup!
3. **Composite index column ordering (B-Tree selectivity):** Putting `tenant_id` first — e.g. `(tenant_id, conversation_id, created_at)` and `(tenant_id, status, created_at)` — lets PostgreSQL prune to one tenant immediately before scanning status or chronological ranges.
4. **Partial indexes for hot queues:** `WHERE status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL')` keeps the worker-polling index tiny even after millions of `SUCCEEDED` rows accumulate.
5. **Logical + Physical retention:** `retention_until TIMESTAMPTZ` is indexed per tenant so a scheduled cleanup job deletes expired rows in bounded batches (avoiding long locks and WAL spikes). In PostgreSQL, add Row-Level Security (RLS) policies in production as defense-in-depth behind repository-level `tenantId` filters.

---

## 3. Architecture & Request Flow

```mermaid
erDiagram
    CONVERSATIONS ||--o{ MESSAGES : contains
    CONVERSATIONS ||--o{ AGENT_RUNS : triggers
    AGENT_RUNS ||--o{ TOOL_EXECUTIONS : audits
    DOCUMENTS ||--o{ DOCUMENT_CHUNKS : splits_into

    CONVERSATIONS {
        uuid id PK
        varchar tenant_id
        varchar user_id
        varchar status
        timestamptz retention_until
    }
    MESSAGES {
        uuid id PK
        varchar tenant_id
        uuid conversation_id FK
        varchar role
        text content
    }
    DOCUMENTS {
        uuid id PK
        varchar tenant_id
        varchar filename
        int version
        varchar status
        timestamptz retention_until
    }
    DOCUMENT_CHUNKS {
        uuid id PK
        varchar tenant_id
        uuid document_id FK
        int version
        int chunk_index
        text content
    }
    AGENT_RUNS {
        uuid id PK
        varchar tenant_id
        uuid conversation_id FK
        varchar idempotency_key
        varchar status
        int total_tokens
    }
    TOOL_EXECUTIONS {
        uuid id PK
        varchar tenant_id
        uuid agent_run_id FK
        varchar tool_name
        varchar args_hash
        varchar status
    }
```

### Package Tree Diff (`com.example.agentic.persistence`)

```text
src/main/resources/db/migration/
├── V1__init_agentic_schema.sql
└── V2__add_indexes_and_retention.sql

src/main/java/com/example/agentic/persistence/
├── entity/
│   ├── ConversationEntity.java
│   ├── MessageEntity.java
│   ├── AgentRunEntity.java
│   └── ToolExecutionEntity.java
├── repository/
│   ├── ConversationRepository.java
│   ├── MessageRepository.java
│   ├── AgentRunRepository.java
│   └── ToolExecutionRepository.java
├── service/
│   ├── ConversationStorageService.java
│   └── RetentionCleanupService.java
└── api/
    └── ConversationRecordController.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` (deltas on top of Spring Boot `3.5.16` starter)

```xml
<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-jpa</artifactId>
    </dependency>
    <dependency>
        <groupId>org.flywaydb</groupId>
        <artifactId>flyway-core</artifactId>
    </dependency>
    <dependency>
        <groupId>org.flywaydb</groupId>
        <artifactId>flyway-database-postgresql</artifactId>
    </dependency>
    <dependency>
        <groupId>org.postgresql</groupId>
        <artifactId>postgresql</artifactId>
        <scope>runtime</scope>
    </dependency>
    <dependency>
        <groupId>com.h2database</groupId>
        <artifactId>h2</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-persistence
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/agentic_db}
    username: ${DB_USER:agentic_app}
    password: ${DB_PASSWORD:change_me_local}
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate
    properties:
      hibernate:
        jdbc:
          time_zone: UTC
  flyway:
    enabled: true
    baseline-on-migrate: false
    locations: classpath:db/migration

app:
  retention:
    conversation-days: 90
    cleanup-batch-size: 500
```

> Notice `ddl-auto: validate` and `open-in-view: false`. Hibernate verifies that JPA mappings match Flyway's SQL exactly and never holds DB connections open during HTTP JSON serialization or LLM calls.

---

## 5. Complete SQL Migrations

### `src/main/resources/db/migration/V1__init_agentic_schema.sql`

```sql
CREATE TABLE conversations (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    user_id         VARCHAR(128) NOT NULL,
    title           VARCHAR(200) NOT NULL,
    status          VARCHAR(24) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_conversations_status CHECK (status IN ('ACTIVE', 'ARCHIVED', 'DELETED'))
);

CREATE TABLE messages (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    conversation_id UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    role            VARCHAR(16) NOT NULL,
    content         TEXT NOT NULL,
    token_count     INT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_messages_role CHECK (role IN ('SYSTEM', 'USER', 'ASSISTANT', 'TOOL')),
    CONSTRAINT chk_messages_tokens CHECK (token_count >= 0)
);

CREATE TABLE documents (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    filename        VARCHAR(255) NOT NULL,
    version         INT NOT NULL,
    content_type    VARCHAR(100) NOT NULL,
    sha256_checksum VARCHAR(64) NOT NULL,
    storage_uri     VARCHAR(512) NOT NULL,
    status          VARCHAR(24) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_documents_tenant_id_version UNIQUE (tenant_id, id, version),
    CONSTRAINT chk_documents_version CHECK (version >= 1),
    CONSTRAINT chk_documents_status CHECK (status IN ('UPLOADED', 'PROCESSING', 'INDEXED', 'FAILED'))
);

CREATE TABLE document_chunks (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    document_id     UUID NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    version         INT NOT NULL,
    chunk_index     INT NOT NULL,
    content         TEXT NOT NULL,
    token_count     INT NOT NULL DEFAULT 0,
    metadata_json   TEXT NOT NULL DEFAULT '{}',
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_chunks_tenant_doc_ver_idx UNIQUE (tenant_id, document_id, version, chunk_index),
    CONSTRAINT chk_chunks_index CHECK (chunk_index >= 0)
);

CREATE TABLE agent_runs (
    id                UUID PRIMARY KEY,
    tenant_id         VARCHAR(64) NOT NULL,
    conversation_id   UUID NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
    idempotency_key   VARCHAR(128) NOT NULL,
    model_name        VARCHAR(80) NOT NULL,
    status            VARCHAR(24) NOT NULL,
    prompt_tokens     INT NOT NULL DEFAULT 0,
    completion_tokens INT NOT NULL DEFAULT 0,
    error_code        VARCHAR(64),
    started_at        TIMESTAMPTZ NOT NULL,
    finished_at       TIMESTAMPTZ,
    CONSTRAINT uq_agent_runs_tenant_idem UNIQUE (tenant_id, idempotency_key),
    CONSTRAINT chk_agent_runs_status CHECK (
        status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'CANCELLED')
    )
);

CREATE TABLE tool_executions (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    agent_run_id    UUID NOT NULL REFERENCES agent_runs(id) ON DELETE CASCADE,
    tool_name       VARCHAR(100) NOT NULL,
    args_hash       VARCHAR(64) NOT NULL,
    status          VARCHAR(24) NOT NULL,
    latency_ms      BIGINT NOT NULL DEFAULT 0,
    executed_at     TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_tool_exec_status CHECK (status IN ('ALLOWED', 'DENIED', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT chk_tool_exec_latency CHECK (latency_ms >= 0)
);
```

### `src/main/resources/db/migration/V2__add_indexes_and_retention.sql`

```sql
ALTER TABLE conversations
    ADD COLUMN retention_until TIMESTAMPTZ NOT NULL DEFAULT (NOW() + INTERVAL '90 days');

ALTER TABLE documents
    ADD COLUMN retention_until TIMESTAMPTZ NOT NULL DEFAULT (NOW() + INTERVAL '365 days');

ALTER TABLE agent_runs
    ADD COLUMN retention_until TIMESTAMPTZ NOT NULL DEFAULT (NOW() + INTERVAL '90 days');

CREATE TABLE data_retention_policies (
    tenant_id               VARCHAR(64) PRIMARY KEY,
    conversation_days       INT NOT NULL CHECK (conversation_days BETWEEN 7 AND 3650),
    document_days           INT NOT NULL CHECK (document_days BETWEEN 30 AND 3650),
    audit_days              INT NOT NULL CHECK (audit_days BETWEEN 30 AND 3650),
    updated_at              TIMESTAMPTZ NOT NULL
);

-- Tenant-first composite indexes for hot query paths
CREATE INDEX idx_conversations_tenant_status
    ON conversations (tenant_id, status, updated_at DESC);

CREATE INDEX idx_messages_tenant_conversation
    ON messages (tenant_id, conversation_id, created_at ASC);

CREATE INDEX idx_documents_tenant_status
    ON documents (tenant_id, status, updated_at DESC);

CREATE INDEX idx_chunks_tenant_doc_version
    ON document_chunks (tenant_id, document_id, version);

CREATE INDEX idx_agent_runs_tenant_conv_status
    ON agent_runs (tenant_id, conversation_id, status);

-- Partial index for active/pending runs only (keeps queue lookup tiny)
CREATE INDEX idx_agent_runs_active_status
    ON agent_runs (tenant_id, status, started_at ASC)
    WHERE status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL');

CREATE INDEX idx_tool_exec_tenant_run
    ON tool_executions (tenant_id, agent_run_id, executed_at ASC);

-- Retention sweep indexes
CREATE INDEX idx_conversations_retention
    ON conversations (tenant_id, retention_until);

CREATE INDEX idx_documents_retention
    ON documents (tenant_id, retention_until);

CREATE INDEX idx_agent_runs_retention
    ON agent_runs (tenant_id, retention_until);
```

> **Production Defense-in-Depth Note (PostgreSQL RLS):** In production, enable `ALTER TABLE conversations ENABLE ROW LEVEL SECURITY;` and attach a policy comparing `tenant_id = current_setting('app.current_tenant', true)` on every tenant table so even an accidental missing `WHERE` clause cannot leak cross-tenant rows.

---

## 6. Complete Runnable Java 17 + Spring Boot Code

### Entities

#### `entity/ConversationEntity.java`

```java
package com.example.agentic.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "conversations")
public class ConversationEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "user_id", nullable = false, length = 128)
    private String userId;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "retention_until", nullable = false)
    private Instant retentionUntil;

    protected ConversationEntity() {
    }

    public ConversationEntity(
            UUID id,
            String tenantId,
            String userId,
            String title,
            String status,
            Instant now,
            Instant retentionUntil
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.userId = userId;
        this.title = title;
        this.status = status;
        this.createdAt = now;
        this.updatedAt = now;
        this.retentionUntil = retentionUntil;
    }

    public UUID getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getUserId() {
        return userId;
    }

    public String getTitle() {
        return title;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getRetentionUntil() {
        return retentionUntil;
    }
}
```

#### `entity/MessageEntity.java`

```java
package com.example.agentic.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "messages")
public class MessageEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "role", nullable = false, length = 16)
    private String role;

    @Column(name = "content", nullable = false)
    private String content;

    @Column(name = "token_count", nullable = false)
    private int tokenCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected MessageEntity() {
    }

    public MessageEntity(
            UUID id,
            String tenantId,
            UUID conversationId,
            String role,
            String content,
            int tokenCount,
            Instant createdAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.conversationId = conversationId;
        this.role = role;
        this.content = content;
        this.tokenCount = tokenCount;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public String getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public int getTokenCount() {
        return tokenCount;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
```

#### `entity/AgentRunEntity.java`

```java
package com.example.agentic.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "agent_runs")
public class AgentRunEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "model_name", nullable = false, length = 80)
    private String modelName;

    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "prompt_tokens", nullable = false)
    private int promptTokens;

    @Column(name = "completion_tokens", nullable = false)
    private int completionTokens;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "retention_until", nullable = false)
    private Instant retentionUntil;

    protected AgentRunEntity() {
    }

    public AgentRunEntity(
            UUID id,
            String tenantId,
            UUID conversationId,
            String idempotencyKey,
            String modelName,
            String status,
            Instant startedAt,
            Instant retentionUntil
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.conversationId = conversationId;
        this.idempotencyKey = idempotencyKey;
        this.modelName = modelName;
        this.status = status;
        this.startedAt = startedAt;
        this.retentionUntil = retentionUntil;
    }

    public UUID getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getStatus() {
        return status;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void markSucceeded(int promptTokens, int completionTokens, Instant finishedAt) {
        this.status = "SUCCEEDED";
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.finishedAt = finishedAt;
    }
}
```

#### `entity/ToolExecutionEntity.java`

```java
package com.example.agentic.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tool_executions")
public class ToolExecutionEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "agent_run_id", nullable = false)
    private UUID agentRunId;

    @Column(name = "tool_name", nullable = false, length = 100)
    private String toolName;

    @Column(name = "args_hash", nullable = false, length = 64)
    private String argsHash;

    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @Column(name = "executed_at", nullable = false)
    private Instant executedAt;

    protected ToolExecutionEntity() {
    }

    public ToolExecutionEntity(
            UUID id,
            String tenantId,
            UUID agentRunId,
            String toolName,
            String argsHash,
            String status,
            long latencyMs,
            Instant executedAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.agentRunId = agentRunId;
        this.toolName = toolName;
        this.argsHash = argsHash;
        this.status = status;
        this.latencyMs = latencyMs;
        this.executedAt = executedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getArgsHash() {
        return argsHash;
    }
}
```

### Repositories

```java
package com.example.agentic.persistence.repository;

import com.example.agentic.persistence.entity.ConversationEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationRepository extends JpaRepository<ConversationEntity, UUID> {

    Optional<ConversationEntity> findByIdAndTenantId(UUID id, String tenantId);

    List<ConversationEntity> findByTenantIdAndRetentionUntilBefore(
            String tenantId,
            Instant cutoff,
            Pageable pageable
    );
}
```

```java
package com.example.agentic.persistence.repository;

import com.example.agentic.persistence.entity.MessageEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MessageRepository extends JpaRepository<MessageEntity, UUID> {

    List<MessageEntity> findByTenantIdAndConversationIdOrderByCreatedAtAsc(
            String tenantId,
            UUID conversationId
    );
}
```

```java
package com.example.agentic.persistence.repository;

import com.example.agentic.persistence.entity.AgentRunEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AgentRunRepository extends JpaRepository<AgentRunEntity, UUID> {

    Optional<AgentRunEntity> findByTenantIdAndIdempotencyKey(String tenantId, String idempotencyKey);
}
```

```java
package com.example.agentic.persistence.repository;

import com.example.agentic.persistence.entity.ToolExecutionEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ToolExecutionRepository extends JpaRepository<ToolExecutionEntity, UUID> {

    List<ToolExecutionEntity> findByTenantIdAndAgentRunIdOrderByExecutedAtAsc(
            String tenantId,
            UUID agentRunId
    );
}
```

### Services & Controller

#### `service/ConversationStorageService.java`

```java
package com.example.agentic.persistence.service;

import com.example.agentic.persistence.entity.ConversationEntity;
import com.example.agentic.persistence.entity.MessageEntity;
import com.example.agentic.persistence.repository.ConversationRepository;
import com.example.agentic.persistence.repository.MessageRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConversationStorageService {

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final int retentionDays;

    public ConversationStorageService(
            ConversationRepository conversationRepository,
            MessageRepository messageRepository,
            @Value("${app.retention.conversation-days:90}") int retentionDays
    ) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.retentionDays = retentionDays;
    }

    @Transactional
    public ConversationEntity createConversation(String tenantId, String userId, String title) {
        Instant now = Instant.now();
        ConversationEntity entity = new ConversationEntity(
                UUID.randomUUID(),
                tenantId,
                userId,
                title,
                "ACTIVE",
                now,
                now.plus(retentionDays, ChronoUnit.DAYS)
        );
        return conversationRepository.save(entity);
    }

    @Transactional
    public MessageEntity appendMessage(
            String tenantId,
            UUID conversationId,
            String role,
            String content,
            int tokenCount
    ) {
        conversationRepository.findByIdAndTenantId(conversationId, tenantId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found for tenant"));
        MessageEntity msg = new MessageEntity(
                UUID.randomUUID(),
                tenantId,
                conversationId,
                role,
                content,
                tokenCount,
                Instant.now()
        );
        return messageRepository.save(msg);
    }

    @Transactional(readOnly = true)
    public List<MessageEntity> getMessages(String tenantId, UUID conversationId) {
        conversationRepository.findByIdAndTenantId(conversationId, tenantId)
                .orElseThrow(() -> new NoSuchElementException("Conversation not found for tenant"));
        return messageRepository.findByTenantIdAndConversationIdOrderByCreatedAtAsc(tenantId, conversationId);
    }
}
```

#### `service/RetentionCleanupService.java`

```java
package com.example.agentic.persistence.service;

import com.example.agentic.persistence.entity.ConversationEntity;
import com.example.agentic.persistence.repository.ConversationRepository;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RetentionCleanupService {

    private static final Logger log = LoggerFactory.getLogger(RetentionCleanupService.class);

    private final ConversationRepository conversationRepository;
    private final int batchSize;

    public RetentionCleanupService(
            ConversationRepository conversationRepository,
            @Value("${app.retention.cleanup-batch-size:500}") int batchSize
    ) {
        this.conversationRepository = conversationRepository;
        this.batchSize = batchSize;
    }

    @Transactional
    public int purgeExpiredConversations(String tenantId, Instant now) {
        List<ConversationEntity> expired = conversationRepository.findByTenantIdAndRetentionUntilBefore(
                tenantId,
                now,
                PageRequest.of(0, batchSize)
        );
        if (expired.isEmpty()) {
            return 0;
        }
        conversationRepository.deleteAllInBatch(expired);
        log.info("retention_purge tenantId={} deletedConversations={}", tenantId, expired.size());
        return expired.size();
    }
}
```

#### `api/ConversationRecordController.java`

```java
package com.example.agentic.persistence.api;

import com.example.agentic.persistence.entity.ConversationEntity;
import com.example.agentic.persistence.entity.MessageEntity;
import com.example.agentic.persistence.service.ConversationStorageService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationRecordController {

    private final ConversationStorageService storageService;

    public ConversationRecordController(ConversationStorageService storageService) {
        this.storageService = storageService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationEntity create(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-User-Id") @NotBlank String userId,
            @Valid @RequestBody CreateConversationRequest request
    ) {
        return storageService.createConversation(tenantId, userId, request.title());
    }

    @GetMapping("/{conversationId}/messages")
    public List<MessageEntity> listMessages(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @PathVariable UUID conversationId
    ) {
        return storageService.getMessages(tenantId, conversationId);
    }

    public record CreateConversationRequest(@NotBlank String title) {
    }
}
```

---

## 7. Windows Commands (Command Prompt & PowerShell)

### Start PostgreSQL Locally via Docker & Run App (Command Prompt)

```bat
docker run --name agentic-pg -e POSTGRES_DB=agentic_db -e POSTGRES_USER=agentic_app -e POSTGRES_PASSWORD=change_me_local -p 5432:5432 -d postgres:16
mvn spring-boot:run
```

### Verify Flyway History & Create a Conversation (PowerShell)

```powershell
docker exec agentic-pg psql -U agentic_app -d agentic_db -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;"

docker exec agentic-pg psql -U agentic_app -d agentic_db -c "\di idx_*"

curl.exe -s -X POST "http://localhost:8080/api/v1/conversations" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -H "X-User-Id: user-101" -d "{\"title\":\"Q4 Wholesale Reorder\"}"
```

---

## 8. Expected Output

```text
 version |        description        | success
---------+---------------------------+---------
 1       | init agentic schema       | t
 2       | add indexes and retention | t
```

```text
                   List of relations
 Schema |               Name                | Type  |   Owner
--------+-----------------------------------+-------+-------------
 public | idx_agent_runs_active_status      | index | agentic_app
 public | idx_agent_runs_retention          | index | agentic_app
 public | idx_agent_runs_tenant_conv_status | index | agentic_app
 public | idx_chunks_tenant_doc_version     | index | agentic_app
 public | idx_conversations_retention       | index | agentic_app
 public | idx_conversations_tenant_status   | index | agentic_app
 public | idx_documents_retention           | index | agentic_app
 public | idx_documents_tenant_status       | index | agentic_app
 public | idx_messages_tenant_conversation  | index | agentic_app
 public | idx_tool_exec_tenant_run          | index | agentic_app
```

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "tenantId": "tenant-alpha",
  "userId": "user-101",
  "title": "Q4 Wholesale Reorder",
  "status": "ACTIVE",
  "createdAt": "2026-12-26T07:10:00Z",
  "updatedAt": "2026-12-26T07:10:00Z",
  "retentionUntil": "2027-03-26T07:10:00Z"
}
```

---

## 9. Tests

### `ConversationStorageServiceTest.java`

```java
package com.example.agentic.persistence.service;

import com.example.agentic.persistence.entity.ConversationEntity;
import com.example.agentic.persistence.entity.MessageEntity;
import com.example.agentic.persistence.repository.ConversationRepository;
import com.example.agentic.persistence.repository.MessageRepository;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConversationStorageServiceTest {

    @Mock
    private ConversationRepository conversationRepository;

    @Mock
    private MessageRepository messageRepository;

    @Test
    void blocksCrossTenantMessageRead() {
        UUID conversationId = UUID.randomUUID();
        when(conversationRepository.findByIdAndTenantId(conversationId, "tenant-beta"))
                .thenReturn(Optional.empty());

        ConversationStorageService service = new ConversationStorageService(
                conversationRepository, messageRepository, 90);

        assertThatThrownBy(() -> service.getMessages("tenant-beta", conversationId))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("tenant");
        verify(messageRepository, never())
                .findByTenantIdAndConversationIdOrderByCreatedAtAsc(any(), any());
    }

    @Test
    void appendsMessageWhenTenantOwnsConversation() {
        UUID conversationId = UUID.randomUUID();
        ConversationEntity conv = new ConversationEntity(
                conversationId, "tenant-alpha", "u1", "Order help", "ACTIVE",
                Instant.now(), Instant.now().plusSeconds(86400));
        when(conversationRepository.findByIdAndTenantId(conversationId, "tenant-alpha"))
                .thenReturn(Optional.of(conv));
        when(messageRepository.save(any(MessageEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        ConversationStorageService service = new ConversationStorageService(
                conversationRepository, messageRepository, 90);

        MessageEntity saved = service.appendMessage(
                "tenant-alpha", conversationId, "USER", "Check oil stock", 4);

        assertThat(saved.getTenantId()).isEqualTo("tenant-alpha");
        assertThat(saved.getConversationId()).isEqualTo(conversationId);
        ArgumentCaptor<MessageEntity> captor = ArgumentCaptor.forClass(MessageEntity.class);
        verify(messageRepository).save(captor.capture());
        assertThat(captor.getValue().getTokenCount()).isEqualTo(4);
    }

    @Test
    void retentionPurgeDeletesOnlyBatchOfExpiredTenantRows() {
        Instant now = Instant.parse("2026-12-26T07:00:00Z");
        ConversationEntity expired = new ConversationEntity(
                UUID.randomUUID(), "tenant-alpha", "u1", "Old", "ARCHIVED",
                now.minusSeconds(10000), now.minusSeconds(10));
        when(conversationRepository.findByTenantIdAndRetentionUntilBefore(
                "tenant-alpha", now, PageRequest.of(0, 500)))
                .thenReturn(List.of(expired));

        RetentionCleanupService cleanupService = new RetentionCleanupService(conversationRepository, 500);
        int deleted = cleanupService.purgeExpiredConversations("tenant-alpha", now);

        assertThat(deleted).isEqualTo(1);
        verify(conversationRepository).deleteAllInBatch(List.of(expired));
    }
}
```

### `ConversationRecordControllerTest.java`

```java
package com.example.agentic.persistence.api;

import com.example.agentic.persistence.entity.ConversationEntity;
import com.example.agentic.persistence.service.ConversationStorageService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ConversationRecordController.class)
class ConversationRecordControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ConversationStorageService storageService;

    @Test
    void createsConversationWithTenantAndUserHeaders() throws Exception {
        UUID id = UUID.randomUUID();
        when(storageService.createConversation("tenant-alpha", "user-1", "Invoice Q4"))
                .thenReturn(new ConversationEntity(
                        id, "tenant-alpha", "user-1", "Invoice Q4", "ACTIVE",
                        Instant.parse("2026-12-26T07:00:00Z"),
                        Instant.parse("2027-03-26T07:00:00Z")));

        mockMvc.perform(post("/api/v1/conversations")
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-User-Id", "user-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Invoice Q4\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tenantId").value("tenant-alpha"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }
}
```

---

## 10. Common Errors & Debugging

1. **`Unsupported Database: PostgreSQL` during Flyway startup:**  
   Spring Boot `3.5.16` ships Flyway 10+, which requires `org.flywaydb:flyway-database-postgresql` alongside `flyway-core`. Add it to `pom.xml`.
2. **`Validate failed: Migration checksum mismatch for migration version 1`:**  
   Someone edited `V1__init_agentic_schema.sql` after it ran. Never edit already-applied migrations — create `V3__...sql` instead.
3. **`Schema-validation: missing column [retention_until]`:**  
   Either `V2__add_indexes_and_retention.sql` did not run or the JPA entity field name differs from SQL. Check `flyway_schema_history` and `@Column(name = "...")`.
4. **Slow `SELECT * FROM agent_runs WHERE tenant_id = ? AND status = 'QUEUED'`:**  
   A single-column index on `status` alone scans all tenants. Keep `tenant_id` as the leading column and use the partial index `idx_agent_runs_active_status`.

---

## 11. Production Considerations & Engineering Rules

| Aspect | Day 47 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Tenant isolation | Repository `tenantId` filters + composite indexes | Add PostgreSQL Row-Level Security (RLS) policies |
| Retention purge | Batched `deleteAllInBatch` per tenant | Schedule off-peak job + archive audit rows to cold object storage before purge |
| Sensitive tool args | Stores `args_hash` (SHA-256) only | Never store bearer tokens, passwords, or full card/PAN fields in `messages` or `tool_executions` |
| Schema migrations | Flyway `V1` and `V2` with `ddl-auto: validate` | Add PostgreSQL Testcontainers integration test in CI executing every migration |

**Engineering rules applied today:**
- **Rule 3 (Enforce isolation in backend code):** Every repository method requires `tenantId`; no `findById(id)` exposed to controllers.
- **Rule 4 (Idempotency):** `uq_agent_runs_tenant_idem UNIQUE (tenant_id, idempotency_key)` prevents duplicate runs on retries.
- **Rule 8 (Never log/store secrets):** `tool_executions` stores `args_hash` instead of raw sensitive payloads.
- **Rule 11 (Separate dev vs prod):** `ddl-auto: validate` + Flyway replace prototype `ddl-auto: update` / H2.

---

## 12. Real-World Example

A multi-tenant wholesale distributor platform serves 150 distributor companies sharing one PostgreSQL cluster. When Distributor #12 asks *"Why did the AI suggest reducing SKU-OIL-1L order qty?"*, support queries `agent_runs` → `tool_executions` by `(tenant_id, agent_run_id)` in under 3 ms via `idx_tool_exec_tenant_run`. When Distributor #44 closes its account, `RetentionCleanupService` deletes expired conversations and documents in safe 500-row batches without impacting any other tenant.

---

## 13. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Review why `tenant_id`, `conversation_id`, `status`, and `retention_until` belong on core agent tables.
2. **10 min — Architecture:** Trace the ER diagram from `conversations` → `agent_runs` → `tool_executions`.
3. **35 min — Coding:** Add Flyway migrations `V1` and `V2`, entities, repositories, and `RetentionCleanupService`.
4. **10 min — Testing:** Start PostgreSQL in Docker, verify `flyway_schema_history`, and run `mvn test`.
5. **10 min — Notes:** Write down the exact index column order rule for tenant-scoped queries.

**Assignment:** Add `DocumentEntity` and `DocumentRepository` mapped to `documents` with `findByTenantIdAndStatusOrderByUpdatedAtDesc(String tenantId, String status)` and write a unit test asserting Tenant B cannot look up Tenant A's document.

### Definition of Done
- [ ] `V1__init_agentic_schema.sql` and `V2__add_indexes_and_retention.sql` apply cleanly on PostgreSQL.
- [ ] `spring.jpa.hibernate.ddl-auto` is set to `validate` and `open-in-view` is `false`.
- [ ] Composite indexes lead with `tenant_id`, plus partial index exists on active `agent_runs`.
- [ ] `ConversationStorageServiceTest` passes cross-tenant block and retention batch tests.
- [ ] Changes committed to Git.

---

## 14. Interview Questions

1. **Why should `tenant_id` come first in composite indexes for multi-tenant AI tables?**
   - B-Tree indexes filter left-to-right; leading with `tenant_id` instantly narrows scans to one tenant's slice before matching `conversation_id`, `status`, or timestamps.
2. **Why add a partial index on `agent_runs` for `status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL')`?**
   - Over 95% of historical runs are `SUCCEEDED` or `FAILED`. A partial index stays small in RAM and makes worker polling consistently fast.
3. **Why store `args_hash` instead of raw tool arguments in `tool_executions`?**
   - Raw arguments may contain PII, credentials, or confidential prices. Hashing provides forensic correlation without duplicating sensitive data across audit tables.
4. **Why is `ddl-auto: validate` + Flyway preferred over `ddl-auto: update` in production?**
   - Flyway gives deterministic, versioned, checksum-verified migrations including constraints and partial indexes, whereas `ddl-auto: update` cannot safely handle complex migrations or roll-forwards.
5. **Why delete expired records in bounded batches instead of a single `DELETE FROM conversations WHERE retention_until < NOW()`?**
   - One massive delete acquires long row locks, bloats PostgreSQL WAL/replication lag, and degrades live traffic. Batched deletes keep lock duration tiny and predictable.
