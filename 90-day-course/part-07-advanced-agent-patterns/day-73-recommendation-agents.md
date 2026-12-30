# Day 73 — Recommendation Agents

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 73 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | `ProductRecommendationEngine` (hard constraint filtering + transparent `BigDecimal` weighted scoring across margin, stock, delivery ETA, and rating + deterministic tie-breaking; passes ranked facts to `LlmClient` ONLY to write explanation, NEVER invent scores!), REST API, and JUnit 5 tests |
| **Navigation** | [← Day 72 — Browser / Computer-Use Safety](./day-72-browser-computer-use-safety.md) · [Index](../README.md) · [Day 74 — Fintech / Business Workflow Agents →](./day-74-fintech-business-workflow-agents.md) |

---

## 1. Concept

### Simple English
Ask an LLM *"Which 3 wholesale rice SKUs should we promote — give each a score out of 100!"* and you will get **confident fiction**: invented ratings, shifting rankings between two identical clicks, products that are out of stock, or margins calculated wrong!

A production **Recommendation Agent** splits responsibilities strictly:
1. **Hard constraint filter (Java):** Eliminate candidates violating `category`, `minStock`, `maxDeliveryEtaDays`, `maxUnitPrice`, or `requireVerifiedSupplier`. Record exact `exclusionReasons` so buyers see *why* a SKU was omitted.
2. **Deterministic weighted scoring (`BigDecimal` in Java):** Normalize four business factors onto a `0.00–100.00` scale — **margin**, **stock**, **delivery ETA**, and **supplier rating** — multiply by validated weights summing to `1.00`, and produce a transparent `FactorBreakdown`!
3. **Deterministic tie-breaking (Java):** Sort by `totalScore DESC`, then `deliveryEtaDays ASC`, then `sku ASC`. Same input ALWAYS yields the exact same ranking!
4. **LLM writes prose explanation ONLY (`LlmClient`):** Pass the already-ranked facts and exact scores to `qwen3:4b` strictly to phrase a helpful buyer summary. Verify the explanation does NOT sneak in invented scores — and fall back cleanly to a deterministic explanation template if the LLM fails or invents a number!

### Natural Hinglish
Kabhi LLM se mat pucho *"Bhai in 10 products ko score de ke rank kar do!"* Woh har run pe alag number dega, out-of-stock product ko #1 bana dega, aur audit mein koi explain nahi kar paayega kyun!

Sahi split dekho:
- **Math + Filtering + Ranking = Pure Java (`BigDecimal`).** Transparent breakdown: `marginScore`, `stockScore`, `deliveryScore`, `ratingScore`, `totalScore`!
- **Natural-language prose = `LlmClient` (`qwen3:4b`).** LLM ko ranked JSON pakdao aur bolo: *"Sirf in exact facts ko crisp English mein explain karo — ek bhi naya score ya rank invent mat karo!"*
- **Guard + Fallback:** Agar LLM timeout ho ya koi random number chipka de jo facts mein tha hi nahi, toh deterministic template summary return kar do — ranks aur scores 100% safe!

### Why & When to Use It (and When NOT to)
- **Use evidence-based hybrid recommendation agents when:**
  - Wholesale procurement, supplier selection, vendor matching, or loan/plan comparison requires **auditable, repeatable rankings** plus readable explanations.
- **Do NOT use it when:**
  - You have zero structured features (only unstructured user tastes) — combine embeddings/retrieval (Part VII Day 75) to gather candidates first, *then* rank deterministically!

---

## 2. Internals (Under the Hood)

1. **Weight Validation (`ScoreWeights`):**
   Every weight (`marginWeight`, `stockWeight`, `deliveryWeight`, `ratingWeight`) must be non-negative and the sum MUST equal `1.00` (checked with `compareTo(BigDecimal.ONE) == 0`). Default weights: margin `0.35`, stock `0.20`, delivery `0.25`, rating `0.20`.
2. **Factor Normalization (`0.00–100.00` with `RoundingMode.HALF_UP`):**
   - **Margin score:** `(marginPercent / 30.00) * 100`, capped at `100.00` (a 30%+ wholesale margin earns full marks).
   - **Stock score:** `(availableStock / (minStock * 5.00)) * 100`, capped at `100.00` (5x safety buffer earns full marks).
   - **Delivery score:** `((maxEta - eta + 1) / maxEta) * 100`, clamped to `[0.00, 100.00]` (same-day / 1-day ETA earns `100.00`).
   - **Rating score:** `(rating / 5.00) * 100`, clamped to `[0.00, 100.00]`.
   - **Total score:** Exact weighted sum rounded to scale `2` (`HALF_UP`).
3. **Grounding Check on LLM Explanation:**
   Before returning the LLM-written explanation, verify that **every decimal/score token** (e.g., `84.50`) appearing in the explanation exists in the ranked facts prompt, AND that every ranked SKU appears in proper order. If the LLM hallucinates a score or throws an exception, set `explanationFallbackUsed = true` and return the deterministic summary!

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Req["POST /api/recommendations (query, constraints, weights)"] --> Val["Validate ScoreWeights (sum == 1.00)"]
    Val --> Repo["ProductCatalogRepository (Load Candidates)"]
    Repo --> Filter["Hard Constraint Filter (Stock, ETA, Price, Verified Supplier)"]
    Filter --> Excl["Record exclusionReasons per Filtered SKU"]
    Filter --> Score["BigDecimal Weighted Scorer (margin, stock, delivery, rating)"]
    Score --> Sort["Deterministic Sort (totalScore DESC, eta ASC, sku ASC)"]
    Sort --> Facts["Top-N RankedProduct + FactorBreakdown"]
    Facts --> LLM["LlmClient (Write Prose Explanation ONLY)"]
    LLM --> Guard{"Grounded & Available?"}
    Guard -->|"Yes"| Resp["RecommendationResponse (rankedProducts + LLM explanation)"]
    Guard -->|"No (Error / Invented Number)"| Fb["Deterministic Explanation Fallback (Ranks Untouched!)"]
    Fb --> Resp
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/
├── application/port/
│   └── LlmClient.java                          (existing from Day 9)
└── advanced/
    └── recommendation/                         [NEW - Day 73]
        ├── RecommendationModels.java
        ├── ProductCatalogRepository.java
        ├── ProductRecommendationEngine.java
        └── RecommendationController.java
src/test/java/com/example/agentic/advanced/recommendation/ [NEW - Day 73]
├── ProductRecommendationEngineTest.java
└── RecommendationControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas
No new dependencies required — pure Java 17 (`java.math.BigDecimal`), Spring Boot `3.5.16`, and Day 9's `LlmClient`.

### `src/main/resources/application.yml` (Delta)
Zero mandatory config keys; default `ScoreWeights` are provided automatically when `weights` is omitted in the request body (`0.35 / 0.20 / 0.25 / 0.20`).

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Models (`RecommendationModels.java`)

```java
package com.example.agentic.advanced.recommendation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class RecommendationModels {

    private RecommendationModels() {
    }

    public record ProductCandidate(
            String sku,
            String name,
            String category,
            BigDecimal unitPrice,
            BigDecimal marginPercent,
            int availableStock,
            int deliveryEtaDays,
            BigDecimal rating,
            boolean verifiedSupplier
    ) {
    }

    public record RecommendationConstraints(
            String category,
            @Positive int minStock,
            @Positive int maxDeliveryEtaDays,
            @NotNull @Positive BigDecimal maxUnitPrice,
            boolean requireVerifiedSupplier,
            @Positive int limit
    ) {
    }

    public record ScoreWeights(
            @NotNull BigDecimal marginWeight,
            @NotNull BigDecimal stockWeight,
            @NotNull BigDecimal deliveryWeight,
            @NotNull BigDecimal ratingWeight
    ) {
        public static ScoreWeights defaults() {
            return new ScoreWeights(
                    new BigDecimal("0.35"),
                    new BigDecimal("0.20"),
                    new BigDecimal("0.25"),
                    new BigDecimal("0.20")
            );
        }

        public void validate() {
            if (marginWeight.signum() < 0 || stockWeight.signum() < 0
                    || deliveryWeight.signum() < 0 || ratingWeight.signum() < 0) {
                throw new IllegalArgumentException("Score weights must be non-negative.");
            }
            BigDecimal sum = marginWeight.add(stockWeight).add(deliveryWeight).add(ratingWeight);
            if (sum.compareTo(BigDecimal.ONE) != 0) {
                throw new IllegalArgumentException("Score weights must sum to 1.00 (got " + sum.toPlainString() + ").");
            }
        }
    }

    public record FactorBreakdown(
            BigDecimal marginScore,
            BigDecimal stockScore,
            BigDecimal deliveryScore,
            BigDecimal ratingScore,
            BigDecimal totalScore
    ) {
    }

    public record RankedProduct(
            int rank,
            ProductCandidate product,
            FactorBreakdown breakdown,
            List<String> keyReasons
    ) {
        public RankedProduct {
            keyReasons = List.copyOf(keyReasons);
        }
    }

    public record RecommendationRequest(
            @NotBlank String query,
            @NotNull @Valid RecommendationConstraints constraints,
            ScoreWeights weights
    ) {
    }

    public record RecommendationResponse(
            String query,
            List<RankedProduct> rankedProducts,
            int excludedCount,
            Map<String, List<String>> exclusionReasons,
            String explanation,
            boolean explanationFallbackUsed,
            String scoringFormula
    ) {
        public RecommendationResponse {
            rankedProducts = List.copyOf(rankedProducts);
            exclusionReasons = Map.copyOf(exclusionReasons);
        }
    }
}
```

### 5.2 Repository (`ProductCatalogRepository.java`)

```java
package com.example.agentic.advanced.recommendation;

import com.example.agentic.advanced.recommendation.RecommendationModels.ProductCandidate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

public interface ProductCatalogRepository {
    List<ProductCandidate> findAll();

    @Component
    class InMemoryProductCatalogRepository implements ProductCatalogRepository {

        private final List<ProductCandidate> products = List.of(
                new ProductCandidate("RICE-BASMATI-25KG", "Premium Basmati Rice 25kg", "RICE",
                        new BigDecimal("2150.00"), new BigDecimal("24.00"), 120, 2, new BigDecimal("4.8"), true),
                new ProductCandidate("RICE-SONA-25KG", "Sona Masoori Rice 25kg", "RICE",
                        new BigDecimal("1480.00"), new BigDecimal("18.00"), 200, 1, new BigDecimal("4.5"), true),
                new ProductCandidate("RICE-PARBOILED-25KG", "Parboiled Rice 25kg", "RICE",
                        new BigDecimal("1390.00"), new BigDecimal("28.00"), 15, 3, new BigDecimal("4.2"), true),
                new ProductCandidate("RICE-UNVERIFIED-25KG", "Unverified Bulk Rice 25kg", "RICE",
                        new BigDecimal("1250.00"), new BigDecimal("35.00"), 300, 1, new BigDecimal("3.9"), false),
                new ProductCandidate("RICE-SLOW-25KG", "Regional Heirloom Rice 25kg", "RICE",
                        new BigDecimal("1990.00"), new BigDecimal("26.00"), 80, 9, new BigDecimal("4.7"), true),
                new ProductCandidate("OIL-SUNFLOWER-15L", "Sunflower Oil 15L Tin", "OIL",
                        new BigDecimal("1890.00"), new BigDecimal("16.00"), 60, 2, new BigDecimal("4.6"), true),
                new ProductCandidate("SUGAR-WHITE-50KG", "Refined White Sugar 50kg", "SUGAR",
                        new BigDecimal("2250.00"), new BigDecimal("14.00"), 110, 2, new BigDecimal("4.4"), true)
        );

        @Override
        public List<ProductCandidate> findAll() {
            return products;
        }
    }
}
```

### 5.3 Deterministic Scoring + Explanation Engine (`ProductRecommendationEngine.java`)

```java
package com.example.agentic.advanced.recommendation;

import com.example.agentic.advanced.recommendation.RecommendationModels.FactorBreakdown;
import com.example.agentic.advanced.recommendation.RecommendationModels.ProductCandidate;
import com.example.agentic.advanced.recommendation.RecommendationModels.RankedProduct;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationConstraints;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationRequest;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationResponse;
import com.example.agentic.advanced.recommendation.RecommendationModels.ScoreWeights;
import com.example.agentic.application.port.LlmClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ProductRecommendationEngine {

    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal MAX_MARGIN_BENCHMARK = new BigDecimal("30");
    private static final BigDecimal MAX_RATING = new BigDecimal("5");
    private static final BigDecimal STOCK_MULTIPLIER = new BigDecimal("5");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\d+(?:\\.\\d+)?");

    private final ProductCatalogRepository repository;
    private final LlmClient llmClient;

    public ProductRecommendationEngine(ProductCatalogRepository repository, LlmClient llmClient) {
        this.repository = repository;
        this.llmClient = llmClient;
    }

    public RecommendationResponse recommend(RecommendationRequest request) {
        ScoreWeights weights = request.weights() == null ? ScoreWeights.defaults() : request.weights();
        weights.validate();

        RecommendationConstraints constraints = request.constraints();
        List<ProductCandidate> candidates = repository.findAll();
        Map<String, List<String>> exclusions = new LinkedHashMap<>();
        List<ScoredItem> eligible = new ArrayList<>();

        for (ProductCandidate product : candidates) {
            List<String> failedRules = evaluateConstraints(product, constraints);
            if (!failedRules.isEmpty()) {
                exclusions.put(product.sku(), failedRules);
                continue;
            }
            FactorBreakdown breakdown = computeBreakdown(product, constraints, weights);
            eligible.add(new ScoredItem(product, breakdown));
        }

        // Deterministic sort: totalScore DESC, deliveryEtaDays ASC, sku ASC.
        eligible.sort(Comparator
                .comparing((ScoredItem item) -> item.breakdown().totalScore()).reversed()
                .thenComparingInt(item -> item.product().deliveryEtaDays())
                .thenComparing(item -> item.product().sku()));

        int maxResults = Math.min(constraints.limit(), eligible.size());
        List<RankedProduct> ranked = new ArrayList<>();
        for (int i = 0; i < maxResults; i++) {
            ScoredItem item = eligible.get(i);
            ranked.add(new RankedProduct(
                    i + 1,
                    item.product(),
                    item.breakdown(),
                    buildKeyReasons(item.product(), item.breakdown())
            ));
        }

        String formula = String.format(Locale.ROOT,
                "total = margin*%s + stock*%s + delivery*%s + rating*%s (each 0-100, HALF_UP)",
                weights.marginWeight().toPlainString(),
                weights.stockWeight().toPlainString(),
                weights.deliveryWeight().toPlainString(),
                weights.ratingWeight().toPlainString());

        ExplanationResult explanation = buildExplanation(request.query(), ranked, exclusions.size());
        return new RecommendationResponse(
                request.query(),
                ranked,
                exclusions.size(),
                exclusions,
                explanation.text(),
                explanation.fallbackUsed(),
                formula
        );
    }

    private List<String> evaluateConstraints(ProductCandidate product, RecommendationConstraints c) {
        List<String> failures = new ArrayList<>();
        if (c.category() != null && !c.category().isBlank()
                && !product.category().equalsIgnoreCase(c.category().trim())) {
            failures.add("Category mismatch (expected " + c.category() + ", got " + product.category() + ")");
        }
        if (product.availableStock() < c.minStock()) {
            failures.add("Stock " + product.availableStock() + " below minStock " + c.minStock());
        }
        if (product.deliveryEtaDays() > c.maxDeliveryEtaDays()) {
            failures.add("Delivery ETA " + product.deliveryEtaDays() + "d exceeds max " + c.maxDeliveryEtaDays() + "d");
        }
        if (product.unitPrice().compareTo(c.maxUnitPrice()) > 0) {
            failures.add("Unit price " + product.unitPrice().toPlainString()
                    + " exceeds max " + c.maxUnitPrice().toPlainString());
        }
        if (c.requireVerifiedSupplier() && !product.verifiedSupplier()) {
            failures.add("Supplier is not verified");
        }
        return failures;
    }

    private FactorBreakdown computeBreakdown(
            ProductCandidate p,
            RecommendationConstraints c,
            ScoreWeights w
    ) {
        BigDecimal marginScore = clamp0To100(
                p.marginPercent().divide(MAX_MARGIN_BENCHMARK, 6, RoundingMode.HALF_UP).multiply(HUNDRED)
        );
        BigDecimal stockTarget = BigDecimal.valueOf(c.minStock()).multiply(STOCK_MULTIPLIER);
        BigDecimal stockScore = clamp0To100(
                BigDecimal.valueOf(p.availableStock()).divide(stockTarget, 6, RoundingMode.HALF_UP).multiply(HUNDRED)
        );
        BigDecimal etaNumerator = BigDecimal.valueOf(c.maxDeliveryEtaDays() - p.deliveryEtaDays() + 1L);
        BigDecimal deliveryScore = clamp0To100(
                etaNumerator.divide(BigDecimal.valueOf(c.maxDeliveryEtaDays()), 6, RoundingMode.HALF_UP).multiply(HUNDRED)
        );
        BigDecimal ratingScore = clamp0To100(
                p.rating().divide(MAX_RATING, 6, RoundingMode.HALF_UP).multiply(HUNDRED)
        );

        BigDecimal total = marginScore.multiply(w.marginWeight())
                .add(stockScore.multiply(w.stockWeight()))
                .add(deliveryScore.multiply(w.deliveryWeight()))
                .add(ratingScore.multiply(w.ratingWeight()))
                .setScale(2, RoundingMode.HALF_UP);

        return new FactorBreakdown(
                marginScore.setScale(2, RoundingMode.HALF_UP),
                stockScore.setScale(2, RoundingMode.HALF_UP),
                deliveryScore.setScale(2, RoundingMode.HALF_UP),
                ratingScore.setScale(2, RoundingMode.HALF_UP),
                total
        );
    }

    private BigDecimal clamp0To100(BigDecimal value) {
        if (value.signum() < 0) {
            return BigDecimal.ZERO;
        }
        if (value.compareTo(HUNDRED) > 0) {
            return HUNDRED;
        }
        return value;
    }

    private List<String> buildKeyReasons(ProductCandidate p, FactorBreakdown b) {
        return List.of(
                "Margin " + p.marginPercent().toPlainString() + "% (score " + b.marginScore().toPlainString() + ")",
                "Stock " + p.availableStock() + " units (score " + b.stockScore().toPlainString() + ")",
                "ETA " + p.deliveryEtaDays() + " day(s) (score " + b.deliveryScore().toPlainString() + ")",
                "Rating " + p.rating().toPlainString() + "/5 (score " + b.ratingScore().toPlainString() + ")"
        );
    }

    private ExplanationResult buildExplanation(String query, List<RankedProduct> ranked, int excludedCount) {
        if (ranked.isEmpty()) {
            return new ExplanationResult(
                    "No products satisfied all constraints (" + excludedCount + " candidate(s) excluded). Relax budget, stock, or ETA limits.",
                    true
            );
        }

        String factsText = formatFactsForPrompt(ranked);
        String prompt = "Write a concise 2-3 sentence explanation of why these wholesale products are ranked in this exact order. "
                + "Use ONLY the exact scores, ranks, SKUs, and numbers provided below. NEVER invent scores or change rank order.\n"
                + "Query: " + query + "\nRanked Facts:\n" + factsText;

        try {
            String generated = llmClient.generate(prompt);
            if (generated == null || generated.isBlank() || containsInventedNumber(generated, factsText)) {
                return new ExplanationResult(deterministicExplanation(ranked, excludedCount), true);
            }
            return new ExplanationResult(generated.trim(), false);
        } catch (RuntimeException ex) {
            return new ExplanationResult(deterministicExplanation(ranked, excludedCount), true);
        }
    }

    private String formatFactsForPrompt(List<RankedProduct> ranked) {
        StringBuilder sb = new StringBuilder();
        for (RankedProduct r : ranked) {
            sb.append("#").append(r.rank()).append(" ").append(r.product().sku())
                    .append(" (").append(r.product().name()).append(")")
                    .append(" totalScore=").append(r.breakdown().totalScore().toPlainString())
                    .append(" margin=").append(r.product().marginPercent().toPlainString()).append("%")
                    .append(" stock=").append(r.product().availableStock())
                    .append(" eta=").append(r.product().deliveryEtaDays()).append("d")
                    .append(" rating=").append(r.product().rating().toPlainString())
                    .append("\n");
        }
        return sb.toString();
    }

    private boolean containsInventedNumber(String explanation, String factsText) {
        Set<String> allowedNumbers = extractNumbers(factsText);
        for (String num : extractNumbers(explanation)) {
            if (!allowedNumbers.contains(num)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> extractNumbers(String text) {
        Set<String> found = new HashSet<>();
        Matcher matcher = NUMBER_PATTERN.matcher(text);
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    private String deterministicExplanation(List<RankedProduct> ranked, int excludedCount) {
        RankedProduct top = ranked.get(0);
        StringBuilder sb = new StringBuilder();
        sb.append("Top ranked: #1 ").append(top.product().sku())
                .append(" (").append(top.product().name()).append(") with deterministic score ")
                .append(top.breakdown().totalScore().toPlainString())
                .append(" (margin ").append(top.product().marginPercent().toPlainString())
                .append("%, stock ").append(top.product().availableStock())
                .append(", ETA ").append(top.product().deliveryEtaDays())
                .append("d, rating ").append(top.product().rating().toPlainString()).append(").");
        if (ranked.size() > 1) {
            sb.append(" Runner-up: #2 ").append(ranked.get(1).product().sku())
                    .append(" (score ").append(ranked.get(1).breakdown().totalScore().toPlainString()).append(").");
        }
        sb.append(" Excluded ").append(excludedCount).append(" product(s) that failed hard constraints.");
        return sb.toString();
    }

    private record ScoredItem(ProductCandidate product, FactorBreakdown breakdown) {
    }

    private record ExplanationResult(String text, boolean fallbackUsed) {
    }
}
```

### 5.4 REST Controller (`RecommendationController.java`)

```java
package com.example.agentic.advanced.recommendation;

import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationRequest;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/recommendations")
public class RecommendationController {

    private final ProductRecommendationEngine engine;

    public RecommendationController(ProductRecommendationEngine engine) {
        this.engine = engine;
    }

    @PostMapping
    public RecommendationResponse recommend(@Valid @RequestBody RecommendationRequest request) {
        return engine.recommend(request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleInvalidWeights(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }
}
```

---

## 6. Windows Commands

### Command Prompt (CMD)
```bat
mvn test -Dtest=ProductRecommendationEngineTest,RecommendationControllerTest
mvn spring-boot:run -Dspring-boot.run.profiles=stub
curl.exe -X POST http://localhost:8080/api/recommendations -H "Content-Type: application/json" -d "{\"query\":\"Best rice SKUs for fast profitable restock\",\"constraints\":{\"category\":\"RICE\",\"minStock\":25,\"maxDeliveryEtaDays\":4,\"maxUnitPrice\":2500.00,\"requireVerifiedSupplier\":true,\"limit\":3}}"
```

### PowerShell
```powershell
mvn test "-Dtest=ProductRecommendationEngineTest,RecommendationControllerTest"
$payload = @'
{
  "query": "Best rice SKUs for fast profitable restock",
  "constraints": {
    "category": "RICE",
    "minStock": 25,
    "maxDeliveryEtaDays": 4,
    "maxUnitPrice": 2500.00,
    "requireVerifiedSupplier": true,
    "limit": 3
  }
}
'@
curl.exe -X POST "http://localhost:8080/api/recommendations" -H "Content-Type: application/json" -d $payload
```

---

## 7. Expected Output

```json
{
  "query": "Best rice SKUs for fast profitable restock",
  "rankedProducts": [
    {
      "rank": 1,
      "product": {
        "sku": "RICE-BASMATI-25KG",
        "name": "Premium Basmati Rice 25kg",
        "category": "RICE",
        "unitPrice": 2150.00,
        "marginPercent": 24.00,
        "availableStock": 120,
        "deliveryEtaDays": 2,
        "rating": 4.8,
        "verifiedSupplier": true
      },
      "breakdown": {
        "marginScore": 80.00,
        "stockScore": 96.00,
        "deliveryScore": 75.00,
        "ratingScore": 96.00,
        "totalScore": 85.15
      },
      "keyReasons": [
        "Margin 24.00% (score 80.00)",
        "Stock 120 units (score 96.00)",
        "ETA 2 day(s) (score 75.00)",
        "Rating 4.8/5 (score 96.00)"
      ]
    },
    {
      "rank": 2,
      "product": {
        "sku": "RICE-SONA-25KG",
        "name": "Sona Masoori Rice 25kg",
        "category": "RICE",
        "unitPrice": 1480.00,
        "marginPercent": 18.00,
        "availableStock": 200,
        "deliveryEtaDays": 1,
        "rating": 4.5,
        "verifiedSupplier": true
      },
      "breakdown": {
        "marginScore": 60.00,
        "stockScore": 100.00,
        "deliveryScore": 100.00,
        "ratingScore": 90.00,
        "totalScore": 84.00
      },
      "keyReasons": [
        "Margin 18.00% (score 60.00)",
        "Stock 200 units (score 100.00)",
        "ETA 1 day(s) (score 100.00)",
        "Rating 4.5/5 (score 90.00)"
      ]
    }
  ],
  "excludedCount": 5,
  "exclusionReasons": {
    "RICE-PARBOILED-25KG": ["Stock 15 below minStock 25"],
    "RICE-UNVERIFIED-25KG": ["Supplier is not verified"],
    "RICE-SLOW-25KG": ["Delivery ETA 9d exceeds max 4d"],
    "OIL-SUNFLOWER-15L": ["Category mismatch (expected RICE, got OIL)"],
    "SUGAR-WHITE-50KG": ["Category mismatch (expected RICE, got SUGAR)"]
  },
  "explanation": "Top ranked: #1 RICE-BASMATI-25KG (Premium Basmati Rice 25kg) with deterministic score 85.15 (margin 24.00%, stock 120, ETA 2d, rating 4.8). Runner-up: #2 RICE-SONA-25KG (score 84.00). Excluded 5 product(s) that failed hard constraints.",
  "explanationFallbackUsed": true,
  "scoringFormula": "total = margin*0.35 + stock*0.20 + delivery*0.25 + rating*0.20 (each 0-100, HALF_UP)"
}
```

---

## 8. Tests

### `ProductRecommendationEngineTest.java`

```java
package com.example.agentic.advanced.recommendation;

import com.example.agentic.advanced.recommendation.ProductCatalogRepository.InMemoryProductCatalogRepository;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationConstraints;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationRequest;
import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationResponse;
import com.example.agentic.advanced.recommendation.RecommendationModels.ScoreWeights;
import com.example.agentic.application.port.LlmClient;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductRecommendationEngineTest {

    @Test
    void filtersConstraintsAndComputesExactDeterministicBigDecimalScores() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.generate(anyString())).thenReturn(
                "#1 RICE-BASMATI-25KG leads with score 85.15 ahead of #2 RICE-SONA-25KG at 84.00."
        );
        ProductRecommendationEngine engine = new ProductRecommendationEngine(
                new InMemoryProductCatalogRepository(), llm
        );

        RecommendationResponse response = engine.recommend(new RecommendationRequest(
                "Best rice SKUs",
                new RecommendationConstraints("RICE", 25, 4, new BigDecimal("2500.00"), true, 3),
                ScoreWeights.defaults()
        ));

        assertEquals(2, response.rankedProducts().size());
        assertEquals(5, response.excludedCount());
        assertEquals("RICE-BASMATI-25KG", response.rankedProducts().get(0).product().sku());
        assertEquals(new BigDecimal("85.15"), response.rankedProducts().get(0).breakdown().totalScore());
        assertEquals("RICE-SONA-25KG", response.rankedProducts().get(1).product().sku());
        assertEquals(new BigDecimal("84.00"), response.rankedProducts().get(1).breakdown().totalScore());
        assertFalse(response.explanationFallbackUsed());
    }

    @Test
    void fallsBackSafelyWhenLlmInventsScoreNotInFacts() {
        LlmClient hallucinatingLlm = mock(LlmClient.class);
        when(hallucinatingLlm.generate(anyString())).thenReturn(
                "RICE-BASMATI-25KG scored 99.99 out of 100!"
        );
        ProductRecommendationEngine engine = new ProductRecommendationEngine(
                new InMemoryProductCatalogRepository(), hallucinatingLlm
        );

        RecommendationResponse response = engine.recommend(new RecommendationRequest(
                "Best rice SKUs",
                new RecommendationConstraints("RICE", 25, 4, new BigDecimal("2500.00"), true, 3),
                null
        ));

        assertTrue(response.explanationFallbackUsed());
        assertTrue(response.explanation().contains("85.15"));
        assertFalse(response.explanation().contains("99.99"));
    }

    @Test
    void rejectsWeightsNotSummingToOne() {
        ProductRecommendationEngine engine = new ProductRecommendationEngine(
                new InMemoryProductCatalogRepository(), mock(LlmClient.class)
        );
        ScoreWeights invalid = new ScoreWeights(
                new BigDecimal("0.50"), new BigDecimal("0.50"),
                new BigDecimal("0.20"), new BigDecimal("0.10")
        );

        assertThrows(IllegalArgumentException.class, () -> engine.recommend(new RecommendationRequest(
                "Bad weights",
                new RecommendationConstraints("RICE", 10, 5, new BigDecimal("3000.00"), true, 3),
                invalid
        )));
    }

    @Test
    void usesDeterministicFallbackOnLlmOutage() {
        LlmClient down = mock(LlmClient.class);
        when(down.generate(anyString())).thenThrow(new RuntimeException("Ollama timeout"));
        ProductRecommendationEngine engine = new ProductRecommendationEngine(
                new InMemoryProductCatalogRepository(), down
        );

        RecommendationResponse response = engine.recommend(new RecommendationRequest(
                "Oil restock",
                new RecommendationConstraints("OIL", 10, 5, new BigDecimal("2500.00"), true, 3),
                null
        ));

        assertTrue(response.explanationFallbackUsed());
        assertEquals("OIL-SUNFLOWER-15L", response.rankedProducts().get(0).product().sku());
    }
}
```

### `RecommendationControllerTest.java`

```java
package com.example.agentic.advanced.recommendation;

import com.example.agentic.advanced.recommendation.RecommendationModels.RecommendationResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RecommendationController.class)
class RecommendationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ProductRecommendationEngine engine;

    @Test
    void returnsRecommendationResponse() throws Exception {
        when(engine.recommend(any())).thenReturn(new RecommendationResponse(
                "Best rice", List.of(), 0, Map.of(), "No matches", true, "formula"
        ));

        mockMvc.perform(post("/api/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Best rice\",\"constraints\":{\"category\":\"RICE\",\"minStock\":10,\"maxDeliveryEtaDays\":4,\"maxUnitPrice\":2500,\"requireVerifiedSupplier\":true,\"limit\":3}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.explanationFallbackUsed").value(true));
    }

    @Test
    void returnsBadRequestWhenEngineRejectsWeights() throws Exception {
        when(engine.recommend(any())).thenThrow(new IllegalArgumentException("Score weights must sum to 1.00"));

        mockMvc.perform(post("/api/recommendations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"Best rice\",\"constraints\":{\"category\":\"RICE\",\"minStock\":10,\"maxDeliveryEtaDays\":4,\"maxUnitPrice\":2500,\"requireVerifiedSupplier\":true,\"limit\":3}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Score weights must sum to 1.00"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Floating-point rounding drift (`0.35 + 0.20 + 0.25 + 0.20 = 0.9999999999999999`).**
   - **Cause:** Using `double` for weights and scores in financial/margin rankings.
   - **Fix:** Use `BigDecimal` constructed from `String` literals (`new BigDecimal("0.35")`) and explicit `RoundingMode.HALF_UP`.
2. **LLM explanation invents a better-sounding score (`98.5/100`).**
   - **Cause:** Trusting generated prose without checking numeric tokens against the ranked facts.
   - **Fix:** Run `containsInventedNumber(...)` and fall back to the deterministic template whenever an ungrounded number appears.
3. **Two products tie on score and randomly swap places across API calls.**
   - **Cause:** Incomplete comparator.
   - **Fix:** Always chain deterministic tie-breakers (`deliveryEtaDays ASC`, then `sku ASC`).
4. **Buyers ask "Why wasn't my cheap supplier shown?" and logs have zero trace.**
   - **Cause:** Filtering silently with `.stream().filter(...)`.
   - **Fix:** Collect per-SKU `exclusionReasons` so UI/auditors can explain every filtered item.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Day 73) | Production |
| :--- | :--- | :--- |
| **Candidate catalog** | 7-item in-memory list | PostgreSQL + indexed constraint query (push hard filters into SQL!) |
| **Weights** | Request JSON or static defaults | Versioned per-category / per-buyer-persona weight profiles with A/B evaluation |
| **Number check** | `extractNumbers` membership | Structured explanation templates + stricter per-SKU claim verification (Day 70) |
| **Caching** | Uncached per call | Cache deterministic scores in Redis (keyed on SKU snapshot + weights) |

**Tied to the 12 Engineering Rules:**
- **Rule 1:** Java `BigDecimal` is the sole source of truth for prices, margins, scores, and rankings — never the LLM!
- **Rule 2:** User/model-supplied `ScoreWeights` are validated (`>= 0`, sum == `1.00`) before scoring.
- **Rule 9:** LLM outage or invented number falls back to deterministic explanation keeping rankings intact.
- **Rule 10:** Versioned weight profiles and deterministic tie-breakers allow repeatable offline eval datasets.

---

## 11. Real-World Example

A supermarket buyer asks for the top 3 verified rice SKUs with at least 25 bags in stock, delivery within 4 days, and cost under INR 2,500. The engine excludes `RICE-UNVERIFIED-25KG` (unverified supplier despite higher 35% margin!), `RICE-PARBOILED-25KG` (only 15 bags), and `RICE-SLOW-25KG` (9-day ETA). It ranks `RICE-BASMATI-25KG` (`85.15`) above `RICE-SONA-25KG` (`84.00`) using exact `BigDecimal` factor math — then asks `qwen3:4b` ONLY to write a crisp two-sentence buyer brief citing those exact figures.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Separate hard filtering, deterministic scoring, and prose explanation.
2. **10 min — Architecture:** Hand-calculate `RICE-BASMATI-25KG` (`0.35*80 + 0.20*96 + 0.25*75 + 0.20*96 = 85.15`).
3. **40 min — Coding:** Build `ProductRecommendationEngine` and `RecommendationController`.
4. **15 min — Testing:** Verify exact `BigDecimal` scores, constraint exclusions, invalid weights, hallucinated-score fallback, and LLM outage fallback.
5. **10 min — Notes:** Write down how you would combine semantic retrieval with deterministic scoring.

### Assignment
- Add a fifth optional factor `freshnessPenalty` (or `minRating` hard constraint) and update `ScoreWeights.validate()` and unit tests.
- Add a test proving two candidates with identical `totalScore` always sort deterministically by `deliveryEtaDays ASC`, then `sku ASC`.

### Definition of Done
- [ ] Hard constraints filter candidates and populate transparent `exclusionReasons`.
- [ ] `ProductRecommendationEngine` uses `BigDecimal` weighted scoring with `FactorBreakdown`.
- [ ] Weights are validated to be non-negative and sum to `1.00`.
- [ ] Tie-breaking is 100% deterministic.
- [ ] `LlmClient` writes prose explanation ONLY; invented numbers or outages trigger deterministic fallback.

---

## 13. Interview Questions

1. **Why shouldn't an LLM compute recommendation scores directly?**
   *LLM scores are uncalibrated, non-reproducible, hard to audit, and easily swayed by prompt wording or marketing text; deterministic Java scoring guarantees consistency and explainability.*
2. **What role *should* the LLM play in a recommendation agent?**
   *Translating structured buyer intent into validated constraints before scoring, and turning ranked backend facts into concise natural-language explanations after scoring.*
3. **Why use `BigDecimal` instead of `double` for weighted scoring?**
   *`double` introduces binary floating-point rounding drift (`0.35 + 0.20 + ... != 1.0`) that breaks exact weight validation and audit comparisons.*
4. **Why include `exclusionReasons` alongside `rankedProducts`?**
   *Transparency: buyers and auditors immediately see why cheaper or higher-margin items were excluded by stock, ETA, price, or supplier-verification constraints.*
5. **How do you prevent an explanation LLM from hallucinating a fake score?**
   *Pass exact ranked facts into a constrained prompt, scan generated prose for numeric tokens absent from the facts, and fall back to a deterministic template if any ungrounded number appears.*
