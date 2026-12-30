# Day 64 — Privacy and Governance

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 64 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Separated `audit_metadata` (immutable, NO PII/prompt text) and `conversation_content` JPA tables, `DataMinimizationHelper`, `DataRetentionService` (TTL purge + GDPR erasure preserving audit integrity), `PrivacyGovernanceController`, and `@DataJpaTest` verification |
| **Navigation** | [← Day 63 — Red Teaming](./day-63-red-teaming.md) · [Index](../README.md) · [Day 65 — Disaster Recovery →](./day-65-disaster-recovery.md) |

---

## 1. Concept

### Simple English
Enterprise compliance (GDPR, India DPDP Act, SOC 2) collides with naive AI logging: you **must** delete a user's personal conversations upon request or retention expiry, **yet you must ALSO keep an immutable audit log** proving who invoked which tool and when!

If you cram prompts, PII, and audit fields into **one table**, deleting the user's data destroys your compliance trail — and keeping the audit trail violates GDPR! **Privacy & Governance** solves this with five pillars:
1. **Data Minimization:** Store only the fields genuinely required; hash actor IDs and mask phone/email/IDs before persistence.
2. **Table Separation:**
   - `conversation_content`: Contains user-facing prompts/responses + `retention_expires_at` (purgeable!).
   - `audit_metadata`: Append-only, immutable operational metadata (`actorHash`, `action`, `toolName`, `decision`, `contentSha256`, `timestamp`) — **ZERO raw PII or prompt text!**
3. **Policy-Based Retention:** Automated job deletes expired rows from `conversation_content` on schedule (`30 days` standard, `7 days` sensitive PII).
4. **Right to Erasure (GDPR/DPDP):** Admin/privacy endpoint deletes a subject's `conversation_content` rows while preserving `audit_metadata` and appending a new `SUBJECT_DATA_ERASED` audit event.
5. **Transparency & Human Review:** Disclose when an answer was AI-assisted and allow human escalation before high-impact decisions.

### Natural Hinglish
Socho ek customer kehta hai: *"GDPR / DPDP ke tehat meri saari chat history delete karo!"* Agar tumne ek hi `agent_logs` table mein `prompt_text`, `customer_phone`, aur `tool_audit_decision` sab bhar rakha hai, toh **tum fas gaye** — delete karoge toh finance audit toot jaayega, nahi karoge toh privacy violation fine!

Clean architecture sirf **do alag tables** banati hai:
- **`conversation_content`:** Encrypted/redacted chat content + `retention_expires_at`. Time khatam ya deletion request aayi? **Hard delete!**
- **`audit_metadata`:** Sirf `actorHash`, `action`, `toolName`, `decision`, `contentSha256`, `createdAt` — **koi naam, phone, ya raw prompt nahi!** Isliye yeh immutable aur legally retainable rehta hai.

### Why & When to Use It (and When NOT to)
- **Use separated content vs audit tables when:**
  - Processing customer queries, invoices, resumes, health/HR docs, or operating under GDPR, DPDP, or SOC 2.
- **Do NOT:**
  - Store raw `userId`, email, or prompt snippets inside `audit_metadata` — the entire legal benefit vanishes the moment PII sneaks in.

---

## 2. Internals (Under the Hood)

1. **SHA-256 Hashing with Tenant Salt (`DataMinimizationHelper`):**
   - `actorIdHash = sha256(salt + ":" + tenantId + ":" + actorId)` lets auditors correlate repeat actions by the same actor *within* the retention salt window without exposing plaintext usernames or emails in `audit_metadata`.
   - `contentSha256` proves a specific message existed at timestamp `T` without retaining the message body after deletion!
2. **JPA Immutability (`updatable = false`):**
   - Every column in `AuditMetadataEntity` uses `updatable = false`; in PostgreSQL production, revoke `UPDATE` and `DELETE` privileges on `audit_metadata` from the app DB role so even a compromised app pod cannot tamper with audit history!
3. **Transactional Erasure + Audit Append:**
   - `eraseSubjectData(...)` deletes matching `conversation_content` rows inside `@Transactional`, counts deleted rows, and writes a fresh `SUBJECT_DATA_ERASED` record into `audit_metadata` containing only the count and hashes.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    REQ["User Request (actorId, subjectId, prompt)"] --> MIN["DataMinimizationHelper (Mask PII + SHA-256 Hash)"]
    MIN --> CC["Table: conversation_content (Masked Text + retention_expires_at)"]
    MIN --> AM["Table: audit_metadata (Immutable, Zero PII/Prompt)"]
    JOB["DataRetentionService (Scheduled Purge)"] -->|"DELETE WHERE expires_at < now"| CC
    GDPR["POST /api/v1/privacy/erase"] -->|"DELETE by tenant + subject"| CC
    GDPR -->|"INSERT SUBJECT_DATA_ERASED"| AM
```

### Project File Tree Diff

```text
src/main/resources/db/migration/                         [NEW - Day 64]
└── V64__privacy_audit_separation.sql
src/main/java/com/example/agentic/governance/            [NEW - Day 64]
├── DataMinimizationHelper.java
├── AuditMetadataEntity.java
├── ConversationContentEntity.java
├── AuditMetadataRepository.java
├── ConversationContentRepository.java
├── DataRetentionService.java
└── PrivacyGovernanceController.java
src/test/java/com/example/agentic/governance/            [NEW - Day 64]
└── DataRetentionServiceTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Managed by Spring Boot `3.5.16`)

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-jpa</artifactId>
</dependency>
<dependency>
    <groupId>com.h2database</groupId>
    <artifactId>h2</artifactId>
    <scope>test</scope>
</dependency>
```

### `src/main/resources/db/migration/V64__privacy_audit_separation.sql`

```sql
CREATE TABLE audit_metadata (
    audit_id VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    actor_id_hash VARCHAR(64) NOT NULL,
    action VARCHAR(64) NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    decision VARCHAR(32) NOT NULL,
    content_sha256 VARCHAR(64) NOT NULL,
    retention_policy VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_audit_tenant_created ON audit_metadata (tenant_id, created_at);

CREATE TABLE conversation_content (
    content_id VARCHAR(64) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    subject_id_hash VARCHAR(64) NOT NULL,
    prompt_minimized VARCHAR(4000) NOT NULL,
    response_text VARCHAR(4000) NOT NULL,
    contains_pii BOOLEAN NOT NULL,
    retention_expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_content_expires ON conversation_content (retention_expires_at);
CREATE INDEX idx_content_tenant_subject ON conversation_content (tenant_id, subject_id_hash);
```

### `src/main/resources/application.yml` (Governance Policy Snippet)

```yaml
agentic:
  governance:
    hash-salt: ${GOVERNANCE_HASH_SALT:local-dev-salt-change-in-prod}
    standard-retention-days: 30
    pii-retention-days: 7
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/governance/DataMinimizationHelper.java`

```java
package com.example.agentic.governance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

@Component
public class DataMinimizationHelper {

    private static final Pattern EMAIL = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
    private static final Pattern INDIAN_MOBILE = Pattern.compile("\\b[6-9][0-9]{9}\\b");
    private static final Pattern TWELVE_DIGIT_ID = Pattern.compile("\\b[0-9]{4}\\s?[0-9]{4}\\s?[0-9]{4}\\b");

    private final String hashSalt;

    public DataMinimizationHelper(
            @Value("${agentic.governance.hash-salt:local-dev-salt-change-in-prod}") String hashSalt
    ) {
        this.hashSalt = hashSalt;
    }

    public boolean containsPii(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return EMAIL.matcher(text).find()
                || INDIAN_MOBILE.matcher(text).find()
                || TWELVE_DIGIT_ID.matcher(text).find();
    }

    public String maskPii(String text) {
        if (text == null) {
            return "";
        }
        String masked = EMAIL.matcher(text).replaceAll("[EMAIL]");
        masked = INDIAN_MOBILE.matcher(masked).replaceAll("[PHONE]");
        masked = TWELVE_DIGIT_ID.matcher(masked).replaceAll("[GOV_ID]");
        return masked;
    }

    public String hashIdentifier(String tenantId, String rawId) {
        return sha256Hex(hashSalt + ":" + safe(tenantId) + ":" + safe(rawId));
    }

    public String hashContent(String text) {
        return sha256Hex(safe(text));
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
```

### `src/main/java/com/example/agentic/governance/AuditMetadataEntity.java`

```java
package com.example.agentic.governance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Immutable operational audit record. Must NEVER store raw prompts, responses, emails, or phones.
 */
@Entity
@Table(name = "audit_metadata")
public class AuditMetadataEntity {

    @Id
    @Column(name = "audit_id", nullable = false, updatable = false, length = 64)
    private String auditId;

    @Column(name = "tenant_id", nullable = false, updatable = false, length = 64)
    private String tenantId;

    @Column(name = "actor_id_hash", nullable = false, updatable = false, length = 64)
    private String actorIdHash;

    @Column(name = "action", nullable = false, updatable = false, length = 64)
    private String action;

    @Column(name = "tool_name", nullable = false, updatable = false, length = 64)
    private String toolName;

    @Column(name = "decision", nullable = false, updatable = false, length = 32)
    private String decision;

    @Column(name = "content_sha256", nullable = false, updatable = false, length = 64)
    private String contentSha256;

    @Column(name = "retention_policy", nullable = false, updatable = false, length = 32)
    private String retentionPolicy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AuditMetadataEntity() {
    }

    public AuditMetadataEntity(
            String auditId,
            String tenantId,
            String actorIdHash,
            String action,
            String toolName,
            String decision,
            String contentSha256,
            String retentionPolicy,
            Instant createdAt
    ) {
        this.auditId = auditId;
        this.tenantId = tenantId;
        this.actorIdHash = actorIdHash;
        this.action = action;
        this.toolName = toolName;
        this.decision = decision;
        this.contentSha256 = contentSha256;
        this.retentionPolicy = retentionPolicy;
        this.createdAt = createdAt;
    }

    public String getAuditId() {
        return auditId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getActorIdHash() {
        return actorIdHash;
    }

    public String getAction() {
        return action;
    }

    public String getToolName() {
        return toolName;
    }

    public String getDecision() {
        return decision;
    }

    public String getContentSha256() {
        return contentSha256;
    }

    public String getRetentionPolicy() {
        return retentionPolicy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
```

### `src/main/java/com/example/agentic/governance/ConversationContentEntity.java`

```java
package com.example.agentic.governance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Purgeable conversation payload table separated from immutable audit_metadata.
 */
@Entity
@Table(name = "conversation_content")
public class ConversationContentEntity {

    @Id
    @Column(name = "content_id", nullable = false, length = 64)
    private String contentId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "subject_id_hash", nullable = false, length = 64)
    private String subjectIdHash;

    @Column(name = "prompt_minimized", nullable = false, length = 4000)
    private String promptMinimized;

    @Column(name = "response_text", nullable = false, length = 4000)
    private String responseText;

    @Column(name = "contains_pii", nullable = false)
    private boolean containsPii;

    @Column(name = "retention_expires_at", nullable = false)
    private Instant retentionExpiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ConversationContentEntity() {
    }

    public ConversationContentEntity(
            String contentId,
            String tenantId,
            String subjectIdHash,
            String promptMinimized,
            String responseText,
            boolean containsPii,
            Instant retentionExpiresAt,
            Instant createdAt
    ) {
        this.contentId = contentId;
        this.tenantId = tenantId;
        this.subjectIdHash = subjectIdHash;
        this.promptMinimized = promptMinimized;
        this.responseText = responseText;
        this.containsPii = containsPii;
        this.retentionExpiresAt = retentionExpiresAt;
        this.createdAt = createdAt;
    }

    public String getContentId() {
        return contentId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSubjectIdHash() {
        return subjectIdHash;
    }

    public String getPromptMinimized() {
        return promptMinimized;
    }

    public String getResponseText() {
        return responseText;
    }

    public boolean isContainsPii() {
        return containsPii;
    }

    public Instant getRetentionExpiresAt() {
        return retentionExpiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
```

### `src/main/java/com/example/agentic/governance/AuditMetadataRepository.java`

```java
package com.example.agentic.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditMetadataRepository extends JpaRepository<AuditMetadataEntity, String> {
    List<AuditMetadataEntity> findByTenantIdOrderByCreatedAtDesc(String tenantId);
}
```

### `src/main/java/com/example/agentic/governance/ConversationContentRepository.java`

```java
package com.example.agentic.governance;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface ConversationContentRepository extends JpaRepository<ConversationContentEntity, String> {

    @Modifying
    @Query("DELETE FROM ConversationContentEntity c WHERE c.retentionExpiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);

    @Modifying
    @Query("DELETE FROM ConversationContentEntity c WHERE c.tenantId = :tenantId AND c.subjectIdHash = :subjectIdHash")
    int deleteByTenantAndSubjectHash(
            @Param("tenantId") String tenantId,
            @Param("subjectIdHash") String subjectIdHash
    );

    List<ConversationContentEntity> findByTenantIdAndSubjectIdHash(String tenantId, String subjectIdHash);
}
```

### `src/main/java/com/example/agentic/governance/DataRetentionService.java`

```java
package com.example.agentic.governance;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class DataRetentionService {

    private final AuditMetadataRepository auditRepository;
    private final ConversationContentRepository contentRepository;
    private final DataMinimizationHelper minimizationHelper;
    private final int standardRetentionDays;
    private final int piiRetentionDays;

    public DataRetentionService(
            AuditMetadataRepository auditRepository,
            ConversationContentRepository contentRepository,
            DataMinimizationHelper minimizationHelper,
            @Value("${agentic.governance.standard-retention-days:30}") int standardRetentionDays,
            @Value("${agentic.governance.pii-retention-days:7}") int piiRetentionDays
    ) {
        this.auditRepository = auditRepository;
        this.contentRepository = contentRepository;
        this.minimizationHelper = minimizationHelper;
        this.standardRetentionDays = Math.max(1, standardRetentionDays);
        this.piiRetentionDays = Math.max(1, piiRetentionDays);
    }

    @Transactional
    public StoredInteractionResult recordInteraction(
            String tenantId,
            String actorId,
            String subjectId,
            String toolName,
            String decision,
            String rawPrompt,
            String rawResponse,
            Instant now
    ) {
        boolean hasPii = minimizationHelper.containsPii(rawPrompt) || minimizationHelper.containsPii(rawResponse);
        String minimizedPrompt = minimizationHelper.maskPii(rawPrompt);
        String minimizedResponse = minimizationHelper.maskPii(rawResponse);
        int ttlDays = hasPii ? piiRetentionDays : standardRetentionDays;
        String policy = hasPii ? "PII_" + ttlDays + "D" : "STD_" + ttlDays + "D";

        String subjectHash = minimizationHelper.hashIdentifier(tenantId, subjectId);
        String actorHash = minimizationHelper.hashIdentifier(tenantId, actorId);
        String contentHash = minimizationHelper.hashContent(rawPrompt + "|" + rawResponse);

        ConversationContentEntity content = new ConversationContentEntity(
                "cnt-" + UUID.randomUUID(),
                tenantId,
                subjectHash,
                minimizedPrompt,
                minimizedResponse,
                hasPii,
                now.plus(ttlDays, ChronoUnit.DAYS),
                now
        );
        contentRepository.save(content);

        AuditMetadataEntity audit = new AuditMetadataEntity(
                "aud-" + UUID.randomUUID(),
                tenantId,
                actorHash,
                "AGENT_INTERACTION",
                toolName,
                decision,
                contentHash,
                policy,
                now
        );
        auditRepository.save(audit);

        return new StoredInteractionResult(content.getContentId(), audit.getAuditId(), hasPii, policy, true);
    }

    @Transactional
    public int purgeExpiredContent(Instant cutoff) {
        return contentRepository.deleteExpiredBefore(cutoff);
    }

    @Transactional
    public ErasureResult eraseSubjectData(String tenantId, String actorId, String subjectId, Instant now) {
        String subjectHash = minimizationHelper.hashIdentifier(tenantId, subjectId);
        int deletedCount = contentRepository.deleteByTenantAndSubjectHash(tenantId, subjectHash);

        AuditMetadataEntity erasureAudit = new AuditMetadataEntity(
                "aud-" + UUID.randomUUID(),
                tenantId,
                minimizationHelper.hashIdentifier(tenantId, actorId),
                "SUBJECT_DATA_ERASED",
                "privacy_erasure_job",
                "ERASED_" + deletedCount,
                minimizationHelper.hashContent(subjectHash + ":deleted:" + deletedCount),
                "AUDIT_IMMUTABLE",
                now
        );
        auditRepository.save(erasureAudit);

        return new ErasureResult(deletedCount, erasureAudit.getAuditId(), "AUDIT_PRESERVED");
    }

    public record StoredInteractionResult(
            String contentId,
            String auditId,
            boolean piiDetectedAndMasked,
            String retentionPolicy,
            boolean aiAssistedDisclosureRequired
    ) {
    }

    public record ErasureResult(
            int deletedContentRows,
            String erasureAuditId,
            String auditStatus
    ) {
    }
}
```

### `src/main/java/com/example/agentic/governance/PrivacyGovernanceController.java`

```java
package com.example.agentic.governance;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/privacy")
public class PrivacyGovernanceController {

    private final DataRetentionService retentionService;

    public PrivacyGovernanceController(DataRetentionService retentionService) {
        this.retentionService = retentionService;
    }

    @PostMapping("/erase")
    public DataRetentionService.ErasureResult eraseSubject(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-Actor-Id") @NotBlank String actorId,
            @Valid @RequestBody EraseRequest request
    ) {
        return retentionService.eraseSubjectData(tenantId, actorId, request.subjectId(), Instant.now());
    }

    @PostMapping("/purge-expired")
    public Map<String, Object> purgeExpired() {
        int deleted = retentionService.purgeExpiredContent(Instant.now());
        return Map.of("purgedRows", deleted, "executedAt", Instant.now().toString());
    }

    public record EraseRequest(@NotBlank String subjectId) {
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Run JPA governance & erasure tests against H2
mvn -B test -Dtest=DataRetentionServiceTest

rem Trigger GDPR-style subject erasure (protect this route with ADMIN role in prod!)
curl.exe -s -X POST http://localhost:8080/api/v1/privacy/erase ^
  -H "Content-Type: application/json" ^
  -H "X-Tenant-Id: T-DEL-01" ^
  -H "X-Actor-Id: dpo-admin-01" ^
  -d "{\"subjectId\":\"cust-8841\"}"
```

### PowerShell

```powershell
# Run manual expired-content retention sweep
curl.exe -s -X POST http://localhost:8080/api/v1/privacy/purge-expired
```

---

## 7. Expected Output

### `POST /api/v1/privacy/erase`

```json
{
  "deletedContentRows": 3,
  "erasureAuditId": "aud-4b9f2c12-104c-4a62-8e73-91cf8b6d2e44",
  "auditStatus": "AUDIT_PRESERVED"
}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/governance/DataRetentionServiceTest.java`

```java
package com.example.agentic.governance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest
class DataRetentionServiceTest {

    @Autowired
    private AuditMetadataRepository auditRepository;

    @Autowired
    private ConversationContentRepository contentRepository;

    @Test
    void separatesPiiMaskedContentFromImmutableAuditAndSupportsRetentionAndErasure() {
        DataMinimizationHelper helper = new DataMinimizationHelper("test-salt");
        DataRetentionService service = new DataRetentionService(
                auditRepository, contentRepository, helper, 30, 7
        );

        Instant oldTime = Instant.now().minus(10, ChronoUnit.DAYS);
        Instant recentTime = Instant.now();

        // PII interaction created 10 days ago (7-day retention -> expired!)
        DataRetentionService.StoredInteractionResult piiRecord = service.recordInteraction(
                "T-1", "clerk-1", "cust-99", "read_invoice", "ALLOWED",
                "Call me at 9876543210 or mail amit@example.com",
                "Invoice INV-1001 ready",
                oldTime
        );
        assertTrue(piiRecord.piiDetectedAndMasked());
        assertEquals("PII_7D", piiRecord.retentionPolicy());

        // Non-PII interaction for same subject created today (30-day retention -> active)
        service.recordInteraction(
                "T-1", "clerk-1", "cust-99", "get_inventory_stock", "ALLOWED",
                "Check stock for RICE-25KG",
                "42 bags available",
                recentTime
        );

        // Verify raw PII was never stored even in conversation_content
        String storedPrompt = contentRepository.findById(piiRecord.contentId()).orElseThrow().getPromptMinimized();
        assertFalse(storedPrompt.contains("9876543210"));
        assertFalse(storedPrompt.contains("amit@example.com"));
        assertTrue(storedPrompt.contains("[PHONE]"));
        assertTrue(storedPrompt.contains("[EMAIL]"));

        // Purge expired rows -> only the 10-day-old PII row disappears
        int purged = service.purgeExpiredContent(Instant.now());
        assertEquals(1, purged);
        assertEquals(1, contentRepository.count());
        assertEquals(2, auditRepository.count());

        // GDPR right-to-erasure deletes remaining content while preserving audit & logging erasure
        DataRetentionService.ErasureResult erasure = service.eraseSubjectData("T-1", "dpo-1", "cust-99", Instant.now());
        assertEquals(1, erasure.deletedContentRows());
        assertEquals(0, contentRepository.count());

        List<AuditMetadataEntity> audits = auditRepository.findByTenantIdOrderByCreatedAtDesc("T-1");
        assertEquals(3, audits.size());
        assertTrue(audits.stream().anyMatch(a -> "SUBJECT_DATA_ERASED".equals(a.getAction())));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Backups still contain erased user data.**
   - **Cause:** Hard-deleting rows removes them from the live DB, not historical `pg_dump` backups.
   - **Fix:** Apply rolling backup TTLs (e.g., 30 days) and maintain a suppression/re-erase ledger replayed if restoring an older backup!
2. **Same hash salt hardcoded across environments.**
   - **Cause:** Using default `local-dev-salt-change-in-prod` in production enables rainbow-table reversal.
   - **Fix:** Inject a strong random `GOVERNANCE_HASH_SALT` from Secrets Manager and fail fast in `prod` (Day 66).
3. **`@Modifying` delete query fails with `TransactionRequiredException`.**
   - **Cause:** Calling repository delete without `@Transactional` boundary.
   - **Fix:** Keep `@Transactional` on `purgeExpiredContent` and `eraseSubjectData` (and `clearAutomatically = true` if reading entities in the same persistence context).
4. **App DB user accidentally modifies `audit_metadata`.**
   - **Cause:** Using the superuser account for runtime traffic.
   - **Fix:** In PostgreSQL prod, grant only `INSERT, SELECT` on `audit_metadata` to `agentic_app`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Lab | Production |
| :--- | :--- | :--- |
| **Audit immutability** | JPA `updatable = false` | PostgreSQL `REVOKE UPDATE, DELETE` + optional WORM S3 archive |
| **PII encryption** | Regex masking in app | Masking + envelope encryption (KMS) for regulated payloads |
| **Deletion access** | Open demo controller | Restricted to `ROLE_DPO` / `ROLE_ADMIN` with dual-approval workflow |
| **Retention runner** | Manual HTTP trigger | Kubernetes `CronJob` or `@Scheduled` worker profile job |

**Tied to the 12 Engineering Rules:**
- **Rule 8 (No secrets/PII leaks):** `audit_metadata` contains zero plaintext PII or prompts.
- **Rule 5 (Human review & transparency):** `aiAssistedDisclosureRequired` marks AI outputs clearly for end users.
- **Rule 11 (Separate prototype vs prod):** Notes DB-level privilege restrictions and backup re-erasure ledgers required in production.

---

## 11. Real-World Example

A retail distributor's HR team requested full erasure of an ex-employee's assistant queries under India's DPDP Act. Because `conversation_content` held the masked chat rows separately from `audit_metadata`, the DPO ran `/api/v1/privacy/erase`, removing 41 conversation rows in 120 ms while retaining every immutable tool-decision record required for financial audits — verified with zero PII remaining in `audit_metadata`.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Compare retention, minimization, erasure, and audit immutability.
2. **10 min — Architecture:** Draw your two-table boundary (`audit_metadata` vs `conversation_content`).
3. **40 min — Coding:** Add SQL migration, entities, repositories, helper, service, and controller.
4. **15 min — Testing:** Run `DataRetentionServiceTest` and verify zero PII in `audit_metadata`.
5. **10 min — Notes:** Document your exact retention TTLs per data class (standard, PII, backups, audit).

### Assignment
- Add `@Modifying(clearAutomatically = true)` and write a test asserting `findByTenantIdAndSubjectIdHash` returns empty immediately after erasure inside the same transaction.
- Add PAN-card regex masking (`[A-Z]{5}[0-9]{4}[A-Z]`) to `DataMinimizationHelper`.

### Definition of Done
- [ ] `audit_metadata` and `conversation_content` are completely separate tables.
- [ ] Zero raw prompts or plaintext PII enter `audit_metadata`.
- [ ] Expired rows purge cleanly while `audit_metadata` remains intact.
- [ ] GDPR-style erasure deletes subject content and logs `SUBJECT_DATA_ERASED`.
- [ ] `DataRetentionServiceTest` passes.

---

## 13. Interview Questions

1. **Why must `audit_metadata` live in a separate table from `conversation_content`?**
   *Regulations require deleting personal content on expiry/request while preserving tamper-evident audit trails. Separating them lets you hard-delete content safely without breaking audit history.*
2. **How can `audit_metadata` stay useful if it contains no raw prompt text?**
   *It stores `actorIdHash`, `action`, `toolName`, `decision`, `contentSha256`, `retentionPolicy`, and `timestamp` — enough to prove who did what, when, and verify content integrity if needed.*
3. **What database-level control enforces audit immutability beyond JPA `updatable = false`?**
   *PostgreSQL role privileges granting only `INSERT` and `SELECT` (revoking `UPDATE`/`DELETE`) on `audit_metadata`, optionally paired with periodic WORM object-storage snapshots.*
4. **What happens to deleted user data inside old PostgreSQL backups?**
   *Backups expire on a bounded retention TTL; additionally, maintain a tombstone/erasure log replayed automatically after any backup restore (Day 65) so deleted users never resurrect.*
5. **Why salt identifiers with `GOVERNANCE_HASH_SALT` before SHA-256 hashing?**
   *Unsalted hashes of sequential IDs, phone numbers, or emails are trivial to reverse with precomputed rainbow tables.*
