# Day 17 — RAG Fundamentals & Ingestion Pipeline Skeleton

| Field | Value |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 17 of 90 |
| **Duration** | 60–90 min |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| Ollama (qwen3:4b) \| H2 / JPA` |
| **Deliverable** | Clean RAG ingestion pipeline foundation (`POST /api/documents` multipart/text, `DocumentTextExtractor`, `TextChunker`, `DocumentRecord`, `DocumentChunk`, SHA-256 dedup, tenant isolation) |
| **Navigation** | [Prev: Day 16 — Memory](./day-16-memory.md) \| [Index](../README.md) \| [Next: Day 18 — Document Parsing and Chunking](./day-18-document-parsing-and-chunking.md) |

---

## 1. Concept (Simple English + Hinglish)

**RAG (Retrieval-Augmented Generation)** means fetching relevant facts from *your own* documents at query time and handing them to the LLM as grounded reference context.

Think of the full 6-stage RAG pipeline we will build across Days 17–21:
1. **Ingestion (Day 17):** Upload file/text, validate size/type, deduplicate via SHA-256, track metadata.
2. **Parsing & Chunking (Day 18):** Extract PDF/DOCX/HTML/TXT text cleanly and split into overlapping chunks.
3. **Embeddings & Vector Storage (Day 19):** Turn each chunk into a numeric vector and store it with metadata.
4. **Retrieval (Day 20):** Embed the user's question, filter by tenant/category, pull top-k chunks above a similarity threshold.
5. **Grounded Context (Day 20):** Wrap chunks inside `<untrusted_reference_data>` delimiters.
6. **Answer + Citations / Abstention (Days 20–21):** Answer strictly from retrieved evidence with citations — or abstain cleanly!

### RAG vs. Fine-Tuning

| Criterion | RAG | Fine-Tuning |
| :--- | :--- | :--- |
| **Best for** | Frequently changing facts, policies, catalogs, citations | Tone, style, format, specialized vocabulary |
| **Update speed** | Seconds (re-index 1 doc) | Hours/days (re-train model) |
| **Citations & access control** | Built-in (`docId`, `tenantId`, `page`) | Very hard to prove or revoke per user |
| **Cost on 16 GB laptop** | Runs easily with Ollama | Not practical for training |

**Hinglish mein samjho:** Agar company ki refund policy **7 din se 15 din** ho gayi, toh kya aap pura LLM model dubara train karoge? Bilkul nahi! **Fine-tuning** model ko *kaise bolna hai* sikhata hai; **RAG** model ko *kya sach hai abhi* batata hai — open-book exam ki tarah! Aaj Day 17 mein hum clean **hexagonal ports** (`DocumentTextExtractor`, `TextChunker`) aur database entities banayenge, taaki Day 18 mein Apache Tika aur Day 19 mein Embeddings bina controller/service todhe plug-in ho sakein.

### When NOT to Use RAG
- Pure math, stock lookups, or live invoice totals (use **Tools / SQL**, Day 15).
- Tiny static rules that fit in 5 lines of system prompt.

---

## 2. Internals (Under the Hood)

### 2.1 Why Start With Interfaces (`DocumentTextExtractor` & `TextChunker`)?
- Today's `PlainTextExtractor` only handles `.txt` / `.md` and `SimpleFixedTextChunker` does basic fixed-size slicing.
- Tomorrow (Day 18), `TikaDocumentParser` replaces `PlainTextExtractor` and `RecursiveTextChunker` replaces `SimpleFixedTextChunker` using `@Primary` — **without changing a single line of `DocumentController`!**

### 2.2 Checksum Deduplication (Per Tenant)
- Computing SHA-256 (`MessageDigest.getInstance("SHA-256")`) over raw uploaded bytes catches accidental double uploads inside the same tenant.
- Returning the existing `DocumentRecord` with `deduplicated = true` avoids duplicate chunks polluting top-k search results later!
- **Crucial subtlety:** Scope the unique constraint on `(tenantId, checksumSha256)` — NOT `checksumSha256` alone — otherwise Tenant B uploading the same standard PDF would leak that Tenant A already has it!

### 2.3 Upload Hardening Basics
- Enforce `maxUploadBytes` (default 5 MB) in both Spring multipart settings and service validation.
- Reject zero-byte uploads and unsupported file types before reading large strings into memory.
- Sanitize filenames (strip directory traversal segments like `../../` — never concatenate user filenames onto filesystem paths!).

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Client["Client (X-Tenant-Id)"] --> Ctrl["DocumentController POST /api/documents or /api/documents/text"]
    Ctrl --> Svc["DocumentIngestionService"]
    Svc --> Val["Validate Size, Filename, Non-Empty"]
    Val --> Sha["Compute SHA-256 Checksum"]
    Sha --> Dedup{"Exists for Tenant?"}
    Dedup -- "Yes" --> ReturnDup["Return Existing Record (deduplicated=true)"]
    Dedup -- "No" --> Ext["DocumentTextExtractor (Day 17: PlainTextExtractor)"]
    Ext --> Chk["TextChunker (Day 17: SimpleFixedTextChunker)"]
    Chk --> DocRepo["DocumentRecordRepository (status=CHUNKED)"]
    Chk --> ChunkRepo["DocumentChunkRepository"]
    DocRepo --> Resp["DocumentIngestionResponse"]
    ChunkRepo --> Resp
```

### Package Tree Diff (Additions on Day 17)

```text
src/main/java/com/example/agentic
├── api/
│   └── DocumentController.java                    # NEW
├── application/
│   └── rag/
│       ├── DocumentIngestionService.java          # NEW
│       ├── PlainTextExtractor.java                # NEW
│       ├── SimpleFixedTextChunker.java            # NEW
│       └── port/
│           ├── DocumentTextExtractor.java         # NEW
│           └── TextChunker.java                   # NEW
├── domain/
│   └── rag/
│       ├── ChunkingOptions.java                   # NEW
│       ├── DocumentChunk.java                     # NEW
│       ├── DocumentIngestionResponse.java         # NEW
│       ├── DocumentRecord.java                    # NEW
│       ├── DocumentStatus.java                    # NEW
│       ├── ExtractedDocument.java                 # NEW
│       └── ExtractedSection.java                  # NEW
└── infrastructure/
    └── persistence/
        ├── DocumentChunkRepository.java           # NEW
        └── DocumentRecordRepository.java          # NEW
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas
No extra dependencies today (Apache Tika arrives on Day 18; pgvector on Day 19).

### `src/main/resources/application.yml` (add under `spring:` and `agentic:`)

```yaml
spring:
  servlet:
    multipart:
      max-file-size: 5MB
      max-request-size: 6MB

agentic:
  rag:
    max-upload-bytes: 5242880
    chunking:
      max-chars: 600
      overlap-chars: 80
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Domain Models (`domain/rag/`)

**`DocumentStatus.java`**
```java
package com.example.agentic.domain.rag;

public enum DocumentStatus {
    UPLOADED,
    PARSED,
    CHUNKED,
    INDEXED,
    FAILED
}
```

**`ExtractedSection.java`**
```java
package com.example.agentic.domain.rag;

public record ExtractedSection(int pageNumber, String heading, String text) {
}
```

**`ExtractedDocument.java`**
```java
package com.example.agentic.domain.rag;

import java.util.List;

public record ExtractedDocument(String title, String contentType, List<ExtractedSection> sections) {
}
```

**`ChunkingOptions.java`**
```java
package com.example.agentic.domain.rag;

public record ChunkingOptions(int maxChars, int overlapChars) {
    public ChunkingOptions {
        if (maxChars < 50) {
            throw new IllegalArgumentException("maxChars must be >= 50");
        }
        if (overlapChars < 0 || overlapChars >= maxChars) {
            throw new IllegalArgumentException("overlapChars must satisfy 0 <= overlapChars < maxChars");
        }
    }
}
```

**`DocumentRecord.java`**
```java
package com.example.agentic.domain.rag;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(
        name = "rag_documents",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_doc_tenant_checksum",
                columnNames = {"tenantId", "checksumSha256"}
        )
)
public class DocumentRecord {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false, length = 64)
    private String tenantId;

    @Column(nullable = false, length = 255)
    private String filename;

    @Column(nullable = false, length = 128)
    private String contentType;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(nullable = false, length = 64)
    private String category;

    @Column(nullable = false)
    private long sizeBytes;

    @Column(nullable = false, length = 64)
    private String checksumSha256;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private DocumentStatus status;

    @Column(nullable = false)
    private int chunkCount;

    @Column(nullable = false)
    private Instant createdAt;

    protected DocumentRecord() {
    }

    public DocumentRecord(String id, String tenantId, String filename, String contentType,
                          String title, String category, long sizeBytes,
                          String checksumSha256, DocumentStatus status, int chunkCount, Instant createdAt) {
        this.id = id;
        this.tenantId = tenantId;
        this.filename = filename;
        this.contentType = contentType;
        this.title = title;
        this.category = category;
        this.sizeBytes = sizeBytes;
        this.checksumSha256 = checksumSha256;
        this.status = status;
        this.chunkCount = chunkCount;
        this.createdAt = createdAt;
    }

    public void markChunked(String title, int chunkCount) {
        this.title = title;
        this.chunkCount = chunkCount;
        this.status = DocumentStatus.CHUNKED;
    }

    public void markIndexed() {
        this.status = DocumentStatus.INDEXED;
    }

    public String getId() { return id; }
    public String getTenantId() { return tenantId; }
    public String getFilename() { return filename; }
    public String getContentType() { return contentType; }
    public String getTitle() { return title; }
    public String getCategory() { return category; }
    public long getSizeBytes() { return sizeBytes; }
    public String getChecksumSha256() { return checksumSha256; }
    public DocumentStatus getStatus() { return status; }
    public int getChunkCount() { return chunkCount; }
    public Instant getCreatedAt() { return createdAt; }
}
```

**`DocumentChunk.java`**
```java
package com.example.agentic.domain.rag;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(
        name = "rag_document_chunks",
        indexes = {
                @Index(name = "idx_chunk_doc_tenant", columnList = "documentId,tenantId,chunkIndex"),
                @Index(name = "idx_chunk_tenant_cat", columnList = "tenantId,category")
        }
)
public class DocumentChunk {

    @Id
    @Column(length = 80)
    private String id;

    @Column(nullable = false, length = 64)
    private String documentId;

    @Column(nullable = false, length = 64)
    private String tenantId;

    @Column(nullable = false)
    private int chunkIndex;

    @Column(nullable = false)
    private int pageNumber;

    @Column(nullable = false, length = 200)
    private String heading;

    @Column(nullable = false, columnDefinition = "CLOB")
    private String content;

    @Column(nullable = false)
    private int charCount;

    @Column(nullable = false, length = 64)
    private String category;

    @Column(nullable = false)
    private Instant createdAt;

    protected DocumentChunk() {
    }

    public DocumentChunk(String id, String documentId, String tenantId, int chunkIndex,
                         int pageNumber, String heading, String content,
                         int charCount, String category, Instant createdAt) {
        this.id = id;
        this.documentId = documentId;
        this.tenantId = tenantId;
        this.chunkIndex = chunkIndex;
        this.pageNumber = pageNumber;
        this.heading = heading;
        this.content = content;
        this.charCount = charCount;
        this.category = category;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getDocumentId() { return documentId; }
    public String getTenantId() { return tenantId; }
    public int getChunkIndex() { return chunkIndex; }
    public int getPageNumber() { return pageNumber; }
    public String getHeading() { return heading; }
    public String getContent() { return content; }
    public int getCharCount() { return charCount; }
    public String getCategory() { return category; }
    public Instant getCreatedAt() { return createdAt; }
}
```

**`DocumentIngestionResponse.java`**
```java
package com.example.agentic.domain.rag;

public record DocumentIngestionResponse(
        String documentId,
        String tenantId,
        String filename,
        String category,
        DocumentStatus status,
        int chunkCount,
        String checksumSha256,
        boolean deduplicated
) {
}
```

### 5.2 Port Interfaces (`application/rag/port/`)

**`DocumentTextExtractor.java`**
```java
package com.example.agentic.application.rag.port;

import com.example.agentic.domain.rag.ExtractedDocument;

public interface DocumentTextExtractor {
    boolean supports(String contentType, String filename);
    ExtractedDocument extract(byte[] bytes, String filename, String contentType);
}
```

**`TextChunker.java`**
```java
package com.example.agentic.application.rag.port;

import com.example.agentic.domain.rag.ChunkingOptions;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentRecord;
import com.example.agentic.domain.rag.ExtractedDocument;

import java.util.List;

public interface TextChunker {
    List<DocumentChunk> chunk(DocumentRecord document, ExtractedDocument extracted, ChunkingOptions options);
}
```

### 5.3 Repositories (`infrastructure/persistence/`)

**`DocumentRecordRepository.java`**
```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.rag.DocumentRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DocumentRecordRepository extends JpaRepository<DocumentRecord, String> {
    Optional<DocumentRecord> findByTenantIdAndChecksumSha256(String tenantId, String checksumSha256);
    Optional<DocumentRecord> findByIdAndTenantId(String id, String tenantId);
    List<DocumentRecord> findByTenantIdOrderByCreatedAtDesc(String tenantId);
}
```

**`DocumentChunkRepository.java`**
```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.rag.DocumentChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DocumentChunkRepository extends JpaRepository<DocumentChunk, String> {
    List<DocumentChunk> findByDocumentIdAndTenantIdOrderByChunkIndexAsc(String documentId, String tenantId);
    List<DocumentChunk> findByTenantId(String tenantId);
    int deleteByDocumentIdAndTenantId(String documentId, String tenantId);
}
```

### 5.4 Baseline Implementations & Ingestion Service (`application/rag/`)

**`PlainTextExtractor.java`**
```java
package com.example.agentic.application.rag;

import com.example.agentic.application.rag.port.DocumentTextExtractor;
import com.example.agentic.domain.rag.ExtractedDocument;
import com.example.agentic.domain.rag.ExtractedSection;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

@Component
public class PlainTextExtractor implements DocumentTextExtractor {

    @Override
    public boolean supports(String contentType, String filename) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        return ct.startsWith("text/plain")
                || ct.startsWith("text/markdown")
                || name.endsWith(".txt")
                || name.endsWith(".md");
    }

    @Override
    public ExtractedDocument extract(byte[] bytes, String filename, String contentType) {
        String text = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Uploaded document contains no readable text");
        }
        String title = filename == null || filename.isBlank() ? "Untitled Document" : filename;
        return new ExtractedDocument(
                title,
                contentType == null ? "text/plain" : contentType,
                List.of(new ExtractedSection(1, title, text))
        );
    }
}
```

**`SimpleFixedTextChunker.java`**
```java
package com.example.agentic.application.rag;

import com.example.agentic.application.rag.port.TextChunker;
import com.example.agentic.domain.rag.ChunkingOptions;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentRecord;
import com.example.agentic.domain.rag.ExtractedDocument;
import com.example.agentic.domain.rag.ExtractedSection;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Component
public class SimpleFixedTextChunker implements TextChunker {

    @Override
    public List<DocumentChunk> chunk(DocumentRecord document, ExtractedDocument extracted, ChunkingOptions options) {
        List<DocumentChunk> chunks = new ArrayList<>();
        int index = 0;
        int step = options.maxChars() - options.overlapChars();
        Instant now = Instant.now();

        for (ExtractedSection section : extracted.sections()) {
            String text = section.text() == null ? "" : section.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            for (int start = 0; start < text.length(); start += step) {
                int end = Math.min(start + options.maxChars(), text.length());
                String slice = text.substring(start, end).trim();
                if (!slice.isEmpty()) {
                    String chunkId = document.getId() + "-c" + String.format("%04d", index);
                    chunks.add(new DocumentChunk(
                            chunkId,
                            document.getId(),
                            document.getTenantId(),
                            index,
                            section.pageNumber(),
                            section.heading(),
                            slice,
                            slice.length(),
                            document.getCategory(),
                            now
                    ));
                    index++;
                }
                if (end == text.length()) {
                    break;
                }
            }
        }
        return chunks;
    }
}
```

**`DocumentIngestionService.java`**
```java
package com.example.agentic.application.rag;

import com.example.agentic.application.rag.port.DocumentTextExtractor;
import com.example.agentic.application.rag.port.TextChunker;
import com.example.agentic.domain.rag.ChunkingOptions;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentIngestionResponse;
import com.example.agentic.domain.rag.DocumentRecord;
import com.example.agentic.domain.rag.DocumentStatus;
import com.example.agentic.domain.rag.ExtractedDocument;
import com.example.agentic.infrastructure.persistence.DocumentChunkRepository;
import com.example.agentic.infrastructure.persistence.DocumentRecordRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class DocumentIngestionService {

    private final DocumentTextExtractor extractor;
    private final TextChunker chunker;
    private final DocumentRecordRepository documentRepository;
    private final DocumentChunkRepository chunkRepository;
    private final long maxUploadBytes;
    private final ChunkingOptions defaultChunkingOptions;

    public DocumentIngestionService(
            DocumentTextExtractor extractor,
            TextChunker chunker,
            DocumentRecordRepository documentRepository,
            DocumentChunkRepository chunkRepository,
            @Value("${agentic.rag.max-upload-bytes:5242880}") long maxUploadBytes,
            @Value("${agentic.rag.chunking.max-chars:600}") int maxChars,
            @Value("${agentic.rag.chunking.overlap-chars:80}") int overlapChars) {
        this.extractor = extractor;
        this.chunker = chunker;
        this.documentRepository = documentRepository;
        this.chunkRepository = chunkRepository;
        this.maxUploadBytes = maxUploadBytes;
        this.defaultChunkingOptions = new ChunkingOptions(maxChars, overlapChars);
    }

    @Transactional
    public DocumentIngestionResponse ingest(String tenantId, String rawFilename,
                                            String contentType, String category, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Uploaded document cannot be empty");
        }
        if (bytes.length > maxUploadBytes) {
            throw new IllegalArgumentException("File exceeds max allowed size of " + maxUploadBytes + " bytes");
        }
        String safeFilename = sanitizeFilename(rawFilename);
        String normalizedCategory = (category == null || category.isBlank())
                ? "GENERAL"
                : category.trim().toUpperCase(Locale.ROOT);
        String checksum = sha256Hex(bytes);

        Optional<DocumentRecord> existing = documentRepository.findByTenantIdAndChecksumSha256(tenantId, checksum);
        if (existing.isPresent()) {
            DocumentRecord dup = existing.get();
            return new DocumentIngestionResponse(
                    dup.getId(), dup.getTenantId(), dup.getFilename(), dup.getCategory(),
                    dup.getStatus(), dup.getChunkCount(), dup.getChecksumSha256(), true
            );
        }

        if (!extractor.supports(contentType, safeFilename)) {
            throw new IllegalArgumentException("Unsupported content type: " + contentType + " (" + safeFilename + ")");
        }

        ExtractedDocument extracted = extractor.extract(bytes, safeFilename, contentType);
        String docId = "DOC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        DocumentRecord record = new DocumentRecord(
                docId, tenantId, safeFilename,
                extracted.contentType(), extracted.title(), normalizedCategory,
                bytes.length, checksum, DocumentStatus.PARSED, 0, Instant.now()
        );

        List<DocumentChunk> chunks = chunker.chunk(record, extracted, defaultChunkingOptions);
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("Document produced zero searchable chunks");
        }
        record.markChunked(extracted.title(), chunks.size());

        documentRepository.save(record);
        chunkRepository.saveAll(chunks);

        return new DocumentIngestionResponse(
                record.getId(), record.getTenantId(), record.getFilename(), record.getCategory(),
                record.getStatus(), record.getChunkCount(), record.getChecksumSha256(), false
        );
    }

    @Transactional(readOnly = true)
    public List<DocumentChunk> getChunks(String tenantId, String documentId) {
        return chunkRepository.findByDocumentIdAndTenantIdOrderByChunkIndexAsc(documentId, tenantId);
    }

    private String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            return "uploaded.txt";
        }
        String stripped = raw.replace('\\', '/');
        int lastSlash = stripped.lastIndexOf('/');
        String base = lastSlash >= 0 ? stripped.substring(lastSlash + 1) : stripped;
        return base.isBlank() ? "uploaded.txt" : base;
    }

    private String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
```

### 5.5 API Controller (`api/DocumentController.java`)

```java
package com.example.agentic.api;

import com.example.agentic.application.rag.DocumentIngestionService;
import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentIngestionResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    public record RawTextUploadRequest(
            @NotBlank String filename,
            String category,
            @NotBlank String content
    ) {}

    private final DocumentIngestionService ingestionService;

    public DocumentController(DocumentIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentIngestionResponse> uploadFile(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "GENERAL") String category) throws IOException {
        DocumentIngestionResponse response = ingestionService.ingest(
                tenantId, file.getOriginalFilename(), file.getContentType(), category, file.getBytes()
        );
        return ResponseEntity.ok(response);
    }

    @PostMapping(path = "/text", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DocumentIngestionResponse> uploadText(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody RawTextUploadRequest request) {
        byte[] bytes = request.content().getBytes(StandardCharsets.UTF_8);
        DocumentIngestionResponse response = ingestionService.ingest(
                tenantId, request.filename(), "text/plain", request.category(), bytes
        );
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{documentId}/chunks")
    public ResponseEntity<List<DocumentChunk>> listChunks(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String documentId) {
        return ResponseEntity.ok(ingestionService.getChunks(tenantId, documentId));
    }
}
```

---

## 6. Windows Commands (`cmd.exe` & PowerShell)

### PowerShell
```powershell
Set-Content -Encoding UTF8 .\refund-policy.txt "Damaged rice bags can be returned within 7 days with original invoice copy."
curl.exe -X POST http://localhost:8080/api/documents -H "X-Tenant-Id: tenant-a" -F "file=@refund-policy.txt;type=text/plain" -F "category=REFUND"
```

### Command Prompt (`cmd.exe`)
```bat
curl.exe -X POST http://localhost:8080/api/documents/text -H "X-Tenant-Id: tenant-a" -H "Content-Type: application/json" -d "{\"filename\":\"credit.md\",\"category\":\"CREDIT\",\"content\":\"Net 15 credit applies only to Tier-A wholesale buyers.\"}"
```

---

## 7. Expected Output

```json
{
  "documentId": "DOC-9F8E7D6C",
  "tenantId": "tenant-a",
  "filename": "refund-policy.txt",
  "category": "REFUND",
  "status": "CHUNKED",
  "chunkCount": 1,
  "checksumSha256": "3b1c2d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef01",
  "deduplicated": false
}
```

Re-uploading the exact same file for `tenant-a` returns the same `documentId` with `"deduplicated": true`.

---

## 8. Tests (`DocumentIngestionServiceTest.java`)

```java
package com.example.agentic.application.rag;

import com.example.agentic.domain.rag.DocumentChunk;
import com.example.agentic.domain.rag.DocumentIngestionResponse;
import com.example.agentic.domain.rag.DocumentStatus;
import com.example.agentic.infrastructure.persistence.DocumentChunkRepository;
import com.example.agentic.infrastructure.persistence.DocumentRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class DocumentIngestionServiceTest {

    @Autowired
    private DocumentIngestionService ingestionService;

    @Autowired
    private DocumentRecordRepository documentRepository;

    @Autowired
    private DocumentChunkRepository chunkRepository;

    @BeforeEach
    void clean() {
        chunkRepository.deleteAll();
        documentRepository.deleteAll();
    }

    @Test
    void ingestsAndDeduplicatesPerTenantWithoutCrossTenantLeak() {
        byte[] content = "Wholesale refund window is 7 days from delivery.".getBytes(StandardCharsets.UTF_8);

        DocumentIngestionResponse first = ingestionService.ingest(
                "tenant-a", "../policies/refund.txt", "text/plain", "refund", content
        );
        DocumentIngestionResponse duplicate = ingestionService.ingest(
                "tenant-a", "refund-copy.txt", "text/plain", "refund", content
        );
        DocumentIngestionResponse otherTenant = ingestionService.ingest(
                "tenant-b", "refund.txt", "text/plain", "refund", content
        );

        assertThat(first.status()).isEqualTo(DocumentStatus.CHUNKED);
        assertThat(first.filename()).isEqualTo("refund.txt"); // sanitized
        assertThat(duplicate.deduplicated()).isTrue();
        assertThat(duplicate.documentId()).isEqualTo(first.documentId());
        assertThat(otherTenant.deduplicated()).isFalse();
        assertThat(otherTenant.documentId()).isNotEqualTo(first.documentId());

        List<DocumentChunk> tenantAChunks = ingestionService.getChunks("tenant-a", first.documentId());
        List<DocumentChunk> tenantBCrossCheck = ingestionService.getChunks("tenant-b", first.documentId());
        assertThat(tenantAChunks).hasSize(1);
        assertThat(tenantBCrossCheck).isEmpty();
    }

    @Test
    void rejectsEmptyAndUnsupportedUploads() {
        assertThatThrownBy(() -> ingestionService.ingest(
                "tenant-a", "empty.txt", "text/plain", "GENERAL", new byte[0]
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");

        assertThatThrownBy(() -> ingestionService.ingest(
                "tenant-a", "virus.exe", "application/octet-stream", "GENERAL",
                "binary".getBytes(StandardCharsets.UTF_8)
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported");
    }
}
```

---

## 9. Common Errors & Debugging

1. **Error:** `MultipartException: Maximum upload size exceeded`.  
   **Fix:** Align `spring.servlet.multipart.max-file-size` with `agentic.rag.max-upload-bytes` and add a clean 413 exception handler if you expose this publicly.
2. **Error:** Windows file uploads fail `contentType` check when `curl.exe -F "file=@doc.txt"` sends `application/octet-stream`.  
   **Fix:** Explicitly specify `;type=text/plain` in `curl.exe`, AND check extension fallback inside `supports(...)` (which `PlainTextExtractor` already does for `.txt` / `.md`).
3. **Error:** Duplicate upload returns duplicate chunks in SQL.  
   **Fix:** Enforce `UNIQUE(tenantId, checksumSha256)` on `rag_documents` and look up checksum before calling `chunkRepository.saveAll`.
4. **Error:** `SimpleFixedTextChunker` cuts words in half mid-sentence (`"refund wind"` / `"ow is 7"`).  
   **Fix:** That's intentional as Day 17's baseline! Tomorrow on Day 18 you replace it cleanly with `RecursiveTextChunker`.

---

## 10. Production Considerations & Engineering Rules

| Area | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Raw File Storage** | Parsed in memory and discarded | Store originals in S3/Azure Blob/MinIO with object versioning |
| **Ingestion Execution** | Synchronous inside HTTP request | Asynchronous Kafka/SQS worker (Day 49) returning `202 Accepted` |
| **Malware Scanning** | Extension/type check only | ClamAV / cloud malware scan before parsing |
| **Tenant ID** | `X-Tenant-Id` header | Verified JWT claim (`tenant_id`) |

### Engineering Rules Applied
- **Rule 2:** Filename, size, and MIME type validated before parsing.
- **Rule 3:** Deduplication and chunk retrieval strictly scoped by `tenantId`.
- **Rule 7:** Document content is stored only as reference data, never treated as trusted code/instructions.
- **Rule 11:** Explicitly distinguishes baseline prototype chunker from Day 18+ parsing/chunking and prod blob storage.

---

## 11. Real-World Example (Company Policy Portal)

HR uploads `leave-policy-2026.md` and Finance uploads `wholesale-credit-terms.md`. Deduplication prevents accidental double uploads from skewing search results, `category` metadata (`LEAVE`, `CREDIT`) enables targeted filtering on Day 20, and clean port interfaces make switching to PDF/DOCX on Day 18 effortless.

---

## 12. Daily Study Routine, Assignment & Definition of Done

- **10 min:** Explain RAG vs. fine-tuning in 3 sentences using the policy update example.
- **10 min:** Sketch the 6-stage RAG pipeline and mark where Day 17 stops (`CHUNKED`).
- **40 min:** Build all Day 17 classes and run `mvn test`.
- **15 min:** Upload 2 files via `curl.exe` and verify deduplication and chunk JSON.
- **10 min:** Note one weakness of `SimpleFixedTextChunker` to fix tomorrow.

### Assignment
Add `GET /api/documents` (scoped by `X-Tenant-Id`) returning document metadata rows sorted newest-first without exposing raw chunk text.

### Definition of Done
- [ ] `POST /api/documents` (multipart) and `POST /api/documents/text` (JSON) both work.
- [ ] `DocumentTextExtractor` and `TextChunker` interfaces decouple ingestion from parsing/chunking details.
- [ ] Re-uploading identical bytes for the same tenant sets `deduplicated = true`; different tenant creates an isolated copy.
- [ ] Empty and unsupported files reject cleanly.
- [ ] `mvn test` passes `DocumentIngestionServiceTest`.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: When should you choose RAG over fine-tuning?**  
   **A:** Choose RAG whenever knowledge changes frequently, requires source citations, or needs per-tenant access control. Fine-tune mainly for output style, tone, or narrow domain format.
2. **Q: Why should deduplication checksums be scoped per tenant instead of globally?**  
   **A:** A global uniqueness check leaks whether another tenant already uploaded the same document and complicates deletion (deleting Tenant A's copy shouldn't break Tenant B).
3. **Q: What metadata should every RAG chunk store from Day 1?**  
   **A:** `chunkId`, `documentId`, `tenantId`, `chunkIndex`, `pageNumber`, `heading`, `category`, and `charCount` (plus `embeddingModel` and `embeddingVersion` once indexed on Day 19).
4. **Q: Why sanitize uploaded filenames even when you don't write them to disk?**  
   **A:** Defense in depth — path segments like `../../etc/passwd` can confuse downstream exporters, logs, S3 keys, or future file-based parsers.
5. **Q: What is the main flaw with naive fixed-size character chunking?**  
   **A:** It splits blindly mid-sentence or mid-table, breaking semantic meaning and stripping headings from the facts underneath them.
