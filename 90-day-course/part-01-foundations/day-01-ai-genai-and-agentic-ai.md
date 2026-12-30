# Day 1 — AI, Generative AI, and Agentic AI

| Field | Details |
| :--- | :--- |
| **Part** | Part I — Foundations (Days 1–7) |
| **Day** | Day 1 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | Verified Windows environment + starter Spring Boot app with `GET /api/health`, `AiAssistantService`, `DemoAiAssistantService`, and JUnit 5 / `@WebMvcTest` tests |
| **Navigation** | Previous: None — [Course Index](../README.md) · Next: [Day 2 — LLM Internals: Tokens and Context](./day-02-llm-internals-tokens-and-context.md) |

---

## 1. Concept (Simple English + Hinglish)

Enterprise engineers often hear four buzzwords used interchangeably: **AI**, **Machine Learning (ML)**, **Deep Learning (DL)**, and **Generative AI (GenAI)** — and now **Agentic AI**. They are actually nested layers, like Russian dolls:

1. **Artificial Intelligence (AI):** Any software technique that performs tasks normally requiring human-like judgment (even rule-based `if/else` decision trees or A* search).
2. **Machine Learning (ML):** A subset of AI where the system learns patterns from historical data instead of hard-coded rules (e.g., predicting whether a wholesale buyer will pay late).
3. **Deep Learning (DL):** A subset of ML using multi-layer neural networks to learn complex patterns from text, images, or audio.
4. **Generative AI (GenAI):** A subset of Deep Learning that **generates new content** (text, code, summaries, SQL drafts) rather than just predicting a label or number.
5. **Agentic AI:** Software that wraps a GenAI model (usually an **LLM**) inside a **bounded control loop** with **tools**, **state**, **validation**, and **human approval** so it can plan and execute multi-step workflows against real backend systems.

*Hinglish mein seedha samjho:*  
AI sabse bada umbrella hai. ML data se seekhta hai, Deep Learning neural networks use karta hai, aur GenAI naya text ya code generate karta hai. **Agentic AI** sirf jawab dene wala chatbot nahi hai — ye ek controlled backend worker hai jo step-by-step decide karta hai kaunsa API/tool call karna hai, result check karta hai, aur risky action se pehle insaan (manager) se approval mangta hai.

### LLM vs Chatbot vs Workflow vs Agent

| Type | What It Does | Who Controls the Next Step? | Example in a Wholesale Store |
| :--- | :--- | :--- | :--- |
| **LLM** | Stateless function: `text in -> text out` | Caller code | Summarizing a supplier email |
| **Chatbot** | LLM + conversation history UI | User turns drive the chat | Answering *"What are your store timings?"* |
| **Workflow** | Fixed, deterministic sequence (`A -> B -> C`) with optional LLM step | Developer-written code | Parse order PDF → save draft → send email |
| **Agent** | LLM chooses which approved tool to call next inside a bounded loop | LLM proposes, **Java backend enforces & executes** | Check SKU stock → verify buyer credit limit → draft invoice → pause for manager approval |

### Autonomy and Limits

An agent is **not** "autonomous forever." In enterprise Java systems, you always control its **autonomy boundary**:
- **Read-only actions** (checking inventory, reading FAQ policy) can be automatic.
- **Drafting actions** (creating an unposted invoice draft) can be automatic if idempotent and reversible.
- **High-impact / irreversible actions** (finalizing payment, waiving late fees, emailing external customers, deleting records) require **human approval**.

### When to Use Each (and When NOT to)

- **Use plain deterministic Java** when rules are exact: GST calculation, invoice totals, stock deduction, RBAC permissions, payment status.
- **Use a Workflow** when the steps are known and fixed (e.g., nightly invoice summary).
- **Use a Chatbot / RAG** when users need natural-language answers from documents.
- **Use an Agent** only when the task genuinely requires dynamic multi-step tool selection based on intermediate results.
- **Do NOT use an LLM or Agent** for arithmetic, ACID transactions, security checks, or anything where a 1% hallucination causes financial or legal damage.

---

## 2. Internals (Under the Hood)

Even though we are **not** calling Ollama yet on Day 1, it is vital to see how our Spring Boot architecture treats AI as just another replaceable backend dependency:

1. **Interface-First Seam (`AiAssistantService`):** The REST controller never talks directly to Ollama, OpenAI, or a demo string builder. It depends on a Java interface (`AiAssistantService`). On Day 1 the implementation is `DemoAiAssistantService`. In Part II (Day 8–9), we plug in an Ollama HTTP adapter without rewriting controllers.
2. **Spring IoC Container:** At startup, Spring Boot scans `com.example.agentic`, detects `@Service` on `DemoAiAssistantService`, and constructor-injects it into `HealthController` / `AssistantController`.
3. **Actuator Health vs Custom Health Endpoint:** `spring-boot-starter-actuator` gives `/actuator/health` for infrastructure probes (Kubernetes liveness/readiness), while our custom `GET /api/health` gives a simple, predictable API contract for learners and upstream UI checks.
4. **Local Ollama Readiness:** When you run `ollama pull qwen3:4b`, Ollama downloads quantized model weights (a ~2.5 GB file that fits comfortably inside a 16 GB RAM CPU laptop) and starts a local HTTP daemon on `http://localhost:11434`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client (curl.exe or Browser)"] --> Health["HealthController (GET /api/health)"]
    Health --> Service["AiAssistantService (interface)"]
    Service -.-> Demo["DemoAiAssistantService (Day 1 Stub)"]
    Client --> Actuator["Spring Actuator (GET /actuator/health)"]
    Ollama["Local Ollama Server (localhost:11434)"]
```

> Notice Ollama is verified at the OS level today, **not** wired into Spring Boot yet. Wiring happens in Part II (Day 8).

### Initial Project Structure (Day 1)

On Day 1 we intentionally start with a flat, minimal package under `com.example.agentic`. On **Day 6**, we will refactor cleanly into `api`, `application`, `domain`, `infrastructure`, and `config` packages.

```text
agentic-ai-course/
├── pom.xml
└── src/
    ├── main/
    │   ├── java/com/example/agentic/
    │   │   ├── AgenticApplication.java
    │   │   ├── AiAssistantService.java
    │   │   ├── DemoAiAssistantService.java
    │   │   └── HealthController.java
    │   └── resources/
    │       └── application.yml
    └── test/
        └── java/com/example/agentic/
            ├── DemoAiAssistantServiceTest.java
            └── HealthControllerTest.java
```

---

## 4. Dependencies & Configuration

### Complete `pom.xml`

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

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/AgenticApplication.java`

```java
package com.example.agentic;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AgenticApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgenticApplication.class, args);
    }
}
```

### `src/main/java/com/example/agentic/AiAssistantService.java`

```java
package com.example.agentic;

public interface AiAssistantService {

    String answer(String question);
}
```

### `src/main/java/com/example/agentic/DemoAiAssistantService.java`

```java
package com.example.agentic;

import org.springframework.stereotype.Service;

@Service
public class DemoAiAssistantService implements AiAssistantService {

    @Override
    public String answer(String question) {
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException("Question must not be blank");
        }
        return "Demo answer for: " + question;
    }
}
```

### `src/main/java/com/example/agentic/HealthController.java`

```java
package com.example.agentic;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HealthController {

    private final AiAssistantService aiAssistantService;

    public HealthController(AiAssistantService aiAssistantService) {
        this.aiAssistantService = aiAssistantService;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of(
                "status", "UP",
                "service", "agentic-ai-course",
                "assistant", aiAssistantService.getClass().getSimpleName()
        );
    }
}
```

---

## 6. Windows Commands

### A. Verify Environment (Command Prompt)

```bat
java -version
mvn -version
ollama --version
ollama list
ollama pull qwen3:4b
curl http://localhost:11434/api/tags
```

### B. Verify Environment (PowerShell)

```powershell
java -version
mvn -version
ollama --version
ollama list
ollama pull qwen3:4b
curl.exe http://localhost:11434/api/tags
```

> In Windows PowerShell 5.1, `curl` is an alias for `Invoke-WebRequest`. Always use `curl.exe` when copying standard curl flags.

### C. Build, Test, and Run Spring Boot App (Command Prompt or PowerShell)

```bat
mvn clean test
mvn spring-boot:run
```

In a **second terminal**, probe the running endpoints:

**Command Prompt:**
```bat
curl -i http://localhost:8080/api/health
curl -i http://localhost:8080/actuator/health
```

**PowerShell:**
```powershell
curl.exe -i http://localhost:8080/api/health
curl.exe -i http://localhost:8080/actuator/health
```

---

## 7. Expected Output

### Environment Verification

- `java -version` prints Java 17 (for example, `openjdk version "17.0.x"`).
- `mvn -version` prints Apache Maven 3.9.x using Java 17.
- `ollama list` shows `qwen3:4b` after pulling.
- `curl.exe http://localhost:11434/api/tags` returns JSON listing installed models including `"name":"qwen3:4b"`:

```json
{
  "models": [
    {
      "name": "qwen3:4b",
      "model": "qwen3:4b"
    }
  ]
}
```

*(Exact digest, size, and `modified_at` fields will match your downloaded build.)*

### `GET http://localhost:8080/api/health`

```json
{
  "status": "UP",
  "service": "agentic-ai-course",
  "assistant": "DemoAiAssistantService"
}
```

*(JSON key order may vary because `Map.of(...)` does not guarantee iteration order.)*

### `GET http://localhost:8080/actuator/health`

```json
{
  "status": "UP"
}
```

### `mvn clean test`

Ends with `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0` and `BUILD SUCCESS`.

---

## 8. Tests

### `src/test/java/com/example/agentic/DemoAiAssistantServiceTest.java`

```java
package com.example.agentic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DemoAiAssistantServiceTest {

    private final DemoAiAssistantService service = new DemoAiAssistantService();

    @Test
    void returnsDemoAnswerForValidQuestion() {
        String result = service.answer("What is the return policy?");

        assertThat(result).isEqualTo("Demo answer for: What is the return policy?");
    }

    @Test
    void rejectsBlankQuestion() {
        assertThatThrownBy(() -> service.answer("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Question must not be blank");
    }
}
```

### `src/test/java/com/example/agentic/HealthControllerTest.java`

```java
package com.example.agentic;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(HealthController.class)
class HealthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AiAssistantService aiAssistantService;

    @Test
    void returnsHealthStatusUp() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("agentic-ai-course"));
    }
}
```

> **Note:** Spring Boot 3.4+ (including `3.5.16`) uses `@MockitoBean` from `org.springframework.test.context.bean.override.mockito.MockitoBean` instead of the deprecated `@MockBean`.

---

## 9. Common Errors & Debugging

1. **`'ollama' is not recognized as an internal or external command`:**  
   Ollama is not installed or not on Windows `PATH`. Install Ollama for Windows, then **close and reopen** Command Prompt / PowerShell so the updated `PATH` loads.
2. **`curl http://localhost:11434/api/tags` fails with connection refused:**  
   The Ollama background tray app is stopped. Start Ollama from the Start Menu (or run `ollama serve` in a separate terminal) and retry.
3. **`java -version` shows Java 8/11 or 21 instead of 17 (or Maven fails with `release version 17 not supported`):**  
   Check `JAVA_HOME` in Windows Environment Variables and ensure `%JAVA_HOME%\bin` comes first in `PATH`. Verify Maven's JDK using `mvn -version`.
4. **`Port 8080 was already in use`:**  
   Another Spring Boot app or service is listening on `8080`. Stop that process or run temporarily with `mvn spring-boot:run -Dspring-boot.run.arguments=--server.port=8081`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 1 Prototype | Production Service |
| :--- | :--- | :--- |
| Health response | Returns `assistant` implementation class name | Avoid exposing internal class names externally; return only `status` and safe version info |
| AI backend | `DemoAiAssistantService` stub | Real provider adapter behind circuit breaker, timeout, and fallback |
| Config | Hard-coded `server.port: 8080` | Externalized env vars, profiles, and secret manager |

**Relevant Engineering Rules (from Course README):**
- **Rule 1:** *LLM is not the source of truth for stock, invoice totals, payments, permissions, or balances.*
- **Rule 5:** *Require human approval for high-impact or irreversible actions.*
- **Rule 11:** *Clearly separate prototype code from production-ready code.*
- **Rule 12:** *Verify framework APIs and dependency coordinates against the exact versions selected* (we verified Spring Boot `3.5.16` and Java `17` here).

---

## 11. Real-World Example: Wholesale Store FAQ Bot vs Billing Agent

Imagine a wholesale grocery distributor receiving retailer messages:

- **Product FAQ Bot (Chatbot / RAG — low risk):**  
  Retailer asks: *"What is your minimum order quantity for cooking oil cartons?"*  
  The bot reads the approved policy document and answers. No database row changes. Worst-case error: a wrong policy answer (still mitigated by grounding and disclaimers).
- **Wholesale Billing Agent (Agentic workflow — controlled high risk):**  
  Retailer says: *"Send 50 cartons of Fortune Sunflower Oil to Andheri branch on credit."*  
  1. **Check stock** via `InventoryService` (deterministic Java + DB query — NOT LLM guessing!).
  2. **Check credit limit** via `CreditService` (deterministic backend rule!).
  3. **Draft invoice** in `DRAFT` status using an idempotency key (reversible!).
  4. **Request manager approval** before finalizing the invoice and dispatching goods (human-in-the-loop!).

*Yehi asli fark hai:* Chatbot sirf baat karta hai. Agent backend tools call karke kaam **draft** karta hai, lekin paise aur stock ka final faisla deterministic Java code aur human approval ke paas hi rehta hai.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Explain AI vs ML vs DL vs GenAI vs Agentic AI in your own words.
2. **10 min — Architecture:** Sketch the FAQ bot vs billing agent flow on paper.
3. **30–45 min — Coding:** Create the Maven project, add the four classes above, and pull `qwen3:4b`.
4. **10 min — Testing:** Run `mvn clean test` and hit both `/api/health` and `/actuator/health`.
5. **5–10 min — Notes:** Record one lesson learned and one open question.

### Mini Assignment
Write a 5-line note categorizing three features from a backend app you know: (a) deterministic Java, (b) workflow/chatbot, (c) agent with approval.

### Definition of Done
- [ ] `java -version` shows JDK 17 and `mvn -version` uses JDK 17.
- [ ] `ollama list` confirms `qwen3:4b` is available and `/api/tags` responds.
- [ ] Spring Boot `3.5.16` project compiles and starts cleanly.
- [ ] `GET /api/health` returns `{"status":"UP", ...}`.
- [ ] At least one success test and one failure/validation test pass in `mvn clean test`.
- [ ] Changes committed to Git with one lesson learned and one open question noted.

---

## 13. Interview Questions

1. **What is the difference between a GenAI chatbot and an Agentic AI system?**  
   A chatbot generates text in response to user turns. An Agentic AI system uses an LLM inside a bounded control loop to select and call approved tools, inspect results, track state, and escalate high-impact actions for human approval.
2. **When should you prefer a deterministic workflow over an AI agent?**  
   Whenever the execution steps are predictable and fixed (e.g., standard ETL, GST calculation, fixed approval pipelines). Workflows are cheaper, faster, easier to test, and far more reliable than autonomous loops.
3. **Why did we create the `AiAssistantService` interface on Day 1 before connecting Ollama?**  
   To decouple controllers and business logic from any specific AI provider (`DemoAiAssistantService` today, Ollama HTTP adapter on Day 8, or a cloud provider later). This supports unit testing and vendor independence.
4. **Which parts of a wholesale billing agent must never be left solely to the LLM?**  
   Stock availability checks, invoice arithmetic/GST totals, credit-limit checks, authorization/RBAC, idempotency, and final payment/dispatch approval.
5. **What is the difference between `/actuator/health` and a custom `/api/health` endpoint?**  
   Spring Boot Actuator exposes standardized operational health/readiness probes (including DB, disk, and custom `HealthIndicator` beans) for orchestrators like Kubernetes. A custom `/api/health` endpoint gives application clients a stable, simplified contract without exposing internal actuator details.

---

Next: [Day 2 — LLM Internals: Tokens and Context](./day-02-llm-internals-tokens-and-context.md)
