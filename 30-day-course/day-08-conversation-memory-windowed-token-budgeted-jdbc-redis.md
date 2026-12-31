# Day 8 — Conversation Memory: Windowed, Token-Budgeted & JDBC/Redis Backed

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 8 of 30 |
| **Estimated Study Time** | 2.5–3 hours (memory theory + JDBC/Redis stores + orphan-tool tests + assignments) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b)` · `H2 / PostgreSQL` · `Redis` |
| **Deliverable** | Dual-framework conversation memory modules implementing **tenant-scoped composite session keys**, **tool-call/tool-result orphan-safe sliding windows**, **token-budgeted eviction**, **JDBC-backed memory** (Spring AI & LangChain4j), and **TTL-bounded Redis `ChatMemoryStore`** |
| **Navigation** | [← Day 7](./day-07-week-1-mini-project-dual-framework-order-triage.md) · [Course Index](./README.md) · [Day 9 →](./day-09-embeddings-and-vector-similarity-ollama.md) |

---

## Learning Objectives

By the end of Day 8, you will be able to:

1. Explain why LLMs are **stateless HTTP functions** and calculate **turn-by-turn replay token cost** across a multi-turn conversation.
2. Compare **sliding message window**, **token-budgeted window**, and **rolling summary memory** — and pick the right policy per enterprise workflow.
3. Enforce **strict tenant/user/session isolation** by constructing server-side composite `conversationId` keys (`tenantId:userId:sessionId`) and never trusting identifiers extracted from prompts or unverified request fields.
4. Implement **Spring AI 1.1.8** memory (`ChatMemory`, `MessageWindowChatMemory`, `MessageChatMemoryAdvisor`, `JdbcChatMemoryRepository`) and **LangChain4j 1.25.0-beta35** memory (`MessageWindowChatMemory`, `TokenWindowChatMemory`, custom JDBC & Redis `ChatMemoryStore` implementations).
5. Prevent the **orphan tool-call / tool-result truncation bug** — one of the most common production crashes in multi-turn tool-calling agents.

---

## 1. Core Concepts

### 1.1 LLMs Are Stateless — Memory Is an Application Illusion

Ollama's `/api/chat` endpoint stores **zero conversation state** between HTTP calls. When a user says:

- Turn 1: `"Check order ORD-1002"`
- Turn 2: `"Is it eligible for a refund?"`

Ollama only knows what `"it"` refers to because **your Spring Boot service loads Turn 1 from memory/storage and replays the entire history** inside Turn 2's `messages` array.

That replay drives quadratic token cost over `N` turns when history is unbounded (assuming average turn size `T` tokens and fixed system + tool schema overhead `S` tokens):

```text
Turn 1 input tokens:   S + T
Turn 2 input tokens:   S + 2T
...
Turn N input tokens:   S + N*T
Total cumulative input tokens over N turns = N*S + T * N * (N + 1) / 2
```

For `S = 600` (system prompt + 3 tool schemas), `T = 250`, and `N = 20` turns:

- **Total input tokens processed:** `20 * 600 + 250 * 210 = 64,500` tokens (even though the chat only has `5,000` tokens of actual dialogue!).
- On a local CPU laptop running `qwen3:4b` with `num_ctx: 4096`, an unbounded history either **evicts the system prompt** silently (Ollama drops earliest tokens once `num_ctx` fills) or stalls prompt evaluation (`prompt_eval_duration`) by seconds per turn.

### 1.2 Comparing Memory Strategies

| Strategy | Eviction Rule | Pros | Cons | Best Fit |
| :--- | :--- | :--- | :--- | :--- |
| **Unbounded History** | Never evicts | Zero loss in short chats | Quadratic cost, hits `num_ctx`, leaks stale facts | Debugging / 2–3 turn demos only |
| **Sliding Message Window** | Keep last `M` messages (+ pinned `SystemMessage`) | O(1) predictable count, zero extra LLM calls, fast | One huge 2,000-token tool JSON counts as just "1 message" | Simple customer Q&A with bounded payloads |
| **Token-Budgeted Window** | Keep newest complete turns fitting `maxTokens` (+ pinned `SystemMessage`) | Directly protects `num_ctx` and latency SLA | Needs a `TokenCountEstimator` (or conservative estimator) | Tool-calling agents & strict cloud/CPU budgets |
| **Rolling Summary Memory** | Periodically summarize evicted older turns via LLM | Preserves long-horizon facts beyond window | Extra LLM call + latency + **lossy/hallucination risk on numbers & IDs** | Multi-hour coaching / long advisory threads |
| **Hybrid (Structured State + Token Window)** | Pin authoritative Java facts (orderId, locale) + last `K` turns in token window | Zero drift on critical IDs/amounts; low token cost | Requires small domain state table | **Enterprise support, banking, procurement** |

> [!CAUTION]
> **Golden Rule for Memory & Numbers:** Never rely on conversation memory — especially **summary memory** — as the source of truth for balances, order statuses, refund eligibility, or `BigDecimal` totals. Memory recalls *what the user asked*; backend tools and repositories supply *what is true right now*.

### 1.3 Tenant, User & Session Isolation

A classic multi-tenant breach happens when a REST controller passes an untrusted `conversationId` from the JSON body or from an LLM tool argument directly to `ChatMemory`:

- **Attack:** User A (`tenant-acme`, `user-101`) sends `{"conversationId": "session-999", "message": "Summarize my last order"}` where `session-999` actually belongs to User B (`tenant-globex`, `user-202`).
- **Fix:** **NEVER** trust a `conversationId` from the prompt or raw client payload as the storage key. Always authenticate the caller (`SecurityContext` / JWT / API Gateway header in production) and build a **server-owned composite key** inside Java:

```text
storageKey = tenantId + ":" + userId + ":" + validatedSessionId
Example:     "tenant-acme:user-101:chat-f47ac10b"
```

Validate each segment with a strict allow-list regex (`^[a-zA-Z0-9_-]{1,64}$`) so attackers cannot inject `:` or Redis glob characters (`*`, `?`, `[`) to collide with another tenant's key.

### 1.4 The Orphan Tool-Call / Tool-Result Truncation Bug

Tool-calling conversations do not consist solely of alternating `USER` / `ASSISTANT` messages. A single tool-assisted turn emits **three to four coupled messages**:

```text
[1] SystemMessage          (pinned policy — NEVER evict)
[2] UserMessage            "Check refund eligibility for ORD-1002"
[3] AssistantMessage       tool_calls: [{ id: "call_1", name: "getOrderDetails" }]
[4] ToolResponseMessage    tool_call_id: "call_1", content: "{\"amount\":\"18750.50\"}"
[5] AssistantMessage       "ORD-1002 requires manager approval."
[6] UserMessage            "Why?"
```

Suppose a naive `maxMessages = 3` window slices the tail `[4, 5, 6]`:

- Message `[4]` is a **`ToolResponseMessage` without its parent `AssistantMessage` (`[3]`)** containing `tool_calls`.
- Strict providers (OpenAI, Anthropic, Bedrock, Gemini) **immediately reject the request with HTTP 400** (`role 'tool' must be a response to a preceding message with 'tool_calls'`).
- Even permissive local models like Ollama get severely confused or hallucinate tool outputs when half of a call/response pair disappears!

**Rule:** Always **evict at atomic turn boundaries** — never split an `AssistantMessage(tool_calls)` from its immediately following `ToolResponseMessage`(s) (`ToolExecutionResultMessage` in LangChain4j). And never start the retained non-system slice with a stray tool response.

### 1.5 When NOT to Persist Long-Term Chat Memory

- One-shot extraction, classification, or invoice-parsing APIs (zero need to remember previous requests — pure stateless calls are safer and faster).
- Compliance-sensitive lookups where retaining raw PII inside `spring_ai_chat_memory` violates GDPR/retention policies without field-level encryption and explicit TTL deletion.
- Cross-request factual knowledge sharing — that belongs in **RAG / vector stores** (Days 9–13), not crammed into chat history.

---

## 2. Internal Working — Deep Under the Hood

### 2.1 How Spring AI 1.1.8 Executes `MessageChatMemoryAdvisor`

When you register `MessageChatMemoryAdvisor.builder(chatMemory).build()` on a `ChatClient`:

1. **Before phase (`before()`):**
   - Extracts `conversationId` from `chatClientRequest.context().get(ChatMemory.CONVERSATION_ID)`. If missing (or blank), throws/defaults depending on configuration (in production, always pass it explicitly and fail fast if null!).
   - Calls `chatMemory.get(conversationId)` which delegates to `ChatMemoryRepository.findByConversationId(conversationId)`.
   - Prepends the loaded historical `Message` list **before** the current turn's `UserMessage` (keeping the `SystemMessage` at index 0).
2. **Model phase:**
   - Sends the combined prompt to `OllamaChatModel` (`/api/chat`).
3. **After phase (`after()`):**
   - Saves the new `UserMessage` and resulting `AssistantMessage` via `chatMemory.add(conversationId, messages)`.
   - Inside `MessageWindowChatMemory`, `add(...)` loads existing messages, appends new messages, **preserves `SystemMessage`s**, trims oldest non-system messages past `maxMessages`, and calls `chatMemoryRepository.saveAll(conversationId, processedMessages)` (which **deletes and re-inserts** the rows for that `conversationId` in `JdbcChatMemoryRepository`!).

#### Spring AI `JdbcChatMemoryRepository` Table Schema

Spring AI 1.1.8 ships DDL scripts for H2, PostgreSQL, MySQL, MariaDB, SQL Server, and Oracle. For PostgreSQL/H2, the table structure looks like:

```sql
CREATE TABLE IF NOT EXISTS SPRING_AI_CHAT_MEMORY (
    conversation_id VARCHAR(36) NOT NULL, -- widen to VARCHAR(200) for composite tenant keys!
    content         TEXT NOT NULL,
    type            VARCHAR(10) NOT NULL CHECK (type IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL')),
    "timestamp"     TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS SPRING_AI_CHAT_MEMORY_CONVERSATION_ID_TIMESTAMP_IDX
    ON SPRING_AI_CHAT_MEMORY (conversation_id, "timestamp");
```

> [!IMPORTANT]
> **Production Catch (`VARCHAR(36)`!):** Spring AI's default DDL sizes `conversation_id` for a UUID (`36` chars). Composite keys like `tenant-acme:user-101:chat-f47ac10b-1234-4abc` easily exceed 36 characters! Always override DDL with Flyway/Liquibase using `VARCHAR(256)` and set `spring.ai.chat.memory.repository.jdbc.initialize-schema: never` in production. Also notice `JdbcChatMemoryRepository` only persists `content` + `type` — verify tool-call metadata serialization if you store intermediate `TOOL` messages across restarts (our custom wrapper below explicitly guards against orphan `TOOL` messages and stores full fidelity when needed!).

### 2.2 How LangChain4j 1.25.0-beta35 Executes Memory & Serialization

In LangChain4j, `AiServices` invokes `ChatMemoryProvider.get(memoryId)` on every call using the argument annotated with `@MemoryId`:

1. `MessageWindowChatMemory` caps by message count (`maxMessages`); `TokenWindowChatMemory` caps by `maxTokens` measured by a `TokenCountEstimator` (in LangChain4j 1.x, `TokenCountEstimator` replaced the pre-1.0 `Tokenizer` interface).
2. Both memory classes internally read/write via a `ChatMemoryStore` interface with only three methods:
   - `List<ChatMessage> getMessages(Object memoryId)`
   - `void updateMessages(Object memoryId, List<ChatMessage> messages)`
   - `void deleteMessages(Object memoryId)`
3. **Why LangChain4j handles tool pairs cleanly:** When evicting from the front (keeping `SystemMessage`), LangChain4j's `MessageWindowChatMemory` and `TokenWindowChatMemory` explicitly check whether the evicted `AiMessage` has `hasToolExecutionRequests()` and evict the matching following `ToolExecutionResultMessage`(s) alongside it! (Even still, if you write a *custom* window or trim raw JSON externally, you must enforce this rule yourself.)
4. **Wire format via `ChatMessageSerializer` / `ChatMessageDeserializer`:** Unlike plain `(type, content)` SQL rows, LangChain4j serializes the full polymorphic `ChatMessage` graph into JSON — preserving `toolExecutionRequests`, `id`, `toolName`, and `text` faithfully:

```json
[
  { "type": "SYSTEM", "text": "You are a B2B support agent..." },
  { "type": "USER", "contents": [{ "type": "TEXT", "text": "Check ORD-1002" }] },
  {
    "type": "AI",
    "toolExecutionRequests": [
      { "id": "call_1", "name": "getOrderDetails", "arguments": "{\"orderId\":\"ORD-1002\"}" }
    ]
  },
  { "type": "TOOL_EXECUTION_RESULT", "id": "call_1", "toolName": "getOrderDetails", "text": "{\"amount\":\"18750.50\"}" },
  { "type": "AI", "text": "ORD-1002 totals 18750.50 INR and requires manager approval." }
]
```

### 2.3 Redis vs PostgreSQL Storage Tradeoffs

| Dimension | PostgreSQL / JDBC | Redis (`StringRedisTemplate`) |
| :--- | :--- | :--- |
| **Read/Write Latency** | `2–10 ms` (indexed) | `< 1 ms` in-memory |
| **Native TTL Expiration** | Manual cron / partition drop | Built-in `EXPIRE` per key (e.g., `24h`) |
| **Audit & Durability** | ACID, PITR backups, joins with orders | Ephemeral unless AOF enabled; best for hot cache |
| **Concurrency** | Row locks / `@Transactional` | Single-threaded command atomicity (use Lua/WATCH if concurrent turns!) |
| **Best Pattern** | Audit-regulated enterprise history | High-RPS active chat sessions with TTL (or Redis hot + Postgres archive) |

### 2.4 Concurrency Race: Two Simultaneous Requests on the Same Session

If a user double-clicks "Send", Request A and Request B both read messages `[1, 2]`, append their own turns, and write back `[1, 2, A]` then `[1, 2, B]` — **silently losing Turn A** (`lost update`). Fix options:

- Per-session distributed lock (e.g., Redis `SET lock:key token NX PX 5000`) or optimistic version column in JDBC (`version BIGINT`).
- Serialize turns on the UI client + reject duplicate `Idempotency-Key` headers on the backend.

---

## 3. Real-World Enterprise Examples

### Example 1: B2B Procurement Support Desk
- **Deterministic Java:** Derives `conversationId = tenantId + ":" + userId + ":" + sessionId` from JWT claims; pins `activeAccountId` in a structured session record; enforces Redis TTL of `24h` and archives transcripts encrypted to PostgreSQL for 90 days.
- **LLM:** Resolves follow-up pronouns (*"what about shipping on that PO?"*) inside a 1,800-token sliding window while keeping tool outputs intact.
- **Tool:** `getPurchaseOrder(tenantId, poNumber)` queries ERP directly (never trusts a dollar figure remembered from Turn 2).
- **Human Gate:** Any PO change > `$5,000.00` creates a pending approval ticket instead of mutating ERP state.

### Example 2: Healthcare Patient Triage Chatbot (Strict Retention)
- **Deterministic Java:** Keeps chat memory in Redis with a strict `30-minute` idle TTL and **zero PII** logged in advisor logs; deletes key immediately on `"End session"` (`deleteMessages`).
- **LLM:** Asks clarifying intake questions using a `TokenWindowChatMemory` capped at `1,200` tokens so CPU inference stays under 3 seconds.
- **Tool:** Looks up clinic hours and triage protocols (read-only).
- **Human Gate:** Red-flag symptoms bypass the LLM completely and display emergency instructions + escalate to a nurse queue.

### Example 3: Internal DevOps Incident Assistant
- **Deterministic Java:** Scopes memory per `incidentId` (`org:inc-4421:channel`), persists full JSON messages (including tool outputs from log searches) in PostgreSQL via JDBC so engineers joining the incident 4 hours later resume cleanly.
- **LLM:** Summarizes recent diagnostic turns without losing `SystemMessage` runbook constraints.
- **Tool:** Read-only Kubernetes pod status & Prometheus query tools.
- **Human Gate:** Pod restarts and rollbacks require SRE approval outside the chat memory loop.

---

## 4. Architecture

### 4.1 Request Flow with Tenant-Scoped Composite Key & Orphan-Safe Window

```mermaid
flowchart LR
    Client["Client Request (JWT + sessionId + message)"] --> Auth["Auth Principal Extractor (tenantId + userId)"]
    Auth --> Key["ScopedConversationKeyBuilder (tenantId:userId:sessionId)"]
    Key --> Advisor["Memory Layer (MessageChatMemoryAdvisor / ChatMemoryProvider)"]
    Advisor --> Window["Orphan-Safe Window (Pin System + Atomic Tool Pairs + Token Cap)"]
    Window --> Store["Persistent Store (JDBC / H2 / Postgres or Redis TTL)"]
    Window --> Model["Ollama /api/chat (qwen3:4b)"]
    Model --> Post["Persist New Turn & Return Reply"]
```

### 4.2 Atomic Tool-Pair Eviction Sequence

```mermaid
sequenceDiagram
    participant U as "User Turn"
    participant M as "OrphanSafeWindowMemory"
    participant R as "ChatMemoryRepository"
    participant L as "Ollama (/api/chat)"

    U->>M: "add(scopedKey, newMessages)"
    M->>R: "findByConversationId(scopedKey)"
    R-->>M: "[SYS, U1, A1(toolCall), T1(result), A2]"
    M->>M: "Append new messages & group into atomic turns"
    M->>M: "Keep SYS + newest whole turns <= maxTokens / maxMessages"
    Note over M: "Never split A1(toolCall) from T1(result)"
    M->>R: "saveAll(scopedKey, trimmedMessages)"
    M->>L: "Send valid message history"
```

### 4.3 Multi-Module Package Layout

```text
code/day-08/
├── pom.xml                                            (parent POM: Java 17, Boot 3.5.16, BOMs)
├── day08-spring-ai/
│   ├── pom.xml
│   └── src/
│       ├── main/resources/
│       │   ├── application.yml
│       │   └── schema-chat-memory.sql
│       ├── main/java/com/agentic/day08/springai/
│       │   ├── Day08SpringAiApplication.java
│       │   ├── security/
│       │   │   ├── TenantPrincipal.java
│       │   │   └── ScopedConversationKey.java
│       │   ├── memory/
│       │   │   ├── ToolSafeWindowChatMemory.java
│       │   │   └── MemoryConfig.java
│       │   ├── service/
│       │   │   └── SupportChatService.java
│       │   └── api/
│       │       └── SupportChatController.java
│       └── test/java/com/agentic/day08/springai/
│           ├── ScopedConversationKeyTest.java
│           ├── ToolSafeWindowChatMemoryTest.java
│           └── JdbcChatMemoryIntegrationTest.java
└── day08-langchain4j/
    ├── pom.xml
    └── src/
        ├── main/resources/
        │   ├── application.yml
        │   └── schema-lc4j-memory.sql
        ├── main/java/com/agentic/day08/lc4j/
        │   ├── Day08LangChain4jApplication.java
        │   ├── security/
        │   │   ├── TenantPrincipal.java
        │   │   └── ScopedConversationKey.java
        │   ├── memory/
        │   │   ├── ApproximateTokenCountEstimator.java
        │   │   ├── JdbcChatMemoryStore.java
        │   │   ├── RedisChatMemoryStore.java
        │   │   └── LangChain4jMemoryConfig.java
        │   ├── service/
        │   │   ├── SupportAssistant.java
        │   │   └── SupportChatService.java
        │   └── api/
        │       └── SupportChatController.java
        └── test/java/com/agentic/day08/lc4j/
            ├── TokenWindowMemoryTest.java
            ├── JdbcChatMemoryStoreTest.java
            └── RedisChatMemoryStoreTest.java
```

---

## 5. Complete Runnable Code

> [!NOTE]
> Spring AI and LangChain4j stay in **separate Maven modules** (`day08-spring-ai` on `:8081`, `day08-langchain4j` on `:8082`) so auto-configurations never clash. Every test runs **100% offline** with zero Ollama or Docker dependency.

### 5.1 Parent `code/day-08/pom.xml`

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
    <artifactId>day-08-parent</artifactId>
    <version>1.0.0</version>
    <packaging>pom</packaging>

    <modules>
        <module>day08-spring-ai</module>
        <module>day08-langchain4j</module>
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

    <build>
        <pluginManagement>
            <plugins>
                <plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-compiler-plugin</artifactId>
                    <configuration>
                        <parameters>true</parameters>
                    </configuration>
                </plugin>
            </plugins>
        </pluginManagement>
    </build>
</project>
```

---

### 5.2 Module A — Spring AI (`day08-spring-ai`)

#### `day08-spring-ai/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-08-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day08-spring-ai</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-chat-memory-repository-jdbc</artifactId>
        </dependency>
        <dependency>
            <groupId>com.h2database</groupId>
            <artifactId>h2</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.postgresql</groupId>
            <artifactId>postgresql</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `day08-spring-ai/src/main/resources/application.yml`

```yaml
server:
  port: 8081

spring:
  datasource:
    url: jdbc:h2:mem:chatmem;MODE=PostgreSQL;DB_CLOSE_DELAY=-1
    driver-class-name: org.h2.Driver
    username: sa
    password:
  sql:
    init:
      mode: always
      schema-locations: classpath:schema-chat-memory.sql
  ai:
    chat:
      memory:
        repository:
          jdbc:
            initialize-schema: never
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          temperature: 0.0
          num-ctx: 4096
          keep-alive: 10m

app:
  memory:
    max-messages: 12
    max-tokens: 1800
```

#### `day08-spring-ai/src/main/resources/schema-chat-memory.sql`

```sql
-- Widened conversation_id (256 chars) so composite tenant:user:session keys never truncate!
CREATE TABLE IF NOT EXISTS SPRING_AI_CHAT_MEMORY (
    conversation_id VARCHAR(256) NOT NULL,
    content         TEXT NOT NULL,
    type            VARCHAR(10) NOT NULL CHECK (type IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL')),
    "timestamp"     TIMESTAMP NOT NULL
);

CREATE INDEX IF NOT EXISTS SPRING_AI_CHAT_MEMORY_CONVERSATION_ID_TIMESTAMP_IDX
    ON SPRING_AI_CHAT_MEMORY (conversation_id, "timestamp");
```

#### `Day08SpringAiApplication.java`

```java
package com.agentic.day08.springai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day08SpringAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day08SpringAiApplication.class, args);
    }
}
```

#### `security/TenantPrincipal.java`

```java
package com.agentic.day08.springai.security;

import java.util.Objects;

/**
 * Represents the authenticated caller resolved by Spring Security / JWT filter.
 * Never populate tenantId or userId from an LLM prompt or unverified JSON body field.
 */
public record TenantPrincipal(String tenantId, String userId) {

    public TenantPrincipal {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
    }
}
```

#### `security/ScopedConversationKey.java`

```java
package com.agentic.day08.springai.security;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Builds collision-free, tenant-isolated composite conversation keys:
 * {@code <tenantId>:<userId>:<sessionId>}.
 */
public final class ScopedConversationKey {

    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    private static final String DELIMITER = ":";

    private final String value;
    private final String tenantPrefix;

    private ScopedConversationKey(String tenantId, String userId, String sessionId) {
        validate("tenantId", tenantId);
        validate("userId", userId);
        validate("sessionId", sessionId);
        this.tenantPrefix = tenantId + DELIMITER + userId + DELIMITER;
        this.value = this.tenantPrefix + sessionId;
    }

    public static ScopedConversationKey of(TenantPrincipal principal, String sessionId) {
        Objects.requireNonNull(principal, "principal must not be null");
        return new ScopedConversationKey(principal.tenantId(), principal.userId(), sessionId);
    }

    public static void assertOwnedBy(TenantPrincipal principal, String rawConversationId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(rawConversationId, "rawConversationId must not be null");
        validate("tenantId", principal.tenantId());
        validate("userId", principal.userId());
        String expectedPrefix = principal.tenantId() + DELIMITER + principal.userId() + DELIMITER;
        if (!rawConversationId.startsWith(expectedPrefix)) {
            throw new SecurityException("Cross-tenant or cross-user conversation access denied");
        }
    }

    public String value() {
        return value;
    }

    public String tenantPrefix() {
        return tenantPrefix;
    }

    private static void validate(String field, String candidate) {
        if (candidate == null || !SAFE_SEGMENT.matcher(candidate).matches()) {
            throw new IllegalArgumentException(
                    "Invalid " + field + ": must match ^[a-zA-Z0-9_-]{1,64}$");
        }
    }
}
```

#### `memory/ToolSafeWindowChatMemory.java`

```java
package com.agentic.day08.springai.memory;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Custom Spring AI {@link ChatMemory} enforcing:
 * 1. Pinned {@link SystemMessage} preservation.
 * 2. Both message-count AND conservative token-budget caps.
 * 3. Atomic turn grouping so an {@link AssistantMessage} with tool calls is NEVER
 *    separated from its following {@link ToolResponseMessage} entries.
 */
public class ToolSafeWindowChatMemory implements ChatMemory {

    private static final int CHARS_PER_TOKEN_ESTIMATE = 4;
    private static final int PER_MESSAGE_OVERHEAD_TOKENS = 4;

    private final ChatMemoryRepository repository;
    private final int maxMessages;
    private final int maxTokens;

    public ToolSafeWindowChatMemory(ChatMemoryRepository repository, int maxMessages, int maxTokens) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        if (maxMessages < 2) {
            throw new IllegalArgumentException("maxMessages must be >= 2");
        }
        if (maxTokens < 64) {
            throw new IllegalArgumentException("maxTokens must be >= 64");
        }
        this.maxMessages = maxMessages;
        this.maxTokens = maxTokens;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        requireConversationId(conversationId);
        Objects.requireNonNull(messages, "messages must not be null");
        if (messages.isEmpty()) {
            return;
        }
        List<Message> existing = new ArrayList<>(repository.findByConversationId(conversationId));
        existing.addAll(messages);
        List<Message> trimmed = applyWindow(existing);
        repository.saveAll(conversationId, trimmed);
    }

    @Override
    public List<Message> get(String conversationId) {
        requireConversationId(conversationId);
        List<Message> stored = repository.findByConversationId(conversationId);
        return applyWindow(stored);
    }

    @Override
    public void clear(String conversationId) {
        requireConversationId(conversationId);
        repository.deleteByConversationId(conversationId);
    }

    List<Message> applyWindow(List<Message> rawMessages) {
        if (rawMessages == null || rawMessages.isEmpty()) {
            return List.of();
        }

        List<Message> systemMessages = new ArrayList<>();
        List<Message> nonSystemMessages = new ArrayList<>();
        for (Message msg : rawMessages) {
            if (msg instanceof SystemMessage || msg.getMessageType() == MessageType.SYSTEM) {
                systemMessages.add(msg);
            } else {
                nonSystemMessages.add(msg);
            }
        }

        List<List<Message>> atomicGroups = groupAtomically(nonSystemMessages);

        int systemTokens = systemMessages.stream().mapToInt(this::estimateTokens).sum();
        int remainingTokenBudget = Math.max(0, maxTokens - systemTokens);
        int remainingMessageBudget = Math.max(0, maxMessages - systemMessages.size());

        List<List<Message>> keptReversed = new ArrayList<>();
        int usedTokens = 0;
        int usedMessages = 0;

        for (int i = atomicGroups.size() - 1; i >= 0; i--) {
            List<Message> group = atomicGroups.get(i);
            int groupTokens = group.stream().mapToInt(this::estimateTokens).sum();
            int groupSize = group.size();

            if (usedMessages + groupSize > remainingMessageBudget
                    || usedTokens + groupTokens > remainingTokenBudget) {
                break;
            }
            keptReversed.add(group);
            usedMessages += groupSize;
            usedTokens += groupTokens;
        }

        List<Message> result = new ArrayList<>(systemMessages);
        for (int i = keptReversed.size() - 1; i >= 0; i--) {
            result.addAll(keptReversed.get(i));
        }

        // Extra defense: drop any leading orphan TOOL messages reloaded from partial/corrupt storage.
        int firstNonSystem = systemMessages.size();
        while (firstNonSystem < result.size()
                && result.get(firstNonSystem).getMessageType() == MessageType.TOOL) {
            result.remove(firstNonSystem);
        }
        return List.copyOf(result);
    }

    private List<List<Message>> groupAtomically(List<Message> messages) {
        List<List<Message>> groups = new ArrayList<>();
        int i = 0;
        while (i < messages.size()) {
            Message current = messages.get(i);

            // Drop stray leading TOOL responses with no preceding tool call.
            if (current.getMessageType() == MessageType.TOOL) {
                i++;
                continue;
            }

            if (hasToolCalls(current)) {
                List<Message> toolExchange = new ArrayList<>();
                toolExchange.add(current);
                i++;
                while (i < messages.size() && isToolResponse(messages.get(i))) {
                    toolExchange.add(messages.get(i));
                    i++;
                }
                // Only keep complete tool exchanges (call + at least one result).
                if (toolExchange.size() > 1) {
                    groups.add(toolExchange);
                }
            } else {
                groups.add(List.of(current));
                i++;
            }
        }
        return groups;
    }

    private boolean hasToolCalls(Message msg) {
        if (msg instanceof AssistantMessage assistantMessage) {
            return assistantMessage.hasToolCalls();
        }
        return false;
    }

    private boolean isToolResponse(Message msg) {
        return msg instanceof ToolResponseMessage || msg.getMessageType() == MessageType.TOOL;
    }

    private int estimateTokens(Message msg) {
        String text = msg.getText() == null ? "" : msg.getText();
        int toolExtra = 0;
        if (msg instanceof AssistantMessage assistantMessage && assistantMessage.hasToolCalls()) {
            toolExtra = assistantMessage.getToolCalls().toString().length();
        }
        return ((text.length() + toolExtra + CHARS_PER_TOKEN_ESTIMATE - 1)
                / CHARS_PER_TOKEN_ESTIMATE) + PER_MESSAGE_OVERHEAD_TOKENS;
    }

    private void requireConversationId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("conversationId must not be null or blank");
        }
    }
}
```

#### `memory/MemoryConfig.java`

```java
package com.agentic.day08.springai.memory;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.memory.repository.jdbc.H2ChatMemoryRepositoryDialect;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.memory.repository.jdbc.PostgresChatMemoryRepositoryDialect;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

@Configuration
public class MemoryConfig {

    @Bean
    public ChatMemoryRepository jdbcChatMemoryRepository(JdbcTemplate jdbcTemplate, DataSource dataSource) {
        String product = detectDatabaseProduct(dataSource);
        var dialect = product.toLowerCase().contains("postgres")
                ? new PostgresChatMemoryRepositoryDialect()
                : new H2ChatMemoryRepositoryDialect();
        return JdbcChatMemoryRepository.builder()
                .jdbcTemplate(jdbcTemplate)
                .dialect(dialect)
                .build();
    }

    /**
     * Standard Spring AI sliding message window (available for comparison or simple Q&A).
     */
    @Bean("standardWindowChatMemory")
    public ChatMemory standardWindowChatMemory(
            ChatMemoryRepository repository,
            @Value("${app.memory.max-messages:12}") int maxMessages) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(repository)
                .maxMessages(maxMessages)
                .build();
    }

    /**
     * Primary production memory: message count + token budget + atomic tool-pair eviction.
     */
    @Bean
    @Primary
    public ChatMemory toolSafeChatMemory(
            ChatMemoryRepository repository,
            @Value("${app.memory.max-messages:12}") int maxMessages,
            @Value("${app.memory.max-tokens:1800}") int maxTokens) {
        return new ToolSafeWindowChatMemory(repository, maxMessages, maxTokens);
    }

    @Bean
    public ChatClient supportChatClient(ChatModel chatModel, ChatMemory chatMemory) {
        return ChatClient.builder(chatModel)
                .defaultSystem("""
                        You are a concise B2B order support assistant.
                        Never claim balances, refund approvals, or prices from memory alone.
                        If an order fact is not supplied in the current verified context, say so clearly.
                        """)
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();
    }

    private String detectDatabaseProduct(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            return conn.getMetaData().getDatabaseProductName();
        } catch (SQLException ex) {
            throw new IllegalStateException("Unable to inspect DataSource metadata", ex);
        }
    }
}
```

#### `service/SupportChatService.java`

```java
package com.agentic.day08.springai.service;

import com.agentic.day08.springai.security.ScopedConversationKey;
import com.agentic.day08.springai.security.TenantPrincipal;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SupportChatService {

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;

    public SupportChatService(ChatClient chatClient, ChatMemory chatMemory) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
    }

    public String reply(TenantPrincipal principal, String sessionId, String userMessage) {
        ScopedConversationKey scopedKey = ScopedConversationKey.of(principal, sessionId);
        return chatClient.prompt()
                .user(userMessage)
                .advisors(advisor -> advisor.param(ChatMemory.CONVERSATION_ID, scopedKey.value()))
                .call()
                .content();
    }

    public List<Message> history(TenantPrincipal principal, String sessionId) {
        ScopedConversationKey scopedKey = ScopedConversationKey.of(principal, sessionId);
        ScopedConversationKey.assertOwnedBy(principal, scopedKey.value());
        return chatMemory.get(scopedKey.value());
    }

    public void clearSession(TenantPrincipal principal, String sessionId) {
        ScopedConversationKey scopedKey = ScopedConversationKey.of(principal, sessionId);
        ScopedConversationKey.assertOwnedBy(principal, scopedKey.value());
        chatMemory.clear(scopedKey.value());
    }
}
```

#### `api/SupportChatController.java`

```java
package com.agentic.day08.springai.api;

import com.agentic.day08.springai.security.TenantPrincipal;
import com.agentic.day08.springai.service.SupportChatService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/spring-ai/chat")
public class SupportChatController {

    private final SupportChatService chatService;

    public SupportChatController(SupportChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("module", "day08-spring-ai", "status", "UP");
    }

    /**
     * Demo headers simulate claims verified by an API Gateway / JWT filter.
     * In production, read TenantPrincipal from SecurityContextHolder instead of raw headers.
     */
    @PostMapping("/{sessionId}/messages")
    public ChatReplyResponse sendMessage(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-User-Id") String userId,
            @PathVariable String sessionId,
            @Valid @RequestBody ChatMessageRequest request) {
        TenantPrincipal principal = new TenantPrincipal(tenantId, userId);
        String answer = chatService.reply(principal, sessionId, request.message());
        return new ChatReplyResponse(sessionId, answer);
    }

    @GetMapping("/{sessionId}/history")
    public List<MessageView> history(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-User-Id") String userId,
            @PathVariable String sessionId) {
        TenantPrincipal principal = new TenantPrincipal(tenantId, userId);
        return chatService.history(principal, sessionId).stream()
                .map(m -> new MessageView(m.getMessageType().name(), m.getText()))
                .toList();
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> clear(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-User-Id") String userId,
            @PathVariable String sessionId) {
        chatService.clearSession(new TenantPrincipal(tenantId, userId), sessionId);
        return ResponseEntity.noContent().build();
    }

    public record ChatMessageRequest(@NotBlank String message) {}
    public record ChatReplyResponse(String sessionId, String reply) {}
    public record MessageView(String role, String text) {}
}
```

#### Spring AI Offline Tests

**`ScopedConversationKeyTest.java`**

```java
package com.agentic.day08.springai;

import com.agentic.day08.springai.security.ScopedConversationKey;
import com.agentic.day08.springai.security.TenantPrincipal;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScopedConversationKeyTest {

    @Test
    void buildsIsolatedCompositeKeyPerTenantAndUser() {
        TenantPrincipal acme = new TenantPrincipal("tenant-acme", "user-101");
        TenantPrincipal globex = new TenantPrincipal("tenant-globex", "user-101");

        String k1 = ScopedConversationKey.of(acme, "sess-1").value();
        String k2 = ScopedConversationKey.of(globex, "sess-1").value();

        assertThat(k1).isEqualTo("tenant-acme:user-101:sess-1");
        assertThat(k2).isEqualTo("tenant-globex:user-101:sess-1");
        assertThat(k1).isNotEqualTo(k2);
    }

    @Test
    void rejectsDelimiterAndWildcardInjection() {
        TenantPrincipal principal = new TenantPrincipal("tenant-acme", "user-101");

        assertThatThrownBy(() -> ScopedConversationKey.of(principal, "sess:other"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScopedConversationKey.of(principal, "sess*"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blocksCrossTenantKeyOwnershipCheck() {
        TenantPrincipal attacker = new TenantPrincipal("tenant-acme", "user-101");
        assertThatThrownBy(() -> ScopedConversationKey.assertOwnedBy(
                attacker, "tenant-globex:user-202:sess-9"))
                .isInstanceOf(SecurityException.class);
    }
}
```

**`ToolSafeWindowChatMemoryTest.java`**

```java
package com.agentic.day08.springai;

import com.agentic.day08.springai.memory.ToolSafeWindowChatMemory;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ToolSafeWindowChatMemoryTest {

    @Test
    void preservesSystemMessageAndNeverLeavesOrphanToolResponse() {
        InMemoryChatMemoryRepository repo = new InMemoryChatMemoryRepository();
        ToolSafeWindowChatMemory memory = new ToolSafeWindowChatMemory(repo, 4, 1200);

        String key = "tenant-acme:user-1:sess-a";
        AssistantMessage toolCall = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                        "call_1", "function", "getOrderDetails", "{\"orderId\":\"ORD-1002\"}")))
                .build();
        ToolResponseMessage toolResult = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(
                        "call_1", "getOrderDetails", "{\"amount\":\"18750.50\"}")))
                .build();

        memory.add(key, List.of(
                new SystemMessage("Always cite policy."),
                new UserMessage("Check ORD-1002"),
                toolCall,
                toolResult,
                new AssistantMessage("ORD-1002 requires manager approval."),
                new UserMessage("Thank you!")
        ));

        List<Message> retained = memory.get(key);

        // maxMessages=4 => SYS + last 2 safe messages (Assistant + User); tool exchange evicted atomically!
        assertThat(retained).hasSize(3);
        assertThat(retained.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(retained.get(1).getMessageType()).isEqualTo(MessageType.ASSISTANT);
        assertThat(retained.get(2).getMessageType()).isEqualTo(MessageType.USER);
        assertThat(retained).noneMatch(m -> m.getMessageType() == MessageType.TOOL);
    }

    @Test
    void enforcesTokenBudgetAcrossLongTurns() {
        InMemoryChatMemoryRepository repo = new InMemoryChatMemoryRepository();
        ToolSafeWindowChatMemory memory = new ToolSafeWindowChatMemory(repo, 20, 120);

        String key = "tenant-acme:user-1:sess-b";
        String longOldTurn = "x".repeat(400); // ~104 tokens alone
        memory.add(key, List.of(
                new SystemMessage("Policy"),
                new UserMessage(longOldTurn),
                new AssistantMessage("Short recent reply"),
                new UserMessage("Short follow-up")
        ));

        List<Message> retained = memory.get(key);
        assertThat(retained.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(retained).noneMatch(m -> longOldTurn.equals(m.getText()));
        assertThat(retained.get(retained.size() - 1).getText()).isEqualTo("Short follow-up");
    }

    @Test
    void dropsStrayLeadingToolMessageFromCorruptedStorage() {
        InMemoryChatMemoryRepository repo = new InMemoryChatMemoryRepository();
        String key = "tenant-acme:user-1:sess-corrupt";
        ToolResponseMessage stray = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse(
                        "call_orphan", "lookup", "{}")))
                .metadata(Map.of())
                .build();
        repo.saveAll(key, List.of(
                new SystemMessage("Policy"),
                stray,
                new UserMessage("Hello")
        ));

        ToolSafeWindowChatMemory memory = new ToolSafeWindowChatMemory(repo, 10, 1000);
        List<Message> retained = memory.get(key);

        assertThat(retained).extracting(Message::getMessageType)
                .containsExactly(MessageType.SYSTEM, MessageType.USER);
    }
}
```

**`JdbcChatMemoryIntegrationTest.java`**

```java
package com.agentic.day08.springai;

import com.agentic.day08.springai.memory.ToolSafeWindowChatMemory;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.repository.jdbc.H2ChatMemoryRepositoryDialect;
import org.springframework.ai.chat.memory.repository.jdbc.JdbcChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcChatMemoryIntegrationTest {

    @Test
    void persistsAndIsolatesCompositeTenantKeysInH2() {
        DataSource ds = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .build();
        new ResourceDatabasePopulator(new ClassPathResource("schema-chat-memory.sql")).execute(ds);

        ChatMemoryRepository repo = JdbcChatMemoryRepository.builder()
                .jdbcTemplate(new JdbcTemplate(ds))
                .dialect(new H2ChatMemoryRepositoryDialect())
                .build();
        ToolSafeWindowChatMemory memory = new ToolSafeWindowChatMemory(repo, 10, 1000);

        String tenantAKey = "tenant-acme-corp-east:user-000101:session-abc-1234567890";
        String tenantBKey = "tenant-globex-corp-west:user-000202:session-xyz-9876543210";

        memory.add(tenantAKey, List.of(
                new UserMessage("Order ORD-1001 status?"),
                new AssistantMessage("DELIVERED")));
        memory.add(tenantBKey, List.of(
                new UserMessage("Order ORD-9999 status?"),
                new AssistantMessage("SHIPPED")));

        List<Message> acmeHistory = memory.get(tenantAKey);
        List<Message> globexHistory = memory.get(tenantBKey);

        assertThat(acmeHistory).hasSize(2);
        assertThat(acmeHistory.get(0).getText()).contains("ORD-1001");
        assertThat(globexHistory).hasSize(2);
        assertThat(globexHistory.get(0).getText()).contains("ORD-9999");

        memory.clear(tenantAKey);
        assertThat(memory.get(tenantAKey)).isEmpty();
        assertThat(memory.get(tenantBKey)).hasSize(2);
    }
}
```

---

### 5.3 Module B — LangChain4j (`day08-langchain4j`)

#### `day08-langchain4j/pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.agentic.course</groupId>
        <artifactId>day-08-parent</artifactId>
        <version>1.0.0</version>
    </parent>

    <artifactId>day08-langchain4j</artifactId>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-jdbc</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-data-redis</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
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
            <groupId>com.h2database</groupId>
            <artifactId>h2</artifactId>
            <scope>runtime</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### `day08-langchain4j/src/main/resources/application.yml`

```yaml
server:
  port: 8082

spring:
  datasource:
    url: jdbc:h2:mem:lc4jmem;MODE=PostgreSQL;DB_CLOSE_DELAY=-1
    driver-class-name: org.h2.Driver
    username: sa
    password:
  sql:
    init:
      mode: always
      schema-locations: classpath:schema-lc4j-memory.sql
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      timeout: 2s

langchain4j:
  ollama:
    chat-model:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      model-name: ${OLLAMA_MODEL:qwen3:4b}
      temperature: 0.0
      timeout: 120s

app:
  memory:
    store: ${MEMORY_STORE:jdbc}   # jdbc | redis
    max-tokens: 1800
    redis-ttl-hours: 24
```

#### `day08-langchain4j/src/main/resources/schema-lc4j-memory.sql`

```sql
CREATE TABLE IF NOT EXISTS lc4j_chat_memory (
    memory_id     VARCHAR(256) PRIMARY KEY,
    messages_json TEXT NOT NULL,
    updated_at    TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
```

#### `Day08LangChain4jApplication.java`

```java
package com.agentic.day08.lc4j;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day08LangChain4jApplication {

    public static void main(String[] args) {
        SpringApplication.run(Day08LangChain4jApplication.class, args);
    }
}
```

#### `security/TenantPrincipal.java` & `security/ScopedConversationKey.java`

```java
package com.agentic.day08.lc4j.security;

import java.util.Objects;

public record TenantPrincipal(String tenantId, String userId) {

    public TenantPrincipal {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
    }
}
```

```java
package com.agentic.day08.lc4j.security;

import java.util.Objects;
import java.util.regex.Pattern;

public final class ScopedConversationKey {

    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    private static final String DELIMITER = ":";

    private final String value;

    private ScopedConversationKey(String tenantId, String userId, String sessionId) {
        validate("tenantId", tenantId);
        validate("userId", userId);
        validate("sessionId", sessionId);
        this.value = tenantId + DELIMITER + userId + DELIMITER + sessionId;
    }

    public static ScopedConversationKey of(TenantPrincipal principal, String sessionId) {
        Objects.requireNonNull(principal, "principal must not be null");
        return new ScopedConversationKey(principal.tenantId(), principal.userId(), sessionId);
    }

    public String value() {
        return value;
    }

    private static void validate(String field, String candidate) {
        if (candidate == null || !SAFE_SEGMENT.matcher(candidate).matches()) {
            throw new IllegalArgumentException(
                    "Invalid " + field + ": must match ^[a-zA-Z0-9_-]{1,64}$");
        }
    }
}
```

#### `memory/ApproximateTokenCountEstimator.java`

```java
package com.agentic.day08.lc4j.memory;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.TokenCountEstimator;

/**
 * Conservative local token estimator for Ollama models (avoids external tokenizer deps).
 * Estimates ~3.5 chars/token plus per-message framing overhead so context limits are never overrun.
 */
public class ApproximateTokenCountEstimator implements TokenCountEstimator {

    private static final double CHARS_PER_TOKEN = 3.5;
    private static final int MESSAGE_OVERHEAD = 4;

    @Override
    public int estimateTokenCountInText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return (int) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }

    @Override
    public int estimateTokenCountInMessage(ChatMessage message) {
        if (message == null) {
            return 0;
        }
        int contentTokens = 0;
        if (message instanceof SystemMessage sys) {
            contentTokens = estimateTokenCountInText(sys.text());
        } else if (message instanceof UserMessage user) {
            for (Content content : user.contents()) {
                if (content instanceof TextContent tc) {
                    contentTokens += estimateTokenCountInText(tc.text());
                }
            }
        } else if (message instanceof AiMessage ai) {
            contentTokens = estimateTokenCountInText(ai.text());
            if (ai.hasToolExecutionRequests()) {
                contentTokens += estimateTokenCountInText(ai.toolExecutionRequests().toString());
            }
        } else if (message instanceof ToolExecutionResultMessage tool) {
            contentTokens = estimateTokenCountInText(tool.text())
                    + estimateTokenCountInText(tool.toolName());
        }
        return contentTokens + MESSAGE_OVERHEAD;
    }

    @Override
    public int estimateTokenCountInMessages(Iterable<ChatMessage> messages) {
        int total = 0;
        for (ChatMessage message : messages) {
            total += estimateTokenCountInMessage(message);
        }
        return total;
    }
}
```

#### `memory/JdbcChatMemoryStore.java`

```java
package com.agentic.day08.lc4j.memory;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Full-fidelity JDBC ChatMemoryStore storing LangChain4j JSON messages
 * (preserving toolExecutionRequests and toolExecutionResult IDs across restarts).
 */
public class JdbcChatMemoryStore implements ChatMemoryStore {

    private final JdbcTemplate jdbcTemplate;

    public JdbcChatMemoryStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
    }

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        String key = requireKey(memoryId);
        List<String> rows = jdbcTemplate.query(
                "SELECT messages_json FROM lc4j_chat_memory WHERE memory_id = ?",
                (rs, rowNum) -> rs.getString("messages_json"),
                key);
        if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) {
            return List.of();
        }
        return ChatMessageDeserializer.messagesFromJson(rows.get(0));
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        String key = requireKey(memoryId);
        String json = ChatMessageSerializer.messagesToJson(messages);
        Timestamp now = Timestamp.from(Instant.now());

        int updated = jdbcTemplate.update(
                "UPDATE lc4j_chat_memory SET messages_json = ?, updated_at = ? WHERE memory_id = ?",
                json, now, key);
        if (updated == 0) {
            jdbcTemplate.update(
                    "INSERT INTO lc4j_chat_memory (memory_id, messages_json, updated_at) VALUES (?, ?, ?)",
                    key, json, now);
        }
    }

    @Override
    public void deleteMessages(Object memoryId) {
        jdbcTemplate.update("DELETE FROM lc4j_chat_memory WHERE memory_id = ?", requireKey(memoryId));
    }

    private String requireKey(Object memoryId) {
        if (memoryId == null || memoryId.toString().isBlank()) {
            throw new IllegalArgumentException("memoryId must not be null or blank");
        }
        return memoryId.toString();
    }
}
```

#### `memory/RedisChatMemoryStore.java`

```java
package com.agentic.day08.lc4j.memory;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Redis-backed LangChain4j {@link ChatMemoryStore} with namespaced keys and sliding TTL.
 * Redis key pattern: {@code agent:chat:<tenantId>:<userId>:<sessionId>}
 */
public class RedisChatMemoryStore implements ChatMemoryStore {

    private static final String KEY_PREFIX = "agent:chat:";

    private final StringRedisTemplate redisTemplate;
    private final Duration ttl;

    public RedisChatMemoryStore(StringRedisTemplate redisTemplate, Duration ttl) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.ttl = Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
    }

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        String json = redisTemplate.opsForValue().get(redisKey(memoryId));
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return ChatMessageDeserializer.messagesFromJson(json);
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        String json = ChatMessageSerializer.messagesToJson(messages);
        redisTemplate.opsForValue().set(redisKey(memoryId), json, ttl);
    }

    @Override
    public void deleteMessages(Object memoryId) {
        redisTemplate.delete(redisKey(memoryId));
    }

    private String redisKey(Object memoryId) {
        if (memoryId == null || memoryId.toString().isBlank()) {
            throw new IllegalArgumentException("memoryId must not be null or blank");
        }
        return KEY_PREFIX + memoryId;
    }
}
```

#### `memory/LangChain4jMemoryConfig.java`

```java
package com.agentic.day08.lc4j.memory;

import com.agentic.day08.lc4j.service.SupportAssistant;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;

@Configuration
public class LangChain4jMemoryConfig {

    @Bean
    public TokenCountEstimator tokenCountEstimator() {
        return new ApproximateTokenCountEstimator();
    }

    @Bean
    @ConditionalOnProperty(name = "app.memory.store", havingValue = "jdbc", matchIfMissing = true)
    public ChatMemoryStore jdbcChatMemoryStore(JdbcTemplate jdbcTemplate) {
        return new JdbcChatMemoryStore(jdbcTemplate);
    }

    @Bean
    @ConditionalOnProperty(name = "app.memory.store", havingValue = "redis")
    public ChatMemoryStore redisChatMemoryStore(
            StringRedisTemplate redisTemplate,
            @Value("${app.memory.redis-ttl-hours:24}") long ttlHours) {
        return new RedisChatMemoryStore(redisTemplate, Duration.ofHours(ttlHours));
    }

    @Bean
    public ChatMemoryProvider chatMemoryProvider(
            ChatMemoryStore chatMemoryStore,
            TokenCountEstimator tokenCountEstimator,
            @Value("${app.memory.max-tokens:1800}") int maxTokens) {
        return memoryId -> TokenWindowChatMemory.builder()
                .id(memoryId)
                .maxTokens(maxTokens, tokenCountEstimator)
                .chatMemoryStore(chatMemoryStore)
                .build();
    }

    @Bean
    public SupportAssistant supportAssistant(ChatModel chatModel, ChatMemoryProvider chatMemoryProvider) {
        return AiServices.builder(SupportAssistant.class)
                .chatModel(chatModel)
                .chatMemoryProvider(chatMemoryProvider)
                .maxToolCallingRoundTrips(4)
                .build();
    }
}
```

#### `service/SupportAssistant.java` & `service/SupportChatService.java`

```java
package com.agentic.day08.lc4j.service;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

public interface SupportAssistant {

    @SystemMessage("""
            You are a concise B2B order support assistant.
            Never invent balances, refund approvals, or prices from chat history alone.
            If verified order data is missing, state that clearly.
            """)
    String chat(@MemoryId String scopedMemoryId, @UserMessage String userMessage);
}
```

```java
package com.agentic.day08.lc4j.service;

import com.agentic.day08.lc4j.security.ScopedConversationKey;
import com.agentic.day08.lc4j.security.TenantPrincipal;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SupportChatService {

    private final SupportAssistant assistant;
    private final ChatMemoryStore memoryStore;

    public SupportChatService(SupportAssistant assistant, ChatMemoryStore memoryStore) {
        this.assistant = assistant;
        this.memoryStore = memoryStore;
    }

    public String reply(TenantPrincipal principal, String sessionId, String userMessage) {
        String key = ScopedConversationKey.of(principal, sessionId).value();
        return assistant.chat(key, userMessage);
    }

    public List<ChatMessage> history(TenantPrincipal principal, String sessionId) {
        return memoryStore.getMessages(ScopedConversationKey.of(principal, sessionId).value());
    }

    public void clear(TenantPrincipal principal, String sessionId) {
        memoryStore.deleteMessages(ScopedConversationKey.of(principal, sessionId).value());
    }
}
```

#### `api/SupportChatController.java`

```java
package com.agentic.day08.lc4j.api;

import com.agentic.day08.lc4j.security.TenantPrincipal;
import com.agentic.day08.lc4j.service.SupportChatService;
import dev.langchain4j.data.message.ChatMessage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/langchain4j/chat")
public class SupportChatController {

    private final SupportChatService chatService;

    public SupportChatController(SupportChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("module", "day08-langchain4j", "status", "UP");
    }

    @PostMapping("/{sessionId}/messages")
    public ChatReplyResponse sendMessage(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-User-Id") String userId,
            @PathVariable String sessionId,
            @Valid @RequestBody ChatMessageRequest request) {
        String reply = chatService.reply(new TenantPrincipal(tenantId, userId), sessionId, request.message());
        return new ChatReplyResponse(sessionId, reply);
    }

    @GetMapping("/{sessionId}/history")
    public List<MessageView> history(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-User-Id") String userId,
            @PathVariable String sessionId) {
        return chatService.history(new TenantPrincipal(tenantId, userId), sessionId).stream()
                .map(this::toView)
                .toList();
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> clear(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-User-Id") String userId,
            @PathVariable String sessionId) {
        chatService.clear(new TenantPrincipal(tenantId, userId), sessionId);
        return ResponseEntity.noContent().build();
    }

    private MessageView toView(ChatMessage msg) {
        return new MessageView(msg.type().name(), msg.toString());
    }

    public record ChatMessageRequest(@NotBlank String message) {}
    public record ChatReplyResponse(String sessionId, String reply) {}
    public record MessageView(String role, String detail) {}
}
```

#### LangChain4j Offline Tests

**`TokenWindowMemoryTest.java`**

```java
package com.agentic.day08.lc4j;

import com.agentic.day08.lc4j.memory.ApproximateTokenCountEstimator;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.store.memory.chat.InMemoryChatMemoryStore;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TokenWindowMemoryTest {

    @Test
    void evictsToolCallAndToolResultTogetherUnderTokenPressure() {
        TokenWindowChatMemory memory = TokenWindowChatMemory.builder()
                .id("tenant-acme:user-1:sess-1")
                .maxTokens(90, new ApproximateTokenCountEstimator())
                .chatMemoryStore(new InMemoryChatMemoryStore())
                .build();

        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .id("call_99")
                .name("getOrderDetails")
                .arguments("{\"orderId\":\"ORD-1002\"}")
                .build();

        memory.add(SystemMessage.from("Be concise."));
        memory.add(UserMessage.from("Check ORD-1002"));
        memory.add(AiMessage.from(request));
        memory.add(ToolExecutionResultMessage.from(request, "{\"amount\":\"18750.50\",\"status\":\"DELIVERED\"}"));
        memory.add(AiMessage.from("ORD-1002 needs manager approval."));
        memory.add(UserMessage.from("Got it, thanks for checking!"));

        List<ChatMessage> retained = memory.messages();
        assertThat(retained.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(retained).noneMatch(ToolExecutionResultMessage.class::isInstance);
        assertThat(retained).anyMatch(m -> m instanceof UserMessage u
                && u.singleText().contains("Got it"));
    }
}
```

**`JdbcChatMemoryStoreTest.java`**

```java
package com.agentic.day08.lc4j;

import com.agentic.day08.lc4j.memory.JdbcChatMemoryStore;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcChatMemoryStoreTest {

    @Test
    void roundTripsToolExecutionMessagesWithFullFidelity() {
        DataSource ds = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .build();
        new ResourceDatabasePopulator(new ClassPathResource("schema-lc4j-memory.sql")).execute(ds);

        JdbcChatMemoryStore store = new JdbcChatMemoryStore(new JdbcTemplate(ds));
        String key = "tenant-acme:user-101:sess-42";

        ToolExecutionRequest req = ToolExecutionRequest.builder()
                .id("call_1")
                .name("getOrderDetails")
                .arguments("{\"orderId\":\"ORD-1002\"}")
                .build();

        store.updateMessages(key, List.of(
                UserMessage.from("Check ORD-1002"),
                AiMessage.from(req),
                ToolExecutionResultMessage.from(req, "{\"amount\":\"18750.50\"}")
        ));

        List<ChatMessage> loaded = store.getMessages(key);
        assertThat(loaded).hasSize(3);
        assertThat(loaded.get(1)).isInstanceOf(AiMessage.class);
        assertThat(((AiMessage) loaded.get(1)).hasToolExecutionRequests()).isTrue();
        assertThat(loaded.get(2)).isInstanceOf(ToolExecutionResultMessage.class);
        assertThat(((ToolExecutionResultMessage) loaded.get(2)).id()).isEqualTo("call_1");

        store.deleteMessages(key);
        assertThat(store.getMessages(key)).isEmpty();
    }
}
```

**`RedisChatMemoryStoreTest.java`**

```java
package com.agentic.day08.lc4j;

import com.agentic.day08.lc4j.memory.RedisChatMemoryStore;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisChatMemoryStoreTest {

    @Test
    @SuppressWarnings("unchecked")
    void storesJsonWithNamespacedKeyAndTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);

        Duration ttl = Duration.ofHours(24);
        RedisChatMemoryStore store = new RedisChatMemoryStore(redis, ttl);
        String memoryId = "tenant-acme:user-101:sess-9";

        store.updateMessages(memoryId, List.of(
                UserMessage.from("Hello"),
                AiMessage.from("Hi there!")
        ));

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("agent:chat:tenant-acme:user-101:sess-9"), jsonCaptor.capture(), eq(ttl));

        when(valueOps.get("agent:chat:tenant-acme:user-101:sess-9")).thenReturn(jsonCaptor.getValue());
        List<ChatMessage> restored = store.getMessages(memoryId);

        assertThat(restored).hasSize(2);
        assertThat(((UserMessage) restored.get(0)).singleText()).isEqualTo("Hello");
        assertThat(((AiMessage) restored.get(1)).text()).isEqualTo("Hi there!");

        store.deleteMessages(memoryId);
        verify(redis).delete("agent:chat:tenant-acme:user-101:sess-9");
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

### Step 1 — Run All Offline Unit & H2 Integration Tests

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day-08"
mvn test
```

Expected: All 6 test classes (`ScopedConversationKeyTest`, `ToolSafeWindowChatMemoryTest`, `JdbcChatMemoryIntegrationTest`, `TokenWindowMemoryTest`, `JdbcChatMemoryStoreTest`, `RedisChatMemoryStoreTest`) pass without Ollama or Redis running.

### Step 2 — Run Both Apps Against Local Ollama

```powershell
# Optional faster/no-think model:
# ollama pull llama3.2:3b
# $env:OLLAMA_MODEL="llama3.2:3b"

# Terminal 1 — Spring AI (:8081)
mvn -pl day08-spring-ai spring-boot:run

# Terminal 2 — LangChain4j (:8082) with JDBC memory
mvn -pl day08-langchain4j spring-boot:run

# Optional: switch LangChain4j to Redis (after starting Redis locally on :6379)
# $env:MEMORY_STORE="redis"
# mvn -pl day08-langchain4j spring-boot:run
```

### Step 3 — Verify Multi-Turn Recall & Tenant Isolation (`curl.exe`)

```powershell
# Turn 1 (Tenant ACME, User 101)
curl.exe -X POST http://localhost:8081/api/spring-ai/chat/sess-100/messages `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -H "X-User-Id: user-101" `
  -d "{\"message\":\"My name is Priya and my ticket reference is TKT-778.\"}"

# Turn 2 (Same tenant/user -> remembers TKT-778)
curl.exe -X POST http://localhost:8081/api/spring-ai/chat/sess-100/messages `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -H "X-User-Id: user-101" `
  -d "{\"message\":\"What ticket reference did I give you?\"}"

# Tenant Isolation Check (Different tenant using SAME sessionId 'sess-100' -> EMPTY history!)
curl.exe -H "X-Tenant-Id: tenant-globex" -H "X-User-Id: user-202" `
  http://localhost:8081/api/spring-ai/chat/sess-100/history
```

Expected: Tenant Globex receives `[]` even though it guessed Tenant ACME's exact `sessionId`.

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `Value too long for column "CONVERSATION_ID CHARACTER VARYING(36)"` | Spring AI default DDL used instead of widened schema | Set `spring.ai.chat.memory.repository.jdbc.initialize-schema: never` and run `schema-chat-memory.sql` (`VARCHAR(256)`) |
| `IllegalArgumentException: conversationId cannot be null` | Missing `.advisors(a -> a.param(ChatMemory.CONVERSATION_ID, ...))` | Always pass `ChatMemory.CONVERSATION_ID` via `ScopedConversationKey` |
| HTTP 400 from model after long chat | Orphan `TOOL` message left at start of window | Use `ToolSafeWindowChatMemory` (Spring AI) or LangChain4j's `TokenWindowChatMemory` |
| Redis `RedisConnectionFailureException` | `app.memory.store=redis` with no Redis daemon running | Start Redis (`docker run -p 6379:6379 redis:7-alpine`) or keep `MEMORY_STORE=jdbc` |
| `<think>...</think>` pollutes chat memory tokens | `qwen3:4b` reasoning trace saved in history | Strip reasoning blocks before saving or test `llama3.2:3b` |

---

## 7. Interview Questions & Model Answers (11 Questions)

**Q1. Why do LLM chat APIs exhibit quadratic cumulative token growth over `N` turns?**  
Because LLMs are stateless. Each turn `k` replays all previous messages plus system/tool overhead `S`: `sum(S + k*T)` equals `O(N * S + N^2 * T)`.

**Q2. When is a token-budgeted window strictly better than a message-count window?**  
Whenever messages vary drastically in size — especially tool-calling agents where one JSON payload can be 1,500 tokens while a user reply is 6 tokens. A message count of `10` could blow past `num_ctx: 4096` and silently evict instructions.

**Q3. Why is rolling summary memory dangerous for financial or order-support agents?**  
Every summarization pass is lossy and probabilistic: the LLM can drop a digit, flip `"not eligible"` to `"eligible"`, or merge two order IDs. Store critical facts in deterministic Java tables and use summaries only for narrative preferences.

**Q4. Explain the orphan tool-call/tool-result bug and how to prevent it.**  
Slicing chat history strictly by message count can drop an `AssistantMessage(tool_calls)` while retaining its `ToolResponseMessage`. Strict LLM APIs return HTTP 400 and local models hallucinate. Fix: group `[Assistant(tool_calls), ToolResponse*]` into an atomic unit and evict the whole group together, plus strip stray leading tool messages.

**Q5. Why must `conversationId` never come directly from the LLM prompt or unverified JSON body?**  
An attacker can supply another user's `sessionId` (IDOR) to read or poison their conversation memory. Derive `tenantId` and `userId` from verified auth tokens server-side and build a validated composite key (`tenantId:userId:sessionId`).

**Q6. What schema gotcha exists when using Spring AI's `JdbcChatMemoryRepository` with composite tenant keys?**  
Spring AI's default DDL sizes `conversation_id` as `VARCHAR(36)` (UUID length). Composite keys exceed 36 characters and fail on insert unless you manage schema via Flyway/Liquibase with `VARCHAR(256)` and `initialize-schema: never`.

**Q7. How does LangChain4j persist polymorphic `ChatMessage` types (including tool calls) cleanly in JDBC or Redis?**  
Using `ChatMessageSerializer.messagesToJson(...)` and `ChatMessageDeserializer.messagesFromJson(...)`, which preserve `SYSTEM`, `USER`, `AI` (with `toolExecutionRequests`), and `TOOL_EXECUTION_RESULT` (with `id` and `toolName`) faithfully.

**Q8. Why did LangChain4j 1.x introduce `TokenCountEstimator` for `TokenWindowChatMemory`?**  
It decouples token estimation from legacy provider-specific `Tokenizer` naming so developers can plug in accurate model tokenizers or lightweight local estimators (for Ollama/GGUF) uniformly across `TokenWindowChatMemory`.

**Q9. How do you prevent lost updates when a user sends two concurrent requests for the same `sessionId`?**  
Guard the read-modify-write cycle with either a per-session Redis distributed lock (`SET NX PX`), optimistic locking (`version` column in Postgres), or an idempotency key rejecting duplicate in-flight turns.

**Q10. Redis vs PostgreSQL for chat memory — how would you architect a regulated enterprise app?**  
Use Redis (`EXPIRE` TTL) as the low-latency hot session store for active conversations, and write asynchronously or dual-write encrypted transcripts to PostgreSQL for compliance, auditing, and deletion workflows (GDPR right to erasure).

**Q11. Should you store `<think>` reasoning traces from `qwen3:4b` inside conversation memory?**  
**No.** Internal reasoning traces bloat history rapidly (often 3–5× larger than the final answer), waste `num_ctx`, and increase prompt-eval latency on every subsequent turn. Strip them before persistence or use non-thinking models for short support turns.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Rolling Summary Trigger Hook
Add a `ConversationSummarizer` component in `day08-spring-ai` that triggers when a conversation exceeds `16` stored messages: summarize evicted user/assistant prose (explicitly forbidding numeric/currency assertions without re-verification) into a single `SYSTEM` note tagged `[Conversation Summary — non-authoritative]`.
- **Acceptance Criteria:** Unit test with a stubbed summarizer confirms evicted non-numeric context is preserved while `maxMessages` stays bounded.

### Assignment 2 — Core *(45 min)*: Optimistic Locking & Versioned `JdbcChatMemoryStore`
Modify `day08-langchain4j`'s `JdbcChatMemoryStore` and `schema-lc4j-memory.sql` to add a `version BIGINT NOT NULL DEFAULT 0` column and detect concurrent writes (`UPDATE ... WHERE memory_id = ? AND version = ?`). Throw a retryable `OptimisticLockingFailureException` when `updated == 0` on an existing row.
- **Acceptance Criteria:** JUnit test simulating two threads reading version `0` confirms the first update succeeds and the second fails cleanly instead of silently overwriting Turn 1.

### Assignment 3 — Architect Stretch *(60 min)*: Two-Tier Redis + PostgreSQL Write-Through Memory
Implement `TieredChatMemoryStore` in `day08-langchain4j` that reads Redis first (cache hit `< 1 ms`), falls back to `JdbcChatMemoryStore` on cache miss (warming Redis with TTL), and writes both stores cleanly. Also add a GDPR `forgetUser(TenantPrincipal)` method that deletes all keys matching that user's prefix in both tiers.
- **Acceptance Criteria:** Offline test with mocked Redis + H2 JDBC proves cache-miss backfill, TTL refresh, and zero cross-tenant deletion when `forgetUser` runs.

### Self-Check Rubric
- [ ] I can calculate cumulative token replay cost over `N` turns.
- [ ] I ran `mvn test` in `code/day-08/` and verified all 6 test classes pass offline.
- [ ] I tested cross-tenant `sessionId` collision via `curl.exe` and confirmed empty history isolation.
- [ ] I can explain the orphan tool-call bug and point to the exact lines preventing it in `ToolSafeWindowChatMemory`.

---

## 9. Day 8 Cheat Sheet & What's Next

```text
Replay Cost:       N*S + T*N*(N+1)/2 (quadratic unless windowed!)
Key Isolation:     ALWAYS build <tenantId>:<userId>:<sessionId> server-side (never from prompt)
Spring AI 1.1.8:   MessageChatMemoryAdvisor + ChatMemory.CONVERSATION_ID + JdbcChatMemoryRepository
LangChain4j 1.25:  @MemoryId + TokenWindowChatMemory(maxTokens, TokenCountEstimator) + ChatMemoryStore
Schema Gotcha:     Widen SPRING_AI_CHAT_MEMORY.conversation_id from VARCHAR(36) to VARCHAR(256)
Orphan Tool Fix:   Group [Assistant(tool_calls), ToolResponse*] atomically before evicting
```

**Coming up on Day 9:** *Embeddings & Vector Similarity from First Principles — dense vectors, Ollama `nomic-embed-text` (768-dim via `/api/embed`), cosine similarity vs dot product vs L2 distance in exact Java, and embedding version drift.*
