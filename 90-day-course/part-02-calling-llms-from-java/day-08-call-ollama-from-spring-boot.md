# Day 8 — Call Ollama from Spring Boot

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 8 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | Working `POST /api/chat` endpoint backed by `RestClient` calling local Ollama `/api/generate` with explicit timeouts and null-safe error handling |
| **Navigation** | [← Day 7: Week 1 Mini-Project](../part-01-foundations/day-07-week-1-mini-project.md) · [Course Index](../README.md) · [Day 9: LLM Adapter & Provider Independence →](./day-09-llm-adapter-and-provider-independence.md) |

---

## 1. Concept (Simple English + Hinglish)

So far in Part I, you understood tokens, prompts, embeddings, and AI architecture on paper. Starting today, your **Java 17 + Spring Boot 3.5.16** backend actually talks to a real Large Language Model (**Ollama** running `qwen3:4b` locally on your laptop at `$0` API cost).

Think of Ollama just like PostgreSQL or Redis running on your local machine — except instead of SQL queries on port `5432`, Ollama serves HTTP JSON endpoints on port `11434`.

**Hinglish mein samjho:**
Aaj se hum theory se real coding mein aa rahe hain! Ollama ek local HTTP server hai jo port `11434` par chalta hai. Jaise hum Spring Boot se kisi payment gateway ya weather API ko HTTP call karte hain, bilkul waise hi hum Spring `RestClient` se `POST http://localhost:11434/api/generate` ko call karenge. Aur sabse zaroori cheez — **connect timeout aur read timeout hamesha explicitly set karo**, warna agar Ollama hang ho gaya toh aapke Tomcat ke saare threads block ho jayenge.

### Why use `RestClient` here?
- **Built into Spring Boot 3.5.16 (Spring Framework 6.2):** No extra HTTP client library or Spring AI needed.
- **Fluent, modern synchronous API:** Cleaner and safer than legacy `RestTemplate`.
- **Matches Servlet/MVC mental model:** Easy to debug, test with `MockRestServiceServer`, and understand before adding adapters (Day 9), streaming (Day 12), or Resilience4j (Day 13).

### When to use direct `/api/generate` with `stream: false`
- Simple single-turn requests (classification, short drafting, extraction, health checks).
- Internal prototypes and learning how LLM HTTP payloads actually look on the wire.

### When NOT to use it
- **Do NOT call `OllamaClient` directly inside business services in larger apps** — tomorrow (Day 9) we wrap it behind an `LlmClient` port so your app is provider-independent.
- **Do NOT use `stream: false` for long user-facing chat answers** on CPU laptops — users stare at a blank spinner for 10–30 seconds (we fix that with SSE streaming on Day 12).
- **Do NOT leave timeouts unconfigured** — default JDK `HttpURLConnection` read timeout is **infinite** (`0`), which can freeze your server forever.
- **Do NOT ask the LLM for facts it cannot know** (live stock, invoice totals, user permissions).

---

## 2. Internals (Under the Hood)

### How Ollama `/api/generate` Works on the Wire

When Spring Boot executes `POST http://localhost:11434/api/generate`, Ollama expects a JSON body:

```json
{
  "model": "qwen3:4b",
  "prompt": "Explain REST idempotency in 2 short sentences.",
  "stream": false
}
```

| Request Field | Type | Meaning |
| :--- | :--- | :--- |
| `model` | `string` | Exact model tag installed locally (`ollama list`). Here: `qwen3:4b`. |
| `prompt` | `string` | Raw prompt text sent to the model. |
| `stream` | `boolean` | `false` returns **one single JSON object** after all tokens are generated. Default in Ollama is `true` (NDJSON stream), so setting `false` explicitly is mandatory here! |

Ollama responds with a single JSON object:

```json
{
  "model": "qwen3:4b",
  "created_at": "2026-12-26T07:15:10.421Z",
  "response": "Idempotency means making the same API request multiple times produces the same server state as making it once. For example, retrying a PUT or DELETE with the same key will not create duplicate records.",
  "done": true,
  "done_reason": "stop",
  "total_duration": 3842100500,
  "load_duration": 120300400,
  "prompt_eval_count": 21,
  "eval_count": 44,
  "eval_duration": 2910450100
}
```

- **Nanoseconds, not milliseconds:** `total_duration`, `load_duration`, and `eval_duration` are in **nanoseconds**. Divide by `1_000_000` for ms, or `1_000_000_000.0` for seconds.
- **Cold start penalty:** The very first call after launching Ollama loads `qwen3:4b` weights into RAM (several seconds). Subsequent calls keep it warm for ~5 minutes by default.
- **`SimpleClientHttpRequestFactory` vs `JdkClientHttpRequestFactory`:**
  - `SimpleClientHttpRequestFactory` wraps JDK `HttpURLConnection` and supports `setConnectTimeout(Duration)` and `setReadTimeout(Duration)` in Spring Framework 6.1+ / 6.2. Simple, zero extra dependencies, works great for learning — **no connection pooling**.
  - `JdkClientHttpRequestFactory` wraps `java.net.http.HttpClient` (HTTP/1.1 + HTTP/2). Better timeout/cancel mechanics, still built into JDK 17.
  - Note: We inject a pre-built `RestClient` bean into `OllamaClient` rather than mutating `RestClient.Builder` inside `OllamaClient`'s constructor. Why? Because `MockRestServiceServer.bindTo(builder)` installs a mock request factory on the builder — overwriting it in the constructor would silently break your tests!

> [!TIP]
> `qwen3:4b` is a thinking-capable model. On CPU-only laptops, reasoning tokens can make responses slower. If you want even snappier direct responses while testing, keep prompts concise (`"Answer in 2 sentences"`), and read Day 11 where we also discuss Ollama's optional `"think": false` field.

### What Happens on Connection Failures?
- **Ollama not running:** `RestClient` throws `ResourceAccessException` wrapping `java.net.ConnectException: Connection refused`.
- **Slow CPU generation exceeds `readTimeout`:** `ResourceAccessException` wrapping `java.net.SocketTimeoutException: Read timed out`.
- **Model not pulled (`ollama pull qwen3:4b` missing):** Ollama returns HTTP `404` -> `RestClient` throws `HttpClientErrorException.NotFound`.
- **Empty or malformed body (`200 OK` with empty body or `response: null`):** Our explicit null-safe check throws `IllegalStateException("Empty response from Ollama")`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client (curl / Postman / Frontend)"] -->|"POST /api/chat"| Controller["ChatController (@Valid ChatRequest)"]
    Controller -->|"generate(prompt)"| OllamaClient["OllamaClient"]
    OllamaClient -->|"POST /api/generate (stream: false)"| RestClient["RestClient (connectTimeout + readTimeout)"]
    RestClient -->|"HTTP JSON"| Ollama["Local Ollama (localhost:11434, qwen3:4b)"]
    Ollama -->|"OllamaGenerateResponse"| OllamaClient
    OllamaClient -->|"null-safe check"| Controller
    OllamaClient -.->|"throws on empty / IO error"| Advice["GlobalExceptionHandler (ProblemDetail)"]
    Controller -->|"200 OK ChatResponse"| Client
```

### Cumulative Package Tree Diff (from Part I Baseline)

```text
com.example.agentic
├── AgenticApplication.java                 (unchanged)
├── api/
│   ├── ChatController.java                 [NEW]
│   ├── GlobalExceptionHandler.java         [NEW]
│   └── dto/
│       ├── ChatRequest.java                [NEW]
│       └── ChatResponse.java               [NEW]
├── application/                            (next: Day 9)
├── domain/                                 (next: Day 10)
├── infrastructure/
│   ├── ollama/
│   │   ├── OllamaClient.java               [NEW]
│   │   ├── OllamaGenerateRequest.java      [NEW]
│   │   └── OllamaGenerateResponse.java     [NEW]
│   └── persistence/                        (next: Day 10)
└── config/
    ├── OllamaConfig.java                   [NEW]
    └── OllamaProperties.java               [NEW]
```

---

## 4. Dependencies & Configuration

### `pom.xml` (Baseline Spring Boot 3.5.16 + Java 17 — No New Dependencies Today)

Verify your `pom.xml` matches the course starter from [README.md](../README.md):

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

    <groupId>com.example</groupId>
    <artifactId>agentic-ai-course</artifactId>
    <version>0.0.1-SNAPSHOT</version>
    <name>agentic-ai-course</name>
    <description>90-Day Agentic AI Course with Java 17 and Spring Boot 3.5.16</description>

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

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-course

server:
  port: 8080

ai:
  ollama:
    base-url: http://localhost:11434
    model: qwen3:4b
    connect-timeout: 5s
    read-timeout: 60s

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

> Why `60s` for `read-timeout`? On a 16 GB RAM CPU-only Windows laptop, cold-loading `qwen3:4b` plus generating 100 tokens can take 15–40 seconds. In cloud GPU production, tighten this aggressively (e.g., `10s–20s`).

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 1. `src/main/java/com/example/agentic/config/OllamaProperties.java`

```java
package com.example.agentic.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "ai.ollama")
public class OllamaProperties {

    @NotBlank
    private String baseUrl = "http://localhost:11434";

    @NotBlank
    private String model = "qwen3:4b";

    @NotNull
    private Duration connectTimeout = Duration.ofSeconds(5);

    @NotNull
    private Duration readTimeout = Duration.ofSeconds(60);

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }
}
```

### 2. `src/main/java/com/example/agentic/config/OllamaConfig.java`

```java
package com.example.agentic.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(OllamaProperties.class)
public class OllamaConfig {

    @Bean
    @Qualifier("ollamaRestClient")
    public RestClient ollamaRestClient(RestClient.Builder builder, OllamaProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getConnectTimeout());
        requestFactory.setReadTimeout(properties.getReadTimeout());

        return builder
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
```

### 3. `src/main/java/com/example/agentic/infrastructure/ollama/OllamaGenerateRequest.java`

```java
package com.example.agentic.infrastructure.ollama;

public record OllamaGenerateRequest(
        String model,
        String prompt,
        boolean stream
) {
}
```

### 4. `src/main/java/com/example/agentic/infrastructure/ollama/OllamaGenerateResponse.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record OllamaGenerateResponse(
        String model,
        String response,
        boolean done,
        @JsonProperty("done_reason") String doneReason,
        @JsonProperty("total_duration") Long totalDuration,
        @JsonProperty("prompt_eval_count") Integer promptEvalCount,
        @JsonProperty("eval_count") Integer evalCount
) {
}
```

### 5. `src/main/java/com/example/agentic/infrastructure/ollama/OllamaClient.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.config.OllamaProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OllamaClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaClient.class);

    private final RestClient restClient;
    private final OllamaProperties properties;

    public OllamaClient(
            @Qualifier("ollamaRestClient") RestClient restClient,
            OllamaProperties properties
    ) {
        this.restClient = restClient;
        this.properties = properties;
    }

    public String generate(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }

        OllamaGenerateRequest request = new OllamaGenerateRequest(
                properties.getModel(),
                prompt,
                false
        );

        long startNanos = System.nanoTime();
        OllamaGenerateResponse body = restClient.post()
                .uri("/api/generate")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(OllamaGenerateResponse.class);

        if (body == null || body.response() == null || body.response().isBlank()) {
            throw new IllegalStateException("Empty response from Ollama");
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        log.info(
                "Ollama generate completed: model={}, promptTokens={}, outputTokens={}, latencyMs={}",
                body.model(),
                body.promptEvalCount(),
                body.evalCount(),
                elapsedMs
        );

        return body.response().trim();
    }

    public String modelName() {
        return properties.getModel();
    }
}
```

### 6. `src/main/java/com/example/agentic/api/dto/ChatRequest.java`

```java
package com.example.agentic.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChatRequest(
        @NotBlank(message = "prompt must not be blank")
        @Size(max = 8000, message = "prompt must not exceed 8000 characters")
        String prompt
) {
}
```

### 7. `src/main/java/com/example/agentic/api/dto/ChatResponse.java`

```java
package com.example.agentic.api.dto;

public record ChatResponse(
        String reply,
        String model
) {
}
```

### 8. `src/main/java/com/example/agentic/api/ChatController.java`

```java
package com.example.agentic.api;

import com.example.agentic.api.dto.ChatRequest;
import com.example.agentic.api.dto.ChatResponse;
import com.example.agentic.infrastructure.ollama.OllamaClient;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final OllamaClient ollamaClient;

    public ChatController(OllamaClient ollamaClient) {
        this.ollamaClient = ollamaClient;
    }

    @PostMapping
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        String reply = ollamaClient.generate(request.prompt());
        return new ChatResponse(reply, ollamaClient.modelName());
    }
}
```

### 9. `src/main/java/com/example/agentic/api/GlobalExceptionHandler.java`

```java
package com.example.agentic.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;

import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setTitle("Validation Failed");
        return problem;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle("Invalid Request");
        return problem;
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail handleIllegalState(IllegalStateException ex) {
        log.error("LLM state error: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_GATEWAY,
                "LLM returned an unusable response"
        );
        problem.setTitle("Invalid LLM Response");
        return problem;
    }

    @ExceptionHandler(ResourceAccessException.class)
    public ProblemDetail handleConnectionFailure(ResourceAccessException ex) {
        log.error("LLM unreachable or timed out: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "LLM provider is currently unreachable or timed out"
        );
        problem.setTitle("LLM Provider Unavailable");
        return problem;
    }

    @ExceptionHandler(RestClientResponseException.class)
    public ProblemDetail handleUpstreamHttpError(RestClientResponseException ex) {
        log.error("LLM HTTP error status={}", ex.getStatusCode().value());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_GATEWAY,
                "LLM provider returned HTTP " + ex.getStatusCode().value()
        );
        problem.setTitle("LLM Provider Error");
        return problem;
    }
}
```

---

## 6. Windows Commands

### Verify Ollama First (Command Prompt or PowerShell)

```powershell
ollama --version
ollama list
curl.exe http://localhost:11434/api/tags
```

If `qwen3:4b` is missing:

```powershell
ollama pull qwen3:4b
```

### Run Tests & Start Spring Boot

```powershell
mvn test
mvn spring-boot:run
```

### Test `POST /api/chat` with `curl.exe`

**PowerShell:**
```powershell
curl.exe -s -X POST http://localhost:8080/api/chat `
  -H "Content-Type: application/json" `
  -d "{\"prompt\": \"Explain idempotency in REST APIs in 2 short sentences.\"}"
```

**Command Prompt (`cmd.exe`):**
```bat
curl.exe -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" -d "{\"prompt\": \"Explain idempotency in REST APIs in 2 short sentences.\"}"
```

**Test Validation Failure (blank prompt):**
```bat
curl.exe -i -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" -d "{\"prompt\": \"   \"}"
```

**Note:** Always use `curl.exe` in PowerShell, not `curl`, because `curl` is an alias for `Invoke-WebRequest` in Windows PowerShell 5.1.

---

## 7. Expected Output

### `curl.exe http://localhost:11434/api/tags`
```json
{
  "models": [
    {
      "name": "qwen3:4b",
      "model": "qwen3:4b",
      "details": {
        "parameter_size": "4.0B",
        "quantization_level": "Q4_K_M"
      }
    }
  ]
}
```

### `POST /api/chat` (200 OK)
```json
{
  "reply": "Idempotency means calling the same API operation multiple times produces the same server state as calling it once. For example, retrying a DELETE or PUT request avoids unintended duplicate changes.",
  "model": "qwen3:4b"
}
```

### Console Log Line
```text
INFO c.e.a.i.ollama.OllamaClient : Ollama generate completed: model=qwen3:4b, promptTokens=22, outputTokens=39, latencyMs=2845
```

### Blank Prompt (400 Bad Request)
```json
{
  "type": "about:blank",
  "title": "Validation Failed",
  "status": 400,
  "detail": "prompt must not be blank",
  "instance": "/api/chat"
}
```

### Ollama Stopped (503 Service Unavailable)
```json
{
  "type": "about:blank",
  "title": "LLM Provider Unavailable",
  "status": 503,
  "detail": "LLM provider is currently unreachable or timed out",
  "instance": "/api/chat"
}
```

---

## 8. Tests (No Live Ollama Required!)

### `src/test/java/com/example/agentic/infrastructure/ollama/OllamaClientTest.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.config.OllamaProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OllamaClientTest {

    private MockRestServiceServer mockServer;
    private OllamaClient ollamaClient;

    @BeforeEach
    void setUp() {
        OllamaProperties properties = new OllamaProperties();
        properties.setBaseUrl("http://localhost:11434");
        properties.setModel("qwen3:4b");

        RestClient.Builder builder = RestClient.builder().baseUrl(properties.getBaseUrl());
        mockServer = MockRestServiceServer.bindTo(builder).build();
        ollamaClient = new OllamaClient(builder.build(), properties);
    }

    @Test
    void generateReturnsTrimmedResponseOnSuccess() {
        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.model").value("qwen3:4b"))
                .andExpect(jsonPath("$.prompt").value("Say hello"))
                .andExpect(jsonPath("$.stream").value(false))
                .andRespond(withSuccess("""
                        {
                          "model": "qwen3:4b",
                          "response": "  Hello from Ollama!  ",
                          "done": true,
                          "prompt_eval_count": 5,
                          "eval_count": 4
                        }
                        """, MediaType.APPLICATION_JSON));

        String reply = ollamaClient.generate("Say hello");

        assertThat(reply).isEqualTo("Hello from Ollama!");
        mockServer.verify();
    }

    @Test
    void generateThrowsIllegalStateExceptionWhenResponseIsEmpty() {
        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andRespond(withSuccess("""
                        {
                          "model": "qwen3:4b",
                          "response": "   ",
                          "done": true
                        }
                        """, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> ollamaClient.generate("Say hello"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Empty response from Ollama");
        mockServer.verify();
    }

    @Test
    void generateThrowsIllegalStateExceptionWhenBodyIsNull() {
        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andRespond(withSuccess("", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> ollamaClient.generate("Say hello"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Empty response from Ollama");
        mockServer.verify();
    }

    @Test
    void generatePropagatesTimeoutAsResourceAccessException() {
        mockServer.expect(requestTo("http://localhost:11434/api/generate"))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> ollamaClient.generate("Slow prompt"))
                .isInstanceOf(ResourceAccessException.class);
        mockServer.verify();
    }

    @Test
    void generateRejectsBlankPromptWithoutCallingServer() {
        assertThatThrownBy(() -> ollamaClient.generate("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Prompt must not be blank");
        mockServer.verify();
    }
}
```

### `src/test/java/com/example/agentic/api/ChatControllerTest.java`

```java
package com.example.agentic.api;

import com.example.agentic.infrastructure.ollama.OllamaClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ChatController.class)
class ChatControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OllamaClient ollamaClient;

    @Test
    void chatReturnsOkWithReply() throws Exception {
        when(ollamaClient.generate("Hi")).thenReturn("Hello!");
        when(ollamaClient.modelName()).thenReturn("qwen3:4b");

        mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prompt": "Hi"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value("Hello!"))
                .andExpect(jsonPath("$.model").value("qwen3:4b"));
    }

    @Test
    void chatReturnsBadRequestWhenPromptIsBlank() throws Exception {
        mockMvc.perform(post("/api/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"prompt": "   "}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Validation Failed"));
    }
}
```

> Note: Spring Boot 3.5.16 uses `@MockitoBean` (`org.springframework.test.context.bean.override.mockito.MockitoBean`), which replaces the deprecated `@MockBean`.

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| `ResourceAccessException: Connection refused: getsockopt` | Ollama desktop app/service is not running or bound to another port. | Start Ollama (`ollama serve`), verify `curl.exe http://localhost:11434/api/tags` returns JSON. |
| `HttpClientErrorException$NotFound: 404 {"error":"model 'qwen3:4b' not found"}` | Model name typo or model was never pulled. | Run `ollama list`; run `ollama pull qwen3:4b` and confirm `ai.ollama.model` matches exactly. |
| `SocketTimeoutException: Read timed out` | First cold load of `qwen3:4b` on CPU exceeded `read-timeout`. | Warm up once with `ollama run qwen3:4b "hi"` or raise `ai.ollama.read-timeout` to `90s` locally. |
| `JsonMappingException` or `Empty response from Ollama` | Forgot `"stream": false`, so Ollama returned NDJSON lines instead of a single JSON object. | Always send `stream: false` for single-shot calls (we stream NDJSON properly on Day 12). |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **HTTP Request Factory** | `SimpleClientHttpRequestFactory` (`HttpURLConnection`, no pool) | Pooled HTTP client (Apache `HttpComponentsClientHttpRequestFactory` or configured `HttpClient`) with strict connect/read/pool timeouts |
| **Coupling** | `ChatController` calls `OllamaClient` directly | Hexagonal `LlmClient` port (Day 9) |
| **Resilience** | Fail immediately on timeout/5xx | Retries, circuit breaker, fallback (Day 13) |
| **Observability** | Single `log.info` line | Micrometer metrics, OpenTelemetry traces, token cost counters (Day 31) |
| **API Auth & Rate Limit** | Open endpoint | Spring Security + per-user rate limits + prompt size caps (Day 52) |

### Engineering Rules Applied Today
- **Rule 2 (Validate untrusted input):** `@Valid` + `@NotBlank` + `@Size(max = 8000)` on `ChatRequest`.
- **Rule 6 (Bound deadlines):** Explicit `connectTimeout` (`5s`) and `readTimeout` (`60s`) on `RestClient`.
- **Rule 8 (No secrets in logs):** We log token counts and latency — never dump raw sensitive prompts into production `INFO` logs.
- **Rule 11 (Separate prototype from prod):** Explicitly documented `SimpleClientHttpRequestFactory` limits above.
- **Rule 12 (Verify exact versions):** Used Spring Boot `3.5.16`, `@MockitoBean`, and `SimpleClientHttpRequestFactory` `Duration` overloads verified for Spring 6.2.

---

## 11. Real-World Example: Wholesale Store Internal FAQ Helper

At a regional wholesale grocery distributor, sales reps constantly ask internal questions like *"How do I explain net-15 credit terms politely to a new retailer?"* or *"Draft a short WhatsApp reminder for overdue invoices."*
- `POST /api/chat` runs locally on an internal server with `qwen3:4b` so drafts stay inside the company network (`$0` per-token cost, no customer notes sent to external SaaS).
- However, whenever the rep asks *"What is retailer R-402's overdue balance?"*, our app must **NOT** ask `/api/generate` directly — the database remains the single source of truth (**Rule 1**).

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Read Sections 1–2 and inspect `curl.exe http://localhost:11434/api/tags`.
2. **10 min:** Draw the `ChatController -> OllamaClient -> RestClient -> Ollama` flow on paper.
3. **40 min:** Create all 9 Java classes + `application.yml` and run `mvn spring-boot:run`.
4. **15 min:** Write and run `OllamaClientTest` and `ChatControllerTest` with `mvn test`.
5. **5–10 min:** Stop Ollama briefly, hit `POST /api/chat`, verify `503 ProblemDetail`, then write 1 lesson learned in your notes.

### Hands-on Assignment
Extend `OllamaGenerateRequest` or `ChatResponse` in a local branch to return `latencyMs` alongside `reply` and `model`. Verify your `ChatControllerTest` asserts `$.latencyMs`.

### Definition of Done
- [ ] `mvn test` passes with **Ollama stopped** (unit + slice tests are isolated).
- [ ] `mvn spring-boot:run` starts cleanly on port `8080`.
- [ ] `POST /api/chat` returns a real `qwen3:4b` reply when Ollama is running.
- [ ] Blank prompt returns `400 Bad Request` (`ProblemDetail`).
- [ ] Stopped Ollama returns `503 Service Unavailable` (`ProblemDetail`).
- [ ] Code committed to Git with one lesson learned and one open question noted.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why must you explicitly set `stream: false` when calling Ollama's `/api/generate` with `RestClient.body(OllamaGenerateResponse.class)`?**
   **A:** Ollama defaults to `stream: true`, which returns newline-delimited JSON (NDJSON) chunks instead of one JSON object. Jackson fails to deserialize multiple concatenated JSON objects into a single record unless `stream: false` is sent.

2. **Q: Why should you inject a pre-configured `RestClient` bean into `OllamaClient` instead of calling `builder.requestFactory(...)` inside the constructor?**
   **A:** Because `MockRestServiceServer.bindTo(builder)` installs its mock request factory on the builder. Calling `builder.requestFactory(...)` afterward overwrites the mock factory, causing unit tests to accidentally attempt real network calls.

3. **Q: What happens in production if you forget `connectTimeout` and `readTimeout` on `RestClient`?**
   **A:** Default `HttpURLConnection` timeouts can block indefinitely. Slow or hung LLM calls exhaust Tomcat worker threads, causing cascading outages across unrelated endpoints.

4. **Q: What exception does Spring `RestClient` throw on a connection refusal or read timeout, and how should your API respond?**
   **A:** It throws `ResourceAccessException` (wrapping `ConnectException` or `SocketTimeoutException`). Your `@RestControllerAdvice` should map it to HTTP `503 Service Unavailable` (with RFC 7807 `ProblemDetail`) without leaking stack traces or internal hostnames.

5. **Q: Why did we use `@MockitoBean` instead of `@MockBean` in Spring Boot 3.5.16?**
   **A:** Spring Framework 6.2 / Spring Boot 3.4+ deprecated `@MockBean` in favor of `@MockitoBean` under `org.springframework.test.context.bean.override.mockito`, providing a unified bean override mechanism for Spring tests.
