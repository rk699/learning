# Day 20 — Observability: Micrometer, OpenTelemetry, Tracing & Audit Logging

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 20 of 30 |
| **Estimated Study Time** | 2.5–3.5 hours (MDC JSON logs + Micrometer + OTel spans + SHA-256 hash chain + tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Micrometer` · `OpenTelemetry` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `SLF4J / Logback` |
| **Deliverable** | Production observability suite: **PII-redacted MDC structured JSON logs** (`runId`, `tenantId`, `stepIndex`), **Micrometer meters** (`agent.llm.latency`, `agent.tokens.input`, `agent.tokens.output`, `agent.tool.calls`, `agent.runs.outcome`), Spring AI `ObservabilityAuditAdvisor` + LangChain4j `MeteredChatModelListener`, OTel span hierarchy (`agent.run → llm.call → tool.exec`), and a **tamper-evident SHA-256 hash-chained immutable audit log** (`verifyChainIntegrity()`) |
| **Navigation** | [← Day 19](./day-19-resilience-timeouts-retries-circuit-breakers-fallback.md) · [Course Index](./README.md) · [Day 21 →](./day-21-week-3-mini-project-refund-approval-agent.md) |

---

## Learning Objectives

By the end of Day 20, you will be able to:

1. Configure **PII-redacted structured JSON logging** with **MDC correlation IDs** (`runId`, `tenantId`, `stepIndex`) — cleaning MDC strictly in `finally` blocks so pooled threads never leak context.
2. Instrument the **5 golden Agentic AI Micrometer metrics** while avoiding **high-cardinality tag explosions** (never tagging Prometheus counters with `runId` or `orderId`!).
3. Enable **Spring AI `1.1.8` Actuator/Observation** (`spring.ai.chat.client.*`) alongside a custom `ObservabilityAuditAdvisor` and a **LangChain4j `1.25.0-beta35` `MeteredChatModelListener`** using `context.attributes()`.
4. Propagate **OpenTelemetry parent-child spans** (`agent.run → llm.call → tool.exec`) via Micrometer's `ObservationRegistry`.
5. Build and test a **tamper-evident SHA-256 hash-chained immutable audit log** where modifying or deleting *any* historical row causes `verifyChainIntegrity()` to pinpoint the exact tampered sequence number!

---

## 1. Core Concepts

You cannot debug, cost-account, or pass a SOC 2 / RBI / ISO 27001 audit on an agent that only prints `log.info("LLM replied: ...")`. Enterprise observability rests on **four distinct pillars** (adding Audit Trail beyond classic three!):

| Pillar | Question It Answers | Tooling | Contains PII? |
| :--- | :--- | :--- | :--- |
| **1. Structured Logs (JSON + MDC)** | *"What happened step-by-step on `runId=RUN-42`?"* | SLF4J + Logback JSON encoder + MDC | **NO** — strictly redacted! |
| **2. Metrics (Aggregated Time Series)** | *"Is p95 latency spiking or token spend blowing up?"* | Micrometer → Actuator / Prometheus | **NO** — low-cardinality tags only! |
| **3. Distributed Traces (Spans)** | *"Where did the 14 seconds go across run → LLM → tool?"* | Micrometer Observation → OTel → OTLP | **NO** by default (`log-prompt=false`) |
| **4. Immutable Audit Log (Hash Chain)** | *"Who asked, which policy ran, who approved, and was this record altered?"* | Append-only SHA-256 chained DB table | Minimal scoped IDs + payload hashes |

### 1.1 The Cardinality Rule (Avoiding Prometheus Out-of-Memory!)

**Fatal mistake:**
```java
// BAD! 1 million unique runIds = 1 million Prometheus time series = OOM crash!
meterRegistry.counter("agent.runs", "runId", runId, "userId", userId).increment();
```

**Correct low-cardinality tags:**
- Put `model` (`qwen3:4b`), `outcome` (`COMPLETED`, `BUDGET_EXCEEDED`, `FAILED`, `WAITING_APPROVAL`), `toolName` (`getOrderDetails`), `status` (`ok`, `error`), `degradedMode` (`true`, `false`) into **Micrometer tags**.
- Put `runId`, `tenantId`, `orderId`, `userId`, `traceId` into **structured logs (MDC)**, **trace span attributes**, and the **audit table** — never Prometheus metric tags!

### 1.2 The 5 Golden Agentic AI Metrics

| Metric Name | Type | Tags (Low Cardinality) | Alert Condition Example |
| :--- | :--- | :--- | :--- |
| `agent.llm.latency` | `Timer` | `model`, `outcome` | p95 `> 15s` for 5 min |
| `agent.tokens.input` | `Counter` | `model` | Hourly burn `> budget` |
| `agent.tokens.output` | `Counter` | `model` | Sudden spike (looping prompt!) |
| `agent.tool.calls` | `Counter` | `tool`, `status` | Error rate `> 10%` |
| `agent.runs.outcome` | `Counter` | `outcome` | `BUDGET_EXCEEDED` `> 5%` |

### 1.3 Tamper-Evident SHA-256 Hash-Chained Audit Log

Standard DB logs can be silently edited by a rogue insider (`UPDATE audit_log SET amount_inr = 100.00 WHERE seq = 42;`). A **hash chain** links every append-only row cryptographically to its predecessor:

```text
Row 1: prevHash = "000...000" (GENESIS)
       entryHash = SHA-256(seq=1 | timestamp | tenantId | runId | eventType | actor | payloadHash | prevHash)

Row 2: prevHash = Row1.entryHash
       entryHash = SHA-256(seq=2 | timestamp | tenantId | runId | eventType | actor | payloadHash | prevHash)

Row 3: prevHash = Row2.entryHash
       entryHash = SHA-256(seq=3 | ... | prevHash)
```

If an attacker alters **even 1 byte** of Row 2's payload, actor, or timestamp — or deletes Row 2 altogether — `verifyChainIntegrity()` recomputes every hash from `GENESIS` forward and flags **the exact `seq` where the chain breaks**!

*(Note: For protection against an attacker who can rewrite the entire tail from scratch, periodically anchor the latest `entryHash` externally to WORM S3 Object Lock, KMS-signed digest, or an append-only SIEM!)*

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Spring AI `1.1.8` Built-In Observations (Safe Defaults!)

With `spring-boot-starter-actuator` on the classpath, Spring AI automatically emits `spring.ai.chat.client` and `spring.ai.chat.model` observations into `ObservationRegistry`. **By default**, prompts and completions are **NOT** logged into spans/logs (`spring.ai.chat.client.observations.log-prompt=false`) to prevent PII leaks and bloated trace collectors. Keep those `false` in production!

### 2.2 OpenTelemetry Span Hierarchy via `ObservationRegistry`

Using Micrometer's `Observation.createNotStarted("agent.run", observationRegistry).observe(() -> ...)`:
- Spring Boot's `micrometer-tracing-bridge-otel` automatically creates an OTel **Span** (`traceId`, `spanId`, `parentSpanId`).
- Any nested `llm.call` or `tool.exec` observation inside `.observe(...)` becomes a **child span** sharing the exact same `traceId`.
- `logging.pattern.level=%5p [${spring.application.name},%X{traceId:-},%X{spanId:-},%X{runId:-}]` automatically correlates every log line with its exact Tempo / Jaeger / Zipkin waterfall trace!

### 2.3 MDC Thread-Pool Leak Prevention

`MDC` is backed by a `ThreadLocal<Map<String, String>>`. On Tomcat thread reuse, forgetting `MDC.remove(...)` makes Request #2 log Request #1's `tenantId` and `runId`! Always wrap agent execution in a **`try (var ignored = AgentMdcScope.open(runId, tenantId, stepIndex))`** implementing `AutoCloseable`, restoring prior values in `close()`.

### 2.4 Canonicalization in `AuditHashChain`

Hash fields using explicit delimiter framing + length prefixes or canonical ISO-8601 UTC timestamps (`Instant.toString()`), never JVM default locale or mutable `toString()` outputs, so `verifyChainIntegrity()` produces identical hashes across different OS timezones and JVM restarts. Also serialize appends per chain (via `synchronized` in-memory or `SELECT ... FOR UPDATE` on a chain-head lock row in Postgres) so concurrent threads never fork the chain!

---

## 3. Real-World Enterprise Examples

### Example A: Regulated Banking Dispute Audit Trail
- **Events appended:** `RUN_STARTED`, `GUARDRAIL_BLOCKED`, `TOOL_CALLED`, `APPROVAL_REQUESTED`, `APPROVAL_GRANTED`, `REFUND_POSTED`, `RUN_COMPLETED`.
- **Verifier:** Nightly compliance job runs `verifyChainIntegrity()`, verifies zero tampering, and exports the tip `entryHash` to an immutable S3 Object Lock bucket.

### Example B: FinOps Token-Spend & Latency Alerting
- **Grafana Dashboard:** Plots `rate(agent_tokens_input_total[5m])` stacked by `model`, plus `histogram_quantile(0.95, rate(agent_llm_latency_seconds_bucket[5m]))`. Engineers instantly spot when a prompt change tripled average tokens per refund investigation.

### Example C: On-Call Incident Investigation (`traceId` Lookup)
- Customer reports a slow refund check at 14:02 IST. On-call opens trace `a8f3...`:
  - `agent.run` (`11.2s`)
    - `llm.call` (`4.1s` — planner)
    - `tool.exec [getOrderDetails]` (`0.04s`)
    - `tool.exec [checkCarrierStatus]` (`6.8s` — **AHA! Carrier API was the culprit, NOT Ollama!**)
    - `llm.call` (`0.26s` — synthesizer)

---

## 4. Architecture

### 4.1 Telemetry & Hash-Chained Audit Flow

```mermaid
flowchart TD
    REQ["HTTP Request"] --> MDC["AgentMdcScope (runId, tenantId, stepIndex)"]
    MDC --> SP1["OTel Root Span: agent.run"]
    SP1 --> SP2["Child Span: llm.call (ObservabilityAuditAdvisor / ChatModelListener)"]
    SP2 --> MET["Micrometer Registry (latency Timer, tokens Counter)"]
    SP1 --> SP3["Child Span: tool.exec"]
    SP3 --> MET
    SP1 --> LOG["PII-Redacted Structured JSON Logs (stdout -> ELK / Loki)"]
    SP1 --> AUD["ImmutableHashChainAuditLog (SHA-256 chained append)"]
    AUD --> VER["verifyChainIntegrity() (Nightly Compliance Check)"]
```

### 4.2 Cryptographic Audit Chain Structure

```mermaid
flowchart LR
    G["GENESIS (000...000)"] --> E1["Seq 1: RUN_STARTED (hash=h1)"]
    E1 --> E2["Seq 2: TOOL_CALLED (prev=h1, hash=h2)"]
    E2 --> E3["Seq 3: APPROVAL_GRANTED (prev=h2, hash=h3)"]
    E3 --> E4["Seq 4: REFUND_POSTED (prev=h3, hash=h4)"]
```

---

## 5. Complete Runnable Code

### 5.1 Maven Dependencies (`pom.xml` Delta)

On top of `spring-boot-starter-parent:3.5.16` + `spring-boot-starter-actuator` + `spring-ai-bom:1.1.8` (or LangChain4j `1.25.0-beta35`):

```xml
<!-- Prometheus metrics scraping (/actuator/prometheus) -->
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>

<!-- Micrometer Tracing -> OpenTelemetry bridge (Boot 3.5 managed version!) -->
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-tracing-bridge-otel</artifactId>
</dependency>

<!-- Export spans over OTLP to Jaeger / Tempo / OpenTelemetry Collector -->
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-exporter-otlp</artifactId>
</dependency>
```

### 5.2 `application.yml` (Safe Observation Defaults + OTel Sampling)

```yaml
server:
  port: 8081

spring:
  application:
    name: day20-observability
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          temperature: 0.0
    chat:
      client:
        observations:
          # Keep FALSE in production to prevent PII leakage into traces!
          log-prompt: false
          log-completion: false
    tools:
      observations:
        include-content: false

management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
  tracing:
    sampling:
      probability: ${OTEL_SAMPLE_RATE:0.1}
  otlp:
    tracing:
      endpoint: ${OTEL_EXPORTER_OTLP_ENDPOINT:http://localhost:4318/v1/traces}

logging:
  structured:
    format:
      # Spring Boot 3.4+ native structured JSON console logging (no extra Logstash dep needed!)
      console: ecs
  level:
    com.example.agentic: INFO
```

*(Spring Boot 3.5 includes built-in ECS/Logstash/GELF structured JSON logging via `logging.structured.format.console: ecs`!)*

### 5.3 Safe `AgentMdcScope` & `AgentMetrics`

`AgentMdcScope.java`:

```java
package com.example.agentic.day20.springai;

import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;

/**
 * AutoCloseable MDC helper guaranteeing correlation IDs never leak across pooled threads.
 */
public final class AgentMdcScope implements AutoCloseable {

    private final Map<String, String> previousValues = new HashMap<>();

    private AgentMdcScope(Map<String, String> entries) {
        for (Map.Entry<String, String> e : entries.entrySet()) {
            previousValues.put(e.getKey(), MDC.get(e.getKey()));
            if (e.getValue() != null) {
                MDC.put(e.getKey(), e.getValue());
            } else {
                MDC.remove(e.getKey());
            }
        }
    }

    public static AgentMdcScope open(String runId, String tenantId, int stepIndex) {
        Map<String, String> map = new HashMap<>();
        map.put("runId", runId);
        map.put("tenantId", tenantId);
        map.put("stepIndex", String.valueOf(stepIndex));
        return new AgentMdcScope(map);
    }

    @Override
    public void close() {
        for (Map.Entry<String, String> e : previousValues.entrySet()) {
            if (e.getValue() == null) {
                MDC.remove(e.getKey());
            } else {
                MDC.put(e.getKey(), e.getValue());
            }
        }
    }
}
```

`AgentMetrics.java`:

```java
package com.example.agentic.day20.springai;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;

/**
 * Low-cardinality Micrometer metrics recorder for agentic runs, LLM latency, tokens & tools.
 * NEVER pass runId, userId, or orderId as tags!
 */
public class AgentMetrics {

    private final MeterRegistry registry;

    public AgentMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordLlmCall(String model, String outcome, Duration latency, Integer inputTokens, Integer outputTokens) {
        String safeModel = sanitizeTag(model, "unknown");
        String safeOutcome = sanitizeTag(outcome, "unknown");

        Timer.builder("agent.llm.latency")
                .tag("model", safeModel)
                .tag("outcome", safeOutcome)
                .register(registry)
                .record(latency);

        if (inputTokens != null && inputTokens > 0) {
            Counter.builder("agent.tokens.input")
                    .tag("model", safeModel)
                    .register(registry)
                    .increment(inputTokens);
        }
        if (outputTokens != null && outputTokens > 0) {
            Counter.builder("agent.tokens.output")
                    .tag("model", safeModel)
                    .register(registry)
                    .increment(outputTokens);
        }
    }

    public void recordToolCall(String toolName, boolean success) {
        Counter.builder("agent.tool.calls")
                .tag("tool", sanitizeTag(toolName, "unknown"))
                .tag("status", success ? "ok" : "error")
                .register(registry)
                .increment();
    }

    public void recordRunOutcome(String outcome) {
        Counter.builder("agent.runs.outcome")
                .tag("outcome", sanitizeTag(outcome, "unknown"))
                .register(registry)
                .increment();
    }

    private static String sanitizeTag(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
```

### 5.4 Spring AI `ObservabilityAuditAdvisor` (OTel Spans + Micrometer + PII-Safe Logs)

`ObservabilityAuditAdvisor.java`:

```java
package com.example.agentic.day20.springai;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.Ordered;

import java.time.Duration;

public class ObservabilityAuditAdvisor implements CallAdvisor {

    private static final Logger log = LoggerFactory.getLogger(ObservabilityAuditAdvisor.class);

    private final AgentMetrics metrics;
    private final ObservationRegistry observationRegistry;
    private final String modelName;

    public ObservabilityAuditAdvisor(
            AgentMetrics metrics,
            ObservationRegistry observationRegistry,
            String modelName) {
        this.metrics = metrics;
        this.observationRegistry = observationRegistry;
        this.modelName = modelName;
    }

    @Override
    public String getName() {
        return "ObservabilityAuditAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        long startNanos = System.nanoTime();
        Observation span = Observation.createNotStarted("llm.call", observationRegistry)
                .lowCardinalityKeyValue("llm.model", modelName)
                .start();

        try (Observation.Scope ignored = span.openScope()) {
            ChatClientResponse response = chain.nextCall(request);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
            ChatResponse chatResponse = response != null ? response.chatResponse() : null;
            Usage usage = chatResponse != null && chatResponse.getMetadata() != null
                    ? chatResponse.getMetadata().getUsage()
                    : null;
            Integer inTokens = usage != null ? usage.getPromptTokens() : 0;
            Integer outTokens = usage != null ? usage.getCompletionTokens() : 0;

            metrics.recordLlmCall(modelName, "ok", elapsed, inTokens, outTokens);
            // Notice: zero raw prompt/completion text logged (PII-safe!)
            log.info("llm_call_completed model={} elapsedMs={} inTokens={} outTokens={}",
                    modelName, elapsed.toMillis(), inTokens, outTokens);
            return response;
        } catch (RuntimeException ex) {
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startNanos);
            span.error(ex);
            metrics.recordLlmCall(modelName, "error", elapsed, 0, 0);
            log.error("llm_call_failed model={} elapsedMs={} errorType={}",
                    modelName, elapsed.toMillis(), ex.getClass().getSimpleName());
            throw ex;
        } finally {
            span.stop();
        }
    }
}
```

### 5.5 LangChain4j `1.25.0-beta35` `MeteredChatModelListener`

`MeteredChatModelListener.java`:

```java
package com.example.agentic.day20.langchain4j;

import com.example.agentic.day20.springai.AgentMetrics;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.output.TokenUsage;

import java.time.Duration;

/**
 * LangChain4j ChatModelListener reporting latency and token counts to Micrometer
 * using context.attributes() (never ThreadLocal).
 */
public class MeteredChatModelListener implements ChatModelListener {

    static final String START_NANOS = "obsStartNanos";
    private final AgentMetrics metrics;
    private final String modelName;

    public MeteredChatModelListener(AgentMetrics metrics, String modelName) {
        this.metrics = metrics;
        this.modelName = modelName;
    }

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        requestContext.attributes().put(START_NANOS, System.nanoTime());
    }

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        Duration elapsed = elapsed(responseContext.attributes().get(START_NANOS));
        TokenUsage usage = responseContext.chatResponse() != null
                ? responseContext.chatResponse().tokenUsage()
                : null;
        metrics.recordLlmCall(
                modelName, "ok", elapsed,
                usage != null ? usage.inputTokenCount() : 0,
                usage != null ? usage.outputTokenCount() : 0);
    }

    @Override
    public void onError(ChatModelErrorContext errorContext) {
        Duration elapsed = elapsed(errorContext.attributes().get(START_NANOS));
        metrics.recordLlmCall(modelName, "error", elapsed, 0, 0);
    }

    private static Duration elapsed(Object startObj) {
        if (startObj instanceof Long startNanos) {
            return Duration.ofNanos(Math.max(0L, System.nanoTime() - startNanos));
        }
        return Duration.ZERO;
    }
}
```

### 5.6 Tamper-Evident SHA-256 Hash-Chained Immutable Audit Log

`AuditEventRecord.java`:

```java
package com.example.agentic.day20.audit;

import java.time.Instant;

public record AuditEventRecord(
        long sequenceNumber,
        Instant occurredAt,
        String tenantId,
        String runId,
        String eventType,
        String actor,
        String payloadSha256,
        String summary,
        String previousHash,
        String entryHash
) {}
```

`HashChainAuditLog.java`:

```java
package com.example.agentic.day20.audit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Append-only tamper-evident SHA-256 hash-chained audit log.
 * In production, back entries with a PostgreSQL table guarded by REVOKE UPDATE, DELETE
 * and serialize appends via a chain-head lock row (SELECT ... FOR UPDATE).
 */
public class HashChainAuditLog {

    public static final String GENESIS_HASH = "0".repeat(64);

    private final List<AuditEventRecord> entries = new ArrayList<>();
    private final Clock clock;

    public HashChainAuditLog() {
        this(Clock.systemUTC());
    }

    public HashChainAuditLog(Clock clock) {
        this.clock = clock;
    }

    public synchronized AuditEventRecord append(
            String tenantId,
            String runId,
            String eventType,
            String actor,
            String canonicalPayload,
            String piiSafeSummary) {
        long nextSeq = entries.size() + 1L;
        Instant now = Instant.now(clock);
        String prevHash = entries.isEmpty() ? GENESIS_HASH : entries.get(entries.size() - 1).entryHash();
        String payloadHash = sha256(canonicalPayload == null ? "" : canonicalPayload);
        String entryHash = computeEntryHash(
                nextSeq, now, tenantId, runId, eventType, actor, payloadHash, piiSafeSummary, prevHash);

        AuditEventRecord record = new AuditEventRecord(
                nextSeq, now, tenantId, runId, eventType, actor, payloadHash, piiSafeSummary, prevHash, entryHash);
        entries.add(record);
        return record;
    }

    public synchronized List<AuditEventRecord> snapshot() {
        return List.copyOf(entries);
    }

    /**
     * Recomputes every entry hash from GENESIS forward.
     * Detects modified fields, swapped rows, or deleted entries!
     */
    public synchronized ChainVerificationResult verifyChainIntegrity() {
        return verifyRecords(entries);
    }

    public static ChainVerificationResult verifyRecords(List<AuditEventRecord> records) {
        String expectedPrevHash = GENESIS_HASH;
        long expectedSeq = 1L;

        for (AuditEventRecord r : records) {
            if (r.sequenceNumber() != expectedSeq) {
                return new ChainVerificationResult(false, r.sequenceNumber(),
                        "Sequence gap/reorder: expected " + expectedSeq + " but found " + r.sequenceNumber());
            }
            if (!expectedPrevHash.equals(r.previousHash())) {
                return new ChainVerificationResult(false, r.sequenceNumber(),
                        "Broken previousHash link at seq=" + r.sequenceNumber());
            }
            String recomputed = computeEntryHash(
                    r.sequenceNumber(), r.occurredAt(), r.tenantId(), r.runId(),
                    r.eventType(), r.actor(), r.payloadSha256(), r.summary(), r.previousHash());
            if (!recomputed.equals(r.entryHash())) {
                return new ChainVerificationResult(false, r.sequenceNumber(),
                        "Entry hash mismatch (record tampered!) at seq=" + r.sequenceNumber());
            }
            expectedPrevHash = r.entryHash();
            expectedSeq++;
        }
        return new ChainVerificationResult(true, -1L, "OK (" + records.size() + " records verified)");
    }

    static String computeEntryHash(
            long seq,
            Instant occurredAt,
            String tenantId,
            String runId,
            String eventType,
            String actor,
            String payloadSha256,
            String summary,
            String previousHash) {
        // Length-delimited fields prevent delimiter-shift collision attacks!
        String canonical = field("seq", Long.toString(seq))
                + field("ts", occurredAt.toString())
                + field("tenant", tenantId)
                + field("run", runId)
                + field("event", eventType)
                + field("actor", actor)
                + field("payload", payloadSha256)
                + field("summary", summary)
                + field("prev", previousHash);
        return sha256(canonical);
    }

    private static String field(String name, String value) {
        String v = value == null ? "" : value;
        return name + "=" + v.length() + ":" + v + "|";
    }

    static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record ChainVerificationResult(boolean valid, long firstBrokenSequence, String message) {}
}
```

### 5.7 Offline JUnit 5 Tests (Metrics, MDC Cleanup, Advisor & Tamper Detection!)

`ObservabilityAndAuditTest.java`:

```java
package com.example.agentic.day20;

import com.example.agentic.day20.audit.AuditEventRecord;
import com.example.agentic.day20.audit.HashChainAuditLog;
import com.example.agentic.day20.springai.AgentMdcScope;
import com.example.agentic.day20.springai.AgentMetrics;
import com.example.agentic.day20.springai.ObservabilityAuditAdvisor;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObservabilityAndAuditTest {

    @Test
    void mdcScopeRestoresPreviousValuesOnClose() {
        MDC.put("runId", "OUTER");
        try (AgentMdcScope ignored = AgentMdcScope.open("INNER", "TENANT-A", 2)) {
            assertThat(MDC.get("runId")).isEqualTo("INNER");
            assertThat(MDC.get("tenantId")).isEqualTo("TENANT-A");
            assertThat(MDC.get("stepIndex")).isEqualTo("2");
        }
        assertThat(MDC.get("runId")).isEqualTo("OUTER");
        assertThat(MDC.get("tenantId")).isNull();
        MDC.clear();
    }

    @Test
    void recordsLowCardinalityMetricsAndObservationSpan() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AgentMetrics metrics = new AgentMetrics(registry);
        ObservationRegistry obsRegistry = ObservationRegistry.create();
        ObservabilityAuditAdvisor advisor = new ObservabilityAuditAdvisor(metrics, obsRegistry, "qwen3:4b");

        ChatClientRequest req = ChatClientRequest.builder()
                .prompt(new Prompt("Check ORD-1002"))
                .context(Map.of())
                .build();
        ChatClientResponse ok = ChatClientResponse.builder()
                .chatResponse(new ChatResponse(List.of(new Generation(new AssistantMessage("OK")))))
                .context(Map.of())
                .build();
        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(req)).thenReturn(ok);

        advisor.adviseCall(req, chain);

        assertThat(registry.get("agent.llm.latency").tag("model", "qwen3:4b").tag("outcome", "ok").timer().count())
                .isEqualTo(1L);
        metrics.recordToolCall("getOrderDetails", true);
        assertThat(registry.get("agent.tool.calls").tag("tool", "getOrderDetails").tag("status", "ok").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void hashChainDetectsFieldTamperingAndRowDeletion() {
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T10:00:00Z"), ZoneOffset.UTC);
        HashChainAuditLog audit = new HashChainAuditLog(clock);

        audit.append("TENANT-A", "RUN-1", "RUN_STARTED", "alice", "{\"order\":\"ORD-1002\"}", "Started");
        audit.append("TENANT-A", "RUN-1", "APPROVAL_GRANTED", "carol", "{\"amount\":\"18750.50\"}", "Approved 18750.50");
        audit.append("TENANT-A", "RUN-1", "REFUND_POSTED", "carol", "{\"txn\":\"TXN-1\"}", "Refund posted");

        assertThat(audit.verifyChainIntegrity().valid()).isTrue();

        // Tamper with row 2 summary!
        List<AuditEventRecord> tampered = new ArrayList<>(audit.snapshot());
        AuditEventRecord original2 = tampered.get(1);
        tampered.set(1, new AuditEventRecord(
                original2.sequenceNumber(), original2.occurredAt(), original2.tenantId(),
                original2.runId(), original2.eventType(), original2.actor(),
                original2.payloadSha256(), "Approved 100.00", original2.previousHash(), original2.entryHash()));

        HashChainAuditLog.ChainVerificationResult check1 = HashChainAuditLog.verifyRecords(tampered);
        assertThat(check1.valid()).isFalse();
        assertThat(check1.firstBrokenSequence()).isEqualTo(2L);

        // Delete row 2 completely!
        List<AuditEventRecord> deleted = new ArrayList<>(audit.snapshot());
        deleted.remove(1);
        HashChainAuditLog.ChainVerificationResult check2 = HashChainAuditLog.verifyRecords(deleted);
        assertThat(check2.valid()).isFalse();
        assertThat(check2.firstBrokenSequence()).isEqualTo(3L);
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-20"
mvn test
```

Check Prometheus metrics when app is running on `:8081`:

```powershell
curl.exe http://localhost:8081/actuator/prometheus | Select-String "agent_"
```

### Troubleshooting Table

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| Memory spike on Prometheus server | `runId` / `userId` put in Micrometer tags | Move IDs to MDC/traces/audit table; keep tags low-cardinality |
| Wrong `runId` printed on another user's log | Missing `MDC.remove()` on exception path | Always wrap in `try (AgentMdcScope s = ...)` |
| Traces never show up in Jaeger/Tempo | `sampling.probability` too low (`0.0`) or OTLP URL wrong | Set `OTEL_SAMPLE_RATE=1.0` locally and verify `:4318/v1/traces` |
| `verifyChainIntegrity()` breaks under load | Two threads appended simultaneously without lock | Synchronize / lock chain-head row (`SELECT ... FOR UPDATE`) |

---

## 7. Interview Questions & Model Answers (10 Questions)

1. **Q: Why must `runId`, `orderId`, and `userId` NEVER be used as Prometheus/Micrometer metric tags?**  
   **A:** Every distinct tag combination creates a separate time series in memory. Unbounded IDs cause **cardinality explosion** and crash the metrics backend. Keep those IDs in logs (MDC), traces, and the audit DB.

2. **Q: Why keep `spring.ai.chat.client.observations.log-prompt=false` in production?**  
   **A:** Prompts often contain customer PII, financial details, or secrets, and large payloads bloat trace storage and cost. Only log redacted metadata, counts, hashes, and durations.

3. **Q: What happens if you forget to clear SLF4J `MDC` at the end of a request?**  
   **A:** Tomcat reuses worker threads; subsequent requests inherit stale `runId`/`tenantId` values, corrupting logs and incident forensics. Use an `AutoCloseable` scope restoring prior values.

4. **Q: How does a SHA-256 hash chain detect tampering, and what can it *not* prevent alone?**  
   **A:** Altering or deleting any row breaks its recomputed hash and the next row's `previousHash` link. Alone, it cannot stop a super-admin who rewrites the *entire* chain from Genesis — anchor the latest tip hash periodically to external WORM storage / SIEM!

5. **Q: Why did `computeEntryHash` use length-delimited fields (`name=len:value|`) instead of `a + "|" + b`?**  
   **A:** Plain delimiters allow boundary ambiguity attacks (`a="x|y", b="z"` hashes identically to `a="x", b="y|z"`). Length-prefixing guarantees unambiguous canonical encoding.

6. **Q: How does `traceId` propagate from `agent.run` to `llm.call` and `tool.exec`?**  
   **A:** Opening a Micrometer `Observation.Scope` binds the current OTel span to thread context (or reactive context); child observations created inside that scope inherit the `traceId` and record the enclosing `spanId` as their parent.

7. **Q: What differs between an application log and an immutable audit log?**  
   **A:** Application logs are operational, rotated, and optimized for debugging. Audit logs are append-only, compliance-grade evidence recording *who did what, on whose behalf, with what exact payload hash, and when* — with tamper detection.

8. **Q: Why does LangChain4j `MeteredChatModelListener` store `START_NANOS` in `attributes()`?**  
   **A:** `onRequest`, `onResponse`, and `onError` may run on different threads in streaming/async modes. `context.attributes()` travels safely with that specific execution.

9. **Q: How do you measure `agent.runs.outcome` effectively for SRE alerting?**  
   **A:** Track normalized enum outcomes (`COMPLETED`, `WAITING_APPROVAL`, `FAILED`, `BUDGET_EXCEEDED`) and alert on sudden shifts in the ratio (e.g., `BUDGET_EXCEEDED` rate rising above `5%` signals runaway loops).

10. **Q: Why prefer Spring Boot's native `logging.structured.format.console: ecs` over ad-hoc regex string parsing in ELK?**  
    **A:** Built-in ECS JSON outputs properly escaped fields (`@timestamp`, `runId`, `trace.id`, `error.type`) directly from SLF4J MDC with zero brittle grok patterns.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Add `verifyChainIntegrity()` Startup/Health Check
Wire `HashChainAuditLog` as a Spring Bean and expose `GET /api/audit/verify` returning `ChainVerificationResult` (`valid`, `firstBrokenSequence`, `message`) plus `GET /api/audit/events` (tenant-scoped!).

### Assignment 2 — Core *(45 min)*: PostgreSQL Append-Only Hash Chain Table
Write a SQL migration (`audit_events` with `seq BIGSERIAL PRIMARY KEY`, `previous_hash`, `entry_hash`, `audit_chain_head` lock table) + `REVOKE UPDATE, DELETE ON audit_events FROM app_user;` and implement `JdbcHashChainAuditLog` locking the single chain-head row with `SELECT last_hash, last_seq FROM audit_chain_head WHERE chain_id = 'GLOBAL' FOR UPDATE`.

### Assignment 3 — Architect Stretch *(60 min)*: Tool Span Propagation + End-to-End Trace Test
Wrap a simulated multi-step agent run (`agent.run` → `llm.call` → `tool.exec` → `llm.call`) using `ObservationRegistry` and verify via Micrometer's `SimpleObservationRegistry` / `TestObservationRegistry` that all 4 observations emitted cleanly with expected low-cardinality key-values.

### Self-Check Rubric
- [ ] I ran `mvn test` in `day20` and all 3 tests (MDC, Micrometer, Hash-Chain tamper detection) passed.
- [ ] I know which fields belong in **Prometheus tags** vs **MDC logs** vs **audit records**.
- [ ] I understand why length-delimited canonical hashing + external WORM tip anchoring matter.
- [ ] I completed at least Assignment 1.

---

## 9. Day 20 Cheat Sheet & What's Next

```text
Logs:          logging.structured.format.console: ecs + AutoCloseable AgentMdcScope (NO PII!)
Metrics:       LOW cardinality tags ONLY (model, tool, status, outcome) — NEVER runId/userId/orderId!
Traces:        agent.run -> llm.call -> tool.exec via Micrometer ObservationRegistry -> OTel OTLP
Audit Chain:   SHA-256 length-delimited fields + prevHash -> verifyChainIntegrity() + WORM tip anchor!
```

**Coming up on Day 21 (Week 3 Capstone!):** *Enterprise Refund Approval Agent — integrating EVERY Week 3 pattern into one cohesive, thoroughly tested Spring Boot 3.5.16 system.*
