# Day 26 — State and Checkpoints: Durable Execution, Idempotency Keys, and Safe Resume

| Field | Value |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 26 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| H2 + Spring Data JPA` |
| **Deliverable** | `AgentRunEntity`, `AgentStepEntity` (unique `idempotency_key`), JPA repositories, per-step checkpoint persistence, and resume logic that skips already-`SUCCEEDED` steps |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 25 — Tool Selection and Authorization](./day-25-tool-selection-and-authorization.md) |
| **Next** | [Day 27 — Human-in-the-Loop](./day-27-human-in-the-loop.md) |

---

## 1. Concept (Simple English + Hinglish)

Until Day 25, if your Spring Boot server restarted halfway through a 5-step invoice run — or step 3 timed out while calling the ERP — **everything vanished**, or worse, retrying re-executed step 1 and step 2 and **created duplicate drafts!**

Today you add **durable state and checkpoints**:
- **State persistence:** Store every run (`AgentRunEntity`) and every step (`AgentStepEntity`) in a relational database (H2 locally today, PostgreSQL in Part V).
- **Checkpoints:** Save a JSON snapshot (`checkpointJson`) of accumulated observations and next step pointer after every completed step.
- **Idempotency key (`unique` DB constraint):** Every step gets a deterministic `idempotencyKey` (for example, `run-a1b2:s2:<actionHash>`). The database itself refuses duplicate step rows!
- **Safe resume:** When a failed/paused run is resumed, we load ordered steps, **skip every step whose status is already `SUCCEEDED`**, restore its saved output JSON into memory, and execute only remaining steps.

**Hinglish intuition:**
Socho aap video game khel rahe ho aur Level 3 pe light chali gayi.
- **Without checkpoints:** Level 1 se phir shuru karo! Billing mein iska matlab hota hai customer ka draft do baar ban jaana ya SMS do baar chala jaana!
- **With checkpoints + idempotency key:** Level 1 (`SUCCEEDED`) aur Level 2 (`SUCCEEDED`) DB mein save hain. Light aane pe `/resume` call karo -> system Level 1 aur Level 2 **skip** karega, unka saved output context mein load karega, aur seedha Level 3 se aage badhega!

### When to Use Durable Checkpoints — and When NOT to

- **Use checkpoints** for multi-step workflows that modify data, call slow external APIs, or pause for human approval (Day 27).
- **Do NOT force heavy DB checkpoints** onto single-turn read-only Q&A endpoints where simple retry is free and harmless.

---

## 2. Internals (Under the Hood)

Two classic Spring + JPA traps trip up engineers building durable agents:

1. **The single-`@Transactional` rollback trap:**
   - If you wrap the whole `for (step : steps)` loop inside one `@Transactional` method and step 3 throws an exception, Spring **rolls back step 1 and step 2 too!**
   - Then resuming re-executes step 1 and step 2 even though their external side effects already fired!
   - **Solution:** Use `TransactionTemplate` (programmatic per-step transactions). Commit `RUNNING` before calling the tool, execute the tool outside the DB transaction (never hold a DB connection open during an HTTP/LLM call!), then commit `SUCCEEDED` + `outputJson` + updated `checkpointJson` immediately!
2. **Optimistic locking & unique constraints:**
   - `@Version` on `AgentRunEntity` prevents two concurrent `/resume` requests from racing silently.
   - `@UniqueConstraint(name = "uk_agent_step_idempotency", columnNames = "idempotency_key")` on `AgentStepEntity` guarantees duplicate prevention at the **database level**, not just with an `if (exists)` check in Java.
3. **Why `columnDefinition = "TEXT"` instead of `@Lob`?**
   - `@Lob` behaves inconsistently across H2 and PostgreSQL (PostgreSQL maps `@Lob String` to large object OIDs). Plain `TEXT` works cleanly on both H2 and PostgreSQL!

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Start["POST /api/agent/runs"] --> CreateTx["Tx: Save AgentRunEntity + AgentStepEntity rows (PENDING)"]
    CreateTx --> Exec["executeWithResume(runId, user)"]
    Exec --> Load["Load Run + verify tenantId + load ordered Steps"]
    Load --> Loop{"Next Step"}
    Loop -- Status == SUCCEEDED --> Skip["SKIP execution, restore outputJson into context"]
    Skip --> Loop
    Loop -- PENDING or FAILED --> MarkRun["Tx: Set RUNNING + increment attemptCount"]
    MarkRun --> Tool["AuthorizedToolRegistry.invoke (outside DB tx)"]
    Tool -- Success --> CommitOK["Tx: Set SUCCEEDED + outputJson + save checkpointJson"]
    CommitOK --> Loop
    Tool -- Failure --> CommitFail["Tx: Set FAILED + errorDetails + keep checkpoint"]
    CommitFail --> EndFail["Return RunSnapshot (resumable)"]
    Loop -- All Done --> Finish["Tx: StateMachine -> REVIEW -> DONE"]
    Finish --> EndOK["Return RunSnapshot (DONE)"]
```

### Package Tree Diff (Cumulative from Day 25)

```text
src/main/java/com/example/agentic
├── api/
│   └── AgentRunPersistenceController.java     [NEW - Day 26]
├── application/
│   └── state/
│       └── AgentCheckpointService.java        [NEW - Day 26]
├── domain/
│   └── state/
│       ├── AgentCheckpoint.java               [NEW - Day 26]
│       ├── AgentRunSnapshot.java              [NEW - Day 26]
│       └── StepStatus.java                    [NEW - Day 26]
└── infrastructure/
    └── persistence/
        ├── AgentRunEntity.java                [NEW - Day 26]
        ├── AgentRunRepository.java            [NEW - Day 26]
        ├── AgentStepEntity.java               [NEW - Day 26]
        └── AgentStepRepository.java           [NEW - Day 26]
```

---

## 4. Dependencies & Configuration

### `pom.xml` (Delta)

Add Spring Data JPA and H2 (managed by Spring Boot `3.5.16` parent — zero manual versions required!).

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
</dependencies>
```

### `src/main/resources/application.yml` (Delta)

```yaml
spring:
  datasource:
    url: jdbc:h2:mem:agenticdb;MODE=PostgreSQL;DB_CLOSE_DELAY=-1
    driver-class-name: org.h2.Driver
    username: sa
    password: ""
  jpa:
    open-in-view: false
    hibernate:
      # PROTOTYPE ONLY for H2. Use Flyway + ddl-auto: validate in production!
      ddl-auto: update
    properties:
      hibernate:
        format_sql: true
  h2:
    console:
      enabled: true
      path: /h2-console
```

> Notice `MODE=PostgreSQL` helps catch SQL compatibility quirks early, and `open-in-view: false` prevents lazy-loading leaks during controller serialization.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 `StepStatus.java`, `AgentCheckpoint.java`, and `AgentRunSnapshot.java`

```java
package com.example.agentic.domain.state;

public enum StepStatus {
    PENDING,
    RUNNING,
    SUCCEEDED,
    FAILED,
    SKIPPED
}
```

```java
package com.example.agentic.domain.state;

import com.example.agentic.domain.agent.AgentState;

import java.time.Instant;
import java.util.Map;

public record AgentCheckpoint(
        String runId,
        AgentState state,
        int nextStepOrder,
        Map<String, Object> accumulatedContext,
        String lastError,
        Instant savedAt
) {
    public AgentCheckpoint {
        accumulatedContext = accumulatedContext == null ? Map.of() : Map.copyOf(accumulatedContext);
    }
}
```

```java
package com.example.agentic.domain.state;

import com.example.agentic.domain.agent.AgentState;

import java.time.Instant;
import java.util.List;

public record AgentRunSnapshot(
        String runId,
        String tenantId,
        String goal,
        AgentState state,
        String stopReason,
        String errorMessage,
        String checkpointJson,
        List<StepView> steps,
        Instant updatedAt
) {
    public record StepView(
            String stepId,
            int stepOrder,
            String actionName,
            String idempotencyKey,
            StepStatus status,
            int attemptCount,
            String outputJson,
            String errorDetails
    ) {
    }
}
```

### 5.2 `AgentRunEntity.java` and `AgentStepEntity.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.agent.AgentState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

@Entity
@Table(
        name = "agent_runs",
        indexes = {
                @Index(name = "idx_agent_runs_tenant", columnList = "tenant_id"),
                @Index(name = "idx_agent_runs_state", columnList = "state")
        }
)
public class AgentRunEntity {

    @Id
    @Column(name = "run_id", nullable = false, length = 64)
    private String runId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "requester_id", nullable = false, length = 64)
    private String requesterId;

    @Column(name = "goal", nullable = false, length = 1000)
    private String goal;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private AgentState state;

    @Column(name = "checkpoint_json", columnDefinition = "TEXT")
    private String checkpointJson;

    @Column(name = "stop_reason", length = 64)
    private String stopReason;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AgentRunEntity() {
    }

    public AgentRunEntity(
            String runId,
            String tenantId,
            String requesterId,
            String goal,
            AgentState state,
            Instant now
    ) {
        this.runId = runId;
        this.tenantId = tenantId;
        this.requesterId = requesterId;
        this.goal = goal;
        this.state = state;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public String getRunId() { return runId; }
    public String getTenantId() { return tenantId; }
    public String getRequesterId() { return requesterId; }
    public String getGoal() { return goal; }
    public AgentState getState() { return state; }
    public String getCheckpointJson() { return checkpointJson; }
    public String getStopReason() { return stopReason; }
    public String getErrorMessage() { return errorMessage; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void updateState(AgentState state, String stopReason, String errorMessage, Instant now) {
        this.state = state;
        this.stopReason = stopReason;
        this.errorMessage = errorMessage;
        this.updatedAt = now;
    }

    public void updateCheckpointJson(String checkpointJson, Instant now) {
        this.checkpointJson = checkpointJson;
        this.updatedAt = now;
    }
}
```

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.state.StepStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(
        name = "agent_steps",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_agent_step_idempotency", columnNames = "idempotency_key")
        },
        indexes = {
                @Index(name = "idx_agent_steps_run_order", columnList = "run_id, step_order")
        }
)
public class AgentStepEntity {

    @Id
    @Column(name = "step_id", nullable = false, length = 96)
    private String stepId;

    @Column(name = "run_id", nullable = false, length = 64)
    private String runId;

    @Column(name = "step_order", nullable = false)
    private int stepOrder;

    @Column(name = "action_name", nullable = false, length = 64)
    private String actionName;

    @Column(name = "idempotency_key", nullable = false, length = 180)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private StepStatus status;

    @Column(name = "input_json", nullable = false, columnDefinition = "TEXT")
    private String inputJson;

    @Column(name = "output_json", columnDefinition = "TEXT")
    private String outputJson;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "error_details", columnDefinition = "TEXT")
    private String errorDetails;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AgentStepEntity() {
    }

    public AgentStepEntity(
            String stepId,
            String runId,
            int stepOrder,
            String actionName,
            String idempotencyKey,
            String inputJson,
            Instant now
    ) {
        this.stepId = stepId;
        this.runId = runId;
        this.stepOrder = stepOrder;
        this.actionName = actionName;
        this.idempotencyKey = idempotencyKey;
        this.status = StepStatus.PENDING;
        this.inputJson = inputJson;
        this.attemptCount = 0;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public String getStepId() { return stepId; }
    public String getRunId() { return runId; }
    public int getStepOrder() { return stepOrder; }
    public String getActionName() { return actionName; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public StepStatus getStatus() { return status; }
    public String getInputJson() { return inputJson; }
    public String getOutputJson() { return outputJson; }
    public int getAttemptCount() { return attemptCount; }
    public String getErrorDetails() { return errorDetails; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void markRunning(Instant now) {
        this.status = StepStatus.RUNNING;
        this.attemptCount += 1;
        this.startedAt = now;
        this.errorDetails = null;
        this.updatedAt = now;
    }

    public void markSucceeded(String outputJson, Instant now) {
        this.status = StepStatus.SUCCEEDED;
        this.outputJson = outputJson;
        this.errorDetails = null;
        this.completedAt = now;
        this.updatedAt = now;
    }

    public void markFailed(String errorDetails, Instant now) {
        this.status = StepStatus.FAILED;
        this.errorDetails = errorDetails;
        this.updatedAt = now;
    }
}
```

### 5.3 Repositories

```java
package com.example.agentic.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AgentRunRepository extends JpaRepository<AgentRunEntity, String> {
}
```

```java
package com.example.agentic.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AgentStepRepository extends JpaRepository<AgentStepEntity, String> {

    List<AgentStepEntity> findByRunIdOrderByStepOrderAsc(String runId);

    Optional<AgentStepEntity> findByIdempotencyKey(String idempotencyKey);
}
```

### 5.4 `AgentCheckpointService.java`

Notice how we use `TransactionTemplate` so each step commits independently! If step 2 fails, step 1 remains `SUCCEEDED` in H2/PostgreSQL, and calling `executeWithResume` again **skips step 1 cleanly**.

```java
package com.example.agentic.application.state;

import com.example.agentic.application.agent.ActionHasher;
import com.example.agentic.application.agent.AgentStateMachine;
import com.example.agentic.application.tool.AuthorizedToolRegistry;
import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.security.AuthenticatedUser;
import com.example.agentic.domain.state.AgentCheckpoint;
import com.example.agentic.domain.state.AgentRunSnapshot;
import com.example.agentic.domain.state.StepStatus;
import com.example.agentic.domain.tool.ToolAuthorizationException;
import com.example.agentic.domain.tool.ToolExecutionContext;
import com.example.agentic.domain.tool.ToolResult;
import com.example.agentic.infrastructure.persistence.AgentRunEntity;
import com.example.agentic.infrastructure.persistence.AgentRunRepository;
import com.example.agentic.infrastructure.persistence.AgentStepEntity;
import com.example.agentic.infrastructure.persistence.AgentStepRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@Service
public class AgentCheckpointService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final AgentRunRepository runRepository;
    private final AgentStepRepository stepRepository;
    private final AuthorizedToolRegistry toolRegistry;
    private final ActionHasher actionHasher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public AgentCheckpointService(
            AgentRunRepository runRepository,
            AgentStepRepository stepRepository,
            AuthorizedToolRegistry toolRegistry,
            ActionHasher actionHasher,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate,
            Clock clock
    ) {
        this.runRepository = runRepository;
        this.stepRepository = stepRepository;
        this.toolRegistry = toolRegistry;
        this.actionHasher = actionHasher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    public AgentRunSnapshot createRun(String runId, AuthenticatedUser user, String goal, Plan plan) {
        Instant now = clock.instant();
        return transactionTemplate.execute(status -> {
            if (runRepository.existsById(runId)) {
                return buildSnapshot(runId, user);
            }

            AgentStateMachine machine = new AgentStateMachine(nowClock(now));
            machine.transitionTo(AgentState.PLAN, "Plan persisted");

            AgentRunEntity run = new AgentRunEntity(runId, user.tenantId(), user.userId(), goal, machine.currentState(), now);
            run.updateCheckpointJson(toJson(new AgentCheckpoint(runId, machine.currentState(), 1, Map.of(), null, now)), now);
            runRepository.save(run);

            int order = 1;
            for (PlanStep step : plan.steps()) {
                String hash = actionHasher.hash(step.action(), step.arguments());
                String idempotencyKey = runId + ":" + step.stepId() + ":" + hash.substring(0, 16);
                String persistentStepId = runId + "-" + step.stepId();
                AgentStepEntity entity = new AgentStepEntity(
                        persistentStepId,
                        runId,
                        order++,
                        step.action(),
                        idempotencyKey,
                        toJson(step.arguments()),
                        now
                );
                stepRepository.save(entity);
            }

            return buildSnapshot(runId, user);
        });
    }

    public AgentRunSnapshot executeWithResume(String runId, AuthenticatedUser user) {
        AgentRunEntity initialRun = loadAndVerifyTenant(runId, user);
        if (initialRun.getState() == AgentState.DONE) {
            return buildSnapshot(runId, user);
        }

        List<AgentStepEntity> steps = stepRepository.findByRunIdOrderByStepOrderAsc(runId);
        Map<String, Object> workingContext = new LinkedHashMap<>();

        for (AgentStepEntity step : steps) {
            if (step.getStatus() == StepStatus.SUCCEEDED) {
                // Critical resume invariant: never re-execute already-succeeded steps!
                workingContext.put(step.getStepId(), fromJson(step.getOutputJson()));
                continue;
            }

            markStepAndRunRunning(runId, step.getStepId());

            Map<String, Object> args = fromJson(step.getInputJson());
            ToolExecutionContext context = new ToolExecutionContext(
                    runId, step.getStepId(), user, null, clock.instant());

            ToolResult result;
            try {
                result = toolRegistry.invoke(step.getActionName(), args, context);
            } catch (RuntimeException ex) {
                markStepAndRunFailed(runId, step.getStepId(), step.getStepOrder(), workingContext, ex.getMessage());
                return buildSnapshot(runId, user);
            }

            if (!result.success()) {
                markStepAndRunFailed(runId, step.getStepId(), step.getStepOrder(), workingContext, result.errorMessage());
                return buildSnapshot(runId, user);
            }

            workingContext.put(step.getStepId(), result.data());
            markStepSucceededAndCheckpoint(
                    runId, step.getStepId(), step.getStepOrder() + 1, toJson(result.data()), workingContext);
        }

        markRunCompleted(runId, workingContext);
        return buildSnapshot(runId, user);
    }

    public AgentRunSnapshot getRun(String runId, AuthenticatedUser user) {
        return buildSnapshot(runId, user);
    }

    private void markStepAndRunRunning(String runId, String stepId) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = clock.instant();
            AgentRunEntity run = runRepository.findById(runId).orElseThrow();
            run.updateState(AgentState.ACT, null, null, now);
            AgentStepEntity step = stepRepository.findById(stepId).orElseThrow();
            step.markRunning(now);
            runRepository.save(run);
            stepRepository.save(step);
        });
    }

    private void markStepSucceededAndCheckpoint(
            String runId,
            String stepId,
            int nextStepOrder,
            String outputJson,
            Map<String, Object> workingContext
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = clock.instant();
            AgentStepEntity step = stepRepository.findById(stepId).orElseThrow();
            step.markSucceeded(outputJson, now);
            stepRepository.save(step);

            AgentRunEntity run = runRepository.findById(runId).orElseThrow();
            AgentCheckpoint checkpoint = new AgentCheckpoint(
                    runId, AgentState.PLAN, nextStepOrder, workingContext, null, now);
            run.updateState(AgentState.PLAN, null, null, now);
            run.updateCheckpointJson(toJson(checkpoint), now);
            runRepository.save(run);
        });
    }

    private void markStepAndRunFailed(
            String runId,
            String stepId,
            int failedOrder,
            Map<String, Object> workingContext,
            String errorMessage
    ) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = clock.instant();
            AgentStepEntity step = stepRepository.findById(stepId).orElseThrow();
            step.markFailed(errorMessage, now);
            stepRepository.save(step);

            AgentRunEntity run = runRepository.findById(runId).orElseThrow();
            AgentCheckpoint checkpoint = new AgentCheckpoint(
                    runId, AgentState.FAILED, failedOrder, workingContext, errorMessage, now);
            run.updateState(AgentState.FAILED, "STEP_FAILED", errorMessage, now);
            run.updateCheckpointJson(toJson(checkpoint), now);
            runRepository.save(run);
        });
    }

    private void markRunCompleted(String runId, Map<String, Object> workingContext) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = clock.instant();
            AgentRunEntity run = runRepository.findById(runId).orElseThrow();
            AgentStateMachine machine = new AgentStateMachine(AgentState.PLAN, nowClock(now));
            machine.transitionTo(AgentState.REVIEW, "All persisted steps succeeded");
            machine.transitionTo(AgentState.DONE, "Checkpoints finalized");
            AgentCheckpoint checkpoint = new AgentCheckpoint(
                    runId, AgentState.DONE, 0, workingContext, null, now);
            run.updateState(AgentState.DONE, "COMPLETED", null, now);
            run.updateCheckpointJson(toJson(checkpoint), now);
            runRepository.save(run);
        });
    }

    private AgentRunEntity loadAndVerifyTenant(String runId, AuthenticatedUser user) {
        AgentRunEntity run = runRepository.findById(runId)
                .orElseThrow(() -> new NoSuchElementException("Unknown runId: " + runId));
        if (!run.getTenantId().equals(user.tenantId())) {
            throw new ToolAuthorizationException("Tenant mismatch for runId: " + runId);
        }
        return run;
    }

    private AgentRunSnapshot buildSnapshot(String runId, AuthenticatedUser user) {
        AgentRunEntity run = loadAndVerifyTenant(runId, user);
        List<AgentRunSnapshot.StepView> stepViews = stepRepository.findByRunIdOrderByStepOrderAsc(runId).stream()
                .map(s -> new AgentRunSnapshot.StepView(
                        s.getStepId(), s.getStepOrder(), s.getActionName(),
                        s.getIdempotencyKey(), s.getStatus(), s.getAttemptCount(),
                        s.getOutputJson(), s.getErrorDetails()))
                .toList();
        return new AgentRunSnapshot(
                run.getRunId(), run.getTenantId(), run.getGoal(), run.getState(),
                run.getStopReason(), run.getErrorMessage(), run.getCheckpointJson(),
                stepViews, run.getUpdatedAt()
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize checkpoint JSON", ex);
        }
    }

    private Map<String, Object> fromJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize checkpoint JSON", ex);
        }
    }

    private Clock nowClock(Instant instant) {
        return Clock.fixed(instant, clock.getZone());
    }
}
```

### 5.5 `AgentRunPersistenceController.java`

```java
package com.example.agentic.api;

import com.example.agentic.application.state.AgentCheckpointService;
import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.security.AuthenticatedUser;
import com.example.agentic.domain.state.AgentRunSnapshot;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/agent/runs")
public class AgentRunPersistenceController {

    private final AgentCheckpointService checkpointService;
    private final Clock clock;

    public AgentRunPersistenceController(AgentCheckpointService checkpointService, Clock clock) {
        this.checkpointService = checkpointService;
        this.clock = clock;
    }

    @PostMapping
    public AgentRunSnapshot startDurableRun(
            @RequestHeader("X-Dev-User-Id") String userId,
            @RequestHeader("X-Dev-Tenant-Id") String tenantId,
            @RequestHeader("X-Dev-Roles") String roles,
            @RequestHeader("X-Dev-Scopes") String scopes,
            @Valid @RequestBody DurableRunRequest request
    ) {
        AuthenticatedUser user = new AuthenticatedUser(userId.trim(), tenantId.trim(), splitCsv(roles), splitCsv(scopes));
        String runId = (request.runId() != null && !request.runId().isBlank())
                ? request.runId().trim()
                : "drun-" + UUID.randomUUID().toString().substring(0, 8);

        Plan plan = new Plan(
                "plan-" + runId,
                request.goal(),
                "FIXED_DETERMINISTIC",
                List.of(
                        new PlanStep("s1", "check_inventory", List.of(),
                                Map.of("sku", request.sku()), List.of("valid_sku"), "stock"),
                        new PlanStep("s2", "calculate_invoice_draft", List.of("s1"),
                                Map.of("customerId", request.customerId(), "sku", request.sku(), "qty", request.qty()),
                                List.of("stock_checked"), "draft")
                ),
                List.of("Durable 2-step draft flow"),
                clock.instant()
        );

        checkpointService.createRun(runId, user, request.goal(), plan);
        return checkpointService.executeWithResume(runId, user);
    }

    @PostMapping("/{runId}/resume")
    public AgentRunSnapshot resume(
            @PathVariable String runId,
            @RequestHeader("X-Dev-User-Id") String userId,
            @RequestHeader("X-Dev-Tenant-Id") String tenantId,
            @RequestHeader("X-Dev-Roles") String roles,
            @RequestHeader("X-Dev-Scopes") String scopes
    ) {
        AuthenticatedUser user = new AuthenticatedUser(userId.trim(), tenantId.trim(), splitCsv(roles), splitCsv(scopes));
        return checkpointService.executeWithResume(runId, user);
    }

    @GetMapping("/{runId}")
    public AgentRunSnapshot get(
            @PathVariable String runId,
            @RequestHeader("X-Dev-User-Id") String userId,
            @RequestHeader("X-Dev-Tenant-Id") String tenantId,
            @RequestHeader("X-Dev-Roles") String roles,
            @RequestHeader("X-Dev-Scopes") String scopes
    ) {
        AuthenticatedUser user = new AuthenticatedUser(userId.trim(), tenantId.trim(), splitCsv(roles), splitCsv(scopes));
        return checkpointService.getRun(runId, user);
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

    public record DurableRunRequest(
            String runId,
            @NotBlank String goal,
            @NotBlank String customerId,
            @NotBlank String sku,
            int qty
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

### Command Prompt (Notice the Partial Failure -> Resume Flow!)

```bat
curl.exe -s -X POST http://localhost:8080/api/agent/runs -H "Content-Type: application/json" -H "X-Dev-User-Id: u-101" -H "X-Dev-Tenant-Id: tenant-A" -H "X-Dev-Roles: VIEWER" -H "X-Dev-Scopes: inventory:read" -d "{\"runId\":\"demo-resume-1\",\"goal\":\"Draft invoice\",\"customerId\":\"R-104\",\"sku\":\"OIL-1L\",\"qty\":3}"

curl.exe -s -X POST http://localhost:8080/api/agent/runs/demo-resume-1/resume -H "X-Dev-User-Id: clerk-1" -H "X-Dev-Tenant-Id: tenant-A" -H "X-Dev-Roles: BILLING_CLERK" -H "X-Dev-Scopes: inventory:read,invoice:draft"
```

### PowerShell

```powershell
# Step 1 succeeds (inventory:read), Step 2 fails (VIEWER lacks invoice:draft)
curl.exe -s -X POST http://localhost:8080/api/agent/runs `
  -H "Content-Type: application/json" `
  -H "X-Dev-User-Id: u-101" `
  -H "X-Dev-Tenant-Id: tenant-A" `
  -H "X-Dev-Roles: VIEWER" `
  -H "X-Dev-Scopes: inventory:read" `
  -d '{"runId":"demo-resume-1","goal":"Draft invoice","customerId":"R-104","sku":"OIL-1L","qty":3}' | ConvertFrom-Json | ConvertTo-Json -Depth 5

# Resume as BILLING_CLERK: Step 1 stays attemptCount=1 (SKIPPED!), Step 2 succeeds!
curl.exe -s -X POST http://localhost:8080/api/agent/runs/demo-resume-1/resume `
  -H "X-Dev-User-Id: clerk-1" `
  -H "X-Dev-Tenant-Id: tenant-A" `
  -H "X-Dev-Roles: BILLING_CLERK" `
  -H "X-Dev-Scopes: inventory:read,invoice:draft" | ConvertFrom-Json | ConvertTo-Json -Depth 5
```

---

## 7. Expected Output

**After First Run (Step 1 `SUCCEEDED`, Step 2 `FAILED`):**

```json
{
  "runId": "demo-resume-1",
  "tenantId": "tenant-A",
  "goal": "Draft invoice",
  "state": "FAILED",
  "stopReason": "STEP_FAILED",
  "errorMessage": "Insufficient role for tool: calculate_invoice_draft",
  "steps": [
    {
      "stepId": "demo-resume-1-s1",
      "stepOrder": 1,
      "actionName": "check_inventory",
      "status": "SUCCEEDED",
      "attemptCount": 1,
      "outputJson": "{\"tenantId\":\"tenant-A\",\"sku\":\"OIL-1L\",\"availableQty\":45}"
    },
    {
      "stepId": "demo-resume-1-s2",
      "stepOrder": 2,
      "actionName": "calculate_invoice_draft",
      "status": "FAILED",
      "attemptCount": 1,
      "errorDetails": "Insufficient role for tool: calculate_invoice_draft"
    }
  ]
}
```

**After Resume (Step 1 skipped — `attemptCount` stays `1`!):**

```json
{
  "runId": "demo-resume-1",
  "tenantId": "tenant-A",
  "goal": "Draft invoice",
  "state": "DONE",
  "stopReason": "COMPLETED",
  "errorMessage": null,
  "steps": [
    {
      "stepId": "demo-resume-1-s1",
      "stepOrder": 1,
      "actionName": "check_inventory",
      "status": "SUCCEEDED",
      "attemptCount": 1
    },
    {
      "stepId": "demo-resume-1-s2",
      "stepOrder": 2,
      "actionName": "calculate_invoice_draft",
      "status": "SUCCEEDED",
      "attemptCount": 2,
      "outputJson": "{\"total\":\"5827.50\",\"status\":\"DRAFT_ONLY\"}"
    }
  ]
}
```

---

## 8. Tests (`AgentStepRepositoryTest.java` + `AgentCheckpointServiceTest.java`)

```java
package com.example.agentic.infrastructure.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertThrows;

@DataJpaTest
class AgentStepRepositoryTest {

    @Autowired
    private AgentStepRepository stepRepository;

    @Test
    void enforcesUniqueIdempotencyKeyConstraint() {
        Instant now = Instant.parse("2026-12-26T08:00:00Z");

        AgentStepEntity first = new AgentStepEntity(
                "run1-s1", "run1", 1, "check_inventory", "run1:s1:abc123", "{\"sku\":\"OIL-1L\"}", now);
        stepRepository.saveAndFlush(first);

        AgentStepEntity duplicate = new AgentStepEntity(
                "run1-s1-dup", "run1", 2, "check_inventory", "run1:s1:abc123", "{\"sku\":\"OIL-1L\"}", now);

        assertThrows(DataIntegrityViolationException.class,
                () -> stepRepository.saveAndFlush(duplicate));
    }
}
```

```java
package com.example.agentic.application.state;

import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.security.AuthenticatedUser;
import com.example.agentic.domain.state.AgentRunSnapshot;
import com.example.agentic.domain.state.StepStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
class AgentCheckpointServiceTest {

    @Autowired
    private AgentCheckpointService checkpointService;

    @Test
    void resumesFailedRunAndSkipsAlreadySucceededStep() {
        String runId = "test-resume-1";
        AuthenticatedUser viewer = new AuthenticatedUser(
                "u-viewer", "tenant-A", Set.of("VIEWER"), Set.of("inventory:read"));
        AuthenticatedUser clerk = new AuthenticatedUser(
                "u-clerk", "tenant-A", Set.of("BILLING_CLERK"), Set.of("inventory:read", "invoice:draft"));

        Plan plan = new Plan(
                "p-1",
                "Draft invoice",
                "FIXED_DETERMINISTIC",
                List.of(
                        new PlanStep("s1", "check_inventory", List.of(),
                                Map.of("sku", "OIL-1L"), List.of(), "stock"),
                        new PlanStep("s2", "calculate_invoice_draft", List.of("s1"),
                                Map.of("customerId", "R-104", "sku", "OIL-1L", "qty", 2), List.of(), "draft")
                ),
                List.of(),
                Instant.now()
        );

        checkpointService.createRun(runId, viewer, "Draft invoice", plan);
        AgentRunSnapshot firstAttempt = checkpointService.executeWithResume(runId, viewer);

        assertEquals(AgentState.FAILED, firstAttempt.state());
        assertEquals(StepStatus.SUCCEEDED, firstAttempt.steps().get(0).status());
        assertEquals(1, firstAttempt.steps().get(0).attemptCount());
        assertEquals(StepStatus.FAILED, firstAttempt.steps().get(1).status());

        AgentRunSnapshot resumed = checkpointService.executeWithResume(runId, clerk);

        assertEquals(AgentState.DONE, resumed.state());
        assertEquals(1, resumed.steps().get(0).attemptCount(), "Already-succeeded step must NOT re-run");
        assertEquals(2, resumed.steps().get(1).attemptCount());
        assertEquals(StepStatus.SUCCEEDED, resumed.steps().get(1).status());
    }
}
```

---

## 9. Common Errors & Debugging

1. **Step 1 re-runs after Step 2 fails:**
   - **Cause:** Calling method annotated with `@Transactional` wraps all steps into one transaction that rolls back Step 1 on exception.
   - **Fix:** Commit per step with `TransactionTemplate`, executing external tool calls outside the DB transaction.
2. **PostgreSQL throws `ERROR: column "checkpoint_json" is of type oid`:**
   - **Cause:** Using `@Lob` on a `String` field.
   - **Fix:** Use `@Column(columnDefinition = "TEXT")` for H2 + PostgreSQL portability.
3. **`ObjectOptimisticLockingFailureException` on parallel `/resume` calls:**
   - **Cause:** Two workers tried to update the same `AgentRunEntity` concurrently.
   - **Fix:** Expected safety behavior from `@Version`! Return `409 Conflict` or let only the winning worker proceed.
4. **Calling `save()` in `@DataJpaTest` without `flush()` misses the unique constraint exception:**
   - **Cause:** Hibernate batches inserts until flush/commit.
   - **Fix:** Use `saveAndFlush(...)` inside `assertThrows(DataIntegrityViolationException.class, ...)`.

---

## 10. Production Considerations & Engineering Rules

| Concern | Day 26 Prototype | Production Standard |
| :--- | :--- | :--- |
| **Database** | In-memory H2 + `ddl-auto: update` | PostgreSQL + Flyway migrations + `ddl-auto: validate` |
| **Resumption trigger** | Manual `POST /resume` | Outbox + Kafka / scheduled recovery sweeper |
| **Stuck `RUNNING` steps** | No lease timeout | Lease expiry (`lockedUntil`) + reaper job |
| **Payload retention** | Stored forever | Retention TTL + PII redaction policy |

**Engineering Rules applied today:**
- **Rule 4:** Enforce `idempotency_key` unique constraints for operations that modify state or run external tools.
- **Rule 6:** Track `attemptCount` so broken steps cannot retry infinitely.
- **Rule 11:** Clearly isolate H2 + `ddl-auto: update` as local dev setup versus PostgreSQL + Flyway in production.

---

## 11. Real-World Example: ERP Timeout Recovery Without Double Invoicing

A distributor submits a 50-carton order. Step 1 reserves stock in the warehouse DB (`SUCCEEDED`). Step 2 calls the billing ERP, which times out due to a brief network blip (`FAILED`). When the retry job resumes the run:
- Step 1 is skipped immediately (`attemptCount` stays `1` — no double stock reservation!).
- Step 2 retries safely using its deterministic `idempotencyKey`, finishes cleanly, and advances the run checkpoint to `DONE`.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Draw the difference between a single DB transaction vs per-step checkpoint commits.
2. **10 min — Architecture:** Trace `executeWithResume` when Step 1 is `SUCCEEDED` and Step 2 is `FAILED`.
3. **40 min — Coding:** Add JPA/H2 dependencies, entities, repositories, `AgentCheckpointService`, and controller.
4. **10 min — Testing:** Run `AgentStepRepositoryTest` and `AgentCheckpointServiceTest`, plus the `curl.exe` resume demo.
5. **10 min — Notes:** Note how you would handle a pod crashing *after* `step.markRunning()` before `step.markSucceeded()`.

### Assignment
Add a `maxAttempts` check (`3`) inside `executeWithResume` so a permanently failing step returns `STOP_MAX_ATTEMPTS_REACHED` instead of retrying forever. Add a JUnit test verifying the cap.

### Definition of Done
- [ ] `AgentRunEntity` and `AgentStepEntity` persist in H2 with unique `idempotency_key` constraint.
- [ ] `@DataJpaTest` proves duplicate `idempotency_key` throws `DataIntegrityViolationException`.
- [ ] Resume test proves already-`SUCCEEDED` steps keep `attemptCount == 1`.
- [ ] External tool calls execute outside open DB transactions.
- [ ] Changes committed to Git with notes recorded.

---

## 13. Interview Questions

1. **Why must external LLM/tool calls happen outside a database transaction?**
   *Answer:* Holding a DB connection open for seconds during network I/O starves the HikariCP connection pool and increases lock contention. Commit `RUNNING`, release the transaction, invoke the tool, then commit the outcome.
2. **Why is a Java `if (exists)` check not sufficient for idempotency?**
   *Answer:* Two concurrent requests can both see `exists == false` and insert duplicates (check-then-act race). A database `UNIQUE` constraint on `idempotency_key` enforces atomicity under concurrency.
3. **Why use `TransactionTemplate` per step instead of one `@Transactional` method on the loop?**
   *Answer:* A single transaction rolls back already-completed steps when a later step fails, causing duplicate side effects on retry. Per-step transactions preserve durable checkpoints.
4. **What does `@Version` protect against on `AgentRunEntity`?**
   *Answer:* Optimistic locking catches concurrent updates (for example, two simultaneous `/resume` requests) and rejects the stale write rather than overwriting checkpoint state silently.
5. **Why is `columnDefinition = "TEXT"` safer than `@Lob` in a Spring Boot project targeting H2 and PostgreSQL?**
   *Answer:* PostgreSQL maps `@Lob String` to OID large objects requiring special stream handling, whereas `TEXT` maps consistently to character strings on both H2 and PostgreSQL.
