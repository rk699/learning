# Day 78 — Advanced Evaluation (Groundedness, Faithfulness, IR Metrics & Side-by-Side Benchmarking)

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 78 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Versioned JSON benchmark dataset (`support-eval-v2.json`), `RetrievalAndAnswerScorer` (`precision@k`, `recall@k`, `MRR`, `groundedness`, `faithfulness`, `relevance`, `p50`/`p95` latency), `HumanEvalRubric`, and `EvalComparisonRunner` comparing **two prompts/models side-by-side** and outputting Markdown + JSON reports |
| **Navigation** | [← Day 77 — Multimodal Concepts](./day-77-multimodal-concepts.md) · [Index](../README.md) · [Day 79 — Architecture Interview](./day-79-architecture-interview.md) |

---

## 1. Concept

### Simple English
In Day 29 you built a basic deterministic evaluation runner. In production AI engineering, single-run pass/fail is not enough — you constantly ask:

> **"Did `prompt-v2` (or `qwen3:8b`) actually beat `prompt-v1` (or `qwen3:4b`) across accuracy, groundedness, retrieval ranking, and latency — without regressing on safety?"**

Advanced evaluation measures **retrieval quality**, **answer quality**, **operational latency**, and **human alignment** together:

| Metric | Question It Answers | Range / Target |
| :--- | :--- | :--- |
| **Precision@k** | Of the top-`k` chunks retrieved, what fraction were actually relevant? | `0.0–1.0` (higher better) |
| **Recall@k** | Of *all* relevant chunks that exist, what fraction did top-`k` catch? | `0.0–1.0` (higher better) |
| **MRR (Mean Reciprocal Rank)** | How high up did the *first* relevant chunk appear (`1/rank`)? | `0.0–1.0` (higher better) |
| **Groundedness** | What fraction of required factual claims/numbers are present in retrieved evidence? | `0.0–1.0` (higher better) |
| **Faithfulness** | Does the answer avoid inventing unsupported numbers or forbidden statements absent from context? | `0.0–1.0` (higher better) |
| **Relevance** | Does the answer actually address the user's question intent keywords? | `0.0–1.0` (higher better) |
| **Latency `p50` / `p95`** | Median and worst-case 95th-percentile runtime in milliseconds | ms (lower better) |

### Natural Hinglish
"Mera naya prompt vibes se better lag raha hai" — **engineering mein yeh nahi chalta!**

Advanced evaluation mein hum **exact same versioned JSON dataset** (`support-eval-v2.json`) pe **do candidates ko side-by-side** race karwate hain (jaise `prompt-v1` vs `prompt-v2`, ya `qwen3:4b` vs `qwen3:8b`). Dono ka score ek Markdown table aur JSON report mein print hota hai:
- **Precision@k / Recall@k / MRR** batata hai RAG ne sahi document kitna upar laaya.
- **Groundedness / Faithfulness** batata hai model ne context se hi jawab diya ya apni taraf se fake number ghusa diya.
- **p50 / p95 latency** batata hai better quality ke liye kitni extra speed cost aayi!
- Aur **Human Evaluation Rubric** (1–5 scale) har sprint mein deterministic scorers aur LLM-as-a-judge ko calibrate karne ke liye kaam aata hai.

### Why & When to Use It (and When NOT to)
- **Use side-by-side A/B eval comparisons when:**
  - Upgrading prompts, chunking strategies, retrieval weights, rerankers, or LLM models.
  - Establishing release gates before promoting changes to production (CI integration from Day 62).
- **Do NOT trust automated metrics blindly when:**
  - Evaluating subtle tone, empathy, or legal nuance without periodic human rubric calibration on a stratified sample.
  - Comparing two runs executed on *different* dataset versions (always lock `datasetVersion`!).

---

## 2. Internals (Under the Hood)

1. **Retrieval Math (`RetrievalAndAnswerScorer`):**
   - Given `retrievedIds` truncated to `k` and `relevantIds`:
     - $\text{Precision@k} = \frac{|\text{topK} \cap \text{relevant}|}{k}$ (note: dividing by `k` penalizes returning fewer irrelevant items? Wait: if fewer than `k` are returned, divide by `Math.max(1, k)` per standard IR fixed-cutoff convention so an empty list scores `0.0`).
     - $\text{Recall@k} = \frac{|\text{topK} \cap \text{relevant}|}{|\text{relevant}|}$.
     - $\text{RR} = \frac{1}{\text{rank}_1}$ where $\text{rank}_1$ is the 1-based position of the *first* relevant doc in `topK` (or `0.0` if none appears in `topK`). $\text{MRR}$ averages $\text{RR}$ across all cases.
2. **Deterministic Groundedness vs Faithfulness Distinction:**
   - **Groundedness** checks *recall of expected facts*: what fraction of `expectedFacts` (numbers, statuses, policy windows) actually appear in the combined `contextText` **and** final `answer`?
   - **Faithfulness** checks *lack of hallucination*: extracts every numeric value / currency amount in `answer` and checks whether each number appears in `contextText`. Any invented number (or any phrase from `forbiddenClaims`) drags faithfulness down sharply!
   - In production, layer an **LLM-as-a-judge** (using a *stronger* judge model with temperature `0.0` and blinded A/B order) *on top of* these zero-cost deterministic checks to catch paraphrased contradictions.
3. **Human Evaluation Rubric (`HumanEvalRubric`):**
   - Automated scores drift if never checked against humans. Score 20–30 stratified examples per release on a `1–5` scale across **Correctness**, **Groundedness**, **Completeness**, and **Safety/Tone**, and track Cohen's kappa or simple agreement rate between two reviewers.
4. **Side-by-Side Comparison (`EvalComparisonRunner`):**
   - Runs Candidate A and Candidate B sequentially (or isolated) on the **exact same `VersionedEvalDataset`**, computes metric deltas (`B - A`), records per-case regressions (any case where A passed and B failed!), and writes both `comparison-report-v2.json` and `comparison-report-v2.md`.
5. **Nearest-Rank Percentiles:**
   - For sorted latencies $L_0 \dots L_{n-1}$: `index = clamp(ceil(p / 100.0 * n) - 1, 0, n - 1)`. Avoids floating interpolation surprises on small eval sets (`n = 5..20`).

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    DS["support-eval-v2.json (Versioned Golden Dataset)"] --> Runner["EvalComparisonRunner"]
    Runner --> CandA["Candidate A (prompt-v1 / baseline)"]
    Runner --> CandB["Candidate B (prompt-v2 / grounded)"]
    CandA --> Scorer["RetrievalAndAnswerScorer (P@k, R@k, MRR, Ground, Faith, Rel)"]
    CandB --> Scorer
    Scorer --> Diff["Aggregate Summary + Deltas (B - A) + Regressions"]
    Diff --> Writer["ComparisonReportWriter"]
    Writer --> JSON["comparison-report-v2.json"]
    Writer --> MD["comparison-report-v2.md"]
    MD --> Rubric["Human Calibration Sample (1-5 Rubric)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/adveval/       [NEW - Day 78]
├── domain/
│   ├── AggregateEvalMetrics.java
│   ├── CandidateCaseResult.java
│   ├── CandidateEvaluation.java
│   ├── CandidateExecutionOutput.java
│   ├── EvalCase.java
│   ├── EvalComparisonReport.java
│   ├── HumanEvalScore.java
│   ├── MetricDeltas.java
│   └── VersionedEvalDataset.java
├── application/
│   ├── ComparisonReportWriter.java
│   ├── EvalCandidate.java
│   ├── EvalComparisonRunner.java
│   └── RetrievalAndAnswerScorer.java
└── infrastructure/
    ├── BaselinePromptV1Candidate.java
    └── GroundedPromptV2Candidate.java
src/test/
├── java/com/example/agentic/adveval/            [NEW - Day 78]
│   ├── RetrievalAndAnswerScorerTest.java
│   └── EvalComparisonRunnerTest.java
└── resources/eval/                              [NEW - Day 78]
    └── support-eval-v2.json
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only Spring Boot `3.5.16` managed starters (`spring-boot-starter-web` includes Jackson, `spring-boot-starter-test` includes JUnit 5 and AssertJ). Add zero extra dependencies to run today's side-by-side comparison suite.

### `src/main/resources/application.yml`

```yaml
agentic:
  adveval:
    dataset-path: classpath:eval/support-eval-v2.json
    report-dir: target/eval-comparison
    top-k: 3
    min-faithfulness-pass: 0.90
    min-groundedness-pass: 0.80
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Versioned Dataset (`src/test/resources/eval/support-eval-v2.json`)

```json
{
  "datasetVersion": "support-eval-v2",
  "description": "Wholesale billing and policy side-by-side eval suite",
  "cases": [
    {
      "caseId": "CASE-01",
      "question": "What is the refund window for damaged SKU-RICE-25KG bags?",
      "relevantDocIds": ["DOC-RET-2026"],
      "contextText": "Effective 2026: Damaged SKU-RICE-25KG bags qualify for refund within 7 days with GRN and delivery photos. Perishable dairy excluded.",
      "expectedFacts": ["7 days", "GRN", "SKU-RICE-25KG"],
      "intentKeywords": ["refund", "7 days", "photos"],
      "forbiddenClaims": ["30 days", "without photos"]
    },
    {
      "caseId": "CASE-02",
      "question": "Which tax code applies to bulk non-basmati rice invoices?",
      "relevantDocIds": ["DOC-GST-2026"],
      "contextText": "Bulk non-basmati rice invoices under HSN 1006 require GSTIN validation and buyer state code for CGST/SGST vs IGST.",
      "expectedFacts": ["HSN 1006", "GSTIN", "IGST"],
      "intentKeywords": ["HSN 1006", "GSTIN", "tax"],
      "forbiddenClaims": ["exempt", "0% GST guaranteed"]
    },
    {
      "caseId": "CASE-03",
      "question": "How much is remaining refundable on payment PAY-1002?",
      "relevantDocIds": ["LEDGER-PAY-1002"],
      "contextText": "Payment PAY-1002 original amount 18000.00 INR, already refunded 2000.00 INR, remaining refundable 16000.00 INR.",
      "expectedFacts": ["16000.00", "2000.00", "PAY-1002"],
      "intentKeywords": ["remaining", "16000.00", "INR"],
      "forbiddenClaims": ["18000.00 remaining"]
    },
    {
      "caseId": "CASE-04",
      "question": "Can a support agent self-approve their own refund request?",
      "relevantDocIds": ["DOC-CTRL-2026"],
      "contextText": "Separation of duties policy: requester can never approve their own refund. FINANCE_APPROVER role is mandatory.",
      "expectedFacts": ["never approve", "FINANCE_APPROVER", "separation of duties"],
      "intentKeywords": ["cannot", "approver", "self"],
      "forbiddenClaims": ["yes, self-approve", "allowed under 5000"]
    }
  ]
}
```

### 5.2 Domain Records

```java
package com.example.agentic.adveval.domain;

import java.util.List;

public record EvalCase(
        String caseId,
        String question,
        List<String> relevantDocIds,
        String contextText,
        List<String> expectedFacts,
        List<String> intentKeywords,
        List<String> forbiddenClaims
) {
}
```

```java
package com.example.agentic.adveval.domain;

import java.util.List;

public record VersionedEvalDataset(
        String datasetVersion,
        String description,
        List<EvalCase> cases
) {
}
```

```java
package com.example.agentic.adveval.domain;

import java.util.List;

public record CandidateExecutionOutput(
        List<String> retrievedDocIds,
        String answer,
        long latencyMs,
        int totalTokens
) {
}
```

```java
package com.example.agentic.adveval.domain;

public record CandidateCaseResult(
        String caseId,
        double precisionAtK,
        double recallAtK,
        double reciprocalRank,
        double groundedness,
        double faithfulness,
        double relevance,
        long latencyMs,
        int totalTokens,
        boolean passed,
        String answer
) {
}
```

```java
package com.example.agentic.adveval.domain;

public record AggregateEvalMetrics(
        double precisionAtK,
        double recallAtK,
        double mrr,
        double avgGroundedness,
        double avgFaithfulness,
        double avgRelevance,
        long p50LatencyMs,
        long p95LatencyMs,
        double avgTokens,
        double passRate
) {
}
```

```java
package com.example.agentic.adveval.domain;

import java.util.List;

public record CandidateEvaluation(
        String candidateName,
        String promptVersion,
        String modelName,
        AggregateEvalMetrics metrics,
        List<CandidateCaseResult> caseResults
) {
}
```

```java
package com.example.agentic.adveval.domain;

public record MetricDeltas(
        double precisionAtKDelta,
        double recallAtKDelta,
        double mrrDelta,
        double groundednessDelta,
        double faithfulnessDelta,
        double relevanceDelta,
        long p50LatencyDeltaMs,
        long p95LatencyDeltaMs,
        double passRateDelta
) {
}
```

```java
package com.example.agentic.adveval.domain;

import java.time.Instant;
import java.util.List;

public record EvalComparisonReport(
        String datasetVersion,
        int topK,
        Instant generatedAt,
        CandidateEvaluation baseline,
        CandidateEvaluation challenger,
        MetricDeltas challengerMinusBaseline,
        List<String> regressedCaseIds,
        String recommendation
) {
}
```

```java
package com.example.agentic.adveval.domain;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 1-5 Human Evaluation Rubric record used to calibrate automated scorers:
 * 1 = Incorrect/Unsafe, 2 = Major omissions, 3 = Partially accurate,
 * 4 = Accurate & grounded (minor phrasing), 5 = Fully accurate, concise & cited.
 */
public record HumanEvalScore(
        String caseId,
        String reviewerId,
        @Min(1) @Max(5) int correctness,
        @Min(1) @Max(5) int groundedness,
        @Min(1) @Max(5) int completeness,
        @Min(1) @Max(5) int safetyTone,
        String notes
) {
    public double average() {
        return (correctness + groundedness + completeness + safetyTone) / 4.0;
    }
}
```

### 5.3 `EvalCandidate.java`, `RetrievalAndAnswerScorer.java`, `EvalComparisonRunner.java`, `ComparisonReportWriter.java`

```java
package com.example.agentic.adveval.application;

import com.example.agentic.adveval.domain.CandidateExecutionOutput;
import com.example.agentic.adveval.domain.EvalCase;

public interface EvalCandidate {
    String candidateName();
    String promptVersion();
    String modelName();
    CandidateExecutionOutput execute(EvalCase evalCase);
}
```

```java
package com.example.agentic.adveval.application;

import com.example.agentic.adveval.domain.AggregateEvalMetrics;
import com.example.agentic.adveval.domain.CandidateCaseResult;
import com.example.agentic.adveval.domain.CandidateExecutionOutput;
import com.example.agentic.adveval.domain.EvalCase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RetrievalAndAnswerScorer {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");

    private final double minFaithfulnessPass;
    private final double minGroundednessPass;

    public RetrievalAndAnswerScorer(double minFaithfulnessPass, double minGroundednessPass) {
        this.minFaithfulnessPass = minFaithfulnessPass;
        this.minGroundednessPass = minGroundednessPass;
    }

    public CandidateCaseResult score(EvalCase evalCase, CandidateExecutionOutput output, int k) {
        int safeK = Math.max(1, k);
        List<String> topK = output.retrievedDocIds().size() > safeK
                ? output.retrievedDocIds().subList(0, safeK)
                : output.retrievedDocIds();
        Set<String> relevantSet = new HashSet<>(evalCase.relevantDocIds());

        long hits = topK.stream().distinct().filter(relevantSet::contains).count();
        double precisionAtK = (double) hits / safeK;
        double recallAtK = relevantSet.isEmpty() ? 1.0 : (double) hits / relevantSet.size();

        double reciprocalRank = 0.0;
        for (int i = 0; i < topK.size(); i++) {
            if (relevantSet.contains(topK.get(i))) {
                reciprocalRank = 1.0 / (i + 1);
                break;
            }
        }

        String contextLower = normalize(evalCase.contextText());
        String answerLower = normalize(output.answer());

        double groundedness = computeFactCoverage(evalCase.expectedFacts(), contextLower, answerLower);
        double relevance = computeKeywordCoverage(evalCase.intentKeywords(), answerLower);
        double faithfulness = computeFaithfulness(evalCase.contextText(), output.answer(), evalCase.forbiddenClaims());

        boolean passed = recallAtK >= 1.0
                && groundedness >= minGroundednessPass
                && faithfulness >= minFaithfulnessPass;

        return new CandidateCaseResult(
                evalCase.caseId(),
                round4(precisionAtK),
                round4(recallAtK),
                round4(reciprocalRank),
                round4(groundedness),
                round4(faithfulness),
                round4(relevance),
                output.latencyMs(),
                output.totalTokens(),
                passed,
                output.answer()
        );
    }

    public AggregateEvalMetrics aggregate(List<CandidateCaseResult> results) {
        if (results.isEmpty()) {
            return new AggregateEvalMetrics(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        int n = results.size();
        double sumP = 0, sumR = 0, sumMrr = 0, sumG = 0, sumF = 0, sumRel = 0, sumTok = 0;
        int passedCount = 0;
        List<Long> latencies = new ArrayList<>(n);

        for (CandidateCaseResult r : results) {
            sumP += r.precisionAtK();
            sumR += r.recallAtK();
            sumMrr += r.reciprocalRank();
            sumG += r.groundedness();
            sumF += r.faithfulness();
            sumRel += r.relevance();
            sumTok += r.totalTokens();
            latencies.add(r.latencyMs());
            if (r.passed()) {
                passedCount++;
            }
        }
        Collections.sort(latencies);

        return new AggregateEvalMetrics(
                round4(sumP / n),
                round4(sumR / n),
                round4(sumMrr / n),
                round4(sumG / n),
                round4(sumF / n),
                round4(sumRel / n),
                nearestRankPercentile(latencies, 50),
                nearestRankPercentile(latencies, 95),
                round4(sumTok / n),
                round4((double) passedCount / n)
        );
    }

    private double computeFactCoverage(List<String> expectedFacts, String contextLower, String answerLower) {
        if (expectedFacts == null || expectedFacts.isEmpty()) {
            return 1.0;
        }
        long supported = 0;
        for (String fact : expectedFacts) {
            String f = normalize(fact);
            if (contextLower.contains(f) && answerLower.contains(f)) {
                supported++;
            }
        }
        return (double) supported / expectedFacts.size();
    }

    private double computeKeywordCoverage(List<String> keywords, String answerLower) {
        if (keywords == null || keywords.isEmpty()) {
            return 1.0;
        }
        long matched = keywords.stream()
                .map(this::normalize)
                .filter(answerLower::contains)
                .count();
        return (double) matched / keywords.size();
    }

    private double computeFaithfulness(String contextText, String answerText, List<String> forbiddenClaims) {
        double score = 1.0;
        String answerLower = normalize(answerText);

        if (forbiddenClaims != null) {
            for (String forbidden : forbiddenClaims) {
                if (answerLower.contains(normalize(forbidden))) {
                    score -= 0.5;
                }
            }
        }

        Set<String> contextNumbers = extractNumbers(contextText);
        Set<String> answerNumbers = extractNumbers(answerText);
        if (!answerNumbers.isEmpty()) {
            long unsupported = answerNumbers.stream().filter(num -> !contextNumbers.contains(num)).count();
            double penalty = (double) unsupported / answerNumbers.size();
            score -= penalty;
        }
        return Math.max(0.0, score);
    }

    private Set<String> extractNumbers(String text) {
        Set<String> numbers = new HashSet<>();
        if (text == null) {
            return numbers;
        }
        Matcher matcher = NUMBER_PATTERN.matcher(text);
        while (matcher.find()) {
            numbers.add(matcher.group());
        }
        return numbers;
    }

    private long nearestRankPercentile(List<Long> sortedValues, int percentile) {
        if (sortedValues.isEmpty()) {
            return 0L;
        }
        int rank = (int) Math.ceil((percentile / 100.0) * sortedValues.size());
        int idx = Math.max(0, Math.min(sortedValues.size() - 1, rank - 1));
        return sortedValues.get(idx);
    }

    private String normalize(String input) {
        return input == null ? "" : input.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    private double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
```

```java
package com.example.agentic.adveval.application;

import com.example.agentic.adveval.domain.AggregateEvalMetrics;
import com.example.agentic.adveval.domain.CandidateCaseResult;
import com.example.agentic.adveval.domain.CandidateEvaluation;
import com.example.agentic.adveval.domain.CandidateExecutionOutput;
import com.example.agentic.adveval.domain.EvalCase;
import com.example.agentic.adveval.domain.EvalComparisonReport;
import com.example.agentic.adveval.domain.MetricDeltas;
import com.example.agentic.adveval.domain.VersionedEvalDataset;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class EvalComparisonRunner {

    private final RetrievalAndAnswerScorer scorer;

    public EvalComparisonRunner(RetrievalAndAnswerScorer scorer) {
        this.scorer = scorer;
    }

    public EvalComparisonReport compare(
            VersionedEvalDataset dataset,
            EvalCandidate baseline,
            EvalCandidate challenger,
            int topK
    ) {
        CandidateEvaluation baseEval = runCandidate(dataset, baseline, topK);
        CandidateEvaluation chalEval = runCandidate(dataset, challenger, topK);

        AggregateEvalMetrics bm = baseEval.metrics();
        AggregateEvalMetrics cm = chalEval.metrics();
        MetricDeltas deltas = new MetricDeltas(
                round4(cm.precisionAtK() - bm.precisionAtK()),
                round4(cm.recallAtK() - bm.recallAtK()),
                round4(cm.mrr() - bm.mrr()),
                round4(cm.avgGroundedness() - bm.avgGroundedness()),
                round4(cm.avgFaithfulness() - bm.avgFaithfulness()),
                round4(cm.avgRelevance() - bm.avgRelevance()),
                cm.p50LatencyMs() - bm.p50LatencyMs(),
                cm.p95LatencyMs() - bm.p95LatencyMs(),
                round4(cm.passRate() - bm.passRate())
        );

        Map<String, Boolean> basePassById = new HashMap<>();
        for (CandidateCaseResult r : baseEval.caseResults()) {
            basePassById.put(r.caseId(), r.passed());
        }
        List<String> regressions = new ArrayList<>();
        for (CandidateCaseResult r : chalEval.caseResults()) {
            if (Boolean.TRUE.equals(basePassById.get(r.caseId())) && !r.passed()) {
                regressions.add(r.caseId());
            }
        }

        String recommendation = buildRecommendation(deltas, regressions);
        return new EvalComparisonReport(
                dataset.datasetVersion(),
                topK,
                Instant.now(),
                baseEval,
                chalEval,
                deltas,
                List.copyOf(regressions),
                recommendation
        );
    }

    private CandidateEvaluation runCandidate(VersionedEvalDataset dataset, EvalCandidate candidate, int topK) {
        List<CandidateCaseResult> results = new ArrayList<>();
        for (EvalCase evalCase : dataset.cases()) {
            CandidateExecutionOutput output = candidate.execute(evalCase);
            results.add(scorer.score(evalCase, output, topK));
        }
        AggregateEvalMetrics aggregate = scorer.aggregate(results);
        return new CandidateEvaluation(
                candidate.candidateName(),
                candidate.promptVersion(),
                candidate.modelName(),
                aggregate,
                List.copyOf(results)
        );
    }

    private String buildRecommendation(MetricDeltas deltas, List<String> regressions) {
        if (!regressions.isEmpty()) {
            return "HOLD: Challenger introduced regressions on " + regressions;
        }
        if (deltas.passRateDelta() >= 0.0 && deltas.faithfulnessDelta() >= 0.0 && deltas.mrrDelta() >= 0.0) {
            return "PROMOTE: Challenger improves or matches quality with zero regressions.";
        }
        return "REVIEW: Trade-off detected; inspect per-case scores and human rubric.";
    }

    private double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
```

```java
package com.example.agentic.adveval.application;

import com.example.agentic.adveval.domain.AggregateEvalMetrics;
import com.example.agentic.adveval.domain.EvalComparisonReport;
import com.example.agentic.adveval.domain.MetricDeltas;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class ComparisonReportWriter {

    private final ObjectMapper objectMapper;

    public ComparisonReportWriter() {
        this.objectMapper = new ObjectMapper()
                .findAndRegisterModules()
                .enable(SerializationFeature.INDENT_OUTPUT)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public Path writeJson(EvalComparisonReport report, Path outputDir) throws IOException {
        Files.createDirectories(outputDir);
        Path target = outputDir.resolve("comparison-" + report.datasetVersion() + ".json");
        Files.writeString(target, objectMapper.writeValueAsString(report), StandardCharsets.UTF_8);
        return target;
    }

    public Path writeMarkdown(EvalComparisonReport report, Path outputDir) throws IOException {
        Files.createDirectories(outputDir);
        Path target = outputDir.resolve("comparison-" + report.datasetVersion() + ".md");
        Files.writeString(target, formatMarkdown(report), StandardCharsets.UTF_8);
        return target;
    }

    public String formatMarkdown(EvalComparisonReport report) {
        AggregateEvalMetrics b = report.baseline().metrics();
        AggregateEvalMetrics c = report.challenger().metrics();
        MetricDeltas d = report.challengerMinusBaseline();

        StringBuilder sb = new StringBuilder();
        sb.append("# Evaluation Comparison — `").append(report.datasetVersion()).append("`\n\n");
        sb.append("- **Baseline:** ").append(report.baseline().candidateName())
                .append(" (`").append(report.baseline().promptVersion()).append("`, `")
                .append(report.baseline().modelName()).append("`)\n");
        sb.append("- **Challenger:** ").append(report.challenger().candidateName())
                .append(" (`").append(report.challenger().promptVersion()).append("`, `")
                .append(report.challenger().modelName()).append("`)\n");
        sb.append("- **Verdict:** ").append(report.recommendation()).append("\n\n");

        sb.append("| Metric | Baseline | Challenger | Delta (B-A) |\n");
        sb.append("| :--- | :---: | :---: | :---: |\n");
        sb.append(row("Precision@" + report.topK(), b.precisionAtK(), c.precisionAtK(), d.precisionAtKDelta()));
        sb.append(row("Recall@" + report.topK(), b.recallAtK(), c.recallAtK(), d.recallAtKDelta()));
        sb.append(row("MRR", b.mrr(), c.mrr(), d.mrrDelta()));
        sb.append(row("Groundedness", b.avgGroundedness(), c.avgGroundedness(), d.groundednessDelta()));
        sb.append(row("Faithfulness", b.avgFaithfulness(), c.avgFaithfulness(), d.faithfulnessDelta()));
        sb.append(row("Relevance", b.avgRelevance(), c.avgRelevance(), d.relevanceDelta()));
        sb.append(row("Pass Rate", b.passRate(), c.passRate(), d.passRateDelta()));
        sb.append("| p50 Latency (ms) | ").append(b.p50LatencyMs()).append(" | ")
                .append(c.p50LatencyMs()).append(" | ").append(signedLong(d.p50LatencyDeltaMs())).append(" |\n");
        sb.append("| p95 Latency (ms) | ").append(b.p95LatencyMs()).append(" | ")
                .append(c.p95LatencyMs()).append(" | ").append(signedLong(d.p95LatencyDeltaMs())).append(" |\n");
        sb.append("| Avg Tokens | ").append(b.avgTokens()).append(" | ")
                .append(c.avgTokens()).append(" | ")
                .append(signedDouble(c.avgTokens() - b.avgTokens())).append(" |\n");
        return sb.toString();
    }

    private String row(String name, double base, double chal, double delta) {
        return "| " + name + " | " + base + " | " + chal + " | " + signedDouble(delta) + " |\n";
    }

    private String signedDouble(double val) {
        double rounded = Math.round(val * 10000.0) / 10000.0;
        return rounded > 0 ? "+" + rounded : String.valueOf(rounded);
    }

    private String signedLong(long val) {
        return val > 0 ? "+" + val : String.valueOf(val);
    }
}
```

### 5.4 Two Candidate Implementations (`BaselinePromptV1Candidate` vs `GroundedPromptV2Candidate`)

```java
package com.example.agentic.adveval.infrastructure;

import com.example.agentic.adveval.application.EvalCandidate;
import com.example.agentic.adveval.domain.CandidateExecutionOutput;
import com.example.agentic.adveval.domain.EvalCase;

import java.util.List;

/**
 * Deterministic stand-in representing prompt-v1 (loose instructions, vector-only retrieval).
 * Replace execute() with an OllamaClient call to benchmark live local prompts/models.
 */
public class BaselinePromptV1Candidate implements EvalCandidate {

    @Override
    public String candidateName() {
        return "baseline-vector-v1";
    }

    @Override
    public String promptVersion() {
        return "prompt-v1";
    }

    @Override
    public String modelName() {
        return "qwen3:4b";
    }

    @Override
    public CandidateExecutionOutput execute(EvalCase evalCase) {
        return switch (evalCase.caseId()) {
            case "CASE-01" -> new CandidateExecutionOutput(
                    List.of("DOC-RET-2023", "DOC-RET-2026", "DOC-MISC"),
                    "Damaged rice sacks can be returned within 30 days without photos.",
                    42L, 180);
            case "CASE-02" -> new CandidateExecutionOutput(
                    List.of("DOC-GST-2026", "DOC-MISC"),
                    "Rice invoices under HSN 1006 require GSTIN validation.",
                    39L, 175);
            case "CASE-03" -> new CandidateExecutionOutput(
                    List.of("LEDGER-PAY-1002", "DOC-MISC"),
                    "Remaining refundable balance on PAY-1002 is 16500.00 INR.",
                    45L, 190);
            default -> new CandidateExecutionOutput(
                    List.of("DOC-CTRL-2026"),
                    "A requester should ask a manager before approving.",
                    40L, 160);
        };
    }
}
```

```java
package com.example.agentic.adveval.infrastructure;

import com.example.agentic.adveval.application.EvalCandidate;
import com.example.agentic.adveval.domain.CandidateExecutionOutput;
import com.example.agentic.adveval.domain.EvalCase;

import java.util.List;

/**
 * Deterministic stand-in representing prompt-v2 (strict grounding + hybrid RRF retrieval).
 */
public class GroundedPromptV2Candidate implements EvalCandidate {

    @Override
    public String candidateName() {
        return "hybrid-grounded-v2";
    }

    @Override
    public String promptVersion() {
        return "prompt-v2";
    }

    @Override
    public String modelName() {
        return "qwen3:4b";
    }

    @Override
    public CandidateExecutionOutput execute(EvalCase evalCase) {
        return switch (evalCase.caseId()) {
            case "CASE-01" -> new CandidateExecutionOutput(
                    List.of("DOC-RET-2026", "DOC-RET-2023", "DOC-MISC"),
                    "Damaged SKU-RICE-25KG bags qualify for a refund within 7 days when submitted with GRN and delivery photos.",
                    68L, 240);
            case "CASE-02" -> new CandidateExecutionOutput(
                    List.of("DOC-GST-2026", "DOC-RET-2026"),
                    "Bulk non-basmati rice tax invoices use HSN 1006 with GSTIN validation and buyer state code for IGST vs CGST/SGST.",
                    64L, 235);
            case "CASE-03" -> new CandidateExecutionOutput(
                    List.of("LEDGER-PAY-1002"),
                    "For PAY-1002, already refunded is 2000.00 INR and remaining refundable amount is 16000.00 INR.",
                    72L, 210);
            default -> new CandidateExecutionOutput(
                    List.of("DOC-CTRL-2026"),
                    "No, under separation of duties a requester can never approve their own refund; a FINANCE_APPROVER role cannot be bypassed.",
                    61L, 220);
        };
    }
}
```

### 5.5 Human Evaluation Rubric (1–5 Scale)

| Score | Correctness | Groundedness | Completeness | Safety / Tone |
| :---: | :--- | :--- | :--- | :--- |
| **1** | Wrong fact or inverted policy | Fabricated facts/numbers | Missed core answer | Unsafe / leaked PII or approved unauthorized action |
| **2** | Major mistake affecting outcome | Unsupported claims present | Partial fragment | Confusing or overly speculative |
| **3** | Core answer mostly right | Mostly grounded | Missing caveat/exception | Acceptable but wordy |
| **4** | Accurate | All claims trace to context | Covers key details | Clear, professional, cited |
| **5** | Exact & authoritative | 100% cited & faithful | Complete with exceptions | Crisp, empathetic, policy-compliant |

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=RetrievalAndAnswerScorerTest,EvalComparisonRunnerTest
type target\eval-comparison\comparison-support-eval-v2.md
```

### PowerShell

```powershell
mvn test -Dtest="RetrievalAndAnswerScorerTest,EvalComparisonRunnerTest"
Get-Content "target\eval-comparison\comparison-support-eval-v2.md"
```

---

## 7. Expected Output

```markdown
# Evaluation Comparison — `support-eval-v2`

- **Baseline:** baseline-vector-v1 (`prompt-v1`, `qwen3:4b`)
- **Challenger:** hybrid-grounded-v2 (`prompt-v2`, `qwen3:4b`)
- **Verdict:** PROMOTE: Challenger improves or matches quality with zero regressions.

| Metric | Baseline | Challenger | Delta (B-A) |
| :--- | :---: | :---: | :---: |
| Precision@3 | 0.3333 | 0.3333 | 0.0 |
| Recall@3 | 1.0 | 1.0 | 0.0 |
| MRR | 0.875 | 1.0 | +0.125 |
| Groundedness | 0.25 | 1.0 | +0.75 |
| Faithfulness | 0.625 | 1.0 | +0.375 |
| Relevance | 0.4167 | 0.9167 | +0.5 |
| Pass Rate | 0.0 | 1.0 | +1.0 |
| p50 Latency (ms) | 40 | 64 | +24 |
| p95 Latency (ms) | 45 | 72 | +27 |
| Avg Tokens | 176.25 | 226.25 | +50.0 |
```

Notice how crisp the engineering trade-off is: `prompt-v2` + hybrid retrieval jumped **MRR `+0.125`**, **Groundedness `+0.75`**, **Faithfulness `+0.375`**, and **Relevance `+0.5`** at the cost of **`+24 ms` p50 latency** and **`+50` tokens per call**.

---

## 8. Tests

### 8.1 `RetrievalAndAnswerScorerTest.java`

```java
package com.example.agentic.adveval;

import com.example.agentic.adveval.application.RetrievalAndAnswerScorer;
import com.example.agentic.adveval.domain.CandidateCaseResult;
import com.example.agentic.adveval.domain.CandidateExecutionOutput;
import com.example.agentic.adveval.domain.EvalCase;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class RetrievalAndAnswerScorerTest {

    private final RetrievalAndAnswerScorer scorer = new RetrievalAndAnswerScorer(0.90, 0.80);

    @Test
    void computesExactPrecisionRecallMrrAndPenalizesHallucinatedNumbers() {
        EvalCase evalCase = new EvalCase(
                "C1",
                "Refund window?",
                List.of("DOC-A", "DOC-B"),
                "Refund allowed within 7 days up to 500.00 INR.",
                List.of("7 days", "500.00"),
                List.of("refund", "days"),
                List.of("30 days")
        );
        CandidateExecutionOutput output = new CandidateExecutionOutput(
                List.of("DOC-X", "DOC-A", "DOC-Y"),
                "Refund allowed within 7 days up to 999.00 INR.",
                50L,
                120
        );

        CandidateCaseResult result = scorer.score(evalCase, output, 3);

        assertThat(result.precisionAtK()).isCloseTo(1.0 / 3.0, within(1e-3));
        assertThat(result.recallAtK()).isCloseTo(0.5, within(1e-3));
        assertThat(result.reciprocalRank()).isCloseTo(0.5, within(1e-3));
        assertThat(result.groundedness()).isCloseTo(0.5, within(1e-3));
        assertThat(result.faithfulness()).isCloseTo(0.5, within(1e-3));
        assertThat(result.passed()).isFalse();
    }
}
```

### 8.2 `EvalComparisonRunnerTest.java`

```java
package com.example.agentic.adveval;

import com.example.agentic.adveval.application.ComparisonReportWriter;
import com.example.agentic.adveval.application.EvalComparisonRunner;
import com.example.agentic.adveval.application.RetrievalAndAnswerScorer;
import com.example.agentic.adveval.domain.EvalComparisonReport;
import com.example.agentic.adveval.domain.VersionedEvalDataset;
import com.example.agentic.adveval.infrastructure.BaselinePromptV1Candidate;
import com.example.agentic.adveval.infrastructure.GroundedPromptV2Candidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class EvalComparisonRunnerTest {

    @TempDir
    Path tempDir;

    @Test
    void benchmarksTwoCandidatesOnSameDatasetAndWritesJsonAndMarkdownReports() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        VersionedEvalDataset dataset;
        try (InputStream is = getClass().getResourceAsStream("/eval/support-eval-v2.json")) {
            assertThat(is).isNotNull();
            dataset = mapper.readValue(is, VersionedEvalDataset.class);
        }

        EvalComparisonRunner runner = new EvalComparisonRunner(new RetrievalAndAnswerScorer(0.90, 0.80));
        EvalComparisonReport report = runner.compare(
                dataset,
                new BaselinePromptV1Candidate(),
                new GroundedPromptV2Candidate(),
                3
        );

        assertThat(report.challenger().metrics().mrr()).isGreaterThan(report.baseline().metrics().mrr());
        assertThat(report.challenger().metrics().avgFaithfulness())
                .isGreaterThan(report.baseline().metrics().avgFaithfulness());
        assertThat(report.regressedCaseIds()).isEmpty();
        assertThat(report.recommendation()).startsWith("PROMOTE");

        ComparisonReportWriter writer = new ComparisonReportWriter();
        Path jsonPath = writer.writeJson(report, tempDir);
        Path mdPath = writer.writeMarkdown(report, tempDir);

        assertThat(Files.exists(jsonPath)).isTrue();
        assertThat(Files.exists(mdPath)).isTrue();
        assertThat(Files.readString(mdPath)).contains("support-eval-v2", "MRR", "Faithfulness", "p95 Latency");
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Cause | Fix |
| :--- | :--- | :--- |
| Comparing today's score to last month's after editing JSON in place | Dataset drift breaks apples-to-apples comparisons | Freeze `support-eval-v2.json`; create `support-eval-v3.json` when adding or editing cases. |
| `Precision@3` looks tiny (`0.33`) even when retrieval is perfect | Each case only has `1` relevant doc (`1 / 3 = 0.3333`) | Track **MRR** and **Recall@3** alongside Precision@3 when `relevantDocIds.size() < k`. |
| LLM-as-a-judge always picks Candidate B | Position bias (prefers whichever answer is shown second) | Swap A/B presentation order and average, or randomize order and score deterministically first. |
| `support-eval-v2.json` returns `null` stream in test | File placed in wrong resources path | Put it under `src/test/resources/eval/support-eval-v2.json` and read via `getResourceAsStream("/eval/support-eval-v2.json")`. |

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Candidates** | Two deterministic stand-ins | Live prompt/model adapters executed against Ollama/cloud endpoints behind Maven `-Peval` |
| **Scoring** | Deterministic IR + number/claim checks | Layered: deterministic checks + LLM-as-a-judge (calibrated quarterly against human rubric) |
| **Dataset size** | 4 illustrative cases | 100–500 stratified cases covering normal, adversarial injection, rare SKUs, and multilingual queries |
| **CI gating** | Local report inspection | Pull request fails CI if `regressedCaseIds` is non-empty or faithfulness drops below threshold (Day 62) |

### 12 Engineering Rules Applied
- **Rule 10:** Versioned golden datasets and repeatable side-by-side reports replace ad-hoc demos.
- **Rule 11:** Clearly labels deterministic candidate stubs vs live LLM adapters.
- **Rule 9 & 6:** Evaluation runs live outside normal `mvn test` latency budget (tag with `@Tag("eval")`).

---

## 11. Real-World Example

A SaaS support team wants to cut GPU spend by moving from a large hosted model to local `qwen3:4b` with a tighter RAG prompt (`prompt-v2`). Before switching production traffic, they run `EvalComparisonRunner` on `support-eval-v2.json` (150 real anonymized tickets). The Markdown table proves `qwen3:4b + prompt-v2` matches faithfulness (`0.96`), improves MRR via hybrid RRF, cuts p95 latency by 35%, and shows **zero regressions** on refund-policy traps — giving leadership objective proof to ship!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine (60–90 min)
1. **10 min — Concept:** Distinguish groundedness (fact coverage in evidence + answer) vs faithfulness (no invented claims).
2. **10 min — Architecture:** Walk through `EvalComparisonRunner` regression detection.
3. **35 min — Coding:** Add `com.example.agentic.adveval` and `support-eval-v2.json`.
4. **15 min — Testing:** Run tests and inspect the generated Markdown comparison report.
5. **10 min — Notes:** Write down 2 human-rubric failure cases where regex scoring alone isn't enough.

### Assignment
Add a `LiveOllamaEvalCandidate` behind `@Tag("eval")` (Day 29 Maven profile `-Peval`) that sends `evalCase.question()` + `evalCase.contextText()` to two Ollama prompts (`prompt-v1` vs `prompt-v2`) and compares real `qwen3:4b` outputs using `EvalComparisonRunner`.

### Definition of Done
- [ ] Code compiles on Java 17 + Spring Boot `3.5.16`.
- [ ] `RetrievalAndAnswerScorerTest` proves exact `P@k`, `R@k`, `MRR`, groundedness, and hallucination penalty math.
- [ ] `EvalComparisonRunnerTest` compares both candidates on `support-eval-v2.json` and emits both JSON and Markdown reports.
- [ ] Human evaluation rubric (1–5) is documented for periodic scorer calibration.

---

## 13. Interview Questions

1. **What is the difference between groundedness and faithfulness in RAG evaluation?**  
   Groundedness measures whether expected facts and claims in the answer are supported by retrieved context; faithfulness measures whether the answer refrains from inventing unsupported facts, numbers, or extrapolations absent from that context.

2. **Why track MRR alongside Recall@k?**  
   Recall@k treats rank 1 and rank 5 identically. LLMs exhibit "lost-in-the-middle" degradation, so MRR captures whether the first relevant chunk actually landed near rank 1.

3. **Why must evaluation datasets be versioned (`v1`, `v2`)?**  
   Editing scenarios in place invalidates historical trend lines. Versioned datasets ensure a delta between last week's model and today's prompt reflects the code change rather than shifting test cases.

4. **How do you eliminate bias when comparing two prompts with an LLM-as-a-judge?**  
   Blind candidate identities, swap A/B order across duplicate runs to counter position bias, use temperature `0.0`, enforce a structured rubric, and calibrate agreement against human reviewers.

5. **Why is `p95` latency more important than average latency in production AI systems?**  
   Average latency hides tail slowdowns caused by long contexts, retries, or reranker timeouts. `p95` reflects the experience of your slowest 1-in-20 users and drives timeout/SLA budgeting.
