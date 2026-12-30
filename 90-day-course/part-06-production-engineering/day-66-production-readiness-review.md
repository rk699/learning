# Day 66 — Production Readiness Review

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 66 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Scored PRR checklist (100 points), SLO/SLI/Error Budget math table, complete before/after Java 17 remediations for the top 3 production risks, and `ProductionReadinessFixesTest` |
| **Navigation** | [← Day 65 — Disaster Recovery](./day-65-disaster-recovery.md) · [Index](../README.md) · [Day 67 — Multi-Agent Supervisor →](../part-07-advanced-agent-patterns/day-67-multi-agent-supervisor.md) |

---

## 1. Concept

### Simple English
Before handing real customers and revenue to a service, senior backend teams hold a **Production Readiness Review (PRR)** — an objective, evidence-based launch gate covering six dimensions: **Reliability, Security, Maintainability, Scalability, Cost, and Observability/SLOs**.

Instead of *"I think it's ready,"* a PRR scores every control against real evidence (`mvn verify`, K8s manifests, restore drill logs, alert rules) and defines:
- **SLI (Service Level Indicator):** Quantitative measurement (e.g., *percentage of non-5xx API requests*).
- **SLO (Service Level Objective):** Target over a rolling window (e.g., *99.9% availability over 30 days*).
- **Error Budget:** `100% − SLO` — the exact amount of allowable failure before feature launches freeze and engineering focuses purely on reliability!

### Natural Hinglish
Launch se ek din pehle sab excited hote hain — *"bas deploy kar do, baad mein dekhenge!"* **Production Readiness Review (PRR)** woh senior-engineer brake hai jo real outages rokta hai.

Hum sirf checklist tick nahi karte — har item ka **proof** dekhte hain:
- **Score ≥ 85 / 100** aur **ZERO P0 blockers** → **GO LIVE**!
- **Error budget math:** `99.9%` availability ka matlab 30 din mein sirf **43.2 minutes** downtime budget — agar 1 hi outage ne 35 minutes kha liye, toh feature releases pause karke pehle reliability fix karo!

Aaj hum apne 90-day repo ke **top 3 real production risks** ko actual Before/After Java 17 code ke saath fix bhi karenge:
1. Unbounded payload & concurrency → `BoundedAssistantService` (`Semaphore` + char cap + timeout).
2. Missing startup fail-fast secret validation → `FailFastProdSecretsValidator`.
3. Missing tool-level audit & correlation ID propagation → `AuditedCorrelatedToolExecutor`.

### Why & When to Use It (and When NOT to)
- **Run a PRR before:**
  - First customer launch, major architecture shifts, adding write/money-moving tools, or onboarding enterprise tenants.
- **Do NOT:**
  - Turn PRR into a rubber-stamp meeting without concrete evidence (tests, dashboards, drill timings) — every checkbox must link to a file, test, or command output.

---

## 2. Internals (Under the Hood)

### Scored Production Readiness Review (PRR) Checklist — 100 Points

**Launch Gate:** Total Score **`>= 85 / 100`** AND **zero P0 items failing**.

| Domain | Max | P0/P1 | Checklist Item & Evidence (Days 57–65) | Score Guide |
| :--- | :---: | :---: | :--- | :--- |
| **Reliability** | 25 | P0 | Profile split (`api`/`worker`), graceful shutdown, `preStop` + 45s grace (Days 57, 59) | 8 |
| | | P0 | Liveness decoupled from DB/LLM; `DegradedModeLlmHealthIndicator` + fallback (Days 59, 65) | 7 |
| | | P0 | Verified `pg_dump`/`pg_restore` drill + idempotent outbox replay (Day 65) | 6 |
| | | P1 | Bounded concurrency, timeouts, payload limits (Day 66 Risk #1) | 4 |
| **Security** | 25 | P0 | Non-root container (`UID 10001`), read-only FS, OWASP + Trivy CI scans (Days 58, 60) | 7 |
| | | P0 | Fail-fast prod secret validation, zero committed secrets (Days 59, 66 Risk #2) | 6 |
| | | P0 | Backend RBAC at EVERY tool boundary + prompt injection tests (Day 63) | 7 |
| | | P1 | Separate immutable `audit_metadata` + GDPR erasure + retention (Day 64) | 5 |
| **Observability & SLO** | 15 | P0 | Prometheus scrape, RED/USE + Agent metrics, low-cardinality tags (Day 61) | 6 |
| | | P1 | Alerts with runbooks + tool-level correlation ID propagation (Days 61, 66 Risk #3) | 5 |
| | | P1 | Golden dataset eval gate `-Peval` failing CI on regression (Day 62) | 4 |
| **Scalability** | 15 | P1 | Stateless API Pods + HPA + PDB (Days 57, 59) | 6 |
| | | P1 | Bounded worker thread pool + externalized DB/Redis state (Days 57, 58) | 5 |
| | | P1 | Container JVM `-XX:MaxRAMPercentage=75.0` + requests/limits (Days 58, 59) | 4 |
| **Maintainability** | 10 | P1 | Immutable SHA image tags, no `:latest`, tested rollback workflow (Day 60) | 6 |
| | | P2 | `BuildMetadataController` + clean package boundaries (Day 60) | 4 |
| **Cost** | 10 | P1 | Token counters + rate limits (`429`) + payload caps (`413`) (Days 61, 63) | 6 |
| | | P2 | HPA `maxReplicas` cap + fallback prevents infinite retries (Days 59, 65) | 4 |

### SLO / SLI / Error Budget Math Table (30-Day Window = `43,200 minutes`)

| Service Capability | SLI Definition | 30-Day SLO | Error Budget | Budget in Minutes / Requests (at 1M req/mo) |
| :--- | :--- | :---: | :---: | :--- |
| **API Availability** | Non-5xx HTTP responses / total requests | `99.9%` | `0.1%` | **43.2 min** downtime OR **1,000** failed reqs |
| **Core Read Latency** | Stock/invoice lookup latency `<= 400 ms` | `99.0%` | `1.0%` | **10,000** slow requests |
| **AI Summary Latency** | Async job finishes `<= 30 s` (excluding outage fallback) | `95.0%` | `5.0%` | **50,000** slow summaries |
| **Eval Groundedness** | Golden dataset groundedness score | `>= 0.85` | CI Gate | Release blocked immediately below `0.85` |
| **Backup Recoverability** | Quarterly restore drill passes within RTO | `<= 30 min` | `0` misses | Mandatory drill sign-off |

**Burn-Rate Policy:**
- `> 2%` budget burned in **1 hour** → Automated Slack warning + ticket.
- `> 5%` budget burned in **6 hours** → Page on-call engineer.
- `100%` budget exhausted → Freeze non-security feature launches until reliability work restores buffer.

---

## 3. Architecture & Request Flow (Top 3 Remediations)

```mermaid
flowchart TD
    START["Pod Startup (prod profile)"] --> V["Fix 2: FailFastProdSecretsValidator"]
    V -->|"Placeholder or weak secret"| ABORT["Abort Startup Loudly (No Secret Logged)"]
    V -->|"Valid"| RUN["HTTP Request + X-Correlation-Id"]
    RUN --> B["Fix 1: BoundedAssistantService (Payload Cap + Semaphore + Timeout)"]
    B -->|"Full or oversized"| REJ["413 / 503 Fast Fail"]
    B -->|"Permit acquired"| T["Fix 3: AuditedCorrelatedToolExecutor (MDC + Immutable Audit)"]
    T --> DONE["Response + finally: Release Permit & Restore MDC"]
```

### Project File Tree Diff

```text
src/main/java/com/example/agentic/prr/                  [NEW - Day 66]
├── PrrBeforeExamples.java
├── BoundedAssistantService.java
├── FailFastProdSecretsValidator.java
├── AuditedCorrelatedToolExecutor.java
└── ToolAuditEvent.java
src/test/java/com/example/agentic/prr/                  [NEW - Day 66]
└── ProductionReadinessFixesTest.java
```

---

## 4. Dependencies & Configuration

Uses existing Spring Boot `3.5.16` starters (`spring-boot-starter-web`, `spring-boot-starter-test`).

### `src/main/resources/application-prod.yml` (PRR Hardening Snippet)

```yaml
agentic:
  prr:
    max-concurrent-llm-calls: 8
    max-prompt-chars: 4000
    llm-base-url: ${OLLAMA_BASE_URL}
    db-password: ${SPRING_DATASOURCE_PASSWORD}
    governance-salt: ${GOVERNANCE_HASH_SALT}
```

---

## 5. Complete Before/After Java 17 Remediation Code

### BEFORE (Vulnerable / Unhardened Patterns — `PrrBeforeExamples.java`)

```java
package com.example.agentic.prr;

import java.util.function.Supplier;

/**
 * ANTI-PATTERNS for PRR comparison only. Never copy into production paths.
 */
public final class PrrBeforeExamples {

    private PrrBeforeExamples() {
    }

    // RISK 1 (Before): Unbounded prompt length and unbounded concurrent LLM calls -> OOM / thread exhaustion
    public String unboundedCall(String prompt, Supplier<String> llmCall) {
        return llmCall.get();
    }

    // RISK 2 (Before): Silently accepts placeholder secrets and plain HTTP in production
    public boolean weakSecretCheck(String secret, String llmUrl) {
        return secret != null && llmUrl != null;
    }

    // RISK 3 (Before): Runs tool directly with zero audit record and drops correlationId across threads
    public String unauditedTool(String toolName, Supplier<String> toolAction) {
        return toolAction.get();
    }
}
```

### AFTER — Fix 1: Bounded Payload & Concurrency (`BoundedAssistantService.java`)

```java
package com.example.agentic.prr;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public class BoundedAssistantService {

    private final int maxPromptChars;
    private final long acquireTimeoutMs;
    private final Semaphore concurrencyLimiter;

    public BoundedAssistantService(int maxPromptChars, int maxConcurrentCalls, long acquireTimeoutMs) {
        this.maxPromptChars = Math.max(100, maxPromptChars);
        this.acquireTimeoutMs = Math.max(10L, acquireTimeoutMs);
        this.concurrencyLimiter = new Semaphore(Math.max(1, maxConcurrentCalls), true);
    }

    public String executeBounded(String prompt, Supplier<String> llmCall) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }
        if (prompt.length() > maxPromptChars) {
            throw new PayloadLimitViolationException("Prompt exceeds max chars: " + maxPromptChars);
        }

        boolean acquired = false;
        try {
            acquired = concurrencyLimiter.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS);
            if (!acquired) {
                throw new ConcurrencySaturatedException("LLM concurrency limit reached; retry shortly");
            }
            return llmCall.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ConcurrencySaturatedException("Interrupted while waiting for LLM slot");
        } finally {
            if (acquired) {
                concurrencyLimiter.release();
            }
        }
    }

    public int availablePermits() {
        return concurrencyLimiter.availablePermits();
    }

    public static class PayloadLimitViolationException extends RuntimeException {
        public PayloadLimitViolationException(String message) {
            super(message);
        }
    }

    public static class ConcurrencySaturatedException extends RuntimeException {
        public ConcurrencySaturatedException(String message) {
            super(message);
        }
    }
}
```

### AFTER — Fix 2: Fail-Fast Startup Secret Validation (`FailFastProdSecretsValidator.java`)

```java
package com.example.agentic.prr;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
@Profile("prod")
public class FailFastProdSecretsValidator implements ApplicationRunner {

    private static final List<String> PLACEHOLDER_MARKERS = List.of(
            "change_me", "replace_me", "default", "password", "local-dev", "secret"
    );

    private final String dbPassword;
    private final String governanceSalt;
    private final String llmBaseUrl;

    public FailFastProdSecretsValidator(
            @Value("${agentic.prr.db-password:}") String dbPassword,
            @Value("${agentic.prr.governance-salt:}") String governanceSalt,
            @Value("${agentic.prr.llm-base-url:}") String llmBaseUrl
    ) {
        this.dbPassword = dbPassword;
        this.governanceSalt = governanceSalt;
        this.llmBaseUrl = llmBaseUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        validateOrThrow();
    }

    public void validateOrThrow() {
        List<String> errors = new ArrayList<>();
        validateSecret("SPRING_DATASOURCE_PASSWORD", dbPassword, 12, errors);
        validateSecret("GOVERNANCE_HASH_SALT", governanceSalt, 16, errors);

        if (llmBaseUrl == null || llmBaseUrl.isBlank()) {
            errors.add("OLLAMA_BASE_URL is missing");
        } else {
            String lowerUrl = llmBaseUrl.toLowerCase(Locale.ROOT);
            boolean isHttps = lowerUrl.startsWith("https://");
            boolean isClusterLocal = lowerUrl.contains(".svc.cluster.local");
            if (!isHttps && !isClusterLocal) {
                errors.add("OLLAMA_BASE_URL must use https:// or cluster-internal service DNS in prod");
            }
        }

        if (!errors.isEmpty()) {
            // NEVER include raw secret values in exception messages or logs!
            throw new IllegalStateException("Production startup validation failed: " + String.join("; ", errors));
        }
    }

    private void validateSecret(String envName, String value, int minLen, List<String> errors) {
        if (value == null || value.isBlank()) {
            errors.add(envName + " is missing");
            return;
        }
        if (value.length() < minLen) {
            errors.add(envName + " must be at least " + minLen + " characters");
            return;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        for (String marker : PLACEHOLDER_MARKERS) {
            if (lower.contains(marker)) {
                errors.add(envName + " contains a forbidden placeholder marker");
                return;
            }
        }
    }
}
```

### AFTER — Fix 3: Tool-Level Audit & Correlation Propagation (`ToolAuditEvent.java` & `AuditedCorrelatedToolExecutor.java`)

```java
package com.example.agentic.prr;

import java.time.Instant;

public record ToolAuditEvent(
        String correlationId,
        String tenantId,
        String actorIdHash,
        String toolName,
        String outcome,
        long durationMs,
        Instant timestamp
) {
}
```

```java
package com.example.agentic.prr;

import org.slf4j.MDC;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class AuditedCorrelatedToolExecutor {

    public static final String CORRELATION_KEY = "correlationId";
    public static final String TENANT_KEY = "tenantId";

    private final Consumer<ToolAuditEvent> auditSink;

    public AuditedCorrelatedToolExecutor(Consumer<ToolAuditEvent> auditSink) {
        this.auditSink = auditSink;
    }

    public <T> T executeWithAudit(
            String tenantId,
            String actorIdHash,
            String toolName,
            Supplier<T> action
    ) {
        Map<String, String> previousMdc = MDC.getCopyOfContextMap();
        String correlationId = MDC.get(CORRELATION_KEY);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = "corr-" + UUID.randomUUID();
        }
        long startNs = System.nanoTime();
        String outcome = "FAILURE";
        try {
            MDC.put(CORRELATION_KEY, correlationId);
            MDC.put(TENANT_KEY, tenantId);
            T result = action.get();
            outcome = "SUCCESS";
            return result;
        } finally {
            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            auditSink.accept(new ToolAuditEvent(
                    correlationId,
                    tenantId,
                    actorIdHash,
                    toolName,
                    outcome,
                    durationMs,
                    Instant.now()
            ));
            if (previousMdc == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(previousMdc);
            }
        }
    }

    public Runnable wrapWithMdc(Runnable task) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> old = MDC.getCopyOfContextMap();
            try {
                if (captured != null) {
                    MDC.setContextMap(captured);
                } else {
                    MDC.clear();
                }
                task.run();
            } finally {
                if (old == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(old);
                }
            }
        };
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Full PRR verification suite
mvn -B verify
mvn -B test -Peval
mvn -B test -Dtest=ProductionReadinessFixesTest

rem Confirm zero committed placeholder secrets or :latest tags
findstr /S /I /N ":latest" k8s\*.yaml .github\workflows\*.yml
```

### PowerShell

```powershell
# Confirm K8s manifests render cleanly
kubectl kustomize k8s | Out-Null; Write-Host "Kustomize exit: $LASTEXITCODE"
# Validate Prometheus alert rules
docker run --rm -v "${PWD}\monitoring\alerts:/alerts:ro" --entrypoint promtool prom/prometheus:v2.55.1 check rules /alerts/agentic-alerts.yml
```

---

## 7. Expected Output

```text
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- Time elapsed: 0.21 s -- in com.example.agentic.prr.ProductionReadinessFixesTest
[INFO] BUILD SUCCESS
Kustomize exit: 0
Checking /alerts/agentic-alerts.yml
  SUCCESS: 5 rules found
```

---

## 8. Tests

### `src/test/java/com/example/agentic/prr/ProductionReadinessFixesTest.java`

```java
package com.example.agentic.prr;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProductionReadinessFixesTest {

    @Test
    void boundedServiceRejectsOversizedPromptAndExcessConcurrency() throws Exception {
        BoundedAssistantService service = new BoundedAssistantService(100, 1, 50);

        assertThrows(BoundedAssistantService.PayloadLimitViolationException.class,
                () -> service.executeBounded("x".repeat(101), () -> "ok"));

        CountDownLatch insideSlot = new CountDownLatch(1);
        CountDownLatch releaseSlot = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<String> first = pool.submit(() -> service.executeBounded("short prompt", () -> {
                insideSlot.countDown();
                try {
                    releaseSlot.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return "done";
            }));
            insideSlot.await();

            assertThrows(BoundedAssistantService.ConcurrencySaturatedException.class,
                    () -> service.executeBounded("second prompt", () -> "should-not-run"));

            releaseSlot.countDown();
            assertEquals("done", first.get());
            assertEquals(1, service.availablePermits());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void failFastValidatorRejectsWeakSecretsWithoutLeakingThem() {
        FailFastProdSecretsValidator weak = new FailFastProdSecretsValidator(
                "CHANGE_ME_DB_PASS_1234",
                "short",
                "http://public-llm.example.com"
        );
        IllegalStateException ex = assertThrows(IllegalStateException.class, weak::validateOrThrow);
        assertFalse(ex.getMessage().contains("CHANGE_ME_DB_PASS_1234"));
        assertTrue(ex.getMessage().contains("SPRING_DATASOURCE_PASSWORD"));
        assertTrue(ex.getMessage().contains("GOVERNANCE_HASH_SALT"));
        assertTrue(ex.getMessage().contains("OLLAMA_BASE_URL"));

        FailFastProdSecretsValidator valid = new FailFastProdSecretsValidator(
                "K9v#m2Q8zLp4Xr7W!",
                "b7e21f8a9c4d3e6011223344",
                "https://llm.internal.example.com"
        );
        valid.validateOrThrow();
    }

    @Test
    void auditedExecutorWritesMetadataAndRestoresMdc() {
        List<ToolAuditEvent> events = new ArrayList<>();
        AuditedCorrelatedToolExecutor executor = new AuditedCorrelatedToolExecutor(events::add);

        MDC.put(AuditedCorrelatedToolExecutor.CORRELATION_KEY, "corr-prr-77");
        try {
            String result = executor.executeWithAudit("T-DEL-01", "hash-actor-1", "read_invoice", () -> "INV-101");
            assertEquals("INV-101", result);
        } finally {
            MDC.clear();
        }

        assertEquals(1, events.size());
        assertEquals("corr-prr-77", events.get(0).correlationId());
        assertEquals("SUCCESS", events.get(0).outcome());
        assertNull(MDC.get(AuditedCorrelatedToolExecutor.CORRELATION_KEY));
    }

    @Test
    void wrapWithMdcPropagatesCorrelationIdToWorkerThread() throws Exception {
        AuditedCorrelatedToolExecutor executor = new AuditedCorrelatedToolExecutor(event -> {
        });
        AtomicReference<String> seenInWorker = new AtomicReference<>();

        MDC.put(AuditedCorrelatedToolExecutor.CORRELATION_KEY, "corr-async-99");
        Runnable wrapped;
        try {
            wrapped = executor.wrapWithMdc(() -> seenInWorker.set(MDC.get(AuditedCorrelatedToolExecutor.CORRELATION_KEY)));
        } finally {
            MDC.clear();
        }

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(wrapped).get();
        } finally {
            pool.shutdownNow();
        }

        assertEquals("corr-async-99", seenInWorker.get());
    }
}
```

---

## 9. Common Errors & Debugging

1. **Printing secret value inside startup validation exception.**
   - **Cause:** Writing `throw new IllegalStateException("Bad password: " + dbPassword)`.
   - **Fix:** Report **only** the env var name and rule violated — never the secret value!
2. **`Semaphore` permit leak after runtime exception.**
   - **Cause:** Calling `semaphore.release()` outside `finally`, or releasing even when `tryAcquire` returned `false`.
   - **Fix:** Guard `release()` with `if (acquired)` inside `finally`.
3. **Zero error-budget discipline after an outage.**
   - **Cause:** Defining SLOs on a wiki page nobody enforces.
   - **Fix:** Connect burn-rate alerts to CI/release policy: exhausted error budget automatically prioritizes reliability tickets.
4. **PRR scores inflated by missing proof.**
   - **Cause:** Marking checklist items done verbally without linking evidence.
   - **Fix:** Require every P0 row to link to an automated test, manifest, or recorded drill output.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Pre-PRR) | Production-Ready (Post-PRR) |
| :--- | :--- | :--- |
| **Concurrency** | Unbounded Tomcat threads hitting LLM | `BoundedAssistantService` `Semaphore` + timeout |
| **Secrets check** | Fails lazily on first DB/LLM call | `FailFastProdSecretsValidator` aborts boot cleanly |
| **Tool audit** | Logs/drops `correlationId` | `AuditedCorrelatedToolExecutor` + immutable `audit_metadata` |
| **Launch criteria** | "Demo looks fine" | Score `>= 85/100`, 0 P0 failures, SLO/error budget signed off |

**Tied to all 12 Engineering Rules:**
- Day 66 acts as the formal verification gate across Rules 1–12: DB truth (Rule 1), untrusted args (Rule 2), backend auth (Rule 3), idempotency (Rule 4), HITL (Rule 5), bounded resources (Rule 6), untrusted docs (Rule 7), zero secrets (Rule 8), fallback (Rule 9), eval gate (Rule 10), prod separation (Rule 11), and exact verified versions (Rule 12).

---

## 11. Real-World Example

Before launching an enterprise billing assistant to 500 distributors, a PRR scored the repo `72/100` with three P0 gaps: no concurrency cap on slow `qwen3:4b` calls, default `CHANGE_ME` DB secret allowed on boot, and lost `correlationId` inside async PDF workers. Implementing Days 66's three exact Java remediations lifted the score to `94/100` (zero P0 gaps), and two weeks later a sudden Monday spike gracefully returned `429/503` instead of crashing the JVM.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Master SLI vs SLO vs Error Budget math.
2. **10 min — Review:** Score your own cumulative repo honestly using the 100-point PRR table.
3. **40 min — Coding:** Implement all 3 before/after remediations in `com.example.agentic.prr`.
4. **15 min — Testing:** Run `ProductionReadinessFixesTest`, `mvn verify`, and `mvn test -Peval`.
5. **10 min — Notes:** Write a 1-page Go/No-Go PRR memo ready for Part VII.

### Assignment
- Complete the PRR score table for your actual codebase and record top 2 remaining P1 items as GitHub Issues.
- Integrate `BoundedAssistantService` and `AuditedCorrelatedToolExecutor` around your Day 56 enterprise workflow endpoint.

### Definition of Done
- [ ] Scored PRR table completed with `>= 85/100` and zero open P0 blockers.
- [ ] SLO / SLI / Error Budget numbers documented for 30-day rolling window.
- [ ] All 3 before/after remediations implemented and tested.
- [ ] `ProductionReadinessFixesTest` passes cleanly.
- [ ] Ready to advance to **Part VII — Advanced Agent Patterns (Day 67)**.

---

## 13. Interview Questions

1. **Explain SLI, SLO, and Error Budget with a concrete number.**
   *SLI is the metric (e.g., non-5xx ratio), SLO is the goal (`99.9%` over 30 days), and Error Budget is `100% − SLO` (`0.1%`, or `43.2 minutes` of downtime/month) governing release risk.*
2. **Why should `FailFastProdSecretsValidator` fail startup immediately instead of letting the app boot?**
   *Bad config fails safely during canary/rolling deployment while old healthy Pods stay online, rather than silently serving broken or insecure traffic.*
3. **Why wrap `semaphore.release()` in `if (acquired)` inside `finally`?**
   *Releasing unconditionally leaks extra permits if `tryAcquire` timed out, silently breaking your concurrency cap; omitting `finally` leaks permits on exceptions and deadlocks the service.*
4. **How do you keep `correlationId` intact across async worker threads in Java 17?**
   *Capture `MDC.getCopyOfContextMap()` on the caller thread, install it inside the worker `Runnable`, and restore/clear the previous map in `finally`.*
5. **What makes a PRR actionable rather than bureaucracy?**
   *Every checklist item ties to automated evidence (CI test, scan report, manifest, restore drill time) with explicit P0 Go/No-Go gates and measurable SLO error budgets.*
