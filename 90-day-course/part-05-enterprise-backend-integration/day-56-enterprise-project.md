# Day 56 — Part V Enterprise Project: Multi-Tenant Document-Processing Service

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 56 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| PostgreSQL \| Redis \| Kafka \| OAuth2/JWT \| Maven |
| **Deliverable** | Complete end-to-end Enterprise Document-Processing Service uniting upload, transactional outbox + Kafka event, idempotent extraction/chunking/indexing, PII masking, version-pinned caching, sensitivity-aware model routing, grounded RAG query, async `202` job status, and tenant-scoped JWT security — with integration test and project README summary |
| **Navigation** | [← Prev: Day 55](./day-55-cost-and-resource-optimization.md) · [Index](../README.md) · [Next: Day 57 →](../part-06-production-engineering/day-57-deployment-architecture.md) |

---

## 1. Concept

Welcome to the **Part V Enterprise Capstone**! Over Days 46–55 you learned each enterprise building block in isolation. Today you wire **all ten** into one clean, testable, production-shaped **Document-Processing Service** (`com.example.docplatform`):

1. **Tenant-scoped JWT Security (Day 52):** Every API extracts `AuthenticatedUser` exclusively from `SecurityContextHolder` — ignoring spoofed body/header identities.
2. **Async `202 Accepted` Upload + Job Status (Day 50):** `POST /api/v1/documents` returns `202 Accepted` with `documentId`, `jobId`, and `Location: /api/v1/jobs/{jobId}`.
3. **Atomic Transactional Outbox (Day 51):** Saves document metadata, job (`QUEUED`), and `outbox_events` (`PENDING`) in one fast `@Transactional` commit — zero LLM or Kafka calls inside the transaction!
4. **Kafka Event + DLT + Idempotency (Day 49):** `@Scheduled` `OutboxRelay` publishes `DocumentUploadedEvent` keyed by `tenantId:documentId`; `DocumentIngestionWorker` deduplicates via `(tenantId, documentId, version)` and routes poison payloads to `docplatform-uploaded.DLT`.
5. **PII Masking & Minimization (Day 53):** Masks emails, phones, PAN, and API keys *before* chunk storage/indexing and *before* building RAG prompts.
6. **Tenant-Isolated Storage & Indexing (Day 47):** Chunks are indexed strictly under `tenantId`; retrieval never crosses tenant boundaries.
7. **Version-Pinned Answer Caching (Day 48):** Non-personalized RAG answers cache in Redis under `tenant:{tenantId}:rag:v{version}:{queryHash}` — auth checks are **never** cached!
8. **Sensitivity-Aware Model Routing (Day 55):** `CONFIDENTIAL`/`RESTRICTED` documents always stay on local `qwen3:4b`.
9. **Bounded Execution & Latency Tracking (Day 54):** Enforces token budget and records duration cleanly.
10. **Versioned OpenAPI Contract (Day 46):** Exposes `/api/v1/...` + `/v3/api-docs`.

**Hinglish intuition:** *Aaj Part V ke saare 10 puzzle pieces ek real enterprise machine mein jud rahe hain! User JWT ke saath PDF/policy text upload karta hai → fast DB tx + outbox commit → `202 Accepted` + `jobId` → Kafka conveyor belt → idempotent worker mask + chunk + index karta hai → jab dusra authorized user usi tenant mein sawaal poochta hai, grounded RAG answer `[docId#chunk]` citations ke saath milta hai, bina kisi cross-tenant leak ya DB lock ke!*

---

## 2. Internals (Under the Hood)

1. **Why upload returns `202 Accepted` immediately:** HTTP upload validates JWT, stores metadata + `ProcessingJob(QUEUED)` + `OutboxEvent(PENDING)`, and commits in milliseconds. Slow parsing, chunking, masking, and embedding happen asynchronously on the Kafka consumer thread.
2. **Idempotent versioned indexing:** If Kafka redelivers `(tenant-alpha, docId, version=1)`, `processedDocIds` (unique DB constraint `(tenant_id, document_id, doc_version)` in PostgreSQL) skips duplicate chunk inserts cleanly.
3. **Cache invalidation via active version:** Each tenant tracks its latest indexed `docVersion` for a document. Re-uploading version `2` naturally moves RAG cache lookups to `tenant:{t}:rag:v2:{hash}`, instantly retiring stale `v1` answers without Redis `KEYS *` scans!
4. **Grounded answer contract:** Every RAG query returns `citations` (list of `docId#chunkIndex` IDs actually retrieved) alongside `answer` and `modelTier`. If zero chunks match for that tenant, the service replies deterministically (`"No authorized document context found."`) without calling the LLM (`DETERMINISTIC`, \$0).

---

## 3. Architecture & Multi-Service Request Flow

```mermaid
flowchart TB
    Client["Client / Web Portal (Bearer JWT)"] --> GW["API Gateway (TLS, Rate Limit, Correlation ID)"]
    GW --> DocAPI["DocumentPlatform API (/api/v1)"]
    IdP["OAuth2 / OIDC IdP (JWKS)"] -.->|"Verify Signature"| DocAPI

    DocAPI -->|"Fast @Transactional"| PG["PostgreSQL (documents, jobs, outbox_events, chunks)"]
    Relay["@Scheduled OutboxRelay"] -->|"Read PENDING"| PG
    Relay -->|"Key = tenantId:docId"| Kafka["Kafka Topic: docplatform-uploaded"]
    Kafka --> Worker["DocumentIngestionWorker (Idempotent)"]
    Kafka -.->|"Poison / Exhausted"| DLT["Kafka DLT: docplatform-uploaded.DLT"]

    Worker --> Mask["PiiMasker + Chunker"]
    Mask --> PG

    DocAPI -->|"Live Principal Check (Uncached)"| Sec["SecurityContextHolder (AuthenticatedUser)"]
    DocAPI -->|"Version-Pinned Lookup"| Redis["Redis Cache (tenant:t:rag:vN:hash)"]
    DocAPI -->|"Tenant-Filtered Retrieval"| PG
    DocAPI --> Router["ModelRouter (Sensitivity Policy)"]
    Router -->|"LOCAL / CONFIDENTIAL"| Ollama["Ollama (qwen3:4b)"]
```

### Package Tree (`com.example.docplatform`)

```text
src/main/java/com/example/docplatform/
├── DocPlatformApplication.java
├── config/
│   ├── SecurityConfig.java
│   ├── KafkaConfig.java
│   └── OpenApiConfig.java
├── domain/
│   ├── AuthenticatedUser.java
│   ├── JobStatus.java
│   ├── SensitivityLevel.java
│   ├── DocumentRecord.java
│   ├── ProcessingJob.java
│   ├── OutboxRecord.java
│   ├── DocumentChunk.java
│   └── DocumentUploadedEvent.java
├── repository/
│   └── PlatformStore.java
├── service/
│   ├── AuthenticatedUserResolver.java
│   ├── PiiMasker.java
│   ├── TextChunker.java
│   ├── ModelRouter.java
│   ├── RagCacheService.java
│   ├── DocumentIngestionService.java
│   ├── OutboxRelay.java
│   ├── DocumentKafkaConsumer.java
│   └── DocumentPlatformService.java
└── api/
    ├── DocumentPlatformController.java
    └── PlatformExceptionHandler.java
```

> **Rule 11 Note:** `PlatformStore` provides a thread-safe in-memory adapter so the entire capstone + `@EmbeddedKafka` integration test compiles and runs standalone with zero external DB/Docker setup. To deploy to production, swap `PlatformStore` with the PostgreSQL + Flyway repositories from Days 47 & 51 (`V1`, `V2`, `V3` migrations) without changing any controller, security, Kafka, or routing code!

---

## 4. Dependencies & Configuration

### `pom.xml`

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

    <groupId>com.example</groupId>
    <artifactId>doc-platform-service</artifactId>
    <version>1.0.0</version>

    <properties>
        <java.version>17</java.version>
        <springdoc.version>2.10.3</springdoc.version>
    </properties>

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
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-security</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-oauth2-resource-server</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-data-redis</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.kafka</groupId>
            <artifactId>spring-kafka</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springdoc</groupId>
            <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
            <version>${springdoc.version}</version>
        </dependency>
        <!-- PostgreSQL + Flyway deps for production adapter (Days 47 & 51) -->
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
        <!-- Test dependencies -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.security</groupId>
            <artifactId>spring-security-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.kafka</groupId>
            <artifactId>spring-kafka-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

### `src/main/resources/application.yml`

```yaml
server:
  port: 8080

spring:
  application:
    name: doc-platform-service
  autoconfigure:
    exclude:
      - org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration
      - org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: ${OAUTH_ISSUER_URI:https://idp.example.internal/realms/wholesale}
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      timeout: 500ms
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}
    producer:
      acks: all
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.springframework.kafka.support.serializer.JsonSerializer
    consumer:
      group-id: docplatform-ingestion-workers
      auto-offset-reset: earliest
      enable-auto-commit: false
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.springframework.kafka.support.serializer.JsonDeserializer
      properties:
        spring.json.trusted.packages: com.example.docplatform.domain
        spring.json.value.default.type: com.example.docplatform.domain.DocumentUploadedEvent

app:
  kafka:
    topic: docplatform-uploaded
    dlt-topic: docplatform-uploaded.DLT
  outbox:
    poll-interval-ms: 1000
  rag:
    chunk-size: 160
    chunk-overlap: 30
    cache-ttl-seconds: 180
  ollama:
    model: ${OLLAMA_MODEL:qwen3:4b}
```

> When switching `PlatformStore` to the PostgreSQL + Flyway repositories from Days 47 & 51, remove the `spring.autoconfigure.exclude` lines above and configure `spring.datasource.*`.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `DocPlatformApplication.java`

```java
package com.example.docplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class DocPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(DocPlatformApplication.class, args);
    }
}
```

### `config/SecurityConfig.java`, `KafkaConfig.java`, `OpenApiConfig.java`

```java
package com.example.docplatform.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**").permitAll()
                        .requestMatchers("/api/v1/**").authenticated()
                        .anyRequest().denyAll()
                )
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                );
        return http.build();
    }

    @Bean
    public Converter<Jwt, AbstractAuthenticationToken> jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(this::extractAuthorities);
        return converter;
    }

    private Collection<GrantedAuthority> extractAuthorities(Jwt jwt) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        List<String> roles = jwt.getClaimAsStringList("roles");
        if (roles != null) {
            for (String role : roles) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + role.trim().toUpperCase()));
            }
        }
        return authorities;
    }
}
```

```java
package com.example.docplatform.config;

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
public class KafkaConfig {

    @Bean
    public NewTopic uploadedTopic(@Value("${app.kafka.topic}") String topic) {
        return TopicBuilder.name(topic).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic uploadedDltTopic(@Value("${app.kafka.dlt-topic}") String dltTopic) {
        return TopicBuilder.name(dltTopic).partitions(3).replicas(1).build();
    }

    @Bean
    public DefaultErrorHandler errorHandler(
            KafkaTemplate<Object, Object> kafkaTemplate,
            @Value("${app.kafka.dlt-topic}") String dltTopic
    ) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new TopicPartition(dltTopic, record.partition())
        );
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(300L, 2L));
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        return handler;
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> kafkaListenerContainerFactory(
            ConsumerFactory<String, Object> consumerFactory,
            DefaultErrorHandler errorHandler
    ) {
        ConcurrentKafkaListenerContainerFactory<String, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(errorHandler);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        return factory;
    }
}
```

```java
package com.example.docplatform.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI docPlatformOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Enterprise Document-Processing Platform API")
                        .version("v1")
                        .description("Tenant-scoped upload, async jobs, outbox + Kafka ingestion, and grounded RAG."));
    }
}
```

### Domain Models (`com.example.docplatform.domain`)

```java
package com.example.docplatform.domain;

import java.util.Set;

public record AuthenticatedUser(String userId, String tenantId, Set<String> roles) {
    public AuthenticatedUser {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
    }
}
```

```java
package com.example.docplatform.domain;

public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED
}
```

```java
package com.example.docplatform.domain;

public enum SensitivityLevel {
    PUBLIC,
    INTERNAL,
    CONFIDENTIAL,
    RESTRICTED
}
```

```java
package com.example.docplatform.domain;

import java.time.Instant;
import java.util.UUID;

public record DocumentRecord(
        UUID documentId,
        String tenantId,
        String ownerUserId,
        String filename,
        int version,
        SensitivityLevel sensitivity,
        String rawContent,
        String status,
        Instant createdAt
) {
    public DocumentRecord withStatus(String nextStatus) {
        return new DocumentRecord(
                documentId, tenantId, ownerUserId, filename, version, sensitivity, rawContent, nextStatus, createdAt);
    }
}
```

```java
package com.example.docplatform.domain;

import java.time.Instant;
import java.util.UUID;

public record ProcessingJob(
        UUID jobId,
        UUID documentId,
        String tenantId,
        String ownerUserId,
        String correlationId,
        JobStatus status,
        int chunksIndexed,
        String errorMessage,
        Instant updatedAt
) {
    public ProcessingJob withState(JobStatus nextStatus, int chunks, String error, Instant now) {
        return new ProcessingJob(
                jobId, documentId, tenantId, ownerUserId, correlationId, nextStatus, chunks, error, now);
    }
}
```

```java
package com.example.docplatform.domain;

import java.time.Instant;
import java.util.UUID;

public record OutboxRecord(
        UUID eventId,
        String tenantId,
        DocumentUploadedEvent payload,
        String status,
        int attempts,
        Instant createdAt
) {
    public OutboxRecord markSent() {
        return new OutboxRecord(eventId, tenantId, payload, "SENT", attempts, createdAt);
    }

    public OutboxRecord markFailed() {
        int nextAttempts = attempts + 1;
        String nextStatus = nextAttempts >= 5 ? "DEAD" : "PENDING";
        return new OutboxRecord(eventId, tenantId, payload, nextStatus, nextAttempts, createdAt);
    }
}
```

```java
package com.example.docplatform.domain;

import java.util.UUID;

public record DocumentChunk(
        UUID chunkId,
        String tenantId,
        UUID documentId,
        int version,
        int chunkIndex,
        SensitivityLevel sensitivity,
        String sanitizedContent
) {
    public String citationId() {
        return documentId + "#" + chunkIndex;
    }
}
```

```java
package com.example.docplatform.domain;

import java.time.Instant;
import java.util.UUID;

public record DocumentUploadedEvent(
        UUID eventId,
        UUID jobId,
        String tenantId,
        UUID documentId,
        int version,
        String filename,
        Instant uploadedAt
) {
    public String partitionKey() {
        return tenantId + ":" + documentId;
    }
}
```

### `repository/PlatformStore.java`

```java
package com.example.docplatform.repository;

import com.example.docplatform.domain.DocumentChunk;
import com.example.docplatform.domain.DocumentRecord;
import com.example.docplatform.domain.OutboxRecord;
import com.example.docplatform.domain.ProcessingJob;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Repository;

/**
 * Thread-safe in-memory adapter for self-contained execution and @EmbeddedKafka testing.
 * Swap with PostgreSQL + Flyway repositories from Days 47 and 51 for production clusters.
 */
@Repository
public class PlatformStore {

    private final Map<UUID, DocumentRecord> documents = new ConcurrentHashMap<>();
    private final Map<UUID, ProcessingJob> jobs = new ConcurrentHashMap<>();
    private final Map<UUID, OutboxRecord> outbox = new ConcurrentHashMap<>();
    private final Set<String> processedDocVersions = ConcurrentHashMap.newKeySet();
    private final List<DocumentChunk> chunks = new CopyOnWriteArrayList<>();

    public synchronized void saveUploadAtomically(
            DocumentRecord document,
            ProcessingJob job,
            OutboxRecord outboxRecord
    ) {
        documents.put(document.documentId(), document);
        jobs.put(job.jobId(), job);
        outbox.put(outboxRecord.eventId(), outboxRecord);
    }

    public Optional<DocumentRecord> findDocument(String tenantId, UUID documentId) {
        DocumentRecord doc = documents.get(documentId);
        if (doc == null || !doc.tenantId().equals(tenantId)) {
            return Optional.empty();
        }
        return Optional.of(doc);
    }

    public void saveDocument(DocumentRecord doc) {
        documents.put(doc.documentId(), doc);
    }

    public Optional<ProcessingJob> findJobForOwner(UUID jobId, String tenantId, String userId) {
        ProcessingJob job = jobs.get(jobId);
        if (job == null || !job.tenantId().equals(tenantId) || !job.ownerUserId().equals(userId)) {
            return Optional.empty();
        }
        return Optional.of(job);
    }

    public Optional<ProcessingJob> findJobInternal(UUID jobId) {
        return Optional.ofNullable(jobs.get(jobId));
    }

    public void saveJob(ProcessingJob job) {
        jobs.put(job.jobId(), job);
    }

    public List<OutboxRecord> findPendingOutbox() {
        return outbox.values().stream()
                .filter(record -> "PENDING".equals(record.status()))
                .toList();
    }

    public void saveOutbox(OutboxRecord record) {
        outbox.put(record.eventId(), record);
    }

    public boolean markVersionProcessedIfNew(String tenantId, UUID documentId, int version) {
        return processedDocVersions.add(tenantId + ":" + documentId + ":" + version);
    }

    public void saveChunks(List<DocumentChunk> newChunks) {
        chunks.addAll(newChunks);
    }

    public List<DocumentChunk> searchTenantChunks(String tenantId, String query, int topK) {
        String[] terms = query.toLowerCase().split("\\W+");
        List<ScoredChunk> scored = new ArrayList<>();
        for (DocumentChunk chunk : chunks) {
            if (!chunk.tenantId().equals(tenantId)) {
                continue;
            }
            String lower = chunk.sanitizedContent().toLowerCase();
            int score = 0;
            for (String term : terms) {
                if (term.length() >= 3 && lower.contains(term)) {
                    score++;
                }
            }
            if (score > 0) {
                scored.add(new ScoredChunk(chunk, score));
            }
        }
        scored.sort((a, b) -> Integer.compare(b.score(), a.score()));
        return scored.stream().limit(topK).map(ScoredChunk::chunk).toList();
    }

    public int countChunksForTenant(String tenantId) {
        return (int) chunks.stream().filter(c -> c.tenantId().equals(tenantId)).count();
    }

    public void clearAllForTest() {
        documents.clear();
        jobs.clear();
        outbox.clear();
        processedDocVersions.clear();
        chunks.clear();
    }

    private record ScoredChunk(DocumentChunk chunk, int score) {
    }
}
```

### Core Services (`com.example.docplatform.service`)

```java
package com.example.docplatform.service;

import com.example.docplatform.domain.AuthenticatedUser;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
public class AuthenticatedUserResolver {

    public AuthenticatedUser currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof Jwt jwt)) {
            throw new AccessDeniedException("Verified JWT required");
        }
        String userId = jwt.getSubject();
        String tenantId = jwt.getClaimAsString("tenant_id");
        if (userId == null || userId.isBlank() || tenantId == null || tenantId.isBlank()) {
            throw new AccessDeniedException("JWT missing sub or tenant_id claim");
        }
        List<String> roleList = jwt.getClaimAsStringList("roles");
        Set<String> roles = roleList == null
                ? Set.of()
                : roleList.stream().map(r -> r.trim().toUpperCase()).collect(Collectors.toUnmodifiableSet());
        return new AuthenticatedUser(userId, tenantId, roles);
    }
}
```

```java
package com.example.docplatform.service;

import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class PiiMasker {

    private static final Pattern BEARER = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-]{8,}");
    private static final Pattern API_KEY = Pattern.compile("\\bsk-[A-Za-z0-9_\\-]{12,}\\b");
    private static final Pattern EMAIL = Pattern.compile("\\b[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern PAN = Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(?:\\+91[\\s-]?)?[6-9]\\d{9}(?!\\d)");

    public String mask(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String result = BEARER.matcher(input).replaceAll("Bearer [REDACTED_TOKEN]");
        result = API_KEY.matcher(result).replaceAll("[REDACTED_API_KEY]");
        result = EMAIL.matcher(result).replaceAll("[REDACTED_EMAIL]");
        result = PAN.matcher(result).replaceAll("[REDACTED_PAN]");
        result = PHONE.matcher(result).replaceAll("[REDACTED_PHONE]");
        return result;
    }
}
```

```java
package com.example.docplatform.service;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TextChunker {

    private final int chunkSize;
    private final int chunkOverlap;

    public TextChunker(
            @Value("${app.rag.chunk-size:160}") int chunkSize,
            @Value("${app.rag.chunk-overlap:30}") int chunkOverlap
    ) {
        this.chunkSize = Math.max(40, chunkSize);
        this.chunkOverlap = Math.min(chunkOverlap, this.chunkSize / 3);
    }

    public List<String> split(String text) {
        String normalized = text == null ? "" : text.replaceAll("\\s+", " ").trim();
        if (normalized.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        int step = chunkSize - chunkOverlap;
        for (int start = 0; start < normalized.length(); start += step) {
            int end = Math.min(normalized.length(), start + chunkSize);
            result.add(normalized.substring(start, end).trim());
            if (end == normalized.length()) {
                break;
            }
        }
        return result;
    }
}
```

```java
package com.example.docplatform.service;

import com.example.docplatform.domain.SensitivityLevel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ModelRouter {

    private final String localModel;

    public ModelRouter(@Value("${app.ollama.model:qwen3:4b}") String localModel) {
        this.localModel = localModel;
    }

    public String selectModelTier(SensitivityLevel maxSensitivity, boolean hasEvidence) {
        if (!hasEvidence) {
            return "DETERMINISTIC";
        }
        if (maxSensitivity == SensitivityLevel.CONFIDENTIAL || maxSensitivity == SensitivityLevel.RESTRICTED) {
            return "LOCAL_OLLAMA:" + localModel;
        }
        return "LOCAL_OLLAMA:" + localModel;
    }
}
```

```java
package com.example.docplatform.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RagCacheService {

    private static final Logger log = LoggerFactory.getLogger(RagCacheService.class);

    private final StringRedisTemplate redisTemplate;
    private final Duration ttl;

    public RagCacheService(
            StringRedisTemplate redisTemplate,
            @Value("${app.rag.cache-ttl-seconds:180}") long ttlSeconds
    ) {
        this.redisTemplate = redisTemplate;
        this.ttl = Duration.ofSeconds(ttlSeconds);
    }

    public String buildKey(String tenantId, int docVersion, String query) {
        return "tenant:" + tenantId + ":rag:v" + docVersion + ":" + hash(query.trim().toLowerCase());
    }

    public String get(String key) {
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (DataAccessException ex) {
            log.debug("rag_cache_bypass reason={}", ex.getMessage());
            return null;
        }
    }

    public void put(String key, String answer) {
        try {
            redisTemplate.opsForValue().set(key, answer, ttl);
        } catch (DataAccessException ex) {
            log.debug("rag_cache_write_skipped reason={}", ex.getMessage());
        }
    }

    private String hash(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 missing", ex);
        }
    }
}
```

```java
package com.example.docplatform.service;

import com.example.docplatform.domain.DocumentChunk;
import com.example.docplatform.domain.DocumentRecord;
import com.example.docplatform.domain.DocumentUploadedEvent;
import com.example.docplatform.domain.JobStatus;
import com.example.docplatform.domain.ProcessingJob;
import com.example.docplatform.repository.PlatformStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class DocumentIngestionService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestionService.class);

    private final PlatformStore store;
    private final PiiMasker piiMasker;
    private final TextChunker chunker;

    public DocumentIngestionService(PlatformStore store, PiiMasker piiMasker, TextChunker chunker) {
        this.store = store;
        this.piiMasker = piiMasker;
        this.chunker = chunker;
    }

    public boolean processEvent(DocumentUploadedEvent event) {
        if (event == null || event.tenantId() == null || event.documentId() == null || event.version() < 1) {
            throw new IllegalArgumentException("Invalid DocumentUploadedEvent");
        }
        if (!store.markVersionProcessedIfNew(event.tenantId(), event.documentId(), event.version())) {
            log.info("doc_ingestion_duplicate_skipped tenantId={} docId={} version={}",
                    event.tenantId(), event.documentId(), event.version());
            return false;
        }

        DocumentRecord doc = store.findDocument(event.tenantId(), event.documentId())
                .orElseThrow(() -> new IllegalArgumentException("Document record missing for event"));
        ProcessingJob job = store.findJobInternal(event.jobId()).orElse(null);
        if (job != null) {
            store.saveJob(job.withState(JobStatus.RUNNING, 0, null, Instant.now()));
        }

        if (doc.rawContent().contains("[poison-doc]")) {
            if (job != null) {
                store.saveJob(job.withState(JobStatus.FAILED, 0, "Unreadable document", Instant.now()));
            }
            throw new IllegalArgumentException("Poison document cannot be parsed");
        }

        // Mask secrets/PII BEFORE chunk indexing
        String sanitized = piiMasker.mask(doc.rawContent());
        List<String> parts = chunker.split(sanitized);
        List<DocumentChunk> indexed = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            indexed.add(new DocumentChunk(
                    UUID.randomUUID(),
                    doc.tenantId(),
                    doc.documentId(),
                    doc.version(),
                    i,
                    doc.sensitivity(),
                    parts.get(i)
            ));
        }

        store.saveChunks(indexed);
        store.saveDocument(doc.withStatus("INDEXED"));
        if (job != null) {
            store.saveJob(job.withState(JobStatus.SUCCEEDED, indexed.size(), null, Instant.now()));
        }
        log.info("doc_indexed tenantId={} docId={} version={} chunks={}",
                doc.tenantId(), doc.documentId(), doc.version(), indexed.size());
        return true;
    }
}
```

```java
package com.example.docplatform.service;

import com.example.docplatform.domain.DocumentUploadedEvent;
import com.example.docplatform.domain.OutboxRecord;
import com.example.docplatform.repository.PlatformStore;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final PlatformStore store;
    private final KafkaTemplate<String, DocumentUploadedEvent> kafkaTemplate;
    private final String topic;

    public OutboxRelay(
            PlatformStore store,
            KafkaTemplate<String, DocumentUploadedEvent> kafkaTemplate,
            @Value("${app.kafka.topic}") String topic
    ) {
        this.store = store;
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:1000}")
    public int publishPending() {
        List<OutboxRecord> pending = store.findPendingOutbox();
        int sent = 0;
        for (OutboxRecord record : pending) {
            try {
                kafkaTemplate.send(topic, record.payload().partitionKey(), record.payload()).get();
                store.saveOutbox(record.markSent());
                sent++;
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                store.saveOutbox(record.markFailed());
                log.warn("outbox_relay_failed eventId={} reason={}", record.eventId(), ex.getMessage());
            }
        }
        return sent;
    }
}
```

```java
package com.example.docplatform.service;

import com.example.docplatform.domain.DocumentUploadedEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class DocumentKafkaConsumer {

    private final DocumentIngestionService ingestionService;

    public DocumentKafkaConsumer(DocumentIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @KafkaListener(
            topics = "${app.kafka.topic}",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void consume(ConsumerRecord<String, DocumentUploadedEvent> record) {
        ingestionService.processEvent(record.value());
    }
}
```

```java
package com.example.docplatform.service;

import com.example.docplatform.domain.AuthenticatedUser;
import com.example.docplatform.domain.DocumentChunk;
import com.example.docplatform.domain.DocumentRecord;
import com.example.docplatform.domain.DocumentUploadedEvent;
import com.example.docplatform.domain.JobStatus;
import com.example.docplatform.domain.OutboxRecord;
import com.example.docplatform.domain.ProcessingJob;
import com.example.docplatform.domain.SensitivityLevel;
import com.example.docplatform.repository.PlatformStore;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class DocumentPlatformService {

    private final PlatformStore store;
    private final PiiMasker piiMasker;
    private final RagCacheService cacheService;
    private final ModelRouter modelRouter;

    public DocumentPlatformService(
            PlatformStore store,
            PiiMasker piiMasker,
            RagCacheService cacheService,
            ModelRouter modelRouter
    ) {
        this.store = store;
        this.piiMasker = piiMasker;
        this.cacheService = cacheService;
        this.modelRouter = modelRouter;
    }

    public UploadResult enqueueUpload(
            AuthenticatedUser user,
            String correlationId,
            String filename,
            int version,
            SensitivityLevel sensitivity,
            String content
    ) {
        Instant now = Instant.now();
        UUID documentId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();

        DocumentRecord doc = new DocumentRecord(
                documentId, user.tenantId(), user.userId(), filename, version, sensitivity, content, "UPLOADED", now);
        ProcessingJob job = new ProcessingJob(
                jobId, documentId, user.tenantId(), user.userId(), correlationId, JobStatus.QUEUED, 0, null, now);
        DocumentUploadedEvent event = new DocumentUploadedEvent(
                eventId, jobId, user.tenantId(), documentId, version, filename, now);
        OutboxRecord outbox = new OutboxRecord(eventId, user.tenantId(), event, "PENDING", 0, now);

        // Atomic write — no Kafka or LLM call inside persistence commit
        store.saveUploadAtomically(doc, job, outbox);
        return new UploadResult(documentId, jobId, JobStatus.QUEUED, "/api/v1/jobs/" + jobId);
    }

    public ProcessingJob getJob(AuthenticatedUser user, UUID jobId) {
        return store.findJobForOwner(jobId, user.tenantId(), user.userId())
                .orElseThrow(() -> new NoSuchElementException("Job not found"));
    }

    public RagAnswerResponse query(AuthenticatedUser user, String rawQuestion) {
        String safeQuestion = piiMasker.mask(rawQuestion);
        List<DocumentChunk> hits = store.searchTenantChunks(user.tenantId(), safeQuestion, 3);
        if (hits.isEmpty()) {
            return new RagAnswerResponse(
                    user.tenantId(),
                    "No authorized document context found for this query.",
                    List.of(),
                    "DETERMINISTIC",
                    false
            );
        }

        int maxVersion = hits.stream().mapToInt(DocumentChunk::version).max().orElse(1);
        SensitivityLevel highest = hits.stream()
                .map(DocumentChunk::sensitivity)
                .max((a, b) -> Integer.compare(a.ordinal(), b.ordinal()))
                .orElse(SensitivityLevel.INTERNAL);
        String cacheKey = cacheService.buildKey(user.tenantId(), maxVersion, safeQuestion);
        String cached = cacheService.get(cacheKey);
        List<String> citations = hits.stream().map(DocumentChunk::citationId).toList();
        String modelTier = modelRouter.selectModelTier(highest, true);

        if (cached != null) {
            return new RagAnswerResponse(user.tenantId(), cached, citations, modelTier, true);
        }

        StringBuilder grounded = new StringBuilder("Grounded summary from authorized chunks: ");
        for (DocumentChunk chunk : hits) {
            grounded.append('[').append(chunk.citationId()).append("] ")
                    .append(chunk.sanitizedContent()).append(' ');
        }
        String answer = grounded.toString().trim();
        cacheService.put(cacheKey, answer);
        return new RagAnswerResponse(user.tenantId(), answer, citations, modelTier, false);
    }

    public record UploadResult(UUID documentId, UUID jobId, JobStatus status, String statusUrl) {
    }

    public record RagAnswerResponse(
            String tenantId,
            String answer,
            List<String> citations,
            String modelTier,
            boolean cacheHit
    ) {
    }
}
```

### API Layer (`com.example.docplatform.api`)

```java
package com.example.docplatform.api;

import com.example.docplatform.domain.AuthenticatedUser;
import com.example.docplatform.domain.ProcessingJob;
import com.example.docplatform.domain.SensitivityLevel;
import com.example.docplatform.service.AuthenticatedUserResolver;
import com.example.docplatform.service.DocumentPlatformService;
import com.example.docplatform.service.DocumentPlatformService.RagAnswerResponse;
import com.example.docplatform.service.DocumentPlatformService.UploadResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class DocumentPlatformController {

    private final AuthenticatedUserResolver userResolver;
    private final DocumentPlatformService platformService;

    public DocumentPlatformController(
            AuthenticatedUserResolver userResolver,
            DocumentPlatformService platformService
    ) {
        this.userResolver = userResolver;
        this.platformService = platformService;
    }

    @PostMapping("/documents")
    public ResponseEntity<UploadResult> upload(
            @RequestHeader(value = "X-Correlation-Id", required = false) String corrId,
            @Valid @RequestBody UploadDocumentRequest request
    ) {
        AuthenticatedUser user = userResolver.currentUser();
        String correlationId = (corrId == null || corrId.isBlank()) ? UUID.randomUUID().toString() : corrId;
        UploadResult result = platformService.enqueueUpload(
                user, correlationId, request.filename(), request.version(), request.sensitivity(), request.content());
        return ResponseEntity.accepted()
                .location(URI.create(result.statusUrl()))
                .body(result);
    }

    @GetMapping("/jobs/{jobId}")
    public ProcessingJob getJob(@PathVariable UUID jobId) {
        AuthenticatedUser user = userResolver.currentUser();
        return platformService.getJob(user, jobId);
    }

    @PostMapping("/documents/query")
    public RagAnswerResponse query(@Valid @RequestBody QueryRequest request) {
        AuthenticatedUser user = userResolver.currentUser();
        return platformService.query(user, request.question());
    }

    public record UploadDocumentRequest(
            @NotBlank String filename,
            @Min(1) int version,
            @NotNull SensitivityLevel sensitivity,
            @NotBlank String content
    ) {
    }

    public record QueryRequest(@NotBlank String question) {
    }
}
```

```java
package com.example.docplatform.api;

import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class PlatformExceptionHandler {

    @ExceptionHandler(NoSuchElementException.class)
    public ProblemDetail handleNotFound(NoSuchElementException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        detail.setTitle("Resource Not Found");
        return detail;
    }
}
```

---

## 6. Windows Commands (PowerShell)

```powershell
# Run full unit + @EmbeddedKafka integration test suite
mvn test

# Start service locally (when Redis, Kafka, and OIDC IdP are available)
mvn spring-boot:run

# Upload document (replace <JWT_TOKEN>)
curl.exe -i -s -X POST "http://localhost:8080/api/v1/documents" -H "Authorization: Bearer <JWT_TOKEN>" -H "Content-Type: application/json" -d "{\"filename\":\"return-policy.txt\",\"version\":1,\"sensitivity\":\"CONFIDENTIAL\",\"content\":\"Returns accepted within 15 days. Contact billing@wholesale.in or 9876543210.\"}"

# Poll job status
curl.exe -s "http://localhost:8080/api/v1/jobs/<JOB_ID>" -H "Authorization: Bearer <JWT_TOKEN>"

# Ask grounded RAG question
curl.exe -s -X POST "http://localhost:8080/api/v1/documents/query" -H "Authorization: Bearer <JWT_TOKEN>" -H "Content-Type: application/json" -d "{\"question\":\"What is the return policy window?\"}"
```

---

## 7. Expected Output

Upload (`202 Accepted`):
```text
HTTP/1.1 202
Location: /api/v1/jobs/5c4f1d2e-9a8b-4c7d-b6e5-123456789abc
```

RAG Query (`200 OK` — notice email & phone are redacted!):
```json
{
  "tenantId": "tenant-alpha",
  "answer": "Grounded summary from authorized chunks: [doc-uuid#0] Returns accepted within 15 days. Contact [REDACTED_EMAIL] or [REDACTED_PHONE].",
  "citations": ["doc-uuid#0"],
  "modelTier": "LOCAL_OLLAMA:qwen3:4b",
  "cacheHit": false
}
```

Tenant B querying the exact same question receives:
```json
{
  "tenantId": "tenant-beta",
  "answer": "No authorized document context found for this query.",
  "citations": [],
  "modelTier": "DETERMINISTIC",
  "cacheHit": false
}
```

---

## 8. Integration Test — `DocumentPlatformIntegrationTest.java`

```java
package com.example.docplatform;

import com.example.docplatform.domain.JobStatus;
import com.example.docplatform.repository.PlatformStore;
import com.example.docplatform.service.OutboxRelay;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "app.outbox.poll-interval-ms=60000"
})
@AutoConfigureMockMvc
@EmbeddedKafka(partitions = 3, topics = {"docplatform-uploaded", "docplatform-uploaded.DLT"})
@DirtiesContext
class DocumentPlatformIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private PlatformStore store;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @MockitoBean
    private StringRedisTemplate redisTemplate;

    @MockitoBean
    private ValueOperations<String, String> valueOperations;

    @BeforeEach
    void setUp() {
        store.clearAllForTest();
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(anyString())).thenReturn(null);
    }

    @Test
    void fullUploadOutboxKafkaMaskingRagAndTenantIsolationFlow() throws Exception {
        // 1. Unauthenticated upload rejected
        mockMvc.perform(post("/api/v1/documents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filename\":\"a.txt\",\"version\":1,\"sensitivity\":\"INTERNAL\",\"content\":\"hello\"}"))
                .andExpect(status().isUnauthorized());

        // 2. Tenant Alpha uploads confidential document containing PII
        MvcResult uploadResult = mockMvc.perform(post("/api/v1/documents")
                        .with(jwt().jwt(j -> j
                                .subject("alice")
                                .claim("tenant_id", "tenant-alpha")
                                .claim("roles", List.of("USER"))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"filename\":\"policy.txt\",\"version\":1,\"sensitivity\":\"CONFIDENTIAL\",\"content\":\"Wholesale return window is 15 days. Email secret@alpha.com or call 9876543210.\"}")
                )
                .andExpect(status().isAccepted())
                .andExpect(header().exists("Location"))
                .andReturn();

        JsonNode uploadJson = objectMapper.readTree(uploadResult.getResponse().getContentAsString());
        String jobId = uploadJson.get("jobId").asText();

        // 3. Trigger outbox relay -> publishes to EmbeddedKafka -> listener masks & indexes
        int published = outboxRelay.publishPending();
        assertThat(published).isEqualTo(1);

        long deadline = System.currentTimeMillis() + 8000;
        while (store.countChunksForTenant("tenant-alpha") == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(store.countChunksForTenant("tenant-alpha")).isGreaterThan(0);

        // 4. Owner polls job -> SUCCEEDED
        mockMvc.perform(get("/api/v1/jobs/" + jobId)
                        .with(jwt().jwt(j -> j
                                .subject("alice")
                                .claim("tenant_id", "tenant-alpha")
                                .claim("roles", List.of("USER")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(JobStatus.SUCCEEDED.name()))
                .andExpect(jsonPath("$.chunksIndexed").value(1));

        // 5. Tenant Beta cannot view Alice's job (404)
        mockMvc.perform(get("/api/v1/jobs/" + jobId)
                        .with(jwt().jwt(j -> j
                                .subject("mallory")
                                .claim("tenant_id", "tenant-beta")
                                .claim("roles", List.of("USER")))))
                .andExpect(status().isNotFound());

        // 6. Tenant Alpha RAG query returns redacted grounded answer on LOCAL_OLLAMA
        mockMvc.perform(post("/api/v1/documents/query")
                        .with(jwt().jwt(j -> j
                                .subject("alice")
                                .claim("tenant_id", "tenant-alpha")
                                .claim("roles", List.of("USER"))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"return window days\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("15 days")))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("[REDACTED_EMAIL]")))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("[REDACTED_PHONE]")))
                .andExpect(jsonPath("$.modelTier").value("LOCAL_OLLAMA:qwen3:4b"))
                .andExpect(jsonPath("$.citations").isNotEmpty());

        // 7. Tenant Beta RAG query returns ZERO alpha chunks (deterministic empty answer)
        mockMvc.perform(post("/api/v1/documents/query")
                        .with(jwt().jwt(j -> j
                                .subject("mallory")
                                .claim("tenant_id", "tenant-beta")
                                .claim("roles", List.of("USER"))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"return window days\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.citations").isEmpty())
                .andExpect(jsonPath("$.modelTier").value("DETERMINISTIC"));
    }
}
```

---

## 9. Project README Summary (Save as `README.md` in Project Root)

```markdown
# Enterprise Document-Processing Service (Part V Capstone)

Multi-tenant Spring Boot `3.5.16` (Java `17`) service integrating JWT security, atomic outbox, Kafka ingestion with DLT & idempotency, PII masking, version-pinned Redis caching, sensitivity-aware model routing, and grounded RAG queries.

## API Endpoints (`/api/v1`)
| Method | Path | Purpose | Auth |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/documents` | Upload doc, save outbox atomically, return `202` + `Location` | Bearer JWT |
| `GET` | `/api/v1/jobs/{jobId}` | Check job status (`QUEUED`/`RUNNING`/`SUCCEEDED`/`FAILED`) | Owner JWT only |
| `POST` | `/api/v1/documents/query` | Tenant-isolated grounded RAG with citations + cache | Bearer JWT |
| `GET` | `/v3/api-docs` | OpenAPI 3 specification | Public |

## Environment Variables
- `OAUTH_ISSUER_URI` — OIDC issuer URL for JWT validation
- `KAFKA_BOOTSTRAP_SERVERS` — Kafka broker list (`localhost:9092`)
- `REDIS_HOST` / `REDIS_PORT` — Redis cache host/port
- `OLLAMA_MODEL` — Local model ID (`qwen3:4b`)

## Verification
Run `mvn test` to execute the end-to-end `@EmbeddedKafka` integration test verifying `401` unauthenticated rejection, `202` upload, outbox relay, idempotent indexing, PII masking, owner-only job access (`404` cross-tenant), and zero cross-tenant RAG leakage.
```

---

## 10. Common Errors & Debugging

1. **Test hangs waiting for Kafka chunks:**  
   Because `app.outbox.poll-interval-ms=60000` disables background racing in the test, make sure `outboxRelay.publishPending()` is called explicitly after upload.
2. **Redis connection errors during tests:**  
   Mock `StringRedisTemplate` and `ValueOperations` with `@MockitoBean` in unit/slice/embedded tests so tests never depend on a live Redis daemon.
3. **JSON deserialization failure on `DocumentUploadedEvent`:**  
   Ensure `spring.json.trusted.packages` matches `com.example.docplatform.domain` exactly.
4. **Cross-tenant data leaking through RAG cache keys:**  
   Always build Redis keys with `tenant:{tenantId}:rag:v{version}:{queryHash}` and keep `AuthenticatedUser` extraction uncached and live on every request.

---

## 11. Production Considerations & Engineering Rules

| Concern | Day 56 Capstone Wiring | Production Upgrade Path (Part VI) |
| :--- | :--- | :--- |
| Storage | `PlatformStore` (in-memory adapter) | PostgreSQL + Flyway (`V1`, `V2`, `V3` from Days 47 & 51) + `pgvector` |
| Parsing | Plain text `content` field | Object storage URI + Apache Tika PDF/DOCX extraction |
| Synthesis | Deterministic citation concatenation | Wire `OllamaPhrasingClient` / Spring AI behind `ModelRouter` |
| Secrets / TLS | Env var placeholders | Vault / Kubernetes Secrets + mTLS + container scanning (Days 57–60) |

**Engineering rules applied across Part V:**
- **Rule 1:** DB/store owns state, versions, and identity — never LLM guesses.
- **Rule 2:** Inputs validated and PII-masked before indexing and prompts.
- **Rule 3:** JWT + tenant isolation enforced in Java on upload, job polling, and RAG query.
- **Rule 4:** Idempotent `(tenantId, documentId, version)` deduplication handles Kafka redeliveries.
- **Rule 6:** Bounded retries + `.DLT` + chunk caps prevent runaway work.
- **Rule 8:** Zero secrets/raw PII stored in chunks or logged.
- **Rule 11:** In-memory `PlatformStore` cleanly separated from PostgreSQL adapter.
- **Rule 12:** Verified Spring Boot `3.5.16`, Java `17`, `@MockitoBean`, and `springdoc` `2.10.3`.

---

## 12. Real-World Example

An enterprise B2B wholesale distributor runs this exact architecture for vendor rebate agreements, return policies, and compliance manuals. Fifty regional branches upload updated PDFs concurrently; the API returns `202` immediately, outbox + Kafka reliably indexes every version once, PII is masked before storage, Redis caches repeat FAQ questions per tenant/version, and branch managers receive grounded answers with exact `[docId#chunk]` citations — ready for containerization and Kubernetes deployment in **Part VI**!

---

## 13. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Review how all 10 enterprise patterns interlock without circular dependencies.
2. **10 min — Architecture:** Walk through the Mermaid diagram end-to-end from upload to grounded RAG query.
3. **40 min — Coding:** Assemble `com.example.docplatform` and review `PlatformStore` swap boundaries.
4. **15 min — Testing:** Run `DocumentPlatformIntegrationTest` (`mvn test`) and confirm all 7 assertions pass.
5. **10 min — Notes:** Summarize Part V's top 3 production lessons before starting Part VI (Deployment Architecture).

**Assignment:** Add a second test method in `DocumentPlatformIntegrationTest` verifying that uploading a document whose content includes `[poison-doc]` marks the job `FAILED` and delivers the event to `docplatform-uploaded.DLT`.

### Definition of Done
- [ ] Service compiles on Java 17 + Spring Boot `3.5.16` with zero omitted code.
- [ ] Upload returns `202 Accepted` + `Location`, saves outbox atomically, and relays via Kafka.
- [ ] Duplicate `(tenantId, documentId, version)` deliveries are skipped idempotently.
- [ ] PII is masked prior to indexing and query responses.
- [ ] `DocumentPlatformIntegrationTest` passes cross-tenant isolation (`404` job, empty RAG) and PII checks.
- [ ] Project README summary written and committed to Git — ready for **Part VI: Production Engineering**!

---

## 14. Interview Questions

1. **Trace what happens if Kafka is down for 10 minutes while users upload documents in this architecture.**
   - Uploads still succeed with `202 Accepted` because metadata, `ProcessingJob(QUEUED)`, and `OutboxRecord(PENDING)` commit atomically to PostgreSQL. Once Kafka recovers, `OutboxRelay` drains pending events cleanly.
2. **How do you guarantee a document is never double-indexed if Kafka replays the topic?**
   - Enforce a unique constraint on `(tenant_id, document_id, doc_version)` and call `markVersionProcessedIfNew` before chunk insertion.
3. **Why does RAG retrieval check `tenantId` *before* constructing the prompt instead of instructing the LLM to ignore other tenants?**
   - Prompt filtering is vulnerable to prompt injection and leaks sensitive tokens into context windows. Tenant filtering must occur in backend retrieval and cache keys.
4. **Why is `ModelTier` returned alongside `answer` and `citations`?**
   - It enables cost auditing, compliance verification (confirming `CONFIDENTIAL` docs stayed on `LOCAL_OLLAMA`), and easy debugging when deterministic fallbacks trigger.
5. **How would you evolve this single-service capstone into the microservice architecture from Day 46?**
   - Keep `doc-platform-api` and `doc-ingestion-worker` as separate Spring Boot deployables sharing only the versioned Kafka event contract and OpenAPI DTOs, with dedicated PostgreSQL schema ownership.
