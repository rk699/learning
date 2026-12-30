# Day 22 — Agent Concepts: Goal, Observation, State, and Autonomy

| Field | Value |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 22 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | `AgentState` enum, deterministic `AgentStateMachine`, transition audit log, REST endpoint, and JUnit 5 tests |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 21 — RAG Mini-Project](../part-02-calling-llms-from-java/day-21-rag-mini-project.md) |
| **Next** | [Day 23 — Agent Execution Loop](./day-23-agent-execution-loop.md) |

---

## 1. Concept (Simple English + Hinglish)

In Part II, you built LLM calls, structured output, tool calling, memory, and RAG. Each call followed a fixed straight line: take input, call the model once (or twice with RAG), and return text.

An **AI Agent** is different. It is a software system that pursues a **goal** across multiple controlled steps:
1. **Goal:** What outcome the user asked for (for example, "Prepare a draft invoice for retailer R-104 if stock is available").
2. **Observation:** Verified facts collected from tools, databases, or user messages (not guesses).
3. **Planning:** Deciding the next step or breaking the goal into smaller subtasks.
4. **Action:** Executing a validated, authorized backend tool or generating a structured decision.
5. **Feedback:** Inspecting the real result of the action (success, shortage, timeout, permission denied) and updating state.

**Hinglish intuition:**
Socho aapke paas ek junior billing clerk hai.
- **Chain** = fixed checklist: "PDF padho -> summary likho -> email bhejo." Koi branching nahi, koi feedback loop nahi.
- **Workflow** = hard-coded `if/else` state flow in Java/BPMN: "Stock hai toh invoice banao, warna backorder email bhejo." Deterministic aur predictable.
- **Agent** = clerk ko **goal** diya ("Retailer R-104 ka draft invoice ready karo"), saath mein kuch **approved tools** aur **strict boundaries** di ("₹50,000 se upar bina manager approval ke finalize mat karna"). Clerk khud decide karta hai ki pehle stock check kare ya ledger balance — **lekin har step aapke Java state machine aur authorization layer se hokar guzarta hai.**

### Agent vs Chain vs Workflow

| Pattern | Control Flow | Who Picks Next Step? | Predictability | Best Use Case |
| :--- | :--- | :--- | :--- | :--- |
| **Chain** | Linear (`A -> B -> C`) | Developer (hard-coded) | Very High | Summarization, translation, simple RAG Q&A |
| **Workflow** | Branching DAG (`if/else`, retries) | Developer (explicit rules) | High | Known business processes, tax calculation, payment settlement |
| **Agent** | Bounded loop with feedback | Model proposes, backend validates | Medium (must be bounded!) | Ambiguous triage, dynamic investigation, draft preparation |

### Autonomy Levels

| Level | Name | What the Agent Can Do | Real-World Billing Example |
| :--- | :--- | :--- | :--- |
| **L0** | Assistive | Only answers questions; zero tool calls | "Explain HSN code 8471 GST rate" |
| **L1** | Read-Only Agent | Calls read-only tools autonomously | Checks stock levels and overdue balance |
| **L2** | Draft / Suggest | Creates drafts; human commits | Prepares `PENDING_APPROVAL` wholesale invoice |
| **L3** | Guarded Action | Commits low-risk reversible actions under policy | Sends reminder SMS under daily rate cap |
| **L4** | Full Autonomy | Commits irreversible actions without human | Almost never appropriate for finance/payments |

### Approval Boundaries

An **approval boundary** is the exact line separating what an agent can run on its own (`READ`, `DRAFT`, `CALCULATE`) from what requires human approval (`FINALIZE_INVOICE`, `ISSUE_REFUND`, `DELETE_RECORD`). Start every enterprise agent at **L1 or L2**.

### When to Use an Agent — and When NOT to

- **Use an agent** when the input is messy, the sequence of read/check steps varies per case, and the cost of a bounded retry is low.
- **Do NOT use an agent** when a plain SQL query, Spring service method, or fixed `if/else` workflow solves the problem faster, cheaper, and deterministically. An LLM should never replace a billing engine's arithmetic!

---

## 2. Internals (Under the Hood)

If you let an LLM directly set `state = "DONE"` without backend validation, the model can skip planning, skip tool verification, skip review, and hallucinate success.

That is why we implement **explicit finite state machine (FSM) governance** in Java:

- **`AgentState` enum:** Fixed, finite set of legal lifecycle states: `START`, `PLAN`, `ACT`, `REVIEW`, `DONE`, `FAILED`.
- **Immutable transition table (`Map<AgentState, Set<AgentState>>`):** Built with `EnumMap` + `EnumSet` (fast, zero allocation, type-safe). Any state pair not in the map throws `InvalidAgentTransitionException`.
- **Terminal states (`DONE`, `FAILED`):** Once entered, outgoing transition sets are empty. A completed or failed run cannot quietly reopen itself; recovery starts a new run or uses an explicit checkpoint resume flow (Day 26).
- **Illegal jump protection:** `START -> DONE`, `START -> ACT`, `PLAN -> DONE`, `ACT -> DONE`, `DONE -> ACT`, and `FAILED -> PLAN` are all rejected deterministically at runtime.
- **Transition audit trail (`AgentTransitionRecord`):** Every accepted transition records `from`, `to`, `reason`, and `timestamp` (`Instant` from an injectable `Clock`). Even rejected transitions are logged clearly for debugging.

Notice the design rule: **the LLM can suggest what it wants to do next, but Java owns the state machine.**

---

## 3. Architecture & Request Flow

```mermaid
stateDiagram-v2
    direction LR
    [*] --> START
    START --> PLAN : Goal accepted
    START --> FAILED : Invalid goal or abort
    PLAN --> ACT : Plan validated
    PLAN --> REVIEW : No tool needed
    PLAN --> FAILED : Planning failed
    ACT --> REVIEW : Observation received
    ACT --> PLAN : Needs replanning
    ACT --> FAILED : Tool or budget failure
    REVIEW --> DONE : Goal verified
    REVIEW --> PLAN : Needs correction
    REVIEW --> FAILED : Verification failed
    DONE --> [*]
    FAILED --> [*]
```

```mermaid
flowchart TD
    Client["REST Client (curl / UI)"] --> Controller["AgentStateController"]
    Controller --> Service["AgentLifecycleService"]
    Service --> Machine["AgentStateMachine (EnumMap rules)"]
    Machine --> Record["AgentTransitionRecord (audit history)"]
    Machine --> Error["InvalidAgentTransitionException (HTTP 409)"]
```

### Package Tree Diff (Starting Part III)

```text
src/main/java/com/example/agentic
├── AgenticApplication.java
├── api/
│   ├── AgentStateController.java            [NEW - Day 22]
│   └── GlobalAgentExceptionHandler.java     [NEW - Day 22]
├── application/
│   └── agent/
│       ├── AgentLifecycleService.java       [NEW - Day 22]
│       └── AgentStateMachine.java           [NEW - Day 22]
├── config/
│   └── ClockConfig.java                     [NEW - Day 22]
└── domain/
    └── agent/
        ├── AgentState.java                  [NEW - Day 22]
        ├── AgentTransitionRecord.java       [NEW - Day 22]
        └── InvalidAgentTransitionException.java [NEW - Day 22]

src/test/java/com/example/agentic
└── application/
    └── agent/
        └── AgentStateMachineTest.java       [NEW - Day 22]
```

> Note: Existing Part II packages (`infrastructure/ollama`, `application/rag`, etc.) stay intact. Part III adds the `agent` subpackages cleanly without pulling in Spring AI.

---

## 4. Dependencies & Configuration

No new external dependencies are needed today! Day 22 runs purely on Spring Boot `3.5.16` web, validation, actuator, and test starters from the base `pom.xml`.

### `pom.xml` (Verify Base Versions)

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.16</version>
    <relativePath/>
</parent>

<properties>
    <java.version>17</java.version>
</properties>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-actuator</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-test</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

### `src/main/resources/application.yml` (Delta)

```yaml
server:
  port: 8080

spring:
  application:
    name: agentic-core

agentic:
  autonomy-level: L2_DRAFT_ONLY
  approval-required-amount: 50000
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 `AgentState.java`

```java
package com.example.agentic.domain.agent;

public enum AgentState {
    START(false),
    PLAN(false),
    ACT(false),
    REVIEW(false),
    DONE(true),
    FAILED(true);

    private final boolean terminal;

    AgentState(boolean terminal) {
        this.terminal = terminal;
    }

    public boolean isTerminal() {
        return terminal;
    }
}
```

### 5.2 `AgentTransitionRecord.java`

```java
package com.example.agentic.domain.agent;

import java.time.Instant;
import java.util.Objects;

public record AgentTransitionRecord(
        int sequence,
        AgentState from,
        AgentState to,
        String reason,
        Instant timestamp
) {
    public AgentTransitionRecord {
        Objects.requireNonNull(from, "from state must not be null");
        Objects.requireNonNull(to, "to state must not be null");
        Objects.requireNonNull(reason, "reason must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("Transition reason must not be blank");
        }
    }
}
```

### 5.3 `InvalidAgentTransitionException.java`

```java
package com.example.agentic.domain.agent;

import java.util.Set;

public class InvalidAgentTransitionException extends RuntimeException {

    private final AgentState fromState;
    private final AgentState attemptedState;
    private final Set<AgentState> allowedStates;

    public InvalidAgentTransitionException(
            AgentState fromState,
            AgentState attemptedState,
            Set<AgentState> allowedStates
    ) {
        super("Illegal agent transition from " + fromState + " to " + attemptedState
                + ". Allowed targets: " + allowedStates);
        this.fromState = fromState;
        this.attemptedState = attemptedState;
        this.allowedStates = Set.copyOf(allowedStates);
    }

    public AgentState getFromState() {
        return fromState;
    }

    public AgentState getAttemptedState() {
        return attemptedState;
    }

    public Set<AgentState> getAllowedStates() {
        return allowedStates;
    }
}
```

### 5.4 `AgentStateMachine.java`

```java
package com.example.agentic.application.agent;

import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.agent.AgentTransitionRecord;
import com.example.agentic.domain.agent.InvalidAgentTransitionException;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class AgentStateMachine {

    private static final Map<AgentState, Set<AgentState>> ALLOWED_TRANSITIONS = buildTransitionTable();

    private final Clock clock;
    private final List<AgentTransitionRecord> history = new ArrayList<>();
    private AgentState currentState;

    public AgentStateMachine(Clock clock) {
        this(AgentState.START, clock);
    }

    public AgentStateMachine(AgentState initialState, Clock clock) {
        this.currentState = Objects.requireNonNull(initialState, "initialState must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    private static Map<AgentState, Set<AgentState>> buildTransitionTable() {
        EnumMap<AgentState, Set<AgentState>> table = new EnumMap<>(AgentState.class);
        table.put(AgentState.START, EnumSet.of(AgentState.PLAN, AgentState.FAILED));
        table.put(AgentState.PLAN, EnumSet.of(AgentState.ACT, AgentState.REVIEW, AgentState.FAILED));
        table.put(AgentState.ACT, EnumSet.of(AgentState.REVIEW, AgentState.PLAN, AgentState.FAILED));
        table.put(AgentState.REVIEW, EnumSet.of(AgentState.DONE, AgentState.PLAN, AgentState.FAILED));
        table.put(AgentState.DONE, EnumSet.noneOf(AgentState.class));
        table.put(AgentState.FAILED, EnumSet.noneOf(AgentState.class));
        return Collections.unmodifiableMap(table);
    }

    public static Set<AgentState> allowedTargetsFrom(AgentState state) {
        Objects.requireNonNull(state, "state must not be null");
        return Collections.unmodifiableSet(ALLOWED_TRANSITIONS.getOrDefault(state, EnumSet.noneOf(AgentState.class)));
    }

    public static boolean isTransitionAllowed(AgentState from, AgentState to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        return ALLOWED_TRANSITIONS.getOrDefault(from, EnumSet.noneOf(AgentState.class)).contains(to);
    }

    public synchronized AgentState currentState() {
        return currentState;
    }

    public synchronized List<AgentTransitionRecord> history() {
        return List.copyOf(history);
    }

    public synchronized Set<AgentState> allowedNextStates() {
        return allowedTargetsFrom(currentState);
    }

    public synchronized AgentTransitionRecord transitionTo(AgentState target, String reason) {
        Objects.requireNonNull(target, "target state must not be null");
        String normalizedReason = (reason == null || reason.isBlank()) ? "state transition" : reason.trim();

        Set<AgentState> allowed = ALLOWED_TRANSITIONS.getOrDefault(currentState, EnumSet.noneOf(AgentState.class));
        if (!allowed.contains(target)) {
            throw new InvalidAgentTransitionException(currentState, target, allowed);
        }

        AgentTransitionRecord record = new AgentTransitionRecord(
                history.size() + 1,
                currentState,
                target,
                normalizedReason,
                clock.instant()
        );
        this.currentState = target;
        this.history.add(record);
        return record;
    }
}
```

### 5.5 `ClockConfig.java`

```java
package com.example.agentic.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
```

### 5.6 `AgentLifecycleService.java`

```java
package com.example.agentic.application.agent;

import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.agent.AgentTransitionRecord;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AgentLifecycleService {

    private final Clock clock;
    private final Map<String, ManagedSession> sessions = new ConcurrentHashMap<>();

    public AgentLifecycleService(Clock clock) {
        this.clock = clock;
    }

    public SessionView createSession(String goal) {
        if (goal == null || goal.isBlank()) {
            throw new IllegalArgumentException("goal must not be blank");
        }
        String runId = "run-" + UUID.randomUUID().toString().substring(0, 8);
        AgentStateMachine machine = new AgentStateMachine(clock);
        sessions.put(runId, new ManagedSession(runId, goal.trim(), machine));
        return toView(runId);
    }

    public SessionView advance(String runId, AgentState targetState, String reason) {
        ManagedSession session = getRequiredSession(runId);
        session.machine().transitionTo(targetState, reason);
        return toView(runId);
    }

    public SessionView getSession(String runId) {
        return toView(runId);
    }

    private ManagedSession getRequiredSession(String runId) {
        ManagedSession session = sessions.get(runId);
        if (session == null) {
            throw new NoSuchElementException("Unknown agent runId: " + runId);
        }
        return session;
    }

    private SessionView toView(String runId) {
        ManagedSession session = getRequiredSession(runId);
        AgentStateMachine machine = session.machine();
        return new SessionView(
                session.runId(),
                session.goal(),
                machine.currentState(),
                machine.allowedNextStates(),
                machine.history()
        );
    }

    private record ManagedSession(String runId, String goal, AgentStateMachine machine) {
    }

    public record SessionView(
            String runId,
            String goal,
            AgentState currentState,
            Set<AgentState> allowedNextStates,
            List<AgentTransitionRecord> history
    ) {
    }
}
```

### 5.7 `AgentStateController.java`

```java
package com.example.agentic.api;

import com.example.agentic.application.agent.AgentLifecycleService;
import com.example.agentic.application.agent.AgentLifecycleService.SessionView;
import com.example.agentic.domain.agent.AgentState;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent/lifecycle")
public class AgentStateController {

    private final AgentLifecycleService lifecycleService;

    public AgentStateController(AgentLifecycleService lifecycleService) {
        this.lifecycleService = lifecycleService;
    }

    @PostMapping
    public ResponseEntity<SessionView> create(@Valid @RequestBody CreateSessionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(lifecycleService.createSession(request.goal()));
    }

    @GetMapping("/{runId}")
    public SessionView get(@PathVariable String runId) {
        return lifecycleService.getSession(runId);
    }

    @PostMapping("/{runId}/transition")
    public SessionView transition(
            @PathVariable String runId,
            @Valid @RequestBody TransitionRequest request
    ) {
        return lifecycleService.advance(runId, request.targetState(), request.reason());
    }

    public record CreateSessionRequest(@NotBlank String goal) {
    }

    public record TransitionRequest(@NotNull AgentState targetState, @NotBlank String reason) {
    }
}
```

### 5.8 `GlobalAgentExceptionHandler.java`

```java
package com.example.agentic.api;

import com.example.agentic.domain.agent.InvalidAgentTransitionException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.NoSuchElementException;

@RestControllerAdvice
public class GlobalAgentExceptionHandler {

    @ExceptionHandler(InvalidAgentTransitionException.class)
    public ProblemDetail handleInvalidTransition(InvalidAgentTransitionException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Illegal Agent State Transition");
        detail.setProperty("fromState", ex.getFromState().name());
        detail.setProperty("attemptedState", ex.getAttemptedState().name());
        detail.setProperty("allowedStates", ex.getAllowedStates());
        return detail;
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ProblemDetail handleNotFound(NoSuchElementException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        detail.setTitle("Resource Not Found");
        return detail;
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class})
    public ProblemDetail handleBadRequest(Exception ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setTitle("Invalid Request");
        return detail;
    }
}
```

---

## 6. Windows Commands

### Start the Application (Command Prompt & PowerShell)

```bat
mvn test
mvn spring-boot:run
```

### Test with `curl.exe` (Command Prompt)

```bat
curl.exe -i -X POST http://localhost:8080/api/agent/lifecycle -H "Content-Type: application/json" -d "{\"goal\":\"Prepare draft invoice for R-104\"}"

curl.exe -i -X POST http://localhost:8080/api/agent/lifecycle/run-1234abcd/transition -H "Content-Type: application/json" -d "{\"targetState\":\"DONE\",\"reason\":\"skip checks\"}"

curl.exe -i -X POST http://localhost:8080/api/agent/lifecycle/run-1234abcd/transition -H "Content-Type: application/json" -d "{\"targetState\":\"PLAN\",\"reason\":\"Goal validated by backend\"}"
```

### Test with `curl.exe` (PowerShell)

```powershell
$created = curl.exe -s -X POST http://localhost:8080/api/agent/lifecycle `
  -H "Content-Type: application/json" `
  -d '{"goal":"Prepare draft invoice for R-104"}' | ConvertFrom-Json
$created

$runId = $created.runId
curl.exe -i -X POST "http://localhost:8080/api/agent/lifecycle/$runId/transition" `
  -H "Content-Type: application/json" `
  -d '{"targetState":"DONE","reason":"Try illegal jump"}'

curl.exe -s -X POST "http://localhost:8080/api/agent/lifecycle/$runId/transition" `
  -H "Content-Type: application/json" `
  -d '{"targetState":"PLAN","reason":"Goal accepted"}'

curl.exe -s -X POST "http://localhost:8080/api/agent/lifecycle/$runId/transition" `
  -H "Content-Type: application/json" `
  -d '{"targetState":"ACT","reason":"Execute stock check"}'

curl.exe -s -X POST "http://localhost:8080/api/agent/lifecycle/$runId/transition" `
  -H "Content-Type: application/json" `
  -d '{"targetState":"REVIEW","reason":"Stock observation received"}'

curl.exe -s -X POST "http://localhost:8080/api/agent/lifecycle/$runId/transition" `
  -H "Content-Type: application/json" `
  -d '{"targetState":"DONE","reason":"Draft ready for approval"}'
```

---

## 7. Expected Output

**Create session (`HTTP 201 Created`):**

```json
{
  "runId": "run-a1b2c3d4",
  "goal": "Prepare draft invoice for R-104",
  "currentState": "START",
  "allowedNextStates": ["PLAN", "FAILED"],
  "history": []
}
```

**Illegal jump `START -> DONE` (`HTTP 409 Conflict`):**

```json
{
  "type": "about:blank",
  "title": "Illegal Agent State Transition",
  "status": 409,
  "detail": "Illegal agent transition from START to DONE. Allowed targets: [PLAN, FAILED]",
  "instance": "/api/agent/lifecycle/run-a1b2c3d4/transition",
  "fromState": "START",
  "attemptedState": "DONE",
  "allowedStates": ["PLAN", "FAILED"]
}
```

**Completed valid lifecycle (`HTTP 200 OK`):**

```json
{
  "runId": "run-a1b2c3d4",
  "goal": "Prepare draft invoice for R-104",
  "currentState": "DONE",
  "allowedNextStates": [],
  "history": [
    {
      "sequence": 1,
      "from": "START",
      "to": "PLAN",
      "reason": "Goal accepted",
      "timestamp": "2026-12-26T07:00:00Z"
    },
    {
      "sequence": 2,
      "from": "PLAN",
      "to": "ACT",
      "reason": "Execute stock check",
      "timestamp": "2026-12-26T07:00:01Z"
    },
    {
      "sequence": 3,
      "from": "ACT",
      "to": "REVIEW",
      "reason": "Stock observation received",
      "timestamp": "2026-12-26T07:00:02Z"
    },
    {
      "sequence": 4,
      "from": "REVIEW",
      "to": "DONE",
      "reason": "Draft ready for approval",
      "timestamp": "2026-12-26T07:00:03Z"
    }
  ]
}
```

---

## 8. Tests (`AgentStateMachineTest.java`)

```java
package com.example.agentic.application.agent;

import com.example.agentic.domain.agent.AgentState;
import com.example.agentic.domain.agent.AgentTransitionRecord;
import com.example.agentic.domain.agent.InvalidAgentTransitionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentStateMachineTest {

    private static final Instant FIXED_TIME = Instant.parse("2026-12-26T07:00:00Z");
    private final Clock fixedClock = Clock.fixed(FIXED_TIME, ZoneOffset.UTC);

    @Test
    void allowsHappyPathWithReplanLoop() {
        AgentStateMachine machine = new AgentStateMachine(fixedClock);

        machine.transitionTo(AgentState.PLAN, "Goal parsed");
        machine.transitionTo(AgentState.ACT, "Check stock");
        machine.transitionTo(AgentState.PLAN, "Partial stock, replan quantity");
        machine.transitionTo(AgentState.ACT, "Create draft invoice");
        machine.transitionTo(AgentState.REVIEW, "Verify totals");
        machine.transitionTo(AgentState.DONE, "Draft verified");

        assertEquals(AgentState.DONE, machine.currentState());
        assertTrue(machine.currentState().isTerminal());
        assertTrue(machine.allowedNextStates().isEmpty());

        List<AgentTransitionRecord> history = machine.history();
        assertEquals(6, history.size());
        assertEquals(FIXED_TIME, history.get(0).timestamp());
        assertEquals(AgentState.START, history.get(0).from());
        assertEquals(AgentState.DONE, history.get(5).to());
    }

    @ParameterizedTest
    @CsvSource({
            "START, DONE",
            "START, ACT",
            "START, REVIEW",
            "PLAN, DONE",
            "ACT, DONE",
            "DONE, PLAN",
            "DONE, ACT",
            "FAILED, PLAN",
            "FAILED, START"
    })
    void rejectsIllegalTransitions(AgentState from, AgentState to) {
        AgentStateMachine machine = new AgentStateMachine(from, fixedClock);

        InvalidAgentTransitionException ex = assertThrows(
                InvalidAgentTransitionException.class,
                () -> machine.transitionTo(to, "Attempted illegal jump")
        );

        assertEquals(from, ex.getFromState());
        assertEquals(to, ex.getAttemptedState());
        assertEquals(from, machine.currentState());
        assertTrue(machine.history().isEmpty());
    }

    @Test
    void rejectsSelfTransitions() {
        for (AgentState state : AgentState.values()) {
            assertFalse(AgentStateMachine.isTransitionAllowed(state, state),
                    "Self-transition should not be allowed for " + state);
        }
    }

    @Test
    void allowsDirectFailureFromNonTerminalStates() {
        for (AgentState state : List.of(AgentState.START, AgentState.PLAN, AgentState.ACT, AgentState.REVIEW)) {
            AgentStateMachine machine = new AgentStateMachine(state, fixedClock);
            machine.transitionTo(AgentState.FAILED, "Budget exceeded");
            assertEquals(AgentState.FAILED, machine.currentState());
        }
    }

    @Test
    void historyCopyIsImmutable() {
        AgentStateMachine machine = new AgentStateMachine(fixedClock);
        machine.transitionTo(AgentState.PLAN, "Start planning");
        List<AgentTransitionRecord> snapshot = machine.history();

        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }
}
```

---

## 9. Common Errors & Debugging

1. **`409 Conflict` when moving `PLAN -> DONE`:**
   - **Cause:** Calling code tried to finish right after planning without passing through `REVIEW`.
   - **Fix:** Even when no tool call is needed (for example, a direct informational answer), transition `PLAN -> REVIEW -> DONE` so verification always executes.
2. **`400 Bad Request` with `Cannot deserialize value of type AgentState`:**
   - **Cause:** Lowercase `"plan"` or typo `"FINISHED"` sent in JSON.
   - **Fix:** Send exact uppercase enum names: `START`, `PLAN`, `ACT`, `REVIEW`, `DONE`, `FAILED`.
3. **Flaky timestamp assertions in unit tests:**
   - **Cause:** Calling `Instant.now()` directly inside `AgentStateMachine`.
   - **Fix:** Inject `java.time.Clock` (`Clock.systemUTC()` in prod, `Clock.fixed(...)` in unit tests).
4. **Lost state on application restart:**
   - **Cause:** `AgentLifecycleService` keeps sessions in an in-memory `ConcurrentHashMap`.
   - **Fix:** Acceptable only for today's prototype! On Day 26 we persist state and step checkpoints in H2/JPA.

---

## 10. Production Considerations & Engineering Rules

| Concern | Day 22 Prototype | Production Standard |
| :--- | :--- | :--- |
| **State storage** | In-memory `ConcurrentHashMap` | Relational DB (PostgreSQL) with optimistic locking (`@Version`) |
| **Transition audit** | `List<AgentTransitionRecord>` in RAM | Append-only audit table + OpenTelemetry trace spans |
| **Autonomy policy** | Property flag `L2_DRAFT_ONLY` | Per-tenant, per-tool policy engine enforced in backend |
| **Concurrency** | `synchronized` per instance | Distributed lock / row-version check across pods |

**Engineering Rules applied today:**
- **Rule 1:** The LLM is not the source of truth for workflow completion or business state.
- **Rule 3:** Enforce state transitions and boundaries in backend Java code, never only in prompts.
- **Rule 5:** Define explicit approval boundaries (L2 Draft vs L3/L4 Commit) before writing tool code.
- **Rule 11:** Clearly mark `AgentLifecycleService`'s `ConcurrentHashMap` as prototype-only until Day 26 adds JPA persistence.

---

## 11. Real-World Example: Wholesale Billing Clerk Agent

A distributor sends: *"Check if Retailer R-104 can order 40 cartons of Cooking Oil and prepare a draft invoice."*
- `START -> PLAN`: Validate goal and plan steps (`lookup_customer`, `check_inventory`, `calculate_invoice_draft`).
- `PLAN -> ACT`: Execute read-only inventory & credit-limit checks.
- `ACT -> PLAN`: Only 30 cartons are in stock! Agent replans to draft for 30 cartons and flag 10 as backorder.
- `PLAN -> ACT`: Call deterministic Java billing calculator (`BigDecimal`) to create a `PENDING_APPROVAL` draft.
- `ACT -> REVIEW`: Check GST, discount rules, and whether total exceeds `₹50,000`.
- `REVIEW -> DONE`: Draft saved and routed to the human approver queue (L2 autonomy — never auto-finalized!).

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Re-read Agent vs Chain vs Workflow and draw the L0–L4 autonomy ladder.
2. **10 min — Architecture:** Sketch `stateDiagram-v2` on paper without looking.
3. **40 min — Coding:** Implement all 8 Java files under `com.example.agentic`.
4. **10 min — Testing:** Run `mvn test` and test `START -> DONE` via `curl.exe`.
5. **10 min — Notes:** Write one workflow in your project that should **NOT** be an agent.

### Assignment
Add a `requiresApproval(AgentState target)` helper or a new state `WAITING_APPROVAL` on a feature branch. Update `ALLOWED_TRANSITIONS` so `REVIEW -> WAITING_APPROVAL -> DONE` works while `START -> WAITING_APPROVAL` fails. Write a parameterized JUnit test covering the new transitions.

### Definition of Done
- [ ] `AgentState`, `AgentStateMachine`, and `AgentStateController` compile on Java 17 + Spring Boot `3.5.16`.
- [ ] Illegal jumps (`START -> DONE`, `DONE -> ACT`, `FAILED -> PLAN`) return `409 Conflict`.
- [ ] Valid happy path and replan path (`ACT -> PLAN -> ACT`) pass in `AgentStateMachineTest`.
- [ ] In-memory prototype limitation is clearly documented in your README/notes.
- [ ] Changes committed to Git with one lesson learned and one open question.

---

## 13. Interview Questions

1. **What is the core difference between a workflow and an AI agent?**
   *Answer:* A workflow follows a developer-defined branching DAG with deterministic control flow. An agent operates in a bounded observe-plan-act-feedback loop where the model proposes the next step while backend code enforces state transitions, budgets, and authorization.
2. **Why enforce agent states with a Java `EnumMap` state machine instead of trusting the LLM's JSON `status` field?**
   *Answer:* Models can skip verification steps, hallucinate `"DONE"`, or try to reopen terminal runs. An explicit backend FSM guarantees only valid transitions occur and provides an auditable trail of every move.
3. **When should you intentionally choose NOT to build an agent?**
   *Answer:* When business logic is deterministic, input structure is fixed, latency/cost budgets are tight, or a direct SQL query / Spring service method already achieves 100% accuracy (for example, computing GST or debiting a ledger).
4. **What are autonomy levels L1 vs L2 in an enterprise backend?**
   *Answer:* L1 agents only call read-only tools to gather context. L2 agents can create reversible drafts (`PENDING_APPROVAL`) that a human must explicitly review and commit; L2 is the safest default for finance and billing workflows.
5. **Why inject `java.time.Clock` into `AgentStateMachine` instead of calling `Instant.now()`?**
   *Answer:* Injecting `Clock` makes timestamps deterministic in unit tests (using `Clock.fixed(...)`), removes timing flakiness, and keeps production running on `Clock.systemUTC()`.
