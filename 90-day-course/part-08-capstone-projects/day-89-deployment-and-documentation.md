# Day 89 — Deployment & Documentation: Multi-Stage Docker, Compose Stack, Runbook, and Portfolio README

| Field | Value |
| :--- | :--- |
| **Part** | Part VIII — Capstone Projects |
| **Day** | Day 89 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Production multi-stage `Dockerfile`, `.dockerignore`, `docker-compose.yml` (app + pgvector + redis + optional ollama), configuration guide table, `LlmReadinessHealthIndicator` + tests, Mermaid deployment diagram, `curl.exe` examples, operations runbook, honest known limitations, and portfolio-ready `README.md` template |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 88 — Final Testing and Security](./day-88-final-testing-and-security.md) |
| **Next** | [Day 90 — Final Review and Interview](./day-90-final-review-and-interview.md) |

---

## 1. Concept (Simple English + Hinglish)

Code that only runs inside IntelliJ on your laptop is not a deployable backend system. Today we package the capstone cleanly for **reproducible deployment, honest operations, and portfolio presentation**:
- **Multi-stage `Dockerfile`:** Compiles with `eclipse-temurin:17-jdk` and runs the slim fat JAR on `eclipse-temurin:17-jre-jammy` as a **non-root user** with container-aware JVM memory (`-XX:MaxRAMPercentage=75.0`).
- **`docker-compose.yml`:** Starts `app` + `pgvector/pgvector:pg16` + `redis:7-alpine`, plus an **optional `ollama` profile** (`--profile ollama`) so laptops without GPU/RAM headroom still bring up the deterministic core stack cleanly!
- **Configuration contract + HealthIndicator:** Every setting has an explicit env var, safe default, and secret classification. `LlmReadinessHealthIndicator` checks Ollama honestly without crashing core billing liveness!
- **Runbook, honest limitations & portfolio README:** Document *what works today*, *what is mocked*, and *how to recover when dependencies fail*.

**Hinglish intuition:**
Interview ya production review mein ek cheez sabse zyada impress karti hai: **clean deployment aur honest documentation!** Koi bhi senior engineer fake "100% production ready" claim turant pakad leta hai. Isliye hum `docker-compose.yml` ke saath clear `.env.example`, copy-paste `curl.exe` commands, operations runbook, aur **"Known Limitations"** section likhte hain jo sach batata hai ki prototype mein kya in-memory/mocked hai!

### When to Use Docker Compose — and When NOT to

- **Use** Docker Compose for local integration environments, demos, staging sandboxes, and single-host small workloads.
- **Do NOT** use raw Docker Compose with static secrets in `.env` files for multi-region production — use Kubernetes/ECS/Cloud Run with managed PostgreSQL, managed Redis, Vault/Secrets Manager, TLS ingress, and automated backups.

---

## 2. Internals (Under the Hood)

### Multi-Stage Build Layer Caching

In our `Dockerfile`:
1. Stage 1 (`build`): Copy `pom.xml` first and run `mvn -B dependency:go-offline`, THEN copy `src/` and run `mvn -B package -DskipTests` (tests run explicitly in CI before Docker build!). Changing one Java file reuses the cached Maven dependency layer.
2. Stage 2 (`runtime`): Contains **only** the JRE + `app.jar` — no Maven, no source code, no JDK compiler — reducing image size and attack surface.
3. Non-root user (`appuser:appgroup`, UID/GID `10001`): If a vulnerability ever occurred inside the JVM, the attacker does NOT own root inside the container.
4. Liveness vs Readiness: `/actuator/health/liveness` stays `UP` as long as Spring Boot responds (so Kubernetes does NOT restart billing pods just because Ollama is slow!). `/actuator/health/readiness` exposes database/LLM details honestly.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    User["Client / Operator Browser / curl.exe"] --> App["Spring Boot 3.5.16 App (Java 17, port 8080)"]
    App --> PG["PostgreSQL 16 + pgvector (port 5432)"]
    App --> Redis["Redis 7 Alpine (port 6379)"]
    App -. "optional profile: ollama" .-> Ollama["Ollama qwen3:4b (port 11434)"]
    Prom["Metrics Scraper"] --> Act["/actuator/health and /actuator/metrics"]
    Act --> App
```

### Package Tree Diff (Day 89)

```text
project-root/
├── Dockerfile
├── .dockerignore
├── docker-compose.yml
├── .env.example
└── src/
    ├── main/
    │   ├── java/com/example/agentic/ops/
    │   │   ├── LlmReadinessHealthIndicator.java
    │   │   └── ProdSafeConfigValidator.java
    │   └── resources/
    │       └── application-prod.yml
    └── test/
        └── java/com/example/agentic/ops/
            └── LlmReadinessHealthIndicatorTest.java
```

---

## 4. Dependencies & Configuration

### Complete Configuration Guide Table

| Environment Variable | Spring Property | Default | Required in Prod? | Secret? | Purpose |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `SPRING_PROFILES_ACTIVE` | `spring.profiles.active` | `default` | Yes (`prod`) | No | Activates hardened prod settings |
| `SERVER_PORT` | `server.port` | `8080` | No | No | HTTP listening port |
| `DB_URL` | `spring.datasource.url` | none in prod | Yes (when JPA enabled) | No | PostgreSQL JDBC URL |
| `DB_USERNAME` | `spring.datasource.username` | none in prod | Yes (when JPA enabled) | No | DB application role |
| `DB_PASSWORD` | `spring.datasource.password` | none in prod | Yes (when JPA enabled) | **Yes** | DB password from secret manager |
| `REDIS_HOST` | `spring.data.redis.host` | `localhost` | Yes (when Redis enabled) | No | Redis hostname |
| `REDIS_PASSWORD` | `spring.data.redis.password` | empty | Yes (in prod) | **Yes** | Redis AUTH secret |
| `OLLAMA_BASE_URL` | `billing.ai.ollama-base-url` | `http://localhost:11434` | Optional | No | Local LLM endpoint |
| `OLLAMA_MODEL` | `billing.ai.model` | `qwen3:4b` | Optional | No | Quantized model tag |
| `BILLING_AI_ENABLED` | `billing.ai.enabled` | `true` | No | No | Kill-switch to force deterministic-only mode |
| `BILLING_LIVE_SEND` | `billing.messaging.live-send-enabled` | `false` | Keep `false` until verified | No | Safety lock preventing accidental sends |
| `JOBSEARCH_AUTO_APPLY` | `jobsearch.auto-apply-enabled` | `false` | Always `false` | No | Privacy lock blocking auto-apply |

### `Dockerfile` (Multi-Stage, Non-Root, Java 17)

```dockerfile
# Stage 1: Build with JDK 17 + Maven
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /workspace
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

# Stage 2: Minimal JRE 17 runtime as non-root user
FROM eclipse-temurin:17-jre-jammy AS runtime
RUN groupadd --system --gid 10001 appgroup \
    && useradd --system --uid 10001 --gid appgroup --no-create-home appuser

WORKDIR /app
COPY --from=build --chown=appuser:appgroup /workspace/target/*.jar /app/app.jar

USER appuser
EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Djava.security.egd=file:/dev/./urandom"

HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
```

> Note: Check whether `curl` is installed in `eclipse-temurin:17-jre-jammy` when building locally; if absent, install `curl` in the `RUN` layer or use Kubernetes HTTP probes instead of Docker `HEALTHCHECK`.

### `.dockerignore`

```text
target/
.git/
.gitignore
.env
*.md
.idea/
.vscode/
```

### `.env.example` (Commit Template Only — Never Real Secrets!)

```env
SPRING_PROFILES_ACTIVE=prod
POSTGRES_DB=agentic
POSTGRES_USER=agentic_app
POSTGRES_PASSWORD=CHANGE_ME_LOCAL_ONLY
REDIS_PASSWORD=CHANGE_ME_REDIS_LOCAL_ONLY
OLLAMA_BASE_URL=http://ollama:11434
OLLAMA_MODEL=qwen3:4b
BILLING_AI_ENABLED=true
BILLING_LIVE_SEND=false
JOBSEARCH_AUTO_APPLY=false
```

### `docker-compose.yml`

```yaml
services:
  app:
    build:
      context: .
      dockerfile: Dockerfile
    ports:
      - "8080:8080"
    environment:
      SPRING_PROFILES_ACTIVE: ${SPRING_PROFILES_ACTIVE:-prod}
      DB_URL: jdbc:postgresql://postgres:5432/${POSTGRES_DB:-agentic}
      DB_USERNAME: ${POSTGRES_USER:-agentic_app}
      DB_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
      REDIS_HOST: redis
      REDIS_PASSWORD: ${REDIS_PASSWORD:?Set REDIS_PASSWORD in .env}
      OLLAMA_BASE_URL: ${OLLAMA_BASE_URL:-http://ollama:11434}
      OLLAMA_MODEL: ${OLLAMA_MODEL:-qwen3:4b}
      BILLING_AI_ENABLED: ${BILLING_AI_ENABLED:-true}
      BILLING_LIVE_SEND: "false"
      JOBSEARCH_AUTO_APPLY: "false"
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_healthy
    restart: unless-stopped
    security_opt:
      - no-new-privileges:true

  postgres:
    image: pgvector/pgvector:pg16
    environment:
      POSTGRES_DB: ${POSTGRES_DB:-agentic}
      POSTGRES_USER: ${POSTGRES_USER:-agentic_app}
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
    volumes:
      - pgdata:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${POSTGRES_USER:-agentic_app} -d ${POSTGRES_DB:-agentic}"]
      interval: 10s
      timeout: 5s
      retries: 5
    restart: unless-stopped

  redis:
    image: redis:7-alpine
    command: ["sh", "-c", "exec redis-server --requirepass \"$REDIS_PASSWORD\" --appendonly yes"]
    environment:
      REDIS_PASSWORD: ${REDIS_PASSWORD:?Set REDIS_PASSWORD in .env}
    volumes:
      - redisdata:/data
    healthcheck:
      test: ["CMD-SHELL", "redis-cli -a \"$REDIS_PASSWORD\" ping | grep -q PONG"]
      interval: 10s
      timeout: 5s
      retries: 5
    restart: unless-stopped

  ollama:
    image: ollama/ollama:latest
    profiles: ["ollama"]
    ports:
      - "11434:11434"
    volumes:
      - ollamadata:/root/.ollama
    restart: unless-stopped

volumes:
  pgdata:
  redisdata:
  ollamadata:
```

### `src/main/resources/application-prod.yml`

```yaml
server:
  port: ${SERVER_PORT:8080}
  shutdown: graceful
  error:
    include-stacktrace: never
    include-message: never

spring:
  lifecycle:
    timeout-per-shutdown-phase: 20s

management:
  endpoint:
    health:
      probes:
        enabled: true
      show-details: when_authorized
  endpoints:
    web:
      exposure:
        include: health,info,metrics

billing:
  ai:
    enabled: ${BILLING_AI_ENABLED:true}
    ollama-base-url: ${OLLAMA_BASE_URL:http://ollama:11434}
    model: ${OLLAMA_MODEL:qwen3:4b}
    connect-timeout-ms: 2000
    read-timeout-ms: 8000
  messaging:
    live-send-enabled: false

jobsearch:
  auto-apply-enabled: false
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Honest Health Indicator & Production Safety Validator

```java
package com.example.agentic.ops;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component("llmReadiness")
public class LlmReadinessHealthIndicator implements HealthIndicator {
    private final boolean aiEnabled;
    private final String model;
    private final String baseUrl;
    private final RestClient restClient;

    public LlmReadinessHealthIndicator(
            @Value("${billing.ai.enabled:true}") boolean aiEnabled,
            @Value("${billing.ai.ollama-base-url:http://localhost:11434}") String baseUrl,
            @Value("${billing.ai.model:qwen3:4b}") String model
    ) {
        this.aiEnabled = aiEnabled;
        this.baseUrl = baseUrl;
        this.model = model;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(2000);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Override
    public Health health() {
        if (!aiEnabled) {
            return Health.up()
                    .withDetail("mode", "DETERMINISTIC_ONLY")
                    .withDetail("aiEnabled", false)
                    .build();
        }
        try {
            String tags = restClient.get().uri("/api/tags").retrieve().body(String.class);
            boolean modelPresent = tags != null && tags.contains(model);
            return Health.up()
                    .withDetail("mode", modelPresent ? "LLM_READY" : "MODEL_MISSING_FALLBACK_ACTIVE")
                    .withDetail("endpoint", baseUrl)
                    .withDetail("model", model)
                    .withDetail("modelPresent", modelPresent)
                    .build();
        } catch (Exception ex) {
            // Core billing stays UP using deterministic fallback (Rule 9).
            return Health.up()
                    .withDetail("mode", "DEGRADED_FALLBACK_ACTIVE")
                    .withDetail("reason", ex.getClass().getSimpleName())
                    .withDetail("model", model)
                    .build();
        }
    }
}
```

```java
package com.example.agentic.ops;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ProdSafeConfigValidator {
    private final boolean liveMessagingEnabled;
    private final boolean autoApplyEnabled;

    public ProdSafeConfigValidator(
            @Value("${billing.messaging.live-send-enabled:false}") boolean liveMessagingEnabled,
            @Value("${jobsearch.auto-apply-enabled:false}") boolean autoApplyEnabled
    ) {
        this.liveMessagingEnabled = liveMessagingEnabled;
        this.autoApplyEnabled = autoApplyEnabled;
    }

    @PostConstruct
    public void validateSafetyLocks() {
        if (autoApplyEnabled) {
            throw new IllegalStateException("Startup blocked: jobsearch.auto-apply-enabled must stay false");
        }
        if (liveMessagingEnabled) {
            throw new IllegalStateException(
                    "Startup blocked: verify provider API, opt-in consent, and legal templates before enabling live messaging"
            );
        }
    }
}
```

### Operations Runbook (Keep in `/docs/RUNBOOK.md`)

1. **Startup:** Copy `.env.example` to `.env`, set local/secret-manager values, run `docker compose up -d --build` (add `--profile ollama` if GPU/RAM permits).
2. **Health checks:** Verify `GET /actuator/health/liveness` (`UP`) and `GET /actuator/health/readiness` (`mode: LLM_READY` or `DEGRADED_FALLBACK_ACTIVE`).
3. **LLM outage / kill-switch:** Set `BILLING_AI_ENABLED=false` and restart — core billing APIs & deterministic fallback stay online!
4. **Rollback:** Keep immutable image tags (`app:git-sha`), never deploy `:latest`; roll back by redeploying previous tag (`docker compose up -d`).
5. **Backup & restore:** Run nightly `pg_dump -Fc` to encrypted object storage and test quarterly `pg_restore` into a clean staging DB (Day 65).
6. **Secret rotation:** Rotate `DB_PASSWORD` / `REDIS_PASSWORD` in secret manager, roll app pods cleanly, verify `LogSecretAbsenceTest` still passes in CI.

### Honest Known Limitations

- In-memory repositories (`ConcurrentHashMap`), `IdempotencyStore`, `InMemoryVectorStore`, and `TenantMemoryService` are **prototype adapters** for local learning — data resets on JVM restart until swapped to PostgreSQL + `pgvector` + Redis.
- Header-based resolvers (`X-Actor-Role`, `X-Tenant-Id`) **must** be replaced with Spring Security OAuth2/JWT verification before internet exposure.
- `MockMessagingAdapter` sends **no** real WhatsApp/SMS/email.
- `MockPermittedJobSourceAdapter` serves curated fixtures — no live external ATS feed connected.
- `DeterministicEmbeddingService` uses hashed bag-of-words — swap to Ollama/embedding API + `pgvector` for semantic recall.

### Portfolio-Ready `README.md` Template

````markdown
# Agentic AI Enterprise Backend Capstone (Java 17 + Spring Boot 3.5.16)

Three production-minded backend capstones demonstrating safe Agentic AI engineering:
1. **Wholesale Billing Assistant:** Deterministic `BigDecimal` pricing/GST, stock invariants, AI draft-intent parsing (LLM never sets price/tax/total), role-gated approvals, append-only audit trail, mock messaging adapter, and idempotent sharing.
2. **Job-Search Agent:** Permitted/mock source adapter (zero scraping), PII redaction before optional LLM calls, deterministic weighted scoring, strict no-auto-apply policy, and formula-injection-safe CSV export.
3. **Enterprise Document Agent:** Async `202 Accepted` multi-doc ingestion, pre-retrieval `tenantId` + `role` ACL filtering, RAG citations, tenant-scoped memory, and Micrometer metrics.

## Quick Start (Windows)
```bat
copy .env.example .env
mvn clean test
docker compose up -d --build
curl.exe http://localhost:8080/actuator/health/liveness
```

## Optional Local LLM Profile
```bat
docker compose --profile ollama up -d
```

## Engineering Principles
- Backend services own pricing, stock, authz, and approvals — LLMs only produce untrusted typed intents.
- Graceful deterministic fallback when Ollama is unavailable.
- Automated security suite: prompt injection, tool authz, approval bypass, CSV formula injection, outbox deduplication, and Logback `ListAppender` secret-absence checks.
````

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Command Prompt (`cmd`)

```bat
mvn test -Dtest=LlmReadinessHealthIndicatorTest
docker compose config
docker build -t agentic-capstone:dev .
curl.exe -s http://localhost:8080/actuator/health/liveness
curl.exe -s http://localhost:8080/actuator/health/readiness
curl.exe -s -X POST http://localhost:8080/api/v1/billing/assistant/draft-invoice -H "Content-Type: application/json" -d "{\"prompt\":\"2 bags of Basmati Rice for Sharma Traders\"}"
```

### PowerShell

```powershell
mvn test "-Dtest=LlmReadinessHealthIndicatorTest"
docker compose config
curl.exe -s http://localhost:8080/actuator/health/liveness
curl.exe -s http://localhost:8080/actuator/health/readiness
```

---

## 7. Expected Output

`GET /actuator/health/readiness`:

```json
{
  "status": "UP",
  "components": {
    "llmReadiness": {
      "status": "UP",
      "details": {
        "mode": "DEGRADED_FALLBACK_ACTIVE",
        "reason": "ResourceAccessException",
        "model": "qwen3:4b"
      }
    }
  }
}
```

---

## 8. Tests (`LlmReadinessHealthIndicatorTest` + Safety Lock Test)

```java
package com.example.agentic.ops;

import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LlmReadinessHealthIndicatorTest {

    @Test
    void reportsDeterministicOnlyWhenAiDisabled() {
        LlmReadinessHealthIndicator indicator =
                new LlmReadinessHealthIndicator(false, "http://127.0.0.1:1", "qwen3:4b");
        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("DETERMINISTIC_ONLY", health.getDetails().get("mode"));
    }

    @Test
    void staysUpInDegradedFallbackWhenOllamaUnreachable() {
        LlmReadinessHealthIndicator indicator =
                new LlmReadinessHealthIndicator(true, "http://127.0.0.1:1", "qwen3:4b");
        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals("DEGRADED_FALLBACK_ACTIVE", health.getDetails().get("mode"));
    }

    @Test
    void blocksStartupIfUnsafeAutoApplyOrLiveMessagingEnabled() {
        ProdSafeConfigValidator badAutoApply = new ProdSafeConfigValidator(false, true);
        assertThrows(IllegalStateException.class, badAutoApply::validateSafetyLocks);

        ProdSafeConfigValidator badMessaging = new ProdSafeConfigValidator(true, false);
        assertThrows(IllegalStateException.class, badMessaging::validateSafetyLocks);
    }
}
```

---

## 9. Common Errors & Debugging

1. **`docker-compose.yml` fails with `Set POSTGRES_PASSWORD in .env`** — Intentional! Fail fast rather than shipping weak hardcoded passwords. Copy `.env.example` to `.env` first.
2. **Running container as root** — Add `appuser` (UID `10001`) and `USER appuser` plus `security_opt: no-new-privileges:true`.
3. **Healthcheck loops restarting the billing app during Ollama outage** — Keep `LlmReadinessHealthIndicator` returning `UP` with `DEGRADED_FALLBACK_ACTIVE` details since billing operates deterministically without Ollama!
4. **Copying `.env` or `target/` into Docker build context** — Always keep `.dockerignore` updated so secrets never bake into image layers.

---

## 10. Production Considerations & Engineering Rules

| Concern | Docker Compose (Day 89) | Cloud / Kubernetes Prod |
| :--- | :--- | :--- |
| Secrets | `.env` (uncommitted) | Vault / AWS Secrets Manager / K8s ExternalSecrets |
| Postgres & Redis | Local container volumes | Managed HA clusters with automated backups & TLS |
| Ingress | Plain HTTP `:8080` | TLS termination, WAF, rate limiting, OAuth2 JWT gateway |
| Rollouts | `docker compose up -d` | Blue/green or canary with immutable image digests |

**Engineering Rules applied today:**
- **Rule 8:** `.dockerignore` + `.env.example` keep secrets out of images and Git.
- **Rule 9:** `LlmReadinessHealthIndicator` honestly reports fallback mode without killing the service.
- **Rule 11:** Honest Known Limitations clearly separate prototype adapters from production infra.

---

## 11. Real-World Example

A hiring manager clones your capstone repo, runs `docker compose config`, reads your architecture Mermaid diagram, tests `curl.exe` on billing drafts and job CSV export, and checks your "Known Limitations" section. Instead of claiming fake perfection, you transparently explain exactly where `pgvector`, Spring Security JWT, and WhatsApp Business API plug into your clean port interfaces.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Compare liveness vs readiness probes for AI-assisted services.
2. **10 min — Architecture:** Review every arrow and port in the Mermaid deployment diagram.
3. **30–45 min — Coding:** Create `Dockerfile`, `.dockerignore`, `docker-compose.yml`, `.env.example`, `application-prod.yml`, `LlmReadinessHealthIndicator`, and `ProdSafeConfigValidator`.
4. **10 min — Testing:** Run `LlmReadinessHealthIndicatorTest` and `docker compose config`.
5. **5–10 min — Notes:** Verify every environment variable in your config guide table matches YAML.

**Assignment:** Add a GitHub Actions workflow YAML note in your repo running `mvn test` and `docker build --no-cache` on every PR.

**Definition of Done:**
- [ ] Multi-stage `Dockerfile` runs Java 17 JRE as non-root user.
- [ ] `docker-compose.yml` uses `pgvector/pgvector:pg16`, `redis:7-alpine`, and optional `ollama` profile with zero hardcoded secrets.
- [ ] `LlmReadinessHealthIndicatorTest` passes.
- [ ] Runbook, known limitations, `curl.exe` examples, and portfolio README are complete.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Why use a multi-stage `Dockerfile` for Spring Boot apps?**
   It separates Maven/JDK build tooling from the slim JRE runtime image, cutting image size, reducing CVEs, speeding deployments, and keeping source code out of production containers.
2. **Why should an Ollama outage NOT fail the billing app's liveness probe?**
   Liveness triggers container restarts. Restarting healthy Java pods won't fix a down LLM and creates cascading outages; report degraded fallback in readiness/metrics while keeping deterministic billing APIs serving traffic.
3. **Why use `-XX:MaxRAMPercentage=75.0` instead of a hardcoded `-Xmx`?**
   It adapts heap sizing cleanly to container cgroup memory limits, leaving headroom for metaspace, threads, direct buffers, and OS overhead to prevent OOMKills.
4. **Why include an explicit "Known Limitations" section in a portfolio or design doc?**
   Engineering credibility comes from clearly distinguishing verified production features from mocked/in-memory prototype components and stating concrete upgrade steps.
5. **Why run `app` as a non-root UID (`10001`) with `no-new-privileges:true`?**
   Defense in depth: even if an RCE vulnerability is exploited inside the JVM, the process lacks root privileges and cannot install packages or easily escalate privileges.
