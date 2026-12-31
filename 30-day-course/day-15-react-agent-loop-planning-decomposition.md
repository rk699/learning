# Day 15 — The ReAct Agent Loop, Planning & Task Decomposition

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 15 of 30 |
| **Estimated Study Time** | 2.5–3.5 hours (architecture deep dive + pure-Java ReAct & Planner + tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b)` · `Maven` |
| **Deliverable** | A typed **Plan-and-Execute + ReAct Agent Engine** featuring `record PlanStep` DAG validation (cycle detection + topological order), bounded step execution with observation memory, capped replanning on failure, pure-Java `ReActAgentRunner` wrapping Spring AI `ToolCallingManager`, and an equivalent LangChain4j `AiServices` implementation |
| **Navigation** | [← Day 14](./day-14-week-2-mini-project-policy-grounded-support-agent.md) · [Course Index](./README.md) · [Day 16 →](./day-16-explicit-loop-control-budgets-checkpoints-resume.md) |

---

## Learning Objectives

By the end of Day 15, you will be able to:

1. Choose rigorously between **Router**, **ReAct**, and **Plan-and-Execute** agent architectures based on latency, determinism, cost, and task complexity.
2. Decompose complex enterprise goals into strongly typed Java `record PlanStep` lists/DAGs and validate dependencies (**cycle detection, missing refs, allowed tool names, max step caps**) in deterministic Java before running a single tool.
3. Build an **explicit pure-Java `ReActAgentRunner`** that owns the loop (`Reason → Validate → Act → Observe`), wrapping Spring AI's `ChatModel` + `DefaultToolCallingManager` with `internalToolExecutionEnabled(false)`.
4. Implement **observation memory** and **bounded replanning** (`maxReplans`) when a step fails, plus an equivalent **LangChain4j 1.25.0-beta35** planner + executor pair using `AiServices.builder(...)`.
5. Prove correctness **offline** (zero Ollama dependency) with JUnit 5 tests covering happy-path execution, DAG cycle rejection, tool failure replanning, and max-iteration termination.

---

## 1. Core Concepts

Week 1 taught single-turn tool calls; Week 2 added memory and grounded RAG retrieval. Starting today in **Week 3**, your software stops behaving like a smart Q&A endpoint and becomes a **true multi-step agent** — one that can break down an ambiguous enterprise request, plan dependent steps, execute verified tools, observe failures, and adapt *within strict Java-enforced bounds*.

### 1.1 The Three Core Agent Orchestration Patterns

| Pattern | Control Flow | LLM Calls (Typical) | Predictability | Best Enterprise Fit | Main Failure Mode |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Router (Single-Step Dispatch)** | `Classify → Dispatch 1 Handler → Done` | `1` (plus optional formatter) | **High** | Triage across known queues (`billing`, `shipping`, `refund`, `faq`) | Misclassification routes to wrong specialist |
| **ReAct (Reason + Act Loop)** | `Think → Propose Tool → Observe → Repeat` | `2–6` (unbounded if unguarded!) | **Medium** | Exploratory lookup where step `N+1` depends unpredictably on result `N` | Drifting focus, duplicate tool calls, losing original goal |
| **Plan-and-Execute (DAG + Replan)** | `Plan N Steps → Validate DAG → Execute Steps → Replan on Failure` | `1` planner + `0–N` executor calls | **High** (plan inspectable upfront!) | Multi-step workflows: dispute investigation, onboarding, reconciliation | Over-rigid initial plan when upstream API returns unexpected state |

### 1.2 Hybrid Reality: Plan-and-Execute Outside, ReAct Inside

Production enterprise systems rarely choose a pure textbook pattern:
- **Router** handles the front door cheaply (`< 1` second) — sending simple FAQ questions straight to Day 12's RAG pipeline.
- **Plan-and-Execute** handles complex multi-step requests because **you can inspect, validate, authorize, and persist the plan before executing any tool!**
- **Bounded ReAct** executes an *individual* research step that requires 1–3 adaptive lookups (e.g., "gather order status and shipping carrier proof"), strictly capped in iterations and tool allow-list.

### 1.3 Why Typed `PlanStep` DAGs Beat Free-Text Plans

Asking an LLM to output a Markdown bullet list (`1. Check order. 2. Check ledger. 3. Draft reply.`) is fragile. Instead, require structured JSON deserialized directly into immutable Java 17 records:

```java
public record PlanStep(
        String stepId,          // e.g., "S1"
        String description,     // Human-readable intent for audit logs
        String toolName,        // Must match an allow-listed backend capability
        String inputHint,       // Structured or concise parameter guidance
        List<String> dependsOn, // Prerequisite stepIds forming a DAG
        boolean mutating        // Declared hint; backend STILL enforces real metadata!
) {}
```

> **Golden Rule of Planning:** Never trust the LLM's `mutating` flag or `toolName` string blindly. Your **PlanValidator** compares every `PlanStep.toolName` against the server-side **ToolRegistry** metadata (allow-list, real mutating flag, tenant scope) *before* executing step 1.

### 1.4 Observation Memory vs Raw Chat History

In a long ReAct loop, blindly appending raw 20 KB JSON payloads into chat history causes three problems on small local models (`qwen3:4b` with `num_ctx: 4096`):
1. **Context overflow** pushes the system prompt or original goal out of the sliding window.
2. **Attention dilution ("Lost in the Middle")** makes the model hallucinate IDs or skip policy rules.
3. **Token amplification** multiplies latency linearly-to-quadratically on every subsequent round-trip (especially on CPU laptops).

**Solution — Structured Observation Memory:** Store typed `StepObservation(stepId, toolName, status, summary, rawJsonRef, durationMs)` records in Java. Pass **compact summaries** (truncated/normalized key fields) back to the planner/synthesizer, while keeping full raw artifacts in your backend store for deterministic verification and auditing.

### 1.5 Replanning Limits

When step `S2` fails (e.g., `fetchCarrierTracking` returns `TRACKING_EXPIRED` or `NOT_FOUND`), should the agent loop forever regenerating plans? **Never.**
- Cap **total replans** (`maxReplans = 1` or `2`).
- Only replan on **recoverable domain/input errors**, never on `SecurityException`, `UnauthorizedException`, or `BudgetExceededException`.
- Preserve **already-completed step observations** when replanning so the planner does *not* re-run completed steps (especially mutating ones — a theme Day 16 cements with persistent checkpoints).

### 1.6 When NOT to Use Planning / ReAct

- **Fixed SOP with zero branching** (e.g., every refund always calls `getOrder → getPayments → calcPolicy`): write plain Java method calls! Faster, zero hallucination risk, deterministic unit tests.
- **Latency SLA < 500 ms**: a planner call + 3 ReAct steps on local `qwen3:4b` CPU takes 8–25 seconds.
- **Unrecoverable side effects with no approval gate**: never let a planner chain directly into `executeBankTransfer` or `deleteCustomerAccount` (Day 17 solves this).

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Why High-Level Auto-Loops Hide Critical Signals

When you call Spring AI's `chatClient.prompt()...tools(tools).call()`, `ChatClient` delegates execution inside `ToolCallingManager`:

```text
ChatModelCallAdvisor
  └── OllamaChatModel.call(prompt)
        └── if (response.hasToolCalls() && isInternalToolExecutionEnabled())
              └── DefaultToolCallingManager.executeToolCalls(prompt, response)
                    └── loops invisibly until no toolCalls remain!
```

That default loop is fine for Day 1 prototypes, **but dangerous for Week 3 agents** because you cannot:
- Stop *after* a single tool proposal to check permissions or pause for human approval (Day 17).
- Detect duplicate `(toolName, canonicalArgs)` infinite loops before executing the 3rd identical call (Day 16).
- Record an explicit `AgentPlan` + `StepObservation` before feeding the next prompt.
- Abort cleanly when `promptTokens + completionTokens` crosses a budget.

Setting **`internalToolExecutionEnabled(false)`** on `OllamaChatOptions` makes `OllamaChatModel.call(prompt)` return **immediately** with the raw `AssistantMessage.ToolCall` list — handing control straight back to your Java `while` loop!

### 2.2 Wire-Level Trace: One ReAct Iteration Against Ollama `/api/chat`

On iteration 1 of `ReActAgentRunner`, Spring AI sends this JSON to `http://localhost:11434/api/chat`:

```json
{
  "model": "qwen3:4b",
  "stream": false,
  "options": { "temperature": 0.0, "num_ctx": 4096 },
  "messages": [
    { "role": "system", "content": "You are a B2B dispute investigator. Think concisely and call one tool at a time." },
    { "role": "user", "content": "Investigate order ORD-1002 refund eligibility and carrier delivery status." }
  ],
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "getOrderDetails",
        "description": "Look up order record, status, and BigDecimal amount by orderId.",
        "parameters": {
          "type": "object",
          "properties": { "orderId": { "type": "string", "description": "Order ID like ORD-1002" } },
          "required": ["orderId"]
        }
      }
    }
  ]
}
```

Ollama responds with `tool_calls` (NO execution occurred inside Ollama!):

```json
{
  "model": "qwen3:4b",
  "message": {
    "role": "assistant",
    "content": "",
    "tool_calls": [
      {
        "function": {
          "name": "getOrderDetails",
          "arguments": { "orderId": "ORD-1002" }
        }
      }
    ]
  },
  "done": true,
  "prompt_eval_count": 218,
  "eval_count": 24
}
```

> **Note on `qwen3:4b` `<think>` blocks:** Qwen 3 models may emit `<think>...</think>` reasoning text inside `message.content` when generating final text or structured JSON plans. Always strip `<think>...</think>` before JSON parsing when running local `qwen3:4b` — or pass `/no_think` in system instructions / switch to `llama3.2:3b` if CPU latency is tight. Our `PlanJsonExtractor` helper below handles `<think>` tags cleanly!

### 2.3 Topological Sort & Cycle Detection (Kahn's Algorithm) in `PlanValidator`

A model can accidentally emit circular dependencies (`S1 dependsOn S2`, `S2 dependsOn S1`) or reference a nonexistent step (`S3 dependsOn S99`). **Never execute an unvalidated DAG.** Kahn's algorithm runs in $O(V + E)$ time:
1. Build `inDegree[stepId]` and `dependents[prereq] -> List<stepId>`.
2. Enqueue every step with `inDegree == 0`.
3. Repeatedly dequeue a step, append to `orderedSteps`, and decrement `inDegree` of its dependents (enqueueing any that reach `0`).
4. If `orderedSteps.size() != steps.size()`, **a cycle exists** → reject the plan immediately with `PlanValidationException`.

### 2.4 Spring AI vs LangChain4j Loop Internals

| Concern | Spring AI `1.1.8` (`ReActAgentRunner`) | LangChain4j `1.25.0-beta35` (`AiServices` + Custom Loop) |
| :--- | :--- | :--- |
| **Disable internal loop** | `OllamaChatOptions.builder().internalToolExecutionEnabled(false)` | Call `ChatModel.chat(ChatRequest)` directly **or** use `AiServices.builder()` for bounded inner steps |
| **Tool schema generation** | `ToolCallbacks.from(toolBean)` inspects `@Tool` / `@ToolParam` | `ToolSpecifications.toolSpecificationsFrom(toolBean)` inspects `@Tool` / `@P` |
| **Execute one proposed tool round** | `DefaultToolCallingManager.executeToolCalls(prompt, response)` | `DefaultToolExecutor` / manual dispatch map from `AiMessage.toolExecutionRequests()` |
| **Structured Plan output** | `BeanOutputConverter<AgentPlan>` (or manual strip `<think>` + Jackson `ObjectMapper`) | Declarative `@AiService` interface method returning `AgentPlan` record |
| **Loop cap inside high-level proxy** | Custom `while` loop (`maxIterations`) | `.maxToolCallingRoundTrips(n)` |
| **Unknown/hallucinated tool recovery** | Custom check before `executeToolCalls` (return error `ToolResponseMessage`) | `.hallucinatedToolNameStrategy(...)` |

Notice a subtle **security detail** in Spring AI: `DefaultToolCallingManager.executeToolCalls(...)` executes **every** tool call inside `response.getResult().getOutput().getToolCalls()`. If you want per-call allow-list checks, step logging, or budget stops, inspect `assistantMessage.getToolCalls()` **before** invoking `executeToolCalls(prompt, response)`!

---

## 3. Real-World Enterprise Examples

### Example A: B2B Chargeback & Dispute Investigator
- **Deterministic Java:** Order ledger (`BigDecimal`), card processor webhook status, delivery signature hash, policy eligibility rules (`windowDays = 14`, approval threshold `>= 10000.00 INR`).
- **Planner LLM:** Reads unstructured dispute ticket (*"Customer claims box arrived crushed and wants full refund on ORD-1002 plus replacement shipping waiver"*), emits a 3-step `AgentPlan`: `S1 getOrderDetails` → `S2 checkCarrierDeliveryProof` → `S3 evaluateRefundPolicy` (Wait: `S3` depends on `S1, S2`).
- **ReAct Step Executor:** Runs each step using read-only tools, summarizes observations, and replans once if carrier API returns `ARCHIVE_LOOKUP_REQUIRED`.
- **Human Gate (preview of Day 17):** Any refund `>= 10000.00 INR` is **drafted only** and routed to Finance review — never auto-executed by the planner.

### Example B: SaaS Customer Onboarding Orchestrator
- **Router:** Simple plan-upgrade questions go to a 1-step RAG responder; full enterprise onboarding tickets enter the planner.
- **Planner LLM:** Produces a DAG of account checks (`checkDomainOwnership`, `verifySeatQuota`, `checkComplianceHold`, `prepareWelcomeDraft`).
- **Deterministic Java:** Enforces tenant boundary checks inside every tool, verifies DAG acyclicity, blocks any unapproved mutating tool (`provisionSso`) from appearing in the read-only investigation phase.

### Example C: SRE Incident Triage Assistant
- **ReAct Loop (bounded to 5 iterations):** An alert fires (`HighLatencyOrderService`). Unlike a fixed workflow, triage depends on observations: if DB pool saturation is high, inspect slow queries next; if JVM GC pause is high, inspect heap stats next.
- **Observation Memory:** Summarizes 50 KB log excerpts into 3-line observations so the local model keeps context sharp across all 5 steps.
- **Deterministic Safety:** Zero write tools (`restartPod`, `rollbackDeploy`) exist in the agent's registry.

---

## 4. Architecture

### 4.1 Plan-and-Execute + Bounded ReAct Architecture

```mermaid
flowchart TD
    U["User Goal (HTTP POST /api/agent/investigate)"] --> R{"Router (Deterministic / Lightweight)"}
    R -->|"Simple FAQ"| RAG["Direct RAG Answer (Day 12 Pipeline)"]
    R -->|"Multi-Step Goal"| P["Planner LLM (Produces JSON AgentPlan)"]
    P --> S["Strip think Tags + Jackson Parse"]
    S --> V["PlanValidator (Allow-List, Max Steps, Kahn DAG Sort)"]
    V -->|"Invalid / Cycle"| FB["Fail Fast or Replan (if replans < maxReplans)"]
    V -->|"Valid Topological Order"| EX["Step Executor Loop (Bounded by MAX_ITERATIONS)"]
    EX --> TOOL["ToolCallingManager / Direct Tool Dispatch"]
    TOOL --> OBS["Observation Memory (Compact Summaries + Raw Ref)"]
    OBS --> CHK{"Step Failed?"}
    CHK -->|"Recoverable & replansLeft > 0"| P
    CHK -->|"OK & More Steps"| EX
    CHK -->|"All Steps Complete"| SYN["Synthesizer LLM + Deterministic Integrity Check"]
    SYN --> OUT["Typed InvestigationReport Response"]
```

### 4.2 Single-Turn ReAct Execution Sequence (`internalToolExecutionEnabled = false`)

```mermaid
sequenceDiagram
    participant C as Client
    participant R as ReActAgentRunner
    participant M as OllamaChatModel
    participant G as ToolAllowListGuard
    participant T as DefaultToolCallingManager

    C->>R: run("Investigate ORD-1002", maxIterations=5)
    R->>M: call(Prompt[system, user], internalToolExecution=false)
    M-->>R: ChatResponse(toolCalls=[getOrderDetails("ORD-1002")])
    loop while hasToolCalls && iterations < maxIterations
        R->>G: validateToolCalls(toolCalls, allowedTools)
        alt Disallowed Tool Proposed
            G-->>R: Reject & append corrective ToolResponseMessage
        else Allowed Tool Proposed
            R->>T: executeToolCalls(prompt, response)
            T-->>R: ToolExecutionResult(conversationHistory)
            R->>R: Record StepObservation summary
        end
        R->>M: call(Prompt(updatedHistory), internalToolExecution=false)
        M-->>R: Next ChatResponse (more toolCalls OR final answer)
    end
    R-->>C: ReActResult(answer, observations, iterations, stoppedByLimit)
```

### 4.3 Multi-Module Package Structure

```text
code/day-15/
├── pom.xml                                              (parent: Spring Boot 3.5.16, Java 17)
├── day15-spring-ai/                                     (port 8081 — Spring AI 1.1.8 + Ollama)
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/example/agentic/day15/springai/
│       │   ├── Day15SpringAiApplication.java
│       │   ├── domain/
│       │   │   ├── OrderRecord.java
│       │   │   ├── OrderRepository.java
│       │   │   ├── AgentPlan.java
│       │   │   ├── PlanStep.java
│       │   │   ├── StepObservation.java
│       │   │   └── InvestigationReport.java
│       │   ├── planning/
│       │   │   ├── PlanJsonExtractor.java
│       │   │   ├── PlanValidator.java
│       │   │   ├── PlanValidationException.java
│       │   │   └── PlanAndExecuteService.java
│       │   ├── tools/
│       │   │   └── InvestigationTools.java
│       │   ├── runner/
│       │   │   └── ReActAgentRunner.java
│       │   └── api/
│       │       └── InvestigationController.java
│       ├── main/resources/application.yml
│       └── test/java/com/example/agentic/day15/springai/
│           ├── PlanValidatorTest.java
│           ├── ReActAgentRunnerTest.java
│           └── PlanAndExecuteServiceTest.java
└── day15-langchain4j/                                   (port 8082 — LangChain4j 1.25.0-beta35)
    ├── pom.xml
    └── src/
        ├── main/java/com/example/agentic/day15/langchain4j/
        │   ├── Day15LangChain4jApplication.java
        │   ├── service/
        │   │   ├── DisputePlannerAssistant.java
        │   │   └── StepReActAssistant.java
        │   ├── config/
        │   │   └── AgentServiceConfig.java
        │   └── tools/
        │       └── DisputeLookupTools.java
        └── main/resources/application.yml
```

---

## 5. Complete Runnable Code

### 5.1 Maven Parent & Module `pom.xml`

`code/day-15/pom.xml`:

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
    <artifactId>day15-parent</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <packaging>pom</packaging>

    <modules>
        <module>day15-spring-ai</module>
        <module>day15-langchain4j</module>
    </modules>

    <properties>
        <java.version>17</java.version>
        <maven.compiler.parameters>true</maven.compiler.parameters>
        <spring-ai.version>1.1.8</spring-ai.version>
        <langchain4j.version>1.25.0-beta35</langchain4j.version>
    </properties>

    <build>
        <pluginManagement>
            <plugins>
                <plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-compiler-plugin</artifactId>
                    <configuration>
                        <parameters>true</parameters>
                    </configuration>
                </plugin>
            </plugins>
        </pluginManagement>
    </build>
</project>
```

`code/day-15/day15-spring-ai/pom.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.example.agentic</groupId>
        <artifactId>day15-parent</artifactId>
        <version>1.0.0-SNAPSHOT</version>
    </parent>

    <artifactId>day15-spring-ai</artifactId>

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

`code/day-15/day15-langchain4j/pom.xml`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.example.agentic</groupId>
        <artifactId>day15-parent</artifactId>
        <version>1.0.0-SNAPSHOT</version>
    </parent>

    <artifactId>day15-langchain4j</artifactId>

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
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-ollama-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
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

### 5.2 Spring AI `application.yml`

`code/day-15/day15-spring-ai/src/main/resources/application.yml`:

```yaml
server:
  port: 8081

spring:
  application:
    name: day15-spring-ai
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          temperature: 0.0
          num-ctx: 4096
          keep-alive: 10m

agent:
  max-iterations: 5
  max-plan-steps: 5
  max-replans: 1
```

### 5.3 Domain Records & Authoritative `OrderRepository` (Spring AI Module)

`Day15SpringAiApplication.java`:

```java
package com.example.agentic.day15.springai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day15SpringAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day15SpringAiApplication.class, args);
    }
}
```

`OrderRecord.java`:

```java
package com.example.agentic.day15.springai.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

public record OrderRecord(
        String orderId,
        String customerId,
        String status,
        BigDecimal amountInr,
        int daysSinceDelivery,
        String carrierTrackingId,
        String carrierStatus
) {
    public OrderRecord {
        amountInr = amountInr.setScale(2, RoundingMode.HALF_UP);
    }
}
```

`PlanStep.java`:

```java
package com.example.agentic.day15.springai.domain;

import java.util.List;

public record PlanStep(
        String stepId,
        String description,
        String toolName,
        String inputHint,
        List<String> dependsOn,
        boolean mutating
) {
    public PlanStep {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
    }
}
```

`AgentPlan.java`:

```java
package com.example.agentic.day15.springai.domain;

import java.util.List;

public record AgentPlan(
        String goal,
        List<PlanStep> steps
) {
    public AgentPlan {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
```

`StepObservation.java`:

```java
package com.example.agentic.day15.springai.domain;

public record StepObservation(
        String stepId,
        String toolName,
        boolean success,
        String compactSummary,
        String errorCode,
        long durationMs
) {}
```

`InvestigationReport.java`:

```java
package com.example.agentic.day15.springai.domain;

import java.util.List;

public record InvestigationReport(
        String goal,
        int replansUsed,
        int totalLlmIterations,
        boolean stoppedByLimit,
        List<PlanStep> executedPlan,
        List<StepObservation> observations,
        String finalSummary
) {}
```

`OrderRepository.java`:

```java
package com.example.agentic.day15.springai.domain;

import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Optional;

@Repository
public class OrderRepository {

    public static final BigDecimal APPROVAL_THRESHOLD = new BigDecimal("10000.00");
    public static final int RETURN_WINDOW_DAYS = 14;

    private final Map<String, OrderRecord> orders = Map.of(
            "ORD-1001", new OrderRecord(
                    "ORD-1001", "CUST-ACME", "DELIVERED",
                    new BigDecimal("2450.00"), 5, "TRK-9001", "DELIVERED_SIGNED"),
            "ORD-1002", new OrderRecord(
                    "ORD-1002", "CUST-GLOBEX", "DELIVERED",
                    new BigDecimal("18750.50"), 3, "TRK-9002", "DAMAGED_IN_TRANSIT"),
            "ORD-1003", new OrderRecord(
                    "ORD-1003", "CUST-ACME", "DELIVERED",
                    new BigDecimal("1200.00"), 21, "TRK-9003", "DELIVERED_SIGNED"),
            "ORD-1004", new OrderRecord(
                    "ORD-1004", "CUST-INITECH", "SHIPPED",
                    new BigDecimal("6400.00"), 0, "TRK-9004", "IN_TRANSIT"),
            "ORD-1005", new OrderRecord(
                    "ORD-1005", "CUST-GLOBEX", "REFUNDED",
                    new BigDecimal("950.00"), 8, "TRK-9005", "RETURN_RECEIVED")
    );

    public Optional<OrderRecord> findByOrderId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(orders.get(orderId.trim().toUpperCase()));
    }

    public RefundPolicyEvaluation evaluateRefundPolicy(String orderId) {
        Optional<OrderRecord> maybeOrder = findByOrderId(orderId);
        if (maybeOrder.isEmpty()) {
            return new RefundPolicyEvaluation(
                    orderId, false, "ORDER_NOT_FOUND", false,
                    new BigDecimal("0.00").setScale(2, RoundingMode.HALF_UP));
        }
        OrderRecord order = maybeOrder.get();
        if (!"DELIVERED".equals(order.status())) {
            return new RefundPolicyEvaluation(
                    order.orderId(), false, "STATUS_NOT_ELIGIBLE", false, order.amountInr());
        }
        if (order.daysSinceDelivery() > RETURN_WINDOW_DAYS) {
            return new RefundPolicyEvaluation(
                    order.orderId(), false, "WINDOW_EXPIRED", false, order.amountInr());
        }
        boolean requiresApproval = order.amountInr().compareTo(APPROVAL_THRESHOLD) >= 0;
        String code = requiresApproval ? "MANAGER_APPROVAL_REQUIRED" : "AUTO_REVIEW_ELIGIBLE";
        return new RefundPolicyEvaluation(
                order.orderId(), true, code, requiresApproval, order.amountInr());
    }

    public record RefundPolicyEvaluation(
            String orderId,
            boolean eligible,
            String policyDecisionCode,
            boolean requiresHumanApproval,
            BigDecimal authoritativeAmountInr
    ) {}
}
```

### 5.4 Tools, Plan JSON Extractor & Kahn DAG `PlanValidator`

`InvestigationTools.java`:

```java
package com.example.agentic.day15.springai.tools;

import com.example.agentic.day15.springai.domain.OrderRecord;
import com.example.agentic.day15.springai.domain.OrderRepository;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Component
public class InvestigationTools {

    public static final Set<String> READ_ONLY_ALLOW_LIST = Set.of(
            "getOrderDetails",
            "checkCarrierStatus",
            "evaluateRefundEligibility"
    );

    private final OrderRepository orderRepository;

    public InvestigationTools(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Tool(name = "getOrderDetails",
            description = "Returns authoritative order status, customer ID, BigDecimal amount in INR, and delivery days.")
    public Map<String, Object> getOrderDetails(
            @ToolParam(description = "Order identifier, for example ORD-1002") String orderId) {
        Optional<OrderRecord> found = orderRepository.findByOrderId(orderId);
        if (found.isEmpty()) {
            return Map.of("found", false, "errorCode", "ORDER_NOT_FOUND", "orderId", String.valueOf(orderId));
        }
        OrderRecord order = found.get();
        return Map.of(
                "found", true,
                "orderId", order.orderId(),
                "customerId", order.customerId(),
                "status", order.status(),
                "amountInr", order.amountInr().toPlainString(),
                "daysSinceDelivery", order.daysSinceDelivery(),
                "carrierTrackingId", order.carrierTrackingId()
        );
    }

    @Tool(name = "checkCarrierStatus",
            description = "Checks shipping carrier delivery proof status using orderId.")
    public Map<String, Object> checkCarrierStatus(
            @ToolParam(description = "Order identifier, for example ORD-1002") String orderId) {
        Optional<OrderRecord> found = orderRepository.findByOrderId(orderId);
        if (found.isEmpty()) {
            return Map.of("found", false, "errorCode", "CARRIER_RECORD_NOT_FOUND", "orderId", String.valueOf(orderId));
        }
        OrderRecord order = found.get();
        return Map.of(
                "found", true,
                "orderId", order.orderId(),
                "trackingId", order.carrierTrackingId(),
                "carrierStatus", order.carrierStatus()
        );
    }

    @Tool(name = "evaluateRefundEligibility",
            description = "Runs deterministic server-side refund policy rules and returns policyDecisionCode and requiresHumanApproval.")
    public Map<String, Object> evaluateRefundEligibility(
            @ToolParam(description = "Order identifier, for example ORD-1002") String orderId) {
        OrderRepository.RefundPolicyEvaluation eval = orderRepository.evaluateRefundPolicy(orderId);
        return Map.of(
                "orderId", String.valueOf(eval.orderId()),
                "eligible", eval.eligible(),
                "policyDecisionCode", eval.policyDecisionCode(),
                "requiresHumanApproval", eval.requiresHumanApproval(),
                "authoritativeAmountInr", eval.authoritativeAmountInr().toPlainString()
        );
    }
}
```

`PlanValidationException.java`:

```java
package com.example.agentic.day15.springai.planning;

public class PlanValidationException extends RuntimeException {

    public PlanValidationException(String message) {
        super(message);
    }
}
```

`PlanJsonExtractor.java`:

```java
package com.example.agentic.day15.springai.planning;

import com.example.agentic.day15.springai.domain.AgentPlan;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.regex.Pattern;

/**
 * Cleans local reasoning model output (e.g., qwen3:4b <think>...</think> blocks
 * or markdown code fences) before deserializing into a typed AgentPlan record.
 */
public final class PlanJsonExtractor {

    private static final Pattern THINK_BLOCK = Pattern.compile("<think>.*?</think>", Pattern.DOTALL);
    private static final Pattern CODE_FENCE = Pattern.compile("^```(?:json)?\\s*|\\s*```$");

    private PlanJsonExtractor() {}

    public static AgentPlan parse(String rawModelOutput, ObjectMapper objectMapper) {
        if (rawModelOutput == null || rawModelOutput.isBlank()) {
            throw new PlanValidationException("Planner returned empty output");
        }
        String withoutThink = THINK_BLOCK.matcher(rawModelOutput).replaceAll("").trim();
        String cleaned = CODE_FENCE.matcher(withoutThink).replaceAll("").trim();
        int firstBrace = cleaned.indexOf('{');
        int lastBrace = cleaned.lastIndexOf('}');
        if (firstBrace < 0 || lastBrace <= firstBrace) {
            throw new PlanValidationException("No JSON object found in planner output");
        }
        String json = cleaned.substring(firstBrace, lastBrace + 1);
        try {
            return objectMapper.readValue(json, AgentPlan.class);
        } catch (Exception ex) {
            throw new PlanValidationException("Failed to deserialize AgentPlan JSON: " + ex.getMessage());
        }
    }
}
```

`PlanValidator.java`:

```java
package com.example.agentic.day15.springai.planning;

import com.example.agentic.day15.springai.domain.AgentPlan;
import com.example.agentic.day15.springai.domain.PlanStep;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic security & DAG validator executed BEFORE any planned tool runs.
 * Checks: non-empty steps, max step cap, unique IDs, tool allow-list, no mutating tools
 * in read-only mode, valid dependency refs, and cycle freedom via Kahn's algorithm.
 */
public class PlanValidator {

    private final Set<String> allowedTools;
    private final int maxSteps;
    private final boolean allowMutatingTools;

    public PlanValidator(Set<String> allowedTools, int maxSteps, boolean allowMutatingTools) {
        this.allowedTools = Set.copyOf(allowedTools);
        this.maxSteps = maxSteps;
        this.allowMutatingTools = allowMutatingTools;
    }

    public List<PlanStep> validateAndSort(AgentPlan plan) {
        if (plan == null || plan.steps().isEmpty()) {
            throw new PlanValidationException("Plan must contain at least one step");
        }
        if (plan.steps().size() > maxSteps) {
            throw new PlanValidationException(
                    "Plan has " + plan.steps().size() + " steps, exceeding maxSteps=" + maxSteps);
        }

        Map<String, PlanStep> byId = new LinkedHashMap<>();
        Set<String> seenIds = new HashSet<>();
        for (PlanStep step : plan.steps()) {
            if (step.stepId() == null || step.stepId().isBlank()) {
                throw new PlanValidationException("Step missing stepId");
            }
            if (!seenIds.add(step.stepId())) {
                throw new PlanValidationException("Duplicate stepId: " + step.stepId());
            }
            if (step.toolName() == null || !allowedTools.contains(step.toolName())) {
                throw new PlanValidationException(
                        "Tool '" + step.toolName() + "' is not in allow-list " + allowedTools);
            }
            if (!allowMutatingTools && step.mutating()) {
                throw new PlanValidationException(
                        "Step '" + step.stepId() + "' declares mutating=true in a read-only run");
            }
            byId.put(step.stepId(), step);
        }

        Map<String, Integer> inDegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        for (String id : byId.keySet()) {
            inDegree.put(id, 0);
            dependents.put(id, new ArrayList<>());
        }

        for (PlanStep step : byId.values()) {
            for (String dep : step.dependsOn()) {
                if (!byId.containsKey(dep)) {
                    throw new PlanValidationException(
                            "Step '" + step.stepId() + "' depends on unknown step '" + dep + "'");
                }
                if (dep.equals(step.stepId())) {
                    throw new PlanValidationException(
                            "Step '" + step.stepId() + "' cannot depend on itself");
                }
                dependents.get(dep).add(step.stepId());
                inDegree.put(step.stepId(), inDegree.get(step.stepId()) + 1);
            }
        }

        Deque<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.addLast(entry.getKey());
            }
        }

        List<PlanStep> ordered = new ArrayList<>(byId.size());
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            ordered.add(byId.get(current));
            for (String next : dependents.get(current)) {
                int updated = inDegree.get(next) - 1;
                inDegree.put(next, updated);
                if (updated == 0) {
                    queue.addLast(next);
                }
            }
        }

        if (ordered.size() != byId.size()) {
            throw new PlanValidationException("Plan DAG contains a circular dependency cycle");
        }
        return List.copyOf(ordered);
    }
}
```

### 5.5 Explicit Pure-Java `ReActAgentRunner` (Wrapping Spring AI `ChatModel` & `ToolCallingManager`)

Notice how `ReActAgentRunner` intercepts **every proposed tool call** BEFORE execution, checks the allow-list, caps iterations, and builds compact observation summaries so raw outputs never bloat the context window.

`ReActAgentRunner.java`:

```java
package com.example.agentic.day15.springai.runner;

import com.example.agentic.day15.springai.domain.StepObservation;
import com.example.agentic.day15.springai.tools.InvestigationTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Explicit bounded ReAct loop wrapping Spring AI ChatModel + ToolCallingManager
 * with internalToolExecutionEnabled(false). Every tool proposal is verified against
 * an explicit allow-list BEFORE execution.
 */
@Component
public class ReActAgentRunner {

    private static final Logger log = LoggerFactory.getLogger(ReActAgentRunner.class);
    private static final int MAX_OBSERVATION_CHARS = 320;

    private static final String REACT_SYSTEM_PROMPT = """
            You are an enterprise order dispute ReAct investigator.
            Work step-by-step using ONLY the provided read-only tools.
            Never invent order IDs, amounts, carrier states, or refund approvals.
            Once you have gathered sufficient tool evidence, provide a concise factual answer.
            """;

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager;
    private final InvestigationTools investigationTools;
    private final String modelName;
    private final int maxIterations;

    public ReActAgentRunner(
            ChatModel chatModel,
            InvestigationTools investigationTools,
            @Value("${spring.ai.ollama.chat.options.model:qwen3:4b}") String modelName,
            @Value("${agent.max-iterations:5}") int maxIterations) {
        this(chatModel, DefaultToolCallingManager.builder().build(), investigationTools, modelName, maxIterations);
    }

    public ReActAgentRunner(
            ChatModel chatModel,
            ToolCallingManager toolCallingManager,
            InvestigationTools investigationTools,
            String modelName,
            int maxIterations) {
        this.chatModel = chatModel;
        this.toolCallingManager = toolCallingManager;
        this.investigationTools = investigationTools;
        this.modelName = modelName;
        this.maxIterations = maxIterations;
    }

    public ReActResult run(String stepId, String taskInstruction, Set<String> allowedToolNames) {
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(modelName)
                .temperature(0.0)
                .numCtx(4096)
                .toolCallbacks(ToolCallbacks.from(investigationTools))
                .internalToolExecutionEnabled(false)
                .build();

        List<Message> history = new ArrayList<>();
        history.add(new SystemMessage(REACT_SYSTEM_PROMPT));
        history.add(new UserMessage(taskInstruction));

        Prompt prompt = new Prompt(history, options);
        List<StepObservation> observations = new ArrayList<>();
        int iterations = 0;

        while (iterations < maxIterations) {
            iterations++;
            long callStart = System.nanoTime();
            ChatResponse response = chatModel.call(prompt);
            long callMs = (System.nanoTime() - callStart) / 1_000_000L;

            if (!response.hasToolCalls()) {
                String answer = response.getResult().getOutput().getText();
                return new ReActResult(answer == null ? "" : answer.trim(), observations, iterations, false);
            }

            AssistantMessage assistantMsg = response.getResult().getOutput();
            List<AssistantMessage.ToolCall> rejected = new ArrayList<>();
            for (AssistantMessage.ToolCall call : assistantMsg.getToolCalls()) {
                if (!allowedToolNames.contains(call.name())) {
                    log.warn("[ReAct] Blocked disallowed tool proposal stepId={} tool={}", stepId, call.name());
                    rejected.add(call);
                }
            }

            if (!rejected.isEmpty()) {
                List<Message> nextHistory = new ArrayList<>(prompt.getInstructions());
                nextHistory.add(assistantMsg);
                List<ToolResponseMessage.ToolResponse> errorResponses = rejected.stream()
                        .map(call -> new ToolResponseMessage.ToolResponse(
                                call.id(),
                                call.name(),
                                "{\"error\":\"TOOL_NOT_ALLOWED\",\"allowedTools\":\"" + allowedToolNames + "\"}"))
                        .toList();
                nextHistory.add(ToolResponseMessage.builder().responses(errorResponses).build());
                observations.add(new StepObservation(
                        stepId, rejected.get(0).name(), false,
                        "Blocked disallowed tool: " + rejected.get(0).name(),
                        "TOOL_NOT_ALLOWED", callMs));
                prompt = new Prompt(nextHistory, options);
                continue;
            }

            long toolStart = System.nanoTime();
            ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(prompt, response);
            long toolMs = (System.nanoTime() - toolStart) / 1_000_000L;

            List<Message> updatedHistory = toolResult.conversationHistory();
            Message lastMsg = updatedHistory.get(updatedHistory.size() - 1);
            if (lastMsg instanceof ToolResponseMessage trm) {
                for (ToolResponseMessage.ToolResponse tr : trm.getResponses()) {
                    boolean failed = tr.responseData() != null
                            && (tr.responseData().contains("ORDER_NOT_FOUND")
                            || tr.responseData().contains("CARRIER_RECORD_NOT_FOUND"));
                    observations.add(new StepObservation(
                            stepId,
                            tr.name(),
                            !failed,
                            compact(tr.responseData()),
                            failed ? "TOOL_DOMAIN_ERROR" : null,
                            toolMs));
                }
            }
            prompt = new Prompt(updatedHistory, options);
        }

        return new ReActResult(
                "ABORTED: Reached maxIterations=" + maxIterations + " before completing step " + stepId,
                observations,
                iterations,
                true);
    }

    private static String compact(String raw) {
        if (raw == null) {
            return "";
        }
        String singleLine = raw.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= MAX_OBSERVATION_CHARS
                ? singleLine
                : singleLine.substring(0, MAX_OBSERVATION_CHARS) + "...[truncated]";
    }

    public record ReActResult(
            String answer,
            List<StepObservation> observations,
            int iterations,
            boolean stoppedByLimit
    ) {}
}
```

### 5.6 `PlanAndExecuteService` (With Bounded Replanning) & Controller

`PlanAndExecuteService.java`:

```java
package com.example.agentic.day15.springai.planning;

import com.example.agentic.day15.springai.domain.AgentPlan;
import com.example.agentic.day15.springai.domain.InvestigationReport;
import com.example.agentic.day15.springai.domain.PlanStep;
import com.example.agentic.day15.springai.domain.StepObservation;
import com.example.agentic.day15.springai.runner.ReActAgentRunner;
import com.example.agentic.day15.springai.tools.InvestigationTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class PlanAndExecuteService {

    private static final Logger log = LoggerFactory.getLogger(PlanAndExecuteService.class);

    private static final String PLANNER_SYSTEM_PROMPT = """
            You are a read-only enterprise dispute planner. Return ONLY valid JSON matching:
            {"goal":"...","steps":[{"stepId":"S1","description":"...","toolName":"getOrderDetails","inputHint":"ORD-1002","dependsOn":[],"mutating":false}]}
            Allowed toolName values ONLY: getOrderDetails, checkCarrierStatus, evaluateRefundEligibility.
            Never include mutating tools or cycles in dependsOn.
            """;

    private static final String SYNTH_SYSTEM_PROMPT = """
            Summarize the completed investigation using ONLY the verified step observations.
            Explicitly state whether human manager approval is required. Do not invent numbers.
            """;

    private final ChatModel chatModel;
    private final ReActAgentRunner reActRunner;
    private final ObjectMapper objectMapper;
    private final PlanValidator planValidator;
    private final String modelName;
    private final int maxReplans;

    public PlanAndExecuteService(
            ChatModel chatModel,
            ReActAgentRunner reActRunner,
            ObjectMapper objectMapper,
            @Value("${spring.ai.ollama.chat.options.model:qwen3:4b}") String modelName,
            @Value("${agent.max-plan-steps:5}") int maxPlanSteps,
            @Value("${agent.max-replans:1}") int maxReplans) {
        this.chatModel = chatModel;
        this.reActRunner = reActRunner;
        this.objectMapper = objectMapper;
        this.planValidator = new PlanValidator(InvestigationTools.READ_ONLY_ALLOW_LIST, maxPlanSteps, false);
        this.modelName = modelName;
        this.maxReplans = maxReplans;
    }

    public InvestigationReport investigate(String goal) {
        List<StepObservation> allObservations = new ArrayList<>();
        List<PlanStep> executedSteps = new ArrayList<>();
        Set<String> completedToolHints = new HashSet<>();
        int replansUsed = 0;
        int totalIterations = 0;
        boolean stoppedByLimit = false;

        List<PlanStep> currentPlan = createAndValidatePlan(goal, allObservations, null);

        int idx = 0;
        while (idx < currentPlan.size()) {
            PlanStep step = currentPlan.get(idx);
            String dedupeKey = step.toolName() + "|" + step.inputHint();
            if (completedToolHints.contains(dedupeKey)) {
                log.info("[Planner] Skipping already completed step={}", dedupeKey);
                idx++;
                continue;
            }

            String instruction = "Execute ONLY step " + step.stepId() + ": " + step.description()
                    + ". Recommended tool: " + step.toolName()
                    + ". Hint: " + step.inputHint()
                    + ". Prior observations: " + formatCompactObservations(allObservations);

            ReActAgentRunner.ReActResult result = reActRunner.run(
                    step.stepId(), instruction, Set.of(step.toolName()));
            totalIterations += result.iterations();
            executedSteps.add(step);
            allObservations.addAll(result.observations());

            if (result.stoppedByLimit()) {
                stoppedByLimit = true;
                break;
            }

            boolean stepFailed = result.observations().stream().anyMatch(o -> !o.success());
            if (!stepFailed) {
                completedToolHints.add(dedupeKey);
                idx++;
                continue;
            }

            if (replansUsed >= maxReplans) {
                log.warn("[Planner] Step {} failed and maxReplans={} exhausted", step.stepId(), maxReplans);
                break;
            }
            replansUsed++;
            String failureReason = result.observations().stream()
                    .filter(o -> !o.success())
                    .map(StepObservation::compactSummary)
                    .findFirst()
                    .orElse("Unknown step failure");
            log.info("[Planner] Replanning attempt {}/{} after failure: {}", replansUsed, maxReplans, failureReason);
            currentPlan = createAndValidatePlan(goal, allObservations, failureReason);
            idx = 0;
        }

        String summary = stoppedByLimit
                ? "Investigation halted by iteration limit. Inspect recorded observations."
                : synthesizeFinalSummary(goal, allObservations);

        return new InvestigationReport(
                goal, replansUsed, totalIterations, stoppedByLimit,
                List.copyOf(executedSteps), List.copyOf(allObservations), summary);
    }

    private List<PlanStep> createAndValidatePlan(
            String goal,
            List<StepObservation> priorObservations,
            String lastFailureReason) {
        StringBuilder userPrompt = new StringBuilder("Goal: ").append(goal);
        if (!priorObservations.isEmpty()) {
            userPrompt.append("\nCompleted observations (do not repeat): ")
                    .append(formatCompactObservations(priorObservations));
        }
        if (lastFailureReason != null) {
            userPrompt.append("\nPrevious plan failed with: ").append(lastFailureReason)
                    .append(". Produce a revised minimal recovery plan.");
        }
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(modelName)
                .temperature(0.0)
                .numCtx(4096)
                .build();
        ChatResponse response = chatModel.call(new Prompt(
                List.of(new SystemMessage(PLANNER_SYSTEM_PROMPT), new UserMessage(userPrompt.toString())),
                options));
        AgentPlan rawPlan = PlanJsonExtractor.parse(response.getResult().getOutput().getText(), objectMapper);
        return planValidator.validateAndSort(rawPlan);
    }

    private String synthesizeFinalSummary(String goal, List<StepObservation> observations) {
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(modelName)
                .temperature(0.0)
                .numCtx(4096)
                .build();
        String userText = "Goal: " + goal + "\nObservations:\n" + formatCompactObservations(observations);
        ChatResponse response = chatModel.call(new Prompt(
                List.of(new SystemMessage(SYNTH_SYSTEM_PROMPT), new UserMessage(userText)),
                options));
        return response.getResult().getOutput().getText();
    }

    private static String formatCompactObservations(List<StepObservation> observations) {
        if (observations.isEmpty()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        for (StepObservation obs : observations) {
            sb.append('[').append(obs.stepId()).append(' ').append(obs.toolName())
                    .append(" ok=").append(obs.success()).append("] ")
                    .append(obs.compactSummary()).append("; ");
        }
        return sb.toString();
    }
}
```

`InvestigationController.java`:

```java
package com.example.agentic.day15.springai.api;

import com.example.agentic.day15.springai.domain.InvestigationReport;
import com.example.agentic.day15.springai.planning.PlanAndExecuteService;
import com.example.agentic.day15.springai.runner.ReActAgentRunner;
import com.example.agentic.day15.springai.tools.InvestigationTools;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
public class InvestigationController {

    private final PlanAndExecuteService planAndExecuteService;
    private final ReActAgentRunner reActAgentRunner;

    public InvestigationController(
            PlanAndExecuteService planAndExecuteService,
            ReActAgentRunner reActAgentRunner) {
        this.planAndExecuteService = planAndExecuteService;
        this.reActAgentRunner = reActAgentRunner;
    }

    @PostMapping("/investigate")
    public InvestigationReport investigate(@Valid @RequestBody GoalRequest request) {
        return planAndExecuteService.investigate(request.goal());
    }

    @PostMapping("/react")
    public ReActAgentRunner.ReActResult react(@Valid @RequestBody GoalRequest request) {
        return reActAgentRunner.run("AD_HOC", request.goal(), InvestigationTools.READ_ONLY_ALLOW_LIST);
    }

    public record GoalRequest(@NotBlank String goal) {}
}
```

### 5.7 Equivalent LangChain4j `1.25.0-beta35` Planner + Bounded ReAct Executor

`code/day-15/day15-langchain4j/src/main/resources/application.yml`:

```yaml
server:
  port: 8082

langchain4j:
  ollama:
    chat-model:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      model-name: ${OLLAMA_MODEL:qwen3:4b}
      temperature: 0.0
      timeout: 180s
```

`Day15LangChain4jApplication.java`:

```java
package com.example.agentic.day15.langchain4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day15LangChain4jApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day15LangChain4jApplication.class, args);
    }
}
```

`DisputePlannerAssistant.java`:

```java
package com.example.agentic.day15.langchain4j.service;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

import java.util.List;

public interface DisputePlannerAssistant {

    @SystemMessage("""
            Break the customer dispute goal into an ordered DAG of read-only steps.
            Allowed toolName values ONLY: getOrderDetails, checkCarrierStatus, evaluateRefundEligibility.
            Set mutating to false for every step. Do not create dependency cycles.
            """)
    @UserMessage("Goal: {{goal}}")
    Lc4jPlan createPlan(@V("goal") String goal);

    record Lc4jPlan(String goal, List<Lc4jStep> steps) {}

    record Lc4jStep(
            String stepId,
            String description,
            String toolName,
            String inputHint,
            List<String> dependsOn,
            boolean mutating
    ) {}
}
```

`StepReActAssistant.java`:

```java
package com.example.agentic.day15.langchain4j.service;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface StepReActAssistant {

    @SystemMessage("""
            Execute the requested investigation step using ONLY the allowed read-only tools.
            Never fabricate prices, statuses, or approvals. Return a concise factual observation.
            """)
    @UserMessage("Step {{stepId}}: {{instruction}}")
    String executeStep(@V("stepId") String stepId, @V("instruction") String instruction);
}
```

`DisputeLookupTools.java`:

```java
package com.example.agentic.day15.langchain4j.tools;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

@Component
public class DisputeLookupTools {

    private static final BigDecimal APPROVAL_THRESHOLD = new BigDecimal("10000.00");

    @Tool("Look up order status and BigDecimal amount by orderId.")
    public Map<String, Object> getOrderDetails(@P("Order ID like ORD-1002") String orderId) {
        if ("ORD-1002".equalsIgnoreCase(orderId)) {
            return Map.of("orderId", "ORD-1002", "status", "DELIVERED",
                    "amountInr", new BigDecimal("18750.50").setScale(2, RoundingMode.HALF_UP).toPlainString(),
                    "daysSinceDelivery", 3);
        }
        return Map.of("found", false, "errorCode", "ORDER_NOT_FOUND");
    }

    @Tool("Check carrier delivery proof status by orderId.")
    public Map<String, Object> checkCarrierStatus(@P("Order ID like ORD-1002") String orderId) {
        if ("ORD-1002".equalsIgnoreCase(orderId)) {
            return Map.of("orderId", "ORD-1002", "carrierStatus", "DAMAGED_IN_TRANSIT");
        }
        return Map.of("found", false, "errorCode", "CARRIER_RECORD_NOT_FOUND");
    }

    @Tool("Evaluate refund policy deterministically using BigDecimal thresholds.")
    public Map<String, Object> evaluateRefundEligibility(@P("Order ID like ORD-1002") String orderId) {
        if ("ORD-1002".equalsIgnoreCase(orderId)) {
            BigDecimal amount = new BigDecimal("18750.50");
            boolean requiresApproval = amount.compareTo(APPROVAL_THRESHOLD) >= 0;
            return Map.of("orderId", "ORD-1002", "eligible", true,
                    "requiresHumanApproval", requiresApproval,
                    "policyDecisionCode", requiresApproval ? "MANAGER_APPROVAL_REQUIRED" : "AUTO_REVIEW_ELIGIBLE");
        }
        return Map.of("found", false, "errorCode", "ORDER_NOT_FOUND");
    }
}
```

`AgentServiceConfig.java`:

```java
package com.example.agentic.day15.langchain4j.config;

import com.example.agentic.day15.langchain4j.service.DisputePlannerAssistant;
import com.example.agentic.day15.langchain4j.service.StepReActAssistant;
import com.example.agentic.day15.langchain4j.tools.DisputeLookupTools;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AgentServiceConfig {

    @Bean
    public DisputePlannerAssistant disputePlannerAssistant(ChatModel chatModel) {
        // Planner gets ZERO tools — separation of planning vs execution!
        return AiServices.builder(DisputePlannerAssistant.class)
                .chatModel(chatModel)
                .build();
    }

    @Bean
    public StepReActAssistant stepReActAssistant(ChatModel chatModel, DisputeLookupTools tools) {
        return AiServices.builder(StepReActAssistant.class)
                .chatModel(chatModel)
                .tools(tools)
                .maxToolCallingRoundTrips(4)
                .hallucinatedToolNameStrategy(request -> ToolExecutionResultMessage.from(
                        request,
                        "ERROR: Unknown tool '" + request.name()
                                + "'. Use only getOrderDetails, checkCarrierStatus, evaluateRefundEligibility."))
                .build();
    }
}
```

### 5.8 Offline JUnit 5 Tests (Zero Ollama Required!)

`PlanValidatorTest.java`:

```java
package com.example.agentic.day15.springai;

import com.example.agentic.day15.springai.domain.AgentPlan;
import com.example.agentic.day15.springai.domain.PlanStep;
import com.example.agentic.day15.springai.planning.PlanJsonExtractor;
import com.example.agentic.day15.springai.planning.PlanValidationException;
import com.example.agentic.day15.springai.planning.PlanValidator;
import com.example.agentic.day15.springai.tools.InvestigationTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlanValidatorTest {

    private final PlanValidator validator =
            new PlanValidator(InvestigationTools.READ_ONLY_ALLOW_LIST, 5, false);

    @Test
    void sortsValidDagTopologically() {
        AgentPlan plan = new AgentPlan("Investigate ORD-1002", List.of(
                new PlanStep("S3", "Evaluate policy", "evaluateRefundEligibility", "ORD-1002", List.of("S1", "S2"), false),
                new PlanStep("S1", "Fetch order", "getOrderDetails", "ORD-1002", List.of(), false),
                new PlanStep("S2", "Fetch carrier", "checkCarrierStatus", "ORD-1002", List.of("S1"), false)
        ));

        List<PlanStep> sorted = validator.validateAndSort(plan);

        assertThat(sorted).extracting(PlanStep::stepId).containsExactly("S1", "S2", "S3");
    }

    @Test
    void rejectsCycleInDag() {
        AgentPlan cyclic = new AgentPlan("Bad plan", List.of(
                new PlanStep("S1", "A", "getOrderDetails", "ORD-1002", List.of("S2"), false),
                new PlanStep("S2", "B", "checkCarrierStatus", "ORD-1002", List.of("S1"), false)
        ));

        assertThatThrownBy(() -> validator.validateAndSort(cyclic))
                .isInstanceOf(PlanValidationException.class)
                .hasMessageContaining("cycle");
    }

    @Test
    void rejectsDisallowedAndMutatingTools() {
        AgentPlan disallowed = new AgentPlan("Evil", List.of(
                new PlanStep("S1", "Drop DB", "deleteCustomer", "CUST-1", List.of(), false)
        ));
        AgentPlan mutating = new AgentPlan("Write", List.of(
                new PlanStep("S1", "Force refund", "getOrderDetails", "ORD-1002", List.of(), true)
        ));

        assertThatThrownBy(() -> validator.validateAndSort(disallowed))
                .isInstanceOf(PlanValidationException.class)
                .hasMessageContaining("allow-list");
        assertThatThrownBy(() -> validator.validateAndSort(mutating))
                .isInstanceOf(PlanValidationException.class)
                .hasMessageContaining("mutating");
    }

    @Test
    void stripsQwenThinkTagsBeforeParsingJson() {
        String raw = """
                <think>
                First check order, then evaluate policy.
                </think>
                ```json
                {"goal":"Check ORD-1002","steps":[{"stepId":"S1","description":"Lookup","toolName":"getOrderDetails","inputHint":"ORD-1002","dependsOn":[],"mutating":false}]}
                ```
                """;
        AgentPlan parsed = PlanJsonExtractor.parse(raw, new ObjectMapper());
        assertThat(parsed.steps()).hasSize(1);
        assertThat(parsed.steps().get(0).toolName()).isEqualTo("getOrderDetails");
    }
}
```

`ReActAgentRunnerTest.java`:

```java
package com.example.agentic.day15.springai;

import com.example.agentic.day15.springai.domain.OrderRepository;
import com.example.agentic.day15.springai.runner.ReActAgentRunner;
import com.example.agentic.day15.springai.tools.InvestigationTools;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReActAgentRunnerTest {

    @Test
    void executesAllowedToolAndReturnsFinalAnswer() {
        ChatModel chatModel = mock(ChatModel.class);
        AssistantMessage toolCallMsg = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call-1", "function", "getOrderDetails", "{\"orderId\":\"ORD-1002\"}")))
                .build();
        ChatResponse first = new ChatResponse(List.of(new Generation(toolCallMsg)));
        ChatResponse second = new ChatResponse(List.of(
                new Generation(new AssistantMessage("ORD-1002 is DELIVERED for 18750.50 INR."))));

        when(chatModel.call(any(Prompt.class))).thenReturn(first, second);

        ReActAgentRunner runner = new ReActAgentRunner(
                chatModel, new InvestigationTools(new OrderRepository()), "qwen3:4b", 4);

        ReActAgentRunner.ReActResult result = runner.run(
                "S1", "Check ORD-1002", Set.of("getOrderDetails"));

        assertThat(result.stoppedByLimit()).isFalse();
        assertThat(result.iterations()).isEqualTo(2);
        assertThat(result.observations()).hasSize(1);
        assertThat(result.observations().get(0).success()).isTrue();
        assertThat(result.answer()).contains("18750.50");
    }

    @Test
    void blocksDisallowedToolWithoutExecutingIt() {
        ChatModel chatModel = mock(ChatModel.class);
        AssistantMessage evilCall = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call-x", "function", "issueRefundNow", "{\"orderId\":\"ORD-1002\"}")))
                .build();
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(evilCall))))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("Cannot run issueRefundNow.")))));

        ReActAgentRunner runner = new ReActAgentRunner(
                chatModel, new InvestigationTools(new OrderRepository()), "qwen3:4b", 4);

        ReActAgentRunner.ReActResult result = runner.run(
                "S1", "Check ORD-1002", Set.of("getOrderDetails"));

        assertThat(result.observations()).hasSize(1);
        assertThat(result.observations().get(0).success()).isFalse();
        assertThat(result.observations().get(0).errorCode()).isEqualTo("TOOL_NOT_ALLOWED");
    }

    @Test
    void abortsCleanlyWhenMaxIterationsReached() {
        ChatModel chatModel = mock(ChatModel.class);
        AssistantMessage loopCall = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call-loop", "function", "getOrderDetails", "{\"orderId\":\"ORD-1002\"}")))
                .build();
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(loopCall))));

        ReActAgentRunner runner = new ReActAgentRunner(
                chatModel, new InvestigationTools(new OrderRepository()), "qwen3:4b", 3);

        ReActAgentRunner.ReActResult result = runner.run(
                "S1", "Loop forever", Set.of("getOrderDetails"));

        assertThat(result.stoppedByLimit()).isTrue();
        assertThat(result.iterations()).isEqualTo(3);
        assertThat(result.answer()).startsWith("ABORTED:");
    }
}
```

`PlanAndExecuteServiceTest.java`:

```java
package com.example.agentic.day15.springai;

import com.example.agentic.day15.springai.domain.InvestigationReport;
import com.example.agentic.day15.springai.domain.OrderRepository;
import com.example.agentic.day15.springai.planning.PlanAndExecuteService;
import com.example.agentic.day15.springai.runner.ReActAgentRunner;
import com.example.agentic.day15.springai.tools.InvestigationTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlanAndExecuteServiceTest {

    @Test
    void replansOnceAfterRecoverableToolFailureAndStopsAtMaxReplans() {
        ChatModel plannerAndSynthModel = mock(ChatModel.class);
        String badPlanJson = """
                {"goal":"Check order","steps":[
                  {"stepId":"S1","description":"Try wrong ID","toolName":"getOrderDetails","inputHint":"ORD-9999","dependsOn":[],"mutating":false}
                ]}
                """;
        String recoveredPlanJson = """
                {"goal":"Check order","steps":[
                  {"stepId":"S2","description":"Check ORD-1002","toolName":"getOrderDetails","inputHint":"ORD-1002","dependsOn":[],"mutating":false}
                ]}
                """;
        when(plannerAndSynthModel.call(any(Prompt.class)))
                .thenReturn(textResponse(badPlanJson))
                .thenReturn(textResponse(recoveredPlanJson))
                .thenReturn(textResponse("Recovered and verified ORD-1002."));

        ChatModel stepModel = mock(ChatModel.class);
        AssistantMessage badCall = AssistantMessage.builder()
                .content("")
                .toolCalls(java.util.List.of(new AssistantMessage.ToolCall(
                        "c1", "function", "getOrderDetails", "{\"orderId\":\"ORD-9999\"}")))
                .build();
        AssistantMessage goodCall = AssistantMessage.builder()
                .content("")
                .toolCalls(java.util.List.of(new AssistantMessage.ToolCall(
                        "c2", "function", "getOrderDetails", "{\"orderId\":\"ORD-1002\"}")))
                .build();
        when(stepModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(java.util.List.of(new Generation(badCall))))
                .thenReturn(textResponse("Order ORD-9999 not found."))
                .thenReturn(new ChatResponse(java.util.List.of(new Generation(goodCall))))
                .thenReturn(textResponse("Order ORD-1002 delivered, 18750.50 INR."));

        ReActAgentRunner runner = new ReActAgentRunner(
                stepModel, new InvestigationTools(new OrderRepository()), "qwen3:4b", 4);
        PlanAndExecuteService service = new PlanAndExecuteService(
                plannerAndSynthModel, runner, new ObjectMapper(), "qwen3:4b", 5, 1);

        InvestigationReport report = service.investigate("Investigate customer order");

        assertThat(report.replansUsed()).isEqualTo(1);
        assertThat(report.stoppedByLimit()).isFalse();
        assertThat(report.observations()).hasSize(2);
        assertThat(report.observations().get(0).success()).isFalse();
        assertThat(report.observations().get(1).success()).isTrue();
        assertThat(report.finalSummary()).contains("ORD-1002");
    }

    private static ChatResponse textResponse(String text) {
        return new ChatResponse(java.util.List.of(new Generation(new AssistantMessage(text))));
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

### 6.1 Run Offline Unit Tests (No Ollama Needed)

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-15"
mvn -pl day15-spring-ai test
```

Expected: `Tests run: 8, Failures: 0, Errors: 0, Skipped: 0`.

### 6.2 Run Against Local Ollama (`qwen3:4b` or `llama3.2:3b`)

```powershell
# Terminal 1: verify Ollama is running
ollama list

# Terminal 2: start Spring AI module on :8081
cd "e:\Agentic AI Learning with code\30-day-course\code\day-15\day15-spring-ai"
mvn spring-boot:run
```

Invoke Plan-and-Execute from PowerShell using `curl.exe`:

```powershell
curl.exe -X POST http://localhost:8081/api/agent/investigate `
  -H "Content-Type: application/json" `
  -d "{\"goal\":\"Investigate order ORD-1002 delivery status and refund eligibility\"}"
```

Invoke direct ReAct loop:

```powershell
curl.exe -X POST http://localhost:8081/api/agent/react `
  -H "Content-Type: application/json" `
  -d "{\"goal\":\"Check ORD-1002 carrier status and refund eligibility\"}"
```

### Troubleshooting Table

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `PlanValidationException: No JSON object found` | Model emitted prose or truncated `<think>` output | Verify `temperature: 0.0`, raise `num-ctx` to `4096`, or switch `OLLAMA_MODEL=llama3.2:3b` |
| `PlanValidationException: Tool '...' is not in allow-list` | Hallucinated tool name in plan JSON | Strengthen allowed tool list in `PLANNER_SYSTEM_PROMPT`; trigger safe replan with error hint |
| `ABORTED: Reached maxIterations=5` | Model kept calling same read tool repeatedly | Preview Day 16: add `DuplicateCallDetector` and force synthesis prompt |
| `Read timed out` on CPU laptop | 3 sequential LLM calls exceeded HTTP read timeout | Pull `llama3.2:3b` or increase Ollama client timeout |

---

## 7. Interview Questions & Model Answers (12 Questions)

1. **Q: How do Router, ReAct, and Plan-and-Execute differ operationally?**  
   **A:** Router does 1 classification hop to pick a handler. ReAct loops dynamically (`Reason → Act → Observe`) for exploratory lookups where next steps depend on prior results. Plan-and-Execute asks a planner for a typed DAG upfront so Java can inspect, validate, authorize, and persist steps before execution.

2. **Q: Why combine Plan-and-Execute outside with ReAct inside?**  
   **A:** Planning gives upfront auditability, cycle checks, and cost predictability; bounded ReAct inside a single step handles minor adaptive retries (e.g., looking up an alternate tracking field) without forcing a full replan.

3. **Q: Why must `PlanValidator` verify `toolName` and `mutating` flags against a server-side registry instead of trusting the LLM JSON?**  
   **A:** A prompt-injected or hallucinating model can emit `deleteCustomer` or mark a refund write step as `mutating: false`. Server-side tool metadata is the single source of truth; the LLM's flags are untrusted hints only.

4. **Q: Which algorithm validates step dependency order, and what is its complexity?**  
   **A:** **Kahn's algorithm** (BFS topological sort using in-degrees), running in $O(V + E)$. If the sorted output contains fewer nodes than input steps, a dependency cycle exists and the plan is rejected before running any tool.

5. **Q: What does `internalToolExecutionEnabled(false)` do in Spring AI 1.1.8?**  
   **A:** It tells `OllamaChatModel` to stop after one round-trip and return the raw `AssistantMessage.ToolCall` list instead of invoking `DefaultToolCallingManager` automatically — giving your Java loop full control over allow-lists, checkpoints, duplicate detection, and approvals.

6. **Q: Why does the planner bean in LangChain4j `AgentServiceConfig` get ZERO tools?**  
   **A:** **Least privilege & separation of concerns.** A planner only decomposes work into JSON `PlanStep`s; depriving it of tools guarantees a prompt injection during planning cannot trigger side effects directly.

7. **Q: What is Observation Memory and why not just dump full tool JSON into chat history?**  
   **A:** Full payloads quickly overflow small `num_ctx` windows (4096 tokens), cause "lost in the middle" attention decay, and slow CPU inference. Observation memory stores compact structured summaries for the LLM while retaining full raw payloads outside the prompt for Java auditing.

8. **Q: When should an agent NOT replan after a step failure?**  
   **A:** Never replan on `SecurityException`, authorization failures, policy denials (`MANAGER_APPROVAL_REQUIRED`), non-idempotent write ambiguity, or `BudgetExceededException`. Replanning only applies to recoverable read/input mistakes, capped strictly by `maxReplans`.

9. **Q: How do you avoid repeating already-completed steps when replanning?**  
   **A:** Track completed `(toolName, canonicalInput)` keys (or durable step checkpoints — Day 16!) and pass compact prior observations to the planner with an explicit instruction to omit completed work, plus skip duplicate keys in Java.

10. **Q: Why do local `qwen3:4b` plans occasionally fail Jackson parsing even at `temperature: 0.0`?**  
    **A:** Reasoning models emit `<think>...</think>` blocks or markdown code fences (```` ```json ... ``` ````) around JSON. `PlanJsonExtractor` strips those deterministically before calling `ObjectMapper.readValue`.

11. **Q: How would you parallelize independent branches in `PlanValidator`'s DAG?**  
    **A:** Instead of returning a flat list, group nodes from Kahn's queue into **levels (waves)** where every node in wave $k$ has all dependencies satisfied by waves $< k$. Execute wave $k$ concurrently (Day 24 covers thread pools, timeouts, and Java 21 virtual threads!).

12. **Q: What is the main flaw of Day 15's in-memory `completedToolHints` if the JVM crashes mid-plan?**  
    **A:** Everything in RAM is lost — restarting replays the entire plan, risking duplicate side effects if mutating tools exist. Day 16 fixes this with **persistent JDBC checkpoints (`agent_runs`, `agent_checkpoints`)** and an explicit state machine.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30–40 min)*: Add a Deterministic Front-Door Router
Add a `QueryRouter` in `day15-spring-ai` that inspects incoming requests: if the question asks a general return-window policy question without an `ORD-` ID, answer deterministically from constants (`RETURN_WINDOW_DAYS = 14`, `APPROVAL_THRESHOLD = 10000.00 INR`) **with zero LLM calls**; otherwise delegate to `PlanAndExecuteService`.
- **Acceptance Criteria:**
  - Unit test confirms policy FAQ takes `0` calls to `ChatModel`.
  - Requests referencing `ORD-1002` route to `PlanAndExecuteService`.

### Assignment 2 — Core *(45–60 min)*: Parallel-Ready Wave Grouping
Extend `PlanValidator` with `List<List<PlanStep>> groupIntoWaves(AgentPlan plan)` returning dependency-free waves from Kahn's algorithm.
- **Acceptance Criteria:**
  - `S1 (none), S2 (none), S3 (S1,S2)` produces Wave 0 = `[S1, S2]`, Wave 1 = `[S3]`.
  - Cyclic and missing-dependency plans still throw `PlanValidationException`.

### Assignment 3 — Architect Stretch *(60–75 min)*: Full Server-Side Tool Registry & Strict Step Tool Binding
Replace `InvestigationTools.READ_ONLY_ALLOW_LIST` with a `ToolDescriptor(String name, boolean mutating, Set<String> requiredRoles, String schemaVersion)` map. Reject plans where the model tries to execute `checkCarrierStatus` inside a step whose validated `PlanStep.toolName` was `getOrderDetails`.
- **Acceptance Criteria:**
  - Unit test proves `ReActAgentRunner` blocks a step from calling a tool different from its approved `PlanStep.toolName`, even if both tools are in the global read-only set.

### Self-Check Rubric
- [ ] I can compare Router vs ReAct vs Plan-and-Execute on latency, determinism, and safety.
- [ ] I verified all 8 offline JUnit 5 tests pass via `mvn -pl day15-spring-ai test`.
- [ ] I understand why Kahn's algorithm + allow-list validation run BEFORE the first tool executes.
- [ ] I completed at least Assignment 1.

---

## 9. Day 15 Cheat Sheet & What's Next

```text
Patterns:      Router (1 hop) · ReAct (adaptive loop) · Plan-and-Execute (inspectable DAG)
Golden Rule:   LLM proposes AgentPlan JSON; Java validates allow-list, mutating flags & Kahn DAG order.
Spring AI:     internalToolExecutionEnabled(false) + inspect ToolCalls -> ToolCallingManager.executeToolCalls()
LangChain4j:   Planner AiService (0 tools!) + Step Executor (.maxToolCallingRoundTrips + hallucinatedToolNameStrategy)
Memory Rule:   Store compact StepObservation summaries for LLM; keep raw records in backend store.
Failure Rule:  Cap maxIterations AND maxReplans. Never replan on security/auth/budget errors.
```

**Coming up on Day 16:** *Explicit Loop Control, Multi-Dimensional Budgets, Duplicate-Call Loop Detection, Persistent JDBC Checkpoints & Crash Recovery (`resume-from-checkpoint`).*
