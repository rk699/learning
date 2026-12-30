# Day 60 — CI/CD

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 60 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Complete `.github/workflows/ci-cd.yml` (verify, OWASP scan, Docker build, Trivy scan, eval gate, SHA-pinned push, staging/prod promotion), `.github/workflows/rollback.yml`, `BuildMetadataController`, and tests |
| **Navigation** | [← Day 59 — Kubernetes](./day-59-kubernetes.md) · [Index](../README.md) · [Day 61 — Monitoring →](./day-61-monitoring.md) |

---

## 1. Concept

### Simple English
Deploying by manually running `mvn package` and `docker push` from a developer laptop breaks auditability, skips tests under pressure, and lets vulnerable libraries sneak into production. **CI/CD (Continuous Integration / Continuous Delivery)** automates every gate from `git push` to production:

1. **Build & Test (`mvn -B verify`):** Compiles Java 17 and runs unit/integration tests on a clean runner.
2. **Dependency Scan (OWASP Dependency-Check):** Fails if Maven dependencies carry unpatched critical CVEs.
3. **Evaluation Gate (`mvn -B test -Peval`):** Placeholder-wired today and implemented in full on Day 62 — blocks prompt/RAG regressions before deploying!
4. **Package & Container Scan (Docker + Trivy):** Builds the image tagged with the **immutable Git SHA (`sha-<short-sha>`)** — **never `:latest`** — and fails on `HIGH`/`CRITICAL` OS or JAR vulnerabilities.
5. **Promotion (`dev` → `staging` → `prod`):** Deploys the **exact same immutable image digest** to staging first, runs smoke tests, then promotes to prod behind a GitHub Environment manual approval gate.
6. **Rollback:** If error rates spike after deploy, revert `kubectl rollout undo` (or redeploy the previous known-good `sha-...` tag) in under 60 seconds without rebuilding code!

### Natural Hinglish
**`:latest` tag production mein ek silent time bomb hai.** Kal koi Pod restart hua toh bina tumhare deploy kiye doosra image pull kar sakta hai — aur rollback karna impossible ho jaata hai kyunki purana `:latest` overwrite ho chuka hai!

CI/CD ka golden rule: **Build once, scan once, tag with Git SHA + digest (`sha-abc1234`), and promote the exact same image** from staging to production. Agar prod mein bug dikhe, naya build mat banao — bas `rollback.yml` run karo aur 30 second mein pichhle SHA par waapas aa jao.

### Why & When to Use It (and When NOT to)
- **Use automated CI/CD gates when:**
  - Any code, prompt template, or dependency change goes to shared staging or production.
- **Do NOT:**
  - Rebuild a separate JAR/image for `prod` than the one tested in `staging` — you lose test parity.
  - Embed cloud keys or registry tokens in YAML; use GitHub Actions **OIDC** or repository/environment secrets with least-privilege `permissions`.

---

## 2. Internals (Under the Hood)

1. **Least-Privilege `permissions` Block:** Setting `permissions: contents: read` at workflow level ensures compromised build steps cannot push commits or read secrets they don't need. Only the push job elevates `packages: write`.
2. **Immutable Tag Pinning + Digest:**
   - Every image receives `ghcr.io/<owner>/agentic-ai-service:sha-<12-char-sha>`.
   - GitHub Actions exports `digest` (`sha256:...`), which guarantees byte-for-byte immutability even if someone overwrites a mutable tag.
3. **Supply-Chain Hardening on Third-Party Actions:**
   - Pin official actions to verified version tags (and in regulated prod, full 40-char commit SHAs!). Note: `aquasecurity/trivy-action` moved verified releases to the **`v`** prefix (`v0.36.0`) after a tag-tampering incident — a real example of why verifying action refs matters!
4. **Build Metadata Traceability (`spring-boot-maven-plugin` `build-info`):**
   - Exposes `artifact`, `version`, `time`, and custom `gitSha` / `imageTag` via `BuildProperties` so on-call engineers immediately verify *which exact commit* is running inside every Pod.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    PR["git push / PR"] --> T["Job 1: mvn verify + OWASP scan"]
    T --> EV["Job 2: Eval Gate (-Peval, Day 62)"]
    EV --> IMG["Job 3: Docker Build + Trivy Scan"]
    IMG -->|"main branch only"| PUSH["Push Immutable sha-TAG to GHCR"]
    PUSH --> STG["Job 4: Deploy Staging + Smoke Test"]
    STG -->|"Manual Approval"| PRD["Job 5: Promote Exact Digest to Prod"]
    PRD -.->|"On Incident"| RB["Workflow: Rollback to Previous SHA"]
```

### Project File Tree Diff

```text
.github/workflows/                                      [NEW - Day 60]
├── ci-cd.yml
└── rollback.yml
pom.xml                                                 [UPDATED - Day 60]
src/main/java/com/example/agentic/ci/                   [NEW - Day 60]
└── BuildMetadataController.java
src/test/java/com/example/agentic/ci/                   [NEW - Day 60]
└── BuildMetadataControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Build Info + OWASP Dependency-Check)

```xml
<build>
    <plugins>
        <plugin>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-maven-plugin</artifactId>
            <executions>
                <execution>
                    <goals>
                        <goal>build-info</goal>
                    </goals>
                    <configuration>
                        <additionalProperties>
                            <git.sha>${env.GITHUB_SHA}</git.sha>
                            <image.tag>${env.IMAGE_TAG}</image.tag>
                        </additionalProperties>
                    </configuration>
                </execution>
            </executions>
        </plugin>

        <plugin>
            <groupId>org.owasp</groupId>
            <artifactId>dependency-check-maven</artifactId>
            <version>13.1.0</version>
            <configuration>
                <failBuildOnCVSS>7</failBuildOnCVSS>
                <formats>
                    <format>HTML</format>
                    <format>JSON</format>
                </formats>
                <nvdApiKeyEnvironmentVariable>NVD_API_KEY</nvdApiKeyEnvironmentVariable>
                <suppressionFiles>
                    <suppressionFile>owasp-suppressions.xml</suppressionFile>
                </suppressionFiles>
            </configuration>
        </plugin>
    </plugins>
</build>
```

---

## 5. Complete Pipelines (`.github/workflows/`) & Java 17 Code

### `.github/workflows/ci-cd.yml`

```yaml
name: Agentic AI CI/CD Pipeline

on:
  pull_request:
    branches: ["main"]
  push:
    branches: ["main"]

permissions:
  contents: read

concurrency:
  group: ci-cd-${{ github.ref }}
  cancel-in-progress: true

env:
  REGISTRY: ghcr.io
  IMAGE_NAME: ${{ github.repository }}/agentic-ai-service
  JAVA_VERSION: "17"

jobs:
  build-test-and-sca:
    name: Build, Test & OWASP Dependency Check
    runs-on: ubuntu-latest
    steps:
      - name: Checkout source
        uses: actions/checkout@v4

      - name: Set up JDK 17 (Temurin)
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: ${{ env.JAVA_VERSION }}
          cache: maven

      - name: Verify build and unit tests
        env:
          IMAGE_TAG: sha-${{ github.sha }}
        run: mvn -B verify

      - name: Run OWASP dependency-check (fail on CVSS >= 7)
        env:
          NVD_API_KEY: ${{ secrets.NVD_API_KEY }}
        run: mvn -B org.owasp:dependency-check-maven:13.1.0:check

      - name: Upload OWASP report artifact
        if: always()
        uses: actions/upload-artifact@v4
        with:
          name: owasp-dependency-report
          path: target/dependency-check-report.*
          retention-days: 14

  evaluation-gate:
    name: AI Quality Evaluation Gate (Day 62 Hook)
    needs: build-test-and-sca
    runs-on: ubuntu-latest
    steps:
      - name: Checkout source
        uses: actions/checkout@v4

      - name: Set up JDK 17 (Temurin)
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: ${{ env.JAVA_VERSION }}
          cache: maven

      - name: Run eval profile when configured
        run: |
          if grep -q "<id>eval</id>" pom.xml; then
            mvn -B test -Peval
          else
            echo "Eval profile not yet enabled; wire Day 62 QualityGateTest here."
          fi

  docker-build-and-scan:
    name: Docker Build, Trivy Scan & Push Immutable Tag
    needs: [build-test-and-sca, evaluation-gate]
    runs-on: ubuntu-latest
    permissions:
      contents: read
      packages: write
      security-events: write
    outputs:
      image_ref: ${{ steps.tag.outputs.image_ref }}
      image_digest: ${{ steps.build.outputs.digest }}
    steps:
      - name: Checkout source
        uses: actions/checkout@v4

      - name: Compute immutable SHA tag (never :latest)
        id: tag
        run: |
          SHORT_SHA="${GITHUB_SHA::12}"
          TAG="sha-${SHORT_SHA}"
          LOWER_REPO="$(echo "${{ env.IMAGE_NAME }}" | tr '[:upper:]' '[:lower:]')"
          echo "image_tag=${TAG}" >> "$GITHUB_OUTPUT"
          echo "image_repo=${{ env.REGISTRY }}/${LOWER_REPO}" >> "$GITHUB_OUTPUT"
          echo "image_ref=${{ env.REGISTRY }}/${LOWER_REPO}:${TAG}" >> "$GITHUB_OUTPUT"

      - name: Set up Docker Buildx
        uses: docker/setup-buildx-action@v3

      - name: Log in to GHCR (main branch only)
        if: github.event_name == 'push' && github.ref == 'refs/heads/main'
        uses: docker/login-action@v3
        with:
          registry: ${{ env.REGISTRY }}
          username: ${{ github.actor }}
          password: ${{ secrets.GITHUB_TOKEN }}

      - name: Build local image for Trivy scan
        uses: docker/build-push-action@v6
        with:
          context: .
          load: true
          push: false
          tags: ${{ steps.tag.outputs.image_ref }}
          cache-from: type=gha
          cache-to: type=gha,mode=max

      - name: Scan container image with Trivy (fail on HIGH/CRITICAL)
        uses: aquasecurity/trivy-action@v0.36.0
        with:
          image-ref: ${{ steps.tag.outputs.image_ref }}
          format: table
          exit-code: "1"
          ignore-unfixed: true
          vuln-type: os,library
          severity: CRITICAL,HIGH

      - name: Push scanned immutable image (main branch only)
        id: build
        if: github.event_name == 'push' && github.ref == 'refs/heads/main'
        uses: docker/build-push-action@v6
        with:
          context: .
          push: true
          tags: ${{ steps.tag.outputs.image_ref }}
          cache-from: type=gha

  deploy-staging:
    name: Deploy to Staging
    if: github.event_name == 'push' && github.ref == 'refs/heads/main'
    needs: docker-build-and-scan
    runs-on: ubuntu-latest
    environment: staging
    steps:
      - name: Checkout source
        uses: actions/checkout@v4

      - name: Configure kubeconfig from secret
        env:
          KUBECONFIG_B64: ${{ secrets.STAGING_KUBECONFIG_B64 }}
        run: |
          mkdir -p "$HOME/.kube"
          echo "$KUBECONFIG_B64" | base64 -d > "$HOME/.kube/config"
          chmod 600 "$HOME/.kube/config"

      - name: Update staging Deployments to immutable digest
        env:
          IMAGE_WITH_DIGEST: ${{ needs.docker-build-and-scan.outputs.image_ref }}@${{ needs.docker-build-and-scan.outputs.image_digest }}
        run: |
          kubectl -n agentic-staging set image deployment/agentic-api agentic-api="$IMAGE_WITH_DIGEST"
          kubectl -n agentic-staging set image deployment/agentic-worker agentic-worker="$IMAGE_WITH_DIGEST"
          kubectl -n agentic-staging rollout status deployment/agentic-api --timeout=180s
          kubectl -n agentic-staging rollout status deployment/agentic-worker --timeout=180s

      - name: Smoke test staging readiness
        env:
          STAGING_URL: ${{ vars.STAGING_BASE_URL }}
        run: |
          curl -fsS "${STAGING_URL}/actuator/health/readiness"
          curl -fsS "${STAGING_URL}/api/v1/build/metadata"

  deploy-production:
    name: Promote Exact Image to Production
    if: github.event_name == 'push' && github.ref == 'refs/heads/main'
    needs: [docker-build-and-scan, deploy-staging]
    runs-on: ubuntu-latest
    environment: production
    steps:
      - name: Configure kubeconfig from secret
        env:
          KUBECONFIG_B64: ${{ secrets.PROD_KUBECONFIG_B64 }}
        run: |
          mkdir -p "$HOME/.kube"
          echo "$KUBECONFIG_B64" | base64 -d > "$HOME/.kube/config"
          chmod 600 "$HOME/.kube/config"

      - name: Promote immutable digest to production
        env:
          IMAGE_WITH_DIGEST: ${{ needs.docker-build-and-scan.outputs.image_ref }}@${{ needs.docker-build-and-scan.outputs.image_digest }}
        run: |
          kubectl -n agentic-prod set image deployment/agentic-api agentic-api="$IMAGE_WITH_DIGEST"
          kubectl -n agentic-prod set image deployment/agentic-worker agentic-worker="$IMAGE_WITH_DIGEST"
          kubectl -n agentic-prod rollout status deployment/agentic-api --timeout=180s
          kubectl -n agentic-prod rollout status deployment/agentic-worker --timeout=180s
```

### `.github/workflows/rollback.yml`

```yaml
name: Emergency Rollback

on:
  workflow_dispatch:
    inputs:
      namespace:
        description: "Kubernetes namespace"
        required: true
        type: choice
        options:
          - agentic-staging
          - agentic-prod
      target_revision:
        description: "Revision number (0 = immediately previous rollout)"
        required: true
        default: "0"
        type: string

permissions:
  contents: read

jobs:
  rollback:
    name: Roll back API and Worker Deployments
    runs-on: ubuntu-latest
    environment: production
    steps:
      - name: Configure kubeconfig
        env:
          KUBECONFIG_B64: ${{ secrets.PROD_KUBECONFIG_B64 }}
        run: |
          mkdir -p "$HOME/.kube"
          echo "$KUBECONFIG_B64" | base64 -d > "$HOME/.kube/config"
          chmod 600 "$HOME/.kube/config"

      - name: Validate revision input and execute rollout undo
        env:
          TARGET_NS: ${{ inputs.namespace }}
          TARGET_REV: ${{ inputs.target_revision }}
        run: |
          if ! echo "$TARGET_REV" | grep -Eq '^[0-9]+$'; then
            echo "Invalid numeric revision: $TARGET_REV"
            exit 1
          fi
          kubectl -n "$TARGET_NS" rollout undo deployment/agentic-api --to-revision="$TARGET_REV"
          kubectl -n "$TARGET_NS" rollout undo deployment/agentic-worker --to-revision="$TARGET_REV"
          kubectl -n "$TARGET_NS" rollout status deployment/agentic-api --timeout=180s
          kubectl -n "$TARGET_NS" rollout status deployment/agentic-worker --timeout=180s
          kubectl -n "$TARGET_NS" rollout history deployment/agentic-api
```

### `src/main/java/com/example/agentic/ci/BuildMetadataController.java`

```java
package com.example.agentic.ci;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/build")
public class BuildMetadataController {

    private final ObjectProvider<BuildProperties> buildPropertiesProvider;

    public BuildMetadataController(ObjectProvider<BuildProperties> buildPropertiesProvider) {
        this.buildPropertiesProvider = buildPropertiesProvider;
    }

    @GetMapping("/metadata")
    public BuildMetadataResponse metadata() {
        BuildProperties props = buildPropertiesProvider.getIfAvailable();
        if (props == null) {
            return new BuildMetadataResponse("agentic-ai-service", "dev", "local", "local-dev", Instant.EPOCH);
        }
        return new BuildMetadataResponse(
                props.getArtifact(),
                props.getVersion(),
                valueOrDefault(props.get("git.sha"), "unknown"),
                valueOrDefault(props.get("image.tag"), "local"),
                props.getTime() == null ? Instant.EPOCH : props.getTime()
        );
    }

    private String valueOrDefault(String raw, String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw;
    }

    public record BuildMetadataResponse(
            String artifact,
            String version,
            String gitSha,
            String imageTag,
            Instant buildTime
    ) {
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Run exact CI verification locally before pushing
mvn -B verify

rem Run OWASP dependency check (set NVD_API_KEY env var first for fast updates)
set NVD_API_KEY=YOUR_NVD_API_KEY
mvn -B org.owasp:dependency-check-maven:13.1.0:check

rem Run Trivy locally using Docker (no Windows install required)
docker run --rm -v //var/run/docker.sock:/var/run/docker.sock aquasec/trivy:0.59.1 image --severity HIGH,CRITICAL --ignore-unfixed agentic-ai-service:local-dev

rem Probe running build metadata endpoint
curl.exe -s http://localhost:8080/api/v1/build/metadata
```

### PowerShell

```powershell
# Inspect Kubernetes rollout history and perform manual rollback if needed
kubectl -n agentic-prod rollout history deployment/agentic-api
kubectl -n agentic-prod rollout undo deployment/agentic-api
kubectl -n agentic-prod rollout status deployment/agentic-api --timeout=120s
```

---

## 7. Expected Output

### `GET http://localhost:8080/api/v1/build/metadata`

```json
{
  "artifact": "agentic-ai-service",
  "version": "0.0.1-SNAPSHOT",
  "gitSha": "9f2a1d84b3c07e51a2e418c920c5f7b44f82e101",
  "imageTag": "sha-9f2a1d84b3c0",
  "buildTime": "2026-12-26T07:15:22Z"
}
```

### Trivy Container Scan Summary

```text
agentic-ai-service:sha-9f2a1d84b3c0 (ubuntu 22.04)
Total: 0 (HIGH: 0, CRITICAL: 0)
```

---

## 8. Tests

### `src/test/java/com/example/agentic/ci/BuildMetadataControllerTest.java`

```java
package com.example.agentic.ci;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Properties;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = BuildMetadataController.class)
class BuildMetadataControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private BuildProperties buildProperties;

    @Test
    void returnsImmutableGitShaAndImageTag() throws Exception {
        when(buildProperties.getArtifact()).thenReturn("agentic-ai-service");
        when(buildProperties.getVersion()).thenReturn("1.2.0");
        when(buildProperties.get("git.sha")).thenReturn("9f2a1d84b3c0");
        when(buildProperties.get("image.tag")).thenReturn("sha-9f2a1d84b3c0");
        when(buildProperties.getTime()).thenReturn(Instant.parse("2026-12-26T07:15:22Z"));

        mockMvc.perform(get("/api/v1/build/metadata"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.artifact").value("agentic-ai-service"))
                .andExpect(jsonPath("$.version").value("1.2.0"))
                .andExpect(jsonPath("$.gitSha").value("9f2a1d84b3c0"))
                .andExpect(jsonPath("$.imageTag").value("sha-9f2a1d84b3c0"));
    }

    @Test
    void fallsBackGracefullyWhenBuildInfoFileAbsent() throws Exception {
        Properties props = new Properties();
        props.setProperty("artifact", "agentic-ai-service");
        props.setProperty("version", "0.0.1-SNAPSHOT");
        BuildProperties partial = new BuildProperties(props);
        when(buildProperties.getArtifact()).thenReturn(partial.getArtifact());
        when(buildProperties.getVersion()).thenReturn(partial.getVersion());
        when(buildProperties.get("git.sha")).thenReturn(null);
        when(buildProperties.get("image.tag")).thenReturn("");
        when(buildProperties.getTime()).thenReturn(null);

        mockMvc.perform(get("/api/v1/build/metadata"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gitSha").value("unknown"))
                .andExpect(jsonPath("$.imageTag").value("local"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **OWASP Dependency-Check times out downloading NVD feed.**
   - **Cause:** Unauthenticated NVD rate limits without an API key.
   - **Fix:** Store `NVD_API_KEY` in GitHub Secrets and cache `~/.m2/repository/org/owasp/dependency-check-data`.
2. **Trivy fails on old Ubuntu `jammy` base OS libraries.**
   - **Cause:** Stale cached base layer inside Docker Buildx.
   - **Fix:** Rebuild with `--pull` or update base image tag/digest regularly and use `ignore-unfixed: true` only with documented risk acceptance.
3. **GitHub Actions `docker push` fails with `denied: permission_denied`.**
   - **Cause:** Workflow defaults to read-only `GITHUB_TOKEN`.
   - **Fix:** Add `packages: write` specifically on the `docker-build-and-scan` job.
4. **Rollback completes in K8s but database schema breaks older code.**
   - **Cause:** Destructive migration dropped a column required by the previous image revision.
   - **Fix:** Always use **expand-and-contract** Flyway/Liquibase migrations so revision `N` and `N-1` run safely against the same schema!

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype | Production CI/CD |
| :--- | :--- | :--- |
| **Image tags** | `:latest` or `local-dev` | Immutable `sha-<12>` + `@sha256:<digest>` |
| **Security scans** | Manual or skipped | Automated OWASP + Trivy + SBOM + Sigstore Cosign signing |
| **Action pinning** | Floating branch/tag | Verified release tags or full 40-char commit SHAs |
| **Rollback** | Rebuild hotfix locally | One-click `rollback.yml` (`kubectl rollout undo`) |

**Tied to the 12 Engineering Rules:**
- **Rule 8 (No secrets in code/CI logs):** Pipeline secrets live in GitHub Environment Secrets; kubeconfig written with `chmod 600`.
- **Rule 10 (Automated evaluation gate):** `evaluation-gate` job blocks regressions directly in CI (fully wired on Day 62).
- **Rule 12 (Verify exact versions):** OWASP `13.1.0` and `aquasecurity/trivy-action@v0.36.0` verified explicitly.

---

## 11. Real-World Example

A Friday prompt change caused a retail billing assistant to misclassify credit notes. Because every release ran through `ci-cd.yml` with Git SHA tags and `BuildMetadataController`, the on-call engineer saw `sha-9f2a1d84b3c0` in `/api/v1/build/metadata`, triggered `rollback.yml` with `target_revision=0`, and restored the previous healthy revision in 38 seconds across all API and worker Pods while diagnosing the regression offline.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Walk through build → scan → eval → promote → rollback stages.
2. **10 min — Architecture:** Map which secrets belong in `staging` vs `production` GitHub Environments.
3. **40 min — Coding:** Add `.github/workflows/ci-cd.yml`, `rollback.yml`, `pom.xml` plugins, and `BuildMetadataController`.
4. **15 min — Testing:** Run `mvn -B verify` and `BuildMetadataControllerTest`.
5. **10 min — Notes:** Document your expand-and-contract rule for safe DB rollbacks.

### Assignment
- Add a CycloneDX SBOM generation plugin step to `ci-cd.yml` and upload the JSON SBOM as a build artifact.
- Pin `actions/checkout`, `actions/setup-java`, and `aquasecurity/trivy-action` to verified commit SHAs in a hardened branch.

### Definition of Done
- [ ] `ci-cd.yml` runs `mvn -B verify`, OWASP scan, eval gate hook, Docker build, Trivy scan, SHA-pinned push, staging deploy, and gated prod promotion.
- [ ] Zero `:latest` tags anywhere in workflow or K8s manifests.
- [ ] `rollback.yml` validates numeric revision input and rolls back both Deployments.
- [ ] `BuildMetadataControllerTest` passes.

---

## 13. Interview Questions

1. **Why must you never deploy `:latest` tags to Kubernetes production?**
   *`:latest` is mutable — restarts can pull unexpected versions, break reproducibility across replicas, and destroy reliable rollback history. Always pin Git SHA tags and digests.*
2. **How do you guarantee staging and production run the exact same binary?**
   *Build and scan the image once, push its digest, deploy that digest to staging, verify smoke tests, and promote the identical `@sha256:...` digest to production.*
3. **Why pin GitHub Actions to verified tags or full commit SHAs?**
   *Mutable tags can be tampered with in supply-chain attacks (e.g., the Trivy action tag migration to `v`-prefixed releases). Full commit SHAs prevent unexpected code execution in CI.*
4. **When does `kubectl rollout undo` fail as a rollback strategy?**
   *When the failed release ran a destructive schema migration (dropping/renaming columns) or mutated external queue payloads incompatibly.*
5. **Why put `evaluation-gate` in CI/CD before pushing a container image?**
   *In agentic systems, a tiny prompt or chunking tweak can degrade accuracy with 0 Java compiler errors. Running golden-dataset checks prevents bad agent behavior from ever reaching production.*
