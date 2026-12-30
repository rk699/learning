# Day 13 — Resilience (Timeouts, Retries, Circuit Breaker & Fallback)

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 13 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Resilience4j 2.4.0 \| AOP \| Actuator` |
| **Deliverable** | Resilient `LlmClient` decorator with `@CircuitBreaker` + `@Retry` + `@TimeLimiter`, exponential backoff, Actuator health/metrics, and deterministic fallback |
| **Navigation** | [← Day 12: Streaming](./day-12-streaming.md) · [Course Index](../README.md) · [Day 14: Tools →](./day-14-tools.md) |

---

## 1. Concept (Simple English + Hinglish)

LLM providers **will** fail. Local Ollama restarts, cloud APIs return `429 Too Many Requests` or `503 Service Unavailable`, GPUs run out of memory, and network packets stall. Without resilience patterns, a single slow or dead LLM drags down your entire Spring Boot backend!

Today we protect every `LlmClient` call using **five layers of defense**:
1. **Timeouts:** Bounded `RestClient` connect/read timeouts (Day 8) + Resilience4j `@TimeLimiter`.
2. **Rate limits:** Cap outgoing requests/min (important for cloud API quotas & `429` protection — concept + config shown below).
3. **Retries with exponential backoff:** Retry transient network/5xx errors (`500ms -> 1s -> 2s`), **NEVER** 4xx bad requests!
4. **Circuit breaker:** When failure rate exceeds 50%, open the circuit and fail fast for 15 seconds so Ollama can recover instead of getting hammered.
5. **Deterministic fallback:** Return a safe, honest fallback message when the model is down — never crash the whole app or invent fake data!

**Hinglish mein samjho:**
Socho Ollama band hai aur 100 users ek saath request bhej rahe hain. Agar retry aur circuit breaker nahi hoga, toh 100 users 60-60 second wait karenge aur saare threads jam ho jayenge! **Circuit breaker** bijli ke MCB fuse jaisa hota hai — jab failures threshold cross karein, wo trip (`OPEN`) ho jata hai aur turant safe fallback de deta hai. Phir 15 second baad `HALF_OPEN` state mein 2 probe calls bhejkar check karta hai: agar Ollama wapas aa gaya toh circuit `CLOSED`!

> [!CAUTION]
> **Critical Rule:** Retry **ONLY safe/idempotent read operations** (such as text generation, classification, or lookup). **NEVER** blindly retry non-idempotent writes like charging a card, creating an invoice, or sending an email without an idempotency key (**Rule 4**)!

### When NOT to retry
- `400 Bad Request` / `IllegalArgumentException` (invalid input will fail every time).
- `401`/`403` authentication/permission failures.
- Non-idempotent state-changing calls without idempotency protection.
- When latency budget is already exhausted.

---

## 2. Internals (Under the Hood)

### The Spring AOP Aspect-Ordering Trap!
When you stack `@CircuitBreaker`, `@Retry`, and `@TimeLimiter` on one method, Spring AOP orders wrappers by integer precedence (**lower number = outer layer**):

**Bad order (`Retry` outside `CircuitBreaker`):**
One failing user request triggering 3 retries logs **3 separate failures** into the CircuitBreaker, tripping it open prematurely!

**Correct order (configured explicitly in `application.yml` today):**
```text
Request
  └── CircuitBreaker (order = 1, outermost — counts 1 logical outcome; short-circuits when OPEN)
        └── Retry (order = 2, middle — retries transient failures with exponential backoff)
              └── TimeLimiter (order = 3, innermost — caps each attempt & cancels running Future)
                    └── OllamaClient.generate(prompt) on bounded executor
```

- When the circuit is **`OPEN`**, `CircuitBreaker` throws `CallNotPermittedException` immediately and jumps straight to `fallback(...)` — **zero retries, zero network calls**!
- When the circuit is **`CLOSED`**, `Retry` tries up to `maxAttempts: 3` with exponential backoff (`500ms`, `1000ms`). Only if *all* attempts fail does `CircuitBreaker` record **1 failure** and invoke `fallback(...)`.
- **`@TimeLimiter` requirement:** In Resilience4j, `@TimeLimiter` requires the method to return `CompletableFuture<T>` (or a reactive type). Placing it on a plain `String` method fails!

### The Self-Invocation Trap
Spring AOP proxies only intercept **external calls** across bean boundaries. Calling `this.generateAsync(prompt)` from inside the same class **bypasses** `@CircuitBreaker`, `@Retry`, and `@TimeLimiter`!
That is why we put the annotations on **`ResilientOllamaGateway`** and inject it into **`ResilientLlmClient`** (`@Primary`).

### Rate Limiting Note (`@RateLimiter`)
For cloud LLMs with strict RPM quotas (e.g., 60 requests/min), add `@RateLimiter(name = "ollama")` with `limit-for-period: 30` and `limit-refresh-period: 60s` so your own service queues or rejects excess load gracefully before triggering provider `429` bans.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Service["ChatService / ConversationService"] -->|"LlmClient.generate(prompt)"| Resilient["ResilientLlmClient (@Primary)"]
    Resilient -->|"external bean call (proxy active)"| CB["@CircuitBreaker (order 1)"]
    CB -->|"CLOSED / HALF_OPEN"| Retry["@Retry (order 2, exp backoff)"]
    Retry -->|"per attempt"| TL["@TimeLimiter (order 3)"]
    TL -->|"CompletableFuture on bounded pool"| Ollama["OllamaClient (RestClient timeouts)"]
    CB -.->|"OPEN or exhausted retries"| Fallback["Deterministic Fallback"]
    Actuator["/actuator/health & /actuator/circuitbreakers"] -.->|"observes"| CB
```

### Cumulative Package Tree Diff (from Day 12)

```text
com.example.agentic
├── config/
│   └── ResilienceConfig.java                       [NEW]
└── infrastructure/
    └── ollama/
        ├── OllamaLlmClient.java                    (unchanged, no longer @Primary)
        ├── ResilientLlmClient.java                 [NEW: @Primary @Profile("!stub")]
        └── ResilientOllamaGateway.java             [NEW: @CircuitBreaker/@Retry/@TimeLimiter]
```

---

## 4. Dependencies & Configuration

### `pom.xml` Delta (Add Inside `<dependencies>`)

```xml
<dependency>
    <groupId>io.github.resilience4j</groupId>
    <artifactId>resilience4j-spring-boot3</artifactId>
    <version>2.4.0</version>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-aop</artifactId>
</dependency>
```

*(Note: `spring-boot-starter-actuator` is already in `pom.xml` from Day 8.)*

### `src/main/resources/application.yml` Delta

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,circuitbreakers,circuitbreakerevents,retries
  endpoint:
    health:
      show-details: always
  health:
    circuitbreakers:
      enabled: true

resilience4j:
  circuitbreaker:
    circuit-breaker-aspect-order: 1
    instances:
      ollama:
        register-health-indicator: true
        sliding-window-type: COUNT_BASED
        sliding-window-size: 5
        minimum-number-of-calls: 5
        failure-rate-threshold: 50
        wait-duration-in-open-state: 15s
        permitted-number-of-calls-in-half-open-state: 2
        automatic-transition-from-open-to-half-open-enabled: true
        ignore-exceptions:
          - java.lang.IllegalArgumentException
  retry:
    retry-aspect-order: 2
    instances:
      ollama:
        max-attempts: 3
        wait-duration: 500ms
        enable-exponential-backoff: true
        exponential-backoff-multiplier: 2
        retry-exceptions:
          - java.util.concurrent.TimeoutException
          - org.springframework.web.client.ResourceAccessException
          - org.springframework.web.client.HttpServerErrorException
          - java.lang.IllegalStateException
        ignore-exceptions:
          - java.lang.IllegalArgumentException
          - org.springframework.web.client.HttpClientErrorException
  timelimiter:
    time-limiter-aspect-order: 3
    instances:
      ollama:
        timeout-duration: 15s
        cancel-running-future: true
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 1. `src/main/java/com/example/agentic/config/ResilienceConfig.java`

```java
package com.example.agentic.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
public class ResilienceConfig {

    @Bean(name = "ollamaResilienceExecutor", destroyMethod = "shutdown")
    public ExecutorService ollamaResilienceExecutor() {
        AtomicInteger counter = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "ollama-resilience-" + counter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };

        return new ThreadPoolExecutor(
                4,
                8,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(32),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }
}
```

### 2. `src/main/java/com/example/agentic/infrastructure/ollama/ResilientOllamaGateway.java`

```java
package com.example.agentic.infrastructure.ollama;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

@Component
public class ResilientOllamaGateway {

    public static final String FALLBACK_MESSAGE =
            "The AI assistant is temporarily unavailable. Please try again shortly or use standard lookup features.";

    private static final Logger log = LoggerFactory.getLogger(ResilientOllamaGateway.class);

    private final OllamaClient ollamaClient;
    private final ExecutorService executorService;

    public ResilientOllamaGateway(
            OllamaClient ollamaClient,
            @Qualifier("ollamaResilienceExecutor") ExecutorService executorService
    ) {
        this.ollamaClient = ollamaClient;
        this.executorService = executorService;
    }

    @CircuitBreaker(name = "ollama", fallbackMethod = "fallback")
    @Retry(name = "ollama")
    @TimeLimiter(name = "ollama")
    public CompletableFuture<String> generateAsync(String prompt) {
        return CompletableFuture.supplyAsync(() -> ollamaClient.generate(prompt), executorService);
    }

    public CompletableFuture<String> fallback(String prompt, CallNotPermittedException ex) {
        log.warn("Ollama circuit breaker is OPEN — returning deterministic fallback");
        return CompletableFuture.completedFuture(FALLBACK_MESSAGE);
    }

    public CompletableFuture<String> fallback(String prompt, Throwable ex) {
        log.warn("Ollama call failed after retries ({}) — returning deterministic fallback", ex.getMessage());
        return CompletableFuture.completedFuture(FALLBACK_MESSAGE);
    }
}
```

### 3. `src/main/java/com/example/agentic/infrastructure/ollama/ResilientLlmClient.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.application.port.LlmClient;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletionException;

@Component
@Primary
@Profile("!stub")
public class ResilientLlmClient implements LlmClient {

    private final ResilientOllamaGateway gateway;

    public ResilientLlmClient(ResilientOllamaGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public String generate(String prompt) {
        // Validate BEFORE entering CircuitBreaker/Retry so client bugs never trigger fallback
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }

        try {
            return gateway.generateAsync(prompt).join();
        } catch (CompletionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("Unexpected LLM execution failure", cause);
        }
    }
}
```

> Notice how cleanly this plugs into Day 9's hexagonal architecture! **`ChatService`, `ConversationService`, and `ProductExtractionService` require ZERO code changes** — they automatically get retries, timeouts, circuit breaking, and fallback via `@Primary ResilientLlmClient`!
> (One subtle Day 11 bonus: when `ResilientOllamaGateway` returns `FALLBACK_MESSAGE`, `ProductExtractionService` rejects it with `422` instead of silently fabricating a fake product — fail-safe by design!)

---

## 6. Windows Commands

```powershell
mvn test
mvn spring-boot:run
```

### Inspect Circuit Breaker State & Health via Actuator
```bat
curl.exe -s http://localhost:8080/actuator/health
curl.exe -s http://localhost:8080/actuator/circuitbreakers
```

### Simulate Provider Outage & Recovery
1. Stop Ollama completely.
2. Hit `POST /api/chat` **5 times**:
   ```bat
   curl.exe -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" -d "{\"prompt\": \"Hello\"}"
   ```
3. Check `/actuator/circuitbreakers` — state is now **`OPEN`**!
4. Hit `POST /api/chat` a 6th time — fallback returns **instantly** (no retry delay!).
5. Restart Ollama, wait `15s`, hit `POST /api/chat` twice — circuit transitions **`HALF_OPEN` → `CLOSED`**!

---

## 7. Expected Output

### Fallback Response When Ollama Is Down (`200 OK`, Degraded Safe Message)
```json
{
  "reply": "The AI assistant is temporarily unavailable. Please try again shortly or use standard lookup features.",
  "model": "qwen3:4b"
}
```

### `GET /actuator/circuitbreakers` (After 5 Failures)
```json
{
  "circuitBreakers": {
    "ollama": {
      "state": "OPEN",
      "failureRate": "100.0%",
      "slowCallRate": "0.0%",
      "bufferedCalls": 5,
      "failedCalls": 5,
      "notPermittedCalls": 1
    }
  }
}
```

---

## 8. Tests

### 1. `src/test/java/com/example/agentic/infrastructure/ollama/Resilience4jProgrammaticTest.java`

Fast, deterministic JUnit 5 test proving retry, non-retryable error bypass, circuit breaker OPEN, and HALF_OPEN → CLOSED recovery:

```java
package com.example.agentic.infrastructure.ollama;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Resilience4jProgrammaticTest {

    @Test
    void retryRecoversFromTransientFailureAndSkipsIllegalArgument() {
        Retry retry = Retry.of("test-retry", RetryConfig.custom()
                .maxAttempts(3)
                .waitDuration(Duration.ofMillis(5))
                .retryExceptions(ResourceAccessException.class)
                .ignoreExceptions(IllegalArgumentException.class)
                .build());

        AtomicInteger attempts = new AtomicInteger();
        Supplier<String> flaky = Retry.decorateSupplier(retry, () -> {
            if (attempts.incrementAndGet() < 2) {
                throw new ResourceAccessException("Temporary network blip");
            }
            return "recovered";
        });

        assertThat(flaky.get()).isEqualTo("recovered");
        assertThat(attempts.get()).isEqualTo(2);

        AtomicInteger badInputAttempts = new AtomicInteger();
        Supplier<String> badInput = Retry.decorateSupplier(retry, () -> {
            badInputAttempts.incrementAndGet();
            throw new IllegalArgumentException("Bad prompt");
        });

        assertThatThrownBy(badInput::get).isInstanceOf(IllegalArgumentException.class);
        assertThat(badInputAttempts.get()).isEqualTo(1);
    }

    @Test
    void circuitBreakerOpensOnOutageAndRecoversAfterWaitDuration() throws InterruptedException {
        CircuitBreaker cb = CircuitBreaker.of("test-cb", CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMillis(100))
                .permittedNumberOfCallsInHalfOpenState(1)
                .build());

        Supplier<String> failing = CircuitBreaker.decorateSupplier(cb, () -> {
            throw new ResourceAccessException("Ollama down");
        });

        assertThatThrownBy(failing::get).isInstanceOf(ResourceAccessException.class);
        assertThatThrownBy(failing::get).isInstanceOf(ResourceAccessException.class);
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThatThrownBy(failing::get).isInstanceOf(CallNotPermittedException.class);

        Thread.sleep(150);
        cb.transitionToHalfOpenState();

        String recovered = cb.executeSupplier(() -> "ollama back");
        assertThat(recovered).isEqualTo("ollama back");
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}
```

### 2. `src/test/java/com/example/agentic/infrastructure/ollama/ResilientLlmClientIntegrationTest.java`

Tests the actual Spring AOP proxy wiring (`@CircuitBreaker` + `@Retry` + `@TimeLimiter` + fallback) with zero live Ollama needed!

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.application.port.LlmClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.ResourceAccessException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "resilience4j.retry.instances.ollama.wait-duration=10ms",
        "resilience4j.retry.instances.ollama.max-attempts=3",
        "resilience4j.circuitbreaker.instances.ollama.sliding-window-size=2",
        "resilience4j.circuitbreaker.instances.ollama.minimum-number-of-calls=2",
        "resilience4j.circuitbreaker.instances.ollama.wait-duration-in-open-state=200ms"
})
class ResilientLlmClientIntegrationTest {

    @Autowired
    private LlmClient llmClient;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @MockitoBean
    private OllamaClient ollamaClient;

    @BeforeEach
    void resetCircuitBreaker() {
        circuitBreakerRegistry.circuitBreaker("ollama").reset();
    }

    @Test
    void primaryLlmClientIsResilientDecoratorAndRetriesTransientFailure() {
        assertThat(llmClient).isInstanceOf(ResilientLlmClient.class);
        when(ollamaClient.generate("ping"))
                .thenThrow(new ResourceAccessException("blip"))
                .thenReturn("pong");

        String reply = llmClient.generate("ping");

        assertThat(reply).isEqualTo("pong");
        verify(ollamaClient, times(2)).generate("ping");
    }

    @Test
    void returnsFallbackAndOpensCircuitBreakerWhenProviderStaysDown() {
        when(ollamaClient.generate("help"))
                .thenThrow(new ResourceAccessException("Connection refused"));

        assertThat(llmClient.generate("help")).isEqualTo(ResilientOllamaGateway.FALLBACK_MESSAGE);
        assertThat(llmClient.generate("help")).isEqualTo(ResilientOllamaGateway.FALLBACK_MESSAGE);

        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker("ollama");
        assertThat(cb.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // 3rd call must short-circuit without calling OllamaClient again (2 * 3 retries = 6 total)
        assertThat(llmClient.generate("help")).isEqualTo(ResilientOllamaGateway.FALLBACK_MESSAGE);
        verify(ollamaClient, times(6)).generate("help");
    }

    @Test
    void rejectsBlankPromptWithoutCallingGatewayOrFallback() {
        assertThatThrownBy(() -> llmClient.generate("   "))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(ollamaClient);
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| Annotations do nothing at all | Missing `spring-boot-starter-aop` OR called `@CircuitBreaker` method via `this.method()` (self-invocation). | Add `spring-boot-starter-aop` and place annotations on a separate Spring bean (`ResilientOllamaGateway`). |
| `IllegalReturnTypeException` from `@TimeLimiter` | Applied `@TimeLimiter` to a synchronous `String` method. | Return `CompletableFuture<String>` for `@TimeLimiter` methods. |
| `NoSuchMethodException` for `fallbackMethod` | Fallback return type or parameters did not match exactly (`(String, Throwable)` returning `CompletableFuture<String>`). | Match exact method params + trailing `Throwable` (or specific exception subclass) and identical return type. |
| Circuit trips open after 2 user requests instead of 5 | Default `Retry` wrapped `CircuitBreaker`, recording each retry as a separate failure. | Set `circuit-breaker-aspect-order: 1`, `retry-aspect-order: 2`, `time-limiter-aspect-order: 3`. |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **Fallback Signal** | Plain string matching `ChatResponse` contract | Add explicit `boolean degraded` field or `X-AI-Degraded: true` header so UIs show a banner instead of pretending the AI answered |
| **Rate Limiting** | Explained conceptually | Enable Resilience4j `@RateLimiter` + Redis distributed rate limit per user/tenant |
| **Retries on Writes** | Applied only to read-only `LlmClient.generate` | Enforce idempotency keys (`Idempotency-Key`) for any mutating downstream API (Rule 4) |
| **Timeout Alignment** | `readTimeout=60s`, `TimeLimiter=15s` | Make `RestClient readTimeout <= TimeLimiter timeoutDuration` so canceled HTTP threads don't linger in background |
| **Alerting** | Actuator polling | Prometheus alert when `resilience4j_circuitbreaker_state{state="open"} == 1` |

### Engineering Rules Applied Today
- **Rule 4 (Idempotency before retrying):** Only safe read-only LLM generation is retried here.
- **Rule 6 (Bound deadlines & retry counts):** `max-attempts: 3`, `TimeLimiter: 15s`, bounded executor queue.
- **Rule 9 (Deterministic fallback):** App remains useful with a clear fallback when Ollama is offline.
- **Rule 12 (Verify exact versions):** Uses `io.github.resilience4j:resilience4j-spring-boot3:2.4.0` + Spring Boot `3.5.16`.

---

## 11. Real-World Example: Peak-Hour Billing Desk Outage

During month-end invoicing at a wholesale company, the GPU inference box crashes for 10 minutes:
- Core billing APIs (SQL invoice generation, stock updates) stay **100% healthy**.
- The AI helper trips its `ollama` circuit breaker to `OPEN` after 5 failed requests.
- Clerks instantly see *"The AI assistant is temporarily unavailable. Please use standard lookup features"* instead of waiting 45 seconds per click!
- Once Ops restarts Ollama, `HALF_OPEN` probes succeed and AI drafting resumes automatically without restarting Spring Boot.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Understand aspect ordering (`CircuitBreaker -> Retry -> TimeLimiter`) and why writes must not be blindly retried.
2. **10 min:** Review `pom.xml` coordinates and YAML config properties.
3. **35 min:** Add `ResilienceConfig`, `ResilientOllamaGateway`, and `ResilientLlmClient`.
4. **20 min:** Run `Resilience4jProgrammaticTest` and `ResilientLlmClientIntegrationTest`.
5. **5–10 min:** Stop Ollama, trigger circuit `OPEN`, inspect `/actuator/circuitbreakers`, restart Ollama, watch it recover!

### Hands-on Assignment
Add a `RateLimiter` configuration for instance `ollama` (`limit-for-period: 5`, `limit-refresh-period: 10s`) on `ResilientOllamaGateway`, hit `POST /api/chat` 7 times rapidly, and verify calls 6–7 hit fallback cleanly.

### Definition of Done
- [ ] `resilience4j-spring-boot3:2.4.0` and `spring-boot-starter-aop` added cleanly.
- [ ] `circuit-breaker-aspect-order: 1`, `retry-aspect-order: 2`, `time-limiter-aspect-order: 3` configured.
- [ ] Both unit and Spring AOP integration tests pass with Ollama stopped.
- [ ] `/actuator/circuitbreakers` shows live `ollama` state.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why should `CircuitBreaker` wrap `Retry` (lower aspect order number) rather than `Retry` wrapping `CircuitBreaker`?**
   **A:** When `CircuitBreaker` is outer, all retry attempts for one request count as a single logical outcome, and an `OPEN` circuit immediately short-circuits without running wasted retries.

2. **Q: Why must `@TimeLimiter` return a `CompletableFuture` (or reactive type) in Resilience4j?**
   **A:** Java cannot safely preempt an arbitrary synchronous blocking method on the caller thread. `TimeLimiter` submits/tracks an async future so it can bound wait time and call `cancel(true)` on timeout.

3. **Q: What happens if you put `@CircuitBreaker` on a helper method and call it using `this.helper()`?**
   **A:** Spring AOP proxies do not intercept internal `this.` self-invocations, so Resilience4j never executes. Move the annotated method into a separate injected Spring bean.

4. **Q: Which LLM errors should you retry, and which should you NEVER retry?**
   **A:** Retry transient network blips, `TimeoutException`, `5xx` server errors, and `429` (honoring `Retry-After`). Never retry `400` bad requests, `401/403` auth errors, `IllegalArgumentException`, or non-idempotent write operations without idempotency keys.

5. **Q: Why should `RestClient` `readTimeout` be shorter than or equal to `@TimeLimiter` `timeoutDuration`?**
   **A:** If `TimeLimiter` gives up at 15s but `HttpURLConnection` has a 60s `readTimeout`, the caller receives a fallback while the worker thread can stay stuck reading the socket for another 45s, leaking executor capacity.
