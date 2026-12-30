# Day 57 — Deployment Architecture

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 57 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Profile-separated Spring Boot architecture (`api`, `worker`, `local`), externalized YAML configs (`application-api.yml`, `application-worker.yml`, `application-prod.yml`), graceful shutdown setup, and profile isolation tests |
| **Navigation** | [← Day 56 — Enterprise Project](../part-05-enterprise-backend-integration/day-56-enterprise-project.md) · [Index](../README.md) · [Day 58 — Docker →](./day-58-docker.md) |

---

## 1. Concept

### Simple English
A laptop prototype runs everything inside one JVM: REST controllers, agent loops, Kafka consumers, scheduled jobs, and H2 memory storage. That works on Day 7, but it breaks in production because **traffic spikes hit APIs and background jobs differently**.

A production **Deployment Architecture** splits one clean Spring Boot codebase into three clear runtime responsibilities:
1. **Stateless API Nodes (`api` profile):** Receive HTTP requests, validate auth and input, read/write state to PostgreSQL/Redis, enqueue heavy AI jobs, and return fast (`200` / `202 Accepted`). Zero in-memory session state means you can run 2, 5, or 20 replicas behind a load balancer (**horizontal scaling**).
2. **Stateful Workflow Storage (External):** PostgreSQL stores durable job state, checkpoints, and audit logs; Redis holds distributed caches, locks, and rate limits. Pods can die and restart without losing in-flight workflows.
3. **Background Worker Nodes (`worker` profile):** Poll/consume queued AI jobs (PDF parsing, multi-step RAG, slow Ollama/LLM calls) with bounded concurrency. Workers scale independently based on **queue depth**, not HTTP CPU usage, and do not expose public REST endpoints.

All environment-specific URLs, pool sizes, timeouts, and secrets come from **externalized configuration** (environment variables, ConfigMaps, Secrets), never hardcoded in Java or baked into JARs.

### Natural Hinglish
Socho tumhari wholesale billing AI app par subah 9 baje 500 dukandaar ek saath invoice lookup aur PDF summary upload karte hain. Agar API controller aur slow 15-second Ollama PDF parser ek hi Tomcat instance par chalenge, toh **API threads jam ho jaayengi aur normal stock lookup bhi 504 timeout dega!**

Isliye production mein hum **ek hi Spring Boot artifact** ko Spring `@Profile` ke through alag roles mein deploy karte hain:
- **`api` pods:** Sirf fast REST endpoints serve karte hain, koi background scheduler nahi chalate.
- **`worker` pods:** Public port expose karne ki zaroorat nahi (sirf Actuator health!), slow AI jobs pick karte hain aur aram se bounded threads mein execute karte hain.
- **`local` profile:** Tumhare laptop par convenience ke liye dono (`api` + `worker`) ek saath chalta hai taaki dev friction zero rahe!

Aur sab config (`DB_URL`, `REDIS_HOST`, `OLLAMA_BASE_URL`, thread pool size) bahar se env vars mein aati hai — **one build, deploy everywhere**.

### Why & When to Use It (and When NOT to)
- **Use profile-separated API + Worker deployment when:**
  - AI inference takes seconds (slow CPU models or heavy RAG pipelines) while REST APIs need sub-second latency.
  - Background jobs need independent horizontal scaling or strict concurrency caps.
- **When NOT to split into separate repositories/services prematurely:**
  - Early stage teams (< 10 engineers) should keep a **single Maven module / single JAR** with separate Spring profiles (`api`, `worker`), NOT 8 microservices with duplicated DTOs and distributed release nightmares.

---

## 2. Internals (Under the Hood)

1. **Spring `@Profile` Bean Activation:**
   - During startup, Spring reads `SPRING_PROFILES_ACTIVE` (e.g., `api,prod` or `worker,prod`).
   - Controllers annotated with `@Profile({"api", "local"})` are **never registered as beans** when running with `worker,prod`. Even if someone probes `/api/v1/workflows`, Tomcat returns `404` because the handler mapping does not exist.
   - Background schedulers/pollers annotated with `@Profile({"worker", "local"})` are **never started** on `api,prod` pods — avoiding duplicate cron triggers and wasted thread pools.
2. **Externalized Config Precedence in Spring Boot `3.5.16`:**
   - Order (higher overrides lower): command-line args → OS environment variables (`AGENTIC_WORKER_MAX_CONCURRENCY`) → profile-specific YAML (`application-prod.yml`, `application-api.yml`, `application-worker.yml`) → base `application.yml`.
   - Profile overlay lets you compose roles cleanly: `SPRING_PROFILES_ACTIVE=api,prod` loads `application.yml`, then `application-api.yml`, then `application-prod.yml`.
3. **Statelessness & Horizontal Scaling:**
   - Storing workflow state in a local `ConcurrentHashMap` fails the moment Replica B receives `GET /api/v1/workflows/{id}` for a job created on Replica A. In production, `WorkflowJobStore` is backed by PostgreSQL; locally we provide a `@Profile("local")` in-memory implementation so tests and laptop runs stay lightweight while `api,prod` and `worker,prod` require PostgreSQL.
4. **Graceful Shutdown (`server.shutdown: graceful`):**
   - On `SIGTERM` (rolling deploy or scale-down), Tomcat stops accepting new requests while allowing active HTTP requests and in-flight worker tasks up to `spring.lifecycle.timeout-per-shutdown-phase: 25s` to finish cleanly before the JVM exits.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    C["Client or Load Balancer"] --> A1["API Pod 1 (profile: api,prod)"]
    C --> A2["API Pod 2 (profile: api,prod)"]
    A1 --> DB["PostgreSQL Stateful Workflow Store"]
    A2 --> DB
    A1 --> R["Redis Cache and Rate Limits"]
    A2 --> R
    DB --> W1["Worker Pod 1 (profile: worker,prod)"]
    DB --> W2["Worker Pod 2 (profile: worker,prod)"]
    W1 --> LLM["Ollama or Managed LLM API"]
    W2 --> LLM
```

### Project File Tree Diff

```text
src/main/
├── java/com/example/agentic/deployment/               [NEW - Day 57]
│   ├── DeploymentRoleProperties.java
│   ├── WorkflowStatus.java
│   ├── WorkflowJob.java
│   ├── WorkflowJobStore.java
│   ├── InMemoryWorkflowJobStore.java
│   ├── ApiWorkflowController.java
│   ├── WorkerQueueProcessor.java
│   ├── RoleStartupLogger.java
│   └── GracefulDrainListener.java
└── resources/
    ├── application.yml                                [UPDATED - Day 57]
    ├── application-local.yml                          [NEW - Day 57]
    ├── application-api.yml                            [NEW - Day 57]
    ├── application-worker.yml                         [NEW - Day 57]
    └── application-prod.yml                           [NEW - Day 57]
src/test/java/com/example/agentic/deployment/          [NEW - Day 57]
├── ApiProfileSliceTest.java
└── WorkerProfileIsolationTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses the existing course base dependencies managed by Spring Boot `3.5.16` (no extra JARs needed for profiles, externalized config, or graceful shutdown):

```xml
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
```

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-service
  profiles:
    default: local
  lifecycle:
    timeout-per-shutdown-phase: 25s

server:
  shutdown: graceful
  tomcat:
    max-swallow-size: 2MB
    threads:
      max: 100
      min-spare: 10

management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics
  endpoint:
    health:
      show-details: when_authorized
      probes:
        enabled: true

agentic:
  deployment:
    role: combined
    instance-id: ${HOSTNAME:local-dev}
    worker:
      enabled: false
      max-concurrency: 2
      poll-delay-ms: 1500
      batch-size: 5
    llm:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      model: ${OLLAMA_MODEL:qwen3:4b}
      timeout-ms: 15000
```

### `src/main/resources/application-local.yml`

```yaml
server:
  port: 8080

agentic:
  deployment:
    role: local-combined
    worker:
      enabled: true
      max-concurrency: 2
      poll-delay-ms: 1000
      batch-size: 3

logging:
  level:
    com.example.agentic: DEBUG
```

### `src/main/resources/application-api.yml`

```yaml
server:
  port: 8080
  tomcat:
    threads:
      max: 200
      min-spare: 20

spring:
  main:
    web-application-type: servlet

agentic:
  deployment:
    role: api
    worker:
      enabled: false
      max-concurrency: 0
      poll-delay-ms: 0
      batch-size: 0
```

### `src/main/resources/application-worker.yml`

```yaml
server:
  port: 8081
  tomcat:
    threads:
      max: 20
      min-spare: 4

management:
  endpoints:
    web:
      exposure:
        include: health,metrics

agentic:
  deployment:
    role: worker
    worker:
      enabled: true
      max-concurrency: ${AGENTIC_WORKER_MAX_CONCURRENCY:4}
      poll-delay-ms: ${AGENTIC_WORKER_POLL_DELAY_MS:1000}
      batch-size: ${AGENTIC_WORKER_BATCH_SIZE:10}
```

### `src/main/resources/application-prod.yml`

```yaml
spring:
  lifecycle:
    timeout-per-shutdown-phase: 25s
  config:
    import: optional:file:/etc/agentic/config/

server:
  shutdown: graceful
  error:
    include-stacktrace: never
    include-message: never

management:
  endpoint:
    health:
      show-details: never
      group:
        liveness:
          include: livenessState
        readiness:
          include: readinessState

agentic:
  deployment:
    instance-id: ${POD_NAME:${HOSTNAME:unknown-pod}}
    llm:
      base-url: ${OLLAMA_BASE_URL}
      model: ${OLLAMA_MODEL:qwen3:4b}
      timeout-ms: ${LLM_TIMEOUT_MS:15000}

logging:
  level:
    root: INFO
    com.example.agentic: INFO
```

> **Notice:** In `application-prod.yml`, `OLLAMA_BASE_URL` has **no default** — production fails fast at startup if required external configuration is missing instead of silently calling `localhost`.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/deployment/DeploymentRoleProperties.java`

```java
package com.example.agentic.deployment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "agentic.deployment")
public class DeploymentRoleProperties {

    @NotBlank
    private String role = "combined";

    @NotBlank
    private String instanceId = "local-dev";

    @Valid
    private WorkerSettings worker = new WorkerSettings();

    @Valid
    private LlmSettings llm = new LlmSettings();

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    public WorkerSettings getWorker() {
        return worker;
    }

    public void setWorker(WorkerSettings worker) {
        this.worker = worker;
    }

    public LlmSettings getLlm() {
        return llm;
    }

    public void setLlm(LlmSettings llm) {
        this.llm = llm;
    }

    public static class WorkerSettings {
        private boolean enabled;

        @Min(0)
        @Max(64)
        private int maxConcurrency = 2;

        @Min(0)
        @Max(60000)
        private long pollDelayMs = 1500L;

        @Min(0)
        @Max(100)
        private int batchSize = 5;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxConcurrency() {
            return maxConcurrency;
        }

        public void setMaxConcurrency(int maxConcurrency) {
            this.maxConcurrency = maxConcurrency;
        }

        public long getPollDelayMs() {
            return pollDelayMs;
        }

        public void setPollDelayMs(long pollDelayMs) {
            this.pollDelayMs = pollDelayMs;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    public static class LlmSettings {
        @NotBlank
        private String baseUrl = "http://localhost:11434";

        @NotBlank
        private String model = "qwen3:4b";

        @Min(500)
        @Max(120000)
        private int timeoutMs = 15000;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }
}
```

### `src/main/java/com/example/agentic/deployment/WorkflowStatus.java`

```java
package com.example.agentic.deployment;

public enum WorkflowStatus {
    QUEUED,
    PROCESSING,
    COMPLETED,
    FAILED
}
```

### `src/main/java/com/example/agentic/deployment/WorkflowJob.java`

```java
package com.example.agentic.deployment;

import java.time.Instant;

public record WorkflowJob(
        String jobId,
        String tenantId,
        String idempotencyKey,
        String taskType,
        String documentRef,
        WorkflowStatus status,
        String handledByInstance,
        String resultSummary,
        Instant createdAt,
        Instant updatedAt
) {
    public WorkflowJob withStatus(WorkflowStatus newStatus, String instanceId, String summary) {
        return new WorkflowJob(
                jobId,
                tenantId,
                idempotencyKey,
                taskType,
                documentRef,
                newStatus,
                instanceId,
                summary,
                createdAt,
                Instant.now()
        );
    }
}
```

### `src/main/java/com/example/agentic/deployment/WorkflowJobStore.java`

```java
package com.example.agentic.deployment;

import java.util.List;
import java.util.Optional;

public interface WorkflowJobStore {

    WorkflowJob enqueue(String tenantId, String idempotencyKey, String taskType, String documentRef);

    Optional<WorkflowJob> findById(String jobId);

    List<WorkflowJob> claimQueuedJobs(int limit, String workerInstanceId);

    WorkflowJob save(WorkflowJob job);
}
```

### `src/main/java/com/example/agentic/deployment/InMemoryWorkflowJobStore.java`

```java
package com.example.agentic.deployment;

import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prototype/local store. Replace with a PostgreSQL-backed adapter (SELECT ... FOR UPDATE SKIP LOCKED)
 * before running multiple api/worker replicas in production.
 */
@Repository
public class InMemoryWorkflowJobStore implements WorkflowJobStore {

    private final Map<String, WorkflowJob> jobsById = new ConcurrentHashMap<>();
    private final Map<String, String> jobIdByIdempotencyKey = new ConcurrentHashMap<>();

    @Override
    public synchronized WorkflowJob enqueue(
            String tenantId,
            String idempotencyKey,
            String taskType,
            String documentRef
    ) {
        String scopedKey = tenantId + ":" + idempotencyKey;
        String existingId = jobIdByIdempotencyKey.get(scopedKey);
        if (existingId != null) {
            return jobsById.get(existingId);
        }

        Instant now = Instant.now();
        String jobId = "wf-" + UUID.randomUUID();
        WorkflowJob job = new WorkflowJob(
                jobId,
                tenantId,
                idempotencyKey,
                taskType,
                documentRef,
                WorkflowStatus.QUEUED,
                null,
                null,
                now,
                now
        );
        jobsById.put(jobId, job);
        jobIdByIdempotencyKey.put(scopedKey, jobId);
        return job;
    }

    @Override
    public Optional<WorkflowJob> findById(String jobId) {
        return Optional.ofNullable(jobsById.get(jobId));
    }

    @Override
    public synchronized List<WorkflowJob> claimQueuedJobs(int limit, String workerInstanceId) {
        List<WorkflowJob> claimed = new ArrayList<>();
        for (WorkflowJob job : jobsById.values()) {
            if (claimed.size() >= limit) {
                break;
            }
            if (job.status() == WorkflowStatus.QUEUED) {
                WorkflowJob processing = job.withStatus(
                        WorkflowStatus.PROCESSING,
                        workerInstanceId,
                        "Claimed by worker"
                );
                jobsById.put(job.jobId(), processing);
                claimed.add(processing);
            }
        }
        return claimed;
    }

    @Override
    public WorkflowJob save(WorkflowJob job) {
        jobsById.put(job.jobId(), job);
        return job;
    }
}
```

### `src/main/java/com/example/agentic/deployment/ApiWorkflowController.java`

```java
package com.example.agentic.deployment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/workflows")
@Profile({"api", "local"})
public class ApiWorkflowController {

    private final WorkflowJobStore jobStore;
    private final DeploymentRoleProperties properties;

    public ApiWorkflowController(WorkflowJobStore jobStore, DeploymentRoleProperties properties) {
        this.jobStore = jobStore;
        this.properties = properties;
    }

    @PostMapping
    public ResponseEntity<WorkflowJob> submitWorkflow(
            @RequestHeader("X-Tenant-Id") @NotBlank @Size(max = 64) String tenantId,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String idempotencyKey,
            @Valid @RequestBody SubmitWorkflowRequest request
    ) {
        WorkflowJob job = jobStore.enqueue(tenantId, idempotencyKey, request.taskType(), request.documentRef());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job);
    }

    @GetMapping("/{jobId}")
    public ResponseEntity<WorkflowJob> getWorkflow(@PathVariable String jobId) {
        return jobStore.findById(jobId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/runtime-role")
    public Map<String, Object> runtimeRole() {
        return Map.of(
                "role", properties.getRole(),
                "instanceId", properties.getInstanceId(),
                "workerEnabled", properties.getWorker().isEnabled(),
                "llmModel", properties.getLlm().getModel()
        );
    }

    public record SubmitWorkflowRequest(
            @NotBlank @Pattern(regexp = "INVOICE_SUMMARY|POLICY_CHECK|DOC_EXTRACT") String taskType,
            @NotBlank @Size(max = 128) String documentRef
    ) {
    }
}
```

### `src/main/java/com/example/agentic/deployment/WorkerQueueProcessor.java`

```java
package com.example.agentic.deployment;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@Profile({"worker", "local"})
public class WorkerQueueProcessor {

    private static final Logger log = LoggerFactory.getLogger(WorkerQueueProcessor.class);

    private final WorkflowJobStore jobStore;
    private final DeploymentRoleProperties properties;
    private final ExecutorService executorService;
    private final AtomicBoolean draining = new AtomicBoolean(false);

    public WorkerQueueProcessor(WorkflowJobStore jobStore, DeploymentRoleProperties properties) {
        this.jobStore = jobStore;
        this.properties = properties;
        int concurrency = Math.max(1, properties.getWorker().getMaxConcurrency());
        this.executorService = Executors.newFixedThreadPool(concurrency);
    }

    @Scheduled(fixedDelayString = "${agentic.deployment.worker.poll-delay-ms:1500}")
    public void pollAndDispatch() {
        if (!properties.getWorker().isEnabled() || draining.get()) {
            return;
        }
        int batchSize = Math.max(1, properties.getWorker().getBatchSize());
        List<WorkflowJob> jobs = jobStore.claimQueuedJobs(batchSize, properties.getInstanceId());
        for (WorkflowJob job : jobs) {
            executorService.submit(() -> processSingleJob(job));
        }
    }

    public void processSingleJob(WorkflowJob job) {
        try {
            log.info("Worker instance={} processing jobId={} taskType={}",
                    properties.getInstanceId(), job.jobId(), job.taskType());
            String summary = "Completed " + job.taskType() + " for ref=" + job.documentRef()
                    + " using model=" + properties.getLlm().getModel();
            WorkflowJob completed = job.withStatus(
                    WorkflowStatus.COMPLETED,
                    properties.getInstanceId(),
                    summary
            );
            jobStore.save(completed);
        } catch (Exception ex) {
            log.error("Worker failed jobId={} reason={}", job.jobId(), ex.getMessage());
            jobStore.save(job.withStatus(
                    WorkflowStatus.FAILED,
                    properties.getInstanceId(),
                    "Processing failed safely; eligible for retry"
            ));
        }
    }

    public void beginDrain() {
        draining.set(true);
    }

    public boolean isDraining() {
        return draining.get();
    }

    @PreDestroy
    public void shutdownGracefully() {
        draining.set(true);
        executorService.shutdown();
        try {
            if (!executorService.awaitTermination(20, TimeUnit.SECONDS)) {
                log.warn("Worker pool did not terminate in 20s; forcing shutdownNow");
                executorService.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executorService.shutdownNow();
        }
    }
}
```

### `src/main/java/com/example/agentic/deployment/RoleStartupLogger.java`

```java
package com.example.agentic.deployment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;

@Component
@EnableConfigurationProperties(DeploymentRoleProperties.class)
public class RoleStartupLogger implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RoleStartupLogger.class);

    private final DeploymentRoleProperties properties;
    private final Environment environment;

    public RoleStartupLogger(DeploymentRoleProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        String[] activeProfiles = environment.getActiveProfiles();
        log.info("Startup complete role={} instanceId={} activeProfiles={} workerEnabled={} workerConcurrency={}",
                properties.getRole(),
                properties.getInstanceId(),
                Arrays.toString(activeProfiles),
                properties.getWorker().isEnabled(),
                properties.getWorker().getMaxConcurrency());
    }
}
```

### `src/main/java/com/example/agentic/deployment/GracefulDrainListener.java`

```java
package com.example.agentic.deployment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

@Component
public class GracefulDrainListener implements ApplicationListener<ContextClosedEvent> {

    private static final Logger log = LoggerFactory.getLogger(GracefulDrainListener.class);

    private final ObjectProvider<WorkerQueueProcessor> workerProvider;

    public GracefulDrainListener(ObjectProvider<WorkerQueueProcessor> workerProvider) {
        this.workerProvider = workerProvider;
    }

    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        WorkerQueueProcessor worker = workerProvider.getIfAvailable();
        if (worker != null) {
            log.info("ContextClosedEvent received: stopping new worker claims to drain gracefully");
            worker.beginDrain();
        } else {
            log.info("ContextClosedEvent received: API-only instance draining HTTP requests");
        }
    }
}
```

> Also enable scheduling on the main application class (or a `@Configuration @Profile({"worker", "local"})` class) with `@EnableScheduling` so `WorkerQueueProcessor.pollAndDispatch()` runs automatically on worker/local nodes. Putting `@EnableScheduling` on a `@Profile({"worker", "local"})` config class keeps API pods even cleaner.

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Build JAR once
mvn -B clean package

rem Run local combined mode (api + worker)
set SPRING_PROFILES_ACTIVE=local
java -jar target\agentic-ai-service-0.0.1-SNAPSHOT.jar

rem In a second window, run API-only node on port 8080
set SPRING_PROFILES_ACTIVE=api,prod
set OLLAMA_BASE_URL=http://localhost:11434
java -jar target\agentic-ai-service-0.0.1-SNAPSHOT.jar

rem In a third window, run Worker-only node on port 8081
set SPRING_PROFILES_ACTIVE=worker,prod
set OLLAMA_BASE_URL=http://localhost:11434
set AGENTIC_WORKER_MAX_CONCURRENCY=4
java -jar target\agentic-ai-service-0.0.1-SNAPSHOT.jar

rem Test API role endpoint and enqueue a workflow
curl.exe -s http://localhost:8080/api/v1/workflows/runtime-role
curl.exe -s -X POST http://localhost:8080/api/v1/workflows ^
  -H "Content-Type: application/json" ^
  -H "X-Tenant-Id: TENANT-DEL-01" ^
  -H "Idempotency-Key: idem-inv-9001" ^
  -d "{\"taskType\":\"INVOICE_SUMMARY\",\"documentRef\":\"INV-2026-9001.pdf\"}"

rem Confirm worker pod does NOT expose API endpoints (expect 404)
curl.exe -i http://localhost:8081/api/v1/workflows/runtime-role
```

### PowerShell

```powershell
$env:SPRING_PROFILES_ACTIVE = "api,prod"
$env:OLLAMA_BASE_URL = "http://localhost:11434"
curl.exe -s http://localhost:8080/actuator/health/readiness
curl.exe -s http://localhost:8081/actuator/health/liveness
```

---

## 7. Expected Output

### `GET http://localhost:8080/api/v1/workflows/runtime-role`

```json
{
  "role": "api",
  "instanceId": "DESKTOP-WORKSHOP",
  "workerEnabled": false,
  "llmModel": "qwen3:4b"
}
```

### `POST http://localhost:8080/api/v1/workflows` (`202 Accepted`)

```json
{
  "jobId": "wf-7c2f3f0e-4f88-4f6b-9f17-6f2a63ad11f0",
  "tenantId": "TENANT-DEL-01",
  "idempotencyKey": "idem-inv-9001",
  "taskType": "INVOICE_SUMMARY",
  "documentRef": "INV-2026-9001.pdf",
  "status": "QUEUED",
  "handledByInstance": null,
  "resultSummary": null,
  "createdAt": "2026-12-26T07:10:00Z",
  "updatedAt": "2026-12-26T07:10:00Z"
}
```

### `GET http://localhost:8081/api/v1/workflows/runtime-role` (Worker Node)

```text
HTTP/1.1 404
{"timestamp":"2026-12-26T07:10:05Z","status":404,"error":"Not Found","path":"/api/v1/workflows/runtime-role"}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/deployment/ApiProfileSliceTest.java`

```java
package com.example.agentic.deployment;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Optional;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ApiWorkflowController.class)
@ActiveProfiles("api")
@EnableConfigurationProperties(DeploymentRoleProperties.class)
class ApiProfileSliceTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private WorkflowJobStore jobStore;

    @Test
    void acceptsValidWorkflowAndReturns202() throws Exception {
        WorkflowJob queued = new WorkflowJob(
                "wf-101", "TENANT-1", "key-1", "INVOICE_SUMMARY", "inv-1.pdf",
                WorkflowStatus.QUEUED, null, null, Instant.now(), Instant.now()
        );
        when(jobStore.enqueue("TENANT-1", "key-1", "INVOICE_SUMMARY", "inv-1.pdf")).thenReturn(queued);

        mockMvc.perform(post("/api/v1/workflows")
                        .contentType("application/json")
                        .header("X-Tenant-Id", "TENANT-1")
                        .header("Idempotency-Key", "key-1")
                        .content("{\"taskType\":\"INVOICE_SUMMARY\",\"documentRef\":\"inv-1.pdf\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value("wf-101"))
                .andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void rejectsInvalidTaskTypeWith400() throws Exception {
        mockMvc.perform(post("/api/v1/workflows")
                        .contentType("application/json")
                        .header("X-Tenant-Id", "TENANT-1")
                        .header("Idempotency-Key", "key-2")
                        .content("{\"taskType\":\"DROP_TABLES\",\"documentRef\":\"inv-2.pdf\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void returns404ForMissingWorkflow() throws Exception {
        when(jobStore.findById("wf-missing")).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/workflows/wf-missing"))
                .andExpect(status().isNotFound());
    }
}
```

### `src/test/java/com/example/agentic/deployment/WorkerProfileIsolationTest.java`

```java
package com.example.agentic.deployment;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerProfileIsolationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(
                    RoleStartupLogger.class,
                    GracefulDrainListener.class,
                    InMemoryWorkflowJobStore.class,
                    ApiWorkflowController.class,
                    WorkerQueueProcessor.class
            );

    @Test
    void workerProfileExcludesApiControllerAndActivatesProcessor() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=worker",
                        "agentic.deployment.role=worker",
                        "agentic.deployment.worker.enabled=true",
                        "agentic.deployment.worker.max-concurrency=2"
                )
                .run(context -> {
                    assertTrue(context.containsBean("workerQueueProcessor"));
                    assertFalse(context.containsBean("apiWorkflowController"));
                });
    }

    @Test
    void apiProfileExcludesWorkerProcessorAndActivatesController() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=api",
                        "agentic.deployment.role=api",
                        "agentic.deployment.worker.enabled=false"
                )
                .run(context -> {
                    assertTrue(context.containsBean("apiWorkflowController"));
                    assertFalse(context.containsBean("workerQueueProcessor"));
                });
    }

    @Test
    void workerProcessesQueuedJobToCompleted() {
        InMemoryWorkflowJobStore store = new InMemoryWorkflowJobStore();
        DeploymentRoleProperties props = new DeploymentRoleProperties();
        props.setInstanceId("worker-pod-1");
        props.getWorker().setEnabled(true);
        props.getWorker().setMaxConcurrency(1);
        props.getWorker().setBatchSize(5);

        WorkflowJob queued = store.enqueue("TENANT-1", "k-1", "POLICY_CHECK", "policy.pdf");
        WorkerQueueProcessor processor = new WorkerQueueProcessor(store, props);
        try {
            processor.processSingleJob(queued);
            WorkflowJob updated = store.findById(queued.jobId()).orElseThrow();
            assertEquals(WorkflowStatus.COMPLETED, updated.status());
            assertEquals("worker-pod-1", updated.handledByInstance());
        } finally {
            processor.shutdownGracefully();
        }
    }
}
```

---

## 9. Common Errors & Debugging

1. **`Could not resolve placeholder 'OLLAMA_BASE_URL'` in `prod` profile.**
   - **Cause:** `application-prod.yml` intentionally omits a default so misconfigured pods fail fast.
   - **Fix:** Set `OLLAMA_BASE_URL` in your environment, Docker Compose file, or Kubernetes ConfigMap.
2. **Duplicate job processing when running 2 `worker` replicas.**
   - **Cause:** Using `InMemoryWorkflowJobStore` across pods or polling PostgreSQL without row locking.
   - **Fix:** Back `WorkflowJobStore` with PostgreSQL using `SELECT ... FOR UPDATE SKIP LOCKED` or Kafka consumer groups with idempotency keys.
3. **API requests hang or drop during rolling deployment.**
   - **Cause:** Missing `server.shutdown: graceful` or `timeout-per-shutdown-phase` exceeds Kubernetes `terminationGracePeriodSeconds`.
   - **Fix:** Set `server.shutdown: graceful`, `timeout-per-shutdown-phase: 25s`, and keep K8s grace period higher (45s, covered in Day 59).
4. **Workers accidentally started on API pods.**
   - **Cause:** Forgot `@Profile({"worker", "local"})` or ran with `SPRING_PROFILES_ACTIVE=local,prod`.
   - **Fix:** Keep `WorkerProfileIsolationTest` in CI and always deploy explicitly with `api,prod` or `worker,prod`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (`local`) | Production (`api,prod` / `worker,prod`) |
| :--- | :--- | :--- |
| **Process topology** | Single combined JVM | Separate horizontally scaled `api` and `worker` Deployments |
| **Workflow store** | `InMemoryWorkflowJobStore` | PostgreSQL (`FOR UPDATE SKIP LOCKED`) or Kafka + outbox |
| **Config source** | `application-local.yml` | Env vars, ConfigMaps, Secrets (fail fast on missing required values) |
| **Error output** | Detailed logs for debugging | `include-stacktrace: never`, `include-message: never` |

**Tied to the 12 Engineering Rules:**
- **Rule 4 (Idempotency):** `Idempotency-Key` scoped per tenant prevents duplicate AI runs during client retries.
- **Rule 6 (Bounded concurrency):** Worker pool uses a fixed bounded thread count (`@Max(64)`) and batch size cap.
- **Rule 8 (No hardcoded secrets):** All external endpoints and credentials live strictly in externalized config.
- **Rule 11 (Separate prototype vs prod):** `InMemoryWorkflowJobStore` is explicitly flagged as local-only; `application-prod.yml` isolates prod defaults.

---

## 11. Real-World Example

A wholesale billing SaaS serves 400 distributors during month-end GST filing. `api` pods scale from 2 to 8 replicas behind an ALB handling sub-100ms stock checks and invoice uploads (`202 Accepted`). Meanwhile, `worker` pods process heavy OCR + `qwen3:4b` summary jobs asynchronously from PostgreSQL/Kafka with `maxConcurrency=4` per pod so the inference host never saturates. When one worker restarts mid-deploy, `GracefulDrainListener` stops claiming new jobs and finishes active ones cleanly within 25 seconds.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Compare stateless API scaling vs queue-depth worker scaling.
2. **10 min — Architecture:** Draw your own app's `api` / `worker` / `db` / `redis` / `llm` boundary diagram.
3. **40 min — Coding:** Add `deployment` package and profile YAML files.
4. **15 min — Testing:** Run `ApiProfileSliceTest` and `WorkerProfileIsolationTest`, plus launch API and Worker separately on ports 8080 and 8081.
5. **10 min — Notes:** List which env vars must fail fast in `prod`.

### Assignment
- Add a PostgreSQL `@Profile("prod")` implementation stub replaced by real JDBC `SELECT ... FOR UPDATE SKIP LOCKED` referencing your Day 47 schema.
- Verify that starting with `SPRING_PROFILES_ACTIVE=api,prod` without `OLLAMA_BASE_URL` fails fast with a clear startup error.

### Definition of Done
- [ ] Single Spring Boot JAR runs in `local`, `api,prod`, and `worker,prod` modes.
- [ ] `ApiWorkflowController` is absent when only `worker` profile is active.
- [ ] `WorkerQueueProcessor` is absent when only `api` profile is active.
- [ ] Graceful shutdown configured (`server.shutdown: graceful` + `GracefulDrainListener`).
- [ ] Both JUnit test classes pass via `mvn test`.

---

## 13. Interview Questions

1. **Why run one Spring Boot JAR with `@Profile("api")` and `@Profile("worker")` instead of two microservices?**
   *It keeps shared domain models, DTOs, and validation in one build while still letting API and worker nodes scale, secure, and deploy independently without microservice overhead.*
2. **Why must `api` pods stay completely stateless?**
   *Load balancers route consecutive requests to different replicas. Any in-memory state causes intermittent 404s, lost sessions, and breaks horizontal autoscaling and zero-downtime restarts.*
3. **How do you prevent two worker replicas from executing the same queued job?**
   *Use database row-level locking (`SELECT ... FOR UPDATE SKIP LOCKED`), Kafka consumer group partitions, or distributed claims, combined with tenant-scoped idempotency keys.*
4. **Why should `application-prod.yml` omit default values for required URLs and secrets?**
   *Fail-fast startup catches missing configuration during deployment rollout before a pod falsely reports healthy and starts failing live customer traffic.*
5. **What happens in Spring Boot `3.5.16` when `server.shutdown: graceful` is enabled and `SIGTERM` arrives?**
   *The web server rejects/stops accepting new requests and waits up to `spring.lifecycle.timeout-per-shutdown-phase` for in-flight requests and lifecycle beans to finish cleanly before shutting down the context.*
