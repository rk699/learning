# Day 61 — Monitoring

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 61 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Actuator + Micrometer Prometheus integration, `AgentTelemetryService` (LLM latency, timeouts, tool failures, queue depth, tokens), `prometheus.yml`, PromQL alert rules, Grafana dashboard JSON, alert runbook table, and unit tests |
| **Navigation** | [← Day 60 — CI/CD](./day-60-ci-cd.md) · [Index](../README.md) · [Day 62 — Evaluation in CI →](./day-62-evaluation-in-ci.md) |

---

## 1. Concept

### Simple English
Shipping an AI service without monitoring is flying blind. On Day 31 we built MDC correlation IDs, redacted logging, and basic Micrometer metrics. Today we wire **full production monitoring**:
- **Three Telemetry Signals:**
  - **Metrics:** Aggregated numeric time series in Prometheus (fast alerting & dashboards).
  - **Logs:** Structured redacted JSON events with `correlationId` / `runId` (root-cause debugging).
  - **Traces:** Distributed latency breakdown across API → Queue → Worker → Tool → LLM (e.g., Micrometer Tracing + OpenTelemetry).
- **RED (Services):** **R**ate, **E**rrors, **D**uration.
- **USE (Infrastructure):** **U**tilization, **S**aturation, **E**rrors (CPU, JVM heap, DB pool, queue depth).
- **Agent-Specific Metrics:** LLM p95 latency, model timeouts, tool failures, queue depth, prompt/completion token burn, and fallback activation rate.
- **Alerts + Runbooks:** Every alert that wakes an engineer at 2 AM **must** link to a concrete runbook saying what broke and the first 3 diagnostic commands.

### Natural Hinglish
Normal microservice sirf `HTTP 500` dekh kar monitor ho jaati hai. **AI service mein HTTP `200 OK` aa raha hota hai par andar se LLM 12 second le raha hai, tool 30% fail ho raha hai, ya token cost 5x blast ho gayi hai!**

Isliye Prometheus mein hum specifically yeh signals scrape karte hain:
- `agent_llm_duration_seconds` (p50 / p95 / p99 latency)
- `agent_llm_timeouts_total` (model hang/timeout spikes)
- `agent_tool_failures_total` (kaunsa tool aur kis reason se fail hua)
- `agent_queue_depth` (live Gauge — workers peeche pad rahe hain kya?)
- `agent_llm_tokens_total` (cost aur abuse spike detection)

Yaad rakhna: **Metric tags mein kabhi `userId`, `runId`, ya `prompt` mat daalna** — warna cardinality explosion se Prometheus aur JVM dono OOM ho jaayenge!

### Why & When to Use It (and When NOT to)
- **Use Prometheus + Grafana + Alertmanager when:**
  - Running multi-pod Spring Boot services needing SLO tracking, autoscaling inputs, and automated paging.
- **Do NOT:**
  - Create noisy alerts on transient single timeouts — alert on **sustained rates/windows** (`for: 5m`) tied to user impact.
  - Expose `/actuator/prometheus` publicly on the internet; restrict it to an internal cluster scrape network or separate management port!

---

## 2. Internals (Under the Hood)

1. **`micrometer-registry-prometheus`:** Auto-configures `/actuator/prometheus` in Prometheus text exposition format (version managed cleanly by Spring Boot `3.5.16`).
2. **Histogram Buckets (`publishPercentileHistogram` + `serviceLevelObjectives`):**
   - Computing accurate p95/p99 across multiple API/worker Pods requires **histogram buckets** (`_bucket{le="..."}`) aggregated in Prometheus via `histogram_quantile(0.95, sum by (le) (rate(...)))` — client-side percentiles cannot be averaged across Pods!
3. **Live `Gauge` for Queue Depth:**
   - Bound directly to an `AtomicInteger` (or DB/Redis cached count refreshed every 5s — never run heavy `COUNT(*)` SQL inside every Prometheus scrape!).
4. **Low-Cardinality Tag Discipline:**
   - Allowed tags: `model` (2–3 values), `outcome` (`success`, `timeout`, `error`, `fallback`), `tool` (fixed allowlist), `direction` (`prompt`, `completion`).
   - Forbidden tags: `tenantId` (if thousands), `userId`, `jobId`, `correlationId`, raw error messages.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    API["API Pods (/actuator/prometheus)"] --> PROM["Prometheus Scraper (15s interval)"]
    WRK["Worker Pods (/actuator/prometheus)"] --> PROM
    PROM --> GRAF["Grafana Dashboard (RED + USE + Agent Panels)"]
    PROM --> AM["Alertmanager (agentic-alerts.yml)"]
    AM --> ONCALL["Slack / PagerDuty + Runbook Link"]
```

### Project File Tree Diff

```text
monitoring/                                             [NEW - Day 61]
├── prometheus.yml
├── alerts/agentic-alerts.yml
└── grafana/agentic-ai-dashboard.json
src/main/java/com/example/agentic/monitoring/           [NEW - Day 61]
├── AgentTelemetryService.java
├── AgentQueueMonitor.java
└── TelemetryDemoController.java
src/test/java/com/example/agentic/monitoring/           [NEW - Day 61]
└── AgentTelemetryServiceTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Managed by Spring Boot `3.5.16`)

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

### `src/main/resources/application.yml` (Actuator Prometheus Snippet)

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
  metrics:
    tags:
      application: ${spring.application.name}
      role: ${agentic.deployment.role:combined}
    distribution:
      percentiles-histogram:
        http.server.requests: true
        agent.llm.duration: true
```

> **Security Tip:** In Kubernetes, expose `prometheus` on a cluster-internal port (`management.server.port: 9091`) and block `9091` at the Ingress so external callers cannot scrape metrics.

### `monitoring/prometheus.yml`

```yaml
global:
  scrape_interval: 15s
  evaluation_interval: 15s

rule_files:
  - /etc/prometheus/alerts/agentic-alerts.yml

scrape_configs:
  - job_name: agentic-api
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["host.docker.internal:8080"]
        labels:
          service: agentic-api

  - job_name: agentic-worker
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["host.docker.internal:8081"]
        labels:
          service: agentic-worker
```

### `monitoring/alerts/agentic-alerts.yml`

```yaml
groups:
  - name: agentic-ai-production-alerts
    rules:
      - alert: AgentLlmHighP95Latency
        expr: histogram_quantile(0.95, sum by (le, model) (rate(agent_llm_duration_seconds_bucket[5m]))) > 8
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "LLM p95 latency exceeded 8s for model {{ $labels.model }}"
          runbook: "https://docs.internal/runbooks/llm-latency"

      - alert: AgentLlmTimeoutSpike
        expr: (sum(rate(agent_llm_timeouts_total[5m])) / clamp_min(sum(rate(agent_llm_requests_total[5m])), 0.001)) > 0.05
        for: 3m
        labels:
          severity: critical
        annotations:
          summary: "LLM timeout ratio exceeded 5% over 3 minutes"
          runbook: "https://docs.internal/runbooks/llm-timeouts"

      - alert: AgentToolFailureRateHigh
        expr: (sum by (tool) (rate(agent_tool_failures_total[5m])) / clamp_min(sum by (tool) (rate(agent_tool_calls_total[5m])), 0.001)) > 0.10
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "Tool {{ $labels.tool }} failure rate above 10%"
          runbook: "https://docs.internal/runbooks/tool-failures"

      - alert: AgentQueueDepthSaturated
        expr: agent_queue_depth > 200
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "Pending AI workflow queue depth exceeded 200 jobs"
          runbook: "https://docs.internal/runbooks/queue-backlog"

      - alert: AgentJvmHeapPressure
        expr: (sum by (instance) (jvm_memory_used_bytes{area="heap"}) / sum by (instance) (jvm_memory_max_bytes{area="heap"})) > 0.85
        for: 5m
        labels:
          severity: critical
        annotations:
          summary: "JVM heap above 85% on {{ $labels.instance }}"
          runbook: "https://docs.internal/runbooks/jvm-heap"
```

### `monitoring/grafana/agentic-ai-dashboard.json`

```json
{
  "title": "Agentic AI Production Overview",
  "uid": "agentic-ai-prod-v1",
  "schemaVersion": 39,
  "refresh": "15s",
  "time": { "from": "now-1h", "to": "now" },
  "panels": [
    {
      "id": 1,
      "type": "timeseries",
      "title": "HTTP Request Rate (RED)",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 0 },
      "targets": [
        { "expr": "sum by (status) (rate(http_server_requests_seconds_count[5m]))", "legendFormat": "HTTP {{status}}" }
      ]
    },
    {
      "id": 2,
      "type": "timeseries",
      "title": "LLM Latency p50 / p95 / p99",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 0 },
      "targets": [
        { "expr": "histogram_quantile(0.50, sum by (le) (rate(agent_llm_duration_seconds_bucket[5m])))", "legendFormat": "p50" },
        { "expr": "histogram_quantile(0.95, sum by (le) (rate(agent_llm_duration_seconds_bucket[5m])))", "legendFormat": "p95" },
        { "expr": "histogram_quantile(0.99, sum by (le) (rate(agent_llm_duration_seconds_bucket[5m])))", "legendFormat": "p99" }
      ]
    },
    {
      "id": 3,
      "type": "timeseries",
      "title": "LLM Timeouts & Fallback Rate",
      "gridPos": { "h": 8, "w": 8, "x": 0, "y": 8 },
      "targets": [
        { "expr": "sum(rate(agent_llm_timeouts_total[5m]))", "legendFormat": "timeouts/s" },
        { "expr": "sum(rate(agent_llm_requests_total{outcome=\"fallback\"}[5m]))", "legendFormat": "fallbacks/s" }
      ]
    },
    {
      "id": 4,
      "type": "timeseries",
      "title": "Tool Failures by Tool",
      "gridPos": { "h": 8, "w": 8, "x": 8, "y": 8 },
      "targets": [
        { "expr": "sum by (tool) (rate(agent_tool_failures_total[5m]))", "legendFormat": "{{tool}}" }
      ]
    },
    {
      "id": 5,
      "type": "stat",
      "title": "Live Queue Depth",
      "gridPos": { "h": 8, "w": 8, "x": 16, "y": 8 },
      "targets": [
        { "expr": "sum(agent_queue_depth)", "legendFormat": "queued jobs" }
      ]
    },
    {
      "id": 6,
      "type": "timeseries",
      "title": "Token Usage per Second (Cost Signal)",
      "gridPos": { "h": 8, "w": 12, "x": 0, "y": 16 },
      "targets": [
        { "expr": "sum by (direction, model) (rate(agent_llm_tokens_total[5m]))", "legendFormat": "{{model}} {{direction}}" }
      ]
    },
    {
      "id": 7,
      "type": "timeseries",
      "title": "JVM Heap Utilization (USE)",
      "gridPos": { "h": 8, "w": 12, "x": 12, "y": 16 },
      "targets": [
        { "expr": "sum by (instance) (jvm_memory_used_bytes{area=\"heap\"}) / sum by (instance) (jvm_memory_max_bytes{area=\"heap\"})", "legendFormat": "{{instance}}" }
      ]
    }
  ]
}
```

### Alert Runbook Quick Reference

| Alert | Probable Cause | First 3 Actions |
| :--- | :--- | :--- |
| `AgentLlmHighP95Latency` | Model host CPU/GPU saturated or oversized prompt | 1) Check Ollama host CPU/RAM; 2) Inspect `agent_llm_tokens_total{direction="prompt"}`; 3) Cap max prompt tokens or scale workers |
| `AgentLlmTimeoutSpike` | LLM outage or network blip | 1) Probe `/api/tags` on LLM host; 2) Verify fallback rate is absorbing errors; 3) Activate degraded mode (Day 65) if sustained |
| `AgentToolFailureRateHigh` | Downstream ERP/DB error or bad model args | 1) Filter logs by `tool=<name>` & `outcome=failure`; 2) Check downstream status; 3) Pause mutating tools if schema drifted |
| `AgentQueueDepthSaturated` | Worker pods down or slow upstream | 1) Check `kubectl get pods -l role=worker`; 2) Scale worker replicas; 3) Inspect DLQ / stuck claims |
| `AgentJvmHeapPressure` | Memory leak, huge PDF buffering, or high concurrency | 1) Check heap/GC trend; 2) Verify streaming file parsing & payload limits; 3) Capture heap dump before restarting |

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/monitoring/AgentQueueMonitor.java`

```java
package com.example.agentic.monitoring;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

@Component
public class AgentQueueMonitor {

    private final AtomicInteger currentQueueDepth = new AtomicInteger(0);

    public AgentQueueMonitor(MeterRegistry meterRegistry) {
        Gauge.builder("agent.queue.depth", currentQueueDepth, AtomicInteger::get)
                .description("Cached count of queued AI workflow jobs awaiting worker pickup")
                .register(meterRegistry);
    }

    public void updateQueueDepth(int depth) {
        currentQueueDepth.set(Math.max(0, depth));
    }

    public int getCurrentQueueDepth() {
        return currentQueueDepth.get();
    }
}
```

### `src/main/java/com/example/agentic/monitoring/AgentTelemetryService.java`

```java
package com.example.agentic.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Set;

@Service
public class AgentTelemetryService {

    private static final Set<String> ALLOWED_OUTCOMES = Set.of("success", "timeout", "error", "fallback");
    private static final Set<String> ALLOWED_DIRECTIONS = Set.of("prompt", "completion");

    private final MeterRegistry meterRegistry;

    public AgentTelemetryService(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordLlmCall(
            String model,
            String outcome,
            Duration latency,
            int promptTokens,
            int completionTokens
    ) {
        String safeModel = sanitizeTag(model, "unknown");
        String safeOutcome = ALLOWED_OUTCOMES.contains(outcome) ? outcome : "error";

        Counter.builder("agent.llm.requests")
                .description("Total LLM calls by model and outcome")
                .tag("model", safeModel)
                .tag("outcome", safeOutcome)
                .register(meterRegistry)
                .increment();

        Timer.builder("agent.llm.duration")
                .description("LLM request latency")
                .tag("model", safeModel)
                .tag("outcome", safeOutcome)
                .serviceLevelObjectives(
                        Duration.ofMillis(500),
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(8),
                        Duration.ofSeconds(15)
                )
                .publishPercentileHistogram(true)
                .register(meterRegistry)
                .record(latency);

        if ("timeout".equals(safeOutcome)) {
            Counter.builder("agent.llm.timeouts")
                    .description("Total LLM timeout occurrences")
                    .tag("model", safeModel)
                    .register(meterRegistry)
                    .increment();
        }

        recordTokens(safeModel, "prompt", promptTokens);
        recordTokens(safeModel, "completion", completionTokens);
    }

    public void recordToolCall(String toolName, boolean success) {
        String safeTool = sanitizeTag(toolName, "unknown_tool");
        String outcome = success ? "success" : "failure";

        Counter.builder("agent.tool.calls")
                .description("Total tool invocations")
                .tag("tool", safeTool)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();

        if (!success) {
            Counter.builder("agent.tool.failures")
                    .description("Total failed tool invocations")
                    .tag("tool", safeTool)
                    .register(meterRegistry)
                    .increment();
        }
    }

    private void recordTokens(String model, String direction, int tokenCount) {
        if (tokenCount <= 0 || !ALLOWED_DIRECTIONS.contains(direction)) {
            return;
        }
        Counter.builder("agent.llm.tokens")
                .description("Total LLM tokens processed")
                .tag("model", model)
                .tag("direction", direction)
                .register(meterRegistry)
                .increment(tokenCount);
    }

    private String sanitizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String normalized = raw.trim().toLowerCase().replaceAll("[^a-z0-9_.:-]", "_");
        return normalized.length() > 32 ? normalized.substring(0, 32) : normalized;
    }
}
```

### `src/main/java/com/example/agentic/monitoring/TelemetryDemoController.java`

```java
package com.example.agentic.monitoring;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/telemetry-demo")
public class TelemetryDemoController {

    private final AgentTelemetryService telemetryService;
    private final AgentQueueMonitor queueMonitor;

    public TelemetryDemoController(AgentTelemetryService telemetryService, AgentQueueMonitor queueMonitor) {
        this.telemetryService = telemetryService;
        this.queueMonitor = queueMonitor;
    }

    @PostMapping("/simulate")
    public Map<String, Object> simulate(
            @RequestParam(defaultValue = "qwen3:4b") String model,
            @RequestParam(defaultValue = "success") String outcome,
            @RequestParam(defaultValue = "1250") long latencyMs,
            @RequestParam(defaultValue = "14") int queueDepth
    ) {
        telemetryService.recordLlmCall(model, outcome, Duration.ofMillis(latencyMs), 280, 95);
        telemetryService.recordToolCall("get_inventory_stock", !"error".equals(outcome));
        queueMonitor.updateQueueDepth(queueDepth);
        return Map.of(
                "recorded", true,
                "model", model,
                "outcome", outcome,
                "queueDepth", queueMonitor.getCurrentQueueDepth()
        );
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Start Prometheus locally with your scrape config and alert rules
docker run --rm -d --name agentic-prom -p 9090:9090 ^
  --add-host=host.docker.internal:host-gateway ^
  -v "%cd%\monitoring\prometheus.yml:/etc/prometheus/prometheus.yml:ro" ^
  -v "%cd%\monitoring\alerts:/etc/prometheus/alerts:ro" ^
  prom/prometheus:v2.55.1

rem Simulate a success call and a timeout call
curl.exe -s -X POST "http://localhost:8080/api/v1/telemetry-demo/simulate?outcome=success&latencyMs=950&queueDepth=12"
curl.exe -s -X POST "http://localhost:8080/api/v1/telemetry-demo/simulate?outcome=timeout&latencyMs=15000&queueDepth=25"

rem Inspect raw Prometheus scrape output
curl.exe -s http://localhost:8080/actuator/prometheus | findstr /B "agent_"
```

### PowerShell

```powershell
# Launch Grafana locally and import monitoring\grafana\agentic-ai-dashboard.json
docker run --rm -d --name agentic-grafana -p 3000:3000 grafana/grafana:11.3.0
# Validate Prometheus alert rules syntax
docker run --rm -v "${PWD}\monitoring\alerts:/alerts:ro" --entrypoint promtool prom/prometheus:v2.55.1 check rules /alerts/agentic-alerts.yml
```

---

## 7. Expected Output

### `curl.exe -s http://localhost:8080/actuator/prometheus | findstr /B "agent_"`

```text
agent_llm_duration_seconds_count{application="agentic-ai-service",model="qwen3:4b",outcome="success",role="api",} 1.0
agent_llm_duration_seconds_sum{application="agentic-ai-service",model="qwen3:4b",outcome="success",role="api",} 0.95
agent_llm_duration_seconds_bucket{application="agentic-ai-service",model="qwen3:4b",outcome="success",role="api",le="2.0",} 1.0
agent_llm_requests_total{application="agentic-ai-service",model="qwen3:4b",outcome="success",role="api",} 1.0
agent_llm_requests_total{application="agentic-ai-service",model="qwen3:4b",outcome="timeout",role="api",} 1.0
agent_llm_timeouts_total{application="agentic-ai-service",model="qwen3:4b",role="api",} 1.0
agent_llm_tokens_total{application="agentic-ai-service",direction="prompt",model="qwen3:4b",role="api",} 560.0
agent_llm_tokens_total{application="agentic-ai-service",direction="completion",model="qwen3:4b",role="api",} 190.0
agent_queue_depth{application="agentic-ai-service",role="api",} 25.0
agent_tool_calls_total{application="agentic-ai-service",outcome="success",role="api",tool="get_inventory_stock",} 2.0
```

### `promtool check rules /alerts/agentic-alerts.yml`

```text
Checking /alerts/agentic-alerts.yml
  SUCCESS: 5 rules found
```

---

## 8. Tests

### `src/test/java/com/example/agentic/monitoring/AgentTelemetryServiceTest.java`

```java
package com.example.agentic.monitoring;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentTelemetryServiceTest {

    @Test
    void recordsLatencyTokensTimeoutsAndToolFailures() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AgentTelemetryService telemetry = new AgentTelemetryService(registry);

        telemetry.recordLlmCall("qwen3:4b", "success", Duration.ofMillis(800), 200, 60);
        telemetry.recordLlmCall("qwen3:4b", "timeout", Duration.ofSeconds(15), 150, 0);
        telemetry.recordLlmCall("qwen3:4b", "unexpected_raw_text", Duration.ofMillis(100), 10, 5);
        telemetry.recordToolCall("fetch_invoice", false);
        telemetry.recordToolCall("fetch_invoice", true);

        assertEquals(1.0, registry.get("agent.llm.requests").tag("model", "qwen3:4b").tag("outcome", "success").counter().count());
        assertEquals(1.0, registry.get("agent.llm.requests").tag("model", "qwen3:4b").tag("outcome", "timeout").counter().count());
        assertEquals(1.0, registry.get("agent.llm.requests").tag("model", "qwen3:4b").tag("outcome", "error").counter().count());
        assertEquals(1.0, registry.get("agent.llm.timeouts").tag("model", "qwen3:4b").counter().count());
        assertEquals(360.0, registry.get("agent.llm.tokens").tag("direction", "prompt").counter().count());
        assertEquals(65.0, registry.get("agent.llm.tokens").tag("direction", "completion").counter().count());
        assertEquals(2.0, registry.get("agent.tool.calls").tag("tool", "fetch_invoice").counter().count());
        assertEquals(1.0, registry.get("agent.tool.failures").tag("tool", "fetch_invoice").counter().count());
        assertTrue(registry.get("agent.llm.duration").tag("outcome", "success").timer().count() == 1);
    }

    @Test
    void queueDepthGaugeTracksUpdatesWithoutNegativeValues() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AgentQueueMonitor monitor = new AgentQueueMonitor(registry);

        monitor.updateQueueDepth(42);
        assertEquals(42.0, registry.get("agent.queue.depth").gauge().value());

        monitor.updateQueueDepth(-5);
        assertEquals(0.0, registry.get("agent.queue.depth").gauge().value());
    }
}
```

---

## 9. Common Errors & Debugging

1. **`/actuator/prometheus` returns `404 Not Found`.**
   - **Cause:** Missing `micrometer-registry-prometheus` dependency or `prometheus` omitted from `management.endpoints.web.exposure.include`.
   - **Fix:** Add dependency and include `prometheus` in Actuator exposure config.
2. **Grafana p95 panel displays `No data`.**
   - **Cause:** `publishPercentileHistogram(true)` wasn't enabled on the `Timer`, so `_bucket` series don't exist.
   - **Fix:** Enable `publishPercentileHistogram(true)` and allow at least 2 scrape cycles (`30s`).
3. **High-cardinality alert/OOM in Prometheus.**
   - **Cause:** Unbounded string (`jobId`, `userId`, raw exception text) passed as a metric tag.
   - **Fix:** Restrict tags strictly to allowlists like `ALLOWED_OUTCOMES` and sanitize values.
4. **Prometheus divides by zero returning `NaN`.**
   - **Cause:** Computing error ratio when total requests = 0 during quiet nights.
   - **Fix:** Use `clamp_min(..., 0.001)` in PromQL alert denominators as shown above.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Dev Laptop | Production |
| :--- | :--- | :--- |
| **Endpoint exposure** | `/actuator/prometheus` on `8080` | Internal management port `9091` + `ServiceMonitor` |
| **Scrape target** | Static `host.docker.internal` | Kubernetes service discovery (`PodMonitor`/`ServiceMonitor`) |
| **Alerting** | Local `promtool` validation | Alertmanager routing `warning` → Slack, `critical` → PagerDuty |
| **Retention** | Ephemeral Docker container | Thanos/Mimir/VictoriaMetrics long-term retention (90+ days) |

**Tied to the 12 Engineering Rules:**
- **Rule 6 (Bounded budgets):** `agent_llm_tokens_total` and `agent_queue_depth` detect runaway loops and cost spikes early.
- **Rule 8 (No secrets/PII in telemetry):** Only bounded enum tags and counts enter Prometheus — zero prompts or IDs.
- **Rule 9 (Fallback visibility):** Tracking `outcome="fallback"` lets ops spot silent degraded-mode reliance!

---

## 11. Real-World Example

One Tuesday afternoon, an enterprise doc-extraction platform looked healthy (`HTTP 200`, 0 crashes), yet support tickets flooded in. Grafana's Agent Panel revealed `agent_llm_requests_total{outcome="fallback"}` jumped from 0% to 45% right after a model server memory tweak, while `agent_llm_duration_seconds` p95 pinned at 15s (`timeout`). The `AgentLlmTimeoutSpike` alert runbook led the engineer straight to the throttled Ollama container in under 4 minutes.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Map RED, USE, and Agent-specific signals.
2. **10 min — Architecture:** Review Prometheus pull model vs histogram aggregation.
3. **40 min — Coding:** Add `micrometer-registry-prometheus`, telemetry service, `prometheus.yml`, alerts, and dashboard JSON.
4. **15 min — Testing:** Run `AgentTelemetryServiceTest`, `promtool check rules`, and scrape `/actuator/prometheus`.
5. **10 min — Notes:** Define alert thresholds matching your own latency SLA.

### Assignment
- Add a `agent.guardrail.blocks` Counter (tagged by `rule_code`) and add a Grafana panel showing prompt injection spikes.
- Configure `management.server.port: 9091` locally and verify `/actuator/prometheus` moves off port `8080`.

### Definition of Done
- [ ] `/actuator/prometheus` exposes `agent_llm_*`, `agent_tool_*`, and `agent_queue_depth`.
- [ ] Zero high-cardinality IDs in any metric tag.
- [ ] `promtool check rules` validates all 5 alert rules with zero errors.
- [ ] Grafana dashboard JSON covers RED, USE, and Agent panels.
- [ ] `AgentTelemetryServiceTest` passes.

---

## 13. Interview Questions

1. **Why can you not average client-computed p95 latencies across 5 Kubernetes Pods?**
   *Averaging percentiles is mathematically invalid. Export Prometheus histogram buckets (`_bucket`) and compute cluster-wide p95 via `histogram_quantile(0.95, sum by (le) (rate(...)))`.*
2. **Why is HTTP `200 OK` rate alone insufficient for monitoring an AI agent?**
   *Agents can return `200 OK` with degraded fallback answers, slow 15-second latency, excessive token spend, or failing tool retries hidden inside the workflow.*
3. **How do RED and USE differ?**
   *RED tracks request-facing service health (Rate, Errors, Duration); USE tracks resource capacity (Utilization, Saturation, Errors) such as CPU, heap, DB pool, and queue depth.*
4. **Why should `agent_queue_depth` read a cached value instead of executing `SELECT COUNT(*)` inside the Gauge lambda?**
   *Prometheus scrapes frequently and concurrently; running heavy SQL directly on scrape endpoints can stall Actuator threads and overload the database during an incident.*
5. **What belongs in every production alert annotation?**
   *Clear human-readable impact summary, severity, affected service/label, and a direct runbook URL detailing first diagnostic steps.*
