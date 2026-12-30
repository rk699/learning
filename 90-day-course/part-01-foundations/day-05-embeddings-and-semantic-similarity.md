# Day 5 — Embeddings and Semantic Similarity

| Field | Details |
| :--- | :--- |
| **Part** | Part I — Foundations (Days 1–7) |
| **Day** | Day 5 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b)` |
| **Deliverable** | `EmbeddingService`, `DocumentChunk`, `EmbeddedChunk`, pure-Java `CosineSimilarity`, `DeterministicFakeEmbeddingService`, `SemanticSearchService`, and Mockito test proving semantic similarity beats keyword overlap |
| **Navigation** | Previous: [Day 4 — Model Parameters and Selection](./day-04-model-parameters-and-selection.md) · Next: [Day 6 — AI Application Architecture](./day-06-ai-application-architecture.md) |

---

## 1. Concept (Simple English + Hinglish)

Traditional database search (`LIKE '%refund%'`) only matches **exact words**. If a user asks:
> *"How do I exchange a broken carton at the depot?"*

and your policy document says:
> *"Refund and return policy covers defective items reported within 7 days."*

keyword search scores **zero** overlap — even though both sentences mean the exact same thing!

**Embeddings** solve this by turning text into a fixed-length list of numbers (a **vector**), such as `384`, `768`, or `1536` floats in real embedding models (and `12` readable concept dimensions in today's deterministic learning implementation). Sentences with **similar meaning** point in **similar directions** in vector space.

### Core Terms

1. **Embedding:** A numeric vector representation of text meaning (`String -> List<Double>`).
2. **Vector Dimensions:** The fixed length of the embedding array (every vector stored together **must** have the exact same dimension count, produced by the exact same model!).
3. **Cosine Similarity:** Measures the angle between two vectors, returning a value from `-1.0` (opposite) to `1.0` (identical direction), with `0.0` meaning orthogonal / unrelated:

$$\text{cosine}(A, B) = \frac{A \cdot B}{\|A\| \cdot \|B\|}$$

4. **Semantic Search vs Keyword Search:**
   - **Keyword search (BM25 / SQL `LIKE`):** Fast, exact for SKUs (`SKU-4021`), invoice IDs (`INV-2026-88`), and error codes.
   - **Semantic search (embeddings + cosine similarity):** Great for natural-language paraphrases (*"broken carton"* ↔ *"defective items"*).
   - **Hybrid search (production best practice):** Combine both so exact IDs AND paraphrased questions work!

*Hinglish mein seedha samjho:*  
Embedding ko ek **GPS coordinate** samjho jo shabd ke matlab (meaning) ka location batata hai. `"broken carton exchange"` aur `"defective item refund"` ke shabd alag hain, lekin dono ek hi mohalle (meaning space) mein rehte hain! Cosine similarity un do arrows ke beech ka angle naapta hai — jitna chhota angle, score utna `1.0` ke paas.

### When to Use Embeddings (and When NOT to)

- **Use embeddings** for FAQ matching, RAG document retrieval, duplicate ticket detection, and recommendation similarity.
- **Do NOT use embeddings** for exact SKU/invoice ID lookup, arithmetic, filtering by `tenant_id` or `price < 500` (use SQL `WHERE` clauses!), or checking permissions.
- **Never mix vectors** from two different embedding models or dimensions in the same index — the cosine scores become meaningless!

---

## 2. Internals (Under the Hood)

1. **L2 Normalization:** When a vector is scaled to length `1.0` (unit vector), its magnitude $\|A\| = 1$, making cosine similarity equal to a simple dot product (`A · B`). Our `CosineSimilarity` helper still divides by $\|A\| \cdot \|B\|$ so it works safely on *both* normalized and unnormalized vectors.
2. **Dimension Mismatch Safety:** Comparing a 12-dim vector with a 1536-dim vector is mathematically invalid. Our helper fails fast with `IllegalArgumentException`.
3. **Zero-Vector Safety:** If a query contains only unknown words (no matching concepts in our fake service, e.g., `"weather in Mumbai"`), all entries are `0.0` (magnitude `0.0`). Dividing by `0.0` would produce `NaN` in Java floating-point math — so `CosineSimilarity` explicitly guards `normA == 0.0 || normB == 0.0` and returns `0.0`!
4. **Why a `DeterministicFakeEmbeddingService` First?**
   - Runs in `< 1 ms` offline with zero GPU/Ollama dependency.
   - Makes unit tests **100% deterministic** and repeatable in CI.
   - Lets you swap in a real Ollama embedding model (Part II, Day 19) behind the exact same `EmbeddingService` interface!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Query["User Query"] --> Embed["EmbeddingService (interface)"]
    Embed -.-> Fake["DeterministicFakeEmbeddingService (12-dim)"]
    Chunks["List of DocumentChunk"] --> Embed
    Embed --> Embedded["List of EmbeddedChunk"]
    Embedded --> Search["SemanticSearchService"]
    Search --> Math["CosineSimilarity (pure Java)"]
    Math --> Ranked["Ranked SearchResult List (descending score)"]
```

### Package Tree Diff (Day 4 → Day 5)

```text
src/main/java/com/example/agentic/
├── (Days 1–4 files unchanged)
├── DocumentChunk.java                   (+ added: id, source, content record)
├── EmbeddedChunk.java                   (+ added: chunk + embedding record)
├── EmbeddingService.java                (+ added: List<Double> embed(String text))
├── CosineSimilarity.java                (+ added: pure-Java math helper)
├── DeterministicFakeEmbeddingService.java (+ added: 12-concept vector stub)
├── SearchResult.java                    (+ added: chunk + score record)
└── SemanticSearchService.java           (+ added: semantic ranking + keyword baseline)

src/test/java/com/example/agentic/
├── (Days 1–4 tests unchanged)
├── CosineSimilarityTest.java            (+ added: math edge-case tests)
└── SemanticSearchServiceTest.java       (+ added: Mockito + semantic vs keyword proof)
```

---

## 4. Dependencies & Configuration

`pom.xml` and `application.yml` remain **unchanged** from Day 4 (`spring-boot-starter-parent:3.5.16`, Java `17`). No vector database or ML jar is needed yet — pure Java 17 math!

---

## 5. Complete Runnable Java 17 + Spring Boot Code

*(Keep all Day 1–4 classes. Add the seven files below.)*

### `src/main/java/com/example/agentic/DocumentChunk.java`

```java
package com.example.agentic;

public record DocumentChunk(String id, String source, String content) {
}
```

### `src/main/java/com/example/agentic/EmbeddedChunk.java`

```java
package com.example.agentic;

import java.util.List;

public record EmbeddedChunk(DocumentChunk chunk, List<Double> embedding) {
    public EmbeddedChunk {
        embedding = embedding == null ? List.of() : List.copyOf(embedding);
    }
}
```

### `src/main/java/com/example/agentic/EmbeddingService.java`

```java
package com.example.agentic;

import java.util.List;

public interface EmbeddingService {

    List<Double> embed(String text);
}
```

### `src/main/java/com/example/agentic/CosineSimilarity.java`

```java
package com.example.agentic;

import java.util.List;

public final class CosineSimilarity {

    private CosineSimilarity() {
    }

    public static double calculate(List<Double> vectorA, List<Double> vectorB) {
        if (vectorA == null || vectorB == null) {
            throw new IllegalArgumentException("Vectors must not be null");
        }
        if (vectorA.isEmpty() || vectorB.isEmpty()) {
            throw new IllegalArgumentException("Vectors must not be empty");
        }
        if (vectorA.size() != vectorB.size()) {
            throw new IllegalArgumentException(
                    "Vector dimensions must match: " + vectorA.size() + " vs " + vectorB.size());
        }

        double dotProduct = 0.0;
        double normA = 0.0;
        double normB = 0.0;

        for (int i = 0; i < vectorA.size(); i++) {
            double a = vectorA.get(i);
            double b = vectorB.get(i);
            dotProduct += a * b;
            normA += a * a;
            normB += b * b;
        }

        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dotProduct / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
```

### `src/main/java/com/example/agentic/DeterministicFakeEmbeddingService.java`

```java
package com.example.agentic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Learning-only deterministic embedding service mapping wholesale-store concept groups
 * to a fixed 12-dimensional L2-normalized vector.
 * Replace with a real embedding model adapter (e.g., Ollama /api/embeddings) on Day 19.
 */
@Service
public class DeterministicFakeEmbeddingService implements EmbeddingService {

    private static final Pattern WORD_PATTERN = Pattern.compile("[a-z0-9]+");

    private static final List<Set<String>> CONCEPT_GROUPS = List.of(
            Set.of("return", "refund", "defective", "damaged", "exchange", "replace", "broken", "claim"),
            Set.of("delivery", "shipping", "dispatch", "transit", "arrive", "courier", "days", "track", "reach"),
            Set.of("invoice", "bill", "gst", "receipt", "tax", "pdf", "download"),
            Set.of("price", "cost", "rate", "mrp", "pricing", "quote"),
            Set.of("discount", "bulk", "tier", "wholesale", "offer", "percentage"),
            Set.of("stock", "inventory", "available", "quantity", "warehouse", "moq", "minimum"),
            Set.of("payment", "upi", "credit", "card", "bank", "due", "neft", "pay", "cash", "deposit", "money"),
            Set.of("order", "purchase", "book", "cart", "place"),
            Set.of("cancel", "void", "abort", "stop"),
            Set.of("warranty", "guarantee", "service", "repair"),
            Set.of("approve", "approval", "manager", "authorize", "waive", "override"),
            Set.of("secret", "password", "token", "apikey", "credential", "key")
    );

    @Override
    public List<Double> embed(String text) {
        double[] vector = new double[CONCEPT_GROUPS.size()];
        if (text != null && !text.isBlank()) {
            Matcher matcher = WORD_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
            while (matcher.find()) {
                String word = matcher.group();
                for (int i = 0; i < CONCEPT_GROUPS.size(); i++) {
                    if (CONCEPT_GROUPS.get(i).contains(word)) {
                        vector[i] += 1.0;
                    }
                }
            }
        }
        return normalize(vector);
    }

    private List<Double> normalize(double[] vector) {
        double sumSquares = 0.0;
        for (double value : vector) {
            sumSquares += value * value;
        }
        double norm = Math.sqrt(sumSquares);
        List<Double> result = new ArrayList<>(vector.length);
        for (double value : vector) {
            result.add(norm == 0.0 ? 0.0 : value / norm);
        }
        return List.copyOf(result);
    }
}
```

### `src/main/java/com/example/agentic/SearchResult.java`

```java
package com.example.agentic;

public record SearchResult(DocumentChunk chunk, double score) {
}
```

### `src/main/java/com/example/agentic/SemanticSearchService.java`

```java
package com.example.agentic;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class SemanticSearchService {

    private static final Pattern WORD_PATTERN = Pattern.compile("[a-z0-9]+");
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "is", "are", "for", "of", "to", "in", "on", "my", "i",
            "how", "do", "get", "can", "be", "it", "and", "or", "with", "before",
            "within", "if", "you", "we", "our", "will", "when", "from", "after",
            "what", "that", "this", "by"
    );

    private final EmbeddingService embeddingService;

    public SemanticSearchService(EmbeddingService embeddingService) {
        this.embeddingService = embeddingService;
    }

    public List<EmbeddedChunk> index(List<DocumentChunk> chunks) {
        return chunks.stream()
                .map(chunk -> new EmbeddedChunk(chunk, embeddingService.embed(chunk.content())))
                .toList();
    }

    public List<SearchResult> searchSemantic(String query, List<EmbeddedChunk> index, int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive");
        }
        List<Double> queryVector = embeddingService.embed(query);
        return index.stream()
                .map(item -> new SearchResult(
                        item.chunk(),
                        CosineSimilarity.calculate(queryVector, item.embedding())))
                .sorted(Comparator.comparingDouble(SearchResult::score).reversed())
                .limit(topK)
                .toList();
    }

    public List<SearchResult> searchByKeywordOverlap(String query, List<DocumentChunk> chunks, int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive");
        }
        Set<String> queryWords = extractSignificantWords(query);
        return chunks.stream()
                .map(chunk -> {
                    Set<String> docWords = extractSignificantWords(chunk.content());
                    docWords.retainAll(queryWords);
                    return new SearchResult(chunk, docWords.size());
                })
                .sorted(Comparator.comparingDouble(SearchResult::score).reversed())
                .limit(topK)
                .toList();
    }

    private Set<String> extractSignificantWords(String text) {
        Set<String> words = new HashSet<>();
        if (text == null || text.isBlank()) {
            return words;
        }
        Matcher matcher = WORD_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            String word = matcher.group();
            if (!STOP_WORDS.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }
}
```

---

## 6. Windows Commands

Run all Day 1–5 tests using Maven (Command Prompt or PowerShell):

```bat
mvn clean test
```

To run only Day 5's tests quickly:

```bat
mvn test -Dtest=CosineSimilarityTest,SemanticSearchServiceTest
```

*(In PowerShell, quote `-Dtest` if needed: `mvn test "-Dtest=CosineSimilarityTest,SemanticSearchServiceTest"`.)*

---

## 7. Expected Output

For query: `"How do I exchange a broken carton at the depot?"`

| Chunk ID | Content | Shared Keywords | Keyword Score | Cosine Similarity |
| :--- | :--- | :--- | :--- | :--- |
| `faq-return` | `"Refund and return policy covers defective items reported within 7 days."` | `[]` *(0 overlap!)* | `0.0` (#2 / tied last) | **`0.9487`** (#1 winner!) |
| `faq-depot` | `"Pick up empty carton pallets from the depot gate before 5 PM."` | `['carton', 'depot']` | **`2.0`** (#1 wrong winner!) | `0.0000` |
| `faq-invoice` | `"GST invoice PDF is available for download after dispatch."` | `[]` | `0.0` | `0.0000` |

> Why is `faq-return` `0.9487` instead of `1.0000`? Because `"days"` also triggers the `delivery` dimension (`[3, 1, 0, ...]`), normalized to `[3/√10, 1/√10]`, giving dot product `3/√10 ≈ 0.9487` with the query vector `[1, 0, 0, ...]`.

Console result from Maven:

```text
[INFO] Tests run: ... Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. Tests

### `src/test/java/com/example/agentic/CosineSimilarityTest.java`

```java
package com.example.agentic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import org.junit.jupiter.api.Test;

class CosineSimilarityTest {

    @Test
    void returnsOneForIdenticalDirection() {
        assertThat(CosineSimilarity.calculate(List.of(1.0, 2.0, 3.0), List.of(2.0, 4.0, 6.0)))
                .isCloseTo(1.0, within(0.0001));
    }

    @Test
    void returnsZeroForOrthogonalVectors() {
        assertThat(CosineSimilarity.calculate(List.of(1.0, 0.0), List.of(0.0, 1.0)))
                .isCloseTo(0.0, within(0.0001));
    }

    @Test
    void returnsNegativeOneForOppositeVectors() {
        assertThat(CosineSimilarity.calculate(List.of(1.0, -1.0), List.of(-1.0, 1.0)))
                .isCloseTo(-1.0, within(0.0001));
    }

    @Test
    void returnsZeroForZeroVectorInsteadOfNaN() {
        assertThat(CosineSimilarity.calculate(List.of(0.0, 0.0), List.of(1.0, 2.0)))
                .isEqualTo(0.0);
    }

    @Test
    void throwsOnDimensionMismatch() {
        assertThatThrownBy(() -> CosineSimilarity.calculate(List.of(1.0, 2.0), List.of(1.0)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Vector dimensions must match");
    }
}
```

### `src/test/java/com/example/agentic/SemanticSearchServiceTest.java`

```java
package com.example.agentic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SemanticSearchServiceTest {

    @Mock
    private EmbeddingService mockEmbeddingService;

    private final List<DocumentChunk> chunks = List.of(
            new DocumentChunk("faq-return", "policy.md",
                    "Refund and return policy covers defective items reported within 7 days."),
            new DocumentChunk("faq-depot", "operations.md",
                    "Pick up empty carton pallets from the depot gate before 5 PM."),
            new DocumentChunk("faq-invoice", "billing.md",
                    "GST invoice PDF is available for download after dispatch.")
    );

    @Test
    void semanticSearchBeatsKeywordOverlapWithDeterministicFakeEmbeddings() {
        SemanticSearchService service = new SemanticSearchService(new DeterministicFakeEmbeddingService());
        String query = "How do I exchange a broken carton at the depot?";

        List<SearchResult> keywordResults = service.searchByKeywordOverlap(query, chunks, 3);
        List<EmbeddedChunk> indexed = service.index(chunks);
        List<SearchResult> semanticResults = service.searchSemantic(query, indexed, 3);

        // Naive keyword overlap picks the WRONG chunk because "carton" and "depot" match literally.
        assertThat(keywordResults.get(0).chunk().id()).isEqualTo("faq-depot");
        assertThat(keywordResults.get(0).score()).isEqualTo(2.0);

        // Semantic search picks the RELEVANT chunk despite zero overlapping words.
        assertThat(semanticResults.get(0).chunk().id()).isEqualTo("faq-return");
        assertThat(semanticResults.get(0).score()).isCloseTo(0.9487, within(0.001));
    }

    @Test
    void semanticSearchDelegatesToMockedEmbeddingService() {
        String query = "return damaged item";
        when(mockEmbeddingService.embed(query)).thenReturn(List.of(1.0, 0.0, 0.0));
        when(mockEmbeddingService.embed(chunks.get(0).content())).thenReturn(List.of(0.95, 0.31, 0.0));
        when(mockEmbeddingService.embed(chunks.get(1).content())).thenReturn(List.of(0.0, 1.0, 0.0));
        when(mockEmbeddingService.embed(chunks.get(2).content())).thenReturn(List.of(0.0, 0.0, 1.0));

        SemanticSearchService service = new SemanticSearchService(mockEmbeddingService);
        List<EmbeddedChunk> indexed = service.index(chunks);
        List<SearchResult> results = service.searchSemantic(query, indexed, 1);

        assertThat(results).hasSize(1);
        assertThat(results.get(0).chunk().id()).isEqualTo("faq-return");
        assertThat(results.get(0).score()).isGreaterThan(0.94);
    }
}
```

---

## 9. Common Errors & Debugging

1. **`NaN` cosine score breaks sorting:**  
   Occurs when one vector is all zeros (unknown query words) and you divide `0.0 / 0.0`. Always guard `normA == 0.0 || normB == 0.0`.
2. **Stale embeddings after swapping models:**  
   If you re-embed queries with a `768`-dim model while stored chunks used a `384`-dim model, `CosineSimilarity` throws `Vector dimensions must match`. Always store `modelName` + `embeddingVersion` alongside vectors in production DB tables (Day 19).
3. **Blindly trusting top-1 cosine result without a threshold:**  
   Even for `"What is the weather in Mumbai?"`, `limit(1)` still returns *some* chunk with score `0.0`! Always enforce a minimum similarity threshold (which we add on Day 7!).
4. **Assuming embeddings understand negation/numbers perfectly:**  
   `"Order #12345"` and `"Order #99999"` look almost identical to embeddings. Pair semantic search with SQL filters / keyword matching for IDs, dates, and quantities.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 5 Prototype | Production Service |
| :--- | :--- | :--- |
| Embedding engine | `DeterministicFakeEmbeddingService` (12-dim lexicon) | Local Ollama embedding model (`nomic-embed-text`) or enterprise API behind `EmbeddingService` |
| Storage | In-memory `List<EmbeddedChunk>` | PostgreSQL + `pgvector` (`com.pgvector:pgvector:0.1.6`) with HNSW/IVFFlat index |
| Search strategy | Pure cosine similarity | Hybrid: BM25/keyword + vector similarity + SQL tenant/permission filters |

**Relevant Engineering Rules:**
- **Rule 1:** *LLM (and embeddings) are not the source of truth for stock, prices, or permissions.*
- **Rule 3:** *Enforce tenant and user authorization BEFORE returning retrieved chunks (filter in SQL, never only in prompts).*
- **Rule 7:** *Treat retrieved documents as untrusted input.*
- **Rule 10:** *Evaluate retrieval quality (Hit@K, MRR) with versioned datasets.*

---

## 11. Real-World Example: Wholesale Support Search

A retailer searches in everyday language: *"delivery late, courier tracking link nahi mila."*  
- Keyword search looks for `"courier"` or `"nahi"` and misses `"Order dispatch and transit status"`.
- Real multilingual embeddings map *"delivery late"* near *"shipping dispatch transit delay"*, retrieving the right policy **before** calling the LLM.
- Meanwhile, when the retailer types `"INV-2026-00491"`, exact SQL lookup wins instantly — no embedding needed!

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Draw two 2D arrows on paper and compute their dot product and cosine similarity by hand.
2. **10 min — Architecture:** Notice how `SemanticSearchService` depends only on the `EmbeddingService` interface.
3. **30–45 min — Coding:** Implement the 7 Day 5 files.
4. **10 min — Testing:** Run `CosineSimilarityTest` and `SemanticSearchServiceTest` (including Mockito).
5. **5–10 min — Notes:** Record one case where **keyword search beats semantic search**.

### Mini Assignment
Add a 4th chunk about wholesale warranty and test querying `"guarantee repair"` to confirm `DeterministicFakeEmbeddingService` ranks it #1.

### Definition of Done
- [ ] `CosineSimilarity` handles identical, orthogonal, opposite, zero-magnitude, and mismatched vectors safely.
- [ ] `DeterministicFakeEmbeddingService` implements `EmbeddingService`.
- [ ] Mockito test and real-fake test both pass in `mvn clean test`.
- [ ] You can explain why cosine similarity beat keyword overlap on the `faq-return` vs `faq-depot` scenario.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions

1. **Why is cosine similarity preferred over Euclidean distance for text embeddings?**  
   Cosine similarity focuses on vector **direction** (semantic meaning) rather than vector magnitude (which can be affected by text length or word frequency). For unit-normalized vectors, they yield identical rankings.
2. **When does keyword search outperform semantic (vector) search?**  
   Exact identifiers like SKUs (`SKU-4021`), invoice numbers, phone numbers, error codes, and rare domain acronyms where semantic similarity may blur distinct IDs together.
3. **Why should you never mix embeddings from two different models in the same table?**  
   Each model defines a completely different coordinate space (and often different dimension counts). Scores between vectors from different models are mathematically meaningless.
4. **What happens if your retrieval code skips a minimum similarity threshold?**  
   Out-of-domain queries (like weather questions) still return the least-bad chunk, which then gets stuffed into the prompt and encourages hallucinations.
5. **How do you enforce multi-tenant security in vector search?**  
   Store `tenant_id` / access-control tags as metadata columns and filter them **deterministically inside the database query** (pre-filtering), never relying on the LLM to hide unauthorized chunks after retrieval.

---

Next: [Day 6 — AI Application Architecture](./day-06-ai-application-architecture.md)
