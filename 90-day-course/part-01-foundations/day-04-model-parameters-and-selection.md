# Day 4 — Model Parameters and Selection

| Field | Details |
| :--- | :--- |
| **Part** | Part I — Foundations (Days 1–7) |
| **Day** | Day 4 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | `@ConfigurationProperties(prefix = "ai.model")` (`AiModelProperties`), `application.yml`, `GET /api/config/model`, `PromptBenchmarkHelper` comparing zero-shot vs few-shot prompts, tests, and benchmark notes table |
| **Navigation** | Previous: [Day 3 — Prompt Engineering](./day-03-prompt-engineering.md) · Next: [Day 5 — Embeddings and Semantic Similarity](./day-05-embeddings-and-semantic-similarity.md) |

---

## 1. Concept (Simple English + Hinglish)

The **exact same prompt** can behave completely differently depending on generation parameters and model choice. Instead of hard-coding magic numbers inside Java classes, enterprise Spring Boot apps externalize them with `@ConfigurationProperties`.

### Key Generation Parameters

| Parameter | Range / Type | What It Controls | Enterprise Backend Default |
| :--- | :--- | :--- | :--- |
| **Temperature** | `0.0` – `2.0` (`double`) | Randomness of token sampling (`0.0–0.2` = consistent; `0.8+` = creative) | `0.1`–`0.2` for FAQ, extraction, tool calls |
| **Top-p** (nucleus sampling) | `0.0` – `1.0` (`double`) | Keeps only the smallest set of top tokens whose cumulative probability ≥ `p` | `0.85`–`0.95` (tune one of `temperature` or `topP`, rarely both aggressively) |
| **Max output tokens** | Positive `int` | Hard cap on generated tokens per call (controls worst-case latency & cost) | `256`–`512` for short answers |
| **Stop sequences** | `List<String>` | Strings where generation halts immediately (e.g., `"\nUser:"`, `"###"`) | Optional guard against rambling/role bleed |
| **Timeout** | `Duration` | Maximum wait before cancelling a slow/hung model call | `30s`–`60s` local CPU, `10s`–`20s` cloud API |

### Model Size & Quantization (16 GB RAM CPU Laptop Context)

- **Model Size (Parameters):** `4B` (4 billion parameters), `8B`, `14B`, `70B`. Larger models generally reason better and follow complex JSON instructions more reliably, **but** require much more RAM and CPU cycles per token.
- **Quantization (`Q4_K_M`, `Q8_0`, `FP16`):** Compresses model weights from 16-bit floats down to 4-bit or 8-bit integers.
  - A `4B` model in `FP16` needs ~8 GB just for weights.
  - A `4B` model quantized to **4-bit (`Q4_K_M`, Ollama's typical default)** takes ~2.5–3 GB RAM, leaving plenty of headroom on a **16 GB RAM Windows laptop** for IntelliJ IDEA, Spring Boot, Chrome, and Docker/Postgres!
  - Pushing to `14B` or `32B` on a CPU-only 16 GB laptop causes heavy RAM pressure, swap thrashing, and slow token generation (often unusable for interactive APIs).

*Hinglish mein seedha samjho:*  
Chhota quantized model (`qwen3:4b`) Maruti Swift ki tarah hai — daily laptop development ke liye fast, halka, aur affordable. Bada `70B` model cargo truck hai — zaroorat tabhi hai jab production GPU server ho. Aur **temperature** ko risk dial samjho: billing/FAQ/JSON mein hamesha low (`0.0–0.2`) rakho taaki har baar predictable jawab aaye!

### When to Tune Parameters (and When NOT to)

- **Tune low `temperature` (`0.0–0.2`) and tight `maxTokens`** for FAQ, RAG grounding, classification, and tool-calling.
- **Externalize every parameter** in `application.yml` so ops can tune timeouts or swap models via environment variables (`AI_MODEL_NAME`, `AI_MODEL_TIMEOUT`) **without rebuilding the JAR**.
- **Do NOT use high temperature (`0.9+`)** for structured JSON output or factual customer answers.
- **Do NOT leave `timeout` unbounded** — a hung Ollama process will exhaust your Tomcat request threads.

---

## 2. Internals (Under the Hood)

1. **Decoding Filter Pipeline:** For each token step, raw model scores (**logits**) pass through:
   - Division by `temperature` (low value sharpens peaks; high value flattens them).
   - Softmax → probabilities.
   - `top-p` truncation (drops the long tail of unlikely tokens).
   - Sampling → chosen token checked against `stopSequences` and `maxTokens`.
2. **Spring Boot `@ConfigurationProperties` Binding & Fail-Fast Validation:**
   - Using a Java 17 `record` annotated with `@ConfigurationProperties(prefix = "ai.model")` and `@Validated`, Spring Boot binds kebab-case YAML keys (`top-p`, `max-tokens`, `stop-sequences`) to camelCase record components (`topP`, `maxTokens`, `stopSequences`) automatically.
   - If someone deploys with `AI_MODEL_TEMPERATURE=3.5` or `AI_MODEL_MAX_TOKENS=-10`, the application **fails fast at startup** instead of crashing at 2 AM during a live customer request!
3. **Why `@EnableConfigurationProperties` Goes on `AiConfig`, Not on `AgenticApplication`:**
   - Keeps `@WebMvcTest` slices isolated and avoids scanning unexpected beans when unit-testing unrelated controllers.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Yaml["application.yml / Env Vars (ai.model.*)"] --> Props["AiModelProperties (@Validated record)"]
    Props --> Config["AiConfig (@EnableConfigurationProperties)"]
    Props --> Ctrl["ModelConfigController (GET /api/config/model)"]
    Props --> Bench["PromptBenchmarkHelper"]
    Builder["PromptBuilder"] --> Bench
    Est["TokenEstimator"] --> Bench
```

### Package Tree Diff (Day 3 → Day 4)

```text
src/main/java/com/example/agentic/
├── (Days 1–3 files unchanged)
├── AiModelProperties.java       (+ added: validated @ConfigurationProperties record)
├── AiConfig.java                (+ added: @EnableConfigurationProperties)
├── ModelConfigController.java   (+ added: safe read-only GET /api/config/model)
├── PromptBenchmarkResult.java   (+ added: benchmark comparison record)
└── PromptBenchmarkHelper.java   (+ added: compares zero-shot vs few-shot)

src/main/resources/
└── application.yml              (updated: adds ai.model.* section)

src/test/java/com/example/agentic/
├── (Days 1–3 tests unchanged)
├── AiModelPropertiesTest.java     (+ added: binding + invalid config tests)
├── PromptBenchmarkHelperTest.java (+ added: comparison unit tests)
└── ModelConfigControllerTest.java (+ added: MockMvc config endpoint test)
```

---

## 4. Dependencies & Configuration

`pom.xml` remains **unchanged** from Day 1 (`spring-boot-starter-parent:3.5.16`, Java `17`). Note: `spring-boot-starter-validation` already supplies Jakarta Validation needed for `@Validated` configuration properties.

### Optional IDE Autocomplete Dependency (Not Required to Run)
You may leave `pom.xml` untouched; Spring Boot `3.5.16` binds YAML without any extra jar.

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

*(Keep all Day 1–3 classes. Add the five files below.)*

### `src/main/java/com/example/agentic/AiModelProperties.java`

```java
package com.example.agentic;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "ai.model")
public record AiModelProperties(
        @NotBlank(message = "ai.model.name must not be blank")
        String name,

        @NotBlank(message = "ai.model.endpoint must not be blank")
        String endpoint,

        @DecimalMin(value = "0.0", message = "ai.model.temperature must be >= 0.0")
        @DecimalMax(value = "2.0", message = "ai.model.temperature must be <= 2.0")
        double temperature,

        @DecimalMin(value = "0.01", message = "ai.model.top-p must be >= 0.01")
        @DecimalMax(value = "1.0", message = "ai.model.top-p must be <= 1.0")
        double topP,

        @Min(value = 1, message = "ai.model.max-tokens must be >= 1")
        @Max(value = 8192, message = "ai.model.max-tokens must be <= 8192")
        int maxTokens,

        @NotNull(message = "ai.model.timeout must not be null")
        Duration timeout,

        List<String> stopSequences
) {
    public AiModelProperties {
        stopSequences = stopSequences == null ? List.of() : List.copyOf(stopSequences);
    }
}
```

### `src/main/java/com/example/agentic/AiConfig.java`

```java
package com.example.agentic;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(AiModelProperties.class)
public class AiConfig {
}
```

### `src/main/java/com/example/agentic/ModelConfigController.java`

```java
package com.example.agentic;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/config")
public class ModelConfigController {

    private final AiModelProperties properties;

    public ModelConfigController(AiModelProperties properties) {
        this.properties = properties;
    }

    /**
     * Exposes non-secret runtime model parameters for debugging and ops checks.
     * Never expose API keys or bearer tokens from a config endpoint.
     */
    @GetMapping("/model")
    public AiModelProperties getModelConfig() {
        return properties;
    }
}
```

### `src/main/java/com/example/agentic/PromptBenchmarkResult.java`

```java
package com.example.agentic;

public record PromptBenchmarkResult(
        String promptType,
        String modelName,
        int messageCount,
        int estimatedInputTokens,
        int maxOutputTokens,
        int estimatedTotalBudgetTokens,
        long assemblyDurationMicros
) {
}
```

### `src/main/java/com/example/agentic/PromptBenchmarkHelper.java`

```java
package com.example.agentic;

import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class PromptBenchmarkHelper {

    private final PromptBuilder promptBuilder;
    private final TokenEstimator tokenEstimator;
    private final AiModelProperties modelProperties;

    public PromptBenchmarkHelper(
            PromptBuilder promptBuilder,
            TokenEstimator tokenEstimator,
            AiModelProperties modelProperties
    ) {
        this.promptBuilder = promptBuilder;
        this.tokenEstimator = tokenEstimator;
        this.modelProperties = modelProperties;
    }

    /**
     * Compares prompt assembly cost (token budget and CPU prep time) between zero-shot and few-shot templates.
     * Real inference latency must be measured against a live Ollama server starting on Day 8.
     */
    public List<PromptBenchmarkResult> comparePromptTypes(String context, String question) {
        PromptBenchmarkResult zeroShot = measure("zero-shot", context, question, false);
        PromptBenchmarkResult fewShot = measure("few-shot", context, question, true);
        return List.of(zeroShot, fewShot);
    }

    private PromptBenchmarkResult measure(String label, String context, String question, boolean fewShot) {
        long startNanos = System.nanoTime();
        List<PromptMessage> messages = fewShot
                ? promptBuilder.buildFewShotMessages(context, question)
                : promptBuilder.buildZeroShotMessages(context, question);
        String formatted = promptBuilder.formatAsText(messages);
        int inputTokens = tokenEstimator.estimateTokens(formatted);
        long elapsedMicros = (System.nanoTime() - startNanos) / 1_000L;

        return new PromptBenchmarkResult(
                label,
                modelProperties.name(),
                messages.size(),
                inputTokens,
                modelProperties.maxTokens(),
                inputTokens + modelProperties.maxTokens(),
                elapsedMicros
        );
    }
}
```

### Local Benchmark Notes Table (Fill In Starting Day 8)

Record your **actual** hardware measurements when you wire Ollama on Day 8. Do not copy generic internet numbers — CPU speed, RAM bandwidth, and background apps change latency dramatically.

| Prompt Type | Model & Quantization | Estimated Input Tokens | Max Output Tokens | `temperature` | Local Laptop Latency (ms) | Notes / Quality Observation |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| Zero-shot | `qwen3:4b` (default quantized) | *(from `PromptBenchmarkHelper`)* | `512` | `0.2` | *(measure on Day 8)* | Lower input token overhead; test refusal consistency |
| Few-shot | `qwen3:4b` (default quantized) | *(from `PromptBenchmarkHelper`)* | `512` | `0.2` | *(measure on Day 8)* | Higher input tokens; check whether format/refusal improves |
| Zero-shot (high temp) | `qwen3:4b` (default quantized) | *(same as row 1)* | `512` | `0.9` | *(measure on Day 8)* | Expect higher wording variance on repeated runs |

---

## 6. Windows Commands

```bat
mvn clean test
mvn spring-boot:run
```

**Command Prompt:**
```bat
curl -i http://localhost:8080/api/config/model
```

**PowerShell:**
```powershell
curl.exe -i http://localhost:8080/api/config/model
```

Test overriding via environment variable without editing `application.yml` (Command Prompt):
```bat
set AI_MODEL_TEMPERATURE=0.1
set AI_MODEL_MAX_TOKENS=256
mvn spring-boot:run
```

PowerShell equivalent:
```powershell
$env:AI_MODEL_TEMPERATURE="0.1"
$env:AI_MODEL_MAX_TOKENS="256"
mvn spring-boot:run
```

*(Clear them afterward in PowerShell with `Remove-Item Env:AI_MODEL_TEMPERATURE, Env:AI_MODEL_MAX_TOKENS`.)*

---

## 7. Expected Output

`GET http://localhost:8080/api/config/model` (`HTTP/1.1 200 OK`):

```json
{
  "name": "qwen3:4b",
  "endpoint": "http://localhost:11434",
  "temperature": 0.2,
  "topP": 0.9,
  "maxTokens": 512,
  "timeout": "PT30S",
  "stopSequences": [
    "\nUser:",
    "###"
  ]
}
```

> Jackson serializes `java.time.Duration` as ISO-8601 (`"PT30S"` = 30 seconds). Notice `top-p` in YAML binds automatically to `topP` in Java via Spring Boot relaxed binding.

---

## 8. Tests

### `src/test/java/com/example/agentic/AiModelPropertiesTest.java`

```java
package com.example.agentic;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AiModelPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @Test
    void bindsValidModelProperties() {
        contextRunner
                .withPropertyValues(
                        "ai.model.name=qwen3:4b",
                        "ai.model.endpoint=http://localhost:11434",
                        "ai.model.temperature=0.2",
                        "ai.model.top-p=0.9",
                        "ai.model.max-tokens=512",
                        "ai.model.timeout=30s",
                        "ai.model.stop-sequences[0]=###"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    AiModelProperties props = context.getBean(AiModelProperties.class);
                    assertThat(props.name()).isEqualTo("qwen3:4b");
                    assertThat(props.temperature()).isEqualTo(0.2);
                    assertThat(props.topP()).isEqualTo(0.9);
                    assertThat(props.maxTokens()).isEqualTo(512);
                    assertThat(props.timeout()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(props.stopSequences()).containsExactly("###");
                });
    }

    @Test
    void failsStartupWhenTemperatureExceedsMax() {
        contextRunner
                .withPropertyValues(
                        "ai.model.name=qwen3:4b",
                        "ai.model.endpoint=http://localhost:11434",
                        "ai.model.temperature=2.5",
                        "ai.model.top-p=0.9",
                        "ai.model.max-tokens=512",
                        "ai.model.timeout=30s"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void failsStartupWhenMaxTokensIsNonPositive() {
        contextRunner
                .withPropertyValues(
                        "ai.model.name=qwen3:4b",
                        "ai.model.endpoint=http://localhost:11434",
                        "ai.model.temperature=0.2",
                        "ai.model.top-p=0.9",
                        "ai.model.max-tokens=0",
                        "ai.model.timeout=30s"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(AiModelProperties.class)
    static class TestConfig {
    }
}
```

### `src/test/java/com/example/agentic/PromptBenchmarkHelperTest.java`

```java
package com.example.agentic;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptBenchmarkHelperTest {

    @Test
    void fewShotUsesMoreInputTokensThanZeroShot() {
        AiModelProperties props = new AiModelProperties(
                "qwen3:4b",
                "http://localhost:11434",
                0.2,
                0.9,
                512,
                Duration.ofSeconds(30),
                List.of("###")
        );
        PromptBenchmarkHelper helper = new PromptBenchmarkHelper(
                new PromptBuilder(),
                new TokenEstimator(),
                props
        );

        List<PromptBenchmarkResult> results = helper.comparePromptTypes(
                "MOQ is 10 units per SKU.",
                "What is the MOQ?"
        );

        assertThat(results).hasSize(2);
        PromptBenchmarkResult zeroShot = results.get(0);
        PromptBenchmarkResult fewShot = results.get(1);

        assertThat(zeroShot.promptType()).isEqualTo("zero-shot");
        assertThat(fewShot.promptType()).isEqualTo("few-shot");
        assertThat(fewShot.messageCount()).isGreaterThan(zeroShot.messageCount());
        assertThat(fewShot.estimatedInputTokens()).isGreaterThan(zeroShot.estimatedInputTokens());
        assertThat(zeroShot.modelName()).isEqualTo("qwen3:4b");
    }
}
```

### `src/test/java/com/example/agentic/ModelConfigControllerTest.java`

```java
package com.example.agentic;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ModelConfigController.class)
@Import(AiConfig.class)
class ModelConfigControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void returnsExternalizedModelConfiguration() throws Exception {
        mockMvc.perform(get("/api/config/model"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("qwen3:4b"))
                .andExpect(jsonPath("$.temperature").value(0.2))
                .andExpect(jsonPath("$.maxTokens").value(512));
    }
}
```

---

## 9. Common Errors & Debugging

1. **`BindValidationException: Binding validation errors on ai.model`:**  
   Working as designed! Check YAML values — for example, `temperature` must be between `0.0` and `2.0`, `top-p` between `0.01` and `1.0`, and `timeout` must include a unit (`30s`, not bare `30` unless milliseconds are intended).
2. **`NoSuchBeanDefinitionException: AiModelProperties` in `@WebMvcTest`:**  
   `@WebMvcTest` skips `@ConfigurationProperties` scanning unless you `@Import(AiConfig.class)` (or provide a test bean).
3. **`UnsupportedOperationException` when mutating `stopSequences()`:**  
   The compact constructor in `AiModelProperties` wraps the list using `List.copyOf(...)` to enforce immutability — safe across concurrent threads.
4. **Confusing `top-p` with `temperature`:**  
   Do not set both to extreme values simultaneously (e.g., `temperature: 1.5` and `top-p: 0.1`). For deterministic enterprise answers, keep `temperature: 0.1–0.2` and `top-p: 0.9`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 4 Prototype | Production Service |
| :--- | :--- | :--- |
| Config exposure | `GET /api/config/model` returns public settings | Lock down behind admin/internal auth or remove in public APIs; never return secrets |
| Endpoint URL | `http://localhost:11434` | Cluster service URL + TLS + secret API key injected from Vault/Secret Manager |
| Model selection | Single `qwen3:4b` on CPU | Tiered routing: small fast model for classification/FAQ, larger model only for complex tasks |

**Relevant Engineering Rules:**
- **Rule 6:** *Bound loops, deadlines, token budgets, and tool-call counts* (`maxTokens` + `timeout`).
- **Rule 8:** *Never place secrets in prompts, source code, or logs* (or config endpoints!).
- **Rule 10:** *Evaluate with versioned datasets; do not rely only on demos* (use structured benchmark tables, not guesswork).
- **Rule 12:** *Verify framework APIs and dependency coordinates against the exact versions selected.*

---

## 11. Real-World Example: Tiered Model Selection in Enterprise Support

A wholesale ERP gets 10,000 queries/day:
- **70% are simple FAQ / intent routing** (*"Where is my GST PDF?"*) → handled by a small, fast quantized model (or pure semantic search + template!), `temperature: 0.1`, `maxTokens: 150`.
- **25% are policy summarization** → medium model, `temperature: 0.2`, `maxTokens: 400`.
- **5% are complex multi-document billing disputes** → escalated to a stronger model **plus** human review.

Choosing `qwen3:4b` locally teaches you how to design clean prompts and bounded APIs that perform reliably even under strict CPU/RAM constraints!

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Explain temperature, top-p, maxTokens, stop sequences, and quantization.
2. **10 min — Architecture:** Trace how YAML properties reach `PromptBenchmarkHelper` and `ModelConfigController`.
3. **30–45 min — Coding:** Create `AiModelProperties`, `AiConfig`, `ModelConfigController`, and `PromptBenchmarkHelper`.
4. **10 min — Testing:** Run `mvn clean test` and override `AI_MODEL_TEMPERATURE` from PowerShell/CMD.
5. **5–10 min — Notes:** Save the benchmark notes table in your repo; you will fill in real Ollama timings on Day 8.

### Mini Assignment
Write a short unit check or test case verifying that `ai.model.top-p=1.5` fails fast during context startup.

### Definition of Done
- [ ] `ai.model.*` parameters live in `application.yml`, not hard-coded in services.
- [ ] Invalid `temperature` or `max-tokens` fails startup immediately.
- [ ] `GET /api/config/model` returns safe runtime settings (no secrets).
- [ ] `PromptBenchmarkHelperTest` confirms few-shot uses more input tokens than zero-shot.
- [ ] `mvn clean test` passes and changes are committed to Git.

---

## 13. Interview Questions

1. **What is the difference between `temperature` and `top-p`?**  
   `temperature` rescales the logits to flatten or sharpen the entire probability distribution before sampling. `top-p` (nucleus sampling) truncates the vocabulary to the smallest set of most probable tokens summing to `p`.
2. **What does 4-bit quantization (`Q4_K_M`) trade off?**  
   It shrinks model memory usage and improves CPU/GPU memory-bandwidth speed dramatically — making models fit on a 16 GB RAM laptop — at the cost of a small drop in numerical precision and sometimes weaker edge-case reasoning.
3. **Why should `maxTokens` and `timeout` always be configured on LLM calls?**  
   To prevent runaway generation, protect request threads from blocking indefinitely, and enforce predictable worst-case latency and API cost.
4. **Why use `@Validated` `@ConfigurationProperties` on a Java `record` instead of `@Value` scattered across classes?**  
   Type safety, immutability, grouped configuration, relaxed binding (`top-p` → `topP`), and fail-fast Bean Validation at startup before live traffic hits the service.
5. **Why should enterprise apps prefer a low temperature (`0.0–0.2`) for FAQ and tool-calling?**  
   Because factual grounding, refusal consistency, and strict JSON arguments require high repeatability and minimal creative drift — not diverse storytelling.

---

Next: [Day 5 — Embeddings and Semantic Similarity](./day-05-embeddings-and-semantic-similarity.md)
