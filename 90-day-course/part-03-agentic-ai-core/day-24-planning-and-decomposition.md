# Day 24 — Planning and Decomposition: Fixed Plans First, LLM Plans Validated Second

| Field | Value |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 24 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | `Plan`, `PlanStep`, `PlanValidator` (allowlist, step cap, cycle detection), `FixedPlanner`, `LlmAssistedPlanner` with safe fallback, and bounded `ReplanService` |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 23 — Agent Execution Loop](./day-23-agent-execution-loop.md) |
| **Next** | [Day 25 — Tool Selection and Authorization](./day-25-tool-selection-and-authorization.md) |

---

## 1. Concept (Simple English + Hinglish)

When a user asks a multi-step goal like *"Verify retailer credit, check stock for 30 cartons, prepare a draft invoice, and notify the manager"*, jumping straight into tool calls causes chaos. You need **planning and decomposition**:
- **Subtasks:** Small, single-action steps (`lookup_customer`, `check_inventory`, `calculate_invoice_draft`).
- **Dependencies (`dependsOn`):** Which step must succeed before the next can run (for example, `calculate_invoice_draft` depends on both customer lookup and inventory check).
- **Preconditions:** Explicit conditions checked before running a step (for example, `customer_active`, `stock_available`).
- **Validation:** Verifying the plan is safe, bounded, acyclic, and only uses allowlisted actions *before* executing anything.
- **Replanning:** Rebuilding only the remaining unfinished steps when a step fails (with a strict `maxReplans` cap!).

**Hinglish intuition:**
Ghar banate waqt pehle engineer blueprint pass karta hai — seedha eent nahi rakhta!
Aur humara **golden rule**: **Pehle `FixedPlanner` banao (100% deterministic Java rules), phir `LlmAssistedPlanner` banao.**
Kyun?
1. Known wholesale billing flows (jaise draft invoice) mein deterministic plan fast, free, aur 100% accurate hota hai.
2. Agar LLM ne malformed JSON bheja, ya koi banned tool (`delete_database`, `shell_exec`) propose kiya, ya 50 steps ka plan diya, ya circular dependency (`s1 -> s2 -> s1`) banayi — `PlanValidator` usse reject karega aur system safely `FixedPlanner` par fall back karega!

### When to Use LLM-Assisted Planning — and When NOT to

- **Use `FixedPlanner`** whenever the task maps cleanly to known business workflows.
- **Use `LlmAssistedPlanner`** (behind `PlanValidator` + allowlist + step cap + fallback) when user requests combine optional read/check actions in unpredictable ways.
- **Do NOT execute an unvalidated LLM plan** directly against backend services or databases.

---

## 2. Internals (Under the Hood)

Our `PlanValidator` runs **6 deterministic safety checks** before any plan is accepted:

1. **Non-empty check:** Plans with zero steps are rejected.
2. **Max step cap (`maxSteps`, default `6`):** Blocks runaway decomposition attacks and huge latency bills.
3. **Unique `stepId` check:** Rejects blank or duplicate step IDs.
4. **Explicit action allowlist:** Every `step.action()` must exist in a backend `Set<String>` allowlist. Free-form actions like `run_sql` or `send_money` are rejected immediately.
5. **Dependency existence & self-dependency check:** Every entry in `dependsOn` must reference a real `stepId` in the same plan and cannot reference itself.
6. **Cycle detection (Kahn's topological sort algorithm):** Computes in-degrees of all steps; if visited count < total steps, the graph contains a cycle (`s1 -> s2 -> s1`) and the plan is rejected!

For **replanning (`ReplanService`)**:
- Already-succeeded step IDs are preserved untouched (`immutableCompletedStepIds`).
- The replanner counts attempts against `maxReplans` (default `2`).
- Every revised plan passes through the **exact same** `PlanValidator` before returning.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Req["POST /api/plans"] --> LlmPlan["LlmAssistedPlanner"]
    LlmPlan --> Call["LlmClient.generate (JSON plan request)"]
    Call --> Extract["Strict JSON Parse (fail on unknown fields)"]
    Extract -- Malformed / Exception --> Fallback["FixedPlanner (deterministic fallback)"]
    Extract -- Parsed --> Validate["PlanValidator (allowlist + cap + cycle check)"]
    Validate -- Invalid --> Fallback
    Validate -- Valid --> Return["Return validated Plan (source=LLM_ASSISTED)"]
    Fallback --> ReturnFB["Return validated Plan (source=FALLBACK_FIXED)"]
```

### Package Tree Diff (Cumulative from Day 23)

```text
src/main/java/com/example/agentic
├── api/
│   └── PlanController.java                   [NEW - Day 24]
├── application/
│   └── plan/
│       ├── FixedPlanner.java                 [NEW - Day 24]
│       ├── LlmAssistedPlanner.java           [NEW - Day 24]
│       ├── Planner.java                      [NEW - Day 24]
│       ├── PlanValidator.java                [NEW - Day 24]
│       └── ReplanService.java                [NEW - Day 24]
├── config/
│   └── PlannerConfig.java                    [NEW - Day 24]
└── domain/
    └── plan/
        ├── Plan.java                         [NEW - Day 24]
        ├── PlanningContext.java              [NEW - Day 24]
        ├── PlanStep.java                     [NEW - Day 24]
        └── PlanValidationResult.java         [NEW - Day 24]
```

---

## 4. Dependencies & Configuration

No new Maven dependencies are required! Pure Java 17 + Spring Boot `3.5.16` web/validation/Jackson.

### `src/main/resources/application.yml` (Delta)

```yaml
agentic:
  planning:
    max-steps: 6
    max-replans: 2
    allowed-actions:
      - lookup_customer
      - check_inventory
      - check_credit_limit
      - calculate_invoice_draft
      - request_approval
      - send_summary
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 `PlanStep.java`

```java
package com.example.agentic.domain.plan;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = false)
public record PlanStep(
        String stepId,
        String action,
        List<String> dependsOn,
        Map<String, Object> arguments,
        List<String> preconditions,
        String expectedOutput
) {
    public PlanStep {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
    }
}
```

### 5.2 `Plan.java`

```java
package com.example.agentic.domain.plan;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record Plan(
        String planId,
        String goal,
        String plannerSource,
        List<PlanStep> steps,
        List<String> notes,
        Instant createdAt
) {
    public Plan {
        Objects.requireNonNull(planId, "planId must not be null");
        Objects.requireNonNull(goal, "goal must not be null");
        Objects.requireNonNull(plannerSource, "plannerSource must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        steps = steps == null ? List.of() : List.copyOf(steps);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }
}
```

### 5.3 `PlanningContext.java` and `PlanValidationResult.java`

```java
package com.example.agentic.domain.plan;

import java.util.Map;

public record PlanningContext(
        String customerId,
        String sku,
        Integer requestedQty,
        Map<String, Object> metadata
) {
    public PlanningContext {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
```

```java
package com.example.agentic.domain.plan;

import java.util.List;

public record PlanValidationResult(boolean valid, List<String> errors) {

    public PlanValidationResult {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public static PlanValidationResult ok() {
        return new PlanValidationResult(true, List.of());
    }

    public static PlanValidationResult invalid(List<String> errors) {
        return new PlanValidationResult(false, errors);
    }
}
```

### 5.4 `PlanValidator.java`

```java
package com.example.agentic.application.plan;

import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.plan.PlanValidationResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class PlanValidator {

    private final Set<String> allowedActions;
    private final int maxSteps;

    public PlanValidator(Set<String> allowedActions, int maxSteps) {
        Objects.requireNonNull(allowedActions, "allowedActions must not be null");
        if (allowedActions.isEmpty()) {
            throw new IllegalArgumentException("allowedActions must not be empty");
        }
        if (maxSteps < 1) {
            throw new IllegalArgumentException("maxSteps must be >= 1");
        }
        this.allowedActions = Set.copyOf(allowedActions);
        this.maxSteps = maxSteps;
    }

    public PlanValidationResult validate(Plan plan) {
        if (plan == null) {
            return PlanValidationResult.invalid(List.of("Plan must not be null"));
        }
        return validateSteps(plan.steps());
    }

    public PlanValidationResult validateSteps(List<PlanStep> steps) {
        List<String> errors = new ArrayList<>();
        if (steps == null || steps.isEmpty()) {
            return PlanValidationResult.invalid(List.of("Plan must contain at least one step"));
        }
        if (steps.size() > maxSteps) {
            errors.add("Plan exceeds maxSteps cap: " + steps.size() + " > " + maxSteps);
        }

        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            PlanStep step = steps.get(i);
            if (step == null) {
                errors.add("Step at index " + i + " must not be null");
                continue;
            }
            if (step.stepId() == null || step.stepId().isBlank()) {
                errors.add("Step at index " + i + " has blank stepId");
            } else if (!seenIds.add(step.stepId())) {
                errors.add("Duplicate stepId: " + step.stepId());
            }
            if (step.action() == null || step.action().isBlank()) {
                errors.add("Step " + step.stepId() + " has blank action");
            } else if (!allowedActions.contains(step.action())) {
                errors.add("Disallowed action '" + step.action() + "' in step " + step.stepId());
            }
            for (String precondition : step.preconditions()) {
                if (precondition == null || precondition.isBlank()) {
                    errors.add("Blank precondition in step " + step.stepId());
                }
            }
        }

        for (PlanStep step : steps) {
            if (step == null || step.stepId() == null) {
                continue;
            }
            for (String dep : step.dependsOn()) {
                if (dep == null || dep.isBlank()) {
                    errors.add("Step " + step.stepId() + " has blank dependency");
                } else if (dep.equals(step.stepId())) {
                    errors.add("Step " + step.stepId() + " cannot depend on itself");
                } else if (!seenIds.contains(dep)) {
                    errors.add("Step " + step.stepId() + " references unknown dependency: " + dep);
                }
            }
        }

        if (errors.isEmpty() && hasCycle(steps)) {
            errors.add("Plan contains a dependency cycle");
        }

        return errors.isEmpty() ? PlanValidationResult.ok() : PlanValidationResult.invalid(errors);
    }

    public Set<String> allowedActions() {
        return allowedActions;
    }

    public int maxSteps() {
        return maxSteps;
    }

    private boolean hasCycle(List<PlanStep> steps) {
        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, List<String>> adjacency = new HashMap<>();

        for (PlanStep step : steps) {
            inDegree.put(step.stepId(), 0);
            adjacency.put(step.stepId(), new ArrayList<>());
        }
        for (PlanStep step : steps) {
            for (String dep : step.dependsOn()) {
                adjacency.get(dep).add(step.stepId());
                inDegree.put(step.stepId(), inDegree.get(step.stepId()) + 1);
            }
        }

        Deque<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.add(entry.getKey());
            }
        }

        int visited = 0;
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            visited++;
            for (String next : adjacency.get(current)) {
                int remaining = inDegree.get(next) - 1;
                inDegree.put(next, remaining);
                if (remaining == 0) {
                    queue.addLast(next);
                }
            }
        }
        return visited != steps.size();
    }
}
```

### 5.5 `Planner.java` and `FixedPlanner.java` (Build Deterministic Planner FIRST!)

```java
package com.example.agentic.application.plan;

import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanningContext;

public interface Planner {
    Plan createPlan(String goal, PlanningContext context);
}
```

```java
package com.example.agentic.application.plan;

import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.plan.PlanningContext;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class FixedPlanner implements Planner {

    private final Clock clock;

    public FixedPlanner(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Plan createPlan(String goal, PlanningContext context) {
        String normalizedGoal = goal == null ? "" : goal.toLowerCase();
        String customerId = (context != null && context.customerId() != null) ? context.customerId() : "R-UNKNOWN";
        String sku = (context != null && context.sku() != null) ? context.sku() : "OIL-1L";
        int qty = (context != null && context.requestedQty() != null && context.requestedQty() > 0)
                ? context.requestedQty() : 1;

        List<PlanStep> steps;
        if (normalizedGoal.contains("invoice") || normalizedGoal.contains("bill")) {
            steps = List.of(
                    new PlanStep("s1", "lookup_customer", List.of(),
                            Map.of("customerId", customerId),
                            List.of("authenticated_user_present"),
                            "Active customer profile and billing tier"),
                    new PlanStep("s2", "check_credit_limit", List.of("s1"),
                            Map.of("customerId", customerId),
                            List.of("customer_is_active"),
                            "Remaining credit limit"),
                    new PlanStep("s3", "check_inventory", List.of(),
                            Map.of("sku", sku, "qty", qty),
                            List.of("valid_sku"),
                            "Available stock count"),
                    new PlanStep("s4", "calculate_invoice_draft", List.of("s1", "s2", "s3"),
                            Map.of("customerId", customerId, "sku", sku, "qty", qty),
                            List.of("stock_sufficient", "credit_available"),
                            "Draft invoice payload pending approval"),
                    new PlanStep("s5", "request_approval", List.of("s4"),
                            Map.of("customerId", customerId),
                            List.of("draft_created"),
                            "Human approval ticket created")
            );
        } else {
            steps = List.of(
                    new PlanStep("s1", "check_inventory", List.of(),
                            Map.of("sku", sku, "qty", qty),
                            List.of("valid_sku"),
                            "Available stock count"),
                    new PlanStep("s2", "send_summary", List.of("s1"),
                            Map.of("channel", "api_response"),
                            List.of("inventory_checked"),
                            "Concise stock summary")
            );
        }

        return new Plan(
                "plan-" + UUID.randomUUID().toString().substring(0, 8),
                goal == null ? "" : goal.trim(),
                "FIXED_DETERMINISTIC",
                steps,
                List.of("Generated by deterministic FixedPlanner"),
                clock.instant()
        );
    }
}
```

### 5.6 `LlmAssistedPlanner.java` (Validated + Safe Fallback)

```java
package com.example.agentic.application.plan;

import com.example.agentic.application.llm.LlmClient;
import com.example.agentic.application.llm.LlmRequest;
import com.example.agentic.application.llm.LlmResponse;
import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.plan.PlanValidationResult;
import com.example.agentic.domain.plan.PlanningContext;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class LlmAssistedPlanner implements Planner {

    private final LlmClient llmClient;
    private final PlanValidator validator;
    private final FixedPlanner fallbackPlanner;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public LlmAssistedPlanner(
            LlmClient llmClient,
            PlanValidator validator,
            FixedPlanner fallbackPlanner,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.llmClient = llmClient;
        this.validator = validator;
        this.fallbackPlanner = fallbackPlanner;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    public Plan createPlan(String goal, PlanningContext context) {
        String systemPrompt = """
                You propose backend execution plans as STRICT JSON.
                Schema: {"steps":[{"stepId":"s1","action":"allowed_action","dependsOn":[],"arguments":{},"preconditions":["cond"],"expectedOutput":"text"}]}
                Allowed actions ONLY: %s
                Maximum steps: %d
                Return ONLY the JSON object. No markdown fences, no commentary.
                """.formatted(validator.allowedActions(), validator.maxSteps());

        String userPrompt = "Goal: " + goal
                + "\nCustomerId: " + (context != null ? context.customerId() : "N/A")
                + "\nSKU: " + (context != null ? context.sku() : "N/A")
                + "\nRequestedQty: " + (context != null ? context.requestedQty() : "N/A");

        try {
            LlmResponse response = llmClient.generate(new LlmRequest(systemPrompt, userPrompt, 0.0, 600));
            ProposedPlanEnvelope envelope = objectMapper.readValue(response.content().trim(), ProposedPlanEnvelope.class);
            PlanValidationResult validation = validator.validateSteps(envelope.steps());
            if (!validation.valid()) {
                return buildFallback(goal, context, "LLM plan rejected: " + String.join("; ", validation.errors()));
            }
            return new Plan(
                    "plan-" + UUID.randomUUID().toString().substring(0, 8),
                    goal == null ? "" : goal.trim(),
                    "LLM_ASSISTED",
                    envelope.steps(),
                    List.of("Validated by PlanValidator against allowlist and maxSteps=" + validator.maxSteps()),
                    clock.instant()
            );
        } catch (JsonProcessingException ex) {
            return buildFallback(goal, context, "Malformed LLM plan JSON: " + ex.getOriginalMessage());
        } catch (RuntimeException ex) {
            return buildFallback(goal, context, "LLM planner unavailable: " + ex.getMessage());
        }
    }

    private Plan buildFallback(String goal, PlanningContext context, String reason) {
        Plan fallback = fallbackPlanner.createPlan(goal, context);
        List<String> notes = new ArrayList<>(fallback.notes());
        notes.add(reason);
        return new Plan(
                fallback.planId(),
                fallback.goal(),
                "FALLBACK_FIXED",
                fallback.steps(),
                notes,
                fallback.createdAt()
        );
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    private record ProposedPlanEnvelope(List<PlanStep> steps) {
    }
}
```

### 5.7 `ReplanService.java`

```java
package com.example.agentic.application.plan;

import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.plan.PlanValidationResult;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class ReplanService {

    private final PlanValidator validator;
    private final int maxReplans;
    private final Clock clock;

    public ReplanService(PlanValidator validator, int maxReplans, Clock clock) {
        if (maxReplans < 1) {
            throw new IllegalArgumentException("maxReplans must be >= 1");
        }
        this.validator = validator;
        this.maxReplans = maxReplans;
        this.clock = clock;
    }

    public Plan replanAfterFailure(
            Plan originalPlan,
            Set<String> completedStepIds,
            String failedStepId,
            String failureReason,
            List<PlanStep> replacementPendingSteps,
            int attemptNumber
    ) {
        if (attemptNumber > maxReplans) {
            throw new IllegalStateException("Max replan attempts exceeded: " + maxReplans);
        }

        List<PlanStep> combined = new ArrayList<>();
        for (PlanStep step : originalPlan.steps()) {
            if (completedStepIds.contains(step.stepId())) {
                combined.add(step);
            }
        }
        combined.addAll(replacementPendingSteps);

        PlanValidationResult validation = validator.validateSteps(combined);
        if (!validation.valid()) {
            throw new IllegalArgumentException("Revised plan is invalid: " + String.join("; ", validation.errors()));
        }

        List<String> notes = new ArrayList<>(originalPlan.notes());
        notes.add("Replanned #" + attemptNumber + " after step '" + failedStepId + "' failed: " + failureReason);

        return new Plan(
                "plan-" + UUID.randomUUID().toString().substring(0, 8),
                originalPlan.goal(),
                "REPLANNED",
                combined,
                notes,
                clock.instant()
        );
    }
}
```

### 5.8 `PlannerConfig.java` and `PlanController.java`

```java
package com.example.agentic.config;

import com.example.agentic.application.llm.LlmClient;
import com.example.agentic.application.plan.FixedPlanner;
import com.example.agentic.application.plan.LlmAssistedPlanner;
import com.example.agentic.application.plan.PlanValidator;
import com.example.agentic.application.plan.ReplanService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.List;
import java.util.Set;

@Configuration
public class PlannerConfig {

    @Bean
    public PlanValidator planValidator(
            @Value("${agentic.planning.allowed-actions:lookup_customer,check_inventory,check_credit_limit,calculate_invoice_draft,request_approval,send_summary}") List<String> actions,
            @Value("${agentic.planning.max-steps:6}") int maxSteps
    ) {
        return new PlanValidator(Set.copyOf(actions), maxSteps);
    }

    @Bean
    public FixedPlanner fixedPlanner(Clock clock) {
        return new FixedPlanner(clock);
    }

    @Bean
    public LlmAssistedPlanner llmAssistedPlanner(
            LlmClient llmClient,
            PlanValidator planValidator,
            FixedPlanner fixedPlanner,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        return new LlmAssistedPlanner(llmClient, planValidator, fixedPlanner, objectMapper, clock);
    }

    @Bean
    public ReplanService replanService(
            PlanValidator planValidator,
            @Value("${agentic.planning.max-replans:2}") int maxReplans,
            Clock clock
    ) {
        return new ReplanService(planValidator, maxReplans, clock);
    }
}
```

```java
package com.example.agentic.api;

import com.example.agentic.application.plan.FixedPlanner;
import com.example.agentic.application.plan.LlmAssistedPlanner;
import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanningContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/plans")
public class PlanController {

    private final FixedPlanner fixedPlanner;
    private final LlmAssistedPlanner llmAssistedPlanner;

    public PlanController(FixedPlanner fixedPlanner, LlmAssistedPlanner llmAssistedPlanner) {
        this.fixedPlanner = fixedPlanner;
        this.llmAssistedPlanner = llmAssistedPlanner;
    }

    @PostMapping("/fixed")
    public Plan createFixed(@Valid @RequestBody PlanRequest request) {
        return fixedPlanner.createPlan(request.goal(), request.toContext());
    }

    @PostMapping
    public Plan createAssisted(@Valid @RequestBody PlanRequest request) {
        return llmAssistedPlanner.createPlan(request.goal(), request.toContext());
    }

    public record PlanRequest(
            @NotBlank String goal,
            String customerId,
            String sku,
            Integer requestedQty
    ) {
        PlanningContext toContext() {
            return new PlanningContext(customerId, sku, requestedQty, Map.of());
        }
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
curl.exe -s -X POST http://localhost:8080/api/plans/fixed -H "Content-Type: application/json" -d "{\"goal\":\"Prepare draft invoice\",\"customerId\":\"R-104\",\"sku\":\"OIL-1L\",\"requestedQty\":20}"

curl.exe -s -X POST http://localhost:8080/api/plans -H "Content-Type: application/json" -d "{\"goal\":\"Prepare draft invoice\",\"customerId\":\"R-104\",\"sku\":\"OIL-1L\",\"requestedQty\":20}"
```

### PowerShell

```powershell
curl.exe -s -X POST http://localhost:8080/api/plans/fixed `
  -H "Content-Type: application/json" `
  -d '{"goal":"Prepare draft invoice","customerId":"R-104","sku":"OIL-1L","requestedQty":20}' | ConvertFrom-Json | ConvertTo-Json -Depth 6

curl.exe -s -X POST http://localhost:8080/api/plans `
  -H "Content-Type: application/json" `
  -d '{"goal":"Prepare draft invoice","customerId":"R-104","sku":"OIL-1L","requestedQty":20}' | ConvertFrom-Json | ConvertTo-Json -Depth 6
```

---

## 7. Expected Output

**Deterministic `POST /api/plans/fixed` (`HTTP 200 OK`):**

```json
{
  "planId": "plan-3f90b12a",
  "goal": "Prepare draft invoice",
  "plannerSource": "FIXED_DETERMINISTIC",
  "steps": [
    {
      "stepId": "s1",
      "action": "lookup_customer",
      "dependsOn": [],
      "arguments": {"customerId": "R-104"},
      "preconditions": ["authenticated_user_present"],
      "expectedOutput": "Active customer profile and billing tier"
    },
    {
      "stepId": "s2",
      "action": "check_credit_limit",
      "dependsOn": ["s1"],
      "arguments": {"customerId": "R-104"},
      "preconditions": ["customer_is_active"],
      "expectedOutput": "Remaining credit limit"
    },
    {
      "stepId": "s3",
      "action": "check_inventory",
      "dependsOn": [],
      "arguments": {"sku": "OIL-1L", "qty": 20},
      "preconditions": ["valid_sku"],
      "expectedOutput": "Available stock count"
    },
    {
      "stepId": "s4",
      "action": "calculate_invoice_draft",
      "dependsOn": ["s1", "s2", "s3"],
      "arguments": {"customerId": "R-104", "sku": "OIL-1L", "qty": 20},
      "preconditions": ["stock_sufficient", "credit_available"],
      "expectedOutput": "Draft invoice payload pending approval"
    },
    {
      "stepId": "s5",
      "action": "request_approval",
      "dependsOn": ["s4"],
      "arguments": {"customerId": "R-104"},
      "preconditions": ["draft_created"],
      "expectedOutput": "Human approval ticket created"
    }
  ],
  "notes": ["Generated by deterministic FixedPlanner"],
  "createdAt": "2026-12-26T07:20:00Z"
}
```

When Day 23's fallback demo `LlmClient` is active (returning a `CALL_TOOL` decision rather than a `steps` plan), `POST /api/plans` safely falls back with `"plannerSource": "FALLBACK_FIXED"` and records the exact rejection reason inside `"notes"`!

---

## 8. Tests (`PlannerAndValidatorTest.java`)

```java
package com.example.agentic.application.plan;

import com.example.agentic.application.llm.LlmClient;
import com.example.agentic.application.llm.LlmResponse;
import com.example.agentic.domain.plan.Plan;
import com.example.agentic.domain.plan.PlanStep;
import com.example.agentic.domain.plan.PlanValidationResult;
import com.example.agentic.domain.plan.PlanningContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlannerAndValidatorTest {

    private static final Set<String> ALLOWLIST = Set.of(
            "lookup_customer", "check_inventory", "check_credit_limit",
            "calculate_invoice_draft", "request_approval", "send_summary"
    );
    private final Clock fixedClock = Clock.fixed(Instant.parse("2026-12-26T07:20:00Z"), ZoneOffset.UTC);
    private final PlanValidator validator = new PlanValidator(ALLOWLIST, 5);
    private final FixedPlanner fixedPlanner = new FixedPlanner(fixedClock);
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void fixedInvoicePlanPassesValidation() {
        Plan plan = fixedPlanner.createPlan("Prepare draft invoice",
                new PlanningContext("R-104", "OIL-1L", 20, Map.of()));

        PlanValidationResult result = validator.validate(plan);
        assertTrue(result.valid(), "Expected valid plan but got: " + result.errors());
        assertEquals(5, plan.steps().size());
        assertEquals("FIXED_DETERMINISTIC", plan.plannerSource());
    }

    @Test
    void validatorRejectsDisallowedActionAndStepCapAndCycle() {
        List<PlanStep> badSteps = List.of(
                new PlanStep("s1", "shell_exec", List.of("s2"), Map.of(), List.of("none"), "bad"),
                new PlanStep("s2", "check_inventory", List.of("s1"), Map.of(), List.of("ok"), "cycle")
        );
        PlanValidationResult result = validator.validateSteps(badSteps);
        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("Disallowed action 'shell_exec'")));

        List<PlanStep> cyclic = List.of(
                new PlanStep("s1", "lookup_customer", List.of("s2"), Map.of(), List.of(), "a"),
                new PlanStep("s2", "check_inventory", List.of("s1"), Map.of(), List.of(), "b")
        );
        assertTrue(validator.validateSteps(cyclic).errors().stream().anyMatch(e -> e.contains("cycle")));

        List<PlanStep> tooLong = List.of(
                new PlanStep("s1", "check_inventory", List.of(), Map.of(), List.of(), "1"),
                new PlanStep("s2", "check_inventory", List.of(), Map.of(), List.of(), "2"),
                new PlanStep("s3", "check_inventory", List.of(), Map.of(), List.of(), "3"),
                new PlanStep("s4", "check_inventory", List.of(), Map.of(), List.of(), "4"),
                new PlanStep("s5", "check_inventory", List.of(), Map.of(), List.of(), "5"),
                new PlanStep("s6", "check_inventory", List.of(), Map.of(), List.of(), "6")
        );
        assertTrue(validator.validateSteps(tooLong).errors().stream().anyMatch(e -> e.contains("maxSteps")));
    }

    @Test
    void llmPlannerAcceptsValidAllowlistedJsonPlan() {
        LlmClient validLlm = req -> new LlmResponse(
                """
                {"steps":[
                  {"stepId":"s1","action":"check_inventory","dependsOn":[],"arguments":{"sku":"OIL-1L"},"preconditions":["valid_sku"],"expectedOutput":"stock"},
                  {"stepId":"s2","action":"send_summary","dependsOn":["s1"],"arguments":{},"preconditions":["stock_read"],"expectedOutput":"summary"}
                ]}
                """, 100, 80, "fake-qwen");

        LlmAssistedPlanner planner = new LlmAssistedPlanner(validLlm, validator, fixedPlanner, mapper, fixedClock);
        Plan plan = planner.createPlan("Check stock and summarize",
                new PlanningContext("R-104", "OIL-1L", 10, Map.of()));

        assertEquals("LLM_ASSISTED", plan.plannerSource());
        assertEquals(2, plan.steps().size());
    }

    @Test
    void llmPlannerFallsBackWhenModelProposesMalformedOrDisallowedPlan() {
        LlmClient malformedLlm = req -> new LlmResponse("{not-valid-json", 40, 10, "fake-qwen");
        LlmAssistedPlanner p1 = new LlmAssistedPlanner(malformedLlm, validator, fixedPlanner, mapper, fixedClock);
        Plan fallback1 = p1.createPlan("Prepare draft invoice",
                new PlanningContext("R-104", "OIL-1L", 10, Map.of()));
        assertEquals("FALLBACK_FIXED", fallback1.plannerSource());
        assertTrue(fallback1.notes().stream().anyMatch(n -> n.contains("Malformed")));

        LlmClient maliciousLlm = req -> new LlmResponse(
                """
                {"steps":[{"stepId":"s1","action":"drop_all_invoices","dependsOn":[],"arguments":{},"preconditions":[],"expectedOutput":"boom"}]}
                """, 40, 30, "fake-qwen");
        LlmAssistedPlanner p2 = new LlmAssistedPlanner(maliciousLlm, validator, fixedPlanner, mapper, fixedClock);
        Plan fallback2 = p2.createPlan("Prepare draft invoice",
                new PlanningContext("R-104", "OIL-1L", 10, Map.of()));
        assertEquals("FALLBACK_FIXED", fallback2.plannerSource());
        assertTrue(fallback2.notes().stream().anyMatch(n -> n.contains("Disallowed action")));
    }

    @Test
    void replanServicePreservesCompletedStepsAndEnforcesMaxReplans() {
        ReplanService replanService = new ReplanService(validator, 1, fixedClock);
        Plan initial = fixedPlanner.createPlan("Prepare draft invoice",
                new PlanningContext("R-104", "OIL-1L", 50, Map.of()));

        List<PlanStep> revisedTail = List.of(
                new PlanStep("s4-retry", "send_summary", List.of("s1"),
                        Map.of("message", "Partial stock only"), List.of("stock_checked"), "Notify clerk")
        );
        Plan replanned = replanService.replanAfterFailure(
                initial, Set.of("s1"), "s3", "Only 30 cartons available", revisedTail, 1);

        assertEquals("REPLANNED", replanned.plannerSource());
        assertEquals(2, replanned.steps().size());
        assertEquals("s1", replanned.steps().get(0).stepId());

        assertThrows(IllegalStateException.class, () -> replanService.replanAfterFailure(
                initial, Set.of("s1"), "s3", "Retry again", revisedTail, 2));
    }
}
```

---

## 9. Common Errors & Debugging

1. **`Unrecognized field "description"` in `LlmAssistedPlanner`:**
   - **Cause:** `@JsonIgnoreProperties(ignoreUnknown = false)` rejected an extra field hallucinated by `qwen3:4b`.
   - **Fix:** Tighten the system prompt schema example — keep strict deserialization enabled so unexpected injected fields never slip through.
2. **Valid-looking `FixedPlanner` fails validation with `maxSteps`:**
   - **Cause:** `agentic.planning.max-steps` was set to `4` while the invoice flow has `5` steps.
   - **Fix:** Match config cap (`6`) to your largest legitimate workflow plus 1 buffer step.
3. **Kahn's cycle detection reports a false error when dependencies are duplicated (`["s1","s1"]`):**
   - **Cause:** Counting duplicate edges increments `inDegree` twice unless deduplicated or checked.
   - **Fix:** Avoid duplicate deps in steps (or convert `step.dependsOn()` to `new HashSet<>(step.dependsOn())` inside `hasCycle`).
4. **LLM planner keeps picking `FALLBACK_FIXED` in production without alerts:**
   - **Cause:** Fallback hides model/prompt breakage silently!
   - **Fix:** Emit a metric counter (`agent.plan.fallback_total`) tagged by reason so ops notices immediately.

---

## 10. Production Considerations & Engineering Rules

| Concern | Day 24 Prototype | Production Standard |
| :--- | :--- | :--- |
| **Action allowlist** | Static YAML list | Per-tenant, per-user allowlist intersecting with RBAC (Day 25) |
| **Argument validation** | Checks keys exist as map | Strict JSON Schema validation per action |
| **Fallback visibility** | `notes` field in response | Micrometer counter + alert when fallback rate > 10% |
| **DAG execution** | Sequential plan list | Parallelizable topological DAG runner (Day 69) |

**Engineering Rules applied today:**
- **Rule 2:** Every proposed step and argument is validated against an allowlist before execution.
- **Rule 6:** Plans are capped by `maxSteps` and replans by `maxReplans`.
- **Rule 9:** `FixedPlanner` acts as a zero-LLM deterministic fallback whenever `LlmAssistedPlanner` fails or proposes bad actions.
- **Rule 11:** Start with deterministic planning first; layer LLM planning only where flexibility earns its complexity.

---

## 11. Real-World Example: Partial Stock Invoice Replanning

1. `FixedPlanner` creates `s1 (lookup_customer) -> s2 (check_credit_limit) -> s4 (calculate_invoice_draft) -> s5 (request_approval)` alongside `s3 (check_inventory)`.
2. `s1` succeeds (Retailer R-104 is active). `s3` fails because only 30 of 50 cartons are available.
3. `ReplanService` keeps `s1` immutable, drops the stale `s4` draft step, and schedules a bounded replacement step `send_summary` asking the clerk to confirm a 30-carton draft plus 20-carton backorder.
4. Zero duplicate customer lookups, zero invalid tools, zero runaway replanning!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Compare fixed planning vs LLM-assisted planning and list pros/cons of each.
2. **10 min — Architecture:** Trace Kahn's topological sort on a 3-node cycle (`A -> B -> C -> A`).
3. **40 min — Coding:** Implement `PlanValidator`, `FixedPlanner`, `LlmAssistedPlanner`, `ReplanService`, and `PlanController`.
4. **10 min — Testing:** Run `PlannerAndValidatorTest` and test `POST /api/plans/fixed` via `curl.exe`.
5. **10 min — Notes:** Write down one case where replanning must NOT rerun an earlier step.

### Assignment
Add per-action required argument validation inside `PlanValidator` (for example, `check_inventory` must contain `sku`, and `lookup_customer` must contain `customerId`). Reject plans missing required arguments and test fallback behavior.

### Definition of Done
- [ ] `FixedPlanner` builds a valid 5-step invoice plan before any LLM is called.
- [ ] `PlanValidator` blocks disallowed actions, plans exceeding `maxSteps`, unknown dependencies, and cycles.
- [ ] `LlmAssistedPlanner` falls back cleanly to `FALLBACK_FIXED` on malformed JSON, exceptions, or disallowed tools.
- [ ] `ReplanService` preserves succeeded steps and enforces `maxReplans`.
- [ ] All unit tests pass and changes are committed to Git.

---

## 13. Interview Questions

1. **Why should you implement `FixedPlanner` before `LlmAssistedPlanner`?**
   *Answer:* It establishes a deterministic baseline, handles well-known business flows at zero token cost, and serves as a safe production fallback whenever the model emits malformed or disallowed plans.
2. **How do you guarantee an LLM-proposed plan cannot call dangerous tools?**
   *Answer:* Validate every step's `action` name against an explicit backend `Set<String>` allowlist (plus RBAC/scope checks at execution time on Day 25) and reject the entire plan if any step fails.
3. **Why is cycle detection required in a plan with `dependsOn`?**
   *Answer:* A cyclic dependency like `s1 -> s2 -> s1` deadlocks an executor forever. Kahn's topological sort detects cycles in O(V + E) time before any step starts.
4. **What should happen to already-succeeded steps during replanning?**
   *Answer:* Keep them immutable and never silently re-execute side-effecting steps; replan only the failed/pending tail of the DAG under a strict `maxReplans` cap.
5. **Why does strict fallback still need metrics/alerting?**
   *Answer:* Silent fallbacks mask broken prompts, schema drift, or LLM outages. Emitting `agent.plan.fallback_total` with the rejection reason exposes regressions early.
