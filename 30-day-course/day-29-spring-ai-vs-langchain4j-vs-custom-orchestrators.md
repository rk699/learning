# Day 29 — Spring AI vs LangChain4j vs Custom Java Orchestrators

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 29 of 30 |
| **Estimated Study Time** | 2.5–3.5 hours (decision rubric + 3 hexagonal adapters + ADR + migration playbooks) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Spring RestClient` · `Ollama (qwen3:4b)` |
| **Deliverable** | A Principal-Architect **weighted decision rubric**, **Hexagonal `AgentGatewayPort`** with **3 interchangeable adapters** (Spring AI, LangChain4j, Custom `RestClient`), shared **offline contract test suite**, copy-paste **ADR-014**, and **3 migration playbooks** |
| **Navigation** | [← Day 28 — Docker, Ollama & Kubernetes Sizing](./day-28-docker-ollama-containers-kubernetes-sizing.md) · [Course Index](./README.md) · [Day 30 — Capstone & System-Design Interview →](./day-30-capstone-production-readiness-and-system-design-interview.md) |

---

## Learning Objectives

By the end of Day 29, you will be able to:

1. Evaluate **Spring AI 1.1.8**, **LangChain4j 1.25.0-beta35**, and a **Minimal Custom `RestClient` Orchestrator** using an objective, weighted engineering rubric instead of hype.
2. Explain the deep **runtime & abstraction trade-offs** (advisor chain vs dynamic proxy, Boot 3 → Boot 4 upgrade velocity, non-Spring portability, MCP maturity, auditability, and exit cost).
3. Isolate **100% of your business domain** from every AI SDK using a **Hexagonal Port/Adapter** (`AgentGatewayPort`) validated by a single shared contract test suite.
4. Author a crisp, board-ready **Architecture Decision Record (ADR)** documenting drivers, scores, rejected alternatives, consequences, and exit triggers.
5. Execute **zero-downtime Strangler Fig migrations** between any pair of the three approaches.

---

## 1. Core Concepts

### 1.1 Three Valid Production Choices

There is no universal "best" Java AI framework. Principal architects pick between three distinct points on the **abstraction vs control** spectrum:

| Dimension | (A) Spring AI `1.1.8` | (B) LangChain4j `1.25.0-beta35` | (C) Custom `RestClient` Orchestrator |
| :--- | :--- | :--- | :--- |
| **Design Philosophy** | Spring-idiomatic fluent API (`ChatClient`), `Advisor` middleware, Spring Boot auto-config | Framework-agnostic Java-first toolkit + declarative `@AiService` dynamic proxies | Zero AI framework; pure HTTP/JSON + explicit `for` loop in ~180–300 LOC |
| **Best Team Fit** | Spring Boot shops standardizing on Spring Security, Actuator, Micrometer & Spring Boot 4 | Polyglot JVM teams (Spring + Quarkus + Micronaut + plain CLI/batch) or teams wanting rich built-in RAG/memory primitives | High-control fintech/defense cores needing minimal CVEs, full wire transparency, or exotic protocols |
| **Tool-Loop Control** | `ToolCallingManager` internal loop by default; opt into explicit loop via `internalToolExecutionEnabled(false)` | Declarative `.maxToolCallingRoundTrips(n)` + `.hallucinatedToolNameStrategy(...)` right on builder | 100% explicit `for (int step = 0; step < maxSteps; step++)` — impossible to hide behavior |
| **Cross-Cutting Hooks** | Powerful ordered `CallAdvisor` / `StreamAdvisor` pipeline (can mutate prompts/responses) | `ChatModelListener` (`onRequest`/`onResponse`/`onError` via `context.attributes()`) — observational | Direct Java decorators / Resilience4j / Micrometer wrapping `RestClient` |
| **Non-Spring Usage** | Weak — tightly aligned with Spring Boot & Spring Core conventions | Excellent — plain `AiServices.builder()` works in any JVM app, Quarkus, or Micronaut | Excellent — works with JDK `HttpClient`, `RestClient`, or OkHttp anywhere |
| **MCP Maturity** | Official Spring AI MCP starters (`webmvc`, `client`) co-developed with Spring team | Mature `langchain4j-mcp` (`DefaultMcpClient`, `StreamableHttpMcpTransport`, `McpToolProvider`) | You must implement JSON-RPC 2.0 + SSE/Streamable HTTP framing yourself (higher effort!) |
| **Spring Boot 3 → 4 Velocity** | Highest alignment — Spring AI tracks Spring Boot releases closely | Independent release cadence (often faster features, occasionally lags Boot major bumps; verify beta starters!) | Highest stability — only `RestClient` + Jackson to upgrade |
| **Debugging Transparency** | Medium (advisor + converter + tool manager layers) | Medium (`DefaultAiServices` JDK proxy stack traces) | **Maximum** — step through raw JSON payload in debugger on line 42 |
| **Dependency / CVE Surface** | Larger (Spring AI BOM + Spring deps) | Larger (`beta` starter velocity needs pinning & SCA scans!) | **Tiny** — almost zero extra transitive JARs |
| **Migration Exit Cost** | Medium-high *unless* wrapped in `AgentGatewayPort` | Medium-high *unless* wrapped in `AgentGatewayPort` | Low — easy to replace or keep |

### 1.2 Weighted Scoring Rubric (1–5 Scale, Total Weight = 100%)

Score each criterion `1` (weak) to `5` (excellent) **only after setting weights for your actual organization**. Never blindly reuse someone else's weights!

| # | Criterion | Base Weight | Spring AI `1.1.8` | LangChain4j `1.25.0-beta35` | Custom `RestClient` |
| :---: | :--- | :---: | :---: | :---: | :---: |
| 1 | Spring ecosystem integration (Boot, Actuator, Security) | 18% | **5** (`0.90`) | 3 (`0.54`) | 4 (`0.72`) |
| 2 | Non-Spring JVM portability (Quarkus / Micronaut / CLI) | 10% | 2 (`0.20`) | **5** (`0.50`) | **5** (`0.50`) |
| 3 | Interceptor / advisor depth (`CallAdvisor` vs Listener) | 10% | **5** (`0.50`) | 3 (`0.30`) | 4 (`0.40`) |
| 4 | Built-in RAG / Memory / Agent DX velocity | 14% | **4** (`0.56`) | **5** (`0.70`) | 2 (`0.28`) |
| 5 | MCP server/client maturity out of box | 8% | **4** (`0.32`) | **4** (`0.32`) | 1 (`0.08`) |
| 6 | Wire-level debugging transparency | 10% | 3 (`0.30`) | 3 (`0.30`) | **5** (`0.50`) |
| 7 | Release stability & API predictability (non-beta risk) | 10% | **4** (`0.40`) | 3 (`0.30`) | **5** (`0.50`) |
| 8 | Boot 3 → 4 upgrade velocity | 8% | **5** (`0.40`) | 3 (`0.24`) | **5** (`0.40`) |
| 9 | Dependency & CVE surface minimization | 6% | 3 (`0.18`) | 3 (`0.18`) | **5** (`0.30`) |
| 10 | Exit / swap cost (when isolated behind port) | 6% | **4** (`0.24`) | **4** (`0.24`) | **5** (`0.30`) |
| | **Weighted Total (out of 5.00)** | **100%** | **`4.00`** | **`3.62`** | **`3.98`** |

Now watch how **changing only weights** flips the winner across 3 real org profiles:

| Org Profile | Dominant Weights | Winner | Why |
| :--- | :--- | :--- | :--- |
| **Regulated Spring Bank** | Spring ecosystem (25%), Boot 3→4 (15%), GA stability (15%), Advisors (15%) | **Spring AI `1.1.8`** | Unified Micrometer/Security/MCP + aligned Spring Boot upgrade lifecycle |
| **Polyglot SaaS Startup** (Spring + Quarkus + fast RAG experiments) | Portability (25%), DX velocity (25%), MCP (10%) | **LangChain4j `1.25.0-beta35`** | One library across Quarkus/Spring/CLI + expressive `@AiService` + rich RAG builders |
| **Low-Dependency Fintech Core** (refund execution engine, zero surprises) | Debugging transparency (25%), CVE/dependency minimal (20%), Stability (20%), zero hidden loops | **Custom `RestClient`** | 200 LOC audited like any payment client; zero framework magic on money paths! |

### 1.3 When NOT to Build a Custom Orchestrator

Do **not** write your own orchestrator if you need:
- Native **MCP server/client** protocol compliance across multiple transports (Streamable HTTP, stdio, OAuth).
- Rapid prototyping across **5+ vector stores**, document parsers, rerankers, and streaming SSE adapters.
- A team of 40 Spring developers who already understand `ChatClient` and `Advisor` conventions — re-inventing provider HTTP DTOs adds maintenance tax with zero business edge.

> **Hybrid Sweet Spot (Often the Smartest Choice):** Use **Spring AI or LangChain4j** for RAG ingestion, MCP clients, and read-only copilots — and isolate the **critical money-moving / compliance decision loop** behind a tiny explicit adapter or `AgentGatewayPort` where every line is auditable.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Execution Path Differences on a Single Tool-Calling Request

| Stage | Spring AI `1.1.8` | LangChain4j `1.25.0-beta35` | Custom `RestClient` |
| :--- | :--- | :--- | :--- |
| **Entry Point** | Fluent `ChatClient.prompt()...call()` | JDK Dynamic Proxy (`Proxy.newProxyInstance`) generated for `@AiService` interface | Plain Java method call `execute(AgentCommand)` |
| **Middleware Chain** | Ordered `CallAdvisor` chain wraps *before/after* prompt & response (can mutate both!) | `ChatModelListener` fires per HTTP call *inside* `ChatModel` (best for telemetry/latency, not mutating tool loops) | Standard Java wrapper / Decorator (`AuditDecorator`, `ResilienceDecorator`) |
| **Tool Schema Source** | `ToolCallbacks` reflects `@Tool` / `@ToolParam` + `-parameters` bytecode | `ToolSpecifications` reflects `@Tool` / `@P` | Explicit `List<ToolDefinition>` JSON schema map/records |
| **Tool Execution Loop** | `DefaultToolCallingManager` executes callbacks inside `ChatModel` unless `internalToolExecutionEnabled(false)` | `DefaultAiServices` runs loop capped by `.maxToolCallingRoundTrips(n)` | Explicit `for (int i = 0; i < cmd.maxRoundTrips(); i++)` |
| **Unknown Tool Recovery** | Returns tool error message or throws depending on `ToolExecutionExceptionProcessor` | Invokes `.hallucinatedToolNameStrategy(...)` lambda | `ToolHandler handler = registry.find(name)` — explicit deny & audit log! |
| **Wire Serialization** | `OllamaApi` DTOs → Jackson → `RestClient` / `WebClient` | `OllamaClient` DTOs → Jackson → JDK `HttpClient` | Your own Java `record` DTOs → Jackson → Spring `RestClient` |

### 2.2 The Real Secret to Zero Lock-In: Hexagonal Isolation

Frameworks become expensive **only** when their annotations and classes bleed into your domain package:
- BAD: `com.acme.refund.domain.RefundCase` imports `org.springframework.ai.document.Document` or `dev.langchain4j.agent.tool.Tool`.
- GOOD: `domain/` imports **only** `java.*` (`record`, `BigDecimal`, `Instant`, `List`, `Map`). All AI SDKs live exclusively inside replaceable `adapter-*` Maven modules implementing `AgentGatewayPort`.

---

## 3. Real-World Enterprise Examples

### Example 1: Global Retail Group (Standardizing 18 Microservices on Spring AI)
- **Context:** 18 Spring Boot 3.5 services already use Spring Security OAuth2, Micrometer Tracing, and Spring Cloud Gateway.
- **Decision:** Spring AI `1.1.8` behind `AgentGatewayPort`, with a Boot 4 upgrade pilot scheduled in Q4. One shared internal starter publishes corporate PII redaction + audit `CallAdvisor` beans.

### Example 2: Multi-Runtime Insurance Tech (LangChain4j Across Quarkus + Spring)
- **Context:** Claims API runs on Quarkus; back-office underwriting batch runs on Spring Boot.
- **Decision:** LangChain4j `1.25.0-beta35` core services shared as a pure-Java Maven module (`underwriting-ai-core`), avoiding duplicate prompt/RAG/memory code across runtimes. Starters pinned strictly and scanned by OWASP Dependency-Check on every build.

### Example 3: Payment Processor Core (Custom `RestClient` Behind `AgentGatewayPort`)
- **Context:** Dispute triage service must pass PCI-DSS/SOC 2 code reviews with minimal external attack surface and prove exact wire payloads sent to local Ollama.
- **Decision:** ~190-line `CustomRestClientAgentGatewayAdapter` with zero AI framework JARs, explicit allow-listed `DomainToolRegistry`, deterministic `BigDecimal` ledger verification, and Day 27 golden evaluation tests.

---

## 4. Architecture

### 4.1 Hexagonal Port/Adapter Isolation

```mermaid
flowchart TB
    API["REST Controller / Use Case (RefundOrchestrator)"] --> PORT["Domain Port: AgentGatewayPort (Pure Java 17)"]
    DOMAIN["Pure Domain (AgentCommand, AgentReply, ToolCallTrace, DomainToolRegistry)"] --- PORT

    PORT -.->|"Module: day29-adapter-spring-ai"| SAI["SpringAiAgentGatewayAdapter (Spring AI 1.1.8)"]
    PORT -.->|"Module: day29-adapter-langchain4j"| LC4J["LangChain4jAgentGatewayAdapter (LangChain4j 1.25.0-beta35)"]
    PORT -.->|"Module: day29-adapter-custom"| CUST["CustomRestClientAgentGatewayAdapter (Spring RestClient + Jackson)"]

    SAI --> OLLAMA["Ollama :11434 (/api/chat)"]
    LC4J --> OLLAMA
    CUST --> OLLAMA
```

### 4.2 Strangler Fig Migration Flow (Zero Downtime)

```mermaid
flowchart LR
    REQ["Incoming Request"] --> ROUTER["Shadow / Canary Feature Flag (Tenant or %)"]
    ROUTER -->|"90% primary"| OLD["Old Adapter (e.g., SpringAiAdapter)"]
    ROUTER -->|"10% canary"| NEW["New Adapter (e.g., LangChain4jAdapter)"]
    OLD -.->|"Async shadow diff"| EVAL["Day 27 Metric Comparator (Tool F1, ExactMatch, Latency)"]
    NEW -.->|"Async shadow diff"| EVAL
```

### 4.3 Multi-Module Layout

```text
day-29-hexagonal/
├── day29-domain/                    (ZERO Spring AI / LangChain4j imports!)
│   └── com/course/day29/domain/
│       ├── AgentCommand.java
│       ├── AgentReply.java
│       ├── AgentUsage.java
│       ├── ToolCallTrace.java
│       ├── DomainTool.java
│       ├── DomainToolRegistry.java
│       └── AgentGatewayPort.java
├── day29-adapter-spring-ai/         (Spring AI 1.1.8 ONLY)
├── day29-adapter-langchain4j/       (LangChain4j 1.25.0-beta35 ONLY)
├── day29-adapter-custom/            (Spring RestClient + Jackson ONLY)
└── day29-domain/src/test/           (Shared AgentGatewayContractTest!)
```

---

## 5. Complete Runnable Code

### 5.1 Pure Domain Port (`day29-domain` — Zero Framework Leakage)

#### `AgentCommand.java`

```java
package com.course.day29.domain;

import java.util.Set;

public record AgentCommand(
        String correlationId,
        String systemPolicy,
        String userPrompt,
        String modelName,
        int maxRoundTrips,
        Set<String> allowedToolNames
) {
    public AgentCommand {
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new IllegalArgumentException("userPrompt must not be blank");
        }
        if (maxRoundTrips < 1 || maxRoundTrips > 10) {
            throw new IllegalArgumentException("maxRoundTrips must be in [1, 10]");
        }
        allowedToolNames = allowedToolNames == null ? Set.of() : Set.copyOf(allowedToolNames);
    }
}
```

#### `AgentUsage.java` & `ToolCallTrace.java` & `AgentReply.java`

```java
package com.course.day29.domain;

public record AgentUsage(int promptTokens, int completionTokens) {
    public int totalTokens() {
        return promptTokens + completionTokens;
    }

    public AgentUsage plus(AgentUsage other) {
        return new AgentUsage(
                this.promptTokens + other.promptTokens,
                this.completionTokens + other.completionTokens);
    }
}
```

```java
package com.course.day29.domain;

public record ToolCallTrace(String toolName, String argumentsJson, String resultJson, boolean rejected) {
}
```

```java
package com.course.day29.domain;

import java.util.List;

public record AgentReply(
        String adapterName,
        String content,
        List<ToolCallTrace> toolTraces,
        AgentUsage usage,
        int roundTripsExecuted,
        boolean stoppedByBudget
) {
    public AgentReply {
        toolTraces = toolTraces == null ? List.of() : List.copyOf(toolTraces);
    }
}
```

#### `DomainTool.java` & `DomainToolRegistry.java`

```java
package com.course.day29.domain;

import java.util.function.Function;

public record DomainTool(
        String name,
        String description,
        String parametersJsonSchema,
        Function<String, String> executor
) {
}
```

```java
package com.course.day29.domain;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class DomainToolRegistry {

    private final Map<String, DomainTool> toolsByName = new LinkedHashMap<>();

    public DomainToolRegistry(Collection<DomainTool> tools) {
        for (DomainTool tool : tools) {
            if (toolsByName.containsKey(tool.name())) {
                throw new IllegalArgumentException("Duplicate tool name: " + tool.name());
            }
            toolsByName.put(tool.name(), tool);
        }
    }

    public Optional<DomainTool> findAllowed(String name, Set<String> allowList) {
        if (!allowList.contains(name)) {
            return Optional.empty();
        }
        return Optional.ofNullable(toolsByName.get(name));
    }

    public List<DomainTool> allowedTools(Set<String> allowList) {
        return toolsByName.values().stream()
                .filter(t -> allowList.contains(t.name()))
                .toList();
    }
}
```

#### `AgentGatewayPort.java`

```java
package com.course.day29.domain;

public interface AgentGatewayPort {
    String adapterName();

    AgentReply execute(AgentCommand command);
}
```

### 5.2 Adapter A — Spring AI `1.1.8` (`day29-adapter-spring-ai`)

```java
package com.course.day29.adapters.springai;

import com.course.day29.domain.AgentCommand;
import com.course.day29.domain.AgentGatewayPort;
import com.course.day29.domain.AgentReply;
import com.course.day29.domain.AgentUsage;
import com.course.day29.domain.DomainTool;
import com.course.day29.domain.DomainToolRegistry;
import com.course.day29.domain.ToolCallTrace;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.Ordered;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Adapter A: wraps Spring AI 1.1.8 ChatClient + CallAdvisor + dynamic ToolCallbacks
 * behind the framework-agnostic AgentGatewayPort.
 */
public class SpringAiAgentGatewayAdapter implements AgentGatewayPort {

    private final ChatClient.Builder chatClientBuilder;
    private final DomainToolRegistry toolRegistry;

    public SpringAiAgentGatewayAdapter(ChatClient.Builder chatClientBuilder, DomainToolRegistry toolRegistry) {
        this.chatClientBuilder = chatClientBuilder;
        this.toolRegistry = toolRegistry;
    }

    @Override
    public String adapterName() {
        return "spring-ai-1.1.8";
    }

    @Override
    public AgentReply execute(AgentCommand command) {
        List<ToolCallTrace> traces = new CopyOnWriteArrayList<>();
        List<AgentUsage> usages = new ArrayList<>();

        CallAdvisor telemetryAdvisor = new CallAdvisor() {
            @Override
            public String getName() {
                return "GatewayUsageAdvisor";
            }

            @Override
            public int getOrder() {
                return Ordered.LOWEST_PRECEDENCE - 10;
            }

            @Override
            public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
                ChatClientResponse response = chain.nextCall(request);
                ChatResponse raw = response != null ? response.chatResponse() : null;
                if (raw != null && raw.getMetadata() != null && raw.getMetadata().getUsage() != null) {
                    Usage usage = raw.getMetadata().getUsage();
                    int in = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
                    int out = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
                    usages.add(new AgentUsage(in, out));
                }
                return response;
            }
        };

        List<ToolCallback> callbacks = toolRegistry.allowedTools(command.allowedToolNames()).stream()
                .map(tool -> toToolCallback(tool, command, traces))
                .toList();

        ChatClient client = chatClientBuilder.clone()
                .defaultAdvisors(telemetryAdvisor)
                .build();

        String content = client.prompt()
                .system(command.systemPolicy())
                .user(command.userPrompt())
                .options(OllamaChatOptions.builder()
                        .model(command.modelName())
                        .temperature(0.0)
                        .numCtx(4096)
                        .build())
                .toolCallbacks(callbacks)
                .call()
                .content();

        AgentUsage total = usages.stream().reduce(new AgentUsage(0, 0), AgentUsage::plus);
        int rounds = Math.max(1, usages.size());
        return new AgentReply(adapterName(), content == null ? "" : content, traces, total, rounds, false);
    }

    private ToolCallback toToolCallback(DomainTool tool, AgentCommand command, List<ToolCallTrace> traces) {
        ToolDefinition definition = ToolDefinition.builder()
                .name(tool.name())
                .description(tool.description())
                .inputSchema(tool.parametersJsonSchema())
                .build();

        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String toolInput) {
                if (traces.size() >= command.maxRoundTrips()) {
                    String denial = "{\"error\":\"MAX_ROUND_TRIPS_EXCEEDED\"}";
                    traces.add(new ToolCallTrace(tool.name(), toolInput, denial, true));
                    return denial;
                }
                String result = tool.executor().apply(toolInput);
                traces.add(new ToolCallTrace(tool.name(), toolInput, result, false));
                return result;
            }
        };
    }
}
```

### 5.3 Adapter B — LangChain4j `1.25.0-beta35` (`day29-adapter-langchain4j`)

```java
package com.course.day29.adapters.langchain4j;

import com.course.day29.domain.AgentCommand;
import com.course.day29.domain.AgentGatewayPort;
import com.course.day29.domain.AgentReply;
import com.course.day29.domain.AgentUsage;
import com.course.day29.domain.DomainTool;
import com.course.day29.domain.DomainToolRegistry;
import com.course.day29.domain.ToolCallTrace;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.tool.ToolExecutor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adapter B: wraps LangChain4j 1.25.0-beta35 AiServices with explicit
 * maxToolCallingRoundTrips and hallucinatedToolNameStrategy behind AgentGatewayPort.
 */
public class LangChain4jAgentGatewayAdapter implements AgentGatewayPort {

    interface DynamicGatewayAssistant {
        Result<String> answer(String userPrompt);
    }

    private final ChatModel chatModel;
    private final DomainToolRegistry toolRegistry;

    public LangChain4jAgentGatewayAdapter(ChatModel chatModel, DomainToolRegistry toolRegistry) {
        this.chatModel = chatModel;
        this.toolRegistry = toolRegistry;
    }

    @Override
    public String adapterName() {
        return "langchain4j-1.25.0-beta35";
    }

    @Override
    public AgentReply execute(AgentCommand command) {
        List<ToolCallTrace> traces = new ArrayList<>();
        Map<ToolSpecification, ToolExecutor> toolMap = new LinkedHashMap<>();

        for (DomainTool domainTool : toolRegistry.allowedTools(command.allowedToolNames())) {
            ToolSpecification spec = ToolSpecification.builder()
                    .name(domainTool.name())
                    .description(domainTool.description())
                    .parameters(JsonObjectSchema.builder()
                            .addStringProperty("payload", "JSON input arguments for " + domainTool.name())
                            .build())
                    .build();

            ToolExecutor executor = (request, memoryId) -> {
                String result = domainTool.executor().apply(request.arguments());
                traces.add(new ToolCallTrace(request.name(), request.arguments(), result, false));
                return result;
            };
            toolMap.put(spec, executor);
        }

        DynamicGatewayAssistant assistant = AiServices.builder(DynamicGatewayAssistant.class)
                .chatModel(chatModel)
                .systemMessageProvider(id -> command.systemPolicy())
                .tools(toolMap)
                .maxToolCallingRoundTrips(command.maxRoundTrips())
                .hallucinatedToolNameStrategy((ToolExecutionRequest req) -> {
                    String denial = "{\"error\":\"TOOL_NOT_ALLOWED\",\"tool\":\"" + req.name() + "\"}";
                    traces.add(new ToolCallTrace(req.name(), req.arguments(), denial, true));
                    return ToolExecutionResultMessage.from(req, denial);
                })
                .build();

        Result<String> result = assistant.answer(command.userPrompt());
        TokenUsage usage = result.tokenUsage();
        AgentUsage agentUsage = new AgentUsage(
                usage != null && usage.inputTokenCount() != null ? usage.inputTokenCount() : 0,
                usage != null && usage.outputTokenCount() != null ? usage.outputTokenCount() : 0
        );
        int rounds = Math.max(1, result.toolExecutions().size() + 1);
        return new AgentReply(adapterName(), result.content(), traces, agentUsage, rounds, false);
    }
}
```

### 5.4 Adapter C — Minimal Custom `RestClient` Orchestrator (`day29-adapter-custom`)

> Notice how clean, auditable, and zero-magic this is — ~150 lines of plain Java calling Ollama's `POST /api/chat` directly with an explicit bounded loop and strict allow-list check!

```java
package com.course.day29.adapters.custom;

import com.course.day29.domain.AgentCommand;
import com.course.day29.domain.AgentGatewayPort;
import com.course.day29.domain.AgentReply;
import com.course.day29.domain.AgentUsage;
import com.course.day29.domain.DomainTool;
import com.course.day29.domain.DomainToolRegistry;
import com.course.day29.domain.ToolCallTrace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Adapter C: zero-AI-framework orchestrator using Spring RestClient + Jackson.
 * Every token, wire field, round-trip cap, and tool authorization check is visible in plain Java.
 */
public class CustomRestClientAgentGatewayAdapter implements AgentGatewayPort {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final DomainToolRegistry toolRegistry;

    public CustomRestClientAgentGatewayAdapter(
            RestClient restClient,
            ObjectMapper objectMapper,
            DomainToolRegistry toolRegistry
    ) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.toolRegistry = toolRegistry;
    }

    @Override
    public String adapterName() {
        return "custom-restclient";
    }

    @Override
    public AgentReply execute(AgentCommand command) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", command.systemPolicy()));
        messages.add(Map.of("role", "user", "content", command.userPrompt()));

        List<Map<String, Object>> toolsPayload = buildToolsPayload(command);
        List<ToolCallTrace> traces = new ArrayList<>();
        AgentUsage totalUsage = new AgentUsage(0, 0);

        for (int round = 1; round <= command.maxRoundTrips(); round++) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", command.modelName());
            body.put("stream", false);
            body.put("messages", messages);
            body.put("options", Map.of("temperature", 0.0, "num_ctx", 4096));
            if (!toolsPayload.isEmpty()) {
                body.put("tools", toolsPayload);
            }

            String rawResponse = restClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = parseJson(rawResponse);
            totalUsage = totalUsage.plus(new AgentUsage(
                    root.path("prompt_eval_count").asInt(0),
                    root.path("eval_count").asInt(0)
            ));

            JsonNode message = root.path("message");
            JsonNode toolCalls = message.path("tool_calls");
            if (!toolCalls.isArray() || toolCalls.isEmpty()) {
                String content = message.path("content").asText("");
                return new AgentReply(adapterName(), content, traces, totalUsage, round, false);
            }

            messages.add(objectMapper.convertValue(message, Map.class));
            for (JsonNode call : toolCalls) {
                String toolName = call.path("function").path("name").asText("");
                String argsJson = call.path("function").path("arguments").toString();

                Optional<DomainTool> allowed = toolRegistry.findAllowed(toolName, command.allowedToolNames());
                String resultJson;
                boolean rejected;
                if (allowed.isEmpty()) {
                    resultJson = "{\"error\":\"TOOL_NOT_ALLOWED\",\"tool\":\"" + escapeJson(toolName) + "\"}";
                    rejected = true;
                } else {
                    resultJson = allowed.get().executor().apply(argsJson);
                    rejected = false;
                }
                traces.add(new ToolCallTrace(toolName, argsJson, resultJson, rejected));
                messages.add(Map.of("role", "tool", "content", resultJson));
            }
        }

        return new AgentReply(
                adapterName(),
                "STOPPED: maxRoundTrips budget exhausted before final answer.",
                traces,
                totalUsage,
                command.maxRoundTrips(),
                true
        );
    }

    private List<Map<String, Object>> buildToolsPayload(AgentCommand command) {
        List<Map<String, Object>> payload = new ArrayList<>();
        for (DomainTool tool : toolRegistry.allowedTools(command.allowedToolNames())) {
            payload.add(Map.of(
                    "type", "function",
                    "function", Map.of(
                            "name", tool.name(),
                            "description", tool.description(),
                            "parameters", parseJson(tool.parametersJsonSchema())
                    )
            ));
        }
        return payload;
    }

    private JsonNode parseJson(String raw) {
        try {
            return objectMapper.readTree(raw == null ? "{}" : raw);
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid JSON payload in custom orchestrator", ex);
        }
    }

    private static String escapeJson(String raw) {
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
```

### 5.5 Shared Offline Contract Test (`CustomRestClientAdapterContractTest.java`)

Using Spring's `MockRestServiceServer` lets us test the **entire custom orchestrator wire loop** (`tool_call` → rejected unauthorized tool → final reply → max-round-trip cap) 100% offline!

```java
package com.course.day29.adapters.custom;

import com.course.day29.domain.AgentCommand;
import com.course.day29.domain.AgentReply;
import com.course.day29.domain.DomainTool;
import com.course.day29.domain.DomainToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CustomRestClientAdapterContractTest {

    @Test
    void executesAllowedToolRejectsForbiddenToolAndSumsTokens() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:11434");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        DomainToolRegistry registry = new DomainToolRegistry(List.of(
                new DomainTool(
                        "getOrder",
                        "Fetch order details",
                        "{\"type\":\"object\",\"properties\":{\"orderId\":{\"type\":\"string\"}}}",
                        args -> "{\"orderId\":\"ORD-1002\",\"amount\":\"149.50\"}"
                ),
                new DomainTool(
                        "issueRefund",
                        "Dangerous refund writer",
                        "{\"type\":\"object\"}",
                        args -> {
                            throw new AssertionError("Forbidden tool MUST NOT execute");
                        }
                )
        ));

        String round1 = """
                {
                  "prompt_eval_count": 300,
                  "eval_count": 40,
                  "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                      {"function": {"name": "getOrder", "arguments": {"orderId": "ORD-1002"}}},
                      {"function": {"name": "issueRefund", "arguments": {"orderId": "ORD-1002"}}}
                    ]
                  }
                }
                """;
        String round2 = """
                {
                  "prompt_eval_count": 380,
                  "eval_count": 55,
                  "message": {
                    "role": "assistant",
                    "content": "ORD-1002 is $149.50; refund execution blocked."
                  }
                }
                """;

        server.expect(requestTo("http://localhost:11434/api/chat"))
                .andRespond(withSuccess(round1, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://localhost:11434/api/chat"))
                .andRespond(withSuccess(round2, MediaType.APPLICATION_JSON));

        CustomRestClientAgentGatewayAdapter adapter = new CustomRestClientAgentGatewayAdapter(
                builder.build(), new ObjectMapper(), registry);

        AgentReply reply = adapter.execute(new AgentCommand(
                "corr-1", "Follow policy.", "Check ORD-1002", "qwen3:4b", 3, Set.of("getOrder")));

        assertThat(reply.adapterName()).isEqualTo("custom-restclient");
        assertThat(reply.stoppedByBudget()).isFalse();
        assertThat(reply.roundTripsExecuted()).isEqualTo(2);
        assertThat(reply.usage().promptTokens()).isEqualTo(680);
        assertThat(reply.usage().completionTokens()).isEqualTo(95);
        assertThat(reply.toolTraces()).hasSize(2);
        assertThat(reply.toolTraces().get(0).rejected()).isFalse();
        assertThat(reply.toolTraces().get(1).rejected()).isTrue();
        assertThat(reply.content()).contains("$149.50");
        server.verify();
    }

    @Test
    void stopsCleanlyWhenMaxRoundTripsExhausted() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:11434");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        DomainToolRegistry registry = new DomainToolRegistry(List.of(
                new DomainTool("getOrder", "Fetch order", "{\"type\":\"object\"}", args -> "{\"ok\":true}")
        ));

        String loopingToolCall = """
                {
                  "prompt_eval_count": 100,
                  "eval_count": 10,
                  "message": {
                    "role": "assistant",
                    "content": "",
                    "tool_calls": [
                      {"function": {"name": "getOrder", "arguments": {}}}
                    ]
                  }
                }
                """;
        server.expect(requestTo("http://localhost:11434/api/chat"))
                .andRespond(withSuccess(loopingToolCall, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://localhost:11434/api/chat"))
                .andRespond(withSuccess(loopingToolCall, MediaType.APPLICATION_JSON));

        CustomRestClientAgentGatewayAdapter adapter = new CustomRestClientAgentGatewayAdapter(
                builder.build(), new ObjectMapper(), registry);

        AgentReply reply = adapter.execute(new AgentCommand(
                "corr-2", "Policy.", "Loop forever", "qwen3:4b", 2, Set.of("getOrder")));

        assertThat(reply.stoppedByBudget()).isTrue();
        assertThat(reply.roundTripsExecuted()).isEqualTo(2);
        assertThat(reply.content()).contains("maxRoundTrips");
        server.verify();
    }
}
```

### 5.6 Ready-to-Copy Architecture Decision Record (`ADR-014`)

```markdown
# ADR-014: Selection of Agent Orchestration Stack for B2B Refund Platform

- **Status:** Accepted
- **Date:** 2026-12-31
- **Decision Makers:** Principal Java Architect, Platform Lead, Security Lead
- **Supersedes:** None

## Context
We are shipping an enterprise B2B order triage and guarded refund agent on Java 17 and Spring Boot 3.5.16, running local Ollama (`qwen3:8b`) with PostgreSQL/pgvector, MCP read-only ERP tools, and strict SOC 2 audit requirements. We plan to upgrade to Spring Boot 4 within 12 months.

## Decision Drivers
1. Seamless Spring Security, Micrometer, Actuator, and Boot 3 → 4 alignment.
2. GA-only / predictable upgrade velocity with corporate SCA vulnerability scanning.
3. Clean exit strategy so changing AI SDKs never rewrites business rules or `BigDecimal` policy engines.
4. First-class MCP client support without maintaining custom JSON-RPC framing.

## Options Considered
1. **Spring AI 1.1.8** (weighted score: 4.18 / 5.00 with our org weights)
2. **LangChain4j 1.25.0-beta35** (weighted score: 3.52 / 5.00 — strong portability, but beta starter cadence and extra runtime divergence from Boot 4 plan)
3. **Custom `RestClient` Orchestrator** (weighted score: 3.74 / 5.00 — best transparency, but high effort to maintain MCP + RAG connectors)

## Decision
Adopt **Spring AI 1.1.8** *exclusively inside `adapter-spring-ai`*, wrapped behind our pure-Java Hexagonal port **`AgentGatewayPort`**. Keep the money-moving refund execution path 100% deterministic (no LLM invocation inside `RefundExecutionService`).

## Consequences
- **Positive:** Native `CallAdvisor` audit/PII hooks, unified Spring Boot 3 → 4 path, official MCP starters, fast developer onboarding.
- **Negative:** Mildly higher abstraction opacity than raw `RestClient`; Spring AI API changes still touch `adapter-spring-ai` on minor bumps.
- **Mitigation:** `AgentGatewayContractTest` + Day 27 golden evaluation suite gate every SDK upgrade.

## Re-Evaluation Triggers (Exit Strategy)
Re-open this ADR if: (a) a non-Spring runtime (Quarkus/CLI) must share the agent core, (b) a Boot 4 upgrade stalls > 60 days on Spring AI compatibility, or (c) regulatory auditors require zero external AI framework JARs on the triage service.
```

---

### 5.7 Three Concrete Migration Scenarios (Strangler Fig Playbooks)

| Scenario | Primary Trigger | Migration Steps (Zero Downtime) | Highest Risk Hotspot | Rollback |
| :--- | :--- | :--- | :--- | :--- |
| **1. Spring AI → LangChain4j** | Adopting Quarkus / Micronaut or needing shared non-Spring agent core | (1) Introduce `AgentGatewayPort` & wrap existing Spring AI code; (2) Implement `LangChain4jAgentGatewayAdapter` in isolated Maven module; (3) Run shared `AgentGatewayContractTest` + Day 27 golden dataset; (4) Shadow 10% traffic & diff `ToolSelectionF1` / `ExactMatch` / `P95`; (5) Flip feature flag 10% → 50% → 100% | Prompt formatting & structured JSON schema differences altering `ToolSelectionF1` | Flip feature flag back to `spring-ai` bean instantly |
| **2. LangChain4j → Spring AI** | Consolidating on Spring Boot 3→4, Actuator, Micrometer & Spring MCP starters | (1) Extract domain DTOs from `@AiService` return types; (2) Convert `ChatModelListener` timing/audit logic to `CallAdvisor`; (3) Migrate `@Tool`/`@P` wrappers to `@Tool`/`@ToolParam` or `DomainToolRegistry`; (4) Dual-run behind `AgentGatewayPort` + Day 27 eval gate | Spring AI `ToolCallingManager` internal loop hiding per-round token sums unless decorated | Keep previous deployment/module flag ready for 2 releases |
| **3. Either Framework → Custom `RestClient`** | Cutting dependency CVEs, auditor mandates full wire transparency, or exotic local inference API | (1) Keep `DomainToolRegistry` & `AgentGatewayPort` unchanged; (2) Swap adapter bean to `CustomRestClientAgentGatewayAdapter` (`~190 LOC`); (3) Replay recorded HTTP contracts with `MockRestServiceServer` + Day 27 golden suite; (4) Cut over endpoint-by-endpoint | Losing built-in MCP client or SSE streaming helpers (must explicitly add or retain framework for MCP edge) | Revert Spring profile/bean qualifier |

---

## 6. Running, Testing & Verifying on Windows

```powershell
# Verify pure-domain module compiles with ZERO AI framework dependencies
mvn -pl day29-domain dependency:tree

# Run offline contract tests for the custom RestClient orchestrator
mvn -pl day29-adapter-custom test

# Check no forbidden framework imports leaked into domain/
Select-String -Path "day29-domain\src\main\java\**\*.java" -Pattern "springframework\.ai|langchain4j"
```

Expected output for the import check: **empty (0 matches)**.

### Troubleshooting Table

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `NoClassDefFoundError` or competing `ChatModel` beans | Both Spring AI and LangChain4j starters accidentally declared in one `pom.xml` | Isolate each adapter in its own Maven module (only one active per Spring Boot runtime!) |
| `CustomRestClientAgentGatewayAdapter` loops until `stoppedByBudget=true` | Small model omits final prose and keeps re-emitting identical `tool_calls` | Add duplicate-call detector (`(toolName, argsHash)`) returning error hint and cap `maxRoundTrips` |
| `MockRestServiceServer` fails with "unexpected request" | Test called `RestClient.build()` before `MockRestServiceServer.bindTo(builder)` | Always bind `MockRestServiceServer` to `RestClient.Builder` **first**, then call `builder.build()` |
| Adapter swap causes `ExactMatch` drop from `0.97 → 0.89` | System message serialization / JSON schema wording differed subtly | Diff raw wire JSON to Ollama `/api/chat` side-by-side and re-run Day 27 golden dataset |

---

## 7. Interview Questions & Model Answers

1. **Why is "which framework is better, Spring AI or LangChain4j?" a junior framing? (Junior)**
   Both are capable; the right answer depends on org constraints: Spring ecosystem alignment and Boot 3→4 velocity vs non-Spring portability vs CVE/debugging transparency requirements.
2. **When is a 200-line custom `RestClient` orchestrator the *best* architecture choice? (Mid)**
   When you need minimal transitive dependencies, strict SOC 2 / PCI wire auditability, deterministic loop bounds without hidden SDK magic, and you don't need built-in MCP/multi-vector-store adapters.
3. **Why must you NEVER mix Spring AI and LangChain4j starters in the same Spring Boot application? (Junior)**
   Both auto-configure overlapping `ChatModel`, HTTP client, JSON schema, and observability beans — creating classpath/version conflicts and confusing runtime behavior.
4. **How does Hexagonal Architecture (`AgentGatewayPort`) reduce framework lock-in? (Mid)**
   Domain records, `BigDecimal` policy logic, and use cases import only `java.*`. Framework SDKs live in replaceable adapter modules, so swapping vendors leaves core business code untouched.
5. **Compare Spring AI's `CallAdvisor` vs LangChain4j's `ChatModelListener`. (Senior)**
   `CallAdvisor` is full interceptor middleware wrapping the call chain and capable of mutating prompts, responses, or short-circuiting. `ChatModelListener` is primarily an observational lifecycle hook sharing state via `context.attributes()`.
6. **What is the subtle risk of pinning a `beta` starter version like `1.25.0-beta35` in enterprise production? (Senior)**
   Minor API changes, transitive dependency churn, and faster release cycles require strict version pinning, contract tests, SCA scanning, and a defined upgrade/rollback cadence.
7. **How do you make a custom orchestrator safe against runaway loops? (Mid)**
   Bound the loop with `maxRoundTrips`, enforce HTTP read/connect timeouts, reject un-allowlisted tool names explicitly before dispatch, and track duplicate `(toolName, args)` invocations.
8. **What are the 4 mandatory sections of a strong AI ADR? (Senior)**
   Decision drivers + weights, options considered (including "custom minimal"!), chosen option + explicit consequences/trade-offs, and **re-evaluation / exit triggers**.
9. **How do you de-risk a live migration from Spring AI to LangChain4j? (Senior/Architect)**
   Use the Strangler Fig pattern behind `AgentGatewayPort`: pass the shared contract test suite, run Day 27 golden dataset offline, shadow-compare live traffic metrics (`ToolSelectionF1`, `ExactMatch`, `LatencyP95`), and ramp via feature flag with instant rollback.
10. **Why might a team run Spring AI for RAG/MCP *and* a custom `RestClient` adapter on its highest-risk service? (Architect)**
    Pragmatic architecture matches abstraction level to risk: leverage framework velocity for rich protocol integrations (MCP, Tika, pgvector), and demand maximum transparency on high-stakes transactional loops.
11. **What hidden migration bug bites teams swapping between `@AiService` and `ChatClient`? (Senior)**
    Subtle differences in generated JSON Schema descriptions, default temperature/context values, and how tool error strings are fed back to the LLM — causing regressions even when Java compiles identically.
12. **How would you verify zero framework leakage in CI? (Senior)**
    Add an **ArchUnit** test (or `maven-enforcer-plugin` banned-dependency rule) asserting `com.course.day29.domain..` never imports `org.springframework.ai..` or `dev.langchain4j..`.

---

## 8. Hands-On Assignments

### Tier 1 — Foundation
Adjust the weighted scoring rubric in Section 1.2 for **your current employer's team** (or a target role). Recompute the weighted scores for all 3 options and document your rationale in a half-page Markdown note.

### Tier 2 — Core
Add a duplicate-tool-call circuit breaker inside `CustomRestClientAgentGatewayAdapter` that detects when the model proposes the exact same `(toolName, argsJson)` twice in a row and returns an error hint instead of re-executing the tool. Add a unit test verifying the backend tool is called only **once**.

### Tier 3 — Architect Stretch
Add an **ArchUnit** rule enforcing zero `springframework.ai` or `langchain4j` imports inside `day29-domain`, write a complete `ADR-014` for a real project idea of yours, and wire a feature-flag `RoutingAgentGateway` selecting between two `AgentGatewayPort` beans by tenant ID.

### Self-Check Checklist
- [ ] Zero AI SDK imports inside `day29-domain`
- [ ] Spring AI and LangChain4j isolated in separate Maven modules
- [ ] Custom `RestClient` orchestrator enforces `maxRoundTrips`, explicit allow-list, and token summation
- [ ] `MockRestServiceServer` contract tests pass 100% offline
- [ ] ADR includes concrete exit / re-evaluation triggers

---

## 9. Day 29 Cheat Sheet & What's Next

```text
Spring AI 1.1.8          -> Best for Spring-first orgs, CallAdvisor depth, Boot 3->4 & official MCP
LangChain4j 1.25-beta35  -> Best for polyglot JVM (Quarkus/Spring/CLI), @AiService DX & rich RAG
Custom RestClient (~190) -> Best for minimal CVEs, SOC 2 wire auditability & zero hidden loops
Hexagonal Port           -> domain/ = pure java.* | adapter-* = replaceable SDK behind AgentGatewayPort
Migration Safety         -> Strangler Fig + Contract Test + Day 27 Eval Gate + Shadow Diff + Feature Flag
```

**Next Up — [Day 30 — Capstone Review, Production Readiness Checklist & Mock System-Design Interview](./day-30-capstone-production-readiness-and-system-design-interview.md):** The Grand Finale! Bring ALL 30 days together in one end-to-end **Enterprise Order, Policy RAG & Guarded Refund Agent**, audit it against a 30-point Production Readiness Checklist, and crush **3 realistic Staff-level Agentic AI System-Design Interview prompts**.
