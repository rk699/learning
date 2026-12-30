# Day 10 — Conversation API and History

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 10 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| JPA + H2 \| Ollama (qwen3:4b)` |
| **Deliverable** | Persistent multi-turn Conversation API (`POST /api/conversations`, `POST /api/conversations/{id}/messages`, `GET /api/conversations/{id}/messages`) with bounded history prompt formatting |
| **Navigation** | [← Day 9: LLM Adapter & Provider Independence](./day-09-llm-adapter-and-provider-independence.md) · [Course Index](../README.md) · [Day 11: Structured Output →](./day-11-structured-output.md) |

---

## 1. Concept (Simple English + Hinglish)

An LLM is completely **stateless**. Every HTTP call to `/api/generate` starts fresh with zero memory of the previous request! If a user asks *"My name is Rohan"* and then asks *"What is my name?"*, the model has no clue unless **your backend** stores the conversation in a database and sends recent history back inside the next prompt.

Today we build a real **Conversation API** using Spring Data JPA + H2 with:
- **`SYSTEM`, `USER`, `ASSISTANT` roles**
- **Conversation IDs (`UUID`)**
- **Context window protection** via **bounded history truncation** (oldest non-system turns dropped first while always preserving the `SYSTEM` instruction and latest `USER` message)
- **Rolling summarization concept** (explained so you know how long threads scale beyond simple truncation)

**Hinglish mein samjho:**
LLM ko kuch yaad nahi rehta — har HTTP call uske liye bilkul nayi hoti hai! Isliye multi-turn chat banane ke liye hum messages ko database (aaj H2, production mein PostgreSQL) mein save karte hain. Agli baar jab user naya message bhejta hai, hum pichhle bounded messages nikaal kar prompt ke andar bhejte hain. **Ek golden rule:** poori history kabhi blindly mat bhejo, warna context window overflow hoga, latency badhegi aur token bill phat jayega!

### When to use bounded history
- Multi-turn assistants, support chats, billing Q&A sessions, troubleshooting flows.

### When NOT to send full history
- One-off stateless tasks (classification, invoice extraction, translation) — history just wastes tokens and pollutes accuracy.
- Unbounded threads (e.g., 500 messages) — always truncate by message count AND character/token budget, or summarize older turns.

---

## 2. Internals (Under the Hood)

### Message Roles
| Role | Who writes it? | Purpose | Survives truncation? |
| :--- | :--- | :--- | :--- |
| `SYSTEM` | Your backend (trusted) | Tone, boundaries, role instructions | **Yes — always kept!** |
| `USER` | End user (untrusted) | Questions, inputs, commands | Kept within budget (latest turn always kept) |
| `ASSISTANT` | LLM output | Previous replies for continuity | Kept within budget (oldest dropped first) |

### Truncation vs Rolling Summarization
1. **Sliding-window truncation (implemented today):**
   - Load at most the latest `maxMessages` (e.g., `12`) from H2.
   - Walk backward from newest to oldest, accumulating messages until `maxPromptChars` (e.g., `4000` chars ≈ ~1,000 tokens rough heuristic) is reached.
   - Reverse back into chronological order, placing `SYSTEM` prompt at the very top.
   - Simple, deterministic, zero extra LLM cost!
2. **Rolling summarization (concept for long threads — Day 16 Memory):**
   - Once older messages fall off the window, periodically run a background LLM call: *"Summarize the key facts and decisions in these older messages in 5 bullet points."*
   - Store that `summary` column on `Conversation` and prepend it right after `SYSTEM`.
   - Trade-off: Extra latency/cost + risk of summary hallucination, so never summarize authoritative numbers (invoice IDs, prices, permissions) as the sole source of truth!

### Critical Production Transaction Trap!
**Never put `@Transactional` on a method that calls the LLM over HTTP!**
Why? If `qwen3:4b` takes 20 seconds to reply while your method holds `@Transactional`, that JDBC database connection sits idle inside HikariCP for 20 seconds. With only 10 pooled connections and 10 concurrent users, your entire database-backed API crashes with `SQLTransientConnectionException`!

Our solution today uses a dedicated `ConversationPersistenceService` with tiny short transactions:
1. **TX 1 (~2 ms):** Verify conversation exists + save `USER` message → commit & release DB connection.
2. **TX 2 (~2 ms):** Read bounded recent messages → commit & release DB connection.
3. **No TX (2–30 s):** Format prompt with `PromptBuilder` and call `LlmClient.generate(prompt)`.
4. **TX 3 (~2 ms):** Save `ASSISTANT` message → commit & release DB connection.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client"] -->|"POST /api/conversations/{id}/messages"| Controller["ConversationController"]
    Controller -->|"sendMessage(id, content)"| Service["ConversationService"]
    Service -->|"TX1: save USER + TX2: load recent"| Persist["ConversationPersistenceService"]
    Persist -->|"JPA / H2"| DB[("H2 Database (conversations, chat_messages)")]
    Service -->|"bounded history"| Builder["PromptBuilder (SYSTEM + window)"]
    Service -->|"No DB TX open!"| LlmClient["LlmClient"]
    Service -->|"TX3: save ASSISTANT"| Persist
    Service -->|"SendMessageResponse"| Controller
```

### Cumulative Package Tree Diff (from Day 9)

```text
com.example.agentic
├── api/
│   ├── ConversationController.java                 [NEW]
│   ├── GlobalExceptionHandler.java                 [UPDATED: 404 handler]
│   └── dto/
│       ├── ConversationResponse.java               [NEW]
│       ├── CreateConversationRequest.java          [NEW]
│       ├── MessageResponse.java                    [NEW]
│       ├── SendMessageRequest.java                 [NEW]
│       └── SendMessageResponse.java                [NEW]
├── application/
│   ├── ConversationNotFoundException.java          [NEW]
│   ├── ConversationPersistenceService.java         [NEW]
│   ├── ConversationService.java                    [NEW]
│   └── PromptBuilder.java                          [NEW]
├── config/
│   └── ConversationProperties.java                 [NEW]
├── domain/
│   ├── ChatMessage.java                            [NEW]
│   ├── Conversation.java                           [NEW]
│   └── MessageRole.java                            [NEW]
└── infrastructure/
    └── persistence/
        ├── ChatMessageRepository.java              [NEW]
        └── ConversationRepository.java             [NEW]
```

---

## 4. Dependencies & Configuration

### `pom.xml` Delta (Add Inside `<dependencies>`)

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-jpa</artifactId>
</dependency>
<dependency>
    <groupId>com.h2database</groupId>
    <artifactId>h2</artifactId>
    <scope>runtime</scope>
</dependency>
```

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-ai-course
  datasource:
    url: jdbc:h2:mem:agenticdb;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE
    driver-class-name: org.h2.Driver
    username: sa
    password: ""
  jpa:
    open-in-view: false
    hibernate:
      ddl-auto: update
    properties:
      hibernate:
        format_sql: false
  h2:
    console:
      enabled: true
      path: /h2-console

server:
  port: 8080

ai:
  provider: ollama
  ollama:
    base-url: http://localhost:11434
    model: qwen3:4b
    connect-timeout: 5s
    read-timeout: 60s
  conversation:
    max-messages: 12
    max-prompt-chars: 4000
    default-system-prompt: "You are a concise, helpful enterprise backend assistant. Never invent numbers, stock counts, or invoice totals."

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

> Setting `spring.jpa.open-in-view: false` prevents Hibernate from keeping a DB connection open throughout the entire HTTP request (including slow LLM calls)!

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 1. `src/main/java/com/example/agentic/domain/MessageRole.java`

```java
package com.example.agentic.domain;

public enum MessageRole {
    SYSTEM,
    USER,
    ASSISTANT
}
```

### 2. `src/main/java/com/example/agentic/domain/Conversation.java`

```java
package com.example.agentic.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "conversations")
public class Conversation {

    @Id
    private UUID id;

    @Column(nullable = false, length = 120)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String systemPrompt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected Conversation() {
        // Required by JPA
    }

    public Conversation(UUID id, String title, String systemPrompt, Instant createdAt) {
        this.id = id;
        this.title = title;
        this.systemPrompt = systemPrompt;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
```

### 3. `src/main/java/com/example/agentic/domain/ChatMessage.java`

```java
package com.example.agentic.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "chat_messages",
        indexes = {
                @Index(name = "idx_chat_messages_conv_created", columnList = "conversation_id, created_at")
        }
)
public class ChatMessage {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "conversation_id", nullable = false)
    private Conversation conversation;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private MessageRole role;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    protected ChatMessage() {
        // Required by JPA
    }

    public ChatMessage(UUID id, Conversation conversation, MessageRole role, String content, Instant createdAt) {
        this.id = id;
        this.conversation = conversation;
        this.role = role;
        this.content = content;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public Conversation getConversation() {
        return conversation;
    }

    public MessageRole getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
```

### 4. `src/main/java/com/example/agentic/infrastructure/persistence/ConversationRepository.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.Conversation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {
}
```

### 5. `src/main/java/com/example/agentic/infrastructure/persistence/ChatMessageRepository.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.ChatMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, UUID> {

    List<ChatMessage> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    List<ChatMessage> findByConversationIdOrderByCreatedAtDesc(UUID conversationId, Pageable pageable);
}
```

### 6. `src/main/java/com/example/agentic/config/ConversationProperties.java`

```java
package com.example.agentic.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "ai.conversation")
public class ConversationProperties {

    @Min(1)
    private int maxMessages = 12;

    @Min(200)
    private int maxPromptChars = 4000;

    @NotBlank
    private String defaultSystemPrompt =
            "You are a concise, helpful enterprise backend assistant. Never invent numbers, stock counts, or invoice totals.";

    public int getMaxMessages() {
        return maxMessages;
    }

    public void setMaxMessages(int maxMessages) {
        this.maxMessages = maxMessages;
    }

    public int getMaxPromptChars() {
        return maxPromptChars;
    }

    public void setMaxPromptChars(int maxPromptChars) {
        this.maxPromptChars = maxPromptChars;
    }

    public String getDefaultSystemPrompt() {
        return defaultSystemPrompt;
    }

    public void setDefaultSystemPrompt(String defaultSystemPrompt) {
        this.defaultSystemPrompt = defaultSystemPrompt;
    }
}
```

Update `OllamaConfig.java` to also register `ConversationProperties`:

```java
package com.example.agentic.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties({OllamaProperties.class, ConversationProperties.class})
public class OllamaConfig {

    @Bean
    @Qualifier("ollamaRestClient")
    public RestClient ollamaRestClient(RestClient.Builder builder, OllamaProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getConnectTimeout());
        requestFactory.setReadTimeout(properties.getReadTimeout());

        return builder
                .baseUrl(properties.getBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }
}
```

### 7. `src/main/java/com/example/agentic/application/ConversationNotFoundException.java`

```java
package com.example.agentic.application;

import java.util.UUID;

public class ConversationNotFoundException extends RuntimeException {

    public ConversationNotFoundException(UUID conversationId) {
        super("Conversation not found: " + conversationId);
    }
}
```

### 8. `src/main/java/com/example/agentic/application/PromptBuilder.java`

```java
package com.example.agentic.application;

import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.MessageRole;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Component
public class PromptBuilder {

    public String build(String systemPrompt, List<ChatMessage> chronologicalHistory, int maxMessages, int maxPromptChars) {
        String systemHeader = MessageRole.SYSTEM.name() + ": " + systemPrompt.trim() + "\n\n";
        int remainingBudget = Math.max(0, maxPromptChars - systemHeader.length() - 16);

        List<String> selectedLinesNewestFirst = new ArrayList<>();
        int usedChars = 0;
        int count = 0;

        for (int i = chronologicalHistory.size() - 1; i >= 0; i--) {
            if (count >= maxMessages) {
                break;
            }
            ChatMessage message = chronologicalHistory.get(i);
            if (message.getRole() == MessageRole.SYSTEM) {
                continue;
            }

            String line = message.getRole().name() + ": " + message.getContent().trim() + "\n";
            boolean isLatestMessage = (i == chronologicalHistory.size() - 1);

            if (!isLatestMessage && usedChars + line.length() > remainingBudget) {
                break;
            }

            selectedLinesNewestFirst.add(line);
            usedChars += line.length();
            count++;
        }

        Collections.reverse(selectedLinesNewestFirst);

        StringBuilder prompt = new StringBuilder(systemHeader);
        for (String line : selectedLinesNewestFirst) {
            prompt.append(line);
        }
        prompt.append(MessageRole.ASSISTANT.name()).append(": ");
        return prompt.toString();
    }
}
```

### 9. `src/main/java/com/example/agentic/application/ConversationPersistenceService.java`

```java
package com.example.agentic.application;

import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.Conversation;
import com.example.agentic.domain.MessageRole;
import com.example.agentic.infrastructure.persistence.ChatMessageRepository;
import com.example.agentic.infrastructure.persistence.ConversationRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Service
public class ConversationPersistenceService {

    private final ConversationRepository conversationRepository;
    private final ChatMessageRepository chatMessageRepository;

    public ConversationPersistenceService(
            ConversationRepository conversationRepository,
            ChatMessageRepository chatMessageRepository
    ) {
        this.conversationRepository = conversationRepository;
        this.chatMessageRepository = chatMessageRepository;
    }

    @Transactional
    public Conversation createConversation(String title, String systemPrompt) {
        Instant now = Instant.now();
        Conversation conversation = new Conversation(UUID.randomUUID(), title, systemPrompt, now);
        conversationRepository.save(conversation);

        ChatMessage systemMessage = new ChatMessage(
                UUID.randomUUID(),
                conversation,
                MessageRole.SYSTEM,
                systemPrompt,
                now
        );
        chatMessageRepository.save(systemMessage);
        return conversation;
    }

    @Transactional
    public TurnContext appendUserMessageAndLoadHistory(UUID conversationId, String content, int maxMessages) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ConversationNotFoundException(conversationId));

        ChatMessage userMessage = new ChatMessage(
                UUID.randomUUID(),
                conversation,
                MessageRole.USER,
                content,
                Instant.now()
        );
        chatMessageRepository.saveAndFlush(userMessage);

        List<ChatMessage> recentDesc = chatMessageRepository.findByConversationIdOrderByCreatedAtDesc(
                conversationId,
                PageRequest.of(0, maxMessages + 2)
        );
        List<ChatMessage> chronological = new ArrayList<>(recentDesc);
        Collections.reverse(chronological);

        return new TurnContext(conversation.getSystemPrompt(), userMessage, chronological);
    }

    @Transactional
    public ChatMessage saveAssistantMessage(UUID conversationId, String reply) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new ConversationNotFoundException(conversationId));

        ChatMessage assistantMessage = new ChatMessage(
                UUID.randomUUID(),
                conversation,
                MessageRole.ASSISTANT,
                reply,
                Instant.now()
        );
        return chatMessageRepository.save(assistantMessage);
    }

    @Transactional(readOnly = true)
    public List<ChatMessage> getAllMessages(UUID conversationId) {
        if (!conversationRepository.existsById(conversationId)) {
            throw new ConversationNotFoundException(conversationId);
        }
        return chatMessageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
    }

    public record TurnContext(
            String systemPrompt,
            ChatMessage userMessage,
            List<ChatMessage> chronologicalHistory
    ) {
    }
}
```

### 10. `src/main/java/com/example/agentic/application/ConversationService.java`

```java
package com.example.agentic.application;

import com.example.agentic.application.port.LlmClient;
import com.example.agentic.config.ConversationProperties;
import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.Conversation;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class ConversationService {

    private final ConversationPersistenceService persistenceService;
    private final PromptBuilder promptBuilder;
    private final LlmClient llmClient;
    private final ConversationProperties properties;

    public ConversationService(
            ConversationPersistenceService persistenceService,
            PromptBuilder promptBuilder,
            LlmClient llmClient,
            ConversationProperties properties
    ) {
        this.persistenceService = persistenceService;
        this.promptBuilder = promptBuilder;
        this.llmClient = llmClient;
        this.properties = properties;
    }

    public Conversation createConversation(String title, String customSystemPrompt) {
        String effectiveSystemPrompt = (customSystemPrompt == null || customSystemPrompt.isBlank())
                ? properties.getDefaultSystemPrompt()
                : customSystemPrompt.trim();
        return persistenceService.createConversation(title.trim(), effectiveSystemPrompt);
    }

    public ConversationTurn sendMessage(UUID conversationId, String content) {
        // Short DB tx: save USER message and load bounded recent history
        ConversationPersistenceService.TurnContext context = persistenceService
                .appendUserMessageAndLoadHistory(
                        conversationId,
                        content.trim(),
                        properties.getMaxMessages()
                );

        // No DB transaction held during slow HTTP LLM call!
        String prompt = promptBuilder.build(
                context.systemPrompt(),
                context.chronologicalHistory(),
                properties.getMaxMessages(),
                properties.getMaxPromptChars()
        );
        String reply = llmClient.generate(prompt);

        // Short DB tx: save ASSISTANT reply
        ChatMessage assistantMessage = persistenceService.saveAssistantMessage(conversationId, reply);
        return new ConversationTurn(conversationId, context.userMessage(), assistantMessage);
    }

    public List<ChatMessage> getMessages(UUID conversationId) {
        return persistenceService.getAllMessages(conversationId);
    }

    public record ConversationTurn(
            UUID conversationId,
            ChatMessage userMessage,
            ChatMessage assistantMessage
    ) {
    }
}
```

### 11. API DTOs (`src/main/java/com/example/agentic/api/dto/`)

`CreateConversationRequest.java`:
```java
package com.example.agentic.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateConversationRequest(
        @NotBlank(message = "title must not be blank")
        @Size(max = 120, message = "title must not exceed 120 characters")
        String title,
        @Size(max = 2000, message = "systemPrompt must not exceed 2000 characters")
        String systemPrompt
) {
}
```

`ConversationResponse.java`:
```java
package com.example.agentic.api.dto;

import com.example.agentic.domain.Conversation;

import java.time.Instant;
import java.util.UUID;

public record ConversationResponse(
        UUID id,
        String title,
        String systemPrompt,
        Instant createdAt
) {
    public static ConversationResponse from(Conversation conversation) {
        return new ConversationResponse(
                conversation.getId(),
                conversation.getTitle(),
                conversation.getSystemPrompt(),
                conversation.getCreatedAt()
        );
    }
}
```

`SendMessageRequest.java`:
```java
package com.example.agentic.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SendMessageRequest(
        @NotBlank(message = "content must not be blank")
        @Size(max = 4000, message = "content must not exceed 4000 characters")
        String content
) {
}
```

`MessageResponse.java`:
```java
package com.example.agentic.api.dto;

import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.MessageRole;

import java.time.Instant;
import java.util.UUID;

public record MessageResponse(
        UUID id,
        MessageRole role,
        String content,
        Instant createdAt
) {
    public static MessageResponse from(ChatMessage message) {
        return new MessageResponse(
                message.getId(),
                message.getRole(),
                message.getContent(),
                message.getCreatedAt()
        );
    }
}
```

`SendMessageResponse.java`:
```java
package com.example.agentic.api.dto;

import java.util.UUID;

public record SendMessageResponse(
        UUID conversationId,
        MessageResponse userMessage,
        MessageResponse assistantMessage
) {
}
```

### 12. `src/main/java/com/example/agentic/api/ConversationController.java`

```java
package com.example.agentic.api;

import com.example.agentic.api.dto.ConversationResponse;
import com.example.agentic.api.dto.CreateConversationRequest;
import com.example.agentic.api.dto.MessageResponse;
import com.example.agentic.api.dto.SendMessageRequest;
import com.example.agentic.api.dto.SendMessageResponse;
import com.example.agentic.application.ConversationService;
import com.example.agentic.domain.Conversation;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/conversations")
public class ConversationController {

    private final ConversationService conversationService;

    public ConversationController(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationResponse create(@Valid @RequestBody CreateConversationRequest request) {
        Conversation conversation = conversationService.createConversation(
                request.title(),
                request.systemPrompt()
        );
        return ConversationResponse.from(conversation);
    }

    @PostMapping("/{id}/messages")
    public SendMessageResponse sendMessage(
            @PathVariable UUID id,
            @Valid @RequestBody SendMessageRequest request
    ) {
        ConversationService.ConversationTurn turn = conversationService.sendMessage(id, request.content());
        return new SendMessageResponse(
                turn.conversationId(),
                MessageResponse.from(turn.userMessage()),
                MessageResponse.from(turn.assistantMessage())
        );
    }

    @GetMapping("/{id}/messages")
    public List<MessageResponse> getMessages(@PathVariable UUID id) {
        return conversationService.getMessages(id).stream()
                .map(MessageResponse::from)
                .toList();
    }
}
```

### 13. Add 404 Handler to `GlobalExceptionHandler.java`

Add this handler method inside `GlobalExceptionHandler`:

```java
    @ExceptionHandler(com.example.agentic.application.ConversationNotFoundException.class)
    public ProblemDetail handleConversationNotFound(
            com.example.agentic.application.ConversationNotFoundException ex
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Conversation Not Found");
        return problem;
    }
```

---

## 6. Windows Commands

```powershell
mvn test
mvn spring-boot:run
```

### 1. Create a Conversation (`cmd.exe`)
```bat
curl.exe -s -X POST http://localhost:8080/api/conversations -H "Content-Type: application/json" -d "{\"title\": \"Wholesale FAQ\"}"
```

Copy the returned `id` UUID into the next commands (replace `<CONV_ID>`):

### 2. Send Turn 1
```bat
curl.exe -s -X POST http://localhost:8080/api/conversations/<CONV_ID>/messages -H "Content-Type: application/json" -d "{\"content\": \"My store name is Metro Grain Mart.\"}"
```

### 3. Send Turn 2 (Tests Multi-Turn Memory!)
```bat
curl.exe -s -X POST http://localhost:8080/api/conversations/<CONV_ID>/messages -H "Content-Type: application/json" -d "{\"content\": \"What is my store name?\"}"
```

### 4. Fetch Full History
```bat
curl.exe -s http://localhost:8080/api/conversations/<CONV_ID>/messages
```

---

## 7. Expected Output

### `POST /api/conversations` (`201 Created`)
```json
{
  "id": "8f1d4c3e-6b21-4e7a-9b8f-2a5d1c0e9f11",
  "title": "Wholesale FAQ",
  "systemPrompt": "You are a concise, helpful enterprise backend assistant. Never invent numbers, stock counts, or invoice totals.",
  "createdAt": "2026-12-26T08:10:02.114Z"
}
```

### `POST /api/conversations/{id}/messages` (Turn 2 — `200 OK`)
```json
{
  "conversationId": "8f1d4c3e-6b21-4e7a-9b8f-2a5d1c0e9f11",
  "userMessage": {
    "id": "c72e9f12-1b42-45ef-a1f8-88d7c02b9902",
    "role": "USER",
    "content": "What is my store name?",
    "createdAt": "2026-12-26T08:10:15.320Z"
  },
  "assistantMessage": {
    "id": "f90a2b44-90b7-4e11-8c3e-12ab54cd7809",
    "role": "ASSISTANT",
    "content": "Your store name is Metro Grain Mart.",
    "createdAt": "2026-12-26T08:10:18.904Z"
  }
}
```

### Missing Conversation (`404 Not Found`)
```json
{
  "type": "about:blank",
  "title": "Conversation Not Found",
  "status": 404,
  "detail": "Conversation not found: 00000000-0000-0000-0000-000000000000",
  "instance": "/api/conversations/00000000-0000-0000-0000-000000000000/messages"
}
```

---

## 8. Tests

### 1. `src/test/java/com/example/agentic/application/PromptBuilderTest.java`

```java
package com.example.agentic.application;

import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.Conversation;
import com.example.agentic.domain.MessageRole;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PromptBuilderTest {

    private final PromptBuilder promptBuilder = new PromptBuilder();

    @Test
    void buildsChronologicalPromptKeepingSystemAndTruncatingOldMessages() {
        Instant t0 = Instant.parse("2026-12-26T08:00:00Z");
        Conversation conv = new Conversation(UUID.randomUUID(), "Test", "Be concise.", t0);

        ChatMessage sys = new ChatMessage(UUID.randomUUID(), conv, MessageRole.SYSTEM, "Be concise.", t0);
        ChatMessage m1 = new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "First old message", t0.plusSeconds(1));
        ChatMessage m2 = new ChatMessage(UUID.randomUUID(), conv, MessageRole.ASSISTANT, "First old reply", t0.plusSeconds(2));
        ChatMessage m3 = new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "Latest question", t0.plusSeconds(3));

        String prompt = promptBuilder.build("Be concise.", List.of(sys, m1, m2, m3), 2, 4000);

        assertThat(prompt).startsWith("SYSTEM: Be concise.");
        assertThat(prompt).doesNotContain("First old message");
        assertThat(prompt).contains("ASSISTANT: First old reply");
        assertThat(prompt).contains("USER: Latest question");
        assertThat(prompt.indexOf("First old reply")).isLessThan(prompt.indexOf("Latest question"));
    }

    @Test
    void truncatesByCharacterBudgetWhileKeepingLatestUserMessage() {
        Instant t0 = Instant.parse("2026-12-26T08:00:00Z");
        Conversation conv = new Conversation(UUID.randomUUID(), "Test", "Sys", t0);

        ChatMessage oldMsg = new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "A".repeat(180), t0);
        ChatMessage latest = new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "Current short turn", t0.plusSeconds(1));

        String prompt = promptBuilder.build("Sys", List.of(oldMsg, latest), 10, 100);

        assertThat(prompt).startsWith("SYSTEM: Sys");
        assertThat(prompt).doesNotContain("A".repeat(180));
        assertThat(prompt).contains("USER: Current short turn");
    }
}
```

### 2. `src/test/java/com/example/agentic/application/ConversationServiceTest.java`

```java
package com.example.agentic.application;

import com.example.agentic.application.port.LlmClient;
import com.example.agentic.config.ConversationProperties;
import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.Conversation;
import com.example.agentic.domain.MessageRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConversationServiceTest {

    @Mock
    private ConversationPersistenceService persistenceService;

    @Mock
    private LlmClient llmClient;

    @Test
    void sendMessageBuildsPromptCallsLlmAndSavesAssistantReply() {
        ConversationProperties props = new ConversationProperties();
        ConversationService service = new ConversationService(persistenceService, new PromptBuilder(), llmClient, props);

        UUID convId = UUID.randomUUID();
        Conversation conv = new Conversation(convId, "Billing", "Be helpful.", Instant.now());
        ChatMessage userMsg = new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "Hi", Instant.now());
        ChatMessage assistantMsg = new ChatMessage(UUID.randomUUID(), conv, MessageRole.ASSISTANT, "Hello!", Instant.now());

        when(persistenceService.appendUserMessageAndLoadHistory(convId, "Hi", 12))
                .thenReturn(new ConversationPersistenceService.TurnContext("Be helpful.", userMsg, List.of(userMsg)));
        when(llmClient.generate(contains("USER: Hi"))).thenReturn("Hello!");
        when(persistenceService.saveAssistantMessage(convId, "Hello!")).thenReturn(assistantMsg);

        ConversationService.ConversationTurn turn = service.sendMessage(convId, "Hi");

        assertThat(turn.assistantMessage().getContent()).isEqualTo("Hello!");
        verify(persistenceService).saveAssistantMessage(convId, "Hello!");
    }

    @Test
    void sendMessageThrowsWhenConversationMissingWithoutCallingLlm() {
        ConversationProperties props = new ConversationProperties();
        ConversationService service = new ConversationService(persistenceService, new PromptBuilder(), llmClient, props);
        UUID missingId = UUID.randomUUID();

        when(persistenceService.appendUserMessageAndLoadHistory(missingId, "Hi", 12))
                .thenThrow(new ConversationNotFoundException(missingId));

        assertThatThrownBy(() -> service.sendMessage(missingId, "Hi"))
                .isInstanceOf(ConversationNotFoundException.class);
        verifyNoInteractions(llmClient);
    }
}
```

### 3. `src/test/java/com/example/agentic/infrastructure/persistence/ConversationRepositoryTest.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.ChatMessage;
import com.example.agentic.domain.Conversation;
import com.example.agentic.domain.MessageRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class ConversationRepositoryTest {

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Test
    void returnsLatestMessagesBoundedByPageable() {
        Instant base = Instant.parse("2026-12-26T08:00:00Z");
        Conversation conv = conversationRepository.save(
                new Conversation(UUID.randomUUID(), "Test", "System", base)
        );
        chatMessageRepository.save(new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "m1", base.plusSeconds(1)));
        chatMessageRepository.save(new ChatMessage(UUID.randomUUID(), conv, MessageRole.ASSISTANT, "m2", base.plusSeconds(2)));
        chatMessageRepository.save(new ChatMessage(UUID.randomUUID(), conv, MessageRole.USER, "m3", base.plusSeconds(3)));

        List<ChatMessage> latestTwo = chatMessageRepository.findByConversationIdOrderByCreatedAtDesc(
                conv.getId(),
                PageRequest.of(0, 2)
        );

        assertThat(latestTwo).extracting(ChatMessage::getContent).containsExactly("m3", "m2");
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| `LazyInitializationException` when reading `message.getConversation()` | Accessed a `LAZY` JPA relation after transaction closed (`open-in-view: false`). | Never return JPA entities directly from controllers — map to `MessageResponse` DTOs inside the service/controller without touching unloaded relations. |
| `SQLTransientConnectionException: Connection is not available` | Wrapped the slow LLM call inside `@Transactional`, exhausting HikariCP pool. | Keep LLM calls **outside** DB transactions using `ConversationPersistenceService`. |
| LLM forgets earlier turn immediately | History loaded in `DESC` order and passed straight to `PromptBuilder` without reversing to chronological order. | Always `Collections.reverse(chronological)` before building the prompt. |
| `h2-console` blank page or DB resets on restart | `jdbc:h2:mem:` is purely in-memory. | Expected for Day 10 learning! Use PostgreSQL + Flyway in production. |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **Database & Schema** | H2 in-memory + `ddl-auto: update` | PostgreSQL + Flyway/Liquibase migrations (`ddl-auto: validate`) + `h2.console.enabled: false` |
| **Ownership / Auth** | Anyone with a UUID can read a conversation | Verify `userId` / `tenantId` ownership in every repository query (Rule 3) |
| **Budgeting** | Character-length heuristic (`maxPromptChars`) | Exact tokenizer-based token budget + rolling summarization for long threads (Rule 6) |
| **Concurrency** | Concurrent POSTs to same conversation could interleave | Optimistic locking or per-conversation sequence number (`turn_number` unique index) |
| **Privacy** | All text stored indefinitely | PII redaction, retention TTL, audit policy (Rule 8) |

### Engineering Rules Applied Today
- **Rule 3 (Backend authorization):** Always bind conversations to authenticated users in production — never rely only on unguessable UUIDs.
- **Rule 6 (Bound budgets):** Both `maxMessages` and `maxPromptChars` cap every prompt.
- **Rule 8 (No secrets):** Never store API keys/passwords in chat history or system prompts.
- **Rule 11 (Separate prototype from prod):** `ddl-auto: update` and H2 console are explicitly marked dev-only.

---

## 11. Real-World Example: Wholesale Store Order-Support Thread

A distributor's support desk lets retailers open a conversation:
1. `POST /api/conversations` creates thread `id=8f1d...` with a strict `SYSTEM` prompt forbidding invented prices or delivery dates.
2. Retailer asks three follow-up questions about delivery cutoffs and packaging sizes.
3. Because we use **separate short DB transactions**, even if 50 retailers wait on Ollama replies at the same time, HikariCP only holds connections for ~2 ms per write instead of starving the entire ERP backend!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Understand `SYSTEM`/`USER`/`ASSISTANT` roles and truncation vs summarization.
2. **10 min:** Trace why holding `@Transactional` across an LLM call crashes HikariCP.
3. **45 min:** Add JPA/H2 dependencies, entities, repositories, `PromptBuilder`, `ConversationPersistenceService`, `ConversationService`, and `ConversationController`.
4. **15 min:** Write and run `PromptBuilderTest`, `ConversationServiceTest`, `ConversationRepositoryTest`.
5. **5–10 min:** Test a 2-turn conversation via `curl.exe` and verify the model remembers turn 1.

### Hands-on Assignment
Add a `DELETE /api/conversations/{id}` endpoint that removes a conversation and its messages cleanly (returning `204 No Content`, or `404` if missing), and write a `@DataJpaTest` confirming no orphan `chat_messages` remain.

### Definition of Done
- [ ] JPA entities `Conversation` and `ChatMessage` persist cleanly in H2.
- [ ] `POST /api/conversations`, `POST /api/conversations/{id}/messages`, and `GET /api/conversations/{id}/messages` all work.
- [ ] LLM HTTP call runs **outside** any `@Transactional` method.
- [ ] `PromptBuilderTest`, `ConversationServiceTest`, and `ConversationRepositoryTest` all pass.
- [ ] Unknown conversation ID returns `404 Not Found`.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why should you never keep a `@Transactional` annotation open around an LLM call?**
   **A:** LLM HTTP calls take seconds. Holding a JDBC connection idle for the entire duration exhausts the HikariCP pool under modest concurrency, causing outages across unrelated endpoints. Split into short read/write transactions around the remote call.

2. **Q: Why should `spring.jpa.open-in-view` be set to `false` in AI backends?**
   **A:** With OSIV enabled, Hibernate keeps the database connection/session open during controller execution and view rendering, risking accidental lazy queries and longer connection hold times.

3. **Q: How do sliding-window truncation and rolling summarization differ?**
   **A:** Truncation deterministically drops the oldest non-system messages when count or token budget is hit (fast, free, loses old facts). Summarization condenses old messages into a shorter summary block (preserves context longer, costs extra tokens, risks lossy summaries).

4. **Q: Why must the `SYSTEM` message survive truncation?**
   **A:** Losing the `SYSTEM` prompt erases role boundaries, tone rules, and safety instructions mid-conversation, letting the model drift out of policy.

5. **Q: Why did `ChatMessageRepository` use `findByConversationIdOrderByCreatedAtDesc` with `Pageable` instead of loading all rows?**
   **A:** Loading 5,000 historical rows into JVM memory just to keep the last 12 wastes DB I/O, network bandwidth, and heap space. Bounding at the SQL layer keeps latency flat as threads grow.
