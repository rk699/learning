# Day 68 — Parallel Execution

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 68 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | `ParallelLookupAggregator`, bounded `ThreadPoolExecutor` (`AbortPolicy`, NO `ForkJoinPool.commonPool()`!), shared deadline handling, `RejectedExecutionException` handling, deterministic merge, partial-failure warnings, REST API, and JUnit 5 tests |
| **Navigation** | [← Day 67 — Multi-Agent Supervisor](./day-67-multi-agent-supervisor.md) · [Index](../README.md) · [Day 69 — DAG Planning →](./day-69-dag-planning.md) |

---

## 1. Concept

### Simple English
On Day 67, the Supervisor called specialists **one after another**. If catalog lookup takes 350 ms, policy lookup takes 400 ms, and pricing lookup takes 250 ms, sequential execution wastes **1,000 ms** even though all three read-only calls are completely independent!

Today you implement **bounded parallel fan-out / fan-in** properly in Java 17:
- **Fan-out:** Dispatch independent read-only lookups (`CATALOG`, `POLICY`, `PRICING_TIER`) concurrently onto a **dedicated, bounded `ExecutorService`** (`ThreadPoolExecutor` with fixed pool size + bounded queue + `AbortPolicy`).
- **NEVER use `ForkJoinPool.commonPool()` for blocking I/O!** Default `CompletableFuture.supplyAsync(supplier)` (without an executor argument!) steals threads from the JVM-wide `commonPool`, which is sized to `CPU cores - 1` for CPU math. One slow HTTP call to a policy service can starve your entire Spring Boot app!
- **Shared deadline (not per-future timeout!):** If your endpoint SLA is `600 ms`, waiting `600 ms` on future 1 + `600 ms` on future 2 + `600 ms` on future 3 actually blocks for `1,800 ms`! Compute `remainingNanos = deadlineNanos - System.nanoTime()` before each `get(...)`.
- **Graceful partial results & deterministic merge:** If `POLICY` times out or `PRICING_TIER` throws `RejectedExecutionException`, still return `CATALOG` results sorted deterministically (`source`, then `key`) with `partialFailure = true` and explicit `warnings`!

### Natural Hinglish
Socho aapke restaurant mein 3 orders independent hain: Chai, Samosa, Chutney. Ek-ek karke banaoge toh 15 minute lagenge; 3 burners pe parallel banaoge toh 5 minute!
Par Java mein ek **bohot common senior-level bug** hai: log `CompletableFuture.supplyAsync(() -> callApi())` likh ke khush ho jaate hain — bina executor pass kiye! Woh blocking HTTP call **`ForkJoinPool.commonPool()`** pe jaata hai aur poore JVM ko hang kar deta hai!

Aaj ka golden rule:
1. Hamesha **dedicated bounded `ThreadPoolExecutor`** pass karo (fixed threads + bounded queue + `AbortPolicy`).
2. `RejectedExecutionException` ko gracefully handle karo (load shedding!).
3. **Ek shared deadline** lagao — har future pe alag se full timeout mat lagao.
4. Result **deterministic sort** karke merge karo — jo thread pehle finish hua uske order mein nahi, warna response har request pe random order mein aayega!

### Why & When to Use It (and When NOT to)
- **Use parallel fan-out/fan-in when:**
  - Two or more **independent, read-only** I/O calls (catalog, policy, pricing, RAG retrievers) dominate end-to-end latency.
  - Partial results are useful to the user when flagged clearly.
- **Do NOT use it when:**
  - Step B depends on Step A's output (use DAG waves on Day 69).
  - Operations mutate financial state or share non-thread-safe mutable context.
  - A local LLM on a single CPU laptop (`qwen3:4b`) is the target — fanning out 4 concurrent prompts to Ollama on 16 GB RAM CPU usually *slows* total throughput via thrashing!

---

## 2. Internals (Under the Hood)

1. **Why `ThreadPoolExecutor` + `ArrayBlockingQueue` + `AbortPolicy`?**
   - `Executors.newFixedThreadPool(n)` uses an **unbounded** `LinkedBlockingQueue` — under traffic spikes, tasks pile up until `OutOfMemoryError`!
   - Constructing `new ThreadPoolExecutor(core, max, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(queueCapacity), threadFactory, new ThreadPoolExecutor.AbortPolicy())` bounds **both** active threads and queued memory. When saturated, `execute()` throws `RejectedExecutionException` immediately so we degrade cleanly instead of crashing the JVM.
2. **Thread Naming for Instant Proof & Debugging:**
   Custom `ThreadFactory` names threads `agent-fanout-1`, `agent-fanout-2`, etc. (marked daemon so JVM shutdown never hangs), making it trivial in thread dumps and unit tests to prove `commonPool()` is untouched.
3. **Shared Deadline Accounting:**
   Record `long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlineMs)`. Before calling `future.get(waitNanos, TimeUnit.NANOSECONDS)`, compute `remaining = deadlineNanos - System.nanoTime()`. If `remaining <= 0` and `!future.isDone()`, cancel the future immediately (`future.cancel(true)`) and record `LookupStatus.TIMEOUT`!
4. **Deterministic Merge Order:**
   Completion order varies every run. After collecting all `SourceOutcome` objects, we sort `outcomes` by `LookupSource.name()` and sort merged `LookupItem` records by `source.name()` then `key` so tests, caches, and downstream LLM prompts receive identical byte-for-byte ordering.
5. **Spring Lifecycle Cleanup:**
   `@Bean(destroyMethod = "shutdown")` ensures Spring cleanly closes the executor on shutdown instead of leaking worker threads.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Req["POST /api/parallel/lookup (sku, customerTier)"] --> Agg["ParallelLookupAggregator (Shared Deadline: 800ms)"]
    Agg --> Pool["Bounded ThreadPoolExecutor (agent-fanout-*, Queue=8, AbortPolicy)"]
    Pool -->|"Task 1"| Cat["CatalogueLookupClient"]
    Pool -->|"Task 2"| Pol["PolicyLookupClient"]
    Pool -->|"Task 3"| Price["PricingLookupClient"]
    Pool -.->|"Queue full"| Rej["RejectedExecutionException -> LookupStatus.REJECTED"]
    Cat --> Join["Collect within remainingNanos (cancel(true) on timeout)"]
    Pol --> Join
    Price --> Join
    Rej --> Join
    Join --> Merge["Deterministic Sort (source, key) + Warnings"]
    Merge --> Resp["ParallelQueryResponse (partialFailure, mergedItems, sourceOutcomes)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/advanced/
└── parallel/                                   [NEW - Day 68]
    ├── ParallelExecutionProperties.java
    ├── BoundedExecutorConfig.java
    ├── ParallelModels.java
    ├── LookupClients.java
    ├── ParallelLookupAggregator.java
    └── ParallelLookupController.java
src/test/java/com/example/agentic/advanced/parallel/ [NEW - Day 68]
├── ParallelLookupAggregatorTest.java
└── ParallelLookupControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas
No new dependencies required — pure Java 17 `java.util.concurrent` + Spring Boot `3.5.16`.

### `src/main/resources/application.yml` (Delta)

```yaml
agentic:
  parallel:
    core-pool-size: 4
    max-pool-size: 4
    queue-capacity: 8
    deadline-ms: 800
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Properties & Bounded Executor (`ParallelExecutionProperties.java`, `BoundedExecutorConfig.java`)

```java
package com.example.agentic.advanced.parallel;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentic.parallel")
public record ParallelExecutionProperties(
        int corePoolSize,
        int maxPoolSize,
        int queueCapacity,
        long deadlineMs
) {
    public ParallelExecutionProperties {
        if (corePoolSize <= 0) {
            corePoolSize = 4;
        }
        if (maxPoolSize < corePoolSize) {
            maxPoolSize = corePoolSize;
        }
        if (queueCapacity <= 0) {
            queueCapacity = 8;
        }
        if (deadlineMs <= 0) {
            deadlineMs = 800;
        }
    }
}
```

```java
package com.example.agentic.advanced.parallel;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
@EnableConfigurationProperties(ParallelExecutionProperties.class)
public class BoundedExecutorConfig {

    @Bean(name = "agentFanoutExecutor", destroyMethod = "shutdown")
    public ExecutorService agentFanoutExecutor(ParallelExecutionProperties properties) {
        AtomicInteger counter = new AtomicInteger(1);
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "agent-fanout-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };

        return new ThreadPoolExecutor(
                properties.corePoolSize(),
                properties.maxPoolSize(),
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(properties.queueCapacity()),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }
}
```

### 5.2 Models (`ParallelModels.java`)

```java
package com.example.agentic.advanced.parallel;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

public final class ParallelModels {

    private ParallelModels() {
    }

    public enum LookupSource {
        CATALOG,
        POLICY,
        PRICING_TIER
    }

    public enum LookupStatus {
        SUCCEEDED,
        TIMEOUT,
        FAILED,
        REJECTED
    }

    public record ParallelQueryRequest(
            @NotBlank String sku,
            @NotBlank String customerTier
    ) {
    }

    public record LookupItem(
            LookupSource source,
            String key,
            String value
    ) {
    }

    public record SourceOutcome(
            LookupSource source,
            LookupStatus status,
            List<LookupItem> items,
            String warning,
            long durationMs
    ) {
        public SourceOutcome {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record ParallelQueryResponse(
            String sku,
            String customerTier,
            List<LookupItem> mergedItems,
            List<SourceOutcome> sourceOutcomes,
            boolean partialFailure,
            List<String> warnings,
            long totalDurationMs
    ) {
        public ParallelQueryResponse {
            mergedItems = List.copyOf(mergedItems);
            sourceOutcomes = List.copyOf(sourceOutcomes);
            warnings = List.copyOf(warnings);
        }
    }
}
```

### 5.3 Lookup Client Interfaces & Default Adapters (`LookupClients.java`)

```java
package com.example.agentic.advanced.parallel;

import com.example.agentic.advanced.parallel.ParallelModels.LookupItem;
import com.example.agentic.advanced.parallel.ParallelModels.LookupSource;
import org.springframework.stereotype.Component;

import java.util.List;

public final class LookupClients {

    private LookupClients() {
    }

    public interface CatalogueLookupClient {
        List<LookupItem> fetchCatalog(String sku);
    }

    public interface PolicyLookupClient {
        List<LookupItem> fetchPolicies(String sku);
    }

    public interface PricingLookupClient {
        List<LookupItem> fetchPricing(String sku, String customerTier);
    }

    @Component
    public static class InMemoryCatalogueLookupClient implements CatalogueLookupClient {
        @Override
        public List<LookupItem> fetchCatalog(String sku) {
            if ("RICE-BASMATI-25KG".equals(sku)) {
                return List.of(
                        new LookupItem(LookupSource.CATALOG, "name", "Basmati Rice 25kg Bag"),
                        new LookupItem(LookupSource.CATALOG, "hsn", "1006")
                );
            }
            return List.of(new LookupItem(LookupSource.CATALOG, "name", "Unknown SKU: " + sku));
        }
    }

    @Component
    public static class InMemoryPolicyLookupClient implements PolicyLookupClient {
        @Override
        public List<LookupItem> fetchPolicies(String sku) {
            return List.of(
                    new LookupItem(LookupSource.POLICY, "returnWindowDays", "7"),
                    new LookupItem(LookupSource.POLICY, "requiresSealedBag", "true")
            );
        }
    }

    @Component
    public static class InMemoryPricingLookupClient implements PricingLookupClient {
        @Override
        public List<LookupItem> fetchPricing(String sku, String customerTier) {
            String discount = "GOLD".equalsIgnoreCase(customerTier) ? "8%" : "2%";
            return List.of(
                    new LookupItem(LookupSource.PRICING_TIER, "tier", customerTier.toUpperCase()),
                    new LookupItem(LookupSource.PRICING_TIER, "discount", discount)
            );
        }
    }
}
```

### 5.4 Fan-Out / Fan-In Aggregator (`ParallelLookupAggregator.java`)

```java
package com.example.agentic.advanced.parallel;

import com.example.agentic.advanced.parallel.LookupClients.CatalogueLookupClient;
import com.example.agentic.advanced.parallel.LookupClients.PolicyLookupClient;
import com.example.agentic.advanced.parallel.LookupClients.PricingLookupClient;
import com.example.agentic.advanced.parallel.ParallelModels.LookupItem;
import com.example.agentic.advanced.parallel.ParallelModels.LookupSource;
import com.example.agentic.advanced.parallel.ParallelModels.LookupStatus;
import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryRequest;
import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryResponse;
import com.example.agentic.advanced.parallel.ParallelModels.SourceOutcome;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

@Service
public class ParallelLookupAggregator {

    private record SubmittedTask(
            LookupSource source,
            long startedNanos,
            CompletableFuture<List<LookupItem>> future,
            SourceOutcome immediateOutcome
    ) {
    }

    private final CatalogueLookupClient catalogueClient;
    private final PolicyLookupClient policyClient;
    private final PricingLookupClient pricingClient;
    private final ExecutorService executorService;
    private final long deadlineMs;

    public ParallelLookupAggregator(
            CatalogueLookupClient catalogueClient,
            PolicyLookupClient policyClient,
            PricingLookupClient pricingClient,
            @Qualifier("agentFanoutExecutor") ExecutorService executorService,
            ParallelExecutionProperties properties
    ) {
        this.catalogueClient = catalogueClient;
        this.policyClient = policyClient;
        this.pricingClient = pricingClient;
        this.executorService = executorService;
        this.deadlineMs = properties.deadlineMs();
    }

    public ParallelQueryResponse lookupAll(ParallelQueryRequest request) {
        long batchStartNanos = System.nanoTime();
        long deadlineNanos = batchStartNanos + TimeUnit.MILLISECONDS.toNanos(deadlineMs);

        List<SubmittedTask> tasks = List.of(
                submit(LookupSource.CATALOG, () -> catalogueClient.fetchCatalog(request.sku())),
                submit(LookupSource.POLICY, () -> policyClient.fetchPolicies(request.sku())),
                submit(LookupSource.PRICING_TIER, () -> pricingClient.fetchPricing(request.sku(), request.customerTier()))
        );

        List<SourceOutcome> outcomes = new ArrayList<>();
        for (SubmittedTask task : tasks) {
            if (task.immediateOutcome() != null) {
                outcomes.add(task.immediateOutcome());
                continue;
            }
            outcomes.add(awaitTask(task, deadlineNanos));
        }

        // Deterministic merge order: independent of which worker finished first.
        outcomes.sort(Comparator.comparing(outcome -> outcome.source().name()));

        List<LookupItem> mergedItems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean partialFailure = false;
        for (SourceOutcome outcome : outcomes) {
            if (outcome.status() == LookupStatus.SUCCEEDED) {
                mergedItems.addAll(outcome.items());
            } else {
                partialFailure = true;
                if (outcome.warning() != null) {
                    warnings.add(outcome.warning());
                }
            }
        }
        mergedItems.sort(Comparator
                .comparing((LookupItem item) -> item.source().name())
                .thenComparing(LookupItem::key));

        long totalDurationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - batchStartNanos);
        return new ParallelQueryResponse(
                request.sku(),
                request.customerTier(),
                mergedItems,
                outcomes,
                partialFailure,
                warnings,
                totalDurationMs
        );
    }

    private SubmittedTask submit(LookupSource source, Supplier<List<LookupItem>> call) {
        long startNanos = System.nanoTime();
        try {
            // ALWAYS pass the dedicated bounded executor; never use ForkJoinPool.commonPool()!
            CompletableFuture<List<LookupItem>> future = CompletableFuture.supplyAsync(call, executorService);
            return new SubmittedTask(source, startNanos, future, null);
        } catch (RejectedExecutionException ex) {
            SourceOutcome rejected = new SourceOutcome(
                    source,
                    LookupStatus.REJECTED,
                    List.of(),
                    source + " rejected: bounded executor pool and queue are saturated.",
                    0L
            );
            return new SubmittedTask(source, startNanos, null, rejected);
        }
    }

    private SourceOutcome awaitTask(SubmittedTask task, long deadlineNanos) {
        CompletableFuture<List<LookupItem>> future = task.future();
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0 && !future.isDone()) {
            future.cancel(true);
            return new SourceOutcome(
                    task.source(),
                    LookupStatus.TIMEOUT,
                    List.of(),
                    task.source() + " exceeded shared deadline of " + deadlineMs + "ms.",
                    elapsedMs(task.startedNanos())
            );
        }

        try {
            List<LookupItem> items = future.isDone()
                    ? future.get()
                    : future.get(remainingNanos, TimeUnit.NANOSECONDS);
            return new SourceOutcome(
                    task.source(),
                    LookupStatus.SUCCEEDED,
                    items,
                    null,
                    elapsedMs(task.startedNanos())
            );
        } catch (TimeoutException ex) {
            future.cancel(true);
            return new SourceOutcome(
                    task.source(),
                    LookupStatus.TIMEOUT,
                    List.of(),
                    task.source() + " timed out after shared deadline of " + deadlineMs + "ms.",
                    elapsedMs(task.startedNanos())
            );
        } catch (ExecutionException ex) {
            String message = ex.getCause() == null ? ex.getMessage() : ex.getCause().getMessage();
            return new SourceOutcome(
                    task.source(),
                    LookupStatus.FAILED,
                    List.of(),
                    task.source() + " failed: " + message,
                    elapsedMs(task.startedNanos())
            );
        } catch (InterruptedException ex) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            return new SourceOutcome(
                    task.source(),
                    LookupStatus.FAILED,
                    List.of(),
                    task.source() + " interrupted while waiting for result.",
                    elapsedMs(task.startedNanos())
            );
        }
    }

    private long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }
}
```

### 5.5 REST Controller (`ParallelLookupController.java`)

```java
package com.example.agentic.advanced.parallel;

import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryRequest;
import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/parallel")
public class ParallelLookupController {

    private final ParallelLookupAggregator aggregator;

    public ParallelLookupController(ParallelLookupAggregator aggregator) {
        this.aggregator = aggregator;
    }

    @PostMapping("/lookup")
    public ParallelQueryResponse lookup(@Valid @RequestBody ParallelQueryRequest request) {
        return aggregator.lookupAll(request);
    }
}
```

---

## 6. Windows Commands

### Command Prompt (CMD)
```bat
mvn test -Dtest=ParallelLookupAggregatorTest,ParallelLookupControllerTest
mvn spring-boot:run -Dspring-boot.run.profiles=stub
curl.exe -X POST http://localhost:8080/api/parallel/lookup -H "Content-Type: application/json" -d "{\"sku\":\"RICE-BASMATI-25KG\",\"customerTier\":\"GOLD\"}"
```

### PowerShell
```powershell
mvn test "-Dtest=ParallelLookupAggregatorTest,ParallelLookupControllerTest"
$body = @{ sku = "RICE-BASMATI-25KG"; customerTier = "GOLD" } | ConvertTo-Json
curl.exe -X POST "http://localhost:8080/api/parallel/lookup" -H "Content-Type: application/json" -d $body
```

---

## 7. Expected Output

```json
{
  "sku": "RICE-BASMATI-25KG",
  "customerTier": "GOLD",
  "mergedItems": [
    { "source": "CATALOG", "key": "hsn", "value": "1006" },
    { "source": "CATALOG", "key": "name", "value": "Basmati Rice 25kg Bag" },
    { "source": "POLICY", "key": "requiresSealedBag", "value": "true" },
    { "source": "POLICY", "key": "returnWindowDays", "value": "7" },
    { "source": "PRICING_TIER", "key": "discount", "value": "8%" },
    { "source": "PRICING_TIER", "key": "tier", "value": "GOLD" }
  ],
  "sourceOutcomes": [
    { "source": "CATALOG", "status": "SUCCEEDED", "items": [ { "source": "CATALOG", "key": "name", "value": "Basmati Rice 25kg Bag" }, { "source": "CATALOG", "key": "hsn", "value": "1006" } ], "warning": null, "durationMs": 2 },
    { "source": "POLICY", "status": "SUCCEEDED", "items": [ { "source": "POLICY", "key": "returnWindowDays", "value": "7" }, { "source": "POLICY", "key": "requiresSealedBag", "value": "true" } ], "warning": null, "durationMs": 2 },
    { "source": "PRICING_TIER", "status": "SUCCEEDED", "items": [ { "source": "PRICING_TIER", "key": "tier", "value": "GOLD" }, { "source": "PRICING_TIER", "key": "discount", "value": "8%" } ], "warning": null, "durationMs": 1 }
  ],
  "partialFailure": false,
  "warnings": [],
  "totalDurationMs": 5
}
```

When `POLICY` exceeds the deadline, `partialFailure` becomes `true`, `CATALOG` and `PRICING_TIER` are still returned sorted, and `warnings` contains `"POLICY timed out after shared deadline of 250ms."`.

---

## 8. Tests

### `ParallelLookupAggregatorTest.java`

```java
package com.example.agentic.advanced.parallel;

import com.example.agentic.advanced.parallel.ParallelModels.LookupItem;
import com.example.agentic.advanced.parallel.ParallelModels.LookupSource;
import com.example.agentic.advanced.parallel.ParallelModels.LookupStatus;
import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryRequest;
import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParallelLookupAggregatorTest {

    @Test
    void mergesDeterministicallyAndRunsOnDedicatedPoolNotCommonPool() {
        ParallelExecutionProperties props = new ParallelExecutionProperties(3, 3, 4, 800);
        ExecutorService executor = new BoundedExecutorConfig().agentFanoutExecutor(props);
        AtomicReference<String> observedThread = new AtomicReference<>();

        try {
            ParallelLookupAggregator aggregator = new ParallelLookupAggregator(
                    sku -> {
                        observedThread.set(Thread.currentThread().getName());
                        sleepQuietly(60);
                        return List.of(
                                new LookupItem(LookupSource.CATALOG, "zKey", "z"),
                                new LookupItem(LookupSource.CATALOG, "aKey", "a")
                        );
                    },
                    sku -> List.of(new LookupItem(LookupSource.POLICY, "returnWindowDays", "7")),
                    (sku, tier) -> List.of(new LookupItem(LookupSource.PRICING_TIER, "discount", "8%")),
                    executor,
                    props
            );

            ParallelQueryResponse response = aggregator.lookupAll(new ParallelQueryRequest("RICE-BASMATI-25KG", "GOLD"));

            assertFalse(response.partialFailure());
            assertTrue(observedThread.get().startsWith("agent-fanout-"));
            assertFalse(observedThread.get().contains("commonPool"));
            assertEquals("aKey", response.mergedItems().get(0).key());
            assertEquals("zKey", response.mergedItems().get(1).key());
            assertEquals(LookupSource.POLICY, response.mergedItems().get(2).source());
            assertEquals(LookupSource.PRICING_TIER, response.mergedItems().get(3).source());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void returnsPartialResultsAndWarningWhenSlowSourceExceedsSharedDeadline() {
        ParallelExecutionProperties props = new ParallelExecutionProperties(3, 3, 4, 200);
        ExecutorService executor = new BoundedExecutorConfig().agentFanoutExecutor(props);

        try {
            ParallelLookupAggregator aggregator = new ParallelLookupAggregator(
                    sku -> List.of(new LookupItem(LookupSource.CATALOG, "name", "Basmati Rice")),
                    sku -> {
                        sleepQuietly(700);
                        return List.of(new LookupItem(LookupSource.POLICY, "returnWindowDays", "7"));
                    },
                    (sku, tier) -> List.of(new LookupItem(LookupSource.PRICING_TIER, "discount", "5%")),
                    executor,
                    props
            );

            ParallelQueryResponse response = aggregator.lookupAll(new ParallelQueryRequest("RICE-BASMATI-25KG", "SILVER"));

            assertTrue(response.partialFailure());
            assertEquals(2, response.mergedItems().size());
            assertTrue(response.warnings().stream().anyMatch(w -> w.contains("POLICY")));
            assertTrue(response.totalDurationMs() < 550);
            assertEquals(LookupStatus.TIMEOUT, response.sourceOutcomes().get(1).status());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void handlesRejectedExecutionExceptionCleanlyWhenExecutorSaturated() {
        ExecutorService rejectingExecutor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1),
                new ThreadPoolExecutor.AbortPolicy()
        ) {
            @Override
            public void execute(Runnable command) {
                throw new RejectedExecutionException("Simulated saturation");
            }
        };

        try {
            ParallelLookupAggregator aggregator = new ParallelLookupAggregator(
                    sku -> List.of(new LookupItem(LookupSource.CATALOG, "name", "Rice")),
                    sku -> List.of(new LookupItem(LookupSource.POLICY, "returnWindowDays", "7")),
                    (sku, tier) -> List.of(new LookupItem(LookupSource.PRICING_TIER, "discount", "2%")),
                    rejectingExecutor,
                    new ParallelExecutionProperties(1, 1, 1, 500)
            );

            ParallelQueryResponse response = aggregator.lookupAll(new ParallelQueryRequest("RICE-BASMATI-25KG", "STANDARD"));

            assertTrue(response.partialFailure());
            assertTrue(response.mergedItems().isEmpty());
            assertEquals(3, response.warnings().size());
            assertTrue(response.sourceOutcomes().stream().allMatch(o -> o.status() == LookupStatus.REJECTED));
        } finally {
            rejectingExecutor.shutdownNow();
        }
    }

    @Test
    void isolatesSingleSourceFailureWithoutDroppingHealthySources() {
        ParallelExecutionProperties props = new ParallelExecutionProperties(3, 3, 4, 800);
        ExecutorService executor = new BoundedExecutorConfig().agentFanoutExecutor(props);

        try {
            ParallelLookupAggregator aggregator = new ParallelLookupAggregator(
                    sku -> List.of(new LookupItem(LookupSource.CATALOG, "name", "Sugar 50kg")),
                    sku -> List.of(new LookupItem(LookupSource.POLICY, "returnWindowDays", "3")),
                    (sku, tier) -> {
                        throw new IllegalStateException("Pricing ERP returned 503");
                    },
                    executor,
                    props
            );

            ParallelQueryResponse response = aggregator.lookupAll(new ParallelQueryRequest("SUGAR-WHITE-50KG", "GOLD"));

            assertTrue(response.partialFailure());
            assertEquals(2, response.mergedItems().size());
            assertEquals(LookupStatus.FAILED, response.sourceOutcomes().get(2).status());
            assertTrue(response.warnings().get(0).contains("503"));
        } finally {
            executor.shutdownNow();
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
```

### `ParallelLookupControllerTest.java`

```java
package com.example.agentic.advanced.parallel;

import com.example.agentic.advanced.parallel.ParallelModels.ParallelQueryResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ParallelLookupController.class)
class ParallelLookupControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ParallelLookupAggregator aggregator;

    @Test
    void returnsAggregatedResponseForValidRequest() throws Exception {
        when(aggregator.lookupAll(any())).thenReturn(new ParallelQueryResponse(
                "RICE-BASMATI-25KG", "GOLD", List.of(), List.of(), false, List.of(), 12L
        ));

        mockMvc.perform(post("/api/parallel/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"RICE-BASMATI-25KG\",\"customerTier\":\"GOLD\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sku").value("RICE-BASMATI-25KG"))
                .andExpect(jsonPath("$.partialFailure").value(false));
    }

    @Test
    void rejectsBlankSku() throws Exception {
        mockMvc.perform(post("/api/parallel/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"\",\"customerTier\":\"GOLD\"}"))
                .andExpect(status().isBadRequest());
    }
}
```

---

## 9. Common Errors & Debugging

1. **Application freezes during traffic spikes when using `CompletableFuture.supplyAsync(fn)`.**
   - **Cause:** Omitting the `Executor` runs blocking I/O on `ForkJoinPool.commonPool()`, starving parallel streams and other futures JVM-wide.
   - **Fix:** Always inject a dedicated bounded `ThreadPoolExecutor` (`@Qualifier("agentFanoutExecutor")`).
2. **Total latency is `3 * deadlineMs` instead of `1 * deadlineMs`.**
   - **Cause:** Calling `future.get(deadlineMs, MILLISECONDS)` separately for each task.
   - **Fix:** Track one `deadlineNanos` timestamp before fan-out and wait only `remainingNanos`.
3. **Timed-out worker threads keep piling up and exhaust connections.**
   - **Cause:** Forgetting `future.cancel(true)` on `TimeoutException` and missing HTTP client socket timeouts.
   - **Fix:** Always call `future.cancel(true)` AND configure read timeouts on underlying HTTP clients (interrupt alone cannot abort uninterruptible blocking sockets!).
4. **Flaky snapshot tests because JSON list order changes every run.**
   - **Cause:** Adding items into `mergedItems` in completion order (`CompletableFuture.anyOf` or race callbacks).
   - **Fix:** Sort both `sourceOutcomes` and `mergedItems` deterministically by `(source, key)`.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Day 68) | Production |
| :--- | :--- | :--- |
| **Queue & Pool Sizing** | Fixed 4 threads, queue 8 | Tuned via load tests per downstream SLA; Micrometer metrics on pool active/queue/rejected |
| **Cancellation** | `future.cancel(true)` | Paired with strict `RestClient` connect/read timeouts + Resilience4j bulkhead |
| **Backpressure** | `AbortPolicy` → `REJECTED` outcome | Shed load early + HTTP 429/503 if *critical* lookup is rejected |
| **Observability** | `durationMs` per source | Propagate MDC / OpenTelemetry trace context via a `TaskDecorator` |

**Tied to the 12 Engineering Rules:**
- **Rule 6:** Hard shared deadline + bounded pool + bounded queue prevent runaway thread/time consumption.
- **Rule 9:** Partial failure returns healthy verified sources plus explicit warnings instead of blank errors or made-up guesses.
- **Rule 11:** Clearly separates simulated in-memory lookup clients from production HTTP clients with real socket timeouts.

---

## 11. Real-World Example

A B2B ordering assistant answers *"Quote 25kg Basmati Rice for GOLD tier."* It fans out in parallel to the Catalog service (180 ms), Policy service (220 ms), and Pricing ERP (250 ms). Total wall time is ~255 ms instead of ~650 ms. When the Policy service stalls during month-end batch jobs, the aggregator cancels it at 800 ms, returns authoritative Catalog + Pricing data sorted cleanly, and warns the buyer *"Return policy could not be verified — please confirm before checkout."*

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Why `ForkJoinPool.commonPool()` is dangerous for blocking I/O.
2. **10 min — Architecture:** Draw fan-out, shared `deadlineNanos`, and deterministic fan-in.
3. **40 min — Coding:** Build `BoundedExecutorConfig` and `ParallelLookupAggregator`.
4. **15 min — Testing:** Verify pool thread naming, shared deadline timeout, failure isolation, and `RejectedExecutionException`.
5. **10 min — Notes:** Note the difference between `AbortPolicy` and `CallerRunsPolicy` under latency SLAs.

### Assignment
- Add a Micrometer counter or `AtomicLong rejectedCount` inside `ParallelLookupAggregator` and log how many requests shed load during a simulated burst of 20 simultaneous calls.
- Change one client to sleep 50 ms and another 150 ms; assert total latency stays under 250 ms (proving real concurrency).

### Definition of Done
- [ ] Dedicated bounded `ThreadPoolExecutor` with `AbortPolicy` and `destroyMethod = "shutdown"` is wired.
- [ ] Zero calls use `ForkJoinPool.commonPool()`.
- [ ] Shared deadline cancels slow futures and returns partial results with `partialFailure = true`.
- [ ] `RejectedExecutionException` produces `LookupStatus.REJECTED` instead of HTTP 500.
- [ ] Merged items and source outcomes are always sorted deterministically.

---

## 13. Interview Questions

1. **Why must you never run blocking HTTP or DB calls on `ForkJoinPool.commonPool()`?**
   *It is sized to CPU cores minus one and shared across the entire JVM; blocking I/O exhausts those threads and starves unrelated parallel streams and `CompletableFuture` chains.*
2. **Why is `Executors.newFixedThreadPool(n)` still risky in high-traffic backend services?**
   *It creates an unbounded `LinkedBlockingQueue`, so slow downstreams cause unbounded memory growth and eventually `OutOfMemoryError`.*
3. **How do you prevent `3 * timeout` latency during a 3-way fan-out?**
   *Compute one shared `deadlineNanos = System.nanoTime() + budget` before launching tasks and pass `remainingNanos` to each `future.get(...)`.*
4. **Does `future.cancel(true)` always stop an underlying blocking HTTP call?**
   *No — it only sets the interrupt flag. Always pair it with explicit HTTP client connect and read timeouts.*
5. **Why merge parallel results in a deterministic sort order?**
   *Deterministic ordering prevents flaky tests, ensures stable cache keys and UI rendering, and keeps downstream LLM prompts reproducible.*
