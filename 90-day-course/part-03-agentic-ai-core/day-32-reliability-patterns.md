# Day 32 — Reliability Patterns

| Attribute | Details |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 32 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Resilience4j 2.4.0 \| H2` |
| **Deliverable** | Retryable `InventoryLookup` (timeout + circuit breaker + fallback), idempotent `DraftInvoiceCommand` with `idempotency_keys` table, and `OrderDraftSagaService` with compensation rollback |
| **Navigation** | [← Day 31 — Observability](./day-31-observability.md) · [Index](../README.md) · [Day 33 — Multi-Agent Systems →](./day-33-multi-agent-systems.md) |

---

## 1. Concept

### Simple English
LLMs, inventory APIs, and notification gateways **will fail** — timeouts, network blips, rate limits, and half-completed workflows happen every day. Naive retry loops make things *worse*: retrying a *write* command without an idempotency key creates **duplicate invoices**, and failing halfway through a multi-step flow leaves **stock stuck as reserved forever**!

Today we implement all **7 enterprise reliability patterns** on real wholesale workflows:
1. **Retry (only for transient, idempotent reads):** `InventoryLookup` retries up to 3 times on `TransientInventoryException` — never on `400 Bad Request`.
2. **Timeout:** Caps every call at a strict deadline (e.g., 500 ms) so one hung dependency never exhausts Tomcat threads.
3. **Circuit Breaker:** When failures cross a threshold (e.g., 50% of calls), trip `OPEN` immediately so failing dependencies can recover instead of getting hammered.
4. **Fallback:** When retries exhaust or the circuit opens, return a clean deterministic degraded response (`source = "FALLBACK_UNAVAILABLE"`, never invented stock numbers!).
5. **Idempotency:** `DraftInvoiceCommand` carries a client/workflow `idempotencyKey` persisted in a unique DB table (`idempotency_keys`). Sending the same command twice returns the *original* draft invoice instead of creating a duplicate!
6. **Saga:** Orchestrates a multi-step business workflow across independent steps without holding a giant database lock:
   `Reserve Stock → Create Draft Invoice → Notify Warehouse/Customer`
7. **Compensation:** If step 2 (`createDraft`) or step 3 (`notify`) fails after stock was already reserved in step 1, execute a compensating action (`releaseReservation`) to restore stock cleanly!

### Natural Hinglish
Ek baat dil pe likh lo: **Read retry karna safe hai, blind write retry karna disaster hai!**
Socho wholesale agent ne `create_draft_invoice` call kiya, network 5 second pe timeout ho gaya, par server pe invoice ban chuka tha. Agar agent ne blindly retry kiya toh **double billing ho jaayegi**!
- **Read (`InventoryLookup`)** → Retry + Timeout + Circuit Breaker + Fallback.
- **Write (`DraftInvoiceCommand`)** → Mandatory `idempotencyKey` unique DB table (`idempotency_keys`)!
- **Multi-step workflow** → **Saga + Compensation**: stock reserve kiya → invoice fail hua ya notification fail hua → turant `releaseReservation()` chala kar stock wapas free kar do!

### Why & When to Use It (and When NOT to)
- **Use retries** only for *transient* failures on *idempotent* operations (reads or keyed writes).
- **Use Saga + compensation** when a workflow spans services/APIs that cannot share one ACID `@Transactional` commit.
- **Do NOT:**
  - Retry deterministic validation errors (`IllegalArgumentException`, `401/403`, `NOT_FOUND`).
  - Fabricate a fake stock quantity in a fallback — degrade honestly!
  - Assume compensation always succeeds — log `COMPENSATION_FAILED` for manual ops reconciliation if rollback throws.

---

## 2. Internals (Under the Hood)

1. **Programmatic Resilience4j Decorators (`Retry`, `CircuitBreaker`, `TimeLimiter`):**
   Instead of relying on hidden Spring AOP proxy magic (which silently fails on self-invocation `this.foo()`!), we compose Resilience4j `2.4.0` primitives explicitly:
   - Outermost: **Fallback** (`try/catch`) catches exhausted retries, `CallNotPermittedException` (open circuit), and `TimeoutException`.
   - Middle: **Retry** wraps transient exceptions (`TransientInventoryException`, `TimeoutException`), skipping non-retryable exceptions.
   - Inner: **CircuitBreaker** tracks failure rate across a sliding window.
   - Innermost: **TimeLimiter** runs the supplier on a bounded executor (`CompletableFuture.supplyAsync(..., executor)`) and cancels if it exceeds `timeoutDuration`.
2. **Idempotency Table (`idempotency_keys`):**
   Uses a `@Column(unique = true, nullable = false)` constraint on `idempotency_key`. On duplicate retry:
   - Fast path: `findByIdempotencyKey(key)` returns stored `draftInvoiceId` immediately.
   - Race condition path: if two concurrent threads pass the check simultaneously, the database `UNIQUE` constraint rejects the second insert with `DataIntegrityViolationException`, and we catch it and return the winner's persisted record!
3. **Saga State Machine (`OrderDraftSagaService`):**
   - Step 1 creates a `StockReservationEntity` with status `RESERVED`.
   - Step 2 calls `IdempotentDraftInvoiceService.createDraft(...)` using a deterministic derived key (`sagaId + "-draft-invoice"`).
   - Step 3 calls `NotificationGateway.sendDraftCreated(...)`.
   - On any exception in Step 2 or Step 3: invokes `reservationService.release(reservationId)`, flipping reservation status to `RELEASED` and returning `SagaResult(COMPENSATED, ...)`. If releasing itself throws, returns `SagaResult(COMPENSATION_FAILED, ...)` and logs an ops alert!

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    A["OrderDraftSagaRequest (sagaId, idempotencyKey, sku, qty)"] --> B["Step 1: Reserve Stock (Status: RESERVED)"]
    B --> C["Step 2: IdempotentDraftInvoiceService (Check idempotency_keys)"]
    C -->|"Key Exists"| D["Return Existing Draft Invoice ID"]
    C -->|"New Key"| E["Insert draft_invoices + idempotency_keys"]
    E --> F["Step 3: NotificationGateway.sendDraftCreated"]
    F -->|"Success"| G["SagaResult: COMPLETED"]
    C -->|"Failure"| H["Compensate: Release Stock Reservation"]
    F -->|"Failure"| H
    H -->|"Released OK"| I["SagaResult: COMPENSATED"]
    H -->|"Release Failed"| J["SagaResult: COMPENSATION_FAILED (Ops Alert)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
com.example.agentic
└── reliability/                                  [NEW - Day 32]
    ├── TransientInventoryException.java
    ├── InventorySnapshot.java
    ├── InventoryBackendClient.java
    ├── InventoryLookup.java
    ├── ReliabilityConfig.java
    ├── DraftInvoiceCommand.java
    ├── DraftInvoiceResult.java
    ├── DraftInvoiceEntity.java
    ├── DraftInvoiceRepository.java
    ├── IdempotencyRecordEntity.java
    ├── IdempotencyRecordRepository.java
    ├── IdempotentDraftInvoiceService.java
    ├── StockReservationEntity.java
    ├── StockReservationRepository.java
    ├── InventoryReservationService.java
    ├── NotificationGateway.java
    ├── OrderDraftSagaService.java
    └── ReliabilityController.java
src/test/java/com/example/agentic/reliability/    [NEW - Day 32]
├── InventoryLookupReliabilityTest.java
└── OrderDraftSagaIntegrationTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Spring Boot `3.5.16`, Java `17`, Resilience4j `2.4.0`)

```xml
<dependencies>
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
        <groupId>io.github.resilience4j</groupId>
        <artifactId>resilience4j-spring-boot3</artifactId>
        <version>2.4.0</version>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-aop</artifactId>
    </dependency>
</dependencies>
```

> [!NOTE]
> Verify `io.github.resilience4j:resilience4j-spring-boot3:2.4.0` availability in your Maven repository per Engineering Rule 12. (If you ever switch from programmatic decorators to `@Retry` / `@CircuitBreaker` annotations, `spring-boot-starter-aop` is required.)

### `src/main/resources/application.yml`

```yaml
spring:
  datasource:
    url: jdbc:h2:mem:agenticdb;DB_CLOSE_DELAY=-1
    driver-class-name: org.h2.Driver
    username: sa
    password: ""
  jpa:
    hibernate:
      ddl-auto: update
    open-in-view: false

agentic:
  reliability:
    inventory-max-attempts: 3
    inventory-wait-ms: 100
    inventory-timeout-ms: 500
    circuit-failure-rate-percent: 50
    circuit-min-calls: 4
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Retryable Inventory Read (`TransientInventoryException.java`, `InventorySnapshot.java`, `InventoryBackendClient.java`, `ReliabilityConfig.java`, `InventoryLookup.java`)

```java
package com.example.agentic.reliability;

public class TransientInventoryException extends RuntimeException {
    public TransientInventoryException(String message) {
        super(message);
    }

    public TransientInventoryException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

```java
package com.example.agentic.reliability;

import java.time.Instant;

public record InventorySnapshot(
        String sku,
        int availableQty,
        boolean degradedFallback,
        String source,
        String message,
        Instant timestamp
) {
}
```

```java
package com.example.agentic.reliability;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;

public interface InventoryBackendClient {
    InventorySnapshot fetchAuthoritativeStock(String sku);
}

@Component
class StubInventoryBackendClient implements InventoryBackendClient {

    private static final Map<String, Integer> STOCK = Map.of(
            "RICE-BASMATI-25KG", 42,
            "OIL-SUNFLOWER-15L", 6,
            "SUGAR-WHITE-50KG", 110
    );

    @Override
    public InventorySnapshot fetchAuthoritativeStock(String sku) {
        Integer qty = STOCK.get(sku);
        if (qty == null) {
            throw new IllegalArgumentException("Unknown SKU: " + sku);
        }
        return new InventorySnapshot(sku, qty, false, "AUTHORITATIVE_DB", "OK", Instant.now());
    }
}
```

```java
package com.example.agentic.reliability;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.concurrent.TimeoutException;

@Configuration
public class ReliabilityConfig {

    @Bean
    public Retry inventoryRetry(
            @Value("${agentic.reliability.inventory-max-attempts:3}") int maxAttempts,
            @Value("${agentic.reliability.inventory-wait-ms:100}") long waitMs
    ) {
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(maxAttempts)
                .waitDuration(Duration.ofMillis(waitMs))
                .retryExceptions(TransientInventoryException.class, TimeoutException.class)
                .ignoreExceptions(IllegalArgumentException.class)
                .build();
        return Retry.of("inventoryLookupRetry", config);
    }

    @Bean
    public CircuitBreaker inventoryCircuitBreaker(
            @Value("${agentic.reliability.circuit-failure-rate-percent:50}") float failureRate,
            @Value("${agentic.reliability.circuit-min-calls:4}") int minCalls
    ) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(minCalls)
                .failureRateThreshold(failureRate)
                .waitDurationInOpenState(Duration.ofSeconds(15))
                .ignoreExceptions(IllegalArgumentException.class)
                .build();
        return CircuitBreaker.of("inventoryLookupBreaker", config);
    }

    @Bean
    public TimeLimiter inventoryTimeLimiter(
            @Value("${agentic.reliability.inventory-timeout-ms:500}") long timeoutMs
    ) {
        TimeLimiterConfig config = TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofMillis(timeoutMs))
                .cancelRunningFuture(true)
                .build();
        return TimeLimiter.of("inventoryLookupTimeout", config);
    }
}
```

```java
package com.example.agentic.reliability;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

@Service
public class InventoryLookup {

    private static final Logger log = LoggerFactory.getLogger(InventoryLookup.class);

    private final InventoryBackendClient backendClient;
    private final Retry retry;
    private final CircuitBreaker circuitBreaker;
    private final TimeLimiter timeLimiter;
    private final ExecutorService executorService;

    public InventoryLookup(
            InventoryBackendClient backendClient,
            Retry inventoryRetry,
            CircuitBreaker inventoryCircuitBreaker,
            TimeLimiter inventoryTimeLimiter
    ) {
        this.backendClient = backendClient;
        this.retry = inventoryRetry;
        this.circuitBreaker = inventoryCircuitBreaker;
        this.timeLimiter = inventoryTimeLimiter;
        this.executorService = Executors.newFixedThreadPool(4);
    }

    public InventorySnapshot lookup(String sku) {
        Supplier<InventorySnapshot> timedCall = () -> {
            try {
                return timeLimiter.executeFutureSupplier(
                        () -> CompletableFuture.supplyAsync(
                                () -> backendClient.fetchAuthoritativeStock(sku),
                                executorService
                        )
                );
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new TransientInventoryException("Inventory lookup failed or timed out", ex);
            }
        };

        Supplier<InventorySnapshot> protectedCall = Retry.decorateSupplier(
                retry,
                CircuitBreaker.decorateSupplier(circuitBreaker, timedCall)
        );

        try {
            return protectedCall.get();
        } catch (IllegalArgumentException ex) {
            // Deterministic client error: do NOT retry or disguise as fallback
            throw ex;
        } catch (CallNotPermittedException ex) {
            log.warn("Circuit breaker OPEN for inventory lookup sku={}", sku);
            return fallback(sku, "Inventory service circuit breaker is OPEN; live stock unavailable.");
        } catch (Exception ex) {
            log.warn("Inventory lookup exhausted retries for sku={} error={}", sku, ex.getClass().getSimpleName());
            return fallback(sku, "Inventory service temporarily unavailable; do NOT promise stock without recheck.");
        }
    }

    private InventorySnapshot fallback(String sku, String message) {
        // Rule 1 & Rule 9: NEVER invent fake stock quantity in fallback!
        return new InventorySnapshot(sku, -1, true, "FALLBACK_UNAVAILABLE", message, Instant.now());
    }

    @PreDestroy
    void shutdown() {
        executorService.shutdownNow();
    }
}
```

### 5.2 Idempotent Write (`DraftInvoiceCommand.java`, `DraftInvoiceResult.java`, Entities, Repositories, `IdempotentDraftInvoiceService.java`)

```java
package com.example.agentic.reliability;

import java.math.BigDecimal;

public record DraftInvoiceCommand(
        String idempotencyKey,
        String customerCode,
        String sku,
        int quantity,
        BigDecimal unitPriceInr
) {
}
```

```java
package com.example.agentic.reliability;

public record DraftInvoiceResult(
        Long draftInvoiceId,
        String idempotencyKey,
        String status,
        boolean replayedFromIdempotencyStore
) {
}
```

```java
package com.example.agentic.reliability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "draft_invoices")
public class DraftInvoiceEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String customerCode;

    @Column(nullable = false)
    private String sku;

    @Column(nullable = false)
    private int quantity;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmountInr;

    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private Instant createdAt;

    protected DraftInvoiceEntity() {
    }

    public DraftInvoiceEntity(
            String customerCode,
            String sku,
            int quantity,
            BigDecimal totalAmountInr,
            String status,
            Instant createdAt
    ) {
        this.customerCode = customerCode;
        this.sku = sku;
        this.quantity = quantity;
        this.totalAmountInr = totalAmountInr;
        this.status = status;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getStatus() {
        return status;
    }
}
```

```java
package com.example.agentic.reliability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyRecordEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 128)
    private String idempotencyKey;

    @Column(nullable = false)
    private Long draftInvoiceId;

    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private Instant createdAt;

    protected IdempotencyRecordEntity() {
    }

    public IdempotencyRecordEntity(String idempotencyKey, Long draftInvoiceId, String status, Instant createdAt) {
        this.idempotencyKey = idempotencyKey;
        this.draftInvoiceId = draftInvoiceId;
        this.status = status;
        this.createdAt = createdAt;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Long getDraftInvoiceId() {
        return draftInvoiceId;
    }

    public String getStatus() {
        return status;
    }
}
```

```java
package com.example.agentic.reliability;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DraftInvoiceRepository extends JpaRepository<DraftInvoiceEntity, Long> {
}
```

```java
package com.example.agentic.reliability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecordEntity, Long> {
    Optional<IdempotencyRecordEntity> findByIdempotencyKey(String idempotencyKey);
}
```

```java
package com.example.agentic.reliability;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

@Service
public class IdempotentDraftInvoiceService {

    private final DraftInvoiceRepository draftInvoiceRepository;
    private final IdempotencyRecordRepository idempotencyRepository;

    public IdempotentDraftInvoiceService(
            DraftInvoiceRepository draftInvoiceRepository,
            IdempotencyRecordRepository idempotencyRepository
    ) {
        this.draftInvoiceRepository = draftInvoiceRepository;
        this.idempotencyRepository = idempotencyRepository;
    }

    @Transactional
    public DraftInvoiceResult createDraft(DraftInvoiceCommand command) {
        if (command.idempotencyKey() == null || command.idempotencyKey().isBlank()) {
            throw new IllegalArgumentException("idempotencyKey is required for draft invoice creation");
        }
        if (command.quantity() <= 0) {
            throw new IllegalArgumentException("quantity must be greater than zero");
        }
        if (command.unitPriceInr() == null || command.unitPriceInr().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("unitPriceInr must be positive");
        }

        Optional<IdempotencyRecordEntity> existing =
                idempotencyRepository.findByIdempotencyKey(command.idempotencyKey());
        if (existing.isPresent()) {
            IdempotencyRecordEntity rec = existing.get();
            return new DraftInvoiceResult(rec.getDraftInvoiceId(), rec.getIdempotencyKey(), rec.getStatus(), true);
        }

        BigDecimal total = command.unitPriceInr().multiply(BigDecimal.valueOf(command.quantity()));
        DraftInvoiceEntity savedDraft = draftInvoiceRepository.saveAndFlush(new DraftInvoiceEntity(
                command.customerCode(),
                command.sku(),
                command.quantity(),
                total,
                "DRAFT_CREATED",
                Instant.now()
        ));

        try {
            IdempotencyRecordEntity savedKey = idempotencyRepository.saveAndFlush(new IdempotencyRecordEntity(
                    command.idempotencyKey(),
                    savedDraft.getId(),
                    savedDraft.getStatus(),
                    Instant.now()
            ));
            return new DraftInvoiceResult(
                    savedKey.getDraftInvoiceId(),
                    savedKey.getIdempotencyKey(),
                    savedKey.getStatus(),
                    false
            );
        } catch (DataIntegrityViolationException ex) {
            // Concurrent request won the unique-key race; roll back happens outside or fetch existing
            IdempotencyRecordEntity winner = idempotencyRepository
                    .findByIdempotencyKey(command.idempotencyKey())
                    .orElseThrow(() -> ex);
            return new DraftInvoiceResult(
                    winner.getDraftInvoiceId(),
                    winner.getIdempotencyKey(),
                    winner.getStatus(),
                    true
            );
        }
    }
}
```

### 5.3 Saga & Compensation (`StockReservationEntity.java`, `StockReservationRepository.java`, `InventoryReservationService.java`, `NotificationGateway.java`, `OrderDraftSagaService.java`, `ReliabilityController.java`)

```java
package com.example.agentic.reliability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "stock_reservations")
public class StockReservationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String sagaId;

    @Column(nullable = false)
    private String sku;

    @Column(nullable = false)
    private int quantity;

    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private Instant updatedAt;

    protected StockReservationEntity() {
    }

    public StockReservationEntity(String sagaId, String sku, int quantity, String status, Instant updatedAt) {
        this.sagaId = sagaId;
        this.sku = sku;
        this.quantity = quantity;
        this.status = status;
        this.updatedAt = updatedAt;
    }

    public Long getId() {
        return id;
    }

    public String getSagaId() {
        return sagaId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }
}
```

```java
package com.example.agentic.reliability;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface StockReservationRepository extends JpaRepository<StockReservationEntity, Long> {
    Optional<StockReservationEntity> findBySagaId(String sagaId);
}
```

```java
package com.example.agentic.reliability;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class InventoryReservationService {

    private final StockReservationRepository repository;

    public InventoryReservationService(StockReservationRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public StockReservationEntity reserve(String sagaId, String sku, int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Reservation quantity must be positive");
        }
        return repository.findBySagaId(sagaId)
                .orElseGet(() -> repository.saveAndFlush(
                        new StockReservationEntity(sagaId, sku, quantity, "RESERVED", Instant.now())
                ));
    }

    @Transactional
    public void release(Long reservationId) {
        StockReservationEntity entity = repository.findById(reservationId)
                .orElseThrow(() -> new IllegalStateException("Reservation not found: " + reservationId));
        entity.setStatus("RELEASED");
        repository.saveAndFlush(entity);
    }
}
```

```java
package com.example.agentic.reliability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

public interface NotificationGateway {
    void sendDraftCreated(String customerCode, Long draftInvoiceId, boolean simulateFailure);
}

@Component
class LoggingNotificationGateway implements NotificationGateway {

    private static final Logger log = LoggerFactory.getLogger(LoggingNotificationGateway.class);

    @Override
    public void sendDraftCreated(String customerCode, Long draftInvoiceId, boolean simulateFailure) {
        if (simulateFailure) {
            throw new RuntimeException("Notification provider returned 503 Service Unavailable");
        }
        log.info("Notification sent for customer={} draftInvoiceId={}", customerCode, draftInvoiceId);
    }
}
```

```java
package com.example.agentic.reliability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

@Service
public class OrderDraftSagaService {

    private static final Logger log = LoggerFactory.getLogger(OrderDraftSagaService.class);

    private final InventoryReservationService reservationService;
    private final IdempotentDraftInvoiceService draftInvoiceService;
    private final NotificationGateway notificationGateway;

    public OrderDraftSagaService(
            InventoryReservationService reservationService,
            IdempotentDraftInvoiceService draftInvoiceService,
            NotificationGateway notificationGateway
    ) {
        this.reservationService = reservationService;
        this.draftInvoiceService = draftInvoiceService;
        this.notificationGateway = notificationGateway;
    }

    public SagaOutcome execute(SagaRequest request) {
        StockReservationEntity reservation = reservationService.reserve(
                request.sagaId(),
                request.sku(),
                request.quantity()
        );

        Long draftInvoiceId = null;
        try {
            if (request.simulateDraftFailure()) {
                throw new RuntimeException("Billing service failed to persist draft invoice");
            }
            DraftInvoiceCommand cmd = new DraftInvoiceCommand(
                    request.idempotencyKey(),
                    request.customerCode(),
                    request.sku(),
                    request.quantity(),
                    request.unitPriceInr()
            );
            DraftInvoiceResult draftResult = draftInvoiceService.createDraft(cmd);
            draftInvoiceId = draftResult.draftInvoiceId();

            notificationGateway.sendDraftCreated(
                    request.customerCode(),
                    draftInvoiceId,
                    request.simulateNotifyFailure()
            );

            return new SagaOutcome(
                    request.sagaId(),
                    "COMPLETED",
                    reservation.getId(),
                    draftInvoiceId,
                    draftResult.replayedFromIdempotencyStore(),
                    "Stock reserved, draft invoice created, and notification sent."
            );
        } catch (Exception ex) {
            log.warn("Saga step failed sagaId={} reason={}; executing compensation",
                    request.sagaId(), ex.getMessage());
            return compensate(request.sagaId(), reservation.getId(), draftInvoiceId, ex.getMessage());
        }
    }

    private SagaOutcome compensate(String sagaId, Long reservationId, Long draftInvoiceId, String failureReason) {
        try {
            reservationService.release(reservationId);
            return new SagaOutcome(
                    sagaId,
                    "COMPENSATED",
                    reservationId,
                    draftInvoiceId,
                    false,
                    "Compensated stock reservation after failure: " + failureReason
            );
        } catch (Exception compEx) {
            log.error("ALERT: Compensation failed sagaId={} reservationId={}", sagaId, reservationId, compEx);
            return new SagaOutcome(
                    sagaId,
                    "COMPENSATION_FAILED",
                    reservationId,
                    draftInvoiceId,
                    false,
                    "Manual reconciliation required for reservationId=" + reservationId
            );
        }
    }

    public record SagaRequest(
            String sagaId,
            String idempotencyKey,
            String customerCode,
            String sku,
            int quantity,
            BigDecimal unitPriceInr,
            boolean simulateDraftFailure,
            boolean simulateNotifyFailure
    ) {
    }

    public record SagaOutcome(
            String sagaId,
            String status,
            Long reservationId,
            Long draftInvoiceId,
            boolean replayedDraft,
            String message
    ) {
    }
}
```

```java
package com.example.agentic.reliability;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reliability")
public class ReliabilityController {

    private final InventoryLookup inventoryLookup;
    private final IdempotentDraftInvoiceService draftInvoiceService;
    private final OrderDraftSagaService sagaService;

    public ReliabilityController(
            InventoryLookup inventoryLookup,
            IdempotentDraftInvoiceService draftInvoiceService,
            OrderDraftSagaService sagaService
    ) {
        this.inventoryLookup = inventoryLookup;
        this.draftInvoiceService = draftInvoiceService;
        this.sagaService = sagaService;
    }

    @GetMapping("/inventory/{sku}")
    public InventorySnapshot lookup(@PathVariable String sku) {
        return inventoryLookup.lookup(sku);
    }

    @PostMapping("/draft-invoices")
    public DraftInvoiceResult createDraft(@RequestBody DraftInvoiceCommand command) {
        return draftInvoiceService.createDraft(command);
    }

    @PostMapping("/saga/order-draft")
    public OrderDraftSagaService.SagaOutcome runSaga(@RequestBody OrderDraftSagaService.SagaRequest request) {
        return sagaService.execute(request);
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
REM Run reliability & Saga tests
mvn test -Dtest=InventoryLookupReliabilityTest,OrderDraftSagaIntegrationTest

REM Start app
mvn spring-boot:run

REM Test idempotency (run twice with same idempotencyKey!)
curl -X POST http://localhost:8080/api/v1/reliability/draft-invoices ^
  -H "Content-Type: application/json" ^
  -d "{\"idempotencyKey\":\"inv-key-001\",\"customerCode\":\"CUST-77\",\"sku\":\"RICE-BASMATI-25KG\",\"quantity\":10,\"unitPriceInr\":2100.00}"

REM Test Saga compensation when notification fails
curl -X POST http://localhost:8080/api/v1/reliability/saga/order-draft ^
  -H "Content-Type: application/json" ^
  -d "{\"sagaId\":\"saga-901\",\"idempotencyKey\":\"inv-key-901\",\"customerCode\":\"CUST-77\",\"sku\":\"RICE-BASMATI-25KG\",\"quantity\":5,\"unitPriceInr\":2100.00,\"simulateDraftFailure\":false,\"simulateNotifyFailure\":true}"
```

### PowerShell

```powershell
# Run reliability test suite
mvn test -Dtest="InventoryLookupReliabilityTest,OrderDraftSagaIntegrationTest"

# Test Saga failure + stock release compensation
curl.exe -s -X POST "http://localhost:8080/api/v1/reliability/saga/order-draft" `
  -H "Content-Type: application/json" `
  -d '{"sagaId":"saga-902","idempotencyKey":"inv-key-902","customerCode":"CUST-77","sku":"OIL-SUNFLOWER-15L","quantity":3,"unitPriceInr":1850.00,"simulateDraftFailure":false,"simulateNotifyFailure":true}'
```

---

## 7. Expected Output

### First `draft-invoices` Call
```json
{
  "draftInvoiceId": 1,
  "idempotencyKey": "inv-key-001",
  "status": "DRAFT_CREATED",
  "replayedFromIdempotencyStore": false
}
```

### Duplicate `draft-invoices` Call (Same `idempotencyKey`)
```json
{
  "draftInvoiceId": 1,
  "idempotencyKey": "inv-key-001",
  "status": "DRAFT_CREATED",
  "replayedFromIdempotencyStore": true
}
```

### Saga Notification Failure → Automatic Compensation
```json
{
  "sagaId": "saga-901",
  "status": "COMPENSATED",
  "reservationId": 1,
  "draftInvoiceId": 2,
  "replayedDraft": false,
  "message": "Compensated stock reservation after failure: Notification provider returned 503 Service Unavailable"
}
```

---

## 8. Tests

### 8.1 `src/test/java/com/example/agentic/reliability/InventoryLookupReliabilityTest.java`

```java
package com.example.agentic.reliability;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InventoryLookupReliabilityTest {

    @Test
    void retriesTransientReadFailureAndSucceedsOnThirdAttempt() {
        AtomicInteger attempts = new AtomicInteger(0);
        InventoryBackendClient flakyClient = sku -> {
            int attempt = attempts.incrementAndGet();
            if (attempt < 3) {
                throw new TransientInventoryException("Temporary DB blip #" + attempt);
            }
            return new InventorySnapshot(sku, 42, false, "AUTHORITATIVE_DB", "OK", Instant.now());
        };

        InventoryLookup lookup = createLookup(flakyClient, 3, 2, 500);
        InventorySnapshot result = lookup.lookup("RICE-BASMATI-25KG");

        assertEquals(3, attempts.get());
        assertFalse(result.degradedFallback());
        assertEquals(42, result.availableQty());
    }

    @Test
    void opensCircuitBreakerAndReturnsHonestFallbackWithoutFakeStock() {
        InventoryBackendClient downClient = sku -> {
            throw new TransientInventoryException("Database unreachable");
        };

        InventoryLookup lookup = createLookup(downClient, 1, 2, 200);
        InventorySnapshot first = lookup.lookup("RICE-BASMATI-25KG");
        InventorySnapshot second = lookup.lookup("RICE-BASMATI-25KG");
        InventorySnapshot third = lookup.lookup("RICE-BASMATI-25KG");

        assertTrue(first.degradedFallback());
        assertTrue(second.degradedFallback());
        assertTrue(third.degradedFallback());
        assertEquals(-1, third.availableQty());
        assertEquals("FALLBACK_UNAVAILABLE", third.source());
        assertTrue(third.message().contains("OPEN"));
    }

    private InventoryLookup createLookup(
            InventoryBackendClient client,
            int maxAttempts,
            int minCircuitCalls,
            long timeoutMs
    ) {
        Retry retry = Retry.of("testRetry", RetryConfig.custom()
                .maxAttempts(maxAttempts)
                .waitDuration(Duration.ofMillis(10))
                .retryExceptions(TransientInventoryException.class, TimeoutException.class)
                .build());
        CircuitBreaker breaker = CircuitBreaker.of("testBreaker", CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(minCircuitCalls)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .build());
        TimeLimiter limiter = TimeLimiter.of("testLimiter", TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofMillis(timeoutMs))
                .cancelRunningFuture(true)
                .build());
        return new InventoryLookup(client, retry, breaker, limiter);
    }
}
```

### 8.2 `src/test/java/com/example/agentic/reliability/OrderDraftSagaIntegrationTest.java`

```java
package com.example.agentic.reliability;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class OrderDraftSagaIntegrationTest {

    @Autowired
    private IdempotentDraftInvoiceService draftInvoiceService;

    @Autowired
    private DraftInvoiceRepository draftInvoiceRepository;

    @Autowired
    private StockReservationRepository reservationRepository;

    @Autowired
    private OrderDraftSagaService sagaService;

    @Test
    void idempotentDraftInvoicePreventsDuplicateRows() {
        long before = draftInvoiceRepository.count();
        DraftInvoiceCommand cmd = new DraftInvoiceCommand(
                "idem-unique-100", "CUST-1", "RICE-BASMATI-25KG", 10, new BigDecimal("2100.00")
        );

        DraftInvoiceResult first = draftInvoiceService.createDraft(cmd);
        DraftInvoiceResult second = draftInvoiceService.createDraft(cmd);

        assertFalse(first.replayedFromIdempotencyStore());
        assertTrue(second.replayedFromIdempotencyStore());
        assertEquals(first.draftInvoiceId(), second.draftInvoiceId());
        assertEquals(before + 1, draftInvoiceRepository.count());
    }

    @Test
    void sagaCompensatesStockReservationWhenNotificationFails() {
        OrderDraftSagaService.SagaOutcome outcome = sagaService.execute(
                new OrderDraftSagaService.SagaRequest(
                        "saga-fail-notify-1",
                        "idem-saga-notify-1",
                        "CUST-2",
                        "OIL-SUNFLOWER-15L",
                        4,
                        new BigDecimal("1850.00"),
                        false,
                        true
                )
        );

        assertEquals("COMPENSATED", outcome.status());
        StockReservationEntity reservation = reservationRepository.findBySagaId("saga-fail-notify-1").orElseThrow();
        assertEquals("RELEASED", reservation.getStatus());
    }

    @Test
    void sagaCompensatesStockReservationWhenDraftCreationFails() {
        OrderDraftSagaService.SagaOutcome outcome = sagaService.execute(
                new OrderDraftSagaService.SagaRequest(
                        "saga-fail-draft-1",
                        "idem-saga-draft-1",
                        "CUST-3",
                        "SUGAR-WHITE-50KG",
                        2,
                        new BigDecimal("2200.00"),
                        true,
                        false
                )
        );

        assertEquals("COMPENSATED", outcome.status());
        StockReservationEntity reservation = reservationRepository.findBySagaId("saga-fail-draft-1").orElseThrow();
        assertEquals("RELEASED", reservation.getStatus());
    }
}
```

---

## 9. Common Errors & Debugging

1. **`@Retry` / `@CircuitBreaker` annotations do nothing at all.**
   - **Cause:** Missing `spring-boot-starter-aop` OR calling the annotated method via `this.method()` (bypassing Spring proxy).
   - **Fix:** Use explicit programmatic decorators (as shown in `InventoryLookup`) or add `spring-boot-starter-aop` and invoke across Spring bean boundaries.
2. **Double draft invoice created under parallel retries.**
   - **Cause:** Only doing a Java `if (!exists()) save()` check without a DB `UNIQUE` constraint.
   - **Fix:** Enforce `unique = true` on `idempotency_keys.idempotency_key` and catch `DataIntegrityViolationException`.
3. **Retry storm melts down an already struggling inventory DB.**
   - **Cause:** Retrying with 0 delay and no circuit breaker while 50 requests arrive concurrently.
   - **Fix:** Always combine bounded retries with backoff/jitter and a `CircuitBreaker` (prefer Resilience4j `IntervalFunction.ofExponentialBackoff` in production!).
4. **Stock stays permanently `RESERVED` after Saga step 3 throws.**
   - **Cause:** Missing `catch` compensation block or assuming `@Transactional` rolls back an external HTTP notification/reservation.
   - **Fix:** Always run an explicit compensation step (`release`), and alert ops if compensation itself fails (`COMPENSATION_FAILED`).

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Day 32) | Production |
| :--- | :--- | :--- |
| **Database** | In-memory H2 | PostgreSQL with Flyway/Liquibase migrations and index on `idempotency_key` |
| **Retry Backoff** | Fixed 100 ms | Exponential backoff + random jitter + Retry-After header support |
| **Saga Durability** | Synchronous in-memory orchestrator | Persistent Saga log / outbox pattern + Kafka + dead-letter queue for `COMPENSATION_FAILED` |
| **Idempotency Race** | Catch inside same `@Transactional` | Separate `REQUIRES_NEW` transaction for clean PostgreSQL recovery after unique violation |

> [!WARNING]
> On **PostgreSQL** (unlike H2), catching a `DataIntegrityViolationException` inside the same active `@Transactional` marks the Postgres transaction aborted. In Day 51 (Transactions & Consistency), move the insert into a `REQUIRES_NEW` boundary or use `INSERT ... ON CONFLICT DO NOTHING`.

**Tied to the 12 Engineering Rules:**
- **Rule 4:** `idempotency_keys` enforces idempotency for draft invoice creation.
- **Rule 6:** Bounded retry count (`maxAttempts=3`) and strict timeout (`500 ms`).
- **Rule 9:** Deterministic honest fallback (`availableQty=-1`, `FALLBACK_UNAVAILABLE`).
- **Rule 1:** Never invent cached/fake authoritative quantities when the DB is down.

---

## 11. Real-World Example

A wholesale buyer's mobile app loses 4G signal right after tapping *"Reserve & Draft Invoice for 50 bags of rice"*. The app retries the request 2 seconds later. Thanks to `idempotency_keys`, the second request returns the *exact same* `draftInvoiceId` without double billing. Ten minutes later, when the SMS gateway suffers a 503 outage during another order, `OrderDraftSagaService` automatically releases the reserved bags back to sellable stock (`RELEASED`) so other customers aren't blocked from buying!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Explain retry vs circuit breaker vs idempotency vs Saga.
2. **10 min — Architecture:** Trace the compensation path in the Mermaid diagram.
3. **40 min — Coding:** Build `InventoryLookup`, `IdempotentDraftInvoiceService`, and `OrderDraftSagaService`.
4. **15 min — Testing:** Run both test classes and verify duplicate key + compensation behavior.
5. **10 min — Notes:** Document the PostgreSQL aborted-transaction nuance for Day 51.

### Assignment
- Add exponential backoff (`IntervalFunction.ofExponentialBackoff`) to `ReliabilityConfig.inventoryRetry`.
- Add a test where `InventoryBackendClient` sleeps longer than `timeoutMs` and verify `TimeLimiter` cancels it and triggers the fallback cleanly.

### Definition of Done
- [ ] `InventoryLookup` retries transient errors, enforces timeout, opens circuit breaker, and returns an honest fallback.
- [ ] Duplicate `DraftInvoiceCommand` with the same `idempotencyKey` creates only 1 row.
- [ ] `OrderDraftSagaService` compensates (`RELEASED`) stock reservation when draft creation OR notification fails.
- [ ] Both `InventoryLookupReliabilityTest` and `OrderDraftSagaIntegrationTest` pass.

---

## 13. Interview Questions

1. **Why is retrying a write operation without an idempotency key dangerous?**
   *A timeout does not prove the server failed — the write may have committed before the response dropped. Retrying blindly creates duplicate invoices, orders, or double payments.*
2. **When should you NOT retry a failed call?**
   *On deterministic non-transient failures: validation errors (`400`), auth errors (`401`/`403`), missing resources (`404`), or business rule conflicts (`409`).*
3. **What is the difference between a database transaction rollback and a Saga compensation?**
   *ACID rollback reverts uncommitted SQL changes atomically inside one DB. Saga compensation executes a new business action (e.g., `releaseReservation` or `refundPayment`) to undo an already-committed step across multiple services.*
4. **Why should a fallback for `InventoryLookup` return `FALLBACK_UNAVAILABLE` instead of `availableQty = 0` or a guessed number?**
   *Returning `0` falsely tells clerks the item is out of stock (lost sales); guessing invents false data (violates Rule 1). An explicit degraded status prevents wrong commitments.*
5. **What happens in the `HALF_OPEN` state of a circuit breaker?**
   *After waiting in `OPEN`, the breaker lets a limited number of probe requests through. If they succeed, it closes and resumes traffic; if they fail, it re-opens immediately.*
