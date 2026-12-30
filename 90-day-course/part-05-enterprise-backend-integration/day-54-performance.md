# Day 54 — Performance Engineering: Latency, TTFT, HikariCP, Bounded Concurrency, and Token Budgets

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 54 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| HikariCP \| Maven |
| **Deliverable** | `LatencyTracker` (`p50`/`p95`/`p99`, TTFT, tokens/sec), `TokenBudgetGuard`, `BoundedInferenceExecutor` (`Semaphore` + bounded `ThreadPoolExecutor` + queue depth metrics), HikariCP sizing YAML, PowerShell load-test script, and baseline measurement report template |
| **Navigation** | [← Prev: Day 53](./day-53-secrets-and-sensitive-data.md) · [Index](../README.md) · [Next: Day 55 →](./day-55-cost-and-resource-optimization.md) |

---

## 1. Concept

Normal REST APIs respond in 15–80 ms. Local or hosted LLMs respond in **500 ms to 15,000 ms** and consume gigabytes of RAM/VRAM per concurrent decode slot! If you deploy an AI backend with default Tomcat threads (200), default HikariCP connections (10), and unbounded prompts, twenty concurrent users will stall the entire service.

Six metrics govern AI backend performance:
1. **TTFT (Time-To-First-Token):** How long the user waits before seeing the first word in streaming UX (target: <800 ms hosted, <2–3 s on CPU laptop `qwen3:4b`).
2. **End-to-end latency (`p50`, `p95`, `p99`):** Averages hide tail pain! Track `p95` and `p99` separately for DB calls vs LLM calls.
3. **Throughput (req/sec & tokens/sec):** `completionTokens / (totalLatencyMs / 1000.0)` measures real decode speed.
4. **HikariCP connection pool sizing:** Keep DB pools compact (`maximum-pool-size: 10` on small Postgres) and keep LLM calls *outside* DB transactions (Day 51).
5. **Bounded concurrency (`Semaphore` + `ThreadPoolExecutor`) & queue depth:** Cap simultaneous LLM calls to what Ollama/GPU can actually serve (e.g., 2–4 slots on a laptop, 8–32 on a GPU cluster). Fail fast (`429 Too Many Requests`) rather than building infinite queues.
6. **Token budgets:** Reject or trim oversized prompts *before* inference so one 50,000-character paste doesn't monopolize the model for a full minute.

**Hinglish intuition:** *Agar aapki dukan (Ollama CPU) ek time pe sirf 2 customers ko chai pila sakti hai, toh 200 customers ko andar ghusa ke bheed lagana bekaar hai — usse sab slow ho jayenge! `Semaphore(2)` gate pe rakho, queue depth measure karo, `TokenBudgetGuard` se bade prompts trim/reject karo, aur `LatencyTracker` se TTFT aur `p95` naapo — andaza lagane se nahi, numbers se optimize karo!*

---

## 2. Internals (Under the Hood)

1. **Bounded ring buffer for percentiles:** Storing every request latency forever in an `ArrayList` causes an `OutOfMemoryError` over days of traffic. `LatencyTracker` stores the most recent `N` samples (e.g., `1,000`) in a circular buffer so memory stays fixed (`O(N)`) while computing exact rolling `p50`, `p95`, and `p99`.
2. **Why `Semaphore` + `ThreadPoolExecutor` together?**
   - `Semaphore.tryAcquire(waitMs, MILLISECONDS)` applies **fast admission control** on the HTTP thread before enqueuing work, exposing exact rejection counts.
   - `ThreadPoolExecutor` caps actual worker threads and queue depth (`queue.size()`), preventing CPU thrashing from dozens of simultaneous Ollama connections.
3. **Java 17 note:** We use explicit `Semaphore` + `ThreadPoolExecutor` (platform threads), matching our JDK 17 LTS target — zero Java 21 virtual threads required.
4. **Approximate token budgeting without slow tokenizer IPC:** A safe conservative heuristic (`chars / 3` or whitespace-weighted check) catches runaway prompts in <0.1 ms before calling Ollama's tokenizer. Calibrate the factor against real `prompt_eval_count` responses from `qwen3:4b`.
5. **HikariCP formula:** A reliable PostgreSQL starting rule is `connections ≈ (CPU cores * 2) + effective_spindle_count` — typically `10–20` per pod, *never* `200`, because extra connections cause lock contention and context-switching overhead inside PostgreSQL.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Load Test / Users"] --> Budget["TokenBudgetGuard (maxPromptTokens)"]
    Budget -->|"Over Budget"| E400["400 / 413 Prompt Too Large"]
    Budget -->|"OK"| Gate["BoundedInferenceExecutor (Semaphore + Bounded Queue)"]
    Gate -->|"Wait Timeout"| E429["429 Too Many Requests"]
    Gate -->|"Permit Acquired"| LLM["Inference Call (qwen3:4b or Stub)"]
    LLM --> Tracker["LatencyTracker (TTFT, Total, p50/p95/p99, tok/s)"]
    Tracker --> Metrics["GET /api/v1/perf/metrics"]
```

### Package Tree Diff (`com.example.agentic.perf`)

```text
src/main/java/com/example/agentic/perf/
├── service/
│   ├── TokenBudgetGuard.java
│   ├── LatencyTracker.java
│   ├── BoundedInferenceExecutor.java
│   └── ConcurrencyLimitExceededException.java
└── api/
    ├── PerfController.java
    └── PerfExceptionHandler.java
```

---

## 4. Dependencies & Configuration

Uses the base Spring Boot `3.5.16` starter (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-test`).

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-performance
  datasource:
    hikari:
      pool-name: agentic-hikari-pool
      maximum-pool-size: 10
      minimum-idle: 2
      connection-timeout: 3000
      idle-timeout: 300000
      leak-detection-threshold: 5000

server:
  tomcat:
    threads:
      max: 50
    accept-count: 100

app:
  perf:
    max-concurrent-llm: 2
    queue-capacity: 8
    acquire-timeout-ms: 500
    max-prompt-tokens: 1500
    max-completion-tokens: 512
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `service/TokenBudgetGuard.java`

```java
package com.example.agentic.perf.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TokenBudgetGuard {

    private final int maxPromptTokens;
    private final int maxCompletionTokens;

    public TokenBudgetGuard(
            @Value("${app.perf.max-prompt-tokens:1500}") int maxPromptTokens,
            @Value("${app.perf.max-completion-tokens:512}") int maxCompletionTokens
    ) {
        this.maxPromptTokens = maxPromptTokens;
        this.maxCompletionTokens = maxCompletionTokens;
    }

    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        // Conservative heuristic (~3 chars per token) to reject huge inputs in sub-millisecond time
        return (int) Math.ceil(text.length() / 3.0);
    }

    public int validateAndClampCompletionBudget(String prompt, Integer requestedMaxCompletionTokens) {
        int estimatedPrompt = estimateTokens(prompt);
        if (estimatedPrompt > maxPromptTokens) {
            throw new IllegalArgumentException(
                    "Prompt exceeds token budget: estimated=" + estimatedPrompt + ", max=" + maxPromptTokens);
        }
        int requested = requestedMaxCompletionTokens == null ? maxCompletionTokens : requestedMaxCompletionTokens;
        if (requested < 1) {
            throw new IllegalArgumentException("requestedMaxCompletionTokens must be >= 1");
        }
        return Math.min(requested, maxCompletionTokens);
    }
}
```

### `service/LatencyTracker.java`

```java
package com.example.agentic.perf.service;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

@Component
public class LatencyTracker {

    private static final int WINDOW_SIZE = 1000;

    private final long[] totalLatencyRing = new long[WINDOW_SIZE];
    private final long[] ttftRing = new long[WINDOW_SIZE];
    private final AtomicInteger writeIndex = new AtomicInteger(0);
    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong rejectedRequests = new AtomicLong(0);
    private final AtomicLong totalCompletionTokens = new AtomicLong(0);
    private final AtomicLong totalDurationMs = new AtomicLong(0);

    public synchronized void recordSuccess(long ttftMs, long totalMs, int completionTokens) {
        int idx = Math.floorMod(writeIndex.getAndIncrement(), WINDOW_SIZE);
        ttftRing[idx] = Math.max(0L, ttftMs);
        totalLatencyRing[idx] = Math.max(0L, totalMs);
        totalRequests.incrementAndGet();
        totalCompletionTokens.addAndGet(Math.max(0, completionTokens));
        totalDurationMs.addAndGet(Math.max(1L, totalMs));
    }

    public void recordRejection() {
        rejectedRequests.incrementAndGet();
    }

    public synchronized PerfSnapshot snapshot(int inFlight, int queueDepth) {
        int sampleCount = (int) Math.min(totalRequests.get(), WINDOW_SIZE);
        double tokensPerSec = totalDurationMs.get() == 0
                ? 0.0
                : (totalCompletionTokens.get() * 1000.0) / totalDurationMs.get();

        if (sampleCount == 0) {
            return new PerfSnapshot(0, rejectedRequests.get(), inFlight, queueDepth, 0, 0, 0, 0, 0.0);
        }

        long[] latencyCopy = Arrays.copyOf(totalLatencyRing, sampleCount);
        long[] ttftCopy = Arrays.copyOf(ttftRing, sampleCount);
        Arrays.sort(latencyCopy);
        Arrays.sort(ttftCopy);

        return new PerfSnapshot(
                totalRequests.get(),
                rejectedRequests.get(),
                inFlight,
                queueDepth,
                percentile(latencyCopy, 50),
                percentile(latencyCopy, 95),
                percentile(latencyCopy, 99),
                percentile(ttftCopy, 95),
                roundTwo(tokensPerSec)
        );
    }

    private long percentile(long[] sorted, int pct) {
        int index = (int) Math.ceil((pct / 100.0) * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }

    private double roundTwo(double val) {
        return Math.round(val * 100.0) / 100.0;
    }

    public record PerfSnapshot(
            long completedRequests,
            long rejectedRequests,
            int inFlight,
            int queueDepth,
            long p50LatencyMs,
            long p95LatencyMs,
            long p99LatencyMs,
            long p95TtftMs,
            double tokensPerSec
    ) {
    }
}
```

### `service/ConcurrencyLimitExceededException.java`

```java
package com.example.agentic.perf.service;

public class ConcurrencyLimitExceededException extends RuntimeException {

    public ConcurrencyLimitExceededException(String message) {
        super(message);
    }
}
```

### `service/BoundedInferenceExecutor.java`

```java
package com.example.agentic.perf.service;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BoundedInferenceExecutor {

    private final Semaphore semaphore;
    private final ThreadPoolExecutor executor;
    private final long acquireTimeoutMs;
    private final LatencyTracker latencyTracker;
    private final AtomicInteger inFlight = new AtomicInteger(0);

    public BoundedInferenceExecutor(
            LatencyTracker latencyTracker,
            @Value("${app.perf.max-concurrent-llm:2}") int maxConcurrent,
            @Value("${app.perf.queue-capacity:8}") int queueCapacity,
            @Value("${app.perf.acquire-timeout-ms:500}") long acquireTimeoutMs
    ) {
        this.latencyTracker = latencyTracker;
        this.semaphore = new Semaphore(maxConcurrent, true);
        this.acquireTimeoutMs = acquireTimeoutMs;
        this.executor = new ThreadPoolExecutor(
                maxConcurrent,
                maxConcurrent,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                r -> {
                    Thread t = new Thread(r);
                    t.setName("llm-infer-" + t.getId());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public <T> T executeBounded(Supplier<T> task) {
        boolean acquired = false;
        try {
            acquired = semaphore.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS);
            if (!acquired) {
                latencyTracker.recordRejection();
                throw new ConcurrencyLimitExceededException("LLM concurrency limit reached; retry shortly");
            }
            inFlight.incrementAndGet();
            Future<T> future = executor.submit(task::get);
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Inference interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("Inference failed", cause);
        } finally {
            if (acquired) {
                inFlight.decrementAndGet();
                semaphore.release();
            }
        }
    }

    public int getInFlight() {
        return inFlight.get();
    }

    public int getQueueDepth() {
        return executor.getQueue().size();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }
}
```

### `api/PerfController.java` and `api/PerfExceptionHandler.java`

```java
package com.example.agentic.perf.api;

import com.example.agentic.perf.service.BoundedInferenceExecutor;
import com.example.agentic.perf.service.LatencyTracker;
import com.example.agentic.perf.service.LatencyTracker.PerfSnapshot;
import com.example.agentic.perf.service.TokenBudgetGuard;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/perf")
public class PerfController {

    private final TokenBudgetGuard budgetGuard;
    private final BoundedInferenceExecutor executor;
    private final LatencyTracker tracker;

    public PerfController(
            TokenBudgetGuard budgetGuard,
            BoundedInferenceExecutor executor,
            LatencyTracker tracker
    ) {
        this.budgetGuard = budgetGuard;
        this.executor = executor;
        this.tracker = tracker;
    }

    @PostMapping("/infer-demo")
    public InferDemoResponse infer(@Valid @RequestBody InferDemoRequest request) {
        int clampedMaxTokens = budgetGuard.validateAndClampCompletionBudget(
                request.prompt(), request.maxCompletionTokens());
        int promptTokens = budgetGuard.estimateTokens(request.prompt());

        return executor.executeBounded(() -> {
            long startNanos = System.nanoTime();
            // Simulate TTFT + streaming decode (replace with real Ollama streaming client)
            sleepMillis(60L);
            long ttftMs = (System.nanoTime() - startNanos) / 1_000_000L;
            sleepMillis(90L);
            long totalMs = (System.nanoTime() - startNanos) / 1_000_000L;
            int completionTokens = Math.min(32, clampedMaxTokens);
            tracker.recordSuccess(ttftMs, totalMs, completionTokens);
            return new InferDemoResponse("Simulated response", promptTokens, completionTokens, ttftMs, totalMs);
        });
    }

    @GetMapping("/metrics")
    public PerfSnapshot metrics() {
        return tracker.snapshot(executor.getInFlight(), executor.getQueueDepth());
    }

    private void sleepMillis(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Simulated inference interrupted", ex);
        }
    }

    public record InferDemoRequest(@NotBlank String prompt, Integer maxCompletionTokens) {
    }

    public record InferDemoResponse(
            String content,
            int estimatedPromptTokens,
            int completionTokens,
            long ttftMs,
            long totalLatencyMs
    ) {
    }
}
```

```java
package com.example.agentic.perf.api;

import com.example.agentic.perf.service.ConcurrencyLimitExceededException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class PerfExceptionHandler {

    @ExceptionHandler(ConcurrencyLimitExceededException.class)
    public ProblemDetail handleLimit(ConcurrencyLimitExceededException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage());
        detail.setTitle("Inference Bulkhead Saturated");
        return detail;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleBudget(IllegalArgumentException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setTitle("Token Budget Exceeded");
        return detail;
    }
}
```

---

## 6. Windows Commands (PowerShell Load-Test Loop)

```powershell
# Run 20 sequential baseline requests and print elapsed ms per request
1..20 | ForEach-Object {
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $resp = curl.exe -s -X POST "http://localhost:8080/api/v1/perf/infer-demo" -H "Content-Type: application/json" -d "{\"prompt\":\"Summarize order QTY 50\",\"maxCompletionTokens\":64}"
    $sw.Stop()
    Write-Output "Req $_ : $($sw.ElapsedMilliseconds) ms -> $resp"
}

# Fetch rolling percentile metrics
curl.exe -s "http://localhost:8080/api/v1/perf/metrics"
```

---

## 7. Expected Output & Baseline Measurement Report Table

`GET /api/v1/perf/metrics` after 20 demo requests:
```json
{
  "completedRequests": 20,
  "rejectedRequests": 0,
  "inFlight": 0,
  "queueDepth": 0,
  "p50LatencyMs": 152,
  "p95LatencyMs": 159,
  "p99LatencyMs": 161,
  "p95TtftMs": 63,
  "tokensPerSec": 210.53
}
```

### Baseline Measurement Report Template (Fill with Your Real Laptop Numbers)

| Scenario | Concurrency | p50 Total (ms) | p95 Total (ms) | p95 TTFT (ms) | Tokens/sec | Rejected (`429`) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| Demo stub (20 req sequential) | 1 | ~152 | ~159 | ~63 | ~210 | 0 |
| Local `qwen3:4b` CPU (fill after run) | 1 | `TBD` | `TBD` | `TBD` | `TBD` | `TBD` |
| Local `qwen3:4b` CPU burst (fill after run) | 4 | `TBD` | `TBD` | `TBD` | `TBD` | `TBD` |

---

## 8. Tests

### `PerformanceControlsTest.java`

```java
package com.example.agentic.perf.service;

import com.example.agentic.perf.service.LatencyTracker.PerfSnapshot;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PerformanceControlsTest {

    @Test
    void computesPercentilesAndTokensPerSecondAccurately() {
        LatencyTracker tracker = new LatencyTracker();
        for (int i = 1; i <= 100; i++) {
            tracker.recordSuccess(i, i * 10L, 10);
        }

        PerfSnapshot snap = tracker.snapshot(1, 2);

        assertThat(snap.completedRequests()).isEqualTo(100);
        assertThat(snap.p50LatencyMs()).isEqualTo(500);
        assertThat(snap.p95LatencyMs()).isEqualTo(950);
        assertThat(snap.p99LatencyMs()).isEqualTo(990);
        assertThat(snap.p95TtftMs()).isEqualTo(95);
        assertThat(snap.inFlight()).isEqualTo(1);
        assertThat(snap.queueDepth()).isEqualTo(2);
        assertThat(snap.tokensPerSec()).isGreaterThan(0.0);
    }

    @Test
    void tokenBudgetGuardRejectsOversizedPromptAndClampsCompletion() {
        TokenBudgetGuard guard = new TokenBudgetGuard(100, 256);

        assertThat(guard.validateAndClampCompletionBudget("short prompt", 999)).isEqualTo(256);
        assertThatThrownBy(() -> guard.validateAndClampCompletionBudget("a".repeat(400), 64))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("token budget");
    }

    @Test
    void boundedExecutorRejectsExcessConcurrentCallWithException() throws Exception {
        LatencyTracker tracker = new LatencyTracker();
        BoundedInferenceExecutor bounded = new BoundedInferenceExecutor(tracker, 1, 1, 50);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService callers = Executors.newSingleThreadExecutor();
        try {
            Future<String> holding = callers.submit(() -> bounded.executeBounded(() -> {
                started.countDown();
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "done";
            }));

            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> bounded.executeBounded(() -> "second"))
                    .isInstanceOf(ConcurrencyLimitExceededException.class);
            assertThat(tracker.snapshot(0, 0).rejectedRequests()).isEqualTo(1);

            release.countDown();
            assertThat(holding.get(2, TimeUnit.SECONDS)).isEqualTo("done");
        } finally {
            callers.shutdownNow();
            bounded.shutdown();
        }
    }
}
```

---

## 9. Common Errors & Debugging

1. **Optimizing blind using averages instead of `p95`/`p99`:**  
   Average latency hides cold-start model loads and GC pauses. Track `p95` and `p99` in rolling windows (or Micrometer histograms in Prometheus).
2. **Oversizing HikariCP to `maximum-pool-size: 200`:**  
   More DB connections than CPU/I/O capacity thrash PostgreSQL. Keep pools small (`10–20`) and never hold connections during LLM calls.
3. **Allowing unbounded `max_tokens` / `num_predict`:**  
   One runaway generation eats 2,000+ decode tokens and stalls every other user waiting on Ollama. Always clamp `maxCompletionTokens` server-side.
4. **Forgetting to shut down `ThreadPoolExecutor` cleanly:**  
   Missing `@PreDestroy shutdown()` leaks non-daemon worker threads during rolling deployments.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 54 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Metrics sink | In-memory rolling ring `LatencyTracker` | Export Micrometer `Timer` percentiles + `Gauge`s to Prometheus/Grafana |
| TTFT measurement | Simulated split delay | Measure exact elapsed time to first SSE chunk from Ollama / hosted provider |
| Concurrency cap | Per-pod `Semaphore(2)` | Align replica count × semaphore permits with GPU/vLLM/Ollama capacity |
| Backpressure | `429 Too Many Requests` | Add `Retry-After` header and route slow non-interactive jobs to Day 50 async queue |

**Engineering rules applied today:**
- **Rule 6 (Bound budgets & concurrency):** Hard caps on `maxPromptTokens`, `maxCompletionTokens`, concurrent LLM permits, and queue capacity.
- **Rule 10 (Measure tokens & latency):** Rolling TTFT, total latency percentiles, and `tokensPerSec`.
- **Rule 11 (Separate stub vs real model):** Baseline report explicitly separates demo stub numbers from real `qwen3:4b` runs.

---

## 11. Real-World Example

During month-end invoicing, 60 wholesale clerks hit the AI summary button at 5:55 PM. Previously, all 60 requests flooded Ollama simultaneously and took 90+ seconds each until the gateway timed out. Adding `Semaphore(4)` + `TokenBudgetGuard(1500)` + `p95` tracking keeps active inference steady, returns clear `429` backpressure with retry guidance during bursts, and keeps the core invoice API sub-50 ms because HikariCP never gets starved.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Define TTFT, `p95`, throughput (`tokens/sec`), and HikariCP saturation.
2. **10 min — Architecture:** Trace `TokenBudgetGuard` → `Semaphore` → `ThreadPoolExecutor` → `LatencyTracker`.
3. **35 min — Coding:** Implement all four classes, controller, and exception handler.
4. **10 min — Testing:** Run `PerformanceControlsTest` and the PowerShell 20-request loop.
5. **10 min — Notes:** Record your actual laptop baseline rows in the table.

**Assignment:** Swap the simulated delay in `infer-demo` for your Day 46 `OllamaPhrasingClient` in a separate branch and record real `qwen3:4b` `p50`, `p95`, and `tokens/sec` in the Baseline Measurement Report table.

### Definition of Done
- [ ] `LatencyTracker` uses bounded memory and computes `p50`, `p95`, `p99`, `p95TtftMs`, and `tokensPerSec`.
- [ ] `TokenBudgetGuard` rejects oversized prompts and clamps completion tokens.
- [ ] `BoundedInferenceExecutor` uses Java 17 `Semaphore` + bounded `ThreadPoolExecutor`.
- [ ] HikariCP sizing and leak detection are configured in `application.yml`.
- [ ] All unit tests pass offline with `mvn test`.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **Why is TTFT (Time-To-First-Token) often more important than total latency in chat UIs?**
   - Users judge perceived responsiveness by how fast words start appearing; streaming with low TTFT feels instantaneous even if full completion takes 4 seconds.
2. **How do HikariCP sizing and LLM latency interact?**
   - If LLM calls run inside `@Transactional` or with `open-in-view: true`, each slow inference pins a DB connection; a small pool stalls immediately even at low RPS.
3. **Why pair a `Semaphore` with a bounded `ThreadPoolExecutor`?**
   - The semaphore provides fast admission control with timeout-based rejection (`429`) before queueing, protecting downstream GPUs/Ollama from queue bloat and cascading timeouts.
4. **Why avoid storing raw latency samples in an unbounded `ArrayList`?**
   - Under continuous traffic, memory grows until `OutOfMemoryError`. Use a fixed-size ring buffer or Micrometer/HdrHistogram sketches.
5. **What does `TokenBudgetGuard` protect against beyond cost?**
   - It stops denial-of-wallet *and* denial-of-service, because very large prompts consume quadratic attention/prefill compute and block worker slots.
