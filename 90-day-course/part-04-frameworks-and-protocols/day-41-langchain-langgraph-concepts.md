# Day 41 — LangChain and LangGraph Concepts

| Field | Value |
| :--- | :--- |
| **Part** | Part IV — Frameworks and Protocols |
| **Day** | Day 41 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Maven (+ conceptual Python LangGraph snippet) |
| **Deliverable** | Pure-Java typed workflow graph engine (`GraphState`, `GraphNode`, `WorkflowGraphExecutor`) with conditional routing & checkpointing |
| **Navigation** | [← Prev: Day 40](./day-40-spring-ai-rag.md) · [Index](../README.md) · [Next: Day 42 →](./day-42-model-context-protocol-mcp.md) |

---

## 1. Concept

You will constantly hear two names in the AI ecosystem: **LangChain** and **LangGraph**. Even as a Java backend engineer, understanding their mental model lets you read AI architecture diagrams, talk fluently with ML engineers, and implement the exact same state-graph pattern cleanly in Java 17!

- **LangChain** (chains, prompts, retrievers, tools): Great for linear pipelines (`prompt → model → parser`) and fast Python prototyping.
- **LangGraph** (stateful cyclic graphs): Built for agents that **branch, loop, retry, pause for human approval, and resume from checkpoints**. Its core primitives are:
  - **State:** One typed shared object passed through the graph.
  - **Node:** A pure/focused step that reads State and returns updated State.
  - **Edge:** Fixed transition `Node A → Node B`.
  - **Conditional Edge:** Router function inspecting State (`if needsHuman -> APPROVAL else -> AUTO_REPLY`).
  - **Checkpoint:** Saved snapshot of State after each node so a crashed or paused run can resume without repeating completed work!

**Python-first ecosystem vs Java interop:** LangChain and LangGraph are Python-first (fast research updates, notebooks, eval tools). When a Java/Spring Boot company genuinely needs a Python LangGraph service (for example, an ML team already maintains it), keep a clean **HTTP/JSON or gRPC service boundary** between Spring Boot and the Python FastAPI/LangGraph worker—never shell out to `python` inside a request thread! And for deterministic enterprise workflows, a tiny pure-Java state graph (today's build!) often needs zero extra runtime!

**Hinglish intuition:** *LangChain ko ek seedha conveyor belt samjho (`A → B → C`). LangGraph ek traffic junction wala state machine hai—state dekh ke decide karta hai ki aage `AUTO_REPLY` node pe jaana hai ya `HUMAN_REVIEW` pe, aur har junction pe checkpoint save karta hai taaki crash hone ke baad wapas zero se shuru na karna pade.*

### When to Use a State Graph vs Linear Chain

| Use a State Graph When... | Do NOT Use a State Graph When... |
| :--- | :--- |
| You have conditional routing, bounded retry/revision loops, or human-in-the-loop pause/resume. | A simple 2-step `retrieve → summarize` service handles the job deterministically. |
| You need an auditable step-by-step checkpoint trail per run. | You blindly add cycles without a `maxSteps` cap (infinite loop = huge bill!). |

---

## 2. Internals (Under the Hood)

Our pure-Java `WorkflowGraphExecutor<S>` mirrors LangGraph's execution loop in ~70 lines of Java 17:

1. Start with `currentNode = startNode` and initial immutable `state`.
2. Enforce `steps < maxSteps` (Rule 5: **bound every loop!**).
3. Look up `GraphNode<S>` by name and invoke `nextState = node.execute(state)`.
4. Persist a `CheckpointRecord<S>(runId, step, nodeName, nextState, savedAt)` **before** moving on.
5. Evaluate the node's edge router:
   - Fixed edge returns a constant next node name.
   - Conditional edge inspects `nextState` and returns the next node name (or `END`).
   - Pause marker (`AWAITING_APPROVAL`) stops execution cleanly so a later HTTP call can resume from the last checkpoint!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Start["START"] --> Classify["classify"]
    Classify --> Router{"route(state)"}
    Router -->|"confidence < 0.7 or HIGH"| Review["human_review (PAUSE)"]
    Router -->|"auto eligible"| Draft["draft_reply"]
    Draft --> Finalize["finalize"]
    Finalize --> End["END"]
    Review -.->|"Checkpoint saved"| Store["CheckpointStore"]
    Draft -.-> Store
    Classify -.-> Store
```

### Package Tree Diff (`com.example.agentic.graph`)

```text
src/main/java/com/example/agentic/graph/
├── core/
│   ├── CheckpointRecord.java
│   ├── CheckpointStore.java
│   ├── GraphExecutionResult.java
│   ├── GraphNode.java
│   ├── InMemoryCheckpointStore.java
│   └── WorkflowGraphExecutor.java
└── wholesale/
    ├── TicketGraphState.java
    └── WholesaleTicketGraphConfig.java
```

---

## 4. Dependencies & Configuration

Zero external AI framework dependencies are needed for today's pure-Java graph engine! Everything uses **Java 17** records, functional interfaces, and standard collections inside your Spring Boot 3.5.16 project.

---

## 5. Complete Runnable Java 17 Code

### `graph/core/GraphNode.java`

```java
package com.example.agentic.graph.core;

@FunctionalInterface
public interface GraphNode<S> {

    S execute(S state);
}
```

### `graph/core/CheckpointRecord.java`

```java
package com.example.agentic.graph.core;

import java.time.Instant;

public record CheckpointRecord<S>(
        String runId,
        int step,
        String nodeName,
        S state,
        Instant savedAt
) {
}
```

### `graph/core/CheckpointStore.java`

```java
package com.example.agentic.graph.core;

import java.util.List;
import java.util.Optional;

public interface CheckpointStore<S> {

    void save(CheckpointRecord<S> checkpoint);

    Optional<CheckpointRecord<S>> findLatest(String runId);

    List<CheckpointRecord<S>> findHistory(String runId);
}
```

### `graph/core/InMemoryCheckpointStore.java`

```java
package com.example.agentic.graph.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryCheckpointStore<S> implements CheckpointStore<S> {

    private final Map<String, List<CheckpointRecord<S>>> store = new ConcurrentHashMap<>();

    @Override
    public void save(CheckpointRecord<S> checkpoint) {
        store.computeIfAbsent(checkpoint.runId(), k -> Collections.synchronizedList(new ArrayList<>()))
                .add(checkpoint);
    }

    @Override
    public Optional<CheckpointRecord<S>> findLatest(String runId) {
        List<CheckpointRecord<S>> history = store.get(runId);
        if (history == null || history.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(history.get(history.size() - 1));
    }

    @Override
    public List<CheckpointRecord<S>> findHistory(String runId) {
        List<CheckpointRecord<S>> history = store.get(runId);
        if (history == null) {
            return List.of();
        }
        synchronized (history) {
            return List.copyOf(history);
        }
    }
}
```

### `graph/core/GraphExecutionResult.java`

```java
package com.example.agentic.graph.core;

import java.util.List;

public record GraphExecutionResult<S>(
        String runId,
        String status,
        String lastNode,
        int stepsExecuted,
        S finalState,
        List<String> path
) {
}
```

### `graph/core/WorkflowGraphExecutor.java`

```java
package com.example.agentic.graph.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

public class WorkflowGraphExecutor<S> {

    public static final String END = "__END__";
    public static final String PAUSED = "__PAUSED__";

    private final Map<String, GraphNode<S>> nodes;
    private final Map<String, Function<S, String>> routers;
    private final CheckpointStore<S> checkpointStore;
    private final int maxSteps;

    private WorkflowGraphExecutor(
            Map<String, GraphNode<S>> nodes,
            Map<String, Function<S, String>> routers,
            CheckpointStore<S> checkpointStore,
            int maxSteps) {
        this.nodes = Map.copyOf(nodes);
        this.routers = Map.copyOf(routers);
        this.checkpointStore = checkpointStore;
        this.maxSteps = maxSteps;
    }

    public GraphExecutionResult<S> run(String runId, String startNode, S initialState) {
        return executeFrom(runId, startNode, initialState, 0);
    }

    public GraphExecutionResult<S> resume(String runId, String resumeNode, S updatedState) {
        int nextStep = checkpointStore.findLatest(runId)
                .map(CheckpointRecord::step)
                .orElse(0);
        return executeFrom(runId, resumeNode, updatedState, nextStep);
    }

    private GraphExecutionResult<S> executeFrom(String runId, String startNode, S state, int startingStep) {
        String current = startNode;
        S currentState = state;
        int step = startingStep;
        int stepsThisInvocation = 0;
        List<String> path = new ArrayList<>();

        while (!END.equals(current) && !PAUSED.equals(current)) {
            if (stepsThisInvocation >= maxSteps) {
                throw new IllegalStateException(
                        "Workflow exceeded maxSteps=" + maxSteps + " for runId=" + runId);
            }
            GraphNode<S> node = nodes.get(current);
            if (node == null) {
                throw new IllegalArgumentException("Unknown graph node: " + current);
            }

            currentState = node.execute(currentState);
            step++;
            stepsThisInvocation++;
            path.add(current);

            checkpointStore.save(new CheckpointRecord<>(runId, step, current, currentState, Instant.now()));

            Function<S, String> router = routers.get(current);
            current = router == null ? END : router.apply(currentState);
        }

        String status = PAUSED.equals(current) ? "PAUSED_FOR_APPROVAL" : "COMPLETED";
        String lastNode = path.isEmpty() ? startNode : path.get(path.size() - 1);
        return new GraphExecutionResult<>(runId, status, lastNode, stepsThisInvocation, currentState, List.copyOf(path));
    }

    public static <S> Builder<S> builder(CheckpointStore<S> checkpointStore) {
        return new Builder<>(checkpointStore);
    }

    public static class Builder<S> {
        private final Map<String, GraphNode<S>> nodes = new HashMap<>();
        private final Map<String, Function<S, String>> routers = new HashMap<>();
        private final CheckpointStore<S> checkpointStore;
        private int maxSteps = 10;

        public Builder(CheckpointStore<S> checkpointStore) {
            this.checkpointStore = checkpointStore;
        }

        public Builder<S> node(String name, GraphNode<S> node) {
            nodes.put(name, node);
            return this;
        }

        public Builder<S> edge(String from, String to) {
            routers.put(from, state -> to);
            return this;
        }

        public Builder<S> conditionalEdge(String from, Function<S, String> router) {
            routers.put(from, router);
            return this;
        }

        public Builder<S> maxSteps(int maxSteps) {
            if (maxSteps <= 0) {
                throw new IllegalArgumentException("maxSteps must be > 0");
            }
            this.maxSteps = maxSteps;
            return this;
        }

        public WorkflowGraphExecutor<S> build() {
            return new WorkflowGraphExecutor<>(nodes, routers, checkpointStore, maxSteps);
        }
    }
}
```

### `graph/wholesale/TicketGraphState.java`

```java
package com.example.agentic.graph.wholesale;

public record TicketGraphState(
        String ticketId,
        String message,
        String category,
        String urgency,
        double confidence,
        boolean approved,
        String replyDraft
) {
    public TicketGraphState withClassification(String category, String urgency, double confidence) {
        return new TicketGraphState(ticketId, message, category, urgency, confidence, approved, replyDraft);
    }

    public TicketGraphState withDraft(String replyDraft) {
        return new TicketGraphState(ticketId, message, category, urgency, confidence, approved, replyDraft);
    }

    public TicketGraphState withApproval(boolean approved) {
        return new TicketGraphState(ticketId, message, category, urgency, confidence, approved, replyDraft);
    }
}
```

### `graph/wholesale/WholesaleTicketGraphConfig.java`

```java
package com.example.agentic.graph.wholesale;

import com.example.agentic.graph.core.CheckpointStore;
import com.example.agentic.graph.core.WorkflowGraphExecutor;
import java.util.Locale;

public final class WholesaleTicketGraphConfig {

    private WholesaleTicketGraphConfig() {
    }

    public static WorkflowGraphExecutor<TicketGraphState> buildGraph(CheckpointStore<TicketGraphState> store) {
        return WorkflowGraphExecutor.<TicketGraphState>builder(store)
                .maxSteps(6)
                .node("classify", state -> {
                    String lower = state.message().toLowerCase(Locale.ROOT);
                    if (lower.contains("double charge") || lower.contains("refund")) {
                        return state.withClassification("BILLING", "HIGH", 0.90);
                    }
                    if (lower.contains("maybe") || lower.contains("unclear")) {
                        return state.withClassification("GENERAL", "LOW", 0.45);
                    }
                    return state.withClassification("ORDER_STATUS", "LOW", 0.88);
                })
                .conditionalEdge("classify", state -> {
                    if ("HIGH".equals(state.urgency()) || state.confidence() < 0.70) {
                        return "human_review";
                    }
                    return "draft_reply";
                })
                .node("human_review", state -> state.withDraft("PENDING_AGENT_APPROVAL"))
                .conditionalEdge("human_review", state ->
                        state.approved() ? "draft_reply" : WorkflowGraphExecutor.PAUSED)
                .node("draft_reply", state -> state.withDraft(
                        "Ticket " + state.ticketId() + " (" + state.category() + "): Thanks for contacting wholesale support."))
                .edge("draft_reply", WorkflowGraphExecutor.END)
                .build();
    }
}
```

### Supporting Example — Conceptual Python LangGraph Comparison

> **Supporting Example Only (Python):** This snippet shows how the *exact same* state-graph concept looks in Python LangGraph when an ML team exposes a separate microservice behind HTTP/gRPC. Your primary course implementation remains Java 17 above.

```python
from typing import TypedDict
from langgraph.graph import StateGraph, END

class TicketState(TypedDict):
    ticket_id: str
    message: str
    urgency: str
    confidence: float
    reply_draft: str

def classify(state: TicketState) -> TicketState:
    urgency = "HIGH" if "refund" in state["message"].lower() else "LOW"
    return {**state, "urgency": urgency, "confidence": 0.9}

def route(state: TicketState) -> str:
    return "human_review" if state["urgency"] == "HIGH" or state["confidence"] < 0.7 else "draft_reply"

def human_review(state: TicketState) -> TicketState:
    return {**state, "reply_draft": "PENDING_AGENT_APPROVAL"}

def draft_reply(state: TicketState) -> TicketState:
    return {**state, "reply_draft": f"Auto-reply drafted for {state['ticket_id']}"}

graph = StateGraph(TicketState)
graph.add_node("classify", classify)
graph.add_node("human_review", human_review)
graph.add_node("draft_reply", draft_reply)
graph.set_entry_point("classify")
graph.add_conditional_edges("classify", route)
graph.add_edge("human_review", END)
graph.add_edge("draft_reply", END)
app = graph.compile()
```

### Java ↔ Python Interop Boundary Rule

If you ever integrate a Python LangGraph service with Spring Boot:

```text
Spring Boot (Auth, RBAC, DB, Outbox, Approvals)
   --[HTTPS JSON or gRPC + timeout + correlationId]-->
Python FastAPI + LangGraph Worker (Stateless reasoning / research)
```

Keep authentication, tenant isolation, writes, and approval records in **Spring Boot**.

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=WorkflowGraphExecutorTest
```

### PowerShell

```powershell
mvn test "-Dtest=WorkflowGraphExecutorTest"
```

---

## 7. Expected Output

Running `WorkflowGraphExecutorTest` produces:

```text
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

For a `HIGH` urgency refund ticket:
- Initial run status: `"PAUSED_FOR_APPROVAL"`, `path = ["classify", "human_review"]`, checkpoints saved = `2`.
- After human clicks Approve and backend calls `resume(runId, "human_review", latestState.withApproval(true))`: status `"COMPLETED"`, `replyDraft = "Ticket T-2 (BILLING): Thanks for contacting wholesale support."`, total checkpoints = `4`.

---

## 8. Tests (`WorkflowGraphExecutorTest.java`)

```java
package com.example.agentic.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.agentic.graph.core.GraphExecutionResult;
import com.example.agentic.graph.core.InMemoryCheckpointStore;
import com.example.agentic.graph.core.WorkflowGraphExecutor;
import com.example.agentic.graph.wholesale.TicketGraphState;
import com.example.agentic.graph.wholesale.WholesaleTicketGraphConfig;
import org.junit.jupiter.api.Test;

class WorkflowGraphExecutorTest {

    @Test
    void lowUrgencyTicketRoutesDirectlyToAutoDraftAndCheckpointsSteps() {
        InMemoryCheckpointStore<TicketGraphState> store = new InMemoryCheckpointStore<>();
        WorkflowGraphExecutor<TicketGraphState> graph = WholesaleTicketGraphConfig.buildGraph(store);

        TicketGraphState initial = new TicketGraphState("T-1", "Where is my order?", null, null, 0.0, false, null);
        GraphExecutionResult<TicketGraphState> result = graph.run("run-1", "classify", initial);

        assertThat(result.status()).isEqualTo("COMPLETED");
        assertThat(result.path()).containsExactly("classify", "draft_reply");
        assertThat(result.finalState().replyDraft()).contains("T-1 (ORDER_STATUS)");
        assertThat(store.findHistory("run-1")).hasSize(2);
    }

    @Test
    void highUrgencyRefundPausesAndResumesAfterHumanApproval() {
        InMemoryCheckpointStore<TicketGraphState> store = new InMemoryCheckpointStore<>();
        WorkflowGraphExecutor<TicketGraphState> graph = WholesaleTicketGraphConfig.buildGraph(store);

        TicketGraphState initial = new TicketGraphState("T-2", "I need a refund for double charge", null, null, 0.0, false, null);
        GraphExecutionResult<TicketGraphState> paused = graph.run("run-2", "classify", initial);

        assertThat(paused.status()).isEqualTo("PAUSED_FOR_APPROVAL");
        assertThat(paused.path()).containsExactly("classify", "human_review");

        TicketGraphState approvedState = store.findLatest("run-2").orElseThrow().state().withApproval(true);
        GraphExecutionResult<TicketGraphState> resumed = graph.resume("run-2", "human_review", approvedState);

        assertThat(resumed.status()).isEqualTo("COMPLETED");
        assertThat(resumed.finalState().replyDraft()).contains("T-2 (BILLING)");
        assertThat(store.findHistory("run-2")).hasSize(4);
    }

    @Test
    void cycleExceedingMaxStepsFailsFast() {
        InMemoryCheckpointStore<String> store = new InMemoryCheckpointStore<>();
        WorkflowGraphExecutor<String> graph = WorkflowGraphExecutor.<String>builder(store)
                .maxSteps(3)
                .node("loopA", s -> s + "A")
                .edge("loopA", "loopA")
                .build();

        assertThatThrownBy(() -> graph.run("run-loop", "loopA", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("maxSteps=3");
    }

    @Test
    void unknownNodeNameFailsWithClearError() {
        InMemoryCheckpointStore<String> store = new InMemoryCheckpointStore<>();
        WorkflowGraphExecutor<String> graph = WorkflowGraphExecutor.<String>builder(store)
                .node("start", s -> s)
                .edge("start", "nonexistent")
                .build();

        assertThatThrownBy(() -> graph.run("run-bad", "start", "x"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nonexistent");
    }
}
```

---

## 9. Common Errors & Debugging

1. **Mutable state bugs across checkpoints:**
   - **Cause:** Mutating a `HashMap` or `List` in place causes earlier checkpoint snapshots to silently change too!
   - **Fix:** Use immutable Java `record`s and return new copies (`withDraft(...)`).
2. **Unbounded retry cycles:**
   - **Cause:** Routing `review → draft → review` without checking `maxSteps` or a `retryCount` field.
   - **Fix:** Always enforce `maxSteps` inside the executor AND count retries in State.
3. **Embedding Python inside a Java JVM (`ProcessBuilder`):**
   - **Cause:** Spawning Python per HTTP request destroys latency, memory, and observability.
   - **Fix:** Put Python LangGraph behind a separate HTTP/gRPC service with timeouts and circuit breakers.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Checkpoint storage** | `InMemoryCheckpointStore` | PostgreSQL table (`run_id, step, node_name, state_json, saved_at`) |
| **Resume safety** | Direct method call | Idempotency key + optimistic locking version on `run_id` |
| **Python interop** | Conceptual snippet | Separate container behind REST/gRPC with mutual TLS and timeouts |

**Engineering rules applied today:**
- **Rule 4 (Human approval gates):** Refund/HIGH urgency tickets pause cleanly in `PAUSED_FOR_APPROVAL`.
- **Rule 5 (Bounded loops):** `maxSteps` aborts cyclic runaway graphs deterministically.
- **Rule 9 (Checkpoints):** Every step persists an immutable snapshot for recovery and auditability.
- **Rule 11 (Deterministic testing):** Pure Java state graphs run in milliseconds with JUnit 5.

---

## 11. Real-World Example

A wholesale billing team uses a **refund resolution graph**: `classify → check_invoice → (auto_credit or manager_approval) → notify_retailer`. If a network blip kills the pod during `manager_approval`, the workflow resumes from step 2's checkpoint instead of re-querying invoices or issuing duplicate credit notes.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Map LangChain vs LangGraph concepts to Java interfaces and state machines.
2. **10 min — Architecture:** Trace the Java ↔ Python HTTP/gRPC boundary.
3. **40 min — Coding:** Build `WorkflowGraphExecutor` + wholesale ticket state graph.
4. **10 min — Testing:** Run all 4 tests including `cycleExceedingMaxStepsFailsFast`.
5. **10 min — Notes:** List 2 cases where a plain Java graph beats adding a Python microservice.

**Assignment:** Add a `rejected` flag to `TicketGraphState` and a `"reject_reply"` node so denied approvals route to a polite rejection message and end cleanly.

### Definition of Done
- [ ] Pure-Java graph supports fixed edges, conditional edges, pause/resume, checkpoints, and `maxSteps`.
- [ ] State object is an immutable Java 17 `record`.
- [ ] Python LangGraph snippet is clearly documented as a conceptual supporting example.
- [ ] All 4 JUnit 5 tests pass including loop-bound and unknown-node failure tests.

---

## 13. Interview Questions

1. **How does LangGraph differ from LangChain?**
   - LangChain focuses on linear chains and composable prompts/retrievers; LangGraph models stateful cyclic workflows with conditional routing, durable checkpoints, and human-in-the-loop pause/resume.
2. **Why must graph checkpoints store immutable state snapshots?**
   - Mutating state in place corrupts historical checkpoints, breaking replay, auditing, and safe retry after failures.
3. **When should a Java team actually deploy a separate Python LangGraph service?**
   - When an ML/data-science team already owns complex research/graph pipelines relying on Python-only libraries, and you isolate it behind an explicit HTTP/gRPC API contract.
4. **What prevents a conditional edge from causing an infinite loop?**
   - An executor-level `maxSteps` cap combined with an explicit retry counter inside the workflow state.
5. **Why keep authz and DB writes in Spring Boot when calling a Python agent worker?**
   - Spring Boot already owns IAM, transactions, idempotency, and audit trails; keeping the Python worker stateless reduces blast radius and duplicated security logic.
