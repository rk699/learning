# Day 45 — Framework Comparison and ADR-001

| Field | Value |
| :--- | :--- |
| **Part** | Part IV — Frameworks and Protocols |
| **Day** | Day 45 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Spring AI 1.1.8 \| Maven |
| **Deliverable** | Complete `ADR-001` comparing Spring AI vs direct `RestClient` vs Python LangChain/LangGraph + identical Java acceptance test suite exercising both `DirectOllamaLlmClient` and `SpringAiLlmClient` behind the same `LlmClient` port |
| **Navigation** | [← Prev: Day 44](./day-44-research-agents.md) · [Index](../README.md) · [Next: Day 46 →](../part-05-enterprise-backend-integration/day-46-ai-microservices.md) |

---

## 1. Concept

By Day 45, you have built AI systems three ways:
1. **Direct HTTP (`RestClient`)** — full control, minimal JAR, zero AI framework dependency (Parts II–III).
2. **Spring AI 1.1.8** — idiomatic Spring Boot DI, `ChatClient`, advisors, memory, vector stores, `@Tool`, MCP (Days 36–40, 42).
3. **Python Frameworks (LangChain / LangGraph)** — fastest research ecosystem, notebooks, and graph tooling (Day 41).

Senior engineers do **not** pick frameworks by hype—they compare **lock-in, team skills, latency, upgrade cost, and operations**, then record the choice in an **Architecture Decision Record (ADR)** backed by **identical acceptance tests** run against every candidate adapter!

**Hinglish intuition:** *Framework choose karna shaadi karne jaisa decision nahi hona chahiye—agar aapke domain code ne `LlmClient` interface ke peeche `DirectOllamaLlmClient` aur `SpringAiLlmClient` ko chhupa diya, toh dono ko identical acceptance tests pe test karke data ke basis pe ADR likh sakte ho. Kal agar framework upgrade painful lage, sirf adapter badlo—pura business logic nahi!*

### Decision Comparison Matrix

| Criterion | Direct HTTP (`RestClient`) | Spring AI 1.1.8 (Java) | Python LangChain / LangGraph |
| :--- | :--- | :--- | :--- |
| **Framework lock-in** | Lowest (only your own DTOs + Spring Web) | Medium (API moves between 1.x → 2.x; isolate behind port!) | High (frequent package churn across versions) |
| **Team skills (Java shop)** | Highest comfort (standard REST/Jackson) | High comfort (DI, YAML, Actuator, JUnit) | Lower unless ML/Python engineers co-own service |
| **Added latency & hops** | Zero extra framework hop | Negligible in-process overhead (ms-level) | Extra HTTP/gRPC network hop + separate runtime |
| **Time to build RAG / Memory / MCP** | Slower (you write boilerplate yourself) | Fast (built-in `ChatMemory`, `VectorStore`, `@Tool`, MCP) | Fastest for cutting-edge research prototypes |
| **Operations & deployment** | One Spring Boot JAR | One Spring Boot JAR (larger dependencies) | Two runtimes (JVM + Python), dual CI/security/monitoring |
| **Best fit** | Minimal/custom endpoints, strict zero-dependency policy | Primary choice for enterprise Java microservices | Dedicated ML research workers behind HTTP/gRPC boundary |

---

## 2. Internals (Under the Hood)

The key pattern is **Contract Testing behind a Hexagonal Port**:

- **`LlmClient`** is your application's owned port: `LlmResult complete(LlmRequest request)`.
- **`DirectOllamaLlmClient`** calls Ollama's `/api/chat` JSON contract directly via `RestClient`.
- **`SpringAiLlmClient`** calls `ChatModel` / `ChatClient` using Spring AI `1.1.8`.
- **`LlmClientAcceptanceTest`** runs the **exact same parameterized test methods** against BOTH implementations (using `MockRestServiceServer` for `DirectOllamaLlmClient` and mocked `ChatModel` for `SpringAiLlmClient`)—proving identical behavior on success, empty responses, blank prompt rejection, and provider errors!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    App["Domain / Application Service"] --> Port["LlmClient Port Interface"]
    Port --> Direct["DirectOllamaLlmClient (RestClient)"]
    Port --> SpringAi["SpringAiLlmClient (Spring AI 1.1.8)"]
    Direct --> Ollama["Ollama /api/chat"]
    SpringAi --> Ollama
    Tests["LlmClientAcceptanceTest (Identical Suite)"] -.-> Direct
    Tests -.-> SpringAi
```

### Package Tree Diff (`com.example.agentic.comparison`)

```text
src/main/java/com/example/agentic/comparison/
├── port/
│   ├── LlmClient.java
│   ├── LlmClientException.java
│   ├── LlmRequest.java
│   └── LlmResult.java
└── adapter/
    ├── DirectOllamaLlmClient.java
    └── SpringAiLlmClient.java
docs/adr/
└── ADR-001-llm-integration-strategy.md
```

---

## 4. Dependencies & Configuration

Uses the exact same `spring-boot-starter-web` + `spring-ai-starter-model-ollama` (BOM `1.1.8`, Boot `3.5.16`) from Day 36.

---

## 5. Architecture Decision Record — `docs/adr/ADR-001-llm-integration-strategy.md`

```markdown
# ADR-001: LLM Integration Strategy for Enterprise Wholesale Agent Services

- **Status:** Accepted
- **Date:** 2026-12-26
- **Deciders:** Backend Architecture Team
- **Scope:** Part IV–VIII Wholesale Billing & Support Agent microservices

## Context

Our Java 17 / Spring Boot 3.5.16 backend needs to call local Ollama (`qwen3:4b`) in development
and approved hosted LLM providers in production, with support for structured outputs, chat memory,
RAG (`pgvector`), read-only tools, and optional MCP exposure. We evaluated:
1. Direct HTTP (`RestClient`) behind an internal `LlmClient` port.
2. Spring AI `1.1.8` behind the exact same `LlmClient` port.
3. A separate Python LangChain / LangGraph microservice.

## Decision

1. **Primary integration:** Use **Spring AI `1.1.8`** inside Spring Boot microservices **wrapped behind our own `LlmClient` / feature port interfaces** (`TicketClassifierPort`, `LlmClient`, etc.).
2. **Escape hatch:** Keep **`DirectOllamaLlmClient`** (`RestClient`) as a proven, tested fallback adapter for tiny single-purpose services or emergency provider-API gaps.
3. **Python boundary:** Do **not** deploy Python LangChain/LangGraph for standard CRUD/billing agent services. Introduce Python only if an ML team owns specialized research pipelines, strictly behind an HTTP/gRPC contract.

## Comparison Against Identical Acceptance Criteria

| Acceptance Test | `DirectOllamaLlmClient` | `SpringAiLlmClient` |
| :--- | :--- | :--- |
| Returns trimmed text + model name + token counts | PASS | PASS |
| Rejects blank user prompt before HTTP/model call | PASS | PASS |
| Fails cleanly on empty assistant output | PASS | PASS |
| Wraps HTTP/provider failures in `LlmClientException` | PASS | PASS |

## Consequences

- **Positive:** Single JVM runtime, Actuator/Micrometer alignment, rapid RAG/Memory/MCP delivery, clean upgrade path because domain code never imports `org.springframework.ai.*`.
- **Negative / Risks:** Spring AI `1.x → 2.x` (Boot 3.5 → 4.x) contains breaking API renames (e.g., `ChatMemory` vs Session APIs), so adapter classes must remain small and well-tested.
- **Revisit Trigger:** Re-evaluate if a critical production model capability is unsupported by Spring AI for >30 days, or if a dedicated Python ML team joins to own multi-step research graphs.
```

---

## 6. Complete Runnable Java 17 Code

### `comparison/port/LlmRequest.java`, `LlmResult.java`, `LlmClientException.java`, `LlmClient.java`

```java
package com.example.agentic.comparison.port;

public record LlmRequest(
        String systemPrompt,
        String userPrompt,
        double temperature
) {
}
```

```java
package com.example.agentic.comparison.port;

public record LlmResult(
        String content,
        String model,
        int promptTokens,
        int completionTokens
) {
}
```

```java
package com.example.agentic.comparison.port;

public class LlmClientException extends RuntimeException {

    public LlmClientException(String message) {
        super(message);
    }

    public LlmClientException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

```java
package com.example.agentic.comparison.port;

public interface LlmClient {

    LlmResult complete(LlmRequest request);
}
```

### `comparison/adapter/DirectOllamaLlmClient.java`

```java
package com.example.agentic.comparison.adapter;

import com.example.agentic.comparison.port.LlmClient;
import com.example.agentic.comparison.port.LlmClientException;
import com.example.agentic.comparison.port.LlmRequest;
import com.example.agentic.comparison.port.LlmResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public class DirectOllamaLlmClient implements LlmClient {

    private final RestClient restClient;
    private final String baseUrl;
    private final String model;

    public DirectOllamaLlmClient(RestClient restClient, String baseUrl, String model) {
        this.restClient = restClient;
        this.baseUrl = baseUrl;
        this.model = model;
    }

    @Override
    public LlmResult complete(LlmRequest request) {
        if (request == null || request.userPrompt() == null || request.userPrompt().isBlank()) {
            throw new IllegalArgumentException("userPrompt must not be blank");
        }
        String system = request.systemPrompt() == null ? "" : request.systemPrompt();
        OllamaChatRequest payload = new OllamaChatRequest(
                model,
                false,
                new OllamaOptions(request.temperature()),
                List.of(
                        new OllamaMessage("system", system),
                        new OllamaMessage("user", request.userPrompt())
                )
        );

        OllamaChatResponse response;
        try {
            response = restClient.post()
                    .uri(baseUrl + "/api/chat")
                    .body(payload)
                    .retrieve()
                    .body(OllamaChatResponse.class);
        } catch (RestClientException ex) {
            throw new LlmClientException("Direct Ollama call failed: " + ex.getMessage(), ex);
        }

        if (response == null || response.message() == null || response.message().content() == null
                || response.message().content().isBlank()) {
            throw new LlmClientException("Direct Ollama returned empty content");
        }

        return new LlmResult(
                response.message().content().trim(),
                response.model() == null ? model : response.model(),
                response.promptEvalCount(),
                response.evalCount()
        );
    }

    record OllamaChatRequest(String model, boolean stream, OllamaOptions options, List<OllamaMessage> messages) {
    }

    record OllamaOptions(double temperature) {
    }

    record OllamaMessage(String role, String content) {
    }

    record OllamaChatResponse(
            String model,
            OllamaMessage message,
            @JsonProperty("prompt_eval_count") int promptEvalCount,
            @JsonProperty("eval_count") int evalCount
    ) {
    }
}
```

### `comparison/adapter/SpringAiLlmClient.java`

```java
package com.example.agentic.comparison.adapter;

import com.example.agentic.comparison.port.LlmClient;
import com.example.agentic.comparison.port.LlmClientException;
import com.example.agentic.comparison.port.LlmRequest;
import com.example.agentic.comparison.port.LlmResult;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;

public class SpringAiLlmClient implements LlmClient {

    private final ChatClient chatClient;
    private final String fallbackModel;

    public SpringAiLlmClient(ChatClient chatClient, String fallbackModel) {
        this.chatClient = chatClient;
        this.fallbackModel = fallbackModel;
    }

    @Override
    public LlmResult complete(LlmRequest request) {
        if (request == null || request.userPrompt() == null || request.userPrompt().isBlank()) {
            throw new IllegalArgumentException("userPrompt must not be blank");
        }
        String system = request.systemPrompt() == null ? "" : request.systemPrompt();

        ChatResponse response;
        try {
            response = chatClient.prompt()
                    .system(system)
                    .user(request.userPrompt())
                    .options(ChatOptions.builder().temperature(request.temperature()).build())
                    .call()
                    .chatResponse();
        } catch (RuntimeException ex) {
            throw new LlmClientException("Spring AI call failed: " + ex.getMessage(), ex);
        }

        if (response == null
                || response.getResult() == null
                || response.getResult().getOutput() == null
                || response.getResult().getOutput().getText() == null
                || response.getResult().getOutput().getText().isBlank()) {
            throw new LlmClientException("Spring AI returned empty content");
        }

        String resolvedModel = response.getMetadata() != null && response.getMetadata().getModel() != null
                ? response.getMetadata().getModel()
                : fallbackModel;

        int promptTokens = 0;
        int completionTokens = 0;
        if (response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
            completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        }

        return new LlmResult(
                response.getResult().getOutput().getText().trim(),
                resolvedModel,
                promptTokens,
                completionTokens
        );
    }
}
```

---

## 7. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=LlmClientAcceptanceTest
```

### PowerShell

```powershell
mvn test "-Dtest=LlmClientAcceptanceTest"
```

---

## 8. Expected Output

```text
[INFO] Running com.example.agentic.comparison.LlmClientAcceptanceTest
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

*(4 identical acceptance tests × 2 implementations = 8 passing contract tests!)*

---

## 9. Tests (`LlmClientAcceptanceTest.java`)

```java
package com.example.agentic.comparison;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.example.agentic.comparison.adapter.DirectOllamaLlmClient;
import com.example.agentic.comparison.adapter.SpringAiLlmClient;
import com.example.agentic.comparison.port.LlmClient;
import com.example.agentic.comparison.port.LlmClientException;
import com.example.agentic.comparison.port.LlmRequest;
import com.example.agentic.comparison.port.LlmResult;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class LlmClientAcceptanceTest {

    enum Impl {
        DIRECT_REST,
        SPRING_AI
    }

    static Stream<Arguments> implementations() {
        return Stream.of(Arguments.of(Impl.DIRECT_REST), Arguments.of(Impl.SPRING_AI));
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void returnsTrimmedTextModelAndTokenCounts(Impl impl) {
        LlmClient client = createSuccessClient(impl);
        LlmResult result = client.complete(new LlmRequest("Be brief.", "What is MOQ?", 0.2));

        assertThat(result.content()).isEqualTo("MOQ means Minimum Order Quantity.");
        assertThat(result.model()).isEqualTo("qwen3:4b");
        assertThat(result.promptTokens()).isEqualTo(18);
        assertThat(result.completionTokens()).isEqualTo(9);
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void rejectsBlankUserPromptBeforeCallingProvider(Impl impl) {
        LlmClient client = createFailureClient(impl);

        assertThatThrownBy(() -> client.complete(new LlmRequest("sys", "   ", 0.2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("blank");
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void failsCleanlyOnEmptyOutput(Impl impl) {
        LlmClient client = createEmptyOutputClient(impl);

        assertThatThrownBy(() -> client.complete(new LlmRequest("sys", "hello", 0.2)))
                .isInstanceOf(LlmClientException.class)
                .hasMessageContaining("empty content");
    }

    @ParameterizedTest
    @MethodSource("implementations")
    void wrapsProviderFailureInLlmClientException(Impl impl) {
        LlmClient client = createFailureClient(impl);

        assertThatThrownBy(() -> client.complete(new LlmRequest("sys", "hello", 0.2)))
                .isInstanceOf(LlmClientException.class)
                .hasMessageContaining("failed");
    }

    private LlmClient createSuccessClient(Impl impl) {
        if (impl == Impl.DIRECT_REST) {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://localhost:11434/api/chat"))
                    .andRespond(withSuccess("""
                            {"model":"qwen3:4b","message":{"role":"assistant","content":"  MOQ means Minimum Order Quantity.  "},"prompt_eval_count":18,"eval_count":9}
                            """, MediaType.APPLICATION_JSON));
            return new DirectOllamaLlmClient(builder.build(), "http://localhost:11434", "qwen3:4b");
        }
        ChatModel chatModel = mock(ChatModel.class);
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .model("qwen3:4b")
                .usage(new DefaultUsage(18, 9, 27))
                .build();
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(
                List.of(new Generation(new AssistantMessage("  MOQ means Minimum Order Quantity.  "))),
                meta
        ));
        return new SpringAiLlmClient(ChatClient.builder(chatModel).build(), "qwen3:4b");
    }

    private LlmClient createEmptyOutputClient(Impl impl) {
        if (impl == Impl.DIRECT_REST) {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://localhost:11434/api/chat"))
                    .andRespond(withSuccess("""
                            {"model":"qwen3:4b","message":{"role":"assistant","content":"   "},"prompt_eval_count":5,"eval_count":0}
                            """, MediaType.APPLICATION_JSON));
            return new DirectOllamaLlmClient(builder.build(), "http://localhost:11434", "qwen3:4b");
        }
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of()));
        return new SpringAiLlmClient(ChatClient.builder(chatModel).build(), "qwen3:4b");
    }

    private LlmClient createFailureClient(Impl impl) {
        if (impl == Impl.DIRECT_REST) {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://localhost:11434/api/chat"))
                    .andRespond(withServerError());
            return new DirectOllamaLlmClient(builder.build(), "http://localhost:11434", "qwen3:4b");
        }
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new RuntimeException("503 upstream"));
        return new SpringAiLlmClient(ChatClient.builder(chatModel).build(), "qwen3:4b");
    }
}
```

---

## 10. Common Errors & Debugging

1. **Choosing a framework before writing the port interface:**
   - **Cause:** `org.springframework.ai.*` leaks into 40 domain classes, turning a 1.x → 2.x upgrade into a painful rewrite.
   - **Fix:** Keep `LlmClient` / feature ports owned by your application; only adapters import Spring AI or Ollama DTOs.
2. **Comparing candidates with unfair tests:**
   - **Cause:** Testing raw REST against edge cases while only testing the happy path for Spring AI.
   - **Fix:** Run one parameterized acceptance test suite across every implementation.
3. **Ignoring operational cost of a second language runtime:**
   - **Cause:** Adopting Python LangGraph for a 20-line workflow inside an all-Java org.
   - **Fix:** Account for Docker images, CVEs, tracing, on-call expertise, and network hops in `ADR-001`.

---

## 11. Production Considerations & Engineering Rules

| Concern | Direct `RestClient` | Spring AI `1.1.8` | Python LangGraph Worker |
| :--- | :--- | :--- | :--- |
| **On-call ownership** | Java backend team | Java backend team | Java + Python/ML teams |
| **Dependency upgrades** | Minimal | Watch Boot 3.5 → 4.x / AI 1.x → 2.x | Watch rapid minor releases |
| **Network hops** | 1 (to LLM) | 1 (to LLM) | 2 (Java → Python → LLM) |

**Engineering rules applied today:**
- **Rule 1 (Untrusted responses):** Both adapters reject blank/empty output consistently.
- **Rule 6 (Provider & framework independence):** `LlmClient` port isolates the entire codebase from framework lock-in.
- **Rule 10 (Token tracking):** Both adapters normalize `promptTokens` and `completionTokens`.
- **Rule 11 (Identical acceptance tests):** Parameterized JUnit 5 suite verifies contract parity offline.

---

## 12. Real-World Example

An enterprise wholesale platform starts Part V (AI Microservices) tomorrow. Armed with `ADR-001`, the team standardizes on **Spring AI `1.1.8` behind owned Java ports** for its Billing Assistant and RAG services, keeps `DirectOllamaLlmClient` as the escape hatch, and defers adding Python until a specialized ML research service justifies the extra runtime.

---

## 13. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Compare lock-in, skills, latency, and operations across all 3 stacks.
2. **10 min — Architecture:** Trace how `LlmClientAcceptanceTest` tests two completely different HTTP/SDK stacks equally.
3. **35 min — Coding:** Implement `LlmClient`, both adapters, and write `docs/adr/ADR-001-llm-integration-strategy.md`.
4. **10 min — Testing:** Run `LlmClientAcceptanceTest` and confirm `8/8` pass.
5. **10 min — Notes:** Customize one risk/revisit trigger in `ADR-001` for your own workplace team.

**Assignment:** Add a 5th parameterized acceptance test verifying that a `null` `systemPrompt` does not throw a `NullPointerException` in either `DirectOllamaLlmClient` or `SpringAiLlmClient`.

### Definition of Done
- [ ] `docs/adr/ADR-001-llm-integration-strategy.md` is complete with context, decision, trade-offs, and revisit triggers.
- [ ] Both `DirectOllamaLlmClient` and `SpringAiLlmClient` implement the exact same `LlmClient` port.
- [ ] All 8 parameterized acceptance tests pass offline with `mvn test`.
- [ ] You can defend why your team picked Spring AI, direct HTTP, or Python without hype.
- [ ] Committed to Git—ready to start **Part V: Enterprise Backend Integration**!

---

## 14. Interview Questions

1. **When would you choose direct `RestClient` over Spring AI in a Java 17 service?**
   - When the service makes a single simple LLM call, requires minimal dependencies, or depends on a brand-new provider feature not yet exposed by Spring AI.
2. **How do you de-risk Spring AI `1.x → 2.x` upgrades?**
   - Put narrow owned port interfaces (`LlmClient`, `TicketClassifierPort`) in front of Spring AI, keep adapters thin, and run parameterized acceptance contract tests against every adapter.
3. **Why shouldn't a Java-only team adopt Python LangChain/LangGraph by default?**
   - It adds a second runtime, extra network hops, separate security/CVE scanning, duplicated auth/observability setup, and an on-call skills gap—justified only when Python-only ML capabilities or team ownership warrant it.
4. **What makes an ADR genuinely useful rather than documentation theater?**
   - Recording concrete alternatives evaluated, objective comparison data (like identical acceptance tests), explicit trade-offs/risks, and clear revisit triggers.
5. **Why test `DirectOllamaLlmClient` and `SpringAiLlmClient` with the exact same acceptance test suite?**
   - To prove behavioral parity (trimming, blank rejection, empty output, error wrapping, token accounting) so swapping adapters never introduces silent regressions.
