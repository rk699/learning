# Day 33 — Multi-Agent Systems

| Attribute | Details |
| :--- | :--- |
| **Part** | Part III — Agentic AI Core |
| **Day** | Day 33 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | `SupervisorAgentService`, `ResearchSpecialistAgent`, `InventorySpecialistAgent`, per-role read-only `SpecialistToolRegistry`, isolated vs shared task state, and bounded delegation tests |
| **Navigation** | [← Day 32 — Reliability Patterns](./day-32-reliability-patterns.md) · [Index](../README.md) · [Day 34 — Agent Communication →](./day-34-agent-communication.md) |

---

## 1. Concept

### Simple English
A single "god agent" with 25 tools, giant prompts, and mixed policy + inventory + billing responsibilities gets confused easily, hallucinates tool choices, and widens your blast radius. A **Multi-Agent System** splits complex work across focused roles:

1. **Supervisor (`SupervisorAgentService`):** Understands the user's goal, decides which specialists to consult (within a strict `maxDelegations` budget), merges their structured outputs, and drafts the final answer.
2. **Specialists (`ResearchSpecialistAgent`, `InventorySpecialistAgent`):** Narrow, single-responsibility agents. Each specialist gets **only its own allowlisted read-only tools** and runs inside **isolated local state**.
3. **Handoff:** Passing a scoped subtask request (`SpecialistRequest`) to a specialist and receiving a structured result (`SpecialistResponse`) — never passing raw unrestricted execution control.
4. **Shared vs Isolated State:**
   - *Shared Task State (`SharedTaskState`):* Minimal explicit blackboard containing only `runId`, `goal`, `delegationCount`, and verified `facts` collected so far.
   - *Isolated Agent State (`IsolatedAgentState`):* Each specialist's own scratchpad, tool calls, and raw intermediate notes — **never dumped into the other specialist's prompt**!
5. **Coordination Cost:** Every extra agent adds LLM latency, tokens, failure modes, and debugging complexity. More agents != automatically smarter!

### Natural Hinglish
Ek junior mistake hoti hai: *"Bhai sab kuch multi-agent kar dete hain — cool lagega!"* **Mat karo!**
Agar ek simple `get_inventory_stock` query single prompt + 1 tool se 200 ms mein ho sakti hai, toh 3 agents ghoomane ka koi matlab nahi — latency 3x aur token bill 4x ho jaayega!

Multi-agent tab use karo jab:
- **Alag-alag security boundaries / tool permissions** chahiyein (jaise `ResearchSpecialistAgent` sirf `policy_search` aur `supplier_notes_search` padh sake, aur `InventorySpecialistAgent` sirf `inventory_lookup` aur `reorder_threshold_lookup` padh sake — **dono mein se koi bhi stock update na kar sake!**).
- Task genuinely **2+ independent domains** ko combine karta ho (e.g., *"Kya humare paas RICE-BASMATI-25KG ka stock hai, aur supplier return policy kya hai?"*).
- Supervisor ke paas **strict `maxDelegations` cap** ho taaki agents infinite ping-pong na khel sakein!

### Why & When to Use It (and When NOT to)
- **Use Supervisor + Specialists when:**
  - Domains require distinct tool allowlists, distinct prompt instructions, or parallelizable read-only research.
  - You want smaller, cleaner context windows per specialist (better accuracy on small models like `qwen3:4b`!).
- **Do NOT use Multi-Agent when:**
  - A deterministic Java `if/else` or single tool-calling agent already solves the task reliably and faster.
  - You have not yet bounded delegation count, latency budget, and per-specialist tool permissions.

---

## 2. Internals (Under the Hood)

1. **Role-Scoped Read-Only Tool Registry (`SpecialistToolRegistry`):**
   Stores a mapping from `AgentRole` to an immutable `Set<String>` of permitted read-only tool names:
   - `INVENTORY_SPECIALIST` → `inventory_lookup`, `reorder_threshold_lookup`
   - `RESEARCH_SPECIALIST` → `policy_search`, `supplier_notes_search`
   - `SUPERVISOR` → **zero direct data tools!** (It can only delegate to specialists, enforcing separation of duties.)
   - Any attempt by a specialist to call another specialist's tool — or a write tool like `update_inventory_stock` — throws `ToolAccessDeniedException`.
2. **Delegation Budget (`DelegationBudget`):**
   Tracks `delegationsUsed` against `maxDelegations` (default `3`). Before every specialist call, `SupervisorAgentService` consumes 1 unit. Exceeding the budget stops further delegation immediately and synthesizes from facts gathered so far.
3. **Isolated vs Shared State:**
   Each specialist creates its own `IsolatedAgentState` object containing `toolsInvoked` and `localNotes`. Only a clean, immutable `SpecialistResponse` summary (with `source`, `facts`, and `untrustedDataWarning`) is merged into `SharedTaskState`.
4. **Deterministic Synthesis Fallback:**
   `SupervisorAgentService` delegates final phrasing to a `SynthesisClient` (wrapping Ollama `qwen3:4b` or a stub). If synthesis fails/times out, Rule 9 applies: return a clean deterministic concatenation of verified specialist facts!

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    A["User Goal (e.g. Check rice stock & supplier return policy)"] --> B["SupervisorAgentService (SharedTaskState + DelegationBudget)"]
    B -->|"Delegation 1 of max 3"| C["InventorySpecialistAgent (IsolatedAgentState)"]
    B -->|"Delegation 2 of max 3"| D["ResearchSpecialistAgent (IsolatedAgentState)"]
    C --> E["SpecialistToolRegistry (Role: INVENTORY_SPECIALIST)"]
    D --> F["SpecialistToolRegistry (Role: RESEARCH_SPECIALIST)"]
    E -->|"Allowlisted Read-Only"| G["inventory_lookup / reorder_threshold_lookup"]
    F -->|"Allowlisted Read-Only"| H["policy_search / supplier_notes_search"]
    G --> I["SpecialistResponse (Verified Stock Facts)"]
    H --> J["SpecialistResponse (Policy Facts - Untrusted Flag)"]
    I --> K["Supervisor Merge & Synthesis (+ Fallback)"]
    J --> K
    K --> L["MultiAgentResponse (Answer, Delegations, Tool Trace)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
com.example.agentic
└── multiagent/                                   [NEW - Day 33]
    ├── AgentRole.java
    ├── ToolAccessDeniedException.java
    ├── ReadOnlySpecialistTool.java
    ├── SpecialistToolRegistry.java
    ├── SpecialistRequest.java
    ├── SpecialistResponse.java
    ├── IsolatedAgentState.java
    ├── SharedTaskState.java
    ├── DelegationBudget.java
    ├── InventorySpecialistAgent.java
    ├── ResearchSpecialistAgent.java
    ├── SupervisorSynthesisClient.java
    ├── SupervisorAgentService.java
    └── MultiAgentController.java
src/test/java/com/example/agentic/multiagent/     [NEW - Day 33]
└── MultiAgentSystemTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only Spring Boot `3.5.16` starters (`spring-boot-starter-web`, `spring-boot-starter-test`). No Spring AI or external multi-agent framework is used in Part III.

### `src/main/resources/application.yml`

```yaml
agentic:
  multiagent:
    max-delegations: 3
    max-tools-per-specialist: 2
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Roles, Exceptions & Contracts (`AgentRole.java`, `ToolAccessDeniedException.java`, `ReadOnlySpecialistTool.java`, `SpecialistRequest.java`, `SpecialistResponse.java`)

```java
package com.example.agentic.multiagent;

public enum AgentRole {
    SUPERVISOR,
    INVENTORY_SPECIALIST,
    RESEARCH_SPECIALIST
}
```

```java
package com.example.agentic.multiagent;

public class ToolAccessDeniedException extends RuntimeException {
    public ToolAccessDeniedException(String message) {
        super(message);
    }
}
```

```java
package com.example.agentic.multiagent;

public interface ReadOnlySpecialistTool {
    String name();

    String execute(String argument);
}
```

```java
package com.example.agentic.multiagent;

public record SpecialistRequest(
        String runId,
        String task,
        String targetArgument
) {
}
```

```java
package com.example.agentic.multiagent;

import java.util.List;

public record SpecialistResponse(
        AgentRole agentRole,
        boolean success,
        String summary,
        List<String> verifiedFacts,
        List<String> toolsInvoked,
        boolean containsUntrustedDocumentText
) {
    public SpecialistResponse {
        verifiedFacts = verifiedFacts == null ? List.of() : List.copyOf(verifiedFacts);
        toolsInvoked = toolsInvoked == null ? List.of() : List.copyOf(toolsInvoked);
    }
}
```

### 5.2 State & Budget Classes (`IsolatedAgentState.java`, `SharedTaskState.java`, `DelegationBudget.java`)

```java
package com.example.agentic.multiagent;

import java.util.ArrayList;
import java.util.List;

/**
 * Private scratchpad for a single specialist invocation.
 * Never shared directly with sibling agents.
 */
public class IsolatedAgentState {

    private final AgentRole owner;
    private final List<String> toolsInvoked = new ArrayList<>();
    private final List<String> localNotes = new ArrayList<>();

    public IsolatedAgentState(AgentRole owner) {
        this.owner = owner;
    }

    public AgentRole getOwner() {
        return owner;
    }

    public void recordTool(String toolName, String note) {
        toolsInvoked.add(toolName);
        localNotes.add(note);
    }

    public List<String> getToolsInvoked() {
        return List.copyOf(toolsInvoked);
    }

    public List<String> getLocalNotes() {
        return List.copyOf(localNotes);
    }
}
```

```java
package com.example.agentic.multiagent;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal blackboard owned by the Supervisor. Contains only verified structured
 * outputs from completed specialist handoffs.
 */
public class SharedTaskState {

    private final String runId;
    private final String goal;
    private final List<SpecialistResponse> completedResponses = new ArrayList<>();

    public SharedTaskState(String runId, String goal) {
        this.runId = runId;
        this.goal = goal;
    }

    public String getRunId() {
        return runId;
    }

    public String getGoal() {
        return goal;
    }

    public void addSpecialistResponse(SpecialistResponse response) {
        completedResponses.add(response);
    }

    public List<SpecialistResponse> getCompletedResponses() {
        return List.copyOf(completedResponses);
    }
}
```

```java
package com.example.agentic.multiagent;

public class DelegationBudget {

    private final int maxDelegations;
    private int used;

    public DelegationBudget(int maxDelegations) {
        if (maxDelegations <= 0) {
            throw new IllegalArgumentException("maxDelegations must be positive");
        }
        this.maxDelegations = maxDelegations;
    }

    public boolean tryConsume() {
        if (used >= maxDelegations) {
            return false;
        }
        used++;
        return true;
    }

    public int getUsed() {
        return used;
    }

    public int getMaxDelegations() {
        return maxDelegations;
    }
}
```

### 5.3 Per-Role Allowlisted Read-Only Tool Registry (`SpecialistToolRegistry.java`)

```java
package com.example.agentic.multiagent;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Component
public class SpecialistToolRegistry {

    private static final Map<AgentRole, Set<String>> ROLE_ALLOWLIST = Map.of(
            AgentRole.SUPERVISOR, Set.of(),
            AgentRole.INVENTORY_SPECIALIST, Set.of("inventory_lookup", "reorder_threshold_lookup"),
            AgentRole.RESEARCH_SPECIALIST, Set.of("policy_search", "supplier_notes_search")
    );

    private final Map<String, ReadOnlySpecialistTool> tools = new LinkedHashMap<>();

    public SpecialistToolRegistry() {
        register(new InventoryLookupTool());
        register(new ReorderThresholdLookupTool());
        register(new PolicySearchTool());
        register(new SupplierNotesSearchTool());
    }

    private void register(ReadOnlySpecialistTool tool) {
        tools.put(tool.name(), tool);
    }

    public String invoke(AgentRole callerRole, String toolName, String argument) {
        Set<String> allowed = ROLE_ALLOWLIST.getOrDefault(callerRole, Set.of());
        if (!allowed.contains(toolName)) {
            throw new ToolAccessDeniedException(
                    "Role " + callerRole + " is NOT permitted to invoke tool '" + toolName + "'."
            );
        }

        ReadOnlySpecialistTool tool = tools.get(toolName);
        if (tool == null) {
            throw new ToolAccessDeniedException("Unknown or unregistered tool: " + toolName);
        }
        return tool.execute(argument == null ? "" : argument.trim());
    }

    private static class InventoryLookupTool implements ReadOnlySpecialistTool {
        private static final Map<String, String> STOCK = Map.of(
                "RICE-BASMATI-25KG", "SKU=RICE-BASMATI-25KG available=42 reserved=8 warehouse=WH-DEL-1",
                "OIL-SUNFLOWER-15L", "SKU=OIL-SUNFLOWER-15L available=6 reserved=2 warehouse=WH-MUM-2",
                "SUGAR-WHITE-50KG", "SKU=SUGAR-WHITE-50KG available=110 reserved=10 warehouse=WH-DEL-1"
        );

        @Override
        public String name() {
            return "inventory_lookup";
        }

        @Override
        public String execute(String argument) {
            return STOCK.getOrDefault(argument.toUpperCase(), "SKU=" + argument + " status=NOT_FOUND");
        }
    }

    private static class ReorderThresholdLookupTool implements ReadOnlySpecialistTool {
        private static final Map<String, String> THRESHOLDS = Map.of(
                "RICE-BASMATI-25KG", "reorderLevel=15 leadTimeDays=3",
                "OIL-SUNFLOWER-15L", "reorderLevel=20 leadTimeDays=5",
                "SUGAR-WHITE-50KG", "reorderLevel=30 leadTimeDays=2"
        );

        @Override
        public String name() {
            return "reorder_threshold_lookup";
        }

        @Override
        public String execute(String argument) {
            return THRESHOLDS.getOrDefault(argument.toUpperCase(), "reorderLevel=UNKNOWN");
        }
    }

    private static class PolicySearchTool implements ReadOnlySpecialistTool {
        @Override
        public String name() {
            return "policy_search";
        }

        @Override
        public String execute(String argument) {
            String lower = argument.toLowerCase();
            if (lower.contains("return") || lower.contains("refund")) {
                return "Policy POL-RET-04: Sealed wholesale bags may be returned within 7 days with invoice copy.";
            }
            if (lower.contains("reorder") || lower.contains("restock")) {
                return "Policy POL-ORD-02: Restock requests require manager approval before issuing supplier PO.";
            }
            return "Policy POL-GEN-01: Standard wholesale terms apply; verify details with store manager.";
        }
    }

    private static class SupplierNotesSearchTool implements ReadOnlySpecialistTool {
        @Override
        public String name() {
            return "supplier_notes_search";
        }

        @Override
        public String execute(String argument) {
            if (argument.toUpperCase().contains("OIL")) {
                return "Supplier Note: Sunflower oil shipments from Pune depot take 5 business days.";
            }
            return "Supplier Note: Standard regional delivery takes 2-3 business days.";
        }
    }
}
```

### 5.4 Specialist Agents (`InventorySpecialistAgent.java`, `ResearchSpecialistAgent.java`)

```java
package com.example.agentic.multiagent;

import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class InventorySpecialistAgent {

    private final SpecialistToolRegistry toolRegistry;

    public InventorySpecialistAgent(SpecialistToolRegistry toolRegistry) {
        this.toolRegistry = toolRegistry;
    }

    public SpecialistResponse handle(SpecialistRequest request) {
        IsolatedAgentState state = new IsolatedAgentState(AgentRole.INVENTORY_SPECIALIST);
        String sku = request.targetArgument();

        String stockData = toolRegistry.invoke(AgentRole.INVENTORY_SPECIALIST, "inventory_lookup", sku);
        state.recordTool("inventory_lookup", stockData);

        String thresholdData = toolRegistry.invoke(AgentRole.INVENTORY_SPECIALIST, "reorder_threshold_lookup", sku);
        state.recordTool("reorder_threshold_lookup", thresholdData);

        String summary = "Authoritative inventory snapshot: " + stockData + "; " + thresholdData;
        return new SpecialistResponse(
                AgentRole.INVENTORY_SPECIALIST,
                true,
                summary,
                List.of(stockData, thresholdData),
                state.getToolsInvoked(),
                false
        );
    }

    public String attemptUnauthorizedTool(String toolName, String arg) {
        return toolRegistry.invoke(AgentRole.INVENTORY_SPECIALIST, toolName, arg);
    }
}
```

```java
package com.example.agentic.multiagent;

import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class ResearchSpecialistAgent {

    private final SpecialistToolRegistry toolRegistry;

    public ResearchSpecialistAgent(SpecialistToolRegistry toolRegistry) {
        this.toolRegistry = toolRegistry;
    }

    public SpecialistResponse handle(SpecialistRequest request) {
        IsolatedAgentState state = new IsolatedAgentState(AgentRole.RESEARCH_SPECIALIST);

        String policy = toolRegistry.invoke(AgentRole.RESEARCH_SPECIALIST, "policy_search", request.task());
        state.recordTool("policy_search", policy);

        String supplierNote = toolRegistry.invoke(
                AgentRole.RESEARCH_SPECIALIST,
                "supplier_notes_search",
                request.targetArgument()
        );
        state.recordTool("supplier_notes_search", supplierNote);

        String summary = policy + " | " + supplierNote;
        return new SpecialistResponse(
                AgentRole.RESEARCH_SPECIALIST,
                true,
                summary,
                List.of(policy, supplierNote),
                state.getToolsInvoked(),
                true
        );
    }

    public String attemptUnauthorizedTool(String toolName, String arg) {
        return toolRegistry.invoke(AgentRole.RESEARCH_SPECIALIST, toolName, arg);
    }
}
```

### 5.5 Supervisor Synthesis Client, Service & Controller (`SupervisorSynthesisClient.java`, `SupervisorAgentService.java`, `MultiAgentController.java`)

```java
package com.example.agentic.multiagent;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

public interface SupervisorSynthesisClient {
    String synthesize(String goal, List<SpecialistResponse> specialistResponses);
}

@Component
class DeterministicSynthesisClient implements SupervisorSynthesisClient {

    @Override
    public String synthesize(String goal, List<SpecialistResponse> specialistResponses) {
        if (specialistResponses.isEmpty()) {
            return "No specialist data was collected for goal: " + goal;
        }
        return specialistResponses.stream()
                .map(resp -> "[" + resp.agentRole() + "] " + resp.summary())
                .collect(Collectors.joining(" || "));
    }
}
```

```java
package com.example.agentic.multiagent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class SupervisorAgentService {

    private final InventorySpecialistAgent inventoryAgent;
    private final ResearchSpecialistAgent researchAgent;
    private final SupervisorSynthesisClient synthesisClient;
    private final int maxDelegations;

    public SupervisorAgentService(
            InventorySpecialistAgent inventoryAgent,
            ResearchSpecialistAgent researchAgent,
            SupervisorSynthesisClient synthesisClient,
            @Value("${agentic.multiagent.max-delegations:3}") int maxDelegations
    ) {
        this.inventoryAgent = inventoryAgent;
        this.researchAgent = researchAgent;
        this.synthesisClient = synthesisClient;
        this.maxDelegations = maxDelegations;
    }

    public MultiAgentResponse orchestrate(MultiAgentRequest request) {
        String runId = "ma-" + UUID.randomUUID().toString().substring(0, 10);
        SharedTaskState sharedState = new SharedTaskState(runId, request.goal());
        DelegationBudget budget = new DelegationBudget(maxDelegations);
        List<String> delegationTrace = new ArrayList<>();

        String lowerGoal = request.goal() == null ? "" : request.goal().toLowerCase(Locale.ROOT);
        boolean needsInventory = lowerGoal.contains("stock")
                || lowerGoal.contains("available")
                || lowerGoal.contains("reorder")
                || (request.sku() != null && !request.sku().isBlank());
        boolean needsResearch = lowerGoal.contains("policy")
                || lowerGoal.contains("return")
                || lowerGoal.contains("refund")
                || lowerGoal.contains("supplier")
                || lowerGoal.contains("restock");

        boolean budgetExhausted = false;

        if (needsInventory) {
            if (budget.tryConsume()) {
                SpecialistResponse invResp = inventoryAgent.handle(
                        new SpecialistRequest(runId, request.goal(), request.sku())
                );
                sharedState.addSpecialistResponse(invResp);
                delegationTrace.add("INVENTORY_SPECIALIST:" + String.join(",", invResp.toolsInvoked()));
            } else {
                budgetExhausted = true;
            }
        }

        if (needsResearch) {
            if (budget.tryConsume()) {
                SpecialistResponse resResp = researchAgent.handle(
                        new SpecialistRequest(runId, request.goal(), request.sku() == null ? "" : request.sku())
                );
                sharedState.addSpecialistResponse(resResp);
                delegationTrace.add("RESEARCH_SPECIALIST:" + String.join(",", resResp.toolsInvoked()));
            } else {
                budgetExhausted = true;
            }
        }

        String finalAnswer;
        boolean degradedFallback = false;
        try {
            finalAnswer = synthesisClient.synthesize(request.goal(), sharedState.getCompletedResponses());
        } catch (Exception ex) {
            degradedFallback = true;
            finalAnswer = fallbackSummary(sharedState.getCompletedResponses());
        }

        return new MultiAgentResponse(
                runId,
                finalAnswer,
                budget.getUsed(),
                budget.getMaxDelegations(),
                budgetExhausted,
                degradedFallback,
                delegationTrace,
                sharedState.getCompletedResponses()
        );
    }

    private String fallbackSummary(List<SpecialistResponse> responses) {
        if (responses.isEmpty()) {
            return "Unable to synthesize answer because synthesis service is unavailable and no facts were gathered.";
        }
        StringBuilder sb = new StringBuilder("Degraded summary (synthesis LLM unavailable): ");
        for (SpecialistResponse resp : responses) {
            sb.append(resp.agentRole()).append(" -> ").append(resp.summary()).append(". ");
        }
        return sb.toString().trim();
    }

    public record MultiAgentRequest(String goal, String sku) {
    }

    public record MultiAgentResponse(
            String runId,
            String finalAnswer,
            int delegationsUsed,
            int maxDelegations,
            boolean budgetExhausted,
            boolean degradedFallback,
            List<String> delegationTrace,
            List<SpecialistResponse> specialistResponses
    ) {
    }
}
```

```java
package com.example.agentic.multiagent;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/multiagent")
public class MultiAgentController {

    private final SupervisorAgentService supervisor;

    public MultiAgentController(SupervisorAgentService supervisor) {
        this.supervisor = supervisor;
    }

    @PostMapping("/ask")
    public SupervisorAgentService.MultiAgentResponse ask(
            @RequestBody SupervisorAgentService.MultiAgentRequest request
    ) {
        return supervisor.orchestrate(request);
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
REM Run multi-agent tests
mvn test -Dtest=MultiAgentSystemTest

REM Start app
mvn spring-boot:run

REM Query requiring BOTH inventory + research specialists
curl -s -X POST http://localhost:8080/api/v1/multiagent/ask ^
  -H "Content-Type: application/json" ^
  -d "{\"goal\":\"Check available stock and return policy for rice\",\"sku\":\"RICE-BASMATI-25KG\"}"
```

### PowerShell

```powershell
# Run multi-agent unit tests
mvn test -Dtest=MultiAgentSystemTest

# Call supervisor endpoint
curl.exe -s -X POST "http://localhost:8080/api/v1/multiagent/ask" `
  -H "Content-Type: application/json" `
  -d '{"goal":"Check restock policy and current stock","sku":"OIL-SUNFLOWER-15L"}'
```

---

## 7. Expected Output

```json
{
  "runId": "ma-3f8a12b4c9",
  "finalAnswer": "[INVENTORY_SPECIALIST] Authoritative inventory snapshot: SKU=RICE-BASMATI-25KG available=42 reserved=8 warehouse=WH-DEL-1; reorderLevel=15 leadTimeDays=3 || [RESEARCH_SPECIALIST] Policy POL-RET-04: Sealed wholesale bags may be returned within 7 days with invoice copy. | Supplier Note: Standard regional delivery takes 2-3 business days.",
  "delegationsUsed": 2,
  "maxDelegations": 3,
  "budgetExhausted": false,
  "degradedFallback": false,
  "delegationTrace": [
    "INVENTORY_SPECIALIST:inventory_lookup,reorder_threshold_lookup",
    "RESEARCH_SPECIALIST:policy_search,supplier_notes_search"
  ]
}
```

---

## 8. Tests

### `src/test/java/com/example/agentic/multiagent/MultiAgentSystemTest.java`

```java
package com.example.agentic.multiagent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiAgentSystemTest {

    @Test
    void supervisorCoordinatesInventoryAndResearchSpecialistsWithinBudget() {
        SpecialistToolRegistry registry = new SpecialistToolRegistry();
        InventorySpecialistAgent inventory = new InventorySpecialistAgent(registry);
        ResearchSpecialistAgent research = new ResearchSpecialistAgent(registry);
        SupervisorAgentService supervisor = new SupervisorAgentService(
                inventory, research, new DeterministicSynthesisClient(), 3
        );

        SupervisorAgentService.MultiAgentResponse response = supervisor.orchestrate(
                new SupervisorAgentService.MultiAgentRequest(
                        "Check stock and return policy for rice",
                        "RICE-BASMATI-25KG"
                )
        );

        assertEquals(2, response.delegationsUsed());
        assertFalse(response.budgetExhausted());
        assertFalse(response.degradedFallback());
        assertTrue(response.finalAnswer().contains("available=42"));
        assertTrue(response.finalAnswer().contains("POL-RET-04"));
        assertEquals(2, response.specialistResponses().size());
    }

    @Test
    void strictlyEnforcesPerSpecialistToolAllowlistsAndBlocksWriteTools() {
        SpecialistToolRegistry registry = new SpecialistToolRegistry();
        InventorySpecialistAgent inventory = new InventorySpecialistAgent(registry);
        ResearchSpecialistAgent research = new ResearchSpecialistAgent(registry);

        assertThrows(ToolAccessDeniedException.class,
                () -> inventory.attemptUnauthorizedTool("policy_search", "returns"));
        assertThrows(ToolAccessDeniedException.class,
                () -> research.attemptUnauthorizedTool("inventory_lookup", "RICE-BASMATI-25KG"));
        assertThrows(ToolAccessDeniedException.class,
                () -> inventory.attemptUnauthorizedTool("update_inventory_stock", "RICE-BASMATI-25KG"));
        assertThrows(ToolAccessDeniedException.class,
                () -> registry.invoke(AgentRole.SUPERVISOR, "inventory_lookup", "RICE-BASMATI-25KG"));
    }

    @Test
    void enforcesMaxDelegationBudget() {
        SpecialistToolRegistry registry = new SpecialistToolRegistry();
        SupervisorAgentService supervisor = new SupervisorAgentService(
                new InventorySpecialistAgent(registry),
                new ResearchSpecialistAgent(registry),
                new DeterministicSynthesisClient(),
                1
        );

        SupervisorAgentService.MultiAgentResponse response = supervisor.orchestrate(
                new SupervisorAgentService.MultiAgentRequest(
                        "Check stock and return policy",
                        "OIL-SUNFLOWER-15L"
                )
        );

        assertEquals(1, response.delegationsUsed());
        assertTrue(response.budgetExhausted());
        assertEquals(1, response.specialistResponses().size());
    }

    @Test
    void returnsDeterministicFallbackWhenSynthesisFails() {
        SpecialistToolRegistry registry = new SpecialistToolRegistry();
        SupervisorSynthesisClient failingClient = (String goal, List<SpecialistResponse> resps) -> {
            throw new RuntimeException("Ollama qwen3:4b timed out");
        };
        SupervisorAgentService supervisor = new SupervisorAgentService(
                new InventorySpecialistAgent(registry),
                new ResearchSpecialistAgent(registry),
                failingClient,
                3
        );

        SupervisorAgentService.MultiAgentResponse response = supervisor.orchestrate(
                new SupervisorAgentService.MultiAgentRequest("Check stock", "SUGAR-WHITE-50KG")
        );

        assertTrue(response.degradedFallback());
        assertTrue(response.finalAnswer().contains("Degraded summary"));
        assertTrue(response.finalAnswer().contains("available=110"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Both specialists end up calling all tools (zero privilege isolation).**
   - **Cause:** Sharing one flat `ToolRegistry.invoke(toolName)` method without passing `callerRole`.
   - **Fix:** Always require `AgentRole` (or signed service identity) in `SpecialistToolRegistry.invoke(...)`.
2. **Latency doubles unexpectedly for simple stock lookups.**
   - **Cause:** Supervisor unconditionally delegates to *every* specialist even when only inventory is needed.
   - **Fix:** Gate each delegation (`needsInventory`, `needsResearch`) and skip unnecessary specialists.
3. **Unbounded agent recursion eats CPU and tokens.**
   - **Cause:** Specialists allowed to call back into Supervisor or delegate without a shared `DelegationBudget`.
   - **Fix:** Enforce a hard `maxDelegations` cap and flat Supervisor → Specialist hierarchy (and add hop/visited tracking on Day 34!).
4. **Indirect prompt injection spreads across agents.**
   - **Cause:** Dumping raw `ResearchSpecialistAgent` documents directly into `InventorySpecialistAgent`'s context.
   - **Fix:** Keep `IsolatedAgentState` private and flag `containsUntrustedDocumentText=true` so the Supervisor treats research text strictly as passive data.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Day 33) | Production |
| :--- | :--- | :--- |
| **Execution** | Sequential Java calls in Supervisor | Parallel fan-out via bounded `ExecutorService` + per-specialist timeout |
| **Routing** | Keyword intent flags | Structured LLM router + schema validation + deterministic fast path |
| **Tool Backends** | In-memory stub maps | Real read-only DB replicas / RAG vector search with tenant scoping |
| **Observability** | `delegationTrace` list in JSON | Distributed trace spans per specialist + cost/token attribution per agent role |

**Tied to the 12 Engineering Rules:**
- **Rule 3:** Tool permissions live inside `SpecialistToolRegistry` per `AgentRole`.
- **Rule 6:** `DelegationBudget` bounds total specialist handoffs (`maxDelegations=3`).
- **Rule 7:** `ResearchSpecialistAgent` flags `containsUntrustedDocumentText=true`.
- **Rule 9:** Synthesis outage still returns structured specialist facts (`degradedFallback=true`).

---

## 11. Real-World Example

A wholesale buyer asks: *"Do we have 20 tins of sunflower oil in stock, and if some arrive damaged can I return them?"* The `SupervisorAgentService` sends the SKU check to `InventorySpecialistAgent` (returns exact `available=6`, `reorderLevel=20`, `leadTimeDays=5`) and sends the policy question to `ResearchSpecialistAgent` (returns `POL-RET-04: 7-day sealed return window`). Neither specialist can touch `update_inventory_stock` or see each other's raw scratchpads.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine
1. **10 min — Concept:** Compare single-agent vs Supervisor + Specialists + coordination cost.
2. **10 min — Architecture:** Distinguish `SharedTaskState` from `IsolatedAgentState`.
3. **40 min — Coding:** Build the `multiagent` package and role-scoped tool registry.
4. **15 min — Testing:** Run `MultiAgentSystemTest` verifying allowlists, budget cap, and fallback.
5. **10 min — Notes:** Record when you would *refuse* to use multi-agent for a feature.

### Assignment
- Add a 3rd specialist `PricingLookupSpecialistAgent` with its own single read-only tool `wholesale_tier_price_lookup`, and verify `InventorySpecialistAgent` cannot call it.
- Measure latency difference between 1 delegation vs 2 delegations using `System.nanoTime()`.

### Definition of Done
- [ ] `SupervisorAgentService`, `InventorySpecialistAgent`, and `ResearchSpecialistAgent` compile and pass tests.
- [ ] Each specialist can ONLY invoke its own allowlisted read-only tools.
- [ ] `SUPERVISOR` has zero direct data tools; `update_inventory_stock` is denied for all roles.
- [ ] `DelegationBudget` stops extra delegations cleanly when exhausted.
- [ ] Synthesis failure produces deterministic degraded fallback.

---

## 13. Interview Questions

1. **What is the biggest hidden cost of multi-agent architectures?**
   *Coordination cost: extra LLM round trips increase latency, multiply token spend, compound failure rates, and make debugging harder than a single well-prompted agent.*
2. **Why should specialists have isolated state instead of sharing the full conversation scratchpad?**
   *Isolation keeps specialist context windows small and focused (improving accuracy on smaller models like `qwen3:4b`), prevents noisy tool outputs from confusing other agents, and limits indirect prompt injection blast radius.*
3. **Why should the Supervisor have zero direct write tools?**
   *Separation of duties: the coordinator plans and merges outputs, specialists read bounded domain data, and writes stay behind dedicated backend authorization and human approval gates.*
4. **When would you choose a single agent over Supervisor + Specialists?**
   *Whenever one domain, a small toolset (<= 5 tools), and a single prompt achieve high eval scores within latency budgets.*
5. **How do you stop a Supervisor from delegating forever?**
   *Enforce a deterministic `DelegationBudget` (`maxDelegations`) in Java code, plus per-request deadlines and circular handoff detection (covered tomorrow in Day 34).*
