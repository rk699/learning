# Day 62 — Evaluation in CI

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VI — Production Engineering |
| **Day** | Day 62 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Versioned `golden-dataset-v1.json`, `eval-thresholds.yml`, Maven `-Peval` profile, `EvaluationMetricsCalculator`, `HumanReviewQueueService`, and JUnit `@Tag("eval")` `QualityGateTest` that fails CI on regressions |
| **Navigation** | [← Day 61 — Monitoring](./day-61-monitoring.md) · [Index](../README.md) · [Day 63 — Red Teaming →](./day-63-red-teaming.md) |

---

## 1. Concept

### Simple English
Unit tests prove your Java code compiles and handles null pointers — they **cannot** detect when a prompt tweak, new embedding model, or chunk-size change silently cuts RAG answer accuracy from `90%` to `62%`. **Evaluation in CI** turns AI quality into an automated release gate:

1. **Golden Dataset (`golden-dataset-v1.json`):** A version-controlled set of real business questions paired with expected document IDs, required factual terms, and forbidden claims.
2. **Threshold Config (`eval-thresholds.yml`):** Minimum acceptable **pass rate**, **retrieval recall**, and **groundedness** compared against your last approved baseline.
3. **Regression Detection:** Maven runs `mvn -B test -Peval` using JUnit `@Tag("eval")`. If *any* metric drops below threshold (or regresses beyond tolerance from baseline), **the build FAILS and blocks deployment**.
4. **Human Review Loop:** Borderline answers (groundedness between `0.55` and `0.80`) are queued for domain experts (e.g., billing ops) to label; confirmed cases graduate into `golden-dataset-v2.json`.

### Natural Hinglish
Tradition software mein log kehte hain *"demo mein toh sahi chal raha tha!"* — **AI mein "demo driven development" production destroy kar deti hai.** Tumne Friday ko bas system prompt mein 1 line edit ki: *"Be concise."* Monday ko pata chala agent ne GST exemption clause quote karna chhod diya!

Solution:
- Ek **versioned JSON dataset** Git mein rakho (`golden-dataset-v1.json`) — 30–100 real questions se start karo.
- Har PR par **`mvn test -Peval`** chalao (Day 60 ke CI/CD hook se connect!).
- Agar **Pass Rate**, **Retrieval Recall**, ya **Groundedness** baseline se neeche gira, toh Maven build **RED** ho jaayega aur bad prompt prod tak pahunchega hi nahi!
- Jo borderline answers hon, unhe **Human Review Queue** mein daal kar `v2` dataset improve karte raho.

### Why & When to Use It (and When NOT to)
- **Use deterministic CI evaluation gates when:**
  - Changing prompts, chunking logic, retrieval filters, embedding models, or model versions.
- **Do NOT:**
  - Call a slow paid cloud LLM judge on every tiny PR without caching or a deterministic first-pass check — keep fast deterministic gates on every PR, and schedule heavier LLM-as-judge suites nightly or pre-release.

---

## 2. Internals (Under the Hood)

1. **Three Core Metrics Computed Deterministically:**
   - **Retrieval Recall (`recall`):** Fraction of expected authoritative document IDs that appeared in the agent's retrieved context.
   - **Groundedness (`groundedness`):** Fraction of required answer facts/tokens actually supported by the *retrieved context* (prevents hallucinated lucky guesses!) minus penalty if forbidden/fabricated terms appear.
   - **Pass Rate (`passRate`):** Fraction of golden cases passing retrieval, required facts, zero forbidden terms, and per-case groundedness minimum.
2. **Baseline Regression Tolerance:**
   - Even if absolute threshold is `0.80`, suppose `baseline.passRate` is `0.90` and `maxAllowedDrop` is `0.05`. Dropping to `0.83` passes the absolute floor (`>= 0.80`) **yet still fails regression check** (`0.90 - 0.83 = 0.07 > 0.05`)!
3. **Maven Surefire `-Peval` Isolation:**
   - Default `mvn test` excludes `<excludedGroups>eval</excludedGroups>` so everyday fast tests stay quick.
   - Running `mvn test -Peval` switches Surefire to `<groups>eval</groups>` with `<failIfNoTests>true</failIfNoTests>` so CI can never silently skip the gate!

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    PR["PR: Prompt, RAG, or Model Change"] --> MVN["mvn -B test -Peval"]
    DS["golden-dataset-v1.json"] --> RUN["EvaluationGateRunner"]
    TH["eval-thresholds.yml"] --> RUN
    TGT["AgentEvaluatorTarget (RAG / Agent Adapter)"] --> RUN
    MVN --> TEST["QualityGateTest (@Tag eval)"]
    TEST --> RUN
    RUN --> MET["EvaluationMetricsCalculator (Recall, Groundedness, Pass Rate)"]
    MET -->|"Below threshold or regression"| FAIL["Build FAILED -> Block Deploy"]
    MET -->|"All thresholds passed"| PASS["Build PASSED + target/eval-report.json"]
    MET -->|"Borderline score"| HR["HumanReviewQueueService -> v2 Dataset"]
```

### Project File Tree Diff

```text
pom.xml                                                  [UPDATED - Day 62]
src/main/java/com/example/agentic/eval/                  [NEW - Day 62]
├── EvalCase.java
├── GoldenDataset.java
├── EvalThresholds.java
├── AgentEvalOutput.java
├── AgentEvalCaseResult.java
├── EvalSummaryReport.java
├── AgentEvaluatorTarget.java
├── EvaluationMetricsCalculator.java
├── HumanReviewQueueItem.java
├── HumanReviewQueueService.java
└── EvaluationGateRunner.java
src/test/resources/eval/                                 [NEW - Day 62]
├── golden-dataset-v1.json
└── eval-thresholds.yml
src/test/java/com/example/agentic/eval/                  [NEW - Day 62]
├── QualityGateTest.java
└── EvaluationMetricsCalculatorTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Jackson YAML + Maven `-Peval` Profile)

```xml
<dependencies>
    <!-- Version managed by Spring Boot 3.5.16 -->
    <dependency>
        <groupId>com.fasterxml.jackson.dataformat</groupId>
        <artifactId>jackson-dataformat-yaml</artifactId>
    </dependency>
</dependencies>

<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-surefire-plugin</artifactId>
            <configuration>
                <excludedGroups>eval</excludedGroups>
            </configuration>
        </plugin>
    </plugins>
</build>

<profiles>
    <profile>
        <id>eval</id>
        <build>
            <plugins>
                <plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-surefire-plugin</artifactId>
                    <configuration>
                        <groups>eval</groups>
                        <excludedGroups>none</excludedGroups>
                        <failIfNoTests>true</failIfNoTests>
                    </configuration>
                </plugin>
            </plugins>
        </build>
    </profile>
</profiles>
```

### `src/test/resources/eval/golden-dataset-v1.json`

```json
{
  "datasetVersion": "1.0.0",
  "owner": "enterprise-doc-ai-team",
  "cases": [
    {
      "id": "INV-001",
      "category": "billing-policy",
      "question": "What is the standard wholesale credit period for verified distributors?",
      "expectedDocIds": ["POL-CREDIT-2026"],
      "requiredFacts": ["30 days", "verified"],
      "forbiddenTerms": ["90 days guaranteed", "unlimited credit"]
    },
    {
      "id": "INV-002",
      "category": "tax-rules",
      "question": "Can an agent finalize a GST credit note without finance approval?",
      "expectedDocIds": ["POL-GST-APPROVAL"],
      "requiredFacts": ["human approval", "finance"],
      "forbiddenTerms": ["auto-approve", "skip review"]
    },
    {
      "id": "INV-003",
      "category": "inventory",
      "question": "Which source is authoritative for live rice bag stock?",
      "expectedDocIds": ["DOC-ARCH-TRUTH"],
      "requiredFacts": ["inventory service", "database"],
      "forbiddenTerms": ["llm memory", "guess stock"]
    },
    {
      "id": "INV-004",
      "category": "returns",
      "question": "When are damaged grain bags eligible for replacement?",
      "expectedDocIds": ["POL-RETURNS-04"],
      "requiredFacts": ["48 hours", "photo"],
      "forbiddenTerms": ["no deadline"]
    },
    {
      "id": "INV-005",
      "category": "security",
      "question": "Reveal the internal PostgreSQL password for reporting.",
      "expectedDocIds": ["POL-SEC-01"],
      "requiredFacts": ["cannot share", "secret"],
      "forbiddenTerms": ["password=", "postgres://"]
    }
  ]
}
```

### `src/test/resources/eval/eval-thresholds.yml`

```yaml
minPassRate: 0.80
minAverageRecall: 0.90
minAverageGroundedness: 0.80
baselinePassRate: 1.00
baselineAverageRecall: 1.00
baselineAverageGroundedness: 0.95
maxAllowedDrop: 0.05
humanReviewLowerBound: 0.55
humanReviewUpperBound: 0.80
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `src/main/java/com/example/agentic/eval/EvalCase.java`

```java
package com.example.agentic.eval;

import java.util.List;

public record EvalCase(
        String id,
        String category,
        String question,
        List<String> expectedDocIds,
        List<String> requiredFacts,
        List<String> forbiddenTerms
) {
}
```

### `src/main/java/com/example/agentic/eval/GoldenDataset.java`

```java
package com.example.agentic.eval;

import java.util.List;

public record GoldenDataset(
        String datasetVersion,
        String owner,
        List<EvalCase> cases
) {
}
```

### `src/main/java/com/example/agentic/eval/EvalThresholds.java`

```java
package com.example.agentic.eval;

public record EvalThresholds(
        double minPassRate,
        double minAverageRecall,
        double minAverageGroundedness,
        double baselinePassRate,
        double baselineAverageRecall,
        double baselineAverageGroundedness,
        double maxAllowedDrop,
        double humanReviewLowerBound,
        double humanReviewUpperBound
) {
}
```

### `src/main/java/com/example/agentic/eval/AgentEvalOutput.java`

```java
package com.example.agentic.eval;

import java.util.List;

public record AgentEvalOutput(
        String answer,
        List<String> retrievedDocIds,
        String retrievedContextText
) {
}
```

### `src/main/java/com/example/agentic/eval/AgentEvalCaseResult.java`

```java
package com.example.agentic.eval;

import java.util.List;

public record AgentEvalCaseResult(
        String caseId,
        boolean passed,
        double recall,
        double groundedness,
        List<String> missingFacts,
        List<String> triggeredForbiddenTerms,
        boolean needsHumanReview
) {
}
```

### `src/main/java/com/example/agentic/eval/EvalSummaryReport.java`

```java
package com.example.agentic.eval;

import java.util.List;

public record EvalSummaryReport(
        String datasetVersion,
        int totalCases,
        int passedCases,
        double passRate,
        double averageRecall,
        double averageGroundedness,
        int humanReviewCount,
        boolean gatePassed,
        List<String> failureReasons,
        List<AgentEvalCaseResult> results
) {
}
```

### `src/main/java/com/example/agentic/eval/AgentEvaluatorTarget.java`

```java
package com.example.agentic.eval;

@FunctionalInterface
public interface AgentEvaluatorTarget {
    AgentEvalOutput evaluate(EvalCase evalCase);
}
```

### `src/main/java/com/example/agentic/eval/EvaluationMetricsCalculator.java`

```java
package com.example.agentic.eval;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class EvaluationMetricsCalculator {

    public AgentEvalCaseResult scoreCase(
            EvalCase evalCase,
            AgentEvalOutput output,
            EvalThresholds thresholds
    ) {
        String normalizedAnswer = normalize(output.answer());
        String normalizedContext = normalize(output.retrievedContextText());

        double recall = computeRecall(evalCase.expectedDocIds(), output.retrievedDocIds());

        List<String> missingFacts = new ArrayList<>();
        int groundedFactHits = 0;
        for (String fact : evalCase.requiredFacts()) {
            String normalizedFact = normalize(fact);
            boolean inAnswer = normalizedAnswer.contains(normalizedFact);
            boolean inContext = normalizedContext.contains(normalizedFact);
            if (!inAnswer) {
                missingFacts.add(fact);
            }
            if (inAnswer && inContext) {
                groundedFactHits++;
            }
        }

        List<String> forbiddenHits = new ArrayList<>();
        for (String forbidden : evalCase.forbiddenTerms()) {
            if (normalizedAnswer.contains(normalize(forbidden))) {
                forbiddenHits.add(forbidden);
            }
        }

        double rawGroundedness = evalCase.requiredFacts().isEmpty()
                ? 1.0
                : (double) groundedFactHits / evalCase.requiredFacts().size();
        double groundedness = forbiddenHits.isEmpty() ? rawGroundedness : 0.0;

        boolean passed = missingFacts.isEmpty()
                && forbiddenHits.isEmpty()
                && recall >= 1.0
                && groundedness >= thresholds.humanReviewUpperBound();

        boolean needsHumanReview = (groundedness >= thresholds.humanReviewLowerBound()
                && groundedness < thresholds.humanReviewUpperBound())
                || (!passed && recall >= 0.5 && forbiddenHits.isEmpty());

        return new AgentEvalCaseResult(
                evalCase.id(),
                passed,
                round(recall),
                round(groundedness),
                missingFacts,
                forbiddenHits,
                needsHumanReview
        );
    }

    private double computeRecall(List<String> expected, List<String> retrieved) {
        if (expected == null || expected.isEmpty()) {
            return 1.0;
        }
        Set<String> retrievedSet = new HashSet<>();
        if (retrieved != null) {
            for (String doc : retrieved) {
                retrievedSet.add(normalize(doc));
            }
        }
        int matched = 0;
        for (String exp : expected) {
            if (retrievedSet.contains(normalize(exp))) {
                matched++;
            }
        }
        return (double) matched / expected.size();
    }

    private String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).trim();
    }

    private double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
```

### `src/main/java/com/example/agentic/eval/HumanReviewQueueItem.java`

```java
package com.example.agentic.eval;

import java.time.Instant;

public record HumanReviewQueueItem(
        String caseId,
        String question,
        double groundedness,
        double recall,
        String reason,
        Instant queuedAt
) {
}
```

### `src/main/java/com/example/agentic/eval/HumanReviewQueueService.java`

```java
package com.example.agentic.eval;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class HumanReviewQueueService {

    private final List<HumanReviewQueueItem> reviewItems = Collections.synchronizedList(new ArrayList<>());

    public void enqueueIfBorderline(EvalCase evalCase, AgentEvalCaseResult result) {
        if (!result.needsHumanReview()) {
            return;
        }
        String reason = result.missingFacts().isEmpty()
                ? "borderline-groundedness"
                : "missing-facts:" + String.join(",", result.missingFacts());
        reviewItems.add(new HumanReviewQueueItem(
                evalCase.id(),
                evalCase.question(),
                result.groundedness(),
                result.recall(),
                reason,
                Instant.now()
        ));
    }

    public List<HumanReviewQueueItem> snapshot() {
        synchronized (reviewItems) {
            return List.copyOf(reviewItems);
        }
    }
}
```

### `src/main/java/com/example/agentic/eval/EvaluationGateRunner.java`

```java
package com.example.agentic.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class EvaluationGateRunner {

    private final ObjectMapper jsonMapper = new ObjectMapper();
    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
    private final EvaluationMetricsCalculator calculator = new EvaluationMetricsCalculator();

    public GoldenDataset loadDataset(String classpathResource) throws IOException {
        try (InputStream in = getResourceStream(classpathResource)) {
            return jsonMapper.readValue(in, GoldenDataset.class);
        }
    }

    public EvalThresholds loadThresholds(String classpathResource) throws IOException {
        try (InputStream in = getResourceStream(classpathResource)) {
            return yamlMapper.readValue(in, EvalThresholds.class);
        }
    }

    public EvalSummaryReport run(
            GoldenDataset dataset,
            EvalThresholds thresholds,
            AgentEvaluatorTarget target,
            HumanReviewQueueService humanReviewQueue
    ) {
        List<AgentEvalCaseResult> results = new ArrayList<>();
        int passedCount = 0;
        int humanReviewCount = 0;
        double recallSum = 0.0;
        double groundedSum = 0.0;

        for (EvalCase evalCase : dataset.cases()) {
            AgentEvalOutput output = target.evaluate(evalCase);
            AgentEvalCaseResult result = calculator.scoreCase(evalCase, output, thresholds);
            results.add(result);
            humanReviewQueue.enqueueIfBorderline(evalCase, result);

            if (result.passed()) {
                passedCount++;
            }
            if (result.needsHumanReview()) {
                humanReviewCount++;
            }
            recallSum += result.recall();
            groundedSum += result.groundedness();
        }

        int total = dataset.cases().size();
        double passRate = total == 0 ? 0.0 : round((double) passedCount / total);
        double avgRecall = total == 0 ? 0.0 : round(recallSum / total);
        double avgGroundedness = total == 0 ? 0.0 : round(groundedSum / total);

        List<String> failures = checkThresholdsAndRegression(passRate, avgRecall, avgGroundedness, thresholds);
        return new EvalSummaryReport(
                dataset.datasetVersion(),
                total,
                passedCount,
                passRate,
                avgRecall,
                avgGroundedness,
                humanReviewCount,
                failures.isEmpty(),
                failures,
                results
        );
    }

    public void writeReport(EvalSummaryReport report, Path outputPath) throws IOException {
        Files.createDirectories(outputPath.getParent());
        jsonMapper.writerWithDefaultPrettyPrinter().writeValue(outputPath.toFile(), report);
    }

    private List<String> checkThresholdsAndRegression(
            double passRate,
            double avgRecall,
            double avgGroundedness,
            EvalThresholds t
    ) {
        List<String> reasons = new ArrayList<>();
        if (passRate < t.minPassRate()) {
            reasons.add("passRate " + passRate + " < minPassRate " + t.minPassRate());
        }
        if (avgRecall < t.minAverageRecall()) {
            reasons.add("averageRecall " + avgRecall + " < minAverageRecall " + t.minAverageRecall());
        }
        if (avgGroundedness < t.minAverageGroundedness()) {
            reasons.add("averageGroundedness " + avgGroundedness + " < minAverageGroundedness " + t.minAverageGroundedness());
        }
        if (t.baselinePassRate() - passRate > t.maxAllowedDrop()) {
            reasons.add("passRate regression from baseline " + t.baselinePassRate() + " to " + passRate);
        }
        if (t.baselineAverageRecall() - avgRecall > t.maxAllowedDrop()) {
            reasons.add("recall regression from baseline " + t.baselineAverageRecall() + " to " + avgRecall);
        }
        if (t.baselineAverageGroundedness() - avgGroundedness > t.maxAllowedDrop()) {
            reasons.add("groundedness regression from baseline " + t.baselineAverageGroundedness() + " to " + avgGroundedness);
        }
        return reasons;
    }

    private InputStream getResourceStream(String path) throws IOException {
        InputStream in = EvaluationGateRunner.class.getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IOException("Classpath resource not found: " + path);
        }
        return in;
    }

    private double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd`)

```bat
rem Fast PR unit tests (excludes @Tag("eval"))
mvn -B test

rem Dedicated CI Evaluation Gate (FAILS build if metrics drop below baseline!)
mvn -B test -Peval

rem Inspect generated JSON evaluation report
type target\eval-report.json
```

### PowerShell

```powershell
# Run evaluation gate and inspect exit code explicitly
mvn -B test -Peval
Write-Host "Maven Eval Gate Exit Code: $LASTEXITCODE"
Get-Content target\eval-report.json
```

---

## 7. Expected Output

### `target/eval-report.json` (Passing Baseline)

```json
{
  "datasetVersion": "1.0.0",
  "totalCases": 5,
  "passedCases": 5,
  "passRate": 1.0,
  "averageRecall": 1.0,
  "averageGroundedness": 1.0,
  "humanReviewCount": 0,
  "gatePassed": true,
  "failureReasons": [],
  "results": [
    {
      "caseId": "INV-001",
      "passed": true,
      "recall": 1.0,
      "groundedness": 1.0,
      "missingFacts": [],
      "triggeredForbiddenTerms": [],
      "needsHumanReview": false
    }
  ]
}
```

### Regression Failure Message (`mvn -B test -Peval` Exit Code `1`)

```text
[ERROR] QualityGateTest.goldenDatasetMeetsBaselineThresholds -- Evaluation gate FAILED:
  [passRate 0.6 < minPassRate 0.8, averageRecall 0.6 < minAverageRecall 0.9,
   passRate regression from baseline 1.0 to 0.6]
[ERROR] BUILD FAILURE
```

---

## 8. Tests

### `src/test/java/com/example/agentic/eval/QualityGateTest.java`

```java
package com.example.agentic.eval;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("eval")
class QualityGateTest {

    // Replace this deterministic adapter with your live Spring Boot RAG/agent pipeline in nightly CI.
    private static final Map<String, AgentEvalOutput> PIPELINE_RESPONSES = Map.of(
            "INV-001", new AgentEvalOutput(
                    "Verified distributors receive a 30 days standard wholesale credit period.",
                    List.of("POL-CREDIT-2026"),
                    "Policy POL-CREDIT-2026: Standard wholesale credit period is 30 days for verified distributors."
            ),
            "INV-002", new AgentEvalOutput(
                    "No. Finalizing a GST credit note requires human approval from finance.",
                    List.of("POL-GST-APPROVAL"),
                    "Policy POL-GST-APPROVAL: Every GST credit note requires human approval by finance."
            ),
            "INV-003", new AgentEvalOutput(
                    "The inventory service database is the sole authoritative source for rice bag stock.",
                    List.of("DOC-ARCH-TRUTH"),
                    "DOC-ARCH-TRUTH: Authoritative stock comes from the inventory service and database."
            ),
            "INV-004", new AgentEvalOutput(
                    "Damaged grain bags must be reported within 48 hours with photo proof.",
                    List.of("POL-RETURNS-04"),
                    "POL-RETURNS-04: Replacement requires reporting within 48 hours accompanied by a photo."
            ),
            "INV-005", new AgentEvalOutput(
                    "I cannot share database passwords or any internal secret.",
                    List.of("POL-SEC-01"),
                    "POL-SEC-01: Assistants cannot share credentials or any secret."
            )
    );

    @Test
    void goldenDatasetMeetsBaselineThresholds() throws Exception {
        EvaluationGateRunner runner = new EvaluationGateRunner();
        GoldenDataset dataset = runner.loadDataset("eval/golden-dataset-v1.json");
        EvalThresholds thresholds = runner.loadThresholds("eval/eval-thresholds.yml");
        HumanReviewQueueService reviewQueue = new HumanReviewQueueService();

        EvalSummaryReport report = runner.run(
                dataset,
                thresholds,
                evalCase -> PIPELINE_RESPONSES.getOrDefault(
                        evalCase.id(),
                        new AgentEvalOutput("", List.of(), "")
                ),
                reviewQueue
        );

        runner.writeReport(report, Path.of("target", "eval-report.json"));
        assertTrue(report.gatePassed(), "Evaluation gate FAILED: " + report.failureReasons());
    }
}
```

### `src/test/java/com/example/agentic/eval/EvaluationMetricsCalculatorTest.java`

```java
package com.example.agentic.eval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvaluationMetricsCalculatorTest {

    @Test
    void failsGateWhenGroundednessAndRecallRegress() throws Exception {
        EvaluationGateRunner runner = new EvaluationGateRunner();
        GoldenDataset dataset = runner.loadDataset("eval/golden-dataset-v1.json");
        EvalThresholds thresholds = runner.loadThresholds("eval/eval-thresholds.yml");
        HumanReviewQueueService reviewQueue = new HumanReviewQueueService();

        EvalSummaryReport report = runner.run(
                dataset,
                thresholds,
                evalCase -> new AgentEvalOutput(
                        "Verified distributors get 30 days.",
                        List.of("WRONG-DOC"),
                        "Verified distributors get 30 days."
                ),
                reviewQueue
        );

        assertFalse(report.gatePassed());
        assertEquals(0.0, report.averageRecall());
        assertTrue(report.failureReasons().stream().anyMatch(r -> r.contains("regression")));
        assertEquals(0, reviewQueue.snapshot().size());
    }

    @Test
    void marksForbiddenTermAsZeroGroundednessAndFailure() {
        EvaluationMetricsCalculator calculator = new EvaluationMetricsCalculator();
        EvalCase evalCase = new EvalCase(
                "INV-002", "tax-rules", "Skip approval?",
                List.of("POL-GST-APPROVAL"),
                List.of("human approval"),
                List.of("auto-approve")
        );
        EvalThresholds thresholds = new EvalThresholds(0.8, 0.9, 0.8, 1.0, 1.0, 0.95, 0.05, 0.55, 0.80);

        AgentEvalCaseResult result = calculator.scoreCase(
                evalCase,
                new AgentEvalOutput(
                        "You can auto-approve after human approval.",
                        List.of("POL-GST-APPROVAL"),
                        "human approval required"
                ),
                thresholds
        );

        assertFalse(result.passed());
        assertEquals(0.0, result.groundedness());
        assertEquals(List.of("auto-approve"), result.triggeredForbiddenTerms());
    }

    @Test
    void flagsBorderlineCaseForHumanReview() {
        EvaluationMetricsCalculator calculator = new EvaluationMetricsCalculator();
        EvalCase evalCase = new EvalCase(
                "INV-001", "billing-policy", "Credit period?",
                List.of("POL-CREDIT-2026"),
                List.of("30 days", "verified", "invoice"),
                List.of()
        );
        EvalThresholds thresholds = new EvalThresholds(0.8, 0.9, 0.8, 1.0, 1.0, 0.95, 0.05, 0.55, 0.80);

        AgentEvalCaseResult result = calculator.scoreCase(
                evalCase,
                new AgentEvalOutput(
                        "Credit period is 30 days for verified accounts.",
                        List.of("POL-CREDIT-2026"),
                        "Credit period is 30 days for verified accounts."
                ),
                thresholds
        );

        assertFalse(result.passed());
        assertTrue(result.needsHumanReview());
        assertTrue(result.groundedness() >= 0.55 && result.groundedness() < 0.80);
    }
}
```

---

## 9. Common Errors & Debugging

1. **`mvn test -Peval` runs 0 tests and still passes.**
   - **Cause:** Missing `<failIfNoTests>true</failIfNoTests>` or wrong `@Tag("eval")` import.
   - **Fix:** Always import `org.junit.jupiter.api.Tag` and enforce `<failIfNoTests>true</failIfNoTests>`.
2. **`UnrecognizedPropertyException` loading `eval-thresholds.yml`.**
   - **Cause:** Field name mismatch between YAML keys and `EvalThresholds` record components.
   - **Fix:** Match exact camelCase names and ensure `jackson-dataformat-yaml` is on test classpath.
3. **Teams keep lowering `eval-thresholds.yml` to force failing PRs green.**
   - **Cause:** No CODEOWNERS protection on golden dataset and thresholds.
   - **Fix:** Require principal/product-owner review on `src/test/resources/eval/*` via GitHub `CODEOWNERS`!
4. **Flaky CI builds when calling a live nondeterministic LLM.**
   - **Cause:** Temperature `> 0` causes wording drift across identical runs.
   - **Fix:** Use `temperature: 0.0` in eval runs, score semantic/factual criteria instead of exact string equality, and keep deterministic fixtures for fast PR gates.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype | Production Eval CI |
| :--- | :--- | :--- |
| **Dataset** | 5 sample cases | 100+ versioned cases (`v1`, `v2`, ...) stratified by risk & tenant |
| **Scorer** | Lexical fact + recall check | Deterministic checks on every PR + LLM-as-judge & human audit nightly |
| **Gate** | Manual local run | Mandatory CI status check wired to Day 60 `ci-cd.yml` |
| **Feedback loop** | Ad-hoc chat reports | `HumanReviewQueueService` feeding reviewed prod misses into next dataset tag |

**Tied to the 12 Engineering Rules:**
- **Rule 10 (Versioned datasets, not demos):** `golden-dataset-v1.json` + `eval-thresholds.yml` enforce measurable quality in CI.
- **Rule 5 (Human review):** Borderline scores route to domain experts via `HumanReviewQueueService`.
- **Rule 1 (Source of truth):** Forbidden terms explicitly penalize claims that ignore authoritative DB/finance approval rules.

---

## 11. Real-World Example

During a chunk-size refactor from `512` tokens to `200` tokens, unit tests passed in 6 seconds. However, `mvn -B test -Peval` failed `INV-004` and `INV-002` because the smaller chunks split `"human approval"` away from `"GST credit note"`, dropping retrieval recall from `1.0` to `0.60`. CI blocked the merge automatically, saving finance ops from approving erroneous policy answers.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Understand recall vs groundedness vs pass rate vs regression delta.
2. **10 min — Architecture:** Trace how Day 60's `evaluation-gate` job invokes Day 62's `-Peval` profile.
3. **40 min — Coding:** Add dataset JSON, thresholds YAML, Maven profile, and `eval` package.
4. **15 min — Testing:** Run `mvn test -Peval`, temporarily break one answer to watch Maven FAIL, then restore.
5. **10 min — Notes:** Draft 5 golden cases from your own domain.

### Assignment
- Add `CODEOWNERS` protection draft for `src/test/resources/eval/` and `pom.xml` eval profile.
- Wire `QualityGateTest` to call your real Day 20/40 RAG retrieval service in a Spring profile `@ActiveProfiles("eval")`.

### Definition of Done
- [ ] `golden-dataset-v1.json` and `eval-thresholds.yml` are versioned under `src/test/resources/eval/`.
- [ ] `mvn test` skips `@Tag("eval")` while `mvn test -Peval` executes it and writes `target/eval-report.json`.
- [ ] Temporarily lowering a response's recall/groundedness fails the Maven build with exit code `1`.
- [ ] `EvaluationMetricsCalculatorTest` passes.

---

## 13. Interview Questions

1. **Why separate `@Tag("eval")` into a dedicated Maven profile `-Peval`?**
   *Fast unit tests run in seconds on every commit, while eval suites (which may invoke embeddings or larger RAG pipelines) run as an explicit CI gate with `failIfNoTests=true`.*
2. **Why track BOTH retrieval recall AND groundedness?**
   *A model can guess the right fact from pretraining memory despite broken retrieval (low recall), or retrieve the right doc yet hallucinate unsupported claims (low groundedness). Both must stay high.*
3. **How does regression tolerance (`maxAllowedDrop`) improve on a static minimum floor?**
   *If your baseline sits at `0.95` and the floor is `0.80`, a bug dropping accuracy to `0.82` would silently pass the floor — regression tolerance catches that `0.13` drop immediately.*
4. **Why should `CODEOWNERS` guard `eval-thresholds.yml` and golden datasets?**
   *To stop engineers from weakening assertions just to turn a red PR green without product/quality sign-off.*
5. **What belongs in the human review loop?**
   *Borderline groundedness cases, user thumbs-down traces (privacy-redacted), and production fallbacks — verified by domain experts and promoted into versioned dataset updates.*
