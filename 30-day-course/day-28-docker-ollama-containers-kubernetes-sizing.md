# Day 28 — Docker, Ollama Containers, Kubernetes & CPU vs GPU Sizing

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 28 of 30 |
| **Estimated Study Time** | 2.5–3.5 hours (containers + compose + K8s manifests + sizing math + assignments) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama` · `Docker` · `Kubernetes` · `pgvector:pg16` |
| **Deliverable** | Production-hardened **multi-stage JVM Dockerfile**, full **`docker-compose.yml`** (`app + ollama + pgvector`), safe **Kubernetes manifests** (probes, PDB, GPU `nodeSelector`/tolerations, HPA caution), and a `BigDecimal` **Capacity & Cost Break-Even Calculator** with offline JUnit 5 tests |
| **Navigation** | [← Day 27 — Agent Evaluation Frameworks](./day-27-agent-evaluation-frameworks-faithfulness-tool-accuracy.md) · [Course Index](./README.md) · [Day 29 — Spring AI vs LangChain4j vs Custom →](./day-29-spring-ai-vs-langchain4j-vs-custom-orchestrators.md) |

---

## Learning Objectives

By the end of Day 28, you will be able to:

1. Build a **minimal, non-root, container-aware multi-stage JVM Dockerfile** using `eclipse-temurin:17-jre-alpine` and `-XX:MaxRAMPercentage=75.0` without OOM-killing pods.
2. Run your full local stack (**Spring Boot + Ollama + PostgreSQL/pgvector**) reproducibly via `docker-compose.yml` with persistent model volumes and strict startup healthchecks.
3. Author production **Kubernetes manifests** that never probe Ollama inside `livenessProbe`, isolate GPU workloads with `nodeSelector` and `tolerations`, and avoid thundering-herd HPA misconfigurations on CPU inference queues.
4. Calculate **weights + KV cache + concurrency RAM/VRAM** for `4B`, `8B`, and `14B` quantized models and run an honest **self-hosted Ollama vs cloud API break-even analysis**.
5. Ship a `BigDecimal` Java capacity calculator and a safe Actuator `/actuator/health/llm` indicator verified by offline JUnit 5 tests.

---

## 1. Core Concepts

### 1.1 Why AI Containers Fail Differently Than Standard REST Apps

Standard Spring Boot microservices are CPU-bursty, stateless, and consume `250 MB–1 GB` of RAM. An Agentic AI deployment splits into **two completely different resource profiles**:

| Tier | Workload Profile | Memory Pattern | Scaling Strategy | Crash Blast Radius |
| :--- | :--- | :--- | :--- | :--- |
| **Spring Boot Agent API** | I/O-bound (waiting on HTTP/JDBC/RAG) | Small JVM heap (`512 MB–1 GB` + off-heap headroom) | Horizontal replicas (fast cold start: ~3–8 s) | Low if stateless & DB-backed |
| **Ollama Inference Server** | Compute & memory-bandwidth bound (`llama.cpp`) | Large static weights (`2.5–10 GB`) + dynamic KV cache | Vertical GPU / fixed pool + bounded queue | **High** — restarting drops in-flight generations and costs seconds to reload |
| **PostgreSQL + pgvector** | Memory-mapped HNSW index + ACID state | Shared buffers + index RAM + WAL disk | StatefulSet / managed RDS / Cloud SQL | **Critical** — holds memory, approvals, idempotency keys & audit hashes |

> **Golden Deployment Rule:** Never bundle Ollama weights **inside** your Spring Boot Docker image. Your Java artifact changes multiple times per day (`~45 MB` layer diff); model weights (`2.5–9 GB`) change monthly. Keep them in separate containers with a persistent volume (`ollama_models`).

### 1.2 Container-Aware JVM Memory Math

Inside Docker/Kubernetes, **never hardcode `-Xmx`** if you control memory via container limits — change the manifest limit once and you risk either wasting RAM or getting killed by Linux `OOMKilled` (exit code `137`).

Use `-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:MaxMetaspaceSize=256m`:
- The **remaining 25%** of the container cgroup limit is NOT wasted — it reserves headroom for **off-heap memory**: Metaspace, thread stacks (`~1 MB` per platform thread), Netty/HTTP direct buffers, compressed class space, and GC overhead.
- Example: `limits.memory: 1024Mi` → `MaxHeap ≈ 768 MB`, leaving `256 MB` for off-heap. For a high-concurrency Tomcat app (`200` threads × `1 MB` = `200 MB` stacks), **`75%` can still be tight at `512Mi`**! Either cap `MaxRAMPercentage=65.0` or give `1024Mi–1536Mi`.

### 1.3 Sizing Table: `4B` vs `8B` vs `14B` (`Q4_K_M`, CPU vs GPU)

**KV Cache Formula (exact engineering check, FP16 KV cache default):**

$$\text{KV bytes} = 2 \times n_{\text{layers}} \times n_{\text{kv\_heads}} \times d_{\text{head}} \times \text{num\_ctx} \times 2\text{ bytes} \times N_{\text{parallel}}$$

Using representative GQA (Grouped-Query Attention) model shapes at `num_ctx = 4096`:

| Model Tier (Example) | Disk Weights (`Q4_K_M`) | Approx KV Cache / Slot (`4096` ctx) | Total RAM/VRAM (`OLLAMA_NUM_PARALLEL=1`) | Total (`PARALLEL=4`, `4096` ctx) | Typical CPU Speed (8 vCPU AVX2) | Typical GPU Speed (L4 24 GB) | Recommended Target |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
| **4B** (`qwen3:4b`) | ~2.5 GB | ~0.55 GB | ~3.5–4.0 GB | ~5.5–6.2 GB | 6–14 tok/s | 65–110 tok/s | 16 GB laptop dev, low-QPS internal tools |
| **8B** (`qwen3:8b` / `llama3.1:8b`) | ~4.9 GB | ~0.50–0.65 GB | ~6.0–6.5 GB | ~7.8–8.8 GB | 3–7 tok/s | 45–80 tok/s | Production baseline on 1× L4 (24 GB) |
| **14B** (`qwen3:14b`) | ~9.0 GB | ~0.80–1.00 GB | ~10.8–12.0 GB | ~13.5–15.0 GB | 1.5–3 tok/s | 25–45 tok/s | High-reasoning tasks on 1× L4 / A10G (24 GB) |

> **Important Concurrency Reality:** On a CPU-only node, setting `OLLAMA_NUM_PARALLEL=4` does **NOT** give 4× throughput — all 4 slots fight for the same memory bandwidth, roughly quadrupling per-user latency while consuming 4× KV cache! On CPU nodes keep `OLLAMA_NUM_PARALLEL=1` or `2` with a bounded queue and strict timeout. On an NVIDIA L4 GPU (`24 GB VRAM`), `PARALLEL=2–4` overlaps token generation effectively because the GPU has far higher VRAM bandwidth (`~300 GB/s` vs `~40–60 GB/s` DDR4/DDR5).

### 1.4 Cost Comparison: Self-Hosted Ollama vs Cloud API

> **Note:** Cloud prices and VM rates shift constantly. Treat the numbers below as **illustrative planning assumptions** — plug your negotiated vendor rates into `CapacityPlanningService` (Section 5) before signing a budget!

Assume an average enterprise agent request performs **2 tool-calling round-trips**: `1,800` input tokens + `350` output tokens (`2,150` total tokens/request).

| Hosting Option | Illustrative Fixed Cost / Mo | Illustrative Variable Cost / 1k Req | Cost at 10k req/mo | Cost at 100k req/mo | Cost at 1M req/mo |
| :--- | ---: | ---: | ---: | ---: | ---: |
| **Small Cloud API** (e.g., `$0.15/1M in`, `$0.60/1M out`) | `$0.00` | `$0.48` | **`$4.80`** | **`$48.00`** | `$480.00` |
| **Mid Cloud API** (e.g., `$1.00/1M in`, `$4.00/1M out`) | `$0.00` | `$3.20` | **`$32.00`** | `$320.00` | `$3,200.00` |
| **Self-Hosted 1× L4 GPU VM** (always-on, single AZ) | `$550.00` | `$0.00` | `$550.00` | `$550.00` | **`$550.00`** |
| **Self-Hosted 2× L4 GPU HA** (2 AZs + load balancer) | `$1,200.00` | `$0.00` | `$1,200.00` | `$1,200.00` | **`$1,200.00`** |

**Break-Even Insight (Principal Architect Takeaway):**
- At **low volume (< 100k req/mo)**, a small cloud API beats an always-on GPU VM by **10×** — *unless* **data residency, air-gapped compliance, or PII sovereignty** mandates local inference!
- Don't forget **hidden self-hosting costs**: ops engineering time, GPU driver upgrades, CUDA/image CVEs, idle nights/weekends, HA redundancy (`2×` cost minimum), and evaluation overhead when weaker 4B/8B models need extra retries.

### 1.5 The #1 Kubernetes AI Outage: Probing Ollama Inside `livenessProbe`

What happens if you put Ollama connectivity inside Spring Boot's default `/actuator/health` and wire that URL to Kubernetes `livenessProbe`?

1. Ollama gets busy for 15 seconds on a long prompt or restarts to update weights.
2. Spring Boot's health check calls Ollama → **times out** → returns `503 DOWN`.
3. Kubernetes assumes **every Spring Boot pod is dead** and sends `SIGTERM` to all 6 pods simultaneously!
4. Your healthy API pods enter **`CrashLoopBackOff`** — even non-AI endpoints (`/orders`, `/approvals`, `/metrics`) go 100% down.

**Correct Probe Split:**
- `startupProbe`: `/actuator/health/liveness` (`failureThreshold: 30`, `periodSeconds: 5`) — absorbs slow Spring Boot startup.
- `livenessProbe`: `/actuator/health/liveness` (`livenessState` ONLY — pure JVM responsiveness, zero external dependencies!).
- `readinessProbe`: `/actuator/health/readiness` (`readinessState` + PostgreSQL `db` ONLY — if DB is unreachable, stop routing traffic, don't kill the pod).
- **Separate group** `/actuator/health/llm`: custom `OllamaLlmHealthIndicator` for **Prometheus alerts & ops dashboards** — NOT wired to Kubernetes liveness or readiness! On LLM outage, Resilience4j (Day 19) returns degraded/deterministic fallback responses while the rest of the service stays 100% green.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 How Linux cgroups v2 Interact with JVM 17 & `llama.cpp`

1. **JVM 17 (`UseContainerSupport`):** On startup, HotSpot reads `/sys/fs/cgroup/memory.max` (cgroups v2) and `/sys/fs/cgroup/cpu.max`. With `-XX:MaxRAMPercentage=75.0`, it calculates `MaxHeapSize = 0.75 * cgroup_memory_limit` and sets GC worker threads based on container CPU quota — **not** the 64-core host node!
2. **`exec java` PID 1 Signal Forwarding:** If your Dockerfile writes `ENTRYPOINT sh -c "java ..."`, the shell swallows `SIGTERM` from Kubernetes, stalling shutdown until `terminationGracePeriodSeconds` expires and triggering a violent `SIGKILL`. Using JSON exec form `ENTRYPOINT ["java", ...]` makes Java **PID 1** so Spring Boot's graceful shutdown drains active HTTP requests cleanly.
3. **Ollama Memory Mapping (`mmap`):** `llama.cpp` mmaps GGUF weights from disk into OS page cache. Inside Kubernetes, **container `limits.memory` counts active page cache**, so an unexpectedly low limit causes silent kernel OOM kills mid-generation even before VRAM is full. Always set `requests.memory == limits.memory` (Guaranteed QoS class) for GPU Ollama pods!

### 2.2 Why Standard CPU-Based HPA Breaks Inference Queues

Suppose Ollama handles `1` request every `3 s` on CPU, and traffic jumps to `10 req/s`:
- Spring Boot pod CPU rises slightly because of JSON serialization/retries → HPA scales Spring Boot from `2` pods to `12` pods.
- Now `12` pods all hammer **the same single Ollama node** with 6× more connections and retry storms!
- Latency explodes from `3 s → 45 s`, clients time out, Spring retries re-enqueue work (metastable failure).

**Proper Scaling Architecture:**
- Place a **Semaphore / Bulkhead** (`Resilience4j`, Day 19) inside each Spring Boot pod capping total in-flight calls to Ollama.
- Scale **Ollama replicas** using **custom metrics** (e.g., **queue depth**, **active KV slots**, or NVIDIA **DCGM GPU utilization** via Prometheus Adapter / KEDA) — **not** Spring Boot CPU% alone!

---

## 3. Real-World Enterprise Examples

### Example 1: On-Premise Bank Document Triage (Air-Gapped Compliance)
- **Topology:** 4× Spring Boot agent pods (CPU node pool, `1 Gi` RAM each) calling 2× dedicated L4 GPU Ollama pods (`nodeSelector: accelerator=nvidia-l4`, `OLLAMA_NUM_PARALLEL=2`, `qwen3:8b`) over internal cluster DNS.
- **Safety Gate:** NetworkPolicy blocks Ollama from accessing the internet (`egress: deny-all` after pre-seeding weights into an internal harbor/PVC). Liveness probes only check `livenessState`.

### Example 2: Hybrid SaaS Copilot (Local Embeddings + Cloud Fallback)
- **Topology:** Embeddings (`nomic-embed-text`) run cheaply on local CPU containers (`~275 MB` weights, fast CPU throughput), keeping bulk RAG indexing `$0` variable cost. Heavy reasoning routes to a cloud API during peak traffic spikes when self-hosted GPU queue depth exceeds `8`.
- **Break-Even Trigger:** `CapacityPlanningService` alerts FinOps when sustained monthly volume crosses the GPU break-even curve.

### Example 3: Laptop Developer Inner Loop (`docker-compose`)
- **Topology:** Every engineer clones the repo and runs `docker compose up -d`. PostgreSQL initializes `pgvector`, `ollama-init` pulls `qwen3:4b` once into the named Docker volume, and `agent-app` starts only after both services report `healthy`. Zero "works on my machine" drift.

---

## 4. Architecture

### 4.1 Production Kubernetes Topology

```mermaid
flowchart TB
    CLIENT["Client / API Gateway"] --> SVC_APP["Service: agent-api (ClusterIP :8080)"]
    SVC_APP --> APP1["Pod: agent-api-1 (1Gi RAM, 75% Heap, Non-Root)"]
    SVC_APP --> APP2["Pod: agent-api-2 (1Gi RAM, 75% Heap, Non-Root)"]

    APP1 -->|"JDBC + HikariCP"| PG["PostgreSQL + pgvector:pg16 (Readiness Checked)"]
    APP2 -->|"JDBC + HikariCP"| PG

    APP1 -->|"Bulkhead + Timeout + CB"| SVC_LLM["Service: ollama-svc (:11434)"]
    APP2 -->|"Bulkhead + Timeout + CB"| SVC_LLM

    SVC_LLM --> GPU1["GPU Node: ollama-0 (NVIDIA L4 24GB, Guaranteed QoS, PVC)"]
    SVC_LLM --> GPU2["GPU Node: ollama-1 (NVIDIA L4 24GB, Guaranteed QoS, PVC)"]

    K8S["kubelet Probes"] -.->|"livenessState ONLY"| APP1
    K8S -.->|"readinessState + DB"| APP1
    PROM["Prometheus Scraper"] -.->|"/actuator/health/llm (Alerts Only)"| APP1
```

### 4.2 Container Build & Local Compose Dependency Order

```mermaid
flowchart LR
    PG["postgres (pgvector:pg16)"] -->|"service_healthy (pg_isready)"| APP["agent-app (Spring Boot 3.5.16)"]
    OL["ollama (persistent volume)"] -->|"service_healthy (/api/tags)"| INIT["ollama-init (pull qwen3:4b + nomic-embed-text)"]
    INIT -->|"service_completed_successfully"| APP
```

---

## 5. Complete Runnable Code & Deployment Manifests

### 5.1 Hardened Multi-Stage `Dockerfile`

```dockerfile
# syntax=docker/dockerfile:1.7
# Stage 1: Build with Maven + JDK 17 (cached dependency layer)
FROM maven:3.9.9-eclipse-temurin-17-alpine AS builder
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests clean package

# Stage 2: Extract Spring Boot layers for fast image pulls & small diffs
RUN java -Djarmode=tools -jar target/*.jar extract --layers --destination /workspace/extracted

# Stage 3: Minimal non-root JRE 17 runtime
FROM eclipse-temurin:17-jre-alpine AS runtime
RUN addgroup -S appgroup && adduser -S appuser -G appgroup

WORKDIR /app
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/dependencies/ ./
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/spring-boot-loader/ ./
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/snapshot-dependencies/ ./
COPY --from=builder --chown=appuser:appgroup /workspace/extracted/application/ ./

USER appuser:appgroup
EXPOSE 8080

ENV JAVA_TOOL_OPTIONS="-XX:+UseContainerSupport -XX:InitialRAMPercentage=50.0 -XX:MaxRAMPercentage=75.0 -XX:MaxMetaspaceSize=256m -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

HEALTHCHECK --interval=30s --timeout=3s --start-period=25s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health/liveness | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
```

#### `.dockerignore`

```text
target/
.git/
.idea/
*.iml
*.md
.env
docker-compose*.yml
k8s/
```

### 5.2 Complete `docker-compose.yml`

```yaml
services:
  postgres:
    image: pgvector/pgvector:pg16
    container_name: agent-postgres
    environment:
      POSTGRES_DB: agentdb
      POSTGRES_USER: agent
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:-localdev_change_me}
    ports:
      - "5432:5432"
    volumes:
      - pg_data:/var/lib/postgresql/data
      - ./docker/init-pgvector.sql:/docker-entrypoint-initdb.d/01-init.sql:ro
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U agent -d agentdb"]
      interval: 10s
      timeout: 5s
      retries: 5
    restart: unless-stopped

  ollama:
    image: ollama/ollama:0.6.8
    container_name: agent-ollama
    environment:
      OLLAMA_HOST: "0.0.0.0:11434"
      OLLAMA_NUM_PARALLEL: "1"
      OLLAMA_MAX_LOADED_MODELS: "2"
      OLLAMA_KEEP_ALIVE: "10m"
    ports:
      - "11434:11434"
    volumes:
      - ollama_models:/root/.ollama
    healthcheck:
      test: ["CMD-SHELL", "ollama list >/dev/null 2>&1"]
      interval: 15s
      timeout: 10s
      retries: 10
      start_period: 20s
    # Uncomment for NVIDIA Container Toolkit GPU hosts:
    # deploy:
    #   resources:
    #     reservations:
    #       devices:
    #         - driver: nvidia
    #           count: 1
    #           capabilities: [gpu]
    restart: unless-stopped

  ollama-init:
    image: ollama/ollama:0.6.8
    container_name: agent-ollama-init
    depends_on:
      ollama:
        condition: service_healthy
    environment:
      OLLAMA_HOST: "http://ollama:11434"
    entrypoint: ["/bin/sh", "-c"]
    command:
      - |
        set -e
        ollama pull qwen3:4b
        ollama pull nomic-embed-text
    restart: "no"

  agent-app:
    build:
      context: .
      dockerfile: Dockerfile
    container_name: agent-api
    depends_on:
      postgres:
        condition: service_healthy
      ollama-init:
        condition: service_completed_successfully
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/agentdb
      SPRING_DATASOURCE_USERNAME: agent
      SPRING_DATASOURCE_PASSWORD: ${POSTGRES_PASSWORD:-localdev_change_me}
      OLLAMA_BASE_URL: http://ollama:11434
      OLLAMA_CHAT_MODEL: qwen3:4b
      AGENT_MAX_ROUND_TRIPS: "4"
      AGENT_LLM_TIMEOUT_SECONDS: "30"
    ports:
      - "8080:8080"
    read_only: true
    tmpfs:
      - /tmp
    mem_limit: 1024m
    cpus: 1.5
    restart: unless-stopped

volumes:
  pg_data:
  ollama_models:
```

#### `./docker/init-pgvector.sql`

```sql
CREATE EXTENSION IF NOT EXISTS vector;
```

### 5.3 Production Kubernetes Manifests (`k8s/`)

#### `k8s/configmap-and-secret.yaml`

```yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: agent-api-config
  namespace: agentic-prod
data:
  OLLAMA_BASE_URL: "http://ollama-svc.agentic-prod.svc.cluster.local:11434"
  OLLAMA_CHAT_MODEL: "qwen3:8b"
  AGENT_MAX_ROUND_TRIPS: "4"
  AGENT_LLM_TIMEOUT_SECONDS: "25"
  SPRING_DATASOURCE_URL: "jdbc:postgresql://postgres-rw.agentic-prod.svc.cluster.local:5432/agentdb"
---
apiVersion: v1
kind: Secret
metadata:
  name: agent-api-secret
  namespace: agentic-prod
type: Opaque
stringData:
  # Replace via ExternalSecrets / Vault / SealedSecrets in real clusters.
  SPRING_DATASOURCE_USERNAME: "agent_app"
  SPRING_DATASOURCE_PASSWORD: "REPLACE_VIA_SECRET_MANAGER"
```

#### `k8s/agent-api-deployment.yaml`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: agent-api
  namespace: agentic-prod
  labels:
    app: agent-api
spec:
  replicas: 2
  revisionHistoryLimit: 5
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxUnavailable: 0
      maxSurge: 1
  selector:
    matchLabels:
      app: agent-api
  template:
    metadata:
      labels:
        app: agent-api
    spec:
      terminationGracePeriodSeconds: 35
      securityContext:
        runAsNonRoot: true
        runAsUser: 1000
        runAsGroup: 1000
        fsGroup: 1000
      containers:
        - name: agent-api
          image: ghcr.io/your-org/agent-api:1.0.0
          imagePullPolicy: IfNotPresent
          ports:
            - name: http
              containerPort: 8080
          envFrom:
            - configMapRef:
                name: agent-api-config
            - secretRef:
                name: agent-api-secret
          resources:
            requests:
              cpu: "500m"
              memory: "1024Mi"
            limits:
              cpu: "2000m"
              memory: "1024Mi"
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities:
              drop: ["ALL"]
          volumeMounts:
            - name: tmp
              mountPath: /tmp
          # Safe probe split: NEVER probe Ollama inside liveness or readiness!
          startupProbe:
            httpGet:
              path: /actuator/health/liveness
              port: http
            periodSeconds: 5
            failureThreshold: 30
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: http
            periodSeconds: 15
            timeoutSeconds: 3
            failureThreshold: 3
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: http
            periodSeconds: 10
            timeoutSeconds: 3
            failureThreshold: 3
          lifecycle:
            preStop:
              exec:
                command: ["sh", "-c", "sleep 5"]
      volumes:
        - name: tmp
          emptyDir: {}
---
apiVersion: v1
kind: Service
metadata:
  name: agent-api
  namespace: agentic-prod
spec:
  selector:
    app: agent-api
  ports:
    - name: http
      port: 80
      targetPort: http
---
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata:
  name: agent-api-pdb
  namespace: agentic-prod
spec:
  minAvailable: 1
  selector:
    matchLabels:
      app: agent-api
```

#### `k8s/ollama-gpu-deployment.yaml`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ollama-gpu
  namespace: agentic-prod
  labels:
    app: ollama-gpu
spec:
  replicas: 2
  selector:
    matchLabels:
      app: ollama-gpu
  template:
    metadata:
      labels:
        app: ollama-gpu
    spec:
      nodeSelector:
        accelerator: nvidia-l4
      tolerations:
        - key: "nvidia.com/gpu"
          operator: "Exists"
          effect: "NoSchedule"
      containers:
        - name: ollama
          image: ollama/ollama:0.6.8
          ports:
            - name: http
              containerPort: 11434
          env:
            - name: OLLAMA_NUM_PARALLEL
              value: "2"
            - name: OLLAMA_MAX_LOADED_MODELS
              value: "1"
            - name: OLLAMA_KEEP_ALIVE
              value: "-1"
          resources:
            # Guaranteed QoS for predictable mmap + page-cache budgeting
            requests:
              cpu: "4000m"
              memory: "16Gi"
              nvidia.com/gpu: "1"
            limits:
              cpu: "4000m"
              memory: "16Gi"
              nvidia.com/gpu: "1"
          volumeMounts:
            - name: models
              mountPath: /root/.ollama
          startupProbe:
            httpGet:
              path: /api/tags
              port: http
            periodSeconds: 5
            failureThreshold: 30
          readinessProbe:
            httpGet:
              path: /api/tags
              port: http
            periodSeconds: 15
            timeoutSeconds: 5
          livenessProbe:
            httpGet:
              path: /api/tags
              port: http
            periodSeconds: 30
            timeoutSeconds: 5
            failureThreshold: 4
      volumes:
        - name: models
          persistentVolumeClaim:
            claimName: ollama-models-pvc
---
apiVersion: v1
kind: Service
metadata:
  name: ollama-svc
  namespace: agentic-prod
spec:
  selector:
    app: ollama-gpu
  ports:
    - name: http
      port: 11434
      targetPort: http
```

> **HPA Warning (Read Twice!):** Do **NOT** attach a CPU-target `HorizontalPodAutoscaler` to `agent-api` assuming it scales inference speed. Only autoscale `agent-api` when HTTP parsing/serialization saturates, and scale **Ollama GPU replicas** using queue-depth or NVIDIA DCGM GPU utilization metrics (via KEDA / Prometheus Adapter) — never CPU%!

### 5.4 Spring Boot Health Group Isolation (`application.yml`)

```yaml
server:
  shutdown: graceful

spring:
  lifecycle:
    timeout-per-shutdown-phase: 25s
  # --- Spring AI 1.1.8 module ONLY (do not mix with LangChain4j starters) ---
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_CHAT_MODEL:qwen3:4b}
          num-ctx: 4096
          temperature: 0.0

# --- LangChain4j 1.25.0-beta35 module alternative ---
# langchain4j:
#   ollama:
#     chat-model:
#       base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
#       model-name: ${OLLAMA_CHAT_MODEL:qwen3:4b}
#       temperature: 0.0
#       timeout: PT25S

management:
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
  endpoint:
    health:
      probes:
        enabled: true
      group:
        liveness:
          include: livenessState
        readiness:
          include: readinessState,db
        llm:
          include: ollamaLlm
          show-details: always
```

### 5.5 Java 17 Code: `CapacityPlanningService`, `OllamaLlmHealthIndicator` & Validator

#### `ModelSpec.java`

```java
package com.course.day28.infra;

import java.math.BigDecimal;

public record ModelSpec(
        String modelName,
        BigDecimal weightsGbQ4,
        int layers,
        int kvHeads,
        int headDim,
        int numCtx,
        int parallelSlots,
        BigDecimal runtimeOverheadGb
) {
    public static ModelSpec qwen3_4b(int numCtx, int parallelSlots) {
        return new ModelSpec("qwen3:4b", new BigDecimal("2.50"), 36, 8, 128, numCtx, parallelSlots, new BigDecimal("0.60"));
    }

    public static ModelSpec qwen3_8b(int numCtx, int parallelSlots) {
        return new ModelSpec("qwen3:8b", new BigDecimal("4.90"), 36, 8, 128, numCtx, parallelSlots, new BigDecimal("0.80"));
    }

    public static ModelSpec qwen3_14b(int numCtx, int parallelSlots) {
        return new ModelSpec("qwen3:14b", new BigDecimal("9.00"), 40, 8, 128, numCtx, parallelSlots, new BigDecimal("1.00"));
    }
}
```

#### `CostAssumptions.java`

```java
package com.course.day28.infra;

import java.math.BigDecimal;

public record CostAssumptions(
        BigDecimal cloudInputPricePerMillionTokens,
        BigDecimal cloudOutputPricePerMillionTokens,
        int avgInputTokensPerRequest,
        int avgOutputTokensPerRequest,
        BigDecimal monthlySelfHostedInfraCost
) {
}
```

#### `CapacityPlanningService.java`

```java
package com.course.day28.infra;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class CapacityPlanningService {

    private static final BigDecimal BYTES_PER_GIB = new BigDecimal("1073741824");
    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");

    private CapacityPlanningService() {
    }

    /**
     * Exact KV cache formula (FP16 KV cache):
     * 2 (K and V) * layers * kvHeads * headDim * numCtx * 2 bytes * parallelSlots
     */
    public static BigDecimal estimateKvCacheGb(ModelSpec spec) {
        BigDecimal bytes = BigDecimal.valueOf(2L)
                .multiply(BigDecimal.valueOf(spec.layers()))
                .multiply(BigDecimal.valueOf(spec.kvHeads()))
                .multiply(BigDecimal.valueOf(spec.headDim()))
                .multiply(BigDecimal.valueOf(spec.numCtx()))
                .multiply(BigDecimal.valueOf(2L))
                .multiply(BigDecimal.valueOf(spec.parallelSlots()));
        return bytes.divide(BYTES_PER_GIB, 2, RoundingMode.HALF_UP);
    }

    public static BigDecimal estimateTotalModelMemoryGb(ModelSpec spec) {
        return spec.weightsGbQ4()
                .add(estimateKvCacheGb(spec))
                .add(spec.runtimeOverheadGb())
                .setScale(2, RoundingMode.HALF_UP);
    }

    public static long recommendJvmMaxHeapMb(int containerMemoryLimitMb, int maxRamPercentage) {
        if (containerMemoryLimitMb <= 256 || maxRamPercentage <= 10 || maxRamPercentage > 80) {
            throw new IllegalArgumentException("Invalid container memory settings");
        }
        return BigDecimal.valueOf(containerMemoryLimitMb)
                .multiply(BigDecimal.valueOf(maxRamPercentage))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    public static BigDecimal estimateCloudCostPerRequest(CostAssumptions assumptions) {
        BigDecimal inCost = assumptions.cloudInputPricePerMillionTokens()
                .multiply(BigDecimal.valueOf(assumptions.avgInputTokensPerRequest()))
                .divide(ONE_MILLION, 8, RoundingMode.HALF_UP);
        BigDecimal outCost = assumptions.cloudOutputPricePerMillionTokens()
                .multiply(BigDecimal.valueOf(assumptions.avgOutputTokensPerRequest()))
                .divide(ONE_MILLION, 8, RoundingMode.HALF_UP);
        return inCost.add(outCost).setScale(6, RoundingMode.HALF_UP);
    }

    public static long breakEvenRequestsPerMonth(CostAssumptions assumptions) {
        BigDecimal costPerRequest = estimateCloudCostPerRequest(assumptions);
        if (costPerRequest.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Cloud cost per request must be positive");
        }
        return assumptions.monthlySelfHostedInfraCost()
                .divide(costPerRequest, 0, RoundingMode.CEILING)
                .longValueExact();
    }
}
```

#### `OllamaLlmHealthIndicator.java`

```java
package com.course.day28.infra;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;

/**
 * Exposed ONLY under /actuator/health/llm for Prometheus alerts & dashboards.
 * Never include this indicator in Kubernetes liveness or readiness groups.
 */
@Component("ollamaLlm")
public class OllamaLlmHealthIndicator implements HealthIndicator {

    private final BooleanSupplier ollamaReachableCheck;
    private final String configuredModel;

    public OllamaLlmHealthIndicator(BooleanSupplier ollamaReachableCheck, String configuredModel) {
        this.ollamaReachableCheck = ollamaReachableCheck;
        this.configuredModel = configuredModel;
    }

    @Override
    public Health health() {
        try {
            if (ollamaReachableCheck.getAsBoolean()) {
                return Health.up()
                        .withDetail("model", configuredModel)
                        .withDetail("probeScope", "observability-only-not-liveness")
                        .build();
            }
            return Health.down()
                    .withDetail("model", configuredModel)
                    .withDetail("impact", "AI endpoints degraded; core API remains UP")
                    .build();
        } catch (RuntimeException ex) {
            return Health.down(ex)
                    .withDetail("model", configuredModel)
                    .build();
        }
    }
}
```

#### `ContainerConfigValidator.java`

```java
package com.course.day28.infra;

public final class ContainerConfigValidator {

    private ContainerConfigValidator() {
    }

    public static void validate(int maxRoundTrips, int llmTimeoutSeconds, int parallelSlots, boolean gpuNode) {
        if (maxRoundTrips < 1 || maxRoundTrips > 10) {
            throw new IllegalStateException("AGENT_MAX_ROUND_TRIPS must be in [1, 10], got " + maxRoundTrips);
        }
        if (llmTimeoutSeconds < 5 || llmTimeoutSeconds > 120) {
            throw new IllegalStateException("AGENT_LLM_TIMEOUT_SECONDS must be in [5, 120], got " + llmTimeoutSeconds);
        }
        if (!gpuNode && parallelSlots > 2) {
            throw new IllegalStateException(
                    "CPU-only Ollama must keep OLLAMA_NUM_PARALLEL <= 2 to avoid memory-bandwidth thrashing; got "
                            + parallelSlots);
        }
    }
}
```

### 5.6 Offline JUnit 5 Tests (`CapacityPlanningServiceTest.java` & `OllamaLlmHealthIndicatorTest.java`)

```java
package com.course.day28.infra;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CapacityPlanningServiceTest {

    @Test
    void computesKvCacheAndTotalMemoryForQwen4b() {
        ModelSpec spec = ModelSpec.qwen3_4b(4096, 1);
        BigDecimal kvGb = CapacityPlanningService.estimateKvCacheGb(spec);
        BigDecimal totalGb = CapacityPlanningService.estimateTotalModelMemoryGb(spec);

        // 2 * 36 * 8 * 128 * 4096 * 2 bytes / 1024^3 = 0.5625 GiB -> 0.56
        assertThat(kvGb).isEqualByComparingTo("0.56");
        assertThat(totalGb).isEqualByComparingTo("3.66");
    }

    @Test
    void recommendsSafeContainerHeapAt75Percent() {
        assertThat(CapacityPlanningService.recommendJvmMaxHeapMb(1024, 75)).isEqualTo(768L);
    }

    @Test
    void calculatesCloudVsGpuBreakEvenRequests() {
        CostAssumptions midCloudVsL4 = new CostAssumptions(
                new BigDecimal("1.00"),
                new BigDecimal("4.00"),
                1800,
                350,
                new BigDecimal("550.00")
        );
        // (1800/1e6 * 1.00) + (350/1e6 * 4.00) = 0.0018 + 0.0014 = 0.0032
        assertThat(CapacityPlanningService.estimateCloudCostPerRequest(midCloudVsL4))
                .isEqualByComparingTo("0.003200");
        assertThat(CapacityPlanningService.breakEvenRequestsPerMonth(midCloudVsL4))
                .isEqualTo(171_875L);
    }

    @Test
    void rejectsHighParallelismOnCpuOnlyNode() {
        assertThatThrownBy(() -> ContainerConfigValidator.validate(4, 30, 4, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CPU-only Ollama");
    }
}
```

```java
package com.course.day28.infra;

import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import static org.assertj.core.api.Assertions.assertThat;

class OllamaLlmHealthIndicatorTest {

    @Test
    void reportsDownWithDegradedMessageWithoutThrowing() {
        OllamaLlmHealthIndicator indicator = new OllamaLlmHealthIndicator(() -> false, "qwen3:4b");
        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("model", "qwen3:4b");
        assertThat(health.getDetails().get("impact").toString()).contains("core API remains UP");
    }

    @Test
    void reportsUpWhenOllamaResponds() {
        OllamaLlmHealthIndicator indicator = new OllamaLlmHealthIndicator(() -> true, "qwen3:4b");
        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("probeScope", "observability-only-not-liveness");
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
# 1. Run offline unit tests
mvn test

# 2. Bring up PostgreSQL (pgvector) + Ollama + model init + Spring Boot API
docker compose up -d --build
docker compose ps

# 3. Verify separated health groups (PowerShell: always use curl.exe)
curl.exe -s http://localhost:8080/actuator/health/liveness
curl.exe -s http://localhost:8080/actuator/health/readiness
curl.exe -s http://localhost:8080/actuator/health/llm

# 4. Inspect JVM container memory & non-root UID
docker exec agent-api id
docker exec agent-api sh -c "java -XX:+PrintFlagsFinal -version 2>&1 | grep -i MaxHeapSize"

# 5. Validate Kubernetes YAML client-side (if kubectl is installed)
kubectl apply --dry-run=client -f k8s/
```

### Troubleshooting Table

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| Container exits immediately with code `137` | Linux `OOMKilled` — heap + off-heap exceeded cgroup limit, or Ollama mmap exceeded limit | Lower `MaxRAMPercentage` to `65.0`, cap `MaxMetaspaceSize`, or raise container `limits.memory` |
| All Spring Boot pods stuck in `CrashLoopBackOff` during Ollama update | Ollama health indicator leaked into `/actuator/health/liveness` | Restrict `management.endpoint.health.group.liveness.include: livenessState` |
| `ollama-init` restarts or fails to resolve `ollama` | Missing `depends_on: service_healthy` or wrong `OLLAMA_HOST` | Use `http://ollama:11434` inside Compose network and keep `restart: "no"` on init sidecar |
| Severe latency jump after scaling app pods 2 → 10 | CPU-based HPA multiplied concurrent connections against a single CPU Ollama node | Add per-pod bulkhead, keep CPU `OLLAMA_NUM_PARALLEL=1`, scale Ollama via queue depth / GPU metrics |
| Model re-downloads every container restart | Missing persistent volume mount on `/root/.ollama` | Mount named volume `ollama_models:/root/.ollama` (Docker) or PVC (Kubernetes) |

---

## 7. Interview Questions & Model Answers

1. **Why should Ollama model weights never be baked into your Spring Boot Docker image? (Junior)**
   Code changes daily (`~45 MB` layer); weights (`2.5–9 GB`) change rarely. Separating them keeps CI/CD builds fast, reduces registry storage, and lets app pods scale independently of GPU nodes.
2. **Why prefer `-XX:MaxRAMPercentage=75.0` over `-Xmx768m` in Kubernetes? (Junior)**
   It automatically adapts when operators change `limits.memory` in Helm/Kustomize, preventing accidental OOM kills when limits drop or wasted RAM when limits grow.
3. **What lives in the remaining 25% of container RAM outside the JVM heap? (Mid)**
   Metaspace, compressed class space, thread stacks (`~1 MB` per platform thread), direct ByteBuffers (Netty/HTTP clients), GC structures, and native libraries.
4. **Why is putting Ollama inside `livenessProbe` a critical outage pattern? (Mid)**
   A transient Ollama timeout or rollout would cause kubelet to kill and restart *healthy* Spring Boot pods across the entire fleet, turning a partial AI degradation into a total API outage.
5. **What is the difference between `startupProbe`, `livenessProbe`, and `readinessProbe` in this stack? (Mid)**
   `startupProbe` buys time for Spring Boot cold start; `livenessProbe` checks only `livenessState` (restart deadlocks); `readinessProbe` checks `readinessState,db` (pull pod from Service if Postgres fails). LLM health stays in `/actuator/health/llm` for alerting only.
6. **How do you calculate KV cache memory before provisioning a GPU node? (Senior)**
   Multiply `2 (K+V) * layers * kvHeads * headDim * numCtx * 2 bytes * parallelSlots` and divide by `1024^3`, then add `Q4_K_M` weights and runtime overhead (`0.6–1.0 GB`).
7. **Why does raising `OLLAMA_NUM_PARALLEL` hurt latency on CPU-only servers? (Senior)**
   CPU token decoding is memory-bandwidth bound. Four parallel slots compete for the same DDR bandwidth, slowing every request while quadrupling KV cache RAM. Keep `PARALLEL=1` or `2` on CPU.
8. **Why does standard CPU-percentage HPA backfire with self-hosted LLMs? (Senior)**
   Scaling Spring Boot pods adds more concurrent HTTP requests queued in front of the same saturated Ollama pod, amplifying latency, retries, and timeouts (metastable collapse).
9. **How should GPU nodes be isolated in Kubernetes? (Senior)**
   Label GPU nodes (`accelerator=nvidia-l4`), taint them (`nvidia.com/gpu:NoSchedule`), place matching `nodeSelector` + `tolerations` on Ollama pods, set Guaranteed QoS (`requests == limits`), and mount persistent storage for model weights.
10. **When does self-hosted Ollama beat a cloud LLM API financially? (Senior/Architect)**
    Only once monthly volume crosses `fixedGpuHaCost / cloudCostPerRequest` — including hidden ops, redundancy (2× AZs), and idle capacity. Below break-even, cloud APIs are cheaper unless regulatory compliance or air-gapping mandates self-hosting.
11. **Why is `ENTRYPOINT ["java", ...]` mandatory over shell form in Kubernetes? (Mid)**
    Shell wrappers swallow `SIGTERM`, blocking Spring Boot's graceful shutdown until `SIGKILL` kills active requests mid-flight.
12. **What happens if you mount a shared `ReadWriteOnce` PVC across 2 GPU replicas? (Architect)**
    The second pod fails scheduling with `Multi-Attach error` on a different node. Use one PVC per StatefulSet pod (`volumeClaimTemplates`), a `ReadWriteMany` volume (NFS/EFS), or an init-container pulling from an internal artifact cache onto local NVMe.

---

## 8. Hands-On Assignments

### Tier 1 — Foundation
Extend `CapacityPlanningService` with a `ModelSpec.qwen3_8b` + `ModelSpec.qwen3_14b` comparison `main()` report printing weights, KV cache at `num_ctx=4096` and `8192`, and total VRAM for `PARALLEL=1, 2, 4`. Confirm `14B` at `8192` × `4` fits (or exceeds) a `24 GB` L4 GPU.

### Tier 2 — Core
Create a `k8s/kustomization.yaml` overlay splitting `dev` (`1` replica, `qwen3:4b`, `512Mi` limit, `MaxRAMPercentage=65.0`) and `prod` (`2` replicas, `qwen3:8b`, `1024Mi` limit). Add a `NetworkPolicy` permitting `agent-api` to reach only `postgres:5432` and `ollama-svc:11434`.

### Tier 3 — Architect Stretch
Add a bounded **KEDA `ScaledObject` draft YAML** scaling `ollama-gpu` from `2` to `6` replicas based on a Prometheus queue-depth metric (`agent_ollama_inflight_requests / 2`), and write a short 1-page capacity memo comparing hybrid routing (local `nomic-embed-text` + cloud fallback) vs 2× L4 GPUs for `50k`, `250k`, and `2M` requests/month.

### Self-Check Checklist
- [ ] Non-root user, read-only rootfs, layered JAR, and exec-form `ENTRYPOINT` in `Dockerfile`
- [ ] Zero Ollama dependency inside `livenessProbe` or `readinessProbe`
- [ ] `OLLAMA_NUM_PARALLEL` validated against CPU vs GPU hardware
- [ ] `BigDecimal` used for all KV-cache and cost break-even math
- [ ] Persistent volume + `service_healthy` ordering in `docker-compose.yml`

---

## 9. Day 28 Cheat Sheet & What's Next

```text
JVM Container   -> eclipse-temurin:17-jre-alpine | non-root | MaxRAMPercentage=75.0 | exec PID 1
Weights         -> NEVER bake into app JAR image; mount PVC / Docker volume
Probe Split     -> liveness=livenessState | readiness=readinessState,db | llm=/actuator/health/llm
KV Cache (FP16) -> 2 * layers * kvHeads * headDim * numCtx * 2 bytes * parallelSlots / 1024^3
HPA Trap        -> Never scale app CPU% to fix saturated CPU Ollama queues; scale GPU on queue depth
Break-Even      -> monthlyGpuHaCost / (inCost + outCost per request) [+ compliance value]
```

**Next Up — [Day 29 — Choosing Between Spring AI, LangChain4j & Custom Java Orchestrators](./day-29-spring-ai-vs-langchain4j-vs-custom-orchestrators.md):** Now that you can build, evaluate, and deploy agents reliably, step into the Principal Architect seat: compare Spring AI 1.1.8, LangChain4j 1.25.0-beta35, and a minimal custom `RestClient` orchestrator, wrap all three behind one Hexagonal `AgentGatewayPort`, write a real ADR, and plan zero-downtime migrations.
