# Day 74 — Fintech and Business Workflow Agents

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 74 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Payment status assistant over `AuthoritativeLedgerService` (`BigDecimal`), guarded refund request workflow (`RefundWorkflowService`) with max threshold, payment-status eligibility, separation of duties, approval gate, idempotency key, ledger reconciliation, and SHA-256 hash-chained `ImmutableAuditService` |
| **Navigation** | [← Day 73 — Recommendation Agents](./day-73-recommendation-agents.md) · [Index](../README.md) · [Day 75 — Advanced RAG](./day-75-advanced-rag.md) |

---

## 1. Concept

### Simple English
Fintech and business workflow agents operate where **a single hallucination or duplicate execution costs real money, breaks regulatory compliance, or corrupts accounting books**. Unlike a casual FAQ bot, a payment or refund agent must sit behind **hard deterministic boundaries**.

The golden rule of financial AI systems is simple:

> **The model is never the source of truth for balances, invoice totals, exchange rates, permissions, or payment statuses.**

In a well-designed fintech workflow:
1. **Read-only status assistants** query an **authoritative ledger** using exact `BigDecimal` arithmetic and let the LLM only *phrase* the explanation (with a numeric integrity check so the model cannot rewrite `$1,250.00` into `$1,520.00`).
2. **State-changing workflows** (refunds, payouts, credit notes) enforce **business controls in Java services**, never in system prompts:
   - **Max threshold & approval gate:** Small refunds may queue or auto-eligible per policy; refunds above the threshold strictly require a human approver.
   - **Status eligibility:** You cannot refund a `FAILED` or already-`REFUNDED` payment, nor refund more than `originalAmount - alreadyRefunded`.
   - **Separation of duties (Four-Eyes Principle):** The person who requested a refund (`requestedBy`) can **never** approve their own refund (`approvedBy`).
   - **Idempotency key:** Network retries or double clicks return the existing refund request instead of debiting the ledger twice.
   - **Immutable audit trail:** Every state change appends a hash-chained audit event recording who acted, what changed, when, and the prior hash so silent tampering is detectable.
3. **Reconciliation** compares the internal authoritative ledger against the external payment gateway settlement report to catch missing entries, status drift, and penny-level amount mismatches.

### Natural Hinglish
Seedhi baat: **Paise ka hisaab kabhi bhi LLM ke bharose mat chhodo!** Agar customer puche *"Mera balance kitna hai?"* ya *"Mera ₹4,500 ka refund kab aayega?"*, toh exact number **PostgreSQL/ledger DB (`BigDecimal`)** se aayega — `qwen3:4b` sirf us result ko polite English/Hinglish mein samjha sakta hai.

Refund workflow mein socho jaise bank branch mein hota hai:
- Teller (requester) request dalta hai, par bada amount ho toh **Manager (`FINANCE_APPROVER`)** approve karega — **same banda khud ki request approve nahi kar sakta** (*separation of duties*).
- Agar network timeout ki wajah se client ne same request dobara bhej di, toh **`idempotencyKey`** duplicate refund rok dega.
- Har action ek **append-only audit log** mein SHA-256 hash chain ke saath save hoga — koi beech ka record edit kare toh `verifyChainIntegrity()` turant pakad lega.
- Shaam ko **reconciliation job** apni internal ledger book ko gateway ke settlement statement se match karke discrepancies flag karega.

### Why & When to Use It (and When NOT to)
- **Use strict workflow boundaries when:**
  - Moving money, issuing refunds, creating credit notes, adjusting stock/pricing, or altering customer accounts.
  - Regulations (SOX, PCI-DSS, RBI/PSD2 auditability) demand tamper-evident logs and dual control.
- **Do NOT use an autonomous LLM loop for:**
  - Calculating balances, tax rates, discounts, or ledger totals (`double` / LLM token math introduces silent errors).
  - Approving its own high-impact writes — the LLM can *draft* a refund request, never *approve* or *settle* one.

---

## 2. Internals (Under the Hood)

1. **`BigDecimal` Exact Arithmetic:**
   - IEEE 754 `double` cannot represent `0.10` or `0.20` accurately (`0.1 + 0.2 == 0.30000000000000004`). Every monetary value in `AuthoritativeLedgerService` uses `BigDecimal` normalized via `setScale(2, RoundingMode.HALF_UP)` and constructed from strings or integers, never `new BigDecimal(double)`.
   - Comparisons always use `compareTo()` (ignores scale differences: `100.0` equals `100.00`), never `equals()`.
2. **Idempotency Race Safety:**
   - `RefundWorkflowService` checks `idempotencyIndex` keyed by `tenantId + ":" + idempotencyKey` **inside a synchronized per-tenant/per-payment lock** (in production: a database `UNIQUE(tenant_id, idempotency_key)` constraint plus row-level `SELECT ... FOR UPDATE` or optimistic `@Version`).
   - Re-submitting the same key with the *exact same payload* returns the original `RefundRequest` (`replayed = true`). Re-submitting the same key with a *different amount or paymentId* fails with `409 Conflict` so a buggy client cannot silently mask a mismatched request!
3. **Separation of Duties + Role Gate:**
   - Even if the LLM outputs `"approvedBy": "manager-1"`, backend controllers pull the authenticated actor and roles from Spring Security / trusted request context — never from the LLM payload.
   - Policy checks `normalizedRequester.equals(normalizedApprover)` case-insensitively and requires role `FINANCE_APPROVER`.
4. **Numeric Integrity Guard for Payment Status Narration:**
   - After calling the `LlmNarrationPort`, `PaymentStatusAssistantService` checks that every authoritative `BigDecimal` formatted amount (`payment.amount()`, `payment.refundedAmount()`, `remainingRefundable`, `account.availableBalance()`) appears intact and that no *unexpected* currency amount appears in the narration. If the LLM hallucinates or fails, we fall back deterministically to a safe backend template.
5. **SHA-256 Hash-Chained Audit Log:**
   - Each `AuditEntry` computes `entryHash = sha256(prevHash + "|" + auditId + "|" + tenantId + "|" + actor + "|" + action + "|" + resourceId + "|" + details + "|" + occurredAt)`. Editing or deleting any middle row breaks every downstream hash link.
   - For production compliance, anchor the latest head hash periodically to external WORM storage (for example S3 Object Lock) so even a DB superuser cannot rewrite the entire chain from genesis.
6. **Three-Way / Two-Way Reconciliation:**
   - Pairs authoritative ledger records against external gateway settlement lines by `paymentId` and classifies: `MATCHED`, `AMOUNT_MISMATCH`, `STATUS_MISMATCH`, `MISSING_IN_LEDGER`, `MISSING_IN_GATEWAY`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    User["User or Agent Request"] --> API["FintechWorkflowController"]
    API -->|"GET payment status"| StatusSvc["PaymentStatusAssistantService"]
    StatusSvc --> Ledger["AuthoritativeLedgerService (BigDecimal)"]
    StatusSvc --> Narration["LlmNarrationPort (Optional + Fallback)"]
    Narration --> Guard["Numeric Integrity Verifier"]
    Guard --> User

    API -->|"POST refund request"| RefundSvc["RefundWorkflowService"]
    RefundSvc --> Idemp["Idempotency Key Check (tenant + key)"]
    Idemp --> Policy["RefundControlPolicy (Status, Cap, Balance)"]
    Policy --> Gate{"Amount > Auto Threshold?"}
    Gate -->|"Yes"| Pending["Save PENDING_APPROVAL (Human Gate)"]
    Gate -->|"No (still requires approval role or queued)"| Pending
    Pending --> Audit1["ImmutableAuditService (SHA-256 Chain)"]

    Approver["Human Finance Approver"] -->|"POST approve"| RefundSvc
    RefundSvc --> SoD["Separation of Duties + Role Check"]
    SoD --> Debit["AuthoritativeLedgerService.applyRefund (Atomic)"]
    Debit --> Audit2["ImmutableAuditService (SHA-256 Chain)"]

    ReconJob["Reconciliation Call"] --> Ledger
    Ledger --> ReconOut["ReconciliationResult (Discrepancy List)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/fintech/       [NEW - Day 74]
├── domain/
│   ├── AccountBalance.java
│   ├── AuditEntry.java
│   ├── ExternalSettlementLine.java
│   ├── PaymentRecord.java
│   ├── PaymentStatus.java
│   ├── PaymentStatusAnswer.java
│   ├── ReconciliationDiscrepancy.java
│   ├── ReconciliationResult.java
│   ├── RefundDecisionCommand.java
│   ├── RefundRequest.java
│   ├── RefundStatus.java
│   ├── RefundSubmissionCommand.java
│   └── RefundSubmissionResult.java
├── application/
│   ├── AuthoritativeLedgerService.java
│   ├── FintechExceptionHandler.java
│   ├── FintechWorkflowException.java
│   ├── ImmutableAuditService.java
│   ├── LlmNarrationPort.java
│   ├── PaymentStatusAssistantService.java
│   ├── RefundControlPolicy.java
│   └── RefundWorkflowService.java
├── infrastructure/
│   └── TemplateFallbackNarrationAdapter.java
└── api/
    └── FintechWorkflowController.java
src/test/java/com/example/agentic/fintech/       [NEW - Day 74]
├── RefundWorkflowServiceTest.java
├── PaymentStatusAssistantServiceTest.java
└── FintechWorkflowControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only Spring Boot `3.5.16` managed starters already listed in the course parent (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-test`). No extra third-party library is required for this self-contained lesson; in production swap the in-memory ledger/audit maps with Spring Data JPA + PostgreSQL + Flyway.

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-fintech-workflow

agentic:
  fintech:
    approval-required-above: 0.00
    max-single-refund: 50000.00
    default-currency: INR
    enforce-llm-numeric-verification: true
```

> Setting `approval-required-above: 0.00` enforces human approval on *every* refund in strict mode. Raise it (for example to `500.00`) only when business/risk teams explicitly authorize low-value automated approvals.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Domain Enums & Records

```java
package com.example.agentic.fintech.domain;

public enum PaymentStatus {
    INITIATED,
    SETTLED,
    PARTIALLY_REFUNDED,
    REFUNDED,
    FAILED,
    REVERSED
}
```

```java
package com.example.agentic.fintech.domain;

public enum RefundStatus {
    PENDING_APPROVAL,
    APPROVED,
    EXECUTED,
    REJECTED
}
```

```java
package com.example.agentic.fintech.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record AccountBalance(
        String accountId,
        String tenantId,
        String currency,
        BigDecimal availableBalance,
        BigDecimal reservedBalance,
        Instant updatedAt
) {
}
```

```java
package com.example.agentic.fintech.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentRecord(
        String paymentId,
        String tenantId,
        String accountId,
        String customerRef,
        BigDecimal amount,
        BigDecimal refundedAmount,
        String currency,
        PaymentStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    public BigDecimal remainingRefundable() {
        return amount.subtract(refundedAmount);
    }
}
```

```java
package com.example.agentic.fintech.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record RefundRequest(
        String refundId,
        String tenantId,
        String paymentId,
        BigDecimal amount,
        String currency,
        String reason,
        String requestedBy,
        String approvedBy,
        String idempotencyKey,
        RefundStatus status,
        boolean approvalRequired,
        String decisionNote,
        Instant createdAt,
        Instant updatedAt
) {
}
```

```java
package com.example.agentic.fintech.domain;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record RefundSubmissionCommand(
        @NotBlank @Size(max = 64) String paymentId,
        @NotNull @DecimalMin(value = "0.01", message = "Refund amount must be positive") BigDecimal amount,
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be 3 uppercase ISO letters") String currency,
        @NotBlank @Size(min = 5, max = 300) String reason,
        @NotBlank @Size(max = 128) String idempotencyKey
) {
}
```

```java
package com.example.agentic.fintech.domain;

public record RefundSubmissionResult(
        RefundRequest refundRequest,
        boolean replayed
) {
}
```

```java
package com.example.agentic.fintech.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefundDecisionCommand(
        @NotBlank @Size(min = 3, max = 300) String note
) {
}
```

```java
package com.example.agentic.fintech.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record ExternalSettlementLine(
        String paymentId,
        BigDecimal settledAmount,
        String currency,
        PaymentStatus reportedStatus,
        Instant settledAt
) {
}
```

```java
package com.example.agentic.fintech.domain;

public record ReconciliationDiscrepancy(
        String paymentId,
        String type,
        String detail
) {
}
```

```java
package com.example.agentic.fintech.domain;

import java.time.Instant;
import java.util.List;

public record ReconciliationResult(
        String tenantId,
        int ledgerCount,
        int externalCount,
        int matchedCount,
        List<ReconciliationDiscrepancy> discrepancies,
        Instant reconciledAt
) {
    public ReconciliationResult {
        discrepancies = discrepancies == null ? List.of() : List.copyOf(discrepancies);
    }
}
```

```java
package com.example.agentic.fintech.domain;

import java.time.Instant;

public record AuditEntry(
        long sequence,
        String auditId,
        String prevHash,
        String entryHash,
        String tenantId,
        String actor,
        String action,
        String resourceId,
        String details,
        Instant occurredAt
) {
}
```

```java
package com.example.agentic.fintech.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentStatusAnswer(
        String paymentId,
        String tenantId,
        PaymentStatus status,
        BigDecimal amount,
        BigDecimal refundedAmount,
        BigDecimal remainingRefundable,
        String currency,
        BigDecimal accountAvailableBalance,
        String narration,
        String authoritativeSource,
        boolean modelUsedForCalculations,
        boolean fallbackUsed,
        Instant asOf
) {
}
```

### 5.2 Exceptions & Error Handling

```java
package com.example.agentic.fintech.application;

import org.springframework.http.HttpStatus;

public class FintechWorkflowException extends RuntimeException {

    private final HttpStatus httpStatus;
    private final String errorCode;

    public FintechWorkflowException(HttpStatus httpStatus, String errorCode, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
```

```java
package com.example.agentic.fintech.application;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

@RestControllerAdvice
public class FintechExceptionHandler {

    @ExceptionHandler(FintechWorkflowException.class)
    public ProblemDetail handleWorkflowError(FintechWorkflowException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(ex.getHttpStatus(), ex.getMessage());
        problem.setTitle(ex.getErrorCode());
        problem.setProperty("errorCode", ex.getErrorCode());
        return problem;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationError(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setTitle("VALIDATION_ERROR");
        problem.setProperty("errorCode", "VALIDATION_ERROR");
        return problem;
    }
}
```

### 5.3 `ImmutableAuditService.java` (SHA-256 Hash Chain)

```java
package com.example.agentic.fintech.application;

import com.example.agentic.fintech.domain.AuditEntry;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class ImmutableAuditService {

    private static final String GENESIS_HASH = "0".repeat(64);
    private final List<AuditEntry> entries = new ArrayList<>();

    public synchronized AuditEntry record(
            String tenantId,
            String actor,
            String action,
            String resourceId,
            String details
    ) {
        long seq = entries.size() + 1L;
        String auditId = "AUD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String prevHash = entries.isEmpty() ? GENESIS_HASH : entries.get(entries.size() - 1).entryHash();
        Instant now = Instant.now();
        String safeDetails = details == null ? "" : details;
        String entryHash = computeHash(prevHash, seq, auditId, tenantId, actor, action, resourceId, safeDetails, now);
        AuditEntry entry = new AuditEntry(seq, auditId, prevHash, entryHash, tenantId, actor, action, resourceId, safeDetails, now);
        entries.add(entry);
        return entry;
    }

    public synchronized List<AuditEntry> findByTenant(String tenantId) {
        return entries.stream()
                .filter(entry -> entry.tenantId().equals(tenantId))
                .toList();
    }

    public synchronized boolean verifyChainIntegrity() {
        String expectedPrev = GENESIS_HASH;
        for (AuditEntry entry : entries) {
            if (!expectedPrev.equals(entry.prevHash())) {
                return false;
            }
            String recomputed = computeHash(
                    entry.prevHash(),
                    entry.sequence(),
                    entry.auditId(),
                    entry.tenantId(),
                    entry.actor(),
                    entry.action(),
                    entry.resourceId(),
                    entry.details(),
                    entry.occurredAt()
            );
            if (!recomputed.equals(entry.entryHash())) {
                return false;
            }
            expectedPrev = entry.entryHash();
        }
        return true;
    }

    public synchronized void replaceEntryForTamperTest(int index, AuditEntry tampered) {
        entries.set(index, tampered);
    }

    private String computeHash(
            String prevHash,
            long sequence,
            String auditId,
            String tenantId,
            String actor,
            String action,
            String resourceId,
            String details,
            Instant occurredAt
    ) {
        String payload = String.join("|",
                prevHash,
                String.valueOf(sequence),
                auditId,
                tenantId,
                actor,
                action,
                resourceId,
                details,
                occurredAt.toString()
        );
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
```

### 5.4 `AuthoritativeLedgerService.java` (`BigDecimal` Ledger + Reconciliation)

```java
package com.example.agentic.fintech.application;

import com.example.agentic.fintech.domain.AccountBalance;
import com.example.agentic.fintech.domain.ExternalSettlementLine;
import com.example.agentic.fintech.domain.PaymentRecord;
import com.example.agentic.fintech.domain.PaymentStatus;
import com.example.agentic.fintech.domain.ReconciliationDiscrepancy;
import com.example.agentic.fintech.domain.ReconciliationResult;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AuthoritativeLedgerService {

    private final Map<String, AccountBalance> accounts = new ConcurrentHashMap<>();
    private final Map<String, PaymentRecord> payments = new ConcurrentHashMap<>();

    public AuthoritativeLedgerService() {
        seedInitialData();
    }

    public static BigDecimal money(String value) {
        return new BigDecimal(value).setScale(2, RoundingMode.HALF_UP);
    }

    public AccountBalance getAccount(String tenantId, String accountId) {
        AccountBalance account = accounts.get(accountId);
        if (account == null || !account.tenantId().equals(tenantId)) {
            throw new FintechWorkflowException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND",
                    "Account not found for tenant: " + accountId);
        }
        return account;
    }

    public PaymentRecord getPayment(String tenantId, String paymentId) {
        PaymentRecord payment = payments.get(paymentId);
        if (payment == null || !payment.tenantId().equals(tenantId)) {
            throw new FintechWorkflowException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND",
                    "Payment not found for tenant: " + paymentId);
        }
        return payment;
    }

    public synchronized PaymentRecord applyRefund(String tenantId, String paymentId, BigDecimal refundAmount) {
        BigDecimal normalized = refundAmount.setScale(2, RoundingMode.HALF_UP);
        PaymentRecord payment = getPayment(tenantId, paymentId);
        if (payment.status() != PaymentStatus.SETTLED && payment.status() != PaymentStatus.PARTIALLY_REFUNDED) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "PAYMENT_NOT_REFUNDABLE",
                    "Payment status " + payment.status() + " is not eligible for refund");
        }
        BigDecimal remaining = payment.remainingRefundable();
        if (normalized.compareTo(remaining) > 0) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "EXCEEDS_REFUNDABLE_AMOUNT",
                    "Requested refund " + normalized + " exceeds remaining refundable amount " + remaining);
        }

        AccountBalance account = getAccount(tenantId, payment.accountId());
        if (account.availableBalance().compareTo(normalized) < 0) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "INSUFFICIENT_MERCHANT_BALANCE",
                    "Account balance " + account.availableBalance() + " is below refund " + normalized);
        }

        BigDecimal newRefunded = payment.refundedAmount().add(normalized).setScale(2, RoundingMode.HALF_UP);
        PaymentStatus newStatus = newRefunded.compareTo(payment.amount()) == 0
                ? PaymentStatus.REFUNDED
                : PaymentStatus.PARTIALLY_REFUNDED;
        Instant now = Instant.now();

        PaymentRecord updatedPayment = new PaymentRecord(
                payment.paymentId(),
                payment.tenantId(),
                payment.accountId(),
                payment.customerRef(),
                payment.amount(),
                newRefunded,
                payment.currency(),
                newStatus,
                payment.createdAt(),
                now
        );
        AccountBalance updatedAccount = new AccountBalance(
                account.accountId(),
                account.tenantId(),
                account.currency(),
                account.availableBalance().subtract(normalized).setScale(2, RoundingMode.HALF_UP),
                account.reservedBalance(),
                now
        );

        payments.put(paymentId, updatedPayment);
        accounts.put(account.accountId(), updatedAccount);
        return updatedPayment;
    }

    public ReconciliationResult reconcile(String tenantId, List<ExternalSettlementLine> externalLines) {
        Map<String, PaymentRecord> ledgerById = new HashMap<>();
        for (PaymentRecord payment : payments.values()) {
            if (payment.tenantId().equals(tenantId)) {
                ledgerById.put(payment.paymentId(), payment);
            }
        }

        Map<String, ExternalSettlementLine> externalById = new HashMap<>();
        for (ExternalSettlementLine line : externalLines) {
            externalById.put(line.paymentId(), line);
        }

        List<ReconciliationDiscrepancy> discrepancies = new ArrayList<>();
        int matched = 0;

        for (Map.Entry<String, PaymentRecord> entry : ledgerById.entrySet()) {
            String paymentId = entry.getKey();
            PaymentRecord ledger = entry.getValue();
            ExternalSettlementLine ext = externalById.get(paymentId);
            if (ext == null) {
                discrepancies.add(new ReconciliationDiscrepancy(
                        paymentId,
                        "MISSING_IN_GATEWAY",
                        "Ledger has " + ledger.status() + " " + ledger.amount() + " " + ledger.currency()
                ));
                continue;
            }
            BigDecimal extAmount = ext.settledAmount().setScale(2, RoundingMode.HALF_UP);
            if (!ledger.currency().equals(ext.currency()) || ledger.amount().compareTo(extAmount) != 0) {
                discrepancies.add(new ReconciliationDiscrepancy(
                        paymentId,
                        "AMOUNT_MISMATCH",
                        "Ledger=" + ledger.amount() + " " + ledger.currency()
                                + ", Gateway=" + extAmount + " " + ext.currency()
                ));
            } else if (ledger.status() != ext.reportedStatus()) {
                discrepancies.add(new ReconciliationDiscrepancy(
                        paymentId,
                        "STATUS_MISMATCH",
                        "Ledger=" + ledger.status() + ", Gateway=" + ext.reportedStatus()
                ));
            } else {
                matched++;
            }
        }

        for (Map.Entry<String, ExternalSettlementLine> entry : externalById.entrySet()) {
            if (!ledgerById.containsKey(entry.getKey())) {
                ExternalSettlementLine ext = entry.getValue();
                discrepancies.add(new ReconciliationDiscrepancy(
                        entry.getKey(),
                        "MISSING_IN_LEDGER",
                        "Gateway reports " + ext.reportedStatus() + " " + ext.settledAmount() + " " + ext.currency()
                ));
            }
        }

        return new ReconciliationResult(
                tenantId,
                ledgerById.size(),
                externalById.size(),
                matched,
                discrepancies,
                Instant.now()
        );
    }

    private void seedInitialData() {
        Instant seededAt = Instant.parse("2026-12-01T08:00:00Z");
        accounts.put("ACC-T1-MAIN", new AccountBalance(
                "ACC-T1-MAIN", "tenant-acme", "INR", money("125000.00"), money("5000.00"), seededAt));
        accounts.put("ACC-T2-MAIN", new AccountBalance(
                "ACC-T2-MAIN", "tenant-beta", "INR", money("40000.00"), money("0.00"), seededAt));

        payments.put("PAY-1001", new PaymentRecord(
                "PAY-1001", "tenant-acme", "ACC-T1-MAIN", "CUST-88",
                money("4500.00"), money("0.00"), "INR", PaymentStatus.SETTLED, seededAt, seededAt));
        payments.put("PAY-1002", new PaymentRecord(
                "PAY-1002", "tenant-acme", "ACC-T1-MAIN", "CUST-91",
                money("18000.00"), money("2000.00"), "INR", PaymentStatus.PARTIALLY_REFUNDED, seededAt, seededAt));
        payments.put("PAY-1003", new PaymentRecord(
                "PAY-1003", "tenant-acme", "ACC-T1-MAIN", "CUST-99",
                money("1200.00"), money("0.00"), "INR", PaymentStatus.FAILED, seededAt, seededAt));
        payments.put("PAY-2001", new PaymentRecord(
                "PAY-2001", "tenant-beta", "ACC-T2-MAIN", "CUST-12",
                money("9500.00"), money("0.00"), "INR", PaymentStatus.SETTLED, seededAt, seededAt));
    }
}
```

### 5.5 `RefundControlPolicy.java` & `RefundWorkflowService.java`

```java
package com.example.agentic.fintech.application;

import com.example.agentic.fintech.domain.PaymentRecord;
import com.example.agentic.fintech.domain.PaymentStatus;
import com.example.agentic.fintech.domain.RefundRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

@Component
public class RefundControlPolicy {

    private static final String APPROVER_ROLE = "FINANCE_APPROVER";
    private final BigDecimal approvalRequiredAbove;
    private final BigDecimal maxSingleRefund;

    public RefundControlPolicy(
            @Value("${agentic.fintech.approval-required-above:0.00}") BigDecimal approvalRequiredAbove,
            @Value("${agentic.fintech.max-single-refund:50000.00}") BigDecimal maxSingleRefund
    ) {
        this.approvalRequiredAbove = approvalRequiredAbove.setScale(2, RoundingMode.HALF_UP);
        this.maxSingleRefund = maxSingleRefund.setScale(2, RoundingMode.HALF_UP);
    }

    public void validateSubmission(PaymentRecord payment, BigDecimal requestedAmount, String currency) {
        BigDecimal normalized = requestedAmount.setScale(2, RoundingMode.HALF_UP);
        if (normalized.compareTo(BigDecimal.ZERO) <= 0) {
            throw new FintechWorkflowException(HttpStatus.BAD_REQUEST, "INVALID_AMOUNT",
                    "Refund amount must be strictly positive");
        }
        if (normalized.compareTo(maxSingleRefund) > 0) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "MAX_REFUND_LIMIT_EXCEEDED",
                    "Refund " + normalized + " exceeds max single refund limit " + maxSingleRefund);
        }
        if (!payment.currency().equalsIgnoreCase(currency)) {
            throw new FintechWorkflowException(HttpStatus.BAD_REQUEST, "CURRENCY_MISMATCH",
                    "Payment currency is " + payment.currency() + " but refund requested in " + currency);
        }
        if (payment.status() != PaymentStatus.SETTLED && payment.status() != PaymentStatus.PARTIALLY_REFUNDED) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "INELIGIBLE_PAYMENT_STATUS",
                    "Cannot refund payment in status " + payment.status());
        }
        BigDecimal remaining = payment.remainingRefundable();
        if (normalized.compareTo(remaining) > 0) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "EXCEEDS_REFUNDABLE_AMOUNT",
                    "Requested refund " + normalized + " exceeds remaining refundable amount " + remaining);
        }
    }

    public boolean requiresHumanApproval(BigDecimal requestedAmount) {
        BigDecimal normalized = requestedAmount.setScale(2, RoundingMode.HALF_UP);
        return normalized.compareTo(approvalRequiredAbove) > 0;
    }

    public void validateApprover(RefundRequest request, String approver, Set<String> roles) {
        if (approver == null || approver.isBlank()) {
            throw new FintechWorkflowException(HttpStatus.FORBIDDEN, "MISSING_APPROVER",
                    "Authenticated approver identity is required");
        }
        if (roles == null || !roles.contains(APPROVER_ROLE)) {
            throw new FintechWorkflowException(HttpStatus.FORBIDDEN, "INSUFFICIENT_ROLE",
                    "Role " + APPROVER_ROLE + " is required to decide refunds");
        }
        if (request.requestedBy().equalsIgnoreCase(approver.trim())) {
            throw new FintechWorkflowException(HttpStatus.FORBIDDEN, "SEPARATION_OF_DUTIES_VIOLATION",
                    "Requester cannot approve or reject their own refund request");
        }
    }
}
```

```java
package com.example.agentic.fintech.application;

import com.example.agentic.fintech.domain.PaymentRecord;
import com.example.agentic.fintech.domain.RefundRequest;
import com.example.agentic.fintech.domain.RefundStatus;
import com.example.agentic.fintech.domain.RefundSubmissionCommand;
import com.example.agentic.fintech.domain.RefundSubmissionResult;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RefundWorkflowService {

    private final AuthoritativeLedgerService ledgerService;
    private final RefundControlPolicy controlPolicy;
    private final ImmutableAuditService auditService;

    private final Map<String, RefundRequest> refundsById = new ConcurrentHashMap<>();
    private final Map<String, String> idempotencyIndex = new ConcurrentHashMap<>();

    public RefundWorkflowService(
            AuthoritativeLedgerService ledgerService,
            RefundControlPolicy controlPolicy,
            ImmutableAuditService auditService
    ) {
        this.ledgerService = ledgerService;
        this.controlPolicy = controlPolicy;
        this.auditService = auditService;
    }

    public synchronized RefundSubmissionResult submitRefund(
            String tenantId,
            String requestedBy,
            RefundSubmissionCommand command
    ) {
        String idempCompositeKey = tenantId + ":" + command.idempotencyKey().trim();
        BigDecimal normalizedAmount = command.amount().setScale(2, RoundingMode.HALF_UP);

        String existingRefundId = idempotencyIndex.get(idempCompositeKey);
        if (existingRefundId != null) {
            RefundRequest existing = refundsById.get(existingRefundId);
            boolean samePayload = existing.paymentId().equals(command.paymentId())
                    && existing.amount().compareTo(normalizedAmount) == 0
                    && existing.currency().equalsIgnoreCase(command.currency());
            if (!samePayload) {
                throw new FintechWorkflowException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                        "Idempotency key already used for a different refund payload");
            }
            auditService.record(tenantId, requestedBy, "REFUND_SUBMIT_REPLAYED", existing.refundId(),
                    "key=" + command.idempotencyKey());
            return new RefundSubmissionResult(existing, true);
        }

        PaymentRecord payment = ledgerService.getPayment(tenantId, command.paymentId());
        controlPolicy.validateSubmission(payment, normalizedAmount, command.currency());

        boolean approvalRequired = controlPolicy.requiresHumanApproval(normalizedAmount);
        String refundId = "RFD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Instant now = Instant.now();

        RefundRequest refund = new RefundRequest(
                refundId,
                tenantId,
                payment.paymentId(),
                normalizedAmount,
                command.currency().toUpperCase(),
                command.reason().trim(),
                requestedBy.trim(),
                null,
                command.idempotencyKey().trim(),
                RefundStatus.PENDING_APPROVAL,
                approvalRequired,
                approvalRequired ? "Awaiting FINANCE_APPROVER sign-off" : "Eligible for fast-track approval",
                now,
                now
        );

        refundsById.put(refundId, refund);
        idempotencyIndex.put(idempCompositeKey, refundId);
        auditService.record(tenantId, requestedBy, "REFUND_REQUESTED", refundId,
                "payment=" + payment.paymentId() + ",amount=" + normalizedAmount + " " + refund.currency()
                        + ",approvalRequired=" + approvalRequired + ",key=" + refund.idempotencyKey());

        return new RefundSubmissionResult(refund, false);
    }

    public synchronized RefundRequest approveAndExecuteRefund(
            String tenantId,
            String refundId,
            String approver,
            Set<String> approverRoles,
            String note
    ) {
        RefundRequest existing = getRefundForTenant(tenantId, refundId);
        if (existing.status() != RefundStatus.PENDING_APPROVAL) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "INVALID_REFUND_STATE",
                    "Refund " + refundId + " is in state " + existing.status() + " and cannot be approved");
        }
        controlPolicy.validateApprover(existing, approver, approverRoles);

        PaymentRecord updatedPayment = ledgerService.applyRefund(tenantId, existing.paymentId(), existing.amount());
        RefundRequest executed = new RefundRequest(
                existing.refundId(),
                existing.tenantId(),
                existing.paymentId(),
                existing.amount(),
                existing.currency(),
                existing.reason(),
                existing.requestedBy(),
                approver.trim(),
                existing.idempotencyKey(),
                RefundStatus.EXECUTED,
                existing.approvalRequired(),
                note.trim(),
                existing.createdAt(),
                Instant.now()
        );
        refundsById.put(refundId, executed);

        auditService.record(tenantId, approver, "REFUND_APPROVED_AND_EXECUTED", refundId,
                "payment=" + existing.paymentId() + ",amount=" + existing.amount()
                        + ",newPaymentStatus=" + updatedPayment.status()
                        + ",newRefundedTotal=" + updatedPayment.refundedAmount());
        return executed;
    }

    public synchronized RefundRequest rejectRefund(
            String tenantId,
            String refundId,
            String approver,
            Set<String> approverRoles,
            String note
    ) {
        RefundRequest existing = getRefundForTenant(tenantId, refundId);
        if (existing.status() != RefundStatus.PENDING_APPROVAL) {
            throw new FintechWorkflowException(HttpStatus.CONFLICT, "INVALID_REFUND_STATE",
                    "Refund " + refundId + " is in state " + existing.status() + " and cannot be rejected");
        }
        controlPolicy.validateApprover(existing, approver, approverRoles);

        RefundRequest rejected = new RefundRequest(
                existing.refundId(),
                existing.tenantId(),
                existing.paymentId(),
                existing.amount(),
                existing.currency(),
                existing.reason(),
                existing.requestedBy(),
                approver.trim(),
                existing.idempotencyKey(),
                RefundStatus.REJECTED,
                existing.approvalRequired(),
                note.trim(),
                existing.createdAt(),
                Instant.now()
        );
        refundsById.put(refundId, rejected);

        auditService.record(tenantId, approver, "REFUND_REJECTED", refundId, "reason=" + note.trim());
        return rejected;
    }

    public RefundRequest getRefundForTenant(String tenantId, String refundId) {
        RefundRequest refund = refundsById.get(refundId);
        if (refund == null || !refund.tenantId().equals(tenantId)) {
            throw new FintechWorkflowException(HttpStatus.NOT_FOUND, "REFUND_NOT_FOUND",
                    "Refund not found for tenant: " + refundId);
        }
        return refund;
    }
}
```

### 5.6 `LlmNarrationPort.java`, `TemplateFallbackNarrationAdapter.java`, and `PaymentStatusAssistantService.java`

```java
package com.example.agentic.fintech.application;

public interface LlmNarrationPort {
    String narratePaymentStatus(String authoritativeFactsSummary, String userQuestion);
}
```

```java
package com.example.agentic.fintech.infrastructure;

import com.example.agentic.fintech.application.LlmNarrationPort;
import org.springframework.stereotype.Component;

@Component
public class TemplateFallbackNarrationAdapter implements LlmNarrationPort {

    @Override
    public String narratePaymentStatus(String authoritativeFactsSummary, String userQuestion) {
        return authoritativeFactsSummary;
    }
}
```

```java
package com.example.agentic.fintech.application;

import com.example.agentic.fintech.domain.AccountBalance;
import com.example.agentic.fintech.domain.PaymentRecord;
import com.example.agentic.fintech.domain.PaymentStatusAnswer;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class PaymentStatusAssistantService {

    private static final Pattern DECIMAL_AMOUNT_PATTERN = Pattern.compile("\\b\\d+\\.\\d{2}\\b");

    private final AuthoritativeLedgerService ledgerService;
    private final LlmNarrationPort narrationPort;
    private final ImmutableAuditService auditService;

    public PaymentStatusAssistantService(
            AuthoritativeLedgerService ledgerService,
            LlmNarrationPort narrationPort,
            ImmutableAuditService auditService
    ) {
        this.ledgerService = ledgerService;
        this.narrationPort = narrationPort;
        this.auditService = auditService;
    }

    public PaymentStatusAnswer explainPaymentStatus(
            String tenantId,
            String actor,
            String paymentId,
            String userQuestion
    ) {
        PaymentRecord payment = ledgerService.getPayment(tenantId, paymentId);
        AccountBalance account = ledgerService.getAccount(tenantId, payment.accountId());
        BigDecimal remaining = payment.remainingRefundable();

        String deterministicSummary = String.format(
                "Payment %s is %s. Original amount: %s %s. Refunded: %s %s. Remaining refundable: %s %s. "
                        + "Account available balance: %s %s.",
                payment.paymentId(),
                payment.status(),
                payment.amount().toPlainString(),
                payment.currency(),
                payment.refundedAmount().toPlainString(),
                payment.currency(),
                remaining.toPlainString(),
                payment.currency(),
                account.availableBalance().toPlainString(),
                account.currency()
        );

        String narration = deterministicSummary;
        boolean fallbackUsed = false;

        try {
            String candidate = narrationPort.narratePaymentStatus(deterministicSummary, userQuestion);
            if (candidate == null || candidate.isBlank() || !amountsMatchAuthoritativeFacts(candidate, payment, remaining, account)) {
                fallbackUsed = true;
            } else {
                narration = candidate.trim();
            }
        } catch (RuntimeException ex) {
            fallbackUsed = true;
        }

        auditService.record(tenantId, actor, "PAYMENT_STATUS_QUERIED", paymentId,
                "status=" + payment.status() + ",fallbackUsed=" + fallbackUsed);

        return new PaymentStatusAnswer(
                payment.paymentId(),
                payment.tenantId(),
                payment.status(),
                payment.amount(),
                payment.refundedAmount(),
                remaining,
                payment.currency(),
                account.availableBalance(),
                narration,
                "AUTHORITATIVE_LEDGER_DB",
                false,
                fallbackUsed,
                Instant.now()
        );
    }

    private boolean amountsMatchAuthoritativeFacts(
            String candidate,
            PaymentRecord payment,
            BigDecimal remaining,
            AccountBalance account
    ) {
        Set<String> allowed = Set.of(
                payment.amount().toPlainString(),
                payment.refundedAmount().toPlainString(),
                remaining.toPlainString(),
                account.availableBalance().toPlainString()
        );
        Set<String> mentioned = new HashSet<>();
        Matcher matcher = DECIMAL_AMOUNT_PATTERN.matcher(candidate);
        while (matcher.find()) {
            mentioned.add(matcher.group());
        }
        return !mentioned.isEmpty() && allowed.containsAll(mentioned);
    }
}
```

### 5.7 `FintechWorkflowController.java`

```java
package com.example.agentic.fintech.api;

import com.example.agentic.fintech.application.AuthoritativeLedgerService;
import com.example.agentic.fintech.application.ImmutableAuditService;
import com.example.agentic.fintech.application.PaymentStatusAssistantService;
import com.example.agentic.fintech.application.RefundWorkflowService;
import com.example.agentic.fintech.domain.AuditEntry;
import com.example.agentic.fintech.domain.ExternalSettlementLine;
import com.example.agentic.fintech.domain.PaymentStatusAnswer;
import com.example.agentic.fintech.domain.ReconciliationResult;
import com.example.agentic.fintech.domain.RefundDecisionCommand;
import com.example.agentic.fintech.domain.RefundRequest;
import com.example.agentic.fintech.domain.RefundSubmissionCommand;
import com.example.agentic.fintech.domain.RefundSubmissionResult;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/fintech")
public class FintechWorkflowController {

    private final PaymentStatusAssistantService statusAssistantService;
    private final RefundWorkflowService refundWorkflowService;
    private final AuthoritativeLedgerService ledgerService;
    private final ImmutableAuditService auditService;

    public FintechWorkflowController(
            PaymentStatusAssistantService statusAssistantService,
            RefundWorkflowService refundWorkflowService,
            AuthoritativeLedgerService ledgerService,
            ImmutableAuditService auditService
    ) {
        this.statusAssistantService = statusAssistantService;
        this.refundWorkflowService = refundWorkflowService;
        this.ledgerService = ledgerService;
        this.auditService = auditService;
    }

    @GetMapping("/payments/{paymentId}/status")
    public PaymentStatusAnswer getPaymentStatus(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Actor-Id") String actorId,
            @PathVariable String paymentId,
            @RequestParam(defaultValue = "What is the status of this payment?") String question
    ) {
        return statusAssistantService.explainPaymentStatus(tenantId, actorId, paymentId, question);
    }

    @PostMapping("/refunds")
    public ResponseEntity<RefundSubmissionResult> submitRefund(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Actor-Id") String actorId,
            @Valid @RequestBody RefundSubmissionCommand command
    ) {
        RefundSubmissionResult result = refundWorkflowService.submitRefund(tenantId, actorId, command);
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(result);
    }

    @PostMapping("/refunds/{refundId}/approve")
    public RefundRequest approveRefund(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Actor-Id") String actorId,
            @RequestHeader(value = "X-Actor-Roles", defaultValue = "") String rolesHeader,
            @PathVariable String refundId,
            @Valid @RequestBody RefundDecisionCommand command
    ) {
        Set<String> roles = parseRoles(rolesHeader);
        return refundWorkflowService.approveAndExecuteRefund(tenantId, refundId, actorId, roles, command.note());
    }

    @PostMapping("/refunds/{refundId}/reject")
    public RefundRequest rejectRefund(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Actor-Id") String actorId,
            @RequestHeader(value = "X-Actor-Roles", defaultValue = "") String rolesHeader,
            @PathVariable String refundId,
            @Valid @RequestBody RefundDecisionCommand command
    ) {
        Set<String> roles = parseRoles(rolesHeader);
        return refundWorkflowService.rejectRefund(tenantId, refundId, actorId, roles, command.note());
    }

    @PostMapping("/reconciliation")
    public ReconciliationResult reconcile(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestBody List<ExternalSettlementLine> externalLines
    ) {
        return ledgerService.reconcile(tenantId, externalLines);
    }

    @GetMapping("/audit")
    public Map<String, Object> getAuditTrail(@RequestHeader("X-Tenant-Id") String tenantId) {
        List<AuditEntry> entries = auditService.findByTenant(tenantId);
        return Map.of(
                "chainValid", auditService.verifyChainIntegrity(),
                "entries", entries
        );
    }

    private Set<String> parseRoles(String header) {
        if (header == null || header.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(header.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }
}
```

> **Security Note:** Demo headers (`X-Tenant-Id`, `X-Actor-Id`, `X-Actor-Roles`) keep this lesson runnable without setting up OAuth2/JWT locally. In production, ALWAYS extract tenant, actor, and roles from a verified JWT inside Spring Security (`SecurityContextHolder`), never from client-supplied headers!

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=RefundWorkflowServiceTest,PaymentStatusAssistantServiceTest,FintechWorkflowControllerTest
mvn spring-boot:run
```

In a second Command Prompt window:

```bat
curl.exe -s "http://localhost:8080/api/v1/fintech/payments/PAY-1001/status?question=How+much+can+I+refund" ^
  -H "X-Tenant-Id: tenant-acme" ^
  -H "X-Actor-Id: agent-support"

curl.exe -s -X POST "http://localhost:8080/api/v1/fintech/refunds" ^
  -H "Content-Type: application/json" ^
  -H "X-Tenant-Id: tenant-acme" ^
  -H "X-Actor-Id: agent-support" ^
  -d "{\"paymentId\":\"PAY-1001\",\"amount\":1500.00,\"currency\":\"INR\",\"reason\":\"Damaged wholesale rice sacks\",\"idempotencyKey\":\"idem-pay1001-001\"}"

curl.exe -s -X POST "http://localhost:8080/api/v1/fintech/refunds/RFD-REPLACE/approve" ^
  -H "Content-Type: application/json" ^
  -H "X-Tenant-Id: tenant-acme" ^
  -H "X-Actor-Id: finance-lead-priya" ^
  -H "X-Actor-Roles: FINANCE_APPROVER" ^
  -d "{\"note\":\"Verified damage photos and GRN report\"}"
```

### PowerShell

```powershell
curl.exe -s "http://localhost:8080/api/v1/fintech/payments/PAY-1001/status?question=How+much+can+I+refund" `
  -H "X-Tenant-Id: tenant-acme" `
  -H "X-Actor-Id: agent-support"

$body = '{"paymentId":"PAY-1001","amount":1500.00,"currency":"INR","reason":"Damaged wholesale rice sacks","idempotencyKey":"idem-pay1001-001"}'
curl.exe -s -X POST "http://localhost:8080/api/v1/fintech/refunds" `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -H "X-Actor-Id: agent-support" `
  -d $body
```

---

## 7. Expected Output

### Payment Status Response (`200 OK`)

```json
{
  "paymentId": "PAY-1001",
  "tenantId": "tenant-acme",
  "status": "SETTLED",
  "amount": 4500.00,
  "refundedAmount": 0.00,
  "remainingRefundable": 4500.00,
  "currency": "INR",
  "accountAvailableBalance": 125000.00,
  "narration": "Payment PAY-1001 is SETTLED. Original amount: 4500.00 INR. Refunded: 0.00 INR. Remaining refundable: 4500.00 INR. Account available balance: 125000.00 INR.",
  "authoritativeSource": "AUTHORITATIVE_LEDGER_DB",
  "modelUsedForCalculations": false,
  "fallbackUsed": false,
  "asOf": "2026-12-26T07:10:00Z"
}
```

### Refund Submission (`202 Accepted`, then `200 OK` on replay)

```json
{
  "refundRequest": {
    "refundId": "RFD-3A91F2C4",
    "tenantId": "tenant-acme",
    "paymentId": "PAY-1001",
    "amount": 1500.00,
    "currency": "INR",
    "reason": "Damaged wholesale rice sacks",
    "requestedBy": "agent-support",
    "approvedBy": null,
    "idempotencyKey": "idem-pay1001-001",
    "status": "PENDING_APPROVAL",
    "approvalRequired": true,
    "decisionNote": "Awaiting FINANCE_APPROVER sign-off",
    "createdAt": "2026-12-26T07:10:15Z",
    "updatedAt": "2026-12-26T07:10:15Z"
  },
  "replayed": false
}
```

### Self-Approval Attempt (`403 Forbidden`)

```json
{
  "type": "about:blank",
  "title": "SEPARATION_OF_DUTIES_VIOLATION",
  "status": 403,
  "detail": "Requester cannot approve or reject their own refund request",
  "errorCode": "SEPARATION_OF_DUTIES_VIOLATION"
}
```

---

## 8. Tests

### 8.1 `RefundWorkflowServiceTest.java`

```java
package com.example.agentic.fintech;

import com.example.agentic.fintech.application.AuthoritativeLedgerService;
import com.example.agentic.fintech.application.FintechWorkflowException;
import com.example.agentic.fintech.application.ImmutableAuditService;
import com.example.agentic.fintech.application.RefundControlPolicy;
import com.example.agentic.fintech.application.RefundWorkflowService;
import com.example.agentic.fintech.domain.AuditEntry;
import com.example.agentic.fintech.domain.ExternalSettlementLine;
import com.example.agentic.fintech.domain.PaymentStatus;
import com.example.agentic.fintech.domain.ReconciliationResult;
import com.example.agentic.fintech.domain.RefundRequest;
import com.example.agentic.fintech.domain.RefundStatus;
import com.example.agentic.fintech.domain.RefundSubmissionCommand;
import com.example.agentic.fintech.domain.RefundSubmissionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefundWorkflowServiceTest {

    private AuthoritativeLedgerService ledgerService;
    private ImmutableAuditService auditService;
    private RefundWorkflowService workflowService;

    @BeforeEach
    void setUp() {
        ledgerService = new AuthoritativeLedgerService();
        auditService = new ImmutableAuditService();
        RefundControlPolicy policy = new RefundControlPolicy(
                new BigDecimal("0.00"),
                new BigDecimal("50000.00")
        );
        workflowService = new RefundWorkflowService(ledgerService, policy, auditService);
    }

    @Test
    void fullRefundWorkflowUpdatesLedgerIdempotentlyAndMaintainsAuditChain() {
        RefundSubmissionCommand cmd = new RefundSubmissionCommand(
                "PAY-1001", new BigDecimal("1500.00"), "INR", "Short delivery claim", "idem-100");

        RefundSubmissionResult first = workflowService.submitRefund("tenant-acme", "alice", cmd);
        RefundSubmissionResult replay = workflowService.submitRefund("tenant-acme", "alice", cmd);

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.refundRequest().refundId()).isEqualTo(first.refundRequest().refundId());

        RefundRequest executed = workflowService.approveAndExecuteRefund(
                "tenant-acme",
                first.refundRequest().refundId(),
                "priya-manager",
                Set.of("FINANCE_APPROVER"),
                "Approved after POD review"
        );

        assertThat(executed.status()).isEqualTo(RefundStatus.EXECUTED);
        assertThat(ledgerService.getPayment("tenant-acme", "PAY-1001").refundedAmount())
                .isEqualByComparingTo("1500.00");
        assertThat(ledgerService.getPayment("tenant-acme", "PAY-1001").status())
                .isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(ledgerService.getAccount("tenant-acme", "ACC-T1-MAIN").availableBalance())
                .isEqualByComparingTo("123500.00");
        assertThat(auditService.verifyChainIntegrity()).isTrue();
    }

    @Test
    void blocksSelfApprovalAndIneligiblePaymentAndOverRefund() {
        RefundSubmissionCommand cmd = new RefundSubmissionCommand(
                "PAY-1001", new BigDecimal("500.00"), "INR", "Minor packaging damage", "idem-sod-1");
        RefundSubmissionResult submitted = workflowService.submitRefund("tenant-acme", "bob", cmd);

        assertThatThrownBy(() -> workflowService.approveAndExecuteRefund(
                "tenant-acme", submitted.refundRequest().refundId(), "bob", Set.of("FINANCE_APPROVER"), "self ok"))
                .isInstanceOf(FintechWorkflowException.class)
                .hasMessageContaining("Requester cannot approve");

        RefundSubmissionCommand failedPayment = new RefundSubmissionCommand(
                "PAY-1003", new BigDecimal("200.00"), "INR", "Invalid attempt", "idem-fail-1");
        assertThatThrownBy(() -> workflowService.submitRefund("tenant-acme", "bob", failedPayment))
                .isInstanceOf(FintechWorkflowException.class)
                .hasMessageContaining("FAILED");

        RefundSubmissionCommand overRefund = new RefundSubmissionCommand(
                "PAY-1002", new BigDecimal("17000.00"), "INR", "Too large refund", "idem-over-1");
        assertThatThrownBy(() -> workflowService.submitRefund("tenant-acme", "bob", overRefund))
                .isInstanceOf(FintechWorkflowException.class)
                .hasMessageContaining("remaining refundable amount");
    }

    @Test
    void detectsIdempotencyPayloadConflictAndAuditTampering() {
        RefundSubmissionCommand original = new RefundSubmissionCommand(
                "PAY-1001", new BigDecimal("500.00"), "INR", "Damage", "idem-dup-1");
        RefundSubmissionCommand mutated = new RefundSubmissionCommand(
                "PAY-1001", new BigDecimal("900.00"), "INR", "Damage", "idem-dup-1");

        workflowService.submitRefund("tenant-acme", "alice", original);
        assertThatThrownBy(() -> workflowService.submitRefund("tenant-acme", "alice", mutated))
                .isInstanceOf(FintechWorkflowException.class)
                .hasMessageContaining("different refund payload");

        AuditEntry firstEntry = auditService.findByTenant("tenant-acme").get(0);
        AuditEntry tampered = new AuditEntry(
                firstEntry.sequence(), firstEntry.auditId(), firstEntry.prevHash(), firstEntry.entryHash(),
                firstEntry.tenantId(), firstEntry.actor(), firstEntry.action(), firstEntry.resourceId(),
                "amount=5.00", firstEntry.occurredAt());
        auditService.replaceEntryForTamperTest(0, tampered);

        assertThat(auditService.verifyChainIntegrity()).isFalse();
    }

    @Test
    void reconcilesLedgerAgainstExternalSettlementLines() {
        List<ExternalSettlementLine> lines = List.of(
                new ExternalSettlementLine("PAY-1001", new BigDecimal("4500.00"), "INR", PaymentStatus.SETTLED, Instant.now()),
                new ExternalSettlementLine("PAY-1002", new BigDecimal("17999.00"), "INR", PaymentStatus.PARTIALLY_REFUNDED, Instant.now()),
                new ExternalSettlementLine("PAY-9999", new BigDecimal("300.00"), "INR", PaymentStatus.SETTLED, Instant.now())
        );

        ReconciliationResult result = ledgerService.reconcile("tenant-acme", lines);

        assertThat(result.matchedCount()).isEqualTo(1);
        assertThat(result.discrepancies())
                .extracting("type")
                .containsExactlyInAnyOrder("AMOUNT_MISMATCH", "MISSING_IN_GATEWAY", "MISSING_IN_LEDGER");
    }
}
```

### 8.2 `PaymentStatusAssistantServiceTest.java`

```java
package com.example.agentic.fintech;

import com.example.agentic.fintech.application.AuthoritativeLedgerService;
import com.example.agentic.fintech.application.ImmutableAuditService;
import com.example.agentic.fintech.application.LlmNarrationPort;
import com.example.agentic.fintech.application.PaymentStatusAssistantService;
import com.example.agentic.fintech.domain.PaymentStatusAnswer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentStatusAssistantServiceTest {

    @Mock
    private LlmNarrationPort narrationPort;

    @Test
    void fallsBackToDeterministicSummaryWhenModelHallucinatesWrongAmount() {
        AuthoritativeLedgerService ledger = new AuthoritativeLedgerService();
        ImmutableAuditService audit = new ImmutableAuditService();
        PaymentStatusAssistantService service = new PaymentStatusAssistantService(ledger, narrationPort, audit);

        when(narrationPort.narratePaymentStatus(anyString(), anyString()))
                .thenReturn("Payment PAY-1001 is SETTLED for 9999.00 INR.");

        PaymentStatusAnswer answer = service.explainPaymentStatus(
                "tenant-acme", "agent-1", "PAY-1001", "What is my payment amount?");

        assertThat(answer.fallbackUsed()).isTrue();
        assertThat(answer.modelUsedForCalculations()).isFalse();
        assertThat(answer.amount()).isEqualByComparingTo("4500.00");
        assertThat(answer.narration()).contains("4500.00 INR");
        assertThat(answer.narration()).doesNotContain("9999.00");
    }
}
```

### 8.3 `FintechWorkflowControllerTest.java`

```java
package com.example.agentic.fintech;

import com.example.agentic.fintech.api.FintechWorkflowController;
import com.example.agentic.fintech.application.AuthoritativeLedgerService;
import com.example.agentic.fintech.application.FintechExceptionHandler;
import com.example.agentic.fintech.application.FintechWorkflowException;
import com.example.agentic.fintech.application.ImmutableAuditService;
import com.example.agentic.fintech.application.PaymentStatusAssistantService;
import com.example.agentic.fintech.application.RefundWorkflowService;
import com.example.agentic.fintech.domain.RefundRequest;
import com.example.agentic.fintech.domain.RefundStatus;
import com.example.agentic.fintech.domain.RefundSubmissionResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FintechWorkflowController.class)
@Import(FintechExceptionHandler.class)
class FintechWorkflowControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentStatusAssistantService statusAssistantService;

    @MockitoBean
    private RefundWorkflowService refundWorkflowService;

    @MockitoBean
    private AuthoritativeLedgerService ledgerService;

    @MockitoBean
    private ImmutableAuditService auditService;

    @Test
    void returnsAcceptedOnNewRefundAndBadRequestOnNegativeAmount() throws Exception {
        RefundRequest req = new RefundRequest(
                "RFD-1111", "tenant-acme", "PAY-1001", new BigDecimal("100.00"), "INR",
                "Damaged item", "alice", null, "idem-1",
                RefundStatus.PENDING_APPROVAL, true, "Awaiting sign-off",
                Instant.now(), Instant.now());
        when(refundWorkflowService.submitRefund(eq("tenant-acme"), eq("alice"), any()))
                .thenReturn(new RefundSubmissionResult(req, false));

        mockMvc.perform(post("/api/v1/fintech/refunds")
                        .header("X-Tenant-Id", "tenant-acme")
                        .header("X-Actor-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"PAY-1001\",\"amount\":100.00,\"currency\":\"INR\",\"reason\":\"Damaged item\",\"idempotencyKey\":\"idem-1\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.refundRequest.status").value("PENDING_APPROVAL"));

        mockMvc.perform(post("/api/v1/fintech/refunds")
                        .header("X-Tenant-Id", "tenant-acme")
                        .header("X-Actor-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"PAY-1001\",\"amount\":-10.00,\"currency\":\"INR\",\"reason\":\"Bad\",\"idempotencyKey\":\"idem-2\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void returnsForbiddenOnSeparationOfDutiesViolation() throws Exception {
        when(refundWorkflowService.approveAndExecuteRefund(
                eq("tenant-acme"), eq("RFD-1111"), eq("alice"), eq(Set.of("FINANCE_APPROVER")), eq("ok self")))
                .thenThrow(new FintechWorkflowException(HttpStatus.FORBIDDEN,
                        "SEPARATION_OF_DUTIES_VIOLATION",
                        "Requester cannot approve or reject their own refund request"));

        mockMvc.perform(post("/api/v1/fintech/refunds/RFD-1111/approve")
                        .header("X-Tenant-Id", "tenant-acme")
                        .header("X-Actor-Id", "alice")
                        .header("X-Actor-Roles", "FINANCE_APPROVER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"ok self\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("SEPARATION_OF_DUTIES_VIOLATION"));
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Cause | Fix |
| :--- | :--- | :--- |
| `0.01` rounding drift (`100.00000000000001`) | Using `double` or `new BigDecimal(double)` | Store and compute with `BigDecimal` from `String` literals and `setScale(2, RoundingMode.HALF_UP)`. Compare with `compareTo()`, never `equals()`. |
| Double refund on client timeout retry | Generating a fresh random idempotency key inside the retry loop | Generate the `idempotencyKey` *once* per user intent on the caller side and reuse it across retries; enforce `UNIQUE(tenant_id, idempotency_key)` in DB. |
| `SEPARATION_OF_DUTIES_VIOLATION` with different casing (`Alice` vs `alice`) | Case-sensitive string equality check | Normalize actor IDs (`equalsIgnoreCase` + `trim()`), or even better compare immutable internal user UUIDs from JWT `sub`. |
| LLM drops currency decimals (`4500` instead of `4500.00`) or hallucinates numbers | Letting the model restate figures without validation | Validate numeric tokens in `PaymentStatusAssistantService` and fall back deterministically to the authoritative ledger summary whenever validation fails. |

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Ledger storage** | `ConcurrentHashMap` seeded in memory | Double-entry PostgreSQL ledger (`debit`/`credit` immutable journal rows, `NUMERIC(19,2)`, `SERIALIZABLE` or `SELECT ... FOR UPDATE`) |
| **Idempotency** | In-memory `Map` + `synchronized` | PostgreSQL `UNIQUE(tenant_id, idempotency_key)` + payload SHA-256 hash column + transactional outbox |
| **Audit log** | In-memory `ArrayList` | Append-only DB table (`REVOKE UPDATE, DELETE`) + periodic head-hash export to WORM object storage |
| **Authentication** | Header-based demo IDs | Spring Security OAuth2 Resource Server (JWT `sub`, `tenant_id`, `roles`), MFA step-up for high-value approvals |
| **Reconciliation** | Manual `POST /reconciliation` | Scheduled batch job ingesting gateway SFTP/webhook settlement files + PagerDuty alert on any discrepancy > 0 |

### 12 Engineering Rules Applied
- **Rule 1:** Authoritative `BigDecimal` ledger owns balances and refund eligibility; LLM never calculates money.
- **Rule 2 & 3:** Bean validation + role check + separation of duties enforced strictly in backend Java code.
- **Rule 4 & 5:** Idempotency key prevents duplicate refunds; human `FINANCE_APPROVER` gate required before execution.
- **Rule 8 & 9:** No card/bank secrets enter prompts; deterministic narration fallback when the LLM fails or alters a number.

---

## 11. Real-World Example

A **B2B wholesale payments platform** processes distributor UPI/NEFT settlements and customer return credits. A support rep asks the AI assistant: *"Customer claims PAY-1002 was double-charged — how much can we refund?"* The assistant queries the PostgreSQL double-entry ledger, reports `16000.00 INR` remaining refundable (never guessing!), and drafts a `PENDING_APPROVAL` refund tied to `idem-grn-4491`. The regional finance manager — a different user with `FINANCE_APPROVER` — inspects the Goods Received Note and approves. Midnight reconciliation compares every ledger row with the bank settlement file and opens a Jira ticket automatically on any `AMOUNT_MISMATCH` or `MISSING_IN_LEDGER`.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine (60–90 min)
1. **10 min — Concept:** Trace why LLM narration + authoritative ledger is safer than LLM math.
2. **10 min — Architecture:** Walk through `PENDING_APPROVAL -> EXECUTED` and the SHA-256 audit chain.
3. **35 min — Coding:** Implement the `com.example.agentic.fintech` package and wire endpoints.
4. **15 min — Testing:** Run all three test classes and test replay + tamper + self-approval paths with `curl.exe`.
5. **10 min — Notes:** Write down how you would convert the single `refundedAmount` field into double-entry journal rows.

### Assignment
Add a **tiered approval policy**: refunds `<= 1000.00 INR` require `TEAM_LEAD` approval, refunds `1000.01–25000.00 INR` require `FINANCE_APPROVER`, and refunds `> 25000.00 INR` require **two distinct approvers** before transitioning to `EXECUTED`.

### Definition of Done
- [ ] Code compiles cleanly on Java 17 + Spring Boot `3.5.16` and starts without errors.
- [ ] Zero floating-point (`double`/`float`) types used for any monetary amount.
- [ ] Unit tests prove idempotency replay, payload mismatch rejection, separation of duties, over-refund blocking, audit tamper detection, and reconciliation discrepancies.
- [ ] `@WebMvcTest` passes using `@MockitoBean` for success (`202`), validation failure (`400`), and SoD failure (`403`).
- [ ] One lesson learned and one open question committed to Git.

---

## 13. Interview Questions

1. **Why should an LLM never calculate account balances or refund totals even if you give it exact numbers in the prompt?**  
   LLMs are probabilistic next-token predictors, not arithmetic engines; subtle digit flips, dropped decimals, or unit confusion can occur. All financial reads and mutations must execute deterministically in an authoritative `BigDecimal` database ledger, with the LLM strictly explaining verified results.

2. **How do you make a refund endpoint safe against network retries and double clicks?**  
   Require a client-generated `idempotencyKey` scoped per tenant with a database `UNIQUE(tenant_id, idempotency_key)` constraint. Store a hash of the request payload so identical retries return the original record, while reusing the same key with a different amount fails with `409 Conflict`.

3. **What is separation of duties in agentic fintech workflows, and where must it be enforced?**  
   The requester (human or agent) cannot approve or execute the same high-impact action. It must be enforced in the backend domain/service layer using authenticated identities from the security context — never by prompt instructions or fields supplied in LLM JSON.

4. **How does hash-chaining improve an audit log, and what is its remaining limitation?**  
   Each row hashes the previous row's hash plus its own payload, making edits or deletions of historical rows immediately detectable. A limitation is that a compromised DB admin could rewrite the entire chain from row 1 unless the head hash is periodically anchored to external WORM storage.

5. **Why does reconciliation remain mandatory even when your API is idempotent and transactional?**  
   External payment gateways, banks, and webhooks operate outside your database transaction boundary. Crashes between remote settlement and local commit, chargebacks, or partial captures cause silent drift that only scheduled reconciliation catches.
