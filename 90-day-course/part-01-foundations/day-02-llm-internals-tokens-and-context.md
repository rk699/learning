# Day 2 — LLM Internals: Tokens and Context

| Field | Details |
| :--- | :--- |
| **Part** | Part I — Foundations (Days 1–7) |
| **Day** | Day 2 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | Validated `POST /api/chat/demo` endpoint using `ChatRequest`, `ChatResponse`, and `TokenEstimator` helper with unit + `@WebMvcTest` validation tests |
| **Navigation** | Previous: [Day 1 — AI, Generative AI, and Agentic AI](./day-01-ai-genai-and-agentic-ai.md) · Next: [Day 3 — Prompt Engineering](./day-03-prompt-engineering.md) |

---

## 1. Concept (Simple English + Hinglish)

Before you call an LLM from Java, you need a mental model of how it actually reads text and produces output. An LLM does **not** read words or sentences like a human, and it does **not** look up facts in a database.

1. **Tokens:** Text is split into chunks called **tokens** (common words, subwords, punctuation, or whitespace). For rough English estimation, `1 token ≈ 4 characters` (roughly `0.75` words).
2. **Input Tokens & Output Tokens:** Everything you send (system instructions + history + documents + user question) counts as **input tokens**. Everything the model generates counts as **output tokens**. Latency and API cost scale with both — especially output tokens, which are generated one by one!
3. **Context Window:** The maximum total tokens (`input + output`) an LLM can "see" in a single request. Anything outside that window simply does not exist to the model (or older messages get dropped/truncated).
4. **Inference:** The forward pass through the neural network that computes probability scores over the vocabulary and picks the **next token** repeatedly until a stop token or limit is reached.
5. **Temperature:** Controls randomness when picking the next token. `0.0` (or very low like `0.1–0.2`) picks the highest-probability tokens deterministically; higher values (`0.8+`) sample more creatively from lower-probability options.
6. **Hallucination:** When the model generates a **fluent, confident, grammatically perfect answer that is factually wrong** or invented.

*Hinglish mein seedha samjho:*  
LLM koi Google Search ya SQL database nahi hai. Ye ek **next-token prediction engine** hai. Aap jo bhejte ho wo tokens mein toot-ta hai, context window ki limit hoti hai (jaise table ka size — uske upar sirf utne hi papers aa sakte hain). Agar relevant data context window mein nahi hai, ya prompt vague hai, to model *"probability ke hisaab se sabse natural lagne wala sentence"* bana deta hai — chahe wo jhooth (hallucination) hi kyun na ho!

### Why Output Can Be Plausible but Wrong

An LLM optimizes for **statistical plausibility** (what text *sounds* right given training data), **not** verified truth:
- Training data may be outdated (e.g., old GST slabs or discontinued product SKUs).
- It has zero live visibility into your PostgreSQL stock table unless you explicitly pass that data in the request.
- It struggles with multi-digit arithmetic and strict counting because tokens split numbers awkwardly (`12345` might become `123` + `45`).

### When to Estimate and Bound Tokens (and When NOT to Rely on Heuristics)

- **Use a fast character-based estimator** in backend pre-checks, validation guards, rough budgeting, and Day 2–7 demos without adding heavy tokenizer libraries.
- **Do NOT use `chars / 4` for exact billing or hard safety truncation at the boundary** in production: Hinglish, Hindi/Devanagari script, dense JSON, UUIDs, and code generate **more tokens per character** than plain English. Leave a safety margin (e.g., 15–20%) or use the provider's exact token usage counts returned by Ollama/API responses.

---

## 2. Internals (Under the Hood)

Inside an autoregressive Transformer LLM (like `qwen3:4b`):

1. **Tokenization:** Input string → integer token IDs (e.g., `"Hello world"` → `[9707, 1879]`).
2. **Prefill phase:** The model processes all **input tokens** in parallel and caches their Key/Value (`KV cache`) attention states in RAM/VRAM. More context = more RAM used by KV cache!
3. **Decode phase (token-by-token):** For each **output token**, the model predicts a probability distribution across the vocabulary, applies temperature/top-p filtering, samples one token, appends it to the context, and repeats until `<EOS>` (end-of-sequence) or `max_tokens`.
4. **Why Jakarta Validation matters at the API edge:** Before spending CPU/GPU time or cloud tokens on a giant 10 MB payload that blows the context window, `@NotBlank` and `@Size(max = 4000)` reject bad requests immediately in Java in `< 1 ms` with HTTP `400 Bad Request`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client (POST /api/chat/demo)"] --> Valid["Jakarta Validation (@Valid ChatRequest)"]
    Valid -->|"Invalid (400)"| Err["Default Spring Error Response"]
    Valid -->|"Valid"| Ctrl["ChatDemoController"]
    Ctrl --> Est["TokenEstimator (chars / 4 heuristic)"]
    Ctrl --> Svc["AiAssistantService"]
    Svc --> Demo["DemoAiAssistantService"]
    Ctrl --> Resp["ChatResponse (answer)"]
```

### Package Tree Diff (Day 1 → Day 2)

```text
src/main/java/com/example/agentic/
├── AgenticApplication.java      (unchanged)
├── AiAssistantService.java      (unchanged)
├── DemoAiAssistantService.java  (unchanged)
├── HealthController.java        (unchanged)
├── ChatRequest.java             (+ added: validated DTO record)
├── ChatResponse.java            (+ added: response DTO record)
├── TokenEstimator.java          (+ added: token estimation helper)
└── ChatDemoController.java      (+ added: POST /api/chat/demo)

src/test/java/com/example/agentic/
├── DemoAiAssistantServiceTest.java  (unchanged)
├── HealthControllerTest.java        (unchanged)
├── TokenEstimatorTest.java          (+ added: unit tests)
└── ChatDemoControllerTest.java      (+ added: MockMvc + validation tests)
```

---

## 4. Dependencies & Configuration

`pom.xml` is **identical** to Day 1 (`spring-boot-starter-parent:3.5.16`, Java `17`, `spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-test`). No new Maven dependencies are needed on Day 2 because `spring-boot-starter-validation` already provides Jakarta Bean Validation (`@NotBlank`, `@Size`, `@Valid`) and Hibernate Validator.

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-course

server:
  port: 8080

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

*(Keep `AgenticApplication`, `AiAssistantService`, `DemoAiAssistantService`, and `HealthController` from Day 1. Add the four files below.)*

### `src/main/java/com/example/agentic/ChatRequest.java`

```java
package com.example.agentic;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChatRequest(
        @NotBlank(message = "message must not be blank")
        @Size(max = 4000, message = "message must not exceed 4000 characters")
        String message
) {
}
```

### `src/main/java/com/example/agentic/ChatResponse.java`

```java
package com.example.agentic;

public record ChatResponse(String answer) {
}
```

### `src/main/java/com/example/agentic/TokenEstimator.java`

```java
package com.example.agentic;

import org.springframework.stereotype.Component;

@Component
public class TokenEstimator {

    private static final double APPROX_CHARS_PER_TOKEN = 4.0;

    /**
     * Rough heuristic for English prose (~4 characters per token).
     * Non-English scripts, JSON punctuation, and code typically use more tokens per character.
     */
    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return (int) Math.ceil(text.trim().length() / APPROX_CHARS_PER_TOKEN);
    }

    public boolean fitsWithinBudget(String inputText, int reservedOutputTokens, int contextWindowLimit) {
        if (reservedOutputTokens < 0 || contextWindowLimit <= 0) {
            throw new IllegalArgumentException("Token limits must be valid non-negative/positive integers");
        }
        long totalRequired = (long) estimateTokens(inputText) + reservedOutputTokens;
        return totalRequired <= contextWindowLimit;
    }
}
```

### `src/main/java/com/example/agentic/ChatDemoController.java`

```java
package com.example.agentic;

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

    public ChatDemoController(AiAssistantService aiAssistantService, TokenEstimator tokenEstimator) {
        this.aiAssistantService = aiAssistantService;
        this.tokenEstimator = tokenEstimator;
    }

    @PostMapping("/demo")
    public ChatResponse demoChat(@Valid @RequestBody ChatRequest request) {
        int inputTokens = tokenEstimator.estimateTokens(request.message());
        boolean fitsBudget = tokenEstimator.fitsWithinBudget(
                request.message(), RESERVED_OUTPUT_TOKENS, DEMO_CONTEXT_WINDOW);

        if (!fitsBudget) {
            throw new IllegalArgumentException("Input exceeds configured token budget");
        }

        String answer = aiAssistantService.answer(request.message());
        int outputTokens = tokenEstimator.estimateTokens(answer);
        log.info("Demo chat processed: estimatedInputTokens={}, estimatedOutputTokens={}",
                inputTokens, outputTokens);

        return new ChatResponse(answer);
    }
}
```

---

## 6. Windows Commands

### Run Tests and Start Server

```bat
mvn clean test
mvn spring-boot:run
```

### Test Valid Request

**Command Prompt:**
```bat
curl -i -X POST http://localhost:8080/api/chat/demo -H "Content-Type: application/json" -d "{\"message\":\"What is a token in an LLM?\"}"
```

**PowerShell:**
```powershell
curl.exe -i -X POST http://localhost:8080/api/chat/demo -H "Content-Type: application/json" -d '{\"message\":\"What is a token in an LLM?\"}'
```

*(Or use `Invoke-RestMethod` cleanly in PowerShell to avoid quoting headaches:)*
```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/chat/demo -ContentType "application/json" -Body '{"message":"What is a token in an LLM?"}'
```

### Test Validation Failure (Blank Message)

**Command Prompt:**
```bat
curl -i -X POST http://localhost:8080/api/chat/demo -H "Content-Type: application/json" -d "{\"message\":\"   \"}"
```

**PowerShell:**
```powershell
curl.exe -i -X POST http://localhost:8080/api/chat/demo -H "Content-Type: application/json" -d '{\"message\":\"   \"}'
```

---

## 7. Expected Output

### Valid Request (`HTTP/1.1 200 OK`)

```json
{
  "answer": "Demo answer for: What is a token in an LLM?"
}
```

Console log line (notice `"What is a token in an LLM?"` has 26 characters → `ceil(26 / 4.0) = 7`; `"Demo answer for: What is a token in an LLM?"` has 43 characters → `ceil(43 / 4.0) = 11`):

```text
INFO ... ChatDemoController : Demo chat processed: estimatedInputTokens=7, estimatedOutputTokens=11
```

### Blank Message (`HTTP/1.1 400 Bad Request`)

```json
{
  "timestamp": "2026-12-26T07:00:00.000+00:00",
  "status": 400,
  "error": "Bad Request",
  "path": "/api/chat/demo"
}
```

*(On Day 6 we will replace Spring's default error body with a structured `ApiExceptionHandler` that returns clear field-level validation messages and a correlation ID.)*

---

## 8. Tests

### `src/test/java/com/example/agentic/TokenEstimatorTest.java`

```java
package com.example.agentic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TokenEstimatorTest {

    private final TokenEstimator estimator = new TokenEstimator();

    @Test
    void returnsZeroForNullOrBlankText() {
        assertThat(estimator.estimateTokens(null)).isZero();
        assertThat(estimator.estimateTokens("   ")).isZero();
    }

    @Test
    void estimatesTokensUsingFourCharsPerTokenHeuristic() {
        // 26 characters -> ceil(26 / 4.0) = 7
        assertThat(estimator.estimateTokens("What is a token in an LLM?")).isEqualTo(7);
    }

    @Test
    void checksContextWindowBudgetAccurately() {
        assertThat(estimator.fitsWithinBudget("Short prompt", 512, 1024)).isTrue();
        assertThat(estimator.fitsWithinBudget("A".repeat(3000), 512, 1024)).isFalse();
    }

    @Test
    void rejectsInvalidBudgetParameters() {
        assertThatThrownBy(() -> estimator.fitsWithinBudget("hi", -1, 1024))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> estimator.fitsWithinBudget("hi", 100, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
```

### `src/test/java/com/example/agentic/ChatDemoControllerTest.java`

```java
package com.example.agentic;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ChatDemoController.class)
@Import(TokenEstimator.class)
class ChatDemoControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AiAssistantService aiAssistantService;

    @Test
    void returnsAnswerForValidMessage() throws Exception {
        when(aiAssistantService.answer("Hello")).thenReturn("Demo answer for: Hello");

        mockMvc.perform(post("/api/chat/demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"message":"Hello"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Demo answer for: Hello"));
    }

    @Test
    void rejectsBlankMessageWith400() throws Exception {
        mockMvc.perform(post("/api/chat/demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"message":"   "}
                                """))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(aiAssistantService);
    }

    @Test
    void rejectsOversizedMessageWith400() throws Exception {
        String oversized = "x".repeat(4001);

        mockMvc.perform(post("/api/chat/demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"" + oversized + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(aiAssistantService);
    }
}
```

---

## 9. Common Errors & Debugging

1. **`@Valid` does not trigger (blank messages return 200 OK):**  
   Missing `spring-boot-starter-validation` in `pom.xml`, or missing `@Valid` annotation on the `@RequestBody ChatRequest request` parameter. Note: in Spring Boot 3.5.16, imports must come from `jakarta.validation.*`, **not** `javax.validation.*`.
2. **PowerShell JSON quoting error (`JSON parse error: Unexpected character`):**  
   PowerShell strips inner double quotes when calling native executables like `curl.exe`. Either escape them (`'{\"message\":\"Hello\"}'`) or use `Invoke-RestMethod` with a single-quoted JSON string.
3. **`NoSuchBeanDefinitionException: No qualifying bean of type TokenEstimator` in `@WebMvcTest`:**  
   `@WebMvcTest` only scans `@Controller`/`@RestController` beans, not `@Component` beans. Add `@Import(TokenEstimator.class)` on the test class (or `@MockitoBean TokenEstimator`).
4. **Integer overflow when adding token budgets:**  
   Cast to `long` before adding (`(long) estimateTokens(inputText) + reservedOutputTokens`), as done in `TokenEstimator.fitsWithinBudget`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 2 Prototype | Production Service |
| :--- | :--- | :--- |
| Token counting | `chars / 4` rough heuristic | Exact tokenizer or provider-reported `prompt_eval_count` / `eval_count` (Ollama) |
| Max request size | `@Size(max = 4000)` only | `@Size` + HTTP payload limit + rate limiting + token budget per tenant |
| Logging | Logs token counts only (good!) | Keep **raw PII/prompts** out of INFO logs unless explicitly redacted and approved |
| Error payload | Default Spring 400 JSON | Custom `@RestControllerAdvice` (Day 6) without stack trace leaks |

**Relevant Engineering Rules:**
- **Rule 2:** *Validate every model-generated argument (and user input) as untrusted input.*
- **Rule 6:** *Bound loops, deadlines, token budgets, and tool-call counts.*
- **Rule 8:** *Never place secrets in prompts, source code, or logs.*

---

## 11. Real-World Example: Context Overflow in a Wholesale Support Bot

Suppose your wholesale support API naively loads **all 500 past invoices** (say, 80,000 tokens) into the prompt of a local `qwen3:4b` model configured with a `4096`-token context window. Two bad things happen immediately:
1. Either the call fails with a context error, or the server silently truncates the first 76,000 tokens — dropping the **system instructions** and the **latest invoice**!
2. On a 16 GB RAM CPU laptop, KV cache memory spikes and prompt prefill takes tens of seconds per request.

Instead, we bound input size with `@Size`, estimate tokens upfront with `TokenEstimator`, reserve `512` tokens for output, and later (Part II RAG) retrieve only the **top 3 relevant chunks** instead of stuffing all 500 records!

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Memorize the difference between input tokens, output tokens, context window, temperature, and hallucination.
2. **10 min — Architecture:** Trace why `@Valid` blocks oversized input before `TokenEstimator` or `AiAssistantService` ever runs.
3. **30–45 min — Coding:** Add `ChatRequest`, `ChatResponse`, `TokenEstimator`, and `ChatDemoController`.
4. **10 min — Testing:** Run `mvn clean test` and probe both valid and blank JSON payloads with `curl.exe`.
5. **5–10 min — Notes:** Note how many tokens a 10-line JSON invoice uses vs a 10-word English sentence.

### Mini Assignment
Add a `TokenEstimatorTest` case using Hinglish text (e.g., `"Bhaiya mera GST invoice kab milega?"`) and note in your study journal why real BPE tokenizers split Hinglish into more tokens than `chars / 4`.

### Definition of Done
- [ ] `POST /api/chat/demo` returns `{"answer":"Demo answer for: ..."}` for valid JSON.
- [ ] Blank and 4001-character messages return HTTP `400` without invoking `AiAssistantService`.
- [ ] `TokenEstimatorTest` and `ChatDemoControllerTest` pass (`mvn clean test`).
- [ ] You can explain why hallucinations happen even when a sentence sounds confident.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions

1. **What is the difference between a character count, a word count, and a token count?**  
   Models operate on subword tokens produced by a tokenizer (like BPE), not raw characters or whitespace-separated words. Common words are 1 token, while rare words, JSON punctuation, numbers, and non-English scripts often split into multiple tokens.
2. **Why does a large context window not eliminate the need for retrieval (RAG)?**  
   Stuffing huge documents into every request increases latency, RAM (KV cache), and cost, and models can still suffer from "lost in the middle" degradation. Retrieving only relevant chunks stays cheaper, faster, and more accurate.
3. **Why can an LLM sound completely confident while returning a wrong answer?**  
   During decoding, the model samples the statistically most plausible next token given its weights and context. It has no built-in truth verifier or live connection to your database unless you supply verified facts and deterministic checks.
4. **Why should `@Size(max = 4000)` be placed on `ChatRequest` instead of checking length inside `DemoAiAssistantService`?**  
   Validation at the API boundary rejects bad/abusive payloads immediately with HTTP `400`, keeps service logic clean, and prevents wasted CPU, memory, and downstream LLM token spend.
5. **Why is `temperature = 0` still not guaranteed to make an LLM factually correct?**  
   Low temperature only reduces sampling randomness (making output more repeatable). If the model's weights lack the fact or the prompt lacks grounded context, deterministic sampling will simply repeat the most likely *wrong* answer consistently.

---

Next: [Day 3 — Prompt Engineering](./day-03-prompt-engineering.md)
