# Day 53 — Secrets Management, PII Minimization, Log Masking, and Retention

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 53 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Logback 1.5 \| Maven |
| **Deliverable** | Externalized secret configuration (`@ConfigurationProperties` with redacted `toString()`), `PiiMasker` applied before prompts and telemetry, Logback `MessageConverter` (`logback-spring.xml`), PII-minimized `SafePromptBuilder`, and automated tests asserting secrets never leak into prompts or logs |
| **Navigation** | [← Prev: Day 52](./day-52-authentication-and-authorization.md) · [Index](../README.md) · [Next: Day 54 →](./day-54-performance.md) |

---

## 1. Concept

AI backends amplify data-leak bugs. In a traditional CRUD app, accidentally logging a request object leaks it into log storage. In an AI backend, carelessly forwarding a full customer object into an LLM prompt **sends PII and secrets out to an external model provider**, stores them in prompt traces, and risks leaking them back in completions!

Four enterprise controls prevent secret and PII leakage:
1. **Externalized secrets:** Never hardcode API keys, DB passwords, or JWT signing secrets in `application.yml`, source code, or Git. Inject via environment variables locally and secret managers (HashiCorp Vault, AWS Secrets Manager, Azure Key Vault) in production.
2. **PII minimization:** Send the LLM **only** the fields required for the task (e.g., `SKU-OIL-1L`, `quantity: 50`, `orderRef: ORD-91`) — strip emails, phone numbers, Aadhaar, PAN, street addresses, and Bearer tokens *before* prompt formatting.
3. **Deterministic masking (`PiiMasker`):** Redact secrets (`sk-...`, `Bearer ...`, `ghp_...`), emails, phone numbers, PAN, Aadhaar-like 12-digit IDs, and card numbers before prompts, audit events, and logs.
4. **Automatic Logback masking:** Attach a custom `MessageConverter` in `logback-spring.xml` so even an accidental `log.info("payload={}", rawText)` gets redacted automatically at the logging boundary!

**Hinglish intuition:** *LLM ko "need-to-know" basis pe data do — jaise tailor ko aap sirf apna naap dete ho, apna Aadhaar card, bank PIN aur passport nahi! Aur code mein har jagah double safety rakho: prompt banne se pehle `PiiMasker` chalao, aur Logback converter se logs ko automatically mask karo taaki galti se bhi koi API key ya phone number log file mein na chhup sake.*

### When Masking Is Enough vs When You Need Tokenization/Exclusion

| Data Type | Recommended Handling |
| :--- | :--- |
| API keys (`sk-...`), Bearer tokens, DB passwords | **Never** send to any LLM or log — exclude completely and mask as defense-in-depth |
| PAN, Aadhaar, card numbers, OTPs | Exclude from prompt payloads; mask in logs/traces |
| Customer email / phone | Omit unless strictly required; otherwise replace with reversible pseudonym (`USER_REF_42`) kept in backend DB only |

---

## 2. Internals (Under the Hood)

1. **Logback 1.5 `<conversionRule>` syntax:** Spring Boot `3.5.16` bundles Logback `1.5.x`. Use `converterClass="..."` (not the legacy `class` attribute) inside `<conversionRule conversionWord="maskedMsg" converterClass="..."/>`, and reference `%maskedMsg` instead of `%msg` in your console/file encoder pattern.
2. **`SecretsProperties.toString()` defense:** Spring Boot Actuator `/env` masks keys matching standard patterns (`*password*`, `*secret*`, `*key*`), **but** developers frequently log config beans or records during startup! Overriding `toString()` on `SecretsProperties` guarantees raw keys never appear in debug dumps or stack summaries.
3. **Vault-ready configuration:** Spring Boot supports `spring.config.import: optional:vault://` (with `spring-cloud-starter-vault-config`) or Kubernetes Secret volumes mapped directly to env vars (`OPENAI_API_KEY`, `DB_PASSWORD`). Using `${ENV_VAR:}` placeholders keeps your app 12-factor and secret-manager neutral.
4. **Regex masking order matters:** Mask `Bearer ...` and `sk-...` tokens *before* numeric patterns so long token strings don't get partially mangled by phone/card regexes.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Env["Env Vars / Vault / K8s Secrets"] --> Props["SecretsProperties (Redacted toString)"]
    Input["Raw User / Support Payload"] --> Min["SafePromptBuilder (PII Minimization)"]
    Min --> Mask["PiiMasker (Regex Redaction)"]
    Mask --> LLM["LLM Client (Zero Secrets / Zero Raw PII)"]
    AppLog["SLF4J log.info / log.error"] --> Logback["MaskingLogbackConverter (%maskedMsg)"]
    Logback --> Sink["Console / Centralized Logs (Redacted)"]
```

### Package Tree Diff (`com.example.agentic.privacy`)

```text
src/main/resources/
├── application.yml
└── logback-spring.xml

src/main/java/com/example/agentic/privacy/
├── config/
│   └── SecretsProperties.java
├── service/
│   ├── PiiMasker.java
│   ├── CustomerOrderInput.java
│   └── SafePromptBuilder.java
└── logging/
    └── MaskingLogbackConverter.java
```

---

## 4. Dependencies & Configuration

Uses the base Spring Boot `3.5.16` starter (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-test`).

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-privacy
  # Production Vault integration (uncomment with spring-cloud-starter-vault-config):
  # config:
  #   import: optional:vault://

app:
  secrets:
    llm-api-key: ${LLM_API_KEY:}
    webhook-signing-secret: ${WEBHOOK_SIGNING_SECRET:}
  retention:
    prompt-audit-days: 30

management:
  endpoint:
    env:
      show-values: never
```

### `src/main/resources/logback-spring.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>
    <conversionRule conversionWord="maskedMsg"
                    converterClass="com.example.agentic.privacy.logging.MaskingLogbackConverter"/>

    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <encoder>
            <pattern>%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%thread] [%X{correlationId:-none}] %logger{36} - %maskedMsg%n</pattern>
        </encoder>
    </appender>

    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
    </root>
</configuration>
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `config/SecretsProperties.java`

```java
package com.example.agentic.privacy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.secrets")
public class SecretsProperties {

    private String llmApiKey = "";
    private String webhookSigningSecret = "";

    public String getLlmApiKey() {
        return llmApiKey;
    }

    public void setLlmApiKey(String llmApiKey) {
        this.llmApiKey = llmApiKey;
    }

    public String getWebhookSigningSecret() {
        return webhookSigningSecret;
    }

    public void setWebhookSigningSecret(String webhookSigningSecret) {
        this.webhookSigningSecret = webhookSigningSecret;
    }

    public boolean hasLlmApiKey() {
        return llmApiKey != null && !llmApiKey.isBlank();
    }

    @Override
    public String toString() {
        return "SecretsProperties{llmApiKey="
                + (hasLlmApiKey() ? "[REDACTED]" : "[EMPTY]")
                + ", webhookSigningSecret="
                + (webhookSigningSecret != null && !webhookSigningSecret.isBlank() ? "[REDACTED]" : "[EMPTY]")
                + "}";
    }
}
```

> Enable binding by adding `@ConfigurationPropertiesScan` or `@EnableConfigurationProperties(SecretsProperties.class)` on your main `@SpringBootApplication` class.

### `service/PiiMasker.java`

```java
package com.example.agentic.privacy.service;

import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class PiiMasker {

    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-]{8,}");
    private static final Pattern API_KEY_SK = Pattern.compile("\\bsk-[A-Za-z0-9_\\-]{12,}\\b");
    private static final Pattern GITHUB_TOKEN = Pattern.compile("\\bgh[pousr]_[A-Za-z0-9]{16,}\\b");
    private static final Pattern EMAIL = Pattern.compile("\\b[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern PAN_INDIA = Pattern.compile("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b");
    private static final Pattern AADHAAR_LIKE = Pattern.compile("\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b");
    private static final Pattern CARD_NUMBER = Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");
    private static final Pattern PHONE_NUMBER = Pattern.compile("(?<!\\d)(?:\\+91[\\s-]?)?[6-9]\\d{9}(?!\\d)");

    public String mask(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String result = input;
        // Redact credentials FIRST before numeric patterns
        result = BEARER_TOKEN.matcher(result).replaceAll("Bearer [REDACTED_TOKEN]");
        result = API_KEY_SK.matcher(result).replaceAll("[REDACTED_API_KEY]");
        result = GITHUB_TOKEN.matcher(result).replaceAll("[REDACTED_TOKEN]");
        result = EMAIL.matcher(result).replaceAll("[REDACTED_EMAIL]");
        result = PAN_INDIA.matcher(result).replaceAll("[REDACTED_PAN]");
        result = CARD_NUMBER.matcher(result).replaceAll("[REDACTED_CARD]");
        result = AADHAAR_LIKE.matcher(result).replaceAll("[REDACTED_ID]");
        result = PHONE_NUMBER.matcher(result).replaceAll("[REDACTED_PHONE]");
        return result;
    }
}
```

### `logging/MaskingLogbackConverter.java`

```java
package com.example.agentic.privacy.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.example.agentic.privacy.service.PiiMasker;

public class MaskingLogbackConverter extends MessageConverter {

    private static final PiiMasker MASKER = new PiiMasker();

    @Override
    public String convert(ILoggingEvent event) {
        String message = super.convert(event);
        return MASKER.mask(message);
    }
}
```

### `service/CustomerOrderInput.java`

```java
package com.example.agentic.privacy.service;

public record CustomerOrderInput(
        String orderReference,
        String customerName,
        String customerEmail,
        String customerPhone,
        String panNumber,
        String sku,
        int quantity,
        String freeTextNote
) {
}
```

### `service/SafePromptBuilder.java`

```java
package com.example.agentic.privacy.service;

import org.springframework.stereotype.Component;

@Component
public class SafePromptBuilder {

    private final PiiMasker piiMasker;

    public SafePromptBuilder(PiiMasker piiMasker) {
        this.piiMasker = piiMasker;
    }

    /**
     * Minimizes PII by excluding email, phone, full name, and PAN completely,
     * and masks any accidental secrets/PII inside freeTextNote.
     */
    public String buildOrderSupportPrompt(CustomerOrderInput input) {
        String safeNote = piiMasker.mask(input.freeTextNote() == null ? "" : input.freeTextNote());
        return "Summarize the wholesale order inquiry using only the fields below.\n"
                + "OrderRef: " + piiMasker.mask(input.orderReference()) + "\n"
                + "SKU: " + piiMasker.mask(input.sku()) + "\n"
                + "Quantity: " + input.quantity() + "\n"
                + "Note: " + safeNote;
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

```powershell
# Supply secrets via environment variables ONLY (never committed to YAML/Git)
$env:LLM_API_KEY="sk-demo-not-a-real-key-123456"
$env:WEBHOOK_SIGNING_SECRET="whsec-local-demo-value"
mvn test
```

```bat
set LLM_API_KEY=sk-demo-not-a-real-key-123456
mvn spring-boot:run
```

---

## 7. Expected Output

Console log produced via `%maskedMsg`:
```text
2026-12-26 07:30:12.418 INFO  [main] [none] c.e.a.p.MaskingLogbackConverterTest - Debug auth=Bearer [REDACTED_TOKEN] key=[REDACTED_API_KEY] phone=[REDACTED_PHONE] email=[REDACTED_EMAIL]
```

`SafePromptBuilder.buildOrderSupportPrompt(...)` output:
```text
Summarize the wholesale order inquiry using only the fields below.
OrderRef: ORD-901
SKU: SKU-OIL-1L
Quantity: 50
Note: Call [REDACTED_PHONE] or send receipt to [REDACTED_EMAIL], token=[REDACTED_API_KEY]
```

`SecretsProperties.toString()` output:
```text
SecretsProperties{llmApiKey=[REDACTED], webhookSigningSecret=[REDACTED]}
```

---

## 8. Tests

### `SecretsAndPiiProtectionTest.java`

```java
package com.example.agentic.privacy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.agentic.privacy.config.SecretsProperties;
import com.example.agentic.privacy.logging.MaskingLogbackConverter;
import com.example.agentic.privacy.service.CustomerOrderInput;
import com.example.agentic.privacy.service.PiiMasker;
import com.example.agentic.privacy.service.SafePromptBuilder;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

class SecretsAndPiiProtectionTest {

    private final PiiMasker masker = new PiiMasker();
    private final SafePromptBuilder promptBuilder = new SafePromptBuilder(masker);

    @Test
    void secretsPropertiesNeverExposeRawValuesInToString() {
        SecretsProperties props = new SecretsProperties();
        props.setLlmApiKey("sk-live-superSecretKey987654");
        props.setWebhookSigningSecret("whsec_topSecretValue");

        String rendered = props.toString();

        assertThat(rendered)
                .contains("[REDACTED]")
                .doesNotContain("sk-live-superSecretKey987654")
                .doesNotContain("whsec_topSecretValue");
    }

    @Test
    void promptBuilderMinimizesPiiAndMasksSecretsInFreeText() {
        CustomerOrderInput raw = new CustomerOrderInput(
                "ORD-901",
                "Ramesh Gupta",
                "ramesh@wholesale.in",
                "9876543210",
                "ABCDE1234F",
                "SKU-OIL-1L",
                50,
                "Please use key sk-live-abc123def456ghi789 or Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig and email ramesh@wholesale.in"
        );

        String prompt = promptBuilder.buildOrderSupportPrompt(raw);

        assertThat(prompt)
                .contains("ORD-901")
                .contains("SKU-OIL-1L")
                .contains("50")
                .doesNotContain("Ramesh Gupta")
                .doesNotContain("ramesh@wholesale.in")
                .doesNotContain("9876543210")
                .doesNotContain("ABCDE1234F")
                .doesNotContain("sk-live-abc123def456ghi789")
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9");
    }

    @Test
    void logbackConverterRedactsSecretsAndPiiFromLogEvents() {
        Logger logger = (Logger) LoggerFactory.getLogger("privacy.test");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            logger.info("Sending key=sk-proj-1234567890abcdef pan=ABCDE1234F aadhaar=1234 5678 9012");
            MaskingLogbackConverter converter = new MaskingLogbackConverter();
            String masked = converter.convert(appender.list.get(0));

            assertThat(masked)
                    .contains("[REDACTED_API_KEY]")
                    .contains("[REDACTED_PAN]")
                    .contains("[REDACTED_ID]")
                    .doesNotContain("sk-proj-1234567890abcdef")
                    .doesNotContain("ABCDE1234F")
                    .doesNotContain("1234 5678 9012");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
```

---

## 9. Common Errors & Debugging

1. **Logback ignores custom converter (`%maskedMsg` prints literally):**  
   In Logback `1.5` (Spring Boot `3.5.16`), make sure `<conversionRule>` uses `converterClass="..."` and sits inside `logback-spring.xml` (not loaded too late).
2. **Regex masks SKU/order IDs accidentally:**  
   Broad digit regexes like `\d{6,}` corrupt order IDs. Anchor patterns carefully (`\b...\b`, Indian mobile `[6-9]\d{9}`, PAN `[A-Z]{5}[0-9]{4}[A-Z]`) and test benign values (`ORD-901`, `SKU-OIL-1L`) alongside sensitive values!
3. **Secrets accidentally committed in `application-dev.yml` or test fixtures:**  
   Use synthetic fake prefixes (`sk-demo-not-a-real-key`), enable secret scanning (`gitleaks` / GitHub Push Protection), and inject real values purely via env vars / Vault.
4. **Actuator `/env` leaking configuration values:**  
   Always set `management.endpoint.env.show-values: never` (default in Boot 3.5, explicitly locked here).

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 53 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Secret storage | OS env vars (`${LLM_API_KEY:}`) | Vault / AWS Secrets Manager / Azure Key Vault with rotation |
| PII masking | Regex `PiiMasker` | Pair with field-level minimization + optional NLP/Presidio entity redactor for unstructured PDFs |
| Prompt retention | `prompt-audit-days: 30` property | Store SHA-256 hashes of prompts instead of raw user text whenever possible; purge on Day 47 schedule |
| Exception stack traces | Console appender masks messages | Also wrap exception-message formatters (`%maskedThrowable`) if HTTP clients embed tokens in error text |

**Engineering rules applied today:**
- **Rule 8 (Never log or leak secrets/PII):** `SecretsProperties`, `PiiMasker`, `SafePromptBuilder`, and `MaskingLogbackConverter` enforce defense-in-depth at config, prompt, and log boundaries.
- **Rule 2 (Treat raw user notes as untrusted):** Free-text notes are masked before entering prompts.
- **Rule 11 (Separate local vs prod):** Env vars locally vs Vault/KMS rotation in production.

---

## 11. Real-World Example

A wholesale dealer submits a support note: *"Payment failed! My PAN is ABCDE1234F, call 9876543210, here is my ERP token Bearer eyJ..."*. Without `SafePromptBuilder`, that note ships straight to a hosted LLM and lands unencrypted inside application logs. With Day 53's pipeline, the prompt contains only `OrderRef: ORD-901`, `SKU: SKU-OIL-1L`, and redacted tokens/phone/PAN — and even a developer's careless `log.info("raw={}", note)` writes `[REDACTED_*]` to console logs.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Compare secret externalization, PII minimization, and regex masking.
2. **10 min — Architecture:** Trace both prompt-boundary masking and Logback-boundary masking.
3. **35 min — Coding:** Implement `SecretsProperties`, `PiiMasker`, `MaskingLogbackConverter`, `logback-spring.xml`, and `SafePromptBuilder`.
4. **10 min — Testing:** Run `SecretsAndPiiProtectionTest` and verify zero secrets appear in prompt or logs.
5. **10 min — Notes:** Check your repo's `.gitignore` and scan recent commits for accidental tokens.

**Assignment:** Add a test verifying that a benign string `"Order ORD-901 for 50 units of SKU-OIL-1L"` passes through `PiiMasker.mask(...)` completely unchanged, and add redaction for `password=...` key-value pairs.

### Definition of Done
- [ ] Zero hardcoded secrets in `application.yml` or Java source.
- [ ] `SecretsProperties.toString()` prints `[REDACTED]`.
- [ ] `SafePromptBuilder` omits unneeded PII and masks free-text notes before LLM calls.
- [ ] `logback-spring.xml` uses `converterClass` and `%maskedMsg`.
- [ ] Unit tests assert secrets never appear in prompts or log output.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **What is the difference between PII masking and PII minimization?**
   - Minimization *omits* fields the LLM does not need (best defense). Masking *redacts* accidental sensitive patterns that appear inside unstructured free text or logs.
2. **Why isn't masking only before LLM calls enough?**
   - Raw secrets and PII can still leak into console logs, APM traces, exception messages, and database audit tables. Logback conversion rules protect the logging boundary automatically.
3. **Why should secret redaction regexes run before numeric patterns?**
   - Long alphanumeric tokens or JWTs may contain digit runs; running credential patterns first prevents partial corruption and guarantees `[REDACTED_TOKEN]`.
4. **How do you store secrets safely for a Spring Boot 3.5 service?**
   - Reference env vars (`${LLM_API_KEY:}`) locally and mount/import from Vault, AWS Secrets Manager, or Azure Key Vault in production with rotation — never commit them to Git.
5. **Why override `toString()` on `@ConfigurationProperties` secret holders?**
   - Developers, debuggers, or exception reporters may print configuration objects; overriding `toString()` ensures raw key values never leak in startup logs or error reports.
