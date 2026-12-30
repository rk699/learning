# Day 51 — Transactions, Transactional Outbox, Sagas, and Compensation

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 51 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| PostgreSQL / JPA \| Maven |
| **Deliverable** | Transactional Outbox (`invoice_drafts` + `outbox_events` saved atomically without holding a DB tx open during LLM calls), `@Scheduled` outbox poller with retry cap, idempotent event consumer, and a 3-step Saga with compensation (`releaseStock`) |
| **Navigation** | [← Prev: Day 50](./day-50-async-ai-jobs.md) · [Index](../README.md) · [Next: Day 52 →](./day-52-authentication-and-authorization.md) |

---

## 1. Concept

One of the fastest ways to take down a Spring Boot + AI service in production is putting `@Transactional` on a method that calls an LLM:

```java
// ANTI-PATTERN — DO NOT DO THIS!
@Transactional
public InvoiceDraft createWithSummary(OrderRequest req) {
    InvoiceDraft draft = repo.save(new Draft(req));
    String summary = ollamaClient.chat("Summarize this order"); // holds DB connection for 4-15 seconds!
    draft.setSummary(summary);
    return draft;
}
```

With HikariCP's default pool of **10 connections**, just **10 concurrent LLM requests** exhaust the entire database pool! Every unrelated login, stock read, and health check stalls and crashes with `SQLTransientConnectionException: Connection is not available`.

The second classic failure is the **dual-write bug**: saving to PostgreSQL *and* publishing a Kafka event directly in the same method. If the DB commits and Kafka fails (or JVM crashes between the two lines), downstream AI indexing never hears about the new order or document.

Three enterprise patterns fix both problems:
1. **Short transactions + zero LLM inside `@Transactional`:** Commit business state in 3–5 ms. Call LLMs *outside* any database transaction.
2. **Transactional Outbox:** Inside one fast `@Transactional` method, save the business row (`invoice_drafts`) **and** an `outbox_events` row atomically. A separate `@Scheduled` poller reads `PENDING` outbox rows, publishes to the message broker, and marks them `SENT`.
3. **Saga + Compensation:** Across multi-step AI workflows or microservices (e.g., *Reserve stock → Generate AI quote summary → Finalize draft*), execute each step independently and trigger explicit **compensating actions** (`releaseStock`) if a later step fails!

**Hinglish intuition:** *`@Transactional` ke andar LLM call karna waisa hi hai jaise ATM booth ke andar ghus ke 15 minute novel padhna — peeche puri line jam ho jaati hai! DB transaction ko 5 ms mein khatam karo: order draft aur `outbox_events` ki parchi ek saath save karke bahar niklo. Baad mein `@Scheduled` postman aaram se outbox parchi utha ke Kafka pe bhej dega. Aur agar multi-step workflow beech mein fail ho jaye, Saga pattern compensation chala ke (e.g., reserved stock release karke) system ko clean state mein wapas laata hai!*

---

## 2. Internals (Under the Hood)

1. **HikariCP connection starvation math:** If each `@Transactional` method holds a connection for `4,000 ms`, a pool of 10 connections maxes out at `10 / 4.0 = 2.5 req/sec`! Keeping DB transactions at `5 ms` raises theoretical throughput to `2,000 req/sec` while LLM calls run outside connections.
2. **Keep `spring.jpa.open-in-view: false`:** Even if your service has no `@Transactional` on the controller, Boot's default `open-in-view: true` keeps a JDBC connection borrowed for the entire HTTP request lifecycle! Disabling it is mandatory for AI services.
3. **At-least-once outbox polling + multi-pod locking:** If the poller publishes to Kafka and crashes before updating `outbox_events.status = 'SENT'`, it publishes again on retry. That is why consumers **must** deduplicate via `processed_events` (`event_id` PK). On multiple PostgreSQL pods, select pending rows with `FOR UPDATE SKIP LOCKED` so two pods never grab the same row simultaneously.
4. **Compensation is semantic rollback, not DB rollback:** You cannot run SQL `ROLLBACK` on an already-committed inventory reservation or sent email. A Saga compensation writes a *new* forward operation (`releaseStock(reservationId)`) tagged with the same `sagaId` and idempotency key.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    API["POST /api/v1/invoice-drafts"] --> Tx["Fast @Transactional (5 ms)"]
    Tx --> Drafts["invoice_drafts table"]
    Tx --> Outbox["outbox_events table (status=PENDING)"]
    Poller["@Scheduled OutboxPublisher (No LLM)"] --> Outbox
    Poller -->|"Publish"| Broker["EventPublisher / Kafka"]
    Broker --> Consumer["IdempotentEventConsumer (processed_events PK)"]
    Consumer --> LLM["LLM Summary Worker (Outside Any DB Tx)"]
```

```mermaid
sequenceDiagram
    participant Saga as OrderSagaService
    participant Inv as StockReservationPort
    participant LLM as QuoteSummaryLlmPort (Outside Tx)
    participant DB as InvoiceDraftRepository

    Saga->>Inv: 1. reserveStock(sku, qty)
    Inv-->>Saga: reservationId
    Saga->>LLM: 2. summarizeTerms(sku, qty) [No DB Tx Open]
    alt LLM succeeds
        LLM-->>Saga: summaryText
        Saga->>DB: 3. saveFinalDraft (fast tx)
        DB-->>Saga: COMMITTED
    else LLM or DB fails
        LLM-->>Saga: Timeout / Error
        Saga->>Inv: COMPENSATE: releaseStock(reservationId)
        Inv-->>Saga: RELEASED
    end
```

### Package Tree Diff (`com.example.agentic.transactions`)

```text
src/main/resources/db/migration/
└── V3__outbox_and_processed_events.sql

src/main/java/com/example/agentic/transactions/
├── entity/
│   ├── InvoiceDraftEntity.java
│   ├── OutboxEventEntity.java
│   └── ProcessedEventEntity.java
├── repository/
│   ├── InvoiceDraftRepository.java
│   ├── OutboxEventRepository.java
│   └── ProcessedEventRepository.java
├── service/
│   ├── EventBrokerClient.java
│   ├── LoggingEventBrokerClient.java
│   ├── InvoiceDraftService.java
│   ├── OutboxPublisher.java
│   ├── IdempotentOutboxConsumer.java
│   ├── StockReservationPort.java
│   ├── QuoteSummaryLlmPort.java
│   └── OrderQuoteSagaService.java
└── api/
    └── InvoiceDraftController.java
```

---

## 4. Dependencies & Configuration

Uses `spring-boot-starter-data-jpa`, `spring-boot-starter-web`, `spring-boot-starter-validation`, `flyway-core`, `flyway-database-postgresql`, `postgresql` (runtime), and `h2` (test). Enable scheduling with `@EnableScheduling` on your Spring Boot config/application class.

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-transactions
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: validate
  datasource:
    hikari:
      maximum-pool-size: 10
      connection-timeout: 3000

app:
  outbox:
    poll-interval-ms: 5000
    batch-size: 50
    max-attempts: 5
```

---

## 5. SQL Migration — `V3__outbox_and_processed_events.sql`

```sql
CREATE TABLE invoice_drafts (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    sku             VARCHAR(40) NOT NULL,
    quantity        INT NOT NULL CHECK (quantity > 0),
    status          VARCHAR(24) NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    aggregate_type  VARCHAR(64) NOT NULL,
    aggregate_id    UUID NOT NULL,
    event_type      VARCHAR(80) NOT NULL,
    payload_json    TEXT NOT NULL,
    status          VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'SENT', 'DEAD')),
    attempt_count   INT NOT NULL DEFAULT 0,
    last_error      VARCHAR(500),
    created_at      TIMESTAMPTZ NOT NULL,
    sent_at         TIMESTAMPTZ
);

CREATE INDEX idx_outbox_pending
    ON outbox_events (status, created_at ASC)
    WHERE status = 'PENDING';

CREATE TABLE processed_events (
    event_id        UUID PRIMARY KEY,
    tenant_id       VARCHAR(64) NOT NULL,
    processed_at    TIMESTAMPTZ NOT NULL
);
```

---

## 6. Complete Runnable Java 17 + Spring Boot Code

### Entities

```java
package com.example.agentic.transactions.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "invoice_drafts")
public class InvoiceDraftEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "sku", nullable = false, length = 40)
    private String sku;

    @Column(name = "quantity", nullable = false)
    private int quantity;

    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected InvoiceDraftEntity() {
    }

    public InvoiceDraftEntity(UUID id, String tenantId, String sku, int quantity, String status, Instant createdAt) {
        this.id = id;
        this.tenantId = tenantId;
        this.sku = sku;
        this.quantity = quantity;
        this.status = status;
        this.createdAt = createdAt;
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
}
```

```java
package com.example.agentic.transactions.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "outbox_events")
public class OutboxEventEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "aggregate_type", nullable = false, length = 64)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false)
    private UUID aggregateId;

    @Column(name = "event_type", nullable = false, length = 80)
    private String eventType;

    @Column(name = "payload_json", nullable = false)
    private String payloadJson;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "sent_at")
    private Instant sentAt;

    protected OutboxEventEntity() {
    }

    public OutboxEventEntity(
            UUID id,
            String tenantId,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            String payloadJson,
            Instant createdAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.payloadJson = payloadJson;
        this.status = "PENDING";
        this.attemptCount = 0;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public String getStatus() {
        return status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public void markSent(Instant now) {
        this.status = "SENT";
        this.sentAt = now;
        this.lastError = null;
    }

    public void recordFailure(String error, int maxAttempts) {
        this.attemptCount = this.attemptCount + 1;
        this.lastError = error == null ? "Unknown error" : error.substring(0, Math.min(error.length(), 490));
        if (this.attemptCount >= maxAttempts) {
            this.status = "DEAD";
        }
    }
}
```

```java
package com.example.agentic.transactions.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "processed_events")
public class ProcessedEventEntity {

    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedEventEntity() {
    }

    public ProcessedEventEntity(UUID eventId, String tenantId, Instant processedAt) {
        this.eventId = eventId;
        this.tenantId = tenantId;
        this.processedAt = processedAt;
    }

    public UUID getEventId() {
        return eventId;
    }
}
```

### Repositories

```java
package com.example.agentic.transactions.repository;

import com.example.agentic.transactions.entity.InvoiceDraftEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InvoiceDraftRepository extends JpaRepository<InvoiceDraftEntity, UUID> {
}
```

```java
package com.example.agentic.transactions.repository;

import com.example.agentic.transactions.entity.OutboxEventEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    List<OutboxEventEntity> findByStatusOrderByCreatedAtAsc(String status, Pageable pageable);
}
```

```java
package com.example.agentic.transactions.repository;

import com.example.agentic.transactions.entity.ProcessedEventEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEventEntity, UUID> {
}
```

### Services & Ports

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.entity.OutboxEventEntity;

public interface EventBrokerClient {

    void publish(OutboxEventEntity event);
}
```

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.entity.OutboxEventEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class LoggingEventBrokerClient implements EventBrokerClient {

    private static final Logger log = LoggerFactory.getLogger(LoggingEventBrokerClient.class);

    @Override
    public void publish(OutboxEventEntity event) {
        // Swap for KafkaTemplate.send(topic, key, payload).get() in production (Day 49)
        log.info("broker_publish eventId={} tenantId={} eventType={}",
                event.getId(), event.getTenantId(), event.getEventType());
    }
}
```

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.entity.InvoiceDraftEntity;
import com.example.agentic.transactions.entity.OutboxEventEntity;
import com.example.agentic.transactions.repository.InvoiceDraftRepository;
import com.example.agentic.transactions.repository.OutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InvoiceDraftService {

    private final InvoiceDraftRepository draftRepository;
    private final OutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public InvoiceDraftService(
            InvoiceDraftRepository draftRepository,
            OutboxEventRepository outboxRepository,
            ObjectMapper objectMapper
    ) {
        this.draftRepository = draftRepository;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * Commits business row + outbox event atomically in milliseconds.
     * NEVER call an LLM or external HTTP API inside this @Transactional method!
     */
    @Transactional
    public DraftCreationResult createDraftWithOutbox(String tenantId, String sku, int quantity) {
        Instant now = Instant.now();
        UUID draftId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();

        InvoiceDraftEntity draft = new InvoiceDraftEntity(
                draftId, tenantId, sku, quantity, "DRAFT_PENDING_AI_SUMMARY", now);
        draftRepository.save(draft);

        String payload = serializePayload(draftId, tenantId, sku, quantity);
        OutboxEventEntity event = new OutboxEventEntity(
                eventId,
                tenantId,
                "INVOICE_DRAFT",
                draftId,
                "InvoiceDraftCreated",
                payload,
                now
        );
        outboxRepository.save(event);

        return new DraftCreationResult(draftId, eventId, draft.getStatus());
    }

    private String serializePayload(UUID draftId, String tenantId, String sku, int quantity) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "draftId", draftId.toString(),
                    "tenantId", tenantId,
                    "sku", sku,
                    "quantity", quantity
            ));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload", ex);
        }
    }

    public record DraftCreationResult(UUID draftId, UUID outboxEventId, String status) {
    }
}
```

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.entity.OutboxEventEntity;
import com.example.agentic.transactions.repository.OutboxEventRepository;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository outboxRepository;
    private final EventBrokerClient brokerClient;
    private final int batchSize;
    private final int maxAttempts;

    public OutboxPublisher(
            OutboxEventRepository outboxRepository,
            EventBrokerClient brokerClient,
            @Value("${app.outbox.batch-size:50}") int batchSize,
            @Value("${app.outbox.max-attempts:5}") int maxAttempts
    ) {
        this.outboxRepository = outboxRepository;
        this.brokerClient = brokerClient;
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:5000}")
    @Transactional
    public int publishPendingEvents() {
        List<OutboxEventEntity> pending = outboxRepository.findByStatusOrderByCreatedAtAsc(
                "PENDING", PageRequest.of(0, batchSize));
        int publishedCount = 0;
        for (OutboxEventEntity event : pending) {
            try {
                brokerClient.publish(event);
                event.markSent(Instant.now());
                publishedCount++;
            } catch (RuntimeException ex) {
                event.recordFailure(ex.getMessage(), maxAttempts);
                log.warn("outbox_publish_retry eventId={} attempts={} status={}",
                        event.getId(), event.getAttemptCount(), event.getStatus());
            }
            outboxRepository.save(event);
        }
        return publishedCount;
    }
}
```

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.entity.ProcessedEventEntity;
import com.example.agentic.transactions.repository.ProcessedEventRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdempotentOutboxConsumer {

    private final ProcessedEventRepository processedRepository;

    public IdempotentOutboxConsumer(ProcessedEventRepository processedRepository) {
        this.processedRepository = processedRepository;
    }

    @Transactional
    public boolean markProcessedIfNew(UUID eventId, String tenantId) {
        if (processedRepository.existsById(eventId)) {
            return false;
        }
        processedRepository.save(new ProcessedEventEntity(eventId, tenantId, Instant.now()));
        return true;
    }
}
```

### Saga + Compensation

```java
package com.example.agentic.transactions.service;

public interface StockReservationPort {

    String reserve(String tenantId, String sku, int quantity);

    void release(String tenantId, String reservationId);
}
```

```java
package com.example.agentic.transactions.service;

public interface QuoteSummaryLlmPort {

    String summarize(String sku, int quantity);
}
```

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.service.InvoiceDraftService.DraftCreationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class OrderQuoteSagaService {

    private static final Logger log = LoggerFactory.getLogger(OrderQuoteSagaService.class);

    private final StockReservationPort stockPort;
    private final QuoteSummaryLlmPort llmPort;
    private final InvoiceDraftService draftService;

    public OrderQuoteSagaService(
            StockReservationPort stockPort,
            QuoteSummaryLlmPort llmPort,
            InvoiceDraftService draftService
    ) {
        this.stockPort = stockPort;
        this.llmPort = llmPort;
        this.draftService = draftService;
    }

    /**
     * Intentionally NOT @Transactional: each step commits independently so slow LLM work
     * never holds a database connection open.
     */
    public SagaResult execute(String tenantId, String sku, int quantity) {
        String reservationId = stockPort.reserve(tenantId, sku, quantity);
        try {
            // Step 2: Slow LLM inference happens completely outside DB transaction
            String summary = llmPort.summarize(sku, quantity);
            // Step 3: Fast atomic DB commit (draft + outbox)
            DraftCreationResult draft = draftService.createDraftWithOutbox(tenantId, sku, quantity);
            return new SagaResult("COMPLETED", reservationId, draft.draftId().toString(), summary);
        } catch (RuntimeException ex) {
            log.warn("saga_compensating tenantId={} reservationId={} reason={}",
                    tenantId, reservationId, ex.getMessage());
            stockPort.release(tenantId, reservationId);
            return new SagaResult("COMPENSATED", reservationId, null, "Rolled back reservation: " + ex.getMessage());
        }
    }

    public record SagaResult(String outcome, String reservationId, String draftId, String message) {
    }
}
```

### `api/InvoiceDraftController.java`

```java
package com.example.agentic.transactions.api;

import com.example.agentic.transactions.service.InvoiceDraftService;
import com.example.agentic.transactions.service.InvoiceDraftService.DraftCreationResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/invoice-drafts")
public class InvoiceDraftController {

    private final InvoiceDraftService draftService;

    public InvoiceDraftController(InvoiceDraftService draftService) {
        this.draftService = draftService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DraftCreationResult create(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @Valid @RequestBody CreateDraftRequest request
    ) {
        return draftService.createDraftWithOutbox(tenantId, request.sku(), request.quantity());
    }

    public record CreateDraftRequest(@NotBlank String sku, @Min(1) int quantity) {
    }
}
```

---

## 7. Windows Commands (Command Prompt & PowerShell)

```powershell
# Create invoice draft + outbox row atomically
curl.exe -s -X POST "http://localhost:8080/api/v1/invoice-drafts" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -d "{\"sku\":\"SKU-OIL-1L\",\"quantity\":50}"

# Verify both tables in PostgreSQL (if running Day 47 container)
docker exec agentic-pg psql -U agentic_app -d agentic_db -c "SELECT id, event_type, status, attempt_count FROM outbox_events ORDER BY created_at DESC LIMIT 5;"
```

---

## 8. Expected Output

```json
{
  "draftId": "9a1f2c3d-1111-4444-8888-000011112222",
  "outboxEventId": "b72e4d5f-2222-4444-9999-111122223333",
  "status": "DRAFT_PENDING_AI_SUMMARY"
}
```

Poller log (~5 seconds later):
```text
broker_publish eventId=b72e4d5f-2222-4444-9999-111122223333 tenantId=tenant-alpha eventType=InvoiceDraftCreated
```

PostgreSQL verification:
```text
                  id                  |     event_type      | status | attempt_count
--------------------------------------+---------------------+--------+---------------
 b72e4d5f-2222-4444-9999-111122223333 | InvoiceDraftCreated | SENT   |             0
```

---

## 9. Tests

### `OutboxAndSagaTest.java`

```java
package com.example.agentic.transactions.service;

import com.example.agentic.transactions.entity.OutboxEventEntity;
import com.example.agentic.transactions.entity.ProcessedEventEntity;
import com.example.agentic.transactions.repository.InvoiceDraftRepository;
import com.example.agentic.transactions.repository.OutboxEventRepository;
import com.example.agentic.transactions.repository.ProcessedEventRepository;
import com.example.agentic.transactions.service.InvoiceDraftService.DraftCreationResult;
import com.example.agentic.transactions.service.OrderQuoteSagaService.SagaResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxAndSagaTest {

    @Mock
    private InvoiceDraftRepository draftRepository;
    @Mock
    private OutboxEventRepository outboxRepository;
    @Mock
    private ProcessedEventRepository processedRepository;
    @Mock
    private EventBrokerClient brokerClient;
    @Mock
    private StockReservationPort stockPort;
    @Mock
    private QuoteSummaryLlmPort llmPort;

    @Test
    void savesDraftAndPendingOutboxEventAtomically() {
        InvoiceDraftService service = new InvoiceDraftService(draftRepository, outboxRepository, new ObjectMapper());
        DraftCreationResult result = service.createDraftWithOutbox("tenant-alpha", "SKU-OIL-1L", 50);

        assertThat(result.status()).isEqualTo("DRAFT_PENDING_AI_SUMMARY");
        verify(draftRepository).save(any());
        ArgumentCaptor<OutboxEventEntity> captor = ArgumentCaptor.forClass(OutboxEventEntity.class);
        verify(outboxRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("PENDING");
        assertThat(captor.getValue().getEventType()).isEqualTo("InvoiceDraftCreated");
    }

    @Test
    void outboxPollerMarksSentOnSuccessAndDeadAfterMaxAttempts() {
        OutboxEventEntity okEvent = new OutboxEventEntity(
                UUID.randomUUID(), "tenant-alpha", "INVOICE_DRAFT", UUID.randomUUID(),
                "InvoiceDraftCreated", "{}", Instant.now());
        OutboxEventEntity failingEvent = new OutboxEventEntity(
                UUID.randomUUID(), "tenant-alpha", "INVOICE_DRAFT", UUID.randomUUID(),
                "InvoiceDraftCreated", "{}", Instant.now());

        when(outboxRepository.findByStatusOrderByCreatedAtAsc("PENDING", PageRequest.of(0, 50)))
                .thenReturn(List.of(okEvent, failingEvent));
        doThrow(new RuntimeException("Kafka unavailable")).when(brokerClient).publish(failingEvent);

        OutboxPublisher publisher = new OutboxPublisher(outboxRepository, brokerClient, 50, 1);
        int sent = publisher.publishPendingEvents();

        assertThat(sent).isEqualTo(1);
        assertThat(okEvent.getStatus()).isEqualTo("SENT");
        assertThat(failingEvent.getStatus()).isEqualTo("DEAD");
        assertThat(failingEvent.getAttemptCount()).isEqualTo(1);
    }

    @Test
    void idempotentConsumerSkipsDuplicateEventId() {
        UUID eventId = UUID.randomUUID();
        when(processedRepository.existsById(eventId)).thenReturn(false).thenReturn(true);

        IdempotentOutboxConsumer consumer = new IdempotentOutboxConsumer(processedRepository);
        assertThat(consumer.markProcessedIfNew(eventId, "tenant-alpha")).isTrue();
        assertThat(consumer.markProcessedIfNew(eventId, "tenant-alpha")).isFalse();
        verify(processedRepository).save(any(ProcessedEventEntity.class));
    }

    @Test
    void sagaCompensatesStockReservationWhenLlmFails() {
        when(stockPort.reserve("tenant-alpha", "SKU-OIL-1L", 50)).thenReturn("RES-701");
        when(llmPort.summarize("SKU-OIL-1L", 50)).thenThrow(new RuntimeException("Ollama timeout"));
        InvoiceDraftService draftService = new InvoiceDraftService(draftRepository, outboxRepository, new ObjectMapper());
        OrderQuoteSagaService saga = new OrderQuoteSagaService(stockPort, llmPort, draftService);

        SagaResult result = saga.execute("tenant-alpha", "SKU-OIL-1L", 50);

        assertThat(result.outcome()).isEqualTo("COMPENSATED");
        verify(stockPort).release("tenant-alpha", "RES-701");
        verify(draftRepository, never()).save(any());
    }
}
```

---

## 10. Common Errors & Debugging

1. **HikariCP pool exhaustion (`Connection is not available, request timed out after 3000ms`):**  
   Check for `@Transactional` wrapping slow `RestClient`, Ollama, or Kafka calls, and confirm `spring.jpa.open-in-view: false`.
2. **Duplicate outbox delivery in multi-pod Kubernetes:**  
   Plain `SELECT ... WHERE status = 'PENDING'` lets two pods pick the same row. Use PostgreSQL `SELECT ... WHERE status = 'PENDING' ORDER BY created_at LIMIT 50 FOR UPDATE SKIP LOCKED` in production, AND keep consumers idempotent!
3. **Dual-write silent loss:**  
   Calling `kafkaTemplate.send()` right after `draftRepository.save()` drops events whenever the broker is down or the JVM restarts between statements. Write to `outbox_events` in the same DB tx instead.
4. **Outbox table growing forever:**  
   Schedule a retention purge deleting `SENT` rows older than 7–30 days in batches (same pattern as Day 47!).

---

## 11. Production Considerations & Engineering Rules

| Aspect | Day 51 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Outbox polling | JPA `findByStatusOrderByCreatedAtAsc` | PostgreSQL native query with `FOR UPDATE SKIP LOCKED` or Debezium CDC |
| Broker adapter | `LoggingEventBrokerClient` | `KafkaTemplate` with `acks=all` (Day 49) |
| Dead events | `status = 'DEAD'` after `maxAttempts` | Alert ops + audited requeue endpoint |
| Compensation | `stockPort.release` on failure | Make `release(reservationId)` idempotent with its own retry/outbox if remote call fails |

**Engineering rules applied today:**
- **Rule 1 (Backend owns consistency):** Stock reservations, drafts, and compensations live in deterministic Java + DB transactions, never prompt promises.
- **Rule 4 (Idempotency):** `processed_events` PK deduplicates replayed outbox deliveries.
- **Rule 6 (Bounded retries):** `maxAttempts` stops infinite polling loops by marking rows `DEAD`.

---

## 12. Real-World Example

On a B2B wholesale billing platform, confirming a credit quote reserves 50 cartons of cooking oil, asks `qwen3:4b` for a dealer-friendly WhatsApp summary, and publishes an `InvoiceDraftCreated` event to Kafka for downstream PDF generation. Because the LLM runs **outside** `@Transactional`, HikariCP stays at <10% utilization even when Ollama takes 8 seconds per summary. When Ollama restarts mid-request, the Saga calls `release("RES-701")` so those 50 cartons immediately return to sellable stock for other buyers.

---

## 13. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Memorize why LLM calls never sit inside `@Transactional`.
2. **10 min — Architecture:** Trace the Outbox flow and Saga compensation sequence diagram.
3. **35 min — Coding:** Build `InvoiceDraftService`, `OutboxPublisher`, `IdempotentOutboxConsumer`, and `OrderQuoteSagaService`.
4. **10 min — Testing:** Run `OutboxAndSagaTest` with `mvn test`.
5. **10 min — Notes:** Audit one existing service at work for accidental external HTTP calls inside `@Transactional`.

**Assignment:** Add a `requeueDeadEvent(UUID eventId)` method in `OutboxPublisher` that resets a `DEAD` event back to `PENDING` with `attemptCount = 0` and verify it in a unit test.

### Definition of Done
- [ ] No LLM or HTTP call runs inside any `@Transactional` method.
- [ ] Business row (`invoice_drafts`) and `outbox_events` save atomically in one transaction.
- [ ] `OutboxPublisher` transitions rows to `SENT` or `DEAD` after `maxAttempts`.
- [ ] Saga triggers `release` compensation on downstream failure.
- [ ] All tests pass offline with `mvn test`.
- [ ] Changes committed to Git.

---

## 14. Interview Questions

1. **Why must you NEVER run an LLM call inside a Spring `@Transactional` method?**
   - It pins a JDBC connection from HikariCP for seconds while waiting on network/GPU inference, quickly exhausting the connection pool and crashing unrelated endpoints.
2. **What problem does the Transactional Outbox pattern solve?**
   - It eliminates the dual-write inconsistency between PostgreSQL and Kafka by committing domain state and the outgoing event row in one atomic local transaction.
3. **Why do outbox consumers still need idempotency?**
   - If the poller publishes to Kafka and crashes before updating `status = 'SENT'`, it republishes the same event on the next poll (at-least-once delivery).
4. **How do you stop two pods from publishing the same outbox row simultaneously?**
   - Use PostgreSQL `FOR UPDATE SKIP LOCKED` inside the polling query (or use CDC tools like Debezium).
5. **What is the difference between a DB rollback and a Saga compensation?**
   - A DB rollback undoes uncommitted changes inside one database. A Saga compensation executes a new business action (like `releaseStock`) to semantically undo a previously committed step across services.
