# Day 15 — Tool Orchestration

| Field | Value |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 15 of 90 |
| **Duration** | 60–90 min |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b) \| H2 / JPA` |
| **Deliverable** | Deterministic invoice preparation workflow (`validate cart -> parallel stock check -> BigDecimal authoritative totals -> idempotent draft invoice + audit trail`) |
| **Navigation** | [Prev: Day 14 — Tools](./day-14-tools.md) \| [Index](../README.md) \| [Next: Day 16 — Memory](./day-16-memory.md) |

> [!NOTE]
> **Prerequisite Contracts from Days 8–14 (`com.example.agentic`):** This lesson continues directly from your cumulative app containing `LlmClient` (`String generate(String prompt)` from Day 9), `AgentTool<I, O>` (`name()` + `execute(I)` from Day 14), `ToolRegistry`, `Conversation`, `ChatMessage`, and H2/Spring Data JPA. **No Spring AI is used in Part II** — everything is pure Java 17 + Spring Boot `3.5.16`.

---

## 1. Concept (Simple English + Hinglish)

On Day 14, you learned how to give the LLM a single tool (`AgentTool<I, O>`). Real backend workflows rarely stop at one tool call. Preparing a wholesale invoice needs **four ordered steps**:

1. **Validate Cart** (SKU format, positive quantities, merge duplicate SKUs).
2. **Check Stock** (can run **in parallel** per SKU to reduce latency, bounded by a deadline).
3. **Calculate Authoritative Totals** (unit price + GST tax rules computed in Java using `BigDecimal` — **never** by the LLM!).
4. **Create Draft Invoice** (guarded by an **idempotency key** so retries never create duplicate bills, plus **audit rows** for every step).

**Hinglish mein samjho:** Socho ek wholesale kirana shop mein customer ne WhatsApp par likha: *"20 bag rice aur 5 tin oil ka bill bana do, total lagbhag ₹1000 hoga."* Agar aapne seedha LLM se pucha *"invoice banao aur total batao"*, toh LLM ₹1000 maan lega ya tax galat calculate karega, aur agar network retry hua toh **do bills** ban jaayenge! Isliye **Tool Orchestration** ka matlab hai: **workflow ka control Java code ke paas rehta hai, LLM ke paas nahi.** Java tools ko sahi order mein chalata hai, independent checks parallel run karta hai, deadline lagata hai, har step ko audit karta hai, aur duplicate request par same draft return karta hai.

### Why & When to Use Deterministic Tool Orchestration
- **Use it when:** Steps have strict business invariants (billing, refunds, inventory, KYC, payments), partial failures must roll back cleanly, or concurrent retries could duplicate side effects.
- **When NOT to use it:** Open-ended creative brainstorming, single stateless Q&A, or low-risk read-only summarization where ordering, idempotency, and transactions add unnecessary complexity.

---

## 2. Internals (Under the Hood)

### 2.1 Sequential vs. Parallel Tool Execution
- **Dependency Ordering (DAG):** `CalculateTotals` *depends on* `ValidateCart` and `CheckStock`, because you cannot sum prices for unknown SKUs or out-of-stock quantities.
- **Parallel Fan-Out (Java 17):** Checking stock for `RICE-25KG`, `OIL-15L`, and `SUGAR-50KG` has zero dependency between SKUs. We execute them concurrently using a bounded `ExecutorService` (`Executors.newFixedThreadPool`) and `CompletableFuture`, NOT Java 21 virtual threads (strictly Java 17!).
- **Deadline Budget:** Instead of giving every step a fresh 5-second timeout (which turns 10 steps into 50 seconds!), a single `DeadlineBudget` tracks `Instant.now().plus(totalBudget)`. Each step only gets the **remaining** milliseconds.

### 2.2 Idempotency (Safe Retries)
- The client sends a unique `idempotencyKey` (e.g., `inv-req-2026-0001`).
- Before executing mutations, the orchestrator checks `draft_invoices` for that key.
- At the database level, `idempotency_key` has a **`UNIQUE` constraint**. If two identical HTTP requests arrive at the exact same millisecond, the DB rejects the second insert with `DataIntegrityViolationException`, and our orchestrator catches it and returns the winning draft row!

### 2.3 Surviving Audit Trails (`REQUIRES_NEW`)
- If `CheckStock` throws `INSUFFICIENT_STOCK`, the main business transaction rolls back so no half-baked invoice is saved.
- However, the **`FAILED` audit entry MUST survive** for debugging and compliance!
- Marking `ToolAuditService.record(...)` with `@Transactional(propagation = Propagation.REQUIRES_NEW)` commits each audit row in its own independent transaction, even when the parent invoice transaction rolls back.

### 2.4 Why LLMs Never Calculate Official Totals
LLMs predict probable tokens — they do **not** run exact base-10 decimal arithmetic. Floating-point bugs and token hallucinations make them unsafe for currency. Even if the incoming request contains a `claimedTotal` extracted from an LLM tool call (e.g., `1.00`), `CalculateTotalsTool` ignores it completely, recomputes strictly from `ProductRecord` prices in H2 using `BigDecimal` + `RoundingMode.HALF_UP`, and flags `llmAttemptedTotalIgnored = true` in the audit trail.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Client["Client or LLM Layer (Untrusted Input)"] --> Controller["InvoiceWorkflowController POST /api/workflows/invoices/draft"]
    Controller --> Orch["InvoiceOrchestrator (DeadlineBudget + Correlation ID)"]
    Orch --> Idem{"Idempotency Key Exists?"}
    Idem -- "Yes" --> ReturnExisting["Return Existing DraftInvoice"]
    Idem -- "No" --> Step1["Step 1: ValidateCartTool (Sequential)"]
    Step1 --> Step2["Step 2: CheckStockTool (Parallel per SKU on Fixed Thread Pool)"]
    Step2 --> StockOK{"Stock Available for All SKUs?"}
    StockOK -- "No" --> AuditFail["ToolAuditService (REQUIRES_NEW: FAILED)"]
    AuditFail --> Err409["HTTP 409 INSUFFICIENT_STOCK"]
    StockOK -- "Yes" --> Step3["Step 3: CalculateTotalsTool (Authoritative BigDecimal + Tax)"]
    Step3 --> Step4["Step 4: CreateDraftInvoiceTool (Unique Idempotency Key)"]
    Step4 --> AuditOK["ToolAuditService (REQUIRES_NEW: SUCCESS)"]
    AuditOK --> Resp200["HTTP 200 DraftInvoiceResponse"]
```

### Package Tree Diff (Additions on Day 15)

```text
src/main/java/com/example/agentic
├── api/
│   ├── InvoiceWorkflowController.java       # NEW
│   └── WorkflowExceptionHandler.java        # NEW
├── application/
│   └── orchestration/
│       ├── CalculateTotalsTool.java         # NEW
│       ├── CatalogSeedRunner.java           # NEW
│       ├── CheckStockTool.java              # NEW
│       ├── CreateDraftInvoiceTool.java      # NEW
│       ├── DeadlineBudget.java              # NEW
│       ├── InvoiceOrchestrator.java         # NEW
│       ├── ToolAuditService.java            # NEW
│       └── ValidateCartTool.java            # NEW
├── config/
│   └── OrchestrationConfig.java             # NEW
├── domain/
│   └── invoice/
│       ├── CartItemRequest.java             # NEW
│       ├── DraftInvoice.java                # NEW
│       ├── InvoiceDraftRequest.java         # NEW
│       ├── InvoiceDraftResponse.java        # NEW
│       ├── InvoiceWorkflowException.java    # NEW
│       ├── LineItemSummary.java             # NEW
│       ├── ProductRecord.java               # NEW
│       └── ToolAuditEntry.java              # NEW
└── infrastructure/
    └── persistence/
        ├── DraftInvoiceRepository.java      # NEW
        ├── ProductRepository.java           # NEW
        └── ToolAuditRepository.java         # NEW
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas
No extra third-party library is required beyond your existing Spring Boot `3.5.16` starters (`web`, `validation`, `data-jpa`, `h2`, `test`). Confirm your parent and Java version:

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.16</version>
    <relativePath/>
</parent>

<properties>
    <java.version>17</java.version>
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
        <artifactId>spring-boot-starter-data-jpa</artifactId>
    </dependency>
    <dependency>
        <groupId>com.h2database</groupId>
        <artifactId>h2</artifactId>
        <scope>runtime</scope>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-test</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-java
  datasource:
    url: jdbc:h2:mem:agenticdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE
    driver-class-name: org.h2.Driver
    username: sa
    password: ""
  jpa:
    hibernate:
      ddl-auto: update
    open-in-view: false
  h2:
    console:
      enabled: true
      path: /h2-console

agentic:
  orchestration:
    workflow-deadline-ms: 3000
    stock-check-threads: 4
    seed-sample-catalog: true
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Reference Contract Check (`AgentTool` from Day 14)
Ensure this interface from Day 14 exists in `com.example.agentic.application.tool`:

```java
package com.example.agentic.application.tool;

public interface AgentTool<I, O> {
    String name();
    O execute(I input);
}
```

### 5.2 Domain Models (`domain/invoice/`)

**`CartItemRequest.java`**
```java
package com.example.agentic.domain.invoice;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record CartItemRequest(
        @NotBlank(message = "sku is required") String sku,
        @Min(value = 1, message = "quantity must be >= 1")
        @Max(value = 10000, message = "quantity exceeds single-line cap") int quantity
) {
}
```

**`InvoiceDraftRequest.java`**
```java
package com.example.agentic.domain.invoice;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

public record InvoiceDraftRequest(
        @NotBlank String userId,
        @NotBlank String customerId,
        @NotBlank @Size(max = 100) String idempotencyKey,
        @NotEmpty @Size(max = 50) List<@Valid CartItemRequest> items,
        BigDecimal claimedTotal
) {
}
```

**`LineItemSummary.java`**
```java
package com.example.agentic.domain.invoice;

import java.math.BigDecimal;

public record LineItemSummary(
        String sku,
        String productName,
        int quantity,
        BigDecimal unitPrice,
        BigDecimal taxRatePercent,
        BigDecimal lineSubtotal,
        BigDecimal lineTax,
        BigDecimal lineTotal
) {
}
```

**`InvoiceDraftResponse.java`**
```java
package com.example.agentic.domain.invoice;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record InvoiceDraftResponse(
        String invoiceId,
        String idempotencyKey,
        String customerId,
        String status,
        BigDecimal subtotal,
        BigDecimal taxAmount,
        BigDecimal grandTotal,
        boolean llmAttemptedTotalIgnored,
        boolean replayedFromIdempotencyKey,
        List<LineItemSummary> lineItems,
        Instant createdAt
) {
}
```

**`InvoiceWorkflowException.java`**
```java
package com.example.agentic.domain.invoice;

public class InvoiceWorkflowException extends RuntimeException {

    public enum ErrorCode {
        INVALID_CART,
        UNKNOWN_SKU,
        INSUFFICIENT_STOCK,
        DEADLINE_EXCEEDED,
        CONFLICT
    }

    private final ErrorCode errorCode;

    public InvoiceWorkflowException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
```

**`ProductRecord.java`**
```java
package com.example.agentic.domain.invoice;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;

@Entity
@Table(name = "products")
public class ProductRecord {

    @Id
    @Column(length = 64)
    private String sku;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal unitPrice;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal taxRatePercent;

    @Column(nullable = false)
    private int availableStock;

    @Version
    private Long version;

    protected ProductRecord() {
    }

    public ProductRecord(String sku, String name, BigDecimal unitPrice,
                         BigDecimal taxRatePercent, int availableStock) {
        this.sku = sku;
        this.name = name;
        this.unitPrice = unitPrice;
        this.taxRatePercent = taxRatePercent;
        this.availableStock = availableStock;
    }

    public String getSku() { return sku; }
    public String getName() { return name; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public BigDecimal getTaxRatePercent() { return taxRatePercent; }
    public int getAvailableStock() { return availableStock; }
    public void setAvailableStock(int availableStock) { this.availableStock = availableStock; }
}
```

**`DraftInvoice.java`**
```java
package com.example.agentic.domain.invoice;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
        name = "draft_invoices",
        uniqueConstraints = @UniqueConstraint(name = "uk_draft_idempotency_key", columnNames = "idempotencyKey")
)
public class DraftInvoice {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false, length = 100)
    private String idempotencyKey;

    @Column(nullable = false, length = 64)
    private String userId;

    @Column(nullable = false, length = 64)
    private String customerId;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal subtotal;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal taxAmount;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal grandTotal;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(nullable = false)
    private boolean llmAttemptedTotalIgnored;

    @Column(nullable = false, columnDefinition = "CLOB")
    private String lineItemsJson;

    @Column(nullable = false)
    private Instant createdAt;

    protected DraftInvoice() {
    }

    public DraftInvoice(String id, String idempotencyKey, String userId, String customerId,
                        BigDecimal subtotal, BigDecimal taxAmount, BigDecimal grandTotal,
                        String status, boolean llmAttemptedTotalIgnored,
                        String lineItemsJson, Instant createdAt) {
        this.id = id;
        this.idempotencyKey = idempotencyKey;
        this.userId = userId;
        this.customerId = customerId;
        this.subtotal = subtotal;
        this.taxAmount = taxAmount;
        this.grandTotal = grandTotal;
        this.status = status;
        this.llmAttemptedTotalIgnored = llmAttemptedTotalIgnored;
        this.lineItemsJson = lineItemsJson;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getUserId() { return userId; }
    public String getCustomerId() { return customerId; }
    public BigDecimal getSubtotal() { return subtotal; }
    public BigDecimal getTaxAmount() { return taxAmount; }
    public BigDecimal getGrandTotal() { return grandTotal; }
    public String getStatus() { return status; }
    public boolean isLlmAttemptedTotalIgnored() { return llmAttemptedTotalIgnored; }
    public String getLineItemsJson() { return lineItemsJson; }
    public Instant getCreatedAt() { return createdAt; }
}
```

**`ToolAuditEntry.java`**
```java
package com.example.agentic.domain.invoice;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(
        name = "tool_audit_entries",
        indexes = @Index(name = "idx_audit_idempotency_key", columnList = "idempotencyKey")
)
public class ToolAuditEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String correlationId;

    @Column(nullable = false, length = 100)
    private String idempotencyKey;

    @Column(nullable = false, length = 64)
    private String stepName;

    @Column(nullable = false, length = 64)
    private String toolName;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(nullable = false)
    private long durationMs;

    @Column(nullable = false, length = 500)
    private String inputSummary;

    @Column(length = 500)
    private String outputSummary;

    @Column(length = 500)
    private String errorMessage;

    @Column(nullable = false)
    private Instant createdAt;

    protected ToolAuditEntry() {
    }

    public ToolAuditEntry(String correlationId, String idempotencyKey, String stepName,
                          String toolName, String status, long durationMs,
                          String inputSummary, String outputSummary,
                          String errorMessage, Instant createdAt) {
        this.correlationId = correlationId;
        this.idempotencyKey = idempotencyKey;
        this.stepName = stepName;
        this.toolName = toolName;
        this.status = status;
        this.durationMs = durationMs;
        this.inputSummary = inputSummary;
        this.outputSummary = outputSummary;
        this.errorMessage = errorMessage;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public String getCorrelationId() { return correlationId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getStepName() { return stepName; }
    public String getToolName() { return toolName; }
    public String getStatus() { return status; }
    public long getDurationMs() { return durationMs; }
    public String getInputSummary() { return inputSummary; }
    public String getOutputSummary() { return outputSummary; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
}
```

### 5.3 Repositories (`infrastructure/persistence/`)

**`ProductRepository.java`**
```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.invoice.ProductRecord;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductRepository extends JpaRepository<ProductRecord, String> {
}
```

**`DraftInvoiceRepository.java`**
```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.invoice.DraftInvoice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DraftInvoiceRepository extends JpaRepository<DraftInvoice, String> {
    Optional<DraftInvoice> findByIdempotencyKey(String idempotencyKey);
}
```

**`ToolAuditRepository.java`**
```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.invoice.ToolAuditEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ToolAuditRepository extends JpaRepository<ToolAuditEntry, Long> {
    List<ToolAuditEntry> findByIdempotencyKeyOrderByIdAsc(String idempotencyKey);
}
```

### 5.4 Configuration (`config/OrchestrationConfig.java`)

```java
package com.example.agentic.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class OrchestrationConfig {

    @Bean(name = "stockCheckExecutor", destroyMethod = "shutdown")
    public ExecutorService stockCheckExecutor(
            @Value("${agentic.orchestration.stock-check-threads:4}") int threads) {
        int poolSize = Math.max(1, Math.min(threads, 16));
        AtomicInteger counter = new AtomicInteger(1);
        return Executors.newFixedThreadPool(poolSize, runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName("stock-check-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
    }
}
```

### 5.5 Application Orchestration Tools & Services (`application/orchestration/`)

**`DeadlineBudget.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.domain.invoice.InvoiceWorkflowException;

import java.time.Duration;
import java.time.Instant;

public final class DeadlineBudget {

    private final Instant deadline;

    public DeadlineBudget(Duration totalBudget) {
        if (totalBudget == null || totalBudget.isZero() || totalBudget.isNegative()) {
            throw new IllegalArgumentException("totalBudget must be positive");
        }
        this.deadline = Instant.now().plus(totalBudget);
    }

    public Duration remaining() {
        Duration diff = Duration.between(Instant.now(), deadline);
        return diff.isNegative() ? Duration.ZERO : diff;
    }

    public long remainingMillis() {
        return remaining().toMillis();
    }

    public void checkNotExpired(String stepName) {
        if (remaining().isZero()) {
            throw new InvoiceWorkflowException(
                    InvoiceWorkflowException.ErrorCode.DEADLINE_EXCEEDED,
                    "Workflow deadline exceeded before/during step: " + stepName
            );
        }
    }
}
```

**`ToolAuditService.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.domain.invoice.ToolAuditEntry;
import com.example.agentic.infrastructure.persistence.ToolAuditRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class ToolAuditService {

    private static final int MAX_LEN = 480;
    private final ToolAuditRepository auditRepository;

    public ToolAuditService(ToolAuditRepository auditRepository) {
        this.auditRepository = auditRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String correlationId, String idempotencyKey, String stepName,
                       String toolName, String status, long durationMs,
                       String inputSummary, String outputSummary, String errorMessage) {
        ToolAuditEntry entry = new ToolAuditEntry(
                correlationId,
                idempotencyKey,
                stepName,
                toolName,
                status,
                durationMs,
                truncate(inputSummary),
                truncate(outputSummary),
                truncate(errorMessage),
                Instant.now()
        );
        auditRepository.save(entry);
    }

    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_LEN ? value : value.substring(0, MAX_LEN) + "...";
    }
}
```

**`ValidateCartTool.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.application.tool.AgentTool;
import com.example.agentic.domain.invoice.CartItemRequest;
import com.example.agentic.domain.invoice.InvoiceWorkflowException;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class ValidateCartTool implements AgentTool<ValidateCartTool.Input, ValidateCartTool.Output> {

    public record Input(List<CartItemRequest> items) {}
    public record Output(Map<String, Integer> normalizedSkuQuantities) {}

    @Override
    public String name() {
        return "validate_cart";
    }

    @Override
    public Output execute(Input input) {
        if (input == null || input.items() == null || input.items().isEmpty()) {
            throw new InvoiceWorkflowException(
                    InvoiceWorkflowException.ErrorCode.INVALID_CART,
                    "Cart must contain at least one item"
            );
        }

        Map<String, Integer> merged = new LinkedHashMap<>();
        for (CartItemRequest item : input.items()) {
            if (item == null || item.sku() == null || item.sku().isBlank()) {
                throw new InvoiceWorkflowException(
                        InvoiceWorkflowException.ErrorCode.INVALID_CART,
                        "Cart line SKU cannot be blank"
                );
            }
            if (item.quantity() <= 0) {
                throw new InvoiceWorkflowException(
                        InvoiceWorkflowException.ErrorCode.INVALID_CART,
                        "Quantity must be positive for SKU: " + item.sku()
                );
            }
            String sku = item.sku().trim().toUpperCase(Locale.ROOT);
            int nextQty = Math.addExact(merged.getOrDefault(sku, 0), item.quantity());
            merged.put(sku, nextQty);
        }
        return new Output(merged);
    }
}
```

**`CheckStockTool.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.application.tool.AgentTool;
import com.example.agentic.domain.invoice.InvoiceWorkflowException;
import com.example.agentic.domain.invoice.ProductRecord;
import com.example.agentic.infrastructure.persistence.ProductRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class CheckStockTool implements AgentTool<CheckStockTool.Input, CheckStockTool.Output> {

    public record Input(Map<String, Integer> skuQuantities, DeadlineBudget deadlineBudget) {}
    public record StockCheckResult(ProductRecord product, int requestedQuantity) {}
    public record Output(Map<String, StockCheckResult> verifiedProducts) {}

    private final ProductRepository productRepository;
    private final ExecutorService executorService;

    public CheckStockTool(ProductRepository productRepository,
                          @Qualifier("stockCheckExecutor") ExecutorService executorService) {
        this.productRepository = productRepository;
        this.executorService = executorService;
    }

    @Override
    public String name() {
        return "check_stock_parallel";
    }

    @Override
    public Output execute(Input input) {
        Map<String, CompletableFuture<StockCheckResult>> futures = new LinkedHashMap<>();

        for (Map.Entry<String, Integer> entry : input.skuQuantities().entrySet()) {
            String sku = entry.getKey();
            int qty = entry.getValue();
            CompletableFuture<StockCheckResult> future = CompletableFuture.supplyAsync(() -> {
                ProductRecord product = productRepository.findById(sku)
                        .orElseThrow(() -> new InvoiceWorkflowException(
                                InvoiceWorkflowException.ErrorCode.UNKNOWN_SKU,
                                "Unknown SKU in catalog: " + sku
                        ));
                if (product.getAvailableStock() < qty) {
                    throw new InvoiceWorkflowException(
                            InvoiceWorkflowException.ErrorCode.INSUFFICIENT_STOCK,
                            "Insufficient stock for " + sku + ": requested=" + qty
                                    + ", available=" + product.getAvailableStock()
                    );
                }
                return new StockCheckResult(product, qty);
            }, executorService);
            futures.put(sku, future);
        }

        Map<String, StockCheckResult> verified = new LinkedHashMap<>();
        for (Map.Entry<String, CompletableFuture<StockCheckResult>> entry : futures.entrySet()) {
            long waitMs = Math.max(1L, input.deadlineBudget().remainingMillis());
            input.deadlineBudget().checkNotExpired("check_stock_parallel:" + entry.getKey());
            try {
                verified.put(entry.getKey(), entry.getValue().get(waitMs, TimeUnit.MILLISECONDS));
            } catch (TimeoutException ex) {
                futures.values().forEach(f -> f.cancel(true));
                throw new InvoiceWorkflowException(
                        InvoiceWorkflowException.ErrorCode.DEADLINE_EXCEEDED,
                        "Stock check timed out for SKU: " + entry.getKey()
                );
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new InvoiceWorkflowException(
                        InvoiceWorkflowException.ErrorCode.DEADLINE_EXCEEDED,
                        "Stock check interrupted for SKU: " + entry.getKey()
                );
            } catch (ExecutionException | CompletionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof InvoiceWorkflowException workflowEx) {
                    throw workflowEx;
                }
                throw new RuntimeException("Unexpected stock check failure for " + entry.getKey(), cause);
            }
        }
        return new Output(verified);
    }
}
```

**`CalculateTotalsTool.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.application.tool.AgentTool;
import com.example.agentic.domain.invoice.LineItemSummary;
import com.example.agentic.domain.invoice.ProductRecord;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class CalculateTotalsTool
        implements AgentTool<CalculateTotalsTool.Input, CalculateTotalsTool.Output> {

    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    public record Input(Map<String, CheckStockTool.StockCheckResult> verifiedProducts,
                        BigDecimal untrustedClaimedTotal) {}

    public record Output(List<LineItemSummary> lineItems,
                         BigDecimal subtotal,
                         BigDecimal taxAmount,
                         BigDecimal grandTotal,
                         boolean llmAttemptedTotalIgnored) {}

    @Override
    public String name() {
        return "calculate_authoritative_totals";
    }

    @Override
    public Output execute(Input input) {
        List<LineItemSummary> lines = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalTax = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        for (CheckStockTool.StockCheckResult item : input.verifiedProducts().values()) {
            ProductRecord product = item.product();
            BigDecimal qty = BigDecimal.valueOf(item.requestedQuantity());
            BigDecimal lineSubtotal = product.getUnitPrice()
                    .multiply(qty)
                    .setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineTax = lineSubtotal
                    .multiply(product.getTaxRatePercent())
                    .divide(ONE_HUNDRED, 2, RoundingMode.HALF_UP);
            BigDecimal lineTotal = lineSubtotal.add(lineTax).setScale(2, RoundingMode.HALF_UP);

            lines.add(new LineItemSummary(
                    product.getSku(),
                    product.getName(),
                    item.requestedQuantity(),
                    product.getUnitPrice().setScale(2, RoundingMode.HALF_UP),
                    product.getTaxRatePercent().setScale(2, RoundingMode.HALF_UP),
                    lineSubtotal,
                    lineTax,
                    lineTotal
            ));

            subtotal = subtotal.add(lineSubtotal);
            totalTax = totalTax.add(lineTax);
        }

        BigDecimal grandTotal = subtotal.add(totalTax).setScale(2, RoundingMode.HALF_UP);
        boolean ignoredMismatch = input.untrustedClaimedTotal() != null
                && input.untrustedClaimedTotal().setScale(2, RoundingMode.HALF_UP).compareTo(grandTotal) != 0;

        return new Output(lines, subtotal, totalTax, grandTotal, ignoredMismatch);
    }
}
```

**`CreateDraftInvoiceTool.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.application.tool.AgentTool;
import com.example.agentic.domain.invoice.DraftInvoice;
import com.example.agentic.domain.invoice.InvoiceDraftResponse;
import com.example.agentic.domain.invoice.LineItemSummary;
import com.example.agentic.infrastructure.persistence.DraftInvoiceRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class CreateDraftInvoiceTool
        implements AgentTool<CreateDraftInvoiceTool.Input, InvoiceDraftResponse> {

    public record Input(String userId, String customerId, String idempotencyKey,
                        CalculateTotalsTool.Output totals) {}

    private final DraftInvoiceRepository draftInvoiceRepository;
    private final ObjectMapper objectMapper;

    public CreateDraftInvoiceTool(DraftInvoiceRepository draftInvoiceRepository,
                                  ObjectMapper objectMapper) {
        this.draftInvoiceRepository = draftInvoiceRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "create_draft_invoice";
    }

    @Override
    public InvoiceDraftResponse execute(Input input) {
        String id = "DRF-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String json = writeLineItems(input.totals().lineItems());

        DraftInvoice entity = new DraftInvoice(
                id,
                input.idempotencyKey(),
                input.userId(),
                input.customerId(),
                input.totals().subtotal(),
                input.totals().taxAmount(),
                input.totals().grandTotal(),
                "DRAFT",
                input.totals().llmAttemptedTotalIgnored(),
                json,
                Instant.now()
        );
        DraftInvoice saved = draftInvoiceRepository.saveAndFlush(entity);
        return toResponse(saved, false);
    }

    public InvoiceDraftResponse toResponse(DraftInvoice entity, boolean replayed) {
        List<LineItemSummary> lineItems = readLineItems(entity.getLineItemsJson());
        return new InvoiceDraftResponse(
                entity.getId(),
                entity.getIdempotencyKey(),
                entity.getCustomerId(),
                entity.getStatus(),
                entity.getSubtotal(),
                entity.getTaxAmount(),
                entity.getGrandTotal(),
                entity.isLlmAttemptedTotalIgnored(),
                replayed,
                lineItems,
                entity.getCreatedAt()
        );
    }

    private String writeLineItems(List<LineItemSummary> lines) {
        try {
            return objectMapper.writeValueAsString(lines);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize line items", ex);
        }
    }

    private List<LineItemSummary> readLineItems(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<LineItemSummary>>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize line items", ex);
        }
    }
}
```

**`InvoiceOrchestrator.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.domain.invoice.DraftInvoice;
import com.example.agentic.domain.invoice.InvoiceDraftRequest;
import com.example.agentic.domain.invoice.InvoiceDraftResponse;
import com.example.agentic.domain.invoice.InvoiceWorkflowException;
import com.example.agentic.infrastructure.persistence.DraftInvoiceRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Service
public class InvoiceOrchestrator {

    private final DraftInvoiceRepository draftInvoiceRepository;
    private final ValidateCartTool validateCartTool;
    private final CheckStockTool checkStockTool;
    private final CalculateTotalsTool calculateTotalsTool;
    private final CreateDraftInvoiceTool createDraftInvoiceTool;
    private final ToolAuditService auditService;
    private final long workflowDeadlineMs;

    public InvoiceOrchestrator(DraftInvoiceRepository draftInvoiceRepository,
                               ValidateCartTool validateCartTool,
                               CheckStockTool checkStockTool,
                               CalculateTotalsTool calculateTotalsTool,
                               CreateDraftInvoiceTool createDraftInvoiceTool,
                               ToolAuditService auditService,
                               @Value("${agentic.orchestration.workflow-deadline-ms:3000}") long workflowDeadlineMs) {
        this.draftInvoiceRepository = draftInvoiceRepository;
        this.validateCartTool = validateCartTool;
        this.checkStockTool = checkStockTool;
        this.calculateTotalsTool = calculateTotalsTool;
        this.createDraftInvoiceTool = createDraftInvoiceTool;
        this.auditService = auditService;
        this.workflowDeadlineMs = workflowDeadlineMs;
    }

    @Transactional
    public InvoiceDraftResponse prepareDraft(InvoiceDraftRequest request) {
        String correlationId = UUID.randomUUID().toString();
        DeadlineBudget budget = new DeadlineBudget(Duration.ofMillis(workflowDeadlineMs));
        return prepareDraftWithBudget(request, correlationId, budget);
    }

    @Transactional
    public InvoiceDraftResponse prepareDraftWithBudget(InvoiceDraftRequest request,
                                                       String correlationId,
                                                       DeadlineBudget budget) {
        // 0. Fast idempotency check before touching tools
        Optional<DraftInvoice> existing = draftInvoiceRepository.findByIdempotencyKey(request.idempotencyKey());
        if (existing.isPresent()) {
            DraftInvoice draft = existing.get();
            enforceOwner(draft, request.userId());
            auditService.record(
                    correlationId, request.idempotencyKey(), "STEP_0_IDEMPOTENCY",
                    "idempotency_lookup", "REPLAYED", 0L,
                    "key=" + request.idempotencyKey(), "invoiceId=" + draft.getId(), null
            );
            return createDraftInvoiceTool.toResponse(draft, true);
        }

        // 1. Validate cart (sequential)
        ValidateCartTool.Output validated = runStep(
                correlationId, request.idempotencyKey(), "STEP_1_VALIDATE",
                validateCartTool.name(), budget,
                "items=" + request.items().size(),
                () -> validateCartTool.execute(new ValidateCartTool.Input(request.items())),
                out -> "uniqueSkus=" + out.normalizedSkuQuantities().size()
        );

        // 2. Check stock (parallel per SKU within remaining deadline budget)
        CheckStockTool.Output stock = runStep(
                correlationId, request.idempotencyKey(), "STEP_2_STOCK",
                checkStockTool.name(), budget,
                "skus=" + validated.normalizedSkuQuantities().keySet(),
                () -> checkStockTool.execute(new CheckStockTool.Input(validated.normalizedSkuQuantities(), budget)),
                out -> "verifiedSkus=" + out.verifiedProducts().size()
        );

        // 3. Authoritative totals calculation (NEVER trust LLM-supplied total)
        CalculateTotalsTool.Output totals = runStep(
                correlationId, request.idempotencyKey(), "STEP_3_TOTALS",
                calculateTotalsTool.name(), budget,
                "claimedTotal=" + request.claimedTotal(),
                () -> calculateTotalsTool.execute(
                        new CalculateTotalsTool.Input(stock.verifiedProducts(), request.claimedTotal())
                ),
                out -> "grandTotal=" + out.grandTotal() + ",ignoredClaimed=" + out.llmAttemptedTotalIgnored()
        );

        // 4. Persist draft invoice (protected by UNIQUE idempotency_key)
        try {
            return runStep(
                    correlationId, request.idempotencyKey(), "STEP_4_PERSIST_DRAFT",
                    createDraftInvoiceTool.name(), budget,
                    "customer=" + request.customerId(),
                    () -> createDraftInvoiceTool.execute(new CreateDraftInvoiceTool.Input(
                            request.userId(), request.customerId(), request.idempotencyKey(), totals
                    )),
                    out -> "invoiceId=" + out.invoiceId() + ",status=" + out.status()
            );
        } catch (DataIntegrityViolationException race) {
            DraftInvoice winner = draftInvoiceRepository.findByIdempotencyKey(request.idempotencyKey())
                    .orElseThrow(() -> race);
            enforceOwner(winner, request.userId());
            return createDraftInvoiceTool.toResponse(winner, true);
        }
    }

    private void enforceOwner(DraftInvoice existing, String requestingUserId) {
        if (!existing.getUserId().equals(requestingUserId)) {
            throw new InvoiceWorkflowException(
                    InvoiceWorkflowException.ErrorCode.CONFLICT,
                    "Idempotency key already belongs to another user"
            );
        }
    }

    private <T> T runStep(String correlationId, String idempotencyKey, String stepName,
                          String toolName, DeadlineBudget budget, String inputSummary,
                          java.util.function.Supplier<T> action,
                          java.util.function.Function<T, String> outputSummarizer) {
        budget.checkNotExpired(stepName);
        long startNs = System.nanoTime();
        try {
            T result = action.get();
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            auditService.record(correlationId, idempotencyKey, stepName, toolName,
                    "SUCCESS", elapsedMs, inputSummary, outputSummarizer.apply(result), null);
            return result;
        } catch (RuntimeException ex) {
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            auditService.record(correlationId, idempotencyKey, stepName, toolName,
                    "FAILED", elapsedMs, inputSummary, null, ex.getMessage());
            throw ex;
        }
    }
}
```

**`CatalogSeedRunner.java`**
```java
package com.example.agentic.application.orchestration;

import com.example.agentic.domain.invoice.ProductRecord;
import com.example.agentic.infrastructure.persistence.ProductRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

@Component
@ConditionalOnProperty(name = "agentic.orchestration.seed-sample-catalog", havingValue = "true", matchIfMissing = true)
public class CatalogSeedRunner implements ApplicationRunner {

    private final ProductRepository productRepository;

    public CatalogSeedRunner(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (productRepository.count() > 0) {
            return;
        }
        productRepository.saveAll(List.of(
                new ProductRecord("RICE-25KG", "Basmati Rice 25kg Bag",
                        new BigDecimal("1800.00"), new BigDecimal("5.00"), 100),
                new ProductRecord("OIL-15L", "Sunflower Oil 15L Tin",
                        new BigDecimal("2100.00"), new BigDecimal("12.00"), 40),
                new ProductRecord("SUGAR-50KG", "Wholesale Sugar 50kg Sack",
                        new BigDecimal("2000.00"), new BigDecimal("5.00"), 10)
        ));
    }
}
```

### 5.6 API Controller & Exception Handler (`api/`)

**`InvoiceWorkflowController.java`**
```java
package com.example.agentic.api;

import com.example.agentic.application.orchestration.InvoiceOrchestrator;
import com.example.agentic.domain.invoice.InvoiceDraftRequest;
import com.example.agentic.domain.invoice.InvoiceDraftResponse;
import com.example.agentic.domain.invoice.ToolAuditEntry;
import com.example.agentic.infrastructure.persistence.ToolAuditRepository;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/workflows/invoices")
public class InvoiceWorkflowController {

    private final InvoiceOrchestrator orchestrator;
    private final ToolAuditRepository auditRepository;

    public InvoiceWorkflowController(InvoiceOrchestrator orchestrator,
                                     ToolAuditRepository auditRepository) {
        this.orchestrator = orchestrator;
        this.auditRepository = auditRepository;
    }

    @PostMapping("/draft")
    public ResponseEntity<InvoiceDraftResponse> createDraft(@Valid @RequestBody InvoiceDraftRequest request) {
        InvoiceDraftResponse response = orchestrator.prepareDraft(request);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/audit/{idempotencyKey}")
    public ResponseEntity<List<ToolAuditEntry>> getAudit(@PathVariable String idempotencyKey) {
        return ResponseEntity.ok(auditRepository.findByIdempotencyKeyOrderByIdAsc(idempotencyKey));
    }
}
```

**`WorkflowExceptionHandler.java`**
```java
package com.example.agentic.api;

import com.example.agentic.domain.invoice.InvoiceWorkflowException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.Map;

@RestControllerAdvice(assignableTypes = InvoiceWorkflowController.class)
public class WorkflowExceptionHandler {

    @ExceptionHandler(InvoiceWorkflowException.class)
    public ResponseEntity<Map<String, Object>> handleWorkflowError(InvoiceWorkflowException ex) {
        HttpStatus status = switch (ex.getErrorCode()) {
            case INVALID_CART -> HttpStatus.BAD_REQUEST;
            case UNKNOWN_SKU -> HttpStatus.NOT_FOUND;
            case INSUFFICIENT_STOCK, CONFLICT -> HttpStatus.CONFLICT;
            case DEADLINE_EXCEEDED -> HttpStatus.GATEWAY_TIMEOUT;
        };
        return ResponseEntity.status(status).body(Map.of(
                "errorCode", ex.getErrorCode().name(),
                "message", ex.getMessage(),
                "timestamp", Instant.now().toString()
        ));
    }
}
```

---

## 6. Windows Commands (`cmd.exe` & PowerShell)

### Start Application
```bat
mvn test
mvn spring-boot:run
```

### Command Prompt (`cmd.exe`)
```bat
curl.exe -X POST http://localhost:8080/api/workflows/invoices/draft ^
  -H "Content-Type: application/json" ^
  -d "{\"userId\":\"staff-1\",\"customerId\":\"cust-101\",\"idempotencyKey\":\"req-1001\",\"claimedTotal\":10.00,\"items\":[{\"sku\":\"rice-25kg\",\"quantity\":2},{\"sku\":\"OIL-15L\",\"quantity\":1}]}"

curl.exe http://localhost:8080/api/workflows/invoices/audit/req-1001
```

### PowerShell (`curl.exe` + JSON file avoids escaping issues)
```powershell
@'
{
  "userId": "staff-1",
  "customerId": "cust-101",
  "idempotencyKey": "req-1001",
  "claimedTotal": 10.00,
  "items": [
    { "sku": "rice-25kg", "quantity": 2 },
    { "sku": "OIL-15L", "quantity": 1 }
  ]
}
'@ | Set-Content -Encoding UTF8 .\invoice-req.json

curl.exe -X POST http://localhost:8080/api/workflows/invoices/draft -H "Content-Type: application/json" --data-binary "@invoice-req.json"
curl.exe -X POST http://localhost:8080/api/workflows/invoices/draft -H "Content-Type: application/json" --data-binary "@invoice-req.json"
curl.exe http://localhost:8080/api/workflows/invoices/audit/req-1001
```

---

## 7. Expected Output

First call (`claimedTotal: 10.00` is ignored and flagged!):
```json
{
  "invoiceId": "DRF-A1B2C3D4",
  "idempotencyKey": "req-1001",
  "customerId": "cust-101",
  "status": "DRAFT",
  "subtotal": 5700.00,
  "taxAmount": 432.00,
  "grandTotal": 6132.00,
  "llmAttemptedTotalIgnored": true,
  "replayedFromIdempotencyKey": false,
  "lineItems": [
    {
      "sku": "RICE-25KG",
      "productName": "Basmati Rice 25kg Bag",
      "quantity": 2,
      "unitPrice": 1800.00,
      "taxRatePercent": 5.00,
      "lineSubtotal": 3600.00,
      "lineTax": 180.00,
      "lineTotal": 3780.00
    },
    {
      "sku": "OIL-15L",
      "productName": "Sunflower Oil 15L Tin",
      "quantity": 1,
      "unitPrice": 2100.00,
      "taxRatePercent": 12.00,
      "lineSubtotal": 2100.00,
      "lineTax": 252.00,
      "lineTotal": 2352.00
    }
  ],
  "createdAt": "2026-12-26T07:00:00.123Z"
}
```

Second call with same `idempotencyKey: "req-1001"` returns the **exact same `invoiceId`** with `"replayedFromIdempotencyKey": true` and `"grandTotal": 6132.00`.

---

## 8. Tests (`InvoiceOrchestratorTest.java`)

No live Ollama required — runs completely offline with H2.

```java
package com.example.agentic.application.orchestration;

import com.example.agentic.domain.invoice.CartItemRequest;
import com.example.agentic.domain.invoice.InvoiceDraftRequest;
import com.example.agentic.domain.invoice.InvoiceDraftResponse;
import com.example.agentic.domain.invoice.InvoiceWorkflowException;
import com.example.agentic.domain.invoice.ToolAuditEntry;
import com.example.agentic.infrastructure.persistence.DraftInvoiceRepository;
import com.example.agentic.infrastructure.persistence.ToolAuditRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class InvoiceOrchestratorTest {

    @Autowired
    private InvoiceOrchestrator orchestrator;

    @Autowired
    private DraftInvoiceRepository draftInvoiceRepository;

    @Autowired
    private ToolAuditRepository auditRepository;

    @Test
    void llmCannotAlterAuthoritativeTotalsAndDuplicateLinesMerge() {
        String key = "idem-" + UUID.randomUUID();
        InvoiceDraftRequest request = new InvoiceDraftRequest(
                "user-a",
                "cust-55",
                key,
                List.of(
                        new CartItemRequest("rice-25kg", 1),
                        new CartItemRequest("RICE-25KG", 1),
                        new CartItemRequest("OIL-15L", 1)
                ),
                new BigDecimal("1.00") // tampered LLM-claimed total
        );

        InvoiceDraftResponse response = orchestrator.prepareDraft(request);

        assertThat(response.subtotal()).isEqualByComparingTo("5700.00");
        assertThat(response.taxAmount()).isEqualByComparingTo("432.00");
        assertThat(response.grandTotal()).isEqualByComparingTo("6132.00");
        assertThat(response.llmAttemptedTotalIgnored()).isTrue();
        assertThat(response.replayedFromIdempotencyKey()).isFalse();
        assertThat(response.lineItems()).hasSize(2);

        List<ToolAuditEntry> audits = auditRepository.findByIdempotencyKeyOrderByIdAsc(key);
        assertThat(audits).extracting(ToolAuditEntry::getStepName).containsExactly(
                "STEP_1_VALIDATE", "STEP_2_STOCK", "STEP_3_TOTALS", "STEP_4_PERSIST_DRAFT"
        );
        assertThat(audits).allMatch(a -> "SUCCESS".equals(a.getStatus()));
    }

    @Test
    void duplicateIdempotencyKeyReturnsSameDraftWithoutCreatingSecondRow() {
        String key = "idem-" + UUID.randomUUID();
        long beforeCount = draftInvoiceRepository.count();

        InvoiceDraftRequest request = new InvoiceDraftRequest(
                "user-a",
                "cust-55",
                key,
                List.of(new CartItemRequest("SUGAR-50KG", 2)),
                null
        );

        InvoiceDraftResponse first = orchestrator.prepareDraft(request);
        InvoiceDraftResponse second = orchestrator.prepareDraft(request);

        assertThat(second.invoiceId()).isEqualTo(first.invoiceId());
        assertThat(second.replayedFromIdempotencyKey()).isTrue();
        assertThat(second.grandTotal()).isEqualByComparingTo("4200.00");
        assertThat(draftInvoiceRepository.count()).isEqualTo(beforeCount + 1);
    }

    @Test
    void insufficientStockRejectsCleanlyAndPersistsFailedAudit() {
        String key = "idem-" + UUID.randomUUID();
        InvoiceDraftRequest request = new InvoiceDraftRequest(
                "user-a",
                "cust-55",
                key,
                List.of(new CartItemRequest("SUGAR-50KG", 999)),
                null
        );

        assertThatThrownBy(() -> orchestrator.prepareDraft(request))
                .isInstanceOf(InvoiceWorkflowException.class)
                .hasMessageContaining("Insufficient stock")
                .extracting("errorCode")
                .isEqualTo(InvoiceWorkflowException.ErrorCode.INSUFFICIENT_STOCK);

        assertThat(draftInvoiceRepository.findByIdempotencyKey(key)).isEmpty();
        List<ToolAuditEntry> audits = auditRepository.findByIdempotencyKeyOrderByIdAsc(key);
        assertThat(audits).anyMatch(a ->
                "STEP_2_STOCK".equals(a.getStepName()) && "FAILED".equals(a.getStatus()));
    }

    @Test
    void expiredDeadlineStopsWorkflowImmediately() {
        String key = "idem-" + UUID.randomUUID();
        InvoiceDraftRequest request = new InvoiceDraftRequest(
                "user-a",
                "cust-55",
                key,
                List.of(new CartItemRequest("RICE-25KG", 1)),
                null
        );
        DeadlineBudget expired = new DeadlineBudget(Duration.ofMillis(1));
        try {
            Thread.sleep(15);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }

        assertThatThrownBy(() -> orchestrator.prepareDraftWithBudget(request, "corr-1", expired))
                .isInstanceOf(InvoiceWorkflowException.class)
                .extracting("errorCode")
                .isEqualTo(InvoiceWorkflowException.ErrorCode.DEADLINE_EXCEEDED);
    }
}
```

---

## 9. Common Errors & Debugging

1. **Error:** `Audit rows disappear when INSUFFICIENT_STOCK is thrown.`  
   **Root cause:** `ToolAuditService.record(...)` ran in the same transaction (`REQUIRED`) as `InvoiceOrchestrator`, so the rollback wiped the audit log.  
   **Fix:** Keep `@Transactional(propagation = Propagation.REQUIRES_NEW)` on `ToolAuditService.record(...)` and verify you call it through the Spring proxy (not `this.record(...)`).
2. **Error:** `BigDecimal` gives `ArithmeticException: Non-terminating decimal expansion`.  
   **Root cause:** Calling `divide(divisor)` without scale and `RoundingMode`.  
   **Fix:** Always pass scale and `RoundingMode.HALF_UP`: `.divide(ONE_HUNDRED, 2, RoundingMode.HALF_UP)`.
3. **Error:** `Double` precision bug (`5700.000000000001`).  
   **Root cause:** Creating `new BigDecimal(double)` instead of string or `BigDecimal.valueOf(...)`.  
   **Fix:** Always use `new BigDecimal("1800.00")` and compare totals with `compareTo(...) == 0`, never `.equals(...)` (because `10.0` vs `10.00` fails `.equals()`).
4. **Error:** `DataIntegrityViolationException` on concurrent duplicate requests instead of returning existing draft.  
   **Root cause:** Two threads passed the `findByIdempotencyKey` check before either committed.  
   **Fix:** Always enforce a DB `UNIQUE` constraint and catch `DataIntegrityViolationException` to fetch and return the winning row (remember to flush via `saveAndFlush` so the exception triggers inside the `try` block!).

---

## 10. Production Considerations & Engineering Rules

| Area | Laptop Prototype (Today) | Production Grade |
| :--- | :--- | :--- |
| **Database** | H2 in-memory | PostgreSQL with Flyway migrations + proper indexes |
| **Stock Check** | Read-only check on `products` | Pessimistic lock (`SELECT ... FOR UPDATE`) or stock reservation table when moving `DRAFT -> CONFIRMED` |
| **User Identity** | `userId` in JSON body | Extracted strictly from verified JWT / Spring Security principal |
| **Thread Pool** | Single `FixedThreadPool(4)` | Bounded queue + `ThreadPoolExecutor` with rejection policy + Micrometer metrics |
| **Audit Log** | H2 table `tool_audit_entries` | Append-only audit table / Kafka event stream with retention policy |

### Engineering Rules Applied (from Course 12 Rules)
- **Rule 1:** LLM is **not** the source of truth for stock or invoice totals.
- **Rule 2:** `claimedTotal`, `sku`, and `quantity` are validated as untrusted inputs.
- **Rule 4:** `idempotencyKey` prevents duplicate invoice creation on retries.
- **Rule 5:** Workflow produces a **`DRAFT`** only — confirming/posting final invoices requires human approval (Day 27).
- **Rule 6:** `DeadlineBudget` and bounded thread pools cap latency and resource usage.

---

## 11. Real-World Example (Wholesale Store Billing Assistant)

A wholesale distributor's WhatsApp bot receives: *"Bhaiya 50 bag sugar aur 20 bag rice bhej do, mera bill ₹1,20,000 aayega."*
1. The LLM extracts structured cart intent (`SUGAR-50KG: 50`, `RICE-25KG: 20`, `claimedTotal: 120000`).
2. `InvoiceOrchestrator` runs: validates SKUs, checks warehouse stock in parallel, sees sugar has only `10` sacks left (`INSUFFICIENT_STOCK`), rolls back cleanly, writes a `FAILED` audit row, and returns HTTP `409`.
3. The assistant tells the customer accurately: *"Sorry, Sugar 50kg has only 10 sacks available right now."* No fake confirmation, no wrong price!

---

## 12. Daily Study Routine, Assignment & Definition of Done

- **10 min:** Draw why `Validate -> Stock -> Totals -> Draft` cannot delegate math to the LLM.
- **10 min:** Trace `DeadlineBudget` across sequential and parallel steps.
- **40 min:** Implement all classes and run `mvn test`.
- **15 min:** Test duplicate `idempotencyKey` and `claimedTotal: 1.00` via `curl.exe`.
- **10 min:** Record one lesson learned and one open question.

### Assignment
Add a `discountPercent` check rule (e.g., max `5%` for wholesale orders > ₹5,000, strictly computed in `CalculateTotalsTool` — reject any LLM-requested discount above `5%`!).

### Definition of Done
- [ ] `mvn test` passes all 4 tests in `InvoiceOrchestratorTest` with zero live Ollama calls.
- [ ] Tampered `claimedTotal` never alters `grandTotal` and sets `llmAttemptedTotalIgnored = true`.
- [ ] Duplicate `idempotencyKey` returns the exact same `invoiceId` with `replayedFromIdempotencyKey = true`.
- [ ] Insufficient stock returns HTTP `409` AND leaves a `FAILED` row in `tool_audit_entries`.
- [ ] You can explain why `REQUIRES_NEW` is needed for failure audit logging.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why shouldn't an LLM calculate invoice totals inside a tool-calling agent?**  
   **A:** LLMs do probabilistic token prediction, not exact decimal arithmetic. Totals, taxes, and discounts must always be computed deterministically in backend code (`BigDecimal` + DB rules) and treated as the sole source of truth.
2. **Q: How do you guarantee idempotency under concurrent duplicate HTTP requests?**  
   **A:** Combine a fast pre-check with a database `UNIQUE` constraint on `idempotency_key`, call `saveAndFlush` inside a `try/catch (DataIntegrityViolationException)`, and return the winning row after verifying caller ownership.
3. **Q: Why does a single `DeadlineBudget` beat per-step timeouts?**  
   **A:** Per-step timeouts multiply linearly with workflow length (e.g., 5 steps × 3s = 15s). A shared `DeadlineBudget` passes only the remaining time to each step so tail latency stays strictly capped.
4. **Q: How do you keep audit logs when a transactional business step throws an exception?**  
   **A:** Persist audit records via a separate Spring bean method annotated with `@Transactional(propagation = Propagation.REQUIRES_NEW)` so the audit commit succeeds independently of the outer rollback.
5. **Q: In Java 17 (without virtual threads), how do you safely parallelize independent tool calls?**  
   **A:** Use a dedicated bounded `ExecutorService` (`Executors.newFixedThreadPool`) with `CompletableFuture.supplyAsync(..., executor)`, call `.get(remainingMs, TimeUnit.MILLISECONDS)`, cancel remaining futures on timeout, and shut down the pool cleanly via `destroyMethod`.
