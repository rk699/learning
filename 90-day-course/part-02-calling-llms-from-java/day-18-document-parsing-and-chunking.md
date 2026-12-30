# Day 18 — Document Parsing and Chunking (Apache Tika 4.3.0)

| Field | Value |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 18 of 90 |
| **Duration** | 60–90 min |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Apache Tika 4.3.0 \| H2 / JPA` |
| **Deliverable** | `TikaDocumentParser` (PDF, DOCX, HTML, TXT, MD with page/heading/table extraction) + `RecursiveTextChunker` with configurable size, overlap, and rich metadata |
| **Navigation** | [Prev: Day 17 — RAG Fundamentals](./day-17-rag-fundamentals.md) \| [Index](../README.md) \| [Next: Day 19 — Embedding and Vector Storage](./day-19-embedding-and-vector-storage.md) |

---

## 1. Concept (Simple English + Hinglish)

Real enterprise knowledge does NOT arrive as clean `.txt` files. It lives in **PDFs, Word `.docx` files, HTML pages, and messy multi-section policies containing tables and headings**.

Today we upgrade the two ports we built on Day 17 — **without changing `DocumentController` at all**:
1. **`TikaDocumentParser` (`@Primary` `DocumentTextExtractor`)**: Detects actual file type from magic bytes (not just filename extension!) and extracts headings, page numbers, and readable table rows from PDF, DOCX, HTML, TXT, and MD.
2. **`RecursiveTextChunker` (`@Primary` `TextChunker`)**: Splits long sections *smartly* in priority order (`\n\n` paragraphs -> `\n` lines -> `. ` sentences -> ` ` words -> hard character cut), preserving **configurable overlap** so facts at chunk boundaries never get lost.

**Hinglish mein samjho:** Agar Day 17 ka `SimpleFixedTextChunker` *"Return window is 7 days for damaged bags"* ko `"Return wind"` aur `"ow is 7 days"` mein kaat de, toh search engine confuse ho jaayega! **Recursive chunking** pehle paragraph break dhoondhta hai, phir line break, phir sentence break — aur thoda **overlap** rakhta hai taaki context bridge toote nahi. Aur **Apache Tika** ek Swiss-army knife hai jo PDF, DOCX, HTML sabko ek hi clean Java API se padh leta hai.

### Why & When to Use Fixed vs. Recursive vs. Semantic Chunking

| Strategy | How It Splits | Best For | Trade-off |
| :--- | :--- | :--- | :--- |
| **Fixed-size** | Every `N` characters/tokens | Simple logs, quick prototypes | Breaks sentences and tables mid-thought |
| **Recursive** *(today)* | Hierarchy of separators (`\n\n`, `\n`, `. `, ` `) | Policies, manuals, contracts, articles | Fast, deterministic, zero embedding cost |
| **Semantic** | Split where adjacent sentence embedding similarity drops | Long transcripts or essays with hidden topic shifts | Slower & more expensive (needs extra embedding calls at ingest time) |

**When NOT to use raw in-process parsing on untrusted internet uploads:** Malicious PDFs/ZIPs ("zip bombs") can exhaust JVM heap inside `AutoDetectParser`. Always enforce byte/character limits — and in production, isolate Tika out-of-process (`PipesForkParser` or a dedicated parser container).

---

## 2. Internals (Under the Hood)

### 2.1 Important Apache Tika `4.3.0` Notes (Verified for Java 17)
- **Java requirement:** Apache Tika `4.x` requires **Java 17+** (upgraded from Java 11 in `3.x`) — matches our stack cleanly!
- **Aggregator POM change:** In Tika `4.x`, `tika-parsers-standard-package` is a **`pom` aggregator artifact**, NOT a JAR. You **must** include `<type>pom</type>` in Maven, or dependency resolution fails with `Could not find artifact ...:jar`.
- **Stream handling (`TikaInputStream`):** Tika `4.x` tightened stream contracts around `TikaInputStream` instead of raw `InputStream`. Always wrap bytes with `TikaInputStream.get(new ByteArrayInputStream(bytes))` inside try-with-resources.
- **Metadata keys:** Always use `TikaCoreProperties` constants (`TikaCoreProperties.RESOURCE_NAME_KEY`, `TikaCoreProperties.TITLE`, `Metadata.CONTENT_TYPE`) instead of hardcoded legacy `"X-TIKA:"` or bare string keys, because Tika `4.x` standardized asserted metadata keys under `tk:`.
- **Default format note:** Tika `4.x` CLI/default extraction emphasizes Markdown for LLM/RAG pipelines, while passing a SAX `ContentHandler` directly to `AutoDetectParser.parse(...)` lets our `SectionExtractingHandler` capture structured XHTML events (`h1`–`h4`, `<div class="page">`, `tr`/`td`/`th` tables) deterministically!
- **Tika `3.x` Fallback Note:** If your corporate proxy or a legacy plugin has any transitive conflict with Tika `4.3.0` (e.g., an older library pinned to Tika 3), fall back to the latest `3.x` release (`org.apache.tika:tika-core:3.2.x` + `tika-parsers-standard-package:3.2.x` *without* `<type>pom</type>`). Do not mix `4.x` and `3.x` artifacts!

### 2.2 Preserving Tables & Headings
- A raw `BodyContentHandler` glues adjacent table cells together (`"RICE-25KG18005%"` — unreadable!).
- Our custom `SectionExtractingHandler` inserts ` | ` between `<td>`/`<th>` cells and `\n` after `</tr>`, so a table row becomes readable text:
  `SKU | Return Days | Notes`
  `RICE-25KG | 7 | Sealed or visibly torn bags`
- Whenever `<h1>`–`<h4>` closes, it starts a new `ExtractedSection` with that heading attached — so every chunk created underneath inherits accurate `heading` and `pageNumber` metadata!

### 2.3 Overlap Mechanics in `RecursiveTextChunker`
Suppose `maxChars = 400`, `overlapChars = 80`. When we pack paragraphs into a chunk until the next piece would exceed `400` chars:
1. Emit the current chunk.
2. Carry forward the trailing ~`80` chars (snapped cleanly to a word boundary so overlap doesn't start mid-word!) as the prefix of the next chunk.
3. If a single paragraph is larger than `400` chars, recursively split it on `\n`, then `. `, then ` `, and finally hard-split only if a single unbroken token exceeds `maxChars`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Bytes["Uploaded Bytes (PDF / DOCX / HTML / TXT / MD)"] --> Svc["DocumentIngestionService (Day 17)"]
    Svc --> Tika["TikaDocumentParser (@Primary)"]
    Tika --> Tis["TikaInputStream + AutoDetectParser"]
    Tis --> Sax["SectionExtractingHandler (Pages + Headings + Table Pipes + Char Cap)"]
    Sax --> ExtDoc["ExtractedDocument (List of ExtractedSection)"]
    ExtDoc --> Rec["RecursiveTextChunker (@Primary)"]
    Rec --> Split["Split: Paragraphs -> Lines -> Sentences -> Words -> Hard Cut"]
    Split --> Meta["Attach chunkId, docId, pageNumber, heading, overlap"]
    Meta --> Repo["DocumentChunkRepository (H2 / JPA)"]
```

### Package Tree Diff (Additions / Updates on Day 18)

```text
src/main/java/com/example/agentic
├── application/
│   └── rag/
│       ├── DocumentIngestionService.java          # UPDATED (uses RagChunkingProperties + cap)
│       ├── chunking/
│       │   └── RecursiveTextChunker.java          # NEW (@Primary)
│       └── parsing/
│           ├── DocumentParsingException.java      # NEW
│           ├── SectionExtractingHandler.java      # NEW
│           └── TikaDocumentParser.java            # NEW (@Primary)
└── config/
    └── RagChunkingProperties.java                 # NEW
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas (Apache Tika `4.3.0`)

```xml
<properties>
    <java.version>17</java.version>
    <tika.version>4.3.0</tika.version>
</properties>

<dependencies>
    <!-- Apache Tika 4.3.0 Core -->
    <dependency>
        <groupId>org.apache.tika</groupId>
        <artifactId>tika-core</artifactId>
        <version>${tika.version}</version>
    </dependency>

    <!-- Apache Tika 4.3.0 Standard Parsers (PDF, DOCX, HTML, etc.)
         NOTE: In Tika 4.x this is a POM aggregator, so <type>pom</type> is REQUIRED! -->
    <dependency>
        <groupId>org.apache.tika</groupId>
        <artifactId>tika-parsers-standard-package</artifactId>
        <version>${tika.version}</version>
        <type>pom</type>
    </dependency>
</dependencies>
```

> [!TIP]
> **Fallback note:** If any transitive dependency in your environment clashes with Tika `4.3.0`, switch `tika.version` to a verified Tika `3.x` release and remove `<type>pom</type>` on `tika-parsers-standard-package`. Never mix `3.x` and `4.x` Tika modules.

### `src/main/resources/application.yml`

```yaml
agentic:
  rag:
    max-upload-bytes: 5242880
    chunking:
      max-chars: 500
      overlap-chars: 80
      max-extracted-chars: 200000
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Configuration Properties (`config/RagChunkingProperties.java`)

```java
package com.example.agentic.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agentic.rag.chunking")
public class RagChunkingProperties {

    private int maxChars = 500;
    private int overlapChars = 80;
    private int maxExtractedChars = 200_000;

    public int getMaxChars() { return maxChars; }
    public void setMaxChars(int maxChars) { this.maxChars = maxChars; }

    public int getOverlapChars() { return overlapChars; }
    public void setOverlapChars(int overlapChars) { this.overlapChars = overlapChars; }

    public int getMaxExtractedChars() { return maxExtractedChars; }
    public void setMaxExtractedChars(int maxExtractedChars) { this.maxExtractedChars = maxExtractedChars; }
}
```

Ensure `@ConfigurationPropertiesScan` (or `@EnableConfigurationProperties(RagChunkingProperties.class)`) is placed on `AgenticApplication.java` (or a `@Configuration` class).

### 5.2 Parsing Classes (`application/rag/parsing/`)

**`DocumentParsingException.java`**
```java
package com.example.agentic.application.rag.parsing;

public class DocumentParsingException extends RuntimeException {
    public DocumentParsingException(String message) {
        super(message);
    }

    public DocumentParsingException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

**`SectionExtractingHandler.java`**
```java
package com.example.agentic.application.rag.parsing;

import com.example.agentic.domain.rag.ExtractedSection;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SAX ContentHandler that converts Tika XHTML output into structured sections
 * while preserving page numbers (PDF), headings (h1-h4), and readable table rows.
 */
public class SectionExtractingHandler extends DefaultHandler {

    private static final Set<String> HEADING_TAGS = Set.of("h1", "h2", "h3", "h4");
    private static final Set<String> BLOCK_BREAK_TAGS = Set.of("p", "br", "li", "div", "section", "article");

    private final int maxExtractedChars;
    private final String defaultHeading;
    private final List<ExtractedSection> sections = new ArrayList<>();

    private final StringBuilder sectionBuffer = new StringBuilder();
    private final StringBuilder headingBuffer = new StringBuilder();

    private int currentPage = 1;
    private boolean sawPageDiv = false;
    private String currentHeading;
    private boolean insideHeading = false;
    private boolean insideBody = false;
    private boolean insideIgnoredTag = false;
    private int rowCellCount = 0;
    private int totalChars = 0;

    public SectionExtractingHandler(int maxExtractedChars, String defaultHeading) {
        this.maxExtractedChars = maxExtractedChars;
        this.defaultHeading = (defaultHeading == null || defaultHeading.isBlank())
                ? "Document"
                : defaultHeading.trim();
        this.currentHeading = this.defaultHeading;
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes attributes)
            throws SAXException {
        String tag = normalizeTag(localName, qName);
        if ("body".equals(tag)) {
            insideBody = true;
            return;
        }
        if ("script".equals(tag) || "style".equals(tag) || "head".equals(tag)) {
            insideIgnoredTag = true;
            return;
        }
        if (!insideBody && !HEADING_TAGS.contains(tag) && !"p".equals(tag) && !"div".equals(tag)) {
            return;
        }
        if ("div".equals(tag)) {
            String cssClass = attributes.getValue("class");
            if (cssClass != null && cssClass.toLowerCase(Locale.ROOT).contains("page")) {
                if (sawPageDiv) {
                    flushCurrentSection();
                    currentPage++;
                }
                sawPageDiv = true;
            }
        }
        if (HEADING_TAGS.contains(tag)) {
            flushCurrentSection();
            insideHeading = true;
            headingBuffer.setLength(0);
        } else if ("tr".equals(tag)) {
            rowCellCount = 0;
            appendLineBreakIfNeeded();
        } else if ("td".equals(tag) || "th".equals(tag)) {
            if (rowCellCount > 0) {
                appendText(" | ");
            }
            rowCellCount++;
        } else if ("li".equals(tag)) {
            appendLineBreakIfNeeded();
            appendText("- ");
        } else if (BLOCK_BREAK_TAGS.contains(tag)) {
            appendParagraphBreakIfNeeded();
        }
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        if (insideIgnoredTag) {
            return;
        }
        if (!insideBody && !insideHeading) {
            return;
        }
        String chunk = new String(ch, start, length);
        if (insideHeading) {
            headingBuffer.append(chunk);
        } else {
            appendText(chunk);
        }
    }

    @Override
    public void endElement(String uri, String localName, String qName) throws SAXException {
        String tag = normalizeTag(localName, qName);
        if ("script".equals(tag) || "style".equals(tag) || "head".equals(tag)) {
            insideIgnoredTag = false;
            return;
        }
        if ("body".equals(tag)) {
            insideBody = false;
            return;
        }
        if (HEADING_TAGS.contains(tag) && insideHeading) {
            insideHeading = false;
            String headingText = collapseSpaces(headingBuffer.toString());
            if (!headingText.isEmpty()) {
                currentHeading = headingText;
            }
            appendParagraphBreakIfNeeded();
        } else if ("tr".equals(tag)) {
            appendLineBreakIfNeeded();
        } else if ("p".equals(tag) || "div".equals(tag) || "table".equals(tag)) {
            appendParagraphBreakIfNeeded();
        }
    }

    public List<ExtractedSection> finishAndGetSections() {
        flushCurrentSection();
        return sections;
    }

    private void flushCurrentSection() {
        String cleaned = cleanBlock(sectionBuffer.toString());
        sectionBuffer.setLength(0);
        if (!cleaned.isEmpty()) {
            sections.add(new ExtractedSection(currentPage, currentHeading, cleaned));
        }
    }

    private void appendText(String text) throws SAXException {
        if (text == null || text.isEmpty()) {
            return;
        }
        totalChars += text.length();
        if (totalChars > maxExtractedChars) {
            throw new SAXException(new DocumentParsingException(
                    "Extracted text exceeds safety cap of " + maxExtractedChars + " characters"
            ));
        }
        sectionBuffer.append(text);
    }

    private void appendLineBreakIfNeeded() {
        int len = sectionBuffer.length();
        if (len > 0 && sectionBuffer.charAt(len - 1) != '\n') {
            sectionBuffer.append('\n');
        }
    }

    private void appendParagraphBreakIfNeeded() {
        int len = sectionBuffer.length();
        if (len == 0) {
            return;
        }
        if (sectionBuffer.charAt(len - 1) != '\n') {
            sectionBuffer.append("\n\n");
        } else if (len >= 2 && sectionBuffer.charAt(len - 2) != '\n') {
            sectionBuffer.append('\n');
        }
    }

    private String normalizeTag(String localName, String qName) {
        String raw = (localName != null && !localName.isEmpty()) ? localName : qName;
        return raw == null ? "" : raw.toLowerCase(Locale.ROOT);
    }

    private String collapseSpaces(String input) {
        return input.replaceAll("\\s+", " ").trim();
    }

    private String cleanBlock(String raw) {
        String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
        normalized = normalized.replaceAll("[ \\t]+\\n", "\n");
        normalized = normalized.replaceAll("\\n{3,}", "\n\n");
        return normalized.trim();
    }
}
```

**`TikaDocumentParser.java`**
```java
package com.example.agentic.application.rag.parsing;

import com.example.agentic.application.rag.port.DocumentTextExtractor;
import com.example.agentic.config.RagChunkingProperties;
import com.example.agentic.domain.rag.ExtractedDocument;
import com.example.agentic.domain.rag.ExtractedSection;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.xml.sax.SAXException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
@Primary
public class TikaDocumentParser implements DocumentTextExtractor {

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".pdf", ".docx", ".doc", ".html", ".htm", ".txt", ".md");
    private static final Set<String> ALLOWED_MIME_PREFIXES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/msword",
            "text/html",
            "text/plain",
            "text/markdown"
    );

    private final Parser parser;
    private final RagChunkingProperties properties;

    public TikaDocumentParser(RagChunkingProperties properties) {
        this.parser = new AutoDetectParser();
        this.properties = properties;
    }

    @Override
    public boolean supports(String contentType, String filename) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        for (String prefix : ALLOWED_MIME_PREFIXES) {
            if (ct.startsWith(prefix)) {
                return true;
            }
        }
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        for (String ext : ALLOWED_EXTENSIONS) {
            if (name.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ExtractedDocument extract(byte[] bytes, String filename, String contentType) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Uploaded document cannot be empty");
        }

        Metadata metadata = new Metadata();
        if (filename != null && !filename.isBlank()) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        }
        if (contentType != null && !contentType.isBlank()) {
            metadata.set(Metadata.CONTENT_TYPE, contentType);
        }

        String defaultTitle = (filename == null || filename.isBlank()) ? "Untitled Document" : filename;
        SectionExtractingHandler handler = new SectionExtractingHandler(
                properties.getMaxExtractedChars(), defaultTitle
        );
        ParseContext context = new ParseContext();

        try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(bytes))) {
            parser.parse(tis, handler, metadata, context);
        } catch (SAXException ex) {
            if (ex.getCause() instanceof DocumentParsingException parsingEx) {
                throw parsingEx;
            }
            throw new DocumentParsingException("Failed to process document structure: " + defaultTitle, ex);
        } catch (IOException | TikaException ex) {
            throw new DocumentParsingException("Apache Tika failed to parse document: " + defaultTitle, ex);
        }

        List<ExtractedSection> sections = handler.finishAndGetSections();
        if (sections.isEmpty()) {
            throw new IllegalArgumentException("Uploaded document contains no readable text");
        }

        String detectedTitle = metadata.get(TikaCoreProperties.TITLE);
        String title = (detectedTitle != null && !detectedTitle.isBlank())
                ? detectedTitle.trim()
                : defaultTitle;
        String detectedMime = metadata.get(Metadata.CONTENT_TYPE);
        String finalMime = (detectedMime != null && !detectedMime.isBlank())
                ? detectedMime
                : (contentType == null ? "application/octet-stream" : contentType);

        return new ExtractedDocument(title, finalMime, sections);
    }
}
```

### 5.3 Recursive Chunker (`application/rag/chunking/RecursiveTextChunker.java`)

```java
package com.example.agentic.application.rag.chunking;

import com.example.agentic.application.rag.port.TextChunker;
import com.example.agentic.domain.rag.ChunkingOptions;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentRecord;
import com.example.agentic.domain.rag.ExtractedDocument;
import com.example.agentic.domain.rag.ExtractedSection;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Component
@Primary
public class RecursiveTextChunker implements TextChunker {

    private static final List<String> SEPARATORS = List.of("\n\n", "\n", ". ", " ");

    @Override
    public List<DocumentChunk> chunk(DocumentRecord document, ExtractedDocument extracted, ChunkingOptions options) {
        List<DocumentChunk> result = new ArrayList<>();
        Instant now = Instant.now();
        int chunkIndex = 0;

        for (ExtractedSection section : extracted.sections()) {
            String text = section.text() == null ? "" : section.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            List<String> atomicPieces = splitRecursively(text, options.maxChars(), 0);
            List<String> packedChunks = mergeWithOverlap(atomicPieces, options.maxChars(), options.overlapChars());

            for (String chunkText : packedChunks) {
                String trimmed = chunkText.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String chunkId = document.getId() + "-c" + String.format("%04d", chunkIndex);
                result.add(new DocumentChunk(
                        chunkId,
                        document.getId(),
                        document.getTenantId(),
                        chunkIndex,
                        section.pageNumber(),
                        section.heading(),
                        trimmed,
                        trimmed.length(),
                        document.getCategory(),
                        now
                ));
                chunkIndex++;
            }
        }
        return result;
    }

    private List<String> splitRecursively(String text, int maxChars, int separatorIndex) {
        if (text.length() <= maxChars) {
            return List.of(text);
        }
        if (separatorIndex >= SEPARATORS.size()) {
            return hardSplit(text, maxChars);
        }

        String separator = SEPARATORS.get(separatorIndex);
        String[] rawParts = splitPreservingDelimiter(text, separator);
        if (rawParts.length <= 1) {
            return splitRecursively(text, maxChars, separatorIndex + 1);
        }

        List<String> output = new ArrayList<>();
        for (String part : rawParts) {
            String clean = part.trim();
            if (clean.isEmpty()) {
                continue;
            }
            if (clean.length() <= maxChars) {
                output.add(clean);
            } else {
                output.addAll(splitRecursively(clean, maxChars, separatorIndex + 1));
            }
        }
        return output;
    }

    private String[] splitPreservingDelimiter(String text, String separator) {
        if (". ".equals(separator)) {
            return text.split("(?<=\\. )");
        }
        if ("\n\n".equals(separator)) {
            return text.split("\\n\\n+");
        }
        return text.split(java.util.regex.Pattern.quote(separator));
    }

    private List<String> hardSplit(String text, int maxChars) {
        List<String> slices = new ArrayList<>();
        for (int i = 0; i < text.length(); i += maxChars) {
            slices.add(text.substring(i, Math.min(i + maxChars, text.length())));
        }
        return slices;
    }

    private List<String> mergeWithOverlap(List<String> pieces, int maxChars, int overlapChars) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        for (String piece : pieces) {
            String separator = current.length() == 0 ? "" : "\n";
            if (current.length() + separator.length() + piece.length() <= maxChars) {
                current.append(separator).append(piece);
            } else {
                if (current.length() > 0) {
                    String emitted = current.toString().trim();
                    chunks.add(emitted);
                    String overlapPrefix = extractOverlapTail(emitted, overlapChars);
                    current.setLength(0);
                    if (!overlapPrefix.isEmpty() && overlapPrefix.length() + 1 + piece.length() <= maxChars) {
                        current.append(overlapPrefix).append('\n').append(piece);
                    } else {
                        current.append(piece);
                    }
                } else {
                    chunks.add(piece);
                }
            }
        }
        if (current.length() > 0) {
            chunks.add(current.toString().trim());
        }
        return chunks;
    }

    private String extractOverlapTail(String text, int overlapChars) {
        if (overlapChars <= 0 || text.isEmpty()) {
            return "";
        }
        if (text.length() <= overlapChars) {
            return text;
        }
        int start = text.length() - overlapChars;
        int spaceIndex = text.indexOf(' ', start);
        if (spaceIndex > start && spaceIndex < text.length() - 1) {
            return text.substring(spaceIndex + 1).trim();
        }
        return text.substring(start).trim();
    }
}
```

> [!NOTE]
> Because `TikaDocumentParser` and `RecursiveTextChunker` are annotated with `@Primary`, Spring automatically injects them into Day 17's `DocumentIngestionService`! Just wire `RagChunkingProperties` into `DocumentIngestionService` (replacing the two individual `@Value` parameters) if you want centralized property binding.

---

## 6. Windows Commands (`cmd.exe` & PowerShell)

### PowerShell
```powershell
mvn clean test
@'
<html><head><title>Wholesale Return Policy</title></head><body>
<h1>Damaged Goods</h1>
<p>Report torn rice bags within 7 days of delivery with invoice photo.</p>
<table><tr><th>SKU</th><th>Window</th></tr><tr><td>RICE-25KG</td><td>7 days</td></tr></table>
<h2>Refund Mode</h2>
<p>Approved refunds settle as credit note within 3 business days.</p>
</body></html>
'@ | Set-Content -Encoding UTF8 .\policy.html

curl.exe -X POST http://localhost:8080/api/documents -H "X-Tenant-Id: tenant-a" -F "file=@policy.html;type=text/html" -F "category=REFUND"
```

### Command Prompt (`cmd.exe`)
```bat
curl.exe -X POST http://localhost:8080/api/documents -H "X-Tenant-Id: tenant-a" -F "file=@policy.html;type=text/html" -F "category=REFUND"
curl.exe http://localhost:8080/api/documents/DOC-REPLACE-ID/chunks -H "X-Tenant-Id: tenant-a"
```

---

## 7. Expected Output

`GET /api/documents/{docId}/chunks`:
```json
[
  {
    "id": "DOC-1A2B3C4D-c0000",
    "documentId": "DOC-1A2B3C4D",
    "tenantId": "tenant-a",
    "chunkIndex": 0,
    "pageNumber": 1,
    "heading": "Damaged Goods",
    "content": "Report torn rice bags within 7 days of delivery with invoice photo.\n\nSKU | Window\nRICE-25KG | 7 days",
    "charCount": 98,
    "category": "REFUND"
  },
  {
    "id": "DOC-1A2B3C4D-c0001",
    "documentId": "DOC-1A2B3C4D",
    "tenantId": "tenant-a",
    "chunkIndex": 1,
    "pageNumber": 1,
    "heading": "Refund Mode",
    "content": "Approved refunds settle as credit note within 3 business days.",
    "charCount": 62,
    "category": "REFUND"
  }
]
```

---

## 8. Tests (`TikaAndChunkerTest.java`)

```java
package com.example.agentic.application.rag;

import com.example.agentic.application.rag.chunking.RecursiveTextChunker;
import com.example.agentic.application.rag.parsing.DocumentParsingException;
import com.example.agentic.application.rag.parsing.TikaDocumentParser;
import com.example.agentic.config.RagChunkingProperties;
import com.example.agentic.domain.rag.ChunkingOptions;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentRecord;
import com.example.agentic.domain.rag.DocumentStatus;
import com.example.agentic.domain.rag.ExtractedDocument;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TikaAndChunkerTest {

    private TikaDocumentParser createParser(int maxExtractedChars) {
        RagChunkingProperties props = new RagChunkingProperties();
        props.setMaxExtractedChars(maxExtractedChars);
        return new TikaDocumentParser(props);
    }

    @Test
    void parsesMultiSectionHtmlPreservingHeadingsAndTables() {
        String html = """
                <html><head><title>Wholesale Return Policy</title></head>
                <body>
                  <h1>Damaged Goods</h1>
                  <p>Report torn rice bags within 7 days of delivery.</p>
                  <table>
                    <tr><th>SKU</th><th>Window</th></tr>
                    <tr><td>RICE-25KG</td><td>7 days</td></tr>
                  </table>
                  <h2>Refund Mode</h2>
                  <p>Credit notes are issued within 3 business days.</p>
                </body></html>
                """;
        TikaDocumentParser parser = createParser(10_000);
        ExtractedDocument doc = parser.extract(html.getBytes(StandardCharsets.UTF_8), "policy.html", "text/html");

        assertThat(doc.title()).isEqualTo("Wholesale Return Policy");
        assertThat(doc.sections()).hasSize(2);
        assertThat(doc.sections().get(0).heading()).isEqualTo("Damaged Goods");
        assertThat(doc.sections().get(0).text()).contains("SKU | Window").contains("RICE-25KG | 7 days");
        assertThat(doc.sections().get(1).heading()).isEqualTo("Refund Mode");

        DocumentRecord record = new DocumentRecord(
                "DOC-100", "tenant-a", "policy.html", doc.contentType(),
                doc.title(), "REFUND", html.length(), "abc", DocumentStatus.PARSED, 0, Instant.now()
        );
        List<DocumentChunk> chunks = new RecursiveTextChunker().chunk(record, doc, new ChunkingOptions(300, 50));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).getId()).isEqualTo("DOC-100-c0000");
        assertThat(chunks.get(0).getHeading()).isEqualTo("Damaged Goods");
        assertThat(chunks.get(0).getPageNumber()).isEqualTo(1);
        assertThat(chunks.get(1).getId()).isEqualTo("DOC-100-c0001");
        assertThat(chunks.get(1).getHeading()).isEqualTo("Refund Mode");
    }

    @Test
    void rejectsEmptyAndWhitespaceOnlyDocuments() {
        TikaDocumentParser parser = createParser(10_000);

        assertThatThrownBy(() -> parser.extract(new byte[0], "empty.txt", "text/plain"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");

        assertThatThrownBy(() -> parser.extract("   \n\t  ".getBytes(StandardCharsets.UTF_8), "blank.txt", "text/plain"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no readable text");
    }

    @Test
    void rejectsDocumentExceedingMaxExtractedCharsSafetyCap() {
        TikaDocumentParser parser = createParser(120);
        String huge = "Wholesale refund rule sentence. ".repeat(20);

        assertThatThrownBy(() -> parser.extract(huge.getBytes(StandardCharsets.UTF_8), "huge.txt", "text/plain"))
                .isInstanceOf(DocumentParsingException.class)
                .hasMessageContaining("safety cap");
    }

    @Test
    void recursiveChunkerSplitsOversizedTextWithOverlapAndMetadata() {
        StringBuilder longText = new StringBuilder();
        for (int i = 1; i <= 12; i++) {
            longText.append("Policy clause ").append(i)
                    .append(" explains wholesale return inspection rules clearly. ");
        }
        TikaDocumentParser parser = createParser(50_000);
        ExtractedDocument doc = parser.extract(longText.toString().getBytes(StandardCharsets.UTF_8),
                "clauses.txt", "text/plain");
        DocumentRecord record = new DocumentRecord(
                "DOC-200", "tenant-a", "clauses.txt", "text/plain",
                "clauses.txt", "REFUND", longText.length(), "def", DocumentStatus.PARSED, 0, Instant.now()
        );

        List<DocumentChunk> chunks = new RecursiveTextChunker().chunk(record, doc, new ChunkingOptions(220, 60));

        assertThat(chunks.size()).isGreaterThanOrEqualTo(3);
        assertThat(chunks).allMatch(c -> c.getCharCount() <= 220);
        assertThat(chunks).allMatch(c -> c.getDocumentId().equals("DOC-200"));
        // Verify overlap: tail sentence words from chunk 0 reappear in chunk 1
        String tailWord = chunks.get(0).getContent().substring(chunks.get(0).getContent().length() - 20).trim();
        assertThat(chunks.get(1).getContent()).contains(tailWord);
    }
}
```

---

## 9. Common Errors & Debugging

1. **Error:** `Could not find artifact org.apache.tika:tika-parsers-standard-package:jar:4.3.0`.  
   **Root cause:** In Tika `4.x`, `tika-parsers-standard-package` changed to a `pom` aggregator.  
   **Fix:** Add `<type>pom</type>` inside the `<dependency>` block.
2. **Error:** `NoSuchMethodError` or `ClassNotFoundException` on `tika-*` classes.  
   **Root cause:** Mixing Tika `3.x` and `4.x` transitive dependencies in `pom.xml`.  
   **Fix:** Run `mvn dependency:tree -Dincludes=org.apache.tika` and unify every Tika module on `4.3.0` (or revert all to `3.x`).
3. **Error:** Table rows collapse into `"RICE-25KG7 days"` with no spaces.  
   **Root cause:** Using plain `BodyContentHandler` instead of a table-aware handler.  
   **Fix:** Keep `SectionExtractingHandler`, which emits ` | ` between `<td>`/`<th>` cells.
4. **Error:** `OutOfMemoryError` when parsing a huge PDF or compressed ZIP file.  
   **Root cause:** Unbounded extraction (`BodyContentHandler(-1)`).  
   **Fix:** Enforce `maxExtractedChars` in `SectionExtractingHandler`, cap upload bytes, and move untrusted file parsing out-of-process (`PipesForkParser`) in production.

---

## 10. Production Considerations & Engineering Rules

| Area | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Parser Isolation** | In-process `AutoDetectParser` | Out-of-process `PipesForkParser` or isolated worker pod with CPU/RAM limits |
| **Scanned PDFs (Images)** | Text extraction only | OCR pipeline (Tesseract / cloud Document AI) when extracted char count is suspiciously low |
| **Tables** | Pipe-delimited text rows | Layout-aware parser outputting Markdown/JSON tables + row-level metadata |
| **Chunk Size Tuning** | Single global `500` chars | Tuned per doc type via versioned eval set (Day 29) |

### Engineering Rules Applied
- **Rule 2:** Enforces MIME/extension allowlist, upload byte cap, and `maxExtractedChars` cap against DoS/zip bombs.
- **Rule 6:** Hard extraction character cap bounds RAM and chunk count per file.
- **Rule 10:** Chunk size and overlap should be evaluated against real QA pairs, not guessed once.
- **Rule 12:** Verified Tika `4.3.0` `<type>pom</type>`, Java `17+`, and `TikaInputStream` contracts.

---

## 11. Real-World Example (Wholesale Store Rate Card & Policy PDF)

Finance exports a 6-page PDF containing GST slabs, damaged-goods tables, and credit-limit clauses. `TikaDocumentParser` extracts page numbers (`1`–`6`), keeps table headers next to values with ` | `, and preserves headings like `"Credit Suspension Rules"`. `RecursiveTextChunker` slices long paragraphs cleanly with 80-char overlap so Day 20 answers cite the exact page number!

---

## 12. Daily Study Routine, Assignment & Definition of Done

- **10 min:** Compare fixed vs. recursive vs. semantic chunking trade-offs.
- **10 min:** Understand why Tika `4.3.0` requires `<type>pom</type>` and `TikaInputStream`.
- **40 min:** Implement `SectionExtractingHandler`, `TikaDocumentParser`, and `RecursiveTextChunker`.
- **15 min:** Run `mvn test` and upload an HTML file with headings + table via `curl.exe`.
- **10 min:** Record one lesson learned about chunk size vs. table readability.

### Assignment
Test uploading a real 2-page PDF (e.g., an open invoice or policy PDF) and inspect `pageNumber` and `heading` across the generated chunks! Note what breaks if the PDF is scanned as an image.

### Definition of Done
- [ ] `tika-core:4.3.0` and `tika-parsers-standard-package:4.3.0` (`<type>pom</type>`) resolve cleanly in Maven.
- [ ] `TikaDocumentParser` parses HTML/TXT/MD/PDF/DOCX using `TikaInputStream` and `TikaCoreProperties`.
- [ ] `SectionExtractingHandler` keeps headings, page numbers, and ` | `-separated tables.
- [ ] `RecursiveTextChunker` respects `maxChars`, `overlapChars`, and emits deterministic `chunkId`s.
- [ ] All 4 tests in `TikaAndChunkerTest` pass (empty, oversized, multi-section, overlap).

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why does chunk overlap exist in RAG pipelines?**  
   **A:** When a key fact spans the boundary between two chunks, overlap duplicates the trailing context into the next chunk so retrieval doesn't miss half the sentence.
2. **Q: What breaks in Maven when upgrading Apache Tika from `3.x` to `4.x`?**  
   **A:** `tika-parsers-standard-package` became a `pom` aggregator requiring `<type>pom</type>`, Java 17 is now the minimum, `TikaInputStream` is required by tightened parser contracts, and Tika metadata keys shifted toward `tk:` (use `TikaCoreProperties` constants).
3. **Q: Why is `BodyContentHandler(-1)` dangerous in production web apps?**  
   **A:** Passing `-1` removes the character write limit, allowing a small crafted PDF or ZIP bomb to allocate gigabytes of text and crash the JVM with `OutOfMemoryError`.
4. **Q: How do you handle scanned image-only PDFs in a RAG ingestion pipeline?**  
   **A:** Detect low extracted-text density (e.g., `< 20` chars/page on a multi-page PDF) and route those files to an OCR worker (Tesseract or Document AI) before chunking.
5. **Q: Why is `RecursiveTextChunker` usually preferred before jumping to semantic chunking?**  
   **A:** It respects natural document structure (paragraphs, lines, sentences), runs deterministically in microseconds with zero embedding cost, and solves most boundary errors before adding complexity.
