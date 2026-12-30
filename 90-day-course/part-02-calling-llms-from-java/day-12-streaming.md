# Day 12 — Streaming with SSE (`SseEmitter`)

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 12 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Spring MVC SseEmitter \| Ollama NDJSON` |
| **Deliverable** | Simulated chunk endpoint `GET /api/chat/stream/demo` + real Ollama NDJSON streaming endpoint `GET /api/chat/stream` with bounded executor and clean disconnect handling |
| **Navigation** | [← Day 11: Structured Output](./day-11-structured-output.md) · [Course Index](../README.md) · [Day 13: Resilience →](./day-13-resilience.md) |

---

## 1. Concept (Simple English + Hinglish)

On a CPU laptop running `qwen3:4b`, generating a 150-token answer with `stream: false` might take **12 seconds**. Users staring at a blank spinner assume your app hung!

With **streaming**, Ollama emits tokens one by one as soon as each token is generated, and your Spring Boot backend forwards them immediately over **Server-Sent Events (SSE)** (`Content-Type: text/event-stream`). **Time-to-First-Token (TTFT)** drops from 12 seconds to under 1 second!

**Hinglish mein samjho:**
Non-streaming mein user tab tak wait karta hai jab tak poora answer ready na ho jaye. Streaming mein jaise-jaise LLM ek-ek word generate karta hai, hum use `SseEmitter` ke through seedha browser/client ko bhejte jaate hain — bilkul ChatGPT ki typing animation jaisa! Aur agar user beech mein browser tab band kar de, toh hum `AtomicBoolean cancelled` flag set karke Ollama stream turant close karte hain taaki CPU aur threads waste na hon.

### Streaming vs Non-Streaming
| Dimension | Non-Streaming (`stream: false`) | Streaming (`stream: true` + SSE) |
| :--- | :--- | :--- |
| **TTFT (First word visible)** | Full generation time (slow) | First token latency (fast) |
| **Best for** | JSON extraction, background jobs, tool calls | User-facing chat UIs, drafting assistants |
| **Client disconnect handling** | Simple HTTP request | Must handle `onTimeout`, `onCompletion`, `onError`, cancellation |
| **Error handling** | Clean HTTP `503` / `502` status code | Once headers (`200 text/event-stream`) are flushed, you must send an SSE `error` event! |

### When NOT to stream
- When extracting structured JSON (Day 11) for immediate backend parsing.
- When backend-to-backend microservices need one atomic validated payload.

---

## 2. Internals (Under the Hood)

### How Ollama NDJSON Streaming Works
When you send `{"model":"qwen3:4b","prompt":"...","stream":true}` to `POST /api/generate`, Ollama responds with `application/x-ndjson` — one standalone JSON object per line (`\n`):

```text
{"model":"qwen3:4b","response":"Spring ","done":false}
{"model":"qwen3:4b","response":"Boot ","done":false}
{"model":"qwen3:4b","response":"streams.","done":false}
{"model":"qwen3:4b","response":"","done":true,"done_reason":"stop","eval_count":3}
```

### How `SseEmitter` Works in Spring MVC (Java 17 — No Virtual Threads!)
1. Controller creates `new SseEmitter(timeoutMillis)` and returns it **immediately**, freeing Tomcat's servlet request thread!
2. Work runs on a **bounded** `ThreadPoolTaskExecutor` (`llmStreamExecutor`, e.g., core=4, max=8, queue=20) — **never** on `ForkJoinPool.commonPool()` (which is shared with parallel streams across the entire JVM!).
3. `RestClient.exchange(...)` opens Ollama's `InputStream` and reads line-by-line via `BufferedReader` without buffering the whole response in memory.
4. Each non-empty `response` token is sent as an SSE event:
   ```text
   id:1
   event:token
   data:Spring 

   ```
5. `onCompletion`, `onTimeout`, and `onError` all flip `cancelled.set(true)` so the worker thread breaks out of the `readLine()` loop, exits the `try-with-resources` block, and **closes the underlying Ollama HTTP stream** immediately!

### Backpressure Note & `SseEmitter` vs WebFlux `Flux`
- **Backpressure:** `SseEmitter` is **blocking push** over a servlet socket. If a slow mobile client cannot drain TCP buffers, `emitter.send(...)` blocks the worker thread until the socket drains, hits timeout, or throws `IOException`. Always bound your executor pool + queue size + SSE timeout so slow clients cannot OOM your JVM.
- **`Flux<ServerSentEvent<String>>` (WebFlux) trade-off:**
  - **Spring MVC + `SseEmitter` (today):** Zero migration, works with blocking JPA/H2/JDBC (Day 10), easy debugging, great for dozens to low hundreds of concurrent streams on a bounded pool.
  - **Spring WebFlux + `Flux` (`WebClient`):** Non-blocking event loop, native Reactor backpressure operators (`onBackpressureBuffer`, `takeUntil`), handles thousands of concurrent idle SSE connections with fewer threads — **but** forces a reactive stack across filters, security, and DB access (never mix blocking JDBC onto Netty event-loop threads!).

> [!NOTE]
> `EventSource` in web browsers only supports HTTP `GET`. That is why our endpoints today use `GET /api/chat/stream/demo?prompt=...` and `GET /api/chat/stream?prompt=...`. For sensitive/long prompts in production web apps, use `fetch()` with `POST` + `ReadableStream` so prompts do not appear in URL logs!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client (curl.exe -N / EventSource)"] -->|"GET /api/chat/stream?prompt=..."| Controller["StreamingChatController"]
    Controller -->|"returns SseEmitter immediately"| Client
    Controller -->|"submits task"| Pool["Bounded Executor (llmStreamExecutor)"]
    Pool -->|"RestClient.exchange (stream: true)"| ClientImpl["OllamaStreamingClient"]
    ClientImpl -->|"NDJSON lines"| Ollama["Local Ollama (/api/generate)"]
    ClientImpl -->|"event: token"| Emitter["SseEmitter"]
    Emitter -->|"text/event-stream"| Client
    Client -.->|"disconnect / timeout"| Cancel["AtomicBoolean cancelled = true"]
    Cancel -.->|"breaks loop + closes InputStream"| ClientImpl
```

### Cumulative Package Tree Diff (from Day 11)

```text
com.example.agentic
├── api/
│   └── StreamingChatController.java                [NEW]
├── config/
│   └── StreamingConfig.java                        [NEW]
└── infrastructure/
    └── ollama/
        └── OllamaStreamingClient.java              [NEW]
```

---

## 4. Dependencies & Configuration

### `pom.xml`
No new dependencies needed! Pure Spring Boot `3.5.16` + Java `17` (no WebFlux, no virtual threads).

### `src/main/resources/application.yml` Delta (Add Under `ai:`)

```yaml
ai:
  streaming:
    emitter-timeout-ms: 120000
    demo-delay-ms: 150
    core-pool-size: 4
    max-pool-size: 8
    queue-capacity: 20
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 1. `src/main/java/com/example/agentic/config/StreamingConfig.java`

```java
package com.example.agentic.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
public class StreamingConfig {

    @Bean(name = "llmStreamExecutor")
    public Executor llmStreamExecutor(
            @Value("${ai.streaming.core-pool-size:4}") int corePoolSize,
            @Value("${ai.streaming.max-pool-size:8}") int maxPoolSize,
            @Value("${ai.streaming.queue-capacity:20}") int queueCapacity
    ) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("llm-stream-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(5);
        executor.initialize();
        return executor;
    }
}
```

### 2. `src/main/java/com/example/agentic/infrastructure/ollama/OllamaStreamingClient.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.config.OllamaProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

@Component
public class OllamaStreamingClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaStreamingClient.class);

    private final RestClient restClient;
    private final OllamaProperties properties;
    private final ObjectMapper objectMapper;

    public OllamaStreamingClient(
            @Qualifier("ollamaRestClient") RestClient restClient,
            OllamaProperties properties,
            ObjectMapper objectMapper
    ) {
        this.restClient = restClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public void streamGenerate(
            String prompt,
            AtomicBoolean cancelled,
            Consumer<String> onToken
    ) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }

        OllamaGenerateRequest request = new OllamaGenerateRequest(
                properties.getModel(),
                prompt,
                true
        );

        restClient.post()
                .uri("/api/generate")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_NDJSON, MediaType.APPLICATION_JSON)
                .body(request)
                .exchange((clientRequest, clientResponse) -> {
                    if (clientResponse.getStatusCode().isError()) {
                        throw new IllegalStateException(
                                "Ollama streaming returned HTTP " + clientResponse.getStatusCode().value()
                        );
                    }

                    try (InputStream body = clientResponse.getBody();
                         BufferedReader reader = new BufferedReader(
                                 new InputStreamReader(body, StandardCharsets.UTF_8))) {
                        String line;
                        while (!cancelled.get() && (line = reader.readLine()) != null) {
                            if (line.isBlank()) {
                                continue;
                            }
                            OllamaGenerateResponse chunk = objectMapper.readValue(line, OllamaGenerateResponse.class);
                            if (chunk.response() != null && !chunk.response().isEmpty()) {
                                onToken.accept(chunk.response());
                            }
                            if (chunk.done()) {
                                log.info(
                                        "Ollama stream finished: model={}, outputTokens={}",
                                        chunk.model(),
                                        chunk.evalCount()
                                );
                                break;
                            }
                        }
                    } catch (IOException ex) {
                        if (cancelled.get()) {
                            log.debug("Ollama stream closed after client cancellation");
                        } else {
                            throw ex;
                        }
                    }
                    return null;
                });
    }
}
```

### 3. `src/main/java/com/example/agentic/api/StreamingChatController.java`

```java
package com.example.agentic.api;

import com.example.agentic.infrastructure.ollama.OllamaStreamingClient;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Validated
@RestController
@RequestMapping("/api/chat/stream")
public class StreamingChatController {

    private static final Logger log = LoggerFactory.getLogger(StreamingChatController.class);

    private final OllamaStreamingClient streamingClient;
    private final Executor streamExecutor;
    private final long emitterTimeoutMs;
    private final long demoDelayMs;

    public StreamingChatController(
            OllamaStreamingClient streamingClient,
            @Qualifier("llmStreamExecutor") Executor streamExecutor,
            @Value("${ai.streaming.emitter-timeout-ms:120000}") long emitterTimeoutMs,
            @Value("${ai.streaming.demo-delay-ms:150}") long demoDelayMs
    ) {
        this.streamingClient = streamingClient;
        this.streamExecutor = streamExecutor;
        this.emitterTimeoutMs = emitterTimeoutMs;
        this.demoDelayMs = demoDelayMs;
    }

    @GetMapping(value = "/demo", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamDemo(
            @RequestParam @NotBlank @Size(max = 500) String prompt
    ) {
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        AtomicBoolean cancelled = registerLifecycleCallbacks(emitter, "demo");

        List<String> chunks = List.of(
                "Streaming ",
                "keeps ",
                "users ",
                "engaged ",
                "for prompt: ",
                prompt.trim()
        );

        submitSafely(emitter, cancelled, () -> {
            int eventId = 1;
            for (String chunk : chunks) {
                if (cancelled.get()) {
                    return;
                }
                sendEvent(emitter, cancelled, eventId++, "token", chunk);
                if (demoDelayMs > 0) {
                    try {
                        Thread.sleep(demoDelayMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        cancelled.set(true);
                        return;
                    }
                }
            }
            if (!cancelled.get()) {
                sendEvent(emitter, cancelled, eventId, "done", "[DONE]");
                emitter.complete();
            }
        });

        return emitter;
    }

    @GetMapping(produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamFromOllama(
            @RequestParam @NotBlank @Size(max = 2000) String prompt
    ) {
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        AtomicBoolean cancelled = registerLifecycleCallbacks(emitter, "ollama");
        AtomicInteger eventId = new AtomicInteger(1);

        submitSafely(emitter, cancelled, () -> {
            streamingClient.streamGenerate(prompt.trim(), cancelled, token ->
                    sendEvent(emitter, cancelled, eventId.getAndIncrement(), "token", token)
            );
            if (!cancelled.get()) {
                sendEvent(emitter, cancelled, eventId.get(), "done", "[DONE]");
                emitter.complete();
            }
        });

        return emitter;
    }

    private AtomicBoolean registerLifecycleCallbacks(SseEmitter emitter, String streamType) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        emitter.onCompletion(() -> {
            cancelled.set(true);
            log.debug("SSE {} stream completed", streamType);
        });
        emitter.onTimeout(() -> {
            cancelled.set(true);
            log.warn("SSE {} stream timed out", streamType);
            emitter.complete();
        });
        emitter.onError(ex -> {
            cancelled.set(true);
            log.debug("SSE {} stream error/disconnect: {}", streamType, ex.getMessage());
        });
        return cancelled;
    }

    private void submitSafely(SseEmitter emitter, AtomicBoolean cancelled, Runnable task) {
        try {
            streamExecutor.execute(() -> {
                try {
                    task.run();
                } catch (Exception ex) {
                    if (!cancelled.get()) {
                        log.error("SSE stream failed: {}", ex.getMessage());
                        sendErrorAndComplete(emitter, "Streaming provider error");
                    }
                }
            });
        } catch (RejectedExecutionException ex) {
            cancelled.set(true);
            log.warn("SSE executor saturated — rejecting stream request");
            sendErrorAndComplete(emitter, "Server busy — too many active streams");
        }
    }

    private void sendEvent(
            SseEmitter emitter,
            AtomicBoolean cancelled,
            int id,
            String eventName,
            String data
    ) {
        if (cancelled.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event()
                    .id(String.valueOf(id))
                    .name(eventName)
                    .data(data));
        } catch (IOException | IllegalStateException ex) {
            cancelled.set(true);
            log.debug("Client disconnected during SSE send");
        }
    }

    private void sendErrorAndComplete(SseEmitter emitter, String message) {
        try {
            emitter.send(SseEmitter.event()
                    .name("error")
                    .data(message));
            emitter.complete();
        } catch (IOException | IllegalStateException ignored) {
            emitter.completeWithError(ignored);
        }
    }
}
```

### 4. Handle `@Validated` Request Param Violations in `GlobalExceptionHandler.java`

Add this handler inside `GlobalExceptionHandler`:

```java
    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(
            jakarta.validation.ConstraintViolationException ex
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                ex.getMessage()
        );
        problem.setTitle("Validation Failed");
        return problem;
    }
```

---

## 6. Windows Commands

```powershell
mvn test
mvn spring-boot:run
```

### 1. Test Simulated SSE Stream (`-N` disables buffering in `curl.exe`!)
```bat
curl.exe -N "http://localhost:8080/api/chat/stream/demo?prompt=Java17"
```

### 2. Test Real Ollama NDJSON -> SSE Stream
```bat
curl.exe -N "http://localhost:8080/api/chat/stream?prompt=Explain+SSE+in+two+short+sentences"
```

### 3. Test Mid-Stream Cancellation
Press `Ctrl+C` while tokens are printing, and verify your Spring Boot debug logs show client disconnect and the worker thread returns cleanly to `llmStreamExecutor`!

---

## 7. Expected Output

### `GET /api/chat/stream/demo?prompt=Java17`
```text
id:1
event:token
data:Streaming 

id:2
event:token
data:keeps 

id:3
event:token
data:users 

id:4
event:token
data:engaged 

id:5
event:token
data:for prompt: 

id:6
event:token
data:Java17

id:7
event:done
data:[DONE]
```

### `GET /api/chat/stream?prompt=...` (Real Ollama)
Tokens stream incrementally as `qwen3:4b` generates them, ending with `event:done` and `data:[DONE]`. If Ollama is stopped, the client receives:
```text
event:error
data:Streaming provider error
```

---

## 8. Tests

### 1. `src/test/java/com/example/agentic/infrastructure/ollama/OllamaStreamingClientTest.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.config.OllamaProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OllamaStreamingClientTest {

    private MockRestServiceServer mockServer;
    private OllamaStreamingClient client;

    @BeforeEach
    void setUp() {
        OllamaProperties properties = new OllamaProperties();
        properties.setBaseUrl("http://localhost:11434");
        properties.setModel("qwen3:4b");

        RestClient.Builder builder = RestClient.builder().baseUrl(properties.getBaseUrl());
        mockServer = MockRestServiceServer.bindTo(builder).build();
        client = new OllamaStreamingClient(builder.build(), properties, new ObjectMapper());
    }

    @Test
    void streamsTokensLineByLineUntilDone() {
        String ndjson = """
                {"model":"qwen3:4b","response":"Hello ","done":false}
                {"model":"qwen3:4b","response":"world!","done":false}
                {"model":"qwen3:4b","response":"","done":true,"eval_count":2}
                """;

        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andExpect(jsonPath("$.stream").value(true))
                .andRespond(withSuccess(ndjson, MediaType.APPLICATION_NDJSON));

        List<String> received = new ArrayList<>();
        client.streamGenerate("Hi", new AtomicBoolean(false), received::add);

        assertThat(received).containsExactly("Hello ", "world!");
        mockServer.verify();
    }

    @Test
    void stopsReadingWhenCancelledMidStream() {
        String ndjson = """
                {"model":"qwen3:4b","response":"one ","done":false}
                {"model":"qwen3:4b","response":"two ","done":false}
                {"model":"qwen3:4b","response":"three","done":true}
                """;

        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andRespond(withSuccess(ndjson, MediaType.APPLICATION_NDJSON));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        List<String> received = new ArrayList<>();
        client.streamGenerate("Count", cancelled, token -> {
            received.add(token);
            cancelled.set(true);
        });

        assertThat(received).containsExactly("one ");
        mockServer.verify();
    }

    @Test
    void throwsIllegalStateExceptionOnUpstreamHttpError() {
        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> client.streamGenerate("Hi", new AtomicBoolean(false), t -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Ollama streaming returned HTTP 500");
        mockServer.verify();
    }
}
```

### 2. `src/test/java/com/example/agentic/api/StreamingChatControllerTest.java`

```java
package com.example.agentic.api;

import com.example.agentic.infrastructure.ollama.OllamaStreamingClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(StreamingChatController.class)
@Import(StreamingChatControllerTest.SyncExecutorConfig.class)
@TestPropertySource(properties = "ai.streaming.demo-delay-ms=0")
class StreamingChatControllerTest {

    @TestConfiguration
    static class SyncExecutorConfig {
        @Bean(name = "llmStreamExecutor")
        Executor llmStreamExecutor() {
            return new SyncTaskExecutor();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OllamaStreamingClient streamingClient;

    @Test
    void streamDemoEmitsTokenEventsAndDoneMarker() throws Exception {
        MvcResult asyncResult = mockMvc.perform(get("/api/chat/stream/demo")
                        .param("prompt", "hello"))
                .andExpect(request().asyncStarted())
                .andReturn();

        MvcResult finalResult = mockMvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn();

        String body = finalResult.getResponse().getContentAsString();
        assertThat(body).contains("event:token");
        assertThat(body).contains("data:Streaming ");
        assertThat(body).contains("data:hello");
        assertThat(body).contains("event:done");
        assertThat(body).contains("data:[DONE]");
    }

    @Test
    void streamDemoRejectsBlankPrompt() throws Exception {
        mockMvc.perform(get("/api/chat/stream/demo")
                        .param("prompt", "   "))
                .andExpect(status().isBadRequest());
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| `curl.exe` shows nothing for 10s, then dumps all events at once | Forgot `-N` flag on `curl.exe`, or a reverse proxy (Nginx) buffered the response. | Use `curl.exe -N` locally; in prod Nginx set `proxy_buffering off;` and `X-Accel-Buffering: no`. |
| `IllegalStateException: ResponseBodyEmitter has already completed` | Tried to call `emitter.send(...)` after timeout/disconnect or from multiple threads. | Guard with `AtomicBoolean cancelled` and catch `IllegalStateException`/`IOException`. |
| `RejectedExecutionException` under load | All `llmStreamExecutor` threads and queue slots are busy. | Expected fail-fast protection! Tune pool size or return HTTP `429`/`503` SSE error event cleanly. |
| `AsyncRequestTimeoutException` in server logs | Default Spring MVC async timeout (30s) shorter than CPU model inference. | Explicitly pass `emitterTimeoutMs` (e.g. `120000`) to `new SseEmitter(emitterTimeoutMs)`. |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **HTTP Method for Prompts** | `GET` (compatible with `EventSource`) | `POST` + `fetch()` `ReadableStream` for long/sensitive prompts (never put PII in URLs!) |
| **Concurrency** | Bounded `ThreadPoolTaskExecutor` (4–8 threads) | Load-tested per-pod concurrency cap + HTTP `429` admission control + Nginx `proxy_buffering off` |
| **Backpressure** | Blocking `SseEmitter.send` | Monitor slow consumers or adopt WebFlux `Flux` if handling 1,000+ concurrent streams |
| **Observability** | `log.info` on stream end | Track TTFT (Time-to-First-Token), active SSE count, disconnect rate, and total tokens |

### Engineering Rules Applied Today
- **Rule 6 (Bound resources & deadlines):** Bounded executor pool, bounded queue capacity, explicit `SseEmitter` timeout.
- **Rule 8 (Protect sensitive text):** Warned explicitly not to pass secrets/PII in `GET` query params.
- **Rule 11 (Separate prototype vs prod):** Documented `SseEmitter` vs WebFlux trade-offs clearly.

---

## 11. Real-World Example: Live Support Drafting Assistant

A wholesale distributor's customer-service dashboard streams drafted email replies directly into the agent's text box via SSE:
- The first word appears in **<1 second**, so the human support rep immediately sees if the draft is going in the right direction.
- If the rep sees a wrong direction and clicks **Stop Generating**, the frontend closes the connection, triggering `onCompletion`/`onError` → `cancelled.set(true)` → closing Ollama's stream immediately and freeing GPU/CPU capacity for the next rep!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Compare blocking vs SSE streaming and `SseEmitter` vs WebFlux `Flux`.
2. **10 min:** Trace how `AtomicBoolean cancelled` stops Ollama reads on disconnect.
3. **40 min:** Build `StreamingConfig`, `OllamaStreamingClient`, and `StreamingChatController`.
4. **20 min:** Write and run `OllamaStreamingClientTest` and `StreamingChatControllerTest`.
5. **5–10 min:** Run `curl.exe -N` against both `/demo` and live `/api/chat/stream`, and test `Ctrl+C` cancellation.

### Hands-on Assignment
Add an `event:meta` event right after `event:done` emitting `{"tokenCount": N}` from Ollama's final chunk (`evalCount`), and assert it in `OllamaStreamingClientTest`.

### Definition of Done
- [ ] `GET /api/chat/stream/demo` streams SSE events cleanly with `curl.exe -N`.
- [ ] `GET /api/chat/stream` streams real Ollama NDJSON tokens incrementally.
- [ ] Executor is bounded (never `ForkJoinPool.commonPool()`).
- [ ] `onCompletion`, `onTimeout`, and `onError` all flip `cancelled` and avoid leaked streams.
- [ ] Pure Java 17 (no virtual threads, no WebFlux migration).
- [ ] All unit and async `MockMvc` tests pass.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why should you never run blocking `OllamaStreamingClient` calls on `ForkJoinPool.commonPool()`?**
   **A:** `commonPool()` is sized to CPU cores and shared across the JVM. Blocking I/O calls quickly starve it, freezing parallel streams and unrelated `CompletableFuture` tasks across the app.

2. **Q: How do you test an `SseEmitter` controller endpoint in Spring Boot `MockMvc`?**
   **A:** Perform the initial request and assert `request().asyncStarted()`, then pass the returned `MvcResult` into `mockMvc.perform(asyncDispatch(asyncResult))` to assert status, `text/event-stream`, and streamed body content.

3. **Q: Why can't you simply return HTTP `503` if Ollama fails halfway through an SSE stream?**
   **A:** Once the first chunk is flushed, HTTP `200 OK` headers are already committed on the wire. Mid-stream failures must be signaled as a named SSE `event:error` followed by completing the emitter.

4. **Q: What is the trade-off between Spring MVC `SseEmitter` and Spring WebFlux `Flux` for LLM streaming?**
   **A:** `SseEmitter` stays on the servlet stack (compatible with blocking JPA/JDBC, simpler debugging) at the cost of one thread per active stream. WebFlux `Flux` scales to thousands of concurrent idle streams with backpressure, but requires a non-blocking stack end-to-end.

5. **Q: Why does a client disconnect NOT automatically stop your backend from reading Ollama's stream?**
   **A:** Unless your worker loop checks a cancellation flag flipped by `onCompletion`/`onTimeout`/`onError`, it keeps consuming Ollama tokens and wasting GPU/CPU until the model finishes generating or the next `emitter.send(...)` throws `IOException`.
