# Day 84 — Billing Approvals & Messaging: Human-in-the-Loop, Audit Trail, and Safe Idempotent Sharing

| Field | Value |
| :--- | :--- |
| **Part** | Part VIII — Capstone Projects |
| **Day** | Day 84 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Invoice approve/reject endpoints, immutable audit trail, share-preview endpoint, `InvoiceMessagingAdapter` port with safe `MockMessagingAdapter` (zero live WhatsApp/SMS/email calls!), approval-gated sharing, and idempotency-key deduplication test |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 83 — Add AI Assistant to Billing](./day-83-add-ai-assistant-to-billing.md) |
| **Next** | [Day 85 — Job-Search Agent: Design](./day-85-job-search-agent-design.md) |

---

## 1. Concept (Simple English + Hinglish)

On Day 83, our AI assistant created a **`DRAFT`** invoice. Sending an invoice to a customer over WhatsApp, SMS, or email is an **irreversible external action** — once a wrong bill reaches Sharma Traders, you cannot "unsend" it.

Today we finish the Wholesale Billing Assistant with four enterprise safeguards:
1. **Approval workflow:** Only an authorized reviewer (`BILLING_APPROVER` role) can call `POST /approve` or `POST /reject`. State transitions are strictly guarded (`DRAFT -> APPROVED` or `DRAFT -> REJECTED`).
2. **Immutable audit trail:** Every state change, preview, share attempt, and denial appends an immutable `InvoiceAuditEvent` (who, role, action, reason, timestamp, idempotency key).
3. **Message preview (`GET /share-preview`):** Shows the exact formatted text & masked recipient **before** sending.
4. **Approval-gated, idempotent `InvoiceMessagingAdapter`:** Sharing requires `status == APPROVED` (or already `SHARED` via same idempotency key!) AND `customer.messagingOptIn == true`. Our default `MockMessagingAdapter` **NEVER calls real WhatsApp/SMS/email APIs** until provider credentials, customer opt-in, legal templates, and permissions are verified.

**Hinglish intuition:**
Bill draft karna reversible hai, lekin customer ko WhatsApp bhejna irreversible hai! Pehle manager (`BILLING_APPROVER`) bill review karega aur approve karega. Phir `share-preview` se exact message dekha jayega. Agar customer ne opt-in nahi diya hai ya bill abhi `DRAFT` hai, toh system **hard block** kar dega. Aur agar network retry ki wajah se operator ne galti se `Send` button 2 baar daba diya, toh **idempotency key** duplicate message jaane se rok lega!

### When to Require Human Approval — and When NOT to

- **Always** gate external messages, money movement, tax submissions, and customer-facing documents behind explicit human approval + idempotency keys.
- **Do NOT** wire real WhatsApp/SMS SDKs during early development or demos — always hide external side effects behind a port (`InvoiceMessagingAdapter`) with a safe mock default.

---

## 2. Internals (Under the Hood)

### State Machine & Idempotency Flow

Valid invoice lifecycle transitions:
- `DRAFT` -> `APPROVED` (via `/approve` by `BILLING_APPROVER`)
- `DRAFT` -> `REJECTED` (via `/reject` by `BILLING_APPROVER`, requires non-blank reason)
- `APPROVED` -> `SHARED` (via `/share` with `Idempotency-Key` header + `messagingOptIn == true`)
- Duplicate `/share` with the **same `Idempotency-Key`**: returns the **cached `ShareDispatchResult`** immediately (`duplicatePrevented = true`), calling `InvoiceMessagingAdapter.send(...)` **zero additional times**!
- Trying `/share` on `DRAFT` or `REJECTED`: throws `InvalidInvoiceStateException` (`409 Conflict`) and writes a `SHARE_DENIED_NOT_APPROVED` audit event!
- Trying `/approve` with role `BILLING_OPERATOR`: throws `BillingDomainException("FORBIDDEN_ROLE", ...)` (`403 Forbidden`) and writes an `APPROVAL_DENIED_ROLE` audit event!

### Immutable Audit Trail Design

`InMemoryInvoiceAuditRepository` stores `InvoiceAuditEvent` records inside a synchronized append-only list (`List.copyOf` returned on reads). There are **no `update` or `delete` methods** on `InvoiceAuditRepository`! In PostgreSQL, back this with an append-only table and revoke `UPDATE`/`DELETE` grants from the application DB role.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Mgr["Manager (role: BILLING_APPROVER)"] --> Approve["POST /invoices/{id}/approve"]
    Mgr --> Reject["POST /invoices/{id}/reject"]
    Approve --> RoleCheck{"Backend Role Check"}
    RoleCheck -- "Denied" --> AuditDeny["Append APPROVAL_DENIED_ROLE"]
    RoleCheck -- "Allowed" --> StateCheck{"Status == DRAFT?"}
    StateCheck -- "Yes" --> SaveApp["Set APPROVED + Append Audit"]
    SaveApp --> Preview["GET /invoices/{id}/share-preview"]
    Preview --> Share["POST /invoices/{id}/share (Idempotency-Key)"]
    Share --> Idemp{"Key Seen Before?"}
    Idemp -- "Yes" --> ReturnCached["Return Cached Result (0 sends)"]
    Idemp -- "No" --> Gate{"APPROVED + Opt-In?"}
    Gate -- "No" --> AuditShareDeny["Append SHARE_DENIED + 409"]
    Gate -- "Yes" --> Port["InvoiceMessagingAdapter"]
    Port --> Mock["MockMessagingAdapter (NO live SMS/WhatsApp)"]
    Mock --> SaveShared["Set SHARED + Cache Key + Audit"]
```

### Package Tree Diff (Day 84)

```text
src/main/java/com/example/agentic/billing/
├── api/
│   └── InvoiceApprovalController.java
├── approval/
│   ├── ApprovalDecisionRequest.java
│   ├── IdempotencyStore.java
│   ├── InMemoryInvoiceAuditRepository.java
│   ├── InvoiceApprovalService.java
│   ├── InvoiceAuditAction.java
│   ├── InvoiceAuditEvent.java
│   ├── InvoiceAuditRepository.java
│   ├── InvoiceMessagingAdapter.java
│   ├── InvoiceShareService.java
│   ├── MockMessagingAdapter.java
│   ├── ShareDispatchResult.java
│   └── SharePreviewResponse.java
└── dto/
    └── ShareInvoiceRequest.java
```

---

## 4. Dependencies & Configuration

Same `pom.xml` as Days 81–83 (Java `17`, Spring Boot `3.5.16`).

Add messaging safety flag in `src/main/resources/application.yml`:

```yaml
billing:
  messaging:
    provider: mock
    live-send-enabled: false
    sender-display-name: "Sharma Wholesale Billing"
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Audit Models & Repository (Append-Only)

```java
package com.example.agentic.billing.approval;

public enum InvoiceAuditAction {
    APPROVED,
    REJECTED,
    APPROVAL_DENIED_ROLE,
    SHARE_PREVIEWED,
    SHARE_DISPATCHED,
    SHARE_REPLAYED_IDEMPOTENT,
    SHARE_DENIED_NOT_APPROVED,
    SHARE_DENIED_NO_OPT_IN
}
```

```java
package com.example.agentic.billing.approval;

import java.time.Instant;
import java.util.Objects;

public record InvoiceAuditEvent(
        String id,
        String invoiceId,
        InvoiceAuditAction action,
        String actorId,
        String actorRole,
        String details,
        String idempotencyKey,
        Instant occurredAt
) {
    public InvoiceAuditEvent {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(invoiceId, "invoiceId is required");
        Objects.requireNonNull(action, "action is required");
        Objects.requireNonNull(actorId, "actorId is required");
        Objects.requireNonNull(actorRole, "actorRole is required");
        Objects.requireNonNull(occurredAt, "occurredAt is required");
        details = details == null ? "" : details;
        idempotencyKey = idempotencyKey == null ? "" : idempotencyKey;
    }
}
```

```java
package com.example.agentic.billing.approval;

import java.util.List;

public interface InvoiceAuditRepository {
    InvoiceAuditEvent append(InvoiceAuditEvent event);
    List<InvoiceAuditEvent> findByInvoiceId(String invoiceId);
}
```

```java
package com.example.agentic.billing.approval;

import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Repository
public class InMemoryInvoiceAuditRepository implements InvoiceAuditRepository {
    private final List<InvoiceAuditEvent> events = new ArrayList<>();

    @Override
    public synchronized InvoiceAuditEvent append(InvoiceAuditEvent event) {
        events.add(event);
        return event;
    }

    @Override
    public synchronized List<InvoiceAuditEvent> findByInvoiceId(String invoiceId) {
        return events.stream()
                .filter(e -> e.invoiceId().equals(invoiceId))
                .collect(Collectors.toUnmodifiableList());
    }
}
```

### Approval & Messaging DTOs / Ports

```java
package com.example.agentic.billing.approval;

import jakarta.validation.constraints.Size;

public record ApprovalDecisionRequest(
        @Size(max = 300) String reason
) {
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record ShareInvoiceRequest(
        @NotBlank @Pattern(regexp = "MOCK_WHATSAPP|MOCK_EMAIL|MOCK_SMS") String channel
) {
}
```

```java
package com.example.agentic.billing.approval;

import com.example.agentic.billing.domain.InvoiceStatus;

import java.math.BigDecimal;

public record SharePreviewResponse(
        String invoiceId,
        String invoiceNumber,
        InvoiceStatus status,
        String customerName,
        String recipientMasked,
        boolean messagingOptIn,
        BigDecimal grandTotal,
        String channel,
        String messageBody,
        boolean readyToSend
) {
}
```

```java
package com.example.agentic.billing.approval;

import java.time.Instant;

public record ShareDispatchResult(
        String invoiceId,
        String invoiceNumber,
        String channel,
        String providerMessageId,
        String idempotencyKey,
        boolean duplicatePrevented,
        boolean liveSent,
        Instant dispatchedAt
) {
    public ShareDispatchResult asDuplicateReplay() {
        return new ShareDispatchResult(
                invoiceId, invoiceNumber, channel, providerMessageId,
                idempotencyKey, true, liveSent, dispatchedAt
        );
    }
}
```

```java
package com.example.agentic.billing.approval;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class IdempotencyStore {
    private final ConcurrentHashMap<String, ShareDispatchResult> results = new ConcurrentHashMap<>();

    public Optional<ShareDispatchResult> find(String key) {
        return Optional.ofNullable(results.get(key));
    }

    public ShareDispatchResult putIfAbsent(String key, ShareDispatchResult result) {
        ShareDispatchResult existing = results.putIfAbsent(key, result);
        return existing != null ? existing : result;
    }
}
```

```java
package com.example.agentic.billing.approval;

public interface InvoiceMessagingAdapter {
    String send(String invoiceId, String invoiceNumber, String channel, String recipientMasked, String messageBody);
}
```

```java
package com.example.agentic.billing.approval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class MockMessagingAdapter implements InvoiceMessagingAdapter {
    private static final Logger log = LoggerFactory.getLogger(MockMessagingAdapter.class);
    private final boolean liveSendEnabled;

    public MockMessagingAdapter(
            @Value("${billing.messaging.live-send-enabled:false}") boolean liveSendEnabled
    ) {
        this.liveSendEnabled = liveSendEnabled;
    }

    @Override
    public String send(String invoiceId, String invoiceNumber, String channel, String recipientMasked, String messageBody) {
        if (liveSendEnabled) {
            throw new IllegalStateException(
                    "Live messaging is disabled in MockMessagingAdapter. Verify provider API, opt-in, and legal templates first."
            );
        }
        String mockMsgId = "mock-msg-" + UUID.randomUUID().toString().substring(0, 8);
        log.info("MOCK_SEND id={} invoice={} channel={} recipient={} chars={}",
                mockMsgId, invoiceNumber, channel, recipientMasked, messageBody.length());
        return mockMsgId;
    }
}
```

### Approval & Sharing Services

```java
package com.example.agentic.billing.approval;

import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.domain.InvoiceStatus;
import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.domain.exception.InvalidInvoiceStateException;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.repository.InvoiceRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class InvoiceApprovalService {
    public static final String APPROVER_ROLE = "BILLING_APPROVER";

    private final InvoiceRepository invoiceRepository;
    private final InvoiceAuditRepository auditRepository;

    public InvoiceApprovalService(InvoiceRepository invoiceRepository, InvoiceAuditRepository auditRepository) {
        this.invoiceRepository = invoiceRepository;
        this.auditRepository = auditRepository;
    }

    public Invoice approve(String invoiceId, String actorId, String actorRole, String reason) {
        Invoice invoice = findInvoice(invoiceId);
        verifyApproverRole(invoice.id(), actorId, actorRole);

        if (invoice.status() != InvoiceStatus.DRAFT && invoice.status() != InvoiceStatus.PENDING_APPROVAL) {
            throw new InvalidInvoiceStateException(
                    "Only DRAFT or PENDING_APPROVAL invoices can be approved. Current status: " + invoice.status()
            );
        }

        Instant now = Instant.now();
        Invoice approved = invoiceRepository.save(invoice.withStatus(InvoiceStatus.APPROVED, now));
        appendAudit(approved.id(), InvoiceAuditAction.APPROVED, actorId, actorRole,
                reason == null || reason.isBlank() ? "Approved for sharing" : reason.trim(), "");
        return approved;
    }

    public Invoice reject(String invoiceId, String actorId, String actorRole, String reason) {
        Invoice invoice = findInvoice(invoiceId);
        verifyApproverRole(invoice.id(), actorId, actorRole);

        if (reason == null || reason.isBlank()) {
            throw new BillingDomainException("REJECTION_REASON_REQUIRED", "Rejection reason is mandatory");
        }
        if (invoice.status() != InvoiceStatus.DRAFT && invoice.status() != InvoiceStatus.PENDING_APPROVAL) {
            throw new InvalidInvoiceStateException(
                    "Only DRAFT or PENDING_APPROVAL invoices can be rejected. Current status: " + invoice.status()
            );
        }

        Instant now = Instant.now();
        Invoice rejected = invoiceRepository.save(invoice.withStatus(InvoiceStatus.REJECTED, now));
        appendAudit(rejected.id(), InvoiceAuditAction.REJECTED, actorId, actorRole, reason.trim(), "");
        return rejected;
    }

    public List<InvoiceAuditEvent> getAuditTrail(String invoiceId) {
        findInvoice(invoiceId);
        return auditRepository.findByInvoiceId(invoiceId);
    }

    private void verifyApproverRole(String invoiceId, String actorId, String actorRole) {
        if (!APPROVER_ROLE.equals(actorRole)) {
            appendAudit(invoiceId, InvoiceAuditAction.APPROVAL_DENIED_ROLE, actorId,
                    actorRole == null ? "UNKNOWN" : actorRole, "Missing BILLING_APPROVER role", "");
            throw new BillingDomainException("FORBIDDEN_ROLE", "Role " + APPROVER_ROLE + " is required for approval decisions");
        }
    }

    private Invoice findInvoice(String id) {
        return invoiceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Invoice", id));
    }

    private void appendAudit(String invoiceId, InvoiceAuditAction action, String actorId,
                             String actorRole, String details, String idempotencyKey) {
        auditRepository.append(new InvoiceAuditEvent(
                "aud-" + UUID.randomUUID().toString().substring(0, 8),
                invoiceId, action, actorId, actorRole, details, idempotencyKey, Instant.now()
        ));
    }
}
```

```java
package com.example.agentic.billing.approval;

import com.example.agentic.billing.domain.Customer;
import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.domain.InvoiceStatus;
import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.domain.exception.InvalidInvoiceStateException;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.repository.CustomerRepository;
import com.example.agentic.billing.repository.InvoiceRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class InvoiceShareService {
    private final InvoiceRepository invoiceRepository;
    private final CustomerRepository customerRepository;
    private final InvoiceAuditRepository auditRepository;
    private final IdempotencyStore idempotencyStore;
    private final InvoiceMessagingAdapter messagingAdapter;
    private final String senderDisplayName;

    public InvoiceShareService(
            InvoiceRepository invoiceRepository,
            CustomerRepository customerRepository,
            InvoiceAuditRepository auditRepository,
            IdempotencyStore idempotencyStore,
            InvoiceMessagingAdapter messagingAdapter,
            @Value("${billing.messaging.sender-display-name:Sharma Wholesale Billing}") String senderDisplayName
    ) {
        this.invoiceRepository = invoiceRepository;
        this.customerRepository = customerRepository;
        this.auditRepository = auditRepository;
        this.idempotencyStore = idempotencyStore;
        this.messagingAdapter = messagingAdapter;
        this.senderDisplayName = senderDisplayName;
    }

    public SharePreviewResponse preview(String invoiceId, String channel, String actorId, String actorRole) {
        Invoice invoice = findInvoice(invoiceId);
        Customer customer = findCustomer(invoice.customerId());
        String body = formatMessage(invoice, customer);
        boolean ready = invoice.status() == InvoiceStatus.APPROVED && customer.messagingOptIn();

        auditRepository.append(new InvoiceAuditEvent(
                "aud-" + UUID.randomUUID().toString().substring(0, 8),
                invoice.id(), InvoiceAuditAction.SHARE_PREVIEWED,
                actorId, actorRole, "Previewed channel " + channel, "", Instant.now()
        ));

        return new SharePreviewResponse(
                invoice.id(), invoice.invoiceNumber(), invoice.status(),
                customer.name(), customer.phoneMasked(), customer.messagingOptIn(),
                invoice.grandTotal(), channel, body, ready
        );
    }

    public ShareDispatchResult share(String invoiceId, String channel, String idempotencyKey,
                                     String actorId, String actorRole) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BillingDomainException("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header is required");
        }
        String scopedKey = invoiceId + "::" + idempotencyKey.trim();

        Optional<ShareDispatchResult> prior = idempotencyStore.find(scopedKey);
        if (prior.isPresent()) {
            auditRepository.append(new InvoiceAuditEvent(
                    "aud-" + UUID.randomUUID().toString().substring(0, 8),
                    invoiceId, InvoiceAuditAction.SHARE_REPLAYED_IDEMPOTENT,
                    actorId, actorRole, "Replayed cached share result", idempotencyKey.trim(), Instant.now()
            ));
            return prior.get().asDuplicateReplay();
        }

        Invoice invoice = findInvoice(invoiceId);
        Customer customer = findCustomer(invoice.customerId());

        if (invoice.status() != InvoiceStatus.APPROVED) {
            auditRepository.append(new InvoiceAuditEvent(
                    "aud-" + UUID.randomUUID().toString().substring(0, 8),
                    invoice.id(), InvoiceAuditAction.SHARE_DENIED_NOT_APPROVED,
                    actorId, actorRole, "Blocked share in status " + invoice.status(), idempotencyKey.trim(), Instant.now()
            ));
            throw new InvalidInvoiceStateException(
                    "Invoice must be APPROVED before sharing. Current status: " + invoice.status()
            );
        }

        if (!customer.messagingOptIn()) {
            auditRepository.append(new InvoiceAuditEvent(
                    "aud-" + UUID.randomUUID().toString().substring(0, 8),
                    invoice.id(), InvoiceAuditAction.SHARE_DENIED_NO_OPT_IN,
                    actorId, actorRole, "Customer has not opted in to messaging", idempotencyKey.trim(), Instant.now()
            ));
            throw new BillingDomainException("MESSAGING_OPT_IN_REQUIRED",
                    "Customer has not opted in to outbound invoice messaging");
        }

        String messageBody = formatMessage(invoice, customer);
        String msgId = messagingAdapter.send(
                invoice.id(), invoice.invoiceNumber(), channel, customer.phoneMasked(), messageBody
        );

        Instant now = Instant.now();
        ShareDispatchResult result = new ShareDispatchResult(
                invoice.id(), invoice.invoiceNumber(), channel, msgId,
                idempotencyKey.trim(), false, false, now
        );
        idempotencyStore.putIfAbsent(scopedKey, result);
        invoiceRepository.save(invoice.withStatus(InvoiceStatus.SHARED, now));

        auditRepository.append(new InvoiceAuditEvent(
                "aud-" + UUID.randomUUID().toString().substring(0, 8),
                invoice.id(), InvoiceAuditAction.SHARE_DISPATCHED,
                actorId, actorRole, "Mock dispatched via " + channel + " msgId=" + msgId,
                idempotencyKey.trim(), now
        ));
        return result;
    }

    private String formatMessage(Invoice invoice, Customer customer) {
        return senderDisplayName + ": Invoice " + invoice.invoiceNumber()
                + " for " + customer.name()
                + " | Items: " + invoice.items().size()
                + " | Subtotal: INR " + invoice.subtotal()
                + " | GST: INR " + invoice.totalTax()
                + " | Grand Total: INR " + invoice.grandTotal()
                + " | Status: " + invoice.status();
    }

    private Invoice findInvoice(String id) {
        return invoiceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Invoice", id));
    }

    private Customer findCustomer(String id) {
        return customerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Customer", id));
    }
}
```

### Controller

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.approval.ApprovalDecisionRequest;
import com.example.agentic.billing.approval.InvoiceApprovalService;
import com.example.agentic.billing.approval.InvoiceAuditEvent;
import com.example.agentic.billing.approval.InvoiceShareService;
import com.example.agentic.billing.approval.ShareDispatchResult;
import com.example.agentic.billing.approval.SharePreviewResponse;
import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.dto.ShareInvoiceRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/billing/invoices")
public class InvoiceApprovalController {
    private final InvoiceApprovalService approvalService;
    private final InvoiceShareService shareService;

    public InvoiceApprovalController(InvoiceApprovalService approvalService, InvoiceShareService shareService) {
        this.approvalService = approvalService;
        this.shareService = shareService;
    }

    @PostMapping("/{id}/approve")
    public Invoice approve(
            @PathVariable String id,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "manager-1") String actorId,
            @RequestHeader(value = "X-Actor-Role", defaultValue = "BILLING_OPERATOR") String actorRole,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest request
    ) {
        String reason = request == null ? "" : request.reason();
        return approvalService.approve(id, actorId, actorRole, reason);
    }

    @PostMapping("/{id}/reject")
    public Invoice reject(
            @PathVariable String id,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "manager-1") String actorId,
            @RequestHeader(value = "X-Actor-Role", defaultValue = "BILLING_OPERATOR") String actorRole,
            @Valid @RequestBody ApprovalDecisionRequest request
    ) {
        return approvalService.reject(id, actorId, actorRole, request.reason());
    }

    @GetMapping("/{id}/share-preview")
    public SharePreviewResponse sharePreview(
            @PathVariable String id,
            @RequestParam(defaultValue = "MOCK_WHATSAPP") String channel,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "operator-1") String actorId,
            @RequestHeader(value = "X-Actor-Role", defaultValue = "BILLING_OPERATOR") String actorRole
    ) {
        return shareService.preview(id, channel, actorId, actorRole);
    }

    @PostMapping("/{id}/share")
    public ShareDispatchResult share(
            @PathVariable String id,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "operator-1") String actorId,
            @RequestHeader(value = "X-Actor-Role", defaultValue = "BILLING_OPERATOR") String actorRole,
            @Valid @RequestBody ShareInvoiceRequest request
    ) {
        return shareService.share(id, request.channel(), idempotencyKey, actorId, actorRole);
    }

    @GetMapping("/{id}/audit")
    public List<InvoiceAuditEvent> audit(@PathVariable String id) {
        return approvalService.getAuditTrail(id);
    }
}
```

> Note: Remember to map `"FORBIDDEN_ROLE"` to HTTP `403 Forbidden` inside `BillingExceptionHandler` (from Day 82) when running live requests!

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Command Prompt (`cmd`)

```bat
mvn test -Dtest=InvoiceShareIdempotencyTest,InvoiceApprovalControllerTest

curl.exe -s -X POST http://localhost:8080/api/v1/billing/invoices/inv-1/approve ^
  -H "Content-Type: application/json" ^
  -H "X-Actor-Id: manager-ravi" ^
  -H "X-Actor-Role: BILLING_APPROVER" ^
  -d "{\"reason\":\"Verified rates and stock\"}"

curl.exe -s "http://localhost:8080/api/v1/billing/invoices/inv-1/share-preview?channel=MOCK_WHATSAPP"

curl.exe -s -X POST http://localhost:8080/api/v1/billing/invoices/inv-1/share ^
  -H "Content-Type: application/json" ^
  -H "Idempotency-Key: share-inv1-attempt-1" ^
  -d "{\"channel\":\"MOCK_WHATSAPP\"}"
```

### PowerShell

```powershell
mvn test "-Dtest=InvoiceShareIdempotencyTest,InvoiceApprovalControllerTest"

curl.exe -s -X POST http://localhost:8080/api/v1/billing/invoices/inv-1/share `
  -H "Content-Type: application/json" `
  -H "Idempotency-Key: share-inv1-attempt-1" `
  -d '{"channel":"MOCK_WHATSAPP"}'
```

---

## 7. Expected Output

First `/share` call (`200 OK`):

```json
{
  "invoiceId": "inv-1",
  "invoiceNumber": "INV-2026-1001",
  "channel": "MOCK_WHATSAPP",
  "providerMessageId": "mock-msg-3b7e91aa",
  "idempotencyKey": "share-inv1-attempt-1",
  "duplicatePrevented": false,
  "liveSent": false,
  "dispatchedAt": "2026-12-26T07:20:00Z"
}
```

Retry with same `Idempotency-Key` (`200 OK`, **0 extra calls** to messaging adapter):

```json
{
  "invoiceId": "inv-1",
  "invoiceNumber": "INV-2026-1001",
  "channel": "MOCK_WHATSAPP",
  "providerMessageId": "mock-msg-3b7e91aa",
  "idempotencyKey": "share-inv1-attempt-1",
  "duplicatePrevented": true,
  "liveSent": false,
  "dispatchedAt": "2026-12-26T07:20:00Z"
}
```

---

## 8. Tests (Approval Gate, Role Denial, Opt-In Gate, and Idempotency)

```java
package com.example.agentic.billing.approval;

import com.example.agentic.billing.domain.Customer;
import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.domain.InvoiceItem;
import com.example.agentic.billing.domain.InvoiceStatus;
import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.domain.exception.InvalidInvoiceStateException;
import com.example.agentic.billing.infrastructure.persistence.InMemoryCustomerRepository;
import com.example.agentic.billing.infrastructure.persistence.InMemoryInvoiceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InvoiceShareIdempotencyTest {
    private InMemoryInvoiceRepository invoiceRepo;
    private InMemoryCustomerRepository customerRepo;
    private InMemoryInvoiceAuditRepository auditRepo;
    private InvoiceApprovalService approvalService;
    private InvoiceShareService shareService;
    private AtomicInteger sendCount;

    @BeforeEach
    void setUp() {
        invoiceRepo = new InMemoryInvoiceRepository();
        customerRepo = new InMemoryCustomerRepository();
        auditRepo = new InMemoryInvoiceAuditRepository();
        sendCount = new AtomicInteger(0);

        InvoiceMessagingAdapter countingMock = (id, num, ch, rec, body) -> {
            sendCount.incrementAndGet();
            return "mock-msg-" + sendCount.get();
        };

        approvalService = new InvoiceApprovalService(invoiceRepo, auditRepo);
        shareService = new InvoiceShareService(
                invoiceRepo, customerRepo, auditRepo, new IdempotencyStore(), countingMock, "Sharma Billing"
        );

        customerRepo.save(new Customer("cust-optin", "Sharma Traders", "27AABCU9603R1ZM", "+91-XXXX-1024", true));
        customerRepo.save(new Customer("cust-noopt", "Verma Mart", "27AABCU9603R2ZN", "+91-XXXX-9988", false));

        InvoiceItem item = new InvoiceItem(
                "prod-rice", "RICE-25KG", "Basmati Rice", "bag", 2,
                new BigDecimal("1850.00"), BigDecimal.ZERO, new BigDecimal("5.00"),
                new BigDecimal("3700.00"), BigDecimal.ZERO,
                new BigDecimal("3700.00"), new BigDecimal("185.00"), new BigDecimal("3885.00")
        );
        invoiceRepo.save(new Invoice(
                "inv-1", "INV-2026-1001", "tenant-sharma-hq", "cust-optin", "Sharma Traders",
                InvoiceStatus.DRAFT, List.of(item),
                new BigDecimal("3700.00"), BigDecimal.ZERO,
                new BigDecimal("185.00"), new BigDecimal("3885.00"),
                "AI_ASSISTANT:LLM_PARSED", "", Instant.now(), Instant.now()
        ));
    }

    @Test
    void blocksSharingBeforeApprovalAndRecordsAuditEvent() {
        assertThrows(InvalidInvoiceStateException.class,
                () -> shareService.share("inv-1", "MOCK_WHATSAPP", "key-early", "op-1", "BILLING_OPERATOR"));
        assertEquals(0, sendCount.get());
        assertTrue(auditRepo.findByInvoiceId("inv-1").stream()
                .anyMatch(e -> e.action() == InvoiceAuditAction.SHARE_DENIED_NOT_APPROVED));
    }

    @Test
    void deniesApprovalWhenActorLacksApproverRole() {
        BillingDomainException ex = assertThrows(BillingDomainException.class,
                () -> approvalService.approve("inv-1", "op-1", "BILLING_OPERATOR", "self-approve"));
        assertEquals("FORBIDDEN_ROLE", ex.getErrorCode());
        assertEquals(InvoiceStatus.DRAFT, invoiceRepo.findById("inv-1").orElseThrow().status());
    }

    @Test
    void deduplicatesRepeatedShareCallsWithSameIdempotencyKey() {
        approvalService.approve("inv-1", "mgr-1", "BILLING_APPROVER", "Verified");

        ShareDispatchResult first = shareService.share(
                "inv-1", "MOCK_WHATSAPP", "idem-123", "op-1", "BILLING_OPERATOR"
        );
        ShareDispatchResult second = shareService.share(
                "inv-1", "MOCK_WHATSAPP", "idem-123", "op-1", "BILLING_OPERATOR"
        );

        assertFalse(first.duplicatePrevented());
        assertTrue(second.duplicatePrevented());
        assertEquals(first.providerMessageId(), second.providerMessageId());
        assertEquals(1, sendCount.get());
        assertEquals(InvoiceStatus.SHARED, invoiceRepo.findById("inv-1").orElseThrow().status());
    }

    @Test
    void blocksShareWhenCustomerDidNotOptIn() {
        Invoice draft = invoiceRepo.findById("inv-1").orElseThrow();
        invoiceRepo.save(new Invoice(
                "inv-2", "INV-2026-1002", draft.tenantId(), "cust-noopt", "Verma Mart",
                InvoiceStatus.DRAFT, draft.items(), draft.subtotal(), draft.totalDiscount(),
                draft.totalTax(), draft.grandTotal(), draft.source(), "", Instant.now(), Instant.now()
        ));
        approvalService.approve("inv-2", "mgr-1", "BILLING_APPROVER", "Verified");

        BillingDomainException ex = assertThrows(BillingDomainException.class,
                () -> shareService.share("inv-2", "MOCK_WHATSAPP", "idem-noopt", "op-1", "BILLING_OPERATOR"));
        assertEquals("MESSAGING_OPT_IN_REQUIRED", ex.getErrorCode());
        assertEquals(0, sendCount.get());
    }
}
```

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.approval.InvoiceApprovalService;
import com.example.agentic.billing.approval.InvoiceShareService;
import com.example.agentic.billing.approval.ShareDispatchResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InvoiceApprovalController.class)
@Import(BillingExceptionHandler.class)
class InvoiceApprovalControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InvoiceApprovalService approvalService;

    @MockitoBean
    private InvoiceShareService shareService;

    @Test
    void sharesApprovedInvoiceWithIdempotencyKey() throws Exception {
        when(shareService.share("inv-1", "MOCK_WHATSAPP", "idem-1", "op-1", "BILLING_OPERATOR"))
                .thenReturn(new ShareDispatchResult(
                        "inv-1", "INV-2026-1001", "MOCK_WHATSAPP",
                        "mock-msg-001", "idem-1", false, false, Instant.now()
                ));

        mockMvc.perform(post("/api/v1/billing/invoices/inv-1/share")
                        .header("Idempotency-Key", "idem-1")
                        .header("X-Actor-Id", "op-1")
                        .header("X-Actor-Role", "BILLING_OPERATOR")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"MOCK_WHATSAPP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.liveSent").value(false))
                .andExpect(jsonPath("$.duplicatePrevented").value(false));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Trusting `X-Actor-Role` header in production** — Headers are fine ONLY for local capstone testing. In production, read roles exclusively from verified Spring Security JWT claims (`SecurityContextHolder`).
2. **Idempotency race condition** — Two simultaneous `/share` requests with the same key both miss `find(...)`! In production, insert a `UNIQUE (invoice_id, idempotency_key)` row into PostgreSQL **before** invoking the external messaging API, or use Redis `SET NX` + DB outbox.
3. **Logging full customer phone numbers or message bodies** — Log only `recipientMasked` (`+91-XXXX-1024`) and message length (`chars=...`) so PII never leaks into log aggregators.
4. **Accidental real provider call in tests** — Keep `live-send-enabled: false` by default and isolate real WhatsApp/SMS adapters behind a Spring `@Profile("live-messaging")` + verified opt-in checks.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Day 84) | Production |
| :--- | :--- | :--- |
| Audit trail | In-memory `ArrayList` | Append-only PostgreSQL table with WORM retention & hash chaining |
| Idempotency | `ConcurrentHashMap` | DB `UNIQUE` constraint + transactional outbox + Kafka consumer dedupe |
| Messaging | `MockMessagingAdapter` | Official WhatsApp Business API / SES / Twilio with approved templates, consent proof, webhooks, DLQ |
| Authorization | Header-based mock role | Spring Security OAuth2/JWT + maker-checker rule (`creatorId != approverId`) |

**Engineering Rules applied today:**
- **Rule 3:** Role authorization enforced in `InvoiceApprovalService`, never in prompts.
- **Rule 4:** `Idempotency-Key` prevents duplicate sends on retries.
- **Rule 5:** Human approval strictly gates irreversible invoice sharing.
- **Rule 8:** Phone numbers masked; zero API keys or secrets in logs.

---

## 11. Real-World Example

During month-end billing, an operator clicks "Share on WhatsApp" twice over flaky office Wi-Fi. Because `InvoiceShareService` enforces `APPROVED` status, checks customer `messagingOptIn`, appends immutable audit events, and caches the result under `invoiceId::idempotencyKey`, the customer receives **one** approved message — and the finance auditor can trace exactly which manager approved it and when.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** List 3 irreversible actions in your domain that must require human approval.
2. **10 min — Architecture:** Trace the state machine (`DRAFT -> APPROVED -> SHARED` and `DRAFT -> REJECTED`).
3. **30–45 min — Coding:** Implement audit repository, approval service, share service, mock adapter, and controller.
4. **10 min — Testing:** Run `InvoiceShareIdempotencyTest` and `InvoiceApprovalControllerTest`.
5. **5–10 min — Notes:** Note how maker-checker (`creatorId != approverId`) strengthens approval controls.

**Assignment:** Add a `createdBy` field on `Invoice` and reject self-approval (`actorId.equals(invoice.createdBy())`) inside `InvoiceApprovalService`.

**Definition of Done:**
- [ ] Approve and reject endpoints enforce `BILLING_APPROVER` role and valid state transitions.
- [ ] Audit trail is append-only (no update/delete methods).
- [ ] `share-preview` renders masked recipient + formatted totals before sending.
- [ ] `MockMessagingAdapter` performs zero live external network calls.
- [ ] Idempotency test verifies `sendCount == 1` across repeated calls with the same key.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Why is `MockMessagingAdapter` safer than immediately integrating WhatsApp/email in an MVP?**
   External sends are irreversible and regulated (consent/opt-in, template approval, rate limits). A clean port lets you test approval gates, audit logs, and idempotency thoroughly before verifying live provider credentials and opt-in records.
2. **How does `Idempotency-Key` work under network retries?**
   The client sends a unique key per logical action. The backend scopes it (`invoiceId::key`), checks whether it has already completed, and returns the cached result without re-running the side effect.
3. **Why should an audit table have no `UPDATE` or `DELETE` methods?**
   An audit trail must be trustworthy evidence of what happened. Immutability prevents tampering and accidental erasure during incident investigations.
4. **What is maker-checker approval and why does billing need it?**
   The person (or AI agent) who drafts an invoice cannot be the same person who approves it for dispatch, preventing insider fraud and catching human mistakes.
5. **Why check `customer.messagingOptIn()` in the share service even if the UI already hides the button?**
   UI checks are convenience only; any caller hitting the REST API directly (or an agent tool) would bypass the UI. Backend enforcement is the true compliance boundary.
