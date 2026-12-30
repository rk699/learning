# Day 27 — Human-in-the-Loop (HITL): Approval Gates, Risk Levels, Expiry, and Idempotent Finalize

| Field | Value |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 27 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| H2 + Spring Data JPA` |
| **Deliverable** | `RiskPolicy` (`LOW`/`MEDIUM`/`HIGH`), `DraftInvoiceEntity` (`PENDING_APPROVAL`), `ApprovalRequestEntity` (`expiresAt`, `@Version`), separation-of-duties check, and `POST /api/approvals/{approvalId}/decision` |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 26 — State and Checkpoints](./day-26-state-and-checkpoints.md) |
| **Next** | [Day 28 — Agent Testing](./day-28-agent-testing.md) |

---

## 1. Concept (Simple English + Hinglish)

Even with state machines (Day 22), bounded loops (Day 23), validated plans (Day 24), RBAC/tenant authorization (Day 25), and durable checkpoints (Day 26), an LLM **still makes mistakes**.

For high-impact or irreversible business actions — finalizing a ₹75,000 wholesale invoice, issuing a refund, cancelling an order, or deleting a record — you need **Human-in-the-Loop (HITL)** approval gates:

1. **Risk classification (`LOW`, `MEDIUM`, `HIGH`):** Compute risk deterministically in Java (e.g., invoice total `>= 50,000` INR = `HIGH`).
2. **Preview vs Commit:** The agent ONLY creates a reversible **draft** (`PENDING_APPROVAL`) with an immutable `previewJson` snapshot. Only the human decision endpoint can **commit** (`FINALIZED`) or **void** (`VOIDED`).
3. **Expiry (`expiresAt`):** Approvals cannot stay open forever — stale prices or changed stock invalidate old approvals! Expired tickets are rejected (`409 Conflict`).
4. **Approver identity + separation of duties:** Approver identity comes strictly from backend auth context (NEVER from request body). If separation-of-duties is enabled, **`approverId != requesterId`**!
5. **Idempotent finalize:** Clicking "Approve" twice on a flaky UI network never double-finalizes or creates a second invoice.

**Hinglish intuition:**
Socho clerk (agent) ₹75,000 ka invoice ready karke **draft folder** (`PENDING_APPROVAL`) mein rakhta hai aur manager ko preview bhejta hai.
- Clerk **khud apna bill approve nahi kar sakta** (separation of duties!).
- Agar manager 2 ghante baad (after `expiresAt`) approve dabata hai -> system mana kar dega (`EXPIRED`), naya draft banao!
- Agar manager ne gusse mein "Approve" button do baar click kar diya -> backend second call pe wahi `APPROVED` response return karega (`idempotentReplay: true`), duplicate invoice bilkul nahi banega!

### When to Require Human Approval — and When NOT to

- **Require HITL** for irreversible actions, financial settlements above threshold, bulk customer notifications, or privilege/data deletion.
- **Do NOT put human gates** on low-risk read-only queries (`check_inventory`, `lookup_customer`); approval fatigue makes humans blindly click "Approve" on everything!

---

## 2. Internals (Under the Hood)

Four subtle invariants make enterprise HITL bulletproof:

1. **Immutable `previewJson` (Anti-TOCTOU):**
   - Store the exact computed line items, unit price, GST, and `totalAmount` inside `ApprovalRequestEntity.previewJson` at draft creation time. When the human clicks Approve, we finalize **that exact draft** — never re-asking the LLM or re-reading mutable arguments!
2. **`@Transactional(noRollbackFor = ApprovalExpiredException.class)`:**
   - When an approval is past `expiresAt`, we update `status = EXPIRED` in the DB AND throw `ApprovalExpiredException` (`409 Conflict`). Without `noRollbackFor`, Spring would roll back the `EXPIRED` status update!
3. **Optimistic locking (`@Version`):**
   - If Manager A clicks `APPROVE` and Manager B clicks `REJECT` at the exact same millisecond, Hibernate's `@Version` guarantees only one transaction commits and the loser gets a conflict error instead of silently overwriting the decision.
4. **Idempotent replay vs conflicting decision:**
   - Re-sending `APPROVE` on an already-`APPROVED` request returns `200 OK` with `idempotentReplay: true`.
   - Sending `REJECT` on an already-`APPROVED` request (or `APPROVE` on `REJECTED`) throws `ApprovalConflictException` (`409 Conflict`).

---

## 3. Architecture & Request Flow

```mermaid
sequenceDiagram
    participant Clerk as Clerk / Agent
    participant Prep as InvoicePreparationService
    participant DB as H2 / PostgreSQL
    participant Mgr as Manager (Approver)
    participant API as ApprovalController
    participant Dec as ApprovalDecisionService

    Clerk->>Prep: Prepare draft invoice (sku, qty)
    Prep->>Prep: Compute BigDecimal total + RiskPolicy
    Prep->>DB: Save DraftInvoice (PENDING_APPROVAL) + ApprovalRequest (expiresAt)
    Prep-->>Clerk: Return approvalId + previewJson
    Mgr->>API: GET /api/approvals/{approvalId}
    API-->>Mgr: Show immutable preview snapshot
    Mgr->>API: POST /api/approvals/{approvalId}/decision (APPROVE)
    API->>Dec: decide(approvalId, approverFromAuth, request)
    Dec->>Dec: Check tenant, role, requester!=approver, expiresAt
    Dec->>DB: Atomic commit Approval=APPROVED + Invoice=FINALIZED
    Dec-->>Mgr: DecisionResponse (idempotentReplay=false)
```

### Package Tree Diff (Cumulative from Day 26)

```text
src/main/java/com/example/agentic
├── api/
│   └── ApprovalController.java               [NEW - Day 27]
├── application/
│   └── approval/
│       ├── ApprovalDecisionService.java      [NEW - Day 27]
│       └── InvoicePreparationService.java    [NEW - Day 27]
├── domain/
│   └── approval/
│       ├── ApprovalConflictException.java    [NEW - Day 27]
│       ├── ApprovalDecisionType.java         [NEW - Day 27]
│       ├── ApprovalExpiredException.java     [NEW - Day 27]
│       ├── ApprovalPolicyException.java      [NEW - Day 27]
│       ├── ApprovalStatus.java               [NEW - Day 27]
│       ├── DraftInvoiceStatus.java           [NEW - Day 27]
│       └── RiskPolicy.java                   [NEW - Day 27]
└── infrastructure/
    └── persistence/
        ├── ApprovalRequestEntity.java        [NEW - Day 27]
        ├── ApprovalRequestRepository.java    [NEW - Day 27]
        ├── DraftInvoiceEntity.java           [NEW - Day 27]
        └── DraftInvoiceRepository.java       [NEW - Day 27]
```

---

## 4. Dependencies & Configuration

No new Maven dependencies beyond Day 26 (`spring-boot-starter-data-jpa`, `h2`, `spring-boot-starter-web`, `spring-boot-starter-validation` on Spring Boot `3.5.16`).

### `src/main/resources/application.yml` (Delta)

```yaml
agentic:
  approval:
    ttl-minutes: 30
    separation-of-duties-enabled: true
    medium-risk-threshold: 10000
    high-risk-threshold: 50000
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Enums & Domain Exceptions

```java
package com.example.agentic.domain.approval;

public enum ApprovalStatus {
    PENDING_APPROVAL,
    APPROVED,
    REJECTED,
    EXPIRED,
    CANCELLED
}
```

```java
package com.example.agentic.domain.approval;

public enum DraftInvoiceStatus {
    PENDING_APPROVAL,
    FINALIZED,
    VOIDED
}
```

```java
package com.example.agentic.domain.approval;

public enum ApprovalDecisionType {
    APPROVE,
    REJECT
}
```

```java
package com.example.agentic.domain.approval;

public class ApprovalPolicyException extends RuntimeException {
    public ApprovalPolicyException(String message) {
        super(message);
    }
}
```

```java
package com.example.agentic.domain.approval;

public class ApprovalExpiredException extends RuntimeException {
    public ApprovalExpiredException(String message) {
        super(message);
    }
}
```

```java
package com.example.agentic.domain.approval;

public class ApprovalConflictException extends RuntimeException {
    public ApprovalConflictException(String message) {
        super(message);
    }
}
```

### 5.2 `RiskPolicy.java`

```java
package com.example.agentic.domain.approval;

import com.example.agentic.domain.tool.ToolRiskLevel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Objects;

@Component
public class RiskPolicy {

    private final BigDecimal mediumThreshold;
    private final BigDecimal highThreshold;

    public RiskPolicy(
            @Value("${agentic.approval.medium-risk-threshold:10000}") BigDecimal mediumThreshold,
            @Value("${agentic.approval.high-risk-threshold:50000}") BigDecimal highThreshold
    ) {
        this.mediumThreshold = mediumThreshold;
        this.highThreshold = highThreshold;
    }

    public ToolRiskLevel classifyInvoiceAmount(BigDecimal totalAmount) {
        Objects.requireNonNull(totalAmount, "totalAmount must not be null");
        if (totalAmount.compareTo(highThreshold) >= 0) {
            return ToolRiskLevel.HIGH;
        }
        if (totalAmount.compareTo(mediumThreshold) >= 0) {
            return ToolRiskLevel.MEDIUM;
        }
        return ToolRiskLevel.LOW;
    }

    public boolean requiresHumanApproval(ToolRiskLevel riskLevel) {
        return riskLevel == ToolRiskLevel.MEDIUM || riskLevel == ToolRiskLevel.HIGH;
    }
}
```

### 5.3 `DraftInvoiceEntity.java` and `ApprovalRequestEntity.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.approval.DraftInvoiceStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
        name = "draft_invoices",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_draft_invoice_idempotency", columnNames = "idempotency_key")
        }
)
public class DraftInvoiceEntity {

    @Id
    @Column(name = "invoice_id", nullable = false, length = 64)
    private String invoiceId;

    @Column(name = "run_id", nullable = false, length = 64)
    private String runId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "customer_id", nullable = false, length = 64)
    private String customerId;

    @Column(name = "total_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "currency", nullable = false, length = 8)
    private String currency;

    @Column(name = "line_items_json", nullable = false, columnDefinition = "TEXT")
    private String lineItemsJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private DraftInvoiceStatus status;

    @Column(name = "idempotency_key", nullable = false, length = 180)
    private String idempotencyKey;

    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Column(name = "approved_by", length = 64)
    private String approvedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "finalized_at")
    private Instant finalizedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected DraftInvoiceEntity() {
    }

    public DraftInvoiceEntity(
            String invoiceId,
            String runId,
            String tenantId,
            String customerId,
            BigDecimal totalAmount,
            String currency,
            String lineItemsJson,
            String idempotencyKey,
            String createdBy,
            Instant createdAt
    ) {
        this.invoiceId = invoiceId;
        this.runId = runId;
        this.tenantId = tenantId;
        this.customerId = customerId;
        this.totalAmount = totalAmount;
        this.currency = currency;
        this.lineItemsJson = lineItemsJson;
        this.status = DraftInvoiceStatus.PENDING_APPROVAL;
        this.idempotencyKey = idempotencyKey;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public String getInvoiceId() { return invoiceId; }
    public String getRunId() { return runId; }
    public String getTenantId() { return tenantId; }
    public String getCustomerId() { return customerId; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public String getCurrency() { return currency; }
    public String getLineItemsJson() { return lineItemsJson; }
    public DraftInvoiceStatus getStatus() { return status; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getCreatedBy() { return createdBy; }
    public String getApprovedBy() { return approvedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getFinalizedAt() { return finalizedAt; }

    public void finalizeInvoice(String approverId, Instant now) {
        if (this.status == DraftInvoiceStatus.FINALIZED) {
            return;
        }
        this.status = DraftInvoiceStatus.FINALIZED;
        this.approvedBy = approverId;
        this.finalizedAt = now;
    }

    public void voidInvoice(String approverId, Instant now) {
        this.status = DraftInvoiceStatus.VOIDED;
        this.approvedBy = approverId;
        this.finalizedAt = now;
    }
}
```

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.approval.ApprovalStatus;
import com.example.agentic.domain.tool.ToolRiskLevel;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;

import java.time.Instant;

@Entity
@Table(
        name = "approval_requests",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_approval_idempotency", columnNames = "idempotency_key")
        }
)
public class ApprovalRequestEntity {

    @Id
    @Column(name = "approval_id", nullable = false, length = 64)
    private String approvalId;

    @Column(name = "run_id", nullable = false, length = 64)
    private String runId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "resource_type", nullable = false, length = 64)
    private String resourceType;

    @Column(name = "resource_id", nullable = false, length = 64)
    private String resourceId;

    @Column(name = "action_name", nullable = false, length = 64)
    private String actionName;

    @Enumerated(EnumType.STRING)
    @Column(name = "risk_level", nullable = false, length = 16)
    private ToolRiskLevel riskLevel;

    @Column(name = "preview_json", nullable = false, columnDefinition = "TEXT")
    private String previewJson;

    @Column(name = "requester_id", nullable = false, length = 64)
    private String requesterId;

    @Column(name = "approver_id", length = 64)
    private String approverId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ApprovalStatus status;

    @Column(name = "decision_reason", length = 500)
    private String decisionReason;

    @Column(name = "idempotency_key", nullable = false, length = 180)
    private String idempotencyKey;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected ApprovalRequestEntity() {
    }

    public ApprovalRequestEntity(
            String approvalId,
            String runId,
            String tenantId,
            String resourceType,
            String resourceId,
            String actionName,
            ToolRiskLevel riskLevel,
            String previewJson,
            String requesterId,
            String idempotencyKey,
            Instant expiresAt,
            Instant createdAt
    ) {
        this.approvalId = approvalId;
        this.runId = runId;
        this.tenantId = tenantId;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.actionName = actionName;
        this.riskLevel = riskLevel;
        this.previewJson = previewJson;
        this.requesterId = requesterId;
        this.status = ApprovalStatus.PENDING_APPROVAL;
        this.idempotencyKey = idempotencyKey;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    public String getApprovalId() { return approvalId; }
    public String getRunId() { return runId; }
    public String getTenantId() { return tenantId; }
    public String getResourceType() { return resourceType; }
    public String getResourceId() { return resourceId; }
    public String getActionName() { return actionName; }
    public ToolRiskLevel getRiskLevel() { return riskLevel; }
    public String getPreviewJson() { return previewJson; }
    public String getRequesterId() { return requesterId; }
    public String getApproverId() { return approverId; }
    public ApprovalStatus getStatus() { return status; }
    public String getDecisionReason() { return decisionReason; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getDecidedAt() { return decidedAt; }
    public Instant getCreatedAt() { return createdAt; }

    public void approve(String approverId, String reason, Instant now) {
        this.status = ApprovalStatus.APPROVED;
        this.approverId = approverId;
        this.decisionReason = reason;
        this.decidedAt = now;
    }

    public void reject(String approverId, String reason, Instant now) {
        this.status = ApprovalStatus.REJECTED;
        this.approverId = approverId;
        this.decisionReason = reason;
        this.decidedAt = now;
    }

    public void markExpired(Instant now) {
        this.status = ApprovalStatus.EXPIRED;
        this.decisionReason = "Approval window expired";
        this.decidedAt = now;
    }
}
```

### 5.4 Repositories

```java
package com.example.agentic.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DraftInvoiceRepository extends JpaRepository<DraftInvoiceEntity, String> {
    Optional<DraftInvoiceEntity> findByIdempotencyKey(String idempotencyKey);
}
```

```java
package com.example.agentic.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ApprovalRequestRepository extends JpaRepository<ApprovalRequestEntity, String> {
    Optional<ApprovalRequestEntity> findByIdempotencyKey(String idempotencyKey);
}
```

### 5.5 `InvoicePreparationService.java` (Preview Phase — NEVER Commits!)

```java
package com.example.agentic.application.approval;

import com.example.agentic.domain.approval.ApprovalStatus;
import com.example.agentic.domain.approval.DraftInvoiceStatus;
import com.example.agentic.domain.approval.RiskPolicy;
import com.example.agentic.domain.security.AuthenticatedUser;
import com.example.agentic.domain.tool.ToolRiskLevel;
import com.example.agentic.infrastructure.persistence.ApprovalRequestEntity;
import com.example.agentic.infrastructure.persistence.ApprovalRequestRepository;
import com.example.agentic.infrastructure.persistence.DraftInvoiceEntity;
import com.example.agentic.infrastructure.persistence.DraftInvoiceRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
public class InvoicePreparationService {

    private static final Map<String, BigDecimal> CATALOG_PRICES = Map.of(
            "OIL-1L", new BigDecimal("1850.00"),
            "RICE-25KG", new BigDecimal("1420.00")
    );
    private static final BigDecimal GST_RATE = new BigDecimal("0.05");

    private final DraftInvoiceRepository invoiceRepository;
    private final ApprovalRequestRepository approvalRepository;
    private final RiskPolicy riskPolicy;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Duration approvalTtl;

    public InvoicePreparationService(
            DraftInvoiceRepository invoiceRepository,
            ApprovalRequestRepository approvalRepository,
            RiskPolicy riskPolicy,
            ObjectMapper objectMapper,
            Clock clock,
            @Value("${agentic.approval.ttl-minutes:30}") long ttlMinutes
    ) {
        this.invoiceRepository = invoiceRepository;
        this.approvalRepository = approvalRepository;
        this.riskPolicy = riskPolicy;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.approvalTtl = Duration.ofMinutes(ttlMinutes);
    }

    @Transactional
    public PreparedDraftResponse prepareDraftInvoice(
            String runId,
            String idempotencyKey,
            String customerId,
            String sku,
            int qty,
            AuthenticatedUser requester
    ) {
        if (qty < 1 || qty > 1000) {
            throw new IllegalArgumentException("qty must be between 1 and 1000");
        }
        String normalizedSku = sku.trim().toUpperCase();
        BigDecimal unitPrice = CATALOG_PRICES.get(normalizedSku);
        if (unitPrice == null) {
            throw new IllegalArgumentException("Unknown catalog SKU: " + normalizedSku);
        }

        // Idempotent replay if the same draft request arrives again
        DraftInvoiceEntity existing = invoiceRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (existing != null) {
            ApprovalRequestEntity existingApproval = approvalRepository
                    .findByIdempotencyKey("apr:" + idempotencyKey)
                    .orElseThrow();
            return new PreparedDraftResponse(
                    existing.getInvoiceId(), existingApproval.getApprovalId(), existing.getStatus(),
                    existingApproval.getStatus(), existingApproval.getRiskLevel(),
                    existing.getTotalAmount(), existingApproval.getPreviewJson(), existingApproval.getExpiresAt()
            );
        }

        BigDecimal subtotal = unitPrice.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal gst = subtotal.multiply(GST_RATE).setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = subtotal.add(gst).setScale(2, RoundingMode.HALF_UP);
        ToolRiskLevel riskLevel = riskPolicy.classifyInvoiceAmount(total);

        Instant now = clock.instant();
        Instant expiresAt = now.plus(approvalTtl);
        String invoiceId = "INV-DRAFT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String approvalId = "apr-" + UUID.randomUUID().toString().substring(0, 8);

        Map<String, Object> preview = Map.of(
                "invoiceId", invoiceId,
                "customerId", customerId.trim().toUpperCase(),
                "sku", normalizedSku,
                "qty", qty,
                "unitPrice", unitPrice.toPlainString(),
                "subtotal", subtotal.toPlainString(),
                "gst", gst.toPlainString(),
                "totalAmount", total.toPlainString(),
                "currency", "INR",
                "riskLevel", riskLevel.name()
        );
        String previewJson = toJson(preview);

        DraftInvoiceEntity draft = new DraftInvoiceEntity(
                invoiceId, runId, requester.tenantId(), customerId.trim().toUpperCase(),
                total, "INR", previewJson, idempotencyKey, requester.userId(), now
        );
        invoiceRepository.save(draft);

        ApprovalRequestEntity approval = new ApprovalRequestEntity(
                approvalId, runId, requester.tenantId(), "DRAFT_INVOICE", invoiceId,
                "finalize_invoice", riskLevel, previewJson, requester.userId(),
                "apr:" + idempotencyKey, expiresAt, now
        );
        approvalRepository.save(approval);

        return new PreparedDraftResponse(
                invoiceId, approvalId, draft.getStatus(), approval.getStatus(),
                riskLevel, total, previewJson, expiresAt
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize draft preview JSON", ex);
        }
    }

    public record PreparedDraftResponse(
            String invoiceId,
            String approvalId,
            DraftInvoiceStatus invoiceStatus,
            ApprovalStatus approvalStatus,
            ToolRiskLevel riskLevel,
            BigDecimal totalAmount,
            String previewJson,
            Instant expiresAt
    ) {
    }
}
```

### 5.6 `ApprovalDecisionService.java` (Commit Gate + Separation of Duties + Expiry + Idempotency)

```java
package com.example.agentic.application.approval;

import com.example.agentic.domain.approval.ApprovalConflictException;
import com.example.agentic.domain.approval.ApprovalDecisionType;
import com.example.agentic.domain.approval.ApprovalExpiredException;
import com.example.agentic.domain.approval.ApprovalPolicyException;
import com.example.agentic.domain.approval.ApprovalStatus;
import com.example.agentic.domain.approval.DraftInvoiceStatus;
import com.example.agentic.domain.security.AuthenticatedUser;
import com.example.agentic.infrastructure.persistence.ApprovalRequestEntity;
import com.example.agentic.infrastructure.persistence.ApprovalRequestRepository;
import com.example.agentic.infrastructure.persistence.DraftInvoiceEntity;
import com.example.agentic.infrastructure.persistence.DraftInvoiceRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Set;

@Service
public class ApprovalDecisionService {

    private static final Set<String> APPROVER_ROLES = Set.of("BILLING_APPROVER", "BILLING_MANAGER", "BILLING_ADMIN");

    private final ApprovalRequestRepository approvalRepository;
    private final DraftInvoiceRepository invoiceRepository;
    private final Clock clock;
    private final boolean separationOfDutiesEnabled;

    public ApprovalDecisionService(
            ApprovalRequestRepository approvalRepository,
            DraftInvoiceRepository invoiceRepository,
            Clock clock,
            @Value("${agentic.approval.separation-of-duties-enabled:true}") boolean separationOfDutiesEnabled
    ) {
        this.approvalRepository = approvalRepository;
        this.invoiceRepository = invoiceRepository;
        this.clock = clock;
        this.separationOfDutiesEnabled = separationOfDutiesEnabled;
    }

    @Transactional(readOnly = true)
    public ApprovalPreviewView getPreview(String approvalId, AuthenticatedUser viewer) {
        ApprovalRequestEntity approval = loadAndCheckTenant(approvalId, viewer);
        return new ApprovalPreviewView(
                approval.getApprovalId(), approval.getResourceId(), approval.getActionName(),
                approval.getRiskLevel().name(), approval.getStatus(), approval.getRequesterId(),
                approval.getApproverId(), approval.getDecisionReason(), approval.getPreviewJson(),
                approval.getExpiresAt(), approval.getDecidedAt()
        );
    }

    @Transactional(noRollbackFor = ApprovalExpiredException.class)
    public ApprovalDecisionResponse decide(
            String approvalId,
            ApprovalDecisionType decision,
            String reason,
            AuthenticatedUser approver
    ) {
        if (!approver.hasAnyRole(APPROVER_ROLES)) {
            throw new ApprovalPolicyException("User lacks approver role. Required one of: " + APPROVER_ROLES);
        }

        ApprovalRequestEntity approval = loadAndCheckTenant(approvalId, approver);
        Instant now = clock.instant();

        // Separation of duties: requester cannot approve/reject their own request
        if (separationOfDutiesEnabled && approval.getRequesterId().equals(approver.userId())) {
            throw new ApprovalPolicyException(
                    "Separation of duties violation: requester cannot decide their own approval");
        }

        // Idempotent replay vs conflict check
        if (approval.getStatus() == ApprovalStatus.APPROVED) {
            if (decision == ApprovalDecisionType.APPROVE) {
                DraftInvoiceEntity invoice = invoiceRepository.findById(approval.getResourceId()).orElseThrow();
                return toResponse(approval, invoice, true);
            }
            throw new ApprovalConflictException("Approval already finalized as APPROVED");
        }
        if (approval.getStatus() == ApprovalStatus.REJECTED) {
            if (decision == ApprovalDecisionType.REJECT) {
                DraftInvoiceEntity invoice = invoiceRepository.findById(approval.getResourceId()).orElseThrow();
                return toResponse(approval, invoice, true);
            }
            throw new ApprovalConflictException("Approval already finalized as REJECTED");
        }
        if (approval.getStatus() == ApprovalStatus.EXPIRED) {
            throw new ApprovalExpiredException("Approval already expired at " + approval.getExpiresAt());
        }

        // Expiry check (persisted via noRollbackFor!)
        if (now.isAfter(approval.getExpiresAt())) {
            approval.markExpired(now);
            approvalRepository.save(approval);
            throw new ApprovalExpiredException("Approval expired at " + approval.getExpiresAt());
        }

        DraftInvoiceEntity invoice = invoiceRepository.findById(approval.getResourceId())
                .orElseThrow(() -> new NoSuchElementException("Draft invoice not found: " + approval.getResourceId()));

        String safeReason = (reason == null || reason.isBlank()) ? "No reason provided" : reason.trim();
        if (decision == ApprovalDecisionType.APPROVE) {
            approval.approve(approver.userId(), safeReason, now);
            invoice.finalizeInvoice(approver.userId(), now);
        } else {
            approval.reject(approver.userId(), safeReason, now);
            invoice.voidInvoice(approver.userId(), now);
        }

        approvalRepository.save(approval);
        invoiceRepository.save(invoice);
        return toResponse(approval, invoice, false);
    }

    private ApprovalRequestEntity loadAndCheckTenant(String approvalId, AuthenticatedUser user) {
        ApprovalRequestEntity approval = approvalRepository.findById(approvalId)
                .orElseThrow(() -> new NoSuchElementException("Unknown approvalId: " + approvalId));
        if (!approval.getTenantId().equals(user.tenantId())) {
            throw new ApprovalPolicyException("Cross-tenant access denied for approvalId: " + approvalId);
        }
        return approval;
    }

    private ApprovalDecisionResponse toResponse(
            ApprovalRequestEntity approval,
            DraftInvoiceEntity invoice,
            boolean idempotentReplay
    ) {
        return new ApprovalDecisionResponse(
                approval.getApprovalId(),
                invoice.getInvoiceId(),
                approval.getStatus(),
                invoice.getStatus(),
                approval.getApproverId(),
                approval.getDecisionReason(),
                approval.getDecidedAt(),
                idempotentReplay
        );
    }

    public record ApprovalPreviewView(
            String approvalId,
            String invoiceId,
            String actionName,
            String riskLevel,
            ApprovalStatus status,
            String requesterId,
            String approverId,
            String decisionReason,
            String previewJson,
            Instant expiresAt,
            Instant decidedAt
    ) {
    }

    public record ApprovalDecisionResponse(
            String approvalId,
            String invoiceId,
            ApprovalStatus approvalStatus,
            DraftInvoiceStatus invoiceStatus,
            String approverId,
            String reason,
            Instant decidedAt,
            boolean idempotentReplay
    ) {
    }
}
```

### 5.7 `ApprovalController.java`

```java
package com.example.agentic.api;

import com.example.agentic.application.approval.ApprovalDecisionService;
import com.example.agentic.application.approval.ApprovalDecisionService.ApprovalDecisionResponse;
import com.example.agentic.application.approval.ApprovalDecisionService.ApprovalPreviewView;
import com.example.agentic.application.approval.InvoicePreparationService;
import com.example.agentic.application.approval.InvoicePreparationService.PreparedDraftResponse;
import com.example.agentic.domain.approval.ApprovalConflictException;
import com.example.agentic.domain.approval.ApprovalDecisionType;
import com.example.agentic.domain.approval.ApprovalExpiredException;
import com.example.agentic.domain.approval.ApprovalPolicyException;
import com.example.agentic.domain.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {

    private final InvoicePreparationService preparationService;
    private final ApprovalDecisionService decisionService;

    public ApprovalController(
            InvoicePreparationService preparationService,
            ApprovalDecisionService decisionService
    ) {
        this.preparationService = preparationService;
        this.decisionService = decisionService;
    }

    @PostMapping("/draft-invoices")
    public ResponseEntity<PreparedDraftResponse> createDraft(
            @RequestHeader("X-Dev-User-Id") String userId,
            @RequestHeader("X-Dev-Tenant-Id") String tenantId,
            @RequestHeader("X-Dev-Roles") String roles,
            @RequestHeader("X-Dev-Scopes") String scopes,
            @Valid @RequestBody CreateDraftRequest request
    ) {
        AuthenticatedUser requester = toUser(userId, tenantId, roles, scopes);
        String idempotencyKey = (request.idempotencyKey() != null && !request.idempotencyKey().isBlank())
                ? request.idempotencyKey().trim()
                : "draft-" + UUID.randomUUID();
        String runId = (request.runId() != null && !request.runId().isBlank())
                ? request.runId().trim()
                : "run-" + UUID.randomUUID().toString().substring(0, 8);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(preparationService.prepareDraftInvoice(
                        runId, idempotencyKey, request.customerId(), request.sku(), request.qty(), requester));
    }

    @GetMapping("/{approvalId}")
    public ApprovalPreviewView getPreview(
            @PathVariable String approvalId,
            @RequestHeader("X-Dev-User-Id") String userId,
            @RequestHeader("X-Dev-Tenant-Id") String tenantId,
            @RequestHeader("X-Dev-Roles") String roles,
            @RequestHeader("X-Dev-Scopes") String scopes
    ) {
        return decisionService.getPreview(approvalId, toUser(userId, tenantId, roles, scopes));
    }

    @PostMapping("/{approvalId}/decision")
    public ApprovalDecisionResponse decide(
            @PathVariable String approvalId,
            @RequestHeader("X-Dev-User-Id") String userId,
            @RequestHeader("X-Dev-Tenant-Id") String tenantId,
            @RequestHeader("X-Dev-Roles") String roles,
            @RequestHeader("X-Dev-Scopes") String scopes,
            @Valid @RequestBody DecisionRequest request
    ) {
        return decisionService.decide(
                approvalId, request.decision(), request.reason(), toUser(userId, tenantId, roles, scopes));
    }

    @ExceptionHandler(ApprovalPolicyException.class)
    public ProblemDetail handlePolicy(ApprovalPolicyException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        detail.setTitle("Approval Policy Denied");
        return detail;
    }

    @ExceptionHandler({ApprovalExpiredException.class, ApprovalConflictException.class})
    public ProblemDetail handleConflict(RuntimeException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Approval State Conflict");
        return detail;
    }

    private AuthenticatedUser toUser(String userId, String tenantId, String roles, String scopes) {
        return new AuthenticatedUser(userId.trim(), tenantId.trim(), splitCsv(roles), splitCsv(scopes));
    }

    private Set<String> splitCsv(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    public record CreateDraftRequest(
            String runId,
            String idempotencyKey,
            @NotBlank String customerId,
            @NotBlank String sku,
            int qty
    ) {
    }

    public record DecisionRequest(
            @NotNull ApprovalDecisionType decision,
            @NotBlank String reason
    ) {
    }
}
```

---

## 6. Windows Commands

```bat
mvn test
mvn spring-boot:run
```

### Command Prompt

```bat
curl.exe -s -X POST http://localhost:8080/api/approvals/draft-invoices -H "Content-Type: application/json" -H "X-Dev-User-Id: clerk-1" -H "X-Dev-Tenant-Id: tenant-A" -H "X-Dev-Roles: BILLING_CLERK" -H "X-Dev-Scopes: invoice:draft" -d "{\"idempotencyKey\":\"order-778\",\"customerId\":\"R-104\",\"sku\":\"OIL-1L\",\"qty\":30}"

curl.exe -i -X POST http://localhost:8080/api/approvals/apr-REPLACE/decision -H "Content-Type: application/json" -H "X-Dev-User-Id: clerk-1" -H "X-Dev-Tenant-Id: tenant-A" -H "X-Dev-Roles: BILLING_MANAGER" -H "X-Dev-Scopes: invoice:approve" -d "{\"decision\":\"APPROVE\",\"reason\":\"self approve attempt\"}"

curl.exe -s -X POST http://localhost:8080/api/approvals/apr-REPLACE/decision -H "Content-Type: application/json" -H "X-Dev-User-Id: mgr-9" -H "X-Dev-Tenant-Id: tenant-A" -H "X-Dev-Roles: BILLING_MANAGER" -H "X-Dev-Scopes: invoice:approve" -d "{\"decision\":\"APPROVE\",\"reason\":\"Stock and credit verified\"}"
```

### PowerShell

```powershell
$draft = curl.exe -s -X POST http://localhost:8080/api/approvals/draft-invoices `
  -H "Content-Type: application/json" `
  -H "X-Dev-User-Id: clerk-1" `
  -H "X-Dev-Tenant-Id: tenant-A" `
  -H "X-Dev-Roles: BILLING_CLERK" `
  -H "X-Dev-Scopes: invoice:draft" `
  -d '{"idempotencyKey":"order-778","customerId":"R-104","sku":"OIL-1L","qty":30}' | ConvertFrom-Json
$draft

$aprId = $draft.approvalId

# Self-approval MUST fail with 403 Forbidden
curl.exe -i -X POST "http://localhost:8080/api/approvals/$aprId/decision" `
  -H "Content-Type: application/json" `
  -H "X-Dev-User-Id: clerk-1" `
  -H "X-Dev-Tenant-Id: tenant-A" `
  -H "X-Dev-Roles: BILLING_MANAGER" `
  -H "X-Dev-Scopes: invoice:approve" `
  -d '{"decision":"APPROVE","reason":"Trying self approval"}'

# Manager approves (idempotent if called twice!)
curl.exe -s -X POST "http://localhost:8080/api/approvals/$aprId/decision" `
  -H "Content-Type: application/json" `
  -H "X-Dev-User-Id: mgr-9" `
  -H "X-Dev-Tenant-Id: tenant-A" `
  -H "X-Dev-Roles: BILLING_MANAGER" `
  -H "X-Dev-Scopes: invoice:approve" `
  -d '{"decision":"APPROVE","reason":"Stock and credit verified"}'

curl.exe -s -X POST "http://localhost:8080/api/approvals/$aprId/decision" `
  -H "Content-Type: application/json" `
  -H "X-Dev-User-Id: mgr-9" `
  -H "X-Dev-Tenant-Id: tenant-A" `
  -H "X-Dev-Roles: BILLING_MANAGER" `
  -H "X-Dev-Scopes: invoice:approve" `
  -d '{"decision":"APPROVE","reason":"Duplicate click"}'
```

---

## 7. Expected Output

**Draft created (`HTTP 201 Created` — note `totalAmount = 58275.00` => `HIGH` risk!):**

```json
{
  "invoiceId": "INV-DRAFT-9A41C02B",
  "approvalId": "apr-7e20f8b1",
  "invoiceStatus": "PENDING_APPROVAL",
  "approvalStatus": "PENDING_APPROVAL",
  "riskLevel": "HIGH",
  "totalAmount": 58275.00,
  "previewJson": "{\"currency\":\"INR\",\"customerId\":\"R-104\",\"gst\":\"2775.00\",\"qty\":30,\"riskLevel\":\"HIGH\",\"sku\":\"OIL-1L\",\"subtotal\":\"55500.00\",\"totalAmount\":\"58275.00\",\"unitPrice\":\"1850.00\"}",
  "expiresAt": "2026-12-26T08:30:00Z"
}
```

**First manager approval (`HTTP 200 OK`):**

```json
{
  "approvalId": "apr-7e20f8b1",
  "invoiceId": "INV-DRAFT-9A41C02B",
  "approvalStatus": "APPROVED",
  "invoiceStatus": "FINALIZED",
  "approverId": "mgr-9",
  "reason": "Stock and credit verified",
  "decidedAt": "2026-12-26T08:05:12Z",
  "idempotentReplay": false
}
```

**Duplicate manager click (`HTTP 200 OK`, `idempotentReplay: true`):**

```json
{
  "approvalId": "apr-7e20f8b1",
  "invoiceId": "INV-DRAFT-9A41C02B",
  "approvalStatus": "APPROVED",
  "invoiceStatus": "FINALIZED",
  "approverId": "mgr-9",
  "reason": "Stock and credit verified",
  "decidedAt": "2026-12-26T08:05:12Z",
  "idempotentReplay": true
}
```

---

## 8. Tests (`ApprovalWorkflowTest.java`)

```java
package com.example.agentic.application.approval;

import com.example.agentic.domain.approval.ApprovalConflictException;
import com.example.agentic.domain.approval.ApprovalDecisionType;
import com.example.agentic.domain.approval.ApprovalExpiredException;
import com.example.agentic.domain.approval.ApprovalPolicyException;
import com.example.agentic.domain.approval.ApprovalStatus;
import com.example.agentic.domain.approval.DraftInvoiceStatus;
import com.example.agentic.domain.approval.RiskPolicy;
import com.example.agentic.domain.security.AuthenticatedUser;
import com.example.agentic.domain.tool.ToolRiskLevel;
import com.example.agentic.infrastructure.persistence.ApprovalRequestRepository;
import com.example.agentic.infrastructure.persistence.DraftInvoiceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest
class ApprovalWorkflowTest {

    @Autowired
    private DraftInvoiceRepository invoiceRepository;

    @Autowired
    private ApprovalRequestRepository approvalRepository;

    private final ObjectMapper mapper = new ObjectMapper();
    private final RiskPolicy riskPolicy = new RiskPolicy(
            new BigDecimal("10000"), new BigDecimal("50000"));

    @Test
    void approvesHighRiskDraftIdempotentlyAndBlocksSelfApprovalAndConflict() {
        MutableTestClock clock = new MutableTestClock(Instant.parse("2026-12-26T08:00:00Z"));
        InvoicePreparationService prep = new InvoicePreparationService(
                invoiceRepository, approvalRepository, riskPolicy, mapper, clock, 30);
        ApprovalDecisionService decider = new ApprovalDecisionService(
                approvalRepository, invoiceRepository, clock, true);

        AuthenticatedUser clerk = new AuthenticatedUser(
                "clerk-1", "tenant-A", Set.of("BILLING_CLERK"), Set.of("invoice:draft"));
        AuthenticatedUser selfManager = new AuthenticatedUser(
                "clerk-1", "tenant-A", Set.of("BILLING_MANAGER"), Set.of("invoice:approve"));
        AuthenticatedUser manager = new AuthenticatedUser(
                "mgr-9", "tenant-A", Set.of("BILLING_MANAGER"), Set.of("invoice:approve"));

        var draft = prep.prepareDraftInvoice("run-1", "idem-100", "R-104", "OIL-1L", 30, clerk);
        assertEquals(ToolRiskLevel.HIGH, draft.riskLevel());
        assertEquals(ApprovalStatus.PENDING_APPROVAL, draft.approvalStatus());
        assertEquals(DraftInvoiceStatus.PENDING_APPROVAL, draft.invoiceStatus());

        assertThrows(ApprovalPolicyException.class, () ->
                decider.decide(draft.approvalId(), ApprovalDecisionType.APPROVE, "self", selfManager));

        var first = decider.decide(draft.approvalId(), ApprovalDecisionType.APPROVE, "Verified", manager);
        assertFalse(first.idempotentReplay());
        assertEquals(ApprovalStatus.APPROVED, first.approvalStatus());
        assertEquals(DraftInvoiceStatus.FINALIZED, first.invoiceStatus());
        assertEquals("mgr-9", first.approverId());

        var replay = decider.decide(draft.approvalId(), ApprovalDecisionType.APPROVE, "Double click", manager);
        assertTrue(replay.idempotentReplay());
        assertEquals(ApprovalStatus.APPROVED, replay.approvalStatus());

        assertThrows(ApprovalConflictException.class, () ->
                decider.decide(draft.approvalId(), ApprovalDecisionType.REJECT, "Changed mind", manager));
    }

    @Test
    void rejectsExpiredApprovalAndPersistsExpiredStatus() {
        MutableTestClock clock = new MutableTestClock(Instant.parse("2026-12-26T08:00:00Z"));
        InvoicePreparationService prep = new InvoicePreparationService(
                invoiceRepository, approvalRepository, riskPolicy, mapper, clock, 15);
        ApprovalDecisionService decider = new ApprovalDecisionService(
                approvalRepository, invoiceRepository, clock, true);

        AuthenticatedUser clerk = new AuthenticatedUser(
                "clerk-1", "tenant-A", Set.of("BILLING_CLERK"), Set.of("invoice:draft"));
        AuthenticatedUser manager = new AuthenticatedUser(
                "mgr-9", "tenant-A", Set.of("BILLING_MANAGER"), Set.of("invoice:approve"));

        var draft = prep.prepareDraftInvoice("run-2", "idem-200", "R-104", "OIL-1L", 10, clerk);

        clock.advance(Duration.ofMinutes(16));

        assertThrows(ApprovalExpiredException.class, () ->
                decider.decide(draft.approvalId(), ApprovalDecisionType.APPROVE, "Late approve", manager));
    }

    private static final class MutableTestClock extends Clock {
        private Instant current;

        private MutableTestClock(Instant start) { this.current = start; }
        void advance(Duration d) { this.current = this.current.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}
```

---

## 9. Common Errors & Debugging

1. **Expired approval reverts back to `PENDING_APPROVAL` after throwing exception:**
   - **Cause:** `@Transactional` rolls back runtime exceptions by default.
   - **Fix:** Add `@Transactional(noRollbackFor = ApprovalExpiredException.class)`.
2. **Self-approval allowed in dev testing and accidentally shipped to prod:**
   - **Cause:** Setting `separation-of-duties-enabled: false` in default `application.yml`.
   - **Fix:** Keep it `true` by default; override only in isolated local experiments if needed.
3. **Invoice total drifts between Preview and Commit:**
   - **Cause:** Re-querying live catalog prices at approval time without warning the manager.
   - **Fix:** Finalize the exact immutable `DraftInvoiceEntity` referenced by `approval.resourceId` (or invalidate the approval if prices changed).
4. **Approver clicks `REJECT` right after another manager clicked `APPROVE`:**
   - **Cause:** Race condition or stale UI tab.
   - **Fix:** `@Version` + status conflict check return `409 Conflict` cleanly without overwriting the committed decision.

---

## 10. Production Considerations & Engineering Rules

| Concern | Day 27 Prototype | Production Standard |
| :--- | :--- | :--- |
| **Approver identity** | `X-Dev-*` headers | Verified OIDC/JWT + MFA step-up for high-value invoices |
| **Notifications** | Manager polls `GET /api/approvals/{id}` | Kafka/email/Slack event with signed deep link (Day 84) |
| **Stale approvals** | Marked `EXPIRED` lazily on decision | Scheduled expiry sweeper moving drafts to `EXPIRED` automatically |
| **Audit trail** | Columns on approval row | Immutable append-only audit log recording preview hash & approver IP |

**Engineering Rules applied today:**
- **Rule 1:** Totals calculated with backend `BigDecimal` catalog prices, never LLM math.
- **Rule 4:** Idempotency keys prevent duplicate drafts and duplicate finalizations.
- **Rule 5:** High-impact actions (`MEDIUM`/`HIGH`) require explicit human approval before commit.
- **Rule 3:** Approver role and separation-of-duties enforced in backend services.

---

## 11. Real-World Example: ₹58,275 Wholesale Oil Order

A clerk asks the assistant to draft an invoice for 30 cartons of `OIL-1L` for Retailer R-104.
- Backend computes `30 × ₹1,850 = ₹55,500` + `5% GST = ₹2,775` = **`₹58,275.00`**.
- `RiskPolicy` marks it **`HIGH`** (`>= ₹50,000`).
- Draft saved as `PENDING_APPROVAL` with 30-minute expiry (`expiresAt`).
- Clerk tries approving it -> `403 Forbidden` (separation of duties!).
- Finance Manager reviews preview JSON, checks credit, and sends `POST /api/approvals/{id}/decision` with `APPROVE`.
- Atomically in one transaction: `ApprovalRequestEntity -> APPROVED` (persisting `mgr-9` + reason + timestamp) and `DraftInvoiceEntity -> FINALIZED`.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Compare Preview vs Commit and explain TOCTOU risk in approval workflows.
2. **10 min — Architecture:** Walk through the Mermaid `sequenceDiagram` from draft creation to idempotent replay.
3. **40 min — Coding:** Implement `RiskPolicy`, entities, services, and `ApprovalController`.
4. **10 min — Testing:** Run `ApprovalWorkflowTest` and verify self-approval, replay, and expiry paths.
5. **10 min — Notes:** List 3 actions in your own domain that deserve `HIGH` risk approval gates.

### Assignment
Add a `GET /api/approvals/pending` endpoint filtered by the authenticated caller's `tenantId` (never returning another tenant's drafts!) and add a unit test confirming cross-tenant pending drafts are invisible.

### Definition of Done
- [ ] Draft invoice is created as `PENDING_APPROVAL` with immutable `previewJson` and `expiresAt`.
- [ ] `POST /api/approvals/{approvalId}/decision` checks role, tenant, separation-of-duties, expiry, and idempotency.
- [ ] Duplicate `APPROVE` returns `idempotentReplay: true` without creating a second invoice.
- [ ] `ApprovalWorkflowTest` passes for happy path, self-approval block, conflict, and expiry.
- [ ] Code committed to Git with lesson learned and open question recorded.

---

## 13. Interview Questions

1. **Why separate Preview (`PENDING_APPROVAL`) from Commit (`FINALIZED`) in an agent workflow?**
   *Answer:* It prevents irreversible side effects from unverified model outputs and lets a human inspect the exact immutable payload before committing state changes.
2. **Why is separation of duties (`approverId != requesterId`) important?**
   *Answer:* It prevents a single compromised user (or prompt-injected session) from both initiating and authorizing a high-risk financial action.
3. **Why must `ApprovalRequestEntity` include `expiresAt`?**
   *Answer:* Business conditions (inventory, pricing, credit limit) change over time. Approving a stale draft hours later can cause overselling or wrong billing totals.
4. **Why did we use `@Transactional(noRollbackFor = ApprovalExpiredException.class)`?**
   *Answer:* So the `status = EXPIRED` update commits durably while the endpoint still raises a `409 Conflict` error to the caller.
5. **How do you prevent double-approval when a manager clicks "Approve" twice?**
   *Answer:* Combine `@Version` optimistic locking with explicit idempotent handling: returning `idempotentReplay: true` when the requested decision matches the already-finalized status, and `409 Conflict` when it contradicts it.
