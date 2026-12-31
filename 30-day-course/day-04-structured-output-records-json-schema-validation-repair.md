# Day 4 — Structured Output: Java Records, JSON Schema, Validation & Repair Loops

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 4 of 30 |
| **Estimated Study Time** | 2.5–3 hours (constrained decoding + `<think>` sanitizer + Bean Validation + repair loop) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b)` · `Jakarta Validation` |
| **Deliverable** | Strongly typed `OrderTriageRecord` extraction using **Spring AI `BeanOutputConverter` + `OllamaChatOptions.outputSchema()`** and **LangChain4j `ResponseFormat` + `JsonSchema` + `@Description`**, **`ThinkTagSanitizer`**, **bounded 2-retry Jakarta Bean Validation repair loop**, and deterministic fallback — with complete offline JUnit 5 tests |
| **Navigation** | [← Day 3](./day-03-structured-prompt-engineering-and-system-policies.md) · [Index](./README.md) · [Day 5 →](./day-05-streaming-responses-sse-webflux-backpressure.md) |

---

## Learning Objectives

By the end of Day 4, you will be able to:

1. Generate JSON Schemas from Java `record` types using **Spring AI `BeanOutputConverter`** (`.entity(Record.class)` and `ParameterizedTypeReference<List<...>>`) and enforce them natively in Ollama via `outputSchema(...)` / `format(...)`.
2. Build explicit structured schemas in **LangChain4j `1.25.0-beta35`** using `ResponseFormat`, `JsonSchema`, `JsonObjectSchema`, and `@Description`.
3. Safely strip **`<think>...</think>`** reasoning blocks (including unclosed tags) and markdown code fences emitted by `qwen3:4b` before JSON deserialization.
4. Distinguish **syntactic validity** (valid JSON matching schema) from **semantic validity** (business constraints enforced by Jakarta Bean Validation `@Valid` / `Validator`).
5. Implement a **bounded validation-and-repair retry loop** (`MAX_REPAIR_RETRIES = 2`) that feeds exact `ConstraintViolation` messages back to the LLM — and drops cleanly to a **deterministic fallback** when retries exhaust.

---

## 1. Core Concepts

### 1.1 The 3 Levels of Output Reliability

Never ship raw `.content()` strings into downstream microservices:

| Level | Technique | Guarantees Valid JSON Syntax? | Guarantees Required Keys & Types? | Guarantees Business Rules (`amount >= 0`, `ORD-\d{4}`)? |
| :--- | :--- | :---: | :---: | :---: |
| **1. Soft Prompting** | *"Reply only in JSON"* | No | No | No |
| **2. Constrained Decoding (Schema)** | Ollama `format` / JSON Schema grammar sampling | **Yes** (within GBNF grammar) | **Yes** | **No** (can still emit `orderId: "bad"` or `confidence: 1.5`!) |
| **3. Schema + Bean Validation + Repair Loop** | Constrained schema + `Validator` + bounded retry + deterministic fallback | **Yes** | **Yes** | **Yes** (hard Java guarantee!) |

### 1.2 How Grammar-Constrained Decoding Works in Ollama

When Ollama receives `"format": { "type": "object", ... }` on `/api/chat`:
1. `llama.cpp` compiles the JSON Schema into a **GBNF grammar** (context-free grammar over tokens).
2. At every decode step, logits for any token that would violate the grammar (e.g., prose like `"Sure! Here is..."` or an invalid enum string) are **masked to `-∞`** before softmax!
3. Even a 3B–4B quantized model produces syntactically valid JSON matching your keys and enum values nearly 100% of the time.

> [!WARNING]
> **Two real-world caveats with Ollama schema mode:**  
> 1. GBNF grammar does **not** enforce every semantic constraint (`@Pattern`, cross-field rules, `BigDecimal` precision vs server DB). Always run **Jakarta Bean Validation** after deserialization!  
> 2. Reasoning models like `qwen3:4b` sometimes wrap reasoning inside `<think>...</think>` when `format` is omitted or soft-prompted (or during tool calls). Always run `ThinkTagSanitizer` defensively before Jackson parsing.

### 1.3 Why `BigDecimal` + String Representation Matters in JSON Schemas

- Use **`BigDecimal`** in Java `record`s for money fields (never `double`!).
- Validate with `@DecimalMin("0.00")`, `@Digits(integer = 10, fraction = 2)`, and `@NotNull`.
- Remember Day 1's Golden Rule: even a valid `BigDecimal` returned by the LLM is **unverified** until compared against your authoritative database/repository value!

### 1.4 Bounded Validation-and-Repair Loop

When deserialization or Jakarta validation fails:
1. Capture exact structured errors (e.g., `orderId: must match ^ORD-\d{4}$`, `confidence: must be less than or equal to 1.00`).
2. Append the failed draft + exact violations as a concise repair instruction.
3. Re-invoke the LLM with `temperature = 0.0` — capped strictly at **`MAX_REPAIR_RETRIES = 2`** (3 total calls max!).
4. If attempt #3 still fails (or Ollama throws a timeout/connection error), return a **deterministic `Fallback` record** marked `fallbackUsed = true` and route for human review.

### 1.5 When NOT to Use Structured Repair Loops

Do **not** loop blindly when:
- The error is a **business data error** (e.g., `ORD-9999` doesn't exist in DB) — no LLM retry can make an order exist!
- The client request timeout is nearly spent — track total wall-clock budget too.
- The failure is network/Ollama-down (`ResourceAccessException`) — fail fast to fallback without wasting retries.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Spring AI `1.1.8`: `BeanOutputConverter` & `.entity(...)`

Under the hood of `chatClient.prompt()...call().entity(OrderTriageOutput.class)`:
1. `BeanOutputConverter<T>` uses **`victools/jsonschema-generator`** + Jackson annotations (`@JsonProperty`, `@JsonPropertyDescription`, `@JsonClassDescription`, `@JsonPropertyOrder`) to produce a JSON Schema string and `Map<String, Object>`.
2. Calling `.entity(new ParameterizedTypeReference<List<OrderRiskItem>>() {})` works identically for generic collections where Java type erasure strips `List<T>` at runtime!
3. When you want **native Ollama grammar enforcement** (stronger than prompt text alone!), pass `outputConverter.getJsonSchema()` into **`OllamaChatOptions.builder().outputSchema(schema).build()`** (Spring AI 1.1's `StructuredOutputChatOptions` method, which populates Ollama's native `format` JSON field on `/api/chat` — or `.format(outputConverter.getJsonSchemaMap())` / `.format("json")` for unstructured JSON mode).
4. **Watch out for `@JsonProperty(required = true)`**: in Java `record`s, BeanOutputConverter respects Jackson annotations; adding `@JsonProperty(required = true)` explicitly guarantees `required` arrays inside the schema!

### 2.2 LangChain4j `1.25.0-beta35`: `ResponseFormat` + `JsonSchema` + `@Description`

LangChain4j offers **two** structured-output APIs:
1. **High-level declarative (`@AiService`)**: simply declare the return type as `OrderTriageOutput` annotated with `@Description(...)` (`dev.langchain4j.model.output.structured.Description`). LangChain4j auto-generates the JSON schema and parses the response into the Java `record`.
2. **Low-level explicit (`ChatModel.chat(ChatRequest)`)**: construct `JsonObjectSchema` → `JsonSchema` → `ResponseFormat` (`ResponseFormatType.JSON`), giving you **exact control** over required fields, enums, repair retries, and raw text inspection before Jackson deserialization!

---

## 3. Real-World Enterprise Examples

### Example 1 — Automated Invoice Discrepancy Triage
- **Problem:** ERP ingests unstructured vendor emails claiming short shipments; downstream Kafka topic expects strict JSON (`InvoiceDiscrepancyEvent`).
- **Deterministic Java:** Enforces GBNF schema + Jakarta validation (`@Pattern` on PO number, `@DecimalMin("0.01")` on claimed amount, max 500-char summary), bounded 2-retry repair loop, fallback to `MANUAL_REVIEW` dead-letter queue.
- **LLM Role:** Extracts structured claim fields from messy prose.
- **Human Gate:** Accounts payable reviews claims exceeding `5000.00 INR` or flagged `fallbackUsed = true`.

### Example 2 — Batch Compliance Risk Classification (`List<OrderRiskItem>`)
- **Problem:** Nightly job classifies 20 support notes into a typed `List<OrderRiskItem>` using `ParameterizedTypeReference<List<OrderRiskItem>>`.
- **Deterministic Java:** Validates every list element (`@Valid` cascading validation on wrapper record!) and verifies every `orderId` exists in DB.
- **LLM Role:** Scores risk labels across the batch in one structured pass.
- **Human Gate:** Compliance officer reviews `HIGH` risk items before account hold.

### Example 3 — Claims Intake API with Zero-Downtime Fallback
- **Problem:** Customer portal expects valid JSON even if local Ollama is overloaded or emits malformed reasoning tags.
- **Deterministic Java:** `ThinkTagSanitizer` removes `<think>...</think>`, `StructuredRepairService` retries up to 2 times, and if Ollama fails completely returns HTTP `200` with `manualReviewRequired = true`, `fallbackUsed = true` so intake never drops a customer ticket.
- **LLM Role:** Best-effort structured pre-classification.
- **Human Gate:** Claims specialist processes fallback tickets with zero lost data.

---

## 4. Architecture

### 4.1 Schema Enforcement, Sanitization, Validation & Repair Flow

```mermaid
flowchart TD
    Req["Triage Request (Order Snapshot + Customer Text)"] --> Loop["StructuredRepairService (attempt = 0..MAX_RETRIES)"]
    Loop --> Opt["OllamaChatOptions (outputSchema + temp=0.0)"]
    Opt --> LLM["Ollama /api/chat (GBNF JSON Schema Decoding)"]
    LLM -- "Network / Timeout Error" --> FB["Deterministic Fallback (fallbackUsed=true)"]
    LLM -- "Raw Text" --> San["ThinkTagSanitizer (Strip <think>...</think> & Fences)"]
    San --> Parse["BeanOutputConverter / Jackson ObjectMapper"]
    Parse -- "JsonProcessingException" --> Retry{"attempt < 2?"}
    Parse -- "Parsed Record" --> Val["Jakarta Validator.validate(record)"]
    Val -- "Violations Empty" --> OK["Return Validated Result (attemptsUsed)"]
    Val -- "ConstraintViolations" --> Retry
    Retry -- "Yes" --> Feed["Append Exact Violations as Repair Prompt"]
    Feed --> Loop
    Retry -- "No" --> FB
```

### 4.2 Package Layout

```text
day04-structured-output/
├── pom.xml                                              # Boot 3.5.16 + Spring AI 1.1.8 + validation
└── src/
    ├── main/
    │   ├── java/com/example/agentic/day04/
    │   │   ├── Day04Application.java
    │   │   ├── model/TriageCategory.java                # Enum: DAMAGED_GOODS, LATE_DELIVERY, etc.
    │   │   ├── model/OrderTriageOutput.java             # Validated record + Jackson schema annotations
    │   │   ├── model/OrderRiskItem.java                 # Generic List<T> extraction item
    │   │   ├── model/ValidatedTriageResult.java         # Output + attempts + violations + fallbackUsed
    │   │   ├── service/ThinkTagSanitizer.java           # Strips <think>...</think> & markdown fences
    │   │   ├── service/StructuredRepairService.java     # BeanOutputConverter + outputSchema + Validator + max 2 retries
    │   │   ├── service/BatchRiskExtractor.java          # ParameterizedTypeReference<List<OrderRiskItem>>
    │   │   └── web/StructuredOutputController.java
    │   └── resources/application.yml
    └── test/java/com/example/agentic/day04/
        ├── ThinkTagSanitizerTest.java                   # Closed, unclosed, multiline, fenced JSON
        └── StructuredRepairServiceTest.java             # Mocked ChatModel: 1st fail -> repair -> pass, max retry -> fallback

day04-langchain4j-structured/                            # Isolated LangChain4j 1.25.0-beta35 module
└── src/main/java/com/example/agentic/day04/lc4j/
    ├── OrderTriageLc4jRecord.java                       # @Description annotations
    └── LangChain4jStructuredService.java                # ResponseFormat + JsonSchema + JsonObjectSchema
```

---

## 5. Complete Runnable Code

### 5.1 `day04-structured-output/pom.xml`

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
    <artifactId>day04-structured-output</artifactId>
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
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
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
  port: 8085

spring:
  application:
    name: day04-structured-output
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          num-ctx: 4096
          temperature: 0.0
          repeat-penalty: 1.05
          keep-alive: 10m
```

```java
package com.example.agentic.day04;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day04Application {
    public static void main(String[] args) {
        SpringApplication.run(Day04Application.class, args);
    }
}
```

### 5.3 Records & Enums with Jakarta Validation + Jackson Schema Metadata

```java
package com.example.agentic.day04.model;

public enum TriageCategory {
    DAMAGED_GOODS,
    LATE_DELIVERY,
    BILLING_DISPUTE,
    RETURN_REQUEST,
    MANUAL_REVIEW
}
```

```java
package com.example.agentic.day04.model;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

@JsonClassDescription("Structured triage output for a B2B customer order issue.")
@JsonPropertyOrder({"orderId", "category", "claimedAmount", "confidence", "manualReviewRequired", "summary"})
public record OrderTriageOutput(
        @NotBlank
        @Pattern(regexp = "^ORD-\\d{4}$", message = "must match ORD-XXXX (4 digits)")
        @JsonProperty(required = true)
        @JsonPropertyDescription("Exact order identifier matching ORD-XXXX")
        String orderId,

        @NotNull
        @JsonProperty(required = true)
        @JsonPropertyDescription("Issue category enum value")
        TriageCategory category,

        @NotNull
        @DecimalMin(value = "0.00", message = "must be >= 0.00")
        @Digits(integer = 10, fraction = 2, message = "must have at most 2 decimal places")
        @JsonProperty(required = true)
        @JsonPropertyDescription("Claimed refund or disputed amount with 2 decimals; 0.00 if unspecified")
        BigDecimal claimedAmount,

        @NotNull
        @DecimalMin(value = "0.00", message = "must be >= 0.00")
        @DecimalMax(value = "1.00", message = "must be <= 1.00")
        @JsonProperty(required = true)
        @JsonPropertyDescription("Confidence score between 0.00 and 1.00")
        BigDecimal confidence,

        @JsonProperty(required = true)
        @JsonPropertyDescription("True if issue needs manual human review")
        boolean manualReviewRequired,

        @NotBlank
        @Size(max = 200, message = "must be at most 200 characters")
        @JsonProperty(required = true)
        @JsonPropertyDescription("One concise factual sentence summarizing the request")
        String summary
) {}
```

```java
package com.example.agentic.day04.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record OrderRiskItem(
        @NotBlank @Pattern(regexp = "^ORD-\\d{4}$") String orderId,
        @NotNull TriageCategory category,
        @NotBlank String riskLevel
) {}
```

```java
package com.example.agentic.day04.model;

import java.util.List;

public record ValidatedTriageResult(
        OrderTriageOutput payload,
        int attemptsUsed,
        boolean fallbackUsed,
        List<String> repairHistory
) {}
```

### 5.4 `ThinkTagSanitizer.java`

```java
package com.example.agentic.day04.service;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class ThinkTagSanitizer {

    // DOTALL so multi-line reasoning blocks inside qwen3:4b <think>...</think> are removed safely.
    private static final Pattern CLOSED_THINK_BLOCK = Pattern.compile("(?is)<think>.*?</think>");
    private static final Pattern UNCLOSED_THINK_BLOCK = Pattern.compile("(?is)<think>.*$");
    private static final Pattern MARKDOWN_FENCE = Pattern.compile("(?is)```(?:json)?\\s*(.*?)\\s*```");

    public String stripReasoningAndFences(String rawOutput) {
        if (rawOutput == null) {
            return "";
        }
        String withoutClosed = CLOSED_THINK_BLOCK.matcher(rawOutput).replaceAll("");
        String withoutThink = UNCLOSED_THINK_BLOCK.matcher(withoutClosed).replaceAll("").trim();

        var fenceMatcher = MARKDOWN_FENCE.matcher(withoutThink);
        if (fenceMatcher.find()) {
            return fenceMatcher.group(1).trim();
        }
        return withoutThink;
    }
}
```

### 5.5 `StructuredRepairService.java` (Bounded 2-Retry Validation & Repair Loop)

```java
package com.example.agentic.day04.service;

import com.example.agentic.day04.model.OrderTriageOutput;
import com.example.agentic.day04.model.TriageCategory;
import com.example.agentic.day04.model.ValidatedTriageResult;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class StructuredRepairService {

    private static final Logger log = LoggerFactory.getLogger(StructuredRepairService.class);
    public static final int MAX_REPAIR_RETRIES = 2; // 1 initial attempt + up to 2 repairs = 3 max calls

    private final ChatModel chatModel;
    private final Validator validator;
    private final ThinkTagSanitizer sanitizer;
    private final BeanOutputConverter<OrderTriageOutput> outputConverter;

    public StructuredRepairService(ChatModel chatModel, Validator validator, ThinkTagSanitizer sanitizer) {
        this.chatModel = chatModel;
        this.validator = validator;
        this.sanitizer = sanitizer;
        this.outputConverter = new BeanOutputConverter<>(OrderTriageOutput.class);
    }

    public ValidatedTriageResult extractWithRepair(String fallbackOrderId, String customerText) {
        String jsonSchema = outputConverter.getJsonSchema();
        List<String> repairHistory = new ArrayList<>();

        String systemPrompt = """
                You extract structured B2B order triage JSON.
                Output strictly JSON matching the provided schema. Never invent order IDs or amounts.
                """;

        List<Message> conversation = new ArrayList<>();
        conversation.add(new SystemMessage(systemPrompt));
        conversation.add(new UserMessage(
                "Known orderId hint: " + fallbackOrderId + "\nCustomer text:\n"
                        + customerText + "\n\n" + outputConverter.getFormat()
        ));

        OllamaChatOptions options = OllamaChatOptions.builder()
                .temperature(0.0)
                .repeatPenalty(1.05)
                .numCtx(4096)
                .numPredict(256)
                .outputSchema(jsonSchema) // Enforces Ollama native GBNF JSON Schema decoding!
                .build();

        for (int attempt = 1; attempt <= MAX_REPAIR_RETRIES + 1; attempt++) {
            String rawText;
            try {
                ChatResponse response = chatModel.call(new Prompt(new ArrayList<>(conversation), options));
                rawText = response.getResult() != null && response.getResult().getOutput() != null
                        ? response.getResult().getOutput().getText()
                        : "";
            } catch (RuntimeException ex) {
                log.warn("LLM invocation failed on attempt {} — returning deterministic fallback: {}",
                        attempt, ex.getMessage());
                repairHistory.add("Attempt " + attempt + " transport failure: " + ex.getMessage());
                return deterministicFallback(fallbackOrderId, attempt, repairHistory);
            }

            String cleanedJson = sanitizer.stripReasoningAndFences(rawText);
            OrderTriageOutput parsed;
            try {
                parsed = outputConverter.convert(cleanedJson);
                if (parsed == null) {
                    throw new IllegalArgumentException("Converter returned null");
                }
            } catch (RuntimeException parseEx) {
                String error = "JSON parse failed: " + parseEx.getMessage();
                repairHistory.add("Attempt " + attempt + ": " + error);
                log.warn("Structured parse failed on attempt {}/{}: {}", attempt, MAX_REPAIR_RETRIES + 1, error);
                conversation.add(new UserMessage("Your previous output was invalid (" + error
                        + "). Return ONLY valid JSON matching the schema. Previous output:\n" + cleanedJson));
                continue;
            }

            Set<ConstraintViolation<OrderTriageOutput>> violations = validator.validate(parsed);
            if (violations.isEmpty()) {
                return new ValidatedTriageResult(parsed, attempt, false, List.copyOf(repairHistory));
            }

            String violationSummary = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage() + " (got: " + v.getInvalidValue() + ")")
                    .sorted()
                    .collect(Collectors.joining("; "));
            repairHistory.add("Attempt " + attempt + " validation errors: " + violationSummary);
            log.warn("Bean Validation failed on attempt {}/{}: {}", attempt, MAX_REPAIR_RETRIES + 1, violationSummary);

            conversation.add(new UserMessage(
                    "Your JSON violated these validation rules: " + violationSummary
                            + ". Fix ONLY those invalid fields and return the corrected JSON object.\n"
                            + "Previous JSON:\n" + cleanedJson
            ));
        }

        return deterministicFallback(fallbackOrderId, MAX_REPAIR_RETRIES + 1, repairHistory);
    }

    private ValidatedTriageResult deterministicFallback(String orderId, int attempts, List<String> history) {
        String safeOrderId = orderId != null && orderId.matches("^ORD-\\d{4}$") ? orderId : "ORD-0000";
        OrderTriageOutput fallback = new OrderTriageOutput(
                safeOrderId,
                TriageCategory.MANUAL_REVIEW,
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                true,
                "Automated structured triage unavailable or invalid; routed to manual review queue."
        );
        return new ValidatedTriageResult(fallback, attempts, true, List.copyOf(history));
    }
}
```

### 5.6 `BatchRiskExtractor.java` (`ParameterizedTypeReference`) & Controller

```java
package com.example.agentic.day04.service;

import com.example.agentic.day04.model.OrderRiskItem;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class BatchRiskExtractor {

    private final ChatClient chatClient;

    public BatchRiskExtractor(ChatClient.Builder builder) {
        this.chatClient = builder.build();
    }

    public List<OrderRiskItem> extractList(String multiOrderNotes) {
        return chatClient.prompt()
                .system("Extract every order issue as a JSON array of OrderRiskItem objects.")
                .user(multiOrderNotes)
                .call()
                .entity(new ParameterizedTypeReference<List<OrderRiskItem>>() {});
    }
}
```

```java
package com.example.agentic.day04.web;

import com.example.agentic.day04.model.OrderRiskItem;
import com.example.agentic.day04.model.ValidatedTriageResult;
import com.example.agentic.day04.service.BatchRiskExtractor;
import com.example.agentic.day04.service.StructuredRepairService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/day04")
public class StructuredOutputController {

    private final StructuredRepairService repairService;
    private final BatchRiskExtractor batchRiskExtractor;

    public StructuredOutputController(
            StructuredRepairService repairService,
            BatchRiskExtractor batchRiskExtractor
    ) {
        this.repairService = repairService;
        this.batchRiskExtractor = batchRiskExtractor;
    }

    @PostMapping("/triage")
    public ValidatedTriageResult triage(@RequestBody TriageRequest request) {
        return repairService.extractWithRepair(request.orderId(), request.customerText());
    }

    @PostMapping("/batch")
    public List<OrderRiskItem> batch(@RequestBody BatchRequest request) {
        return batchRiskExtractor.extractList(request.notes());
    }

    public record TriageRequest(String orderId, String customerText) {}
    public record BatchRequest(String notes) {}
}
```

### 5.7 Isolated LangChain4j Alternative (`day04-langchain4j-structured`)

```java
package com.example.agentic.day04.lc4j;

import dev.langchain4j.model.output.structured.Description;

import java.math.BigDecimal;

public record OrderTriageLc4jRecord(
        @Description("Exact order ID matching ORD-XXXX")
        String orderId,
        @Description("One of: DAMAGED_GOODS, LATE_DELIVERY, BILLING_DISPUTE, RETURN_REQUEST, MANUAL_REVIEW")
        String category,
        @Description("Claimed monetary amount with 2 decimals; 0.00 if unknown")
        BigDecimal claimedAmount,
        @Description("Confidence score between 0.00 and 1.00")
        BigDecimal confidence,
        @Description("True if manual human review is required")
        boolean manualReviewRequired,
        @Description("Concise factual summary, max 200 characters")
        String summary
) {}
```

```java
package com.example.agentic.day04.lc4j;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class LangChain4jStructuredService {

    private final ChatModel chatModel;
    private final ObjectMapper objectMapper;

    public LangChain4jStructuredService(ChatModel chatModel, ObjectMapper objectMapper) {
        this.chatModel = chatModel;
        this.objectMapper = objectMapper;
    }

    public OrderTriageLc4jRecord extractStrict(String orderId, String customerText) throws JsonProcessingException {
        JsonSchema jsonSchema = JsonSchema.builder()
                .name("OrderTriageLc4jRecord")
                .rootElement(JsonObjectSchema.builder()
                        .addStringProperty("orderId", "Exact order ID matching ORD-XXXX")
                        .addProperty("category", JsonEnumSchema.builder()
                                .enumValues(List.of(
                                        "DAMAGED_GOODS",
                                        "LATE_DELIVERY",
                                        "BILLING_DISPUTE",
                                        "RETURN_REQUEST",
                                        "MANUAL_REVIEW"
                                ))
                                .description("Triage category")
                                .build())
                        .addNumberProperty("claimedAmount", "Disputed amount with 2 decimals")
                        .addNumberProperty("confidence", "Score between 0.00 and 1.00")
                        .addBooleanProperty("manualReviewRequired", "True if human review required")
                        .addStringProperty("summary", "Concise summary max 200 chars")
                        .required("orderId", "category", "claimedAmount", "confidence", "manualReviewRequired", "summary")
                        .build())
                .build();

        ResponseFormat responseFormat = ResponseFormat.builder()
                .type(ResponseFormatType.JSON)
                .jsonSchema(jsonSchema)
                .build();

        ChatRequest request = ChatRequest.builder()
                .messages(List.of(
                        SystemMessage.from("Extract structured B2B order triage JSON."),
                        UserMessage.from("OrderId: " + orderId + "\nCustomer text: " + customerText)
                ))
                .responseFormat(responseFormat)
                .build();

        ChatResponse response = chatModel.chat(request);
        String json = response.aiMessage().text();
        return objectMapper.readValue(json, OrderTriageLc4jRecord.class);
    }
}
```

### 5.8 Complete Offline JUnit 5 Tests

```java
package com.example.agentic.day04;

import com.example.agentic.day04.service.ThinkTagSanitizer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ThinkTagSanitizerTest {

    private final ThinkTagSanitizer sanitizer = new ThinkTagSanitizer();

    @Test
    void stripsMultilineThinkBlockAndMarkdownFence() {
        String raw = """
                <think>
                Customer mentioned damaged box on ORD-1002.
                Checking category...
                </think>
                ```json
                {"orderId":"ORD-1002","category":"DAMAGED_GOODS"}
                ```
                """;

        assertThat(sanitizer.stripReasoningAndFences(raw))
                .isEqualTo("{\"orderId\":\"ORD-1002\",\"category\":\"DAMAGED_GOODS\"}");
    }

    @Test
    void stripsUnclosedThinkTagDefensively() {
        String raw = "{\"ok\":true}<think>truncated reasoning";
        assertThat(sanitizer.stripReasoningAndFences(raw)).isEqualTo("{\"ok\":true}");
    }
}
```

```java
package com.example.agentic.day04;

import com.example.agentic.day04.model.TriageCategory;
import com.example.agentic.day04.model.ValidatedTriageResult;
import com.example.agentic.day04.service.StructuredRepairService;
import com.example.agentic.day04.service.ThinkTagSanitizer;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StructuredRepairServiceTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final ThinkTagSanitizer sanitizer = new ThinkTagSanitizer();

    @Test
    void repairsInvalidConfidenceAndOrderIdOnSecondAttempt() {
        ChatModel chatModel = mock(ChatModel.class);
        String badJson = """
                <think>oops</think>
                {"orderId":"BAD","category":"DAMAGED_GOODS","claimedAmount":500.00,"confidence":1.75,"manualReviewRequired":false,"summary":"Crushed box."}
                """;
        String fixedJson = """
                {"orderId":"ORD-1002","category":"DAMAGED_GOODS","claimedAmount":500.00,"confidence":0.92,"manualReviewRequired":false,"summary":"Crushed box."}
                """;

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(chatResponse(badJson))
                .thenReturn(chatResponse(fixedJson));

        StructuredRepairService service = new StructuredRepairService(chatModel, validator, sanitizer);
        ValidatedTriageResult result = service.extractWithRepair("ORD-1002", "Box arrived crushed, claim 500.");

        assertThat(result.fallbackUsed()).isFalse();
        assertThat(result.attemptsUsed()).isEqualTo(2);
        assertThat(result.payload().orderId()).isEqualTo("ORD-1002");
        assertThat(result.payload().confidence()).isEqualByComparingTo("0.92");
        assertThat(result.repairHistory()).hasSize(1);
        assertThat(result.repairHistory().get(0)).contains("confidence").contains("orderId");
        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void returnsDeterministicFallbackAfterMaxRetriesExhausted() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("not json at all"));

        StructuredRepairService service = new StructuredRepairService(chatModel, validator, sanitizer);
        ValidatedTriageResult result = service.extractWithRepair("ORD-1004", "Help please");

        assertThat(result.fallbackUsed()).isTrue();
        assertThat(result.attemptsUsed()).isEqualTo(3); // 1 initial + 2 retries
        assertThat(result.payload().category()).isEqualTo(TriageCategory.MANUAL_REVIEW);
        assertThat(result.payload().manualReviewRequired()).isTrue();
        verify(chatModel, times(3)).call(any(Prompt.class));
    }

    @Test
    void failsFastToFallbackWhenOllamaIsUnreachable() {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("Connection refused"));

        StructuredRepairService service = new StructuredRepairService(chatModel, validator, sanitizer);
        ValidatedTriageResult result = service.extractWithRepair("ORD-1001", "Late shipment");

        assertThat(result.fallbackUsed()).isTrue();
        assertThat(result.attemptsUsed()).isEqualTo(1); // Does NOT waste retries on network outage!
        verify(chatModel, times(1)).call(any(Prompt.class));
    }

    private ChatResponse chatResponse(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
# 1. Offline tests (mocked ChatModel + real Jakarta Validator)
cd "e:\Agentic AI Learning with code\30-day-course\code\day04-structured-output"
mvn test

# 2. Run app (port 8085)
mvn spring-boot:run

# 3. Single structured triage call with validation & repair
curl.exe -s -X POST "http://localhost:8085/api/day04/triage" `
  -H "Content-Type: application/json" `
  -d "{\"orderId\":\"ORD-1002\",\"customerText\":\"Two pallets arrived water damaged, claiming 18750.50 INR.\"}"

# 4. Generic List<OrderRiskItem> extraction
curl.exe -s -X POST "http://localhost:8085/api/day04/batch" `
  -H "Content-Type: application/json" `
  -d "{\"notes\":\"ORD-1001 box crushed. ORD-1003 delivered 10 days late.\"}"
```

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `JsonParseException: Unexpected character '<'` | `qwen3:4b` emitted `<think>...</think>` | Run `ThinkTagSanitizer.stripReasoningAndFences(...)` before Jackson parsing |
| `BeanOutputConverter` misses `required` fields | Missing Jackson annotation | Add `@JsonProperty(required = true)` on mandatory record fields |
| `confidence: 1.5` passes JSON Schema | Schema checks JSON type `number`, not Jakarta `@DecimalMax` | Always execute `Validator.validate(parsed)` post-parse |
| 3 slow timeouts when Ollama is down | Retrying transport exceptions | Catch transport exceptions and fail fast on attempt 1 (as above) |

---

## 7. Interview Questions & Model Answers (10 Questions)

**Q1. What is the difference between soft JSON prompting and Ollama's `outputSchema` / `format`?**  
Soft prompting only asks nicely in text; small models still emit preamble prose or broken syntax. Passing a JSON Schema via `outputSchema` compiles into a **GBNF grammar** inside `llama.cpp`, masking invalid token logits to `-∞` at every decode step.

**Q2. If GBNF grammar enforces JSON Schema, why do you still need Jakarta Bean Validation?**  
GBNF enforces structural syntax (keys, types, enum values), not full Java domain semantics (`@Pattern` regex nuances, `@DecimalMax("1.00")`, `@Digits(fraction=2)`, cross-field invariants). Bean Validation protects your domain layer from syntactically valid nonsense.

**Q3. How do you parse generic collections like `List<OrderRiskItem>` in Spring AI?**  
Use `.entity(new ParameterizedTypeReference<List<OrderRiskItem>>() {})` (or `new BeanOutputConverter<>(new ParameterizedTypeReference<...>(){})`) to capture full generic type info despite Java type erasure.

**Q4. Why must a validation-and-repair loop be strictly bounded (e.g., max 2 retries)?**  
Unbounded retries spin endlessly on contradictory constraints or incapable small models, multiplying latency, CPU load, and token cost. Bounding retries + failing over to a deterministic `MANUAL_REVIEW` fallback caps blast radius.

**Q5. Why fail fast on connection errors instead of triggering repair retries?**  
Repair retries ask the LLM to fix its *output*. If Ollama is unreachable (`Connection refused`), retrying with a repair prompt cannot succeed and only triples user-facing latency.

**Q6. What happens if `qwen3:4b` truncates inside an unclosed `<think>` tag?**  
A regex matching only `<think>.*?</think>` leaves the dangling `<think>...` text intact and crashes Jackson. Adding a fallback pass stripping `(?is)<think>.*$` handles truncated outputs safely.

**Q7. Compare LangChain4j `ResponseFormat` + `JsonSchema` vs `@AiService` returning a Java `record`.**  
`@AiService` returning a record is concise for simple cases (`@Description` annotations guide the schema). Low-level `ChatRequest` with `ResponseFormat` + `JsonObjectSchema` gives explicit control over `required`, `JsonEnumSchema`, raw output inspection, and custom repair retry loops.

**Q8. Why should `BigDecimal` fields still be cross-checked against your database?**  
Even with `@Digits(integer=10, fraction=2)` and valid JSON, an LLM can misread or hallucinate a price digit (`18750.50` → `18570.50`). Always verify monetary values against authoritative server-side records.

**Q9. How do you capture `List<OrderRiskItem>` validation cleanly when using Jakarta `Validator`?**  
Wrap the list in a record containing `@NotEmpty List<@Valid OrderRiskItem> items` — Jakarta Validation cascades constraints down to every element inside the list automatically.

**Q10. When is deterministic `MANUAL_REVIEW` fallback better than returning HTTP `500`?**  
In ticket/claims intake workflows where dropping the customer's submission hurts the business. Returning a typed fallback (`fallbackUsed = true`) keeps upstream queues flowing while alerting humans to review.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Cascading Validation on `BatchRiskExtractor`
- **Task:** Wrap `List<OrderRiskItem>` inside `record BatchRiskResponse(@NotEmpty List<@Valid OrderRiskItem> items)` and validate every extracted item with Jakarta `Validator`.
- **Acceptance Criteria:** Unit test proves a list containing one invalid `orderId: "999"` fails validation cleanly.

### Assignment 2 — Core *(45 min)*: Add Cross-Field Invariant Check
- **Task:** Add a deterministic check: if `category == DAMAGED_GOODS` and `claimedAmount > 5000.00` (using `compareTo()`!), automatically force `manualReviewRequired = true` even if the LLM emitted `false` (and log a warning).
- **Acceptance Criteria:** JUnit test verifies a high-value claim can never bypass `manualReviewRequired`.

### Assignment 3 — Architect Stretch *(60 min)*: LangChain4j Repair Port
- **Task:** Implement the exact same bounded 2-retry Jakarta Bean Validation repair loop inside `LangChain4jStructuredService`, reusing `ThinkTagSanitizer` and failing fast on network errors.
- **Acceptance Criteria:** Offline mocked `ChatModel` tests prove identical retry/fallback contracts across both Spring AI and LangChain4j.

### Self-Check Rubric
- [ ] `OrderTriageOutput` uses `BigDecimal` (never `double`) + Jakarta annotations.
- [ ] `ThinkTagSanitizer` handles closed, unclosed, multiline `<think>` blocks and markdown fences.
- [ ] All offline tests pass via `mvn test`.

---

## 9. Day 4 Cheat Sheet & What's Next

```text
Spring AI 1.1:   BeanOutputConverter + OllamaChatOptions.outputSchema(schema) + ParameterizedTypeReference
LangChain4j:     ResponseFormat(JSON) + JsonSchema + JsonObjectSchema + @Description
Defense Layers:  GBNF Schema -> ThinkTagSanitizer -> Jackson -> Jakarta Validator -> Max 2 Repairs -> Fallback
Golden Rule:     Fail fast on transport errors; NEVER trust LLM BigDecimal values without DB check.
```

**Coming up on Day 5:** *Streaming Responses — Ollama NDJSON, TTFT vs Total Latency, Spring AI `Flux<String>` & `StreamAdvisor`, LangChain4j `StreamingChatModel` / `TokenStream`, Client Disconnect Cancellation, Backpressure, and Structured-JSON Streaming Safety.*
