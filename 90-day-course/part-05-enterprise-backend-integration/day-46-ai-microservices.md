# Day 46 — AI Microservices and Service Boundaries

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 46 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Maven |
| **Deliverable** | Two decoupled microservices (`inventory-service` on `:8081` and `assistant-service` on `:8082`) communicating strictly via versioned HTTP/OpenAPI DTO contracts (`/api/v1/...`) using Spring `RestClient`, with zero shared database access |
| **Navigation** | [← Prev: Day 45](../part-04-frameworks-and-protocols/day-45-framework-comparison.md) · [Index](../README.md) · [Next: Day 47 →](./day-47-database-design.md) |

---

## 1. Concept

When an AI assistant moves from a laptop demo into an enterprise backend, teams often make one painful mistake: they let the AI service query the inventory, billing, and user databases directly with raw SQL. That creates hidden coupling—one column rename in the billing DB silently breaks the AI assistant, and one prompt-injection bug suddenly has read access to every table.

**AI microservices** apply standard distributed-systems discipline to LLM apps:
- **Strict service boundaries:** `inventory-service` owns stock, pricing, and SKUs. `assistant-service` owns prompt assembly, LLM orchestration, and conversational phrasing. **Zero direct cross-service database access.**
- **API Gateway at the edge:** Terminates TLS, validates JWT tokens, applies rate limits, generates `X-Correlation-Id`, and routes `/api/v1/inventory/**` and `/api/v1/assistant/**`.
- **Auth and tenant propagation:** Internal calls forward `X-Tenant-Id`, `X-Correlation-Id`, and `Authorization` explicitly (never relying on an LLM parameter for identity).
- **Sync vs Async choice:** Use **synchronous HTTP (`RestClient`)** for fast, bounded lookups like checking stock for one SKU (<500 ms). Use **asynchronous messaging** (Kafka on Day 49, Async Jobs on Day 50) for document ingestion, batch summaries, or slow multi-step agent runs.
- **Explicit API versioning:** Prefix every external and internal REST contract with `/api/v1/...` and document it with OpenAPI 3 (`springdoc-openapi-starter-webmvc-ui:2.10.3`). Breaking changes move to `/api/v2/...` while `/api/v1/...` stays stable during migration.

**Hinglish intuition:** *AI service ko "super-admin" mat banao jo har team ke database mein direct haath daal de. Jaise ek wholesale dukaan mein sales clerk godown manager se phone/slip pe stock poochta hai—khud ledger nahi badalta—waise hi `assistant-service` ko `inventory-service` se versioned HTTP API (`/api/v1/inventory/{sku}`) ke through hi data lena chahiye. Isse database safe rehta hai, contract OpenAPI mein visible hota hai, aur dono services independently deploy ho sakti hain.*

### When to Use AI Microservices vs When NOT to

| Use Separate AI Microservices When | Keep a Modular Monolith When |
| :--- | :--- |
| Inventory/billing and AI release on different cadences or have different scaling profiles | Small team (1–4 engineers) building an MVP or first internal pilot |
| You must isolate LLM timeouts, retries, and large dependencies from core transactional APIs | No clear domain boundaries exist yet (splitting prematurely creates distributed monoliths) |
| Compliance requires strict data access boundaries between AI prompts and transactional DBs | Every request needs ACID joins across all tables with sub-5 ms latency |

---

## 2. Internals (Under the Hood)

1. **Contract-first DTO boundary:** `inventory-service` returns `ProductInventoryResponse`. `assistant-service` defines its own consumer DTO (`InventoryItemDto`) mapped from JSON—never sharing a JPA `@Entity` JAR across services. That way, adding an internal DB column inside `inventory-service` never forces a coordinated redeploy of `assistant-service`.
2. **Bounded HTTP client (`RestClient`):** Spring Framework 6.2's `RestClient` (bundled in Spring Boot `3.5.16`) is synchronous and wraps `SimpleClientHttpRequestFactory` (or Apache/JDK client) with explicit **connect timeout** and **read timeout**. Without timeouts, a stalled downstream service pins every Tomcat worker thread in `assistant-service`.
3. **Header propagation and correlation:** Passing `X-Correlation-Id` and `X-Tenant-Id` on every hop links logs across both services so you can trace one user request from gateway → assistant → inventory → Ollama.
4. **RFC 7807 `ProblemDetail` errors:** Spring Boot `3.5.16` supports `ProblemDetail` natively. When `inventory-service` returns `404 Not Found` for an unknown SKU, `assistant-service` converts it into a controlled domain response (`InventoryNotFoundException`) instead of letting the LLM hallucinate stock numbers.
5. **OpenAPI metadata generation:** `springdoc-openapi-starter-webmvc-ui:2.10.3` scans `@RestController`, `@Operation`, `@Schema`, and Bean Validation annotations at startup to serve `/v3/api-docs` (JSON contract) and `/swagger-ui.html`.

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client / Retail Portal"] --> GW["API Gateway (Edge Auth, Rate Limit, Correlation ID)"]
    GW --> Assistant["assistant-service :8082 (/api/v1/assistant)"]
    GW --> Inventory["inventory-service :8081 (/api/v1/inventory)"]
    Assistant -->|"Sync RestClient HTTP + X-Tenant-Id"| Inventory
    Assistant -->|"Optional Phrasing"| Ollama["Ollama (qwen3:4b) :11434"]
    Inventory --> InvDB["Inventory Store (Owned by inventory-service only)"]
    Assistant --> AsstDB["Assistant History Store (Owned by assistant-service only)"]
```

### Package Tree Diff (Two Independent Spring Boot Services)

```text
services/
├── inventory-service/
│   ├── pom.xml
│   └── src/main/java/com/example/inventory/
│       ├── InventoryServiceApplication.java
│       ├── api/
│       │   ├── InventoryController.java
│       │   ├── ProductInventoryResponse.java
│       │   └── InventoryExceptionHandler.java
│       ├── application/
│       │   ├── InventoryLookupService.java
│       │   └── ProductNotFoundException.java
│       └── config/
│           └── OpenApiConfig.java
└── assistant-service/
    ├── pom.xml
    └── src/main/java/com/example/assistant/
        ├── AssistantServiceApplication.java
        ├── api/
        │   ├── AssistantController.java
        │   ├── StockSummaryResponse.java
        │   └── AssistantExceptionHandler.java
        ├── application/
        │   ├── StockAssistantService.java
        │   ├── InventoryItemDto.java
        │   ├── InventoryClient.java
        │   ├── PhrasingClient.java
        │   └── UpstreamInventoryException.java
        ├── infrastructure/
        │   ├── RestClientInventoryClient.java
        │   └── OllamaPhrasingClient.java
        └── config/
            ├── ClientsConfig.java
            └── OpenApiConfig.java
```

---

## 4. Dependencies & Configuration

### `services/inventory-service/pom.xml` (delta from base starter)

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.16</version>
    <relativePath/>
</parent>

<properties>
    <java.version>17</java.version>
    <springdoc.version>2.10.3</springdoc.version>
</properties>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-actuator</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springdoc</groupId>
        <artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
        <version>${springdoc.version}</version>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-test</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

### `services/assistant-service/pom.xml`

Uses the exact same `spring-boot-starter-parent:3.5.16`, `java.version: 17`, and `springdoc-openapi-starter-webmvc-ui:2.10.3` dependencies shown above.

### `services/inventory-service/src/main/resources/application.yml`

```yaml
server:
  port: 8081

spring:
  application:
    name: inventory-service

springdoc:
  api-docs:
    path: /v3/api-docs
  swagger-ui:
    path: /swagger-ui.html

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

### `services/assistant-service/src/main/resources/application.yml`

```yaml
server:
  port: 8082

spring:
  application:
    name: assistant-service

app:
  inventory:
    base-url: ${INVENTORY_BASE_URL:http://localhost:8081}
    connect-timeout-ms: 1000
    read-timeout-ms: 2500
  ollama:
    enabled: ${OLLAMA_ENABLED:false}
    base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
    model: ${OLLAMA_MODEL:qwen3:4b}
    connect-timeout-ms: 1000
    read-timeout-ms: 15000

springdoc:
  api-docs:
    path: /v3/api-docs
  swagger-ui:
    path: /swagger-ui.html

management:
  endpoints:
    web:
      exposure:
        include: health,info
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Part A — `inventory-service`

#### `InventoryServiceApplication.java`

```java
package com.example.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class InventoryServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(InventoryServiceApplication.class, args);
    }
}
```

#### `config/OpenApiConfig.java`

```java
package com.example.inventory.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI inventoryOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Inventory Service API")
                        .version("v1")
                        .description("Authoritative tenant-scoped SKU stock and pricing contract."));
    }
}
```

#### `api/ProductInventoryResponse.java`

```java
package com.example.inventory.api;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

@Schema(description = "Authoritative stock and pricing snapshot for a SKU")
public record ProductInventoryResponse(
        @Schema(example = "tenant-alpha") String tenantId,
        @Schema(example = "SKU-OIL-1L") String sku,
        @Schema(example = "Sunflower Oil 1L Carton") String name,
        @Schema(example = "140") int availableQty,
        @Schema(example = "1620.00") BigDecimal unitPriceInr,
        @Schema(example = "2026-12-26T07:00:00Z") Instant updatedAt
) {
}
```

#### `application/ProductNotFoundException.java`

```java
package com.example.inventory.application;

public class ProductNotFoundException extends RuntimeException {

    public ProductNotFoundException(String tenantId, String sku) {
        super("SKU not found for tenant '" + tenantId + "': " + sku);
    }
}
```

#### `application/InventoryLookupService.java`

```java
package com.example.inventory.application;

import com.example.inventory.api.ProductInventoryResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class InventoryLookupService {

    private static final Map<String, ProductInventoryResponse> SEED_CATALOG = Map.of(
            "tenant-alpha:SKU-OIL-1L", new ProductInventoryResponse(
                    "tenant-alpha",
                    "SKU-OIL-1L",
                    "Sunflower Oil 1L Carton (12 packs)",
                    140,
                    new BigDecimal("1620.00"),
                    Instant.parse("2026-12-26T07:00:00Z")
            ),
            "tenant-alpha:SKU-RICE-25K", new ProductInventoryResponse(
                    "tenant-alpha",
                    "SKU-RICE-25K",
                    "Basmati Rice 25kg Bag",
                    38,
                    new BigDecimal("2150.00"),
                    Instant.parse("2026-12-26T07:00:00Z")
            ),
            "tenant-beta:SKU-OIL-1L", new ProductInventoryResponse(
                    "tenant-beta",
                    "SKU-OIL-1L",
                    "Sunflower Oil 1L Economy Pack",
                    12,
                    new BigDecimal("1580.00"),
                    Instant.parse("2026-12-26T07:00:00Z")
            )
    );

    public ProductInventoryResponse getByTenantAndSku(String tenantId, String sku) {
        String normalizedTenant = tenantId.trim().toLowerCase();
        String normalizedSku = sku.trim().toUpperCase();
        ProductInventoryResponse found = SEED_CATALOG.get(normalizedTenant + ":" + normalizedSku);
        if (found == null) {
            throw new ProductNotFoundException(normalizedTenant, normalizedSku);
        }
        return found;
    }
}
```

#### `api/InventoryController.java`

```java
package com.example.inventory.api;

import com.example.inventory.application.InventoryLookupService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/inventory")
@Validated
@Tag(name = "Inventory v1", description = "Versioned SKU stock lookup endpoints")
public class InventoryController {

    private static final Logger log = LoggerFactory.getLogger(InventoryController.class);
    private final InventoryLookupService lookupService;

    public InventoryController(InventoryLookupService lookupService) {
        this.lookupService = lookupService;
    }

    @GetMapping("/{sku}")
    @Operation(summary = "Fetch authoritative stock and price for a SKU inside a tenant")
    public ProductInventoryResponse getInventory(
            @PathVariable
            @Pattern(regexp = "^[A-Za-z0-9-]{3,40}$", message = "SKU format is invalid")
            String sku,
            @RequestHeader("X-Tenant-Id")
            @NotBlank(message = "X-Tenant-Id header is required")
            @Parameter(description = "Tenant identifier propagated by the API gateway")
            String tenantId,
            @RequestHeader(value = "X-Correlation-Id", defaultValue = "none")
            String correlationId
    ) {
        log.info("inventory_lookup correlationId={} tenantId={} sku={}", correlationId, tenantId, sku);
        return lookupService.getByTenantAndSku(tenantId, sku);
    }
}
```

#### `api/InventoryExceptionHandler.java`

```java
package com.example.inventory.api;

import com.example.inventory.application.ProductNotFoundException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class InventoryExceptionHandler {

    @ExceptionHandler(ProductNotFoundException.class)
    public ProblemDetail handleNotFound(ProductNotFoundException ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        detail.setTitle("Inventory SKU Not Found");
        return detail;
    }

    @ExceptionHandler({ConstraintViolationException.class, MissingRequestHeaderException.class})
    public ProblemDetail handleValidation(Exception ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setTitle("Invalid Inventory Request");
        return detail;
    }
}
```

### Part B — `assistant-service`

#### `AssistantServiceApplication.java`

```java
package com.example.assistant;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AssistantServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AssistantServiceApplication.class, args);
    }
}
```

#### `config/OpenApiConfig.java`

```java
package com.example.assistant.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI assistantOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Assistant Service API")
                        .version("v1")
                        .description("AI orchestration service consuming Inventory Service over HTTP."));
    }
}
```

#### `config/ClientsConfig.java`

```java
package com.example.assistant.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class ClientsConfig {

    @Bean
    public RestClient inventoryRestClient(
            RestClient.Builder builder,
            @Value("${app.inventory.base-url}") String baseUrl,
            @Value("${app.inventory.connect-timeout-ms}") int connectTimeoutMs,
            @Value("${app.inventory.read-timeout-ms}") int readTimeoutMs
    ) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return builder
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Bean
    public RestClient ollamaRestClient(
            RestClient.Builder builder,
            @Value("${app.ollama.base-url}") String baseUrl,
            @Value("${app.ollama.connect-timeout-ms}") int connectTimeoutMs,
            @Value("${app.ollama.read-timeout-ms}") int readTimeoutMs
    ) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return builder
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }
}
```

#### `application/InventoryItemDto.java`

```java
package com.example.assistant.application;

import java.math.BigDecimal;
import java.time.Instant;

public record InventoryItemDto(
        String tenantId,
        String sku,
        String name,
        int availableQty,
        BigDecimal unitPriceInr,
        Instant updatedAt
) {
}
```

#### `application/UpstreamInventoryException.java`

```java
package com.example.assistant.application;

public class UpstreamInventoryException extends RuntimeException {

    private final int statusCode;

    public UpstreamInventoryException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public UpstreamInventoryException(int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }
}
```

#### `application/InventoryClient.java` and `application/PhrasingClient.java`

```java
package com.example.assistant.application;

public interface InventoryClient {

    InventoryItemDto fetchSku(String sku, String tenantId, String correlationId, String authorizationHeader);
}
```

```java
package com.example.assistant.application;

public interface PhrasingClient {

    String phraseSummary(InventoryItemDto item);
}
```

#### `infrastructure/RestClientInventoryClient.java`

```java
package com.example.assistant.infrastructure;

import com.example.assistant.application.InventoryClient;
import com.example.assistant.application.InventoryItemDto;
import com.example.assistant.application.UpstreamInventoryException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class RestClientInventoryClient implements InventoryClient {

    private final RestClient restClient;

    public RestClientInventoryClient(@Qualifier("inventoryRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public InventoryItemDto fetchSku(
            String sku,
            String tenantId,
            String correlationId,
            String authorizationHeader
    ) {
        try {
            InventoryItemDto response = restClient.get()
                    .uri("/api/v1/inventory/{sku}", sku)
                    .headers(headers -> {
                        headers.set("X-Tenant-Id", tenantId);
                        headers.set("X-Correlation-Id", correlationId);
                        if (authorizationHeader != null && !authorizationHeader.isBlank()) {
                            headers.set(HttpHeaders.AUTHORIZATION, authorizationHeader);
                        }
                    })
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                        throw new UpstreamInventoryException(
                                res.getStatusCode().value(),
                                "Inventory service rejected lookup for SKU " + sku
                        );
                    })
                    .onStatus(HttpStatusCode::is5xxServerError, (req, res) -> {
                        throw new UpstreamInventoryException(
                                HttpStatus.BAD_GATEWAY.value(),
                                "Inventory service is temporarily unavailable"
                        );
                    })
                    .body(InventoryItemDto.class);

            if (response == null) {
                throw new UpstreamInventoryException(
                        HttpStatus.BAD_GATEWAY.value(),
                        "Inventory service returned an empty body for SKU " + sku
                );
            }
            return response;
        } catch (UpstreamInventoryException ex) {
            throw ex;
        } catch (RestClientException ex) {
            throw new UpstreamInventoryException(
                    HttpStatus.BAD_GATEWAY.value(),
                    "Failed to contact inventory-service for SKU " + sku,
                    ex
            );
        }
    }
}
```

#### `infrastructure/OllamaPhrasingClient.java`

```java
package com.example.assistant.infrastructure;

import com.example.assistant.application.InventoryItemDto;
import com.example.assistant.application.PhrasingClient;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class OllamaPhrasingClient implements PhrasingClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaPhrasingClient.class);

    private final RestClient ollamaRestClient;
    private final boolean enabled;
    private final String model;

    public OllamaPhrasingClient(
            @Qualifier("ollamaRestClient") RestClient ollamaRestClient,
            @Value("${app.ollama.enabled:false}") boolean enabled,
            @Value("${app.ollama.model:qwen3:4b}") String model
    ) {
        this.ollamaRestClient = ollamaRestClient;
        this.enabled = enabled;
        this.model = model;
    }

    @Override
    public String phraseSummary(InventoryItemDto item) {
        String deterministic = item.name() + " (" + item.sku() + ") has "
                + item.availableQty() + " units in stock at INR " + item.unitPriceInr() + " each.";
        if (!enabled) {
            return deterministic;
        }

        String prompt = "Rewrite this verified stock fact in one concise sentence without changing any number: "
                + deterministic;
        Map<String, Object> payload = Map.of(
                "model", model,
                "stream", false,
                "messages", List.of(
                        Map.of("role", "system", "content", "Preserve every number and SKU verbatim."),
                        Map.of("role", "user", "content", prompt)
                )
        );
        try {
            OllamaResponse response = ollamaRestClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(OllamaResponse.class);

            if (response == null || response.message() == null
                    || response.message().content() == null
                    || response.message().content().isBlank()) {
                return deterministic;
            }
            return response.message().content().trim();
        } catch (RestClientException ex) {
            log.warn("ollama_fallback reason={}", ex.getMessage());
            return deterministic;
        }
    }

    private record OllamaResponse(OllamaMessage message) {
    }

    private record OllamaMessage(String role, String content) {
    }
}
```

#### `application/StockAssistantService.java`

```java
package com.example.assistant.application;

import com.example.assistant.api.StockSummaryResponse;
import org.springframework.stereotype.Service;

@Service
public class StockAssistantService {

    private final InventoryClient inventoryClient;
    private final PhrasingClient phrasingClient;

    public StockAssistantService(InventoryClient inventoryClient, PhrasingClient phrasingClient) {
        this.inventoryClient = inventoryClient;
        this.phrasingClient = phrasingClient;
    }

    public StockSummaryResponse summarizeStock(
            String sku,
            String tenantId,
            String correlationId,
            String authorizationHeader
    ) {
        InventoryItemDto item = inventoryClient.fetchSku(
                sku.trim().toUpperCase(),
                tenantId.trim().toLowerCase(),
                correlationId,
                authorizationHeader
        );
        String summary = phrasingClient.phraseSummary(item);
        return new StockSummaryResponse(
                correlationId,
                item.tenantId(),
                item.sku(),
                item.availableQty(),
                item.unitPriceInr(),
                summary,
                "inventory-service:v1"
        );
    }
}
```

#### `api/StockSummaryResponse.java`

```java
package com.example.assistant.api;

import java.math.BigDecimal;

public record StockSummaryResponse(
        String correlationId,
        String tenantId,
        String sku,
        int availableQty,
        BigDecimal unitPriceInr,
        String summary,
        String sourceService
) {
}
```

#### `api/AssistantController.java`

```java
package com.example.assistant.api;

import com.example.assistant.application.StockAssistantService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/assistant")
@Validated
@Tag(name = "Assistant v1", description = "Versioned AI assistant endpoints")
public class AssistantController {

    private static final Logger log = LoggerFactory.getLogger(AssistantController.class);
    private final StockAssistantService stockAssistantService;

    public AssistantController(StockAssistantService stockAssistantService) {
        this.stockAssistantService = stockAssistantService;
    }

    @GetMapping("/stock-summary")
    @Operation(summary = "Return authoritative stock fields plus assistant-phrased summary")
    public StockSummaryResponse getStockSummary(
            @RequestParam
            @Pattern(regexp = "^[A-Za-z0-9-]{3,40}$", message = "SKU format is invalid")
            String sku,
            @RequestHeader("X-Tenant-Id")
            @NotBlank(message = "X-Tenant-Id header is required")
            String tenantId,
            @RequestHeader(value = "X-Correlation-Id", required = false)
            String incomingCorrelationId,
            @RequestHeader(value = "Authorization", required = false)
            String authorizationHeader
    ) {
        String correlationId = (incomingCorrelationId == null || incomingCorrelationId.isBlank())
                ? UUID.randomUUID().toString()
                : incomingCorrelationId;
        log.info("assistant_stock_summary correlationId={} tenantId={} sku={}", correlationId, tenantId, sku);
        return stockAssistantService.summarizeStock(sku, tenantId, correlationId, authorizationHeader);
    }
}
```

#### `api/AssistantExceptionHandler.java`

```java
package com.example.assistant.api;

import com.example.assistant.application.UpstreamInventoryException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class AssistantExceptionHandler {

    @ExceptionHandler(UpstreamInventoryException.class)
    public ProblemDetail handleUpstream(UpstreamInventoryException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode());
        HttpStatus safeStatus = (status != null) ? status : HttpStatus.BAD_GATEWAY;
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(safeStatus, ex.getMessage());
        detail.setTitle("Inventory Contract Error");
        return detail;
    }

    @ExceptionHandler({ConstraintViolationException.class, MissingRequestHeaderException.class})
    public ProblemDetail handleValidation(Exception ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        detail.setTitle("Invalid Assistant Request");
        return detail;
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Start Both Services (Command Prompt — two terminals)

```bat
cd services\inventory-service
mvn spring-boot:run
```

```bat
cd services\assistant-service
mvn spring-boot:run
```

### Call Endpoints (PowerShell using `curl.exe`)

```powershell
curl.exe -s "http://localhost:8081/api/v1/inventory/SKU-OIL-1L" -H "X-Tenant-Id: tenant-alpha" -H "X-Correlation-Id: corr-101"

curl.exe -s "http://localhost:8082/api/v1/assistant/stock-summary?sku=SKU-OIL-1L" -H "X-Tenant-Id: tenant-alpha" -H "X-Correlation-Id: corr-101"

curl.exe -i -s "http://localhost:8082/api/v1/assistant/stock-summary?sku=SKU-MISSING" -H "X-Tenant-Id: tenant-alpha"

curl.exe -s "http://localhost:8081/v3/api-docs"
```

---

## 7. Expected Output

```json
{
  "tenantId": "tenant-alpha",
  "sku": "SKU-OIL-1L",
  "name": "Sunflower Oil 1L Carton (12 packs)",
  "availableQty": 140,
  "unitPriceInr": 1620.00,
  "updatedAt": "2026-12-26T07:00:00Z"
}
```

```json
{
  "correlationId": "corr-101",
  "tenantId": "tenant-alpha",
  "sku": "SKU-OIL-1L",
  "availableQty": 140,
  "unitPriceInr": 1620.00,
  "summary": "Sunflower Oil 1L Carton (12 packs) (SKU-OIL-1L) has 140 units in stock at INR 1620.00 each.",
  "sourceService": "inventory-service:v1"
}
```

```text
HTTP/1.1 404
Content-Type: application/problem+json

{"type":"about:blank","title":"Inventory Contract Error","status":404,"detail":"Inventory service rejected lookup for SKU SKU-MISSING","instance":"/api/v1/assistant/stock-summary"}
```

---

## 8. Tests

### `inventory-service`: `InventoryControllerTest.java`

```java
package com.example.inventory.api;

import com.example.inventory.application.InventoryLookupService;
import com.example.inventory.application.ProductNotFoundException;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InventoryController.class)
@Import(InventoryExceptionHandler.class)
class InventoryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InventoryLookupService lookupService;

    @Test
    void returnsInventoryForValidTenantAndSku() throws Exception {
        when(lookupService.getByTenantAndSku("tenant-alpha", "SKU-OIL-1L"))
                .thenReturn(new ProductInventoryResponse(
                        "tenant-alpha", "SKU-OIL-1L", "Sunflower Oil 1L", 140,
                        new BigDecimal("1620.00"), Instant.parse("2026-12-26T07:00:00Z")));

        mockMvc.perform(get("/api/v1/inventory/SKU-OIL-1L")
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-Correlation-Id", "corr-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableQty").value(140))
                .andExpect(jsonPath("$.tenantId").value("tenant-alpha"));
    }

    @Test
    void returns404WhenSkuMissing() throws Exception {
        when(lookupService.getByTenantAndSku("tenant-alpha", "SKU-UNKNOWN"))
                .thenThrow(new ProductNotFoundException("tenant-alpha", "SKU-UNKNOWN"));

        mockMvc.perform(get("/api/v1/inventory/SKU-UNKNOWN")
                        .header("X-Tenant-Id", "tenant-alpha"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Inventory SKU Not Found"));
    }

    @Test
    void rejectsMissingTenantHeader() throws Exception {
        mockMvc.perform(get("/api/v1/inventory/SKU-OIL-1L"))
                .andExpect(status().isBadRequest());
    }
}
```

### `assistant-service`: `RestClientInventoryClientTest.java`

```java
package com.example.assistant.infrastructure;

import com.example.assistant.application.InventoryItemDto;
import com.example.assistant.application.UpstreamInventoryException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestClientInventoryClientTest {

    private MockRestServiceServer mockServer;
    private RestClientInventoryClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8081");
        mockServer = MockRestServiceServer.bindTo(builder).build();
        client = new RestClientInventoryClient(builder.build());
    }

    @Test
    void propagatesTenantCorrelationAndAuthHeaders() {
        mockServer.expect(requestTo("http://localhost:8081/api/v1/inventory/SKU-OIL-1L"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Tenant-Id", "tenant-alpha"))
                .andExpect(header("X-Correlation-Id", "corr-42"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer demo-token"))
                .andRespond(withSuccess(
                        "{\"tenantId\":\"tenant-alpha\",\"sku\":\"SKU-OIL-1L\",\"name\":\"Oil\",\"availableQty\":140,\"unitPriceInr\":1620.00,\"updatedAt\":\"2026-12-26T07:00:00Z\"}",
                        MediaType.APPLICATION_JSON
                ));

        InventoryItemDto item = client.fetchSku("SKU-OIL-1L", "tenant-alpha", "corr-42", "Bearer demo-token");

        assertThat(item.availableQty()).isEqualTo(140);
        assertThat(item.tenantId()).isEqualTo("tenant-alpha");
        mockServer.verify();
    }

    @Test
    void maps404ToUpstreamInventoryException() {
        mockServer.expect(requestTo("http://localhost:8081/api/v1/inventory/SKU-MISSING"))
                .andRespond(withResourceNotFound());

        assertThatThrownBy(() -> client.fetchSku("SKU-MISSING", "tenant-alpha", "corr-43", null))
                .isInstanceOf(UpstreamInventoryException.class)
                .extracting("statusCode")
                .isEqualTo(404);
    }

    @Test
    void maps5xxToBadGatewayException() {
        mockServer.expect(requestTo("http://localhost:8081/api/v1/inventory/SKU-OIL-1L"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.fetchSku("SKU-OIL-1L", "tenant-alpha", "corr-44", null))
                .isInstanceOf(UpstreamInventoryException.class)
                .extracting("statusCode")
                .isEqualTo(502);
    }
}
```

### `assistant-service`: `AssistantControllerTest.java`

```java
package com.example.assistant.api;

import com.example.assistant.application.StockAssistantService;
import com.example.assistant.application.UpstreamInventoryException;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AssistantController.class)
@Import(AssistantExceptionHandler.class)
class AssistantControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StockAssistantService stockAssistantService;

    @Test
    void returnsStockSummaryWithSourceService() throws Exception {
        when(stockAssistantService.summarizeStock("SKU-OIL-1L", "tenant-alpha", "corr-99", null))
                .thenReturn(new StockSummaryResponse(
                        "corr-99", "tenant-alpha", "SKU-OIL-1L", 140,
                        new BigDecimal("1620.00"), "140 units available.", "inventory-service:v1"));

        mockMvc.perform(get("/api/v1/assistant/stock-summary")
                        .param("sku", "SKU-OIL-1L")
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-Correlation-Id", "corr-99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceService").value("inventory-service:v1"))
                .andExpect(jsonPath("$.availableQty").value(140));
    }

    @Test
    void translatesUpstreamFailureToProblemDetail() throws Exception {
        when(stockAssistantService.summarizeStock("SKU-BAD", "tenant-alpha", "corr-100", null))
                .thenThrow(new UpstreamInventoryException(502, "Inventory service is temporarily unavailable"));

        mockMvc.perform(get("/api/v1/assistant/stock-summary")
                        .param("sku", "SKU-BAD")
                        .header("X-Tenant-Id", "tenant-alpha")
                        .header("X-Correlation-Id", "corr-100"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.title").value("Inventory Contract Error"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **`404` on `/swagger-ui.html` or `NoSuchMethodError` from springdoc:**  
   Using an older `springdoc-openapi` `2.0.x`–`2.5.x` artifact with Spring Boot `3.5.16` causes binary incompatibilities against Spring Framework `6.2`. Pin `org.springdoc:springdoc-openapi-starter-webmvc-ui:2.10.3`.
2. **`assistant-service` hangs when `inventory-service` stalls:**  
   Missing connect/read timeouts on `RestClient`. Always configure `SimpleClientHttpRequestFactory` (or JDK/Apache HTTP client factory) with explicit `Duration` timeouts in `ClientsConfig`.
3. **Dropping `X-Tenant-Id` or `X-Correlation-Id` on internal hops:**  
   Forgetting to copy headers means logs split across services and multi-tenant isolation fails. Test header forwarding explicitly with `MockRestServiceServer` as shown above.
4. **Sharing JPA `@Entity` JARs across microservices:**  
   Sharing entities couples both teams to the same schema and release window. Share **OpenAPI JSON specs** or versioned consumer DTOs instead.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 46 Prototype | Production Service |
| :--- | :--- | :--- |
| Tenant header | Trusted raw `X-Tenant-Id` header | Derived from verified JWT claims at API Gateway + resource server (Day 52) |
| Inventory store | Static `Map` inside `InventoryLookupService` | Dedicated PostgreSQL database owned exclusively by `inventory-service` |
| Resilience | Explicit timeouts + `502` mapping | Add Resilience4j circuit breaker, bulkhead, and retry on idempotent `GET` only |
| API Gateway | Conceptual edge box in diagram | Spring Cloud Gateway / Envoy / Kong enforcing TLS, rate limits, and JWT validation |

**Engineering rules applied today:**
- **Rule 1 (LLM is not source of truth):** `StockSummaryResponse` returns authoritative `availableQty` and `unitPriceInr` directly from `inventory-service`; the LLM only phrases the sentence.
- **Rule 2 (Validate inputs):** Both controllers reject malformed SKUs and missing `X-Tenant-Id` headers via Bean Validation.
- **Rule 3 (Enforce boundaries in backend code):** Service boundaries prevent `assistant-service` from ever touching inventory tables directly.
- **Rule 11 (Separate prototype vs prod):** Static seed catalog and unauthenticated `X-Tenant-Id` header are clearly flagged until Day 47 (DB) and Day 52 (JWT).
- **Rule 12 (Verify exact coordinates):** `spring-boot-starter-parent:3.5.16` and `springdoc-openapi-starter-webmvc-ui:2.10.3`.

---

## 11. Real-World Example

On a B2B wholesale grocery platform, 200 distributors query stock while warehouse clerks run bulk inventory updates. By splitting `inventory-service` (strict low-latency stock owner) from `assistant-service` (LLM phrasing and RAG), a sudden Ollama latency spike never freezes checkout or stock-update APIs. Both teams evolve independently behind `/api/v1/...` OpenAPI contracts, and `assistant-service` cannot accidentally corrupt inventory quantities.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Explain why sharing a DB between AI and inventory services breaks isolation.
2. **10 min — Architecture:** Trace headers (`X-Tenant-Id`, `X-Correlation-Id`, `Authorization`) from gateway to `assistant-service` to `inventory-service`.
3. **35 min — Coding:** Build both services with OpenAPI `2.10.3` and `RestClient` timeouts.
4. **10 min — Testing:** Run `mvn test` in both service folders and probe endpoints with `curl.exe`.
5. **10 min — Notes:** Export `/v3/api-docs` JSON from `inventory-service` and check the schema fields.

**Assignment:** Add a `/api/v1/inventory/health-contract` endpoint returning `{"version":"v1","tenantHeaderRequired":true}` and add a second SKU lookup (`GET /api/v1/assistant/stock-compare?skuA=...&skuB=...`) in `assistant-service` using `InventoryClient` without introducing any cross-service DB dependency.

### Definition of Done
- [ ] Both `inventory-service` (`:8081`) and `assistant-service` (`:8082`) start cleanly on Java 17 + Spring Boot `3.5.16`.
- [ ] `assistant-service` has zero database dependency on `inventory-service` and calls `/api/v1/inventory/{sku}` over HTTP.
- [ ] OpenAPI docs load at `/v3/api-docs` and `/swagger-ui.html`.
- [ ] `RestClientInventoryClientTest` verifies header propagation, `404`, and `502` mapping.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **Why shouldn't an AI assistant microservice query the Inventory or Billing database directly?**
   - Direct DB access breaks schema encapsulation, widens the blast radius of prompt injection or buggy queries, bypasses domain invariants, and blocks independent deployments.
2. **How do you decide between synchronous HTTP and asynchronous messaging for AI microservices?**
   - Use sync HTTP with strict timeouts for short, single-entity lookups (<500 ms) where the user waits immediately. Use async events/jobs (Kafka or `202 Accepted`) for long-running document ingestion, batch tasks, or multi-step agent runs.
3. **Why should `assistant-service` return authoritative numeric fields alongside the LLM summary?**
   - Because LLMs can paraphrase incorrectly or drop digits. Keeping structured authoritative fields from the owning microservice guarantees clients and UIs display verified backend truth.
4. **What headers must propagate across microservice hops in an enterprise AI system?**
   - `X-Correlation-Id` (for end-to-end tracing), `Authorization` (or verified service token), and tenant context (derived from authenticated JWT claims in production, never from LLM arguments).
5. **How do you handle breaking changes in a service consumed by AI agents?**
   - Publish `/api/v2/...` alongside `/api/v1/...`, version the OpenAPI specification, deprecate `v1` with clear sunset headers, and update the agent's adapter + contract tests before retiring `v1`.
