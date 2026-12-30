# Day 71 — Long-Running Agents

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 71 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| H2 + Spring Data JPA` |
| **Deliverable** | `LongRunningWorkflowEntity` (optimistic `@Version` locking!), `LongRunningWorkflowRepository`, `LongRunningWorkflowService` (`TransactionTemplate` per step!), `POST /api/workflows/{id}/pause`, `/resume`, `/cancel` (idempotent duplicate `/resume`!), and H2 integration + `@WebMvcTest` tests |
| **Navigation** | [← Day 70 — Reflection and Critique](./day-70-reflection-and-critique.md) · [Index](../README.md) · [Day 72 — Browser / Computer-Use Safety →](./day-72-browser-computer-use-safety.md) |

---

## 1. Concept

### Simple English
Normal REST calls finish in 200 ms. Real enterprise agent workflows often take **minutes, hours, or days** — waiting for a slow vendor ERP, a human manager's budget sign-off, or a server restart during deployment!

Today you make agent execution **durable, interruptible, and safe under concurrent retries**:
- **Persistent checkpoints (`LongRunningWorkflowEntity`):** Every workflow row lives in H2 (PostgreSQL in prod) with `status`, `currentStepIndex`, `checkpointJson`, `pauseRequested`, `cancelRequested`, and **`@Version Long version`**.
- **Per-step transactions (`TransactionTemplate`):** NEVER wrap a multi-step agent loop inside one giant `@Transactional` method! Commit after *each* step so a failure at Step 3 never rolls back Step 1 and Step 2.
- **Explicit lifecycle endpoints:**
  - `POST /api/workflows` — create & run until completion, pause, cancel, or failure.
  - `POST /api/workflows/{id}/pause` — cleanly pause at checkpoint.
  - `POST /api/workflows/{id}/resume` — resume from `currentStepIndex` **skipping already-completed steps**! Duplicate `/resume` calls on `RUNNING` or `COMPLETED` return HTTP 200 with `idempotentNoOp = true` (zero double execution!).
  - `POST /api/workflows/{id}/cancel` — mark cancelled; cancelled workflows CANNOT be silently resumed (HTTP 409 Conflict).
- **Optimistic locking (`@Version`):** If two ops engineers click **Resume** at the exact same millisecond, Hibernate rejects the stale write with `ObjectOptimisticLockingFailureException` instead of running the same step twice!

### Natural Hinglish
Socho ek wholesale procurement agent 4 steps chalata hai: vendor check → budget check → stock quote reserve → PO draft create.
Step 2 ke baad manager bolta hai: *"Ruk jao (`pause`), pehle client se baat karni hai!"* Ya server Kubernetes pe restart ho jaata hai!
- **In-memory workflow:** Sab gaya! Wapas Step 0 se chalao — duplicate stock reservation ho gaya!
- **Durable workflow (`H2/JPA + @Version + idempotent /resume`):** DB mein saved hai `currentStepIndex = 2, status = PAUSED`.
  - `/resume` call karo -> Step 0 aur Step 1 **skip**, seedha Step 2 se start!
  - Galti se network retry ki wajah se `/resume` **do baar** hit ho gaya -> dusri call **idempotent no-op** return karegi (`idempotentNoOp: true`), dobara execute **nahi** karegi!
  - `/cancel` ke baad `/resume` call karo -> seedha `409 Conflict`!

### Why & When to Use It (and When NOT to)
- **Use durable long-running workflows when:**
  - Workflows wait for human intervention, external batch jobs, or take more than a single HTTP timeout window.
  - Re-running an earlier step would cause duplicate charges, stock holds, or emails.
- **Do NOT use it when:**
  - A fast stateless read-only Q&A finishes in < 1 second and is safe to retry from scratch.

---

## 2. Internals (Under the Hood)

1. **Why `@Version` Optimistic Locking?**
   Hibernate appends `WHERE id = ? AND version = ?` to every `UPDATE`. Two threads reading `version = 2` race to claim Step 2; exactly **one** succeeds (`version` becomes `3`), and the second throws `ObjectOptimisticLockingFailureException`. We catch that exception, reload the latest committed row, and return either a safe `idempotentNoOp` (if already `RUNNING`/`COMPLETED`) or HTTP `409 Conflict`.
2. **Programmatic `TransactionTemplate` (No Held DB Connections!):**
   - Short Tx 1: Claim step / mark `RUNNING`.
   - Outside DB Tx: Run the step handler (which in production calls an external API or LLM).
   - Short Tx 2: Re-check row version, increment `currentStepIndex`, store updated `checkpointJson`, and honor any `pauseRequested` / `cancelRequested` flag set by another HTTP request while the step was running!
3. **`columnDefinition = "TEXT"` (Not `@Lob`):**
   Plain `TEXT` avoids H2 vs PostgreSQL OID mapping mismatches for JSON checkpoints.
4. **Cooperative Pause & Cancel:**
   External `/pause` and `/cancel` HTTP requests write `pauseRequested = true` / `cancelRequested = true` (or transition immediately if `PENDING`/`PAUSED`/`FAILED`). The running step loop checks those flags between every step so workflows stop cleanly at checkpoint boundaries instead of corrupting mid-step state!

---

## 3. Architecture & Request Flow

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> RUNNING: Start / Step Loop
    PENDING --> PAUSED: POST /pause
    PENDING --> CANCELLED: POST /cancel
    RUNNING --> PAUSED: pauseRequested between steps
    RUNNING --> CANCELLED: cancelRequested between steps
    RUNNING --> COMPLETED: All 4 steps finished
    RUNNING --> FAILED: Step exception
    PAUSED --> RUNNING: POST /resume (from currentStepIndex)
    FAILED --> RUNNING: POST /resume (retry failed step)
    PAUSED --> CANCELLED: POST /cancel
    FAILED --> CANCELLED: POST /cancel
    COMPLETED --> [*]
    CANCELLED --> [*]
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/advanced/
└── longrunning/                                [NEW - Day 71]
    ├── WorkflowStatus.java
    ├── WorkflowExceptions.java
    ├── WorkflowDtos.java
    ├── LongRunningWorkflowEntity.java
    ├── LongRunningWorkflowRepository.java
    ├── WorkflowStepHandlers.java
    ├── LongRunningWorkflowService.java
    └── LongRunningWorkflowController.java
src/test/java/com/example/agentic/advanced/longrunning/ [NEW - Day 71]
├── LongRunningWorkflowIntegrationTest.java
└── LongRunningWorkflowControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas
Add Spring Data JPA and H2 (versions managed by Spring Boot `3.5.16` parent — zero manual versions!):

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
  h2:
    console:
      enabled: true
      path: /h2-console
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Status, Exceptions & DTOs (`WorkflowStatus.java`, `WorkflowExceptions.java`, `WorkflowDtos.java`)

```java
package com.example.agentic.advanced.longrunning;

public enum WorkflowStatus {
    PENDING,
    RUNNING,
    PAUSED,
    COMPLETED,
    CANCELLED,
    FAILED
}
```

```java
package com.example.agentic.advanced.longrunning;

public final class WorkflowExceptions {

    private WorkflowExceptions() {
    }

    public static class WorkflowNotFoundException extends RuntimeException {
        public WorkflowNotFoundException(String id) {
            super("Workflow not found: " + id);
        }
    }

    public static class WorkflowConflictException extends RuntimeException {
        public WorkflowConflictException(String message) {
            super(message);
        }
    }
}
```

```java
package com.example.agentic.advanced.longrunning;

import jakarta.validation.constraints.NotBlank;

import java.time.Instant;
import java.util.Map;

public final class WorkflowDtos {

    private WorkflowDtos() {
    }

    public record StartWorkflowRequest(
            @NotBlank String workflowType,
            @NotBlank String sku,
            @NotBlank String customerId,
            boolean startPaused,
            Integer pauseAfterStep
    ) {
    }

    public record WorkflowActionRequest(
            String operator,
            String note
    ) {
    }

    public record WorkflowResponse(
            String id,
            String workflowType,
            WorkflowStatus status,
            int currentStepIndex,
            int totalSteps,
            Long version,
            boolean pauseRequested,
            boolean cancelRequested,
            boolean idempotentNoOp,
            Map<String, String> checkpointData,
            String lastError,
            String humanNote,
            String message,
            Instant updatedAt
    ) {
        public WorkflowResponse {
            checkpointData = checkpointData == null ? Map.of() : Map.copyOf(checkpointData);
        }
    }
}
```

### 5.2 JPA Entity & Repository (`LongRunningWorkflowEntity.java`, `LongRunningWorkflowRepository.java`)

```java
package com.example.agentic.advanced.longrunning;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

@Entity
@Table(name = "long_running_workflows")
public class LongRunningWorkflowEntity {

    @Id
    @Column(length = 64, nullable = false)
    private String id;

    @Column(name = "workflow_type", length = 64, nullable = false)
    private String workflowType;

    @Enumerated(EnumType.STRING)
    @Column(length = 24, nullable = false)
    private WorkflowStatus status;

    @Column(name = "current_step_index", nullable = false)
    private int currentStepIndex;

    @Column(name = "total_steps", nullable = false)
    private int totalSteps;

    @Column(name = "pause_after_step")
    private Integer pauseAfterStep;

    @Column(name = "pause_requested", nullable = false)
    private boolean pauseRequested;

    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;

    @Column(name = "checkpoint_json", columnDefinition = "TEXT", nullable = false)
    private String checkpointJson;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "human_note", columnDefinition = "TEXT")
    private String humanNote;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private Long version;

    protected LongRunningWorkflowEntity() {
    }

    public LongRunningWorkflowEntity(
            String id,
            String workflowType,
            int totalSteps,
            Integer pauseAfterStep,
            String checkpointJson,
            Instant now
    ) {
        this.id = id;
        this.workflowType = workflowType;
        this.status = WorkflowStatus.PENDING;
        this.currentStepIndex = 0;
        this.totalSteps = totalSteps;
        this.pauseAfterStep = pauseAfterStep;
        this.pauseRequested = false;
        this.cancelRequested = false;
        this.checkpointJson = checkpointJson;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public String getId() {
        return id;
    }

    public String getWorkflowType() {
        return workflowType;
    }

    public WorkflowStatus getStatus() {
        return status;
    }

    public void setStatus(WorkflowStatus status) {
        this.status = status;
    }

    public int getCurrentStepIndex() {
        return currentStepIndex;
    }

    public void setCurrentStepIndex(int currentStepIndex) {
        this.currentStepIndex = currentStepIndex;
    }

    public int getTotalSteps() {
        return totalSteps;
    }

    public Integer getPauseAfterStep() {
        return pauseAfterStep;
    }

    public boolean isPauseRequested() {
        return pauseRequested;
    }

    public void setPauseRequested(boolean pauseRequested) {
        this.pauseRequested = pauseRequested;
    }

    public boolean isCancelRequested() {
        return cancelRequested;
    }

    public void setCancelRequested(boolean cancelRequested) {
        this.cancelRequested = cancelRequested;
    }

    public String getCheckpointJson() {
        return checkpointJson;
    }

    public void setCheckpointJson(String checkpointJson) {
        this.checkpointJson = checkpointJson;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
    }

    public String getHumanNote() {
        return humanNote;
    }

    public void setHumanNote(String humanNote) {
        this.humanNote = humanNote;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Long getVersion() {
        return version;
    }
}
```

```java
package com.example.agentic.advanced.longrunning;

import org.springframework.data.jpa.repository.JpaRepository;

public interface LongRunningWorkflowRepository extends JpaRepository<LongRunningWorkflowEntity, String> {
}
```

### 5.3 Step Handlers (`WorkflowStepHandlers.java`)

```java
package com.example.agentic.advanced.longrunning;

import org.springframework.stereotype.Component;

import java.util.Map;

public final class WorkflowStepHandlers {

    private WorkflowStepHandlers() {
    }

    public interface WorkflowStepHandler {
        int stepIndex();

        String stepName();

        Map<String, String> execute(Map<String, String> checkpoint);
    }

    @Component
    public static class ValidateVendorStep implements WorkflowStepHandler {
        @Override
        public int stepIndex() {
            return 0;
        }

        @Override
        public String stepName() {
            return "validate_vendor";
        }

        @Override
        public Map<String, String> execute(Map<String, String> checkpoint) {
            return Map.of("vendorValidated", "true", "vendorCode", "VEND-DEL-01");
        }
    }

    @Component
    public static class CheckBudgetStep implements WorkflowStepHandler {
        @Override
        public int stepIndex() {
            return 1;
        }

        @Override
        public String stepName() {
            return "check_budget";
        }

        @Override
        public Map<String, String> execute(Map<String, String> checkpoint) {
            return Map.of("budgetApproved", "true", "approvedLimitInr", "100000.00");
        }
    }

    @Component
    public static class ReserveStockQuoteStep implements WorkflowStepHandler {
        @Override
        public int stepIndex() {
            return 2;
        }

        @Override
        public String stepName() {
            return "reserve_stock_quote";
        }

        @Override
        public Map<String, String> execute(Map<String, String> checkpoint) {
            return Map.of("quoteHoldId", "HOLD-" + checkpoint.getOrDefault("sku", "SKU"));
        }
    }

    @Component
    public static class CreatePoDraftStep implements WorkflowStepHandler {
        @Override
        public int stepIndex() {
            return 3;
        }

        @Override
        public String stepName() {
            return "create_po_draft";
        }

        @Override
        public Map<String, String> execute(Map<String, String> checkpoint) {
            return Map.of(
                    "poDraftId", "PO-DRAFT-" + checkpoint.getOrDefault("customerId", "CUST"),
                    "poStatus", "DRAFT_PENDING_HUMAN_SIGNOFF"
            );
        }
    }
}
```

### 5.4 Durable Workflow Service (`LongRunningWorkflowService.java`)

```java
package com.example.agentic.advanced.longrunning;

import com.example.agentic.advanced.longrunning.WorkflowDtos.StartWorkflowRequest;
import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowActionRequest;
import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowResponse;
import com.example.agentic.advanced.longrunning.WorkflowExceptions.WorkflowConflictException;
import com.example.agentic.advanced.longrunning.WorkflowExceptions.WorkflowNotFoundException;
import com.example.agentic.advanced.longrunning.WorkflowStepHandlers.WorkflowStepHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

@Service
public class LongRunningWorkflowService {

    private static final TypeReference<Map<String, String>> MAP_TYPE = new TypeReference<>() {
    };

    private final LongRunningWorkflowRepository repository;
    private final List<WorkflowStepHandler> steps;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;

    public LongRunningWorkflowService(
            LongRunningWorkflowRepository repository,
            List<WorkflowStepHandler> stepHandlers,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.steps = stepHandlers.stream()
                .sorted(Comparator.comparingInt(WorkflowStepHandler::stepIndex))
                .toList();
        this.objectMapper = objectMapper;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    public WorkflowResponse start(StartWorkflowRequest request) {
        String id = "wf-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, String> initial = new TreeMap<>();
        initial.put("sku", request.sku());
        initial.put("customerId", request.customerId());

        LongRunningWorkflowEntity created = txTemplate.execute(status -> {
            LongRunningWorkflowEntity entity = new LongRunningWorkflowEntity(
                    id,
                    request.workflowType(),
                    steps.size(),
                    request.pauseAfterStep(),
                    toJson(initial),
                    Instant.now()
            );
            if (request.startPaused()) {
                entity.setStatus(WorkflowStatus.PAUSED);
                entity.setPauseRequested(true);
            }
            return repository.saveAndFlush(entity);
        });

        if (created == null) {
            throw new IllegalStateException("Failed to persist workflow entity.");
        }
        if (request.startPaused()) {
            return toResponse(created, false, "Workflow created in PAUSED state at step 0.");
        }
        return runFromCurrentCheckpoint(id, false);
    }

    public WorkflowResponse get(String id) {
        LongRunningWorkflowEntity entity = repository.findById(id)
                .orElseThrow(() -> new WorkflowNotFoundException(id));
        return toResponse(entity, false, "Current workflow state.");
    }

    public WorkflowResponse pause(String id, WorkflowActionRequest action) {
        try {
            return txTemplate.execute(tx -> {
                LongRunningWorkflowEntity entity = repository.findById(id)
                        .orElseThrow(() -> new WorkflowNotFoundException(id));

                if (entity.getStatus() == WorkflowStatus.PAUSED) {
                    return toResponse(entity, true, "Workflow already PAUSED (idempotent no-op).");
                }
                if (entity.getStatus() == WorkflowStatus.COMPLETED || entity.getStatus() == WorkflowStatus.CANCELLED) {
                    throw new WorkflowConflictException("Cannot pause workflow in terminal state: " + entity.getStatus());
                }

                entity.setPauseRequested(true);
                entity.setHumanNote(formatNote("PAUSED", action));
                entity.setUpdatedAt(Instant.now());
                if (entity.getStatus() == WorkflowStatus.PENDING || entity.getStatus() == WorkflowStatus.FAILED) {
                    entity.setStatus(WorkflowStatus.PAUSED);
                }
                LongRunningWorkflowEntity saved = repository.saveAndFlush(entity);
                return toResponse(saved, false, "Pause recorded; workflow will halt at safe checkpoint.");
            });
        } catch (ObjectOptimisticLockingFailureException ex) {
            LongRunningWorkflowEntity latest = repository.findById(id)
                    .orElseThrow(() -> new WorkflowNotFoundException(id));
            if (latest.getStatus() == WorkflowStatus.PAUSED) {
                return toResponse(latest, true, "Concurrent pause already applied (idempotent no-op).");
            }
            throw new WorkflowConflictException("Concurrent modification while pausing workflow " + id + "; retry.");
        }
    }

    public WorkflowResponse resume(String id, WorkflowActionRequest action) {
        boolean shouldExecute;
        WorkflowResponse earlyResponse;

        try {
            ResumeDecision decision = txTemplate.execute(tx -> {
                LongRunningWorkflowEntity entity = repository.findById(id)
                        .orElseThrow(() -> new WorkflowNotFoundException(id));

                return switch (entity.getStatus()) {
                    case COMPLETED -> new ResumeDecision(false,
                            toResponse(entity, true, "Workflow already COMPLETED (idempotent resume no-op)."));
                    case RUNNING -> new ResumeDecision(false,
                            toResponse(entity, true, "Workflow already RUNNING (idempotent resume no-op)."));
                    case CANCELLED -> throw new WorkflowConflictException(
                            "Cancelled workflow " + id + " cannot be resumed.");
                    case PENDING, PAUSED, FAILED -> {
                        entity.setPauseRequested(false);
                        entity.setLastError(null);
                        entity.setStatus(WorkflowStatus.RUNNING);
                        entity.setHumanNote(formatNote("RESUMED", action));
                        entity.setUpdatedAt(Instant.now());
                        repository.saveAndFlush(entity);
                        yield new ResumeDecision(true, null);
                    }
                };
            });
            if (decision == null) {
                throw new IllegalStateException("Resume decision was null.");
            }
            shouldExecute = decision.shouldExecute();
            earlyResponse = decision.earlyResponse();
        } catch (ObjectOptimisticLockingFailureException ex) {
            // Safe idempotency under concurrent duplicate /resume calls.
            LongRunningWorkflowEntity latest = repository.findById(id)
                    .orElseThrow(() -> new WorkflowNotFoundException(id));
            if (latest.getStatus() == WorkflowStatus.RUNNING || latest.getStatus() == WorkflowStatus.COMPLETED) {
                return toResponse(latest, true, "Concurrent resume already handled (idempotent no-op).");
            }
            throw new WorkflowConflictException("Concurrent conflict while resuming workflow " + id + "; retry.");
        }

        if (!shouldExecute) {
            return earlyResponse;
        }
        return runFromCurrentCheckpoint(id, true);
    }

    public WorkflowResponse cancel(String id, WorkflowActionRequest action) {
        try {
            return txTemplate.execute(tx -> {
                LongRunningWorkflowEntity entity = repository.findById(id)
                        .orElseThrow(() -> new WorkflowNotFoundException(id));

                if (entity.getStatus() == WorkflowStatus.CANCELLED) {
                    return toResponse(entity, true, "Workflow already CANCELLED (idempotent no-op).");
                }
                if (entity.getStatus() == WorkflowStatus.COMPLETED) {
                    throw new WorkflowConflictException("Completed workflow " + id + " cannot be cancelled.");
                }

                entity.setCancelRequested(true);
                entity.setPauseRequested(false);
                entity.setHumanNote(formatNote("CANCELLED", action));
                entity.setUpdatedAt(Instant.now());
                if (entity.getStatus() != WorkflowStatus.RUNNING) {
                    entity.setStatus(WorkflowStatus.CANCELLED);
                }
                LongRunningWorkflowEntity saved = repository.saveAndFlush(entity);
                return toResponse(saved, false, "Cancellation recorded.");
            });
        } catch (ObjectOptimisticLockingFailureException ex) {
            LongRunningWorkflowEntity latest = repository.findById(id)
                    .orElseThrow(() -> new WorkflowNotFoundException(id));
            if (latest.getStatus() == WorkflowStatus.CANCELLED) {
                return toResponse(latest, true, "Concurrent cancel already applied (idempotent no-op).");
            }
            throw new WorkflowConflictException("Concurrent modification while cancelling workflow " + id + "; retry.");
        }
    }

    private WorkflowResponse runFromCurrentCheckpoint(String id, boolean alreadyMarkedRunning) {
        if (!alreadyMarkedRunning) {
            txTemplate.executeWithoutResult(tx -> {
                LongRunningWorkflowEntity entity = repository.findById(id)
                        .orElseThrow(() -> new WorkflowNotFoundException(id));
                if (entity.getStatus() == WorkflowStatus.PENDING) {
                    entity.setStatus(WorkflowStatus.RUNNING);
                    entity.setUpdatedAt(Instant.now());
                    repository.saveAndFlush(entity);
                }
            });
        }

        while (true) {
            StepClaim claim = txTemplate.execute(tx -> {
                LongRunningWorkflowEntity entity = repository.findById(id)
                        .orElseThrow(() -> new WorkflowNotFoundException(id));

                if (entity.isCancelRequested()) {
                    entity.setStatus(WorkflowStatus.CANCELLED);
                    entity.setUpdatedAt(Instant.now());
                    return StepClaim.done(toResponse(repository.saveAndFlush(entity), false, "Workflow cancelled at checkpoint."));
                }
                if (entity.isPauseRequested()) {
                    entity.setStatus(WorkflowStatus.PAUSED);
                    entity.setUpdatedAt(Instant.now());
                    return StepClaim.done(toResponse(repository.saveAndFlush(entity), false, "Workflow paused at checkpoint."));
                }
                if (entity.getCurrentStepIndex() >= steps.size()) {
                    entity.setStatus(WorkflowStatus.COMPLETED);
                    entity.setUpdatedAt(Instant.now());
                    return StepClaim.done(toResponse(repository.saveAndFlush(entity), false, "Workflow completed all steps."));
                }
                return StepClaim.execute(
                        entity.getCurrentStepIndex(),
                        entity.getPauseAfterStep(),
                        fromJson(entity.getCheckpointJson())
                );
            });

            if (claim == null || claim.terminalResponse() != null) {
                return claim == null ? get(id) : claim.terminalResponse();
            }

            WorkflowStepHandler handler = steps.get(claim.stepIndex());
            Map<String, String> stepOutput;
            try {
                // Execute outside DB transaction so external I/O never holds a JDBC connection!
                stepOutput = handler.execute(claim.checkpoint());
            } catch (RuntimeException ex) {
                return txTemplate.execute(tx -> {
                    LongRunningWorkflowEntity entity = repository.findById(id)
                            .orElseThrow(() -> new WorkflowNotFoundException(id));
                    entity.setStatus(WorkflowStatus.FAILED);
                    entity.setLastError("Step " + handler.stepName() + " failed: " + ex.getMessage());
                    entity.setUpdatedAt(Instant.now());
                    return toResponse(repository.saveAndFlush(entity), false, "Workflow failed; safe to resume after fixing cause.");
                });
            }

            boolean pausedAtConfiguredStep = claim.pauseAfterStep() != null
                    && claim.stepIndex() == claim.pauseAfterStep();

            WorkflowResponse maybePaused = txTemplate.execute(tx -> {
                LongRunningWorkflowEntity entity = repository.findById(id)
                        .orElseThrow(() -> new WorkflowNotFoundException(id));
                Map<String, String> merged = new TreeMap<>(fromJson(entity.getCheckpointJson()));
                merged.putAll(stepOutput);
                merged.put("completedStep_" + handler.stepIndex(), handler.stepName());
                entity.setCheckpointJson(toJson(merged));
                entity.setCurrentStepIndex(claim.stepIndex() + 1);
                entity.setUpdatedAt(Instant.now());

                if (entity.isCancelRequested()) {
                    entity.setStatus(WorkflowStatus.CANCELLED);
                    return toResponse(repository.saveAndFlush(entity), false, "Cancelled right after step " + handler.stepName());
                }
                if (entity.isPauseRequested() || (pausedAtConfiguredStep && entity.getCurrentStepIndex() < steps.size())) {
                    entity.setStatus(WorkflowStatus.PAUSED);
                    entity.setPauseRequested(true);
                    return toResponse(repository.saveAndFlush(entity), false, "Paused at checkpoint after step " + handler.stepName());
                }
                if (entity.getCurrentStepIndex() >= steps.size()) {
                    entity.setStatus(WorkflowStatus.COMPLETED);
                    return toResponse(repository.saveAndFlush(entity), false, "Workflow completed all steps.");
                }
                repository.saveAndFlush(entity);
                return null;
            });

            if (maybePaused != null) {
                return maybePaused;
            }
        }
    }

    private String formatNote(String verb, WorkflowActionRequest action) {
        if (action == null) {
            return verb + " by system";
        }
        String who = (action.operator() == null || action.operator().isBlank()) ? "operator" : action.operator();
        String note = (action.note() == null || action.note().isBlank()) ? "" : ": " + action.note();
        return verb + " by " + who + note;
    }

    private WorkflowResponse toResponse(LongRunningWorkflowEntity entity, boolean idempotentNoOp, String message) {
        return new WorkflowResponse(
                entity.getId(),
                entity.getWorkflowType(),
                entity.getStatus(),
                entity.getCurrentStepIndex(),
                entity.getTotalSteps(),
                entity.getVersion(),
                entity.isPauseRequested(),
                entity.isCancelRequested(),
                idempotentNoOp,
                fromJson(entity.getCheckpointJson()),
                entity.getLastError(),
                entity.getHumanNote(),
                message,
                entity.getUpdatedAt()
        );
    }

    private String toJson(Map<String, String> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize workflow checkpoint JSON", ex);
        }
    }

    private Map<String, String> fromJson(String json) {
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize workflow checkpoint JSON", ex);
        }
    }

    private record ResumeDecision(boolean shouldExecute, WorkflowResponse earlyResponse) {
    }

    private record StepClaim(
            int stepIndex,
            Integer pauseAfterStep,
            Map<String, String> checkpoint,
            WorkflowResponse terminalResponse
    ) {
        static StepClaim done(WorkflowResponse response) {
            return new StepClaim(-1, null, Map.of(), response);
        }

        static StepClaim execute(int stepIndex, Integer pauseAfterStep, Map<String, String> checkpoint) {
            return new StepClaim(stepIndex, pauseAfterStep, checkpoint, null);
        }
    }
}
```

### 5.5 REST Controller & Exception Handler (`LongRunningWorkflowController.java`)

```java
package com.example.agentic.advanced.longrunning;

import com.example.agentic.advanced.longrunning.WorkflowDtos.StartWorkflowRequest;
import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowActionRequest;
import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowResponse;
import com.example.agentic.advanced.longrunning.WorkflowExceptions.WorkflowConflictException;
import com.example.agentic.advanced.longrunning.WorkflowExceptions.WorkflowNotFoundException;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/workflows")
public class LongRunningWorkflowController {

    private final LongRunningWorkflowService service;

    public LongRunningWorkflowController(LongRunningWorkflowService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<WorkflowResponse> start(@Valid @RequestBody StartWorkflowRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.start(request));
    }

    @GetMapping("/{id}")
    public WorkflowResponse get(@PathVariable String id) {
        return service.get(id);
    }

    @PostMapping("/{id}/pause")
    public WorkflowResponse pause(
            @PathVariable String id,
            @RequestBody(required = false) WorkflowActionRequest request
    ) {
        return service.pause(id, request);
    }

    @PostMapping("/{id}/resume")
    public WorkflowResponse resume(
            @PathVariable String id,
            @RequestBody(required = false) WorkflowActionRequest request
    ) {
        return service.resume(id, request);
    }

    @PostMapping("/{id}/cancel")
    public WorkflowResponse cancel(
            @PathVariable String id,
            @RequestBody(required = false) WorkflowActionRequest request
    ) {
        return service.cancel(id, request);
    }

    @ExceptionHandler(WorkflowNotFoundException.class)
    public ResponseEntity<Map<String, String>> handleNotFound(WorkflowNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(WorkflowConflictException.class)
    public ResponseEntity<Map<String, String>> handleConflict(WorkflowConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
    }
}
```

---

## 6. Windows Commands

### Command Prompt (CMD)
```bat
mvn test -Dtest=LongRunningWorkflowIntegrationTest,LongRunningWorkflowControllerTest
mvn spring-boot:run -Dspring-boot.run.profiles=stub
curl.exe -X POST http://localhost:8080/api/workflows -H "Content-Type: application/json" -d "{\"workflowType\":\"WHOLESALE_PO\",\"sku\":\"RICE-BASMATI-25KG\",\"customerId\":\"CUST-901\",\"startPaused\":false,\"pauseAfterStep\":1}"
curl.exe -X POST http://localhost:8080/api/workflows/wf-REPLACE_ID/resume -H "Content-Type: application/json" -d "{\"operator\":\"manager1\",\"note\":\"Budget confirmed\"}"
curl.exe -X POST http://localhost:8080/api/workflows/wf-REPLACE_ID/resume -H "Content-Type: application/json" -d "{\"operator\":\"manager1\",\"note\":\"Duplicate retry\"}"
```

### PowerShell
```powershell
mvn test "-Dtest=LongRunningWorkflowIntegrationTest,LongRunningWorkflowControllerTest"
$start = curl.exe -s -X POST "http://localhost:8080/api/workflows" -H "Content-Type: application/json" -d '{"workflowType":"WHOLESALE_PO","sku":"RICE-BASMATI-25KG","customerId":"CUST-901","startPaused":false,"pauseAfterStep":1}' | ConvertFrom-Json
$id = $start.id
curl.exe -X POST "http://localhost:8080/api/workflows/$id/resume" -H "Content-Type: application/json" -d '{"operator":"manager1","note":"Budget confirmed"}'
curl.exe -X POST "http://localhost:8080/api/workflows/$id/resume" -H "Content-Type: application/json" -d '{"operator":"manager1","note":"Duplicate retry"}'
```

---

## 7. Expected Output

After `POST /api/workflows` with `pauseAfterStep: 1`:
```json
{
  "id": "wf-9d4e2a1b",
  "workflowType": "WHOLESALE_PO",
  "status": "PAUSED",
  "currentStepIndex": 2,
  "totalSteps": 4,
  "version": 3,
  "pauseRequested": true,
  "cancelRequested": false,
  "idempotentNoOp": false,
  "checkpointData": {
    "approvedLimitInr": "100000.00",
    "budgetApproved": "true",
    "completedStep_0": "validate_vendor",
    "completedStep_1": "check_budget",
    "customerId": "CUST-901",
    "sku": "RICE-BASMATI-25KG",
    "vendorCode": "VEND-DEL-01",
    "vendorValidated": "true"
  },
  "lastError": null,
  "humanNote": null,
  "message": "Paused at checkpoint after step check_budget",
  "updatedAt": "2026-12-26T08:15:00Z"
}
```

Second duplicate `POST /api/workflows/{id}/resume` after completion:
```json
{
  "id": "wf-9d4e2a1b",
  "status": "COMPLETED",
  "currentStepIndex": 4,
  "totalSteps": 4,
  "version": 6,
  "idempotentNoOp": true,
  "message": "Workflow already COMPLETED (idempotent resume no-op)."
}
```

---

## 8. Tests

### `LongRunningWorkflowIntegrationTest.java`

```java
package com.example.agentic.advanced.longrunning;

import com.example.agentic.advanced.longrunning.WorkflowDtos.StartWorkflowRequest;
import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowActionRequest;
import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowResponse;
import com.example.agentic.advanced.longrunning.WorkflowExceptions.WorkflowConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("stub")
class LongRunningWorkflowIntegrationTest {

    @Autowired
    private LongRunningWorkflowService service;

    @Autowired
    private LongRunningWorkflowRepository repository;

    @Test
    void pausesAtCheckpointResumesRemainingStepsAndMakesDuplicateResumeIdempotent() {
        WorkflowResponse paused = service.start(new StartWorkflowRequest(
                "WHOLESALE_PO", "RICE-BASMATI-25KG", "CUST-901", false, 1
        ));

        assertEquals(WorkflowStatus.PAUSED, paused.status());
        assertEquals(2, paused.currentStepIndex());
        assertTrue(paused.checkpointData().containsKey("completedStep_1"));
        assertFalse(paused.checkpointData().containsKey("completedStep_2"));

        // Duplicate pause is safe and idempotent.
        WorkflowResponse secondPause = service.pause(paused.id(), new WorkflowActionRequest("ops", "double-click"));
        assertTrue(secondPause.idempotentNoOp());
        assertEquals(WorkflowStatus.PAUSED, secondPause.status());

        // Resume runs steps 2 and 3 only.
        WorkflowResponse completed = service.resume(paused.id(), new WorkflowActionRequest("mgr", "approved"));
        assertEquals(WorkflowStatus.COMPLETED, completed.status());
        assertEquals(4, completed.currentStepIndex());
        assertFalse(completed.idempotentNoOp());
        assertEquals("DRAFT_PENDING_HUMAN_SIGNOFF", completed.checkpointData().get("poStatus"));

        // Duplicate resume is safe and idempotent.
        WorkflowResponse duplicateResume = service.resume(paused.id(), new WorkflowActionRequest("mgr", "retry"));
        assertTrue(duplicateResume.idempotentNoOp());
        assertEquals(WorkflowStatus.COMPLETED, duplicateResume.status());
        assertEquals(completed.version(), duplicateResume.version());
    }

    @Test
    void cancelledWorkflowRejectsLaterResume() {
        WorkflowResponse created = service.start(new StartWorkflowRequest(
                "WHOLESALE_PO", "OIL-SUNFLOWER-15L", "CUST-555", true, null
        ));
        assertEquals(WorkflowStatus.PAUSED, created.status());

        WorkflowResponse cancelled = service.cancel(created.id(), new WorkflowActionRequest("buyer", "order dropped"));
        assertEquals(WorkflowStatus.CANCELLED, cancelled.status());

        assertThrows(WorkflowConflictException.class,
                () -> service.resume(created.id(), new WorkflowActionRequest("ops", "try reopen")));
    }

    @Test
    void optimisticVersionDetectsStaleConcurrentWrite() {
        LongRunningWorkflowEntity first = repository.saveAndFlush(new LongRunningWorkflowEntity(
                "wf-opt-lock-1", "WHOLESALE_PO", 4, null, "{}", Instant.now()
        ));
        LongRunningWorkflowEntity staleRead = repository.findById(first.getId()).orElseThrow();

        first.setStatus(WorkflowStatus.PAUSED);
        repository.saveAndFlush(first);

        staleRead.setStatus(WorkflowStatus.RUNNING);
        assertThrows(ObjectOptimisticLockingFailureException.class,
                () -> repository.saveAndFlush(staleRead));
    }
}
```

### `LongRunningWorkflowControllerTest.java`

```java
package com.example.agentic.advanced.longrunning;

import com.example.agentic.advanced.longrunning.WorkflowDtos.WorkflowResponse;
import com.example.agentic.advanced.longrunning.WorkflowExceptions.WorkflowConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(LongRunningWorkflowController.class)
class LongRunningWorkflowControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LongRunningWorkflowService service;

    @Test
    void resumeReturnsOkWithIdempotentFlag() throws Exception {
        when(service.resume(eq("wf-1"), any())).thenReturn(new WorkflowResponse(
                "wf-1", "WHOLESALE_PO", WorkflowStatus.COMPLETED, 4, 4, 6L,
                false, false, true, Map.of(), null, null, "Already completed", Instant.now()
        ));

        mockMvc.perform(post("/api/workflows/wf-1/resume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"operator\":\"ops\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotentNoOp").value(true))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void resumeCancelledWorkflowReturnsConflict() throws Exception {
        when(service.resume(eq("wf-cancel"), any()))
                .thenThrow(new WorkflowConflictException("Cancelled workflow wf-cancel cannot be resumed."));

        mockMvc.perform(post("/api/workflows/wf-cancel/resume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());
    }
}
```

---

## 9. Common Errors & Debugging

1. **Wrapping the entire step loop in one `@Transactional` method.**
   - **Cause:** A failure in Step 3 rolls back checkpoints saved by Steps 0–2, causing duplicate side effects on resume.
   - **Fix:** Use `TransactionTemplate` with short per-step commit transactions and run step side effects *outside* the DB transaction.
2. **Duplicate `/resume` hits create two PO drafts simultaneously.**
   - **Cause:** Checking `if (status == PAUSED)` without `@Version` optimistic locking.
   - **Fix:** Keep `@Version Long version` on `LongRunningWorkflowEntity` and catch `ObjectOptimisticLockingFailureException`.
3. **PostgreSQL throws column-type errors on `@Lob String checkpointJson`.**
   - **Cause:** Hibernate maps `@Lob` differently on H2 vs PostgreSQL (OID vs text).
   - **Fix:** Use `@Column(columnDefinition = "TEXT")` everywhere.
4. **Resuming a `CANCELLED` workflow silently restarts procurement.**
   - **Cause:** Treating all non-`COMPLETED` states as resumable.
   - **Fix:** Explicit `switch` on `WorkflowStatus` rejecting `CANCELLED` with HTTP `409 Conflict`.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Day 71) | Production |
| :--- | :--- | :--- |
| **Database** | In-memory H2 + `ddl-auto: update` | PostgreSQL + Flyway migrations + `ddl-auto: validate` |
| **Execution trigger** | Synchronous loop inside `/resume` HTTP call | Enqueue resume job onto Kafka / worker queue so HTTP returns `202 Accepted` immediately |
| **Side-effect safety** | Step index skip | Per-step DB `idempotency_key` unique constraint (Day 26) + outbox pattern |
| **Timeouts & recovery** | Manual `/resume` | Scheduled reaper recovering stuck `RUNNING` workflows after pod crashes (lease heartbeats!) |

**Tied to the 12 Engineering Rules:**
- **Rule 4:** Idempotent `/resume`, `/pause`, and `/cancel` plus per-step checkpoints prevent duplicate business mutations.
- **Rule 5:** Workflow pauses cleanly for human review/intervention between procurement steps.
- **Rule 6:** Finite step list (`steps.size()`) bounds execution.
- **Rule 11:** Clearly flags H2 `ddl-auto: update` as prototype-only vs Flyway + PostgreSQL in prod.

---

## 11. Real-World Example

A distributor's procurement agent creates a bulk PO for 500 rice bags. Steps 0 (`validate_vendor`) and 1 (`check_budget`) finish, and the workflow pauses for the finance director's sign-off. The director approves 4 hours later — *after* a Kubernetes pod rollout replaced the server instance. Because state lives in JPA with `@Version` locking, `/resume` loads Step 2 directly without re-running budget checks. When the director's mobile app retries `/resume` over spotty Wi-Fi, the second call returns `idempotentNoOp: true` safely!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Why single `@Transactional` loops break durable workflows.
2. **10 min — Architecture:** Walk through all transitions in the `stateDiagram-v2`.
3. **40 min — Coding:** Implement `LongRunningWorkflowEntity`, `LongRunningWorkflowService`, and controller.
4. **15 min — Testing:** Run H2 integration tests including optimistic locking and duplicate `/resume`.
5. **10 min — Notes:** Note how worker lease heartbeats handle a pod killed mid-step.

### Assignment
- Add a `GET /api/workflows?status=PAUSED` endpoint backed by `findByStatus(WorkflowStatus status)` on `LongRunningWorkflowRepository` so an ops dashboard can list workflows awaiting human intervention.
- Add an integration test simulating a failing step 2 returning `FAILED`, then verifying `/resume` retries Step 2 cleanly after the issue clears.

### Definition of Done
- [ ] `LongRunningWorkflowEntity` persists checkpoints in H2 with `@Version` optimistic locking.
- [ ] `TransactionTemplate` commits each step independently (no giant loop transaction).
- [ ] `POST /api/workflows/{id}/pause`, `/resume`, and `/cancel` work end to end.
- [ ] Duplicate `/resume` on `RUNNING` or `COMPLETED` returns HTTP 200 with `idempotentNoOp = true`.
- [ ] Cancelled workflows reject `/resume` with HTTP 409 Conflict.

---

## 13. Interview Questions

1. **Why is optimistic locking (`@Version`) critical on a workflow `/resume` endpoint?**
   *Two concurrent `/resume` requests can both read `PAUSED` and attempt to execute the same step; `@Version` ensures only one DB update commits and forces the loser to reconcile cleanly.*
2. **Why avoid wrapping a multi-step agent loop in a single `@Transactional` method?**
   *Holding a JDBC connection during external HTTP/LLM calls exhausts the pool, and a failure on step N rolls back DB records of steps 0..N-1 whose external side effects already happened.*
3. **What should a duplicate `/resume` call return if the workflow is already `COMPLETED`?**
   *HTTP 200 OK with the current `COMPLETED` snapshot and `idempotentNoOp = true` — safe for network retries without re-executing steps.*
4. **Why store `checkpointJson` with `columnDefinition = "TEXT"` instead of `@Lob`?**
   *Hibernate maps `@Lob` differently across H2 and PostgreSQL (OID vs text), causing subtle migration bugs; plain `TEXT` behaves consistently on both.*
5. **What happens if a Kubernetes pod crashes *while* a workflow is in `RUNNING` state?**
   *In production, combine persisted `leaseExpiresAt` heartbeats with a recovery worker that transitions expired `RUNNING` jobs back to `FAILED`/`PENDING` for safe idempotent resume.*
