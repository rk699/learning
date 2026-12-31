# Day 10 — Document Ingestion & Chunking Strategies (Apache Tika, Overlap & Metadata)

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 10 of 30 |
| **Estimated Study Time** | 2.5–3 hours (Tika parsing + SHA-256 dedup + chunkers + offline tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Apache Tika` |
| **Deliverable** | Idempotent dual-framework **Document Ingestion & Chunking Pipeline** supporting PDF/DOCX/HTML/TXT parsing, text normalization, **SHA-256 deduplication / incremental re-indexing**, **markdown-heading & recursive chunking with overlap**, **ACL metadata enrichment**, and **`TokenCountBatchingStrategy`** |
| **Navigation** | [← Day 9](./day-09-embeddings-and-vector-similarity-ollama.md) · [Course Index](./README.md) · [Day 11 →](./day-11-vector-stores-pgvector-spring-ai-langchain4j.md) |

---

## Learning Objectives

By the end of Day 10, you will be able to:

1. Extract clean text from **PDF, DOCX, HTML, and TXT** files safely using **Apache Tika** (`TikaDocumentReader` in Spring AI, `ApacheTikaDocumentParser` in LangChain4j) while enforcing file-size and MIME guards.
2. Normalize messy extracted text (Unicode NFC, line breaks, soft hyphens, repeated spaces) and compute **SHA-256 content hashes** for **idempotent deduplication and incremental re-indexing**.
3. Compare **fixed-size**, **recursive/paragraph**, **sentence**, and **markdown-heading** chunking — and choose chunk size + overlap deliberately.
4. Enrich every chunk with mandatory governance metadata (`tenantId`, `docId`, `sourceFile`, `effectiveDate`, `aclRole`, `chunkIndex`, `contentHash`).
5. Protect embedding APIs and Ollama context caps using Spring AI's **`TokenCountBatchingStrategy`**.

---

## 1. Core Concepts

### 1.1 Garbage In, Garbage Out (Why Ingestion Determines 70% of RAG Quality)

Most teams spend weeks tuning prompts when their RAG answers are actually broken at ingestion time:

- **Broken PDF text:** Words split across lines (`"re-\nfund"`), headers/footers repeated on every chunk, invisible null bytes.
- **Too-large chunks (3,000+ tokens):** Embedding blurs five unrelated policy sections into one averaged vector; irrelevant text fills `num_ctx`.
- **Too-small chunks (30 tokens):** A rule like `"Not eligible after 14 days"` loses its subject (`"International hardware orders"`).
- **Duplicate indexing:** Re-running the nightly job inserts every PDF a second time — pushing the same chunk into top-1, top-2, and top-3!
- **Missing ACL metadata:** Public support chats retrieve HR salary PDFs because `aclRole` and `tenantId` were never stamped onto chunks.

### 1.2 Comparing Chunking Strategies

| Strategy | Split Boundary | Pros | Cons | Best Fit |
| :--- | :--- | :--- | :--- | :--- |
| **Fixed-Size (char/token)** | Hard count `N` with overlap `O` | Fast, deterministic size | Cuts mid-sentence and mid-table | Unstructured OCR dumps without punctuation |
| **Sentence Window** | `.`, `?`, `!` boundaries | Preserves grammatical statements | Vulnerable to abbreviations (`Mr.`, `Inc.`, `14.5`) | FAQs, customer emails, transcripts |
| **Recursive / Paragraph** | `\n\n` → `\n` → sentence → space | Keeps related paragraphs intact, falls back gracefully | Slightly variable chunk lengths | **General enterprise PDFs, SOPs, DOCX** |
| **Markdown-Heading / Structural** | `#`, `##`, `###` sections + recursive fallback | Keeps section title attached to every child chunk! | Requires structured/markdown source | **Policy manuals, runbooks, API docs, wikis** |

### 1.3 Chunk Size & Overlap Tradeoffs

Rule of thumb for `nomic-embed-text` + local `qwen3:4b` (`num_ctx: 4096`):

- **Target chunk size:** `300–500` tokens (`~1,200–2,000` chars) for policy prose.
- **Overlap:** `10%–15%` (`~40–75` tokens / `~150–250` chars) so facts straddling a boundary appear complete in at least one chunk.
- **Why overlap isn't free:** Increasing overlap from `0%` to `50%` roughly **doubles** chunk count, embedding CPU time, pgvector disk/RAM, and redundant prompt context!

```text
Chunk 0: [---- A ----][---- B ----][OVLP]
Chunk 1:                     [OVLP][---- C ----][---- D ----][OVLP]
Chunk 2:                                               [OVLP][---- E ----]
```

### 1.4 SHA-256 Deduplication & Incremental Re-Indexing

Treat document ingestion like an **idempotent ETL pipeline**:

1. Normalize extracted text **first** (so trivial CRLF vs LF differences don't trigger pointless re-embedding).
2. Compute `contentHash = SHA-256(normalizedText)`.
3. Look up the document registry by `(tenantId, docId)`:
   - **Unchanged hash:** `SKIP` — zero wasted embedding calls!
   - **New document:** Chunk, stamp metadata + `contentHash`, embed, insert, save registry entry.
   - **Updated hash (policy v2):** **Delete all old chunks for `(tenantId, docId)` first**, then insert new chunks and update the registry entry atomically — so v1 and v2 **never coexist** and contradict each other!

### 1.5 Mandatory Chunk Metadata Contract

Every chunk stored in a vector DB (Day 11) must carry structured metadata for filtering, citations (Day 12), and compliance:

| Metadata Key | Example Value | Purpose |
| :--- | :--- | :--- |
| `tenantId` | `"tenant-acme"` | Hard multi-tenant isolation |
| `docId` | `"POL-REFUND-2026"` | Human-readable citation anchor (`[POL-REFUND-2026#c2]`) |
| `sourceFile` | `"refund-policy-v2.pdf"` | Audit lineage |
| `effectiveDate` | `"2026-01-01"` | Filter out expired policies (`effectiveDate <= today`) |
| `aclRole` | `"SUPPORT_AGENT"` | Role-based retrieval filtering (`ROLE_HR` vs `PUBLIC`) |
| `chunkIndex` | `2` | Deterministic ordering & citation anchor |
| `contentHash` | `"9f86d0..."` | Drift/dedup verification |
| `sectionTitle` | `"International Returns"` | Contextual header prepended to chunk text |

### 1.6 When NOT to Chunk Blindly

- **Small structured tables / pricing sheets:** Splitting row 12 away from its header row renders `"$45.00"` meaningless. Convert rows into self-contained records or store in PostgreSQL!
- **Short FAQs (< 150 tokens each):** Keep one Q+A pair per chunk so answers never split from their question.
- **Legal clauses with cross-references:** Preserve clause numbers and prepend section headings into the chunk body before embedding.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 How Apache Tika Parses Binary Formats

Apache Tika wraps format-specific Java parsers (`PDFBox` for PDFs, `Apache POI` for DOCX/XLSX, `TagSoup`/`JSoup` for HTML, UTF-8 readers for TXT) behind a single `AutoDetectParser` using **magic bytes** (not just file extension!).

```text
InputStream ──► Tika magic-byte MIME detection ──► PDFBox / POI / HTML SAX handler ──► Plain text + metadata
```

**Production Security Warnings for Tika:**
1. **Zip bombs & heap OOM:** A 20 KB compressed DOCX/PDF can decompress into gigabytes. Enforce upload byte caps (e.g., `10 MB`) and parser write limits (`BodyContentHandler(maxChars)` in custom setups or Spring AI/LC4j config) before parsing!
2. **Untrusted file types:** Allow-list MIME types (`application/pdf`, `application/vnd.openxmlformats-officedocument.wordprocessingml.document`, `text/html`, `text/plain`).
3. **Scanned PDFs (image-only):** Tika returns **empty text** unless OCR (e.g., Tesseract) is installed. Always reject or quarantine extracted documents whose normalized text is `< 20` characters instead of indexing blank vectors!

### 2.2 Spring AI `TikaDocumentReader` & `TokenCountBatchingStrategy`

- `org.springframework.ai.reader.tika.TikaDocumentReader(Resource)` returns `List<Document>` containing full extracted text plus Tika metadata (`source`, etc.).
- When calling `vectorStore.add(chunks)` (Day 11), Spring AI passes your chunk list through a **`BatchingStrategy`**:
  - **`TokenCountBatchingStrategy`** estimates token count per chunk (via `jtokkit` / `EncodingType`), reserves a safety buffer (`default 10%`), and splits a 200-chunk list into sub-batches that **never exceed the embedding model's max input token limit** (e.g., `8191` tokens or a lower configured value for local CPU batching like `2048`!).
  - It throws `IllegalArgumentException` if a **single chunk** alone exceeds the limit — catching chunking bugs early!

### 2.3 LangChain4j `ApacheTikaDocumentParser` & `DocumentSplitters`

- `dev.langchain4j.data.document.parser.apache.tika.ApacheTikaDocumentParser` implements `DocumentParser.parse(InputStream)` and returns a LangChain4j `Document` (`text()` + `Metadata`).
- `DocumentSplitters.recursive(maxSegmentSizeInChars, maxOverlapSizeInChars)` splits hierarchically: paragraphs → lines → sentences → words → characters.
- Prepending `[Document: docId | Section: heading]` **inside the chunk text** (not just metadata) lets both the embedding model AND the LLM read the heading even when the chunk lands deep in a long policy!

---

## 3. Real-World Enterprise Examples

### Example 1: HR & Compliance Policy Ingestion Portal
- **Deterministic Java:** Validates upload size (`<= 10 MB`) and MIME allow-list; parses via Apache Tika; normalizes text; computes SHA-256 hash; stamps `aclRole = "HR_ONLY"` (or `"ALL_EMPLOYEES"`) and `effectiveDate`; deletes superseded policy chunks on re-upload.
- **Chunker:** Markdown-heading splitter keeps `"Section 4.2 — Parental Leave"` attached to every child paragraph.
- **Batching:** `TokenCountBatchingStrategy` batches at `2,048` tokens per Ollama call so CPU RAM stays flat.
- **Human Gate:** Legal owner approves `effectiveDate` and `aclRole` before moving a draft policy from `STAGING` to `ACTIVE`.

### Example 2: Customer-Facing Product Manual Sync (Nightly Job)
- **Deterministic Java:** Crawls 1,200 HTML/PDF manuals nightly, compares SHA-256 against `document_ingestion_registry`; only **~15 changed files** get re-chunked and re-embedded (saving 98.7% of compute!).
- **Tika:** Strips HTML `<script>`, `<style>`, and navigation chrome into clean body text.
- **Embedding Model:** Runs on normalized chunks only for `INSERT` and `UPDATE` statuses.
- **Human Gate:** Alerts SRE if more than 20% of documents return empty text after a CMS template change.

### Example 3: Enterprise Vendor Contract Archive
- **Deterministic Java:** Stamps `tenantId`, `vendorCode`, and `expiryDate` on every chunk; flags scanned image-only PDFs for OCR review queue rather than indexing empty strings.
- **Chunker:** Recursive chunking (`1,400` chars, `200` overlap) preserves multi-clause indemnity paragraphs.
- **Human Gate:** Paralegal verifies extracted OCR text before indexing into the contract RAG store.

---

## 4. Architecture

### 4.1 Idempotent Ingestion & Chunking Pipeline

```mermaid
flowchart LR
    File["Raw File (PDF / DOCX / HTML / TXT)"] --> Guard["Size + MIME Guard"]
    Guard --> Tika["Apache Tika Parser (Text Extraction)"]
    Tika --> Norm["TextNormalizer (NFC + Soft Hyphens + Collapse)"]
    Norm --> Hash["SHA-256 Content Hash"]
    Hash --> Reg{"Registry Check (tenantId + docId)"}
    Reg -->|"Unchanged"| Skip["SKIP (0 Embedding Calls)"]
    Reg -->|"New / Modified"| Delete["Delete Stale Chunks (if Modified)"]
    Delete --> Chunk["Chunker (Markdown-Heading / Recursive + Overlap)"]
    Chunk --> Meta["Enrich Metadata (tenantId, docId, aclRole, effectiveDate)"]
    Meta --> Batch["TokenCountBatchingStrategy (Safe Sub-Batches)"]
    Batch --> Out["Ready for Embedding & Vector Store (Day 11)"]
```

### 4.2 Multi-Module Package Layout

```text
code/day-10/
├── pom.xml
├── day10-spring-ai/
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/agentic/day10/springai/
│       │   ├── Day10SpringAiApplication.java
│       │   ├── ingestion/
│       │   │   ├── TextNormalizer.java
│       │   │   ├── ContentHasher.java
│       │   │   ├── DocumentMetadataSpec.java
│       │   │   ├── IngestionResult.java
│       │   │   ├── InMemoryIngestionRegistry.java
│       │   │   ├── MarkdownHeadingChunker.java
│       │   │   ├── RecursiveTextChunker.java
│       │   │   └── SpringAiIngestionPipeline.java
│       └── test/java/com/agentic/day10/springai/
│           ├── ChunkerAndNormalizerTest.java
│           └── SpringAiIngestionPipelineTest.java
└── day10-langchain4j/
    ├── pom.xml
    └── src/
        ├── main/java/com/agentic/day10/lc4j/
        │   ├── Day10LangChain4jApplication.java
        │   └── ingestion/
        │       ├── TextNormalizer.java
        │       ├── ContentHasher.java
        │       ├── DocumentMetadataSpec.java
        │       └── LangChain4jIngestionPipeline.java
        └── test/java/com/agentic/day10/lc4j/
            └── LangChain4jIngestionPipelineTest.java
```

---

## 5. Complete Runnable Code

### 5.1 Parent `code/day-10/pom.xml`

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

    <groupId>com.agentic.course</groupId>
    <artifactId>day-10-parent</artifactId>
    <version>1.0.0</version>
    <packaging>pom</packaging>

    <modules>
        <module>day10-spring-ai</module>
        <module>day10-langchain4j</module>
    </modules>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
        <langchain4j.version>1.25.0-beta35</langchain4j.version>
    </properties>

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
</project>
```

---

### 5.2 Module A — Spring AI (`day10-spring-ai`)

#### `day10-spring-ai/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-10-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day10-spring-ai</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-tika-document-reader</artifactId>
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
</project>
```

#### `Day10SpringAiApplication.java`

```java
package com.agentic.day10.springai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day10SpringAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day10SpringAiApplication.class, args);
    }
}
```

#### `ingestion/TextNormalizer.java`

```java
package com.agentic.day10.springai.ingestion;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Cleans Apache Tika output before hashing and chunking so formatting noise
 * neither breaks sentences nor triggers false SHA-256 re-indexing.
 */
public final class TextNormalizer {

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final Pattern HYPHENATED_WRAP = Pattern.compile("(\\p{L})-\\n(\\p{L})");
    private static final Pattern MULTI_SPACE = Pattern.compile("[ \\t]{2,}");
    private static final Pattern EXCESS_NEWLINES = Pattern.compile("\\n{3,}");

    private TextNormalizer() {}

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC);
        text = text.replace("\r\n", "\n").replace("\r", "\n");
        text = text.replace("\u00AD", ""); // soft hyphen
        text = CONTROL_CHARS.matcher(text).replaceAll("");
        text = HYPHENATED_WRAP.matcher(text).replaceAll("$1$2");
        text = MULTI_SPACE.matcher(text).replaceAll(" ");
        text = EXCESS_NEWLINES.matcher(text).replaceAll("\n\n");
        return text.trim();
    }
}
```

#### `ingestion/ContentHasher.java`

```java
package com.agentic.day10.springai.ingestion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ContentHasher {

    private ContentHasher() {}

    public static String sha256(String normalizedText) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(normalizedText.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
```

#### `ingestion/DocumentMetadataSpec.java` & `ingestion/IngestionResult.java`

```java
package com.agentic.day10.springai.ingestion;

import java.time.LocalDate;
import java.util.Objects;

public record DocumentMetadataSpec(
        String tenantId,
        String docId,
        String sourceFile,
        LocalDate effectiveDate,
        String aclRole) {

    public DocumentMetadataSpec {
        Objects.requireNonNull(tenantId, "tenantId required");
        Objects.requireNonNull(docId, "docId required");
        Objects.requireNonNull(sourceFile, "sourceFile required");
        Objects.requireNonNull(effectiveDate, "effectiveDate required");
        Objects.requireNonNull(aclRole, "aclRole required");
    }

    public String registryKey() {
        return tenantId + "::" + docId;
    }
}
```

```java
package com.agentic.day10.springai.ingestion;

import org.springframework.ai.document.Document;

import java.util.List;

public record IngestionResult(
        Status status,
        String docId,
        String contentHash,
        int chunkCount,
        int batchCount,
        List<Document> chunks) {

    public enum Status {
        INDEXED,
        REINDEXED,
        SKIPPED_UNCHANGED,
        REJECTED_EMPTY
    }
}
```

#### `ingestion/InMemoryIngestionRegistry.java`

```java
package com.agentic.day10.springai.ingestion;

import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active contentHash + stored chunks per (tenantId, docId).
 * Replace with PostgreSQL table {@code document_ingestion_registry} in production.
 */
public class InMemoryIngestionRegistry {

    private final Map<String, String> hashes = new ConcurrentHashMap<>();
    private final Map<String, List<Document>> activeChunks = new ConcurrentHashMap<>();

    public Optional<String> findHash(String registryKey) {
        return Optional.ofNullable(hashes.get(registryKey));
    }

    public void replace(String registryKey, String newHash, List<Document> newChunks) {
        activeChunks.put(registryKey, List.copyOf(newChunks));
        hashes.put(registryKey, newHash);
    }

    public List<Document> getChunks(String registryKey) {
        return activeChunks.getOrDefault(registryKey, List.of());
    }
}
```

#### `ingestion/RecursiveTextChunker.java`

```java
package com.agentic.day10.springai.ingestion;

import java.util.ArrayList;
import java.util.List;

/**
 * Recursive paragraph -> line -> sentence -> character chunker with overlap.
 */
public class RecursiveTextChunker {

    private final int maxChunkChars;
    private final int overlapChars;

    public RecursiveTextChunker(int maxChunkChars, int overlapChars) {
        if (maxChunkChars < 50) {
            throw new IllegalArgumentException("maxChunkChars must be >= 50");
        }
        if (overlapChars < 0 || overlapChars >= maxChunkChars / 2) {
            throw new IllegalArgumentException("overlapChars must be in [0, maxChunkChars/2)");
        }
        this.maxChunkChars = maxChunkChars;
        this.overlapChars = overlapChars;
    }

    public List<String> split(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String trimmed = text.trim();
        if (trimmed.length() <= maxChunkChars) {
            return List.of(trimmed);
        }

        List<String> units = splitIntoUnits(trimmed);
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        for (String unit : units) {
            if (current.length() > 0 && current.length() + unit.length() + 1 > maxChunkChars) {
                String finalized = current.toString().trim();
                chunks.add(finalized);
                String tail = overlapTail(finalized);
                current.setLength(0);
                if (!tail.isEmpty()) {
                    current.append(tail).append(" ");
                }
            }
            if (unit.length() > maxChunkChars) {
                flushAndHardSplit(current, unit, chunks);
            } else {
                if (current.length() > 0 && !current.toString().endsWith(" ")) {
                    current.append("\n");
                }
                current.append(unit);
            }
        }
        if (!current.toString().trim().isEmpty()) {
            chunks.add(current.toString().trim());
        }
        return chunks;
    }

    private List<String> splitIntoUnits(String text) {
        List<String> units = new ArrayList<>();
        for (String para : text.split("\\n\\n+")) {
            String p = para.trim();
            if (p.isEmpty()) {
                continue;
            }
            if (p.length() <= maxChunkChars) {
                units.add(p);
            } else {
                for (String sentence : p.split("(?<=[.!?])\\s+")) {
                    if (!sentence.isBlank()) {
                        units.add(sentence.trim());
                    }
                }
            }
        }
        return units;
    }

    private void flushAndHardSplit(StringBuilder current, String oversized, List<String> chunks) {
        if (!current.toString().trim().isEmpty()) {
            chunks.add(current.toString().trim());
            current.setLength(0);
        }
        int step = maxChunkChars - overlapChars;
        for (int start = 0; start < oversized.length(); start += step) {
            int end = Math.min(oversized.length(), start + maxChunkChars);
            chunks.add(oversized.substring(start, end).trim());
            if (end == oversized.length()) {
                break;
            }
        }
    }

    private String overlapTail(String text) {
        if (overlapChars == 0 || text.isEmpty()) {
            return "";
        }
        int start = Math.max(0, text.length() - overlapChars);
        String tail = text.substring(start);
        int firstSpace = tail.indexOf(' ');
        if (start > 0 && firstSpace > 0 && firstSpace < tail.length() - 1) {
            return tail.substring(firstSpace + 1).trim();
        }
        return tail.trim();
    }
}
```

#### `ingestion/MarkdownHeadingChunker.java`

```java
package com.agentic.day10.springai.ingestion;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits markdown documents at #, ##, ### headings first, then recursively
 * splits oversized sections while keeping the section heading attached.
 */
public class MarkdownHeadingChunker {

    private static final Pattern HEADING = Pattern.compile("^(#{1,3})\\s+(.+)$");
    private final RecursiveTextChunker fallbackChunker;

    public MarkdownHeadingChunker(int maxChunkChars, int overlapChars) {
        this.fallbackChunker = new RecursiveTextChunker(maxChunkChars, overlapChars);
    }

    public List<SectionChunk> split(String markdown) {
        if (markdown == null || markdown.isBlank()) {
            return List.of();
        }
        List<SectionChunk> results = new ArrayList<>();
        String currentHeading = "Overview";
        StringBuilder body = new StringBuilder();

        for (String line : markdown.split("\\n")) {
            Matcher m = HEADING.matcher(line.trim());
            if (m.matches()) {
                emitSection(currentHeading, body.toString(), results);
                currentHeading = m.group(2).trim();
                body.setLength(0);
            } else {
                body.append(line).append("\n");
            }
        }
        emitSection(currentHeading, body.toString(), results);
        return results;
    }

    private void emitSection(String heading, String body, List<SectionChunk> out) {
        String cleaned = body.trim();
        if (cleaned.isEmpty()) {
            return;
        }
        for (String part : fallbackChunker.split(cleaned)) {
            out.add(new SectionChunk(heading, part));
        }
    }

    public record SectionChunk(String sectionTitle, String content) {}
}
```

#### `ingestion/SpringAiIngestionPipeline.java`

```java
package com.agentic.day10.springai.ingestion;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.TokenCountBatchingStrategy;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Full Spring AI ingestion pipeline:
 * TikaDocumentReader -> TextNormalizer -> SHA-256 Dedup -> Heading/Recursive Chunking
 * -> ACL Metadata Enrichment -> TokenCountBatchingStrategy batching.
 */
@Service
public class SpringAiIngestionPipeline {

    private static final int MIN_TEXT_LENGTH = 20;
    private static final int MAX_BYTES = 10 * 1024 * 1024; // 10 MB upload cap

    private final InMemoryIngestionRegistry registry;
    private final MarkdownHeadingChunker chunker;
    private final BatchingStrategy batchingStrategy;

    public SpringAiIngestionPipeline() {
        this(new InMemoryIngestionRegistry(),
                new MarkdownHeadingChunker(1200, 150),
                new TokenCountBatchingStrategy());
    }

    public SpringAiIngestionPipeline(
            InMemoryIngestionRegistry registry,
            MarkdownHeadingChunker chunker,
            BatchingStrategy batchingStrategy) {
        this.registry = registry;
        this.chunker = chunker;
        this.batchingStrategy = batchingStrategy;
    }

    public IngestionResult ingest(Resource resource, DocumentMetadataSpec spec) throws java.io.IOException {
        long size = resource.contentLength();
        if (size > MAX_BYTES) {
            throw new IllegalArgumentException("Document exceeds 10 MB safety cap: " + size);
        }

        TikaDocumentReader reader = new TikaDocumentReader(resource);
        String rawText = reader.get().stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n\n"));

        return ingestRawText(rawText, spec);
    }

    public IngestionResult ingestRawText(String rawText, DocumentMetadataSpec spec) {
        String normalized = TextNormalizer.normalize(rawText);
        if (normalized.length() < MIN_TEXT_LENGTH) {
            return new IngestionResult(
                    IngestionResult.Status.REJECTED_EMPTY, spec.docId(), "", 0, 0, List.of());
        }

        String hash = ContentHasher.sha256(normalized);
        Optional<String> existingHash = registry.findHash(spec.registryKey());
        if (existingHash.isPresent() && existingHash.get().equals(hash)) {
            return new IngestionResult(
                    IngestionResult.Status.SKIPPED_UNCHANGED, spec.docId(), hash, 0, 0, List.of());
        }

        List<MarkdownHeadingChunker.SectionChunk> parts = chunker.split(normalized);
        List<Document> enriched = new ArrayList<>(parts.size());
        for (int i = 0; i < parts.size(); i++) {
            MarkdownHeadingChunker.SectionChunk part = parts.get(i);
            String chunkId = spec.tenantId() + "::" + spec.docId() + "#c" + i;
            String bodyWithContext = "[" + spec.docId() + " | " + part.sectionTitle() + "]\n"
                    + part.content();

            Map<String, Object> metadata = new HashMap<>();
            metadata.put("tenantId", spec.tenantId());
            metadata.put("docId", spec.docId());
            metadata.put("sourceFile", spec.sourceFile());
            metadata.put("effectiveDate", spec.effectiveDate().toString());
            metadata.put("aclRole", spec.aclRole());
            metadata.put("chunkIndex", i);
            metadata.put("sectionTitle", part.sectionTitle());
            metadata.put("contentHash", hash);
            enriched.add(new Document(chunkId, bodyWithContext, metadata));
        }

        // TokenCountBatchingStrategy partitions chunks safely underneath provider token limits.
        List<List<Document>> batches = batchingStrategy.batch(enriched);
        registry.replace(spec.registryKey(), hash, enriched);

        IngestionResult.Status status = existingHash.isPresent()
                ? IngestionResult.Status.REINDEXED
                : IngestionResult.Status.INDEXED;
        return new IngestionResult(status, spec.docId(), hash, enriched.size(), batches.size(), enriched);
    }
}
```

#### Spring AI Offline Tests

**`ChunkerAndNormalizerTest.java`**

```java
package com.agentic.day10.springai;

import com.agentic.day10.springai.ingestion.MarkdownHeadingChunker;
import com.agentic.day10.springai.ingestion.RecursiveTextChunker;
import com.agentic.day10.springai.ingestion.TextNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkerAndNormalizerTest {

    @Test
    void normalizesHyphenationLineEndingsAndExtraSpaces() {
        String raw = "Re-\nfund   policy\r\n\r\n\r\nfor\u00AD  hard-\nware.\u0000";
        assertThat(TextNormalizer.normalize(raw)).isEqualTo("Refund policy\n\nfor hardware.");
    }

    @Test
    void preservesOverlapAcrossRecursiveBoundaries() {
        RecursiveTextChunker chunker = new RecursiveTextChunker(120, 30);
        String text = "Alpha rule explains domestic returns clearly. "
                + "Beta rule covers damaged packaging proof requirements. "
                + "Gamma rule defines restocking fees for opened boxes. "
                + "Delta rule specifies refund settlement timing.";

        List<String> chunks = chunker.split(text);
        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        // Second chunk repeats trailing words from first chunk for boundary recall
        String firstTailWord = chunks.get(0).substring(chunks.get(0).lastIndexOf(' ') + 1);
        assertThat(chunks.get(1)).contains(firstTailWord);
    }

    @Test
    void attachesSectionTitlesInMarkdownHeadingChunker() {
        String md = """
                # Domestic Returns
                Return unopened domestic orders within 14 days for a full refund.

                ## International Returns
                Cross-border orders require customs pre-authorization and incur return freight.
                """;
        List<MarkdownHeadingChunker.SectionChunk> sections = new MarkdownHeadingChunker(500, 50).split(md);
        assertThat(sections).hasSize(2);
        assertThat(sections.get(0).sectionTitle()).isEqualTo("Domestic Returns");
        assertThat(sections.get(1).sectionTitle()).isEqualTo("International Returns");
    }
}
```

**`SpringAiIngestionPipelineTest.java`**

```java
package com.agentic.day10.springai;

import com.agentic.day10.springai.ingestion.DocumentMetadataSpec;
import com.agentic.day10.springai.ingestion.InMemoryIngestionRegistry;
import com.agentic.day10.springai.ingestion.IngestionResult;
import com.agentic.day10.springai.ingestion.MarkdownHeadingChunker;
import com.agentic.day10.springai.ingestion.SpringAiIngestionPipeline;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.TokenCountBatchingStrategy;
import org.springframework.core.io.ByteArrayResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class SpringAiIngestionPipelineTest {

    @Test
    void parsesHtmlWithTikaDeduplicatesAndReindexesOnChange() throws IOException {
        InMemoryIngestionRegistry registry = new InMemoryIngestionRegistry();
        SpringAiIngestionPipeline pipeline = new SpringAiIngestionPipeline(
                registry, new MarkdownHeadingChunker(600, 80), new TokenCountBatchingStrategy());

        DocumentMetadataSpec spec = new DocumentMetadataSpec(
                "tenant-acme", "POL-REFUND", "refund.html",
                LocalDate.of(2026, 1, 1), "SUPPORT_AGENT");

        byte[] htmlV1 = ("<html><body><h1>Refund Policy</h1>"
                + "<p>All defective hardware orders qualify for return within 14 calendar days.</p>"
                + "</body></html>").getBytes(StandardCharsets.UTF_8);

        IngestionResult first = pipeline.ingest(new ByteArrayResource(htmlV1), spec);
        assertThat(first.status()).isEqualTo(IngestionResult.Status.INDEXED);
        assertThat(first.chunkCount()).isEqualTo(1);
        assertThat(first.batchCount()).isEqualTo(1);
        assertThat(first.chunks().get(0).getMetadata())
                .containsEntry("tenantId", "tenant-acme")
                .containsEntry("docId", "POL-REFUND")
                .containsEntry("aclRole", "SUPPORT_AGENT");

        // Re-ingesting identical content skips embedding completely!
        IngestionResult duplicate = pipeline.ingest(new ByteArrayResource(htmlV1), spec);
        assertThat(duplicate.status()).isEqualTo(IngestionResult.Status.SKIPPED_UNCHANGED);
        assertThat(duplicate.chunkCount()).isZero();

        // Modified policy replaces old chunks cleanly.
        byte[] htmlV2 = ("<html><body><h1>Refund Policy</h1>"
                + "<p>All defective hardware orders qualify for return within 30 calendar days.</p>"
                + "</body></html>").getBytes(StandardCharsets.UTF_8);
        IngestionResult updated = pipeline.ingest(new ByteArrayResource(htmlV2), spec);
        assertThat(updated.status()).isEqualTo(IngestionResult.Status.REINDEXED);
        assertThat(updated.contentHash()).isNotEqualTo(first.contentHash());
        assertThat(registry.getChunks(spec.registryKey()).get(0).getText()).contains("30 calendar days");
    }

    @Test
    void rejectsScannedEmptyDocument() {
        SpringAiIngestionPipeline pipeline = new SpringAiIngestionPipeline();
        DocumentMetadataSpec spec = new DocumentMetadataSpec(
                "tenant-acme", "SCAN-EMPTY", "scan.pdf", LocalDate.of(2026, 2, 1), "PUBLIC");

        IngestionResult result = pipeline.ingestRawText("   \n  ", spec);
        assertThat(result.status()).isEqualTo(IngestionResult.Status.REJECTED_EMPTY);
    }
}
```

---

### 5.3 Module B — LangChain4j (`day10-langchain4j`)

#### `day10-langchain4j/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-10-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day10-langchain4j</artifactId>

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
            <artifactId>langchain4j-document-parser-apache-tika</artifactId>
            <version>${langchain4j.version}</version>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `Day10LangChain4jApplication.java`

```java
package com.agentic.day10.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day10LangChain4jApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day10LangChain4jApplication.class, args);
    }
}
```

#### `ingestion/TextNormalizer.java`, `ContentHasher.java`, `DocumentMetadataSpec.java`

```java
package com.agentic.day10.lc4j.ingestion;

import java.text.Normalizer;

public final class TextNormalizer {

    private TextNormalizer() {}

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return Normalizer.normalize(raw, Normalizer.Form.NFC)
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .replace("\u00AD", "")
                .replaceAll("(\\p{L})-\\n(\\p{L})", "$1$2")
                .replaceAll("[ \\t]{2,}", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }
}
```

```java
package com.agentic.day10.lc4j.ingestion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class ContentHasher {

    private ContentHasher() {}

    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
```

```java
package com.agentic.day10.lc4j.ingestion;

import java.time.LocalDate;
import java.util.Objects;

public record DocumentMetadataSpec(
        String tenantId,
        String docId,
        String sourceFile,
        LocalDate effectiveDate,
        String aclRole) {

    public DocumentMetadataSpec {
        Objects.requireNonNull(tenantId, "tenantId required");
        Objects.requireNonNull(docId, "docId required");
        Objects.requireNonNull(sourceFile, "sourceFile required");
        Objects.requireNonNull(effectiveDate, "effectiveDate required");
        Objects.requireNonNull(aclRole, "aclRole required");
    }

    public String registryKey() {
        return tenantId + "::" + docId;
    }
}
```

#### `ingestion/LangChain4jIngestionPipeline.java`

```java
package com.agentic.day10.lc4j.ingestion;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.parser.apache.tika.ApacheTikaDocumentParser;
import dev.langchain4j.data.document.splitter.DocumentSplitters;
import dev.langchain4j.data.segment.TextSegment;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LangChain4j Apache Tika + recursive DocumentSplitter pipeline
 * with SHA-256 deduplication and strict ACL metadata stamping.
 */
public class LangChain4jIngestionPipeline {

    private final ApacheTikaDocumentParser parser = new ApacheTikaDocumentParser();
    private final DocumentSplitter splitter;
    private final Map<String, String> hashes = new ConcurrentHashMap<>();

    public LangChain4jIngestionPipeline(int maxSegmentChars, int overlapChars) {
        this.splitter = DocumentSplitters.recursive(maxSegmentChars, overlapChars);
    }

    public List<TextSegment> parseAndChunkIfChanged(InputStream stream, DocumentMetadataSpec spec) {
        Document parsed = parser.parse(stream);
        String normalized = TextNormalizer.normalize(parsed.text());
        if (normalized.length() < 20) {
            return List.of();
        }
        String hash = ContentHasher.sha256(normalized);
        String previous = hashes.get(spec.registryKey());
        if (hash.equals(previous)) {
            return List.of(); // Unchanged -> skip embedding!
        }

        Metadata metadata = Metadata.from(Map.of(
                "tenantId", spec.tenantId(),
                "docId", spec.docId(),
                "sourceFile", spec.sourceFile(),
                "effectiveDate", spec.effectiveDate().toString(),
                "aclRole", spec.aclRole(),
                "contentHash", hash
        ));
        Document normalizedDoc = Document.from(normalized, metadata);
        List<TextSegment> rawSegments = splitter.split(normalizedDoc);

        List<TextSegment> enriched = new ArrayList<>(rawSegments.size());
        for (int i = 0; i < rawSegments.size(); i++) {
            TextSegment seg = rawSegments.get(i);
            Metadata segMeta = seg.metadata().copy().put("chunkIndex", i);
            enriched.add(TextSegment.from("[" + spec.docId() + "#c" + i + "]\n" + seg.text(), segMeta));
        }
        hashes.put(spec.registryKey(), hash);
        return enriched;
    }
}
```

#### LangChain4j Offline Test (`LangChain4jIngestionPipelineTest.java`)

```java
package com.agentic.day10.lc4j;

import com.agentic.day10.lc4j.ingestion.DocumentMetadataSpec;
import com.agentic.day10.lc4j.ingestion.LangChain4jIngestionPipeline;
import dev.langchain4j.data.segment.TextSegment;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LangChain4jIngestionPipelineTest {

    @Test
    void parsesRecursivelySplitsAndSkipsDuplicateDocument() {
        LangChain4jIngestionPipeline pipeline = new LangChain4jIngestionPipeline(180, 30);
        DocumentMetadataSpec spec = new DocumentMetadataSpec(
                "tenant-acme", "SLA-2026", "sla.html", LocalDate.of(2026, 3, 1), "SUPPORT_AGENT");

        String html = "<html><body>"
                + "<p>Severity 1 incidents receive an engineering response within 15 minutes around the clock.</p>"
                + "<p>Severity 2 incidents receive a response within 2 business hours during standard regional support windows.</p>"
                + "<p>Severity 3 inquiries are answered within 1 business day by the assigned account team.</p>"
                + "</body></html>";

        List<TextSegment> first = pipeline.parseAndChunkIfChanged(
                new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)), spec);
        assertThat(first.size()).isGreaterThanOrEqualTo(2);
        assertThat(first.get(0).metadata().getString("tenantId")).isEqualTo("tenant-acme");
        assertThat(first.get(0).metadata().getInteger("chunkIndex")).isEqualTo(0);
        assertThat(first.get(0).text()).startsWith("[SLA-2026#c0]");

        List<TextSegment> second = pipeline.parseAndChunkIfChanged(
                new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)), spec);
        assertThat(second).isEmpty();
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-10"
mvn test
```

Expected: All 3 test classes (`ChunkerAndNormalizerTest`, `SpringAiIngestionPipelineTest`, `LangChain4jIngestionPipelineTest`) execute real Apache Tika parsing, normalization, SHA-256 deduplication, and `TokenCountBatchingStrategy` batching **100% offline**!

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| Tika returns empty string for a PDF | Scanned image-only PDF without OCR | Quarantine `REJECTED_EMPTY` docs and route to OCR |
| Duplicate chunks appear in top-K | Re-ingested without deleting old `docId` chunks | Check SHA-256 registry & delete stale chunks before insert |
| `OutOfMemoryError` on upload | Huge PDF/DOCX zip bomb | Enforce `MAX_BYTES` cap before passing stream to Tika |
| `TokenCountBatchingStrategy` throws `IllegalArgumentException` | Single chunk exceeds embedding model max tokens | Reduce `maxChunkChars` (e.g., `1200` chars ≈ `300–350` tokens) |

---

## 7. Interview Questions & Model Answers (10 Questions)

**Q1. Why normalize extracted text *before* computing its SHA-256 hash?**  
So trivial CRLF/LF differences, soft hyphens, or trailing whitespace don't produce a new hash and trigger costly re-embedding of unchanged documents.

**Q2. What must happen when a policy PDF changes from v1 to v2 with the same `docId`?**  
Delete all existing v1 chunks for `(tenantId, docId)` before inserting v2 chunks (atomically if possible) and update the hash registry — otherwise both versions remain searchable and contradict each other.

**Q3. Why is markdown-heading chunking superior to fixed-size chunking for policy manuals?**  
It respects logical section boundaries and prepends the section title into every child chunk so neither the embedding vector nor the LLM loses context of which rule applies.

**Q4. What is the downside of setting chunk overlap to 50%?**  
It roughly doubles chunk count, embedding latency, vector storage RAM, and duplicate passages occupying scarce `topK` prompt slots. `10–15%` is typically optimal.

**Q5. How does `TokenCountBatchingStrategy` protect vector ingestion in Spring AI?**  
It partitions documents into token-bounded sub-batches (reserving a safety buffer below the model's context cap) and fails fast if any single chunk is too large to embed.

**Q6. What security risks come with running Apache Tika on untrusted user uploads?**  
Compressed archive bombs (zip bombs causing OOM/CPU DoS), XXE vulnerabilities on older XML parsers, and unexpected executable/macro MIME types. Enforce file size limits, MIME allow-lists, updated Tika versions, and isolated ingestion workers.

**Q7. Why stamp `aclRole`, `tenantId`, and `effectiveDate` on every chunk at ingestion time?**  
So vector retrieval can pre-filter unauthorized or expired documents *before* similarity ranking — preventing confidential cross-tenant or outdated-policy leakage.

**Q8. Why should tabular CSV/pricing sheets not be chunked with naive character splitting?**  
Child rows lose their column headers and currency units, making vectors meaningless and answers inaccurate. Store structured tables in SQL or emit self-contained row summaries.

**Q9. How do you detect scanned image-only PDFs automatically inside an ingestion pipeline?**  
Check extracted normalized text length (or text-per-page ratio) after Tika parsing; reject/quarantine docs below a threshold (e.g., `< 20` chars) to an OCR pipeline rather than indexing blanks.

**Q10. Contrast `TikaDocumentReader` (Spring AI) and `ApacheTikaDocumentParser` (LangChain4j).**  
`TikaDocumentReader` reads a Spring `Resource` into `List<Document>` inside Spring AI's ETL model (pair with `TokenCountBatchingStrategy`), while `ApacheTikaDocumentParser` parses an `InputStream` into a LangChain4j `Document` (pair with `DocumentSplitters.recursive`). Both wrap Apache Tika under the hood.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: MIME Allow-List & PDF Magic-Byte Check
Use Tika's `new org.apache.tika.Tika().detect(InputStream)` inside `SpringAiIngestionPipeline` to allow-list only `application/pdf`, `application/vnd.openxmlformats-officedocument.wordprocessingml.document`, `text/html`, and `text/plain` (reject `.exe`, `.zip`, `.sh` even if renamed to `.pdf`). Add an offline unit test passing fake script bytes disguised as `policy.pdf`.

### Assignment 2 — Core *(45 min)*: PostgreSQL/H2 `IngestionRegistry` Table
Replace `InMemoryIngestionRegistry` with a JDBC implementation backed by `document_ingestion_registry(tenant_id, doc_id, content_hash, chunk_count, updated_at PRIMARY KEY (tenant_id, doc_id))`. Verify with H2 that restart preserves SHA-256 dedup state.

### Assignment 3 — Architect Stretch *(60 min)*: Table-Aware HTML/Markdown Chunker
Extend `MarkdownHeadingChunker` so markdown tables (`| col1 | col2 |`) are never split mid-row — and if a table exceeds `maxChunkChars`, repeat the header row + separator line at the top of every continuation chunk!

### Self-Check Rubric
- [ ] I ran `mvn test` in `code/day-10/` and all 3 test classes pass offline.
- [ ] I can explain why overlap > 25% hurts both storage and `topK` diversity.
- [ ] I know how SHA-256 dedup prevents stale policy v1 vs v2 contradictions.
- [ ] Every chunk in my pipeline carries `tenantId`, `docId`, `aclRole`, `effectiveDate`, and `contentHash`.

---

## 9. Day 10 Cheat Sheet & What's Next

```text
Parse:     Spring AI TikaDocumentReader(Resource)  |  LangChain4j ApacheTikaDocumentParser(InputStream)
Safety:    Max bytes (10 MB) + MIME allow-list + reject empty/scanned PDFs (< 20 chars)
Dedup:     Normalize -> SHA-256 -> SKIP if unchanged, DELETE old docId chunks before REINDEX
Chunking:  Markdown-Heading -> Recursive fallback (300-500 tokens, 10-15% overlap), attach title!
Metadata:  tenantId, docId, sourceFile, effectiveDate, aclRole, chunkIndex, contentHash
Batching:  Spring AI TokenCountBatchingStrategy prevents provider context overflows
```

**Coming up on Day 11:** *Vector Stores with `pgvector` — PostgreSQL internals (`vector(768)`, IVFFlat vs HNSW, `m`, `ef_construction`, `ef_search`, `<=>`), Docker Compose, Spring AI `PgVectorStore` (`FilterExpressionBuilder`), LangChain4j `PgVectorEmbeddingStore` (`MetadataFilterBuilder`), and multi-tenant ACL pre-filtering.*
