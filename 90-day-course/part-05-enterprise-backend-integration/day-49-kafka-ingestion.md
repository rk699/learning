# Day 49 — Kafka Document Ingestion, Retries, DLQ, and Idempotency

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 49 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Spring Kafka \| Maven |
| **Deliverable** | Event-driven document ingestion pipeline publishing `DocumentUploadedEvent`, consuming with retry + Dead Letter Topic (`document-uploaded.DLT`), and deduplicating deliveries via `(tenantId, documentId, version)` |
| **Navigation** | [← Prev: Day 48](./day-48-redis-caching.md) · [Index](../README.md) · [Next: Day 50 →](./day-50-async-ai-jobs.md) |

---

## 1. Concept

Uploading a 40-page PDF catalog, parsing tables with Apache Tika, chunking text, and generating embeddings can take 20–90 seconds. Doing that work inside the HTTP `POST /api/v1/documents` request causes gateway timeouts, dropped connections, and lost documents whenever an embedding server restarts.

**Kafka ingestion** decouples fast HTTP uploads from slow background AI processing:
- **Topics and partitions:** Events land on `document-uploaded`. Keying every record by `tenantId + ":" + documentId` routes all versions of a document to the **same partition**, preserving per-document ordering while scaling horizontally across partitions.
- **Consumer groups:** Multiple worker instances share one `groupId` (`document-ingestion-workers`). Kafka assigns each partition to at most one worker in the group, preventing duplicate simultaneous work while allowing parallel throughput.
- **Offsets and at-least-once delivery:** Kafka commits offsets *after* your listener succeeds. If a worker crashes after indexing chunks but before committing the offset, Kafka **redelivers** the message — so your consumer **must be idempotent**.
- **Retries and DLQ (Dead Letter Queue):** Transient errors (Ollama restart, DB blip) retry with backoff via `DefaultErrorHandler`. Poison messages (corrupt JSON, missing URI, exhausted retries) move to `document-uploaded.DLT` so they never block the partition!
- **Idempotency table:** Recording `(tenant_id, document_id, version)` inside a unique-constrained table guarantees duplicate event replays become safe no-ops.

**Hinglish intuition:** *Kafka ko ek reliable warehouse conveyor belt samjho. Jab manager 100 PDFs upload karta hai, upload API sirf ek slip belt pe daal kar turant "received!" bol deti hai. Ingestion workers apni speed se slips uthate hain, chunk aur embed karte hain. Agar koi slip kharab hai (poison message), 2 retries ke baad usse side box (`.DLT`) mein daal dete hain taaki baaki belt na ruke. Aur agar wahi slip galti se dobara aa jaye, `(documentId, version)` register check karke double processing rok dete hain!*

### When to Use Kafka vs When NOT to

| Use Kafka Ingestion When | Do NOT Use Kafka When |
| :--- | :--- |
| High-throughput async pipelines (document ingestion, audit streams, re-indexing, multiple downstream consumers) | Simple synchronous CRUD request where user needs an immediate DB answer in <100 ms |
| You need replayability, partition ordering, and durable buffering during AI provider outages | Tiny single-server app with <10 background jobs/day (a DB-backed async job queue from Day 50 is simpler) |

---

## 2. Internals (Under the Hood)

1. **Partition key strategy:** Choosing `tenantId + ":" + documentId` avoids hot-partition skew (unlike keying solely by `tenantId` when one giant tenant uploads 90% of documents) while still keeping version `1`, `2`, `3` of the same document strictly ordered.
2. **`DefaultErrorHandler` + `DeadLetterPublishingRecoverer`:** Spring Kafka `3.3.x` (managed by Boot `3.5.16`) pairs a `FixedBackOff(1000L, 2L)` (1 initial attempt + 2 retries = 3 total attempts) with `DeadLetterPublishingRecoverer`. Exhausted or non-retryable exceptions (`IllegalArgumentException`, `DeserializationException`) route straight to `<original-topic>.DLT` with diagnostic headers (`kafka_dlt-exception-message`).
3. **Alternative — `@RetryableTopic` (non-blocking retries):** Calling `DefaultErrorHandler` pauses that partition thread during backoff. If you need long delays (e.g., 30 s, 5 min) without blocking other documents, Spring Kafka's `@RetryableTopic(attempts = "3", dltTopicSuffix = ".dlt")` automatically creates retry topics (`document-uploaded-retry-0`, `document-uploaded-retry-1`). Use `DefaultErrorHandler` when strict ordering matters; use `@RetryableTopic` when throughput matters more than strict order.
4. **Atomic deduplication:** Checking `existsBy...` before inserting has a race condition under concurrent workers. Instead, attempt the insert against a DB **unique constraint** on `(tenant_id, document_id, version)` inside `@Transactional` and catch `DataIntegrityViolationException` (or use `INSERT ... ON CONFLICT DO NOTHING` in PostgreSQL).
5. **Offset commit mode:** `AckMode.RECORD` commits after each successfully processed record (or after the record is safely published to `.DLT`), preventing an entire batch from replaying when record #9 fails.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    API["Upload API (POST /api/v1/documents/events)"] -->|"Key = tenantId:docId"| Topic["Kafka Topic: document-uploaded (3 Partitions)"]
    Topic --> CG["Consumer Group: document-ingestion-workers"]
    CG --> Worker["DocumentIngestionConsumer"]
    Worker --> Dedup["Idempotency Store (unique: tenant, docId, version)"]
    Dedup -->|"New Version"| Parse["Extract / Chunk / Index Pipeline"]
    Dedup -->|"Already Processed"| Skip["Log Duplicate and Commit Offset"]
    Worker -->|"Retries Exhausted or Poison Message"| DLT["Dead Letter Topic: document-uploaded.DLT"]
```

### Package Tree Diff (`com.example.agentic.kafka`)

```text
src/main/java/com/example/agentic/kafka/
├── event/
│   └── DocumentUploadedEvent.java
├── config/
│   └── KafkaIngestionConfig.java
├── persistence/
│   ├── ProcessedDocumentEntity.java
│   └── ProcessedDocumentRepository.java
├── service/
│   ├── DocumentEventPublisher.java
│   ├── DocumentIngestionService.java
│   └── DocumentIngestionConsumer.java
└── api/
    └── DocumentEventController.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` (deltas on top of Spring Boot `3.5.16` starter)

```xml
<dependencies>
    <dependency>
        <groupId>org.springframework.kafka</groupId>
        <artifactId>spring-kafka</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-jpa</artifactId>
    </dependency>
    <dependency>
        <groupId>com.h2database</groupId>
        <artifactId>h2</artifactId>
        <scope>runtime</scope>
    </dependency>
    <dependency>
        <groupId>org.springframework.kafka</groupId>
        <artifactId>spring-kafka-test</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

> Replace `h2` with PostgreSQL + Flyway (Day 47) outside local workshops.

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-kafka-ingestion
  datasource:
    url: jdbc:h2:mem:ingestiondb;DB_CLOSE_DELAY=-1
    driver-class-name: org.h2.Driver
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: update
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
    producer:
      acks: all
      retries: 3
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.springframework.kafka.support.serializer.JsonSerializer
    consumer:
      group-id: ${APP_KAFKA_GROUP:document-ingestion-workers}
      auto-offset-reset: earliest
      enable-auto-commit: false
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.springframework.kafka.support.serializer.JsonDeserializer
      properties:
        spring.json.trusted.packages: com.example.agentic.kafka.event
        spring.json.value.default.type: com.example.agentic.kafka.event.DocumentUploadedEvent

app:
  kafka:
    topics:
      document-uploaded: document-uploaded
      document-uploaded-dlt: document-uploaded.DLT
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `event/DocumentUploadedEvent.java`

```java
package com.example.agentic.kafka.event;

import java.time.Instant;
import java.util.UUID;

public record DocumentUploadedEvent(
        String eventId,
        String tenantId,
        UUID documentId,
        int version,
        String filename,
        String storageUri,
        Instant uploadedAt
) {
    public String partitionKey() {
        return tenantId + ":" + documentId;
    }
}
```

### `config/KafkaIngestionConfig.java`

```java
package com.example.agentic.kafka.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
@EnableKafka
public class KafkaIngestionConfig {

    @Bean
    public NewTopic documentUploadedTopic(
            @Value("${app.kafka.topics.document-uploaded}") String topicName
    ) {
        return TopicBuilder.name(topicName).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic documentUploadedDltTopic(
            @Value("${app.kafka.topics.document-uploaded-dlt}") String dltTopicName
    ) {
        return TopicBuilder.name(dltTopicName).partitions(3).replicas(1).build();
    }

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(
            KafkaTemplate<Object, Object> kafkaTemplate,
            @Value("${app.kafka.topics.document-uploaded-dlt}") String dltTopicName
    ) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new TopicPartition(dltTopicName, record.partition())
        );
        // 1 initial delivery + 2 retries spaced 500ms apart
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(500L, 2L));
        // Poison payloads skip retries and go straight to DLT
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        return handler;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> kafkaListenerContainerFactory(
            ConsumerFactory<String, Object> consumerFactory,
            DefaultErrorHandler kafkaErrorHandler
    ) {
        ConcurrentKafkaListenerContainerFactory<String, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(kafkaErrorHandler);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        return factory;
    }
}
```

### `persistence/ProcessedDocumentEntity.java`

```java
package com.example.agentic.kafka.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "processed_documents",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_processed_tenant_doc_version",
                columnNames = {"tenant_id", "document_id", "doc_version"}
        )
)
public class ProcessedDocumentEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @Column(name = "doc_version", nullable = false)
    private int version;

    @Column(name = "event_id", nullable = false, length = 128)
    private String eventId;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    protected ProcessedDocumentEntity() {
    }

    public ProcessedDocumentEntity(
            UUID id,
            String tenantId,
            UUID documentId,
            int version,
            String eventId,
            Instant processedAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.documentId = documentId;
        this.version = version;
        this.eventId = eventId;
        this.processedAt = processedAt;
    }

    public String getTenantId() {
        return tenantId;
    }

    public UUID getDocumentId() {
        return documentId;
    }

    public int getVersion() {
        return version;
    }
}
```

### `persistence/ProcessedDocumentRepository.java`

```java
package com.example.agentic.kafka.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedDocumentRepository extends JpaRepository<ProcessedDocumentEntity, UUID> {

    boolean existsByTenantIdAndDocumentIdAndVersion(String tenantId, UUID documentId, int version);
}
```

### `service/DocumentEventPublisher.java`

```java
package com.example.agentic.kafka.service;

import com.example.agentic.kafka.event.DocumentUploadedEvent;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Service;

@Service
public class DocumentEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(DocumentEventPublisher.class);

    private final KafkaTemplate<String, DocumentUploadedEvent> kafkaTemplate;
    private final String topicName;

    public DocumentEventPublisher(
            KafkaTemplate<String, DocumentUploadedEvent> kafkaTemplate,
            @Value("${app.kafka.topics.document-uploaded}") String topicName
    ) {
        this.kafkaTemplate = kafkaTemplate;
        this.topicName = topicName;
    }

    public DocumentUploadedEvent publish(
            String tenantId,
            UUID documentId,
            int version,
            String filename,
            String storageUri
    ) {
        DocumentUploadedEvent event = new DocumentUploadedEvent(
                UUID.randomUUID().toString(),
                tenantId,
                documentId,
                version,
                filename,
                storageUri,
                Instant.now()
        );
        CompletableFuture<SendResult<String, DocumentUploadedEvent>> future =
                kafkaTemplate.send(topicName, event.partitionKey(), event);
        future.whenComplete((result, ex) -> {
            if (ex != null) {
                log.error("kafka_publish_failed eventId={} reason={}", event.eventId(), ex.getMessage());
            } else {
                log.info("kafka_published topic={} partition={} offset={} key={}",
                        result.getRecordMetadata().topic(),
                        result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset(),
                        event.partitionKey());
            }
        });
        return event;
    }
}
```

### `service/DocumentIngestionService.java`

```java
package com.example.agentic.kafka.service;

import com.example.agentic.kafka.event.DocumentUploadedEvent;
import com.example.agentic.kafka.persistence.ProcessedDocumentEntity;
import com.example.agentic.kafka.persistence.ProcessedDocumentRepository;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocumentIngestionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestionService.class);
    private final ProcessedDocumentRepository processedRepository;

    public DocumentIngestionService(ProcessedDocumentRepository processedRepository) {
        this.processedRepository = processedRepository;
    }

    @Transactional
    public IngestionOutcome ingest(DocumentUploadedEvent event) {
        validateEvent(event);

        // Fast-path check before running expensive parsing/embedding
        if (processedRepository.existsByTenantIdAndDocumentIdAndVersion(
                event.tenantId(), event.documentId(), event.version())) {
            log.info("ingestion_duplicate_skipped tenantId={} documentId={} version={}",
                    event.tenantId(), event.documentId(), event.version());
            return IngestionOutcome.DUPLICATE_SKIPPED;
        }

        // Simulate deterministic extraction/indexing step (replace with Apache Tika + vector indexer)
        if (event.storageUri().contains("transient-fail")) {
            throw new IllegalStateException("Temporary embedding service timeout");
        }

        try {
            processedRepository.saveAndFlush(new ProcessedDocumentEntity(
                    UUID.randomUUID(),
                    event.tenantId(),
                    event.documentId(),
                    event.version(),
                    event.eventId(),
                    Instant.now()
            ));
            log.info("ingestion_completed tenantId={} documentId={} version={} filename={}",
                    event.tenantId(), event.documentId(), event.version(), event.filename());
            return IngestionOutcome.PROCESSED;
        } catch (DataIntegrityViolationException ex) {
            log.info("ingestion_race_duplicate_skipped tenantId={} documentId={} version={}",
                    event.tenantId(), event.documentId(), event.version());
            return IngestionOutcome.DUPLICATE_SKIPPED;
        }
    }

    private void validateEvent(DocumentUploadedEvent event) {
        if (event == null || event.tenantId() == null || event.tenantId().isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (event.documentId() == null || event.version() < 1) {
            throw new IllegalArgumentException("Valid documentId and version >= 1 are required");
        }
        if (event.storageUri() == null || event.storageUri().isBlank()) {
            throw new IllegalArgumentException("storageUri must not be blank");
        }
    }

    public enum IngestionOutcome {
        PROCESSED,
        DUPLICATE_SKIPPED
    }
}
```

### `service/DocumentIngestionConsumer.java`

```java
package com.example.agentic.kafka.service;

import com.example.agentic.kafka.event.DocumentUploadedEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class DocumentIngestionConsumer {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestionConsumer.class);
    private final DocumentIngestionService ingestionService;

    public DocumentIngestionConsumer(DocumentIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @KafkaListener(
            topics = "${app.kafka.topics.document-uploaded}",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void onDocumentUploaded(ConsumerRecord<String, DocumentUploadedEvent> record) {
        log.info("kafka_received partition={} offset={} key={}",
                record.partition(), record.offset(), record.key());
        ingestionService.ingest(record.value());
    }
}
```

### `api/DocumentEventController.java`

```java
package com.example.agentic.kafka.api;

import com.example.agentic.kafka.event.DocumentUploadedEvent;
import com.example.agentic.kafka.service.DocumentEventPublisher;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/documents/events")
public class DocumentEventController {

    private final DocumentEventPublisher publisher;

    public DocumentEventController(DocumentEventPublisher publisher) {
        this.publisher = publisher;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentUploadedEvent publishUpload(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @Valid @RequestBody PublishDocumentRequest request
    ) {
        return publisher.publish(
                tenantId,
                request.documentId(),
                request.version(),
                request.filename(),
                request.storageUri()
        );
    }

    public record PublishDocumentRequest(
            @NotNull UUID documentId,
            @Min(1) int version,
            @NotBlank String filename,
            @NotBlank String storageUri
    ) {
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Start Single-Node Kafka (KRaft) via Docker & Run App

```bat
docker run --name agentic-kafka -p 9092:9092 -e KAFKA_NODE_ID=1 -e KAFKA_PROCESS_ROLES=broker,controller -e KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093 -e KAFKA_ADVERTISED_LISTENERS=PLAINTEXT://localhost:9092 -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 -d apache/kafka:3.9.0
mvn spring-boot:run
```

### Publish Valid, Duplicate, and Poison Events (PowerShell)

```powershell
curl.exe -s -X POST "http://localhost:8080/api/v1/documents/events" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -d "{\"documentId\":\"11111111-1111-1111-1111-111111111111\",\"version\":1,\"filename\":\"policy.pdf\",\"storageUri\":\"s3://docs/policy-v1.pdf\"}"

curl.exe -s -X POST "http://localhost:8080/api/v1/documents/events" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -d "{\"documentId\":\"11111111-1111-1111-1111-111111111111\",\"version\":1,\"filename\":\"policy.pdf\",\"storageUri\":\"s3://docs/policy-v1.pdf\"}"

curl.exe -s -X POST "http://localhost:8080/api/v1/documents/events" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -d "{\"documentId\":\"22222222-2222-2222-2222-222222222222\",\"version\":1,\"filename\":\"broken.pdf\",\"storageUri\":\"s3://docs/transient-fail.pdf\"}"
```

---

## 7. Expected Output

```text
kafka_published topic=document-uploaded partition=1 offset=0 key=tenant-alpha:11111111-1111-1111-1111-111111111111
kafka_received partition=1 offset=0 key=tenant-alpha:11111111-1111-1111-1111-111111111111
ingestion_completed tenantId=tenant-alpha documentId=11111111-1111-1111-1111-111111111111 version=1 filename=policy.pdf

kafka_received partition=1 offset=1 key=tenant-alpha:11111111-1111-1111-1111-111111111111
ingestion_duplicate_skipped tenantId=tenant-alpha documentId=11111111-1111-1111-1111-111111111111 version=1

... after 1 initial try + 2 retries (500ms backoff) on transient-fail.pdf ...
Sent to: document-uploaded.DLT (same partition) with kafka_dlt-exception-message header
```

---

## 8. Tests

### `DocumentIngestionServiceTest.java`

```java
package com.example.agentic.kafka.service;

import com.example.agentic.kafka.event.DocumentUploadedEvent;
import com.example.agentic.kafka.persistence.ProcessedDocumentEntity;
import com.example.agentic.kafka.persistence.ProcessedDocumentRepository;
import com.example.agentic.kafka.service.DocumentIngestionService.IngestionOutcome;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentIngestionServiceTest {

    @Mock
    private ProcessedDocumentRepository repository;

    @Test
    void processesNewDocumentVersionOnce() {
        UUID docId = UUID.randomUUID();
        DocumentUploadedEvent event = new DocumentUploadedEvent(
                "evt-1", "tenant-alpha", docId, 1, "policy.pdf", "s3://docs/policy.pdf", Instant.now());
        when(repository.existsByTenantIdAndDocumentIdAndVersion("tenant-alpha", docId, 1)).thenReturn(false);

        DocumentIngestionService service = new DocumentIngestionService(repository);
        assertThat(service.ingest(event)).isEqualTo(IngestionOutcome.PROCESSED);
        verify(repository).saveAndFlush(any(ProcessedDocumentEntity.class));
    }

    @Test
    void skipsDuplicateDocumentVersion() {
        UUID docId = UUID.randomUUID();
        DocumentUploadedEvent event = new DocumentUploadedEvent(
                "evt-2", "tenant-alpha", docId, 1, "policy.pdf", "s3://docs/policy.pdf", Instant.now());
        when(repository.existsByTenantIdAndDocumentIdAndVersion("tenant-alpha", docId, 1)).thenReturn(true);

        DocumentIngestionService service = new DocumentIngestionService(repository);
        assertThat(service.ingest(event)).isEqualTo(IngestionOutcome.DUPLICATE_SKIPPED);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void treatsConcurrentUniqueConstraintViolationAsDuplicate() {
        UUID docId = UUID.randomUUID();
        DocumentUploadedEvent event = new DocumentUploadedEvent(
                "evt-3", "tenant-alpha", docId, 2, "policy.pdf", "s3://docs/policy-v2.pdf", Instant.now());
        when(repository.existsByTenantIdAndDocumentIdAndVersion("tenant-alpha", docId, 2)).thenReturn(false);
        when(repository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        DocumentIngestionService service = new DocumentIngestionService(repository);
        assertThat(service.ingest(event)).isEqualTo(IngestionOutcome.DUPLICATE_SKIPPED);
    }

    @Test
    void rejectsBlankStorageUriAsNonRetryableError() {
        DocumentUploadedEvent bad = new DocumentUploadedEvent(
                "evt-4", "tenant-alpha", UUID.randomUUID(), 1, "empty.pdf", "   ", Instant.now());

        DocumentIngestionService service = new DocumentIngestionService(repository);
        assertThatThrownBy(() -> service.ingest(bad))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("storageUri");
    }
}
```

### `KafkaIngestionIntegrationTest.java` (`@EmbeddedKafka`)

```java
package com.example.agentic.kafka;

import com.example.agentic.kafka.event.DocumentUploadedEvent;
import com.example.agentic.kafka.persistence.ProcessedDocumentRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.consumer.auto-offset-reset=earliest"
})
@EmbeddedKafka(partitions = 3, topics = {"document-uploaded", "document-uploaded.DLT"})
@DirtiesContext
class KafkaIngestionIntegrationTest {

    @Autowired
    private KafkaTemplate<String, DocumentUploadedEvent> kafkaTemplate;

    @Autowired
    private ProcessedDocumentRepository repository;

    @Autowired
    private EmbeddedKafkaBroker embeddedKafka;

    @Test
    void deduplicatesSameDocumentVersionAndRoutesFailuresToDlt() throws Exception {
        UUID goodDocId = UUID.randomUUID();
        DocumentUploadedEvent good = new DocumentUploadedEvent(
                "e1", "tenant-alpha", goodDocId, 1, "guide.pdf", "s3://docs/guide.pdf", Instant.now());
        DocumentUploadedEvent duplicate = new DocumentUploadedEvent(
                "e2", "tenant-alpha", goodDocId, 1, "guide.pdf", "s3://docs/guide.pdf", Instant.now());

        kafkaTemplate.send("document-uploaded", good.partitionKey(), good).get();
        kafkaTemplate.send("document-uploaded", duplicate.partitionKey(), duplicate).get();

        // Wait up to 5s for listener to consume both events
        long deadline = System.currentTimeMillis() + 5000;
        while (repository.count() < 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        Thread.sleep(500);

        assertThat(repository.count()).isEqualTo(1);
        assertThat(repository.existsByTenantIdAndDocumentIdAndVersion("tenant-alpha", goodDocId, 1)).isTrue();

        // Publish failing record and verify DLT receives it after retries
        UUID badDocId = UUID.randomUUID();
        DocumentUploadedEvent bad = new DocumentUploadedEvent(
                "e3", "tenant-alpha", badDocId, 1, "bad.pdf", "s3://docs/transient-fail.pdf", Instant.now());
        kafkaTemplate.send("document-uploaded", bad.partitionKey(), bad).get();

        Map<String, Object> props = KafkaTestUtils.consumerProps("dlt-verifier", "true", embeddedKafka);
        JsonDeserializer<DocumentUploadedEvent> valueDeserializer =
                new JsonDeserializer<>(DocumentUploadedEvent.class, false);
        valueDeserializer.addTrustedPackages("com.example.agentic.kafka.event");
        try (Consumer<String, DocumentUploadedEvent> dltConsumer =
                new DefaultKafkaConsumerFactory<>(props, new StringDeserializer(), valueDeserializer).createConsumer()) {
            embeddedKafka.consumeFromAnEmbeddedTopic(dltConsumer, "document-uploaded.DLT");
            ConsumerRecord<String, DocumentUploadedEvent> dltRecord =
                    KafkaTestUtils.getSingleRecord(dltConsumer, "document-uploaded.DLT", Duration.ofSeconds(10));
            assertThat(dltRecord.value().documentId()).isEqualTo(badDocId);
        }
    }
}
```

---

## 9. Common Errors & Debugging

1. **`SerializationException: The class ... is not in the trusted packages`:**  
   Spring Kafka's `JsonDeserializer` blocks arbitrary class deserialization by default. Set `spring.json.trusted.packages: com.example.agentic.kafka.event`.
2. **Duplicate chunks created after consumer rebalance or pod restart:**  
   `enable-auto-commit: true` or missing unique constraints let redelivered offsets execute twice. Disable auto-commit, use `AckMode.RECORD`, and enforce `UNIQUE (tenant_id, document_id, doc_version)`.
3. **One corrupt PDF stalls the entire topic forever:**  
   Default infinite retries hang the partition. Add `DeadLetterPublishingRecoverer` with bounded backoff and classify validation errors as non-retryable.
4. **Slow chunking causes `CommitFailedException` / consumer rebalance loops:**  
   If processing takes longer than `max.poll.interval.ms` (default 5 min), Kafka thinks the worker died and reassigns the partition. Set `max.poll.records: 1` for heavy AI ingestion jobs or hand off to an async job record (Day 50).

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 49 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Idempotency DB | In-memory H2 for workshop | PostgreSQL + Flyway unique constraint `(tenant_id, document_id, version)` (Day 47) |
| Event publishing | Direct `kafkaTemplate.send` from controller | Pair with **Transactional Outbox** (Day 51) so DB save and Kafka publish never split! |
| DLT monitoring | Records routed to `document-uploaded.DLT` | Alert on DLT lag > 0 and expose an audited replay tool for ops |
| Non-blocking retries | `DefaultErrorHandler` with `FixedBackOff` | Evaluate `@RetryableTopic` when long retry delays shouldn't pause healthy messages |

**Engineering rules applied today:**
- **Rule 2 (Validate untrusted inputs):** `validateEvent` rejects blank tenant IDs, invalid versions, or empty URIs straight to `.DLT`.
- **Rule 4 (Idempotency everywhere):** Unique constraint on `(tenant_id, document_id, doc_version)` absorbs Kafka's at-least-once redeliveries safely.
- **Rule 6 (Bounded retries):** `FixedBackOff(500L, 2L)` caps retries before routing to `.DLT`.
- **Rule 11 (Separate prototype vs prod):** H2 + simulated parsing clearly separated from PostgreSQL + Apache Tika + pgvector pipeline.

---

## 11. Real-World Example

A wholesale distributor uploads 400 revised vendor price-list PDFs every Sunday night. The API publishes 400 `DocumentUploadedEvent` messages in under 1 second and returns `202 Accepted`. Six ingestion workers share the consumer group across 6 partitions. When vendor #88 uploads a password-protected corrupt PDF, retries fail twice and route only that message to `document-uploaded.DLT`, leaving the other 399 catalogs indexed on schedule for Monday morning orders.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Explain partitions, consumer groups, offsets, and at-least-once delivery.
2. **10 min — Architecture:** Trace `tenantId:documentId` partitioning and `.DLT` flow.
3. **35 min — Coding:** Implement event, config, idempotency entity/repo, publisher, service, and consumer.
4. **10 min — Testing:** Run `mvn test` and confirm `@EmbeddedKafka` passes deduplication + DLT verification.
5. **10 min — Notes:** Compare `DefaultErrorHandler` vs `@RetryableTopic` trade-offs.

**Assignment:** Refactor `DocumentIngestionConsumer` to handle `@RetryableTopic(attempts = "3", dltTopicSuffix = ".retry-dlt")` in a separate branch or profile, and compare which topics Kafka auto-creates.

### Definition of Done
- [ ] `DocumentUploadedEvent` uses `tenantId:documentId` as the partition key.
- [ ] Duplicate `(tenantId, documentId, version)` events are skipped idempotently.
- [ ] Failed/poison events route to `document-uploaded.DLT` after bounded retries.
- [ ] `@EmbeddedKafka` integration test passes offline with `mvn test`.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **Why key `DocumentUploadedEvent` by `tenantId:documentId` instead of leaving the Kafka key null?**
   - Null keys round-robin across partitions, letting version 2 process before version 1. Keying by `tenantId:documentId` guarantees ordering per document while avoiding single-tenant hot partitions.
2. **Why isn't `existsBy...` alone safe for Kafka consumer idempotency?**
   - Two threads or instances can both observe `false` before either inserts. A database unique constraint on `(tenant_id, document_id, version)` closes that race condition atomically.
3. **When do you pick `DefaultErrorHandler` vs `@RetryableTopic`?**
   - `DefaultErrorHandler` preserves strict partition order during short retries. `@RetryableTopic` publishes failures to separate delayed retry topics so healthy messages keep flowing when retries take seconds or minutes.
4. **What belongs in a Dead Letter Topic (`DLT`) workflow?**
   - Exception headers for debugging, metrics/alerts on DLT depth, and a safe manual or automated replay command after fixing the underlying bug or document.
5. **What happens if document extraction takes longer than `max.poll.interval.ms`?**
   - The broker evicts the consumer from the group, triggers a rebalance, and redelivers the same record to another worker, causing duplicate effort and endless loops unless you lower `max.poll.records`, shorten processing, or offload to async jobs.
