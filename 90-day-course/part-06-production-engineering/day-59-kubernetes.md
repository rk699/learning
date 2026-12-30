# Day 59 — Kubernetes

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 59 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Complete K8s YAML manifests (Namespace, ConfigMap, Secret template, API & Worker Deployments, Service, HPA, PDB, Kustomization), `ReadinessDependencyHealthIndicator`, `ShutdownAwareTaskCoordinator`, and probe behavior tests |
| **Navigation** | [← Day 58 — Docker](./day-58-docker.md) · [Index](../README.md) · [Day 60 — CI/CD →](./day-60-ci-cd.md) |

---

## 1. Concept

### Simple English
Docker Compose is great on one machine, but production needs automatic restarts across servers, zero-downtime rolling updates, autoscaling, and traffic routing. **Kubernetes (K8s)** orchestrates your Spring Boot containers declaratively using YAML objects:
- **Pod:** Smallest deployable unit (runs one container image plus shared network/storage).
- **Deployment:** Keeps `N` identical Pods running and rolls out new image tags gradually.
- **Service:** Gives ephemeral Pods a stable DNS name (`agentic-api-svc`) and load balances traffic.
- **ConfigMap & Secret:** Externalizes non-sensitive config (`OLLAMA_BASE_URL`) and sensitive keys (`DB_PASSWORD`, base64-encoded — **never commit real secrets!**).
- **Startup, Liveness & Readiness Probes:**
  - `startupProbe`: Gives Spring Boot time to boot without getting killed early.
  - `livenessProbe` (`/actuator/health/liveness`): Answers *"Is the JVM deadlocked?"* Failure **restarts** the Pod.
  - `readinessProbe` (`/actuator/health/readiness`): Answers *"Can this Pod serve traffic right now?"* Failure **removes** it from the Service without restarting.
- **Requests & Limits:** `requests` guarantees scheduler capacity; `limits` caps runaway usage.
- **HPA (`HorizontalPodAutoscaler`):** Scales API replicas up/down based on CPU/memory (or custom queue metrics).
- **PDB (`PodDisruptionBudget`):** Ensures voluntary node drains keep at least `minAvailable` Pods alive.

### Natural Hinglish
Ek classic Kubernetes disaster jo har team ek baar karti hai: **Liveness probe mein Ollama ya PostgreSQL check daal dena!** Socho Ollama 30 second ke liye slow hua — K8s samjhega *"Arre API Pod mar gaya!"*, aur saare healthy API Pods ko restart loop (`CrashLoopBackOff`) mein daal dega! **Isse chhoti problem poora production outage ban jaati hai.**

Rule simple rakho:
- **Liveness** sirf `livenessState` dekhe (JVM zinda hai ya nahi).
- **Readiness** dekhe `readinessState` + critical DB/local drain state (traffic bhejna safe hai ya nahi).
- Aur rolling deploy mein **`preStop: sleep 5`** lagana mat bhoolna — kube-proxy ko Pod endpoints se hatane mein 1–2 second lagte hain; agar Spring Boot turant `SIGTERM` handle karke port band kar dega toh kuch live users ko `502 Bad Gateway` milega!

### Why & When to Use It (and When NOT to)
- **Use Kubernetes when:**
  - Running multi-replica production services requiring rolling deploys, self-healing, autoscaling, and network isolation.
- **When NOT to jump straight to Kubernetes:**
  - Single-developer side projects or low-traffic internal tools run cheaper and simpler on a managed PaaS or single hardened Docker host until traffic/team size justifies K8s ops overhead.

---

## 2. Internals (Under the Hood)

1. **Spring Boot `3.5.16` Probe State Groups:**
   - Setting `management.endpoint.health.probes.enabled: true` activates `LivenessStateHealthIndicator` (`livenessState`) and `ReadinessStateHealthIndicator` (`readinessState`).
   - Kubernetes probes `/actuator/health/liveness` and `/actuator/health/readiness` independently.
2. **Safe Shutdown Timeline (`preStop` + `terminationGracePeriodSeconds`):**
   - `t=0s`: K8s removes Pod from Endpoints AND runs `preStop` (`sleep 5`) in parallel.
   - `t=5s`: K8s sends `SIGTERM` to Java PID 1; Spring flips `ReadinessState` to `REFUSING_TRAFFIC` and begins graceful Tomcat + `SmartLifecycle` drain (max `25s`).
   - `t=30s`: App exits cleanly with code `0`, well inside `terminationGracePeriodSeconds: 45` (15s safety buffer!).
3. **Never Commit Real Secrets:**
   - Base64 is **encoding, not encryption**. Always commit a `secret.template.yaml` containing placeholder keys; in real clusters inject values via External Secrets Operator, HashiCorp Vault, Sealed Secrets, or CI/CD runtime injection.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Ing["Ingress / Load Balancer"] --> Svc["Service: agentic-api-svc (:80 -> :8080)"]
    Svc --> P1["API Pod 1 (liveness, readiness, startup)"]
    Svc --> P2["API Pod 2 (liveness, readiness, startup)"]
    CM["ConfigMap: agentic-config"] --> P1
    CM --> P2
    SEC["Secret: agentic-secrets (externalized)"] --> P1
    SEC --> P2
    HPA["HPA (2 to 8 replicas @ 65% CPU)"] --> DEP["Deployment: agentic-api"]
    PDB["PDB (minAvailable: 1)"] --> DEP
    DEP --> P1
    DEP --> P2
    WDEP["Deployment: agentic-worker"] --> WP1["Worker Pod 1 (no public Service)"]
```

### Project File Tree Diff

```text
k8s/                                                    [NEW - Day 59]
├── namespace.yaml
├── configmap.yaml
├── secret.template.yaml
├── deployment-api.yaml
├── service-api.yaml
├── deployment-worker.yaml
├── hpa-api.yaml
├── pdb-api.yaml
└── kustomization.yaml
src/main/java/com/example/agentic/k8s/                  [NEW - Day 59]
├── ReadinessDependencyHealthIndicator.java
└── ShutdownAwareTaskCoordinator.java
src/test/java/com/example/agentic/k8s/                  [NEW - Day 59]
└── KubernetesProbeHealthTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses `spring-boot-starter-actuator` and `spring-boot-starter-web` managed by Spring Boot `3.5.16`. No extra Kubernetes SDK JAR is required for native probes.

### `src/main/resources/application-prod.yml` (Probe Groups Snippet)

```yaml
management:
  endpoint:
    health:
      probes:
        enabled: true
      group:
        liveness:
          include: livenessState
        readiness:
          include: readinessState,readinessDependency
      show-details: never
  health:
    livenessstate:
      enabled: true
    readinessstate:
      enabled: true
```

---

## 5. Complete Kubernetes Manifests (`k8s/`) & Java 17 Code

### `k8s/namespace.yaml`

```yaml
apiVersion: v1
kind: Namespace
metadata:
  name: agentic-prod
  labels:
    app.kubernetes.io/part-of: agentic-ai-platform
    pod-security.kubernetes.io/enforce: restricted
```

### `k8s/configmap.yaml`

```yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: agentic-config
  namespace: agentic-prod
data:
  SPRING_DATASOURCE_URL: "jdbc:postgresql://postgres-rw.agentic-data.svc.cluster.local:5432/agentic"
  SPRING_DATA_REDIS_HOST: "redis-master.agentic-data.svc.cluster.local"
  SPRING_DATA_REDIS_PORT: "6379"
  OLLAMA_BASE_URL: "http://llm-gateway.agentic-llm.svc.cluster.local:11434"
  OLLAMA_MODEL: "qwen3:4b"
  LLM_TIMEOUT_MS: "15000"
  AGENTIC_WORKER_MAX_CONCURRENCY: "4"
  AGENTIC_WORKER_BATCH_SIZE: "10"
```

### `k8s/secret.template.yaml` (Template Only — Inject Real Values via Vault/ESO)

```yaml
apiVersion: v1
kind: Secret
metadata:
  name: agentic-secrets
  namespace: agentic-prod
type: Opaque
stringData:
  # DO NOT COMMIT REAL CREDENTIALS. Replace at deploy time via External Secrets Operator or CI secret store.
  SPRING_DATASOURCE_USERNAME: "REPLACE_ME_DB_USER"
  SPRING_DATASOURCE_PASSWORD: "REPLACE_ME_DB_PASSWORD"
  SPRING_DATA_REDIS_PASSWORD: "REPLACE_ME_REDIS_PASSWORD"
```

### `k8s/deployment-api.yaml`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: agentic-api
  namespace: agentic-prod
  labels:
    app: agentic-api
    role: api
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
      app: agentic-api
  template:
    metadata:
      labels:
        app: agentic-api
        role: api
    spec:
      automountServiceAccountToken: false
      terminationGracePeriodSeconds: 45
      securityContext:
        runAsNonRoot: true
        runAsUser: 10001
        runAsGroup: 10001
        fsGroup: 10001
        seccompProfile:
          type: RuntimeDefault
      containers:
        - name: agentic-api
          # Replace TAG with immutable Git SHA tag from Day 60 CI/CD (never :latest)
          image: ghcr.io/example-org/agentic-ai-service:sha-0000000
          imagePullPolicy: IfNotPresent
          ports:
            - name: http
              containerPort: 8080
              protocol: TCP
          env:
            - name: SPRING_PROFILES_ACTIVE
              value: "api,prod"
            - name: SERVER_PORT
              value: "8080"
            - name: POD_NAME
              valueFrom:
                fieldRef:
                  fieldPath: metadata.name
          envFrom:
            - configMapRef:
                name: agentic-config
            - secretRef:
                name: agentic-secrets
          resources:
            requests:
              cpu: "250m"
              memory: "512Mi"
            limits:
              cpu: "1000m"
              memory: "1024Mi"
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities:
              drop: ["ALL"]
          startupProbe:
            httpGet:
              path: /actuator/health/liveness
              port: http
            periodSeconds: 5
            failureThreshold: 24
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: http
            periodSeconds: 10
            timeoutSeconds: 3
            failureThreshold: 3
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: http
            periodSeconds: 5
            timeoutSeconds: 3
            failureThreshold: 2
          lifecycle:
            preStop:
              exec:
                command: ["sh", "-c", "sleep 5"]
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 128Mi
```

### `k8s/service-api.yaml`

```yaml
apiVersion: v1
kind: Service
metadata:
  name: agentic-api-svc
  namespace: agentic-prod
  labels:
    app: agentic-api
spec:
  type: ClusterIP
  selector:
    app: agentic-api
  ports:
    - name: http
      port: 80
      targetPort: http
      protocol: TCP
```

### `k8s/deployment-worker.yaml`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: agentic-worker
  namespace: agentic-prod
  labels:
    app: agentic-worker
    role: worker
spec:
  replicas: 2
  revisionHistoryLimit: 5
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxUnavailable: 1
      maxSurge: 1
  selector:
    matchLabels:
      app: agentic-worker
  template:
    metadata:
      labels:
        app: agentic-worker
        role: worker
    spec:
      automountServiceAccountToken: false
      terminationGracePeriodSeconds: 45
      securityContext:
        runAsNonRoot: true
        runAsUser: 10001
        runAsGroup: 10001
        fsGroup: 10001
        seccompProfile:
          type: RuntimeDefault
      containers:
        - name: agentic-worker
          image: ghcr.io/example-org/agentic-ai-service:sha-0000000
          imagePullPolicy: IfNotPresent
          ports:
            - name: actuator
              containerPort: 8081
              protocol: TCP
          env:
            - name: SPRING_PROFILES_ACTIVE
              value: "worker,prod"
            - name: SERVER_PORT
              value: "8081"
            - name: POD_NAME
              valueFrom:
                fieldRef:
                  fieldPath: metadata.name
          envFrom:
            - configMapRef:
                name: agentic-config
            - secretRef:
                name: agentic-secrets
          resources:
            requests:
              cpu: "500m"
              memory: "512Mi"
            limits:
              cpu: "1000m"
              memory: "1024Mi"
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities:
              drop: ["ALL"]
          startupProbe:
            httpGet:
              path: /actuator/health/liveness
              port: actuator
            periodSeconds: 5
            failureThreshold: 24
          livenessProbe:
            httpGet:
              path: /actuator/health/liveness
              port: actuator
            periodSeconds: 15
            timeoutSeconds: 3
            failureThreshold: 3
          readinessProbe:
            httpGet:
              path: /actuator/health/readiness
              port: actuator
            periodSeconds: 10
            timeoutSeconds: 3
            failureThreshold: 2
          lifecycle:
            preStop:
              exec:
                command: ["sh", "-c", "sleep 5"]
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 256Mi
```

### `k8s/hpa-api.yaml`

```yaml
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata:
  name: agentic-api-hpa
  namespace: agentic-prod
spec:
  scaleTargetRef:
    apiVersion: apps/v1
    kind: Deployment
    name: agentic-api
  minReplicas: 2
  maxReplicas: 8
  metrics:
    - type: Resource
      resource:
        name: cpu
        target:
          type: Utilization
          averageUtilization: 65
    - type: Resource
      resource:
        name: memory
        target:
          type: Utilization
          averageUtilization: 75
  behavior:
    scaleDown:
      stabilizationWindowSeconds: 300
      policies:
        - type: Percent
          value: 25
          periodSeconds: 60
```

### `k8s/pdb-api.yaml`

```yaml
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata:
  name: agentic-api-pdb
  namespace: agentic-prod
spec:
  minAvailable: 1
  selector:
    matchLabels:
      app: agentic-api
```

### `k8s/kustomization.yaml`

```yaml
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
namespace: agentic-prod
resources:
  - namespace.yaml
  - configmap.yaml
  - deployment-api.yaml
  - service-api.yaml
  - deployment-worker.yaml
  - hpa-api.yaml
  - pdb-api.yaml
```

> Notice `secret.template.yaml` is intentionally excluded from `kustomization.yaml` so nobody accidentally overwrites real cluster secrets with placeholder strings!

### `src/main/java/com/example/agentic/k8s/ShutdownAwareTaskCoordinator.java`

```java
package com.example.agentic.k8s;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class ShutdownAwareTaskCoordinator implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ShutdownAwareTaskCoordinator.class);

    private final ApplicationEventPublisher eventPublisher;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger inFlightTasks = new AtomicInteger(0);

    public ShutdownAwareTaskCoordinator(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public boolean tryAcquireSlot() {
        if (!running.get()) {
            return false;
        }
        inFlightTasks.incrementAndGet();
        if (!running.get()) {
            inFlightTasks.decrementAndGet();
            return false;
        }
        return true;
    }

    public void releaseSlot() {
        inFlightTasks.decrementAndGet();
    }

    public int getInFlightCount() {
        return inFlightTasks.get();
    }

    @Override
    public void start() {
        running.set(true);
        AvailabilityChangeEvent.publish(eventPublisher, this, ReadinessState.ACCEPTING_TRAFFIC);
        log.info("ShutdownAwareTaskCoordinator started: ACCEPTING_TRAFFIC");
    }

    @Override
    public void stop() {
        running.set(false);
        AvailabilityChangeEvent.publish(eventPublisher, this, ReadinessState.REFUSING_TRAFFIC);
        long deadline = System.currentTimeMillis() + 20_000L;
        while (inFlightTasks.get() > 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(100L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        log.info("ShutdownAwareTaskCoordinator stopped with remaining inFlightTasks={}", inFlightTasks.get());
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // Stop earlier than low-level web/DB infrastructure so tasks drain safely
        return Integer.MAX_VALUE - 100;
    }
}
```

### `src/main/java/com/example/agentic/k8s/ReadinessDependencyHealthIndicator.java`

```java
package com.example.agentic.k8s;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

@Component("readinessDependency")
public class ReadinessDependencyHealthIndicator implements HealthIndicator {

    private final AtomicBoolean primaryDatabaseReady = new AtomicBoolean(true);
    private final ShutdownAwareTaskCoordinator coordinator;

    public ReadinessDependencyHealthIndicator(ShutdownAwareTaskCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    public void setPrimaryDatabaseReady(boolean ready) {
        this.primaryDatabaseReady.set(ready);
    }

    @Override
    public Health health() {
        if (!primaryDatabaseReady.get()) {
            return Health.down().withDetail("dependency", "primary-database-unavailable").build();
        }
        if (!coordinator.isRunning()) {
            return Health.outOfService().withDetail("reason", "draining").build();
        }
        return Health.up().withDetail("inFlightTasks", coordinator.getInFlightCount()).build();
    }
}
```

> **Note:** In production, `primaryDatabaseReady` is backed by Spring's real `DataSourceHealthIndicator` (`db` group member). **Do NOT put Ollama/external LLM checks into `liveness` or hard `readiness`**, because Day 65 teaches serving deterministic degraded-mode responses instead of dropping all traffic!

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Validate manifests client-side (works with kubectl + Docker Desktop K8s or kind)
kubectl kustomize k8s
kubectl apply --dry-run=client -k k8s

rem Create namespace and secret out-of-band (replace placeholders in your local vault/env first)
kubectl apply -f k8s\namespace.yaml
kubectl -n agentic-prod create secret generic agentic-secrets ^
  --from-literal=SPRING_DATASOURCE_USERNAME=agentic_app ^
  --from-literal=SPRING_DATASOURCE_PASSWORD=CHANGE_ME_STRONG ^
  --from-literal=SPRING_DATA_REDIS_PASSWORD=CHANGE_ME_REDIS

rem Apply all manifests
kubectl apply -k k8s

rem Watch rollout, pods, HPA, and PDB
kubectl -n agentic-prod rollout status deployment/agentic-api --timeout=120s
kubectl -n agentic-prod get pods,svc,hpa,pdb
```

### PowerShell

```powershell
# Port-forward API Service locally to probe Actuator endpoints
kubectl -n agentic-prod port-forward svc/agentic-api-svc 8080:80
# In a second PowerShell window:
curl.exe -s http://localhost:8080/actuator/health/liveness
curl.exe -s http://localhost:8080/actuator/health/readiness
```

---

## 7. Expected Output

### `kubectl -n agentic-prod get pods,svc,hpa,pdb`

```text
NAME                                  READY   STATUS    RESTARTS   AGE
pod/agentic-api-6f9d8c7b9f-4kx9m      1/1     Running   0          45s
pod/agentic-api-6f9d8c7b9f-r2p8v      1/1     Running   0          45s
pod/agentic-worker-7c4b5d69df-m8t2q   1/1     Running   0          45s
pod/agentic-worker-7c4b5d69df-w9n4j   1/1     Running   0          45s

NAME                      TYPE        CLUSTER-IP      EXTERNAL-IP   PORT(S)   AGE
service/agentic-api-svc   ClusterIP   10.96.114.22    <none>        80/TCP    45s

NAME                                                  REFERENCE                TARGETS              MINPODS   MAXPODS   REPLICAS
horizontalpodautoscaler.autoscaling/agentic-api-hpa   Deployment/agentic-api   cpu: 18%/65%, mem... 2         8         2

NAME                                          MIN AVAILABLE   MAX UNAVAILABLE   ALLOWED DISRUPTIONS   AGE
poddisruptionbudget.policy/agentic-api-pdb    1               N/A               1                     45s
```

### Probe JSON Responses

```json
{"status":"UP"}
```

When `readinessDependency` reports `DOWN` (`HTTP 503`):

```json
{"status":"DOWN"}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/k8s/KubernetesProbeHealthTest.java`

```java
package com.example.agentic.k8s;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "management.endpoint.health.probes.enabled=true",
        "management.endpoint.health.group.liveness.include=livenessState",
        "management.endpoint.health.group.readiness.include=readinessState,readinessDependency",
        "management.health.livenessstate.enabled=true",
        "management.health.readinessstate.enabled=true"
})
@AutoConfigureMockMvc
class KubernetesProbeHealthTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ReadinessDependencyHealthIndicator readinessIndicator;

    @Autowired
    private ShutdownAwareTaskCoordinator coordinator;

    @Test
    void livenessRemainsUpWhenReadinessDependencyDrops() throws Exception {
        try {
            readinessIndicator.setPrimaryDatabaseReady(false);

            mockMvc.perform(get("/actuator/health/liveness"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"));

            mockMvc.perform(get("/actuator/health/readiness"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.status").value("DOWN"));
        } finally {
            readinessIndicator.setPrimaryDatabaseReady(true);
        }

        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void coordinatorRefusesNewTasksAfterStop() {
        assertTrue(coordinator.tryAcquireSlot());
        assertEquals(1, coordinator.getInFlightCount());
        coordinator.releaseSlot();
        coordinator.stop();
        try {
            assertFalse(coordinator.tryAcquireSlot());
        } finally {
            coordinator.start();
        }
    }
}
```

---

## 9. Common Errors & Debugging

1. **`CrashLoopBackOff` right after deploy on slow CPU nodes.**
   - **Cause:** No `startupProbe`, so `livenessProbe` killed Spring Boot after 30s while it was still starting.
   - **Fix:** Add `startupProbe` with `periodSeconds: 5` and `failureThreshold: 24` (up to 120s boot budget).
2. **`502 Bad Gateway` during rolling updates.**
   - **Cause:** No `preStop` sleep or `maxUnavailable > 0`.
   - **Fix:** Set `maxUnavailable: 0`, `preStop: sleep 5`, `server.shutdown: graceful`, and `terminationGracePeriodSeconds: 45`.
3. **HPA displays `<unknown>/65%`.**
   - **Cause:** Missing `resources.requests.cpu` on the container or `metrics-server` not installed in the cluster.
   - **Fix:** Always define `requests` (`cpu` and `memory`) and verify `kubectl top pods` works.
4. **Pod rejected with `violates PodSecurity "restricted:latest"`.**
   - **Cause:** Missing `runAsNonRoot: true`, `allowPrivilegeEscalation: false`, `capabilities.drop: ["ALL"]`, or `seccompProfile`.
   - **Fix:** Match the hardened `securityContext` blocks in `deployment-api.yaml` and `deployment-worker.yaml`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Local Dev / Minikube | Production Cluster |
| :--- | :--- | :--- |
| **Secrets** | Manual `kubectl create secret` | External Secrets Operator / Vault + KMS encryption at rest |
| **Autoscaling** | CPU/Memory HPA on `api` | CPU HPA on `api`; KEDA queue-depth scaling on `worker` |
| **Networking** | Open within namespace | Strict `NetworkPolicy` (only Ingress → `api`, `api`/`worker` → DB/Redis) |
| **Availability** | 1 replica | `replicas >= 2`, `PDB`, topology spread across availability zones |

**Tied to the 12 Engineering Rules:**
- **Rule 8 (No secrets in repo):** Only `secret.template.yaml` with placeholders is committed; excluded from `kustomization.yaml`.
- **Rule 6 (Bounded resources):** CPU/memory requests & limits + HPA `maxReplicas: 8` cap cloud spend.
- **Rule 9 (Graceful degradation):** Liveness never depends on external LLM availability.

---

## 11. Real-World Example

During a multi-AZ node upgrade in production, Kubernetes cordoned Zone A. Because `agentic-api-pdb` enforced `minAvailable: 1` and `deployment-api.yaml` combined `maxUnavailable: 0` with `preStop: sleep 5`, Zone B pods stayed healthy and absorbed traffic with zero dropped billing requests. Later, when the external LLM gateway timed out for 90 seconds, `livenessProbe` stayed `UP`, preventing a destructive `CrashLoopBackOff` cascade across all 4 pods.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Compare startup, liveness, and readiness probes.
2. **10 min — Architecture:** Trace the 45-second `SIGTERM` shutdown sequence.
3. **40 min — Coding:** Create `k8s/` manifests + `ShutdownAwareTaskCoordinator` + `ReadinessDependencyHealthIndicator`.
4. **15 min — Testing:** Run `kubectl kustomize k8s`, `kubectl apply --dry-run=client -k k8s`, and `KubernetesProbeHealthTest`.
5. **10 min — Notes:** Write down the exact difference between CPU `requests` vs `limits` and JVM GC impact.

### Assignment
- Add a `k8s/networkpolicy.yaml` allowing `agentic-api` ingress only from namespace `ingress-nginx` and egress only to Postgres (`5432`), Redis (`6379`), DNS (`53`), and LLM gateway (`11434`).
- Add a K8s `CronJob` manifest sketch for Day 64's nightly retention job.

### Definition of Done
- [ ] All 9 manifests under `k8s/` validate cleanly with `kubectl kustomize k8s`.
- [ ] Zero real secrets committed (`secret.template.yaml` only).
- [ ] Liveness stays `UP` when readiness dependency is `DOWN`.
- [ ] `preStop`, `terminationGracePeriodSeconds: 45`, HPA, PDB, and restricted `securityContext` are present.
- [ ] `KubernetesProbeHealthTest` passes.

---

## 13. Interview Questions

1. **What goes wrong if you point both `livenessProbe` and `readinessProbe` at `/actuator/health`?**
   *An external outage (DB blip or LLM slowdown) turns `/actuator/health` `DOWN`, causing Kubernetes to restart healthy JVMs repeatedly (`CrashLoopBackOff`) instead of simply pausing traffic routing.*
2. **Why add `preStop: sleep 5` when Spring Boot already enables graceful shutdown?**
   *Kubernetes updates Service Endpoints and sends `SIGTERM` asynchronously. Sleeping 5 seconds lets kube-proxy finish removing the Pod IP before Tomcat stops accepting connections, preventing 502s.*
3. **Why should `requests.memory` often equal `limits.memory` for latency-sensitive Java Pods?**
   *Matching memory request and limit yields Guaranteed memory QoS so Kubernetes is far less likely to evict the JVM Pod under node memory pressure.*
4. **Does a Kubernetes `Secret` encrypt your passwords automatically?**
   *No — by default `Secret` data is only Base64-encoded inside etcd unless encryption-at-rest and RBAC policies (or external secret managers like Vault) are enabled.*
5. **How does a `PodDisruptionBudget` protect availability?**
   *It blocks voluntary disruptions (node drains, cluster upgrades) that would drop healthy matching Pods below `minAvailable`, keeping service online while nodes rotate.*
