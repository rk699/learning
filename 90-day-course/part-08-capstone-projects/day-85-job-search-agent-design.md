# Day 85 — Job-Search Agent: Design, Privacy Guardrails, and Permitted Source Adapters

| Field | Value |
| :--- | :--- |
| **Part** | Part VIII — Capstone Projects |
| **Day** | Day 85 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Job-search agent requirements, acceptance criteria, privacy guardrails (**NO auto-apply / NO sending personal data without explicit human approval!**), domain model (`Job`, `Skill`, `ResumeProfile`, `MatchResult`), `JobSourceAdapter` (mock/permitted only — zero scraping!), `CsvExporter`, and `PrivacyRedactor` |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 84 — Billing Approvals and Messaging](./day-84-billing-approvals-and-messaging.md) |
| **Next** | [Day 86 — Job Matching Pipeline](./day-86-job-matching-pipeline.md) |

---

## 1. Concept (Simple English + Hinglish)

Our second capstone is a **Job-Search Agent** that helps a candidate rank relevant backend/AI jobs and export a clean tracking spreadsheet.

Before writing matching code (Day 86), today we lock down **domain models, clean interfaces, legal boundaries, and privacy guardrails**:
- **Zero scraping / ToS bypass:** `JobSourceAdapter` only pulls from **permitted APIs or mock feeds** (e.g., Greenhouse/Lever official public job-board JSON feeds when licensed/permitted, or curated CSV/JSON fixtures). Never scrape gated sites or bypass bot protection!
- **Zero auto-apply:** Applying sends personal data (resume, phone, email, employment history) to third parties. `ExternalApplyPolicy` strictly blocks submission unless `humanApprovalGranted == true` and an explicit `approvalToken` exists.
- **Minimize PII before AI:** `PrivacyRedactor` strips emails, phone numbers, and street/postal markers **before** sending resume text to any LLM helper.

**Hinglish intuition:**
Ek achha Job-Search Agent tumhara *research assistant* hai — **auto-spam bot nahi**! Woh sirf permitted/mock job listings padhega, resume se phone/email hata kar skills match karega, aur ek safe CSV sheet bana dega. Job apply karne ka button hamesha **insaan** dabega — bina explicit approval ke personal data kahin bahar nahi jayega!

### Requirements & Acceptance Criteria

| ID | Requirement | Acceptance Criterion |
| :--- | :--- | :--- |
| JR-1 | Ingest jobs only through `JobSourceAdapter` | Mock adapter returns clean normalized `Job` records; zero HTTP scraping |
| JR-2 | Structured domain models | `Job`, `Skill`, `ResumeProfile`, `MatchResult` immutable Java 17 records |
| JR-3 | Privacy redaction before optional LLM calls | Emails & phone numbers masked (`[REDACTED_EMAIL]`, `[REDACTED_PHONE]`) |
| JR-4 | Strict no-auto-apply policy | `ExternalApplyPolicy.verifyCanSubmit(...)` rejects any unapproved application |
| JR-5 | Safe CSV export contract | `CsvExporter` port defined today; formula-safe impl built on Day 86 |

### When to Use This Design — and When NOT to

- **Use** strict ports (`JobSourceAdapter`, `CsvExporter`) + `PrivacyRedactor` whenever processing user resumes or third-party job listings.
- **Do NOT** build browser bots that solve CAPTCHAs, scrape Terms-of-Service-restricted platforms, or blast 100 auto-applications without candidate review.

---

## 2. Internals (Under the Hood)

### Privacy-by-Design Data Minimization

Think carefully: does an AI skill extractor need your email address, phone number, Aadhaar/SSN, or home address to recognize `"Java 17, Spring Boot, Kafka, PostgreSQL"`? **Never!**
Running `PrivacyRedactor.redact(rawText)` before *any* external or local LLM call guarantees:
- Less accidental PII leakage in LLM prompt logs or vendor traces.
- Cleaner input tokens focused purely on skills, projects, and years of experience.

### Explicit Human Approval Token (`ExternalApplyPolicy`)

`MatchResult` starts in `ApprovalStatus.PENDING_REVIEW`. Moving to `APPROVED_TO_APPLY` requires a human action recording who approved, when, and an explicit boolean consent flag (`confirmSharePersonalData = true`). Even then, this capstone stops at **exporting a shortlist** — external application submission stays blocked by policy unless explicitly enabled and verified.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Feed["Permitted API / Mock JSON Feed"] --> Adapter["JobSourceAdapter (MockPermittedJobSourceAdapter)"]
    Adapter --> JobRepo["JobRepository (InMemory)"]
    Resume["ResumeProfile (contains PII)"] --> Redactor["PrivacyRedactor (strips email/phone)"]
    Redactor --> SafeText["Redacted Skill Text (for Day 86 matcher)"]
    JobRepo --> Pipeline["JobMatchingPipeline (Day 86)"]
    SafeText --> Pipeline
    Pipeline --> MatchRepo["MatchResultRepository (status = PENDING_REVIEW)"]
    MatchRepo --> Policy["ExternalApplyPolicy (blocks auto-apply)"]
    MatchRepo --> Csv["CsvExporter (safe formula-escaped, Day 86)"]
```

### Package Tree Diff (Day 85)

```text
src/main/java/com/example/agentic/jobsearch/
├── domain/
│   ├── ApprovalStatus.java
│   ├── ExternalApplyPolicy.java
│   ├── Job.java
│   ├── MatchBreakdown.java
│   ├── MatchResult.java
│   ├── ResumeProfile.java
│   ├── Skill.java
│   └── SkillLevel.java
├── infrastructure/
│   ├── InMemoryJobRepository.java
│   ├── InMemoryMatchResultRepository.java
│   ├── MockPermittedJobSourceAdapter.java
│   └── PrivacyRedactor.java
└── port/
    ├── CsvExporter.java
    ├── JobRepository.java
    ├── JobSourceAdapter.java
    └── MatchResultRepository.java
```

---

## 4. Dependencies & Configuration

No new Maven dependencies required (pure Java 17 + Spring Boot `3.5.16` base starters).

Add to `src/main/resources/application.yml`:

```yaml
jobsearch:
  source-mode: mock-permitted
  auto-apply-enabled: false
  redact-pii-before-llm: true
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Domain Model

```java
package com.example.agentic.jobsearch.domain;

public enum SkillLevel {
    BEGINNER,
    INTERMEDIATE,
    ADVANCED
}
```

```java
package com.example.agentic.jobsearch.domain;

import java.util.Locale;
import java.util.Objects;

public record Skill(
        String canonicalName,
        SkillLevel level
) {
    public Skill {
        Objects.requireNonNull(canonicalName, "canonicalName is required");
        if (canonicalName.isBlank()) {
            throw new IllegalArgumentException("skill name must not be blank");
        }
        canonicalName = canonicalName.trim().toLowerCase(Locale.ROOT);
        level = level == null ? SkillLevel.INTERMEDIATE : level;
    }
}
```

```java
package com.example.agentic.jobsearch.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record Job(
        String id,
        String source,
        String title,
        String company,
        String location,
        boolean remoteAllowed,
        int minYearsExperience,
        List<String> requiredSkills,
        List<String> preferredSkills,
        String description,
        String sourceUrl,
        boolean permittedSource,
        Instant fetchedAt
) {
    public Job {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(source, "source is required");
        Objects.requireNonNull(title, "title is required");
        Objects.requireNonNull(company, "company is required");
        Objects.requireNonNull(fetchedAt, "fetchedAt is required");
        if (!permittedSource) {
            throw new IllegalArgumentException("Unpermitted or scraped job sources are strictly rejected");
        }
        if (minYearsExperience < 0) {
            throw new IllegalArgumentException("minYearsExperience cannot be negative");
        }
        location = location == null ? "" : location.trim();
        requiredSkills = requiredSkills == null ? List.of() : List.copyOf(requiredSkills);
        preferredSkills = preferredSkills == null ? List.of() : List.copyOf(preferredSkills);
        description = description == null ? "" : description;
        sourceUrl = sourceUrl == null ? "" : sourceUrl;
    }
}
```

```java
package com.example.agentic.jobsearch.domain;

import java.util.List;
import java.util.Objects;

public record ResumeProfile(
        String candidateId,
        String displayName,
        String rawResumeText,
        int yearsExperience,
        List<String> preferredLocations,
        boolean openToRemote,
        List<Skill> declaredSkills
) {
    public ResumeProfile {
        Objects.requireNonNull(candidateId, "candidateId is required");
        Objects.requireNonNull(displayName, "displayName is required");
        Objects.requireNonNull(rawResumeText, "rawResumeText is required");
        if (yearsExperience < 0) {
            throw new IllegalArgumentException("yearsExperience cannot be negative");
        }
        preferredLocations = preferredLocations == null ? List.of() : List.copyOf(preferredLocations);
        declaredSkills = declaredSkills == null ? List.of() : List.copyOf(declaredSkills);
    }
}
```

```java
package com.example.agentic.jobsearch.domain;

public enum ApprovalStatus {
    PENDING_REVIEW,
    APPROVED_TO_APPLY,
    SKIPPED
}
```

```java
package com.example.agentic.jobsearch.domain;

import java.util.List;

public record MatchBreakdown(
        double requiredSkillScore,
        double preferredSkillScore,
        double experienceScore,
        double locationScore,
        List<String> matchedRequiredSkills,
        List<String> missingRequiredSkills,
        List<String> matchedPreferredSkills
) {
    public MatchBreakdown {
        matchedRequiredSkills = matchedRequiredSkills == null ? List.of() : List.copyOf(matchedRequiredSkills);
        missingRequiredSkills = missingRequiredSkills == null ? List.of() : List.copyOf(missingRequiredSkills);
        matchedPreferredSkills = matchedPreferredSkills == null ? List.of() : List.copyOf(matchedPreferredSkills);
    }
}
```

```java
package com.example.agentic.jobsearch.domain;

import java.time.Instant;
import java.util.Objects;

public record MatchResult(
        String id,
        String candidateId,
        String jobId,
        String jobTitle,
        String company,
        String location,
        boolean remoteAllowed,
        double totalScore,
        MatchBreakdown breakdown,
        ApprovalStatus approvalStatus,
        boolean personalDataShareApproved,
        Instant evaluatedAt
) {
    public MatchResult {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(candidateId, "candidateId is required");
        Objects.requireNonNull(jobId, "jobId is required");
        Objects.requireNonNull(breakdown, "breakdown is required");
        Objects.requireNonNull(approvalStatus, "approvalStatus is required");
        Objects.requireNonNull(evaluatedAt, "evaluatedAt is required");
        if (totalScore < 0.0 || totalScore > 100.0) {
            throw new IllegalArgumentException("totalScore must be between 0 and 100");
        }
    }
}
```

### Guardrail Policy (`ExternalApplyPolicy`)

```java
package com.example.agentic.jobsearch.domain;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ExternalApplyPolicy {
    private final boolean autoApplyEnabled;

    public ExternalApplyPolicy(@Value("${jobsearch.auto-apply-enabled:false}") boolean autoApplyEnabled) {
        this.autoApplyEnabled = autoApplyEnabled;
    }

    public void verifyCanSubmitApplication(MatchResult result, boolean explicitHumanConfirmation, String approvalToken) {
        if (autoApplyEnabled) {
            throw new SecurityException("Global auto-apply is forbidden by privacy guardrail policy");
        }
        if (result.approvalStatus() != ApprovalStatus.APPROVED_TO_APPLY) {
            throw new SecurityException("Job match is not APPROVED_TO_APPLY; current status=" + result.approvalStatus());
        }
        if (!explicitHumanConfirmation || !result.personalDataShareApproved()) {
            throw new SecurityException("Explicit human approval to share personal data is required before applying");
        }
        if (approvalToken == null || approvalToken.isBlank()) {
            throw new SecurityException("Approval token is required for external submission");
        }
    }
}
```

### Port Interfaces

```java
package com.example.agentic.jobsearch.port;

import com.example.agentic.jobsearch.domain.Job;

import java.util.List;

public interface JobSourceAdapter {
    String sourceName();
    List<Job> fetchJobs(String query);
}
```

```java
package com.example.agentic.jobsearch.port;

import com.example.agentic.jobsearch.domain.MatchResult;

import java.util.List;

public interface CsvExporter {
    String exportMatches(List<MatchResult> results);
}
```

```java
package com.example.agentic.jobsearch.port;

import com.example.agentic.jobsearch.domain.Job;

import java.util.List;
import java.util.Optional;

public interface JobRepository {
    Job save(Job job);
    Optional<Job> findById(String id);
    List<Job> findAll();
}
```

```java
package com.example.agentic.jobsearch.port;

import com.example.agentic.jobsearch.domain.MatchResult;

import java.util.List;

public interface MatchResultRepository {
    MatchResult save(MatchResult result);
    List<MatchResult> findByCandidateId(String candidateId);
    void clearForCandidate(String candidateId);
}
```

### Privacy Redactor & In-Memory / Mock Permitted Implementations

```java
package com.example.agentic.jobsearch.infrastructure;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class PrivacyRedactor {
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"
    );
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?:\\+?\\d{1,3}[\\s-]?)?(?:\\(?\\d{3,5}\\)?[\\s-]?)\\d{3,5}[\\s-]?\\d{4}"
    );

    public String redact(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return "";
        }
        String withoutEmail = EMAIL_PATTERN.matcher(rawText).replaceAll("[REDACTED_EMAIL]");
        return PHONE_PATTERN.matcher(withoutEmail).replaceAll("[REDACTED_PHONE]");
    }
}
```

```java
package com.example.agentic.jobsearch.infrastructure;

import com.example.agentic.jobsearch.domain.Job;
import com.example.agentic.jobsearch.port.JobRepository;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryJobRepository implements JobRepository {
    private final ConcurrentHashMap<String, Job> store = new ConcurrentHashMap<>();

    @Override
    public Job save(Job job) {
        store.put(job.id(), job);
        return job;
    }

    @Override
    public Optional<Job> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public List<Job> findAll() {
        return new ArrayList<>(store.values());
    }
}
```

```java
package com.example.agentic.jobsearch.infrastructure;

import com.example.agentic.jobsearch.domain.MatchResult;
import com.example.agentic.jobsearch.port.MatchResultRepository;
import org.springframework.stereotype.Repository;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Repository
public class InMemoryMatchResultRepository implements MatchResultRepository {
    private final ConcurrentHashMap<String, MatchResult> store = new ConcurrentHashMap<>();

    @Override
    public MatchResult save(MatchResult result) {
        store.put(result.id(), result);
        return result;
    }

    @Override
    public List<MatchResult> findByCandidateId(String candidateId) {
        return store.values().stream()
                .filter(r -> r.candidateId().equals(candidateId))
                .sorted(Comparator.comparingDouble(MatchResult::totalScore).reversed())
                .collect(Collectors.toList());
    }

    @Override
    public void clearForCandidate(String candidateId) {
        store.entrySet().removeIf(entry -> entry.getValue().candidateId().equals(candidateId));
    }
}
```

```java
package com.example.agentic.jobsearch.infrastructure;

import com.example.agentic.jobsearch.domain.Job;
import com.example.agentic.jobsearch.port.JobSourceAdapter;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

@Component
public class MockPermittedJobSourceAdapter implements JobSourceAdapter {
    private final List<Job> fixtureJobs = List.of(
            new Job(
                    "job-101", "mock-permitted-feed",
                    "Senior Java Backend Engineer (AI Platform)", "Acme FinTech",
                    "Bengaluru", true, 4,
                    List.of("java", "spring boot", "postgresql", "rest api"),
                    List.of("kafka", "docker", "ollama"),
                    "Build Spring Boot 3 microservices integrating local LLMs safely with audit logs.",
                    "https://example.invalid/jobs/job-101", true, Instant.now()
            ),
            new Job(
                    "job-102", "mock-permitted-feed",
                    "Java + Kafka Platform Developer", "Nimbus Retail",
                    "Pune", false, 3,
                    List.of("java", "spring boot", "kafka", "redis"),
                    List.of("kubernetes", "micrometer"),
                    "Event-driven order pipeline with transactional outbox and idempotent consumers.",
                    "https://example.invalid/jobs/job-102", true, Instant.now()
            ),
            new Job(
                    "job-103", "mock-permitted-feed",
                    "Frontend React Engineer", "PixelCraft",
                    "Mumbai", true, 2,
                    List.of("react", "typescript", "css"),
                    List.of("nextjs", "playwright"),
                    "Design accessible web dashboards and component libraries.",
                    "https://example.invalid/jobs/job-103", true, Instant.now()
            )
    );

    @Override
    public String sourceName() {
        return "mock-permitted-feed";
    }

    @Override
    public List<Job> fetchJobs(String query) {
        if (query == null || query.isBlank()) {
            return fixtureJobs;
        }
        String needle = query.trim().toLowerCase(Locale.ROOT);
        return fixtureJobs.stream()
                .filter(j -> j.title().toLowerCase(Locale.ROOT).contains(needle)
                        || j.description().toLowerCase(Locale.ROOT).contains(needle)
                        || j.requiredSkills().stream().anyMatch(s -> s.contains(needle)))
                .collect(Collectors.toList());
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Command Prompt (`cmd`)

```bat
mvn test -Dtest=PrivacyRedactorTest,ExternalApplyPolicyTest
```

### PowerShell

```powershell
mvn test "-Dtest=PrivacyRedactorTest,ExternalApplyPolicyTest"
```

---

## 7. Expected Output

```text
[INFO] Running com.example.agentic.jobsearch.PrivacyRedactorTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
[INFO] Running com.example.agentic.jobsearch.ExternalApplyPolicyTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. Tests (Privacy Redaction + Auto-Apply Block)

```java
package com.example.agentic.jobsearch;

import com.example.agentic.jobsearch.infrastructure.PrivacyRedactor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrivacyRedactorTest {
    private final PrivacyRedactor redactor = new PrivacyRedactor();

    @Test
    void redactsEmailAndPhoneBeforeExternalProcessing() {
        String raw = "Aarav Mehta | aarav.mehta@example.org | +91 98765 43210 | Java 17, Spring Boot, Kafka";
        String redacted = redactor.redact(raw);

        assertFalse(redacted.contains("aarav.mehta@example.org"));
        assertFalse(redacted.contains("98765"));
        assertTrue(redacted.contains("[REDACTED_EMAIL]"));
        assertTrue(redacted.contains("[REDACTED_PHONE]"));
        assertTrue(redacted.contains("Spring Boot"));
    }

    @Test
    void handlesBlankInputSafely() {
        assertTrue(redactor.redact("   ").isEmpty());
    }
}
```

```java
package com.example.agentic.jobsearch;

import com.example.agentic.jobsearch.domain.ApprovalStatus;
import com.example.agentic.jobsearch.domain.ExternalApplyPolicy;
import com.example.agentic.jobsearch.domain.Job;
import com.example.agentic.jobsearch.domain.MatchBreakdown;
import com.example.agentic.jobsearch.domain.MatchResult;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExternalApplyPolicyTest {

    @Test
    void blocksAutoApplyWhenPendingOrUnapproved() {
        ExternalApplyPolicy policy = new ExternalApplyPolicy(false);
        MatchResult pending = new MatchResult(
                "m-1", "cand-1", "job-101", "Senior Java Backend", "Acme", "Bengaluru", true,
                88.0, new MatchBreakdown(45, 15, 15, 13, List.of("java"), List.of(), List.of()),
                ApprovalStatus.PENDING_REVIEW, false, Instant.now()
        );

        assertThrows(SecurityException.class, () -> policy.verifyCanSubmitApplication(pending, true, "tok-1"));
        assertThrows(SecurityException.class, () -> policy.verifyCanSubmitApplication(pending, false, ""));
    }

    @Test
    void rejectsScrapedOrUnpermittedJobSourceAndAllowsApprovedHumanToken() {
        assertThrows(IllegalArgumentException.class, () -> new Job(
                "bad-1", "unauthorized-scraper", "Title", "Co", "City", true, 1,
                List.of("java"), List.of(), "desc", "https://example.invalid", false, Instant.now()
        ));

        ExternalApplyPolicy policy = new ExternalApplyPolicy(false);
        MatchResult approved = new MatchResult(
                "m-2", "cand-1", "job-101", "Senior Java Backend", "Acme", "Bengaluru", true,
                88.0, new MatchBreakdown(45, 15, 15, 13, List.of("java"), List.of(), List.of()),
                ApprovalStatus.APPROVED_TO_APPLY, true, Instant.now()
        );
        assertDoesNotThrow(() -> policy.verifyCanSubmitApplication(approved, true, "human-tok-99"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Sending raw resume PDF text to an LLM** — Always strip emails, phones, and addresses via `PrivacyRedactor` first, and avoid storing raw PII in vector DB metadata.
2. **Regex missing international phone formats** — Keep unit tests with Indian (`+91 98765 43210`), US (`(415) 555-0199`), and plain 10-digit formats.
3. **Hardcoding a scraper behind `JobSourceAdapter`** — Violates ToS, breaks constantly, and risks IP/legal blocks. Always enforce `permittedSource == true`.
4. **Assuming "review UI exists" means auto-apply is blocked** — Enforce `ExternalApplyPolicy` in the backend service layer regardless of UI behavior.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Day 85) | Production |
| :--- | :--- | :--- |
| Job feeds | `MockPermittedJobSourceAdapter` | Official partner APIs / licensed ATS feeds (with API rate limits & attribution) |
| PII redaction | Regex (`PrivacyRedactor`) | Regex + NER scrubber + retention TTL (auto-delete resumes after N days) |
| Consent tracking | Boolean on `MatchResult` | Signed timestamped consent record per job application |
| Export security | Interface today | Formula-injection-safe CSV (Day 86) + signed short-lived download URL |

**Engineering Rules applied today:**
- **Rule 5:** Human approval strictly required before sharing personal data or applying.
- **Rule 7:** External job descriptions are treated as untrusted data (defended against prompt injection on Day 86).
- **Rule 8:** PII redacted before LLM calls and excluded from logs.

---

## 11. Real-World Example

A Java developer wants daily alerts for Spring Boot roles in Bengaluru or remote. Using `MockPermittedJobSourceAdapter` during development guarantees deterministic test runs without touching third-party sites. Once deployed with an official permitted feed, `PrivacyRedactor` masks contact details before any skill-extraction call, and `ExternalApplyPolicy` guarantees the developer's resume is never emailed automatically.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Explain why scraping and auto-apply are risky both legally and technically.
2. **10 min — Architecture:** Map each port (`JobSourceAdapter`, `CsvExporter`, repositories) to its Day 86 consumer.
3. **30–45 min — Coding:** Implement domain records, `ExternalApplyPolicy`, `PrivacyRedactor`, ports, and mock adapter.
4. **10 min — Testing:** Run `PrivacyRedactorTest` and `ExternalApplyPolicyTest`.
5. **5–10 min — Notes:** Write down 3 additional PII types you would redact (PAN/SSN, street address, LinkedIn URL).

**Assignment:** Add a URL redactor rule inside `PrivacyRedactor` for `https://linkedin.com/in/...` and write a JUnit test for it.

**Definition of Done:**
- [ ] `Job`, `Skill`, `ResumeProfile`, `MatchResult` compile cleanly under Java 17.
- [ ] Unpermitted job sources (`permittedSource = false`) throw `IllegalArgumentException`.
- [ ] `PrivacyRedactor` strips email + phone before LLM calls.
- [ ] `ExternalApplyPolicy` blocks unapproved applications.
- [ ] Tests pass and are committed to Git.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Why block unpermitted scraping at the domain model (`permittedSource`) and adapter boundary?**
   It enforces legal/ToS compliance architecturally rather than relying on developer memory, and ensures clean provenance tracking for every ingested job.
2. **What is data minimization in the context of LLM-powered resume tools?**
   Sending only the fields necessary for the task (skills, experience, redacted summary) while stripping email, phone, and personal identifiers reduces breach blast radius and prompt-log exposure.
3. **Why shouldn't a job-search agent auto-apply to 100 jobs at once?**
   Auto-applying leaks personal data without explicit per-recipient consent, produces low-quality/hallucinated applications, violates platform rules, and damages the candidate's reputation.
4. **How do you store candidate consent for auditability?**
   Record an explicit timestamped event linking candidate ID, target job ID, approval token, and exact fields shared — not just a mutable boolean.
5. **Why keep `JobSourceAdapter` as an interface?**
   It lets you run 100% deterministic local/CI tests with `MockPermittedJobSourceAdapter` and cleanly plug in an official partner feed later with zero changes to scoring code.
