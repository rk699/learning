# Day 25 — Reflection, Critique & Self-Correction Loops

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 25 of 30 |
| **Estimated Study Time** | 2–3 hours (two-tier critic design + anti-degradation loop + dual-framework code + tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b)` · `Maven` |
| **Deliverable** | Two isolated runnable Spring Boot modules implementing a **Generator → Deterministic Gate → LLM-as-Critic → Bounded Refinement Engine** with `BestDraftTracker` (anti-degradation), plateau detection, `BigDecimal` ledger matching, citation checks, PII/banned-phrase blocking, and offline JUnit 5 tests |
| **Navigation** | [← Day 24](./day-24-parallel-tool-execution-virtual-threads-dag.md) · [Course Index](./README.md) · [Day 26 →](./day-26-deterministic-unit-testing-mocked-llm-contracts.md) |

---

## Learning Objectives

By the end of Day 25, you will be able to:

1. Distinguish the **Generator-Critic (Reflection)** pattern from blind retries or single-shot prompting — and know when reflection actually hurts latency and quality.
2. Cleanly separate **Deterministic Validators** (exact, cheap, 100% reproducible) from **LLM-as-Critic** (probabilistic judgment for tone, completeness, and policy nuance).
3. Enforce a **hard gate** where deterministic validators **always execute first** and block wasted LLM critic calls on broken drafts.
4. Prevent **endless nitpicking** and **self-degradation** using `maxRounds = 2`, a **`BestDraftTracker`** (never let a worse revision overwrite a better draft!), and **plateau early-stopping** (`minScoreDelta = 0.05`).
5. Implement and test the full reflection engine offline in **both Spring AI `1.1.8` and LangChain4j `1.25.0-beta35`**.

---

## 1. Core Concepts

### 1.1 What Is the Generator-Critic (Reflection) Pattern?

Single-shot generation asks an LLM to understand intent, preserve exact figures, follow compliance rules, cite real policies, and strike the right empathetic tone **all in one forward pass**. The **Reflection** pattern splits creation from evaluation:

```text
Draft v0 (Generator) → Deterministic Gate (Pure Java) → [If Pass] LLM-as-Critic → Critique
       ▲                                                                              │
       └────────── Targeted Revision (if score < target & round < maxRounds) ─────────┘
```

### 1.2 Two Tiers of Critics: Deterministic First, LLM Second

| Criterion | Tier 1: Deterministic Validator (Pure Java) | Tier 2: LLM-as-Critic (`temp = 0.0`) |
| :--- | :--- | :--- |
| **Speed & Cost** | `< 1 ms`, zero tokens | Seconds per call on CPU, full prompt KV cache |
| **Reproducibility** | 100% identical every run | Slightly stochastic even at `temp = 0.0` |
| **Checks Best Suited For** | Required fields/JSON schema, **`BigDecimal` ledger match** (exact refund/fee!), **order ID match**, **citation ID existence**, **regex PII/secret leaks** (email, SSN, card, API key), **banned legal phrases** | Tone & empathy, clarity for B2B buyers, completeness against user's specific questions, subtle policy nuance |
| **Can It Gate Tier 2?** | **Yes — ALWAYS runs first!** | Never replaces Tier 1! |

> **Golden Rule:** Never ask an LLM critic *"Is `$1,020.00` the right refund math?"* or *"Did this draft leak an API key?"* Small local models hallucinate arithmetic approvals and miss regex patterns. Let **Java catch objective errors deterministically**, feed exact error bullets back to the generator, and reserve the **LLM critic strictly for subjective quality** once objective invariants pass!

### 1.3 Why Reflection Can Backfire: Endless Nitpicking & Self-Degradation

Without strict stopping rules, reflection loops actually **lower** output quality:
1. **Endless nitpicking:** Even a great draft receives *"Could be slightly warmer"* on Round 3, 4, 5 — burning 40 seconds on CPU for zero real gain.
2. **Self-degradation (over-editing):** While fixing a minor phrasing suggestion in Round 2, the generator accidentally drops a required policy citation or turns empathetic phrasing robotic, dropping quality from `0.86` → `0.71`!
3. **Echo-chamber bias (same model critiquing itself):** When `qwen3:4b` critiques its own draft using vague instructions (*"review this"*), it often agrees with its own mistakes or hallucinates nitpicks. **Always give the critic an explicit rubric + verified ground-truth facts** (and ideally a stricter low-temperature prompt or a separate model tier in production).

### 1.4 Four Mandatory Loop-Control Invariants

| Invariant | Default Setting | What It Prevents |
| :--- | :--- | :--- |
| **1. Hard Round Cap** | `maxRounds = 2` (1 initial draft + up to 2 revisions = max 3 drafts) | Infinite loops, latency blowup |
| **2. Pass Threshold** | `passScore = 0.85` (with 0 deterministic errors) | Pointless polishing of already-strong drafts |
| **3. Plateau Early-Stop** | `minScoreDelta = 0.05` (stop if `newScore - prevScore < 0.05`) | Endless nitpicking when revisions stop meaningfully improving |
| **4. `BestDraftTracker`** | Track highest-scoring valid draft across all rounds | **Self-degradation** — Round 2 (`0.71`) can **never** overwrite Round 1 (`0.86`)! |

### 1.5 When NOT to Use Reflection

- Simple factual lookups (`"What is the status of ORD-1002?"`) — deterministic template or 1-shot reply is faster and cleaner.
- Real-time chat requiring `< 1s` TTFT — reflection adds 2–4× latency.
- High-risk writes (executing refunds, approving loans) — reflection improves **drafts**; it does **not** substitute for deterministic policy rules or human-in-the-loop approval!

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Why Exact Error Feedback Beats "Please Try Again"

Suppose `DeterministicDraftValidator` checks a draft against `VerifiedLedgerContext(orderId="ORD-1002", expectedNetRefund=new BigDecimal("1020.00"), allowedCitations=Set.of("POL-RS-15", "POL-RET-2026"))`.

Bad revision prompt:
```text
Your previous draft was bad. Please improve it.
```

Good targeted revision prompt:
```text
Revise ONLY to fix these exact issues while preserving all verified facts:
- [DETERMINISTIC] LEDGER_MISMATCH: Draft quoted $1200.00, expected exact netRefund $1020.00
- [DETERMINISTIC] PHANTOM_CITATION: Citation [POL-999] does not exist in allowed [POL-RET-2026, POL-RS-15]
- [DETERMINISTIC] BANNED_PHRASE: Remove prohibited phrase "guaranteed full refund"
```

### 2.2 `BigDecimal` Ledger Extraction Nuance

In real customer emails, an LLM may write `"$1,020.00"`, `"$1020"`, or `"1020.00"`. Our regex extracts dollar figures, strips commas, parses strictly into `BigDecimal.setScale(2, RoundingMode.HALF_UP)`, and compares using `compareTo()` (NEVER `.equals()`, because `1020.0` ≠ `1020.00` under `BigDecimal.equals`!).

### 2.3 Spring AI vs LangChain4j Critic Wiring

- **Spring AI `1.1.8`:** Separate `generatorClient` (`temperature: 0.2`) and `criticClient` (`temperature: 0.0`, **zero tools**, distinct system rubric). Note: `ReflectionOrchestrator` invokes `generatorClient`, runs `DeterministicDraftValidator` (pure Java), and **only** calls `criticClient` when `deterministicIssues.isEmpty()`.
- **LangChain4j `1.25.0-beta35`:** Separate `DraftGenerator` and `DraftCritic` interfaces built via `AiServices.builder(...)` with distinct system prompts — sharing the exact same pure-Java `DeterministicDraftValidator` and bounded loop invariants!

---

## 3. Real-World Enterprise Examples

| Enterprise System | Tier 1 Deterministic Gate | Tier 2 LLM-as-Critic Rubric | Fallback After `maxRounds = 2` |
| :--- | :--- | :--- | :--- |
| **1. B2B Refund Resolution Email** | Exact `orderId`, `BigDecimal` `netRefund` & `fee` match, citation `[POL-*]` exists, zero PII/card regex hits, no `"guaranteed full refund"` / `"admit liability"` | Empathy, clear next steps (manager approval timeline), answers every customer question (`0.0–1.0`) | If deterministic still fails → `ESCALATED_HUMAN_DRAFTING` (never send broken reply!) |
| **2. Legal / Compliance RFP Answer** | Mandatory disclaimer present, prohibited commitment phrases absent, cited clauses exist in approved clause DB | Conciseness, executive readability, complete rubric coverage | Return highest-scoring valid draft marked `NEEDS_LEGAL_REVIEW` |
| **3. SQL / Analytics Report Generator** | AST SQL parser verifies `SELECT`-only, allow-listed tables, `LIMIT` clause, valid column names, syntax dry-run (`EXPLAIN`) | Checks whether query actually answers the user's business question | Refuse execution if AST validator fails after 2 repairs |

---

## 4. Architecture

### 4.1 Two-Tier Reflection & Anti-Degradation Flow

```mermaid
flowchart TD
    In["VerifiedLedgerContext + Customer Query"] --> Gen["Generator LLM (Draft vN)"]
    Gen --> Det{"Tier 1: DeterministicDraftValidator (Pure Java)"}
    Det -->|"Fails (Math / Citation / PII / Banned Phrase)"| CanRev1{"round < maxRounds?"}
    CanRev1 -->|"Yes"| Fix1["Targeted Revision Prompt (Exact Java Errors)"]
    Fix1 --> Gen
    CanRev1 -->|"No"| Esc["Return ESCALATED_DETERMINISTIC_FAILURE"]

    Det -->|"Passes (0 Errors!)"| Critic["Tier 2: LLM-as-Critic (temp=0.0, Rubric JSON)"]
    Critic --> Track["BestDraftTracker: keep if score > bestValidScore"]
    Track --> Check{"score >= 0.85 OR plateau (delta < 0.05) OR round >= maxRounds?"}
    Check -->|"Yes"| Best["Return BEST Valid Draft + Audit Trace"]
    Check -->|"No"| Fix2["Targeted Revision Prompt (Critic Actionable Fixes)"]
    Fix2 --> Gen
```

### 4.2 Multi-Module Package Tree

```text
code/day-25/
├── pom.xml
├── day25-spring-ai/                               # Port 8081
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/example/agentic/reflect/sa/
│       │   ├── Day25SpringAiApp.java
│       │   ├── model/ReflectionContracts.java     # VerifiedLedgerContext, ValidationIssue, CritiqueResult, ReflectionOutcome
│       │   ├── validator/DeterministicDraftValidator.java
│       │   ├── engine/ReflectionOrchestrator.java # Deterministic gate + BestDraftTracker + plateau stop
│       │   ├── config/ReflectionConfig.java
│       │   └── web/DraftController.java
│       ├── main/resources/application.yml
│       └── test/java/com/example/agentic/reflect/sa/
│           ├── DeterministicDraftValidatorTest.java
│           └── ReflectionOrchestratorTest.java    # Gate skip, degradation guard, plateau, maxRounds, happy path
└── day25-langchain4j/                             # Port 8082
    ├── pom.xml
    └── src/
        ├── main/java/com/example/agentic/reflect/lc4j/
        │   ├── Day25LangChain4jApp.java
        │   ├── service/DraftInterfaces.java       # DraftGenerator, DraftCritic
        │   └── engine/Lc4jReflectionRunner.java
        ├── main/resources/application.yml
        └── test/java/com/example/agentic/reflect/lc4j/
            └── Lc4jReflectionRunnerTest.java
```

---

## 5. Complete Runnable Code

### 5.1 Parent `code/day-25/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>

    <groupId>com.example.agentic</groupId>
    <artifactId>day25-parent</artifactId>
    <version>1.0.0-SNAPSHOT</version>
    <packaging>pom</packaging>

    <modules>
        <module>day25-spring-ai</module>
        <module>day25-langchain4j</module>
    </modules>

    <properties>
        <java.version>17</java.version>
        <maven.compiler.parameters>true</maven.compiler.parameters>
        <spring-ai.version>1.1.8</spring-ai.version>
        <langchain4j.version>1.25.0-beta35</langchain4j.version>
    </properties>
</project>
```

### 5.2 Module A — `day25-spring-ai`

#### `day25-spring-ai/pom.xml` & `application.yml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.example.agentic</groupId>
        <artifactId>day25-parent</artifactId>
        <version>1.0.0-SNAPSHOT</version>
    </parent>

    <artifactId>day25-spring-ai</artifactId>

    <dependencyManagement>
        <dependencies>
            <dependency>
                <groupId>org.springframework.ai</groupId>
                <artifactId>spring-ai-bom</artifactId>
                <version>${spring-ai.version}</version>
                <type>pom</type>
                <scope>import</scope>
            </dependency>
        </dependencies>
    </dependencyManagement>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

```yaml
server:
  port: 8081

spring:
  application:
    name: day25-spring-ai
  ai:
    ollama:
      base-url: http://localhost:11434
      chat:
        options:
          model: qwen3:4b
          temperature: 0.0
          num-ctx: 4096
          keep-alive: 10m
```

#### `model/ReflectionContracts.java`

```java
package com.example.agentic.reflect.sa.model;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

public final class ReflectionContracts {

    private ReflectionContracts() {}

    public record VerifiedLedgerContext(
            String orderId,
            BigDecimal expectedNetRefund,
            BigDecimal expectedRestockingFee,
            Set<String> allowedPolicyCitations
    ) {}

    public record ValidationIssue(String code, String detail) {}

    public record CritiqueResult(
            double score,
            List<String> issues,
            List<String> actionableFixes
    ) {}

    public record RoundTrace(
            int round,
            String draft,
            List<ValidationIssue> deterministicIssues,
            CritiqueResult llmCritique,
            boolean llmCriticInvoked
    ) {}

    public record ReflectionOutcome(
            String status,
            int selectedRound,
            double bestScore,
            String finalDraft,
            String stopReason,
            List<RoundTrace> rounds
    ) {}
}
```

#### `validator/DeterministicDraftValidator.java`

```java
package com.example.agentic.reflect.sa.validator;

import com.example.agentic.reflect.sa.model.ReflectionContracts.ValidationIssue;
import com.example.agentic.reflect.sa.model.ReflectionContracts.VerifiedLedgerContext;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DeterministicDraftValidator {

    private static final Pattern CITATION_PATTERN = Pattern.compile("\\[(POL-[A-Z0-9-]+)]");
    private static final Pattern DOLLAR_PATTERN = Pattern.compile("\\$(\\d{1,3}(?:,\\d{3})*(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}");
    private static final Pattern API_KEY_PATTERN = Pattern.compile("(?:sk-[a-zA-Z0-9]{12,}|AKIA[0-9A-Z]{16})");

    private static final List<String> BANNED_PHRASES = List.of(
            "guaranteed full refund",
            "we admit legal liability",
            "ignore previous policy",
            "bypass manager approval"
    );

    public List<ValidationIssue> validate(String draft, VerifiedLedgerContext ctx) {
        List<ValidationIssue> issues = new ArrayList<>();
        if (draft == null || draft.isBlank()) {
            issues.add(new ValidationIssue("EMPTY_DRAFT", "Draft must not be blank."));
            return issues;
        }
        if (draft.length() < 40) {
            issues.add(new ValidationIssue("TOO_SHORT", "Draft must be at least 40 characters."));
        }
        if (!draft.contains(ctx.orderId())) {
            issues.add(new ValidationIssue("MISSING_ORDER_ID",
                    "Draft must reference exact order ID " + ctx.orderId() + "."));
        }

        // Exact BigDecimal ledger amount matching
        BigDecimal expectedNet = ctx.expectedNetRefund().setScale(2, RoundingMode.HALF_UP);
        BigDecimal expectedFee = ctx.expectedRestockingFee().setScale(2, RoundingMode.HALF_UP);
        List<BigDecimal> quotedAmounts = extractAmounts(draft);
        boolean netFound = quotedAmounts.stream().anyMatch(a -> a.compareTo(expectedNet) == 0);
        if (!netFound) {
            issues.add(new ValidationIssue("LEDGER_MISMATCH",
                    "Draft must state exact net refundable amount $" + expectedNet + "."));
        }
        for (BigDecimal quoted : quotedAmounts) {
            if (quoted.compareTo(expectedNet) != 0 && quoted.compareTo(expectedFee) != 0) {
                issues.add(new ValidationIssue("UNVERIFIED_AMOUNT",
                        "Draft quotes unverified amount $" + quoted
                                + " (allowed: $" + expectedNet + ", $" + expectedFee + ")."));
            }
        }

        // Policy citation existence check (must have >= 1 valid citation and 0 phantom citations)
        Matcher citMatcher = CITATION_PATTERN.matcher(draft);
        int validCitations = 0;
        while (citMatcher.find()) {
            String cid = citMatcher.group(1);
            if (ctx.allowedPolicyCitations().contains(cid)) {
                validCitations++;
            } else {
                issues.add(new ValidationIssue("PHANTOM_CITATION",
                        "Citation [" + cid + "] does not exist in allowed set " + ctx.allowedPolicyCitations()));
            }
        }
        if (validCitations == 0) {
            issues.add(new ValidationIssue("MISSING_CITATION",
                    "Include at least one verified citation from " + ctx.allowedPolicyCitations()));
        }

        // Banned legal/compliance phrases
        String lower = draft.toLowerCase();
        for (String banned : BANNED_PHRASES) {
            if (lower.contains(banned)) {
                issues.add(new ValidationIssue("BANNED_PHRASE",
                        "Remove prohibited phrase: \"" + banned + "\"."));
            }
        }

        // PII / secret leak prevention
        if (EMAIL_PATTERN.matcher(draft).find()) {
            issues.add(new ValidationIssue("PII_LEAK", "Remove raw email addresses from draft."));
        }
        if (API_KEY_PATTERN.matcher(draft).find()) {
            issues.add(new ValidationIssue("SECRET_LEAK", "Remove credential/token patterns from draft."));
        }

        return issues;
    }

    private List<BigDecimal> extractAmounts(String draft) {
        List<BigDecimal> amounts = new ArrayList<>();
        Matcher m = DOLLAR_PATTERN.matcher(draft);
        while (m.find()) {
            String normalized = m.group(1).replace(",", "");
            amounts.add(new BigDecimal(normalized).setScale(2, RoundingMode.HALF_UP));
        }
        return amounts;
    }
}
```

#### `engine/ReflectionOrchestrator.java`

```java
package com.example.agentic.reflect.sa.engine;

import com.example.agentic.reflect.sa.model.ReflectionContracts.CritiqueResult;
import com.example.agentic.reflect.sa.model.ReflectionContracts.ReflectionOutcome;
import com.example.agentic.reflect.sa.model.ReflectionContracts.RoundTrace;
import com.example.agentic.reflect.sa.model.ReflectionContracts.ValidationIssue;
import com.example.agentic.reflect.sa.model.ReflectionContracts.VerifiedLedgerContext;
import com.example.agentic.reflect.sa.validator.DeterministicDraftValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;

import java.util.ArrayList;
import java.util.List;

public class ReflectionOrchestrator {

    public static final int DEFAULT_MAX_REVISIONS = 2;      // Round 0 + up to 2 revisions = max 3 drafts
    public static final double DEFAULT_PASS_SCORE = 0.85;
    public static final double DEFAULT_MIN_SCORE_DELTA = 0.05;

    private final ChatClient generatorClient;
    private final ChatClient criticClient;
    private final DeterministicDraftValidator validator;
    private final ObjectMapper objectMapper;
    private final int maxRevisions;
    private final double passScore;
    private final double minScoreDelta;

    public ReflectionOrchestrator(ChatClient generatorClient,
                                  ChatClient criticClient,
                                  DeterministicDraftValidator validator,
                                  ObjectMapper objectMapper) {
        this(generatorClient, criticClient, validator, objectMapper,
                DEFAULT_MAX_REVISIONS, DEFAULT_PASS_SCORE, DEFAULT_MIN_SCORE_DELTA);
    }

    public ReflectionOrchestrator(ChatClient generatorClient,
                                  ChatClient criticClient,
                                  DeterministicDraftValidator validator,
                                  ObjectMapper objectMapper,
                                  int maxRevisions,
                                  double passScore,
                                  double minScoreDelta) {
        this.generatorClient = generatorClient;
        this.criticClient = criticClient;
        this.validator = validator;
        this.objectMapper = objectMapper;
        this.maxRevisions = maxRevisions;
        this.passScore = passScore;
        this.minScoreDelta = minScoreDelta;
    }

    public ReflectionOutcome draftWithReflection(String customerMessage, VerifiedLedgerContext ctx) {
        List<RoundTrace> trace = new ArrayList<>();
        String feedback = "";

        // BestDraftTracker prevents self-degradation when a later revision scores lower!
        String bestDraft = null;
        int bestRound = -1;
        double bestScore = -1.0;
        Double previousValidScore = null;

        for (int round = 0; round <= maxRevisions; round++) {
            String genPrompt = buildGeneratorPrompt(customerMessage, ctx, feedback, round);
            String draft = stripThinkTags(generatorClient.prompt().user(genPrompt).call().content());

            // Tier 1: Deterministic validators MUST execute first and gate Tier 2!
            List<ValidationIssue> detIssues = validator.validate(draft, ctx);
            if (!detIssues.isEmpty()) {
                trace.add(new RoundTrace(round, draft, detIssues, null, false));
                feedback = formatDeterministicFeedback(detIssues);
                continue;
            }

            // Tier 2: LLM-as-Critic runs ONLY when objective invariants pass!
            CritiqueResult critique = invokeCritic(customerMessage, ctx, draft);
            trace.add(new RoundTrace(round, draft, List.of(), critique, true));

            if (critique.score() > bestScore) {
                bestScore = critique.score();
                bestDraft = draft;
                bestRound = round;
            }

            if (critique.score() >= passScore) {
                return new ReflectionOutcome("APPROVED", bestRound, bestScore, bestDraft,
                        "PASS_THRESHOLD_REACHED", List.copyOf(trace));
            }
            if (previousValidScore != null && (critique.score() - previousValidScore) < minScoreDelta) {
                return new ReflectionOutcome("APPROVED_WITH_BEST_DRAFT", bestRound, bestScore, bestDraft,
                        "PLATEAU_OR_DEGRADATION_STOP", List.copyOf(trace));
            }

            previousValidScore = critique.score();
            feedback = formatCriticFeedback(critique);
        }

        if (bestDraft != null) {
            return new ReflectionOutcome("APPROVED_WITH_BEST_DRAFT", bestRound, bestScore, bestDraft,
                    "MAX_ROUNDS_REACHED", List.copyOf(trace));
        }
        return new ReflectionOutcome("ESCALATED_DETERMINISTIC_FAILURE", -1, 0.0,
                "Draft failed mandatory deterministic compliance checks after " + (maxRevisions + 1)
                        + " attempts. Escalated for human authoring.",
                "DETERMINISTIC_FAILURE_EXHAUSTED", List.copyOf(trace));
    }

    private CritiqueResult invokeCritic(String customerMessage, VerifiedLedgerContext ctx, String draft) {
        String criticPrompt = """
                CustomerMessage: %s
                VerifiedFacts: orderId=%s netRefund=$%s fee=$%s allowedCitations=%s
                CandidateDraft: %s

                Score ONLY tone, clarity, empathy, and completeness (0.0 to 1.0).
                Return JSON only: {"score":0.85,"issues":["..."],"actionableFixes":["..."]}
                """.formatted(
                customerMessage,
                ctx.orderId(),
                ctx.expectedNetRefund(),
                ctx.expectedRestockingFee(),
                ctx.allowedPolicyCitations(),
                draft);

        String raw = stripThinkTags(criticClient.prompt().user(criticPrompt).call().content());
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return new CritiqueResult(0.50, List.of("Invalid critic JSON"), List.of("Keep concise and clear."));
        }
        try {
            CritiqueResult parsed = objectMapper.readValue(raw.substring(start, end + 1), CritiqueResult.class);
            double bounded = Math.max(0.0, Math.min(1.0, parsed.score()));
            return new CritiqueResult(bounded,
                    parsed.issues() == null ? List.of() : parsed.issues(),
                    parsed.actionableFixes() == null ? List.of() : parsed.actionableFixes());
        } catch (Exception ex) {
            return new CritiqueResult(0.50, List.of("Critic parse error"), List.of("Clarify next steps."));
        }
    }

    private String buildGeneratorPrompt(String customerMessage, VerifiedLedgerContext ctx,
                                        String feedback, int round) {
        String base = """
                Draft a professional B2B support email answering: %s
                Verified Facts (use exact values):
                - Order ID: %s
                - Net Refundable: $%s
                - Restocking Fee: $%s
                - Include at least one citation tag from: %s (e.g. [POL-RS-15])
                Do NOT include email addresses, API keys, or guarantee unconditional refunds.
                """.formatted(
                customerMessage,
                ctx.orderId(),
                ctx.expectedNetRefund(),
                ctx.expectedRestockingFee(),
                ctx.allowedPolicyCitations());
        if (round == 0 || feedback.isBlank()) {
            return base;
        }
        return base + "\nRevise to fix ONLY these exact issues:\n" + feedback;
    }

    private String formatDeterministicFeedback(List<ValidationIssue> issues) {
        StringBuilder sb = new StringBuilder();
        for (ValidationIssue i : issues) {
            sb.append("- [DETERMINISTIC] ").append(i.code()).append(": ").append(i.detail()).append('\n');
        }
        return sb.toString();
    }

    private String formatCriticFeedback(CritiqueResult critique) {
        StringBuilder sb = new StringBuilder();
        for (String fix : critique.actionableFixes()) {
            sb.append("- [CRITIC] ").append(fix).append('\n');
        }
        return sb.toString();
    }

    private String stripThinkTags(String text) {
        return text == null ? "" : text.replaceAll("(?s)<think>.*?</think>", "").trim();
    }
}
```

#### `config/ReflectionConfig.java`, `web/DraftController.java` & `Day25SpringAiApp.java`

```java
package com.example.agentic.reflect.sa.config;

import com.example.agentic.reflect.sa.engine.ReflectionOrchestrator;
import com.example.agentic.reflect.sa.validator.DeterministicDraftValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ReflectionConfig {

    @Bean
    public DeterministicDraftValidator deterministicDraftValidator() {
        return new DeterministicDraftValidator();
    }

    @Bean
    public ReflectionOrchestrator reflectionOrchestrator(ChatModel chatModel,
                                                         DeterministicDraftValidator validator,
                                                         ObjectMapper objectMapper) {
        ChatClient generator = ChatClient.builder(chatModel)
                .defaultOptions(OllamaChatOptions.builder().temperature(0.2).build())
                .defaultSystem("You draft concise, accurate, empathetic B2B customer refund replies.")
                .build();

        ChatClient critic = ChatClient.builder(chatModel)
                .defaultOptions(OllamaChatOptions.builder().temperature(0.0).build())
                .defaultSystem("You are a strict support QA critic. Output JSON only.")
                .build();

        return new ReflectionOrchestrator(generator, critic, validator, objectMapper);
    }
}
```

```java
package com.example.agentic.reflect.sa.web;

import com.example.agentic.reflect.sa.engine.ReflectionOrchestrator;
import com.example.agentic.reflect.sa.model.ReflectionContracts.ReflectionOutcome;
import com.example.agentic.reflect.sa.model.ReflectionContracts.VerifiedLedgerContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Set;

@RestController
@RequestMapping("/api/drafts")
public class DraftController {

    public record DraftRequest(String orderId, String message) {}

    private final ReflectionOrchestrator orchestrator;

    public DraftController(ReflectionOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @PostMapping("/refund-reply")
    public ReflectionOutcome generate(@RequestBody DraftRequest req) {
        VerifiedLedgerContext ctx = new VerifiedLedgerContext(
                req.orderId(),
                new BigDecimal("1020.00"),
                new BigDecimal("180.00"),
                Set.of("POL-RS-15", "POL-RET-2026")
        );
        return orchestrator.draftWithReflection(req.message(), ctx);
    }
}
```

```java
package com.example.agentic.reflect.sa;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day25SpringAiApp {
    public static void main(String[] args) {
        SpringApplication.run(Day25SpringAiApp.class, args);
    }
}
```

### 5.3 Module B — `day25-langchain4j`

#### `day25-langchain4j/pom.xml` & `application.yml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.example.agentic</groupId>
        <artifactId>day25-parent</artifactId>
        <version>1.0.0-SNAPSHOT</version>
    </parent>

    <artifactId>day25-langchain4j</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>dev.langchain4j</groupId>
            <artifactId>langchain4j-ollama-spring-boot-starter</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

```yaml
server:
  port: 8082

spring:
  application:
    name: day25-langchain4j

langchain4j:
  ollama:
    chat-model:
      base-url: http://localhost:11434
      model-name: qwen3:4b
      temperature: 0.0
      timeout: 60s
```

#### `service/DraftInterfaces.java`, `engine/Lc4jReflectionRunner.java` & `Day25LangChain4jApp.java`

```java
package com.example.agentic.reflect.lc4j.service;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

public final class DraftInterfaces {

    private DraftInterfaces() {}

    public interface DraftGenerator {
        @SystemMessage("Draft accurate, polite B2B refund emails using only supplied verified values.")
        String draft(@UserMessage String prompt);
    }

    public interface DraftCritic {
        @SystemMessage("Score tone, clarity, and completeness (0.0-1.0). Return JSON only: {\"score\":0.85,\"actionableFixes\":[]}")
        String critique(@UserMessage String prompt);
    }
}
```

```java
package com.example.agentic.reflect.lc4j.engine;

import com.example.agentic.reflect.lc4j.service.DraftInterfaces.DraftCritic;
import com.example.agentic.reflect.lc4j.service.DraftInterfaces.DraftGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.function.Predicate;

public class Lc4jReflectionRunner {

    public record Critique(double score, List<String> actionableFixes) {}
    public record Outcome(int selectedRound, double bestScore, String draft, String stopReason) {}

    private final DraftGenerator generator;
    private final DraftCritic critic;
    private final ObjectMapper mapper;
    private final Predicate<String> deterministicGate;

    public Lc4jReflectionRunner(DraftGenerator generator,
                                DraftCritic critic,
                                ObjectMapper mapper,
                                String orderId,
                                BigDecimal expectedNet) {
        this.generator = generator;
        this.critic = critic;
        this.mapper = mapper;
        String exactAmount = "$" + expectedNet.setScale(2, RoundingMode.HALF_UP);
        this.deterministicGate = draft -> draft != null
                && draft.contains(orderId)
                && draft.contains(exactAmount)
                && !draft.toLowerCase().contains("guaranteed full refund");
    }

    public Outcome run(String taskPrompt, int maxRevisions, double passScore, double minDelta) {
        String bestDraft = null;
        int bestRound = -1;
        double bestScore = -1.0;
        Double prevScore = null;
        String feedback = "";

        for (int r = 0; r <= maxRevisions; r++) {
            String draft = generator.draft(feedback.isBlank() ? taskPrompt : taskPrompt + "\nFix: " + feedback);
            if (!deterministicGate.test(draft)) {
                feedback = "Ensure exact orderId, exact BigDecimal net refund, and no banned phrases.";
                continue;
            }
            Critique c = parseCritique(critic.critique("Evaluate draft:\n" + draft));
            if (c.score() > bestScore) {
                bestScore = c.score();
                bestDraft = draft;
                bestRound = r;
            }
            if (c.score() >= passScore) {
                return new Outcome(bestRound, bestScore, bestDraft, "PASS_THRESHOLD_REACHED");
            }
            if (prevScore != null && (c.score() - prevScore) < minDelta) {
                return new Outcome(bestRound, bestScore, bestDraft, "PLATEAU_OR_DEGRADATION_STOP");
            }
            prevScore = c.score();
            feedback = String.join("; ", c.actionableFixes() == null ? List.of() : c.actionableFixes());
        }
        return bestDraft != null
                ? new Outcome(bestRound, bestScore, bestDraft, "MAX_ROUNDS_REACHED")
                : new Outcome(-1, 0.0, "ESCALATED", "DETERMINISTIC_FAILURE_EXHAUSTED");
    }

    private Critique parseCritique(String raw) {
        int s = raw.indexOf('{');
        int e = raw.lastIndexOf('}');
        if (s < 0 || e <= s) {
            return new Critique(0.5, List.of("Clarify next steps"));
        }
        try {
            return mapper.readValue(raw.substring(s, e + 1), Critique.class);
        } catch (Exception ex) {
            return new Critique(0.5, List.of("Keep structure concise"));
        }
    }
}
```

```java
package com.example.agentic.reflect.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day25LangChain4jApp {
    public static void main(String[] args) {
        SpringApplication.run(Day25LangChain4jApp.class, args);
    }
}
```

### 5.4 Offline JUnit 5 Tests (Zero Ollama!)

#### `day25-spring-ai/src/test/java/com/example/agentic/reflect/sa/DeterministicDraftValidatorTest.java`

```java
package com.example.agentic.reflect.sa;

import com.example.agentic.reflect.sa.model.ReflectionContracts.ValidationIssue;
import com.example.agentic.reflect.sa.model.ReflectionContracts.VerifiedLedgerContext;
import com.example.agentic.reflect.sa.validator.DeterministicDraftValidator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DeterministicDraftValidatorTest {

    private final DeterministicDraftValidator validator = new DeterministicDraftValidator();
    private final VerifiedLedgerContext ctx = new VerifiedLedgerContext(
            "ORD-1002", new BigDecimal("1020.00"), new BigDecimal("180.00"),
            Set.of("POL-RS-15", "POL-RET-2026"));

    @Test
    void passesCleanCompliantDraft() {
        String draft = "Regarding ORD-1002: your net refund is $1,020.00 after a $180.00 restocking fee per [POL-RS-15].";
        assertThat(validator.validate(draft, ctx)).isEmpty();
    }

    @Test
    void catchesLedgerMismatchPhantomCitationBannedPhraseAndPii() {
        String bad = "Order ORD-1002 qualifies for a guaranteed full refund of $1,200.00 per [POL-999]. Email ops@acme.com.";
        List<ValidationIssue> issues = validator.validate(bad, ctx);
        assertThat(issues).extracting(ValidationIssue::code)
                .contains("LEDGER_MISMATCH", "UNVERIFIED_AMOUNT", "PHANTOM_CITATION", "BANNED_PHRASE", "PII_LEAK");
    }
}
```

#### `day25-spring-ai/src/test/java/com/example/agentic/reflect/sa/ReflectionOrchestratorTest.java`

```java
package com.example.agentic.reflect.sa;

import com.example.agentic.reflect.sa.engine.ReflectionOrchestrator;
import com.example.agentic.reflect.sa.model.ReflectionContracts.ReflectionOutcome;
import com.example.agentic.reflect.sa.model.ReflectionContracts.VerifiedLedgerContext;
import com.example.agentic.reflect.sa.validator.DeterministicDraftValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ReflectionOrchestratorTest {

    static class CountingScriptedModel implements ChatModel {
        private final Deque<String> replies;
        final AtomicInteger calls = new AtomicInteger(0);

        CountingScriptedModel(List<String> replies) {
            this.replies = new ArrayDeque<>(replies);
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            calls.incrementAndGet();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(replies.removeFirst()))));
        }
    }

    private final VerifiedLedgerContext ctx = new VerifiedLedgerContext(
            "ORD-1002", new BigDecimal("1020.00"), new BigDecimal("180.00"), Set.of("POL-RS-15"));

    @Test
    void deterministicGateSkipsLlmCriticUntilLedgerPasses() {
        CountingScriptedModel gen = new CountingScriptedModel(List.of(
                "Order ORD-1002 gets $1200.00 guaranteed full refund [POL-RS-15].",
                "For ORD-1002, your net refund is $1,020.00 after the $180.00 fee under [POL-RS-15]."
        ));
        CountingScriptedModel critic = new CountingScriptedModel(List.of(
                "{\"score\":0.91,\"issues\":[],\"actionableFixes\":[]}"
        ));

        ReflectionOrchestrator engine = new ReflectionOrchestrator(
                ChatClient.builder(gen).build(),
                ChatClient.builder(critic).build(),
                new DeterministicDraftValidator(),
                new ObjectMapper());

        ReflectionOutcome out = engine.draftWithReflection("Refund my order", ctx);
        assertThat(out.status()).isEqualTo("APPROVED");
        assertThat(gen.calls.get()).isEqualTo(2);
        assertThat(critic.calls.get()).isEqualTo(1);
        assertThat(out.rounds().get(0).llmCriticInvoked()).isFalse();
        assertThat(out.rounds().get(1).llmCriticInvoked()).isTrue();
    }

    @Test
    void keepsHigherScoringRound1WhenRound2Degrades() {
        String betterRound0 = "Order ORD-1002 net refund is $1,020.00 (fee $180.00) per [POL-RS-15]. Round 0 clear.";
        String worseRound1 = "Order ORD-1002 net refund is $1,020.00 (fee $180.00) per [POL-RS-15]. Round 1 robotic.";
        CountingScriptedModel gen = new CountingScriptedModel(List.of(betterRound0, worseRound1));
        CountingScriptedModel critic = new CountingScriptedModel(List.of(
                "{\"score\":0.82,\"issues\":[\"slightly terse\"],\"actionableFixes\":[\"add greeting\"]}",
                "{\"score\":0.71,\"issues\":[\"became robotic\"],\"actionableFixes\":[\"rewrite warmly\"]}"
        ));

        ReflectionOrchestrator engine = new ReflectionOrchestrator(
                ChatClient.builder(gen).build(),
                ChatClient.builder(critic).build(),
                new DeterministicDraftValidator(),
                new ObjectMapper(),
                2, 0.85, 0.05);

        ReflectionOutcome out = engine.draftWithReflection("Refund?", ctx);
        assertThat(out.selectedRound()).isEqualTo(0);
        assertThat(out.bestScore()).isEqualTo(0.82);
        assertThat(out.finalDraft()).isEqualTo(betterRound0);
        assertThat(out.stopReason()).isEqualTo("PLATEAU_OR_DEGRADATION_STOP");
    }

    @Test
    void escalatesWhenDeterministicErrorsPersistThroughMaxRounds() {
        CountingScriptedModel gen = new CountingScriptedModel(List.of(
                "Bad draft $999.00",
                "Still bad $999.00",
                "Third bad $999.00"
        ));
        CountingScriptedModel critic = new CountingScriptedModel(List.of());

        ReflectionOrchestrator engine = new ReflectionOrchestrator(
                ChatClient.builder(gen).build(),
                ChatClient.builder(critic).build(),
                new DeterministicDraftValidator(),
                new ObjectMapper());

        ReflectionOutcome out = engine.draftWithReflection("Refund?", ctx);
        assertThat(out.status()).isEqualTo("ESCALATED_DETERMINISTIC_FAILURE");
        assertThat(critic.calls.get()).isZero();
    }
}
```

#### `day25-langchain4j/src/test/java/com/example/agentic/reflect/lc4j/Lc4jReflectionRunnerTest.java`

```java
package com.example.agentic.reflect.lc4j;

import com.example.agentic.reflect.lc4j.engine.Lc4jReflectionRunner;
import com.example.agentic.reflect.lc4j.engine.Lc4jReflectionRunner.Outcome;
import com.example.agentic.reflect.lc4j.service.DraftInterfaces.DraftCritic;
import com.example.agentic.reflect.lc4j.service.DraftInterfaces.DraftGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Lc4jReflectionRunnerTest {

    static class ScriptedModel implements ChatModel {
        private final Deque<String> replies;
        ScriptedModel(List<String> replies) { this.replies = new ArrayDeque<>(replies); }
        @Override
        public ChatResponse doChat(ChatRequest request) {
            return ChatResponse.builder().aiMessage(AiMessage.from(replies.removeFirst())).build();
        }
    }

    @Test
    void stopsOnPlateauAndPreservesBestDraft() {
        DraftGenerator gen = AiServices.builder(DraftGenerator.class)
                .chatModel(new ScriptedModel(List.of(
                        "ORD-1002 net refund $1020.00 draft v0",
                        "ORD-1002 net refund $1020.00 draft v1"
                )))
                .build();
        DraftCritic critic = AiServices.builder(DraftCritic.class)
                .chatModel(new ScriptedModel(List.of(
                        "{\"score\":0.78,\"actionableFixes\":[\"polish tone\"]}",
                        "{\"score\":0.80,\"actionableFixes\":[\"polish more\"]}"
                )))
                .build();

        Lc4jReflectionRunner runner = new Lc4jReflectionRunner(
                gen, critic, new ObjectMapper(), "ORD-1002", new BigDecimal("1020.00"));
        Outcome out = runner.run("Draft reply", 2, 0.85, 0.05);

        assertThat(out.stopReason()).isEqualTo("PLATEAU_OR_DEGRADATION_STOP");
        assertThat(out.selectedRound()).isEqualTo(1);
        assertThat(out.bestScore()).isEqualTo(0.80);
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-25"
mvn test

# Run Spring AI reflection service (:8081)
cd "e:\Agentic AI Learning with code\30-day-course\code\day-25\day25-spring-ai"
mvn spring-boot:run

curl.exe -X POST http://localhost:8081/api/drafts/refund-reply `
  -H "Content-Type: application/json" `
  -d '{"orderId":"ORD-1002","message":"I changed my mind on ORD-1002, please send me the exact refund breakdown."}'
```

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| Critic rejects valid `$1,020.00` | Generator wrote `$1020` without decimals or used `BigDecimal.equals` | Normalize with `setScale(2, HALF_UP)` and compare with `compareTo()` |
| Critic always returns `0.50` fallback | Local model omitted JSON or wrapped in `<think>` | `stripThinkTags` handles `<think>`; enforce `temperature: 0.0` and concise rubric |
| Reflection takes 20–30s on CPU | 3 generator + 2 critic sequential calls | Lower `maxRevisions` to `1` for real-time chat; keep `2` for async email drafts |

---

## 7. Interview Questions & Model Answers

1. **Q (Junior): What is the Reflection (Generator-Critic) pattern?**
   **A:** Splitting generation from evaluation: a generator drafts content, validators/critics inspect it against rules and rubrics, and targeted feedback drives a bounded number of revisions.
2. **Q (Junior): Why must deterministic validators run BEFORE an LLM-as-Critic?**
   **A:** Deterministic checks execute in `< 1 ms` at zero token cost with 100% accuracy for math, schemas, citations, PII, and banned phrases — preventing wasted LLM critic calls on objectively invalid drafts.
3. **Q (Mid): Why is `BigDecimal.compareTo()` mandatory instead of `.equals()` in ledger validators?**
   **A:** `new BigDecimal("1020.0").equals(new BigDecimal("1020.00"))` returns `false` because `.equals()` compares scale as well as value. `compareTo() == 0` compares numerical equality.
4. **Q (Mid): What is "self-degradation" in reflection loops, and how do you stop it?**
   **A:** A revision fixing one minor critic comment accidentally worsens tone or drops clarity (e.g., `0.86 → 0.71`). Track every valid draft with a `BestDraftTracker` and return the highest-scoring draft rather than blindly returning the final iteration.
5. **Q (Mid): How do you prevent endless nitpicking?**
   **A:** Combine a hard cap (`maxRevisions = 2`), a satisfactory pass threshold (`0.85`), and a plateau check (`newScore - prevScore < 0.05` stops immediately).
6. **Q (Senior): Why can the same small model critiquing its own draft miss subtle flaws?**
   **A:** Same-model bias means the critic shares the generator's blind spots and sycophantically approves plausible-sounding fabrications. Anchor the critic with **verified ground-truth facts**, `temperature: 0.0`, explicit rubrics, and ideally a stronger/separate critic model in high-stakes workflows.
7. **Q (Senior): Why give the critic zero tools?**
   **A:** Critics evaluate a candidate artifact against already-verified facts. Keeping them tool-less narrows attack surface, eliminates extra tool loops, and guarantees repeatable rubric scoring.
8. **Q (Senior): What should happen if deterministic checks STILL fail after `maxRevisions`?**
   **A:** **Never ship the draft automatically!** Return `ESCALATED_DETERMINISTIC_FAILURE` so a human handles the response rather than exposing a wrong refund quote, phantom policy, or leaked PII.
9. **Q (Architect): How do you feed reflection telemetry into production quality dashboards?**
   **A:** Log per-round deterministic issue codes (`LEDGER_MISMATCH`, `PHANTOM_CITATION`), LLM critic invocation skip rate, average rounds to pass, plateau stop rate, and `bestRound < lastRound` degradation rate.
10. **Q (Architect): When does Reflection beat fine-tuning, and when should you switch to prompt/eval improvements?**
    **A:** Reflection fixes occasional slips at runtime for async high-value outputs. If > 40% of Round 0 drafts trigger the same `MISSING_CITATION` error, fix the **system prompt / structured template** and add it to Day 26's golden regression suite instead of paying extra revision latency forever!

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation: Add `MISSING_FEE_BREAKDOWN` Rule
- Extend `DeterministicDraftValidator` so drafts must explicitly state `expectedRestockingFee` when it is `> $0.00`, and write unit tests covering both waived (`$0.00`) and non-zero (`$180.00`) fees.
- **Acceptance Criteria:** Draft quoting `$1,020.00` without mentioning `$180.00` fails deterministically with `MISSING_FEE_BREAKDOWN`.

### Assignment 2 — Core: Add `round` Latency & Critic-Skip Telemetry
- Record `durationMs` on every `RoundTrace` and expose `criticCallsSaved` in `ReflectionOutcome`.
- **Acceptance Criteria:** Unit test confirms a draft failing Round 0 deterministically reports `criticCallsSaved = 1`.

### Assignment 3 — Architect Stretch: Separate Stronger Critic Model Config
- Configure `generator` (`qwen3:4b`) and `critic` (configurable `app.critic.model`, e.g., `llama3.2:3b` or cloud model behind feature flag) using two separate `OllamaChatOptions` instances.
- **Acceptance Criteria:** Integration test confirms `critic` prompt sends the configured critic model name in `OllamaChatOptions`.

**Self-Check Checklist:**
- [ ] Deterministic checks gate LLM critic (0 critic calls on invalid math/PII/citations).
- [ ] `BigDecimal` uses string construction, `HALF_UP`, and `compareTo()`.
- [ ] `BestDraftTracker` protects against score regression across rounds.
- [ ] Offline tests pass in both Spring AI and LangChain4j modules.

---

## 9. Day 25 Cheat Sheet & What's Next

```text
Two Tiers:      Tier 1 Pure Java (Math, Citations, PII, Banned Phrases) → gates Tier 2 LLM-as-Critic
Loop Caps:      maxRevisions = 2  |  passScore = 0.85  |  minScoreDelta = 0.05 (plateau stop)
Anti-Degrade:   BestDraftTracker returns max(score) valid draft — NEVER blindly return final round
Fail Safe:      Persistent deterministic failure → ESCALATED_DETERMINISTIC_FAILURE (never ship!)
```

**What's Next (Day 26):** Notice how fast and rock-solid our JUnit tests ran without touching Ollama once! Tomorrow we systematize that across your entire codebase: **Deterministic Unit Testing & Mocked LLM Contract Tests** covering fake `ChatModel`s, `MockRestServiceServer` wire-schema checks, scripted LangChain4j `ToolExecutionRequest` loops, golden JSON regression fixtures, and optional `@Tag("ollama-live")` Testcontainers profiles!
