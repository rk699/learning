# Day 58 — Docker

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 58 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Multi-stage `Dockerfile` (Temurin 17 JDK → JRE, non-root, `-XX:MaxRAMPercentage`), `.dockerignore`, full `docker-compose.yml` (`app-api`, `app-worker`, `postgres+pgvector`, `redis`, optional `ollama`), `ContainerRuntimeInfoController`, and tests |
| **Navigation** | [← Day 57 — Deployment Architecture](./day-57-deployment-architecture.md) · [Index](../README.md) · [Day 59 — Kubernetes →](./day-59-kubernetes.md) |

---

## 1. Concept

### Simple English
*"It works on my laptop!"* fails in production because laptops differ in Java patch versions, OS libraries, environment variables, and database setups. **Docker** packages your compiled Spring Boot app plus its exact JRE 17 runtime into an immutable **image** that runs identically as an isolated **container** on Windows, macOS, Linux, or Kubernetes.

Six Docker primitives matter for backend AI engineers:
1. **Multi-stage Image:** Stage 1 compiles with JDK 17 + Maven; Stage 2 copies only the extracted Spring Boot JAR layers into a slim JRE 17 image — smaller attack surface and faster pulls.
2. **Non-root User:** Running as UID `0` (root) lets a container breakout compromise the host. Always switch to a dedicated non-root user (`appuser`, UID `10001`).
3. **Container-aware JVM Memory:** `-XX:MaxRAMPercentage=75.0` tells Java 17 to respect the container's cgroup memory limit instead of grabbing host RAM and getting OOM-killed (`exit code 137`).
4. **Volumes:** Named volumes keep PostgreSQL (`pgvector`), Redis, and downloaded Ollama models safe when containers restart or rebuild.
5. **Networks:** A private Docker bridge network lets `app-api` talk to `postgres:5432` and `redis:6379` by service name — without exposing DB ports to the public internet.
6. **Health Checks & Resource Limits:** `healthcheck` gates startup order (`depends_on: condition: service_healthy`); memory/CPU limits stop one runaway container from crashing your laptop or host.

### Natural Hinglish
Seedhi baat: **Container ke andar poora JDK 17 aur Maven compiler bhejna waste aur security risk dono hai.** Multi-stage `Dockerfile` ek simple trick hai — pehle kitchen (`jdk-jammy`) mein build pakao, phir serve sirf plate (`jre-jammy`) mein karo!

Aur ek classic production bug jo har fresher karta hai: container ko `512m` memory limit de dete hain par JVM ko flags nahi dete (ya hardcode `-Xmx2g` kar dete hain). Container turant **`OOMKilled (Exit 137)`** ho jaata hai! **`-XX:MaxRAMPercentage=75.0`** aur **`-XX:+ExitOnOutOfMemoryError`** lagane se JVM container ki limit respect karta hai aur 25% room native memory, threads, aur metaspace ke liye chhodta hai.

### Why & When to Use It (and When NOT to)
- **Use Docker when:**
  - Running reproducible local stacks (`postgres` + `pgvector` + `redis` + `app-api` + `app-worker`).
  - Shipping immutable artifacts through CI/CD into staging and Kubernetes.
- **Do NOT:**
  - Store secrets (`API_KEY`, DB passwords) inside `Dockerfile` `ENV` or `COPY .env` — image layers persist forever!
  - Put `target/` or `.git/` in the Docker build context — use `.dockerignore`.
  - Run `ollama` inside your Spring Boot container — keep it as its own service (or host GPU process).

---

## 2. Internals (Under the Hood)

1. **Docker Layer Caching:** Docker caches each `COPY` and `RUN` instruction. By copying `pom.xml` first and running `mvn -B dependency:go-offline`, code changes in `src/` reuse the cached Maven repository layer — cutting rebuilds from minutes to seconds.
2. **Spring Boot Layered JAR Extraction (`jarmode=layertools`):**
   - Spring Boot `3.5.16` supports `java -Djarmode=layertools -jar app.jar extract` (or `jarmode=tools` in newer layouts; `layertools` remains supported for layered extraction).
   - Extracting `dependencies`, `spring-boot-loader`, `snapshot-dependencies`, and `application` into separate Docker `COPY` layers means pushing a 50 KB code fix only uploads the tiny `application` layer!
3. **JVM Memory Budget Inside Containers:**
   - Java 17 enables `-XX:+UseContainerSupport` by default.
   - Setting `-XX:MaxRAMPercentage=75.0` inside a `1024m` container gives the heap ~`768 MB`, leaving ~`256 MB` for thread stacks, metaspace, direct ByteBuffers (Netty/WebClient), and OS overhead.
4. **Exec Form `ENTRYPOINT`:**
   - Always use JSON array `ENTRYPOINT ["java", ...]` (exec form), NOT shell form `ENTRYPOINT java ...`, so `java` runs as **PID 1** and directly receives `SIGTERM` from Docker/Kubernetes for graceful shutdown!

---

## 3. Architecture & Request Flow

```mermaid
flowchart TB
    subgraph HOST["Host / Windows Docker Desktop"]
        subgraph NET["Private Bridge Network: agentic-net"]
            API["app-api (non-root UID 10001, 1GB limit, :8080)"]
            WRK["app-worker (non-root UID 10001, 1GB limit, :8081)"]
            PG["postgres (pgvector/pgvector:0.8.0-pg16, volume)"]
            RD["redis (redis:7.4-alpine, volume)"]
            OL["ollama (optional profile: local-llm, :11434)"]
        end
    end
    Client["Browser / curl.exe"] --> API
    API --> PG
    API --> RD
    WRK --> PG
    WRK --> RD
    WRK --> OL
```

### Project File Tree Diff

```text
.dockerignore                                                [NEW - Day 58]
Dockerfile                                                   [NEW - Day 58]
docker-compose.yml                                           [NEW - Day 58]
.env.example                                                 [NEW - Day 58]
src/main/java/com/example/agentic/runtime/                   [NEW - Day 58]
└── ContainerRuntimeInfoController.java
src/test/java/com/example/agentic/runtime/                   [NEW - Day 58]
└── ContainerRuntimeInfoControllerTest.java
```

---

## 4. Dependencies & Configuration

### `.dockerignore`

```text
.git
.github
.idea
.vscode
target
logs
*.log
*.md
.env
.env.*
docker-compose*.yml
Dockerfile*
```

### `Dockerfile` (Multi-Stage, Non-Root, Layered JAR)

```dockerfile
# syntax=docker/dockerfile:1.7

# ---- Stage 1: Build ----
FROM eclipse-temurin:17-jdk-jammy AS builder
WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn ./.mvn
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

COPY src ./src
RUN ./mvnw -B -DskipTests package

# Extract Spring Boot layers for fast cacheable runtime pulls
RUN mkdir -p /workspace/extracted && \
    java -Djarmode=layertools -jar target/agentic-ai-service-0.0.1-SNAPSHOT.jar extract --destination /workspace/extracted

# ---- Stage 2: Minimal Runtime ----
FROM eclipse-temurin:17-jre-jammy AS runtime

RUN apt-get update && \
    apt-get install -y --no-install-recommends curl && \
    rm -rf /var/lib/apt/lists/* && \
    groupadd --gid 10001 appgroup && \
    useradd --uid 10001 --gid appgroup --shell /usr/sbin/nologin --create-home appuser

WORKDIR /app

COPY --from=builder --chown=appuser:appgroup /workspace/extracted/dependencies/ ./
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/spring-boot-loader/ ./
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/snapshot-dependencies/ ./
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/application/ ./

USER 10001:10001

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=50.0 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"
ENV SERVER_PORT=8080

EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=30s --retries=3 \
  CMD curl -fsS http://127.0.0.1:${SERVER_PORT}/actuator/health/readiness || exit 1

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
```

> **Spring Boot `3.5.16` Detail:** Boot 3.2+ moved `JarLauncher` to `org.springframework.boot.loader.launch.JarLauncher` (previously `org.springframework.boot.loader.JarLauncher`). Using the old class name causes `ClassNotFoundException`!

### `.env.example` (Commit Template Only — Never Commit Real `.env`)

```properties
POSTGRES_DB=agentic
POSTGRES_USER=agentic_app
POSTGRES_PASSWORD=CHANGE_ME_LOCAL_ONLY
REDIS_PASSWORD=CHANGE_ME_REDIS_LOCAL
OLLAMA_BASE_URL=http://host.docker.internal:11434
OLLAMA_MODEL=qwen3:4b
APP_IMAGE_TAG=local-dev
```

### `docker-compose.yml`

```yaml
services:
  postgres:
    image: pgvector/pgvector:0.8.0-pg16
    container_name: agentic-postgres
    environment:
      POSTGRES_DB: ${POSTGRES_DB:-agentic}
      POSTGRES_USER: ${POSTGRES_USER:-agentic_app}
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?Set POSTGRES_PASSWORD in .env}
    ports:
      - "127.0.0.1:5432:5432"
    volumes:
      - pgdata:/var/lib/postgresql/data
    networks:
      - agentic-net
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ${POSTGRES_USER:-agentic_app} -d ${POSTGRES_DB:-agentic}"]
      interval: 10s
      timeout: 5s
      retries: 5
    mem_limit: 1024m
    cpus: 1.0
    restart: unless-stopped

  redis:
    image: redis:7.4-alpine
    container_name: agentic-redis
    command: ["redis-server", "--appendonly", "yes", "--requirepass", "${REDIS_PASSWORD:?Set REDIS_PASSWORD in .env}"]
    ports:
      - "127.0.0.1:6379:6379"
    volumes:
      - redisdata:/data
    networks:
      - agentic-net
    healthcheck:
      test: ["CMD-SHELL", "redis-cli -a ${REDIS_PASSWORD} ping | grep PONG"]
      interval: 10s
      timeout: 5s
      retries: 5
    mem_limit: 256m
    cpus: 0.5
    restart: unless-stopped

  # Optional local Ollama container: activate with `docker compose --profile local-llm up -d`
  ollama:
    image: ollama/ollama:0.6.8
    container_name: agentic-ollama
    profiles: ["local-llm"]
    ports:
      - "127.0.0.1:11434:11434"
    volumes:
      - ollamadata:/root/.ollama
    networks:
      - agentic-net
    healthcheck:
      test: ["CMD", "ollama", "list"]
      interval: 20s
      timeout: 10s
      retries: 5
    mem_limit: 6144m
    restart: unless-stopped

  app-api:
    build:
      context: .
      dockerfile: Dockerfile
    image: agentic-ai-service:${APP_IMAGE_TAG:-local-dev}
    container_name: agentic-api
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_healthy
    environment:
      SPRING_PROFILES_ACTIVE: api,prod
      SERVER_PORT: "8080"
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/${POSTGRES_DB:-agentic}
      SPRING_DATASOURCE_USERNAME: ${POSTGRES_USER:-agentic_app}
      SPRING_DATASOURCE_PASSWORD: ${POSTGRES_PASSWORD}
      SPRING_DATA_REDIS_HOST: redis
      SPRING_DATA_REDIS_PORT: "6379"
      SPRING_DATA_REDIS_PASSWORD: ${REDIS_PASSWORD}
      OLLAMA_BASE_URL: ${OLLAMA_BASE_URL:-http://host.docker.internal:11434}
      OLLAMA_MODEL: ${OLLAMA_MODEL:-qwen3:4b}
    extra_hosts:
      - "host.docker.internal:host-gateway"
    ports:
      - "127.0.0.1:8080:8080"
    networks:
      - agentic-net
    read_only: true
    tmpfs:
      - /tmp
    security_opt:
      - no-new-privileges:true
    mem_limit: 1024m
    cpus: 1.0
    stop_grace_period: 35s
    restart: unless-stopped

  app-worker:
    image: agentic-ai-service:${APP_IMAGE_TAG:-local-dev}
    container_name: agentic-worker
    depends_on:
      app-api:
        condition: service_healthy
      postgres:
        condition: service_healthy
      redis:
        condition: service_healthy
    environment:
      SPRING_PROFILES_ACTIVE: worker,prod
      SERVER_PORT: "8081"
      AGENTIC_WORKER_MAX_CONCURRENCY: "4"
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/${POSTGRES_DB:-agentic}
      SPRING_DATASOURCE_USERNAME: ${POSTGRES_USER:-agentic_app}
      SPRING_DATASOURCE_PASSWORD: ${POSTGRES_PASSWORD}
      SPRING_DATA_REDIS_HOST: redis
      SPRING_DATA_REDIS_PORT: "6379"
      SPRING_DATA_REDIS_PASSWORD: ${REDIS_PASSWORD}
      OLLAMA_BASE_URL: ${OLLAMA_BASE_URL:-http://host.docker.internal:11434}
      OLLAMA_MODEL: ${OLLAMA_MODEL:-qwen3:4b}
    extra_hosts:
      - "host.docker.internal:host-gateway"
    networks:
      - agentic-net
    read_only: true
    tmpfs:
      - /tmp
    security_opt:
      - no-new-privileges:true
    mem_limit: 1024m
    cpus: 1.0
    stop_grace_period: 35s
    restart: unless-stopped

volumes:
  pgdata:
  redisdata:
  ollamadata:

networks:
  agentic-net:
    driver: bridge
```

> **Windows Docker Desktop Note:** On a 16 GB laptop where Ollama already runs natively on Windows, omit `--profile local-llm` so `app-api` and `app-worker` reach your host Ollama via `http://host.docker.internal:11434` instead of duplicating a 6 GB container! Also notice `read_only: true` + `tmpfs: [/tmp]` hardens the runtime filesystem.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/runtime/ContainerRuntimeInfoController.java`

```java
package com.example.agentic.runtime;

import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

@RestController
@RequestMapping("/api/v1/runtime")
public class ContainerRuntimeInfoController {

    private final Environment environment;

    public ContainerRuntimeInfoController(Environment environment) {
        this.environment = environment;
    }

    @GetMapping("/info")
    public RuntimeInfoResponse info() {
        Runtime runtime = Runtime.getRuntime();
        long mb = 1024L * 1024L;
        return new RuntimeInfoResponse(
                resolveHostName(),
                Arrays.asList(environment.getActiveProfiles()),
                System.getProperty("java.version"),
                runtime.availableProcessors(),
                runtime.maxMemory() / mb,
                runtime.totalMemory() / mb
        );
    }

    private String resolveHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException ex) {
            return "unknown";
        }
    }

    public record RuntimeInfoResponse(
            String hostName,
            List<String> activeProfiles,
            String javaVersion,
            int availableProcessors,
            long jvmMaxMemoryMb,
            long jvmTotalMemoryMb
    ) {
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
copy .env.example .env
notepad .env

rem Build container image cleanly
docker build -t agentic-ai-service:local-dev .

rem Verify non-root user and image size
docker image inspect agentic-ai-service:local-dev --format "User={{.Config.User}} Size={{.Size}}"

rem Start stack (using host Ollama on Windows)
docker compose up -d --build

rem Check container health and resource limits
docker compose ps
docker stats --no-stream

rem Probe container runtime info and health
curl.exe -s http://localhost:8080/api/v1/runtime/info
curl.exe -s http://localhost:8080/actuator/health/readiness

rem Inspect logs and stop cleanly (keeping volumes)
docker compose logs --tail=50 app-api
docker compose down
```

### PowerShell

```powershell
# Optional: also launch containerized Ollama if not installed on Windows
docker compose --profile local-llm up -d

# Check pgvector extension availability inside Postgres container
docker exec agentic-postgres psql -U agentic_app -d agentic -c "CREATE EXTENSION IF NOT EXISTS vector; \dx"

# Verify container runs as non-root UID 10001
docker exec agentic-api id
```

---

## 7. Expected Output

### `docker compose ps`

```text
NAME               IMAGE                             STATUS                   PORTS
agentic-api        agentic-ai-service:local-dev      Up 28 seconds (healthy)  127.0.0.1:8080->8080/tcp
agentic-postgres   pgvector/pgvector:0.8.0-pg16      Up 42 seconds (healthy)  127.0.0.1:5432->5432/tcp
agentic-redis      redis:7.4-alpine                  Up 42 seconds (healthy)  127.0.0.1:6379->6379/tcp
agentic-worker     agentic-ai-service:local-dev      Up 12 seconds (healthy)  8080/tcp
```

### `docker exec agentic-api id`

```text
uid=10001(appuser) gid=10001(appgroup) groups=10001(appgroup)
```

### `GET http://localhost:8080/api/v1/runtime/info`

```json
{
  "hostName": "8d41f3cb21e9",
  "activeProfiles": ["api", "prod"],
  "javaVersion": "17.0.14",
  "availableProcessors": 1,
  "jvmMaxMemoryMb": 768,
  "jvmTotalMemoryMb": 512
}
```

Notice `jvmMaxMemoryMb: 768` — exactly 75% of the `1024m` container limit!

---

## 8. Tests

### `src/test/java/com/example/agentic/runtime/ContainerRuntimeInfoControllerTest.java`

```java
package com.example.agentic.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ContainerRuntimeInfoController.class)
@ActiveProfiles("api")
class ContainerRuntimeInfoControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void returnsNonSecretJvmContainerMetadata() throws Exception {
        mockMvc.perform(get("/api/v1/runtime/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.javaVersion", startsWith("17")))
                .andExpect(jsonPath("$.activeProfiles", hasItem("api")))
                .andExpect(jsonPath("$.availableProcessors", greaterThan(0)))
                .andExpect(jsonPath("$.jvmMaxMemoryMb", greaterThan(0)));
    }
}
```

---

## 9. Common Errors & Debugging

1. **`ClassNotFoundException: org.springframework.boot.loader.JarLauncher`.**
   - **Cause:** Outdated launcher class name from Spring Boot 3.1 or older.
   - **Fix:** Use `org.springframework.boot.loader.launch.JarLauncher` in Spring Boot `3.5.16`.
2. **Container exits immediately with code `137` (`OOMKilled`).**
   - **Cause:** Hardcoded `-Xmx` larger than container `mem_limit`, or native memory spike.
   - **Fix:** Remove hardcoded `-Xmx`, use `-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError`, and confirm `docker inspect <id> --format "{{.State.OOMKilled}}"`.
3. **`app-api` cannot reach `localhost:11434` inside Docker on Windows.**
   - **Cause:** Inside a container, `localhost` points to the container itself, not Windows.
   - **Fix:** Use `http://host.docker.internal:11434` and verify Ollama listens on `0.0.0.0:11434` if blocked by Windows Firewall.
4. **Line endings error `/usr/bin/env: 'sh\r': No such file or directory` on `mvnw`.**
   - **Cause:** Windows CRLF endings committed in `mvnw`.
   - **Fix:** Add `*.sh text eol=lf` and `mvnw text eol=lf` to `.gitattributes`, and re-checkout `mvnw`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Dev / Laptop (`docker-compose.yml`) | Production |
| :--- | :--- | :--- |
| **Base image** | `eclipse-temurin:17-jre-jammy` + `curl` | Digest-pinned JRE or Distroless (`@sha256:...`) without shell/curl |
| **Secrets** | `.env` file (gitignored) | Secret Manager / Kubernetes Secrets / Vault |
| **Database** | Local container volume | Managed PostgreSQL + pgvector with automated backups |
| **Image tags** | `local-dev` | Immutable Git SHA tag, signed and scanned (Day 60) |

**Tied to the 12 Engineering Rules:**
- **Rule 8 (No secrets in images/code):** `.dockerignore` blocks `.env`, and `Dockerfile` contains zero secrets.
- **Rule 6 (Bounded resources):** Explicit `mem_limit`, `cpus`, and `-XX:MaxRAMPercentage=75.0` bound every container.
- **Rule 11 (Separate prototype vs prod):** Host-bound `127.0.0.1` ports in Compose prevent accidental LAN exposure during local dev.

---

## 11. Real-World Example

An enterprise document AI team deployed an un-layered fat JAR container running as `root` without `mem_limit`. A single 80 MB scanned PDF spiked heap usage, triggering host-level OOM that killed PostgreSQL on the same VM, while every 1-line prompt fix forced a 320 MB image upload. After adopting the multi-stage Temurin 17 layered `Dockerfile` (`appuser`, `read_only: true`, `-XX:MaxRAMPercentage=75.0`), deploys dropped from 4 minutes to 18 seconds and OOM blast radius stayed isolated to a single container.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Trace image layers, volumes, networks, and cgroup memory limits.
2. **10 min — Architecture:** Map which containers expose ports vs stay private on `agentic-net`.
3. **40 min — Coding:** Add `.dockerignore`, `Dockerfile`, `docker-compose.yml`, and `ContainerRuntimeInfoController`.
4. **15 min — Testing:** Build image, run `docker compose up -d`, inspect `id` (UID 10001) and `jvmMaxMemoryMb`.
5. **10 min — Notes:** Record your image size before and after multi-stage extraction.

### Assignment
- Test removing `read_only: true` vs keeping `tmpfs: [/tmp]` and record which directory Tomcat needs to write temp files.
- Add a `.gitattributes` rule enforcing LF endings for `mvnw`.

### Definition of Done
- [ ] Multi-stage `Dockerfile` builds cleanly with Temurin 17 JDK → JRE and non-root UID `10001`.
- [ ] `.dockerignore` excludes `.git`, `target`, and `.env`.
- [ ] `docker-compose.yml` starts `postgres`, `redis`, `app-api`, and `app-worker` with healthy status.
- [ ] `jvmMaxMemoryMb` matches ~75% of container `mem_limit`.
- [ ] `ContainerRuntimeInfoControllerTest` passes.

---

## 13. Interview Questions

1. **Why use a multi-stage `Dockerfile` for Spring Boot instead of copying `target/*.jar` into a JDK image?**
   *It keeps the compiler, Maven cache, and source code out of the final image, drastically reducing image size, pull latency, and CVE attack surface.*
2. **Why is `-XX:MaxRAMPercentage=75.0` safer than `-Xmx768m` in containerized Java 17 apps?**
   *Operations can tune container memory limits in Compose/Kubernetes without rebuilding or duplicating hardcoded JVM heap flags that risk `OOMKilled (137)` mismatches.*
3. **Why must `ENTRYPOINT` use exec form `["java", ...]` instead of shell form?**
   *Exec form makes Java PID 1 so Docker/Kubernetes `SIGTERM` signals reach Spring Boot directly, triggering graceful shutdown instead of waiting and sending `SIGKILL`.*
4. **Why should we extract Spring Boot layers (`dependencies`, `application`) in separate `COPY` instructions?**
   *Dependencies change rarely while application code changes often. Layer separation lets Docker cache dependencies locally and push only the small application layer on most builds.*
5. **What is the difference between `depends_on` alone vs `depends_on` with `condition: service_healthy`?**
   *Plain `depends_on` waits only for container start, not DB readiness. `service_healthy` waits until the container's `healthcheck` command succeeds, preventing boot-time connection errors.*
