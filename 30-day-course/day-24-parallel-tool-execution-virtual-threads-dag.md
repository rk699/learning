# Day 24 — Parallel Tool Execution, Virtual Threads & DAG Orchestration

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 24 of 30 |
| **Estimated Study Time** | 2.5–3 hours (DAG math + Kahn's algorithm + `CompletableFuture` + Java 21 virtual threads analysis + tests) |
| **Stack** | `Java 17` (with Java 21 Virtual Threads upgrade notes) · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b)` · `Maven` |
| **Deliverable** | Two isolated runnable modules implementing a pure-Java **DAG Scheduler (Kahn's algorithm + cycle detection + read/write safety gate)** and bounded **`CompletableFuture` Fan-Out/Fan-In Executor** with per-node timeouts, MDC propagation, and partial-failure preservation |
| **Navigation** | [← Day 23](./day-23-multi-agent-patterns-supervisor-router-handoffs.md) · [Course Index](./README.md) · [Day 25 →](./day-25-reflection-critique-self-correction-loops.md) |

---

## Learning Objectives

By the end of Day 24, you will be able to:

1. Model multi-tool and multi-specialist workflows as a **Directed Acyclic Graph (DAG)** of execution waves instead of slow sequential chains.
2. Implement **Kahn's algorithm** in pure Java 17 to compute parallel topological waves and **fail fast on dependency cycles** (`A → B → A`).
3. Build a production-safe **Java 17 `CompletableFuture` + bounded `ThreadPoolExecutor`** fan-out/fan-in engine with per-node timeouts (`orTimeout`), MDC trace propagation, and **partial-failure isolation** (preserving healthy sibling results!).
4. Enforce **read-only vs write (`SIDE_EFFECT`) ordering safety** so mutations never race against unverified reads or concurrent writes.
5. Explain accurately **what Java 21 Virtual Threads solve (`Executors.newVirtualThreadPerTaskExecutor()`, `spring.threads.virtual.enabled=true`) — and what they do NOT solve** (Ollama CPU/GPU inference queue contention!).

---

## 1. Core Concepts

### 1.1 Sequential Latency vs Fan-Out / Fan-In Parallelism

In Day 23, `LOGISTICS`, `POLICY`, and `BILLING` ran one after another. Yet fetching an order record, checking carrier tracking, and reading invoice payment history are **three independent read-only I/O calls**:

```text
Sequential:  [Order 120ms] → [Carrier 280ms] → [Invoice 150ms] → [Policy 80ms]  = 630 ms
DAG Waves:   Wave 1: [Order 120ms | Carrier 280ms | Invoice 150ms]              = 280 ms
             Wave 2: [Policy 80ms] (depends on Order + Carrier)                 =  80 ms
             Total                                                              = 360 ms (43% faster!)
```

### 1.2 DAG Scheduling & Kahn's Algorithm

A **DAG** has nodes (tasks/tools) and directed edges (`A → B` means *"B cannot start until A finishes"*). **Kahn's algorithm** turns that graph into parallel **execution waves**:

1. Compute `inDegree[node]` = count of unfinished prerequisites for every node.
2. Seed `currentWave` with all nodes having `inDegree == 0` (zero dependencies).
3. Run all nodes in `currentWave` in parallel.
4. For every completed node, decrement `inDegree` of its dependents; any dependent dropping to `0` joins `nextWave`.
5. Repeat until `currentWave` is empty.
6. **Cycle Detection Guarantee:** If `scheduledCount < totalNodes`, the graph **contains a cycle** (e.g., `A → B → A`) — throw `IllegalArgumentException` **before executing a single tool!**

### 1.3 Read-Only vs Write (`SIDE_EFFECT`) Ordering Safety

Never blindly parallelize every tool call emitted by an LLM! Classify every `DagNode` explicitly:

| Classification | Examples | Parallelizable? | Ordering Rule |
| :--- | :--- | :--- | :--- |
| **`READ_ONLY`** | `lookupOrder`, `trackShipment`, `getInvoiceBalance`, `searchPolicy` | **Yes** — safe to fan out freely | Must respect explicit data dependencies |
| **`SIDE_EFFECT`** | `createRefundDraft`, `reserveInventory`, `sendEmail` | **No** — must run **exclusively** in its own wave! | Must depend on all prerequisite verification reads and **never** share a wave with another `SIDE_EFFECT` node (or unverified read) |

> **Golden Rule:** Parallelize **reads** aggressively; serialize **writes** behind explicit verification barriers with idempotency keys!

### 1.4 Java 17 Bounded Pools vs Java 21 Virtual Threads (Optional Upgrade)

This course targets **Java 17 LTS**. If you upgrade your production runtime to **Java 21 LTS**, Spring Boot 3.5 enables virtual threads cleanly:

```yaml
# Java 21+ ONLY — zero effect on JDK 17
spring:
  threads:
    virtual:
      enabled: true
```

```java
// Java 21+ ONLY (do NOT compile under <java.version>17</java.version>)
try (ExecutorService vExec = Executors.newVirtualThreadPerTaskExecutor()) {
    // Great for thousands of blocking HTTP/DB/MCP I/O calls!
    // STILL wrap downstream services in a Semaphore bulkhead so you don't DDoS Ollama or Postgres!
}
```

| Dimension | Java 17 Bounded `ThreadPoolExecutor` | Java 21 Virtual Threads |
| :--- | :--- | :--- |
| **Memory per idle thread** | ~1 MB OS stack | ~few KB heap frame |
| **Solves blocking I/O (HTTP, JDBC, MCP)?** | Up to pool max size (e.g., 8–32 threads) | **Yes — massive scalability** (1000s of concurrent waits) |
| **Solves Ollama CPU/GPU saturation?** | **NO!** | **NO!** Virtual threads cannot manufacture extra GPU VRAM or CPU cores |
| **Risk without Semaphore / Bulkhead** | Bounded queue naturally throttles downstream | Easy to flood Postgres pool or queue 500 Ollama requests until timeouts cascade! |
| **Pinning Gotcha (JDK 21–23)** | N/A | Blocking inside `synchronized` pins the carrier OS thread (fixed largely in JDK 24 / JEP 491; prefer `ReentrantLock`!) |

> **Critical Reality Check for Local Ollama:** On a laptop running `ollama serve`, Ollama defaults to processing only **1 (or `OLLAMA_NUM_PARALLEL`)** inference request at a time per loaded model. Firing 8 virtual threads at `http://localhost:11434/api/chat` simply stacks 7 requests in Ollama's queue — latency **does not drop** (and tail timeouts spike!). Parallelism shines on **I/O tools** (DB, REST, MCP, vector lookup) and multi-replica GPU clusters — **not** on a single CPU-bound Ollama instance!

### 1.5 Why Blind `CompletableFuture.allOf(...).join()` Breaks Production

```java
// ANTI-PATTERN:
CompletableFuture.allOf(orderF, carrierF, promoF).join(); // 1) hangs forever without timeout!
                                                          // 2) throws away orderF & carrierF if optional promoF fails!
```

Instead:
- Apply per-node `.orTimeout(node.timeoutMs(), TimeUnit.MILLISECONDS)`.
- Convert every future with `.handle((val, ex) -> ...)` into a **`NodeOutcome(nodeId, status, value, error, durationMs)`** (`SUCCEEDED`, `TIMED_OUT`, `FAILED`, `SKIPPED_DEPENDENCY_FAILED`).
- Distinguish **`required = true`** (failure skips downstream dependents) vs **`required = false`** (optional enrichment like carrier ETA — healthy siblings stay intact and the agent gracefully notes *"carrier ETA unavailable"*!).

---

## 2. Internal Working — Deep Under the Hood

### 2.1 How Spring AI `1.1.8` vs LangChain4j `1.25.0-beta35` Execute Multiple Tool Calls

When an LLM emits 3 tool calls in one assistant turn (`lookupOrder`, `lookupShipment`, `getInvoice`):
- **Spring AI `DefaultToolCallingManager.executeToolCalls(prompt, response)`** iterates over `assistantMessage.getToolCalls()` **sequentially** on the calling thread by default. If you want true parallel read-only tool fan-out, you orchestrate it **in your Java DAG layer** (pre-fetching verified facts before synthesis) or inside a custom `ToolCallingManager` implementation enforcing read-only allow-lists and timeouts.
- **LangChain4j `DefaultAiServices`** executes `ToolExecutionRequest` items **sequentially** on the calling thread by default (unless you explicitly provide a parallel tool executor or run read-only pre-fetch nodes in a Java DAG before invoking `AiServices` synthesis).
- **Why orchestrating DAGs in Java beats blindly flipping "parallel tools" on:** Only Java knows which tools are `READ_ONLY` vs `SIDE_EFFECT`, which have data dependencies, which are optional vs required, and which share the same rate-limited backend!

### 2.2 Propagating SLF4J `MDC` Across Worker Threads

`MDC` (holding `correlationId`, `tenantId`) uses a **`ThreadLocal`**. Worker pool threads **do not inherit** caller `ThreadLocal` values! Always capture `Map<String, String> mdc = MDC.getCopyOfContextMap()` on the caller thread, set it at the start of the worker `Supplier`, and restore/clear inside `finally` so reused pool threads never leak one tenant's `correlationId` into another tenant's logs.

### 2.3 Bounded Executor Sizing Formula

For `day24` I/O-bound tool fan-out on Java 17:
- `corePoolSize = 4`, `maxPoolSize = 8`, bounded `ArrayBlockingQueue(32)`, custom `ThreadFactory` naming threads `"dag-io-1"`, `"dag-io-2"`, and `AbortPolicy` (fail fast with backpressure rather than silent OOM from an unbounded `Executors.newCachedThreadPool()`!).
- Always shut down cleanly with Spring `DisposableBean` / `@Bean(destroyMethod = "shutdownNow")`.

---

## 3. Real-World Enterprise Examples

| System | Wave 1 (`READ_ONLY` Fan-Out) | Wave 2 (`READ_ONLY` Dependent) | Wave 3 (`SIDE_EFFECT` Serialized Barrier) | Graceful Partial Failure |
| :--- | :--- | :--- | :--- | :--- |
| **1. B2B Refund Pre-Check & Draft** | `orderLookup` (DB) ‖ `carrierTracking` (HTTP) ‖ `invoiceBalance` (ERP) ‖ `fraudScore` (optional!) | `policyEvaluator` (depends on order + carrier + invoice) | `saveRefundDraft` (single exclusive write after policy passes) | If optional `fraudScore` times out at 250ms, proceed with `fraudScore=UNAVAILABLE` and flag for manual review |
| **2. Checkout Risk Triage** | `inventoryCheck` ‖ `creditLimitCheck` ‖ `sanctionsCheck` ‖ `geoIpCheck` | `riskAggregator` (`BigDecimal` exposure math) | `createOrderHold` (exclusive idempotent write) | If required `sanctionsCheck` fails, skip write node and fail closed |
| **3. Enterprise Support Digest** | `ticketHistory` ‖ `contractSla` ‖ `billingStatus` ‖ `recentIncidents` | `llmSynthesis` (single Ollama call consuming compact merged context!) | None (read-only briefing) | Returns 3 of 4 sections if `recentIncidents` exceeds 500ms budget |

---

## 4. Architecture

### 4.1 DAG Wave Execution & Safety Gate

```mermaid
flowchart LR
    Plan["DagPlan (Nodes + Edges + NodeType)"] --> Kahn["DagScheduler (Kahn's Algorithm)"]
    Kahn --> Cycle{"Cycle or Unsafe Write Wave?"}
    Cycle -->|"Yes"| Reject["Reject Immediately (IllegalArgumentException)"]
    Cycle -->|"No"| W1["Wave 1 (Parallel READ_ONLY)"]

    subgraph Wave1["Wave 1 — Bounded ThreadPoolExecutor"]
        O["lookupOrder (required, 300ms)"]
        C["trackShipment (optional, 300ms)"]
        I["lookupInvoice (required, 300ms)"]
    end

    W1 --> O
    W1 --> C
    W1 --> I

    O --> W2["Wave 2 — evaluatePolicy (READ_ONLY, depends on O+I)"]
    I --> W2
    C -.->|"Optional result or TIMED_OUT"| W2
    W2 --> W3["Wave 3 — saveRefundDraft (SIDE_EFFECT, Exclusive!)"]
    W3 --> Synth["Single LLM Synthesis Call (Ollama qwen3:4b)"]
```

### 4.2 Multi-Module Package Tree

```text
code/day-24/
├── pom.xml
├── day24-spring-ai/                               # Port 8081
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/example/agentic/dag/sa/
│       │   ├── Day24SpringAiApp.java
│       │   ├── model/DagContracts.java            # DagNodeType, DagNode, NodeStatus, NodeOutcome, DagExecutionResult
│       │   ├── engine/DagScheduler.java           # Kahn's algorithm + cycle detection + write-isolation check
│       │   ├── engine/ParallelDagExecutor.java    # Bounded ThreadPoolExecutor + timeouts + MDC + partial failures
│       │   ├── service/OrderBriefingService.java  # Uses DAG facts -> single Spring AI ChatClient synthesis
│       │   └── web/BriefingController.java
│       ├── main/resources/application.yml
│       └── test/java/com/example/agentic/dag/sa/
│           ├── DagSchedulerTest.java              # Waves, cycles, write-barrier rejection
│           └── ParallelDagExecutorTest.java       # Wall-clock speedup, timeout, partial failure, MDC propagation
└── day24-langchain4j/                             # Port 8082
    ├── pom.xml
    └── src/
        ├── main/java/com/example/agentic/dag/lc4j/
        │   ├── Day24LangChain4jApp.java
        │   ├── engine/ParallelFactPrefetcher.java # Bounded fan-out feeding LangChain4j AiServices synthesis
        │   └── config/Lc4jConfig.java
        ├── main/resources/application.yml
        └── test/java/com/example/agentic/dag/lc4j/
            └── ParallelFactPrefetcherTest.java
```

---

## 5. Complete Runnable Code

### 5.1 Parent `code/day-24/pom.xml`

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
    <artifactId>day24-parent</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <packaging>pom</packaging>

    <modules>
        <module>day24-spring-ai</module>
        <module>day24-langchain4j</module>
    </modules>

    <properties>
        <java.version>17</java.version>
        <maven.compiler.parameters>true</maven.compiler.parameters>
        <spring-ai.version>1.1.8</spring-ai.version>
        <langchain4j.version>1.25.0-beta35</langchain4j.version>
    </properties>
</project>
```

### 5.2 Module A — `day24-spring-ai`

#### `day24-spring-ai/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.example.agentic</groupId>
        <artifactId>day24-parent</artifactId>
        <version>1.0.0-SNAPSHOT</version>
    </parent>

    <artifactId>day24-spring-ai</artifactId>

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
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

#### `day24-spring-ai/src/main/resources/application.yml`

```yaml
server:
  port: 8081

spring:
  application:
    name: day24-spring-ai
  ai:
    ollama:
      base-url: http://localhost:11434
      chat:
        options:
          model: qwen3:4b
          temperature: 0.0
          num-ctx: 4096
          keep-alive: 10m
```

#### `model/DagContracts.java`

```java
package com.example.agentic.dag.sa.model;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

public final class DagContracts {

    private DagContracts() {}

    public enum DagNodeType {
        READ_ONLY,
        SIDE_EFFECT
    }

    public enum NodeStatus {
        SUCCEEDED,
        FAILED,
        TIMED_OUT,
        SKIPPED_DEPENDENCY_FAILED
    }

    public record DagNode(
            String id,
            DagNodeType type,
            boolean required,
            long timeoutMs,
            Set<String> dependsOn,
            Function<Map<String, NodeOutcome>, String> action
    ) {
        public DagNode {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Node id must not be blank");
            }
            if (timeoutMs <= 0) {
                throw new IllegalArgumentException("timeoutMs must be > 0 for node " + id);
            }
            dependsOn = dependsOn == null ? Set.of() : Set.copyOf(dependsOn);
        }
    }

    public record NodeOutcome(
            String nodeId,
            NodeStatus status,
            String value,
            String errorMessage,
            long durationMs
    ) {
        public boolean isSuccess() {
            return status == NodeStatus.SUCCEEDED;
        }
    }

    public record DagExecutionResult(
            boolean allRequiredSucceeded,
            long totalWallClockMs,
            List<List<String>> waves,
            Map<String, NodeOutcome> outcomes
    ) {}
}
```

#### `engine/DagScheduler.java` (Kahn's Algorithm + Cycle Detection + Write-Safety Gate)

```java
package com.example.agentic.dag.sa.engine;

import com.example.agentic.dag.sa.model.DagContracts.DagNode;
import com.example.agentic.dag.sa.model.DagContracts.DagNodeType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class DagScheduler {

    public List<List<DagNode>> scheduleWaves(List<DagNode> nodes) {
        Map<String, DagNode> nodeMap = new LinkedHashMap<>();
        for (DagNode node : nodes) {
            if (nodeMap.put(node.id(), node) != null) {
                throw new IllegalArgumentException("Duplicate node id: " + node.id());
            }
        }

        Map<String, Integer> inDegree = new LinkedHashMap<>();
        Map<String, List<String>> dependents = new LinkedHashMap<>();
        for (DagNode node : nodes) {
            inDegree.put(node.id(), 0);
            dependents.put(node.id(), new ArrayList<>());
        }

        for (DagNode node : nodes) {
            for (String dep : node.dependsOn()) {
                if (!nodeMap.containsKey(dep)) {
                    throw new IllegalArgumentException(
                            "Node '" + node.id() + "' depends on missing node '" + dep + "'");
                }
                if (dep.equals(node.id())) {
                    throw new IllegalArgumentException("Self-cycle detected on node '" + node.id() + "'");
                }
                inDegree.put(node.id(), inDegree.get(node.id()) + 1);
                dependents.get(dep).add(node.id());
            }
        }

        // Kahn's algorithm producing parallel topological waves
        Set<String> currentWaveIds = new LinkedHashSet<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                currentWaveIds.add(entry.getKey());
            }
        }

        List<List<DagNode>> waves = new ArrayList<>();
        int scheduledCount = 0;

        while (!currentWaveIds.isEmpty()) {
            List<DagNode> waveNodes = new ArrayList<>();
            Set<String> nextWaveIds = new LinkedHashSet<>();

            for (String id : currentWaveIds) {
                DagNode node = nodeMap.get(id);
                waveNodes.add(node);
                scheduledCount++;
                for (String next : dependents.get(id)) {
                    int remaining = inDegree.get(next) - 1;
                    inDegree.put(next, remaining);
                    if (remaining == 0) {
                        nextWaveIds.add(next);
                    }
                }
            }

            // Safety gate: SIDE_EFFECT nodes must never run concurrently with ANY other node!
            // If a wave contains a SIDE_EFFECT alongside other nodes, isolate it into its own exclusive wave.
            List<DagNode> reads = waveNodes.stream()
                    .filter(n -> n.type() == DagNodeType.READ_ONLY)
                    .toList();
            List<DagNode> writes = waveNodes.stream()
                    .filter(n -> n.type() == DagNodeType.SIDE_EFFECT)
                    .toList();

            if (!reads.isEmpty()) {
                waves.add(reads);
            }
            for (DagNode writeNode : writes) {
                waves.add(List.of(writeNode));
            }

            currentWaveIds = nextWaveIds;
        }

        if (scheduledCount != nodes.size()) {
            List<String> stuck = inDegree.entrySet().stream()
                    .filter(e -> e.getValue() > 0)
                    .map(Map.Entry::getKey)
                    .toList();
            throw new IllegalArgumentException("Cycle detected in DAG involving nodes: " + stuck);
        }

        return waves;
    }
}
```

#### `engine/ParallelDagExecutor.java` (Bounded Pool + Timeout + Partial Failures + MDC)

```java
package com.example.agentic.dag.sa.engine;

import com.example.agentic.dag.sa.model.DagContracts.DagExecutionResult;
import com.example.agentic.dag.sa.model.DagContracts.DagNode;
import com.example.agentic.dag.sa.model.DagContracts.NodeOutcome;
import com.example.agentic.dag.sa.model.DagContracts.NodeStatus;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public class ParallelDagExecutor implements AutoCloseable {

    private final DagScheduler scheduler;
    private final ExecutorService executor;

    public ParallelDagExecutor(int maxThreads, int queueCapacity) {
        this.scheduler = new DagScheduler();
        AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory namedFactory = r -> {
            Thread t = new Thread(r, "dag-io-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        this.executor = new ThreadPoolExecutor(
                Math.min(4, maxThreads),
                maxThreads,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                namedFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public DagExecutionResult execute(List<DagNode> nodes) {
        List<List<DagNode>> waves = scheduler.scheduleWaves(nodes);
        Map<String, DagNode> nodeById = new LinkedHashMap<>();
        nodes.forEach(n -> nodeById.put(n.id(), n));

        Map<String, NodeOutcome> outcomes = new ConcurrentHashMap<>();
        Map<String, String> callerMdc = MDC.getCopyOfContextMap();
        long startAllNanos = System.nanoTime();

        List<List<String>> waveIds = new ArrayList<>();

        for (List<DagNode> wave : waves) {
            waveIds.add(wave.stream().map(DagNode::id).toList());
            List<CompletableFuture<Void>> futures = new ArrayList<>(wave.size());

            for (DagNode node : wave) {
                boolean missingRequiredDep = node.dependsOn().stream().anyMatch(depId -> {
                    DagNode dep = nodeById.get(depId);
                    NodeOutcome depOutcome = outcomes.get(depId);
                    return dep.required() && (depOutcome == null || !depOutcome.isSuccess());
                });

                if (missingRequiredDep) {
                    outcomes.put(node.id(), new NodeOutcome(
                            node.id(), NodeStatus.SKIPPED_DEPENDENCY_FAILED,
                            null, "Required dependency failed", 0L));
                    continue;
                }

                Map<String, NodeOutcome> snapshot = Map.copyOf(outcomes);
                CompletableFuture<Void> future = CompletableFuture
                        .supplyAsync(() -> runWithMdc(node, snapshot, callerMdc), executor)
                        .orTimeout(node.timeoutMs(), TimeUnit.MILLISECONDS)
                        .handle((result, ex) -> {
                            if (ex == null) {
                                outcomes.put(node.id(), result);
                            } else if (unwrap(ex) instanceof TimeoutException) {
                                outcomes.put(node.id(), new NodeOutcome(
                                        node.id(), NodeStatus.TIMED_OUT, null,
                                        "Exceeded " + node.timeoutMs() + "ms timeout", node.timeoutMs()));
                            } else {
                                Throwable cause = unwrap(ex);
                                outcomes.put(node.id(), new NodeOutcome(
                                        node.id(), NodeStatus.FAILED, null,
                                        cause.getClass().getSimpleName() + ": " + cause.getMessage(), 0L));
                            }
                            return null;
                        });
                futures.add(future);
            }

            // Wait for current wave; none of these futures throw because .handle(...) captures everything.
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        }

        long wallClockMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startAllNanos);
        boolean allRequiredOk = nodes.stream()
                .filter(DagNode::required)
                .allMatch(n -> outcomes.get(n.id()).isSuccess());

        return new DagExecutionResult(allRequiredOk, wallClockMs, waveIds, Map.copyOf(outcomes));
    }

    private NodeOutcome runWithMdc(DagNode node, Map<String, NodeOutcome> snapshot, Map<String, String> callerMdc) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        long start = System.nanoTime();
        try {
            if (callerMdc != null) {
                MDC.setContextMap(callerMdc);
            } else {
                MDC.clear();
            }
            String value = node.action().apply(snapshot);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            return new NodeOutcome(node.id(), NodeStatus.SUCCEEDED, value, null, elapsedMs);
        } finally {
            if (previous != null) {
                MDC.setContextMap(previous);
            } else {
                MDC.clear();
            }
        }
    }

    private Throwable unwrap(Throwable ex) {
        return ex.getCause() != null ? ex.getCause() : ex;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
```

#### `service/OrderBriefingService.java`, `web/BriefingController.java` & `Day24SpringAiApp.java`

```java
package com.example.agentic.dag.sa.service;

import com.example.agentic.dag.sa.engine.ParallelDagExecutor;
import com.example.agentic.dag.sa.model.DagContracts.DagExecutionResult;
import com.example.agentic.dag.sa.model.DagContracts.DagNode;
import com.example.agentic.dag.sa.model.DagContracts.DagNodeType;
import com.example.agentic.dag.sa.model.DagContracts.NodeOutcome;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class OrderBriefingService {

    private final ChatClient chatClient;
    private final ParallelDagExecutor dagExecutor;

    public OrderBriefingService(ChatClient.Builder chatClientBuilder) {
        this.chatClient = chatClientBuilder
                .defaultSystem("Summarize verified order facts clearly. Never invent missing fields.")
                .build();
        this.dagExecutor = new ParallelDagExecutor(8, 32);
    }

    public record BriefingResponse(String orderId, String summary, DagExecutionResult dag) {}

    public BriefingResponse buildBriefing(String orderId) {
        List<DagNode> plan = List.of(
                new DagNode("order", DagNodeType.READ_ONLY, true, 500, Set.of(),
                        deps -> "orderId=" + orderId + ",status=DELIVERED,total=1200.00"),
                new DagNode("invoice", DagNodeType.READ_ONLY, true, 500, Set.of(),
                        deps -> "paid=1200.00,currency=USD,refundsPrior=0.00"),
                new DagNode("carrierEta", DagNodeType.READ_ONLY, false, 500, Set.of(),
                        deps -> "carrier=FedEx,exception=BOX_CRUSHED"),
                new DagNode("policyQuote", DagNodeType.READ_ONLY, true, 500, Set.of("order", "invoice"),
                        deps -> {
                            BigDecimal total = new BigDecimal("1200.00").setScale(2, RoundingMode.HALF_UP);
                            return "eligible=true,fee=0.00,netRefund=" + total;
                        }),
                new DagNode("saveDraftAudit", DagNodeType.SIDE_EFFECT, true, 500, Set.of("policyQuote"),
                        deps -> "draftId=DRF-" + orderId + "-01")
        );

        DagExecutionResult result = dagExecutor.execute(plan);
        String facts = result.outcomes().entrySet().stream()
                .map(e -> {
                    NodeOutcome o = e.getValue();
                    return o.isSuccess()
                            ? e.getKey() + "=" + o.value()
                            : e.getKey() + "=" + o.status() + "(" + o.errorMessage() + ")";
                })
                .collect(Collectors.joining("; "));

        String summary = chatClient.prompt()
                .user("Verified DAG facts: " + facts + "\nProvide a 2-sentence support briefing.")
                .call()
                .content();
        return new BriefingResponse(orderId, summary, result);
    }
}
```

```java
package com.example.agentic.dag.sa.web;

import com.example.agentic.dag.sa.service.OrderBriefingService;
import com.example.agentic.dag.sa.service.OrderBriefingService.BriefingResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/briefings")
public class BriefingController {

    private final OrderBriefingService service;

    public BriefingController(OrderBriefingService service) {
        this.service = service;
    }

    @GetMapping("/{orderId}")
    public BriefingResponse briefing(@PathVariable String orderId) {
        return service.buildBriefing(orderId);
    }
}
```

```java
package com.example.agentic.dag.sa;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day24SpringAiApp {
    public static void main(String[] args) {
        SpringApplication.run(Day24SpringAiApp.class, args);
    }
}
```

### 5.3 Module B — `day24-langchain4j`

#### `day24-langchain4j/pom.xml` & `application.yml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.example.agentic</groupId>
        <artifactId>day24-parent</artifactId>
        <version>1.0.0-SNAPSHOT</version>
    </parent>

    <artifactId>day24-langchain4j</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-ollama-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

```yaml
server:
  port: 8082

spring:
  application:
    name: day24-langchain4j

langchain4j:
  ollama:
    chat-model:
      base-url: http://localhost:11434
      model-name: qwen3:4b
      temperature: 0.0
      timeout: 60s
```

#### `engine/ParallelFactPrefetcher.java`, `config/Lc4jConfig.java` & `Day24LangChain4jApp.java`

```java
package com.example.agentic.dag.lc4j.engine;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public class ParallelFactPrefetcher implements AutoCloseable {

    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    public Map<String, String> fetchAll(Map<String, Supplier<String>> readOnlyTasks, long timeoutMs) {
        Map<String, CompletableFuture<String>> futures = new LinkedHashMap<>();
        readOnlyTasks.forEach((key, supplier) ->
                futures.put(key, CompletableFuture.supplyAsync(supplier, pool)
                        .orTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .exceptionally(ex -> "UNAVAILABLE(" + ex.getClass().getSimpleName() + ")"))
        );

        CompletableFuture.allOf(futures.values().toArray(CompletableFuture[]::new)).join();

        Map<String, String> results = new LinkedHashMap<>();
        futures.forEach((key, future) -> results.put(key, future.join()));
        return results;
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
```

```java
package com.example.agentic.dag.lc4j.config;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class Lc4jConfig {

    public interface BriefingSynthesizer {
        @SystemMessage("Summarize verified read-only facts concisely. Never invent missing fields.")
        String summarize(@UserMessage String mergedFacts);
    }

    @Bean
    public BriefingSynthesizer briefingSynthesizer(ChatModel chatModel) {
        return AiServices.builder(BriefingSynthesizer.class)
                .chatModel(chatModel)
                .build();
    }
}
```

```java
package com.example.agentic.dag.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day24LangChain4jApp {
    public static void main(String[] args) {
        SpringApplication.run(Day24LangChain4jApp.class, args);
    }
}
```

### 5.4 Offline JUnit 5 Tests

#### `day24-spring-ai/src/test/java/com/example/agentic/dag/sa/DagSchedulerTest.java`

```java
package com.example.agentic.dag.sa;

import com.example.agentic.dag.sa.engine.DagScheduler;
import com.example.agentic.dag.sa.model.DagContracts.DagNode;
import com.example.agentic.dag.sa.model.DagContracts.DagNodeType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DagSchedulerTest {

    private final DagScheduler scheduler = new DagScheduler();

    @Test
    void groupsIndependentReadsIntoWaveAndIsolatesWrites() {
        List<DagNode> nodes = List.of(
                new DagNode("order", DagNodeType.READ_ONLY, true, 500, Set.of(), d -> "ok"),
                new DagNode("carrier", DagNodeType.READ_ONLY, false, 500, Set.of(), d -> "ok"),
                new DagNode("writeA", DagNodeType.SIDE_EFFECT, true, 500, Set.of(), d -> "ok"),
                new DagNode("writeB", DagNodeType.SIDE_EFFECT, true, 500, Set.of(), d -> "ok"),
                new DagNode("policy", DagNodeType.READ_ONLY, true, 500, Set.of("order", "carrier"), d -> "ok")
        );

        List<List<DagNode>> waves = scheduler.scheduleWaves(nodes);
        assertThat(waves.get(0)).extracting(DagNode::id).containsExactlyInAnyOrder("order", "carrier");
        assertThat(waves.get(1)).extracting(DagNode::id).containsExactly("writeA");
        assertThat(waves.get(2)).extracting(DagNode::id).containsExactly("writeB");
        assertThat(waves.get(3)).extracting(DagNode::id).containsExactly("policy");
    }

    @Test
    void detectsSelfLoopAndMultiNodeCycles() {
        List<DagNode> selfLoop = List.of(
                new DagNode("a", DagNodeType.READ_ONLY, true, 500, Set.of("a"), d -> "x")
        );
        assertThatThrownBy(() -> scheduler.scheduleWaves(selfLoop))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Self-cycle");

        List<DagNode> cycle = List.of(
                new DagNode("a", DagNodeType.READ_ONLY, true, 500, Set.of("c"), d -> "x"),
                new DagNode("b", DagNodeType.READ_ONLY, true, 500, Set.of("a"), d -> "x"),
                new DagNode("c", DagNodeType.READ_ONLY, true, 500, Set.of("b"), d -> "x")
        );
        assertThatThrownBy(() -> scheduler.scheduleWaves(cycle))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cycle detected");
    }
}
```

#### `day24-spring-ai/src/test/java/com/example/agentic/dag/sa/ParallelDagExecutorTest.java`

```java
package com.example.agentic.dag.sa;

import com.example.agentic.dag.sa.engine.ParallelDagExecutor;
import com.example.agentic.dag.sa.model.DagContracts.DagExecutionResult;
import com.example.agentic.dag.sa.model.DagContracts.DagNode;
import com.example.agentic.dag.sa.model.DagContracts.DagNodeType;
import com.example.agentic.dag.sa.model.DagContracts.NodeStatus;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ParallelDagExecutorTest {

    @Test
    void runsThreeReadNodesInParallelAndPropagatesMdc() {
        MDC.put("correlationId", "corr-dag-99");
        try (ParallelDagExecutor executor = new ParallelDagExecutor(4, 16)) {
            List<DagNode> nodes = List.of(
                    new DagNode("n1", DagNodeType.READ_ONLY, true, 1000, Set.of(), d -> sleepAndReadMdc(150)),
                    new DagNode("n2", DagNodeType.READ_ONLY, true, 1000, Set.of(), d -> sleepAndReadMdc(150)),
                    new DagNode("n3", DagNodeType.READ_ONLY, true, 1000, Set.of(), d -> sleepAndReadMdc(150))
            );
            DagExecutionResult result = executor.execute(nodes);
            assertThat(result.allRequiredSucceeded()).isTrue();
            assertThat(result.totalWallClockMs()).isLessThan(380L);
            assertThat(result.outcomes().get("n1").value()).isEqualTo("corr-dag-99");
            assertThat(result.outcomes().get("n2").value()).isEqualTo("corr-dag-99");
        } finally {
            MDC.clear();
        }
    }

    @Test
    void preservesHealthySiblingsWhenOptionalNodeTimesOutOrFails() {
        try (ParallelDagExecutor executor = new ParallelDagExecutor(4, 16)) {
            List<DagNode> nodes = List.of(
                    new DagNode("order", DagNodeType.READ_ONLY, true, 500, Set.of(), d -> "ORD-1002"),
                    new DagNode("slowOptional", DagNodeType.READ_ONLY, false, 80, Set.of(), d -> sleepAndReadMdc(400)),
                    new DagNode("brokenOptional", DagNodeType.READ_ONLY, false, 500, Set.of(), d -> {
                        throw new IllegalStateException("carrier 503");
                    }),
                    new DagNode("summary", DagNodeType.READ_ONLY, true, 500,
                            Set.of("order", "slowOptional", "brokenOptional"),
                            d -> "order=" + d.get("order").value())
            );
            DagExecutionResult result = executor.execute(nodes);
            assertThat(result.allRequiredSucceeded()).isTrue();
            assertThat(result.outcomes().get("order").status()).isEqualTo(NodeStatus.SUCCEEDED);
            assertThat(result.outcomes().get("slowOptional").status()).isEqualTo(NodeStatus.TIMED_OUT);
            assertThat(result.outcomes().get("brokenOptional").status()).isEqualTo(NodeStatus.FAILED);
            assertThat(result.outcomes().get("summary").value()).isEqualTo("order=ORD-1002");
        }
    }

    @Test
    void skipsDownstreamNodeWhenRequiredDependencyFails() {
        try (ParallelDagExecutor executor = new ParallelDagExecutor(4, 16)) {
            List<DagNode> nodes = List.of(
                    new DagNode("auth", DagNodeType.READ_ONLY, true, 500, Set.of(), d -> {
                        throw new SecurityException("denied");
                    }),
                    new DagNode("writeRefund", DagNodeType.SIDE_EFFECT, true, 500, Set.of("auth"), d -> "PAID")
            );
            DagExecutionResult result = executor.execute(nodes);
            assertThat(result.allRequiredSucceeded()).isFalse();
            assertThat(result.outcomes().get("writeRefund").status())
                    .isEqualTo(NodeStatus.SKIPPED_DEPENDENCY_FAILED);
        }
    }

    private String sleepAndReadMdc(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return MDC.get("correlationId");
    }
}
```

#### `day24-langchain4j/src/test/java/com/example/agentic/dag/lc4j/ParallelFactPrefetcherTest.java`

```java
package com.example.agentic.dag.lc4j;

import com.example.agentic.dag.lc4j.engine.ParallelFactPrefetcher;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ParallelFactPrefetcherTest {

    @Test
    void isolatesTimeoutWithoutDroppingHealthyFacts() {
        try (ParallelFactPrefetcher prefetcher = new ParallelFactPrefetcher()) {
            Map<String, String> out = prefetcher.fetchAll(Map.of(
                    "order", () -> "DELIVERED",
                    "eta", () -> {
                        try {
                            Thread.sleep(400);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return "LATE";
                    }
            ), 80);
            assertThat(out.get("order")).isEqualTo("DELIVERED");
            assertThat(out.get("eta")).startsWith("UNAVAILABLE(");
        }
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
# 1. Offline tests (validates Kahn's waves, cycles, wall-clock speedup, timeouts & partial failure)
cd "e:\Agentic AI Learning with code\30-day-course\code\day-24"
mvn test

# 2. Run Spring AI DAG briefing service (:8081)
cd "e:\Agentic AI Learning with code\30-day-course\code\day-24\day24-spring-ai"
mvn spring-boot:run

# 3. Call briefing endpoint
curl.exe http://localhost:8081/api/briefings/ORD-1002
```

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `RejectedExecutionException` under burst | Bounded queue (`32`) saturated | Good! Return HTTP `429 Too Many Requests` / shed load instead of OOMing |
| Virtual thread doesn't speed up Ollama | Local Ollama queues inference serially | Set `OLLAMA_NUM_PARALLEL=2` only if RAM/VRAM allows; keep parallel fan-out focused on I/O tools |
| `MDC.get(...)` is `null` in worker logs | `ThreadLocal` not copied across threads | Copy and restore via `MDC.getCopyOfContextMap()` inside `finally` |
| `orTimeout` leaves blocking HTTP thread running | `CompletableFuture.orTimeout` completes the future, doesn't force-interrupt underlying socket | Pair with HTTP client socket timeouts (`request-timeout: 5s`) so threads reclaim cleanly! |

---

## 7. Interview Questions & Model Answers

1. **Q (Junior): What is a DAG in agent orchestration?**
   **A:** A Directed Acyclic Graph representing tasks as nodes and prerequisite relationships as directed edges with **no cycles**. Independent nodes with satisfied prerequisites execute in parallel waves.
2. **Q (Junior): How does Kahn's algorithm detect a cycle?**
   **A:** It repeatedly removes nodes with `inDegree == 0` and decrements dependents' in-degrees. If fewer than `N` total nodes are scheduled when no zero-in-degree nodes remain, the remaining nodes form (or depend on) a cycle.
3. **Q (Mid): Why is `CompletableFuture.allOf().join()` dangerous in production agents?**
   **A:** Without per-task timeouts it can hang indefinitely; without `.handle()` / `.exceptionally()` conversion, a single optional tool failure throws away all healthy sibling results.
4. **Q (Mid): Note the subtlety of `CompletableFuture.orTimeout()` — does it cancel the underlying HTTP socket?**
   **A:** No! It completes the `CompletableFuture` exceptionally with `TimeoutException`, freeing the caller, **but the worker thread stays blocked** until the underlying JDBC/HTTP socket timeout fires. Always configure client-level read timeouts!
5. **Q (Mid): Why must `SIDE_EFFECT` nodes never run in parallel with reads or other writes?**
   **A:** Concurrent writes create race conditions, double-refunds, or non-deterministic state; racing a write against a read violates verification invariants. Serialize writes in exclusive waves after all required read checks succeed.
6. **Q (Senior): Compare Java 17 bounded `ThreadPoolExecutor` with Java 21 Virtual Threads.**
   **A:** Virtual threads make blocking **I/O** cheap (KB heap vs MB OS thread), eliminating thread-pool starvation under high HTTP/DB/MCP concurrency. They still require **Semaphores/bulkheads** to avoid overwhelming downstream pools, and `synchronized` blocks can pin carrier threads on JDK 21–23.
7. **Q (Senior): Do Java 21 Virtual Threads make local Ollama answer 8 prompts in parallel faster?**
   **A:** **No.** Inference throughput is bounded by GPU VRAM/compute or CPU SIMD bandwidth. On a laptop Ollama daemon processing 1 request at a time, 8 virtual threads merely build a deeper queue and increase tail latency.
8. **Q (Senior): Why must `MDC` be explicitly copied and cleared on worker threads?**
   **A:** `MDC` uses `ThreadLocal`, which child pool threads don't inherit. Failing to clear it inside `finally` leaks tenant/correlation IDs from previous requests onto pooled threads.
9. **Q (Architect): How do you prevent a downstream LLM prompt from hallucinating missing optional facts?**
   **A:** Explicitly emit `"carrierEta=TIMED_OUT(...)"` inside the merged fact block (never silently omit or pass `null`) and instruct synthesis to report unavailable signals transparently.
10. **Q (Architect): When should you prefer Resilience4j `@Bulkhead` over raw `AbortPolicy`?**
    **A:** When different tools have different latency/SLA profiles (fast Redis vs slow carrier API) — isolated bulkheads ensure one slow vendor API cannot exhaust threads needed by healthy internal DB reads.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation: Add `fraudCheck` Optional Node & Metrics
- Add an optional `fraudCheck` `READ_ONLY` node to `OrderBriefingService` and log total sequential sum vs actual `totalWallClockMs` speedup percentage.
- **Acceptance Criteria:** Test verifies `speedup > 1.5x` when 4 × 120ms reads execute in Wave 1.

### Assignment 2 — Core: Enforce Strict Write-After-Verification Policy
- Enhance `DagScheduler` to reject any `SIDE_EFFECT` node that has **zero** `READ_ONLY` prerequisites (`dependsOn` empty) unless explicitly tagged `allowUnverifiedWrite`.
- **Acceptance Criteria:** Unit test confirms unguarded write throws `IllegalArgumentException`.

### Assignment 3 — Architect Stretch: Add Semaphore Bulkhead & Per-Task Cancellation
- Wrap `ParallelDagExecutor` node execution inside a `Semaphore` bulkhead per external host group (e.g., `ollama: 1`, `carrier-api: 3`) and pass a cancellation `AtomicBoolean` so when a **required** node fails in Wave 1, sibling tasks abort early.
- **Acceptance Criteria:** Test proves `maxConcurrent` for the `ollama` group never exceeds `1` even with `8` queued tasks.

**Self-Check Checklist:**
- [ ] Kahn's algorithm detects self-loops and multi-node cycles before running any task.
- [ ] `SIDE_EFFECT` nodes execute exclusively in isolated waves.
- [ ] Optional failure preserves healthy sibling outcomes; required failure skips dependents.
- [ ] Java 21 virtual threads clearly framed as optional upgrade that solves I/O, not GPU/CPU compute.

---

## 9. Day 24 Cheat Sheet & What's Next

```text
Kahn's Algorithm:  inDegree==0 waves; scheduledCount < N ⇒ CYCLE (fail before running!)
Safety Rule:       READ_ONLY fans out  |  SIDE_EFFECT runs exclusively after verification barrier
Java 17 Pool:      Bounded ThreadPoolExecutor + ArrayBlockingQueue + AbortPolicy + MDC copy/clear
Timeouts:          .orTimeout() + real HTTP/JDBC socket timeouts + NodeOutcome partial failures
Java 21 VThreads:  Great for blocking I/O (with Semaphore bulkheads!); does NOT speed up Ollama GPU/CPU!
```

**What's Next (Day 25):** Gathering facts fast is useless if the LLM's final customer email hallucinates a refund amount or violates compliance tone! Tomorrow we build **Reflection, Critique & Self-Correction Loops** combining **deterministic validators first** with a **bounded LLM-as-Critic** and anti-degradation best-draft tracking!
