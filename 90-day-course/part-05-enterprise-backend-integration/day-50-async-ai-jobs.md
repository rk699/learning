# Day 50 — Async AI Jobs: Status Tracking, Correlation IDs, Recovery, and Replay

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 50 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Maven |
| **Deliverable** | Async job API returning `202 Accepted` + `Location` header, bounded Java 17 worker pool (`ThreadPoolTaskExecutor`), lifecycle state machine (`QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`), correlation ID propagation via MDC, startup recovery, replay, and strict tenant/user ownership checks |
| **Navigation** | [← Prev: Day 49](./day-49-kafka-ingestion.md) · [Index](../README.md) · [Next: Day 51 →](./day-51-transactions-and-consistency.md) |

---

## 1. Concept

Many AI tasks cannot finish inside a normal 2–5 second HTTP timeout: summarizing a 60-page vendor contract, analyzing 200 overdue invoices, or running a multi-step research agent. Keeping the HTTP connection open ties up Tomcat threads, risks proxy `504 Gateway Timeout` errors, and gives the user no way to cancel, inspect progress, or retry safely.

The **Async AI Jobs (`202 Accepted`)** pattern solves this cleanly:
1. `POST /api/v1/jobs` validates input, persists a job row in `QUEUED` status with its `tenantId`, `ownerUserId`, and `correlationId`, submits work to a **bounded** thread pool, and immediately returns **`202 Accepted`** with `jobId` and **`Location: /api/v1/jobs/{jobId}`**.
2. `GET /api/v1/jobs/{jobId}` returns the current status (`QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`), attempt count, timestamps, and result/error — **only if the caller's `(tenantId, userId)` owns the job**!
3. **Cancel & Replay:** Users can cancel queued/running jobs (`POST /api/v1/jobs/{id}/cancel`) or safely replay a `FAILED`/`CANCELLED` job (`POST /api/v1/jobs/{id}/replay`) with incremented `attemptCount`.
4. **Crash recovery:** On application startup, `JobRecoveryService` detects jobs stuck in `RUNNING` (from a crashed container/JVM) and resets them to `QUEUED` (or `FAILED` if `maxAttempts` was reached).

**Hinglish intuition:** *Jab aap passport apply karte ho, office wala aapko counter pe 15 din khada nahi rakhta — woh ek acknowledgement slip (`202 Accepted` + token number `Location`) de deta hai. Baad mein aap token se status check (`GET /api/v1/jobs/{id}`) karte ho. Aur agar koi dusra banda aapka token leke aaye, counter wala bolta hai "not found" (`tenantId + userId` ownership check!).*

### When to Use Async Jobs vs Kafka (Day 49)

| Use `202` Async AI Jobs API When | Use Kafka Event Pipeline When |
| :--- | :--- |
| A user triggers a single long-running AI task and polls/watches its status directly | Multiple independent microservices react to domain events (`DocumentUploadedEvent`) |
| You need cancel, replay, result preview, and per-user ownership checks | You need high-volume partitioned streaming across dozens of workers |
| Often combined: API returns `202 Accepted` + `jobId`, *and* writes an outbox/Kafka event internally (Day 56!) | — |

---

## 2. Internals (Under the Hood)

1. **Java 17 bounded worker pool (`ThreadPoolExecutor` / `ThreadPoolTaskExecutor`):** Always bound `corePoolSize`, `maxPoolSize`, and `queueCapacity`. An unbounded queue (like `Executors.newCachedThreadPool()`) lets traffic spikes consume gigabytes of heap and crash the JVM with `OutOfMemoryError`. When the queue is full, `AbortPolicy` raises `TaskRejectedException`, which the API translates to `503 Service Unavailable` with `Retry-After`!
2. **Thread-local `MDC` correlation ID propagation:** Because HTTP requests run on Tomcat threads and AI tasks run on `ai-job-worker-*` threads, SLF4J's `MDC` does not cross automatically. Copy `job.correlationId()` into `MDC.put("correlationId", ...)` at the start of worker execution and **always clear it inside `finally`** so pooled threads never leak correlation IDs across jobs.
3. **Preventing ID enumeration:** When Tenant B or User 2 requests Tenant A's `jobId`, return **`404 Not Found`** (not `403 Forbidden`) so attackers cannot probe which UUIDs exist.
4. **Cooperative cancellation:** Calling `cancel()` marks the job `CANCELLED` in the store and requests `Future.cancel(true)`. Workers check `job.status() == CANCELLED` or `Thread.currentThread().isInterrupted()` before persisting `SUCCEEDED` so a cancelled job never flips back to completed.
5. **Startup recovery:** In a multi-replica deployment, guard recovery with a lease timeout (`updatedAt < now - 5 min`) so Pod B never steals a healthy running job owned by Pod A.

---

## 3. Architecture & Request Flow

```mermaid
stateDiagram-v2
    [*] --> QUEUED : POST /api/v1/jobs (202 + Location)
    QUEUED --> RUNNING : Bounded Worker Picks Up Job
    QUEUED --> CANCELLED : POST /cancel
    RUNNING --> SUCCEEDED : Result Persisted
    RUNNING --> FAILED : Exception or Max Attempts
    RUNNING --> CANCELLED : Cooperative Cancel
    RUNNING --> QUEUED : Startup Recovery (Lease Expired)
    FAILED --> QUEUED : POST /replay (attempt + 1)
    CANCELLED --> QUEUED : POST /replay (attempt + 1)
    SUCCEEDED --> [*]
```

```mermaid
flowchart LR
    Client["Client"] -->|"POST /api/v1/jobs"| Ctrl["AiJobController"]
    Ctrl --> Svc["AiJobService"]
    Svc --> Repo["AiJobRepository (Tenant + User Owned)"]
    Svc --> Pool["Bounded ThreadPoolTaskExecutor (core=2, max=4, queue=20)"]
    Pool --> Worker["JobWorker (MDC correlationId)"]
    Worker --> Processor["AiTaskProcessor"]
    Worker --> Repo
    Client -->|"GET /api/v1/jobs/id"| Ctrl
```

### Package Tree Diff (`com.example.agentic.jobs`)

```text
src/main/java/com/example/agentic/jobs/
├── domain/
│   ├── JobStatus.java
│   ├── AiJob.java
│   └── JobQueueFullException.java
├── config/
│   └── AsyncJobExecutorConfig.java
├── repository/
│   ├── AiJobRepository.java
│   └── InMemoryAiJobRepository.java
├── service/
│   ├── AiTaskProcessor.java
│   ├── AiJobService.java
│   └── JobRecoveryService.java
└── api/
    ├── AiJobController.java
    └── JobExceptionHandler.java
```

---

## 4. Dependencies & Configuration

Uses the base Spring Boot `3.5.16` starter (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-test`). **No Java 21 virtual threads** — pure Java 17 bounded `ThreadPoolTaskExecutor`!

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-async-jobs

app:
  jobs:
    core-pool-size: 2
    max-pool-size: 4
    queue-capacity: 20
    max-attempts: 3
    stale-running-seconds: 300
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `domain/JobStatus.java`

```java
package com.example.agentic.jobs.domain;

public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED
}
```

### `domain/AiJob.java`

```java
package com.example.agentic.jobs.domain;

import java.time.Instant;
import java.util.UUID;

public record AiJob(
        UUID jobId,
        String tenantId,
        String ownerUserId,
        String correlationId,
        String taskType,
        String promptPayload,
        JobStatus status,
        int attemptCount,
        String resultSummary,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt
) {
    public AiJob withStatus(JobStatus nextStatus, String nextResult, String nextError, Instant now) {
        return new AiJob(
                jobId, tenantId, ownerUserId, correlationId, taskType, promptPayload,
                nextStatus, attemptCount, nextResult, nextError, createdAt, now
        );
    }

    public AiJob withReplay(Instant now) {
        return new AiJob(
                jobId, tenantId, ownerUserId, correlationId, taskType, promptPayload,
                JobStatus.QUEUED, attemptCount + 1, null, null, createdAt, now
        );
    }
}
```

### `domain/JobQueueFullException.java`

```java
package com.example.agentic.jobs.domain;

public class JobQueueFullException extends RuntimeException {

    public JobQueueFullException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

### `config/AsyncJobExecutorConfig.java`

```java
package com.example.agentic.jobs.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class AsyncJobExecutorConfig {

    @Bean(name = "aiJobExecutor")
    public ThreadPoolTaskExecutor aiJobExecutor(
            @Value("${app.jobs.core-pool-size:2}") int corePoolSize,
            @Value("${app.jobs.max-pool-size:4}") int maxPoolSize,
            @Value("${app.jobs.queue-capacity:20}") int queueCapacity
    ) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("ai-job-worker-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        executor.initialize();
        return executor;
    }
}
```

### `repository/AiJobRepository.java` and `InMemoryAiJobRepository.java`

```java
package com.example.agentic.jobs.repository;

import com.example.agentic.jobs.domain.AiJob;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AiJobRepository {

    AiJob save(AiJob job);

    Optional<AiJob> findByIdAndTenantAndOwner(UUID jobId, String tenantId, String ownerUserId);

    Optional<AiJob> findByIdInternal(UUID jobId);

    List<AiJob> findStaleRunningJobs(Instant updatedBefore);
}
```

```java
package com.example.agentic.jobs.repository;

import com.example.agentic.jobs.domain.AiJob;
import com.example.agentic.jobs.domain.JobStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

/**
 * PROTOTYPE ONLY (Rule 11): swap this adapter for PostgreSQL + Flyway (Day 47)
 * before deploying multiple replicas so jobs survive pod restarts.
 */
@Repository
public class InMemoryAiJobRepository implements AiJobRepository {

    private final Map<UUID, AiJob> store = new ConcurrentHashMap<>();

    @Override
    public AiJob save(AiJob job) {
        store.put(job.jobId(), job);
        return job;
    }

    @Override
    public Optional<AiJob> findByIdAndTenantAndOwner(UUID jobId, String tenantId, String ownerUserId) {
        AiJob job = store.get(jobId);
        if (job == null) {
            return Optional.empty();
        }
        if (!job.tenantId().equals(tenantId) || !job.ownerUserId().equals(ownerUserId)) {
            return Optional.empty();
        }
        return Optional.of(job);
    }

    @Override
    public Optional<AiJob> findByIdInternal(UUID jobId) {
        return Optional.ofNullable(store.get(jobId));
    }

    @Override
    public List<AiJob> findStaleRunningJobs(Instant updatedBefore) {
        return store.values().stream()
                .filter(job -> job.status() == JobStatus.RUNNING && job.updatedAt().isBefore(updatedBefore))
                .toList();
    }
}
```

### `service/AiTaskProcessor.java`

```java
package com.example.agentic.jobs.service;

import com.example.agentic.jobs.domain.AiJob;
import org.springframework.stereotype.Component;

@Component
public class AiTaskProcessor {

    public String process(AiJob job) throws InterruptedException {
        if (job.promptPayload().contains("[simulate-failure]")) {
            throw new IllegalStateException("LLM provider returned HTTP 503");
        }
        // Bounded simulated latency representing summary/extraction work
        Thread.sleep(150L);
        return "Completed task '" + job.taskType() + "' for "
                + job.promptPayload().length() + " chars (attempt " + job.attemptCount() + ").";
    }
}
```

### `service/AiJobService.java`

```java
package com.example.agentic.jobs.service;

import com.example.agentic.jobs.domain.AiJob;
import com.example.agentic.jobs.domain.JobQueueFullException;
import com.example.agentic.jobs.domain.JobStatus;
import com.example.agentic.jobs.repository.AiJobRepository;
import java.time.Instant;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

@Service
public class AiJobService {

    private static final Logger log = LoggerFactory.getLogger(AiJobService.class);

    private final AiJobRepository repository;
    private final ThreadPoolTaskExecutor executor;
    private final AiTaskProcessor processor;
    private final Map<UUID, Future<?>> runningFutures = new ConcurrentHashMap<>();

    public AiJobService(
            AiJobRepository repository,
            @Qualifier("aiJobExecutor") ThreadPoolTaskExecutor executor,
            AiTaskProcessor processor
    ) {
        this.repository = repository;
        this.executor = executor;
        this.processor = processor;
    }

    public AiJob submitJob(
            String tenantId,
            String ownerUserId,
            String correlationId,
            String taskType,
            String promptPayload
    ) {
        Instant now = Instant.now();
        AiJob job = new AiJob(
                UUID.randomUUID(),
                tenantId,
                ownerUserId,
                correlationId,
                taskType,
                promptPayload,
                JobStatus.QUEUED,
                1,
                null,
                null,
                now,
                now
        );
        repository.save(job);
        enqueue(job);
        return job;
    }

    public AiJob getOwnedJob(UUID jobId, String tenantId, String ownerUserId) {
        return repository.findByIdAndTenantAndOwner(jobId, tenantId, ownerUserId)
                .orElseThrow(() -> new NoSuchElementException("Job not found"));
    }

    public AiJob cancelJob(UUID jobId, String tenantId, String ownerUserId) {
        AiJob existing = getOwnedJob(jobId, tenantId, ownerUserId);
        if (existing.status() == JobStatus.SUCCEEDED || existing.status() == JobStatus.FAILED) {
            throw new IllegalStateException("Cannot cancel terminal job in status " + existing.status());
        }
        AiJob cancelled = existing.withStatus(JobStatus.CANCELLED, null, "Cancelled by owner", Instant.now());
        repository.save(cancelled);
        Future<?> future = runningFutures.remove(jobId);
        if (future != null) {
            future.cancel(true);
        }
        log.info("job_cancelled correlationId={} jobId={}", existing.correlationId(), jobId);
        return cancelled;
    }

    public AiJob replayJob(UUID jobId, String tenantId, String ownerUserId) {
        AiJob existing = getOwnedJob(jobId, tenantId, ownerUserId);
        if (existing.status() != JobStatus.FAILED && existing.status() != JobStatus.CANCELLED) {
            throw new IllegalStateException("Only FAILED or CANCELLED jobs can be replayed");
        }
        AiJob replayed = existing.withReplay(Instant.now());
        repository.save(replayed);
        enqueue(replayed);
        return replayed;
    }

    void enqueue(AiJob job) {
        try {
            Future<?> future = executor.submit(() -> execute(job.jobId()));
            runningFutures.put(job.jobId(), future);
        } catch (TaskRejectedException ex) {
            AiJob rejected = job.withStatus(JobStatus.FAILED, null, "Worker queue full", Instant.now());
            repository.save(rejected);
            throw new JobQueueFullException("Async AI job queue is full; retry later", ex);
        }
    }

    private void execute(UUID jobId) {
        AiJob current = repository.findByIdInternal(jobId).orElse(null);
        if (current == null || current.status() == JobStatus.CANCELLED) {
            return;
        }
        MDC.put("correlationId", current.correlationId());
        MDC.put("jobId", jobId.toString());
        try {
            AiJob running = current.withStatus(JobStatus.RUNNING, null, null, Instant.now());
            repository.save(running);
            log.info("job_started tenantId={} attempt={}", running.tenantId(), running.attemptCount());

            String result = processor.process(running);

            AiJob latest = repository.findByIdInternal(jobId).orElse(running);
            if (latest.status() == JobStatus.CANCELLED || Thread.currentThread().isInterrupted()) {
                log.info("job_completion_ignored_cancelled");
                return;
            }
            repository.save(latest.withStatus(JobStatus.SUCCEEDED, result, null, Instant.now()));
            log.info("job_succeeded");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.info("job_interrupted");
        } catch (Exception ex) {
            AiJob latest = repository.findByIdInternal(jobId).orElse(current);
            if (latest.status() != JobStatus.CANCELLED) {
                repository.save(latest.withStatus(JobStatus.FAILED, null, ex.getMessage(), Instant.now()));
                log.warn("job_failed reason={}", ex.getMessage());
            }
        } finally {
            runningFutures.remove(jobId);
            MDC.remove("correlationId");
            MDC.remove("jobId");
        }
    }
}
```

### `service/JobRecoveryService.java`

```java
package com.example.agentic.jobs.service;

import com.example.agentic.jobs.domain.AiJob;
import com.example.agentic.jobs.domain.JobStatus;
import com.example.agentic.jobs.repository.AiJobRepository;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

@Service
public class JobRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(JobRecoveryService.class);

    private final AiJobRepository repository;
    private final AiJobService jobService;
    private final int maxAttempts;
    private final long staleRunningSeconds;

    public JobRecoveryService(
            AiJobRepository repository,
            AiJobService jobService,
            @Value("${app.jobs.max-attempts:3}") int maxAttempts,
            @Value("${app.jobs.stale-running-seconds:300}") long staleRunningSeconds
    ) {
        this.repository = repository;
        this.jobService = jobService;
        this.maxAttempts = maxAttempts;
        this.staleRunningSeconds = staleRunningSeconds;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        recoverStaleJobs(Instant.now());
    }

    public int recoverStaleJobs(Instant now) {
        Instant cutoff = now.minusSeconds(staleRunningSeconds);
        List<AiJob> stale = repository.findStaleRunningJobs(cutoff);
        for (AiJob job : stale) {
            if (job.attemptCount() >= maxAttempts) {
                repository.save(job.withStatus(
                        JobStatus.FAILED, null, "Exceeded max attempts during recovery", now));
                log.warn("job_recovery_marked_failed jobId={}", job.jobId());
            } else {
                AiJob requeued = job.withReplay(now);
                repository.save(requeued);
                jobService.enqueue(requeued);
                log.info("job_recovery_requeued jobId={} attempt={}", job.jobId(), requeued.attemptCount());
            }
        }
        return stale.size();
    }
}
```

### `api/AiJobController.java` and `api/JobExceptionHandler.java`

```java
package com.example.agentic.jobs.api;

import com.example.agentic.jobs.domain.AiJob;
import com.example.agentic.jobs.domain.JobStatus;
import com.example.agentic.jobs.service.AiJobService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/jobs")
public class AiJobController {

    private final AiJobService jobService;

    public AiJobController(AiJobService jobService) {
        this.jobService = jobService;
    }

    @PostMapping
    public ResponseEntity<JobAcceptedResponse> submit(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-User-Id") @NotBlank String userId,
            @RequestHeader(value = "X-Correlation-Id", required = false) String incomingCorrId,
            @Valid @RequestBody SubmitJobRequest request
    ) {
        String correlationId = (incomingCorrId == null || incomingCorrId.isBlank())
                ? UUID.randomUUID().toString()
                : incomingCorrId;
        AiJob job = jobService.submitJob(
                tenantId, userId, correlationId, request.taskType(), request.promptPayload());
        URI location = URI.create("/api/v1/jobs/" + job.jobId());
        return ResponseEntity.accepted()
                .location(location)
                .body(new JobAcceptedResponse(job.jobId(), job.status(), job.correlationId(), location.toString()));
    }

    @GetMapping("/{jobId}")
    public JobStatusResponse getStatus(
            @PathVariable UUID jobId,
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-User-Id") @NotBlank String userId
    ) {
        AiJob job = jobService.getOwnedJob(jobId, tenantId, userId);
        return JobStatusResponse.from(job);
    }

    @PostMapping("/{jobId}/cancel")
    public JobStatusResponse cancel(
            @PathVariable UUID jobId,
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-User-Id") @NotBlank String userId
    ) {
        return JobStatusResponse.from(jobService.cancelJob(jobId, tenantId, userId));
    }

    @PostMapping("/{jobId}/replay")
    public ResponseEntity<JobStatusResponse> replay(
            @PathVariable UUID jobId,
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-User-Id") @NotBlank String userId
    ) {
        AiJob replayed = jobService.replayJob(jobId, tenantId, ownerIdFallback(userId));
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/jobs/" + replayed.jobId()))
                .body(JobStatusResponse.from(replayed));
    }

    private String ownerIdFallback(String userId) {
        return userId.trim();
    }

    public record SubmitJobRequest(
            @NotBlank @Size(max = 60) String taskType,
            @NotBlank @Size(max = 10000) String promptPayload
    ) {
    }

    public record JobAcceptedResponse(UUID jobId, JobStatus status, String correlationId, String statusUrl) {
    }

    public record JobStatusResponse(
            UUID jobId,
            String tenantId,
            String correlationId,
            JobStatus status,
            int attemptCount,
            String resultSummary,
            String errorMessage,
            Instant updatedAt
    ) {
        static JobStatusResponse from(AiJob job) {
            return new JobStatusResponse(
                    job.jobId(), job.tenantId(), job.correlationId(), job.status(),
                    job.attemptCount(), job.resultSummary(), job.errorMessage(), job.updatedAt()
            );
        }
    }
}
```

```java
package com.example.agentic.jobs.api;

import com.example.agentic.jobs.domain.JobQueueFullException;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class JobExceptionHandler {

    @ExceptionHandler(NoSuchElementException.class)
    public ProblemDetail handleNotFound(NoSuchElementException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        detail.setTitle("Job Not Found");
        return detail;
    }

    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail handleInvalidTransition(IllegalStateException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        detail.setTitle("Invalid Job State Transition");
        return detail;
    }

    @ExceptionHandler(JobQueueFullException.class)
    public ProblemDetail handleQueueFull(JobQueueFullException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
        detail.setTitle("Job Queue Capacity Reached");
        return detail;
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

```powershell
# Submit async job and inspect 202 + Location header
curl.exe -i -s -X POST "http://localhost:8080/api/v1/jobs" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -H "X-User-Id: buyer-1" -H "X-Correlation-Id: corr-501" -d "{\"taskType\":\"CONTRACT_SUMMARY\",\"promptPayload\":\"Summarize Q4 rebate clauses.\"}"

# Poll as owner (replace <JOB_ID>)
curl.exe -s "http://localhost:8080/api/v1/jobs/<JOB_ID>" -H "X-Tenant-Id: tenant-alpha" -H "X-User-Id: buyer-1"

# Confirm another user cannot read the job (expects 404)
curl.exe -i -s "http://localhost:8080/api/v1/jobs/<JOB_ID>" -H "X-Tenant-Id: tenant-alpha" -H "X-User-Id: buyer-2"
```

---

## 7. Expected Output

```text
HTTP/1.1 202
Location: /api/v1/jobs/8f12c34d-4510-4b3e-9091-1f8e1a2b3c4d
Content-Type: application/json

{"jobId":"8f12c34d-4510-4b3e-9091-1f8e1a2b3c4d","status":"QUEUED","correlationId":"corr-501","statusUrl":"/api/v1/jobs/8f12c34d-4510-4b3e-9091-1f8e1a2b3c4d"}
```

After ~200 ms:
```json
{
  "jobId": "8f12c34d-4510-4b3e-9091-1f8e1a2b3c4d",
  "tenantId": "tenant-alpha",
  "correlationId": "corr-501",
  "status": "SUCCEEDED",
  "attemptCount": 1,
  "resultSummary": "Completed task 'CONTRACT_SUMMARY' for 28 chars (attempt 1).",
  "errorMessage": null,
  "updatedAt": "2026-12-26T07:15:00.210Z"
}
```

Wrong owner / wrong tenant response:
```text
HTTP/1.1 404
Content-Type: application/problem+json
{"type":"about:blank","title":"Job Not Found","status":404,"detail":"Job not found"}
```

---

## 8. Tests

### `AiJobServiceAndRecoveryTest.java`

```java
package com.example.agentic.jobs.service;

import com.example.agentic.jobs.domain.AiJob;
import com.example.agentic.jobs.domain.JobStatus;
import com.example.agentic.jobs.repository.InMemoryAiJobRepository;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiJobServiceAndRecoveryTest {

    private ThreadPoolTaskExecutor executor;
    private InMemoryAiJobRepository repository;
    private AiJobService jobService;

    @BeforeEach
    void setUp() {
        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(4);
        executor.initialize();
        repository = new InMemoryAiJobRepository();
        jobService = new AiJobService(repository, executor, new AiTaskProcessor());
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
    }

    @Test
    void processesJobAndEnforcesOwnership() throws Exception {
        AiJob submitted = jobService.submitJob(
                "tenant-alpha", "user-1", "corr-10", "SUMMARY", "Analyze wholesale order");
        Thread.sleep(350);

        AiJob completed = jobService.getOwnedJob(submitted.jobId(), "tenant-alpha", "user-1");
        assertThat(completed.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(completed.correlationId()).isEqualTo("corr-10");

        assertThatThrownBy(() -> jobService.getOwnedJob(submitted.jobId(), "tenant-alpha", "user-2"))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> jobService.getOwnedJob(submitted.jobId(), "tenant-beta", "user-1"))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void replaysFailedJobWithIncrementedAttemptCount() throws Exception {
        AiJob failed = jobService.submitJob(
                "tenant-alpha", "user-1", "corr-11", "SUMMARY", "hello [simulate-failure]");
        Thread.sleep(250);

        assertThat(jobService.getOwnedJob(failed.jobId(), "tenant-alpha", "user-1").status())
                .isEqualTo(JobStatus.FAILED);

        AiJob replayed = jobService.replayJob(failed.jobId(), "tenant-alpha", "user-1");
        assertThat(replayed.attemptCount()).isEqualTo(2);
        assertThat(replayed.status()).isEqualTo(JobStatus.QUEUED);
    }

    @Test
    void recoversStaleRunningJobAndFailsJobOverMaxAttempts() {
        Instant now = Instant.parse("2026-12-26T08:00:00Z");
        AiJob stuckRetryable = new AiJob(
                UUID.randomUUID(), "tenant-alpha", "user-1", "corr-20", "SUMMARY", "payload",
                JobStatus.RUNNING, 1, null, null, now.minusSeconds(600), now.minusSeconds(600));
        AiJob stuckExhausted = new AiJob(
                UUID.randomUUID(), "tenant-alpha", "user-1", "corr-21", "SUMMARY", "payload",
                JobStatus.RUNNING, 3, null, null, now.minusSeconds(600), now.minusSeconds(600));
        repository.save(stuckRetryable);
        repository.save(stuckExhausted);

        JobRecoveryService recovery = new JobRecoveryService(repository, jobService, 3, 300);
        int count = recovery.recoverStaleJobs(now);

        assertThat(count).isEqualTo(2);
        assertThat(repository.findByIdInternal(stuckExhausted.jobId()).orElseThrow().status())
                .isEqualTo(JobStatus.FAILED);
    }
}
```

### `AiJobControllerTest.java`

```java
package com.example.agentic.jobs.api;

import com.example.agentic.jobs.domain.AiJob;
import com.example.agentic.jobs.domain.JobQueueFullException;
import com.example.agentic.jobs.domain.JobStatus;
import com.example.agentic.jobs.service.AiJobService;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AiJobController.class)
@Import(JobExceptionHandler.class)
class AiJobControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AiJobService jobService;

    @Test
    void submitReturns202AcceptedAndLocationHeader() throws Exception {
        UUID jobId = UUID.randomUUID();
        AiJob job = new AiJob(
                jobId, "tenant-alpha", "user-1", "corr-77", "SUMMARY", "payload",
                JobStatus.QUEUED, 1, null, null, Instant.now(), Instant.now());
        when(jobService.submitJob("tenant-alpha", "user-1", "corr-77", "SUMMARY", "payload"))
                .thenReturn(job);

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-User-Id", "user-1")
                        .header("X-Correlation-Id", "corr-77")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"taskType\":\"SUMMARY\",\"promptPayload\":\"payload\"}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", "/api/v1/jobs/" + jobId))
                .andExpect(jsonPath("$.status").value("QUEUED"));
    }

    @Test
    void returns404WhenWrongOwnerQueriesJob() throws Exception {
        UUID jobId = UUID.randomUUID();
        when(jobService.getOwnedJob(jobId, "tenant-alpha", "attacker"))
                .thenThrow(new NoSuchElementException("Job not found"));

        mockMvc.perform(get("/api/v1/jobs/" + jobId)
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-User-Id", "attacker"))
                .andExpect(status().isNotFound());
    }

    @Test
    void returns503WhenWorkerQueueIsFull() throws Exception {
        when(jobService.submitJob(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new JobQueueFullException("Queue full", null));

        mockMvc.perform(post("/api/v1/jobs")
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-User-Id", "user-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"taskType\":\"SUMMARY\",\"promptPayload\":\"payload\"}"))
                .andExpect(status().isServiceUnavailable());
    }
}
```

---

## 9. Common Errors & Debugging

1. **Unbounded executor causing `OutOfMemoryError` under spike traffic:**  
   Leaving `queueCapacity` unset in `ThreadPoolTaskExecutor` defaults to `Integer.MAX_VALUE`! Always set explicit bounds and `AbortPolicy`.
2. **Stale `correlationId` appearing in unrelated job logs:**  
   Forgetting `MDC.remove(...)` in a `finally` block leaks context across reused worker threads.
3. **Returning `403` vs `404` on wrong-owner lookup:**  
   Returning `403` confirms that the `jobId` exists for another tenant/user. Returning `404` prevents UUID probing.
4. **Cancelled job overwritten to `SUCCEEDED`:**  
   Re-check `latest.status() == JobStatus.CANCELLED` right before writing `SUCCEEDED`, not just when the job starts.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 50 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Job store | `InMemoryAiJobRepository` (prototype) | PostgreSQL table (`agent_runs` from Day 47) + Flyway |
| Headers | `X-Tenant-Id` / `X-User-Id` headers | Derived strictly from verified JWT claims (Day 52) |
| Queue backpressure | `ThreadPoolTaskExecutor` → `503` | Distributed queue (Kafka Day 49 / SQS) + `Retry-After` header |
| Multi-pod recovery | `ApplicationReadyEvent` scan | Lease heartbeat column (`locked_until`) so live pods aren't double-recovered |

**Engineering rules applied today:**
- **Rule 3 (Ownership enforced in code):** `findByIdAndTenantAndOwner` guards read, cancel, and replay.
- **Rule 6 (Bounded resources):** Fixed core/max pool sizes, bounded queue, and `maxAttempts` cap during recovery.
- **Rule 11 (Separate prototype vs prod):** `InMemoryAiJobRepository` is explicitly tagged prototype-only.

---

## 11. Real-World Example

On an enterprise wholesale platform, regional managers upload a month's worth of GST reconciliation PDFs and trigger an AI variance summary job. `POST /api/v1/jobs` immediately returns `202 Accepted` with `Location: /api/v1/jobs/...`. The browser polls every 2 seconds while the worker thread finishes extraction and LLM analysis under a preserved `correlationId`. If a pod deploys mid-job, `JobRecoveryService` safely re-queues the stale job once the lease expires.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Compare HTTP `200` blocking calls vs `202 Accepted` + `Location` polling.
2. **10 min — Architecture:** Walk through every state transition in the Mermaid `stateDiagram-v2`.
3. **35 min — Coding:** Implement the bounded Java 17 executor, `AiJobService`, `JobRecoveryService`, and controller.
4. **10 min — Testing:** Run `mvn test` and probe `202`, polling, and `404` ownership rejection with `curl.exe`.
5. **10 min — Notes:** Document the MDC cleanup rule for pooled threads.

**Assignment:** Add an explicit `Retry-After: 5` HTTP header inside `JobExceptionHandler.handleQueueFull` and write a MockMvc assertion verifying it.

### Definition of Done
- [ ] `POST /api/v1/jobs` returns `202 Accepted` with `jobId` and `Location` header.
- [ ] Worker pool is bounded with explicit `corePoolSize`, `maxPoolSize`, `queueCapacity`, and `AbortPolicy`.
- [ ] `MDC` correlation ID is set on start and removed in `finally`.
- [ ] Ownership checks block cross-tenant and cross-user reads/cancels/replays with `404`.
- [ ] All unit and `@WebMvcTest` tests pass with `mvn test`.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **Why return `202 Accepted` with a `Location` header for long-running AI tasks?**
   - It frees web-server threads immediately, eliminates gateway `504` timeouts, and gives clients a standard REST URI to poll status, cancel, or replay.
2. **Why is leaving `ThreadPoolTaskExecutor.queueCapacity` at its default dangerous?**
   - It defaults to `Integer.MAX_VALUE` (effectively unbounded), allowing traffic bursts to exhaust heap memory instead of applying fast backpressure (`503`).
3. **How do you propagate correlation IDs safely into async worker threads?**
   - Persist `correlationId` on the job record, call `MDC.put(...)` at the start of the runnable, and clear every key inside a `finally` block.
4. **Why return `404` instead of `403` when a user accesses another tenant's `jobId`?**
   - To avoid confirming the existence of another tenant's job identifier (ID enumeration prevention).
5. **What makes startup crash recovery safe across multiple Kubernetes pods?**
   - Recover only jobs whose heartbeat/lease (`locked_until` or `updatedAt`) expired beyond a safety threshold, and cap retries with `maxAttempts`.
