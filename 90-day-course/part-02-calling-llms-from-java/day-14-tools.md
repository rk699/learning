# Day 14 — Tools (Typed Contracts, Validation & Registry)

| Field | Details |
| :--- | :--- |
| **Part** | Part II — Calling LLMs from Java (Days 8–21) |
| **Day** | Day 14 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven \| JPA + H2 \| Jackson + Jakarta Validation` |
| **Deliverable** | `AgentTool<I, O>` interface, two read-only H2-backed tools (`ProductLookupTool`, `InventoryLookupTool`), allowlisted `ToolRegistry`, and `GET /api/tools` + `POST /api/tools/{toolName}/execute` |
| **Navigation** | [← Day 13: Resilience](./day-13-resilience.md) · [Course Index](../README.md) · [Day 15: Tool Orchestration →](./day-15-tool-orchestration.md) |

---

## 1. Concept (Simple English + Hinglish)

An LLM is brilliant at understanding language, **terrible** at knowing live business facts. It cannot know whether `SKU-1001` (Basmati Rice 25kg) currently has 42 bags or 0 bags in Mumbai warehouse `WH-MUM`!

**Tools** solve this gap by giving the AI controlled, deterministic Java capabilities:
1. **Tool schema:** Backend advertises available tool names, descriptions, and strict JSON input schemas.
2. **Selection:** The model *suggests* a tool call (e.g., `{"tool": "inventory_lookup", "arguments": {"sku": "SKU-1001", "warehouseCode": "WH-MUM"}}`).
3. **Authorization & validation:** **Your Java backend** checks whether the tool exists, whether it is authorized, deserializes strictly, and validates every argument as untrusted input!
4. **Execution:** Deterministic Java code queries the database (single source of truth!).
5. **Result handoff:** Backend hands the exact JSON result back to the LLM to phrase a clear answer (we wire the full multi-step orchestration loop tomorrow on Day 15!).

**Hinglish mein samjho:**
Aaj hum **real Agentic AI ki neev** rakh rahe hain! Model sirf *suggest* kar sakta hai ki *"mujhe `inventory_lookup` chalana hai"* — execute karne ka power **100% backend Java code ke paas** rehta hai. Agar model ne galti ya prompt injection ki wajah se unknown tool maang liya ya invalid SKU/warehouse bhej diya, toh `ToolRegistry` use turant block kar dega!

### When to expose a tool
- Live authoritative data (product prices, inventory counts, invoice statuses, order history).
- Deterministic calculations or actions (tax calc, lookup, approved read-only queries).

### When NOT to expose a tool directly
- **Never expose raw SQL execution, shell commands, or arbitrary HTTP URL fetching** to an LLM.
- **Never expose destructive write tools** (`delete_invoice`, `issue_refund`) without authorization checks, idempotency keys, and human approval (Rules 3, 4, 5).

---

## 2. Internals (Under the Hood)

### Clean Interface Design: Exact `AgentTool<I, O>` Contract

```java
public interface AgentTool<I, O> {
    String name();
    O execute(I input);
}
```

Why keep `AgentTool<I, O>` minimal with just `name()` and `execute(I input)`?
- Simple, cohesive, trivial to unit test and implement.
- Schema metadata (`description`, `inputType`, `inputSchemaJson`, `readOnly`) lives cleanly alongside it inside `ToolDescriptor` inside `ToolRegistry` — separating runtime execution from discovery/prompt advertisement!

### Defense-in-Depth Inside `ToolRegistry`
Every call entering `ToolRegistry.executeJson(toolName, rawArguments)` passes **5 security & correctness gates**:
1. **Tool allowlist lookup:** Reject unknown `toolName` (`ToolNotFoundException` → `404`).
2. **Authorization policy gate:** Check allowed execution policy (today: only `readOnly == true` tools are allowed on the automated tool gate — `ToolAuthorizationException` → `403`!).
3. **Strict JSON deserialization:** Uses `objectMapper.copy().enable(FAIL_ON_UNKNOWN_PROPERTIES).enable(FAIL_ON_NULL_FOR_PRIMITIVES)` — extra injected fields like `"isAdmin": true` fail immediately!
4. **Jakarta Bean Validation:** Runs `Validator.validate(typedInput)` (regex `^SKU-[0-9]{4}$`, `@NotBlank`, etc.).
5. **Domain validation inside the tool itself:** Even if a developer calls `inventoryLookupTool.execute(input)` directly in Java (bypassing `ToolRegistry`), the tool still checks null/validation and enforces the `WH-MUM` / `WH-DEL` / `WH-BLR` warehouse allowlist!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Model["LLM / Client"] -->|"POST /api/tools/{toolName}/execute"| Controller["ToolController"]
    Controller -->|"executeJson(name, rawArgs)"| Registry["ToolRegistry"]
    Registry -->|"1. exists? 2. authorized?"| Policy["Allowlist + Read-Only Policy"]
    Policy -->|"3. strict Jackson + 4. Validator"| ProductTool["ProductLookupTool (AgentTool)"]
    Policy -->|"3. strict Jackson + 4. Validator"| InvTool["InventoryLookupTool (AgentTool)"]
    ProductTool -->|"JPA query"| DB[("H2 Catalog & Inventory")]
    InvTool -->|"JPA query"| DB
    DB -->|"deterministic record"| Registry
    Registry -->|"ToolExecutionResult JSON"| Controller
    Controller -.->|"handoff to LLM (Day 15)"| Next["Final Answer Generation"]
```

### Cumulative Package Tree Diff (from Day 13)

```text
com.example.agentic
├── api/
│   ├── GlobalExceptionHandler.java                 [UPDATED: 400/403/404 tool handlers]
│   ├── ToolController.java                         [NEW]
│   └── dto/
│       └── ToolExecutionResponse.java              [NEW]
├── application/
│   └── tool/
│       ├── AgentTool.java                          [NEW]
│       ├── InventoryLookupInput.java               [NEW]
│       ├── InventoryLookupOutput.java              [NEW]
│       ├── InventoryLookupTool.java                [NEW]
│       ├── ProductLookupInput.java                 [NEW]
│       ├── ProductLookupOutput.java                [NEW]
│       ├── ProductLookupTool.java                  [NEW]
│       ├── RegisteredTool.java                     [NEW]
│       ├── ToolAuthorizationException.java         [NEW]
│       ├── ToolDescriptor.java                     [NEW]
│       ├── ToolNotFoundException.java              [NEW]
│       ├── ToolRegistry.java                       [NEW]
│       └── ToolValidationException.java            [NEW]
├── config/
│   └── CatalogDataInitializer.java                 [NEW: deterministic seed data]
├── domain/
│   ├── InventoryEntity.java                        [NEW]
│   └── ProductEntity.java                          [NEW]
└── infrastructure/
    └── persistence/
        ├── InventoryRepository.java                [NEW]
        └── ProductRepository.java                  [NEW]
```

---

## 4. Dependencies & Configuration

### `pom.xml`
No new dependencies needed! Reuses `spring-boot-starter-data-jpa`, `h2`, `spring-boot-starter-validation`, and Jackson already present from Days 8–13.

### `src/main/resources/application.yml`
No new YAML keys needed. H2 runs cleanly with `ddl-auto: update` and `open-in-view: false`.

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Domain & Persistence Layer

#### 1. `src/main/java/com/example/agentic/domain/ProductEntity.java`

```java
package com.example.agentic.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

@Entity
@Table(name = "products")
public class ProductEntity {

    @Id
    @Column(length = 16)
    private String sku;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 60)
    private String category;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    @Column(nullable = false, length = 30)
    private String unit;

    protected ProductEntity() {
        // Required by JPA
    }

    public ProductEntity(String sku, String name, String category, BigDecimal unitPrice, String unit) {
        this.sku = sku;
        this.name = name;
        this.category = category;
        this.unitPrice = unitPrice;
        this.unit = unit;
    }

    public String getSku() {
        return sku;
    }

    public String getName() {
        return name;
    }

    public String getCategory() {
        return category;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public String getUnit() {
        return unit;
    }
}
```

#### 2. `src/main/java/com/example/agentic/domain/InventoryEntity.java`

```java
package com.example.agentic.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(
        name = "inventory",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_inventory_sku_wh", columnNames = {"sku", "warehouse_code"})
        }
)
public class InventoryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 16)
    private String sku;

    @Column(name = "warehouse_code", nullable = false, length = 16)
    private String warehouseCode;

    @Column(nullable = false)
    private int availableQuantity;

    @Column(nullable = false)
    private int reservedQuantity;

    protected InventoryEntity() {
        // Required by JPA
    }

    public InventoryEntity(String sku, String warehouseCode, int availableQuantity, int reservedQuantity) {
        this.sku = sku;
        this.warehouseCode = warehouseCode;
        this.availableQuantity = availableQuantity;
        this.reservedQuantity = reservedQuantity;
    }

    public Long getId() {
        return id;
    }

    public String getSku() {
        return sku;
    }

    public String getWarehouseCode() {
        return warehouseCode;
    }

    public int getAvailableQuantity() {
        return availableQuantity;
    }

    public int getReservedQuantity() {
        return reservedQuantity;
    }
}
```

#### 3. `src/main/java/com/example/agentic/infrastructure/persistence/ProductRepository.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.ProductEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProductRepository extends JpaRepository<ProductEntity, String> {
}
```

#### 4. `src/main/java/com/example/agentic/infrastructure/persistence/InventoryRepository.java`

```java
package com.example.agentic.infrastructure.persistence;

import com.example.agentic.domain.InventoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface InventoryRepository extends JpaRepository<InventoryEntity, Long> {

    Optional<InventoryEntity> findBySkuAndWarehouseCode(String sku, String warehouseCode);
}
```

#### 5. `src/main/java/com/example/agentic/config/CatalogDataInitializer.java`

```java
package com.example.agentic.config;

import com.example.agentic.domain.InventoryEntity;
import com.example.agentic.domain.ProductEntity;
import com.example.agentic.infrastructure.persistence.InventoryRepository;
import com.example.agentic.infrastructure.persistence.ProductRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

@Component
public class CatalogDataInitializer implements ApplicationRunner {

    private final ProductRepository productRepository;
    private final InventoryRepository inventoryRepository;

    public CatalogDataInitializer(
            ProductRepository productRepository,
            InventoryRepository inventoryRepository
    ) {
        this.productRepository = productRepository;
        this.inventoryRepository = inventoryRepository;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (productRepository.count() == 0) {
            productRepository.saveAll(List.of(
                    new ProductEntity("SKU-1001", "Basmati Rice 25kg", "Grains", new BigDecimal("2150.00"), "BAG"),
                    new ProductEntity("SKU-1002", "Sunflower Oil 15L", "Oils", new BigDecimal("1720.50"), "TIN"),
                    new ProductEntity("SKU-1003", "Toor Dal 30kg", "Pulses", new BigDecimal("3480.00"), "BAG"),
                    new ProductEntity("SKU-1004", "Sugar 50kg", "Sweeteners", new BigDecimal("1960.00"), "BAG"),
                    new ProductEntity("SKU-1005", "Wheat Flour 10kg", "Flours", new BigDecimal("420.00"), "PACK")
            ));
        }
        if (inventoryRepository.count() == 0) {
            inventoryRepository.saveAll(List.of(
                    new InventoryEntity("SKU-1001", "WH-MUM", 42, 8),
                    new InventoryEntity("SKU-1001", "WH-DEL", 15, 5),
                    new InventoryEntity("SKU-1002", "WH-MUM", 0, 10),
                    new InventoryEntity("SKU-1002", "WH-BLR", 28, 4),
                    new InventoryEntity("SKU-1003", "WH-DEL", 64, 12)
            ));
        }
    }
}
```

### Tool Contract, Exceptions & Two Read-Only Tools

#### 6. `src/main/java/com/example/agentic/application/tool/AgentTool.java`

```java
package com.example.agentic.application.tool;

public interface AgentTool<I, O> {

    String name();

    O execute(I input);
}
```

#### 7. Tool Exceptions (`src/main/java/com/example/agentic/application/tool/`)

`ToolNotFoundException.java`:
```java
package com.example.agentic.application.tool;

public class ToolNotFoundException extends RuntimeException {
    public ToolNotFoundException(String message) {
        super(message);
    }
}
```

`ToolAuthorizationException.java`:
```java
package com.example.agentic.application.tool;

public class ToolAuthorizationException extends RuntimeException {
    public ToolAuthorizationException(String message) {
        super(message);
    }
}
```

`ToolValidationException.java`:
```java
package com.example.agentic.application.tool;

public class ToolValidationException extends RuntimeException {
    public ToolValidationException(String message) {
        super(message);
    }

    public ToolValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

#### 8. `src/main/java/com/example/agentic/application/tool/ToolDescriptor.java`

```java
package com.example.agentic.application.tool;

public record ToolDescriptor(
        String name,
        String description,
        Class<?> inputType,
        String inputSchemaJson,
        boolean readOnly
) {
}
```

#### 9. `src/main/java/com/example/agentic/application/tool/RegisteredTool.java`

```java
package com.example.agentic.application.tool;

public record RegisteredTool<I, O>(
        ToolDescriptor descriptor,
        AgentTool<I, O> tool
) {
}
```

#### 10. `ProductLookupInput.java`, `ProductLookupOutput.java`, `ProductLookupTool.java`

`ProductLookupInput.java`:
```java
package com.example.agentic.application.tool;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record ProductLookupInput(
        @NotBlank(message = "sku must not be blank")
        @Pattern(regexp = "^SKU-[0-9]{4}$", message = "sku must match format SKU-0000")
        String sku
) {
}
```

`ProductLookupOutput.java`:
```java
package com.example.agentic.application.tool;

import java.math.BigDecimal;

public record ProductLookupOutput(
        boolean found,
        String sku,
        String name,
        String category,
        BigDecimal unitPrice,
        String unit
) {
}
```

`ProductLookupTool.java`:
```java
package com.example.agentic.application.tool;

import com.example.agentic.infrastructure.persistence.ProductRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

@Component
public class ProductLookupTool implements AgentTool<ProductLookupInput, ProductLookupOutput> {

    public static final String TOOL_NAME = "product_lookup";

    private final ProductRepository productRepository;
    private final Validator validator;

    public ProductLookupTool(ProductRepository productRepository, Validator validator) {
        this.productRepository = productRepository;
        this.validator = validator;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public ProductLookupOutput execute(ProductLookupInput input) {
        validate(input);
        String normalizedSku = input.sku().trim().toUpperCase();

        return productRepository.findById(normalizedSku)
                .map(product -> new ProductLookupOutput(
                        true,
                        product.getSku(),
                        product.getName(),
                        product.getCategory(),
                        product.getUnitPrice(),
                        product.getUnit()
                ))
                .orElseGet(() -> new ProductLookupOutput(false, normalizedSku, null, null, null, null));
    }

    private void validate(ProductLookupInput input) {
        if (input == null) {
            throw new ToolValidationException("product_lookup input must not be null");
        }
        Set<ConstraintViolation<ProductLookupInput>> violations = validator.validate(input);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new ToolValidationException("Invalid product_lookup arguments: " + message);
        }
    }
}
```

#### 11. `InventoryLookupInput.java`, `InventoryLookupOutput.java`, `InventoryLookupTool.java`

`InventoryLookupInput.java`:
```java
package com.example.agentic.application.tool;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record InventoryLookupInput(
        @NotBlank(message = "sku must not be blank")
        @Pattern(regexp = "^SKU-[0-9]{4}$", message = "sku must match format SKU-0000")
        String sku,
        @NotBlank(message = "warehouseCode must not be blank")
        @Pattern(regexp = "^WH-[A-Z]{3}$", message = "warehouseCode must match format WH-XXX")
        String warehouseCode
) {
}
```

`InventoryLookupOutput.java`:
```java
package com.example.agentic.application.tool;

public record InventoryLookupOutput(
        boolean found,
        String sku,
        String warehouseCode,
        int availableQuantity,
        int reservedQuantity,
        String status
) {
}
```

`InventoryLookupTool.java`:
```java
package com.example.agentic.application.tool;

import com.example.agentic.infrastructure.persistence.InventoryRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

@Component
public class InventoryLookupTool implements AgentTool<InventoryLookupInput, InventoryLookupOutput> {

    public static final String TOOL_NAME = "inventory_lookup";

    private static final Set<String> ALLOWED_WAREHOUSES = Set.of("WH-MUM", "WH-DEL", "WH-BLR");

    private final InventoryRepository inventoryRepository;
    private final Validator validator;

    public InventoryLookupTool(InventoryRepository inventoryRepository, Validator validator) {
        this.inventoryRepository = inventoryRepository;
        this.validator = validator;
    }

    @Override
    public String name() {
        return TOOL_NAME;
    }

    @Override
    public InventoryLookupOutput execute(InventoryLookupInput input) {
        validate(input);
        String sku = input.sku().trim().toUpperCase();
        String warehouseCode = input.warehouseCode().trim().toUpperCase();

        if (!ALLOWED_WAREHOUSES.contains(warehouseCode)) {
            throw new ToolAuthorizationException(
                    "Warehouse access denied: " + warehouseCode + " is not in the allowed list"
            );
        }

        return inventoryRepository.findBySkuAndWarehouseCode(sku, warehouseCode)
                .map(inv -> {
                    String status = inv.getAvailableQuantity() > 0 ? "IN_STOCK" : "OUT_OF_STOCK";
                    return new InventoryLookupOutput(
                            true,
                            inv.getSku(),
                            inv.getWarehouseCode(),
                            inv.getAvailableQuantity(),
                            inv.getReservedQuantity(),
                            status
                    );
                })
                .orElseGet(() -> new InventoryLookupOutput(false, sku, warehouseCode, 0, 0, "NOT_TRACKED"));
    }

    private void validate(InventoryLookupInput input) {
        if (input == null) {
            throw new ToolValidationException("inventory_lookup input must not be null");
        }
        Set<ConstraintViolation<InventoryLookupInput>> violations = validator.validate(input);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new ToolValidationException("Invalid inventory_lookup arguments: " + message);
        }
    }
}
```

#### 12. `src/main/java/com/example/agentic/application/tool/ToolRegistry.java`

```java
package com.example.agentic.application.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class ToolRegistry {

    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    private final Map<String, RegisteredTool<?, ?>> toolsByName;
    private final ObjectMapper strictObjectMapper;
    private final Validator validator;

    public ToolRegistry(
            ProductLookupTool productLookupTool,
            InventoryLookupTool inventoryLookupTool,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this(
                List.of(
                        new RegisteredTool<>(
                                new ToolDescriptor(
                                        productLookupTool.name(),
                                        "Look up authoritative product details and unit price by SKU.",
                                        ProductLookupInput.class,
                                        "{\"type\":\"object\",\"required\":[\"sku\"],\"properties\":{\"sku\":{\"type\":\"string\",\"pattern\":\"^SKU-[0-9]{4}$\"}}}",
                                        true
                                ),
                                productLookupTool
                        ),
                        new RegisteredTool<>(
                                new ToolDescriptor(
                                        inventoryLookupTool.name(),
                                        "Look up live available and reserved stock for a SKU at an allowed warehouse.",
                                        InventoryLookupInput.class,
                                        "{\"type\":\"object\",\"required\":[\"sku\",\"warehouseCode\"],\"properties\":{\"sku\":{\"type\":\"string\",\"pattern\":\"^SKU-[0-9]{4}$\"},\"warehouseCode\":{\"type\":\"string\",\"enum\":[\"WH-MUM\",\"WH-DEL\",\"WH-BLR\"]}}}",
                                        true
                                ),
                                inventoryLookupTool
                        )
                ),
                objectMapper,
                validator
        );
    }

    public ToolRegistry(
            Collection<RegisteredTool<?, ?>> registeredTools,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        Map<String, RegisteredTool<?, ?>> map = new LinkedHashMap<>();
        for (RegisteredTool<?, ?> entry : registeredTools) {
            String key = entry.descriptor().name();
            if (map.putIfAbsent(key, entry) != null) {
                throw new IllegalArgumentException("Duplicate tool registration: " + key);
            }
        }
        this.toolsByName = Collections.unmodifiableMap(map);
        this.strictObjectMapper = objectMapper.copy()
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        this.validator = validator;
    }

    public List<ToolDescriptor> listDescriptors() {
        return toolsByName.values().stream()
                .map(RegisteredTool::descriptor)
                .toList();
    }

    public Object executeJson(String toolName, JsonNode rawArguments) {
        RegisteredTool<?, ?> registered = toolsByName.get(toolName);
        if (registered == null) {
            throw new ToolNotFoundException("Unknown tool requested: " + toolName);
        }
        if (!registered.descriptor().readOnly()) {
            throw new ToolAuthorizationException(
                    "Write tool execution blocked on automated gate: " + toolName
            );
        }
        if (rawArguments == null || !rawArguments.isObject()) {
            throw new ToolValidationException("Tool arguments must be a JSON object");
        }

        Object result = invokeTyped(registered, rawArguments);
        log.info("Executed authorized read-only tool: name={}", toolName);
        return result;
    }

    private <I, O> O invokeTyped(RegisteredTool<I, O> registered, JsonNode rawArguments) {
        @SuppressWarnings("unchecked")
        Class<I> inputType = (Class<I>) registered.descriptor().inputType();

        I input;
        try {
            input = strictObjectMapper.treeToValue(rawArguments, inputType);
        } catch (JsonProcessingException ex) {
            throw new ToolValidationException(
                    "Malformed arguments for tool " + registered.descriptor().name(), ex
            );
        }

        Set<ConstraintViolation<I>> violations = validator.validate(input);
        if (!violations.isEmpty()) {
            String details = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new ToolValidationException("Invalid arguments for tool " + registered.descriptor().name() + ": " + details);
        }

        return registered.tool().execute(input);
    }
}
```

### API Layer

#### 13. `src/main/java/com/example/agentic/api/dto/ToolExecutionResponse.java`

```java
package com.example.agentic.api.dto;

public record ToolExecutionResponse(
        String tool,
        Object result
) {
}
```

#### 14. `src/main/java/com/example/agentic/api/ToolController.java`

```java
package com.example.agentic.api;

import com.example.agentic.api.dto.ToolExecutionResponse;
import com.example.agentic.application.tool.ToolDescriptor;
import com.example.agentic.application.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/tools")
public class ToolController {

    private final ToolRegistry toolRegistry;

    public ToolController(ToolRegistry toolRegistry) {
        this.toolRegistry = toolRegistry;
    }

    @GetMapping
    public List<ToolDescriptor> listTools() {
        return toolRegistry.listDescriptors();
    }

    @PostMapping("/{toolName}/execute")
    public ToolExecutionResponse executeTool(
            @PathVariable String toolName,
            @RequestBody JsonNode rawArguments
    ) {
        Object result = toolRegistry.executeJson(toolName, rawArguments);
        return new ToolExecutionResponse(toolName, result);
    }
}
```

#### 15. Add Tool Exception Handlers to `GlobalExceptionHandler.java`

```java
    @ExceptionHandler(com.example.agentic.application.tool.ToolNotFoundException.class)
    public ProblemDetail handleToolNotFound(
            com.example.agentic.application.tool.ToolNotFoundException ex
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Tool Not Found");
        return problem;
    }

    @ExceptionHandler(com.example.agentic.application.tool.ToolAuthorizationException.class)
    public ProblemDetail handleToolAuthorization(
            com.example.agentic.application.tool.ToolAuthorizationException ex
    ) {
        log.warn("Blocked unauthorized tool action: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        problem.setTitle("Tool Authorization Denied");
        return problem;
    }

    @ExceptionHandler(com.example.agentic.application.tool.ToolValidationException.class)
    public ProblemDetail handleToolValidation(
            com.example.agentic.application.tool.ToolValidationException ex
    ) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle("Invalid Tool Arguments");
        return problem;
    }
```

---

## 6. Windows Commands

```powershell
mvn test
mvn spring-boot:run
```

### 1. List Registered Tool Schemas
```bat
curl.exe -s http://localhost:8080/api/tools
```

### 2. Execute `product_lookup`
```bat
curl.exe -s -X POST http://localhost:8080/api/tools/product_lookup/execute -H "Content-Type: application/json" -d "{\"sku\": \"SKU-1001\"}"
```

### 3. Execute `inventory_lookup`
```bat
curl.exe -s -X POST http://localhost:8080/api/tools/inventory_lookup/execute -H "Content-Type: application/json" -d "{\"sku\": \"SKU-1001\", \"warehouseCode\": \"WH-MUM\"}"
```

### 4. Test Security Gates (Unknown Tool, Unauthorized Warehouse, Injection Attempt)
```bat
curl.exe -i -X POST http://localhost:8080/api/tools/delete_database/execute -H "Content-Type: application/json" -d "{}"
curl.exe -i -X POST http://localhost:8080/api/tools/inventory_lookup/execute -H "Content-Type: application/json" -d "{\"sku\": \"SKU-1001\", \"warehouseCode\": \"WH-XYZ\"}"
curl.exe -i -X POST http://localhost:8080/api/tools/product_lookup/execute -H "Content-Type: application/json" -d "{\"sku\": \"SKU-1001; DROP TABLE products\"}"
```

---

## 7. Expected Output

### `POST /api/tools/product_lookup/execute` (`200 OK`)
```json
{
  "tool": "product_lookup",
  "result": {
    "found": true,
    "sku": "SKU-1001",
    "name": "Basmati Rice 25kg",
    "category": "Grains",
    "unitPrice": 2150.00,
    "unit": "BAG"
  }
}
```

### `POST /api/tools/inventory_lookup/execute` (`200 OK`)
```json
{
  "tool": "inventory_lookup",
  "result": {
    "found": true,
    "sku": "SKU-1001",
    "warehouseCode": "WH-MUM",
    "availableQuantity": 42,
    "reservedQuantity": 8,
    "status": "IN_STOCK"
  }
}
```

### Unauthorized Warehouse (`403 Forbidden`)
```json
{
  "type": "about:blank",
  "title": "Tool Authorization Denied",
  "status": 403,
  "detail": "Warehouse access denied: WH-XYZ is not in the allowed list",
  "instance": "/api/tools/inventory_lookup/execute"
}
```

### Prompt-Injected SKU (`400 Bad Request`)
```json
{
  "type": "about:blank",
  "title": "Invalid Tool Arguments",
  "status": 400,
  "detail": "Invalid arguments for tool product_lookup: sku sku must match format SKU-0000",
  "instance": "/api/tools/product_lookup/execute"
}
```

---

## 8. Tests

### 1. `src/test/java/com/example/agentic/application/tool/ToolRegistryTest.java`

```java
package com.example.agentic.application.tool;

import com.example.agentic.domain.InventoryEntity;
import com.example.agentic.domain.ProductEntity;
import com.example.agentic.infrastructure.persistence.InventoryRepository;
import com.example.agentic.infrastructure.persistence.ProductRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ToolRegistryTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private InventoryRepository inventoryRepository;

    private ValidatorFactory validatorFactory;
    private ObjectMapper objectMapper;
    private Validator validator;
    private ToolRegistry registry;

    @BeforeEach
    void setUp() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
        objectMapper = new ObjectMapper();
        registry = new ToolRegistry(
                new ProductLookupTool(productRepository, validator),
                new InventoryLookupTool(inventoryRepository, validator),
                objectMapper,
                validator
        );
    }

    @AfterEach
    void tearDown() {
        validatorFactory.close();
    }

    @Test
    void executesProductLookupWithValidSku() throws Exception {
        when(productRepository.findById("SKU-1001")).thenReturn(Optional.of(
                new ProductEntity("SKU-1001", "Basmati Rice 25kg", "Grains", new BigDecimal("2150.00"), "BAG")
        ));

        Object result = registry.executeJson("product_lookup", objectMapper.readTree("{\"sku\":\"SKU-1001\"}"));

        assertThat(result).isInstanceOf(ProductLookupOutput.class);
        ProductLookupOutput output = (ProductLookupOutput) result;
        assertThat(output.found()).isTrue();
        assertThat(output.unitPrice()).isEqualByComparingTo("2150.00");
    }

    @Test
    void executesInventoryLookupForAllowedWarehouse() throws Exception {
        when(inventoryRepository.findBySkuAndWarehouseCode("SKU-1001", "WH-MUM"))
                .thenReturn(Optional.of(new InventoryEntity("SKU-1001", "WH-MUM", 42, 8)));

        Object result = registry.executeJson(
                "inventory_lookup",
                objectMapper.readTree("{\"sku\":\"SKU-1001\",\"warehouseCode\":\"WH-MUM\"}")
        );

        InventoryLookupOutput output = (InventoryLookupOutput) result;
        assertThat(output.availableQuantity()).isEqualTo(42);
        assertThat(output.status()).isEqualTo("IN_STOCK");
    }

    @Test
    void rejectsUnknownToolName() throws Exception {
        assertThatThrownBy(() -> registry.executeJson("drop_tables", objectMapper.readTree("{}")))
                .isInstanceOf(ToolNotFoundException.class)
                .hasMessageContaining("drop_tables");
    }

    @Test
    void rejectsDisallowedWarehouseCode() throws Exception {
        assertThatThrownBy(() -> registry.executeJson(
                "inventory_lookup",
                objectMapper.readTree("{\"sku\":\"SKU-1001\",\"warehouseCode\":\"WH-XYZ\"}")
        ))
                .isInstanceOf(ToolAuthorizationException.class)
                .hasMessageContaining("WH-XYZ");
    }

    @Test
    void rejectsInvalidSkuAndExtraInjectedProperty() throws Exception {
        assertThatThrownBy(() -> registry.executeJson(
                "product_lookup",
                objectMapper.readTree("{\"sku\":\"SKU-1001; DROP TABLE products\"}")
        ))
                .isInstanceOf(ToolValidationException.class)
                .hasMessageContaining("SKU-0000");

        assertThatThrownBy(() -> registry.executeJson(
                "product_lookup",
                objectMapper.readTree("{\"sku\":\"SKU-1001\",\"admin\":true}")
        ))
                .isInstanceOf(ToolValidationException.class)
                .hasMessageContaining("Malformed arguments");
    }

    @Test
    void blocksWriteToolOnAutomatedGate() throws Exception {
        AgentTool<ProductLookupInput, String> fakeWriteTool = new AgentTool<>() {
            @Override
            public String name() {
                return "delete_product";
            }

            @Override
            public String execute(ProductLookupInput input) {
                return "deleted";
            }
        };

        ToolRegistry writeRegistry = new ToolRegistry(
                List.of(new RegisteredTool<>(
                        new ToolDescriptor("delete_product", "Deletes SKU", ProductLookupInput.class, "{}", false),
                        fakeWriteTool
                )),
                objectMapper,
                validator
        );

        assertThatThrownBy(() -> writeRegistry.executeJson(
                "delete_product",
                objectMapper.readTree("{\"sku\":\"SKU-1001\"}")
        ))
                .isInstanceOf(ToolAuthorizationException.class)
                .hasMessageContaining("Write tool execution blocked");
    }

    @Test
    void rejectsDuplicateToolNamesAtStartup() {
        RegisteredTool<ProductLookupInput, ProductLookupOutput> entry = new RegisteredTool<>(
                new ToolDescriptor("product_lookup", "Lookup", ProductLookupInput.class, "{}", true),
                new ProductLookupTool(productRepository, validator)
        );

        assertThatThrownBy(() -> new ToolRegistry(List.of(entry, entry), objectMapper, validator))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate tool registration");
    }
}
```

### 2. `src/test/java/com/example/agentic/api/ToolControllerTest.java`

```java
package com.example.agentic.api;

import com.example.agentic.application.tool.ProductLookupInput;
import com.example.agentic.application.tool.ProductLookupOutput;
import com.example.agentic.application.tool.ToolAuthorizationException;
import com.example.agentic.application.tool.ToolDescriptor;
import com.example.agentic.application.tool.ToolNotFoundException;
import com.example.agentic.application.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ToolController.class)
class ToolControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ToolRegistry toolRegistry;

    @Test
    void listsRegisteredTools() throws Exception {
        when(toolRegistry.listDescriptors()).thenReturn(List.of(
                new ToolDescriptor("product_lookup", "Lookup product", ProductLookupInput.class, "{}", true)
        ));

        mockMvc.perform(get("/api/tools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("product_lookup"))
                .andExpect(jsonPath("$[0].readOnly").value(true));
    }

    @Test
    void executesToolAndReturnsResult() throws Exception {
        when(toolRegistry.executeJson(eq("product_lookup"), any()))
                .thenReturn(new ProductLookupOutput(true, "SKU-1001", "Basmati Rice 25kg", "Grains", new BigDecimal("2150.00"), "BAG"));

        mockMvc.perform(post("/api/tools/product_lookup/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sku": "SKU-1001"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tool").value("product_lookup"))
                .andExpect(jsonPath("$.result.unitPrice").value(2150.00));
    }

    @Test
    void returns404ForUnknownToolAnd403ForUnauthorizedTool() throws Exception {
        when(toolRegistry.executeJson(eq("unknown_tool"), any()))
                .thenThrow(new ToolNotFoundException("Unknown tool requested: unknown_tool"));
        when(toolRegistry.executeJson(eq("inventory_lookup"), any()))
                .thenThrow(new ToolAuthorizationException("Warehouse access denied"));

        mockMvc.perform(post("/api/tools/unknown_tool/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/tools/inventory_lookup/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sku": "SKU-1001", "warehouseCode": "WH-XYZ"}
                                """))
                .andExpect(status().isForbidden());
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Root Cause | Exact Fix |
| :--- | :--- | :--- |
| `JsonProcessingException` wrapped in `ToolValidationException` | Model passed `"sku": "sku-1001"` (lowercase) or an extra field like `"reason"`. | Normalize carefully only where safe, keep regex clear in tool schema, and keep `FAIL_ON_UNKNOWN_PROPERTIES` enabled. |
| `ToolAuthorizationException` for valid warehouse | Warehouse wasn't added to `ALLOWED_WAREHOUSES` or user lacks tenant scope. | Centralize warehouse/tenant permissions from Spring Security `Authentication` in production (Day 52). |
| `Duplicate tool registration` on startup | Two beans returned the same `name()`. | Make tool names unique `static final String` constants (`product_lookup`, `inventory_lookup`). |
| Model hallucinated a SKU (`SKU-9999`) | User asked by product name (`"Basmati"`) instead of SKU. | Tool correctly returns `found: false` instead of throwing 500 — tomorrow (Day 15) the orchestrator asks for clarification or uses a search tool! |

---

## 10. Production Considerations & Engineering Rules

| Concern | Today's Prototype | Production-Ready Target |
| :--- | :--- | :--- |
| **Authorization** | Static `readOnly` flag + hardcoded warehouse set | Per-user RBAC/ABAC checking Spring Security `Principal` + tenant ID inside every tool (Rule 3) |
| **Write Tools** | Blocked on automated gate | Require idempotency key + explicit human approval workflow (Rules 4 & 5) |
| **Tool Execution Audit** | `log.info` name only | Persist `traceId`, `userId`, `toolName`, validated arg hash, latency, and outcome to audit table |
| **Result Handling** | Direct JSON returned to caller | Treat tool outputs returned from external APIs as untrusted text before re-injecting into LLM prompt (Rule 7) |

### Engineering Rules Applied Today
- **Rule 1 (LLM is not source of truth):** Price and stock come from H2 JPA repositories, never the model.
- **Rule 2 (Validate every model-generated argument):** Strict Jackson copy + Jakarta `Validator` + in-tool validation.
- **Rule 3 (Backend authorization):** `readOnly` gate and `ALLOWED_WAREHOUSES` enforced in Java, never only in prompts.
- **Rule 5 (Human approval for high-impact actions):** Write tools blocked from auto-execution.
- **Rule 7 (Treat tool outputs carefully):** Next step (Day 15) wraps tool results as structured data blocks when handing them back to the LLM.

---

## 11. Real-World Example: Wholesale Stock & Price Verification

When a store manager asks *"Do we have Basmati Rice 25kg in Mumbai and what's today's price?"*:
1. Tomorrow's orchestrator passes `GET /api/tools` schemas to `qwen3:4b`.
2. Model proposes two read-only calls: `product_lookup("SKU-1001")` and `inventory_lookup("SKU-1001", "WH-MUM")`.
3. `ToolRegistry` authorizes, validates, executes both against the ERP database, and returns exact values (`₹2,150.00/BAG`, `42` available, `8` reserved).
4. Model phrases the final answer purely from those authoritative facts!

---

## 12. Daily Study Routine, Assignment & Definition of Done

### 60–90 Minute Plan
1. **10 min:** Read the 5-gate execution model inside `ToolRegistry`.
2. **10 min:** Sketch the Tool Schema → Model Suggestion → Java Gate → DB → Result Handoff cycle.
3. **45 min:** Implement entities, repos, initializer, `AgentTool<I, O>`, both tools, `ToolRegistry`, and `ToolController`.
4. **15 min:** Run `ToolRegistryTest` and `ToolControllerTest` with `mvn test`.
5. **5–10 min:** Test `GET /api/tools` and valid + invalid `curl.exe` tool execution calls.

### Hands-on Assignment
Add a third read-only tool `ProductSearchByCategoryTool implements AgentTool<CategorySearchInput, List<ProductLookupOutput>>` that returns up to 10 products matching a validated category allowlist (`Grains`, `Oils`, `Pulses`, `Sweeteners`, `Flours`), register it in `ToolRegistry`, and add 2 tests to `ToolRegistryTest`.

### Definition of Done
- [ ] Exact interface `public interface AgentTool<I, O> { String name(); O execute(I input); }` implemented.
- [ ] `ProductLookupTool` and `InventoryLookupTool` are read-only and backed by H2 JPA repositories.
- [ ] `ToolRegistry` rejects unknown tools (`404`), blocked/unauthorized calls (`403`), and invalid/injected args (`400`).
- [ ] Both `ToolRegistryTest` and `ToolControllerTest` pass without live Ollama.
- [ ] Committed to Git with notes recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Q: Why can't you rely on a system prompt saying "Only query WH-MUM" for tool security?**
   **A:** Prompts are probabilistic instructions vulnerable to prompt injection and model mistakes. Authorization (tenant, user role, allowed warehouses, read-only policy) must always be enforced deterministically inside Java code.

2. **Q: Why did we validate inputs both in `ToolRegistry` AND inside `ProductLookupTool`/`InventoryLookupTool`?**
   **A:** Defense in depth: `ToolRegistry` blocks malformed JSON from LLM/API calls, while in-tool validation protects the tool even if invoked directly from another Java service.

3. **Q: Why should `ToolRegistry` reject extra unknown JSON properties?**
   **A:** Failing on unknown properties catches model hallucinations and blocks injected fields (like `"overridePrice": 0` or `"isAdmin": true`) before execution.

4. **Q: Why keep `AgentTool<I, O>` minimal with only `name()` and `execute(I input)`?**
   **A:** Separating runtime execution from descriptive schema metadata (`ToolDescriptor`) keeps tool implementations focused, easy to mock/test, and cleanly decoupled from how schemas are advertised to different LLM providers.

5. **Q: How does Day 14 prepare us for Day 15 (Tool Orchestration)?**
   **A:** Day 14 gives us the safe execution engine (`ToolRegistry`) and schema list. Day 15 adds the bounded agentic loop that lets `qwen3:4b` choose a tool, receive the validated JSON result, and generate a grounded final reply.
