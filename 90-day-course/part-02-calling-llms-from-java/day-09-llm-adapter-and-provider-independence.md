# Day 9 — LLM Adapter and Provider Independence

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 9 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | Hexagonal `LlmClient` port, `OllamaLlmClient` adapter, offline `StubLlmClient` profile for CI, and `ChatService` decoupled from Ollama |
| **Navigation** | [← Day 8: Call Ollama from Spring Boot](./day-08-call-ollama-from-spring-boot.md) · [Course Index](../README.md) · [Day 10: Conversation API and History →](./day-10-conversation-api-and-history.md) |

---

## 1. Concept (Simple English + Hinglish)

On Day 8, `ChatController` directly imported `OllamaClient`. That worked fast for a demo — but what happens six months later when your company moves from local Ollama to vLLM, AWS Bedrock, Gemini, or OpenAI? You would have to edit every controller, every service, and every test!

Today we apply **Ports and Adapters (Hexagonal Architecture)** — the exact same design pattern you already use with Spring interfaces like `PaymentGateway` or `NotificationSender`:
- **Port (`LlmClient`):** A tiny Java interface in the `application` layer expressing *what* your business logic needs (`String generate(String prompt);`).
- **Adapter (`OllamaLlmClient`):** An implementation in `infrastructure/ollama/` translating that contract into Ollama HTTP calls.
- **Stub Adapter (`StubLlmClient`):** A deterministic offline implementation activated via `@Profile("stub")` so CI builds and frontend developers run with zero GPU or Ollama installed.

**Hinglish mein samjho:**
Aaj hum apna code **provider-independent** bana rahe hain. `ChatService` ko bilkul pata nahi hona chahiye ki peeche Ollama chal raha hai, OpenAI chal raha hai, ya koi dummy stub! `ChatService` sirf `LlmClient` interface ko call karega. Fayda? Kal provider change karna ho toh sirf ek naya adapter class likho — business logic aur unit tests bilkul untouched rahenge.

### When to use the `LlmClient` Adapter Pattern
- Almost **every** production backend calling an LLM.
- Teams running local Ollama on laptops, mock stubs in CI, and cloud LLMs in staging/prod.
- Writing ultra-fast pure Mockito unit tests for prompt logic without spinning up HTTP servers.

### When NOT to over-abstract
- **Do NOT force every vendor-specific feature into one bloated interface** (e.g., vendor-specific audio options, fine-tuning APIs, proprietary caching headers). Keep `LlmClient` minimal and add separate focused ports later (`StreamingLlmClient`, `EmbeddingClient`) when needed.
- **Do NOT swap models silently in prod without re-running evaluations** (Rule 10) — prompt behavior differs between models even behind the exact same interface!

---

## 2. Internals (Under the Hood)

### Dependency Inversion Rule

Without the adapter:
`api (ChatController)` → `infrastructure.ollama (OllamaClient)` → `RestClient`

With Ports & Adapters:
`api (ChatController)` → `application (ChatService)` → `application.port (LlmClient)`
                                                              ▲
                                                              │ implements
                             `infrastructure.ollama (OllamaLlmClient)` ──→ `OllamaClient`
                             `infrastructure.stub (StubLlmClient)` (`@Profile("stub")`)

Notice the arrow! **Source code dependencies point inward** toward `application`, never outward toward HTTP libraries or vendors.

### Why `@Profile("!stub")` + `@Profile("stub")` Works Cleanly
- Default startup (no active profile or `dev`/`prod`): Spring creates `OllamaLlmClient` as the **single** `LlmClient` bean.
- CI / offline test run (`--spring.profiles.active=stub`): Spring skips `OllamaLlmClient` and creates `StubLlmClient` instead.
- Zero `NoUniqueBeanDefinitionException` and zero risk of accidentally hitting localhost in offline CI.

### Bonus: What about OpenAI-compatible adapters later?
Wait — because `LlmClient` only exposes `String generate(String prompt);`, switching to any OpenAI-compatible vLLM/LiteLLM endpoint later is literally one class in `infrastructure/openai/` implementing `LlmClient` with `@ConditionalOnProperty(name = "ai.provider", havingValue = "openai")`. You do **not** touch `ChatService` or `ChatController`!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client"] -->|"POST /api/chat"| Controller["ChatController"]
    Controller -->|"chat(prompt)"| Service["ChatService"]
    Service -->|"generate(prompt)"| Port["LlmClient (Port Interface)"]
    OllamaAdapter["OllamaLlmClient (@Profile '!stub')"] -.->|"implements"| Port
    StubAdapter["StubLlmClient (@Profile 'stub')"] -.->|"implements"| Port
    OllamaAdapter -->|"delegates"| OllamaClient["OllamaClient (RestClient)"]
    OllamaClient -->|"HTTP /api/generate"| Ollama["Local Ollama (qwen3:4b)"]
```

### Cumulative Package Tree Diff (from Day 8)

```text
com.example.agentic
├── api/
│   └── ChatController.java                 [UPDATED: depends on ChatService]
├── application/
│   ├── ChatService.java                    [NEW]
│   └── port/
│       └── LlmClient.java                  [NEW]
├── infrastructure/
│   ├── ollama/
│   │   ├── OllamaClient.java               (unchanged)
│   │   └── OllamaLlmClient.java            [NEW]
│   └── stub/
│       └── StubLlmClient.java              [NEW]
└── config/
    └── OllamaProperties.java               (unchanged)
```

---

## 4. Dependencies & Configuration

### `pom.xml`
No new dependencies needed today — still pure Spring Boot `3.5.16` + Java `17`.

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-course

server:
  port: 8080

ai:
  provider: ollama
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

### `src/main/resources/application-stub.yml`

```yaml
ai:
  provider: stub
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 1. `src/main/java/com/example/agentic/application/port/LlmClient.java`

```java
package com.example.agentic.application.port;

public interface LlmClient {

    String generate(String prompt);
}
```

### 2. `src/main/java/com/example/agentic/infrastructure/ollama/OllamaLlmClient.java`

```java
package com.example.agentic.infrastructure.ollama;

import com.example.agentic.application.port.LlmClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!stub")
public class OllamaLlmClient implements LlmClient {

    private final OllamaClient ollamaClient;

    public OllamaLlmClient(OllamaClient ollamaClient) {
        this.ollamaClient = ollamaClient;
    }

    @Override
    public String generate(String prompt) {
        return ollamaClient.generate(prompt);
    }
}
```

### 3. `src/main/java/com/example/agentic/infrastructure/stub/StubLlmClient.java`

```java
package com.example.agentic.infrastructure.stub;

import com.example.agentic.application.port.LlmClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("stub")
public class StubLlmClient implements LlmClient {

    @Override
    public String generate(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }
        return "[STUB RESPONSE] Received prompt (" + prompt.trim().length() + " chars).";
    }
}
```

### 4. `src/main/java/com/example/agentic/application/ChatService.java`

Notice: **Zero imports** of `OllamaClient`, `RestClient`, or Spring Web classes!

```java
package com.example.agentic.application;

import com.example.agentic.application.port.LlmClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ChatService {

    private final LlmClient llmClient;
    private final String activeProvider;
    private final String modelName;

    public ChatService(
            LlmClient llmClient,
            @Value("${ai.provider:ollama}") String activeProvider,
            @Value("${ai.ollama.model:qwen3:4b}") String modelName
    ) {
        this.llmClient = llmClient;
        this.activeProvider = activeProvider;
        this.modelName = modelName;
    }

    public ChatResult chat(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("Prompt must not be blank");
        }

        String trimmedPrompt = prompt.trim();
        String reply = llmClient.generate(trimmedPrompt);
        String reportedModel = "stub".equalsIgnoreCase(activeProvider) ? "stub-model" : modelName;
        return new ChatResult(reply, reportedModel);
    }

    public record ChatResult(String reply, String model) {
    }
}
```

### 5. `src/main/java/com/example/agentic/api/ChatController.java` (Updated)

```java
package com.example.agentic.api;

import com.example.agentic.api.dto.ChatRequest;
import com.example.agentic.api.dto.ChatResponse;
import com.example.agentic.application.ChatService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        ChatService.ChatResult result = chatService.chat(request.prompt());
        return new ChatResponse(result.reply(), result.model());
    }
}
```

> Keeping `OllamaClient` from Day 8 separate from `OllamaLlmClient` lets `OllamaClient` focus purely on HTTP mechanics, while `OllamaLlmClient` focuses purely on adapting to `LlmClient` (and on Day 13 we can add resilience around the port cleanly without rewriting `ChatService`!).

---

## 6. Windows Commands

### Run Unit + Profile Tests (Zero Ollama Needed)
```powershell
mvn test
```

### Run App in Offline Stub Profile
**PowerShell:**
```powershell
mvn spring-boot:run "-Dspring-boot.run.profiles=stub"
```

**Command Prompt (`cmd.exe`):**
```bat
mvn spring-boot:run -Dspring-boot.run.profiles=stub
```

### Call `POST /api/chat` Against Stub Profile
```bat
curl.exe -s -X POST http://localhost:8080/api/chat -H "Content-Type: application/json" -d "{\"prompt\": \"Hello from offline CI\"}"
```

### Run Normally Against Ollama
```bat
mvn spring-boot:run
```

---

## 7. Expected Output

### With `--spring.profiles.active=stub`
```json
{
  "reply": "[STUB RESPONSE] Received prompt (21 chars).",
  "model": "stub-model"
}
```

### With Default Profile (Ollama running)
```json
{
  "reply": "Hello! How can I help you today?",
  "model": "qwen3:4b"
}
```

---

## 8. Tests

### 1. `src/test/java/com/example/agentic/application/ChatServiceTest.java` (Pure JUnit 5 + Mockito — Runs in Milliseconds!)

```java
package com.example.agentic.application;

import com.example.agentic.application.port.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatServiceTest {

    @Mock
    private LlmClient llmClient;

    @Test
    void chatDelegatesTrimmedPromptToLlmClient() {
        ChatService service = new ChatService(llmClient, "ollama", "qwen3:4b");
        when(llmClient.generate("Explain Java records")).thenReturn("Records are immutable data carriers.");

        ChatService.ChatResult result = service.chat("  Explain Java records  ");

        assertThat(result.reply()).isEqualTo("Records are immutable data carriers.");
        assertThat(result.model()).isEqualTo("qwen3:4b");
        verify(llmClient).generate("Explain Java records");
    }

    @Test
    void chatReportsStubModelWhenProviderIsStub() {
        ChatService service = new ChatService(llmClient, "stub", "qwen3:4b");
        when(llmClient.generate("Ping")).thenReturn("[STUB RESPONSE] Received prompt (4 chars).");

        ChatService.ChatResult result = service.chat("Ping");

        assertThat(result.model()).isEqualTo("stub-model");
    }

    @Test
    void chatRejectsBlankPromptWithoutCallingProvider() {
        ChatService service = new ChatService(llmClient, "ollama", "qwen3:4b");

        assertThatThrownBy(() -> service.chat("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Prompt must not be blank");
        verifyNoInteractions(llmClient);
    }

    @Test
    void chatPropagatesProviderFailure() {
        ChatService service = new ChatService(llmClient, "ollama", "qwen3:4b");
        when(llmClient.generate("Hi")).thenThrow(new IllegalStateException("Empty response from Ollama"));

        assertThatThrownBy(() -> service.chat("Hi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Empty response from Ollama");
    }
}
```

### 2. `src/test/java/com/example/agentic/api/ChatControllerTest.java` (Updated to Mock `ChatService`)

```java
package com.example.agentic.api;

import com.example.agentic.application.ChatService;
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
    private ChatService chatService;

    @Test
    void chatReturnsOkWithReply() throws Exception {
        when(chatService.chat("Hi")).thenReturn(new ChatService.ChatResult("Hello!", "qwen3:4b"));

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
                                {"prompt": ""}
                                """))
                .andExpect(status().isBadRequest());
    }
}
```

### 3. `src/test/java/com/example/agentic/infrastructure/stub/StubLlmClientProfileTest.java`

```java
package com.example.agentic.infrastructure.stub;

import com.example.agentic.application.ChatService;
import com.example.agentic.application.port.LlmClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("stub")
class StubLlmClientProfileTest {

    @Autowired
    private LlmClient llmClient;

    @Autowired
    private ChatService chatService;

    @Test
    void stubProfileWiresStubLlmClient() {
        assertThat(llmClient).isInstanceOf(StubLlmClient.class);

        ChatService.ChatResult result = chatService.chat("smoke test");
        assertThat(result.reply()).startsWith("[STUB RESPONSE]");
        assertThat(result.model()).isEqualTo("stub-model");
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| `NoUniqueBeanDefinitionException: expected single matching bean but found 2` | Both `OllamaLlmClient` and `StubLlmClient` matched the active profile. | Put `@Profile("!stub")` on `OllamaLlmClient` and `@Profile("stub")` on `StubLlmClient`. |
| `NoSuchBeanDefinitionException: No qualifying bean of type 'LlmClient'` | Forgot `@Component` or placed adapter outside `com.example.agentic` component scan package. | Keep adapters under `com.example.agentic.infrastructure.*` and annotate with `@Component`. |
| `ChatControllerTest` fails after refactoring `ChatController` | Test still uses `@MockitoBean OllamaClient` instead of `ChatService`. | Update `ChatControllerTest` to `@MockitoBean ChatService`. |
| Stub profile accidentally returns `"qwen3:4b"` as model name | `application-stub.yml` did not override `ai.provider: stub`. | Add `ai.provider: stub` in `src/main/resources/application-stub.yml`. |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **Provider Selection** | Spring `@Profile("stub")` | Feature-flagged multi-provider routing (primary + fallback provider, e.g., primary cloud API -> secondary local model) |
| **Contract Richness** | `String generate(String prompt)` | Typed `LlmResponse(text, model, tokenUsage, finishReason, latencyMs)` once billing/observability are needed |
| **Model Migration** | Swap adapter class | Swap adapter **AND** run golden evaluation dataset before traffic shift (Rule 10) |
| **Testing** | Pure Mockito unit tests + `stub` profile | Unit tests + contract tests per adapter + offline CI smoke test + scheduled live canary eval |

### Engineering Rules Applied Today
- **Rule 9 (Deterministic fallback):** `StubLlmClient` guarantees CI and local UI dev work even when no LLM is available.
- **Rule 10 (Versioned evals before trusting swaps):** Provider independence makes swapping easy, *not* risk-free — always evaluate outputs after changing models.
- **Rule 11 (Separate prototype vs prod):** Keep `LlmClient` clean now; evolve into richer response metadata deliberately.
- **Rule 12 (Verify exact versions):** Zero external magic frameworks; plain Spring Boot `3.5.16` DI + `@Profile`.

---

## 11. Real-World Example: Enterprise Multi-Environment Deployment

A mid-sized ERP software company deploys their Spring Boot AI service across three environments:
- **Developer laptops:** `ollama` profile → `OllamaLlmClient` (`qwen3:4b`, zero cost, private data).
- **GitHub Actions CI:** `stub` profile → `StubLlmClient` (sub-second deterministic builds, zero GPU bill).
- **Staging / Production:** `vllm` or `bedrock` profile → new adapter implementing the exact same `LlmClient` interface.

Because `ChatService` and every downstream feature (Days 10–14) only import `LlmClient`, **not a single business service changes** across all three environments.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Review Dependency Inversion & why `application` must never import `infrastructure`.
2. **10 min:** Sketch the `ChatController -> ChatService -> LlmClient <- Adapter` diagram.
3. **35 min:** Add `LlmClient`, `OllamaLlmClient`, `StubLlmClient`, `ChatService`, `application-stub.yml`, and update `ChatController`.
4. **20 min:** Add `ChatServiceTest`, `StubLlmClientProfileTest`, update `ChatControllerTest`, and run `mvn test`.
5. **5–10 min:** Run with `-Dspring-boot.run.profiles=stub`, test with `curl.exe`, and record 1 takeaway.

### Hands-on Assignment
Create a second test-only implementation `UpperCaseEchoLlmClient` inside `src/test/java` and verify `ChatService` works with it without modifying a single line of production code.

### Definition of Done
- [ ] `ChatService` has **zero** imports of `OllamaClient` or `RestClient`.
- [ ] `LlmClient` interface signature is exactly `String generate(String prompt);`.
- [ ] `mvn test` passes completely (including `ChatServiceTest` and `StubLlmClientProfileTest`).
- [ ] Starting with `stub` profile serves `POST /api/chat` without Ollama running.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: How does the Ports and Adapters pattern help when building AI backends in Spring Boot?**
   **A:** It isolates vendor HTTP payloads, SDKs, and authentication inside `infrastructure` adapters while `application` services depend only on a minimal `LlmClient` port. This enables fast unit testing with mocks, offline CI stubs, and seamless provider swaps.

2. **Q: Why should `LlmClient` NOT live in `infrastructure/ollama`?**
   **A:** That would violate Dependency Inversion — your business services would still import an Ollama package name. Putting `LlmClient` in `application.port` keeps dependencies pointing inward.

3. **Q: If you swap `qwen3:4b` for another model behind `LlmClient`, are you guaranteed identical behavior?**
   **A:** No. Code compiles and tests pass, but prompt adherence, JSON formatting, safety, and latency vary by model. You must re-run versioned evaluations before rolling out the swap in production.

4. **Q: What happens if two beans implement `LlmClient` without `@Profile`, `@Primary`, or `@Qualifier`?**
   **A:** Spring fails at startup with `NoUniqueBeanDefinitionException`. Using mutually exclusive `@Profile` annotations (or `@ConditionalOnProperty`) ensures exactly one adapter is active per environment.

5. **Q: Why is `StubLlmClient` valuable beyond unit tests?**
   **A:** It lets frontend engineers, QA smoke tests, and CI pipelines start the full Spring Boot application (`@SpringBootTest`, Docker compose, REST checks) deterministically with zero GPU cost or network flakiness.
