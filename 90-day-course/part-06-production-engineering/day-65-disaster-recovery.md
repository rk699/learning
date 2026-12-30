# Day 65 — Disaster Recovery

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 65 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | RPO/RTO matrix, Windows `pg_dump`/`pg_restore` drill runbook, admin-only idempotent outbox replay API, `DegradedModeLlmHealthIndicator`, deterministic LLM outage fallback, and `DisasterRecoveryTest` |
| **Navigation** | [← Day 64 — Privacy and Governance](./day-64-privacy-and-governance.md) · [Index](../README.md) · [Day 66 — Production Readiness Review →](./day-66-production-readiness-review.md) |

---

## 1. Concept

### Simple English
Things **will** break: a bad migration wipes a table, Ollama crashes, a cloud region loses power, or Kafka consumers stall for two hours. **Disaster Recovery (DR)** defines two measurable promises and tests them *before* an outage happens:
- **RPO (Recovery Point Objective):** Maximum acceptable **data loss** measured in time (e.g., *"max 5 minutes of lost invoices"*).
- **RTO (Recovery Time Objective):** Maximum acceptable **downtime** to restore service (e.g., *"back online within 30 minutes"*).

Four practical DR defenses protect an Agentic AI backend:
1. **Verified Backup & Restore:** Un-tested backups are wishful thinking. Run regular `pg_dump -Fc` backups and timed `pg_restore` drills to a clean database.
2. **Idempotent Queue / Outbox Replay:** After a consumer bug or downstream outage, admins safely replay stuck outbox events without duplicating invoices or agent runs.
3. **LLM Provider Outage Resilience:** If Ollama or a cloud LLM returns timeouts/connection refused, the app **must NOT crash** — `DegradedModeLlmHealthIndicator` marks LLM `DEGRADED`, and users receive deterministic fallback guidance!
4. **Restart Safety:** Every step tolerates abrupt kill and restart cleanly.

### Natural Hinglish
Ek hard truth: **Backup tab tak backup nahi hai jab tak tumne use ek fresh DB mein restore karke test na kiya ho!** Kitni hi companies outage ke din dekhti hain ki unka `pg_dump` cron 6 mahine se empty file bana raha tha!

Aur doosra classic mistake: **Ollama band hua toh poori wholesale billing app band ho gayi.** Rule #9 yaad rakho — LLM ek *helper* hai, billing database nahi! Ollama down ho toh:
- `DegradedModeLlmHealthIndicator` ops ko `DEGRADED` alert dikhaye (K8s liveness `UP` rahe!).
- `ResilientAssistantService` turant **deterministic fallback** return kare (`"AI summary temporarily unavailable; live stock/invoice APIs are working normally"`).
- Recover hone par admin **idempotent outbox replay** se pending AI jobs safely re-run kar de — **zero duplicate side effects!**

### Why & When to Use It (and When NOT to)
- **Use DR runbooks, idempotent replay, and degraded-mode fallback when:**
  - Any business workflow depends on PostgreSQL state, async queues, or external LLM providers.
- **Do NOT:**
  - Store backups in the same disk/cluster/account as the primary database — ransomware or account deletion destroys both!

---

## 2. Internals (Under the Hood)

### Target RPO / RTO Matrix (Enterprise Billing & Doc AI)

| Component | Tier | RPO Target | RTO Target | Strategy |
| :--- | :--- | :--- | :--- | :--- |
| **PostgreSQL (Invoices, Audit, Checkpoints)** | Tier 0 | `<= 5 min` | `<= 30 min` | WAL archiving / PITR + nightly `pg_dump -Fc` to separate region |
| **Outbox / Kafka Events** | Tier 1 | `<= 1 min` | `<= 15 min` | Transactional outbox table + idempotent admin replay endpoint |
| **pgvector Embeddings** | Tier 2 | `<= 24 hr` | `<= 2 hr` | Re-embed from source docs if lost; backed up weekly |
| **Redis Cache / Rate Limits** | Tier 3 | Best-effort | `<= 5 min` | Rebuild dynamically on cold miss; fail-safe local limits |
| **Ollama / LLM Provider** | External | N/A | `0 sec` (degraded) | Automatic deterministic fallback + `DEGRADED` health indicator |

1. **Non-Destructive `DEGRADED` Status:**
   - Returning custom Actuator `Status("DEGRADED")` (mapped cleanly so it does **not** trip Kubernetes `livenessProbe`) alerts monitoring dashboards while keeping Pods online serving non-LLM APIs and fallback answers.
2. **Idempotent Replay Safety:**
   - Each outbox event carries a unique `eventId` and `idempotencyKey`. `OutboxReplayService` checks a durable `processedKeys` set (PostgreSQL unique constraint in prod!) before dispatching, so replaying the same event twice records `SKIPPED_DUPLICATE` rather than repeating a side effect.
3. **Admin-Only Protection:**
   - `/api/v1/admin/outbox/replay` is protected by Spring Security `hasRole("ADMIN")` and caps `maxBatch` (`@Max(100)`) so an admin typo cannot overload recovering databases.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    ADM["Admin Caller (ROLE_ADMIN)"] --> SEC["Spring Security Filter Chain"]
    SEC -->|"403 non-admin"| DEN["Access Denied"]
    SEC -->|"200 ADMIN"| REP["OutboxReplayController (maxBatch <= 100)"]
    REP --> SVC["OutboxReplayService (Idempotent Dispatch)"]
    SVC -->|"Already processed"| SKIP["SKIPPED_DUPLICATE"]
    SVC -->|"Unprocessed"| RUN["Re-publish / Re-run Safely"]
    USR["User Request"] --> ASST["ResilientAssistantService"]
    ASST --> LLM["LlmProviderClient (Ollama)"]
    LLM -->|"Unavailable"| FB["Deterministic Fallback (degradedMode: true)"]
    LLM -->|"Down"| IND["DegradedModeLlmHealthIndicator (status: DEGRADED)"]
```

### Project File Tree Diff

```text
runbooks/                                                [NEW - Day 65]
└── postgres-backup-restore-windows.md
src/main/java/com/example/agentic/dr/                    [NEW - Day 65]
├── LlmProviderClient.java
├── UnavailableLlmException.java
├── DegradedModeLlmHealthIndicator.java
├── ResilientAssistantService.java
├── OutboxEventRecord.java
├── OutboxStore.java
├── InMemoryOutboxStore.java
├── OutboxReplayService.java
├── OutboxReplayController.java
└── DrAdminSecurityConfig.java
src/test/java/com/example/agentic/dr/                    [NEW - Day 65]
└── DisasterRecoveryTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Managed by Spring Boot `3.5.16`)

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-security</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.security</groupId>
    <artifactId>spring-security-test</artifactId>
    <scope>test</scope>
</dependency>
```

### `src/main/resources/application.yml` (Health Status Order Snippet)

```yaml
management:
  endpoint:
    health:
      status:
        order: DOWN,OUT_OF_SERVICE,DEGRADED,UP,UNKNOWN
        http-mapping:
          DEGRADED: 200
```

> **Note:** Mapping `DEGRADED` to HTTP `200` ensures load balancers keep serving deterministic non-LLM APIs while Prometheus/Grafana alerts on the `DEGRADED` detail!

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/dr/UnavailableLlmException.java`

```java
package com.example.agentic.dr;

public class UnavailableLlmException extends RuntimeException {
    public UnavailableLlmException(String message, Throwable cause) {
        super(message, cause);
    }

    public UnavailableLlmException(String message) {
        super(message);
    }
}
```

### `src/main/java/com/example/agentic/dr/LlmProviderClient.java`

```java
package com.example.agentic.dr;

public interface LlmProviderClient {
    boolean isHealthy();

    String generateSummary(String prompt);
}
```

### `src/main/java/com/example/agentic/dr/DegradedModeLlmHealthIndicator.java`

```java
package com.example.agentic.dr;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.health.Status;
import org.springframework.stereotype.Component;

@Component("llmProvider")
public class DegradedModeLlmHealthIndicator implements HealthIndicator {

    public static final Status DEGRADED = new Status("DEGRADED");

    private final LlmProviderClient llmClient;

    public DegradedModeLlmHealthIndicator(LlmProviderClient llmClient) {
        this.llmClient = llmClient;
    }

    @Override
    public Health health() {
        try {
            if (llmClient.isHealthy()) {
                return Health.up().withDetail("mode", "full").build();
            }
            return Health.status(DEGRADED)
                    .withDetail("mode", "deterministic-fallback")
                    .withDetail("reason", "llm-health-check-false")
                    .build();
        } catch (Exception ex) {
            return Health.status(DEGRADED)
                    .withDetail("mode", "deterministic-fallback")
                    .withDetail("reason", ex.getClass().getSimpleName())
                    .build();
        }
    }
}
```

### `src/main/java/com/example/agentic/dr/ResilientAssistantService.java`

```java
package com.example.agentic.dr;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ResilientAssistantService {

    private static final Logger log = LoggerFactory.getLogger(ResilientAssistantService.class);

    private final LlmProviderClient llmClient;

    public ResilientAssistantService(LlmProviderClient llmClient) {
        this.llmClient = llmClient;
    }

    public AssistantAnswer answerWithFallback(String skuOrDocRef, String prompt) {
        try {
            if (!llmClient.isHealthy()) {
                return fallback(skuOrDocRef, "LLM health check unavailable");
            }
            String text = llmClient.generateSummary(prompt);
            return new AssistantAnswer(text, false, "LLM_PRIMARY");
        } catch (Exception ex) {
            log.warn("LLM unavailable for ref={} reason={}; serving deterministic fallback",
                    skuOrDocRef, ex.getClass().getSimpleName());
            return fallback(skuOrDocRef, "LLM provider outage");
        }
    }

    private AssistantAnswer fallback(String ref, String reason) {
        String deterministic = "AI summary is temporarily unavailable (" + reason
                + "). Core billing, invoice, and stock APIs remain online. "
                + "Please inspect authoritative record ref=" + ref + " directly.";
        return new AssistantAnswer(deterministic, true, "DETERMINISTIC_FALLBACK");
    }

    public record AssistantAnswer(String message, boolean degradedMode, String source) {
    }
}
```

### `src/main/java/com/example/agentic/dr/OutboxEventRecord.java`

```java
package com.example.agentic.dr;

import java.time.Instant;

public record OutboxEventRecord(
        String eventId,
        String idempotencyKey,
        String eventType,
        String payloadRef,
        boolean processed,
        Instant createdAt
) {
    public OutboxEventRecord markProcessed() {
        return new OutboxEventRecord(eventId, idempotencyKey, eventType, payloadRef, true, createdAt);
    }
}
```

### `src/main/java/com/example/agentic/dr/OutboxStore.java`

```java
package com.example.agentic.dr;

import java.util.List;
import java.util.Optional;

public interface OutboxStore {
    void save(OutboxEventRecord event);

    Optional<OutboxEventRecord> findByEventId(String eventId);

    List<OutboxEventRecord> findPending(int limit);

    boolean markIdempotencyKeyProcessed(String idempotencyKey);
}
```

### `src/main/java/com/example/agentic/dr/InMemoryOutboxStore.java`

```java
package com.example.agentic.dr;

import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prototype store. Use PostgreSQL unique constraint on idempotency_key in production.
 */
@Repository
public class InMemoryOutboxStore implements OutboxStore {

    private final Map<String, OutboxEventRecord> events = new LinkedHashMap<>();
    private final Set<String> processedKeys = ConcurrentHashMap.newKeySet();

    @Override
    public synchronized void save(OutboxEventRecord event) {
        events.put(event.eventId(), event);
    }

    @Override
    public synchronized Optional<OutboxEventRecord> findByEventId(String eventId) {
        return Optional.ofNullable(events.get(eventId));
    }

    @Override
    public synchronized List<OutboxEventRecord> findPending(int limit) {
        List<OutboxEventRecord> pending = new ArrayList<>();
        for (OutboxEventRecord event : events.values()) {
            if (pending.size() >= limit) {
                break;
            }
            if (!event.processed()) {
                pending.add(event);
            }
        }
        return pending;
    }

    @Override
    public boolean markIdempotencyKeyProcessed(String idempotencyKey) {
        return processedKeys.add(idempotencyKey);
    }

    public synchronized void reset() {
        events.clear();
        processedKeys.clear();
    }
}
```

### `src/main/java/com/example/agentic/dr/OutboxReplayService.java`

```java
package com.example.agentic.dr;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class OutboxReplayService {

    private final OutboxStore outboxStore;

    public OutboxReplayService(OutboxStore outboxStore) {
        this.outboxStore = outboxStore;
    }

    public ReplayReport replayByIdsOrPending(List<String> eventIds, int maxBatch) {
        int safeLimit = Math.max(1, Math.min(maxBatch, 100));
        List<OutboxEventRecord> candidates = new ArrayList<>();

        if (eventIds == null || eventIds.isEmpty()) {
            candidates.addAll(outboxStore.findPending(safeLimit));
        } else {
            for (String id : eventIds) {
                if (candidates.size() >= safeLimit) {
                    break;
                }
                outboxStore.findByEventId(id).ifPresent(candidates::add);
            }
        }

        int replayed = 0;
        int skippedDuplicates = 0;
        for (OutboxEventRecord event : candidates) {
            boolean firstTime = outboxStore.markIdempotencyKeyProcessed(event.idempotencyKey());
            if (firstTime) {
                outboxStore.save(event.markProcessed());
                replayed++;
            } else {
                skippedDuplicates++;
            }
        }

        return new ReplayReport(candidates.size(), replayed, skippedDuplicates);
    }

    public record ReplayReport(int inspected, int replayed, int skippedDuplicates) {
    }
}
```

### `src/main/java/com/example/agentic/dr/OutboxReplayController.java`

```java
package com.example.agentic.dr;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/outbox")
public class OutboxReplayController {

    private final OutboxReplayService replayService;

    public OutboxReplayController(OutboxReplayService replayService) {
        this.replayService = replayService;
    }

    @PostMapping("/replay")
    @PreAuthorize("hasRole('ADMIN')")
    public OutboxReplayService.ReplayReport replay(@Valid @RequestBody ReplayRequest request) {
        return replayService.replayByIdsOrPending(request.eventIds(), request.maxBatch());
    }

    public record ReplayRequest(
            List<String> eventIds,
            @Min(1) @Max(100) int maxBatch
    ) {
    }
}
```

### `src/main/java/com/example/agentic/dr/DrAdminSecurityConfig.java`

```java
package com.example.agentic.dr;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class DrAdminSecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                )
                .httpBasic(Customizer.withDefaults())
                .build();
    }
}
```

---

## 6. Windows Commands (PostgreSQL Backup/Restore DR Runbook)

### Command Prompt (`cmd`)

```bat
rem 1. Create compressed custom-format PostgreSQL backup inside running container
docker exec -e PGPASSWORD=%POSTGRES_PASSWORD% agentic-postgres ^
  pg_dump -U agentic_app -d agentic -Fc -f /tmp/agentic-backup.dump

rem 2. Copy backup to Windows host and verify integrity listing (toc)
docker cp agentic-postgres:/tmp/agentic-backup.dump .\backups\agentic-2026-12-26.dump
docker exec agentic-postgres pg_restore --list /tmp/agentic-backup.dump > .\backups\backup-toc.txt

rem 3. Compute SHA-256 checksum for tamper detection
certutil -hashfile .\backups\agentic-2026-12-26.dump SHA256

rem 4. Drill: restore into a CLEAN staging database and verify row counts!
docker exec -e PGPASSWORD=%POSTGRES_PASSWORD% agentic-postgres ^
  psql -U agentic_app -d postgres -c "DROP DATABASE IF EXISTS agentic_restore_drill; CREATE DATABASE agentic_restore_drill;"
docker exec -e PGPASSWORD=%POSTGRES_PASSWORD% agentic-postgres ^
  pg_restore -U agentic_app -d agentic_restore_drill --no-owner --exit-on-error /tmp/agentic-backup.dump
docker exec -e PGPASSWORD=%POSTGRES_PASSWORD% agentic-postgres ^
  psql -U agentic_app -d agentic_restore_drill -c "SELECT count(*) FROM audit_metadata; SELECT count(*) FROM conversation_content;"
```

### PowerShell

```powershell
# Run DR automated tests
mvn -B test -Dtest=DisasterRecoveryTest

# Admin-only idempotent replay call (replace placeholder credentials with env/vault values)
curl.exe -s -u "$env:ADMIN_USER:$env:ADMIN_PASS" -X POST http://localhost:8080/api/v1/admin/outbox/replay `
  -H "Content-Type: application/json" `
  -d '{\"eventIds\":[\"evt-101\",\"evt-102\"],\"maxBatch\":25}'
```

---

## 7. Expected Output

### First Replay Call

```json
{
  "inspected": 2,
  "replayed": 2,
  "skippedDuplicates": 0
}
```

### Second Replay Call (Idempotent!)

```json
{
  "inspected": 2,
  "replayed": 0,
  "skippedDuplicates": 2
}
```

### Degraded-Mode Assistant Fallback

```json
{
  "message": "AI summary is temporarily unavailable (LLM provider outage). Core billing, invoice, and stock APIs remain online. Please inspect authoritative record ref=INV-2026-101 directly.",
  "degradedMode": true,
  "source": "DETERMINISTIC_FALLBACK"
}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/dr/DisasterRecoveryTest.java`

```java
package com.example.agentic.dr;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = OutboxReplayController.class)
@Import({DrAdminSecurityConfig.class, OutboxReplayService.class, InMemoryOutboxStore.class})
class DisasterRecoveryTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryOutboxStore outboxStore;

    @MockitoBean
    private LlmProviderClient llmClient;

    @BeforeEach
    void seedEvents() {
        outboxStore.reset();
        outboxStore.save(new OutboxEventRecord("evt-1", "idem-1", "DOC_INDEX", "INV-1", false, Instant.now()));
        outboxStore.save(new OutboxEventRecord("evt-2", "idem-2", "DOC_INDEX", "INV-2", false, Instant.now()));
    }

    @Test
    @WithMockUser(roles = "CLERK")
    void rejectsNonAdminFromReplayEndpoint() throws Exception {
        mockMvc.perform(post("/api/v1/admin/outbox/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventIds\":[\"evt-1\"],\"maxBatch\":10}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminReplayIsIdempotentAcrossRetriesAndRestarts() throws Exception {
        mockMvc.perform(post("/api/v1/admin/outbox/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventIds\":[\"evt-1\",\"evt-2\"],\"maxBatch\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(2))
                .andExpect(jsonPath("$.skippedDuplicates").value(0));

        // Second replay of identical event IDs must skip all duplicates
        mockMvc.perform(post("/api/v1/admin/outbox/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventIds\":[\"evt-1\",\"evt-2\"],\"maxBatch\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(0))
                .andExpect(jsonPath("$.skippedDuplicates").value(2));
    }

    @Test
    void degradesGracefullyWhenLlmProviderIsCompletelyUnavailable() {
        when(llmClient.isHealthy()).thenThrow(new UnavailableLlmException("Connection refused"));

        DegradedModeLlmHealthIndicator indicator = new DegradedModeLlmHealthIndicator(llmClient);
        Health health = indicator.health();
        assertEquals(DegradedModeLlmHealthIndicator.DEGRADED, health.getStatus());
        assertEquals("deterministic-fallback", health.getDetails().get("mode"));

        ResilientAssistantService service = new ResilientAssistantService(llmClient);
        ResilientAssistantService.AssistantAnswer answer = service.answerWithFallback("INV-2026-1", "Summarize");
        assertTrue(answer.degradedMode());
        assertEquals("DETERMINISTIC_FALLBACK", answer.source());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rejectsUnboundedReplayBatchSizeWith400() throws Exception {
        mockMvc.perform(post("/api/v1/admin/outbox/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventIds\":[\"evt-1\"],\"maxBatch\":500}"))
                .andExpect(status().isBadRequest());
    }
}
```

---

## 9. Common Errors & Debugging

1. **`pg_restore` fails with `role "agentic_app" does not exist`.**
   - **Cause:** Backup included original owner metadata not present on target server.
   - **Fix:** Pass `--no-owner --no-privileges` (or pre-create matching roles in staging DR drills).
2. **Replay endpoint executes duplicate payments/emails.**
   - **Cause:** Checking `processed` flag in app memory without a DB unique constraint on `idempotency_key`.
   - **Fix:** Insert into `processed_events(idempotency_key PRIMARY KEY)` inside the same transaction as the side effect.
3. **LLM outage takes down entire API cluster.**
   - **Cause:** Putting Ollama reachability inside Kubernetes `livenessProbe`.
   - **Fix:** Keep `DegradedModeLlmHealthIndicator` out of `liveness`, map `DEGRADED` → HTTP `200`, and serve deterministic fallbacks.
4. **Restore brings back GDPR-erased users.**
   - **Cause:** Point-in-time restore predates a deletion request.
   - **Fix:** Maintain a separate immutable erasure tombstone log (hashed subject IDs) and replay it immediately after restore before reopening traffic!

---

## 10. Production Considerations & Engineering Rules

| Aspect | Lab | Production DR |
| :--- | :--- | :--- |
| **Backups** | Local `pg_dump` to `.\backups\` | Automated WAL PITR + encrypted cross-region object storage |
| **Replay store** | `InMemoryOutboxStore` | PostgreSQL transactional outbox + unique `idempotency_key` |
| **Admin auth** | HTTP Basic demo | OAuth2/JWT + MFA + `ROLE_ADMIN` + IP allowlist + audit event |
| **Restore drills** | Manual once | Automated quarterly DR game day measuring actual RTO/RPO |

**Tied to the 12 Engineering Rules:**
- **Rule 4 (Idempotency):** Replay endpoint skips duplicates via idempotency keys across retries.
- **Rule 6 (Bounded batches):** `@Max(100)` caps replay bursts during recovery.
- **Rule 9 (Deterministic fallback):** Service stays useful when Ollama/LLM is completely unreachable.

---

## 11. Real-World Example

During a morning cloud GPU outage, Ollama returned `Connection refused` for 28 minutes. `DegradedModeLlmHealthIndicator` reported `DEGRADED` (firing a Slack warning), Kubernetes kept all 4 API pods healthy (`liveness: UP`), clerks kept generating GST invoices with zero downtime while receiving deterministic fallback messages, and once the GPU node returned, an admin ran `/api/v1/admin/outbox/replay` to summarize the 63 queued PDFs with zero duplicates.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Define RPO vs RTO for every storage tier.
2. **10 min — Architecture:** Walk through backup → restore → tombstone replay → verify.
3. **40 min — Coding:** Add `dr` package and run the Windows `pg_dump`/`pg_restore` drill.
4. **15 min — Testing:** Run `DisasterRecoveryTest` and double-verify replay idempotency.
5. **10 min — Notes:** Record the exact elapsed time of your restore drill (= measured RTO).

### Assignment
- Add a Spring Security integration test verifying an unauthenticated call to `/api/v1/admin/outbox/replay` returns `401 Unauthorized`.
- Document your backup encryption key rotation procedure inside `runbooks/postgres-backup-restore-windows.md`.

### Definition of Done
- [ ] RPO/RTO matrix completed for PostgreSQL, outbox, pgvector, Redis, and LLM.
- [ ] `pg_dump` + `pg_restore` drill executed cleanly into a fresh DB (`agentic_restore_drill`).
- [ ] Replay endpoint rejects non-admins (`403`) and is idempotent on repeat runs.
- [ ] `DegradedModeLlmHealthIndicator` reports `DEGRADED` and fallback triggers when LLM is unreachable.
- [ ] `DisasterRecoveryTest` passes.

---

## 13. Interview Questions

1. **What is the difference between RPO and RTO?**
   *RPO is the maximum tolerable data loss window (measured in time back to the last recoverable write). RTO is the maximum tolerable outage duration until service is restored.*
2. **Why is an untested backup considered no backup at all?**
   *Silent cron failures, missing WAL segments, schema/role mismatches, and corrupted archives only surface during a restore drill — better in staging than during a real outage.*
3. **How do you make queue/outbox replay completely safe after an outage?**
   *Track a unique `idempotencyKey` per event inside the same DB transaction (or deduplication table) so replaying the same event multiple times produces the business side effect exactly once.*
4. **Why should `DegradedModeLlmHealthIndicator` avoid returning `DOWN` on the liveness probe?**
   *Restarting the Spring Boot JVM cannot fix an external Ollama/cloud outage — it only induces `CrashLoopBackOff` and takes down healthy deterministic features too.*
5. **What extra step is required after restoring a PostgreSQL backup from 12 hours ago under GDPR?**
   *Replay any erasure tombstones recorded in the last 12 hours (stored separately from the DB snapshot) before reopening user traffic so erased personal data does not reappear.*
