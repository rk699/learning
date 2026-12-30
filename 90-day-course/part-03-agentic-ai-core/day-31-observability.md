# Day 31 — Observability

| Attribute | Details |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 31 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | `AgentCorrelationFilter`, `AgentMdcContext`, `RedactingLogHelper`, `AgentMetricsService` (Micrometer + Actuator), redacted structured logs, and verification tests |
| **Navigation** | [← Day 30 — Guardrails and Prompt Injection](./day-30-guardrails-and-prompt-injection.md) · [Index](../README.md) · [Day 32 — Reliability Patterns →](./day-32-reliability-patterns.md) |

---

## 1. Concept

### Simple English
When an AI agent fails in production — *"Why did this wholesale clerk get a timeout? Which tool retried 3 times? How many tokens did tenant `T-DEL-01` burn today?"* — `System.out.println` is useless. **Observability** gives you visibility into every agent run using four pillars:

1. **Structured Logs (with Correlation IDs):** Every log line carries `correlationId`, `runId`, and `tenantId` via SLF4J MDC so you can trace one request across controllers, tools, and retries.
2. **Metrics (Micrometer + Actuator):** Counters, timers, and distribution summaries tracking tool name, duration, outcome (`SUCCESS`, `FAILURE`, `TIMEOUT`, `BLOCKED`), retry count, and estimated token usage.
3. **Traces / Spans (Correlation Hierarchy):** Parent run ID linked to child tool-call durations (and ready for OpenTelemetry tracing in Part VI).
4. **Audit Trail (Privacy-Safe):** Records *who* triggered *which* tool, *when*, and *with what outcome* — **WITHOUT logging raw prompts, secrets, tokens, or PII by default!**

### Natural Hinglish
Agent debugging sabse dangerous tab hoti hai jab log line mein koi `log.info("Prompt: " + prompt)` likh deta hai. **Bhai, ek galat log line aur tumhara API key, customer phone number, aur Aadhaar number sab Kibana/CloudWatch mein leak ho jaayega!**

Smart backend teams kya log karti hain?
- `correlationId`, `runId`, `tenantId` (MDC mein!)
- `toolName`, `outcome`, `durationMs`, `retryCount`, `tokenEstimate`
- Raw prompt ke badle sirf **`promptLength` aur 12-char `sha256` fingerprint**!
Isse tu support ticket aane par poora flow trace bhi kar lega aur security team bhi khush rahegi.

### Why & When to Use It (and When NOT to)
- **Use observability from Day 1 when:**
  - Any agent calls external LLMs, tools, or databases with variable latency and cost.
  - Multiple tenants or users share the same Spring Boot service.
- **Do NOT:**
  - Put high-cardinality values (`userId`, `runId`, `sku`, raw error text) as **Micrometer metric tags** — that explodes memory inside `MeterRegistry`! High-cardinality IDs belong in **logs and traces**; low-cardinality enums (`toolName`, `outcome`, `stage`) belong in **metrics**.
  - Log raw prompts, system instructions, tool payloads with PII, or `Authorization` headers by default.

---

## 2. Internals (Under the Hood)

1. **SLF4J MDC (`Mapped Diagnostic Context`):** MDC stores key-value pairs in a `ThreadLocal` map tied to the current servlet request thread. `AgentCorrelationFilter` (extending `OncePerRequestFilter`) reads `X-Correlation-Id` and `X-Tenant-Id` (or generates safe UUIDs), generates a unique `runId`, places them into MDC, echoes `X-Correlation-Id` in the HTTP response header, and **ALWAYS clears MDC inside `finally`** so pooled Tomcat threads never leak Tenant A's ID into Tenant B's logs!
2. **Thread-Safe Scoped MDC (`AgentMdcContext`):** When background code updates `runId` or executes inside a test without the Servlet filter, `try (AgentMdcContext ignored = AgentMdcContext.open(...))` restores the previous MDC values on exit — never leaving stale state.
3. **Micrometer `MeterRegistry`:** Spring Boot `3.5.16` auto-configures `MeterRegistry` via `spring-boot-starter-actuator` and exposes `/actuator/metrics`.
   - `agent.runs.total` (Counter, tags: `outcome`)
   - `agent.run.duration` (Timer, tags: `outcome`)
   - `agent.tool.calls.total` (Counter, tags: `tool`, `outcome`)
   - `agent.tool.duration` (Timer, tags: `tool`, `outcome`)
   - `agent.tool.retries.total` (Counter, tags: `tool`)
   - `agent.tokens.estimated` (DistributionSummary, tags: `direction` = `prompt` or `completion`)
4. **Redacting Log Helper (`RedactingLogHelper`):** Computes `prompt.length()`, an estimated token count (`ceil(chars / 4.0)`), and a truncated SHA-256 fingerprint (`HexFormat` from Java 17) so two identical prompts correlate without ever storing plaintext. Any accidental metadata value containing keys like `authorization`, `password`, `apiKey`, `secret`, or `token` is replaced with `[REDACTED]`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    A["HTTP Request + X-Correlation-Id / X-Tenant-Id"] --> B["AgentCorrelationFilter (Sets MDC correlationId, runId, tenantId)"]
    B --> C["ObservedAgentController"]
    C --> D["ObservedAgentService"]
    D --> E["RedactingLogHelper (Hashes Prompt, Strips Secrets)"]
    D --> F["Tool Execution + Retry Loop"]
    F --> G["AgentMetricsService (Micrometer Counters, Timers, Tokens)"]
    G --> H["Actuator /actuator/metrics"]
    E --> I["Structured Console/JSON Logs with MDC"]
    B --> J["finally: MDC.clear() + Set Response Header"]
```

### Package Tree Diff (`com.example.agentic`)

```text
com.example.agentic
└── observability/                                [NEW - Day 31]
    ├── AgentCorrelationFilter.java
    ├── AgentMdcContext.java
    ├── RedactingLogHelper.java
    ├── AgentMetricsService.java
    ├── ObservedAgentService.java
    └── ObservedAgentController.java
src/main/resources/
└── logback-spring.xml                            [NEW - Day 31]
src/test/java/com/example/agentic/observability/  [NEW - Day 31]
└── AgentObservabilityTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

`spring-boot-starter-actuator` (already in the course base `pom.xml`, managed by Spring Boot `3.5.16`) provides Micrometer `MeterRegistry` and Actuator endpoints. Optional: add Prometheus export when deploying to Kubernetes (Part VI):

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<!-- Optional for scraping /actuator/prometheus; version managed by Spring Boot 3.5.16 -->
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-core

management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
  endpoint:
    health:
      show-details: never
  metrics:
    tags:
      application: ${spring.application.name}

agentic:
  observability:
    log-raw-prompts: false
```

### `src/main/resources/logback-spring.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>
    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%thread] corr=%X{correlationId:-none} run=%X{runId:-none} tenant=%X{tenantId:-none} %logger{36} - %msg%n</pattern>
        </encoder>
    </appender>

    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
    </root>
</configuration>
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 MDC Scope Helper & Servlet Filter (`AgentMdcContext.java`, `AgentCorrelationFilter.java`)

```java
package com.example.agentic.observability;

import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;

public final class AgentMdcContext implements AutoCloseable {

    public static final String CORRELATION_ID = "correlationId";
    public static final String RUN_ID = "runId";
    public static final String TENANT_ID = "tenantId";

    private final Map<String, String> previousValues;

    private AgentMdcContext(Map<String, String> previousValues) {
        this.previousValues = previousValues;
    }

    public static AgentMdcContext open(String correlationId, String runId, String tenantId) {
        Map<String, String> previous = new HashMap<>();
        putAndSave(previous, CORRELATION_ID, correlationId);
        putAndSave(previous, RUN_ID, runId);
        putAndSave(previous, TENANT_ID, tenantId);
        return new AgentMdcContext(previous);
    }

    private static void putAndSave(Map<String, String> previous, String key, String value) {
        previous.put(key, MDC.get(key));
        if (value == null || value.isBlank()) {
            MDC.remove(key);
        } else {
            MDC.put(key, value);
        }
    }

    @Override
    public void close() {
        for (Map.Entry<String, String> entry : previousValues.entrySet()) {
            if (entry.getValue() == null) {
                MDC.remove(entry.getKey());
            } else {
                MDC.put(entry.getKey(), entry.getValue());
            }
        }
    }
}
```

```java
package com.example.agentic.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Component
public class AgentCorrelationFilter extends OncePerRequestFilter {

    public static final String HEADER_CORRELATION_ID = "X-Correlation-Id";
    public static final String HEADER_RUN_ID = "X-Run-Id";
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String correlationId = sanitizeOrGenerate(request.getHeader(HEADER_CORRELATION_ID), "corr-");
        String runId = "run-" + UUID.randomUUID().toString().substring(0, 12);
        String tenantId = sanitizeTenant(request.getHeader(HEADER_TENANT_ID));

        response.setHeader(HEADER_CORRELATION_ID, correlationId);
        response.setHeader(HEADER_RUN_ID, runId);

        try (AgentMdcContext ignored = AgentMdcContext.open(correlationId, runId, tenantId)) {
            filterChain.doFilter(request, response);
        }
    }

    private String sanitizeOrGenerate(String headerValue, String prefix) {
        if (headerValue == null || headerValue.isBlank()) {
            return prefix + UUID.randomUUID().toString().substring(0, 12);
        }
        String cleaned = headerValue.replaceAll("[^A-Za-z0-9._\\-]", "");
        if (cleaned.isEmpty()) {
            return prefix + UUID.randomUUID().toString().substring(0, 12);
        }
        return cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
    }

    private String sanitizeTenant(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            return "default-tenant";
        }
        String cleaned = headerValue.replaceAll("[^A-Za-z0-9_\\-]", "");
        if (cleaned.isEmpty()) {
            return "default-tenant";
        }
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }
}
```

### 5.2 Redacting Log Helper (`RedactingLogHelper.java`)

```java
package com.example.agentic.observability;

import org.slf4j.Logger;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Component
public class RedactingLogHelper {

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "prompt", "rawprompt", "systemprompt", "completion", "rawoutput",
            "password", "passwd", "secret", "apikey", "api_key",
            "token", "authorization", "cookie", "email", "phone"
    );

    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return (int) Math.ceil(text.length() / 4.0);
    }

    public String fingerprint(String text) {
        if (text == null || text.isEmpty()) {
            return "empty";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 12);
        } catch (NoSuchAlgorithmException ex) {
            return "hash-unavailable";
        }
    }

    public void logRunStarted(Logger log, String stage, String rawPrompt) {
        int length = rawPrompt == null ? 0 : rawPrompt.length();
        int estTokens = estimateTokens(rawPrompt);
        String promptHash = fingerprint(rawPrompt);
        log.info("event=agent_run_started stage={} promptChars={} promptTokensEst={} promptSha={}",
                stage, length, estTokens, promptHash);
    }

    public void logToolOutcome(
            Logger log,
            String toolName,
            String outcome,
            long durationMs,
            int retryCount,
            int promptTokensEst,
            int completionTokensEst
    ) {
        log.info(
                "event=agent_tool_call tool={} outcome={} durationMs={} retries={} promptTokensEst={} completionTokensEst={}",
                safeLabel(toolName), safeLabel(outcome), durationMs, retryCount, promptTokensEst, completionTokensEst
        );
    }

    public void logRunCompleted(
            Logger log,
            String outcome,
            long totalDurationMs,
            int totalRetries,
            int totalTokensEst
    ) {
        log.info(
                "event=agent_run_completed outcome={} durationMs={} retries={} totalTokensEst={}",
                safeLabel(outcome), totalDurationMs, totalRetries, totalTokensEst
        );
    }

    public Map<String, String> sanitizeAuditAttributes(Map<String, String> rawAttributes) {
        Map<String, String> safe = new LinkedHashMap<>();
        if (rawAttributes == null) {
            return safe;
        }
        for (Map.Entry<String, String> entry : rawAttributes.entrySet()) {
            String key = entry.getKey() == null ? "unknown" : entry.getKey();
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (SENSITIVE_KEYS.contains(lowerKey) || lowerKey.contains("secret") || lowerKey.contains("password")) {
                safe.put(key, "[REDACTED]");
            } else {
                safe.put(key, safeLabel(entry.getValue()));
            }
        }
        return safe;
    }

    private String safeLabel(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        String singleLine = value.replace('\n', '_').replace('\r', '_');
        return singleLine.length() > 80 ? singleLine.substring(0, 80) : singleLine;
    }
}
```

### 5.3 Micrometer Metrics Service (`AgentMetricsService.java`)

```java
package com.example.agentic.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class AgentMetricsService {

    private final MeterRegistry meterRegistry;

    public AgentMetricsService(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordToolCall(
            String toolName,
            String outcome,
            long durationMs,
            int retryCount,
            int promptTokensEst,
            int completionTokensEst
    ) {
        String safeTool = normalizeTag(toolName);
        String safeOutcome = normalizeTag(outcome);

        Counter.builder("agent.tool.calls.total")
                .description("Total number of agent tool invocations")
                .tag("tool", safeTool)
                .tag("outcome", safeOutcome)
                .register(meterRegistry)
                .increment();

        Timer.builder("agent.tool.duration")
                .description("Duration of agent tool invocations")
                .tag("tool", safeTool)
                .tag("outcome", safeOutcome)
                .register(meterRegistry)
                .record(Duration.ofMillis(Math.max(0L, durationMs)));

        if (retryCount > 0) {
            Counter.builder("agent.tool.retries.total")
                    .description("Total retry attempts across agent tool invocations")
                    .tag("tool", safeTool)
                    .register(meterRegistry)
                    .increment(retryCount);
        }

        recordTokenEstimate("prompt", promptTokensEst);
        recordTokenEstimate("completion", completionTokensEst);
    }

    public void recordRunOutcome(String outcome, long durationMs) {
        String safeOutcome = normalizeTag(outcome);

        Counter.builder("agent.runs.total")
                .description("Total completed agent runs")
                .tag("outcome", safeOutcome)
                .register(meterRegistry)
                .increment();

        Timer.builder("agent.run.duration")
                .description("End-to-end duration of agent runs")
                .tag("outcome", safeOutcome)
                .register(meterRegistry)
                .record(Duration.ofMillis(Math.max(0L, durationMs)));
    }

    private void recordTokenEstimate(String direction, int tokenCount) {
        if (tokenCount <= 0) {
            return;
        }
        DistributionSummary.builder("agent.tokens.estimated")
                .description("Estimated token usage per tool/model step")
                .baseUnit("tokens")
                .tag("direction", direction)
                .register(meterRegistry)
                .record(tokenCount);
    }

    private String normalizeTag(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        return raw.toLowerCase().replaceAll("[^a-z0-9_\\-]", "_");
    }
}
```

### 5.4 Observed Service & Controller (`ObservedAgentService.java`, `ObservedAgentController.java`)

```java
package com.example.agentic.observability;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class ObservedAgentService {

    private static final Logger log = LoggerFactory.getLogger(ObservedAgentService.class);

    private final AgentMetricsService metricsService;
    private final RedactingLogHelper logHelper;

    public ObservedAgentService(AgentMetricsService metricsService, RedactingLogHelper logHelper) {
        this.metricsService = metricsService;
        this.logHelper = logHelper;
    }

    public ObservedRunResponse executeLookup(ObservedRunRequest request) {
        long runStartNanos = System.nanoTime();
        logHelper.logRunStarted(log, "inventory_lookup", request.prompt());

        String toolName = "get_inventory_stock";
        long toolStartNanos = System.nanoTime();
        int retryCount = Boolean.TRUE.equals(request.simulateTransientRetry()) ? 1 : 0;
        String outcome = Boolean.TRUE.equals(request.simulateFailure()) ? "FAILURE" : "SUCCESS";

        String answer = "SUCCESS".equals(outcome)
                ? "Authoritative stock check completed for SKU " + request.sku() + ": 42 bags available."
                : "Unable to complete stock lookup right now; please retry later.";

        long toolDurationMs = (System.nanoTime() - toolStartNanos) / 1_000_000L;
        int promptTokens = logHelper.estimateTokens(request.prompt());
        int completionTokens = logHelper.estimateTokens(answer);

        metricsService.recordToolCall(toolName, outcome, toolDurationMs, retryCount, promptTokens, completionTokens);
        logHelper.logToolOutcome(log, toolName, outcome, toolDurationMs, retryCount, promptTokens, completionTokens);

        Map<String, String> audit = logHelper.sanitizeAuditAttributes(Map.of(
                "tool", toolName,
                "outcome", outcome,
                "prompt", request.prompt() == null ? "" : request.prompt(),
                "apiKey", "never-print-this"
        ));
        log.info("event=agent_audit attributes={}", audit);

        long totalDurationMs = (System.nanoTime() - runStartNanos) / 1_000_000L;
        metricsService.recordRunOutcome(outcome, totalDurationMs);
        logHelper.logRunCompleted(log, outcome, totalDurationMs, retryCount, promptTokens + completionTokens);

        return new ObservedRunResponse(
                MDC.get(AgentMdcContext.CORRELATION_ID),
                MDC.get(AgentMdcContext.RUN_ID),
                MDC.get(AgentMdcContext.TENANT_ID),
                outcome,
                retryCount,
                promptTokens + completionTokens,
                answer
        );
    }

    public record ObservedRunRequest(
            String sku,
            String prompt,
            Boolean simulateTransientRetry,
            Boolean simulateFailure
    ) {
    }

    public record ObservedRunResponse(
            String correlationId,
            String runId,
            String tenantId,
            String outcome,
            int retryCount,
            int estimatedTotalTokens,
            String answer
    ) {
    }
}
```

```java
package com.example.agentic.observability;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/observed")
public class ObservedAgentController {

    private final ObservedAgentService service;

    public ObservedAgentController(ObservedAgentService service) {
        this.service = service;
    }

    @PostMapping("/lookup")
    public ObservedAgentService.ObservedRunResponse lookup(
            @RequestBody ObservedAgentService.ObservedRunRequest request
    ) {
        return service.executeLookup(request);
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
REM Run observability unit tests (verifies Micrometer + redaction)
mvn test -Dtest=AgentObservabilityTest

REM Start app
mvn spring-boot:run

REM Send request with custom correlation & tenant headers
curl -i -X POST http://localhost:8080/api/v1/observed/lookup ^
  -H "Content-Type: application/json" ^
  -H "X-Correlation-Id: corr-wholesale-101" ^
  -H "X-Tenant-Id: store-delhi-01" ^
  -d "{\"sku\":\"RICE-BASMATI-25KG\",\"prompt\":\"Check rice stock password=supersecret\",\"simulateTransientRetry\":true,\"simulateFailure\":false}"

REM Query Actuator custom metrics
curl http://localhost:8080/actuator/metrics/agent.tool.calls.total
curl http://localhost:8080/actuator/metrics/agent.tool.retries.total
curl http://localhost:8080/actuator/metrics/agent.tokens.estimated
```

### PowerShell

```powershell
# Run request and inspect correlation headers echoed back
curl.exe -i -X POST "http://localhost:8080/api/v1/observed/lookup" `
  -H "Content-Type: application/json" `
  -H "X-Correlation-Id: corr-wholesale-102" `
  -H "X-Tenant-Id: store-mumbai-02" `
  -d '{"sku":"OIL-SUNFLOWER-15L","prompt":"Check oil stock secret=abc123","simulateTransientRetry":false,"simulateFailure":false}'

# Inspect Micrometer metric JSON
curl.exe -s "http://localhost:8080/actuator/metrics/agent.tool.calls.total"
```

---

## 7. Expected Output

### Console Log (Notice: NO raw prompt, NO `supersecret`, MDC populated!)
```text
2026-01-16 11:02:14.205 INFO  [http-nio-8080-exec-1] corr=corr-wholesale-101 run=run-a1b2c3d4e5f6 tenant=store-delhi-01 c.e.a.o.ObservedAgentService - event=agent_run_started stage=inventory_lookup promptChars=37 promptTokensEst=10 promptSha=9e4b1c88d02a
2026-01-16 11:02:14.207 INFO  [http-nio-8080-exec-1] corr=corr-wholesale-101 run=run-a1b2c3d4e5f6 tenant=store-delhi-01 c.e.a.o.ObservedAgentService - event=agent_tool_call tool=get_inventory_stock outcome=SUCCESS durationMs=1 retries=1 promptTokensEst=10 completionTokensEst=19
2026-01-16 11:02:14.207 INFO  [http-nio-8080-exec-1] corr=corr-wholesale-101 run=run-a1b2c3d4e5f6 tenant=store-delhi-01 c.e.a.o.ObservedAgentService - event=agent_audit attributes={tool=get_inventory_stock, outcome=SUCCESS, prompt=[REDACTED], apiKey=[REDACTED]}
2026-01-16 11:02:14.208 INFO  [http-nio-8080-exec-1] corr=corr-wholesale-101 run=run-a1b2c3d4e5f6 tenant=store-delhi-01 c.e.a.o.ObservedAgentService - event=agent_run_completed outcome=SUCCESS durationMs=3 retries=1 totalTokensEst=29
```

### `/actuator/metrics/agent.tool.calls.total`
```json
{
  "name": "agent.tool.calls.total",
  "description": "Total number of agent tool invocations",
  "measurements": [{ "statistic": "COUNT", "value": 1.0 }],
  "availableTags": [
    { "tag": "outcome", "values": ["success"] },
    { "tag": "tool", "values": ["get_inventory_stock"] }
  ]
}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/observability/AgentObservabilityTest.java`

```java
package com.example.agentic.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentObservabilityTest {

    @Test
    void recordsMicrometerMetricsAndNeverLogsRawPromptOrSecret() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AgentMetricsService metricsService = new AgentMetricsService(registry);
        RedactingLogHelper logHelper = new RedactingLogHelper();
        ObservedAgentService service = new ObservedAgentService(metricsService, logHelper);

        Logger serviceLogger = (Logger) LoggerFactory.getLogger(ObservedAgentService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        serviceLogger.addAppender(appender);

        String secretPrompt = "Check rice stock with top-secret sk-LIVE999999999999";
        try (AgentMdcContext ignored = AgentMdcContext.open("corr-test-1", "run-test-1", "tenant-a")) {
            ObservedAgentService.ObservedRunResponse response = service.executeLookup(
                    new ObservedAgentService.ObservedRunRequest("RICE-BASMATI-25KG", secretPrompt, true, false)
            );
            assertEquals("corr-test-1", response.correlationId());
            assertEquals("run-test-1", response.runId());
            assertEquals("tenant-a", response.tenantId());
            assertEquals("SUCCESS", response.outcome());
            assertEquals(1, response.retryCount());
        } finally {
            serviceLogger.detachAppender(appender);
            appender.stop();
        }

        // Verify MDC was restored/cleared cleanly after try-with-resources
        assertNull(MDC.get(AgentMdcContext.CORRELATION_ID));
        assertNull(MDC.get(AgentMdcContext.RUN_ID));

        // Verify Micrometer metrics
        assertEquals(1.0, registry.get("agent.tool.calls.total")
                .tag("tool", "get_inventory_stock")
                .tag("outcome", "success")
                .counter().count());
        assertEquals(1.0, registry.get("agent.tool.retries.total")
                .tag("tool", "get_inventory_stock")
                .counter().count());
        assertEquals(1.0, registry.get("agent.runs.total")
                .tag("outcome", "success")
                .counter().count());
        assertTrue(registry.get("agent.tokens.estimated")
                .tag("direction", "prompt")
                .summary().totalAmount() > 0);

        // Verify zero raw prompt or secret leaked into logs
        List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertFalse(messages.isEmpty());
        for (String message : messages) {
            assertFalse(message.contains("sk-LIVE999999999999"), "Secret leaked in log: " + message);
            assertFalse(message.contains("Check rice stock"), "Raw prompt leaked in log: " + message);
            assertFalse(message.contains("never-print-this"), "API key leaked in log: " + message);
        }
        assertTrue(messages.stream().anyMatch(m -> m.contains("prompt=[REDACTED]")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("apiKey=[REDACTED]")));
    }

    @Test
    void recordsFailureOutcomeSeparatelyFromSuccess() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObservedAgentService service = new ObservedAgentService(
                new AgentMetricsService(registry),
                new RedactingLogHelper()
        );

        ObservedAgentService.ObservedRunResponse response = service.executeLookup(
                new ObservedAgentService.ObservedRunRequest("DAL-TOOR-30KG", "Check dal", false, true)
        );
        assertEquals("FAILURE", response.outcome());
        assertEquals(1.0, registry.get("agent.tool.calls.total")
                .tag("tool", "get_inventory_stock")
                .tag("outcome", "failure")
                .counter().count());
    }
}
```

---

## 9. Common Errors & Debugging

1. **MDC values appear as `none` on pooled threads or wrong tenant appears on a later request.**
   - **Cause:** Forgot to clear MDC in `finally` (or spawned an async thread without copying MDC).
   - **Fix:** Always use `try (AgentMdcContext ignored = AgentMdcContext.open(...))` and explicitly pass context when delegating to `ExecutorService`.
2. **Prometheus/Micrometer memory grows continuously.**
   - **Cause:** Adding `runId`, `correlationId`, `sku`, or raw user ID as a Micrometer `.tag(...)`.
   - **Fix:** Keep metric tags strictly low-cardinality (`tool`, `outcome`, `direction`); put `runId` and `correlationId` in logs/traces only.
3. **`/actuator/metrics` returns `404`.**
   - **Cause:** Spring Boot Actuator only exposes `health` over HTTP by default.
   - **Fix:** Configure `management.endpoints.web.exposure.include: health,info,metrics` in `application.yml`.
4. **Log injection (`\n` / `\r`) breaks log parsers.**
   - **Cause:** Untrusted header or tool name contains newline characters.
   - **Fix:** Strip control characters in `AgentCorrelationFilter` and `RedactingLogHelper.safeLabel(...)`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Day 31) | Production |
| :--- | :--- | :--- |
| **Log format** | Human-readable pattern with MDC keys | Structured JSON logs (`logback-spring.xml` JSON encoder) shipped to Loki/ELK/Datadog |
| **Metrics** | Local Actuator `/actuator/metrics` | Scraped via `/actuator/prometheus` into Prometheus + Grafana dashboards & SLO alerts |
| **Token count** | `chars / 4.0` estimate | Actual provider `prompt_eval_count` / `eval_count` returned by Ollama or LLM API |
| **Tracing** | `correlationId` + `runId` in MDC | OpenTelemetry / Micrometer Tracing exporting spans to Jaeger/Tempo |

**Tied to the 12 Engineering Rules:**
- **Rule 8 (Never log secrets):** `RedactingLogHelper` hashes prompts and masks credentials by default; unit tests enforce this guarantee.
- **Rule 6 (Bound budgets):** `agent.tokens.estimated` and `agent.tool.retries.total` let ops alert before latency or cost spirals.
- **Rule 11 (Separate prototype vs prod):** Clearly separates local `chars/4` estimates and console formatting from provider token counts and JSON/OTel pipelines.

---

## 11. Real-World Example

During peak morning wholesale billing, store clerks report slow stock lookups. Opening Grafana shows `agent.tool.duration{tool="get_inventory_stock"}` p95 jumped from `120 ms` to `4.8 s` while `agent.tool.retries.total` spiked 10x — all tagged under `outcome=success` after retry. Filtering logs by `corr=corr-wholesale-101` pinpoints the exact upstream inventory DB slowdown **without exposing a single clerk's customer query or JWT token**.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Distinguish logs, metrics, traces, and audit events.
2. **10 min — Architecture:** Check MDC lifecycle inside `OncePerRequestFilter`.
3. **40 min — Coding:** Implement `observability` package + `logback-spring.xml`.
4. **15 min — Testing:** Run `AgentObservabilityTest` and inspect `/actuator/metrics/agent.tool.calls.total`.
5. **10 min — Notes:** Write down your top 3 low-cardinality metric tags vs high-cardinality log fields.

### Assignment
- Add a Micrometer counter `agent.guardrail.blocks.total` tagged by `rule_code` (from Day 30) so ops can spot prompt injection spikes immediately.
- Add `tenant` header validation test to `AgentCorrelationFilter` verifying malicious `\r\n` characters are stripped.

### Definition of Done
- [ ] `AgentCorrelationFilter` sets and clears `correlationId`, `runId`, and `tenantId` in MDC.
- [ ] `AgentMetricsService` exposes tool count, duration, retries, run outcome, and token estimates on `/actuator/metrics`.
- [ ] `RedactingLogHelper` never logs raw prompts or secrets.
- [ ] `AgentObservabilityTest` verifies BOTH metrics AND zero secret leakage using Logback `ListAppender`.

---

## 13. Interview Questions

1. **Why must you avoid putting `correlationId` or `userId` in Micrometer metric tags?**
   *Every unique tag value creates a new time series in memory (cardinality explosion), which can OOM the JVM and crash Prometheus. Put unique IDs in logs and traces, and keep metric tags bounded enums.*
2. **Why is `finally` (or `AutoCloseable`) mandatory when using SLF4J MDC in Spring Boot?**
   *Servlet containers reuse worker threads across requests. Without clearing/restoring MDC, a later request from another user/tenant inherits stale correlation IDs and tenant context.*
3. **How can you debug a bad prompt if you are forbidden from logging raw prompts?**
   *Log prompt length, estimated tokens, truncated SHA-256 hash, guardrail rule codes, tool names, outcomes, and timings. For authorized investigations, store encrypted opt-in audit payloads separately with strict RBAC and TTL retention.*
4. **What is the difference between `Counter`, `Timer`, and `DistributionSummary` in Micrometer?**
   *`Counter` monotonically counts occurrences (e.g. tool calls, retries); `Timer` measures count + total time + latency distribution for durations; `DistributionSummary` tracks distributions of non-time values like token counts or payload bytes.*
5. **How do you automatically test that a class never logs secrets?**
   *Attach Logback's `ListAppender<ILoggingEvent>` to the target class logger in a JUnit 5 test, run the method with a synthetic secret string, and assert none of the captured log events contain it.*
