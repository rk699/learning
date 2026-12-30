# Day 34 — Agent Communication

| Attribute | Details |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 34 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Typed `AgentMessage` record, `SharedTaskEnvelope` (handoff ownership + `visitedAgents`), `AgentMessageValidator` (unknown recipient, deadline, payload size, `hopCount`, circular handoff), and `InMemoryAgentMessageBus` |
| **Navigation** | [← Day 33 — Multi-Agent Systems](./day-33-multi-agent-systems.md) · [Index](../README.md) · [Day 35 — Agent Mini-Project →](./day-35-agent-mini-project.md) |

---

## 1. Concept

### Simple English
Yesterday's Supervisor invoked Java methods directly on two specialist beans. As soon as agents run asynchronously, over Kafka (Part V), or across separate microservices, **free-form string messages between agents break fast**. Agents invent unknown recipient names, pass stale expired tasks, send giant 5 MB payloads, or bounce a task in an infinite ping-pong loop (`inventory-agent → research-agent → inventory-agent`).

Today you build a **strict, typed Agent Communication protocol** with four guarantees:
1. **Typed Message Contract:**
   `AgentMessage(String messageId, String correlationId, String sender, String receiver, String task, Instant deadline, int hopCount, String payload)`
2. **Explicit Shared Task State & Handoff Ownership (`SharedTaskEnvelope`):** At any moment, *exactly one* agent (`ownerAgent`) owns the task. Only the current owner may hand off ownership to the next agent.
3. **Loop Prevention (`hopCount`/`maxHops` + `visitedAgents`):** Every handoff increments `hopCount` and appends to `visitedAgents`. Any message exceeding `maxHops` or targeting an agent already in `visitedAgents` is rejected immediately!
4. **Defensive Validation (`AgentMessageValidator`):** Rejects blank fields, unknown senders/recipients, expired deadlines, oversized payloads, negative/excessive hop counts, circular handoffs, duplicate `messageId`s, and non-owner handoffs.

### Natural Hinglish
Agent-to-agent communication bilkul office file handoff jaisa hona chahiye:
- File pe likha ho: **Kaun bhej raha hai (`sender`), kisko bhej raha hai (`receiver`), kya kaam hai (`task`), deadline kab hai (`deadline`), kitne haath badal chuki hai (`hopCount`), aur `correlationId` kya hai.**
- Ek waqt pe file ka **sirf ek owner** hoga (`ownerAgent`). Do agents ek saath mutate nahi kar sakte!
- Agar file `A → B → A` ghoomne lage, toh `visitedAgents` list dekhte hi **turant reject**!
- Agar payload 4 KB se bada ho ya deadline nikal chuki ho, toh **message bus pe jaane se pehle hi block**!

### Why & When to Use It (and When NOT to)
- **Use typed message contracts when:**
  - Agents communicate via queues (Kafka/RabbitMQ), HTTP services, or stateful multi-hop workflows.
  - You need audit trails, replay protection, strict deadlines, and loop prevention.
- **Do NOT:**
  - Pass raw chat transcripts as unbounded strings between agents — enforce compact structured `payload` limits and strict `maxHops`.

---

## 2. Internals (Under the Hood)

1. **Why Validation Runs Outside the Record Compact Constructor:**
   In `AgentMessage`, we keep the record pure and immutable (only no-op construction) so callers/tests can construct *invalid* messages (expired `deadline`, unknown `receiver`, huge `payload`) and pass them into `AgentMessageValidator.validate(...)` to receive structured `ValidationResult(valid, errorCode, reason)` objects — great for HTTP `400` responses, dead-letter queues, and audit metrics!
2. **Injectable `java.time.Clock`:**
   `AgentMessageValidator` checks `deadline.isBefore(clock.instant())` using an injected `Clock` rather than hardcoded `Instant.now()`. That makes deadline-expiry tests 100% deterministic with zero `Thread.sleep(...)` flakiness!
3. **Byte-Accurate Payload Limit:**
   Validates `payload.getBytes(StandardCharsets.UTF_8).length <= maxPayloadBytes` (NOT `.length()`), because multi-byte UTF-8 Hindi/emoji text takes 3–4 bytes per character!
4. **Handoff Ownership & Duplicate Protection (`InMemoryAgentMessageBus`):**
   - Synchronized per `correlationId` envelope update: verifies `envelope.ownerAgent().equals(message.sender())`.
   - Tracks processed `messageId`s in a `Set<String>` (idempotent delivery — duplicate message deliveries are rejected as `DUPLICATE_MESSAGE_ID`).
   - On valid handoff: increments `hopCount` expectation, updates `ownerAgent = receiver`, appends `receiver` to `visitedAgents`, and stores an audit trail entry.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    A["Sender Agent (Must Match current ownerAgent)"] --> B["Typed AgentMessage (id, corrId, sender, receiver, task, deadline, hopCount, payload)"]
    B --> C["InMemoryAgentMessageBus"]
    C --> D["AgentMessageValidator"]
    D --> E{"Check: Fields, Known Agent, Deadline, Payload Bytes, maxHops, visitedAgents, Owner"}
    E -->|"INVALID"| F["Reject + Audit Dead-Letter List (HandoffOutcome: REJECTED)"]
    E -->|"VALID"| G["Update SharedTaskEnvelope (ownerAgent=receiver, visitedAgents+=receiver)"]
    G --> H["Deliver to Receiver Inbox (HandoffOutcome: DELIVERED)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
com.example.agentic
└── communication/                                [NEW - Day 34]
    ├── AgentMessage.java
    ├── SharedTaskEnvelope.java
    ├── ValidationResult.java
    ├── HandoffOutcome.java
    ├── AgentDirectory.java
    ├── AgentMessageValidator.java
    ├── InMemoryAgentMessageBus.java
    └── CommunicationController.java
src/test/java/com/example/agentic/communication/  [NEW - Day 34]
└── AgentCommunicationTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only Spring Boot `3.5.16` starters (`spring-boot-starter-web`, `spring-boot-starter-test`).

### `src/main/resources/application.yml`

```yaml
agentic:
  communication:
    max-hops: 4
    max-payload-bytes: 4096
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Typed Record & State Contracts (`AgentMessage.java`, `SharedTaskEnvelope.java`, `ValidationResult.java`, `HandoffOutcome.java`)

```java
package com.example.agentic.communication;

import java.time.Instant;

public record AgentMessage(
        String messageId,
        String correlationId,
        String sender,
        String receiver,
        String task,
        Instant deadline,
        int hopCount,
        String payload
) {
}
```

```java
package com.example.agentic.communication;

import java.time.Instant;
import java.util.List;

public record SharedTaskEnvelope(
        String correlationId,
        String ownerAgent,
        List<String> visitedAgents,
        String status,
        Instant updatedAt
) {
    public SharedTaskEnvelope {
        visitedAgents = visitedAgents == null ? List.of() : List.copyOf(visitedAgents);
    }
}
```

```java
package com.example.agentic.communication;

public record ValidationResult(
        boolean valid,
        String errorCode,
        String reason
) {
    public static ValidationResult ok() {
        return new ValidationResult(true, "OK", "Message validated successfully.");
    }

    public static ValidationResult fail(String errorCode, String reason) {
        return new ValidationResult(false, errorCode, reason);
    }
}
```

```java
package com.example.agentic.communication;

public record HandoffOutcome(
        boolean accepted,
        String messageId,
        String correlationId,
        String errorCode,
        String detail,
        SharedTaskEnvelope envelope
) {
}
```

### 5.2 Agent Directory & Validator (`AgentDirectory.java`, `AgentMessageValidator.java`)

```java
package com.example.agentic.communication;

import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class AgentDirectory {

    private static final Set<String> REGISTERED_AGENTS = Set.of(
            "supervisor",
            "inventory-agent",
            "research-agent",
            "approval-agent"
    );

    public boolean isKnownAgent(String agentId) {
        return agentId != null && REGISTERED_AGENTS.contains(agentId);
    }

    public Set<String> allAgents() {
        return REGISTERED_AGENTS;
    }
}
```

```java
package com.example.agentic.communication;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

@Component
public class AgentMessageValidator {

    private final AgentDirectory directory;
    private final int maxHops;
    private final int maxPayloadBytes;
    private final Clock clock;

    @Autowired
    public AgentMessageValidator(
            AgentDirectory directory,
            @Value("${agentic.communication.max-hops:4}") int maxHops,
            @Value("${agentic.communication.max-payload-bytes:4096}") int maxPayloadBytes
    ) {
        this(directory, maxHops, maxPayloadBytes, Clock.systemUTC());
    }

    public AgentMessageValidator(
            AgentDirectory directory,
            int maxHops,
            int maxPayloadBytes,
            Clock clock
    ) {
        this.directory = directory;
        this.maxHops = maxHops;
        this.maxPayloadBytes = maxPayloadBytes;
        this.clock = clock;
    }

    public ValidationResult validate(AgentMessage message, SharedTaskEnvelope currentEnvelope) {
        if (message == null) {
            return ValidationResult.fail("NULL_MESSAGE", "AgentMessage must not be null.");
        }
        if (isBlank(message.messageId()) || isBlank(message.correlationId()) || isBlank(message.task())) {
            return ValidationResult.fail("MISSING_REQUIRED_FIELD", "messageId, correlationId, and task are required.");
        }
        if (isBlank(message.sender()) || isBlank(message.receiver())) {
            return ValidationResult.fail("MISSING_PARTICIPANT", "sender and receiver are required.");
        }
        if (!directory.isKnownAgent(message.sender())) {
            return ValidationResult.fail("UNKNOWN_SENDER", "Unknown sender agent: " + message.sender());
        }
        if (!directory.isKnownAgent(message.receiver())) {
            return ValidationResult.fail("UNKNOWN_RECIPIENT", "Unknown recipient agent: " + message.receiver());
        }
        if (message.sender().equals(message.receiver())) {
            return ValidationResult.fail("SELF_HANDOFF", "Agent cannot hand off a task to itself.");
        }
        if (message.deadline() == null || !message.deadline().isAfter(clock.instant())) {
            return ValidationResult.fail("DEADLINE_EXPIRED", "Message deadline has already expired.");
        }
        if (message.hopCount() < 0 || message.hopCount() >= maxHops) {
            return ValidationResult.fail(
                    "MAX_HOPS_EXCEEDED",
                    "hopCount " + message.hopCount() + " must be in [0, " + (maxHops - 1) + "]."
            );
        }
        if (message.payload() == null) {
            return ValidationResult.fail("MISSING_PAYLOAD", "payload must not be null.");
        }
        int payloadBytes = message.payload().getBytes(StandardCharsets.UTF_8).length;
        if (payloadBytes > maxPayloadBytes) {
            return ValidationResult.fail(
                    "PAYLOAD_TOO_LARGE",
                    "Payload size " + payloadBytes + " bytes exceeds limit of " + maxPayloadBytes + " bytes."
            );
        }

        if (currentEnvelope != null) {
            if (!currentEnvelope.ownerAgent().equals(message.sender())) {
                return ValidationResult.fail(
                        "NOT_CURRENT_OWNER",
                        "Sender '" + message.sender() + "' cannot hand off task owned by '"
                                + currentEnvelope.ownerAgent() + "'."
                );
            }
            if (currentEnvelope.visitedAgents().contains(message.receiver())) {
                return ValidationResult.fail(
                        "CIRCULAR_HANDOFF",
                        "Circular handoff detected: receiver '" + message.receiver()
                                + "' already visited " + currentEnvelope.visitedAgents() + "."
                );
            }
        }

        return ValidationResult.ok();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
```

### 5.3 In-Memory Message Bus & Controller (`InMemoryAgentMessageBus.java`, `CommunicationController.java`)

```java
package com.example.agentic.communication;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class InMemoryAgentMessageBus {

    private final AgentMessageValidator validator;
    private final Map<String, SharedTaskEnvelope> envelopes = new ConcurrentHashMap<>();
    private final Set<String> processedMessageIds = ConcurrentHashMap.newKeySet();
    private final Map<String, List<AgentMessage>> inboxes = new ConcurrentHashMap<>();
    private final List<HandoffOutcome> rejectedAudit = new ArrayList<>();

    public InMemoryAgentMessageBus(AgentMessageValidator validator) {
        this.validator = validator;
    }

    public synchronized HandoffOutcome send(AgentMessage message) {
        if (message != null && message.messageId() != null && processedMessageIds.contains(message.messageId())) {
            HandoffOutcome dup = new HandoffOutcome(
                    false,
                    message.messageId(),
                    message.correlationId(),
                    "DUPLICATE_MESSAGE_ID",
                    "Message ID was already processed.",
                    envelopes.get(message.correlationId())
            );
            rejectedAudit.add(dup);
            return dup;
        }

        SharedTaskEnvelope currentEnvelope = message == null ? null : envelopes.get(message.correlationId());
        ValidationResult validation = validator.validate(message, currentEnvelope);
        if (!validation.valid()) {
            HandoffOutcome rejected = new HandoffOutcome(
                    false,
                    message == null ? null : message.messageId(),
                    message == null ? null : message.correlationId(),
                    validation.errorCode(),
                    validation.reason(),
                    currentEnvelope
            );
            rejectedAudit.add(rejected);
            return rejected;
        }

        List<String> updatedVisited = new ArrayList<>();
        if (currentEnvelope == null) {
            updatedVisited.add(message.sender());
        } else {
            updatedVisited.addAll(currentEnvelope.visitedAgents());
        }
        updatedVisited.add(message.receiver());

        SharedTaskEnvelope nextEnvelope = new SharedTaskEnvelope(
                message.correlationId(),
                message.receiver(),
                updatedVisited,
                "IN_PROGRESS",
                Instant.now()
        );

        envelopes.put(message.correlationId(), nextEnvelope);
        processedMessageIds.add(message.messageId());
        inboxes.computeIfAbsent(message.receiver(), key -> new ArrayList<>()).add(message);

        return new HandoffOutcome(
                true,
                message.messageId(),
                message.correlationId(),
                "OK",
                "Handoff accepted and delivered to " + message.receiver() + ".",
                nextEnvelope
        );
    }

    public synchronized List<AgentMessage> inboxFor(String agentId) {
        return List.copyOf(inboxes.getOrDefault(agentId, List.of()));
    }

    public synchronized List<HandoffOutcome> rejectedMessages() {
        return List.copyOf(rejectedAudit);
    }

    public SharedTaskEnvelope getEnvelope(String correlationId) {
        return envelopes.get(correlationId);
    }
}
```

```java
package com.example.agentic.communication;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/agent-comm")
public class CommunicationController {

    private final InMemoryAgentMessageBus messageBus;

    public CommunicationController(InMemoryAgentMessageBus messageBus) {
        this.messageBus = messageBus;
    }

    @PostMapping("/handoff")
    public ResponseEntity<HandoffOutcome> handoff(@RequestBody AgentMessage message) {
        HandoffOutcome outcome = messageBus.send(message);
        if (!outcome.accepted()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(outcome);
        }
        return ResponseEntity.ok(outcome);
    }

    @GetMapping("/inbox/{agentId}")
    public List<AgentMessage> inbox(@PathVariable String agentId) {
        return messageBus.inboxFor(agentId);
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
REM Run communication protocol tests
mvn test -Dtest=AgentCommunicationTest

REM Start app
mvn spring-boot:run

REM Valid handoff: supervisor -> inventory-agent
curl -i -X POST http://localhost:8080/api/v1/agent-comm/handoff ^
  -H "Content-Type: application/json" ^
  -d "{\"messageId\":\"msg-001\",\"correlationId\":\"corr-55\",\"sender\":\"supervisor\",\"receiver\":\"inventory-agent\",\"task\":\"check_stock\",\"deadline\":\"2099-01-01T00:00:00Z\",\"hopCount\":0,\"payload\":\"SKU=RICE-BASMATI-25KG\"}"

REM Circular handoff rejected: inventory-agent -> supervisor (already visited!)
curl -i -X POST http://localhost:8080/api/v1/agent-comm/handoff ^
  -H "Content-Type: application/json" ^
  -d "{\"messageId\":\"msg-002\",\"correlationId\":\"corr-55\",\"sender\":\"inventory-agent\",\"receiver\":\"supervisor\",\"task\":\"loop_back\",\"deadline\":\"2099-01-01T00:00:00Z\",\"hopCount\":1,\"payload\":\"loop\"}"
```

### PowerShell

```powershell
# Run communication test suite
mvn test -Dtest=AgentCommunicationTest

# Send unknown recipient message (rejected 400)
curl.exe -i -X POST "http://localhost:8080/api/v1/agent-comm/handoff" `
  -H "Content-Type: application/json" `
  -d '{"messageId":"msg-bad","correlationId":"corr-56","sender":"supervisor","receiver":"rogue-agent","task":"exfil","deadline":"2099-01-01T00:00:00Z","hopCount":0,"payload":"hi"}'
```

---

## 7. Expected Output

### Valid Handoff (`200 OK`)
```json
{
  "accepted": true,
  "messageId": "msg-001",
  "correlationId": "corr-55",
  "errorCode": "OK",
  "detail": "Handoff accepted and delivered to inventory-agent.",
  "envelope": {
    "correlationId": "corr-55",
    "ownerAgent": "inventory-agent",
    "visitedAgents": ["supervisor", "inventory-agent"],
    "status": "IN_PROGRESS",
    "updatedAt": "2026-01-19T09:10:00.123Z"
  }
}
```

### Circular Handoff Rejected (`400 Bad Request`)
```json
{
  "accepted": false,
  "messageId": "msg-002",
  "correlationId": "corr-55",
  "errorCode": "CIRCULAR_HANDOFF",
  "detail": "Circular handoff detected: receiver 'supervisor' already visited [supervisor, inventory-agent].",
  "envelope": {
    "correlationId": "corr-55",
    "ownerAgent": "inventory-agent",
    "visitedAgents": ["supervisor", "inventory-agent"],
    "status": "IN_PROGRESS",
    "updatedAt": "2026-01-19T09:10:00.123Z"
  }
}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/communication/AgentCommunicationTest.java`

```java
package com.example.agentic.communication;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentCommunicationTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-01-19T10:00:00Z");
    private InMemoryAgentMessageBus bus;

    @BeforeEach
    void setUp() {
        AgentDirectory directory = new AgentDirectory();
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        AgentMessageValidator validator = new AgentMessageValidator(directory, 3, 256, fixedClock);
        bus = new InMemoryAgentMessageBus(validator);
    }

    @Test
    void allowsValidMultiHopHandoffAndTracksOwnership() {
        HandoffOutcome hop1 = bus.send(new AgentMessage(
                "m1", "c1", "supervisor", "inventory-agent", "lookup_stock",
                FIXED_NOW.plusSeconds(60), 0, "SKU=RICE-BASMATI-25KG"
        ));
        assertTrue(hop1.accepted());
        assertEquals("inventory-agent", hop1.envelope().ownerAgent());

        HandoffOutcome hop2 = bus.send(new AgentMessage(
                "m2", "c1", "inventory-agent", "research-agent", "check_policy",
                FIXED_NOW.plusSeconds(60), 1, "available=42"
        ));
        assertTrue(hop2.accepted());
        assertEquals("research-agent", hop2.envelope().ownerAgent());
        assertEquals(3, hop2.envelope().visitedAgents().size());
        assertEquals(1, bus.inboxFor("research-agent").size());
    }

    @Test
    void rejectsUnknownRecipient() {
        HandoffOutcome outcome = bus.send(new AgentMessage(
                "m-unk", "c-unk", "supervisor", "unknown-bot", "steal_data",
                FIXED_NOW.plusSeconds(60), 0, "payload"
        ));
        assertFalse(outcome.accepted());
        assertEquals("UNKNOWN_RECIPIENT", outcome.errorCode());
    }

    @Test
    void rejectsExpiredDeadline() {
        HandoffOutcome outcome = bus.send(new AgentMessage(
                "m-exp", "c-exp", "supervisor", "inventory-agent", "lookup_stock",
                FIXED_NOW.minusSeconds(1), 0, "SKU=OIL-SUNFLOWER-15L"
        ));
        assertFalse(outcome.accepted());
        assertEquals("DEADLINE_EXPIRED", outcome.errorCode());
    }

    @Test
    void rejectsOversizedPayloadIncludingUtf8Bytes() {
        String largePayload = "a".repeat(300);
        HandoffOutcome outcome = bus.send(new AgentMessage(
                "m-big", "c-big", "supervisor", "inventory-agent", "lookup_stock",
                FIXED_NOW.plusSeconds(60), 0, largePayload
        ));
        assertFalse(outcome.accepted());
        assertEquals("PAYLOAD_TOO_LARGE", outcome.errorCode());
    }

    @Test
    void rejectsCircularHandoffAndMaxHopsExceeded() {
        bus.send(new AgentMessage(
                "m-loop-1", "c-loop", "supervisor", "inventory-agent", "lookup",
                FIXED_NOW.plusSeconds(60), 0, "step1"
        ));

        HandoffOutcome circular = bus.send(new AgentMessage(
                "m-loop-2", "c-loop", "inventory-agent", "supervisor", "bounce_back",
                FIXED_NOW.plusSeconds(60), 1, "loop"
        ));
        assertFalse(circular.accepted());
        assertEquals("CIRCULAR_HANDOFF", circular.errorCode());

        HandoffOutcome maxHops = bus.send(new AgentMessage(
                "m-hop", "c-hop", "supervisor", "inventory-agent", "lookup",
                FIXED_NOW.plusSeconds(60), 3, "too-many-hops"
        ));
        assertFalse(maxHops.accepted());
        assertEquals("MAX_HOPS_EXCEEDED", maxHops.errorCode());
    }

    @Test
    void rejectsNonOwnerHandoffAndDuplicateMessageId() {
        bus.send(new AgentMessage(
                "m-own-1", "c-own", "supervisor", "inventory-agent", "lookup",
                FIXED_NOW.plusSeconds(60), 0, "ok"
        ));

        HandoffOutcome nonOwner = bus.send(new AgentMessage(
                "m-own-2", "c-own", "research-agent", "approval-agent", "hijack",
                FIXED_NOW.plusSeconds(60), 1, "bad"
        ));
        assertFalse(nonOwner.accepted());
        assertEquals("NOT_CURRENT_OWNER", nonOwner.errorCode());

        HandoffOutcome duplicate = bus.send(new AgentMessage(
                "m-own-1", "c-own", "inventory-agent", "research-agent", "dup",
                FIXED_NOW.plusSeconds(60), 1, "dup"
        ));
        assertFalse(duplicate.accepted());
        assertEquals("DUPLICATE_MESSAGE_ID", duplicate.errorCode());
    }
}
```

---

## 9. Common Errors & Debugging

1. **Multi-byte UTF-8 payload sneaks past character length checks.**
   - **Fix:** Check `payload.getBytes(StandardCharsets.UTF_8).length`, not `payload.length()`.
2. **Deadlines pass on one machine and fail on another.**
   - **Fix:** Always transmit `Instant` in UTC ISO-8601 (`2026-01-19T10:00:00Z`) and inject `Clock.systemUTC()` / `Clock.fixed(...)` into validators.
3. **Two agents act on the same task simultaneously causing race conditions.**
   - **Fix:** Enforce single-writer `ownerAgent` checks inside `SharedTaskEnvelope` before accepting a handoff (use optimistic locking `@Version` column in DB/Postgres in production!).
4. **Infinite loop across 3 agents (`A → B → C → A`) despite checking only `sender != receiver`.**
   - **Fix:** Track the full `visitedAgents` list on `SharedTaskEnvelope` AND enforce `hopCount < maxHops`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Day 34) | Production |
| :--- | :--- | :--- |
| **Transport** | `InMemoryAgentMessageBus` | Apache Kafka topics (Day 49) with dead-letter topic (DLT) for rejected messages |
| **State Store** | `ConcurrentHashMap` | PostgreSQL table with `@Version` optimistic locking on `ownerAgent` |
| **Dedup Store** | Unbounded `Set<String>` | Redis TTL cache (Day 48) or unique DB table for `messageId` |
| **Payload Validation** | Byte limit + blank checks | JSON Schema validation + Day 30 `PromptGuardrail` scanning payloads as untrusted |

**Tied to the 12 Engineering Rules:**
- **Rule 2:** Every inter-agent message is validated by `AgentMessageValidator`.
- **Rule 4:** Duplicate `messageId` delivery is safely rejected.
- **Rule 6:** Hard `maxHops`, `deadline`, and `maxPayloadBytes` stop infinite loops and oversized traffic.
- **Rule 7:** Even messages from another agent should be treated as untrusted payload data at the receiver boundary.

---

## 11. Real-World Example

When the wholesale store's `supervisor` hands off a low-stock investigation to `inventory-agent`, the message includes a 60-second UTC deadline and `hopCount=0`. Suppose a buggy prompt tells `inventory-agent` to bounce the question back to `supervisor`, or a hallucinated receiver name `"billing-delete-bot"` slips in. `AgentMessageValidator` immediately rejects both with `CIRCULAR_HANDOFF` and `UNKNOWN_RECIPIENT`, keeping the task clean and logging the rejection in the audit trail.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Study the 8 fields of `AgentMessage` and why each matters.
2. **10 min — Architecture:** Walk through `ownerAgent` + `visitedAgents` state transitions.
3. **40 min — Coding:** Implement the `communication` package.
4. **15 min — Testing:** Run `AgentCommunicationTest` (all 6 scenarios!).
5. **10 min — Notes:** Write down how you would map `AgentMessage` onto a Kafka partition key (`correlationId`).

### Assignment
- Add a check ensuring `message.hopCount()` strictly equals `currentEnvelope.visitedAgents().size() - 1` so a rogue sender cannot spoof `hopCount = 0` mid-workflow!
- Add a UTF-8 Hindi payload test verifying byte-length enforcement triggers properly.

### Definition of Done
- [ ] `AgentMessage` record matches the exact 8-field contract.
- [ ] `AgentMessageValidator` rejects unknown recipients, expired deadlines, oversized payloads, max hops, circular handoffs, and non-owner handoffs.
- [ ] `InMemoryAgentMessageBus` updates `ownerAgent`, `visitedAgents`, and blocks duplicate `messageId`s.
- [ ] All tests in `AgentCommunicationTest` pass deterministically using fixed `Clock`.

---

## 13. Interview Questions

1. **Why isn't checking `sender != receiver` enough to stop agent loops?**
   *It blocks `A → A`, not `A → B → A` or `A → B → C → A`. You need both `visitedAgents` history and a bounded `hopCount < maxHops` limit.*
2. **Why carry a UTC `deadline` inside every `AgentMessage`?**
   *If a message sits in a queue during a spike and arrives 5 minutes late, the receiving agent must drop stale work instead of burning LLM tokens or acting on outdated stock facts.*
3. **What problem does `ownerAgent` solve in `SharedTaskEnvelope`?**
   *Single-owner handoff prevents split-brain execution where two agents simultaneously pursue conflicting actions for the same `correlationId`.*
4. **Why test `AgentMessageValidator` with an injected `java.time.Clock` instead of `Thread.sleep()`?**
   *Injected `Clock.fixed(...)` makes deadline boundary tests instantaneous and 100% deterministic with zero timing flakiness.*
5. **If you move `InMemoryAgentMessageBus` to Kafka, what should the partition key be?**
   *`correlationId`, so all handoffs for the same task stay ordered inside a single partition.*
