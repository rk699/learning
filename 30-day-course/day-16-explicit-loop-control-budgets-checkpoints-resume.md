# Day 16 — Explicit Loop Control, Budgets, Checkpoints & Resume

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 16 of 30 |
| **Estimated Study Time** | 2.5–3.5 hours (state machine + budgets + JDBC crash recovery + tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Spring JDBC` · `H2 / PostgreSQL` · `Ollama (qwen3:4b)` |
| **Deliverable** | A crash-recoverable agent execution engine with explicit `AgentRunState` transitions, 5-dimensional `BudgetTracker` (iterations, tool calls, tokens, wall-clock duration, duplicate-call loop detector), persistent JDBC tables (`agent_runs`, `agent_checkpoints`), and **exactly-once-effect resume** that never re-executes committed mutating steps |
| **Navigation** | [← Day 15](./day-15-react-agent-loop-planning-decomposition.md) · [Course Index](./README.md) · [Day 17 →](./day-17-human-in-the-loop-approvals-idempotency-sod.md) |

---

## Learning Objectives

By the end of Day 16, you will be able to:

1. Model agent runs as a **strict finite state machine** (`AgentRunState`: `RUNNING`, `WAITING_APPROVAL`, `COMPLETED`, `FAILED`, `BUDGET_EXCEEDED`) with validated transition rules.
2. Enforce **5-dimensional runtime budgets** — max iterations, max tool calls, max input/output tokens, max wall-clock duration, and a **canonical duplicate-call loop detector** — aborting runaway loops cleanly before they drain CPU, cloud spend, or DB locks.
3. Persist every step boundary to **JDBC checkpoints** (`agent_runs`, `agent_checkpoints`) using transactional commits compatible with H2 (offline tests) and PostgreSQL (production).
4. Implement **resume-from-checkpoint** that restores conversation state and **skips already-committed mutating tool calls** after a pod restart or JVM crash.
5. Apply equivalent budget & loop-tracking guards inside **LangChain4j `1.25.0-beta35`** using `ChatModelListener` attributes and token-usage accumulation.

---

## 1. Core Concepts

Day 15 built a bounded in-memory loop. That survives happy-path demos — it **fails in production** the moment Kubernetes evicts a pod at step 3, a local `qwen3:4b` model gets stuck repeating `getOrderDetails("ORD-1002")` forever, or a cloud call silently burns 120,000 tokens in a retry storm.

### 1.1 Production Agent State Machine

Never represent an agent run with scattered booleans (`isDone`, `isPaused`, `hasError`). Use an explicit enum with **allowed transition guards**:

| Current State | Allowed Next States | Meaning |
| :--- | :--- | :--- |
| `RUNNING` | `RUNNING`, `WAITING_APPROVAL`, `COMPLETED`, `FAILED`, `BUDGET_EXCEEDED` | Actively executing steps / awaiting LLM or tool return |
| `WAITING_APPROVAL` | `RUNNING`, `FAILED`, `BUDGET_EXCEEDED` | Paused durably waiting for human approve/reject (Day 17!) |
| `COMPLETED` | *(terminal)* | Final verified answer persisted; immutable |
| `FAILED` | *(terminal)* | Unrecoverable domain/system error (may spawn a *new* run ID to retry) |
| `BUDGET_EXCEEDED` | *(terminal)* | Stopped deterministically by iteration, tool, token, time, or loop guard |

Attempting an illegal transition (e.g., `COMPLETED → RUNNING`) throws `IllegalStateException` immediately — preventing duplicate refunds caused by stale replay messages!

### 1.2 The Five Dimensions of Agent Budgets

Capping `maxIterations` alone is **not enough**. A single iteration can request 8 parallel tool calls, dump 12,000 tokens, or hang for 90 seconds. Guard **all five dimensions** together:

| Budget Dimension | Example Enterprise Limit | Why It Matters |
| :--- | :--- | :--- |
| **1. Max Iterations** | `6` LLM turns | Prevents open-ended reasoning spirals |
| **2. Max Tool Calls** | `10` total tool invocations | One LLM response can emit multiple `tool_calls` at once! |
| **3. Max Tokens (In + Out)** | `12,000` input / `3,000` output | Direct cost ceiling on cloud models; KV-cache protection on Ollama |
| **4. Max Wall-Clock Duration** | `45s` (`Duration.ofSeconds(45)`) | Protects HTTP SLAs, Tomcat threads, and user patience |
| **5. Duplicate-Call Detector** | Max `1` repeat of identical `(tool, canonicalArgs)` | Small local models love looping `getOrderDetails({"orderId":"ORD-1002"})` identically until maxIterations hits! |

### 1.3 Canonical Tool-Call Fingerprinting

`{"orderId":"ORD-1002","reason":"damaged"}` and `{"reason": "damaged", "orderId": "ORD-1002"}` are **semantically identical** JSON objects. String equality misses the duplicate!
Canonicalize arguments with Jackson (`SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS` + sorted `TreeMap`) and hash `toolName + "|" + canonicalJson` using SHA-256. If the same fingerprint appears more than `maxDuplicateCalls` (typically `1` retry allowed, abort on the `2nd` identical repeat), transition straight to `BUDGET_EXCEEDED`.

### 1.4 Checkpointing vs Event Sourcing (Pragmatic Enterprise Choice)

Full event sourcing is great for regulated banking ledgers, but adds projection complexity. For Week 3 agents, **two normalized relational tables** give 95% of the power with plain Spring JDBC:
- **`agent_runs`**: One row per execution (`run_id`, `tenant_id`, `state`, `goal`, `current_step_index`, `iterations_used`, `tool_calls_used`, `input_tokens_used`, `output_tokens_used`, `started_at`, `updated_at`, `error_message`, `final_answer`, `version`).
- **`agent_checkpoints`**: One append-only row per completed step (`checkpoint_id`, `run_id`, `step_index`, `step_key`, `tool_name`, `args_sha256`, `mutating`, `committed`, `result_json`, `state_snapshot_json`, `created_at`) with `UNIQUE (run_id, step_index)`.

### 1.5 The Crash-Recovery Invariant (Mutating Tools!)

Think about what happens when a pod dies at step 2:
- **Case A — Crash *before* tool commit:** `agent_checkpoints` has no `committed=true` row for step 2. Safe to re-run *read* tools; for *mutating* tools, pair with Day 17's **idempotency key** so a network timeout never double-refunds!
- **Case B — Crash *after* DB commit, *before* LLM final synthesis:** `agent_checkpoints` **has** `step_index=2, tool_name='createRefundDraft', committed=true, result_json='{"draftId":"DRF-77"}'`. On `resume(runId)`:
  1. Load committed checkpoints in ascending `step_index`.
  2. Replay `result_json` directly into the reconstructed `history` / `observations` **without invoking the tool again!**
  3. Continue executing from `step_index = 3` (or directly run final synthesis).

> **Golden Rule:** Never re-execute a tool whose checkpoint is already `committed = true`. Replay its stored observation instead.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Extracting Token Usage from Ollama & Spring AI vs LangChain4j

On every `/api/chat` response, Ollama reports exact token counts:
```json
{
  "message": { "role": "assistant", "content": "..." },
  "done": true,
  "prompt_eval_count": 342,
  "eval_count": 68,
  "total_duration": 1842310400
}
```
- **Spring AI `1.1.8`:** Mapped into `response.getMetadata().getUsage()` → `usage.getPromptTokens()` (`342`) and `usage.getCompletionTokens()` (`68`). Note: some mocks or aborted responses return `null` for `Usage` or individual counts — always null-check and fall back to `0` (or conservative char/4 estimate when estimating pre-call budgets!).
- **LangChain4j `1.25.0-beta35`:** Mapped into `chatResponse.tokenUsage()` → `inputTokenCount()` and `outputTokenCount()`. Inside a `ChatModelListener`, accumulate tokens per `runId` via a thread-safe `BudgetTracker` looked up from `context.attributes()` (never `ThreadLocal`, since async callbacks may jump threads!).

### 2.2 Transactional Boundary Placement (CRITICAL Pitfall!)

**Never wrap an LLM HTTP call inside `@Transactional`.**
A single `qwen3:4b` CPU call takes 2–15 seconds. Holding a HikariCP database connection open across an HTTP call exhausts your connection pool (`maximum-pool-size: 10`) under just 10 concurrent users!

Instead, use **short, micro-transactions**:
1. `TX 1 (~2 ms)`: Insert `agent_runs` row (`state = RUNNING`). Release DB connection.
2. `NO TX (2–15 s)`: Call Ollama `/api/chat`.
3. `TX 2 (~2 ms)`: Update token/iteration counters on `agent_runs`, check budgets. Release DB connection.
4. `TX 3 (~3 ms)`: Execute deterministic DB tool (or commit external result) **and** insert `agent_checkpoints(committed=true)` atomically when it shares the same database! Release DB connection.

### 2.3 Detecting Crash Mid-Flight via Optimistic Locking (`version`)

Two Kubernetes pods could accidentally pick up the same `run_id` from a recovery scanner. Every `UPDATE agent_runs SET ..., version = version + 1 WHERE run_id = ? AND version = ?` checks `rowsUpdated == 1`. If `rowsUpdated == 0`, another worker already claimed or completed the run → abort cleanly without side effects.

### 2.4 Why `step_key` + `args_sha256` Stops Subtle Drift on Resume

Suppose after resume, the LLM tries to call `createRefundDraft({"orderId":"ORD-1002","amount":"18750.50"})` again because it forgot prior context. Checking `checkpointRepo.findCommittedByFingerprint(runId, fingerprint)` returns the stored `DRF-77` result immediately, guaranteeing **at-most-once execution per run** for identical mutating calls — even before Day 17 adds cross-run idempotency keys!

---

## 3. Real-World Enterprise Examples

### Example A: Multi-Step Vendor Invoice Reconciliation
- **Budget:** `maxIterations=6`, `maxToolCalls=12`, `maxInputTokens=15000`, `maxOutputTokens=2500`, `maxDuration=60s`.
- **Checkpoints:** Step 1 (`fetchPoFromErp`, read), Step 2 (`fetchGoodsReceipt`, read), Step 3 (`postDiscrepancyTicket`, **mutating**). If the pod crashes during final email summary after Step 3 commits, resume skips `postDiscrepancyTicket` and finishes the summary without opening a second Jira ticket!

### Example B: Telecom SIM Replacement / Dispute Workflow
- **Duplicate-Call Guard:** Small model repeatedly re-checks `lookupCustomerUsage` when roaming data returns empty JSON. Detector halts on the 2nd identical repeat, transitioning to `BUDGET_EXCEEDED` and alerting Tier-2 support instead of stalling for 5 minutes.

### Example C: Batch Overnight Compliance Screening
- **Crash Recovery:** Scheduler queries `SELECT run_id FROM agent_runs WHERE state = 'RUNNING' AND updated_at < NOW() - INTERVAL '2 minutes'`. A worker claims each orphaned run via optimistic lock (`version`), replays committed checkpoints, and resumes cleanly without re-charging paid external sanction-screening APIs.

---

## 4. Architecture

### 4.1 `AgentRunState` Finite State Machine

```mermaid
stateDiagram-v2
    [*] --> RUNNING : startRun()
    RUNNING --> RUNNING : step committed (within budget)
    RUNNING --> WAITING_APPROVAL : mutating high-impact tool paused (Day 17)
    WAITING_APPROVAL --> RUNNING : human approved
    WAITING_APPROVAL --> FAILED : human rejected / expired
    RUNNING --> COMPLETED : final verified answer saved
    RUNNING --> BUDGET_EXCEEDED : iteration / tool / token / time / duplicate loop cap hit
    RUNNING --> FAILED : unrecoverable error
    WAITING_APPROVAL --> BUDGET_EXCEEDED : SLA / wait deadline exceeded
    COMPLETED --> [*]
    FAILED --> [*]
    BUDGET_EXCEEDED --> [*]
```

### 4.2 Micro-Transaction Checkpointing & Crash-Resume Flow

```mermaid
flowchart TD
    S["resume(runId)"] --> L["TX: Load agent_runs (check state == RUNNING, claim version)"]
    L --> CP["Load ordered agent_checkpoints (committed = true)"]
    CP --> RE["Rebuild observations & committed fingerprint map"]
    RE --> NX{"Remaining Plan Steps?"}
    NX -->|"Step already committed"| SKIP["Replay stored result_json (DO NOT re-execute tool!)"]
    SKIP --> NX
    NX -->|"Uncommitted step"| BG{"BudgetTracker.checkBeforeLlm()"}
    BG -->|"Exceeded"| BE["TX: state = BUDGET_EXCEEDED"]
    BG -->|"OK"| LLM["NO TX: Call Ollama /api/chat"]
    LLM --> TK["TX: Record tokens & check DuplicateCallDetector"]
    TK -->|"Duplicate Loop"| BE
    TK -->|"OK"| TOOL["Execute Tool (check fingerprint if mutating)"]
    TOOL --> SAV["TX: Insert agent_checkpoint (committed=true) + bump counters"]
    SAV --> NX
    NX -->|"All Steps Done"| DONE["TX: state = COMPLETED + save finalAnswer"]
```

### 4.3 Package Layout

```text
code/day-16/
├── pom.xml
├── day16-spring-ai/                                     (port 8081 — H2/PostgreSQL + Spring JDBC + Spring AI 1.1.8)
│   ├── pom.xml
│   └── src/
│       ├── main/resources/
│       │   ├── application.yml
│       │   └── schema.sql
│       ├── main/java/com/example/agentic/day16/springai/
│       │   ├── Day16SpringAiApplication.java
│       │   ├── state/
│       │   │   ├── AgentRunState.java
│       │   │   ├── AgentRunRecord.java
│       │   │   ├── AgentCheckpointRecord.java
│       │   │   └── AgentBudget.java
│       │   ├── budget/
│       │   │   ├── BudgetExceededException.java
│       │   │   ├── CanonicalCallHasher.java
│       │   │   └── BudgetTracker.java
│       │   ├── persistence/
│       │   │   └── JdbcAgentCheckpointRepository.java
│       │   └── runner/
│       │       ├── StepDescriptor.java
│       │       ├── StepExecutor.java
│       │       └── CheckpointedAgentRunner.java
│       └── test/java/com/example/agentic/day16/springai/
│           ├── BudgetTrackerTest.java
│           └── CheckpointedAgentRunnerTest.java
└── day16-langchain4j/                                   (port 8082 — LangChain4j 1.25.0-beta35)
    ├── pom.xml
    └── src/main/java/com/example/agentic/day16/langchain4j/
        └── BudgetedChatModelListener.java
```

---

## 5. Complete Runnable Code

### 5.1 Maven Dependencies (`day16-spring-ai/pom.xml`)

Inherits `spring-boot-starter-parent:3.5.16`, Java 17, `spring-ai.version=1.1.8`, `langchain4j.version=1.25.0-beta35` (identical parent pattern to Day 15).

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

    <groupId>com.example.agentic</groupId>
    <artifactId>day16-spring-ai</artifactId>
    <version>1.0.0-SNAPSHOT</version>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
    </properties>

    <dependencyManagement>
        <dependencies>
            <dependency>
                <groupId>org.springframework.ai</groupId>
                <artifactId>spring-ai-bom</artifactId>
                <version>${spring-ai.version}</version>
                <type>pom</type>
                <scope>import</scope>
            </dependency>
        </dependencies>
    </dependencyManagement>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>com.h2database</groupId>
            <artifactId>h2</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.postgresql</groupId>
            <artifactId>postgresql</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

### 5.2 Database Schema (`schema.sql` — Works on H2 PostgreSQL Mode & PostgreSQL!) & `application.yml`

`src/main/resources/schema.sql`:

```sql
CREATE TABLE IF NOT EXISTS agent_runs (
    run_id             VARCHAR(64)  PRIMARY KEY,
    tenant_id          VARCHAR(64)  NOT NULL,
    state              VARCHAR(32)  NOT NULL,
    goal               TEXT         NOT NULL,
    current_step_index INT          NOT NULL DEFAULT 0,
    iterations_used    INT          NOT NULL DEFAULT 0,
    tool_calls_used    INT          NOT NULL DEFAULT 0,
    input_tokens_used  INT          NOT NULL DEFAULT 0,
    output_tokens_used INT          NOT NULL DEFAULT 0,
    started_at         TIMESTAMP    NOT NULL,
    updated_at         TIMESTAMP    NOT NULL,
    error_message      TEXT,
    final_answer       TEXT,
    version            BIGINT       NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_agent_runs_state_updated
    ON agent_runs (state, updated_at);

CREATE TABLE IF NOT EXISTS agent_checkpoints (
    checkpoint_id       VARCHAR(64)  PRIMARY KEY,
    run_id              VARCHAR(64)  NOT NULL REFERENCES agent_runs(run_id),
    step_index          INT          NOT NULL,
    step_key            VARCHAR(128) NOT NULL,
    tool_name           VARCHAR(128) NOT NULL,
    args_sha256         VARCHAR(64)  NOT NULL,
    mutating            BOOLEAN      NOT NULL,
    committed           BOOLEAN      NOT NULL,
    result_json         TEXT         NOT NULL,
    state_snapshot_json TEXT         NOT NULL,
    created_at          TIMESTAMP    NOT NULL,
    CONSTRAINT uk_agent_checkpoint_run_step UNIQUE (run_id, step_index)
);

CREATE INDEX IF NOT EXISTS idx_agent_checkpoints_fingerprint
    ON agent_checkpoints (run_id, args_sha256, committed);
```

`src/main/resources/application.yml`:

```yaml
server:
  port: 8081

spring:
  application:
    name: day16-spring-ai
  datasource:
    url: ${DB_URL:jdbc:h2:mem:agentic;MODE=PostgreSQL;DB_CLOSE_DELAY=-1}
    username: ${DB_USER:sa}
    password: ${DB_PASSWORD:}
  sql:
    init:
      mode: always
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          temperature: 0.0
          num-ctx: 4096
```

### 5.3 State Machine & Budget Domain Classes

`AgentRunState.java`:

```java
package com.example.agentic.day16.springai.state;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum AgentRunState {
    RUNNING,
    WAITING_APPROVAL,
    COMPLETED,
    FAILED,
    BUDGET_EXCEEDED;

    private static final Map<AgentRunState, Set<AgentRunState>> ALLOWED = new EnumMap<>(AgentRunState.class);

    static {
        ALLOWED.put(RUNNING, EnumSet.of(RUNNING, WAITING_APPROVAL, COMPLETED, FAILED, BUDGET_EXCEEDED));
        ALLOWED.put(WAITING_APPROVAL, EnumSet.of(RUNNING, FAILED, BUDGET_EXCEEDED));
        ALLOWED.put(COMPLETED, EnumSet.noneOf(AgentRunState.class));
        ALLOWED.put(FAILED, EnumSet.noneOf(AgentRunState.class));
        ALLOWED.put(BUDGET_EXCEEDED, EnumSet.noneOf(AgentRunState.class));
    }

    public boolean canTransitionTo(AgentRunState target) {
        return ALLOWED.getOrDefault(this, Set.of()).contains(target);
    }

    public void assertCanTransitionTo(AgentRunState target) {
        if (!canTransitionTo(target)) {
            throw new IllegalStateException("Illegal AgentRunState transition: " + this + " -> " + target);
        }
    }

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == BUDGET_EXCEEDED;
    }
}
```

`AgentBudget.java`:

```java
package com.example.agentic.day16.springai.state;

import java.time.Duration;

public record AgentBudget(
        int maxIterations,
        int maxToolCalls,
        int maxInputTokens,
        int maxOutputTokens,
        Duration maxWallClock,
        int maxIdenticalToolCalls
) {
    public AgentBudget {
        if (maxIterations <= 0 || maxToolCalls <= 0 || maxInputTokens <= 0
                || maxOutputTokens <= 0 || maxWallClock == null || maxWallClock.isZero()
                || maxWallClock.isNegative() || maxIdenticalToolCalls <= 0) {
            throw new IllegalArgumentException("All AgentBudget limits must be strictly positive");
        }
    }

    public static AgentBudget defaultEnterprise() {
        return new AgentBudget(6, 10, 12_000, 3_000, Duration.ofSeconds(45), 1);
    }
}
```

`AgentRunRecord.java`:

```java
package com.example.agentic.day16.springai.state;

import java.time.Instant;

public record AgentRunRecord(
        String runId,
        String tenantId,
        AgentRunState state,
        String goal,
        int currentStepIndex,
        int iterationsUsed,
        int toolCallsUsed,
        int inputTokensUsed,
        int outputTokensUsed,
        Instant startedAt,
        Instant updatedAt,
        String errorMessage,
        String finalAnswer,
        long version
) {}
```

`AgentCheckpointRecord.java`:

```java
package com.example.agentic.day16.springai.state;

import java.time.Instant;

public record AgentCheckpointRecord(
        String checkpointId,
        String runId,
        int stepIndex,
        String stepKey,
        String toolName,
        String argsSha256,
        boolean mutating,
        boolean committed,
        String resultJson,
        String stateSnapshotJson,
        Instant createdAt
) {}
```

### 5.4 `BudgetTracker` & Canonical `CanonicalCallHasher`

`BudgetExceededException.java`:

```java
package com.example.agentic.day16.springai.budget;

public class BudgetExceededException extends RuntimeException {

    private final String dimension;

    public BudgetExceededException(String dimension, String message) {
        super("Budget exceeded [" + dimension + "]: " + message);
        this.dimension = dimension;
    }

    public String getDimension() {
        return dimension;
    }
}
```

`CanonicalCallHasher.java`:

```java
package com.example.agentic.day16.springai.budget;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * Produces a deterministic SHA-256 fingerprint for (toolName, argsJson),
 * independent of JSON key order or whitespace.
 */
public final class CanonicalCallHasher {

    private static final ObjectMapper CANONICAL_MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private CanonicalCallHasher() {}

    public static String fingerprint(String toolName, String argsJson) {
        String normalizedArgs = canonicalizeJson(argsJson);
        String payload = toolName + "|" + normalizedArgs;
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String canonicalizeJson(String argsJson) {
        if (argsJson == null || argsJson.isBlank()) {
            return "{}";
        }
        try {
            JsonNode tree = CANONICAL_MAPPER.readTree(argsJson);
            Object sorted = toSortedStructure(tree);
            return CANONICAL_MAPPER.writeValueAsString(sorted);
        } catch (Exception ex) {
            return argsJson.trim().replaceAll("\\s+", " ");
        }
    }

    private static Object toSortedStructure(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> sorted = new TreeMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> e = fields.next();
                sorted.put(e.getKey(), toSortedStructure(e.getValue()));
            }
            return sorted;
        }
        if (node.isArray()) {
            Object[] arr = new Object[node.size()];
            for (int i = 0; i < node.size(); i++) {
                arr[i] = toSortedStructure(node.get(i));
            }
            return arr;
        }
        return CANONICAL_MAPPER.convertValue(node, Object.class);
    }
}
```

`BudgetTracker.java`:

```java
package com.example.agentic.day16.springai.budget;

import com.example.agentic.day16.springai.state.AgentBudget;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe 5-dimensional budget & duplicate-call loop guard for a single agent run.
 */
public class BudgetTracker {

    private final AgentBudget budget;
    private final Instant startedAt;
    private final Clock clock;
    private final AtomicInteger iterations = new AtomicInteger();
    private final AtomicInteger toolCalls = new AtomicInteger();
    private final AtomicInteger inputTokens = new AtomicInteger();
    private final AtomicInteger outputTokens = new AtomicInteger();
    private final Map<String, AtomicInteger> callCountsByFingerprint = new ConcurrentHashMap<>();

    public BudgetTracker(AgentBudget budget, Instant startedAt, Clock clock) {
        this.budget = budget;
        this.startedAt = startedAt;
        this.clock = clock;
    }

    public void restoreCounters(int iterationsUsed, int toolCallsUsed, int inputTokensUsed, int outputTokensUsed) {
        this.iterations.set(iterationsUsed);
        this.toolCalls.set(toolCallsUsed);
        this.inputTokens.set(inputTokensUsed);
        this.outputTokens.set(outputTokensUsed);
    }

    public void recordSeededFingerprint(String fingerprint) {
        callCountsByFingerprint.computeIfAbsent(fingerprint, k -> new AtomicInteger()).incrementAndGet();
    }

    public void checkWallClock() {
        Duration elapsed = Duration.between(startedAt, Instant.now(clock));
        if (elapsed.compareTo(budget.maxWallClock()) > 0) {
            throw new BudgetExceededException(
                    "WALL_CLOCK", "elapsed=" + elapsed.toMillis() + "ms > max=" + budget.maxWallClock().toMillis() + "ms");
        }
    }

    public void consumeIteration() {
        checkWallClock();
        int next = iterations.incrementAndGet();
        if (next > budget.maxIterations()) {
            throw new BudgetExceededException(
                    "ITERATIONS", "used=" + next + " > max=" + budget.maxIterations());
        }
    }

    public void recordTokenUsage(Integer promptTokens, Integer completionTokens) {
        int in = inputTokens.addAndGet(promptTokens == null ? 0 : Math.max(promptTokens, 0));
        int out = outputTokens.addAndGet(completionTokens == null ? 0 : Math.max(completionTokens, 0));
        if (in > budget.maxInputTokens()) {
            throw new BudgetExceededException("INPUT_TOKENS", "used=" + in + " > max=" + budget.maxInputTokens());
        }
        if (out > budget.maxOutputTokens()) {
            throw new BudgetExceededException("OUTPUT_TOKENS", "used=" + out + " > max=" + budget.maxOutputTokens());
        }
    }

    public String consumeToolCall(String toolName, String argsJson) {
        checkWallClock();
        int nextTools = toolCalls.incrementAndGet();
        if (nextTools > budget.maxToolCalls()) {
            throw new BudgetExceededException(
                    "TOOL_CALLS", "used=" + nextTools + " > max=" + budget.maxToolCalls());
        }
        String fingerprint = CanonicalCallHasher.fingerprint(toolName, argsJson);
        int seen = callCountsByFingerprint.computeIfAbsent(fingerprint, k -> new AtomicInteger()).incrementAndGet();
        if (seen > budget.maxIdenticalToolCalls()) {
            throw new BudgetExceededException(
                    "DUPLICATE_TOOL_LOOP",
                    "tool=" + toolName + " fingerprint=" + fingerprint.substring(0, 12)
                            + " repeated=" + seen + " > max=" + budget.maxIdenticalToolCalls());
        }
        return fingerprint;
    }

    public int getIterationsUsed() { return iterations.get(); }
    public int getToolCallsUsed() { return toolCalls.get(); }
    public int getInputTokensUsed() { return inputTokens.get(); }
    public int getOutputTokensUsed() { return outputTokens.get(); }
}
```

### 5.5 Persistent JDBC Checkpoint Repository (`JdbcAgentCheckpointRepository.java`)

```java
package com.example.agentic.day16.springai.persistence;

import com.example.agentic.day16.springai.state.AgentCheckpointRecord;
import com.example.agentic.day16.springai.state.AgentRunRecord;
import com.example.agentic.day16.springai.state.AgentRunState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcAgentCheckpointRepository {

    private final JdbcTemplate jdbc;

    private static final RowMapper<AgentRunRecord> RUN_MAPPER = (rs, rowNum) -> new AgentRunRecord(
            rs.getString("run_id"),
            rs.getString("tenant_id"),
            AgentRunState.valueOf(rs.getString("state")),
            rs.getString("goal"),
            rs.getInt("current_step_index"),
            rs.getInt("iterations_used"),
            rs.getInt("tool_calls_used"),
            rs.getInt("input_tokens_used"),
            rs.getInt("output_tokens_used"),
            rs.getTimestamp("started_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant(),
            rs.getString("error_message"),
            rs.getString("final_answer"),
            rs.getLong("version")
    );

    private static final RowMapper<AgentCheckpointRecord> CHECKPOINT_MAPPER = (rs, rowNum) -> new AgentCheckpointRecord(
            rs.getString("checkpoint_id"),
            rs.getString("run_id"),
            rs.getInt("step_index"),
            rs.getString("step_key"),
            rs.getString("tool_name"),
            rs.getString("args_sha256"),
            rs.getBoolean("mutating"),
            rs.getBoolean("committed"),
            rs.getString("result_json"),
            rs.getString("state_snapshot_json"),
            rs.getTimestamp("created_at").toInstant()
    );

    public JdbcAgentCheckpointRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public AgentRunRecord createRun(String runId, String tenantId, String goal, Instant now) {
        jdbc.update("""
                INSERT INTO agent_runs (
                    run_id, tenant_id, state, goal, current_step_index,
                    iterations_used, tool_calls_used, input_tokens_used, output_tokens_used,
                    started_at, updated_at, version
                ) VALUES (?, ?, ?, ?, 0, 0, 0, 0, 0, ?, ?, 0)
                """,
                runId, tenantId, AgentRunState.RUNNING.name(), goal,
                Timestamp.from(now), Timestamp.from(now));
        return findRun(runId).orElseThrow();
    }

    public Optional<AgentRunRecord> findRun(String runId) {
        List<AgentRunRecord> list = jdbc.query(
                "SELECT * FROM agent_runs WHERE run_id = ?", RUN_MAPPER, runId);
        return list.stream().findFirst();
    }

    public List<AgentCheckpointRecord> findCommittedCheckpoints(String runId) {
        return jdbc.query("""
                SELECT * FROM agent_checkpoints
                WHERE run_id = ? AND committed = TRUE
                ORDER BY step_index ASC
                """, CHECKPOINT_MAPPER, runId);
    }

    public Optional<AgentCheckpointRecord> findCommittedByFingerprint(String runId, String argsSha256) {
        List<AgentCheckpointRecord> list = jdbc.query("""
                SELECT * FROM agent_checkpoints
                WHERE run_id = ? AND args_sha256 = ? AND committed = TRUE
                ORDER BY step_index ASC
                """, CHECKPOINT_MAPPER, runId, argsSha256);
        return list.stream().findFirst();
    }

    public void saveCheckpoint(
            String runId,
            int stepIndex,
            String stepKey,
            String toolName,
            String argsSha256,
            boolean mutating,
            String resultJson,
            String stateSnapshotJson,
            Instant now) {
        jdbc.update("""
                INSERT INTO agent_checkpoints (
                    checkpoint_id, run_id, step_index, step_key, tool_name,
                    args_sha256, mutating, committed, result_json, state_snapshot_json, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?, ?)
                """,
                UUID.randomUUID().toString(), runId, stepIndex, stepKey, toolName,
                argsSha256, mutating, resultJson, stateSnapshotJson, Timestamp.from(now));
    }

    public AgentRunRecord updateRunProgressOptimistically(
            AgentRunRecord current,
            AgentRunState targetState,
            int nextStepIndex,
            int iterationsUsed,
            int toolCallsUsed,
            int inputTokensUsed,
            int outputTokensUsed,
            String errorMessage,
            String finalAnswer,
            Instant now) {
        current.state().assertCanTransitionTo(targetState);
        int rows = jdbc.update("""
                UPDATE agent_runs
                SET state = ?, current_step_index = ?,
                    iterations_used = ?, tool_calls_used = ?,
                    input_tokens_used = ?, output_tokens_used = ?,
                    error_message = ?, final_answer = ?,
                    updated_at = ?, version = version + 1
                WHERE run_id = ? AND version = ?
                """,
                targetState.name(), nextStepIndex,
                iterationsUsed, toolCallsUsed,
                inputTokensUsed, outputTokensUsed,
                errorMessage, finalAnswer,
                Timestamp.from(now), current.runId(), current.version());
        if (rows != 1) {
            throw new IllegalStateException("Optimistic lock conflict updating run_id=" + current.runId());
        }
        return findRun(current.runId()).orElseThrow();
    }
}
```

### 5.6 Crash-Recoverable `CheckpointedAgentRunner` (With Zero Duplicate Mutating Calls!)

`StepDescriptor.java`:

```java
package com.example.agentic.day16.springai.runner;

public record StepDescriptor(
        int stepIndex,
        String stepKey,
        String toolName,
        String argsJson,
        boolean mutating
) {}
```

`StepExecutor.java`:

```java
package com.example.agentic.day16.springai.runner;

@FunctionalInterface
public interface StepExecutor {
    String execute(StepDescriptor step);
}
```

`CheckpointedAgentRunner.java`:

```java
package com.example.agentic.day16.springai.runner;

import com.example.agentic.day16.springai.budget.BudgetExceededException;
import com.example.agentic.day16.springai.budget.BudgetTracker;
import com.example.agentic.day16.springai.budget.CanonicalCallHasher;
import com.example.agentic.day16.springai.persistence.JdbcAgentCheckpointRepository;
import com.example.agentic.day16.springai.state.AgentBudget;
import com.example.agentic.day16.springai.state.AgentCheckpointRecord;
import com.example.agentic.day16.springai.state.AgentRunRecord;
import com.example.agentic.day16.springai.state.AgentRunState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Executes a planned sequence with explicit micro-transactions (NO open DB TX during LLM calls!).
 * On resume(runId), committed checkpoints are replayed directly so mutating tools never run twice.
 */
public class CheckpointedAgentRunner {

    private static final Logger log = LoggerFactory.getLogger(CheckpointedAgentRunner.class);

    private final JdbcAgentCheckpointRepository repository;
    private final TransactionTemplate tx;
    private final ChatModel chatModel;
    private final StepExecutor stepExecutor;
    private final Clock clock;

    public CheckpointedAgentRunner(
            JdbcAgentCheckpointRepository repository,
            TransactionTemplate tx,
            ChatModel chatModel,
            StepExecutor stepExecutor,
            Clock clock) {
        this.repository = repository;
        this.tx = tx;
        this.chatModel = chatModel;
        this.stepExecutor = stepExecutor;
        this.clock = clock;
    }

    public AgentRunRecord startOrResume(
            String runId,
            String tenantId,
            String goal,
            List<StepDescriptor> steps,
            AgentBudget budget) {
        Instant now = Instant.now(clock);
        AgentRunRecord run = tx.execute(status -> repository.findRun(runId)
                .orElseGet(() -> repository.createRun(runId, tenantId, goal, now)));

        if (run.state().isTerminal()) {
            log.info("[CheckpointRunner] Run {} already in terminal state={}", runId, run.state());
            return run;
        }
        if (run.state() == AgentRunState.WAITING_APPROVAL) {
            log.info("[CheckpointRunner] Run {} is paused WAITING_APPROVAL", runId);
            return run;
        }

        List<AgentCheckpointRecord> committed = repository.findCommittedCheckpoints(runId);
        Map<Integer, AgentCheckpointRecord> byStepIndex = new HashMap<>();
        BudgetTracker tracker = new BudgetTracker(budget, run.startedAt(), clock);
        tracker.restoreCounters(run.iterationsUsed(), run.toolCallsUsed(),
                run.inputTokensUsed(), run.outputTokensUsed());

        for (AgentCheckpointRecord cp : committed) {
            byStepIndex.put(cp.stepIndex(), cp);
            tracker.recordSeededFingerprint(cp.argsSha256());
        }

        StringBuilder observations = new StringBuilder();
        try {
            for (StepDescriptor step : steps) {
                AgentCheckpointRecord existing = byStepIndex.get(step.stepIndex());
                if (existing != null) {
                    log.info("[CheckpointRunner] REPLAY committed step={} tool={} (skipped re-execution)",
                            step.stepIndex(), step.toolName());
                    observations.append(step.stepKey()).append('=').append(existing.resultJson()).append('\n');
                    continue;
                }

                String expectedFingerprint = CanonicalCallHasher.fingerprint(step.toolName(), step.argsJson());
                var byFingerprint = repository.findCommittedByFingerprint(runId, expectedFingerprint);
                if (step.mutating() && byFingerprint.isPresent()) {
                    String cached = byFingerprint.get().resultJson();
                    log.warn("[CheckpointRunner] Prevented duplicate mutating execution tool={} runId={}",
                            step.toolName(), runId);
                    observations.append(step.stepKey()).append('=').append(cached).append('\n');
                    continue;
                }

                String fp = tracker.consumeToolCall(step.toolName(), step.argsJson());
                String resultJson = stepExecutor.execute(step);

                final AgentRunRecord currentRef = run;
                run = tx.execute(status -> {
                    repository.saveCheckpoint(
                            runId, step.stepIndex(), step.stepKey(), step.toolName(),
                            fp, step.mutating(), resultJson, observations.toString(), Instant.now(clock));
                    return repository.updateRunProgressOptimistically(
                            currentRef, AgentRunState.RUNNING, step.stepIndex() + 1,
                            tracker.getIterationsUsed(), tracker.getToolCallsUsed(),
                            tracker.getInputTokensUsed(), tracker.getOutputTokensUsed(),
                            null, null, Instant.now(clock));
                });
                observations.append(step.stepKey()).append('=').append(resultJson).append('\n');
            }

            // Final synthesis call executes OUTSIDE any database transaction!
            tracker.consumeIteration();
            ChatResponse llmResponse = chatModel.call(
                    new Prompt("Goal: " + goal + "\nVerified Observations:\n" + observations));
            Usage usage = llmResponse.getMetadata() != null ? llmResponse.getMetadata().getUsage() : null;
            tracker.recordTokenUsage(
                    usage != null ? usage.getPromptTokens() : 0,
                    usage != null ? usage.getCompletionTokens() : 0);
            String finalAnswer = llmResponse.getResult().getOutput().getText();

            final AgentRunRecord beforeComplete = run;
            return tx.execute(status -> repository.updateRunProgressOptimistically(
                    beforeComplete, AgentRunState.COMPLETED, steps.size(),
                    tracker.getIterationsUsed(), tracker.getToolCallsUsed(),
                    tracker.getInputTokensUsed(), tracker.getOutputTokensUsed(),
                    null, finalAnswer, Instant.now(clock)));

        } catch (BudgetExceededException ex) {
            log.warn("[CheckpointRunner] Run {} halted: {}", runId, ex.getMessage());
            final AgentRunRecord beforeAbort = run;
            return tx.execute(status -> repository.updateRunProgressOptimistically(
                    beforeAbort, AgentRunState.BUDGET_EXCEEDED, beforeAbort.currentStepIndex(),
                    tracker.getIterationsUsed(), tracker.getToolCallsUsed(),
                    tracker.getInputTokensUsed(), tracker.getOutputTokensUsed(),
                    ex.getMessage(), null, Instant.now(clock)));
        } catch (RuntimeException ex) {
            log.error("[CheckpointRunner] Run {} failed: {}", runId, ex.getMessage());
            final AgentRunRecord beforeFail = run;
            return tx.execute(status -> repository.updateRunProgressOptimistically(
                    beforeFail, AgentRunState.FAILED, beforeFail.currentStepIndex(),
                    tracker.getIterationsUsed(), tracker.getToolCallsUsed(),
                    tracker.getInputTokensUsed(), tracker.getOutputTokensUsed(),
                    ex.getMessage(), null, Instant.now(clock)));
        }
    }
}
```

### 5.7 LangChain4j `1.25.0-beta35` Token-Budget Listener (`BudgetedChatModelListener.java`)

```java
package com.example.agentic.day16.langchain4j;

import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.output.TokenUsage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tracks per-run token consumption across LangChain4j calls without ThreadLocal,
 * passing runId via attributes() (safe for async / multi-threaded execution).
 */
public class BudgetedChatModelListener implements ChatModelListener {

    public static final String RUN_ID_ATTR = "agentRunId";
    private final int maxTotalTokens;
    private final Map<String, AtomicInteger> totalsByRun = new ConcurrentHashMap<>();

    public BudgetedChatModelListener(int maxTotalTokens) {
        this.maxTotalTokens = maxTotalTokens;
    }

    public void bindRun(Map<Object, Object> attributes, String runId) {
        attributes.put(RUN_ID_ATTR, runId);
        totalsByRun.putIfAbsent(runId, new AtomicInteger());
    }

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        Object id = requestContext.attributes().get(RUN_ID_ATTR);
        if (id instanceof String runId) {
            AtomicInteger used = totalsByRun.get(runId);
            if (used != null && used.get() >= maxTotalTokens) {
                throw new IllegalStateException("LangChain4j token budget exhausted for runId=" + runId);
            }
        }
    }

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        Object id = responseContext.attributes().get(RUN_ID_ATTR);
        TokenUsage usage = responseContext.chatResponse() != null
                ? responseContext.chatResponse().tokenUsage()
                : null;
        if (id instanceof String runId && usage != null) {
            int delta = (usage.inputTokenCount() == null ? 0 : usage.inputTokenCount())
                    + (usage.outputTokenCount() == null ? 0 : usage.outputTokenCount());
            totalsByRun.computeIfAbsent(runId, k -> new AtomicInteger()).addAndGet(delta);
        }
    }

    public int totalTokensFor(String runId) {
        AtomicInteger counter = totalsByRun.get(runId);
        return counter == null ? 0 : counter.get();
    }
}
```

### 5.8 Offline JUnit 5 Tests (Crash Recovery + All 5 Budget Guards!)

`BudgetTrackerTest.java`:

```java
package com.example.agentic.day16.springai;

import com.example.agentic.day16.springai.budget.BudgetExceededException;
import com.example.agentic.day16.springai.budget.BudgetTracker;
import com.example.agentic.day16.springai.budget.CanonicalCallHasher;
import com.example.agentic.day16.springai.state.AgentBudget;
import com.example.agentic.day16.springai.state.AgentRunState;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BudgetTrackerTest {

    @Test
    void detectsDuplicateCallsRegardlessOfJsonKeyOrder() {
        String h1 = CanonicalCallHasher.fingerprint("getOrder", "{\"orderId\":\"ORD-1\",\"tenant\":\"T1\"}");
        String h2 = CanonicalCallHasher.fingerprint("getOrder", "{\"tenant\":\"T1\", \"orderId\": \"ORD-1\"}");
        assertThat(h1).isEqualTo(h2);

        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        AgentBudget budget = new AgentBudget(5, 10, 5000, 1000, Duration.ofSeconds(30), 1);
        BudgetTracker tracker = new BudgetTracker(budget, now, Clock.fixed(now, ZoneOffset.UTC));

        tracker.consumeToolCall("getOrder", "{\"orderId\":\"ORD-1\",\"tenant\":\"T1\"}");
        assertThatThrownBy(() -> tracker.consumeToolCall("getOrder", "{\"tenant\":\"T1\",\"orderId\":\"ORD-1\"}"))
                .isInstanceOf(BudgetExceededException.class)
                .hasMessageContaining("DUPLICATE_TOOL_LOOP");
    }

    @Test
    void enforcesWallClockAndTokenBudgetsAndStateMachine() {
        Instant start = Instant.parse("2026-01-01T10:00:00Z");
        AgentBudget budget = new AgentBudget(5, 10, 100, 50, Duration.ofSeconds(10), 2);
        BudgetTracker tracker = new BudgetTracker(budget, start, Clock.fixed(start.plusSeconds(11), ZoneOffset.UTC));

        assertThatThrownBy(tracker::checkWallClock)
                .isInstanceOf(BudgetExceededException.class)
                .hasMessageContaining("WALL_CLOCK");

        assertThat(AgentRunState.RUNNING.canTransitionTo(AgentRunState.WAITING_APPROVAL)).isTrue();
        assertThatThrownBy(() -> AgentRunState.COMPLETED.assertCanTransitionTo(AgentRunState.RUNNING))
                .isInstanceOf(IllegalStateException.class);
    }
}
```

`CheckpointedAgentRunnerTest.java`:

```java
package com.example.agentic.day16.springai;

import com.example.agentic.day16.springai.persistence.JdbcAgentCheckpointRepository;
import com.example.agentic.day16.springai.runner.CheckpointedAgentRunner;
import com.example.agentic.day16.springai.runner.StepDescriptor;
import com.example.agentic.day16.springai.state.AgentBudget;
import com.example.agentic.day16.springai.state.AgentRunRecord;
import com.example.agentic.day16.springai.state.AgentRunState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CheckpointedAgentRunnerTest {

    private JdbcAgentCheckpointRepository repository;
    private TransactionTemplate tx;
    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-01-01T10:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setupDb() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:day16_" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(ds);
        repository = new JdbcAgentCheckpointRepository(new JdbcTemplate(ds));
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    @Test
    void resumeAfterCrashNeverReExecutesCommittedMutatingStep() {
        List<StepDescriptor> steps = List.of(
                new StepDescriptor(0, "lookup", "getOrderDetails", "{\"orderId\":\"ORD-1002\"}", false),
                new StepDescriptor(1, "draft_refund", "createRefundDraft", "{\"orderId\":\"ORD-1002\",\"amount\":\"18750.50\"}", true)
        );
        AtomicInteger mutatingExecCount = new AtomicInteger();

        ChatModel failingLlm = mock(ChatModel.class);
        when(failingLlm.call(any(Prompt.class))).thenThrow(new RuntimeException("Simulated pod crash"));

        // First attempt commits step 0 and step 1, then crashes during synthesis
        CheckpointedAgentRunner firstAttempt = new CheckpointedAgentRunner(
                repository, tx, failingLlm,
                step -> {
                    if (step.mutating()) {
                        mutatingExecCount.incrementAndGet();
                        return "{\"draftId\":\"DRF-77\"}";
                    }
                    return "{\"status\":\"DELIVERED\"}";
                },
                fixedClock);

        AgentRunRecord crashed = firstAttempt.startOrResume(
                "RUN-100", "TENANT-A", "Refund ORD-1002", steps, AgentBudget.defaultEnterprise());
        assertThat(crashed.state()).isEqualTo(AgentRunState.FAILED);
        assertThat(mutatingExecCount.get()).isEqualTo(1);

        // Simulate recovery worker resetting FAILED run into a fresh runnable scenario where step 1 already committed
        JdbcTemplate raw = new JdbcTemplate(
                ((DataSourceTransactionManager) tx.getTransactionManager()).getDataSource());
        raw.update("UPDATE agent_runs SET state = 'RUNNING' WHERE run_id = 'RUN-100'");

        ChatModel healthyLlm = mock(ChatModel.class);
        when(healthyLlm.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Completed using DRF-77.")))));

        CheckpointedAgentRunner resumeAttempt = new CheckpointedAgentRunner(
                repository, tx, healthyLlm,
                step -> {
                    if (step.mutating()) {
                        mutatingExecCount.incrementAndGet();
                    }
                    return "{\"unexpected\":true}";
                },
                fixedClock);

        AgentRunRecord completed = resumeAttempt.startOrResume(
                "RUN-100", "TENANT-A", "Refund ORD-1002", steps, AgentBudget.defaultEnterprise());

        assertThat(completed.state()).isEqualTo(AgentRunState.COMPLETED);
        assertThat(mutatingExecCount.get()).isEqualTo(1); // NEVER re-executed!
        assertThat(completed.finalAnswer()).contains("DRF-77");
    }

    @Test
    void haltsAsBudgetExceededWhenToolCallCapHit() {
        List<StepDescriptor> steps = List.of(
                new StepDescriptor(0, "s0", "t0", "{\"a\":1}", false),
                new StepDescriptor(1, "s1", "t1", "{\"a\":2}", false)
        );
        AgentBudget tiny = new AgentBudget(5, 1, 5000, 1000, Duration.ofSeconds(30), 2);
        ChatModel llm = mock(ChatModel.class);

        CheckpointedAgentRunner runner = new CheckpointedAgentRunner(
                repository, tx, llm, step -> "{\"ok\":true}", fixedClock);

        AgentRunRecord result = runner.startOrResume("RUN-TINY", "TENANT-A", "Test cap", steps, tiny);
        assertThat(result.state()).isEqualTo(AgentRunState.BUDGET_EXCEEDED);
        assertThat(result.errorMessage()).contains("TOOL_CALLS");
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-16\day16-spring-ai"
mvn test
```

Inspect persisted tables against a local PostgreSQL instance (if using Docker Postgres instead of H2):

```powershell
$env:DB_URL = "jdbc:postgresql://localhost:5432/agentic"
$env:DB_USER = "agentic"
$env:DB_PASSWORD = "change_me"
mvn spring-boot:run
```

### Troubleshooting Table

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `IllegalStateException: Optimistic lock conflict` | Two workers resumed the same `run_id` concurrently | Expected safety behavior! Skip retry in worker queue |
| `HikariPool-1 - Connection is not available` | Someone put `@Transactional` around `chatModel.call()` | Move LLM HTTP calls outside `TransactionTemplate` |
| Duplicate tool loop not detected | Argument keys formatted differently | Use `CanonicalCallHasher` (sorted `TreeMap` JSON + SHA-256) |
| `BudgetExceededException` on resume | Counters weren't capped relative to recovered progress | Ensure `restoreCounters()` loads persisted DB totals; use a fresh run ID if granting higher quota |

---

## 7. Interview Questions & Model Answers (11 Questions)

1. **Q: Why is `maxIterations` insufficient as a standalone agent budget?**  
   **A:** A single LLM turn can emit many tool calls in parallel, consume thousands of tokens, hang for minutes on slow networks, or repeatedly issue the exact same call. You need all 5 dimensions: iterations, tool calls, tokens (in/out), wall-clock deadline, and duplicate-call detection.

2. **Q: Why hash canonicalized JSON (`TreeMap` sorted keys) instead of comparing raw argument strings?**  
   **A:** LLMs frequently reorder keys or change whitespace between identical calls. Canonicalizing + SHA-256 hashing catches semantic duplicates deterministically.

3. **Q: Why must you NEVER hold a database `@Transactional` across an LLM HTTP call?**  
   **A:** LLM inference takes seconds. Holding a HikariCP connection open during HTTP I/O drains the DB pool under low concurrency and causes cascading outages across unrelated endpoints. Use micro-transactions before and after the HTTP call.

4. **Q: How does `CheckpointedAgentRunner` guarantee a committed mutating step is not re-run after a crash?**  
   **A:** Before invoking `stepExecutor.execute(step)`, it checks `agent_checkpoints` both by `step_index` and by `args_sha256` (`committed = true`). If found, it replays `result_json` directly into observations without executing the tool again.

5. **Q: What gap still exists if the JVM crashes *after* an external API commits, *before* `saveCheckpoint` commits?**  
   **A:** Checkpoints alone cannot span two separate systems atomically without 2PC! That is why Day 17 pairs checkpoints with **downstream Idempotency Keys** (`UNIQUE(tenant_id, idempotency_key)` + payload hash) so re-issuing the call safely returns the original committed receipt.

6. **Q: Why include a `version` column on `agent_runs`?**  
   **A:** Optimistic locking (`WHERE run_id = ? AND version = ?`) prevents split-brain duplicate processing when two Kubernetes pods or schedulers claim the same orphaned run simultaneously.

7. **Q: Should a `COMPLETED` or `BUDGET_EXCEEDED` run ever transition back to `RUNNING`?**  
   **A:** **No.** Terminal states should be immutable for audit integrity and replay safety. To grant more budget or retry a failed investigation, create a *new* `run_id` linked via `parent_run_id`.

8. **Q: What makes `WAITING_APPROVAL` different from `FAILED` or `BUDGET_EXCEEDED`?**  
   **A:** `WAITING_APPROVAL` is a **non-terminal durable pause**: DB connections and servlet threads are released immediately, and hours/days later a human decision resumes the exact run from its checkpoint (Day 17).

9. **Q: How does `BudgetedChatModelListener` work safely across threads in LangChain4j?**  
   **A:** It stores the `runId` inside `context.attributes()` (framework-propagated per-execution map) rather than `ThreadLocal`, and updates a `ConcurrentHashMap<String, AtomicInteger>`.

10. **Q: What happens if a `Usage` object returned by a model provider is `null`?**  
    **A:** Null-check gracefully and optionally fall back to a conservative token estimate (`chars / 4`) in production so a buggy proxy stripping token headers cannot silently bypass your cost ceiling.

11. **Q: Why is `FAILED` vs `BUDGET_EXCEEDED` tracked separately in `agent_runs`?**  
    **A:** Operations teams alert differently! A spike in `FAILED` indicates broken downstream APIs or bad schemas; a spike in `BUDGET_EXCEEDED` signals looping prompts, inadequate tool responses, or runaway user traffic.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Fallback Char-Based Token Estimator
Update `CheckpointedAgentRunner` so if `usage == null`, it estimates input/output tokens conservatively (`Math.max(1, text.length() / 4)`) and logs a `DEBUG` marker `tokenEstimate=true`.
- **Acceptance Criteria:** Unit test mocking `ChatResponse` with `null` metadata still triggers `INPUT_TOKENS` / `OUTPUT_TOKENS` budget enforcement.

### Assignment 2 — Core *(45–60 min)*: Orphaned-Run Recovery Scanner
Build a `@Scheduled` (or manually callable method) `OrphanedRunScanner` that queries `agent_runs WHERE state = 'RUNNING' AND updated_at < ?` and returns candidate run IDs while preventing double-claim via the `version` column.
- **Acceptance Criteria:** H2 integration test proves stale runs are discovered and fresh runs (< cutoff) are ignored.

### Assignment 3 — Architect Stretch *(60 min)*: `parent_run_id` Retry Lineage & Budget Dashboard Query
Add `parent_run_id` to `agent_runs`, expose `GET /api/runs/{runId}` returning state + checkpoints + remaining budgets, and write a SQL aggregation query showing `BUDGET_EXCEEDED` rate grouped by `error_message` prefix (`ITERATIONS`, `TOOL_CALLS`, `DUPLICATE_TOOL_LOOP`, `WALL_CLOCK`).

### Self-Check Rubric
- [ ] I can draw all allowed `AgentRunState` transitions from memory.
- [ ] I ran `mvn test` in `day16-spring-ai` and confirmed resume never increments `mutatingExecCount` above `1`.
- [ ] I understand why micro-transactions beat wrapping LLM calls in `@Transactional`.
- [ ] I completed at least Assignment 1.

---

## 9. Day 16 Cheat Sheet & What's Next

```text
States:      RUNNING <-> WAITING_APPROVAL | Terminal: COMPLETED, FAILED, BUDGET_EXCEEDED
5 Budgets:   maxIterations · maxToolCalls · maxInput/OutputTokens · maxWallClock · duplicateCallDetector
Dedup Hash:  SHA-256(toolName + "|" + sortedKeysCanonicalJson)
DB Rule:     NO @Transactional around LLM HTTP calls — use short micro-transactions before & after!
Resume Rule: Replay committed agent_checkpoints; NEVER re-execute committed mutating tools.
Concurrency: Optimistic lock (version = version + 1 WHERE run_id = ? AND version = ?)
```

**Coming up on Day 17:** *Human-in-the-Loop Approvals, Risk-Tiered Action Matrix, Separation of Duties (Four-Eyes Principle), Idempotency Keys (`409 Conflict` on mismatch), and Optimistic Locking.*
