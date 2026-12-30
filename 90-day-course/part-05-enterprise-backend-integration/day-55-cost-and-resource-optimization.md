# Day 55 — Cost and Resource Optimization: Context Reduction, Model Routing, and Batching

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 55 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Maven |
| **Deliverable** | `PromptContextReducer`, sensitivity-aware `ModelRouter` (deterministic / local `qwen3:4b` / hosted tiers — never routing sensitive data externally without explicit approval!), `BatchPromptGrouper`, and cost estimator with local vs hosted comparison table |
| **Navigation** | [← Prev: Day 54](./day-54-performance.md) · [Index](../README.md) · [Next: Day 56 →](./day-56-enterprise-project.md) |

---

## 1. Concept

Sending every user message to the largest frontier model with 10,000 tokens of raw context burns budgets quickly — and often breaks data-residency rules. Enterprise AI teams cut inference spend **60–90%** without hurting quality by stacking five deterministic levers:

1. **Deterministic first (`$0`):** Never call an LLM for exact SKU lookups, GST math, status checks, or regex classification.
2. **Prompt / context reduction:** Deduplicate boilerplate, trim excess whitespace, and cap RAG context to the top-K relevant chunks within a tight token budget.
3. **Model routing (`ModelRouter`):** Route by **(a) task type** AND **(b) data sensitivity**. Simple summaries and classifications stay on local **`qwen3:4b`**. Complex reasoning can escalate to a hosted model **only if** data sensitivity permits — **never route `CONFIDENTIAL` or `RESTRICTED` data externally without explicit approval!**
4. **Caching (Day 48):** Cache tenant-scoped, version-pinned FAQ answers so repeated questions cost 0 extra tokens.
5. **Batching:** Group multiple small independent classification items into one prompt so the shared system instruction is paid once instead of `N` times.

**Hinglish intuition:** *Har kaam ke liye luxury flight lena bewakoofi hai. Pass ki dukaan (exact DB lookup) ke liye paidal jao (`DETERMINISTIC` — ₹0). Daily office commute (short summary / classification) ke liye local metro (`qwen3:4b`) use karo. Sirf rare complex trip (multi-document reasoning) pe expensive hosted model lo — aur ek strict rule: **confidential company data kabhi bina explicit approval ke bahar (external API) mat bhejo!***

---

## 2. Internals (Under the Hood)

1. **Policy-first routing order:** `ModelRouter` checks `TaskType.EXACT_LOOKUP` first (zero model call), then enforces the **data-sensitivity guardrail** *before* evaluating complexity. Even if a caller asks for `COMPLEX_REASONING`, `RESTRICTED` data can **never** leave the private network, and `CONFIDENTIAL` data stays on local `qwen3:4b` unless `externalApprovalGranted == true`.
2. **System prompt amortization via batching:** If a 200-token system prompt classifies 1 ticket at a time, 10 tickets cost `10 × 200 = 2,000` system tokens. Batching 5 tickets per call drops system-prompt overhead to `2 × 200 = 400` tokens (an **80% reduction** in repeated prompt tokens).
3. **Illustrative local vs hosted economics:** Always verify current vendor pricing before finalizing budgets — prices change frequently. Local `qwen3:4b` removes per-token vendor bills and keeps sensitive data on-premise, while costing hardware RAM/electricity and lower throughput on CPU laptops.

| Tier | Example Runtime | Illustrative Input / Output Cost (per 1M tokens) | Best Fit | External Data Exposure |
| :--- | :--- | :--- | :--- | :--- |
| `DETERMINISTIC` | Pure Java + PostgreSQL | `\$0.00` / `\$0.00` | Prices, stock, math, exact FAQ IDs | None |
| `LOCAL_OLLAMA` | Self-hosted `qwen3:4b` | `\$0.00` vendor API (infra/power amortized) | Short summaries, ticket tagging, sensitive docs | None (on-prem / VPC) |
| `HOSTED_STANDARD` | Mid-tier hosted API (example) | `~\$0.15–\$0.60` / `~\$0.60–\$2.40` (verify current vendor rate) | Public/approved complex drafts | External API |
| `HOSTED_PREMIUM` | Flagship hosted API (example) | `~\$2.50–\$5.00` / `~\$10.00–\$25.00` (verify current vendor rate) | Rare hard multi-step reasoning | External API |

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Req["RoutingRequest (taskType, sensitivity, approval, chunks)"] --> Red["PromptContextReducer (Dedup + Budget Trim)"]
    Red --> Router["ModelRouter"]
    Router -->|"EXACT_LOOKUP"| Det["DETERMINISTIC (Java / DB, $0)"]
    Router -->|"RESTRICTED or Unapproved CONFIDENTIAL"| Local["LOCAL_OLLAMA (qwen3:4b)"]
    Router -->|"SIMPLE TASK"| Local
    Router -->|"COMPLEX + Allowed External"| Hosted["HOSTED_STANDARD / HOSTED_PREMIUM"]
    Det --> Est["CostEstimator + Audit Decision"]
    Local --> Est
    Hosted --> Est
```

### Package Tree Diff (`com.example.agentic.cost`)

```text
src/main/java/com/example/agentic/cost/
├── model/
│   ├── TaskType.java
│   ├── DataSensitivity.java
│   ├── ModelTier.java
│   ├── RoutingRequest.java
│   └── RoutingDecision.java
├── service/
│   ├── PromptContextReducer.java
│   ├── CostEstimator.java
│   ├── ModelRouter.java
│   └── BatchPromptGrouper.java
└── api/
    └── CostRoutingController.java
```

---

## 4. Dependencies & Configuration

Uses the base Spring Boot `3.5.16` starter (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-test`).

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-cost-optimization

app:
  cost:
    local-model-id: ${OLLAMA_MODEL:qwen3:4b}
    hosted-standard-model-id: ${HOSTED_STANDARD_MODEL:hosted-standard-tier}
    hosted-premium-model-id: ${HOSTED_PREMIUM_MODEL:hosted-premium-tier}
    max-context-chars: 1800
    batch-size: 5
    local-fallback-enabled: true
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Domain Enums & Records

```java
package com.example.agentic.cost.model;

public enum TaskType {
    EXACT_LOOKUP,
    CLASSIFY_TICKET,
    SUMMARIZE_SHORT,
    COMPLEX_REASONING
}
```

```java
package com.example.agentic.cost.model;

public enum DataSensitivity {
    PUBLIC,
    INTERNAL,
    CONFIDENTIAL,
    RESTRICTED
}
```

```java
package com.example.agentic.cost.model;

public enum ModelTier {
    DETERMINISTIC,
    LOCAL_OLLAMA,
    HOSTED_STANDARD,
    HOSTED_PREMIUM
}
```

```java
package com.example.agentic.cost.model;

import jakarta.validation.constraints.NotNull;
import java.util.List;

public record RoutingRequest(
        @NotNull TaskType taskType,
        @NotNull DataSensitivity sensitivity,
        boolean externalApprovalGranted,
        boolean requireHighAccuracy,
        List<String> contextChunks,
        int expectedCompletionTokens
) {
}
```

```java
package com.example.agentic.cost.model;

public record RoutingDecision(
        ModelTier tier,
        String modelId,
        boolean routedExternally,
        String reason,
        String reducedContext,
        int estimatedInputTokens,
        int estimatedOutputTokens,
        double estimatedCostUsd
) {
}
```

### `service/PromptContextReducer.java`

```java
package com.example.agentic.cost.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PromptContextReducer {

    private final int maxContextChars;

    public PromptContextReducer(@Value("${app.cost.max-context-chars:1800}") int maxContextChars) {
        this.maxContextChars = maxContextChars;
    }

    /**
     * Normalizes whitespace, removes duplicate chunks, and truncates cleanly
     * inside maxContextChars to eliminate wasted input tokens.
     */
    public String reduce(List<String> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return "";
        }
        Set<String> uniqueNormalized = new LinkedHashSet<>();
        for (String chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            String collapsed = chunk.replaceAll("\\s+", " ").trim();
            if (!collapsed.isEmpty()) {
                uniqueNormalized.add(collapsed);
            }
        }

        StringBuilder builder = new StringBuilder();
        for (String item : uniqueNormalized) {
            if (builder.length() >= maxContextChars) {
                break;
            }
            int remaining = maxContextChars - builder.length();
            if (builder.length() > 0) {
                if (remaining <= 1) {
                    break;
                }
                builder.append('\n');
                remaining--;
            }
            if (item.length() <= remaining) {
                builder.append(item);
            } else {
                builder.append(item, 0, remaining);
                break;
            }
        }
        return builder.toString();
    }

    public int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return (int) Math.ceil(text.length() / 3.5);
    }
}
```

### `service/CostEstimator.java`

```java
package com.example.agentic.cost.service;

import com.example.agentic.cost.model.ModelTier;
import org.springframework.stereotype.Component;

@Component
public class CostEstimator {

    // Illustrative vendor rates per 1M tokens — verify current provider pricing before budgeting.
    public double estimateUsd(ModelTier tier, int inputTokens, int outputTokens) {
        return switch (tier) {
            case DETERMINISTIC, LOCAL_OLLAMA -> 0.0;
            case HOSTED_STANDARD -> roundSix((inputTokens * 0.30 + outputTokens * 1.20) / 1_000_000.0);
            case HOSTED_PREMIUM -> roundSix((inputTokens * 3.00 + outputTokens * 15.00) / 1_000_000.0);
        };
    }

    private double roundSix(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }
}
```

### `service/ModelRouter.java`

```java
package com.example.agentic.cost.service;

import com.example.agentic.cost.model.DataSensitivity;
import com.example.agentic.cost.model.ModelTier;
import com.example.agentic.cost.model.RoutingDecision;
import com.example.agentic.cost.model.RoutingRequest;
import com.example.agentic.cost.model.TaskType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ModelRouter {

    private final PromptContextReducer contextReducer;
    private final CostEstimator costEstimator;
    private final String localModelId;
    private final String hostedStandardModelId;
    private final String hostedPremiumModelId;
    private final boolean localFallbackEnabled;

    public ModelRouter(
            PromptContextReducer contextReducer,
            CostEstimator costEstimator,
            @Value("${app.cost.local-model-id:qwen3:4b}") String localModelId,
            @Value("${app.cost.hosted-standard-model-id:hosted-standard-tier}") String hostedStandardModelId,
            @Value("${app.cost.hosted-premium-model-id:hosted-premium-tier}") String hostedPremiumModelId,
            @Value("${app.cost.local-fallback-enabled:true}") boolean localFallbackEnabled
    ) {
        this.contextReducer = contextReducer;
        this.costEstimator = costEstimator;
        this.localModelId = localModelId;
        this.hostedStandardModelId = hostedStandardModelId;
        this.hostedPremiumModelId = hostedPremiumModelId;
        this.localFallbackEnabled = localFallbackEnabled;
    }

    public RoutingDecision route(RoutingRequest request) {
        String reduced = contextReducer.reduce(request.contextChunks());
        int inputTokens = contextReducer.estimateTokens(reduced);
        int outputTokens = Math.max(0, request.expectedCompletionTokens());

        // 1. Deterministic lookup always wins ($0, zero hallucination)
        if (request.taskType() == TaskType.EXACT_LOOKUP) {
            return build(ModelTier.DETERMINISTIC, "java-deterministic", false,
                    "Exact lookup handled without an LLM.", reduced, 0, 0);
        }

        // 2. Hard data-sensitivity guardrail: RESTRICTED NEVER leaves local boundary
        if (request.sensitivity() == DataSensitivity.RESTRICTED) {
            if (!localFallbackEnabled) {
                throw new SecurityException("RESTRICTED data cannot route externally and local model is disabled");
            }
            return build(ModelTier.LOCAL_OLLAMA, localModelId, false,
                    "RESTRICTED data pinned to local model.", reduced, inputTokens, outputTokens);
        }

        // 3. CONFIDENTIAL data stays local unless explicit external approval is granted
        if (request.sensitivity() == DataSensitivity.CONFIDENTIAL && !request.externalApprovalGranted()) {
            if (!localFallbackEnabled) {
                throw new SecurityException("External routing blocked: CONFIDENTIAL data lacks explicit approval");
            }
            return build(ModelTier.LOCAL_OLLAMA, localModelId, false,
                    "CONFIDENTIAL data kept local (no external approval).", reduced, inputTokens, outputTokens);
        }

        // 4. Lightweight tasks default to zero-vendor-cost local qwen3:4b
        if (request.taskType() == TaskType.CLASSIFY_TICKET
                || request.taskType() == TaskType.SUMMARIZE_SHORT) {
            return build(ModelTier.LOCAL_OLLAMA, localModelId, false,
                    "Routine task served efficiently by local model.", reduced, inputTokens, outputTokens);
        }

        // 5. Complex reasoning allowed externally only after passing sensitivity checks
        if (request.requireHighAccuracy()) {
            return build(ModelTier.HOSTED_PREMIUM, hostedPremiumModelId, true,
                    "High-accuracy complex reasoning on approved data.", reduced, inputTokens, outputTokens);
        }
        return build(ModelTier.HOSTED_STANDARD, hostedStandardModelId, true,
                "Standard complex reasoning on approved data.", reduced, inputTokens, outputTokens);
    }

    private RoutingDecision build(
            ModelTier tier,
            String modelId,
            boolean external,
            String reason,
            String reducedContext,
            int inputTokens,
            int outputTokens
    ) {
        double cost = costEstimator.estimateUsd(tier, inputTokens, outputTokens);
        return new RoutingDecision(tier, modelId, external, reason, reducedContext, inputTokens, outputTokens, cost);
    }
}
```

### `service/BatchPromptGrouper.java`

```java
package com.example.agentic.cost.service;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BatchPromptGrouper {

    private final int batchSize;

    public BatchPromptGrouper(@Value("${app.cost.batch-size:5}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        this.batchSize = batchSize;
    }

    public List<List<String>> partition(List<String> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<List<String>> batches = new ArrayList<>();
        for (int i = 0; i < items.size(); i += batchSize) {
            batches.add(List.copyOf(items.subList(i, Math.min(i + batchSize, items.size()))));
        }
        return batches;
    }

    public int estimatedSystemTokensSaved(int itemCount, int systemPromptTokens) {
        if (itemCount <= 1 || systemPromptTokens <= 0) {
            return 0;
        }
        int singleCallTotal = itemCount * systemPromptTokens;
        int batchCount = (int) Math.ceil((double) itemCount / batchSize);
        return singleCallTotal - (batchCount * systemPromptTokens);
    }
}
```

### `api/CostRoutingController.java`

```java
package com.example.agentic.cost.api;

import com.example.agentic.cost.model.RoutingDecision;
import com.example.agentic.cost.model.RoutingRequest;
import com.example.agentic.cost.service.ModelRouter;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/cost")
public class CostRoutingController {

    private final ModelRouter modelRouter;

    public CostRoutingController(ModelRouter modelRouter) {
        this.modelRouter = modelRouter;
    }

    @PostMapping("/route")
    public RoutingDecision route(@Valid @RequestBody RoutingRequest request) {
        return modelRouter.route(request);
    }
}
```

---

## 6. Windows Commands (PowerShell)

```powershell
# Route CONFIDENTIAL complex request WITHOUT external approval (must stay LOCAL_OLLAMA)
curl.exe -s -X POST "http://localhost:8080/api/v1/cost/route" -H "Content-Type: application/json" -d "{\"taskType\":\"COMPLEX_REASONING\",\"sensitivity\":\"CONFIDENTIAL\",\"externalApprovalGranted\":false,\"requireHighAccuracy\":true,\"contextChunks\":[\"Vendor discount is 8%\",\"Vendor discount is 8%\",\"Apply on orders over 100 units\"],\"expectedCompletionTokens\":200}"

# Route exact lookup (must pick DETERMINISTIC at $0)
curl.exe -s -X POST "http://localhost:8080/api/v1/cost/route" -H "Content-Type: application/json" -d "{\"taskType\":\"EXACT_LOOKUP\",\"sensitivity\":\"INTERNAL\",\"externalApprovalGranted\":false,\"requireHighAccuracy\":false,\"contextChunks\":[\"SKU-OIL-1L\"],\"expectedCompletionTokens\":20}"
```

---

## 7. Expected Output

```json
{
  "tier": "LOCAL_OLLAMA",
  "modelId": "qwen3:4b",
  "routedExternally": false,
  "reason": "CONFIDENTIAL data kept local (no external approval).",
  "reducedContext": "Vendor discount is 8%\nApply on orders over 100 units",
  "estimatedInputTokens": 15,
  "estimatedOutputTokens": 200,
  "estimatedCostUsd": 0.0
}
```

```json
{
  "tier": "DETERMINISTIC",
  "modelId": "java-deterministic",
  "routedExternally": false,
  "reason": "Exact lookup handled without an LLM.",
  "reducedContext": "SKU-OIL-1L",
  "estimatedInputTokens": 0,
  "estimatedOutputTokens": 0,
  "estimatedCostUsd": 0.0
}
```

---

## 8. Tests

### `CostOptimizationTest.java`

```java
package com.example.agentic.cost.service;

import com.example.agentic.cost.model.DataSensitivity;
import com.example.agentic.cost.model.ModelTier;
import com.example.agentic.cost.model.RoutingDecision;
import com.example.agentic.cost.model.RoutingRequest;
import com.example.agentic.cost.model.TaskType;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CostOptimizationTest {

    private final PromptContextReducer reducer = new PromptContextReducer(80);
    private final CostEstimator estimator = new CostEstimator();
    private final ModelRouter router = new ModelRouter(
            reducer, estimator, "qwen3:4b", "hosted-standard-tier", "hosted-premium-tier", true);

    @Test
    void exactLookupRoutesDeterministicallyAtZeroCost() {
        RoutingDecision decision = router.route(new RoutingRequest(
                TaskType.EXACT_LOOKUP, DataSensitivity.INTERNAL, false, false, List.of("SKU-OIL-1L"), 20));

        assertThat(decision.tier()).isEqualTo(ModelTier.DETERMINISTIC);
        assertThat(decision.routedExternally()).isFalse();
        assertThat(decision.estimatedCostUsd()).isEqualTo(0.0);
    }

    @Test
    void confidentialDataWithoutApprovalNeverRoutesExternally() {
        RoutingDecision decision = router.route(new RoutingRequest(
                TaskType.COMPLEX_REASONING, DataSensitivity.CONFIDENTIAL, false, true,
                List.of("Private margin table"), 200));

        assertThat(decision.tier()).isEqualTo(ModelTier.LOCAL_OLLAMA);
        assertThat(decision.routedExternally()).isFalse();
    }

    @Test
    void restrictedDataNeverRoutesExternallyEvenIfApprovalFlagIsTrue() {
        RoutingDecision decision = router.route(new RoutingRequest(
                TaskType.COMPLEX_REASONING, DataSensitivity.RESTRICTED, true, true,
                List.of("Tax identifier"), 200));

        assertThat(decision.tier()).isEqualTo(ModelTier.LOCAL_OLLAMA);
        assertThat(decision.routedExternally()).isFalse();
    }

    @Test
    void throwsWhenConfidentialDataHasNoApprovalAndLocalModelDisabled() {
        ModelRouter noLocalRouter = new ModelRouter(
                reducer, estimator, "qwen3:4b", "hosted-standard-tier", "hosted-premium-tier", false);

        assertThatThrownBy(() -> noLocalRouter.route(new RoutingRequest(
                TaskType.COMPLEX_REASONING, DataSensitivity.CONFIDENTIAL, false, false,
                List.of("Secret contract"), 100)))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("lacks explicit approval");
    }

    @Test
    void approvedComplexPublicTaskRoutesToHostedTierWithNonZeroEstimate() {
        RoutingDecision decision = router.route(new RoutingRequest(
                TaskType.COMPLEX_REASONING, DataSensitivity.PUBLIC, true, true,
                List.of("Public annual catalog summary"), 500));

        assertThat(decision.tier()).isEqualTo(ModelTier.HOSTED_PREMIUM);
        assertThat(decision.routedExternally()).isTrue();
        assertThat(decision.estimatedCostUsd()).isGreaterThan(0.0);
    }

    @Test
    void reducerDeduplicatesAndTrimsAndBatchGrouperSavesSystemTokens() {
        String reduced = reducer.reduce(List.of("  Discount   8%  ", "Discount 8%", "Valid till March 31"));
        assertThat(reduced).isEqualTo("Discount 8%\nValid till March 31");
        assertThat(reduced.length()).isLessThanOrEqualTo(80);

        BatchPromptGrouper grouper = new BatchPromptGrouper(5);
        assertThat(grouper.partition(List.of("a", "b", "c", "d", "e", "f", "g"))).hasSize(2);
        assertThat(grouper.estimatedSystemTokensSaved(10, 200)).isEqualTo(1600);
    }
}
```

---

## 9. Common Errors & Debugging

1. **Routing by task complexity *before* sensitivity:**  
   Checking `if (COMPLEX_REASONING)` first accidentally ships `RESTRICTED` payroll or tax data to external APIs. Always evaluate sensitivity guardrails before tier escalation.
2. **Sending duplicate retrieved chunks to the LLM:**  
   Overlapping hybrid searches often return identical paragraphs. Deduplicating in `PromptContextReducer` cuts tokens immediately with zero loss in answer quality.
3. **Hardcoding outdated vendor prices:**  
   LLM pricing changes quarterly. Externalize rates to config and label reports as estimates calibrated against real provider invoices.
4. **Over-batching items into one giant prompt:**  
   Putting 50 items into one prompt degrades small-model accuracy and risks JSON truncation. Keep batch sizes small (`3–8` items) with strict output schema checks.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 55 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Approval flag | Boolean `externalApprovalGranted` | Derive from tenant policy table & signed compliance approval, never raw user request! |
| Context reduction | Whitespace collapse + dedup + char cap | Add semantic reranking + exact model tokenizer count |
| Cost tracking | `CostEstimator` estimate | Reconcile actual `prompt_tokens` / `completion_tokens` from provider responses monthly |
| Caching synergy | Pairs with Day 48 Redis | Check cache *before* routing to any paid model |

**Engineering rules applied today:**
- **Rule 1 (Deterministic first):** Exact lookups bypass LLMs entirely.
- **Rule 6 (Bound budgets):** `maxContextChars` and `batchSize` prevent bloated requests.
- **Rule 8 (Data residency & privacy):** `RESTRICTED` and unapproved `CONFIDENTIAL` payloads never leave local infrastructure.
- **Rule 10 (Track token economics):** Estimates input/output tokens and USD spend per routing decision.

---

## 11. Real-World Example

A wholesale platform processes 20,000 daily messages: 55% are exact stock/price lookups (`DETERMINISTIC`, \$0), 35% are short invoice tagging/FAQ summaries (`LOCAL_OLLAMA` `qwen3:4b` + Redis cache), and only 10% are complex public supplier comparisons (`HOSTED_STANDARD`). Confidential vendor-contract PDFs remain strictly on local `qwen3:4b` unless a tenant admin signs off on external processing. Total monthly LLM spend drops by over 85% compared to sending 100% of calls to a flagship hosted model.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Rank the 5 cost levers (deterministic, cache, context trim, routing, batching).
2. **10 min — Architecture:** Trace the `ModelRouter` decision order carefully.
3. **35 min — Coding:** Implement `PromptContextReducer`, `CostEstimator`, `ModelRouter`, and `BatchPromptGrouper`.
4. **10 min — Testing:** Run `CostOptimizationTest` and confirm zero sensitive-data leaks.
5. **10 min — Notes:** Write down the percentage of requests in your own app that could move to `DETERMINISTIC` or `LOCAL_OLLAMA`.

**Assignment:** Add a `tenantAllowExternalLlm` check into `ModelRouter` so even `PUBLIC`/`INTERNAL` requests stay on `LOCAL_OLLAMA` for tenants that opt out of external AI providers.

### Definition of Done
- [ ] `EXACT_LOOKUP` always routes to `DETERMINISTIC` (\$0).
- [ ] `RESTRICTED` data never routes externally even if `externalApprovalGranted=true`.
- [ ] `CONFIDENTIAL` data without explicit approval stays on `LOCAL_OLLAMA` (or throws when local is disabled).
- [ ] `PromptContextReducer` deduplicates and caps context size.
- [ ] All tests pass offline with `mvn test`.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **Why is "don't call the LLM" the #1 cost optimization?**
   - Deterministic SQL/Java code costs virtually zero, executes in milliseconds, and never hallucinates facts like prices or stock counts.
2. **How should `ModelRouter` handle `CONFIDENTIAL` data when a hosted model offers higher accuracy?**
   - Fail closed to an on-premise/local model unless explicit tenant compliance approval authorizes external processing; `RESTRICTED` data never leaves the local boundary.
3. **How does batching reduce token spend?**
   - Grouping `N` small independent items into one call amortizes the shared system prompt and few-shot instructions across all `N` items instead of paying them `N` times.
4. **Why deduplicate RAG chunks before prompt construction?**
   - Hybrid vector + keyword retrieval frequently returns overlapping passages; removing duplicates saves input tokens and reduces "lost in the middle" context distraction.
5. **What is the risk of using a naive local vs hosted comparison table in architecture reviews?**
   - Vendor prices shift rapidly, and "free" local models still carry GPU/RAM, ops, and latency costs. Include amortized infra cost and verify current rates before committing budgets.
