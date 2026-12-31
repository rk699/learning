# Day 19 — Resilience Patterns: Timeouts, Retries, Circuit Breakers & Model Fallback

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 19 of 30 |
| **Estimated Study Time** | 2.5–3 hours (LLM failure taxonomy + Resilience4j 2.4.0 + fallback chain + offline tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Resilience4j 2.4.0` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b / llama3.2:3b)` |
| **Deliverable** | A production **Resilient LLM Gateway** using `resilience4j-spring-boot3:2.4.0` composing **Bulkhead → CircuitBreaker → Retry (transient-only + exponential jitter) → TimeLimiter** plus a 3-tier **Fallback Chain** (`primary model → smaller local model → deterministic degraded response`) and safe non-retry guards for mutating tools |
| **Navigation** | [← Day 18](./day-18-guardrails-prompt-injection-least-privilege.md) · [Course Index](./README.md) · [Day 20 →](./day-20-observability-micrometer-opentelemetry-audit.md) |

---

## Learning Objectives

By the end of Day 19, you will be able to:

1. Diagnose the **6 real failure modes** of local Ollama & cloud LLMs (cold-load timeouts, HTTP 429/5xx, malformed JSON, OOM/VRAM crash, saturated inference queue, and hanging sockets).
2. Compose **Resilience4j `2.4.0`** primitives in the **correct nesting order**: `Bulkhead` → `CircuitBreaker` → `Retry (transient-only with exponential random backoff jitter)` → `TimeLimiter`.
3. Explain **why you must NEVER blindly retry non-idempotent mutating tool calls** and enforce separate policies for LLM calls vs read tools vs write tools.
4. Build a **3-tier Fallback Chain** (`qwen3:4b` primary → `llama3.2:3b` smaller fallback → deterministic pure-Java degraded response) that keeps critical business APIs returning `200 OK` during model outages.
5. Verify retry filtering, circuit opening, bulkhead rejection, timeout cancellation, and fallback routing **offline in < 2 seconds** with JUnit 5.

---

## 1. Core Concepts

### 1.1 Failure Modes: Local Ollama vs Cloud LLM APIs

| Failure Mode | Local Ollama (`localhost:11434`) | Cloud LLM API (OpenAI / Bedrock / Azure) | Retryable? |
| :--- | :--- | :--- | :--- |
| **Cold-load timeout** | First call loads 2.5 GB GGUF from SSD (`5–25s`) | Rare (serverless cold start on private endpoints) | **Once** with longer initial timeout or warm-up ping |
| **HTTP `429` Rate Limit / Queue Full** | Request waits on internal serial runner queue | Very common token/RPM burst limit | **Yes** — respect `Retry-After`, exponential backoff + jitter |
| **HTTP `500/502/503/504`** | Reverse proxy / daemon restart | Provider regional hiccup | **Yes** — capped (`maxAttempts = 2–3`) |
| **HTTP `400 / 401 / 403 / 404`** | Model tag missing (`qwen3:4b` not pulled) | Bad key, context too long, policy block | **NO!** Retrying wastes latency & budget |
| **Malformed JSON / Schema Error** | Small model emits prose or `<think>` block | Rare truncation at `max_tokens` | **NOT via generic HTTP Retry** — use repair prompt (Day 4) |
| **OOM / GPU Crash / Process Exit** | `llama.cpp` killed by OS OOM killer | N/A | **NO rapid retry** — trip CircuitBreaker, degrade to fallback! |

### 1.2 The Four Resilience4j Primitives (And Their Exact Order!)

Putting decorators in the **wrong order** creates silent disasters (e.g., placing `Retry` *outside* `CircuitBreaker` keeps hammering an open circuit; placing `TimeLimiter` *outside* `Retry` gives all 3 retries zero breathing room). Use this production order:

```text
Caller Thread (Tomcat)
  └── 1. Bulkhead (Semaphore, max 4 concurrent Ollama calls — protects Tomcat's 200 threads!)
        └── 2. CircuitBreaker (Opens fast after >= 50% failures across sliding window -> 0 wasted wait!)
              └── 3. Retry (2 attempts, exponential backoff + jitter, TRANSIENT exceptions ONLY!)
                    └── 4. TimeLimiter (Hard per-attempt deadline, e.g., 20s local / 10s cloud)
                          └── Actual LLM HTTP Call
```

*(Note: Some teams put a single outer `TimeLimiter` deadline above `Retry` as well so total SLA stays bounded — e.g., per-attempt `8s`, outer run wall-clock `25s` via Day 16's `BudgetTracker`!)*

### 1.3 Why Jitter & Selective Retry Matter (Stopping Thundering Herds)

If 50 requests hit HTTP `503` at `t=0` and all retry with fixed `1000 ms` delay, **all 50 slam the recovering server simultaneously at `t=1000 ms`** and knock it down again! **Exponential random backoff (`jitter`)** spreads retries smoothly across `[500 ms, 1500 ms]`, `[1000 ms, 3000 ms]`.

And **NEVER retry**:
- `IllegalArgumentException`, `400 Bad Request`, `401 Unauthorized`, `403 Forbidden`, `GuardrailException`, `BudgetExceededException`.
- **Non-idempotent mutating tool calls** (e.g., sending an email, charging a card, issuing a refund without Day 17's `Idempotency-Key`!). Read-only calls & idempotent LLM inference calls are safe to retry; blind writes cause double debits.

### 1.4 Bulkheads: Protecting Tomcat Threads from Slow Local Inference

A single CPU laptop running Ollama serves ~1–2 concurrent generations smoothly. If 40 HTTP requests arrive simultaneously:
- **Without Bulkhead:** All 40 Tomcat threads block waiting 60+ seconds → `/actuator/health` and non-AI CRUD endpoints (`GET /api/orders`) **starve and go down**!
- **With Bulkhead (`maxConcurrentCalls = 4`, `maxWaitDuration = 200 ms`):** 4 calls run through Ollama; the 5th fails fast with `BulkheadFullException` in 200 ms and drops straight into the **deterministic fallback response**! All other endpoints stay fast (`< 10 ms`).

*(Optional upgrade on Java 21: enabling Virtual Threads reduces OS thread memory overhead during HTTP wait, **but does NOT eliminate the need for a Bulkhead** — you still must protect Ollama's CPU/GPU inference queue and downstream API quotas!)*

### 1.5 Three-Tier Graceful Fallback Chain

For enterprise refund triage (never letting a model outage break business operations):
1. **Tier 1 — Primary Model (`qwen3:4b`):** Best reasoning quality for summarization & multi-step tool planning.
2. **Tier 2 — Fast Fallback Model (`llama3.2:3b`):** Triggered only if Primary times out, throws `CallNotPermittedException` (circuit open), or returns transient failure — smaller weights, faster CPU eval, no `<think>` overhead.
3. **Tier 3 — Deterministic Java Degraded Response:** Zero LLM dependency! Reads authoritative `OrderRepository` + policy rules and returns a structured, factual triage result tagged `degradedMode = true, servedBy = "DETERMINISTIC_FALLBACK"`.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Resilience4j `CircuitBreaker` State Machine

`CircuitBreaker` tracks outcomes inside a lock-free ring buffer (`COUNT_BASED`, e.g., `slidingWindowSize = 10`, `minimumNumberOfCalls = 5`):
- **`CLOSED`:** Calls flow normally; failures & slow calls (`slowCallDurationThreshold`) are recorded.
- **`OPEN`:** Once failure rate `>= 50%` (or slow-call rate `>= 80%`), calls fail **immediately in microseconds** with `CallNotPermittedException` — zero sockets opened!
- **`HALF_OPEN`:** After `waitDurationInOpenState` (e.g., `30s`), exactly `permittedNumberOfCallsInHalfOpenState` (e.g., `2`) probe calls slip through. If they succeed → `CLOSED`; if they fail → back to `OPEN`.

### 2.2 Programmatic Decorators vs `@Retry` / `@CircuitBreaker` AOP Annotations

With `io.github.resilience4j:resilience4j-spring-boot3:2.4.0`, you can use either:
1. **Spring AOP annotations (`@CircuitBreaker`, `@Retry`):** Requires `spring-boot-starter-aop`. Watch out for the classic **self-invocation bug** (`this.callPrimary()` bypasses the Spring proxy!) and hidden aspect ordering (`RetryAspect` vs `CircuitBreakerAspect` order properties!).
2. **Programmatic decorators (`Bulkhead`, `CircuitBreaker`, `Retry`, `TimeLimiter`):** Explicit nesting in Java, **zero proxy surprises**, works cleanly with `ExecutorService` / `CompletableFuture`, and unit-tests in milliseconds without booting a Spring context! Our implementation below uses programmatic decorators — and shows the equivalent `application.yml` config reference.

### 2.3 Cancellation Caveat with `TimeLimiter` & Blocking HTTP Clients

When `TimeLimiter` cancels a `CompletableFuture` on timeout, **cancellation only interrupts the worker thread** — if your underlying HTTP client (`RestClient` / JDK `HttpClient`) has no socket `readTimeout` configured, the Ollama HTTP call continues running inside the pool! **Always set BOTH:**
- HTTP client `connectTimeout` (`3s`) and `readTimeout` (`20s`) in Spring AI / LangChain4j config, AND
- Resilience4j `TimeLimiter` (`cancelRunningFuture = true`) on a **bounded dedicated `ExecutorService`** (never `ForkJoinPool.commonPool()`!).

---

## 3. Real-World Enterprise Examples

### Example A: Retail Order Support & Refund Triage API
- **Normal day:** Primary `qwen3:4b` answers in `2.5s` with crisp prose.
- **Peak sale traffic:** Queue saturates → `Bulkhead` caps Ollama at `4` concurrent calls → overflow routes instantaneously to `DETERMINISTIC_FALLBACK`, returning accurate `BigDecimal` refund eligibility (`AUTO_REVIEW_ELIGIBLE` or `MANAGER_APPROVAL_REQUIRED`) with `degradedMode = true`. Customers never see `500 Internal Server Error`.

### Example B: Multi-Region Cloud LLM Router
- **Primary:** Cloud API (`region-a`). **Secondary:** Cloud API (`region-b`) or local Ollama container (`qwen3:4b`).
- **Behavior:** Regional `503` storm opens `CircuitBreaker` after 5 calls; traffic shifts automatically to secondary for 30 seconds until `HALF_OPEN` probes confirm recovery.

### Example C: Payment Execution Tool Protection
- **Rule:** Read-only `getOrderDetails` has `Retry(maxAttempts=2, transientOnly)`. Mutating `executeBankRefund` has **`Retry = DISABLED`** unless paired with Day 17's verified `Idempotency-Key`!

---

## 4. Architecture

### 4.1 Decorator Stack & 3-Tier Model Fallback Chain

```mermaid
flowchart TD
    REQ["Agent Call Request"] --> BH["1. Bulkhead (maxConcurrent=4, maxWait=200ms)"]
    BH -->|"BulkheadFullException"| T3["Tier 3: Deterministic Java Fallback (0 LLM, Authoritative DB)"]
    BH -->|"Slot Acquired"| CB["2. CircuitBreaker (window=10, failRate=50%, openWait=30s)"]
    CB -->|"CallNotPermittedException"| T2["Tier 2: Smaller Local Model (llama3.2:3b)"]
    CB -->|"Permit Granted"| RT["3. Retry (max=2, Exp Backoff + Jitter, Transient ONLY!)"]
    RT --> TL["4. TimeLimiter (perAttempt=15s, dedicated Executor)"]
    TL --> T1["Tier 1: Primary Model (qwen3:4b)"]
    T1 -->|"200 OK"| OUT["ResilientResult (PRIMARY_MODEL)"]
    T1 -->|"Exhausted / Timeout / 5xx"| T2
    T2 -->|"200 OK"| OUT2["ResilientResult (FALLBACK_MODEL)"]
    T2 -->|"Fails / Timeout"| T3
    T3 --> OUT3["ResilientResult (DETERMINISTIC_FALLBACK, degradedMode=true)"]
```

### 4.2 Circuit Breaker State Transitions

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN : failureRate >= 50% (min 5 calls)
    OPEN --> HALF_OPEN : after waitDurationInOpenState (30s)
    HALF_OPEN --> CLOSED : 2 probe calls succeed
    HALF_OPEN --> OPEN : any probe fails
```

---

## 5. Complete Runnable Code

### 5.1 `pom.xml` (Adding Verified `resilience4j-spring-boot3:2.4.0`)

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
    <artifactId>day19-resilience</artifactId>
    <version>1.0.0-SNAPSHOT</version>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
        <resilience4j.version>2.4.0</resilience4j.version>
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
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>io.github.resilience4j</groupId>
            <artifactId>resilience4j-spring-boot3</artifactId>
            <version>${resilience4j.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

### 5.2 Reference `application.yml` (Timeouts + Resilience4j Tuning)

```yaml
server:
  port: 8081

spring:
  application:
    name: day19-resilience
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_PRIMARY_MODEL:qwen3:4b}
          temperature: 0.0
          num-ctx: 4096

agent:
  llm:
    primary-model: ${OLLAMA_PRIMARY_MODEL:qwen3:4b}
    fallback-model: ${OLLAMA_FALLBACK_MODEL:llama3.2:3b}
    max-concurrent-calls: 4
    attempt-timeout-ms: 15000
    retry-max-attempts: 2

resilience4j:
  circuitbreaker:
    instances:
      ollamaPrimary:
        slidingWindowSize: 10
        minimumNumberOfCalls: 5
        failureRateThreshold: 50
        waitDurationInOpenState: 30s
        permittedNumberOfCallsInHalfOpenState: 2
  bulkhead:
    instances:
      ollamaPrimary:
        maxConcurrentCalls: 4
        maxWaitDuration: 200ms
```

### 5.3 Transient Exception Classifier & Non-Idempotent Tool Policy

`TransientLlmException.java`:

```java
package com.example.agentic.day19;

public class TransientLlmException extends RuntimeException {
    private final int httpStatus;

    public TransientLlmException(int httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
```

`FailureClassifier.java`:

```java
package com.example.agentic.day19;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.util.concurrent.TimeoutException;

/**
 * Distinguishes retryable transient faults (429, 5xx, socket timeouts)
 * from permanent client/config/security errors (400, 401, 403, 404, malformed JSON).
 */
public final class FailureClassifier {

    private FailureClassifier() {}

    public static boolean isTransient(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof TransientLlmException
                    || cursor instanceof TimeoutException
                    || cursor instanceof SocketTimeoutException
                    || cursor instanceof ResourceAccessException) {
                return true;
            }
            if (cursor instanceof RestClientResponseException httpEx) {
                int code = httpEx.getStatusCode().value();
                return code == 429 || code == 502 || code == 503 || code == 504;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
```

`ResilientResponse.java`:

```java
package com.example.agentic.day19;

public record ResilientResponse(
        String answer,
        String servedBy,
        boolean degradedMode,
        int primaryAttempts,
        String fallbackReason
) {}
```

### 5.4 Programmatic `ResilientLlmGateway` (Bulkhead → CircuitBreaker → Retry+Jitter → TimeLimiter → Fallback Chain)

`ResilientLlmGateway.java`:

```java
package com.example.agentic.day19;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Composes Resilience4j decorators in exact production order:
 * Bulkhead -> CircuitBreaker -> Retry (transient + jitter ONLY) -> TimeLimiter -> Primary LLM.
 * On failure, falls back to Secondary Smaller Model -> Deterministic Java Degraded Response.
 */
public class ResilientLlmGateway implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ResilientLlmGateway.class);

    private final Bulkhead bulkhead;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final TimeLimiter timeLimiter;
    private final ExecutorService llmExecutor;
    private final ExecutorService fallbackExecutor;

    public ResilientLlmGateway(
            int maxConcurrentCalls,
            Duration maxWaitForSlot,
            Duration attemptTimeout,
            int maxRetryAttempts,
            Duration retryInitialBackoff,
            int cbSlidingWindow,
            int cbMinCalls,
            float cbFailureRateThreshold,
            Duration cbOpenWait) {

        this.bulkhead = Bulkhead.of("ollamaPrimary", BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrentCalls)
                .maxWaitDuration(maxWaitForSlot)
                .build());

        this.circuitBreaker = CircuitBreaker.of("ollamaPrimary", CircuitBreakerConfig.custom()
                .slidingWindowSize(cbSlidingWindow)
                .minimumNumberOfCalls(cbMinCalls)
                .failureRateThreshold(cbFailureRateThreshold)
                .waitDurationInOpenState(cbOpenWait)
                .permittedNumberOfCallsInHalfOpenState(2)
                .build());

        this.retry = Retry.of("ollamaPrimary", RetryConfig.custom()
                .maxAttempts(maxRetryAttempts)
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        retryInitialBackoff, 2.0, 0.5))
                .retryOnException(FailureClassifier::isTransient)
                .build());

        this.timeLimiter = TimeLimiter.of("ollamaPrimary", TimeLimiterConfig.custom()
                .timeoutDuration(attemptTimeout)
                .cancelRunningFuture(true)
                .build());

        // Dedicated bounded pools — NEVER use ForkJoinPool.commonPool() for blocking HTTP I/O!
        this.llmExecutor = Executors.newFixedThreadPool(Math.max(2, maxConcurrentCalls));
        this.fallbackExecutor = Executors.newFixedThreadPool(2);
    }

    public ResilientResponse executeWithFallback(
            Supplier<String> primaryModelCall,
            Supplier<String> secondaryModelCall,
            Supplier<String> deterministicFallback) {
        AtomicInteger primaryAttempts = new AtomicInteger();

        Supplier<String> timedPrimaryAttempt = () -> {
            primaryAttempts.incrementAndGet();
            try {
                return timeLimiter.executeFutureSupplier(
                        () -> CompletableFuture.supplyAsync(primaryModelCall, llmExecutor));
            } catch (Exception ex) {
                throw ex instanceof RuntimeException re ? re : new RuntimeException(ex);
            }
        };

        // Nesting order: Bulkhead (outermost) -> CircuitBreaker -> Retry -> TimeLimiter (innermost)
        Supplier<String> retried = Retry.decorateSupplier(retry, timedPrimaryAttempt);
        Supplier<String> circuitProtected = CircuitBreaker.decorateSupplier(circuitBreaker, retried);
        Supplier<String> fullyDecorated = Bulkhead.decorateSupplier(bulkhead, circuitProtected);

        try {
            String answer = fullyDecorated.get();
            return new ResilientResponse(answer, "PRIMARY_MODEL", false, primaryAttempts.get(), null);
        } catch (RuntimeException primaryFailure) {
            log.warn("[Resilience] Primary model failed ({}), attempting secondary fallback",
                    primaryFailure.getClass().getSimpleName());
            try {
                String fallbackAnswer = timeLimiter.executeFutureSupplier(
                        () -> CompletableFuture.supplyAsync(secondaryModelCall, fallbackExecutor));
                return new ResilientResponse(
                        fallbackAnswer, "FALLBACK_MODEL", true,
                        primaryAttempts.get(), primaryFailure.getClass().getSimpleName());
            } catch (Exception secondaryFailure) {
                log.error("[Resilience] Secondary model also failed ({}), serving deterministic response",
                        secondaryFailure.getClass().getSimpleName());
                return new ResilientResponse(
                        deterministicFallback.get(), "DETERMINISTIC_FALLBACK", true,
                        primaryAttempts.get(),
                        primaryFailure.getClass().getSimpleName() + " -> " + secondaryFailure.getClass().getSimpleName());
            }
        }
    }

    /**
     * Explicit guard: NEVER retry mutating tools automatically unless an idempotency key is verified!
     */
    public <T> T executeToolSafely(boolean mutating, boolean hasIdempotencyKey, Supplier<T> toolCall) {
        if (mutating && !hasIdempotencyKey) {
            // Single attempt strictly — prevent double-debit / duplicate ticket storms!
            return toolCall.get();
        }
        return Retry.decorateSupplier(retry, toolCall).get();
    }

    public CircuitBreaker.State circuitState() {
        return circuitBreaker.getState();
    }

    @Override
    public void close() {
        llmExecutor.shutdownNow();
        fallbackExecutor.shutdownNow();
    }
}
```

### 5.5 Spring AI `1.1.8` & LangChain4j `1.25.0-beta35` Adapter Wiring

`SpringAiFallbackAdapter.java` (works identically with LangChain4j `ChatModel.chat(prompt)`!):

```java
package com.example.agentic.day19;

import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

public class SpringAiFallbackAdapter {

    private final ResilientLlmGateway gateway;
    private final ChatModel chatModel;
    private final String primaryModel;
    private final String fallbackModel;

    public SpringAiFallbackAdapter(
            ResilientLlmGateway gateway,
            ChatModel chatModel,
            String primaryModel,
            String fallbackModel) {
        this.gateway = gateway;
        this.chatModel = chatModel;
        this.primaryModel = primaryModel;
        this.fallbackModel = fallbackModel;
    }

    public ResilientResponse triageOrder(String orderId, BigDecimal authoritativeAmount, boolean requiresApproval) {
        String userText = "Summarize refund triage for " + orderId
                + " amount=" + authoritativeAmount.setScale(2, RoundingMode.HALF_UP).toPlainString()
                + " INR requiresApproval=" + requiresApproval;

        return gateway.executeWithFallback(
                () -> callModel(primaryModel, userText),
                () -> callModel(fallbackModel, userText),
                () -> "Order " + orderId + " (" + authoritativeAmount.setScale(2, RoundingMode.HALF_UP).toPlainString()
                        + " INR) evaluated deterministically: requiresHumanApproval=" + requiresApproval
                        + ". AI summary temporarily unavailable."
        );
    }

    private String callModel(String model, String text) {
        OllamaChatOptions opts = OllamaChatOptions.builder()
                .model(model)
                .temperature(0.0)
                .numCtx(4096)
                .build();
        return chatModel.call(new Prompt(List.of(new UserMessage(text)), opts))
                .getResult().getOutput().getText();
    }
}
```

### 5.6 Offline JUnit 5 Tests (Retry Filter, Circuit Open, Bulkhead, Timeout & Fallback!)

`ResilientLlmGatewayTest.java`:

```java
package com.example.agentic.day19;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResilientLlmGatewayTest {

    private ResilientLlmGateway gateway;

    @AfterEach
    void tearDown() {
        if (gateway != null) {
            gateway.close();
        }
    }

    @Test
    void retriesTransientFailureAndSucceedsOnSecondAttempt() {
        gateway = new ResilientLlmGateway(
                4, Duration.ofMillis(100), Duration.ofSeconds(2),
                2, Duration.ofMillis(10), 10, 5, 50f, Duration.ofSeconds(5));
        AtomicInteger calls = new AtomicInteger();

        ResilientResponse res = gateway.executeWithFallback(
                () -> {
                    if (calls.incrementAndGet() == 1) {
                        throw new TransientLlmException(503, "Temporary overload", null);
                    }
                    return "Primary recovered";
                },
                () -> "Secondary",
                () -> "Deterministic");

        assertThat(res.servedBy()).isEqualTo("PRIMARY_MODEL");
        assertThat(res.degradedMode()).isFalse();
        assertThat(res.primaryAttempts()).isEqualTo(2);
    }

    @Test
    void doesNotRetryPermanentBadRequestAndFallsBackToSecondary() {
        gateway = new ResilientLlmGateway(
                4, Duration.ofMillis(100), Duration.ofSeconds(2),
                3, Duration.ofMillis(10), 10, 5, 50f, Duration.ofSeconds(5));

        ResilientResponse res = gateway.executeWithFallback(
                () -> { throw new IllegalArgumentException("400 Bad Request"); },
                () -> "Served by llama3.2:3b",
                () -> "Deterministic");

        assertThat(res.primaryAttempts()).isEqualTo(1); // ZERO retry wasted!
        assertThat(res.servedBy()).isEqualTo("FALLBACK_MODEL");
        assertThat(res.degradedMode()).isTrue();
    }

    @Test
    void opensCircuitAfterThresholdAndServesDeterministicFallbackWhenBothDown() {
        gateway = new ResilientLlmGateway(
                4, Duration.ofMillis(100), Duration.ofSeconds(1),
                1, Duration.ofMillis(10), 4, 4, 50f, Duration.ofSeconds(30));

        for (int i = 0; i < 4; i++) {
            ResilientResponse r = gateway.executeWithFallback(
                    () -> { throw new TransientLlmException(503, "Ollama down", null); },
                    () -> { throw new TransientLlmException(503, "Fallback down", null); },
                    () -> "Safe deterministic refund decision");
            assertThat(r.servedBy()).isEqualTo("DETERMINISTIC_FALLBACK");
        }

        assertThat(gateway.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);

        ResilientResponse fastFail = gateway.executeWithFallback(
                () -> "Should not even be invoked",
                () -> "Should fail too",
                () -> "Instant deterministic fallback");
        assertThat(fastFail.primaryAttempts()).isZero(); // Circuit blocked call!
        assertThat(fastFail.fallbackReason()).contains("CallNotPermittedException");
    }

    @Test
    void enforcesBulkheadAndNeverRetriesUnkeyedMutatingTools() throws Exception {
        gateway = new ResilientLlmGateway(
                1, Duration.ofMillis(30), Duration.ofSeconds(2),
                1, Duration.ofMillis(10), 10, 5, 50f, Duration.ofSeconds(5));

        CountDownLatch insidePrimary = new CountDownLatch(1);
        CountDownLatch releasePrimary = new CountDownLatch(1);
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Future<ResilientResponse> first = callers.submit(() -> gateway.executeWithFallback(
                    () -> {
                        insidePrimary.countDown();
                        try { releasePrimary.await(); } catch (InterruptedException ignored) {}
                        return "First finished";
                    },
                    () -> "Secondary",
                    () -> "Deterministic"));

            insidePrimary.await();

            // Second concurrent call hits BulkheadFullException and degrades cleanly!
            ResilientResponse overflow = gateway.executeWithFallback(
                    () -> "Blocked by bulkhead",
                    () -> "Overflow secondary",
                    () -> "Overflow deterministic");
            assertThat(overflow.fallbackReason()).contains("BulkheadFullException");

            releasePrimary.countDown();
            assertThat(first.get().servedBy()).isEqualTo("PRIMARY_MODEL");
        } finally {
            callers.shutdownNow();
        }

        // Unkeyed mutating tool MUST execute strictly ONCE even on transient exception!
        AtomicInteger writeAttempts = new AtomicInteger();
        assertThatThrownBy(() -> gateway.executeToolSafely(true, false, () -> {
            writeAttempts.incrementAndGet();
            throw new TransientLlmException(504, "Gateway timeout after maybe committing!", null);
        })).isInstanceOf(TransientLlmException.class);
        assertThat(writeAttempts.get()).isEqualTo(1);
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-19"
mvn test
```

Expected: All 4 Resilience4j unit tests pass offline in `< 3 seconds`!

### Troubleshooting Table

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| Retries hammer an `OPEN` circuit | `Retry` wrapped outside `CircuitBreaker` | Keep order: `Bulkhead → CircuitBreaker → Retry → TimeLimiter` |
| Worker threads stay blocked after timeout | Missing socket `readTimeout` on HTTP client | Configure HTTP connect/read timeouts AND `TimeLimiter` |
| `ForkJoinPool` starvation across app | Default `CompletableFuture.supplyAsync()` without executor | Always pass dedicated bounded `ExecutorService` |
| Duplicate refunds on `504 Gateway Timeout` | Retried non-idempotent mutating tool | Disable retries unless `Idempotency-Key` is guaranteed |

---

## 7. Interview Questions & Model Answers (11 Questions)

1. **Q: Why must `Bulkhead` sit outermost and `TimeLimiter` innermost in Resilience4j?**  
   **A:** `Bulkhead` protects Tomcat servlet threads before anything waits. `CircuitBreaker` short-circuits outages instantly without retry storms. `Retry` re-attempts only individual transient failures. `TimeLimiter` bounds each attempt's latency so a hung socket releases its slot promptly.

2. **Q: Why use exponential backoff WITH random jitter instead of fixed retry delays?**  
   **A:** Fixed delays synchronize all retrying clients into synchronized waves ("thundering herd") that repeatedly crash a recovering LLM server. Random jitter smooths the load curve.

3. **Q: Why is retrying HTTP `504` on a mutating refund tool dangerous without an idempotency key?**  
   **A:** `504` means the caller didn't get a response in time — **not** that the write failed! The downstream bank service may already have debited the customer. Retrying creates a duplicate refund unless an `Idempotency-Key` deduplicates it (Day 17).

4. **Q: Which LLM HTTP status codes should trigger a retry vs immediate fallback?**  
   **A:** Retry `429`, `502`, `503`, `504`, and socket timeouts. Do **not** retry `400`, `401`, `403`, `404`, malformed schema responses, or `GuardrailException`.

5. **Q: Why does a local Ollama server still need a `Bulkhead` even if you upgrade to Java 21 Virtual Threads?**  
   **A:** Virtual threads make thread *waiting* cheap, **not** GPU/CPU token generation! Without a bulkhead, 200 concurrent requests still pile up inside Ollama's inference queue and cause massive tail latency / OOM.

6. **Q: What is a `HALF_OPEN` circuit breaker state doing?**  
   **A:** Letting a small capped number of probe requests (e.g., `2`) through after `waitDurationInOpenState` expires to verify recovery before reopening the floodgates.

7. **Q: Why should you never use `ForkJoinPool.commonPool()` with `TimeLimiter`?**  
   **A:** `commonPool()` is sized for CPU tasks (`cores - 1`) and shared globally (including parallel streams). Blocking HTTP LLM calls starve unrelated parts of the JVM.

8. **Q: What is the classic pitfall when using `@CircuitBreaker` / `@Retry` Spring annotations?**  
   **A:** **Self-invocation:** calling `this.otherMethod()` bypasses the Spring AOP proxy so zero resilience decorators run! Programmatic decorators eliminate that risk completely.

9. **Q: How does Tier 3 (`DETERMINISTIC_FALLBACK`) maintain correctness when all LLMs are offline?**  
   **A:** Because Day 1's Golden Rule kept all money math, statuses, and approval rules inside pure Java repositories — only the natural-language prose summary degrades temporarily.

10. **Q: What should LangChain4j developers verify alongside Resilience4j `TimeLimiter`?**  
    **A:** Set `langchain4j.ollama.chat-model.timeout` (e.g., `20s`) and `max-retries: 0` inside the client starter so LangChain4j's internal HTTP retries don't multiply invisibly with Resilience4j (`3 × 3 = 9` attempts!).

11. **Q: How do you alert SREs when `degradedMode = true` spikes?**  
    **A:** Expose Micrometer counters tagged by `servedBy` (`PRIMARY_MODEL`, `FALLBACK_MODEL`, `DETERMINISTIC_FALLBACK`) — covered in full tomorrow on Day 20!

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Disable Hidden Client Retries & Add Warm-Up Ping
Add a startup `ApplicationReadyEvent` health check calling Ollama's `GET /api/tags` (with `2s` timeout) to detect cold/missing models early without crashing startup; document why `max-retries: 0` prevents multiplicative retry amplification.

### Assignment 2 — Core *(45 min)*: Slow-Call Rate Circuit Breaker
Extend `CircuitBreakerConfig` with `.slowCallRateThreshold(80f)` and `.slowCallDurationThreshold(Duration.ofMillis(200))` and write a JUnit 5 test proving 5 slow-but-200-OK calls trip the circuit `OPEN`.

### Assignment 3 — Architect Stretch *(60 min)*: Dynamic Provider Health Endpoint
Expose `GET /actuator/agent-resilience` showing live `circuitState`, `bulkheadAvailableConcurrentCalls`, and counters for `PRIMARY_MODEL` vs `FALLBACK_MODEL` vs `DETERMINISTIC_FALLBACK`.

### Self-Check Rubric
- [ ] I ran `mvn test` in `day19` and all 4 tests passed offline.
- [ ] I can recite the decorator nesting order and explain *why* each layer belongs there.
- [ ] I know when **not** to retry (4xx, security errors, unkeyed mutating writes).
- [ ] I completed at least Assignment 1 or 2.

---

## 9. Day 19 Cheat Sheet & What's Next

```text
Nesting Order: Bulkhead -> CircuitBreaker -> Retry (transient + jitter) -> TimeLimiter -> LLM Call
Retry ONLY:    429, 502, 503, 504, Socket/Timeout. NEVER 4xx, Guardrail, or unkeyed mutating tools!
Fallback Chain: Primary (qwen3:4b) -> Smaller Local (llama3.2:3b) -> Deterministic Java (degradedMode=true)
Thread Safety: Dedicated bounded ExecutorService + HTTP socket readTimeout + disable hidden client retries!
```

**Coming up on Day 20:** *Observability — Structured JSON Logs + MDC Correlation, Micrometer Metrics, OpenTelemetry Spans & Tamper-Evident SHA-256 Hash-Chained Audit Log.*
