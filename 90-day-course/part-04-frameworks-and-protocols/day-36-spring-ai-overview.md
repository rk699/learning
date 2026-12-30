# Day 36 — Spring AI Overview

| Field | Value |
| :--- | :--- |
| **Part** | Part IV — Frameworks and Protocols |
| **Day** | Day 36 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Spring AI 1.1.8 \| Maven |
| **Deliverable** | Standalone `spring-ai-sample/` module calling local Ollama (`qwen3:4b`) via `ChatModel` + `ChatClient` |
| **Navigation** | [← Prev: Day 35](../part-03-agentic-ai-core/day-35-agent-mini-project.md) · [Index](../README.md) · [Next: Day 37 →](./day-37-spring-ai-chat-client.md) |

---

## 1. Concept

In Parts II and III, you built everything by hand using Spring's `RestClient`: Ollama request DTOs, JSON parsing, retry loops, tool schemas, memory tables, and RAG pipelines. That gave you X-ray vision into how LLMs actually work over HTTP.

Starting today, we look at **Spring AI 1.1.8**—Spring's official abstraction layer for generative and agentic AI applications on Spring Boot 3.5.x. Think of Spring AI like **Spring Data JPA or Spring's `JdbcClient`**, except for AI models and vector stores:

- **`ChatModel`** is the low-level portable interface for talking to an LLM (Ollama, OpenAI, Anthropic, Azure OpenAI, Bedrock).
- **`ChatClient`** is the high-level fluent API built on top of `ChatModel` (similar to `RestClient` vs raw `HttpClient`).
- **`Prompt` / `Message`** (`SystemMessage`, `UserMessage`, `AssistantMessage`) represent structured chat turns instead of ad-hoc Maps.
- **Advisors** (`CallAdvisor`, `StreamAdvisor`) act like Servlet Filters or Spring MVC `HandlerInterceptor`s around every model call—for memory, RAG, logging, and guardrails.
- **`EmbeddingModel`** converts text into `float[]` vectors using a uniform API across providers.
- **`VectorStore`** abstracts similarity search (`SimpleVectorStore`, `PgVectorStore`, Qdrant, Milvus, Redis).
- **Tools** (`@Tool`, `@ToolParam`) turn Java methods into JSON Schema tool definitions and handle the tool-call round trip.

**Hinglish intuition:** *Jaise aap har project me raw JDBC `Connection` aur `ResultSet` likhne ke bajay Spring Boot me `JdbcClient` ya JPA use karte ho, waise hi Spring AI aapko har LLM provider ka alag JSON payload likhne se bachata hai. Ek baar `ChatModel` aur `ChatClient` use kar liya, toh laptop pe Ollama `qwen3:4b` aur production me cloud provider switch karna zyada tar configuration change ban jaata hai—business logic nahi toot-ta.*

> [!IMPORTANT]
> **Spring Boot & Spring AI Version Lock:** Spring AI **1.1.8** is the verified release line compatible with **Spring Boot 3.5.16** and **Java 17+**. Do **not** mix Spring AI 2.x starters or APIs (such as `SessionAdvisors`, `SessionService`, `ToolCallingAdvisor`, or `spring-ai-starter-model-session-jdbc`) into a Spring Boot 3.5 project—those belong to Spring Boot 4.x.

### When to Use Spring AI vs When NOT to Use It

| Use Spring AI When... | Do NOT Use Spring AI When... |
| :--- | :--- |
| Your team already runs Java 17 / Spring Boot microservices and wants idiomatic DI, auto-configuration, and Actuator metrics. | You only need one tiny, static HTTP POST call to a single internal proxy endpoint where `RestClient` keeps the JAR minimal. |
| You want provider portability between local Ollama (`qwen3:4b`) in dev and a hosted model in prod. | You depend on a brand-new provider feature released yesterday that the current Spring AI minor version has not mapped yet. |
| You want standardized abstractions for advisors, chat memory, vector stores, `@Tool` calling, and MCP. | Your core domain logic starts importing `org.springframework.ai.*` directly—always wrap it behind a port interface (Day 37 & Day 45). |

---

## 2. Internals (Under the Hood)

When `spring-ai-starter-model-ollama` is on your classpath with Spring Boot 3.5.16:

1. **Auto-Configuration:** Spring Boot loads `OllamaChatAutoConfiguration` and `OllamaEmbeddingAutoConfiguration` from `spring.factories` / `AutoConfiguration.imports`. It reads `spring.ai.ollama.base-url` and creates an `OllamaApi` HTTP client, an `OllamaChatModel`, and an `OllamaEmbeddingModel` bean.
2. **`ChatClient.Builder` Bean:** `ChatClientAutoConfiguration` injects the primary `ChatModel` bean and exposes a prototype-scoped `ChatClient.Builder` so each service can attach its own default system prompt or advisors without mutating global state.
3. **Request Normalization:** Calling `chatClient.prompt().user("hi").call().content()` constructs a `Prompt` containing typed `Message` objects plus merged `ChatOptions` (model name, temperature). `OllamaChatModel` maps that portable `Prompt` into Ollama's `/api/chat` JSON body, calls Ollama, parses the response into a `ChatResponse` with `Generation` and `Usage` token metadata, and returns `.content()` (the assistant message text).
4. **Provider Compatibility Matrix:** Because `ChatModel` is an interface, swapping `spring-ai-starter-model-ollama` for another starter (e.g., `spring-ai-starter-model-openai`) keeps the same `ChatClient` and `ChatModel` APIs—though subtle behaviors (JSON mode strictness, tool-calling reliability, context window, embedding dimensions) still vary by model!
5. **Why a Separate Sample Module Today?** Keeping `spring-ai-sample/` isolated from your raw-`RestClient` core app lets you explore Spring AI's dependency tree, auto-configuration report, and Actuator metrics cleanly without polluting your Part II/III baseline before comparing them on Day 45.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["HTTP Client (curl.exe)"] --> Controller["HelloAiController"]
    Controller --> Service["HelloAiService"]
    Service --> ChatClient["ChatClient (Fluent API)"]
    ChatClient --> Advisors["Advisor Chain (Optional)"]
    Advisors --> ChatModel["ChatModel Interface"]
    ChatModel --> OllamaModel["OllamaChatModel"]
    OllamaModel --> Ollama["Local Ollama qwen3:4b"]
    Service -.-> Status["AiCatalogService (Capabilities)"]
```

### Module Layout (`spring-ai-sample/`)

```text
spring-ai-sample/
├── pom.xml
└── src/
    ├── main/
    │   ├── java/com/example/springaisample/
    │   │   ├── SpringAiSampleApplication.java
    │   │   ├── api/
    │   │   │   ├── AskRequest.java
    │   │   │   ├── AskResponse.java
    │   │   │   └── HelloAiController.java
    │   │   ├── application/
    │   │   │   └── HelloAiService.java
    │   │   └── config/
    │   │       └── AiClientConfig.java
    │   └── resources/
    │       └── application.yml
    └── test/
        └── java/com/example/springaisample/
            └── HelloAiServiceTest.java
```

---

## 4. Dependencies & Configuration

### `spring-ai-sample/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
         https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>

    <groupId>com.example</groupId>
    <artifactId>spring-ai-sample</artifactId>
    <version>0.0.1-SNAPSHOT</version>
    <name>spring-ai-sample</name>
    <description>Day 36 standalone Spring AI 1.1.8 hello-world sample</description>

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

### `spring-ai-sample/src/main/resources/application.yml`

```yaml
server:
  port: 8081

spring:
  application:
    name: spring-ai-sample
  ai:
    model:
      embedding: none
    ollama:
      base-url: http://localhost:11434
      chat:
        options:
          model: qwen3:4b
          temperature: 0.2

management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics
  endpoint:
    health:
      show-details: always
```

> Notice `spring.ai.model.embedding: none` on Day 36 because we are only testing chat generation here; on Day 40 we will set `spring.ai.model.embedding: ollama` with `nomic-embed-text`.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `SpringAiSampleApplication.java`

```java
package com.example.springaisample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class SpringAiSampleApplication {

    public static void main(String[] args) {
        SpringApplication.run(SpringAiSampleApplication.class, args);
    }
}
```

### `config/AiClientConfig.java`

```java
package com.example.springaisample.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AiClientConfig {

    @Bean
    public ChatClient chatClient(ChatModel chatModel) {
        return ChatClient.builder(chatModel)
                .defaultSystem(
                        "You are a concise Java and Spring backend assistant for a wholesale store team. "
                                + "Keep answers under 80 words and state uncertainty clearly.")
                .build();
    }
}
```

### `api/AskRequest.java`

```java
package com.example.springaisample.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AskRequest(
        @NotBlank(message = "prompt must not be blank")
        @Size(max = 1000, message = "prompt must not exceed 1000 characters")
        String prompt
) {
}
```

### `api/AskResponse.java`

```java
package com.example.springaisample.api;

import java.time.Instant;

public record AskResponse(
        String answer,
        String model,
        Integer promptTokens,
        Integer completionTokens,
        Instant respondedAt
) {
}
```

### `application/HelloAiService.java`

```java
package com.example.springaisample.application;

import com.example.springaisample.api.AskResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;

@Service
public class HelloAiService {

    private final ChatClient chatClient;

    public HelloAiService(ChatClient chatClient) {
        this.chatClient = chatClient;
    }

    public AskResponse ask(String userPrompt) {
        ChatResponse response = chatClient.prompt()
                .user(userPrompt)
                .call()
                .chatResponse();

        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new IllegalStateException("LLM returned an empty ChatResponse");
        }

        String text = response.getResult().getOutput().getText();
        String model = response.getMetadata() != null && response.getMetadata().getModel() != null
                ? response.getMetadata().getModel()
                : "unknown";

        Integer promptTokens = null;
        Integer completionTokens = null;
        if (response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            promptTokens = usage.getPromptTokens();
            completionTokens = usage.getCompletionTokens();
        }

        return new AskResponse(
                text == null ? "" : text.trim(),
                model,
                promptTokens,
                completionTokens,
                Instant.now()
        );
    }

    public Map<String, Object> describeCapabilities() {
        return Map.of(
                "springAiVersion", "1.1.8",
                "springBootVersion", "3.5.16",
                "buildingBlocks", List.of(
                        "ChatModel",
                        "ChatClient",
                        "Prompt & Message",
                        "Advisors",
                        "EmbeddingModel",
                        "VectorStore",
                        "@Tool & @ToolParam"
                ),
                "providerNote", "ChatClient stays identical when swapping Ollama for cloud starters."
        );
    }
}
```

### `api/HelloAiController.java`

```java
package com.example.springaisample.api;

import com.example.springaisample.application.HelloAiService;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/hello-ai")
public class HelloAiController {

    private final HelloAiService helloAiService;

    public HelloAiController(HelloAiService helloAiService) {
        this.helloAiService = helloAiService;
    }

    @PostMapping("/ask")
    public AskResponse ask(@Valid @RequestBody AskRequest request) {
        return helloAiService.ask(request.prompt());
    }

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        return helloAiService.describeCapabilities();
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> handleEmptyResponse(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("error", "LLM_EMPTY_RESPONSE", "message", ex.getMessage()));
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
cd spring-ai-sample
ollama list
mvn test
mvn spring-boot:run
```

In a second Command Prompt window:

```bat
curl.exe -s http://localhost:8081/api/v1/hello-ai/capabilities
curl.exe -s -X POST "http://localhost:8081/api/v1/hello-ai/ask" -H "Content-Type: application/json" -d "{\"prompt\":\"What is a SKU in wholesale inventory?\"}"
curl.exe -s -X POST "http://localhost:8081/api/v1/hello-ai/ask" -H "Content-Type: application/json" -d "{\"prompt\":\"\"}"
```

### PowerShell

```powershell
Set-Location .\spring-ai-sample
ollama list
mvn test
mvn spring-boot:run
```

In a second PowerShell window:

```powershell
curl.exe -s http://localhost:8081/api/v1/hello-ai/capabilities
@'
{"prompt":"What is a SKU in wholesale inventory?"}
'@ | curl.exe -s -X POST "http://localhost:8081/api/v1/hello-ai/ask" -H "Content-Type: application/json" -d "@-"
```

---

## 7. Expected Output

`GET /api/v1/hello-ai/capabilities`:

```json
{
  "buildingBlocks": [
    "ChatModel",
    "ChatClient",
    "Prompt & Message",
    "Advisors",
    "EmbeddingModel",
    "VectorStore",
    "@Tool & @ToolParam"
  ],
  "providerNote": "ChatClient stays identical when swapping Ollama for cloud starters.",
  "springAiVersion": "1.1.8",
  "springBootVersion": "3.5.16"
}
```

`POST /api/v1/hello-ai/ask` (exact phrasing varies by `qwen3:4b`):

```json
{
  "answer": "A SKU (Stock Keeping Unit) is a unique internal code assigned to each distinct product variant, pack size, or brand so the wholesale store can track inventory, pricing, and reorders accurately.",
  "model": "qwen3:4b",
  "promptTokens": 41,
  "completionTokens": 38,
  "respondedAt": "2026-12-26T07:10:12.441Z"
}
```

Blank prompt (`HTTP 400` from Jakarta Validation):

```json
{
  "timestamp": "2026-12-26T07:11:02.118+00:00",
  "status": 400,
  "error": "Bad Request",
  "path": "/api/v1/hello-ai/ask"
}
```

---

## 8. Tests (`HelloAiServiceTest.java`)

Notice how we test `ChatClient` + `HelloAiService` **without requiring a live Ollama process** by stubbing `ChatModel` directly. This verifies prompt wiring, token metadata extraction, and empty-response failure handling.

```java
package com.example.springaisample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.springaisample.api.AskResponse;
import com.example.springaisample.application.HelloAiService;
import com.example.springaisample.config.AiClientConfig;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class HelloAiServiceTest {

    private ChatModel chatModel;
    private HelloAiService helloAiService;

    @BeforeEach
    void setUp() {
        chatModel = mock(ChatModel.class);
        ChatClient chatClient = new AiClientConfig().chatClient(chatModel);
        helloAiService = new HelloAiService(chatClient);
    }

    @Test
    void askReturnsTrimmedAnswerAndTokenMetadata() {
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .model("qwen3:4b")
                .usage(new DefaultUsage(24, 15, 39))
                .build();
        ChatResponse fakeResponse = new ChatResponse(
                List.of(new Generation(new AssistantMessage("  SKU stands for Stock Keeping Unit.  "))),
                metadata
        );
        when(chatModel.call(any(Prompt.class))).thenReturn(fakeResponse);

        AskResponse result = helloAiService.ask("Define SKU");

        assertThat(result.answer()).isEqualTo("SKU stands for Stock Keeping Unit.");
        assertThat(result.model()).isEqualTo("qwen3:4b");
        assertThat(result.promptTokens()).isEqualTo(24);
        assertThat(result.completionTokens()).isEqualTo(15);

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        assertThat(promptCaptor.getValue().getContents()).contains("Define SKU");
        assertThat(promptCaptor.getValue().getInstructions()).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    void askThrowsWhenModelReturnsEmptyGenerationList() {
        ChatResponse emptyResponse = new ChatResponse(List.of());
        when(chatModel.call(any(Prompt.class))).thenReturn(emptyResponse);

        assertThatThrownBy(() -> helloAiService.ask("Define SKU"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("empty ChatResponse");
    }
}
```

---

## 9. Common Errors & Debugging

1. **`ClassNotFoundException` or missing `spring-ai-starter-model-ollama`:**
   - **Cause:** Forgot to import `org.springframework.ai:spring-ai-bom:1.1.8` inside `<dependencyManagement>` with `<type>pom</type><scope>import</scope>`.
   - **Fix:** Add the BOM block exactly as shown above and run `mvn dependency:tree`.
2. **Wrong artifact name (`spring-ai-ollama-spring-boot-starter`):**
   - **Cause:** Older Spring AI 1.0 milestone blog posts used the old artifact ID before Spring AI standardized starter names.
   - **Fix:** In Spring AI 1.1.8, always use `spring-ai-starter-model-ollama`.
3. **`Connection refused: localhost:11434` or model not found:**
   - **Cause:** Ollama desktop service is stopped or `qwen3:4b` was never pulled.
   - **Fix:** Verify with `curl.exe http://localhost:11434/api/tags`; run `ollama pull qwen3:4b` if missing.
4. **Slow first response or timeout on 16 GB RAM CPU laptop:**
   - **Cause:** Cold model load from disk into RAM takes 5–20 seconds before decoding starts.
   - **Fix:** Warm up once via `ollama run qwen3:4b "hi"` and keep prompts concise.

---

## 10. Production Considerations & Engineering Rules

| Concern | Laptop Prototype (Today) | Production Standard |
| :--- | :--- | :--- |
| **Model endpoint** | `http://localhost:11434` (`qwen3:4b`) | Env-var configured gateway/provider with TLS and API key secret store |
| **Validation & bounds** | `@Size(max = 1000)` on request | Per-user token quota, rate limiting, and explicit HTTP connect/read timeouts |
| **Error handling** | Single `IllegalStateException` handler | Resilience4j retry/circuit breaker + fallback model/degraded message |
| **Observability** | Returned token counts in DTO | Micrometer metrics + distributed trace IDs (never log raw PII) |

**Engineering rules applied today:**
- **Rule 1 (Treat LLM output as untrusted):** Validate empty/null `ChatResponse` explicitly.
- **Rule 2 (No hardcoded secrets):** Never put API keys in `application.yml` or Git.
- **Rule 5 (Bound inputs/budgets):** `@Size(max = 1000)` caps prompt growth before it hits the LLM.
- **Rule 11 (Deterministic unit tests):** Test `HelloAiService` by mocking `ChatModel`—no live Ollama needed in CI.
- **Rule 12 (Separate prototype vs prod):** Keep `spring-ai-sample` isolated and document exact BOM compatibility.

---

## 11. Real-World Example

A regional **wholesale grocery distributor** wants an internal "Catalog Helper" microservice. Developers run `spring-ai-sample` locally against Ollama `qwen3:4b` at zero token cost so they can iterate on prompts and DTOs offline. When the service moves to staging/production, DevOps swaps the starter/configuration to an enterprise-approved hosted model endpoint behind a VPC proxy—while `HelloAiController`, validation, and Actuator health checks stay unchanged.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Compare `ChatModel` vs `ChatClient` and map each Spring AI building block to its Spring Boot equivalent.
2. **10 min — Architecture:** Draw the request flow from `curl.exe` through `ChatClient` to Ollama `qwen3:4b`.
3. **35 min — Coding:** Create the standalone `spring-ai-sample/` module and run it against local Ollama.
4. **10 min — Testing:** Run `mvn test` and confirm both unit tests pass even with Ollama stopped.
5. **10 min — Notes:** Write down one difference between your Day 8 `RestClient` call and Spring AI's `ChatClient`.

**Assignment:** Add a `GET /api/v1/hello-ai/health-summary` endpoint that asks `ChatClient` for a one-sentence tip about batching wholesale orders and returns `AskResponse` with `temperature` configurable via `@Value("${spring.ai.ollama.chat.options.temperature}")`.

### Definition of Done
- [ ] `spring-ai-sample/` compiles cleanly with Java 17, Spring Boot 3.5.16, and Spring AI 1.1.8.
- [ ] `GET /api/v1/hello-ai/capabilities` returns `springAiVersion: "1.1.8"`.
- [ ] `POST /api/v1/hello-ai/ask` works against local Ollama `qwen3:4b` (or verified in mock tests if Ollama is offline).
- [ ] Success test and empty-response failure test pass with `mvn test`.
- [ ] Committed to Git with one lesson learned and one open question recorded.

---

## 13. Interview Questions

1. **What is the difference between `ChatModel` and `ChatClient` in Spring AI 1.1.8?**
   - `ChatModel` is the low-level provider contract accepting a `Prompt` and returning a `ChatResponse`. `ChatClient` is the higher-level fluent API wrapping `ChatModel` with advisors, prompt templates, tool registration, and structured `.entity(...)` mapping.
2. **Why is `spring-ai-bom:1.1.8` important in a Spring Boot 3.5.16 project?**
   - It pins mutually compatible versions of every Spring AI module for Spring Boot 3.5.x and prevents accidental mixing with Spring AI 2.x (which targets Spring Boot 4.x).
3. **Does swapping Ollama for OpenAI guarantee identical application behavior?**
   - No. Code portability holds at the Java interface level, but token limits, JSON formatting strictness, latency, tool-calling accuracy, and embedding dimensions still differ across models and must be re-evaluated.
4. **Why should you inspect `ChatResponseMetadata.getUsage()` instead of ignoring token counts?**
   - Token counts drive cost, latency, and context-window overflow alerts; surfacing them early lets you enforce budgets before production bills spike.
5. **How can you unit-test a Spring AI service without running Ollama in CI?**
   - Mock `ChatModel` (returning controlled `ChatResponse` objects) or wrap `ChatClient` behind your own port interface and test against a fake implementation.
