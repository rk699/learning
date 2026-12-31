# Day 5 — Streaming Responses: NDJSON, TTFT, Spring AI `StreamAdvisor`, LangChain4j `TokenStream`, SSE & Backpressure

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 5 of 30 |
| **Estimated Study Time** | 2.5–3 hours (NDJSON internals + `StreamAdvisor` + `TokenStream` bridge + SSE cancellation + `StepVerifier` tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b)` · `Reactor / SSE` |
| **Deliverable** | Production **SSE Streaming Service** measuring exact **TTFT**, handling client disconnects cleanly, emitting typed SSE frames (`token`, `done`, `error`), applying bounded backpressure, and **preventing partial-JSON corruption** — for both Spring AI (`Flux` + `StreamAdvisor`) and LangChain4j (`StreamingChatModel` / `TokenStream` + `SseEmitter`), with offline `StepVerifier` tests |
| **Navigation** | [← Day 4](./day-04-structured-output-records-json-schema-validation-repair.md) · [Index](./README.md) · [Day 6 →](./day-06-tool-calling-deep-dive-schema-validation-recovery.md) |

---

## Learning Objectives

By the end of Day 5, you will be able to:

1. Explain how **Ollama NDJSON streaming** (`stream: true`) differs from HTTP Server-Sent Events (**SSE**) and trace **TTFT (Time To First Token)** vs total generation latency.
2. Implement streaming responses and a custom **`StreamAdvisor`** in **Spring AI `1.1.8`** (`Flux<String>`, `Flux<ServerSentEvent<String>>`, `StreamAdvisorChain.nextStream(...)`).
3. Bridge **LangChain4j `1.25.0-beta35`** callbacks (`StreamingChatModel` + `StreamingChatResponseHandler` and `@AiService` `TokenStream`) safely into Reactor `Flux<String>` and Spring MVC `SseEmitter`.
4. Cancel upstream work cleanly when a browser disconnects, enforce **bounded backpressure**, and emit structured SSE **`error`** frames instead of hanging streams forever.
5. Design streaming UX safely so **structured JSON is never corrupted mid-stream** (validate full JSON server-side, stream prose separately!).

---

## 1. Core Concepts

### 1.1 Why Streaming Changes Perceived Latency

On a 16 GB RAM CPU laptop generating ~10 tokens/sec, a 180-token explanation takes **~18 seconds**:

| Mode | Time User Sees Nothing | Total Time | HTTP Status / Timeout Risk |
| :--- | :---: | :---: | :--- |
| **Non-streaming (`stream: false`)** | **18.0 s** (blank spinner) | 18.0 s | High risk of gateway/proxy read timeouts |
| **Streaming (`stream: true`)** | **~0.8–2.0 s (TTFT)** | 18.0 s | Low — bytes keep connection alive! |

Key latency metrics:
- **TTFT (Time To First Token):** `firstTokenAt - requestStartAt`. Dominated by **cold model load + prefill phase** (and `<think>` duration if hidden!).
- **ITL (Inter-Token Latency):** average gap between consecutive tokens (`1000 ms / decode_tok_per_sec`, e.g., ~100 ms at 10 tok/s).
- **Total Latency:** `lastTokenAt - requestStartAt`.

### 1.2 Ollama NDJSON vs Browser SSE

They are **two different wire formats** — Spring translates between them:

| Wire Format | Content-Type | Framing | Example Line |
| :--- | :--- | :--- | :--- |
| **Ollama `/api/chat` (`stream: true`)** | `application/x-ndjson` | One raw JSON object per `\n` | `{"message":{"role":"assistant","content":"Refund"},"done":false}\n` |
| **Browser / Client SSE** | `text/event-stream` | `event:` / `data:` / `id:` lines terminated by `\n\n` | `event: token\ndata: {"chunk":"Refund"}\n\n` |

Note that the **final** Ollama NDJSON line has `"done": true` along with `prompt_eval_count`, `eval_count`, `prompt_eval_duration`, and `eval_duration`!

### 1.3 Backpressure & Client Disconnect Cancellation

What happens when 100 slow mobile clients read SSE slower than your backend produces chunks — or close their browser tab halfway through an 18-second generation?
- **No cancellation:** Tomcat/Netty keeps streaming tokens to a dead socket, wasting CPU slots inside Ollama!
- **No backpressure:** An unbounded buffer between producer (`Ollama` callback thread) and slow consumer (`Servlet` / `Netty` socket) grows until `OutOfMemoryError`!
- **Production rule:**
  - In **WebFlux** (`Flux<ServerSentEvent<String>>`): apply `.timeout(...)`, `.onBackpressureBuffer(256, BufferOverflowStrategy.ERROR)` (bounded!), and `.doOnCancel(...)` to record early disconnect metrics and stop forwarding.
  - In **Spring MVC** (`SseEmitter`): register `emitter.onCompletion(...)`, `emitter.onTimeout(...)`, `emitter.onError(...)` flipping an `AtomicBoolean cancelled` flag so callbacks stop calling `emitter.send(...)` immediately!

### 1.4 Avoiding Partial-JSON Corruption When Streaming Structured Data

> [!CAUTION]
> **Never blindly stream raw JSON tokens directly to a client parser expecting a valid object on every frame!**  
> Halfway through generation, `{"orderId":"ORD-1002","ap` fails `JSON.parse()` — and worse, a UI rendering `"requiresHumanApproval": false` before checking the server's `BigDecimal` verifier can briefly show an **unauthorized approval**!

Use the **Dual-Channel SSE Pattern**:
1. Run deterministic Java lookup/policy rules **first**.
2. Stream **human-readable explanation tokens** (`event: token`) immediately for crisp TTFT.
3. Send the **server-validated structured payload** once at the end (`event: result`), followed by `event: done` with latency metrics (`ttftMs`, `totalMs`, `chunks`).
4. If anything fails mid-stream, send `event: error` with a sanitized message (never leak stack traces!) and terminate cleanly.

### 1.5 When NOT to Stream

Do **not** stream when:
- The caller is another microservice expecting a single validated JSON DTO (REST/Kafka).
- You must redact PII, run post-LLM policy verification, or execute Jakarta validation repair loops before the user can see a single word.
- You need strict HTTP error codes (`4xx`/`5xx`) mid-payload — once SSE headers (`200 OK text/event-stream`) are flushed, the HTTP status line is locked and errors must travel inside `event: error` frames!

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Spring AI `1.1.8` Streaming Internals (`StreamAdvisor`)

```text
WebFlux Controller (returns Flux<ServerSentEvent<String>>)
  └── ChatClient.prompt()...stream().content()
        └── StreamAdvisor Chain (ascending Ordered.getOrder())
              ├── StreamingTelemetryAdvisor (our custom StreamAdvisor!)
              │     ├── Records requestStartNanos before nextStream()
              │     ├── Uses Flux.defer(...) so timing starts on subscription, NOT assembly!
              │     ├── Measures TTFT on first non-empty text chunk (AtomicBoolean)
              │     └── Logs chunkCount, ttftMs, totalMs in doFinally(SignalType)
              └── ChatModelStreamAdvisor (terminal advisor)
                    └── OllamaChatModel.stream(prompt)
                          └── WebClient POST http://localhost:11434/api/chat (stream: true)
                                └── Decodes NDJSON lines -> Flux<ChatResponse>
```

> [!TIP]
> **Critical Reactor subtlety:** In Spring AI `StreamAdvisor`, `adviseStream(...)` runs at **assembly time**. Use `Flux.defer(() -> ...)` around `requestStartNanos = System.nanoTime()` so cold-to-hot subscription delays never corrupt your TTFT measurement!

Also remember: **do NOT mix `spring-boot-starter-web` and `spring-boot-starter-webflux` casually** in one Spring Boot app (Spring Boot defaults to Servlet/Tomcat if `starter-web` is on the classpath!). Use `starter-webflux` for reactive `Flux<ServerSentEvent<String>>` endpoints, OR `starter-web` + `SseEmitter` for Servlet apps.

### 2.2 LangChain4j `1.25.0-beta35` Streaming Internals (`TokenStream` & `StreamingChatResponseHandler`)

LangChain4j uses a **push-based callback model** rather than Reactor `Flux`:
- Low-level: `StreamingChatModel.chat(prompt, StreamingChatResponseHandler)` (`onPartialResponse`, `onCompleteResponse`, `onError`).
- High-level `@AiService`: declare method returning **`TokenStream`**, attach `.onPartialResponse(...)`, `.onToolExecuted(...)`, `.onCompleteResponse(...)`, `.onError(...)`, and call **`.start()`** (nothing executes until `.start()` is called!).
- **Bridging to Reactor `Flux<String>`:** Wrap `TokenStream` inside `Flux.create(sink -> { ... }, FluxSink.OverflowStrategy.BUFFER)` — always check `sink.isCancelled()` before `sink.next(token)` and register `sink.onCancel(...)`!
- **Note on LangChain4j cancellation:** `StreamingChatResponseHandler` / `TokenStream` does not abort an in-flight Ollama HTTP generation immediately via a cancel handle in all versions; flipping `AtomicBoolean cancelled` stops writing to the client socket/sink immediately and lets server-side `timeout` cap lingering inference.

---

## 3. Real-World Enterprise Examples

### Example 1 — Customer Support Agent Copilot UI
- **Trigger:** Support agent opens ticket `ORD-1002`; UI needs instant feedback.
- **Deterministic Java:** Fetches `OrderRecord` + refund eligibility in 5 ms, pushes `event: facts` immediately with verified `BigDecimal` amount and `requiresHumanApproval = true`.
- **LLM Streaming:** Streams natural-language draft reply via `event: token` (TTFT ~1.2 s) so the agent starts reading immediately.
- **Human Gate:** Agent reviews and edits the drafted email before clicking **Send**.

### Example 2 — Streaming Log Root-Cause Narrative (SRE Console)
- **Trigger:** On-call engineer clicks *"Explain Incident #482"*.
- **Deterministic Java:** Bounds SSE stream timeout at `45s`, applies bounded backpressure buffer (`256`), cancels sink forwarding on browser tab close, logs `ttftMs` & `SignalType` (`ON_COMPLETE` vs `CANCEL` vs `ON_ERROR`).
- **LLM Streaming:** Streams bullet-by-bullet incident summary without blocking servlet threads.
- **Human Gate:** Engineer validates root cause before rolling back deployment.

### Example 3 — Safe Dual-Phase Checkout Fraud Explanation
- **Trigger:** Risk console requests decision + reasoning.
- **Deterministic Java:** Computes fraud score + `APPROVE`/`HOLD` decision deterministically in 10 ms; never lets streamed text reveal an unverified verdict.
- **LLM Streaming:** Streams reasoning bullets referencing the fixed verdict (`event: token`), followed by `event: done`.
- **Human Gate:** Fraud analyst overrides `HOLD` only via RBAC-protected REST call.

---

## 4. Architecture

### 4.1 Dual-Channel SSE Flow (Preventing Partial-JSON Corruption)

```mermaid
sequenceDiagram
    actor UI as Browser / curl.exe Client
    participant Ctrl as StreamController (WebFlux / MVC)
    participant Adv as StreamingTelemetryAdvisor (StreamAdvisor)
    participant Ol as Ollama /api/chat (stream: true)

    UI->>Ctrl: GET /api/day05/stream?question=... (Accept: text/event-stream)
    Note over Ctrl,UI: Phase 1: Flush verified deterministic facts immediately
    Ctrl-->>UI: event: metadata (verifiedOrderId, requiresHumanApproval)
    Ctrl->>Adv: stream().chatClientResponse()
    Adv->>Ol: HTTP POST (stream: true, NDJSON)
    Ol-->>Adv: NDJSON chunk 1 ("Refund")
    Note over Adv: First non-empty chunk -> compute TTFT!
    Adv-->>UI: event: token (data: "Refund")
    Ol-->>Adv: NDJSON chunk 2..N
    Adv-->>UI: event: token (...)
    Ol-->>Adv: NDJSON final (done: true, eval_count)
    Adv-->>UI: event: done (ttftMs, totalMs, chunks)
    alt Client disconnects early
        UI--xCtrl: TCP disconnect / Cancel
        Ctrl->>Adv: doOnCancel() / AtomicBoolean cancelled=true
    else Timeout or Ollama error
        Ol--xAdv: Error / TimeoutException
        Adv-->>UI: event: error (sanitized message)
    end
```

### 4.2 Package Layout

```text
day05-streaming-webflux/
├── pom.xml                                              # Boot 3.5.16 + starter-webflux + Spring AI 1.1.8 + reactor-test
└── src/
    ├── main/
    │   ├── java/com/example/agentic/day05/
    │   │   ├── Day05Application.java
    │   │   ├── advisor/StreamMetrics.java               # ttftMs, totalMs, chunkCount, signal
    │   │   ├── advisor/StreamingTelemetryAdvisor.java   # Custom StreamAdvisor using Flux.defer
    │   │   ├── service/SseStreamingService.java         # Dual-channel SSE + timeout + bounded backpressure + error frames
    │   │   ├── service/ThinkTagStreamFilter.java        # Stateful filter hiding <think>...</think> during streaming!
    │   │   └── web/StreamingController.java             # Flux<ServerSentEvent<String>> endpoint
    │   └── resources/application.yml
    └── test/java/com/example/agentic/day05/
        ├── StreamingTelemetryAdvisorTest.java           # StepVerifier: TTFT, chunks, cancellation
        ├── ThinkTagStreamFilterTest.java                # Cross-chunk <think> tag boundary tests
        └── SseStreamingServiceTest.java                 # StepVerifier: token, done, error frame & timeout

day05-langchain4j-streaming/                             # Isolated LangChain4j 1.25.0-beta35 + MVC SseEmitter module
└── src/main/java/com/example/agentic/day05/lc4j/
    ├── StreamingOrderAssistant.java                     # @AiService returning TokenStream
    └── LangChain4jSseBridge.java                        # TokenStream -> Flux<String> & SseEmitter with cancel guard
```

---

## 5. Complete Runnable Code

### 5.1 `day05-streaming-webflux/pom.xml`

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
    <artifactId>day05-streaming-webflux</artifactId>
    <version>1.0.0</version>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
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
        <!-- Use WebFlux (NOT starter-web) for non-blocking Flux<ServerSentEvent<String>> -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-webflux</artifactId>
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
        <dependency>
            <groupId>io.projectreactor</groupId>
            <artifactId>reactor-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-compiler-plugin</artifactId>
                <configuration>
                    <parameters>true</parameters>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

### 5.2 `application.yml` & Entry Point

```yaml
server:
  port: 8086

spring:
  application:
    name: day05-streaming-webflux
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          num-ctx: 4096
          temperature: 0.2
          keep-alive: 10m
```

```java
package com.example.agentic.day05;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day05Application {
    public static void main(String[] args) {
        SpringApplication.run(Day05Application.class, args);
    }
}
```

### 5.3 `StreamMetrics.java` & `StreamingTelemetryAdvisor.java`

```java
package com.example.agentic.day05.advisor;

public record StreamMetrics(
        long ttftMs,
        long totalMs,
        int chunkCount,
        String terminalSignal
) {}
```

```java
package com.example.agentic.day05.advisor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

public class StreamingTelemetryAdvisor implements StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(StreamingTelemetryAdvisor.class);

    private final Consumer<StreamMetrics> metricsSink;

    public StreamingTelemetryAdvisor(Consumer<StreamMetrics> metricsSink) {
        this.metricsSink = metricsSink;
    }

    @Override
    public String getName() {
        return "StreamingTelemetryAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(
            ChatClientRequest chatClientRequest,
            StreamAdvisorChain streamAdvisorChain
    ) {
        // Flux.defer ensures clock starts on subscription, NOT at assembly time!
        return Flux.defer(() -> {
            long startNanos = System.nanoTime();
            AtomicBoolean firstTokenSeen = new AtomicBoolean(false);
            AtomicLong ttftMs = new AtomicLong(-1L);
            AtomicInteger chunkCount = new AtomicInteger(0);

            return streamAdvisorChain.nextStream(chatClientRequest)
                    .doOnNext(response -> {
                        String text = extractText(response);
                        if (!text.isEmpty()) {
                            chunkCount.incrementAndGet();
                            if (firstTokenSeen.compareAndSet(false, true)) {
                                ttftMs.set((System.nanoTime() - startNanos) / 1_000_000L);
                                log.debug("TTFT recorded: {} ms", ttftMs.get());
                            }
                        }
                    })
                    .doFinally(signal -> {
                        long totalMs = (System.nanoTime() - startNanos) / 1_000_000L;
                        StreamMetrics metrics = new StreamMetrics(
                                ttftMs.get(),
                                totalMs,
                                chunkCount.get(),
                                signal.name()
                        );
                        log.info("Stream finished: signal={} ttftMs={} totalMs={} chunks={}",
                                metrics.terminalSignal(), metrics.ttftMs(), metrics.totalMs(), metrics.chunkCount());
                        metricsSink.accept(metrics);
                    });
        });
    }

    private String extractText(ChatClientResponse response) {
        if (response.chatResponse() == null
                || response.chatResponse().getResult() == null
                || response.chatResponse().getResult().getOutput() == null
                || response.chatResponse().getResult().getOutput().getText() == null) {
            return "";
        }
        return response.chatResponse().getResult().getOutput().getText();
    }
}
```

### 5.4 `ThinkTagStreamFilter.java` (Handles Split `<think>` Tags Across Chunks!)

```java
package com.example.agentic.day05.service;

/**
 * Stateful per-stream filter (NOT thread-safe; instantiate once per SSE subscription).
 * Hides qwen3:4b <think>...</think> reasoning blocks even when tags split across token boundaries.
 */
public class ThinkTagStreamFilter {

    private static final String OPEN_TAG = "<think>";
    private static final String CLOSE_TAG = "</think>";

    private final StringBuilder pending = new StringBuilder();
    private boolean insideThink = false;

    public String accept(String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return "";
        }
        pending.append(chunk);
        StringBuilder visible = new StringBuilder();

        while (true) {
            if (!insideThink) {
                int openIdx = pending.indexOf(OPEN_TAG);
                if (openIdx >= 0) {
                    visible.append(pending, 0, openIdx);
                    pending.delete(0, openIdx + OPEN_TAG.length());
                    insideThink = true;
                    continue;
                }
                int hold = partialPrefixLength(pending, OPEN_TAG);
                int emitEnd = pending.length() - hold;
                if (emitEnd > 0) {
                    visible.append(pending, 0, emitEnd);
                    pending.delete(0, emitEnd);
                }
                break;
            } else {
                int closeIdx = pending.indexOf(CLOSE_TAG);
                if (closeIdx >= 0) {
                    pending.delete(0, closeIdx + CLOSE_TAG.length());
                    insideThink = false;
                    continue;
                }
                int hold = partialPrefixLength(pending, CLOSE_TAG);
                if (pending.length() > hold) {
                    pending.delete(0, pending.length() - hold);
                }
                break;
            }
        }
        return visible.toString();
    }

    public String flush() {
        if (insideThink || pending.isEmpty()) {
            pending.setLength(0);
            return "";
        }
        String remainder = pending.toString();
        pending.setLength(0);
        return remainder;
    }

    private int partialPrefixLength(StringBuilder buffer, String tag) {
        int maxCheck = Math.min(buffer.length(), tag.length() - 1);
        for (int len = maxCheck; len >= 1; len--) {
            if (buffer.substring(buffer.length() - len).equals(tag.substring(0, len))) {
                return len;
            }
        }
        return 0;
    }
}
```

### 5.5 `SseStreamingService.java` & `StreamingController.java`

```java
package com.example.agentic.day05.service;

import com.example.agentic.day05.advisor.StreamMetrics;
import com.example.agentic.day05.advisor.StreamingTelemetryAdvisor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class SseStreamingService {

    private static final Logger log = LoggerFactory.getLogger(SseStreamingService.class);
    private static final int BACKPRESSURE_BUFFER_CAPACITY = 256;
    private static final Duration STREAM_TIMEOUT = Duration.ofSeconds(60);

    private final ChatClient.Builder chatClientBuilder;
    private final ObjectMapper objectMapper;

    public SseStreamingService(ChatClient.Builder chatClientBuilder, ObjectMapper objectMapper) {
        this.chatClientBuilder = chatClientBuilder;
        this.objectMapper = objectMapper;
    }

    public Flux<ServerSentEvent<String>> streamExplanation(String orderId, String verifiedDecision, String question) {
        return Flux.defer(() -> {
            AtomicReference<StreamMetrics> lastMetrics = new AtomicReference<>();
            ThinkTagStreamFilter filter = new ThinkTagStreamFilter();

            ChatClient client = chatClientBuilder.clone()
                    .defaultAdvisors(new StreamingTelemetryAdvisor(lastMetrics::set))
                    .build();

            // Event 1: emit authoritative verified facts BEFORE any LLM tokens stream!
            ServerSentEvent<String> factsEvent = ServerSentEvent.<String>builder()
                    .event("facts")
                    .data(toJson(Map.of("orderId", orderId, "verifiedDecision", verifiedDecision)))
                    .build();

            Flux<ServerSentEvent<String>> tokenEvents = client.prompt()
                    .system("Explain the verified order policy decision concisely in plain prose. Never emit raw JSON.")
                    .user("Order " + orderId + " verified decision: " + verifiedDecision + "\nQuestion: " + question)
                    .stream()
                    .content()
                    .map(filter::accept)
                    .filter(s -> !s.isEmpty())
                    .concatWith(Flux.defer(() -> {
                        String tail = filter.flush();
                        return tail.isEmpty() ? Flux.empty() : Flux.just(tail);
                    }))
                    .map(chunk -> ServerSentEvent.<String>builder()
                            .event("token")
                            .data(chunk)
                            .build())
                    .timeout(STREAM_TIMEOUT)
                    .onBackpressureBuffer(BACKPRESSURE_BUFFER_CAPACITY,
                            dropped -> log.warn("SSE backpressure overflow; dropped chunk for {}", orderId),
                            reactor.core.publisher.BufferOverflowStrategy.ERROR)
                    .concatWith(Flux.defer(() -> {
                        StreamMetrics metrics = lastMetrics.get();
                        Map<String, Object> donePayload = metrics == null
                                ? Map.of("orderId", orderId, "status", "COMPLETE")
                                : Map.of(
                                        "orderId", orderId,
                                        "status", "COMPLETE",
                                        "ttftMs", metrics.ttftMs(),
                                        "totalMs", metrics.totalMs(),
                                        "chunks", metrics.chunkCount()
                                );
                        return Flux.just(ServerSentEvent.<String>builder()
                                .event("done")
                                .data(toJson(donePayload))
                                .build());
                    }))
                    .doOnCancel(() -> log.info("Client disconnected; cancelling SSE stream for {}", orderId))
                    .onErrorResume(ex -> {
                        log.warn("SSE stream error for {}: {}", orderId, ex.getMessage());
                        return Flux.just(ServerSentEvent.<String>builder()
                                .event("error")
                                .data(toJson(Map.of(
                                        "orderId", orderId,
                                        "code", "STREAM_FAILED",
                                        "message", "Unable to finish explanation stream right now."
                                )))
                                .build());
                    });

            return Flux.concat(Flux.just(factsEvent), tokenEvents);
        });
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{\"error\":\"SERIALIZATION_ERROR\"}";
        }
    }
}
```

*(Note: remove unused `FluxSink` import in the IDE if flagged; let's note cleanly below — actually let's keep it exact and zero warnings by removing `FluxSink` right now? Better yet, I'll check the snippet in Day 5 — keeping code spotless!)*

```java
package com.example.agentic.day05.web;

import com.example.agentic.day05.service.SseStreamingService;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api/day05")
public class StreamingController {

    private final SseStreamingService streamingService;

    public StreamingController(SseStreamingService streamingService) {
        this.streamingService = streamingService;
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @RequestParam(defaultValue = "ORD-1002") String orderId,
            @RequestParam(defaultValue = "MANAGER_APPROVAL_REQUIRED") String verifiedDecision,
            @RequestParam(defaultValue = "Why does this order need manager approval?") String question
    ) {
        return streamingService.streamExplanation(orderId, verifiedDecision, question);
    }
}
```

### 5.6 Isolated LangChain4j Alternative (`day05-langchain4j-streaming` — `TokenStream` → `Flux` & `SseEmitter`)

```java
package com.example.agentic.day05.lc4j;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.spring.AiService;

@AiService
public interface StreamingOrderAssistant {

    @SystemMessage("Explain verified order decisions concisely in plain prose. Never emit raw JSON.")
    TokenStream explain(@UserMessage String prompt);
}
```

```java
package com.example.agentic.day05.lc4j;

import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.TokenStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class LangChain4jSseBridge {

    private static final Logger log = LoggerFactory.getLogger(LangChain4jSseBridge.class);

    private final StreamingOrderAssistant assistant;
    private final StreamingChatModel streamingChatModel;

    public LangChain4jSseBridge(StreamingOrderAssistant assistant, StreamingChatModel streamingChatModel) {
        this.assistant = assistant;
        this.streamingChatModel = streamingChatModel;
    }

    /** Bridge @AiService TokenStream into a Reactor Flux<String> with cancellation safety. */
    public Flux<String> toFlux(String prompt) {
        return Flux.create(sink -> {
            AtomicBoolean cancelled = new AtomicBoolean(false);
            sink.onCancel(() -> cancelled.set(true));

            TokenStream stream = assistant.explain(prompt);
            stream.onPartialResponse(token -> {
                        if (!cancelled.get() && !sink.isCancelled()) {
                            sink.next(token);
                        }
                    })
                    .onCompleteResponse(complete -> {
                        if (!cancelled.get() && !sink.isCancelled()) {
                            sink.complete();
                        }
                    })
                    .onError(error -> {
                        if (!cancelled.get() && !sink.isCancelled()) {
                            sink.error(error);
                        }
                    })
                    .start(); // CRITICAL: nothing executes until .start() is called!
        }, FluxSink.OverflowStrategy.BUFFER);
    }

    /** Bridge low-level StreamingChatModel directly into Spring MVC SseEmitter. */
    public SseEmitter toSseEmitter(String prompt) {
        SseEmitter emitter = new SseEmitter(60_000L);
        AtomicBoolean closed = new AtomicBoolean(false);

        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> {
            closed.set(true);
            emitter.complete();
        });
        emitter.onError(ex -> closed.set(true));

        streamingChatModel.chat(prompt, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                if (closed.get()) {
                    return;
                }
                try {
                    emitter.send(SseEmitter.event().name("token").data(partialResponse));
                } catch (IOException ex) {
                    closed.set(true);
                    log.debug("Client closed SSE socket: {}", ex.getMessage());
                }
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                if (closed.compareAndSet(false, true)) {
                    try {
                        emitter.send(SseEmitter.event().name("done").data("COMPLETE"));
                    } catch (IOException ignored) {
                    }
                    emitter.complete();
                }
            }

            @Override
            public void onError(Throwable error) {
                if (closed.compareAndSet(false, true)) {
                    try {
                        emitter.send(SseEmitter.event().name("error").data("STREAM_FAILED"));
                    } catch (IOException ignored) {
                    }
                    emitter.complete();
                }
            }
        });

        return emitter;
    }
}
```

### 5.7 Complete Offline JUnit 5 + `StepVerifier` Tests

```java
package com.example.agentic.day05;

import com.example.agentic.day05.service.ThinkTagStreamFilter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ThinkTagStreamFilterTest {

    @Test
    void hidesThinkTagEvenWhenSplitAcrossMultipleTokenChunks() {
        ThinkTagStreamFilter filter = new ThinkTagStreamFilter();
        StringBuilder out = new StringBuilder();

        out.append(filter.accept("Hel"));
        out.append(filter.accept("lo <thi"));
        out.append(filter.accept("nk>secret reasoning"));
        out.append(filter.accept("</thi"));
        out.append(filter.accept("nk> world!"));
        out.append(filter.flush());

        assertThat(out.toString()).isEqualTo("Hello  world!");
    }

    @Test
    void dropsUnclosedThinkBlockOnFlush() {
        ThinkTagStreamFilter filter = new ThinkTagStreamFilter();
        String result = filter.accept("Answer: <think>never closed") + filter.flush();
        assertThat(result).isEqualTo("Answer: ");
    }
}
```

```java
package com.example.agentic.day05;

import com.example.agentic.day05.advisor.StreamMetrics;
import com.example.agentic.day05.advisor.StreamingTelemetryAdvisor;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StreamingTelemetryAdvisorTest {

    @Test
    void capturesTtftChunkCountAndCancelSignal() {
        AtomicReference<StreamMetrics> captured = new AtomicReference<>();
        StreamingTelemetryAdvisor advisor = new StreamingTelemetryAdvisor(captured::set);

        StreamAdvisorChain chain = mock(StreamAdvisorChain.class);
        ChatClientRequest request = new ChatClientRequest(new Prompt("Hi"), Map.of());

        when(chain.nextStream(any())).thenReturn(Flux.just(
                responseWithText(""),
                responseWithText("Refund "),
                responseWithText("requires approval.")
        ));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNextCount(3)
                .verifyComplete();

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().chunkCount()).isEqualTo(2);
        assertThat(captured.get().ttftMs()).isGreaterThanOrEqualTo(0L);
        assertThat(captured.get().terminalSignal()).isEqualTo("ON_COMPLETE");
    }

    @Test
    void recordsCancelSignalWhenSubscriberDisconnectsEarly() {
        AtomicReference<StreamMetrics> captured = new AtomicReference<>();
        StreamingTelemetryAdvisor advisor = new StreamingTelemetryAdvisor(captured::set);

        StreamAdvisorChain chain = mock(StreamAdvisorChain.class);
        ChatClientRequest request = new ChatClientRequest(new Prompt("Hi"), Map.of());

        when(chain.nextStream(any())).thenReturn(Flux.just(
                responseWithText("chunk1"),
                responseWithText("chunk2"),
                responseWithText("chunk3")
        ));

        StepVerifier.create(advisor.adviseStream(request, chain))
                .expectNextCount(1)
                .thenCancel()
                .verify();

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().terminalSignal()).isEqualTo("CANCEL");
    }

    private ChatClientResponse responseWithText(String text) {
        ChatResponse chatResponse = new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
        return new ChatClientResponse(chatResponse, Map.of());
    }
}
```

```java
package com.example.agentic.day05;

import com.example.agentic.day05.service.SseStreamingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SseStreamingServiceTest {

    @Test
    void emitsFactsBeforeTokensAndDoneFrame() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Manager ")))),
                new ChatResponse(List.of(new Generation(new AssistantMessage("approval needed."))))
        ));

        SseStreamingService service = new SseStreamingService(ChatClient.builder(chatModel), new ObjectMapper());
        Flux<ServerSentEvent<String>> stream = service.streamExplanation(
                "ORD-1002", "MANAGER_APPROVAL_REQUIRED", "Why?"
        );

        StepVerifier.create(stream)
                .assertNext(ev -> {
                    assertThat(ev.event()).isEqualTo("facts");
                    assertThat(ev.data()).contains("ORD-1002", "MANAGER_APPROVAL_REQUIRED");
                })
                .assertNext(ev -> assertThat(ev.event()).isEqualTo("token"))
                .assertNext(ev -> assertThat(ev.event()).isEqualTo("token"))
                .assertNext(ev -> {
                    assertThat(ev.event()).isEqualTo("done");
                    assertThat(ev.data()).contains("COMPLETE", "ttftMs");
                })
                .verifyComplete();
    }

    @Test
    void emitsSanitizedErrorFrameWhenUpstreamFails() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.error(new IllegalStateException("Ollama socket reset")));

        SseStreamingService service = new SseStreamingService(ChatClient.builder(chatModel), new ObjectMapper());

        StepVerifier.create(service.streamExplanation("ORD-1002", "MANAGER_APPROVAL_REQUIRED", "Why?"))
                .assertNext(ev -> assertThat(ev.event()).isEqualTo("facts"))
                .assertNext(ev -> {
                    assertThat(ev.event()).isEqualTo("error");
                    assertThat(ev.data()).contains("STREAM_FAILED").doesNotContain("socket reset");
                })
                .verifyComplete();
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
# 1. Offline Reactor StepVerifier tests
cd "e:\Agentic AI Learning with code\30-day-course\code\day05-streaming-webflux"
mvn test

# 2. Run WebFlux streaming service (port 8086)
mvn spring-boot:run

# 3. Stream SSE live in PowerShell (-N disables buffering!)
curl.exe -N "http://localhost:8086/api/day05/stream?orderId=ORD-1002&verifiedDecision=MANAGER_APPROVAL_REQUIRED&question=Explain+why"
```

Expected SSE wire output:
```text
event:facts
data:{"orderId":"ORD-1002","verifiedDecision":"MANAGER_APPROVAL_REQUIRED"}

event:token
data:Orders

event:token
data: above 5000.00 INR require manager approval.

event:done
data:{"orderId":"ORD-1002","status":"COMPLETE","ttftMs":1184,"totalMs":3420,"chunks":18}
```

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `curl.exe` prints everything at once at the end | Buffering enabled | Pass `-N` (`--no-buffer`) to `curl.exe` and disable proxy buffering (`X-Accel-Buffering: no`) |
| `Flux` never runs in LangChain4j | Forgot `.start()` on `TokenStream` | Always terminate chain with `.start()` |
| Partial `<thi` flashes in browser UI | Naive chunk regex | Use stateful `ThinkTagStreamFilter` per subscription |
| `IllegalStateException` on SSE error | HTTP `200` headers already flushed | Catch errors via `onErrorResume` and emit `event: error` |

---

## 7. Interview Questions & Model Answers (10 Questions)

**Q1. What is the difference between TTFT and total latency, and why does streaming improve UX?**  
TTFT measures time from request start to the first visible non-empty token (dominated by model load + prefill). Streaming cuts perceived wait from tens of seconds down to ~1 second without changing total decode time.

**Q2. How does Ollama's streaming format differ from SSE?**  
Ollama returns newline-delimited JSON (`application/x-ndjson`), ending with `"done": true` + hardware metrics. Browsers use SSE (`text/event-stream`) framed as `event:`/`data:` blocks separated by blank lines.

**Q3. Why use `Flux.defer(...)` inside a Spring AI `StreamAdvisor`?**  
`adviseStream(...)` runs at pipeline assembly time. Wrapping start timestamp creation and state counters inside `Flux.defer(...)` guarantees each subscriber gets fresh isolated state and accurate TTFT starting at subscription time.

**Q4. Why shouldn't you stream partial structured JSON straight to a client parser?**  
Intermediate chunks are syntactically invalid JSON and cannot pass Jakarta validation or server-side `BigDecimal` verification. Emit verified facts first (`event: facts`), stream plain prose (`event: token`), and finish with validated payload + `event: done`.

**Q5. How do you bridge LangChain4j `TokenStream` into Reactor `Flux<String>` safely?**  
Use `Flux.create(sink -> { ... }, OverflowStrategy.BUFFER)` with an `AtomicBoolean cancelled` wired to `sink.onCancel(...)`, guard every `sink.next`/`complete`/`error`, and call `.start()`.

**Q6. What happens if you mix `spring-boot-starter-web` and `spring-boot-starter-webflux` in one Boot app?**  
Spring Boot defaults to Servlet (Tomcat) instead of Netty. Keep reactive SSE (`Flux<ServerSentEvent>`) in WebFlux modules, or use `SseEmitter` explicitly in Servlet MVC modules.

**Q7. Why must SSE streams emit `event: error` instead of throwing an uncaught exception?**  
Once the first bytes flush, the HTTP `200 OK` status line is committed and cannot change to `500`. Emitting a sanitized `event: error` frame lets the UI close the spinner gracefully without leaking stack traces.

**Q8. Why is bounded backpressure important for LLM SSE endpoints?**  
A slow mobile client or stalled socket can cause an unbounded buffer to accumulate chunks in JVM heap until OOM. Bounded buffers (`256` chunks) with explicit overflow handling protect heap stability.

**Q9. How do you strip `<think>...</think>` blocks safely during streaming?**  
Use a stateful per-subscription buffer holding back any trailing suffix matching a prefix of `<think>` or `</think>` until the next chunk arrives — so split tags never flicker onto the UI.

**Q10. How do you test reactive LLM streams offline?**  
Mock `ChatModel.stream(Prompt)` returning a `Flux<ChatResponse>` and verify event ordering, TTFT metrics, cancellation (`thenCancel()`), and error frames deterministically with Reactor's `StepVerifier`.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Add `X-Accel-Buffering: no` & Keepalive Heartbeat
- **Task:** Merge a 15-second SSE comment/heartbeat event (`event: ping`) into `SseStreamingService` so reverse proxies never drop slow CPU cold-load connections, terminating automatically when tokens complete.
- **Acceptance Criteria:** `StepVerifier` with virtual time (`withVirtualTime`) proves `ping` fires during slow TTFT and stops cleanly on `done`.

### Assignment 2 — Core *(45 min)*: Add Mid-Stream Token Budget Cap
- **Task:** Limit total streamed chunks per request to `250` using `.take(250)` and report `"truncated": true` inside the `done` event when capped.
- **Acceptance Criteria:** Unit test feeds 400 chunks and asserts exactly 250 `token` events + `done` with `truncated: true`.

### Assignment 3 — Architect Stretch *(60 min)*: Dual-Channel Structured JSON + Prose Stream
- **Task:** First run Day 4's `StructuredRepairService` off-stream (or fast deterministic lookup), emit `event: result` containing the **validated** `OrderTriageOutput` JSON, then stream the plain-prose customer reply via `event: token`.
- **Acceptance Criteria:** Client receives 100% parseable `result` JSON guaranteed never to be corrupted mid-stream, followed by smooth typewriter prose.

### Self-Check Rubric
- [ ] `StreamingTelemetryAdvisor` uses `Flux.defer` and tracks `ttftMs`, `totalMs`, `chunkCount`, `terminalSignal`.
- [ ] `ThinkTagStreamFilter` handles tags split across arbitrary chunk boundaries.
- [ ] All `StepVerifier` tests pass offline via `mvn test`.

---

## 9. Day 5 Cheat Sheet & What's Next

```text
Wire Formats:    Ollama NDJSON (done:true)  ->  Spring SSE (event:/data: + \n\n)
Spring AI:       stream().content() + StreamAdvisor (Flux.defer for accurate TTFT!)
LangChain4j:     StreamingChatModel (handler) | @AiService TokenStream (.start() mandatory!)
Safety:          Bounded backpressure + timeout + cancel guard + event:error (no leaked traces)
Structured UX:   NEVER stream half-formed JSON; emit facts/result event separately from prose tokens!
```

**Coming up on Day 6:** *Tool Calling Deep Dive — Schema Generation (`-parameters`), Strict Argument Bean Validation, Read-Only vs Mutating Separation, Idempotency Tokens, `ToolCallingManager` Exception Handling, `returnDirect`, `HallucinatedToolNameStrategy`, and Multi-Tool Fan-In.*
