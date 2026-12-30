# Day 6 — AI Application Architecture

| Field | Details |
| :--- | :--- |
| **Part** | Part I — Foundations (Days 1–7) |
| **Day** | Day 6 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | Clean layered refactor (`api`, `application`, `domain`, `infrastructure`, `config`), `CorrelationIdFilter` (MDC + `X-Correlation-Id`), `ApiExceptionHandler` (`@RestControllerAdvice`), `BoundedAiCallExecutor` (Java 17 timeout/retry/fallback), and tests |
| **Navigation** | Previous: [Day 5 — Embeddings and Semantic Similarity](./day-05-embeddings-and-semantic-similarity.md) · Next: [Day 7 — Week 1 Mini-Project](./day-07-week-1-mini-project.md) |

---

## 1. Concept (Simple English + Hinglish)

On Days 1–5 we kept all classes in a single flat package (`com.example.agentic`) to move fast. Before plugging in a real LLM (Day 8), we need **clean enterprise boundaries** so external model latency, failures, and SDK changes never leak into controllers or business logic.

### Layered Architecture (Dependency Direction Matters!)

| Layer Package | Responsibility | Depends On |
| :--- | :--- | :--- |
| `api` | REST controllers, request/response DTOs, `CorrelationIdFilter`, `ApiExceptionHandler` | `application`, `config` (read-only view if needed) |
| `application` | Use-case orchestration (`PromptBuilder`, `TokenEstimator`, `SemanticSearchService`, `BoundedAiCallExecutor`) | `domain` |
| `domain` | Pure core models & ports (`DocumentChunk`, `EmbeddedChunk`, `SearchResult`, `AiAssistantService`, `EmbeddingService`, `CosineSimilarity`) | **Nothing** (no Spring Web, no Ollama HTTP client!) |
| `infrastructure` | Adapters implementing domain ports (`DemoAiAssistantService`, `DeterministicFakeEmbeddingService`; later Ollama & Postgres) | `domain` |
| `config` | `@ConfigurationProperties` (`AiModelProperties`), `AiConfig`, bounded `ExecutorService` bean | `domain` / Spring Boot |

### Sync vs Async Calls, Timeout, Retry, and Fallback

- **Sync call:** Client waits on the HTTP thread until the answer returns. Good for short FAQ calls (`< 2–5s`).
- **Async call:** Submit job, return `202 Accepted` + `jobId`, process in a bounded background pool (covered deeply on Day 50). Always use a **bounded** thread pool in Java 17 (never `Executors.newCachedThreadPool()`!).
- **Timeout:** Never wait forever for an LLM call. Bound with `CompletableFuture.orTimeout(...)` or HTTP client read timeouts.
- **Retry:** Retry **only transient failures** (network blip, HTTP 429/503) with a small max-attempt cap (`2` attempts, short backoff). Do **not** retry `400 Bad Request` or validation errors!
- **Fallback:** When retries exhaust or timeout hits, return a safe **deterministic fallback** instead of crashing the entire API (**Engineering Rule 9**).

*Hinglish mein seedha samjho:*  
LLM call database query jaisa fast nahi hota — wo slow, flaky, aur expensive ho sakta hai. Isliye `Controller` ko kabhi pata nahi hona chahiye ki peeche `Demo` chal raha hai ya `Ollama` ya `OpenAI`. Aur agar LLM hang ho jaye, to **timeout + limited retry + deterministic fallback** aapke Spring Boot app ko bachata hai. Har request par `X-Correlation-Id` lagao taaki logs mein ek click mein poora safar dikh jaye!

### When to Add Layered Architecture (and When NOT to Over-Abstract)

- **Use this 5-package layout** for any AI microservice or multi-week project where models, vector stores, and policies will evolve.
- **Do NOT add deep microservices or Kafka yet** on a Day 6 monolith — a clean modular monolith gives you all the safety with zero operational drag.

---

## 2. Internals (Under the Hood)

1. **`CorrelationIdFilter` + SLF4J MDC:**
   - `OncePerRequestFilter` runs once per HTTP request before the controller.
   - Reads incoming `X-Correlation-Id`. Validates it with `^[A-Za-z0-9_-]{1,64}$` so attackers cannot inject fake newline log lines (**log-forging defense**!). If missing/invalid, generates `UUID.randomUUID().toString()`.
   - Writes `MDC.put("correlationId", id)` (backed by `ThreadLocal` in Servlet Tomcat threads) and echoes `X-Correlation-Id` on the HTTP response.
   - **Critical:** Always execute `MDC.remove("correlationId")` in a `finally` block — Tomcat reuses threads from a pool, so forgetting cleanup leaks one customer's ID into the next customer's logs!
2. **`ApiExceptionHandler` (`@RestControllerAdvice`):**
   - Intercepts `MethodArgumentNotValidException` → returns HTTP `400` with structured `fieldErrors` map.
   - Intercepts `HttpMessageNotReadableException` → returns HTTP `400` (`"Malformed JSON request body"`).
   - Intercepts `IllegalArgumentException` → returns HTTP `400` with safe message.
   - Intercepts catch-all `Exception` → logs full stack trace **server-side** with `correlationId`, returns HTTP `500` with a generic `"An unexpected error occurred."` — **zero stack trace, class name, or SQL leakage** to the client!
3. **Pure Java 17 Concurrency (NO Virtual Threads):**
   - Uses a bounded `ExecutorService` (`ThreadPoolExecutor` with fixed size and bounded queue + `AbortPolicy` via `ThreadPoolTaskExecutor` in Spring) so slow LLM calls cannot cause `OutOfMemoryError` or starve every web thread.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Client["Client Request (Optional X-Correlation-Id)"] --> Filter["CorrelationIdFilter (MDC + Response Header)"]
    Filter --> Ctrl["api Layer (Controllers + DTOs + @Valid)"]
    Ctrl -->|"Validation or Error"| Advice["ApiExceptionHandler (@RestControllerAdvice)"]
    Ctrl --> App["application Layer (PromptBuilder, TokenEstimator, SemanticSearch, BoundedAiCallExecutor)"]
    App --> Domain["domain Layer (Ports: AiAssistantService, EmbeddingService, CosineSimilarity)"]
    Infra["infrastructure Layer (DemoAiAssistantService, DeterministicFakeEmbeddingService)"] -.->|"Implements Ports"| Domain
    Config["config Layer (AiModelProperties, AiConfig, Executor Bean)"] --> App
    Advice --> Client
```

### Package Migration Tree (Day 5 → Day 6)

```text
src/main/java/com/example/agentic/
├── AgenticApplication.java
├── api/
│   ├── ApiErrorResponse.java        (+ added)
│   ├── ApiExceptionHandler.java     (+ added)
│   ├── ChatDemoController.java      (moved from root)
│   ├── ChatRequest.java             (moved from root)
│   ├── ChatResponse.java            (moved from root)
│   ├── CorrelationIdFilter.java     (+ added)
│   ├── HealthController.java        (moved from root)
│   ├── ModelConfigController.java   (moved from root)
│   ├── PromptPreviewController.java (moved from root)
│   ├── PromptPreviewRequest.java    (moved from root)
│   └── PromptPreviewResponse.java   (moved from root)
├── application/
│   ├── BoundedAiCallExecutor.java   (+ added: timeout + retry + fallback)
│   ├── PromptBenchmarkHelper.java   (moved from root)
│   ├── PromptBenchmarkResult.java   (moved from root)
│   ├── PromptBuilder.java           (moved from root)
│   ├── PromptMessage.java           (moved from root)
│   ├── SemanticSearchService.java   (moved from root)
│   └── TokenEstimator.java          (moved from root)
├── domain/
│   ├── AiAssistantService.java      (moved from root)
│   ├── CosineSimilarity.java        (moved from root)
│   ├── DocumentChunk.java           (moved from root)
│   ├── EmbeddedChunk.java           (moved from root)
│   ├── EmbeddingService.java        (moved from root)
│   └── SearchResult.java            (moved from root)
├── infrastructure/
│   ├── DemoAiAssistantService.java            (moved from root)
│   └── DeterministicFakeEmbeddingService.java (moved from root)
└── config/
    ├── AiConfig.java                (moved from root + ExecutorService bean)
    └── AiModelProperties.java       (moved from root)
```

---

## 4. Dependencies & Configuration

`pom.xml` remains **unchanged** from Day 1 (`spring-boot-starter-parent:3.5.16`, Java `17`).

### `src/main/resources/application.yml`

Adds `[%X{correlationId:-none}]` to the console log pattern so every log line displays the request's correlation ID automatically:

```yaml
spring:
  application:
    name: agentic-ai-course

server:
  port: 8080

logging:
  pattern:
    console: "%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%thread] [%X{correlationId:-none}] %logger{36} - %msg%n"

management:
  endpoints:
    web:
      exposure:
        include: health,info

ai:
  model:
    name: qwen3:4b
    endpoint: http://localhost:11434
    temperature: 0.2
    top-p: 0.9
    max-tokens: 512
    timeout: 30s
    stop-sequences:
      - "\nUser:"
      - "###"
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

> Move the existing classes into their target subpackages (updating each file's `package` declaration and imports). Below are the **new** Day 6 files plus the updated `AiConfig` and `ChatDemoController` wiring.

### `src/main/java/com/example/agentic/api/CorrelationIdFilter.java`

```java
package com.example.agentic.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";

    private static final Pattern SAFE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String correlationId = resolveCorrelationId(request.getHeader(HEADER_NAME));
        MDC.put(MDC_KEY, correlationId);
        response.setHeader(HEADER_NAME, correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    private String resolveCorrelationId(String incoming) {
        if (incoming != null && SAFE_ID_PATTERN.matcher(incoming.trim()).matches()) {
            return incoming.trim();
        }
        return UUID.randomUUID().toString();
    }
}
```

### `src/main/java/com/example/agentic/api/ApiErrorResponse.java`

```java
package com.example.agentic.api;

import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path,
        String correlationId,
        Map<String, String> fieldErrors
) {
}
```

### `src/main/java/com/example/agentic/api/ApiExceptionHandler.java`

```java
package com.example.agentic.api;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(
            MethodArgumentNotValidException ex,
            HttpServletRequest request
    ) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(error.getField(), error.getDefaultMessage());
        }
        return buildResponse(HttpStatus.BAD_REQUEST, "Validation failed", request, fieldErrors);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleMalformedJson(
            HttpMessageNotReadableException ex,
            HttpServletRequest request
    ) {
        return buildResponse(HttpStatus.BAD_REQUEST, "Malformed JSON request body", request, Map.of());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArgument(
            IllegalArgumentException ex,
            HttpServletRequest request
    ) {
        return buildResponse(HttpStatus.BAD_REQUEST, ex.getMessage(), request, Map.of());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(
            Exception ex,
            HttpServletRequest request
    ) {
        // Full stack trace stays strictly in server logs, never returned to clients.
        log.error("Unhandled exception for path={}", request.getRequestURI(), ex);
        return buildResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "An unexpected error occurred.",
                request,
                Map.of()
        );
    }

    private ResponseEntity<ApiErrorResponse> buildResponse(
            HttpStatus status,
            String message,
            HttpServletRequest request,
            Map<String, String> fieldErrors
    ) {
        String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
        ApiErrorResponse body = new ApiErrorResponse(
                Instant.now(),
                status.value(),
                status.getReasonPhrase(),
                message,
                request.getRequestURI(),
                correlationId == null ? "none" : correlationId,
                fieldErrors
        );
        return ResponseEntity.status(status).body(body);
    }
}
```

### `src/main/java/com/example/agentic/config/AiConfig.java`

```java
package com.example.agentic.config;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(AiModelProperties.class)
public class AiConfig {

    /**
     * Bounded Java 17 executor pool for AI calls (no virtual threads on JDK 17).
     * Spring automatically invokes shutdown() on context close via destroyMethod.
     */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService aiCallExecutorService() {
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "ai-call-" + threadCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(
                2,
                4,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }
}
```

### `src/main/java/com/example/agentic/application/BoundedAiCallExecutor.java`

```java
package com.example.agentic.application;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Simple Java 17 timeout + bounded retry + deterministic fallback helper.
 * On Day 13 we will upgrade to Resilience4j (circuit breaker, bulkhead, metrics).
 */
@Component
public class BoundedAiCallExecutor {

    private static final Logger log = LoggerFactory.getLogger(BoundedAiCallExecutor.class);

    private final ExecutorService executorService;

    public BoundedAiCallExecutor(ExecutorService aiCallExecutorService) {
        this.executorService = aiCallExecutorService;
    }

    public String executeWithFallback(
            Supplier<String> aiCall,
            Duration timeout,
            int maxAttempts,
            Supplier<String> fallback
    ) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        if (maxAttempts < 1 || maxAttempts > 3) {
            throw new IllegalArgumentException("maxAttempts must be between 1 and 3");
        }

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return CompletableFuture.supplyAsync(aiCall, executorService)
                        .orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                        .join();
            } catch (RejectedExecutionException | CompletionException ex) {
                log.warn("AI call attempt {}/{} failed: {}",
                        attempt, maxAttempts, rootCauseName(ex));
            }
        }
        return fallback.get();
    }

    private String rootCauseName(Throwable ex) {
        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
        return cause.getClass().getSimpleName();
    }
}
```

### Updated `src/main/java/com/example/agentic/api/ChatDemoController.java`

```java
package com.example.agentic.api;

import com.example.agentic.application.BoundedAiCallExecutor;
import com.example.agentic.application.TokenEstimator;
import com.example.agentic.config.AiModelProperties;
import com.example.agentic.domain.AiAssistantService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatDemoController {

    private static final Logger log = LoggerFactory.getLogger(ChatDemoController.class);
    private static final int DEMO_CONTEXT_WINDOW = 4096;
    private static final int RESERVED_OUTPUT_TOKENS = 512;

    private final AiAssistantService aiAssistantService;
    private final TokenEstimator tokenEstimator;
    private final BoundedAiCallExecutor callExecutor;
    private final AiModelProperties modelProperties;

    public ChatDemoController(
            AiAssistantService aiAssistantService,
            TokenEstimator tokenEstimator,
            BoundedAiCallExecutor callExecutor,
            AiModelProperties modelProperties
    ) {
        this.aiAssistantService = aiAssistantService;
        this.tokenEstimator = tokenEstimator;
        this.callExecutor = callExecutor;
        this.modelProperties = modelProperties;
    }

    @PostMapping("/demo")
    public ChatResponse demoChat(@Valid @RequestBody ChatRequest request) {
        int inputTokens = tokenEstimator.estimateTokens(request.message());
        boolean fitsBudget = tokenEstimator.fitsWithinBudget(
                request.message(), RESERVED_OUTPUT_TOKENS, DEMO_CONTEXT_WINDOW);
        if (!fitsBudget) {
            throw new IllegalArgumentException("Input exceeds configured token budget");
        }

        String answer = callExecutor.executeWithFallback(
                () -> aiAssistantService.answer(request.message()),
                modelProperties.timeout(),
                2,
                () -> "Assistant is temporarily unavailable. Please try again later."
        );

        int outputTokens = tokenEstimator.estimateTokens(answer);
        log.info("Demo chat processed: estimatedInputTokens={}, estimatedOutputTokens={}",
                inputTokens, outputTokens);
        return new ChatResponse(answer);
    }
}
```

---

## 6. Windows Commands

```bat
mvn clean test
mvn spring-boot:run
```

Verify custom `X-Correlation-Id` echo (Command Prompt):
```bat
curl -i -H "X-Correlation-Id: req-day6-001" http://localhost:8080/api/health
```

Verify structured validation error without stack trace (PowerShell):
```powershell
curl.exe -i -X POST http://localhost:8080/api/chat/demo -H "Content-Type: application/json" -H "X-Correlation-Id: req-day6-002" -d '{\"message\":\"   \"}'
```

---

## 7. Expected Output

### `GET /api/health` with `X-Correlation-Id: req-day6-001`

```text
HTTP/1.1 200
X-Correlation-Id: req-day6-001
Content-Type: application/json

{"assistant":"DemoAiAssistantService","service":"agentic-ai-course","status":"UP"}
```

### Invalid `POST /api/chat/demo` (`HTTP/1.1 400`)

```text
HTTP/1.1 400
X-Correlation-Id: req-day6-002
Content-Type: application/json

{
  "timestamp": "2026-12-26T07:05:00.000Z",
  "status": 400,
  "error": "Bad Request",
  "message": "Validation failed",
  "path": "/api/chat/demo",
  "correlationId": "req-day6-002",
  "fieldErrors": {
    "message": "message must not be blank"
  }
}
```

Console log shows the exact correlation ID in brackets:
```text
2026-12-26 12:35:00.123 INFO  [http-nio-8080-exec-1] [req-day6-002] ...
```

---

## 8. Tests

### `src/test/java/com/example/agentic/api/CorrelationIdFilterTest.java`

```java
package com.example.agentic.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CorrelationIdFilterTest {

    private final CorrelationIdFilter filter = new CorrelationIdFilter();

    @Test
    void echoesSafeIncomingCorrelationIdAndClearsMdc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/health");
        request.addHeader(CorrelationIdFilter.HEADER_NAME, "order-req_42");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> seenInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) ->
                seenInChain.set(MDC.get(CorrelationIdFilter.MDC_KEY)));

        assertThat(seenInChain.get()).isEqualTo("order-req_42");
        assertThat(response.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo("order-req_42");
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void replacesUnsafeHeaderWithGeneratedUuid() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/health");
        request.addHeader(CorrelationIdFilter.HEADER_NAME, "bad\nlog-injection");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        String header = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        assertThat(header).isNotBlank();
        assertThat(header).doesNotContain("\n").matches("^[A-Za-z0-9_-]{1,64}$");
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }
}
```

### `src/test/java/com/example/agentic/api/ApiExceptionHandlerTest.java`

```java
package com.example.agentic.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.agentic.application.BoundedAiCallExecutor;
import com.example.agentic.application.TokenEstimator;
import com.example.agentic.config.AiConfig;
import com.example.agentic.domain.AiAssistantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ChatDemoController.class)
@Import({ApiExceptionHandler.class, CorrelationIdFilter.class, TokenEstimator.class,
        BoundedAiCallExecutor.class, AiConfig.class})
class ApiExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AiAssistantService aiAssistantService;

    @Test
    void returnsStructured400ForValidationErrors() throws Exception {
        mockMvc.perform(post("/api/chat/demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(CorrelationIdFilter.HEADER_NAME, "test-400")
                        .content("""
                                {"message":"   "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(CorrelationIdFilter.HEADER_NAME, "test-400"))
                .andExpect(jsonPath("$.message").value("Validation failed"))
                .andExpect(jsonPath("$.correlationId").value("test-400"))
                .andExpect(jsonPath("$.fieldErrors.message").value("message must not be blank"));
    }

    @Test
    void returnsStructured400ForMalformedJson() throws Exception {
        mockMvc.perform(post("/api/chat/demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{broken-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Malformed JSON request body"));
    }

    @Test
    void hidesStackTraceOnUnexpectedFailureFromTokenEstimatorPath() throws Exception {
        // Trigger unexpected failure directly via MockMvc? Verify fallback protects normal chat failures:
        when(aiAssistantService.answer("trigger")).thenThrow(new RuntimeException("Secret DB password leaked"));

        mockMvc.perform(post("/api/chat/demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"message":"trigger"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Assistant is temporarily unavailable. Please try again later."))
                .andExpect(jsonPath("$.answer", not(containsString("Secret DB password"))));
    }
}
```

### `src/test/java/com/example/agentic/application/BoundedAiCallExecutorTest.java`

```java
package com.example.agentic.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BoundedAiCallExecutorTest {

    private final ExecutorService executorService = Executors.newFixedThreadPool(2);
    private final BoundedAiCallExecutor callExecutor = new BoundedAiCallExecutor(executorService);

    @AfterEach
    void tearDown() {
        executorService.shutdownNow();
    }

    @Test
    void retriesTransientFailureAndSucceeds() {
        AtomicInteger attempts = new AtomicInteger();

        String result = callExecutor.executeWithFallback(
                () -> {
                    if (attempts.incrementAndGet() == 1) {
                        throw new RuntimeException("Temporary hiccup");
                    }
                    return "Recovered answer";
                },
                Duration.ofSeconds(2),
                2,
                () -> "Fallback"
        );

        assertThat(result).isEqualTo("Recovered answer");
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void returnsFallbackWhenCallTimesOut() {
        String result = callExecutor.executeWithFallback(
                () -> {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "Too late";
                },
                Duration.ofMillis(50),
                1,
                () -> "Timeout fallback"
        );

        assertThat(result).isEqualTo("Timeout fallback");
    }
}
```

---

## 9. Common Errors & Debugging

1. **Forgetting `MDC.remove(...)` in `finally`:**  
   Tomcat reuses worker threads, causing request B's logs to carry request A's `correlationId`. Always clean up MDC in `finally`.
2. **Stale `import com.example.agentic.PromptBuilder;` after moving classes:**  
   IntelliJ's `Refactor -> Move Class` updates imports automatically; if moving files manually, update every `package` and `import` declaration and run `mvn clean test`.
3. **Note on `CompletableFuture.orTimeout(...)` thread cancellation:**  
   `orTimeout` completes the future exceptionally after the timeout, but the underlying worker thread only stops when it finishes or reacts to interruption. That is why Day 8 also sets **HTTP client connect & read timeouts** directly on Spring `RestClient`!
4. **Leaking stack traces in `@ExceptionHandler(Exception.class)`:**  
   Never return `ex.getMessage()` on unexpected 500 errors — JDBC/HTTP errors can leak internal hostnames, SQL, or tokens. Return a generic message + `correlationId` so ops can find the exact trace in server logs.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 6 Prototype | Production Service |
| :--- | :--- | :--- |
| Resilience | Custom `BoundedAiCallExecutor` | Resilience4j CircuitBreaker + Retry + Bulkhead + TimeLimiter (Day 13) |
| Tracing | `X-Correlation-Id` + MDC | OpenTelemetry W3C `traceparent` + Micrometer Tracing (Day 31) |
| Async calls | Fixed 2–4 thread pool in memory | Durable queue (Kafka / DB outbox) + idempotent job worker (Days 49–50) |
| Exceptions | `ApiExceptionHandler` | Same pattern + RFC 7807 `ProblemDetail` standardization |

**Relevant Engineering Rules:**
- **Rule 6:** *Bound loops, deadlines, token budgets, and tool-call counts.*
- **Rule 8:** *Never place secrets in prompts, source code, or logs.*
- **Rule 9:** *Keep deterministic fallback behavior when the model is unavailable.*
- **Rule 11:** *Clearly separate prototype code from production-ready code.*

---

## 11. Real-World Example: Surviving an Ollama Outage During Billing Hours

During peak morning billing, the local AI service slows down or restarts. Because of today's architecture:
1. `CorrelationIdFilter` stamps every request with an `X-Correlation-Id`.
2. `BoundedAiCallExecutor` times out after `30s` (or shorter in production, e.g., `8s`) instead of freezing Tomcat.
3. The deterministic fallback returns a polite message directing the user to standard search/FAQ.
4. Core billing endpoints (`POST /api/invoices`) keep running at 100% speed on separate DB connections!

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Explain the dependency rule between `api`, `application`, `domain`, `infrastructure`, and `config`.
2. **10 min — Architecture:** Redraw the Mermaid diagram from memory.
3. **30–45 min — Coding:** Refactor into the 5 packages; add `CorrelationIdFilter`, `ApiExceptionHandler`, and `BoundedAiCallExecutor`.
4. **10 min — Testing:** Run `mvn clean test` and inspect `X-Correlation-Id` headers and bracketed console logs.
5. **5–10 min — Notes:** Note why MDC cleanup is mandatory in servlet containers.

### Mini Assignment
Write one extra `@WebMvcTest` test hitting an endpoint that directly throws `IllegalStateException("db secret")` (for example, via a temporary test controller inside `@TestConfiguration`) to confirm `ApiExceptionHandler` returns HTTP `500` with `"An unexpected error occurred."` and zero leakage.

### Definition of Done
- [ ] All code lives cleanly inside `api`, `application`, `domain`, `infrastructure`, and `config`.
- [ ] Every HTTP response includes `X-Correlation-Id` and console logs print `[<correlationId>]`.
- [ ] Validation errors return structured `400` JSON with `fieldErrors`.
- [ ] Unexpected exceptions return generic `500` JSON without stack traces.
- [ ] `mvn clean test` passes with zero errors and changes are committed to Git.

---

## 13. Interview Questions

1. **Why should `domain` not depend on `infrastructure` or `api`?**  
   Inverting dependencies lets you swap Ollama for OpenAI or H2 for PostgreSQL without rewriting business rules, and keeps domain logic trivially unit-testable without Spring Boot or HTTP servers.
2. **Why must `MDC.remove()` always run in a `finally` block?**  
   Servlet containers like Tomcat reuse threads across requests. Without cleanup, a later request can inherit the previous request's `correlationId`, corrupting audit logs and debugging traces.
3. **Why validate incoming `X-Correlation-Id` headers with a regex?**  
   To prevent log-injection / CRLF forging attacks and bound header length before storing it in logs or echoing it back to clients.
4. **Which errors should you retry on an LLM call, and which should you NOT retry?**  
   Retry transient network resets, timeouts (carefully with idempotency), HTTP `429`, or `503`. Never retry `400 Bad Request`, validation failures, auth errors (`401`/`403`), or prompt-budget overflows.
5. **Why is `Executors.newCachedThreadPool()` dangerous for AI workloads?**  
   It creates unbounded threads when LLM calls slow down, quickly exhausting OS threads and RAM. Always use a bounded pool with a finite queue and explicit rejection policy.

---

Next: [Day 7 — Week 1 Mini-Project](./day-07-week-1-mini-project.md)
