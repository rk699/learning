# Day 11 — Structured Output

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 11 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Jackson + Jakarta Validation \| Ollama (qwen3:4b)` |
| **Deliverable** | `POST /api/extract/product` extracting untrusted free text into a strictly validated Java record `ProductExtraction` |
| **Navigation** | [← Day 10: Conversation API and History](./day-10-conversation-api-and-history.md) · [Course Index](../README.md) · [Day 12: Streaming →](./day-12-streaming.md) |

---

## 1. Concept (Simple English + Hinglish)

Free-form English prose is great for humans, terrible for Java code. Your backend cannot pass `"Sure! The product is probably Basmati Rice and costs around 1850 rupees for 10 bags"` into an ERP order table or a Kafka event!

**Structured output** asks the LLM to return strict JSON matching a schema — and then **your Java backend treats that JSON as untrusted input**:
1. Strip reasoning blocks (`<think>...</think>` if a reasoning model emits them) and markdown code fences (```` ```json ... ``` ````).
2. Parse strictly with Jackson `ObjectMapper` (`FAIL_ON_UNKNOWN_PROPERTIES` enabled).
3. Validate every constraint with **Jakarta Bean Validation** (`Validator`).
4. Reject anything malformed with HTTP `422 Unprocessable Entity` — **never silently guess or fabricate missing fields!**

**Hinglish mein samjho:**
LLM ne agar prompt mein likhne ke bawajood markdown fence ```` ```json ```` laga diya, ya `"price": "free"` bhej diya, ya negative quantity bhej di — toh raw `objectMapper.readValue(...)` seedha crash hoga ya galat data DB mein chala jayega! **Rule simple hai:** raw LLM JSON par kabhi bharosa mat karo. Hamesha sanitize karo, strictly parse karo, aur Bean Validation se check karo.

### When to use Structured Output
- Extracting fields from WhatsApp messages, emails, invoices, or support tickets (`ProductExtraction`).
- Classification / routing enums (`BILLING`, `INVENTORY`, `SHIPPING`).
- Producing arguments before calling backend tools (Day 14).

### When NOT to trust Structured Output blindly
- **Valid JSON does NOT mean factually correct data!** The model can output `{"name":"Rice","price":10,"quantity":5}` in perfect JSON even when the source text said `price: 100`.
- Never skip business-rule checks (e.g., matching SKU against DB, checking currency/tax formulas in Java).

---

## 2. Internals (Under the Hood)

### Exact Target Record & Hidden Validation Trap!

```java
public record ProductExtraction(
        @NotBlank(message = "name must not be blank") String name,
        @NotNull(message = "price must not be null") @PositiveOrZero(message = "price must be >= 0") BigDecimal price,
        @PositiveOrZero(message = "quantity must be >= 0") int quantity
) {
}
```

> [!WARNING]
> **Subtle Jakarta Validation bug prevented:** `@PositiveOrZero` considers `null` **valid** by specification! Without `@NotNull` on `BigDecimal price`, a model returning `{"name": "Sugar", "quantity": 5}` (omitting `price`) would silently pass `@PositiveOrZero` with `price == null`. Always pair `@NotNull` with `@PositiveOrZero` on wrapper/reference numeric fields!

### Why Models Still Wrap JSON in Fences or `<think>` Tags
Even when your prompt says *"Return ONLY valid JSON"*, small quantized models like `qwen3:4b`:
1. Frequently wrap JSON in ```` ```json\n{...}\n``` ```` because code blocks dominate their training data.
2. May prepend `<think>...</think>` reasoning text (remember `qwen3:4b` is a thinking-capable model!).
3. Occasionally add a polite sentence before or after the JSON object.

Our `JsonFenceSanitizer` handles these safely **without** hiding truly broken output:
- Remove closed `<think>...</think>` blocks. (Wait: if an unclosed `<think>` exists, fail explicitly — truncated output!)
- Unwrap a surrounding ```` ```json ```` / ```` ``` ```` fence.
- If non-JSON prose surrounds a JSON object, reject unless the trimmed payload cleanly begins with `{` and ends with `}` (fail fast on ambiguous multi-object output!).

### Defense-in-Depth Note: Ollama `format` & `think`
In real Ollama calls, you can optionally send `"format": "json"` (or a full JSON Schema object) and `"think": false` to `/api/generate` to constrain token sampling at the engine level. Even when Ollama enforces JSON grammar, **still run `StructuredOutputParser` + Jakarta `Validator`** because grammar guarantees syntax, not business constraints (`@NotBlank`, `@PositiveOrZero`) or provider portability!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client"] -->|"POST /api/extract/product"| Controller["ExtractionController"]
    Controller -->|"extract(text)"| Service["ProductExtractionService"]
    Service -->|"strict JSON prompt"| LlmClient["LlmClient"]
    LlmClient -->|"raw model text"| Parser["StructuredOutputParser"]
    Parser -->|"strip think + fences"| Sanitizer["JsonFenceSanitizer"]
    Sanitizer -->|"clean JSON string"| Jackson["Jackson ObjectMapper (strict copy)"]
    Jackson -->|"ProductExtraction"| Validator["Jakarta Validator"]
    Validator -->|"valid record"| Controller
    Parser -.->|"malformed / violation"| Advice["GlobalExceptionHandler (422)"]
```

### Cumulative Package Tree Diff (from Day 10)

```text
com.example.agentic
├── api/
│   ├── ExtractionController.java                   [NEW]
│   ├── GlobalExceptionHandler.java                 [UPDATED: 422 handler]
│   └── dto/
│       └── ExtractionRequest.java                  [NEW]
├── application/
│   ├── JsonFenceSanitizer.java                     [NEW]
│   ├── ProductExtractionService.java               [NEW]
│   ├── StructuredOutputException.java              [NEW]
│   └── StructuredOutputParser.java                 [NEW]
└── domain/
    └── ProductExtraction.java                      [NEW]
```

---

## 4. Dependencies & Configuration

### `pom.xml`
No new dependencies required! `spring-boot-starter-web` includes Jackson, and `spring-boot-starter-validation` includes Hibernate Validator (Jakarta Bean Validation 3.x).

### `src/main/resources/application.yml`
No configuration changes required from Day 10. All existing `ai.ollama`, `ai.provider`, and `ai.conversation` settings remain unchanged.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 1. `src/main/java/com/example/agentic/domain/ProductExtraction.java`

```java
package com.example.agentic.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;

public record ProductExtraction(
        @NotBlank(message = "name must not be blank")
        String name,
        @NotNull(message = "price must not be null")
        @PositiveOrZero(message = "price must be greater than or equal to zero")
        BigDecimal price,
        @PositiveOrZero(message = "quantity must be greater than or equal to zero")
        int quantity
) {
}
```

### 2. `src/main/java/com/example/agentic/application/StructuredOutputException.java`

```java
package com.example.agentic.application;

public class StructuredOutputException extends RuntimeException {

    public StructuredOutputException(String message) {
        super(message);
    }

    public StructuredOutputException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

### 3. `src/main/java/com/example/agentic/application/JsonFenceSanitizer.java`

```java
package com.example.agentic.application;

import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class JsonFenceSanitizer {

    private static final Pattern THINK_BLOCK_PATTERN =
            Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern FENCE_PATTERN =
            Pattern.compile("(?s)^```(?:json|JSON)?\\s*(.*?)\\s*```$");

    public String sanitize(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            throw new StructuredOutputException("Model returned empty output when JSON was expected");
        }

        String cleaned = THINK_BLOCK_PATTERN.matcher(rawResponse).replaceAll("").trim();
        if (cleaned.contains("<think>")) {
            throw new StructuredOutputException("Model output was truncated inside a <think> block");
        }

        Matcher fenceMatcher = FENCE_PATTERN.matcher(cleaned);
        if (fenceMatcher.matches()) {
            cleaned = fenceMatcher.group(1).trim();
        }

        if (!cleaned.startsWith("{") || !cleaned.endsWith("}")) {
            throw new StructuredOutputException("Model output is not a standalone JSON object");
        }

        return cleaned;
    }
}
```

### 4. `src/main/java/com/example/agentic/application/StructuredOutputParser.java`

```java
package com.example.agentic.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

@Component
public class StructuredOutputParser {

    private final JsonFenceSanitizer sanitizer;
    private final ObjectMapper strictObjectMapper;
    private final Validator validator;

    public StructuredOutputParser(
            JsonFenceSanitizer sanitizer,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this.sanitizer = sanitizer;
        // Copy so we do not mutate Spring Boot's shared ObjectMapper bean
        this.strictObjectMapper = objectMapper.copy()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        this.validator = validator;
    }

    public <T> T parseAndValidate(String rawResponse, Class<T> targetType) {
        String json = sanitizer.sanitize(rawResponse);

        T parsed;
        try {
            parsed = strictObjectMapper.readValue(json, targetType);
        } catch (JsonProcessingException ex) {
            throw new StructuredOutputException("Model JSON could not be deserialized into " + targetType.getSimpleName(), ex);
        }

        if (parsed == null) {
            throw new StructuredOutputException("Model JSON deserialized to null");
        }

        Set<ConstraintViolation<T>> violations = validator.validate(parsed);
        if (!violations.isEmpty()) {
            String details = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new StructuredOutputException("Model output failed schema validation: " + details);
        }

        return parsed;
    }
}
```

### 5. `src/main/java/com/example/agentic/application/ProductExtractionService.java`

```java
package com.example.agentic.application;

import com.example.agentic.application.port.LlmClient;
import com.example.agentic.domain.ProductExtraction;
import org.springframework.stereotype.Service;

@Service
public class ProductExtractionService {

    private static final String EXTRACTION_PROMPT_TEMPLATE = """
            You are a strict JSON data extractor for a wholesale catalog backend.
            Extract product information from the input text and return ONLY a single JSON object.
            Do NOT include markdown fences, explanations, or extra fields.

            Required JSON schema:
            {
              "name": "string (non-empty product name)",
              "price": number (unit price >= 0, no currency symbol),
              "quantity": integer (quantity >= 0)
            }

            Example input: "Add 20 tins of Sunflower Oil 15L at 1650.50 each"
            Example output: {"name":"Sunflower Oil 15L","price":1650.50,"quantity":20}

            Input text:
            %s
            """;

    private final LlmClient llmClient;
    private final StructuredOutputParser parser;

    public ProductExtractionService(LlmClient llmClient, StructuredOutputParser parser) {
        this.llmClient = llmClient;
        this.parser = parser;
    }

    public ProductExtraction extract(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Input text must not be blank");
        }
        String prompt = EXTRACTION_PROMPT_TEMPLATE.formatted(text.trim());
        String rawResponse = llmClient.generate(prompt);
        return parser.parseAndValidate(rawResponse, ProductExtraction.class);
    }
}
```

### 6. `src/main/java/com/example/agentic/api/dto/ExtractionRequest.java`

```java
package com.example.agentic.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ExtractionRequest(
        @NotBlank(message = "text must not be blank")
        @Size(max = 2000, message = "text must not exceed 2000 characters")
        String text
) {
}
```

### 7. `src/main/java/com/example/agentic/api/ExtractionController.java`

```java
package com.example.agentic.api;

import com.example.agentic.api.dto.ExtractionRequest;
import com.example.agentic.application.ProductExtractionService;
import com.example.agentic.domain.ProductExtraction;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/extract")
public class ExtractionController {

    private final ProductExtractionService extractionService;

    public ExtractionController(ProductExtractionService extractionService) {
        this.extractionService = extractionService;
    }

    @PostMapping("/product")
    public ProductExtraction extractProduct(@Valid @RequestBody ExtractionRequest request) {
        return extractionService.extract(request.text());
    }
}
```

### 8. Add `422` Handler to `GlobalExceptionHandler.java`

Add this method inside `GlobalExceptionHandler`:

```java
    @ExceptionHandler(com.example.agentic.application.StructuredOutputException.class)
    public ProblemDetail handleStructuredOutput(
            com.example.agentic.application.StructuredOutputException ex
    ) {
        log.warn("Structured output rejected: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_ENTITY,
                ex.getMessage()
        );
        problem.setTitle("Invalid Structured Output");
        return problem;
    }
```

---

## 6. Windows Commands

```powershell
mvn test
mvn spring-boot:run
```

**PowerShell:**
```powershell
curl.exe -s -X POST http://localhost:8080/api/extract/product `
  -H "Content-Type: application/json" `
  -d "{\"text\": \"Need 15 bags of Basmati Rice 25kg priced at 2150.75 per bag\"}"
```

**Command Prompt (`cmd.exe`):**
```bat
curl.exe -s -X POST http://localhost:8080/api/extract/product -H "Content-Type: application/json" -d "{\"text\": \"Need 15 bags of Basmati Rice 25kg priced at 2150.75 per bag\"}"
```

**Test Offline Stub Profile (notice it safely returns `422`, NOT corrupted data!):**
```bat
mvn spring-boot:run -Dspring-boot.run.profiles=stub
curl.exe -i -X POST http://localhost:8080/api/extract/product -H "Content-Type: application/json" -d "{\"text\": \"5 bags sugar at 1900\"}"
```

---

## 7. Expected Output

### Success (`200 OK` with Ollama running)
```json
{
  "name": "Basmati Rice 25kg",
  "price": 2150.75,
  "quantity": 15
}
```

### Malformed Output / Stub Profile (`422 Unprocessable Entity`)
```json
{
  "type": "about:blank",
  "title": "Invalid Structured Output",
  "status": 422,
  "detail": "Model output is not a standalone JSON object",
  "instance": "/api/extract/product"
}
```

### Schema Validation Failure (`422 Unprocessable Entity`)
```json
{
  "type": "about:blank",
  "title": "Invalid Structured Output",
  "status": 422,
  "detail": "Model output failed schema validation: price must be greater than or equal to zero",
  "instance": "/api/extract/product"
}
```

---

## 8. Tests

### 1. `src/test/java/com/example/agentic/application/StructuredOutputParserTest.java`

```java
package com.example.agentic.application;

import com.example.agentic.domain.ProductExtraction;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructuredOutputParserTest {

    private ValidatorFactory validatorFactory;
    private StructuredOutputParser parser;

    @BeforeEach
    void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        Validator validator = validatorFactory.getValidator();
        parser = new StructuredOutputParser(new JsonFenceSanitizer(), new ObjectMapper(), validator);
    }

    @AfterEach
    void tearDown() {
        validatorFactory.close();
    }

    @Test
    void parsesCleanJsonIntoValidatedRecord() {
        String raw = """
                {"name":"Basmati Rice 25kg","price":2150.75,"quantity":15}
                """;

        ProductExtraction result = parser.parseAndValidate(raw, ProductExtraction.class);

        assertThat(result.name()).isEqualTo("Basmati Rice 25kg");
        assertThat(result.price()).isEqualByComparingTo(new BigDecimal("2150.75"));
        assertThat(result.quantity()).isEqualTo(15);
    }

    @Test
    void stripsMarkdownCodeFenceAndThinkBlock() {
        String raw = """
                <think>Extracting fields from order text.</think>
                ```json
                {"name":"Toor Dal 30kg","price":3400,"quantity":4}
                ```
                """;

        ProductExtraction result = parser.parseAndValidate(raw, ProductExtraction.class);

        assertThat(result.name()).isEqualTo("Toor Dal 30kg");
        assertThat(result.price()).isEqualByComparingTo("3400");
        assertThat(result.quantity()).isEqualTo(4);
    }

    @Test
    void rejectsUnknownFields() {
        String raw = """
                {"name":"Sugar","price":1800,"quantity":2,"discount":50}
                """;

        assertThatThrownBy(() -> parser.parseAndValidate(raw, ProductExtraction.class))
                .isInstanceOf(StructuredOutputException.class)
                .hasMessageContaining("could not be deserialized");
    }

    @Test
    void rejectsNullPriceBecauseOfNotNullConstraint() {
        String raw = """
                {"name":"Sugar","quantity":2}
                """;

        assertThatThrownBy(() -> parser.parseAndValidate(raw, ProductExtraction.class))
                .isInstanceOf(StructuredOutputException.class)
                .hasMessageContaining("price must not be null");
    }

    @Test
    void rejectsMissingPrimitiveQuantity() {
        String raw = """
                {"name":"Sugar","price":1800}
                """;

        assertThatThrownBy(() -> parser.parseAndValidate(raw, ProductExtraction.class))
                .isInstanceOf(StructuredOutputException.class)
                .hasMessageContaining("could not be deserialized");
    }

    @Test
    void rejectsNegativePriceAndBlankName() {
        String raw = """
                {"name":"  ","price":-10,"quantity":-1}
                """;

        assertThatThrownBy(() -> parser.parseAndValidate(raw, ProductExtraction.class))
                .isInstanceOf(StructuredOutputException.class)
                .hasMessageContaining("name must not be blank")
                .hasMessageContaining("price must be greater than or equal to zero")
                .hasMessageContaining("quantity must be greater than or equal to zero");
    }

    @Test
    void rejectsProseInsteadOfJson() {
        String raw = "Sure! Here is your product: Basmati Rice costs 2150 rupees.";

        assertThatThrownBy(() -> parser.parseAndValidate(raw, ProductExtraction.class))
                .isInstanceOf(StructuredOutputException.class)
                .hasMessage("Model output is not a standalone JSON object");
    }
}
```

### 2. `src/test/java/com/example/agentic/api/ExtractionControllerTest.java`

```java
package com.example.agentic.api;

import com.example.agentic.application.ProductExtractionService;
import com.example.agentic.application.StructuredOutputException;
import com.example.agentic.domain.ProductExtraction;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ExtractionController.class)
class ExtractionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ProductExtractionService extractionService;

    @Test
    void extractProductReturnsValidatedJson() throws Exception {
        when(extractionService.extract("10 bags Sugar at 1850"))
                .thenReturn(new ProductExtraction("Sugar", new BigDecimal("1850"), 10));

        mockMvc.perform(post("/api/extract/product")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"text": "10 bags Sugar at 1850"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Sugar"))
                .andExpect(jsonPath("$.price").value(1850))
                .andExpect(jsonPath("$.quantity").value(10));
    }

    @Test
    void extractProductReturns422WhenModelOutputInvalid() throws Exception {
        when(extractionService.extract("broken"))
                .thenThrow(new StructuredOutputException("Model output is not a standalone JSON object"));

        mockMvc.perform(post("/api/extract/product")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"text": "broken"}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Invalid Structured Output"));
    }

    @Test
    void extractProductReturns400WhenTextIsBlank() throws Exception {
        mockMvc.perform(post("/api/extract/product")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"text": "   "}
                                """))
                .andExpect(status().isBadRequest());
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| `Model output is not a standalone JSON object` | Model added `"Here is the JSON:"` before the braces or returned raw prose. | Tighten prompt with a concrete few-shot example; optionally enable Ollama `"format": "json"`. |
| `price` passes validation as `null` | Forgot `@NotNull` alongside `@PositiveOrZero` on `BigDecimal price`. | Keep both `@NotNull` and `@PositiveOrZero`. |
| `quantity` silently becomes `0` when omitted by LLM | Jackson defaults missing primitive `int` fields to `0`! | Enable `DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES` (and consider `Integer` + `@NotNull` for strict required fields). |
| Truncated `<think>` tag error with `qwen3:4b` | Model spent too many tokens thinking and hit timeout/length cap. | Raise `read-timeout` or add optional `"think": false` in Ollama request for deterministic extraction calls. |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **Retry-with-Feedback** | Fails directly with `422` | Optional single bounded repair prompt (e.g., send validation error back once, max 1 retry — Rule 6) |
| **Financial Accuracy** | `BigDecimal` extracted from text | Cross-check extracted price/name against master catalog DB; never post directly to ledger (Rule 1) |
| **Prompt Injection** | Raw user text formatted into prompt | Delimit untrusted input clearly (`<user_input>...</user_input>`) and enforce zero privileged actions (Rule 7) |
| **ObjectMapper Mutation** | Uses `objectMapper.copy()` | Never mutate Spring Boot's global shared `ObjectMapper` bean |
| **Audit / Eval** | Unit tests on parser | Versioned golden dataset of 50+ messy real inputs tracking exact-match accuracy (Rule 10) |

### Engineering Rules Applied Today
- **Rule 1 (LLM is not source of truth):** Extracted `price` is a draft suggestion until confirmed against catalog/invoice DB.
- **Rule 2 (Validate every model output):** Sanitizer + strict Jackson copy + Jakarta `Validator`.
- **Rule 7 (Treat external/model text as untrusted):** Even formatted JSON can carry unexpected fields or negative values.
- **Rule 10 (Evaluate with datasets):** Track extraction accuracy across real noisy inputs, not one happy-path curl test.

---

## 11. Real-World Example: WhatsApp Order Draft Intake

Retailers send free-form messages to a wholesale store's WhatsApp desk:
*"bhaiya 12 tin fortune sunflower 15L bhej do, rate 1720 bola tha"*
1. `POST /api/extract/product` parses a **draft** `ProductExtraction` (`name`, `price`, `quantity`).
2. The backend matches `name` against the SKU catalog, replaces `price` with the **authoritative DB contract price**, checks warehouse stock, and asks the sales clerk to click **Confirm Order** (Rule 1 + Rule 5).

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Understand why raw LLM JSON is untrusted input and why `@PositiveOrZero` misses `null`.
2. **10 min:** Walk through the 3-stage pipeline: sanitize → strict Jackson parse → Jakarta `Validator`.
3. **40 min:** Implement `ProductExtraction`, `JsonFenceSanitizer`, `StructuredOutputParser`, `ProductExtractionService`, and `ExtractionController`.
4. **20 min:** Run all 7 parser unit tests + 3 controller slice tests (`mvn test`).
5. **5–10 min:** Hit `POST /api/extract/product` with messy text using live Ollama and record failure cases you observe.

### Hands-on Assignment
Extend `ProductExtractionService` to support a second endpoint `POST /api/extract/products` returning a validated `List<ProductExtraction>` (capped at `@Size(max = 20)` items via a wrapper record `ProductExtractionList`).

### Definition of Done
- [ ] `ProductExtraction` record includes `@NotBlank name`, `@NotNull @PositiveOrZero price`, and `@PositiveOrZero quantity`.
- [ ] `StructuredOutputParser` copies `ObjectMapper` instead of mutating the global bean.
- [ ] Markdown code fences and `<think>` blocks are stripped safely.
- [ ] `StructuredOutputParserTest` passes all success and failure cases without Ollama.
- [ ] `POST /api/extract/product` returns `200` on valid extraction and `422` on malformed output.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why isn't `@PositiveOrZero BigDecimal price` enough in Jakarta Bean Validation?**
   **A:** Because Jakarta's `@PositiveOrZero` treats `null` as valid. Adding `@NotNull` ensures omitted JSON price fields fail validation instead of slipping through as `null`.

2. **Q: Why did we use `objectMapper.copy()` instead of calling `.enable(...)` on the injected `ObjectMapper`?**
   **A:** Spring Boot's `ObjectMapper` is a singleton shared across all controllers and services. Mutating it in one component can break unrelated endpoints that legitimately ignore unknown JSON fields.

3. **Q: What happens with a missing primitive `int quantity` field in Jackson?**
   **A:** By default, Jackson leaves it as `0` without throwing an exception! Enabling `FAIL_ON_NULL_FOR_PRIMITIVES` catches explicit nulls, and using `Integer` with `@NotNull` (or `@JsonProperty(required = true)`) catches omitted keys even more strictly.

4. **Q: Should malformed LLM JSON return HTTP `400` or `422` (or `502`)?**
   **A:** `400` implies the *client's* request was invalid. When the client sent valid text but the model output failed schema extraction, `422 Unprocessable Entity` (or `502 Bad Gateway` if treating the LLM strictly as a broken upstream) clearly separates client input errors from model output errors.

5. **Q: If Ollama enforces `"format": "json"`, can you delete Jakarta Bean Validation?**
   **A:** No. Grammar constraints enforce valid JSON syntax, not semantic/domain constraints (`price >= 0`, non-blank strings), nor do they protect you if you swap to another provider behind `LlmClient`.
