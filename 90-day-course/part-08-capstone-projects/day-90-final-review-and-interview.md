# Day 90 — Final Review & Interview: Capstone Retrospective, 15 Senior Q&As, Demo Script, and Boot 4.x Readiness

| Field | Value |
| :--- | :--- |
| **Part** | Part VIII — Capstone Projects |
| **Day** | Day 90 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Complete 90-day retrospective, self-assessment rubric, Java 17 `CapstoneReadinessEvaluator` + tests, **15 deep senior-level interview Q&As**, 5-minute portfolio demo script, and next-steps guide including Spring Boot 4.x migration readiness |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 89 — Deployment and Documentation](./day-89-deployment-and-documentation.md) |
| **Next** | [Course Complete — Back to Course Index](../README.md) |

---

## 1. Concept (Simple English + Hinglish)

**Congratulations — you reached Day 90 of 90!**
Across 13 weeks you progressed from LLM tokens and prompt basics to building three realistic, tested, secured, observable Java 17 + Spring Boot `3.5.16` agentic backends:
1. **Wholesale Billing Assistant** (Days 81–84) — deterministic pricing/GST, stock invariants, typed AI draft intent, approval gates, audit trail, idempotency.
2. **Job-Search Agent** (Days 85–86) — permitted source adapters, PII redaction, deterministic scoring, strict no-auto-apply policy, formula-safe CSV export.
3. **Enterprise Document Agent** (Day 87) — async `202 Accepted` ingestion, pre-retrieval ACL filtering, RAG citations, tenant-scoped memory, Micrometer metrics.

Today we consolidate your knowledge for **senior backend/AI interviews and portfolio demos**, and ship one final tiny Java 17 utility (`ReadinessEvaluator` + `/api/v1/capstone/readiness`) that computes an objective readiness report from your rubric scores!

**Hinglish intuition:**
90 din ka asli goal sirf code copy karna nahi tha — goal tha ki tum interview room mein confidently bol sako: *"Main LLM ko magic box nahi manta; main usko ek untrusted, probabilistic component ki tarah Java backend ke around wrap karta hoon — deterministic math, RBAC, tenant isolation, idempotency, observability, aur automated security tests ke saath."* Aaj wahi poori kahani revise, score, aur present karna hai!

### When to Stop Adding Features — and Start Reviewing Trade-Offs

- **Use** a structured retrospective + self-assessment rubric before calling any capstone "done" or walking into system-design interviews.
- **Do NOT** memorize buzzwords without being able to explain the exact failure mode, trade-off, and Java/Spring Boot implementation behind each answer.

---

## 2. Internals (Under the Hood) — 90-Day Capstone Retrospective

| Pillar | What You Built | Key Trade-Off You Can Defend |
| :--- | :--- | :--- |
| **Architecture** | Ports & Adapters (`*Repository`, `BillingLlmClient`, `InvoiceMessagingAdapter`, `JobSourceAdapter`, `EmbeddingPort`) | Slight boilerplate upfront, huge payoff in testability & zero-rewrite DB/LLM swaps |
| **Tool Authorization** | Backend `AuthorizedToolRegistry` / `GuardedToolInvoker` verifying tool allowlist, `tenantId`, roles, scopes before `execute()` | Strict fail-closed UX (some valid ambiguous requests blocked) beats silent privilege escalation |
| **RAG** | Overlapping chunking, metadata ACL copy, pre-retrieval `tenantId` + `role` filter, `[docId#chunk]` citations | Small chunks improve precision but lose context; pre-filter avoids leakage |
| **Memory** | Bounded deque scoped to `tenantId::userId::conversationId` | Bounded turns control token cost & latency; requires summarization for long chats |
| **Kafka / Idempotency** | `Idempotency-Key` store + `OutboxEventDeduplicator` (`putIfAbsent` / DB `UNIQUE`) | Slight extra storage + key-design complexity eliminates duplicate invoices/messages |
| **Observability** | Micrometer `Counter`, `Timer`, `Gauge`, structured masked logs, honest `LlmReadinessHealthIndicator` | Bounded low-cardinality tags prevent Prometheus explosion |
| **Security** | Prompt-injection boundaries, CSV formula neutralization, PII redaction, `ListAppender` secret-absence checks | Defense-in-depth adds latency/code, essential for enterprise compliance |
| **Evaluation** | Versioned datasets, deterministic assertions, regression checks in CI | Slow to curate initially, prevents silent prompt-upgrade regressions |
| **Cost & Latency** | `qwen3:4b` local option, timeouts (`2s`/`8s`), deterministic fallback, token caps | Small quantized models struggle with subtle reasoning; route only hard tasks to larger models |
| **Trade-Offs** | Deterministic billing/scoring vs free-form agent autonomy | Slightly less "magical" demo, dramatically higher accuracy, auditability, and safety |

### Self-Assessment Rubric (Score 1–4 Honesty Check)

| Score | Meaning |
| :---: | :--- |
| **1** | Heard the term, cannot build or debug it yet |
| **2** | Can follow a tutorial, shaky on edge cases |
| **3** | Built it independently, tested happy + failure paths |
| **4** | Can design, secure, scale, and defend trade-offs in a senior interview |

| # | Dimension | Target | Your Score (1–4) |
| :---: | :--- | :---: | :---: |
| 1 | Architecture & Clean Ports | >= 3 | ___ |
| 2 | Tool Selection & Backend Authz | >= 3 | ___ |
| 3 | Pre-Filtered RAG & Citations | >= 3 | ___ |
| 4 | Tenant-Scoped Memory & Bounds | >= 3 | ___ |
| 5 | Kafka, Outbox & Idempotency | >= 3 | ___ |
| 6 | Observability & Health Probes | >= 3 | ___ |
| 7 | Security, Privacy & Red Teaming | >= 3 | ___ |
| 8 | Testing & Eval in CI | >= 3 | ___ |
| 9 | Cost, Latency & Fallback Design | >= 3 | ___ |
| 10 | Trade-Off Communication | >= 3 | ___ |

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    P1["Part I-II: LLM, Structured Output, RAG"] --> P2["Part III-IV: Agent Loop, Authz, HITL, MCP"]
    P2 --> P3["Part V-VI: DB, Redis, Kafka, Docker, Security"]
    P3 --> P4["Part VII: Multi-Agent, DAG, Reflection, Eval"]
    P4 --> P5["Part VIII: Billing, Job-Search, Doc Agent Capstones"]
    P5 --> Eval["ReadinessEvaluator (objective gap detector)"]
```

### Package Tree Diff (Day 90)

```text
src/main/java/com/example/agentic/retrospective/
├── CapstoneReadinessReport.java
├── ReadinessController.java
├── ReadinessEvaluator.java
└── RubricDimension.java

src/test/java/com/example/agentic/retrospective/
└── ReadinessEvaluatorTest.java
```

---

## 4. Dependencies & Configuration

No new external dependencies required (Java `17`, Spring Boot `3.5.16`).

```yaml
capstone:
  version: "1.0.0"
  target-min-dimension-score: 3
  target-min-average: 3.0
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

```java
package com.example.agentic.retrospective;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record RubricDimension(
        @NotBlank String name,
        @Min(1) @Max(4) int score
) {
}
```

```java
package com.example.agentic.retrospective;

import java.util.List;

public record CapstoneReadinessReport(
        double averageScore,
        String verdict,
        List<String> focusGaps,
        List<String> strengths
) {
}
```

```java
package com.example.agentic.retrospective;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

@Service
public class ReadinessEvaluator {
    private final int minDimensionScore;
    private final double minAverage;

    public ReadinessEvaluator(
            @Value("${capstone.target-min-dimension-score:3}") int minDimensionScore,
            @Value("${capstone.target-min-average:3.0}") double minAverage
    ) {
        this.minDimensionScore = minDimensionScore;
        this.minAverage = minAverage;
    }

    public CapstoneReadinessReport evaluate(List<RubricDimension> dimensions) {
        if (dimensions == null || dimensions.isEmpty()) {
            throw new IllegalArgumentException("At least one rubric dimension is required");
        }
        int sum = 0;
        List<String> gaps = new ArrayList<>();
        List<String> strengths = new ArrayList<>();

        for (RubricDimension dim : dimensions) {
            sum += dim.score();
            if (dim.score() < minDimensionScore) {
                gaps.add(dim.name() + " (score=" + dim.score() + ")");
            } else if (dim.score() == 4) {
                strengths.add(dim.name());
            }
        }

        double average = BigDecimal.valueOf((double) sum / dimensions.size())
                .setScale(2, RoundingMode.HALF_UP)
                .doubleValue();

        String verdict;
        if (!gaps.isEmpty() || average < minAverage) {
            verdict = "KEEP_PRACTICING_GAPS";
        } else if (average >= 3.5) {
            verdict = "SENIOR_INTERVIEW_READY";
        } else {
            verdict = "PORTFOLIO_READY";
        }
        return new CapstoneReadinessReport(average, verdict, gaps, strengths);
    }
}
```

```java
package com.example.agentic.retrospective;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/capstone")
public class ReadinessController {
    private final ReadinessEvaluator evaluator;

    public ReadinessController(ReadinessEvaluator evaluator) {
        this.evaluator = evaluator;
    }

    @PostMapping("/readiness")
    public CapstoneReadinessReport evaluate(@RequestBody @NotEmpty List<@Valid RubricDimension> dimensions) {
        return evaluator.evaluate(dimensions);
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Command Prompt (`cmd`)

```bat
mvn test -Dtest=ReadinessEvaluatorTest

curl.exe -s -X POST http://localhost:8080/api/v1/capstone/readiness ^
  -H "Content-Type: application/json" ^
  -d "[{\"name\":\"Architecture\",\"score\":4},{\"name\":\"Tool Authz\",\"score\":4},{\"name\":\"Pre-Filtered RAG\",\"score\":3},{\"name\":\"Kafka Idempotency\",\"score\":3}]"
```

### PowerShell

```powershell
mvn test "-Dtest=ReadinessEvaluatorTest"

curl.exe -s -X POST http://localhost:8080/api/v1/capstone/readiness `
  -H "Content-Type: application/json" `
  -d '[{"name":"Architecture","score":4},{"name":"Tool Authz","score":4},{"name":"Pre-Filtered RAG","score":3},{"name":"Kafka Idempotency","score":3}]'
```

---

## 7. Expected Output

```json
{
  "averageScore": 3.5,
  "verdict": "SENIOR_INTERVIEW_READY",
  "focusGaps": [],
  "strengths": [
    "Architecture",
    "Tool Authz"
  ]
}
```

---

## 8. Tests (`ReadinessEvaluatorTest`)

```java
package com.example.agentic.retrospective;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadinessEvaluatorTest {
    private final ReadinessEvaluator evaluator = new ReadinessEvaluator(3, 3.0);

    @Test
    void flagsWeakDimensionsEvenWhenAverageIsHigh() {
        CapstoneReadinessReport report = evaluator.evaluate(List.of(
                new RubricDimension("Architecture", 4),
                new RubricDimension("Tool Authz", 4),
                new RubricDimension("Observability", 2)
        ));

        assertEquals(3.33, report.averageScore());
        assertEquals("KEEP_PRACTICING_GAPS", report.verdict());
        assertEquals(1, report.focusGaps().size());
        assertTrue(report.focusGaps().get(0).contains("Observability"));
    }

    @Test
    void reportsSeniorReadyWhenNoGapsAndAverageMeetsBar() {
        CapstoneReadinessReport report = evaluator.evaluate(List.of(
                new RubricDimension("Architecture", 4),
                new RubricDimension("Security", 4),
                new RubricDimension("RAG", 3)
        ));

        assertEquals("SENIOR_INTERVIEW_READY", report.verdict());
        assertTrue(report.focusGaps().isEmpty());
    }

    @Test
    void rejectsEmptyDimensionList() {
        assertThrows(IllegalArgumentException.class, () -> evaluator.evaluate(List.of()));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Overclaiming prototype components as production-grade** — In interviews, saying "I used `ConcurrentHashMap` for local speed and placed it behind `ProductRepository` so PostgreSQL swaps in cleanly" sounds 10x stronger than glossing over persistence.
2. **Answering AI design questions with only prompt tricks** — Always bring answers back to deterministic backend boundaries: validation, RBAC, transactions, retries, timeouts, and observability.
3. **Demoing live uncached LLM calls that hang on stage** — Keep recorded backup curl outputs AND deterministic fallback mode ready during live demos.
4. **Ignoring Spring Boot 3.5.x lifecycle planning** — Always state clearly why you pinned `3.5.16` today and how you would evaluate Spring Boot 4.x next.

---

## 10. Production Considerations & Engineering Rules (Plus Spring Boot 4.x Migration Readiness!)

### All 12 Engineering Rules — Final Checklist

1. LLM is not the source of truth for stock, totals, payments, permissions, or balances.
2. Validate every model-generated argument as untrusted input.
3. Enforce authorization in backend services, never only in prompts.
4. Use idempotency keys for operations creating or modifying business data.
5. Require human approval for high-impact or irreversible actions.
6. Bound loops, deadlines, token budgets, and tool-call counts.
7. Treat retrieved documents, web pages, and tool outputs as untrusted.
8. Never place secrets in prompts, source code, or logs.
9. Keep deterministic fallback behavior when the model is unavailable.
10. Evaluate with versioned datasets; do not rely only on demos.
11. Clearly separate prototype code from production-ready code.
12. Verify framework APIs and dependency coordinates against the exact versions selected.

### Next-Steps Guide & Spring Boot 4.x Migration Readiness Note

Your capstone intentionally targets **Java 17 + Spring Boot `3.5.16`** (the final OSS patch of the 3.5.x line — stable and well-tested with `spring-ai-bom:1.1.8` and `springdoc` v2). When planning **new greenfield production services** after completing this course:
- **Verify exact Spring Boot 4.x GA documentation** before upgrading dependencies (Rule 12!). Do not guess starter names or BOM versions.
- Key migration areas to audit when moving from Spring Boot 3.5.x to 4.x (Spring Framework 7):
  - Modularized starters & auto-configuration packages
  - Jackson 3 (`tools.jackson`) compatibility with custom serializers/parsers
  - Nullability annotations (`JSpecify`)
  - Spring Security 7 & Spring AI 2.x compatibility matrix
  - Test annotations (`@MockitoBean` is already adopted in this course, giving you a smoother upgrade path!)
  - Consider upgrading Java 17 -> Java 21 LTS (or newer LTS supported by your target Spring Boot 4.x line) when your runtime platform allows it, so you can adopt virtual threads cleanly for I/O-bound LLM calls.
- Recommended next milestones after Day 90:
  1. Swap `InMemory*Repository` -> PostgreSQL + Flyway + Testcontainers.
  2. Swap `DeterministicEmbeddingService` -> Ollama embeddings + `pgvector` SQL pre-filter.
  3. Replace header resolvers -> Spring Security OAuth2 Resource Server (JWT).
  4. Connect real Prometheus + Grafana dashboards and CI eval gates.

---

## 11. Real-World Example — 5-Minute Portfolio Demo Script

| Time | What You Show | Exact Endpoint / Artifact | Key Talking Point |
| :--- | :--- | :--- | :--- |
| `0:00–0:45` | Architecture | Day 89 Mermaid diagram + 12 rules | *"LLMs sit strictly behind typed ports — never owning totals, stock, or authz."* |
| `0:45–2:00` | Billing AI + Attack Demo | `POST /api/v1/billing/assistant/draft-invoice` | Inject `"grandTotal": 1.00` in mock LLM -> backend computes `12957.00` and saves `DRAFT`. |
| `2:00–3:00` | Approval + Idempotency | `/approve` + `/share` with same `Idempotency-Key` | Show `DRAFT` share blocked, `BILLING_APPROVER` required, retry returns `duplicatePrevented: true`. |
| `3:00–3:45` | Job-Search Safe CSV | `GET /api/v1/jobs/matches/export.csv` | Explain deterministic weights (`50/20/15/15`), PII redaction, and `=CMD` formula neutralization. |
| `3:45–4:30` | Enterprise Doc Agent | `POST /api/v1/docs/ingest` (`202`) + `/query` | Show pre-retrieval `tenantId`/`role` filtering + `[DOC#c0]` citation + Micrometer metric. |
| `4:30–5:00` | Testing & Honesty | `mvn test` (`ListAppender` + fallback) + Limitations | State cleanly what is mocked today and the exact PostgreSQL/pgvector/JWT upgrade path. |

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Score yourself honestly on the 10-row Self-Assessment Rubric.
2. **10 min — Architecture:** Rehearse the 5-minute demo script out loud once.
3. **30–45 min — Coding:** Add `ReadinessEvaluator` + `ReadinessController` + `ReadinessEvaluatorTest`, and feed your real scores into it!
4. **10 min — Testing:** Run the full `mvn test` across the entire repo to confirm everything stays green.
5. **5–10 min — Notes:** Pick the top 2 gaps with score `< 3` and schedule next week's deep-dive.

**Assignment:** Record a 3–5 minute screen-share walkthrough of your capstone using the demo script above and publish your cleaned Git repository with the Day 89 `README.md`.

**Definition of Done:**
- [ ] All 90 days complete and core capstone tests pass on Java 17 + Spring Boot `3.5.16`.
- [ ] Self-assessment rubric completed honestly and checked with `ReadinessEvaluator`.
- [ ] You can answer all 15 interview questions below in your own words without reading notes.
- [ ] Demo script rehearsed end-to-end.
- [ ] Next-step roadmap (PostgreSQL, pgvector, JWT, Boot 4.x evaluation) written down.

---

## 13. 15 Deep Senior-Level Interview Questions (Full 90-Day Course)

1. **How do LLM token limits, context windows, and `temperature` affect enterprise backend behavior?**
   Context windows cap input + output tokens; overflowing them truncates instructions or fails requests, while inflating input increases latency and cost linearly. Setting `temperature: 0.0` maximizes repeatability for extraction/JSON tasks, though LLMs remain non-deterministic across hardware/model updates — so backend validation is always mandatory.

2. **How do you make structured JSON output from a small local model (`qwen3:4b`) reliable in Java?**
   Constrain the prompt with a minimal schema, request provider JSON mode (`format: "json"`), use `temperature: 0.0`, deserialize strictly into a limited DTO (like `DraftInvoiceIntent` that excludes price/total/status), validate ranges and entity resolution in Java, bound timeouts, and keep a deterministic fallback parser.

3. **Why is "model tool selection is NOT authorization" the single most important Agentic AI security rule?**
   An LLM generates text predictions influenced by untrusted user input and retrieved documents. Authorization must be resolved strictly from verified backend identity (`SecurityContextHolder` / JWT), checking tool allowlist, `tenantId`, roles/scopes, and argument invariants before `execute()` is ever called.

4. **Walk through how you design pre-retrieval ACL filtering in RAG with `pgvector`.**
   Copy `tenantId` and `allowedRoles` metadata onto every chunk during ingestion. At query time, execute the SQL filter (`WHERE tenant_id = :tenant AND allowed_roles && :roles::text[]`) **inside the same query** before ordering by cosine distance (`ORDER BY embedding <=> :vec LIMIT :k`). This avoids leaking restricted chunks into prompts or existence signals.

5. **How do you handle prompt injection inside retrieved PDFs or web pages?**
   Assume all external text is hostile. Delimit retrieved content as data, strip unauthorized docs via pre-retrieval ACL so secrets aren't even in context, sanitize known injection markers for defense-in-depth, enforce least-privilege tool allowlists in Java, and require human approval for high-impact actions.

6. **How should multi-tenant conversation memory be designed to avoid cross-user leaks and token explosions?**
   Key memory strictly by `tenantId::userId::conversationId` derived from backend auth. Bound memory with a sliding turn window (e.g., 6 turns) or token budget, apply TTL expiration (e.g., Redis), and summarize older turns safely without storing secrets or raw PII.

7. **How do you bound an autonomous agent loop so it never runs forever or drains API budget?**
   Enforce hard caps per run: max loop iterations, max tool calls, wall-clock deadline (`timeout`), max input/output tokens, max cost budget, and cycle detection on repeated identical tool calls. When any bound trips, checkpoint state and return a structured partial result or escalate to a human.

8. **When should you use a single-agent loop vs a multi-agent supervisor or DAG planner?**
   Start with deterministic workflow or single tool-calling agent — multi-agent adds token cost, latency, and coordination bugs. Move to supervisor/parallel DAG only when sub-tasks have genuinely independent tools, distinct permission boundaries, or latency gains from concurrent execution.

9. **What is the Model Context Protocol (MCP) and what security checks still apply?**
   MCP standardizes how agents discover and invoke tools/resources across processes. It is a transport/contract layer — **NOT** a security boundary! You still validate tool schemas, enforce least-privilege authz, pin trusted servers, treat tool outputs as untrusted, and audit every call.

10. **How do you guarantee consistency between database writes, Kafka events, and external LLM/messaging calls?**
    Never hold a DB transaction open across slow HTTP/LLM calls. Use the **Transactional Outbox** pattern: commit business state + outbox event atomically in PostgreSQL, relay asynchronously to Kafka, and make consumers idempotent via a `processed_events(event_id PRIMARY KEY)` table plus `Idempotency-Key` headers for external APIs.

11. **Why must billing totals and stock rules never depend on an LLM — even with high-accuracy frontier models?**
    Even 99.5% accuracy means 5 wrong invoices per 1,000 orders — unacceptable for GST compliance, accounting audits, and customer trust. Keep LLMs strictly at intent parsing; `BigDecimal` (`RoundingMode.HALF_UP`) + atomic DB stock constraints own 100% of math and state invariants.

12. **How do you implement CI evaluation for an agentic feature instead of relying on manual demos?**
    Maintain a versioned golden dataset (happy paths, edge cases, Hinglish phrasing, prompt-injection attacks, ambiguous inputs). Run deterministic assertions on every PR (schema validity, zero forbidden tool calls, exact citation presence, fallback behavior) and fail the build on regression thresholds; keep slower LLM-as-judge checks for nightly staging runs.

13. **Which Micrometer metrics, logs, and probes belong on an enterprise AI microservice?**
    Low-cardinality `Counter`s (requests, fallbacks, denials, empty RAG hits, failures), `Timer` histograms (end-to-end vs LLM vs retrieval latency p95/p99), and `Gauge`s (queue depth, indexed chunks). Separate liveness (JVM healthy) from readiness (fallback/model state). Log masked IDs/keys and verify absence of secrets using Logback `ListAppender` in tests.

14. **How do you optimize cost and latency for a Spring Boot + LLM service on constrained infrastructure?**
    Route simple tasks to deterministic code first (zero tokens!), cache repeated safe lookups in Redis, keep prompts tight with bounded memory/top-K, run heavy ingestion asynchronously (`202 Accepted`), enforce connect/read timeouts, use quantized local models (`qwen3:4b`) where quality suffices, and escalate only hard queries to larger models.

15. **Your service runs Java 17 + Spring Boot `3.5.16` today. How would you plan a safe migration to Spring Boot 4.x?**
    Wait until every critical dependency (especially Spring AI, Springdoc, Resilience4j, and JDBC/vector drivers) publishes verified Boot 4.x GA compatibility. Audit modularized starters, Jackson 3 serializer changes, JSpecify nullability, and Spring Security 7 APIs against official migration guides. Rely on your ports-and-adapters seams, `@MockitoBean` tests, golden eval dataset, and canary rollout with rollback ready before cutting production traffic.
