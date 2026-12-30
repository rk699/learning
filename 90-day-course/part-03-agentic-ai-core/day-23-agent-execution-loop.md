# Day 23 — Agent Execution Loop: Bounded Runs, Budgets, and Loop Detection

| Field | Value |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 23 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | `BoundedAgentRunner` with `maxIterations`, `deadline`, `maxToolCalls`, `maxEstimatedTokens`, canonical SHA-256 loop detection, and structured `AgentRunResult` |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 22 — Agent Concepts](./day-22-agent-concepts.md) |
| **Next** | [Day 24 — Planning and Decomposition](./day-24-planning-and-decomposition.md) |

---

## 1. Concept (Simple English + Hinglish)

Yesterday you built the finite state machine (`START -> PLAN -> ACT -> REVIEW -> DONE / FAILED`). Today you build the **engine** that drives it: the **agent execution loop**.

Every agent loop repeats one cycle:
1. **Observe** current goal and verified tool outputs collected so far.
2. **Plan / Decide** the next action (`CALL_TOOL`, `FINISH`, or `FAIL`).
3. **Act** by executing the chosen tool (if allowed and within budget).
4. **Observe** the tool output and check stop conditions before looping again.

**Hinglish intuition:**
Socho ek junior developer ko bug fix karne bola aur `while (true)` likh diya. Agar woh same API call 50 baar maar de ya 10 minute tak sochta rahe, toh bill aur latency dono phat jayenge!
Production mein agent loop **hamesha bounded** hota hai — char hard brakes ke saath:
1. **`maxIterations`:** Kitne loop turns maximum chal sakte hain (e.g., 6).
2. **`deadline` (`Instant`):** Wall-clock cutoff (e.g., 30 seconds).
3. **`maxToolCalls`:** Total tool executions cap (e.g., 5).
4. **`maxEstimatedTokens`:** Token cost/context budget cap (e.g., 4000).
5. **Loop detection:** Agar agent ne wahi exact `toolName + canonicalArgs` pehle call kiya hai, toh turant break karke `LOOP_DETECTED` return karo!

### When to Use a Bounded Loop — and When NOT to

- **Use it** when the agent genuinely needs 1 to N dynamic observe-act rounds (for example: check customer -> check stock -> recalculate quantity -> finish).
- **Do NOT use an unbounded `while (!done)` loop**, ever — not even in local prototypes. Always construct a budget object with sane defaults.

---

## 2. Internals (Under the Hood)

Three subtle engineering details separate a toy loop from a reliable Java loop:

1. **Pre-call AND post-call budget checks:**
   - Before calling the LLM, check `clock.instant().isAfter(deadline)` and `totalEstimatedTokens >= maxEstimatedTokens`.
   - After calling the LLM, add the returned token count and re-check `totalEstimatedTokens > maxEstimatedTokens` before executing any side-effecting tool!
   - Why? You cannot undo tokens already spent, **but you can refuse to spend more or run another tool once the budget is crossed.**
2. **Canonical JSON hashing for loop detection:**
   - Suppose turn 1 asks `check_inventory({"sku":"OIL-1L","qty":10})` and turn 2 asks `check_inventory({"qty":10,"sku":"OIL-1L"})`.
   - A naive `args.toString()` hash treats those two maps as different strings!
   - Our `ActionHasher` uses Jackson with `SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS` (and recursively sorts nested maps) before computing SHA-256. Both calls produce the exact same fingerprint, catching semantic duplicates immediately.
3. **Structured trace instead of log scraping:**
   - `BoundedAgentRunner` returns `AgentRunResult` containing `stopReason`, `finalState`, `totalIterations`, `totalToolCalls`, `totalEstimatedTokens`, `elapsedMs`, `failureDetail`, and an immutable `List<AgentStepTrace>`.
   - Even when the agent fails, the caller gets a predictable JSON report explaining **why** it stopped.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Start["POST /api/agent/run"] --> Budget["Create deadline = clock.instant() + maxWallTime"]
    Budget --> LoopCheck{"Iteration, Deadline, or Token Cap Exceeded?"}
    LoopCheck -- Yes --> Fail["Transition to FAILED + AgentStopReason"]
    LoopCheck -- No --> Decide["AgentPolicy.decide (calls LlmClient)"]
    Decide --> TokenCheck{"Tokens > maxEstimatedTokens?"}
    TokenCheck -- Yes --> Fail
    TokenCheck -- No --> Switch{"DecisionType"}
    Switch -- FINISH --> Review["ACT/PLAN -> REVIEW -> DONE"]
    Switch -- FAIL --> Fail
    Switch -- CALL_TOOL --> Hash["ActionHasher (canonical SHA-256)"]
    Hash --> Dup{"Seen Hash or Tool Cap?"}
    Dup -- Yes --> Fail
    Dup -- No --> Invoke["ToolInvoker.invoke (stubbed today, authorized Day 25)"]
    Invoke --> Observe["Append observation to trace"]
    Observe --> LoopCheck
    Review --> Result["Return AgentRunResult"]
    Fail --> Result
```

### Package Tree Diff (Cumulative from Day 22)

```text
src/main/java/com/example/agentic
├── api/
│   ├── AgentRunController.java               [NEW - Day 23]
│   └── AgentStateController.java
├── application/
│   ├── agent/
│   │   ├── ActionHasher.java                 [NEW - Day 23]
│   │   ├── AgentPolicy.java                  [NEW - Day 23]
│   │   ├── AgentStateMachine.java
│   │   ├── BoundedAgentRunner.java           [NEW - Day 23]
│   │   ├── LlmAgentPolicy.java               [NEW - Day 23]
│   │   └── ToolInvoker.java                  [NEW - Day 23]
│   └── llm/
│       ├── LlmClient.java                    [REUSED from Day 9]
│       ├── LlmRequest.java                   [REUSED from Day 9]
│       └── LlmResponse.java                  [REUSED from Day 9]
├── config/
│   ├── AgentRunnerConfig.java                [NEW - Day 23]
│   └── ClockConfig.java
└── domain/
    └── agent/
        ├── AgentBudget.java                  [NEW - Day 23]
        ├── AgentDecision.java                [NEW - Day 23]
        ├── AgentRunResult.java               [NEW - Day 23]
        ├── AgentState.java
        ├── AgentStepTrace.java               [NEW - Day 23]
        └── AgentStopReason.java              [NEW - Day 23]
```

---

## 4. Dependencies & Configuration

No extra Maven dependencies beyond Spring Boot `3.5.16` web, validation, actuator, and test starters (Jackson `ObjectMapper` is included automatically via `spring-boot-starter-web`).

### `src/main/resources/application.yml` (Delta)

```yaml
agentic:
  loop:
    max-iterations: 6
    max-wall-seconds: 30
    max-tool-calls: 5
    max-estimated-tokens: 4000
```

> Note: When running locally with Ollama (`qwen3:4b`) on a CPU laptop, increase `max-wall-seconds` to `90` because local CPU inference can take 8–15 seconds per turn.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Shared `LlmClient` Contracts (Reused from Day 9 — Shown for Completeness)

If you already created these in Part II, keep your existing classes and verify the field names match.

```java
package com.example.agentic.application.llm;

public record LlmRequest(
        String systemPrompt,
        String userPrompt,
        double temperature,
        int maxTokens
) {
}
```

```java
package com.example.agentic.application.llm;

public record LlmResponse(
        String content,
        int estimatedPromptTokens,
        int estimatedCompletionTokens,
        String model
) {
    public int totalEstimatedTokens() {
        return Math.max(0, estimatedPromptTokens) + Math.max(0, estimatedCompletionTokens);
    }
}
```

```java
package com.example.agentic.application.llm;

public interface LlmClient {
    LlmResponse generate(LlmRequest request);
}
```

### 5.2 `AgentBudget.java`

```java
package com.example.agentic.domain.agent;

import java.time.Duration;
import java.util.Objects;

public record AgentBudget(
        int maxIterations,
        Duration maxWallTime,
        int maxToolCalls,
        int maxEstimatedTokens
) {
    public AgentBudget {
        if (maxIterations < 1) {
            throw new IllegalArgumentException("maxIterations must be >= 1");
        }
        Objects.requireNonNull(maxWallTime, "maxWallTime must not be null");
        if (maxWallTime.isZero() || maxWallTime.isNegative()) {
            throw new IllegalArgumentException("maxWallTime must be positive");
        }
        if (maxToolCalls < 0) {
            throw new IllegalArgumentException("maxToolCalls must be >= 0");
        }
        if (maxEstimatedTokens < 1) {
            throw new IllegalArgumentException("maxEstimatedTokens must be >= 1");
        }
    }

    public static AgentBudget defaultBudget() {
        return new AgentBudget(6, Duration.ofSeconds(30), 5, 4000);
    }
}
```

### 5.3 `AgentStopReason.java`

```java
package com.example.agentic.domain.agent;

public enum AgentStopReason {
    COMPLETED,
    MAX_ITERATIONS_EXCEEDED,
    DEADLINE_EXCEEDED,
    MAX_TOOL_CALLS_EXCEEDED,
    MAX_TOKENS_EXCEEDED,
    LOOP_DETECTED,
    INVALID_TRANSITION,
    MODEL_ERROR,
    TOOL_ERROR
}
```

### 5.4 `AgentDecision.java`

```java
package com.example.agentic.domain.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = false)
public record AgentDecision(
        DecisionType type,
        String toolName,
        Map<String, Object> arguments,
        String finalAnswer,
        String rationale
) {
    public enum DecisionType {
        CALL_TOOL,
        FINISH,
        FAIL
    }

    public AgentDecision {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}
```

### 5.5 `AgentStepTrace.java`

```java
package com.example.agentic.domain.agent;

import java.time.Instant;

public record AgentStepTrace(
        int iteration,
        AgentState state,
        String actionName,
        String argsHash,
        int estimatedTokens,
        long durationMs,
        String outcome,
        String detail,
        Instant timestamp
) {
}
```

### 5.6 `AgentRunResult.java`

```java
package com.example.agentic.domain.agent;

import java.util.List;

public record AgentRunResult(
        String runId,
        String goal,
        AgentState finalState,
        AgentStopReason stopReason,
        String finalAnswer,
        int totalIterations,
        int totalToolCalls,
        int totalEstimatedTokens,
        long elapsedMs,
        List<AgentStepTrace> trace,
        String failureDetail
) {
    public AgentRunResult {
        trace = List.copyOf(trace);
    }

    public boolean succeeded() {
        return finalState == AgentState.DONE && stopReason == AgentStopReason.COMPLETED;
    }
}
```

### 5.7 `ActionHasher.java`

```java
package com.example.agentic.application.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public class ActionHasher {

    private final ObjectMapper canonicalMapper;

    public ActionHasher(ObjectMapper baseMapper) {
        this.canonicalMapper = baseMapper.copy()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    public String hash(String toolName, Map<String, Object> arguments) {
        Objects.requireNonNull(toolName, "toolName must not be null");
        String normalizedTool = toolName.trim().toLowerCase();
        Object canonicalArgs = canonicalize(arguments == null ? Map.of() : arguments);
        try {
            String payload = normalizedTool + ":" + canonicalMapper.writeValueAsString(canonicalArgs);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Failed to hash tool action: " + normalizedTool, ex);
        }
    }

    @SuppressWarnings("unchecked")
    private Object canonicalize(Object value) {
        if (value instanceof Map<?, ?> rawMap) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), canonicalize(entry.getValue()));
            }
            return sorted;
        }
        if (value instanceof List<?> rawList) {
            List<Object> normalized = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                normalized.add(canonicalize(item));
            }
            return normalized;
        }
        return value;
    }
}
```

### 5.8 `ToolInvoker.java`

This minimal boundary lets Day 23 execute tools cleanly. On Day 25, `AuthorizedToolRegistry` implements this exact interface to enforce roles, scopes, tenant isolation, and auditing.

```java
package com.example.agentic.application.agent;

import java.util.Map;

public interface ToolInvoker {

    ToolInvocationOutcome invoke(String runId, int iteration, String toolName, Map<String, Object> arguments);

    record ToolInvocationOutcome(boolean success, String observationJson, String errorMessage) {
    }
}
```

### 5.9 `AgentPolicy.java` and `LlmAgentPolicy.java`

```java
package com.example.agentic.application.agent;

import com.example.agentic.domain.agent.AgentDecision;

import java.util.List;

public interface AgentPolicy {

    PolicyOutcome decide(String goal, List<String> observations, int iteration);

    record PolicyOutcome(AgentDecision decision, int estimatedTokens) {
    }
}
```

```java
package com.example.agentic.application.agent;

import com.example.agentic.application.llm.LlmClient;
import com.example.agentic.application.llm.LlmRequest;
import com.example.agentic.application.llm.LlmResponse;
import com.example.agentic.domain.agent.AgentDecision;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

public class LlmAgentPolicy implements AgentPolicy {

    private static final String SYSTEM_PROMPT = """
            You are a bounded backend planning assistant.
            Respond with STRICT JSON matching exactly:
            {"type":"CALL_TOOL|FINISH|FAIL","toolName":"string or null","arguments":{},"finalAnswer":"string or null","rationale":"short reason"}
            Do not add markdown code fences or extra fields.
            Available read-only actions: check_inventory, lookup_customer.
            Never invent stock quantities, invoice totals, or permissions.
            """;

    private final LlmClient llmClient;
    private final ObjectMapper objectMapper;

    public LlmAgentPolicy(LlmClient llmClient, ObjectMapper objectMapper) {
        this.llmClient = llmClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public PolicyOutcome decide(String goal, List<String> observations, int iteration) {
        String userPrompt = buildUserPrompt(goal, observations, iteration);
        LlmResponse response = llmClient.generate(new LlmRequest(SYSTEM_PROMPT, userPrompt, 0.0, 400));
        AgentDecision decision = parseStrictDecision(response.content());
        return new PolicyOutcome(decision, response.totalEstimatedTokens());
    }

    private String buildUserPrompt(String goal, List<String> observations, int iteration) {
        StringBuilder sb = new StringBuilder();
        sb.append("Goal: ").append(goal).append('\n');
        sb.append("Iteration: ").append(iteration).append('\n');
        sb.append("Observations:\n");
        if (observations.isEmpty()) {
            sb.append("- (none yet)\n");
        } else {
            for (String obs : observations) {
                sb.append("- ").append(obs).append('\n');
            }
        }
        sb.append("Choose the single next JSON decision.");
        return sb.toString();
    }

    private AgentDecision parseStrictDecision(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new IllegalArgumentException("Model returned empty decision payload");
        }
        String trimmed = rawContent.trim();
        try {
            AgentDecision decision = objectMapper.readValue(trimmed, AgentDecision.class);
            if (decision.type() == null) {
                throw new IllegalArgumentException("Decision type must not be null");
            }
            if (decision.type() == AgentDecision.DecisionType.CALL_TOOL
                    && (decision.toolName() == null || decision.toolName().isBlank())) {
                throw new IllegalArgumentException("toolName is required when type=CALL_TOOL");
            }
            return decision;
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Malformed decision JSON: " + ex.getOriginalMessage(), ex);
        }
    }
}
```

### 5.10 `BoundedAgentRunner.java`

```java
package com.example.agentic.application.agent;

import com.example.agentic.application.agent.AgentPolicy.PolicyOutcome;
import com.example.agentic.application.agent.ToolInvoker.ToolInvocationOutcome;
import com.example.agentic.domain.agent.AgentBudget;
import com.example.agentic.domain.agent.AgentDecision;
import com.example.agentic.domain.agent.AgentRunResult;
import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.agent.AgentStepTrace;
import com.example.agentic.domain.agent.AgentStopReason;
import com.example.agentic.domain.agent.InvalidAgentTransitionException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public class BoundedAgentRunner {

    private final AgentPolicy policy;
    private final ToolInvoker toolInvoker;
    private final ActionHasher actionHasher;
    private final Clock clock;

    public BoundedAgentRunner(
            AgentPolicy policy,
            ToolInvoker toolInvoker,
            ActionHasher actionHasher,
            Clock clock
    ) {
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.toolInvoker = Objects.requireNonNull(toolInvoker, "toolInvoker must not be null");
        this.actionHasher = Objects.requireNonNull(actionHasher, "actionHasher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public AgentRunResult run(String goal, AgentBudget budget) {
        Objects.requireNonNull(budget, "budget must not be null");
        String runId = "run-" + UUID.randomUUID().toString().substring(0, 8);
        Instant startTime = clock.instant();
        Instant deadline = startTime.plus(budget.maxWallTime());
        AgentStateMachine machine = new AgentStateMachine(clock);

        List<AgentStepTrace> trace = new ArrayList<>();
        List<String> observations = new ArrayList<>();
        Set<String> seenActionHashes = new HashSet<>();

        int totalIterations = 0;
        int totalToolCalls = 0;
        int totalEstimatedTokens = 0;

        if (goal == null || goal.isBlank()) {
            safeFail(machine, "Blank goal");
            return buildResult(runId, "", machine.currentState(), AgentStopReason.INVALID_TRANSITION,
                    null, 0, 0, 0, startTime, trace, "Goal must not be blank");
        }

        try {
            machine.transitionTo(AgentState.PLAN, "Goal received");

            while (true) {
                if (totalIterations >= budget.maxIterations()) {
                    return failRun(runId, goal, machine, AgentStopReason.MAX_ITERATIONS_EXCEEDED,
                            "Reached maxIterations=" + budget.maxIterations(),
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }
                if (clock.instant().isAfter(deadline)) {
                    return failRun(runId, goal, machine, AgentStopReason.DEADLINE_EXCEEDED,
                            "Wall-clock deadline exceeded: " + deadline,
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }
                if (totalEstimatedTokens >= budget.maxEstimatedTokens()) {
                    return failRun(runId, goal, machine, AgentStopReason.MAX_TOKENS_EXCEEDED,
                            "Token budget exhausted before model call: " + totalEstimatedTokens,
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                totalIterations++;
                Instant stepStart = clock.instant();
                PolicyOutcome policyOutcome;
                try {
                    policyOutcome = policy.decide(goal, List.copyOf(observations), totalIterations);
                } catch (RuntimeException ex) {
                    trace.add(new AgentStepTrace(totalIterations, machine.currentState(), "policy.decide",
                            "", 0, elapsedMs(stepStart), "ERROR", ex.getMessage(), clock.instant()));
                    return failRun(runId, goal, machine, AgentStopReason.MODEL_ERROR,
                            "Policy/model failed: " + ex.getMessage(),
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                totalEstimatedTokens += Math.max(0, policyOutcome.estimatedTokens());
                if (totalEstimatedTokens > budget.maxEstimatedTokens()) {
                    trace.add(new AgentStepTrace(totalIterations, machine.currentState(), "budget.check",
                            "", policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                            "BUDGET_EXCEEDED", "Tokens=" + totalEstimatedTokens, clock.instant()));
                    return failRun(runId, goal, machine, AgentStopReason.MAX_TOKENS_EXCEEDED,
                            "Token budget exceeded after model call: " + totalEstimatedTokens
                                    + " > " + budget.maxEstimatedTokens(),
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                AgentDecision decision = policyOutcome.decision();
                if (decision.type() == AgentDecision.DecisionType.FINISH) {
                    machine.transitionTo(AgentState.REVIEW, "Model proposed finish");
                    trace.add(new AgentStepTrace(totalIterations, AgentState.REVIEW, "FINISH",
                            "", policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                            "OK", decision.rationale(), clock.instant()));
                    machine.transitionTo(AgentState.DONE, "Run verified within budget");
                    return buildResult(runId, goal, machine.currentState(), AgentStopReason.COMPLETED,
                            decision.finalAnswer(), totalIterations, totalToolCalls,
                            totalEstimatedTokens, startTime, trace, null);
                }

                if (decision.type() == AgentDecision.DecisionType.FAIL) {
                    String reason = decision.rationale() == null ? "Policy aborted run" : decision.rationale();
                    trace.add(new AgentStepTrace(totalIterations, machine.currentState(), "FAIL",
                            "", policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                            "ABORT", reason, clock.instant()));
                    return failRun(runId, goal, machine, AgentStopReason.MODEL_ERROR, reason,
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                String hash = actionHasher.hash(decision.toolName(), decision.arguments());
                if (!seenActionHashes.add(hash)) {
                    trace.add(new AgentStepTrace(totalIterations, machine.currentState(), decision.toolName(),
                            hash, policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                            "LOOP_DETECTED", "Repeated identical tool + arguments", clock.instant()));
                    return failRun(runId, goal, machine, AgentStopReason.LOOP_DETECTED,
                            "Duplicate tool invocation detected for tool=" + decision.toolName() + ", hash=" + hash,
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                if (totalToolCalls >= budget.maxToolCalls()) {
                    trace.add(new AgentStepTrace(totalIterations, machine.currentState(), decision.toolName(),
                            hash, policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                            "TOOL_CAP", "Reached maxToolCalls=" + budget.maxToolCalls(), clock.instant()));
                    return failRun(runId, goal, machine, AgentStopReason.MAX_TOOL_CALLS_EXCEEDED,
                            "Tool call budget exhausted: " + budget.maxToolCalls(),
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                if (clock.instant().isAfter(deadline)) {
                    return failRun(runId, goal, machine, AgentStopReason.DEADLINE_EXCEEDED,
                            "Deadline exceeded before tool invocation",
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                machine.transitionTo(AgentState.ACT, "Invoking tool " + decision.toolName());
                totalToolCalls++;

                ToolInvocationOutcome outcome = toolInvoker.invoke(
                        runId, totalIterations, decision.toolName(), decision.arguments());

                if (!outcome.success()) {
                    trace.add(new AgentStepTrace(totalIterations, AgentState.ACT, decision.toolName(),
                            hash, policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                            "TOOL_ERROR", outcome.errorMessage(), clock.instant()));
                    return failRun(runId, goal, machine, AgentStopReason.TOOL_ERROR,
                            "Tool failed: " + outcome.errorMessage(),
                            totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace);
                }

                observations.add(decision.toolName() + " => " + outcome.observationJson());
                trace.add(new AgentStepTrace(totalIterations, AgentState.ACT, decision.toolName(),
                        hash, policyOutcome.estimatedTokens(), elapsedMs(stepStart),
                        "OK", outcome.observationJson(), clock.instant()));

                machine.transitionTo(AgentState.PLAN, "Observation recorded, deciding next step");
            }
        } catch (InvalidAgentTransitionException ex) {
            safeFail(machine, ex.getMessage());
            return buildResult(runId, goal, machine.currentState(), AgentStopReason.INVALID_TRANSITION,
                    null, totalIterations, totalToolCalls, totalEstimatedTokens, startTime, trace, ex.getMessage());
        }
    }

    private AgentRunResult failRun(
            String runId,
            String goal,
            AgentStateMachine machine,
            AgentStopReason stopReason,
            String detail,
            int iterations,
            int toolCalls,
            int tokens,
            Instant startTime,
            List<AgentStepTrace> trace
    ) {
        safeFail(machine, detail);
        return buildResult(runId, goal, machine.currentState(), stopReason,
                null, iterations, toolCalls, tokens, startTime, trace, detail);
    }

    private void safeFail(AgentStateMachine machine, String reason) {
        if (!machine.currentState().isTerminal()) {
            machine.transitionTo(AgentState.FAILED, reason);
        }
    }

    private long elapsedMs(Instant since) {
        return Math.max(0L, Duration.between(since, clock.instant()).toMillis());
    }

    private AgentRunResult buildResult(
            String runId,
            String goal,
            AgentState finalState,
            AgentStopReason stopReason,
            String finalAnswer,
            int iterations,
            int toolCalls,
            int tokens,
            Instant startTime,
            List<AgentStepTrace> trace,
            String failureDetail
    ) {
        return new AgentRunResult(runId, goal, finalState, stopReason, finalAnswer,
                iterations, toolCalls, tokens, elapsedMs(startTime), trace, failureDetail);
    }
}
```

### 5.11 `AgentRunnerConfig.java` and `AgentRunController.java`

Notice how we keep a **deterministic fallback `LlmClient`** active by default (`matchIfMissing = true`) so this lesson runs immediately without Ollama, and you can switch to your Day 9 Ollama adapter with `agentic.llm.mode=ollama`. (Prototype vs prod separation!)

```java
package com.example.agentic.config;

import com.example.agentic.application.agent.ActionHasher;
import com.example.agentic.application.agent.AgentPolicy;
import com.example.agentic.application.agent.BoundedAgentRunner;
import com.example.agentic.application.agent.LlmAgentPolicy;
import com.example.agentic.application.agent.ToolInvoker;
import com.example.agentic.application.llm.LlmClient;
import com.example.agentic.application.llm.LlmResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class AgentRunnerConfig {

    @Bean
    public ActionHasher actionHasher(ObjectMapper objectMapper) {
        return new ActionHasher(objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean(LlmClient.class)
    public LlmClient fallbackDemoLlmClient() {
        return request -> {
            if (request.userPrompt().contains("check_inventory =>")) {
                return new LlmResponse(
                        "{\"type\":\"FINISH\",\"toolName\":null,\"arguments\":{},\"finalAnswer\":\"SKU OIL-1L has 45 units available. Ready to prepare draft.\",\"rationale\":\"Inventory verified\"}",
                        110, 40, "deterministic-demo"
                );
            }
            return new LlmResponse(
                    "{\"type\":\"CALL_TOOL\",\"toolName\":\"check_inventory\",\"arguments\":{\"sku\":\"OIL-1L\",\"qty\":10},\"finalAnswer\":null,\"rationale\":\"Need stock check first\"}",
                    90, 35, "deterministic-demo"
            );
        };
    }

    @Bean
    @ConditionalOnMissingBean(ToolInvoker.class)
    public ToolInvoker demoReadOnlyToolInvoker() {
        return (runId, iteration, toolName, arguments) -> {
            if ("check_inventory".equals(toolName)) {
                return new ToolInvoker.ToolInvocationOutcome(
                        true,
                        "{\"sku\":\"OIL-1L\",\"availableQty\":45}",
                        null
                );
            }
            return new ToolInvoker.ToolInvocationOutcome(false, null, "Unknown demo tool: " + toolName);
        };
    }

    @Bean
    public AgentPolicy agentPolicy(LlmClient llmClient, ObjectMapper objectMapper) {
        return new LlmAgentPolicy(llmClient, objectMapper);
    }

    @Bean
    public BoundedAgentRunner boundedAgentRunner(
            AgentPolicy agentPolicy,
            ToolInvoker toolInvoker,
            ActionHasher actionHasher,
            Clock clock
    ) {
        return new BoundedAgentRunner(agentPolicy, toolInvoker, actionHasher, clock);
    }
}
```

```java
package com.example.agentic.api;

import com.example.agentic.application.agent.BoundedAgentRunner;
import com.example.agentic.domain.agent.AgentBudget;
import com.example.agentic.domain.agent.AgentRunResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/api/agent")
public class AgentRunController {

    private final BoundedAgentRunner runner;
    private final AgentBudget defaultBudget;

    public AgentRunController(
            BoundedAgentRunner runner,
            @Value("${agentic.loop.max-iterations:6}") int maxIterations,
            @Value("${agentic.loop.max-wall-seconds:30}") long maxWallSeconds,
            @Value("${agentic.loop.max-tool-calls:5}") int maxToolCalls,
            @Value("${agentic.loop.max-estimated-tokens:4000}") int maxEstimatedTokens
    ) {
        this.runner = runner;
        this.defaultBudget = new AgentBudget(
                maxIterations,
                Duration.ofSeconds(maxWallSeconds),
                maxToolCalls,
                maxEstimatedTokens
        );
    }

    @PostMapping("/run")
    public AgentRunResult run(@Valid @RequestBody RunRequest request) {
        return runner.run(request.goal(), defaultBudget);
    }

    public record RunRequest(@NotBlank String goal) {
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
curl.exe -s -X POST http://localhost:8080/api/agent/run -H "Content-Type: application/json" -d "{\"goal\":\"Check stock for OIL-1L before drafting invoice\"}"
```

### PowerShell

```powershell
curl.exe -s -X POST http://localhost:8080/api/agent/run `
  -H "Content-Type: application/json" `
  -d '{"goal":"Check stock for OIL-1L before drafting invoice"}' | ConvertFrom-Json | ConvertTo-Json -Depth 6
```

---

## 7. Expected Output

```json
{
  "runId": "run-7f31c2e9",
  "goal": "Check stock for OIL-1L before drafting invoice",
  "finalState": "DONE",
  "stopReason": "COMPLETED",
  "finalAnswer": "SKU OIL-1L has 45 units available. Ready to prepare draft.",
  "totalIterations": 2,
  "totalToolCalls": 1,
  "totalEstimatedTokens": 275,
  "elapsedMs": 4,
  "trace": [
    {
      "iteration": 1,
      "state": "ACT",
      "actionName": "check_inventory",
      "argsHash": "3c8e7a19b2d0f...",
      "estimatedTokens": 125,
      "durationMs": 2,
      "outcome": "OK",
      "detail": "{\"sku\":\"OIL-1L\",\"availableQty\":45}",
      "timestamp": "2026-12-26T07:10:00Z"
    },
    {
      "iteration": 2,
      "state": "REVIEW",
      "actionName": "FINISH",
      "argsHash": "",
      "estimatedTokens": 150,
      "durationMs": 2,
      "outcome": "OK",
      "detail": "Inventory verified",
      "timestamp": "2026-12-26T07:10:00Z"
    }
  ],
  "failureDetail": null
}
```

---

## 8. Tests (`BoundedAgentRunnerTest.java`)

```java
package com.example.agentic.application.agent;

import com.example.agentic.domain.agent.AgentBudget;
import com.example.agentic.domain.agent.AgentDecision;
import com.example.agentic.domain.agent.AgentDecision.DecisionType;
import com.example.agentic.domain.agent.AgentRunResult;
import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.agent.AgentStopReason;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundedAgentRunnerTest {

    private final ActionHasher hasher = new ActionHasher(new ObjectMapper());

    @Test
    void detectsLoopEvenWhenArgumentKeysAreReordered() {
        AtomicInteger turn = new AtomicInteger();
        AtomicInteger toolCalls = new AtomicInteger();

        AgentPolicy repeatingPolicy = (goal, observations, iteration) -> {
            int current = turn.incrementAndGet();
            Map<String, Object> args = new LinkedHashMap<>();
            if (current == 1) {
                args.put("sku", "OIL-1L");
                args.put("qty", 10);
            } else {
                args.put("qty", 10);
                args.put("sku", "OIL-1L");
            }
            return new AgentPolicy.PolicyOutcome(
                    new AgentDecision(DecisionType.CALL_TOOL, "check_inventory", args, null, "check"),
                    50
            );
        };

        ToolInvoker invoker = (runId, iteration, toolName, args) -> {
            toolCalls.incrementAndGet();
            return new ToolInvoker.ToolInvocationOutcome(true, "{\"available\":45}", null);
        };

        BoundedAgentRunner runner = new BoundedAgentRunner(
                repeatingPolicy, invoker, hasher, Clock.fixed(Instant.parse("2026-12-26T07:00:00Z"), ZoneOffset.UTC));

        AgentRunResult result = runner.run("Check stock", AgentBudget.defaultBudget());

        assertFalse(result.succeeded());
        assertEquals(AgentState.FAILED, result.finalState());
        assertEquals(AgentStopReason.LOOP_DETECTED, result.stopReason());
        assertEquals(1, toolCalls.get());
        assertEquals(2, result.totalIterations());
    }

    @Test
    void stopsWhenDeadlineIsExceeded() {
        TestClock clock = new TestClock(Instant.parse("2026-12-26T07:00:00Z"));
        AgentPolicy slowPolicy = (goal, observations, iteration) -> {
            clock.advance(Duration.ofSeconds(11));
            return new AgentPolicy.PolicyOutcome(
                    new AgentDecision(DecisionType.CALL_TOOL, "check_inventory",
                            Map.of("sku", "SKU-" + iteration), null, "check"),
                    50
            );
        };
        ToolInvoker invoker = (runId, iteration, toolName, args) ->
                new ToolInvoker.ToolInvocationOutcome(true, "{\"ok\":true}", null);

        BoundedAgentRunner runner = new BoundedAgentRunner(slowPolicy, invoker, hasher, clock);
        AgentBudget tightBudget = new AgentBudget(6, Duration.ofSeconds(10), 5, 4000);

        AgentRunResult result = runner.run("Slow run", tightBudget);

        assertEquals(AgentStopReason.DEADLINE_EXCEEDED, result.stopReason());
        assertEquals(AgentState.FAILED, result.finalState());
        assertEquals(0, result.totalToolCalls());
    }

    @Test
    void stopsWhenMaxEstimatedTokensExceeded() {
        AgentPolicy expensivePolicy = (goal, observations, iteration) ->
                new AgentPolicy.PolicyOutcome(
                        new AgentDecision(DecisionType.CALL_TOOL, "check_inventory",
                                Map.of("sku", "OIL-1L"), null, "check"),
                        600
                );
        ToolInvoker invoker = (runId, iteration, toolName, args) ->
                new ToolInvoker.ToolInvocationOutcome(true, "{\"ok\":true}", null);

        BoundedAgentRunner runner = new BoundedAgentRunner(
                expensivePolicy, invoker, hasher, Clock.fixed(Instant.parse("2026-12-26T07:00:00Z"), ZoneOffset.UTC));

        AgentRunResult result = runner.run("Expensive", new AgentBudget(5, Duration.ofSeconds(30), 5, 500));

        assertEquals(AgentStopReason.MAX_TOKENS_EXCEEDED, result.stopReason());
        assertEquals(0, result.totalToolCalls());
        assertTrue(result.failureDetail().contains("600 > 500"));
    }

    @Test
    void stopsWhenMaxToolCallsExceeded() {
        AgentPolicy chattyPolicy = (goal, observations, iteration) ->
                new AgentPolicy.PolicyOutcome(
                        new AgentDecision(DecisionType.CALL_TOOL, "check_inventory",
                                Map.of("sku", "ITEM-" + iteration), null, "check next"),
                        40
                );
        ToolInvoker invoker = (runId, iteration, toolName, args) ->
                new ToolInvoker.ToolInvocationOutcome(true, "{\"ok\":true}", null);

        BoundedAgentRunner runner = new BoundedAgentRunner(
                chattyPolicy, invoker, hasher, Clock.fixed(Instant.parse("2026-12-26T07:00:00Z"), ZoneOffset.UTC));

        AgentRunResult result = runner.run("Many tools", new AgentBudget(10, Duration.ofSeconds(30), 2, 4000));

        assertEquals(AgentStopReason.MAX_TOOL_CALLS_EXCEEDED, result.stopReason());
        assertEquals(2, result.totalToolCalls());
    }

    @Test
    void completesHappyPath() {
        AtomicInteger turn = new AtomicInteger();
        AgentPolicy happyPolicy = (goal, observations, iteration) -> {
            if (turn.incrementAndGet() == 1) {
                return new AgentPolicy.PolicyOutcome(
                        new AgentDecision(DecisionType.CALL_TOOL, "check_inventory",
                                Map.of("sku", "OIL-1L"), null, "need stock"),
                        80
                );
            }
            return new AgentPolicy.PolicyOutcome(
                    new AgentDecision(DecisionType.FINISH, null, Map.of(),
                            "45 units in stock", "stock verified"),
                    90
            );
        };
        ToolInvoker invoker = (runId, iteration, toolName, args) ->
                new ToolInvoker.ToolInvocationOutcome(true, "{\"availableQty\":45}", null);

        BoundedAgentRunner runner = new BoundedAgentRunner(
                happyPolicy, invoker, hasher, Clock.fixed(Instant.parse("2026-12-26T07:00:00Z"), ZoneOffset.UTC));

        AgentRunResult result = runner.run("Check OIL-1L", AgentBudget.defaultBudget());

        assertTrue(result.succeeded());
        assertEquals(AgentState.DONE, result.finalState());
        assertEquals(AgentStopReason.COMPLETED, result.stopReason());
        assertEquals(2, result.totalIterations());
        assertEquals(1, result.totalToolCalls());
        assertEquals(170, result.totalEstimatedTokens());
    }

    private static final class TestClock extends Clock {
        private Instant current;

        private TestClock(Instant start) {
            this.current = start;
        }

        void advance(Duration duration) {
            this.current = this.current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
```

---

## 9. Common Errors & Debugging

1. **Loop detection misses duplicate calls because JSON keys arrived in a different order:**
   - **Cause:** Hashing `arguments.toString()` or raw LLM output string.
   - **Fix:** Use `ActionHasher` with recursive `TreeMap` canonicalization + `ORDER_MAP_ENTRIES_BY_KEYS`.
2. **Bean conflict (`NoUniqueBeanDefinitionException`) when adding your real `OllamaLlmClient`:**
   - **Cause:** Custom `LlmClient` and `fallbackDemoLlmClient` collide if both are active.
   - **Fix:** `@ConditionalOnMissingBean(LlmClient.class)` automatically backs off once your real `LlmClient` bean is registered.
3. **Slow local Ollama runs hitting `DEADLINE_EXCEEDED` on turn 1:**
   - **Cause:** CPU inference on `qwen3:4b` takes longer than the 30s default budget when cold-loaded.
   - **Fix:** Warm the model once (`ollama run qwen3:4b`) and tune `agentic.loop.max-wall-seconds` per environment profile (`dev` vs `prod`).
4. **LLM wraps JSON in ```` ```json ... ``` ```` causing `MODEL_ERROR`:**
   - **Cause:** Smaller models occasionally emit Markdown fences even when told not to.
   - **Fix:** Keep strict parsing, log the raw response length/prefix safely, and on Day 24 we add controlled JSON extraction + fallback handling.

---

## 10. Production Considerations & Engineering Rules

| Concern | Day 23 Prototype | Production Standard |
| :--- | :--- | :--- |
| **Token counting** | Estimated tokens from adapter | Provider-reported usage metrics billed per tenant |
| **Tool invocation** | `demoReadOnlyToolInvoker` stub | `AuthorizedToolRegistry` with RBAC + tenant checks (Day 25) |
| **Timeout enforcement** | Deadline checked between turns | Per-HTTP-call read timeout (`RestClient`) + loop deadline |
| **Trace storage** | Returned in response only | Persisted step table (Day 26) + Micrometer/OTel spans (Day 31) |

**Engineering Rules applied today:**
- **Rule 2:** Strict JSON deserialization (`@JsonIgnoreProperties(ignoreUnknown = false)`) treats model output as untrusted.
- **Rule 6:** Every run enforces `maxIterations`, `deadline`, `maxToolCalls`, `maxEstimatedTokens`, and loop detection.
- **Rule 9:** Fallback demo `LlmClient` demonstrates graceful non-LLM operation during development.
- **Rule 11:** Clearly separate `demoReadOnlyToolInvoker` from real authorized backend tools.

---

## 11. Real-World Example: Preventing Runaway Stock Polling

In a wholesale billing system, suppose an ERP SKU lookup returns `"status":"BACKORDER"`. A naive agent might keep calling `check_inventory({"sku":"OIL-1L"})` over and over hoping the stock changes. With `BoundedAgentRunner`:
- Turn 1 executes `check_inventory` and observes `BACKORDER`.
- Turn 2 proposes the exact same `check_inventory` call with reordered JSON keys.
- `ActionHasher` catches the duplicate fingerprint immediately, halts with `LOOP_DETECTED`, protects ERP rate limits, and returns a clean trace showing exactly why it stopped.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Memorize all 5 loop brakes (`maxIterations`, `deadline`, `maxToolCalls`, `maxEstimatedTokens`, loop hash).
2. **10 min — Architecture:** Trace what happens if token count exceeds budget *right after* the LLM responds.
3. **40 min — Coding:** Build `BoundedAgentRunner`, `ActionHasher`, and `AgentRunController`.
4. **10 min — Testing:** Run `BoundedAgentRunnerTest` (all 5 scenarios must pass in <1 second!).
5. **10 min — Notes:** Document your chosen default budgets for local CPU vs cloud GPU.

### Assignment
Extend `ActionHasher` so string arguments differing only by leading/trailing whitespace (like `" OIL-1L "` vs `"OIL-1L"`) also trigger `LOOP_DETECTED`, and add a JUnit test proving it.

### Definition of Done
- [ ] `BoundedAgentRunner` enforces all 4 budget limits plus canonical SHA-256 loop detection.
- [ ] Every failure returns a structured `AgentRunResult` with `AgentStopReason` and `trace`.
- [ ] Deadline test uses an injectable `Clock` (zero `Thread.sleep` flakiness).
- [ ] `POST /api/agent/run` works via `curl.exe` on Windows.
- [ ] Code committed with lesson learned and open question recorded.

---

## 13. Interview Questions

1. **Why is `maxIterations` alone not enough to bound an agent loop?**
   *Answer:* Even 5 iterations can burn huge token costs, call slow APIs for minutes, or trigger 200k tokens if context balloons. You need wall-clock deadline, tool-call cap, token budget, and loop detection together.
2. **How do you detect repeated tool calls reliably when LLMs reorder JSON keys?**
   *Answer:* Canonicalize nested maps by sorting keys alphabetically (`TreeMap` + Jackson `ORDER_MAP_ENTRIES_BY_KEYS`), combine with normalized tool name, and store SHA-256 hashes in a `Set<String>`.
3. **Why check `deadline` AND `maxEstimatedTokens` both before and after the LLM call?**
   *Answer:* Checking before prevents wasting another model call; checking after prevents executing a side-effecting tool when the model call itself pushed the run over budget.
4. **How do you unit test timeout behavior in Java without slow, flaky `Thread.sleep` calls?**
   *Answer:* Inject `java.time.Clock` into the runner and pass a fake mutable clock in tests that advances time deterministically in microseconds.
5. **What HTTP/Java difference exists between a `deadline` check inside the loop and a socket read timeout?**
   *Answer:* A loop deadline only stops *between* calls; a hanging HTTP request still blocks unless the HTTP client (`RestClient`/Resilience4j) also enforces connect and read timeouts.
