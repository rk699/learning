# Day 82 — Billing APIs: Deterministic Wholesale Backend Without AI

| Field | Value |
| :--- | :--- |
| **Part** | Part VIII — Capstone Projects |
| **Day** | Day 82 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Working Billing REST API **without AI**: Product CRUD, stock inward/outward (reject negative stock), customer registration, `DRAFT` invoice creation, Jakarta validation, `@RestControllerAdvice` error handling, and unit + MockMvc tests |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 81 — Wholesale Billing Assistant: Design](./day-81-wholesale-billing-assistant-design.md) |
| **Next** | [Day 83 — Add AI Assistant to Billing](./day-83-add-ai-assistant-to-billing.md) |

---

## 1. Concept (Simple English + Hinglish)

Before attaching *any* AI to a business application, build and verify the **complete deterministic backend WITHOUT AI**. On Day 82, every billing endpoint works cleanly over HTTP using plain Spring Boot, Jakarta Bean Validation, and Day 81's domain model:
- Product CRUD (`/api/v1/billing/products`)
- Customer & Supplier registration (`/api/v1/billing/customers`, `/api/v1/billing/suppliers`)
- Stock inward & outward (`/api/v1/billing/stock/movements`) — strictly rejecting negative stock
- `DRAFT` invoice creation (`/api/v1/billing/invoices`) — authoritative totals computed by `PricingCalculator`

**Hinglish intuition:**
Ghar banane se pehle strong foundation dalni padti hai — bina AI ke bhi agar tumhara Billing API galat stock block nahi karta, invalid discount reject nahi karta, ya client ke bheje hue fake `total` ko accept kar leta hai, toh AI lagane se sirf problem double ho jayegi! Isliye rule simple hai: **pehle bina AI ka 100% solid backend banao, test karo, phir Day 83 mein uske upar AI draft assistant jodo.**

### Why Build Without AI First?

- **Fallback guarantee (Rule 9):** When Ollama or your cloud LLM goes down, the entire billing system keeps serving operators via normal REST endpoints.
- **Clear security boundary:** Client requests only send `productId`, `quantity`, and optional `discountPercent`. They can **never** send `unitPrice`, `gstRatePercent`, or `grandTotal`.
- **Fast debugging:** If a tax calculation or stock test fails today, you know immediately it is a Java logic bug — not prompt drift.

### When NOT to Skip This Step

- **Never** wire LLM tool calls directly to unvalidated CRUD repositories. Expose well-tested application services (`ProductService`, `StockService`, `InvoiceService`) first, then let AI call those exact same services tomorrow.

---

## 2. Internals (Under the Hood)

### Per-Product Atomic Stock Locking

Suppose two HTTP requests try to dispatch `8` bags of Basmati Rice simultaneously when only `10` bags remain:
- Request A reads `10`, checks `10 >= 8`, sleeps, writes `2`.
- Request B reads `10`, checks `10 >= 8`, writes `2` -> **6 bags sold from thin air!**

In `StockService`, we use a per-product lock map (`ConcurrentHashMap<String, Object>` via `computeIfAbsent`) so operations on **different** products execute in parallel while inward/outward updates on the **same** product serialize cleanly:
- Read latest `Product`
- Validate `currentStock - requested >= 0`
- Save updated `Product`
- Append immutable `StockMovement`

*(In PostgreSQL production, replace this JVM lock with `SELECT ... FROM products WHERE id = ? FOR UPDATE` inside `@Transactional`!)*

### Consistent Error Responses (`@RestControllerAdvice`)

Every error returns a clean, predictable `ApiErrorResponse`:
- `400 Bad Request`: Jakarta `@Valid` field errors (`VALIDATION_FAILED`) or malformed JSON
- `404 Not Found`: `ResourceNotFoundException`
- `409 Conflict`: `InsufficientStockException`, `DUPLICATE_SKU`, or `InvalidInvoiceStateException`
- `500 Internal Server Error`: Unexpected exception (logs full stack trace server-side, returns safe generic message with **no stack trace leak**!)

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["REST Client / Operator UI"] --> ProdCtrl["ProductController"]
    Client --> StockCtrl["StockController"]
    Client --> InvCtrl["InvoiceController"]

    ProdCtrl --> ProdSvc["ProductService"]
    StockCtrl --> StockSvc["StockService (per-product lock)"]
    InvCtrl --> InvSvc["InvoiceService"]

    InvSvc --> Calc["PricingCalculator (BigDecimal HALF_UP)"]
    ProdSvc --> ProdRepo["ProductRepository"]
    StockSvc --> ProdRepo
    StockSvc --> MoveRepo["StockMovementRepository"]
    InvSvc --> ProdRepo
    InvSvc --> CustRepo["CustomerRepository"]
    InvSvc --> InvRepo["InvoiceRepository"]

    ProdCtrl -. "exceptions" .-> Advice["BillingExceptionHandler"]
    StockCtrl -. "exceptions" .-> Advice
    InvCtrl -. "exceptions" .-> Advice
```

### Package Tree Diff (Day 82)

```text
src/main/java/com/example/agentic/billing/
├── api/
│   ├── BillingExceptionHandler.java
│   ├── CustomerController.java
│   ├── InvoiceController.java
│   ├── ProductController.java
│   └── StockController.java
├── dto/
│   ├── ApiErrorResponse.java
│   ├── CreateCustomerRequest.java
│   ├── CreateInvoiceDraftRequest.java
│   ├── CreateProductRequest.java
│   ├── CreateSupplierRequest.java
│   ├── InvoiceItemRequest.java
│   ├── StockMovementRequest.java
│   └── UpdateProductRequest.java
└── service/
    ├── CustomerService.java
    ├── InvoiceService.java
    ├── ProductService.java
    └── StockService.java
```

---

## 4. Dependencies & Configuration

Same `pom.xml` as Day 81 (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-test`, parent `3.5.16`, Java `17`).

Add minimal server error hygiene in `src/main/resources/application.yml`:

```yaml
spring:
  application:
    name: agentic-billing-capstone

server:
  port: 8080
  error:
    include-stacktrace: never
    include-message: never

billing:
  currency: INR
  default-tenant-id: tenant-sharma-hq
  max-discount-percent: 30.00
  max-gst-percent: 28.00
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Request & Error DTOs

```java
package com.example.agentic.billing.dto;

import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(
        String errorCode,
        String message,
        Map<String, String> fieldErrors,
        Instant timestamp
) {
    public static ApiErrorResponse of(String errorCode, String message) {
        return new ApiErrorResponse(errorCode, message, Map.of(), Instant.now());
    }

    public static ApiErrorResponse validation(Map<String, String> fieldErrors) {
        return new ApiErrorResponse("VALIDATION_FAILED", "Request validation failed", fieldErrors, Instant.now());
    }
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record CreateProductRequest(
        @NotBlank @Size(max = 40) String sku,
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Size(max = 24) String unit,
        @NotNull @DecimalMin("0.01") BigDecimal unitPrice,
        @NotNull @DecimalMin("0.00") @DecimalMax("28.00") BigDecimal gstRatePercent,
        @Min(0) int initialStock
) {
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record UpdateProductRequest(
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Size(max = 24) String unit,
        @NotNull @DecimalMin("0.01") BigDecimal unitPrice,
        @NotNull @DecimalMin("0.00") @DecimalMax("28.00") BigDecimal gstRatePercent,
        boolean active
) {
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateCustomerRequest(
        @NotBlank @Size(max = 120) String name,
        @Size(max = 20) String gstin,
        @Size(max = 20) String phoneMasked,
        boolean messagingOptIn
) {
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateSupplierRequest(
        @NotBlank @Size(max = 120) String name,
        @Size(max = 20) String gstin
) {
}
```

```java
package com.example.agentic.billing.dto;

import com.example.agentic.billing.domain.MovementType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record StockMovementRequest(
        @NotBlank String productId,
        String supplierId,
        @NotNull MovementType movementType,
        @Min(1) int quantity,
        @NotBlank @Size(max = 120) String reference
) {
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

public record InvoiceItemRequest(
        @NotBlank String productId,
        @Min(1) int quantity,
        @DecimalMin("0.00") @DecimalMax("30.00") BigDecimal discountPercent
) {
}
```

```java
package com.example.agentic.billing.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateInvoiceDraftRequest(
        @NotBlank String customerId,
        @NotEmpty List<@Valid InvoiceItemRequest> items,
        @Size(max = 300) String notes
) {
}
```

### Services

```java
package com.example.agentic.billing.service;

import com.example.agentic.billing.domain.Product;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.dto.CreateProductRequest;
import com.example.agentic.billing.dto.UpdateProductRequest;
import com.example.agentic.billing.repository.ProductRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ProductService {
    private final ProductRepository productRepository;

    public ProductService(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    public Product create(CreateProductRequest request) {
        Product product = new Product(
                "prod-" + UUID.randomUUID().toString().substring(0, 8),
                request.sku().trim(),
                request.name().trim(),
                request.unit().trim(),
                request.unitPrice(),
                request.gstRatePercent(),
                request.initialStock(),
                true,
                Instant.now()
        );
        return productRepository.save(product);
    }

    public Product getById(String id) {
        return productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product", id));
    }

    public List<Product> listAll() {
        return productRepository.findAll();
    }

    public Product update(String id, UpdateProductRequest request) {
        Product existing = getById(id);
        Product updated = new Product(
                existing.id(),
                existing.sku(),
                request.name().trim(),
                request.unit().trim(),
                request.unitPrice(),
                request.gstRatePercent(),
                existing.stockQuantity(),
                request.active(),
                Instant.now()
        );
        return productRepository.save(updated);
    }

    public void delete(String id) {
        getById(id);
        productRepository.deleteById(id);
    }
}
```

```java
package com.example.agentic.billing.service;

import com.example.agentic.billing.domain.Customer;
import com.example.agentic.billing.domain.Supplier;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.dto.CreateCustomerRequest;
import com.example.agentic.billing.dto.CreateSupplierRequest;
import com.example.agentic.billing.repository.CustomerRepository;
import com.example.agentic.billing.repository.SupplierRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class CustomerService {
    private final CustomerRepository customerRepository;
    private final SupplierRepository supplierRepository;

    public CustomerService(CustomerRepository customerRepository, SupplierRepository supplierRepository) {
        this.customerRepository = customerRepository;
        this.supplierRepository = supplierRepository;
    }

    public Customer createCustomer(CreateCustomerRequest request) {
        Customer customer = new Customer(
                "cust-" + UUID.randomUUID().toString().substring(0, 8),
                request.name().trim(),
                request.gstin(),
                request.phoneMasked(),
                request.messagingOptIn()
        );
        return customerRepository.save(customer);
    }

    public Customer getCustomer(String id) {
        return customerRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Customer", id));
    }

    public List<Customer> listCustomers() {
        return customerRepository.findAll();
    }

    public Supplier createSupplier(CreateSupplierRequest request) {
        Supplier supplier = new Supplier(
                "sup-" + UUID.randomUUID().toString().substring(0, 8),
                request.name().trim(),
                request.gstin()
        );
        return supplierRepository.save(supplier);
    }

    public List<Supplier> listSuppliers() {
        return supplierRepository.findAll();
    }
}
```

```java
package com.example.agentic.billing.service;

import com.example.agentic.billing.domain.MovementType;
import com.example.agentic.billing.domain.Product;
import com.example.agentic.billing.domain.StockMovement;
import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.domain.exception.InsufficientStockException;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.dto.StockMovementRequest;
import com.example.agentic.billing.repository.ProductRepository;
import com.example.agentic.billing.repository.StockMovementRepository;
import com.example.agentic.billing.repository.SupplierRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class StockService {
    private final ProductRepository productRepository;
    private final SupplierRepository supplierRepository;
    private final StockMovementRepository stockMovementRepository;
    private final ConcurrentHashMap<String, Object> productLocks = new ConcurrentHashMap<>();

    public StockService(ProductRepository productRepository,
                        SupplierRepository supplierRepository,
                        StockMovementRepository stockMovementRepository) {
        this.productRepository = productRepository;
        this.supplierRepository = supplierRepository;
        this.stockMovementRepository = stockMovementRepository;
    }

    public StockMovement recordMovement(StockMovementRequest request, String actorId) {
        Object lock = productLocks.computeIfAbsent(request.productId(), key -> new Object());
        synchronized (lock) {
            Product product = productRepository.findById(request.productId())
                    .orElseThrow(() -> new ResourceNotFoundException("Product", request.productId()));

            if (request.movementType() == MovementType.INWARD
                    && request.supplierId() != null && !request.supplierId().isBlank()) {
                supplierRepository.findById(request.supplierId().trim())
                        .orElseThrow(() -> new ResourceNotFoundException("Supplier", request.supplierId()));
            }

            int updatedStock;
            if (request.movementType() == MovementType.INWARD) {
                updatedStock = Math.addExact(product.stockQuantity(), request.quantity());
            } else {
                if (product.stockQuantity() < request.quantity()) {
                    throw new InsufficientStockException(
                            product.sku(), product.stockQuantity(), request.quantity()
                    );
                }
                updatedStock = product.stockQuantity() - request.quantity();
            }

            if (updatedStock < 0) {
                throw new BillingDomainException("NEGATIVE_STOCK", "Stock cannot become negative");
            }

            Instant now = Instant.now();
            productRepository.save(product.withStock(updatedStock, now));

            StockMovement movement = new StockMovement(
                    "mov-" + UUID.randomUUID().toString().substring(0, 8),
                    product.id(),
                    request.supplierId(),
                    request.movementType(),
                    request.quantity(),
                    request.reference().trim(),
                    actorId,
                    now
            );
            return stockMovementRepository.save(movement);
        }
    }

    public List<StockMovement> listMovements(String productId) {
        if (productId == null || productId.isBlank()) {
            return stockMovementRepository.findAll();
        }
        return stockMovementRepository.findByProductId(productId);
    }
}
```

```java
package com.example.agentic.billing.service;

import com.example.agentic.billing.domain.Customer;
import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.domain.InvoiceStatus;
import com.example.agentic.billing.domain.PricingCalculator;
import com.example.agentic.billing.domain.PricingInputLine;
import com.example.agentic.billing.domain.PricingSummary;
import com.example.agentic.billing.domain.Product;
import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.domain.exception.InsufficientStockException;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.dto.CreateInvoiceDraftRequest;
import com.example.agentic.billing.dto.InvoiceItemRequest;
import com.example.agentic.billing.repository.CustomerRepository;
import com.example.agentic.billing.repository.InvoiceRepository;
import com.example.agentic.billing.repository.ProductRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.Year;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class InvoiceService {
    private final CustomerRepository customerRepository;
    private final ProductRepository productRepository;
    private final InvoiceRepository invoiceRepository;
    private final PricingCalculator pricingCalculator;
    private final String defaultTenantId;

    public InvoiceService(CustomerRepository customerRepository,
                          ProductRepository productRepository,
                          InvoiceRepository invoiceRepository,
                          PricingCalculator pricingCalculator,
                          @Value("${billing.default-tenant-id:tenant-sharma-hq}") String defaultTenantId) {
        this.customerRepository = customerRepository;
        this.productRepository = productRepository;
        this.invoiceRepository = invoiceRepository;
        this.pricingCalculator = pricingCalculator;
        this.defaultTenantId = defaultTenantId;
    }

    public Invoice createDraft(CreateInvoiceDraftRequest request, String source) {
        Customer customer = customerRepository.findById(request.customerId())
                .orElseThrow(() -> new ResourceNotFoundException("Customer", request.customerId()));

        Map<String, Integer> aggregateQtyByProduct = new HashMap<>();
        List<PricingInputLine> pricingInputs = new ArrayList<>(request.items().size());

        for (InvoiceItemRequest line : request.items()) {
            Product product = productRepository.findById(line.productId())
                    .orElseThrow(() -> new ResourceNotFoundException("Product", line.productId()));
            if (!product.active()) {
                throw new BillingDomainException("INACTIVE_PRODUCT", "Product is inactive: " + product.sku());
            }

            int totalRequested = Math.addExact(
                    aggregateQtyByProduct.getOrDefault(product.id(), 0),
                    line.quantity()
            );
            if (product.stockQuantity() < totalRequested) {
                throw new InsufficientStockException(product.sku(), product.stockQuantity(), totalRequested);
            }
            aggregateQtyByProduct.put(product.id(), totalRequested);

            pricingInputs.add(new PricingInputLine(product, line.quantity(), line.discountPercent()));
        }

        PricingSummary summary = pricingCalculator.calculate(pricingInputs);
        Instant now = Instant.now();
        String number = "INV-" + Year.now().getValue() + "-" + invoiceRepository.nextSequence();

        Invoice invoice = new Invoice(
                "inv-" + UUID.randomUUID().toString().substring(0, 8),
                number,
                defaultTenantId,
                customer.id(),
                customer.name(),
                InvoiceStatus.DRAFT,
                summary.items(),
                summary.subtotal(),
                summary.totalDiscount(),
                summary.totalTax(),
                summary.grandTotal(),
                source == null ? "MANUAL_API" : source,
                request.notes(),
                now,
                now
        );
        return invoiceRepository.save(invoice);
    }

    public Invoice getById(String id) {
        return invoiceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Invoice", id));
    }

    public List<Invoice> listAll() {
        return invoiceRepository.findAll();
    }
}
```

### Controllers & Global Exception Handler

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.domain.Product;
import com.example.agentic.billing.dto.CreateProductRequest;
import com.example.agentic.billing.dto.UpdateProductRequest;
import com.example.agentic.billing.service.ProductService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/billing/products")
public class ProductController {
    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @PostMapping
    public ResponseEntity<Product> create(@Valid @RequestBody CreateProductRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(productService.create(request));
    }

    @GetMapping
    public List<Product> list() {
        return productService.listAll();
    }

    @GetMapping("/{id}")
    public Product getById(@PathVariable String id) {
        return productService.getById(id);
    }

    @PutMapping("/{id}")
    public Product update(@PathVariable String id, @Valid @RequestBody UpdateProductRequest request) {
        return productService.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id) {
        productService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
```

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.domain.Customer;
import com.example.agentic.billing.domain.Supplier;
import com.example.agentic.billing.dto.CreateCustomerRequest;
import com.example.agentic.billing.dto.CreateSupplierRequest;
import com.example.agentic.billing.service.CustomerService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/billing")
public class CustomerController {
    private final CustomerService customerService;

    public CustomerController(CustomerService customerService) {
        this.customerService = customerService;
    }

    @PostMapping("/customers")
    public ResponseEntity<Customer> createCustomer(@Valid @RequestBody CreateCustomerRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(customerService.createCustomer(request));
    }

    @GetMapping("/customers")
    public List<Customer> listCustomers() {
        return customerService.listCustomers();
    }

    @PostMapping("/suppliers")
    public ResponseEntity<Supplier> createSupplier(@Valid @RequestBody CreateSupplierRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(customerService.createSupplier(request));
    }

    @GetMapping("/suppliers")
    public List<Supplier> listSuppliers() {
        return customerService.listSuppliers();
    }
}
```

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.domain.StockMovement;
import com.example.agentic.billing.dto.StockMovementRequest;
import com.example.agentic.billing.service.StockService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/billing/stock")
public class StockController {
    private final StockService stockService;

    public StockController(StockService stockService) {
        this.stockService = stockService;
    }

    @PostMapping("/movements")
    public ResponseEntity<StockMovement> recordMovement(
            @Valid @RequestBody StockMovementRequest request,
            @RequestHeader(value = "X-Actor-Id", defaultValue = "operator-local") String actorId
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(stockService.recordMovement(request, actorId));
    }

    @GetMapping("/movements")
    public List<StockMovement> listMovements(@RequestParam(required = false) String productId) {
        return stockService.listMovements(productId);
    }
}
```

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.dto.CreateInvoiceDraftRequest;
import com.example.agentic.billing.service.InvoiceService;
import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/billing/invoices")
public class InvoiceController {
    private final InvoiceService invoiceService;

    public InvoiceController(InvoiceService invoiceService) {
        this.invoiceService = invoiceService;
    }

    @PostMapping
    public ResponseEntity<Invoice> createDraft(@Valid @RequestBody CreateInvoiceDraftRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(invoiceService.createDraft(request, "MANUAL_API"));
    }

    @GetMapping("/{id}")
    public Invoice getById(@PathVariable String id) {
        return invoiceService.getById(id);
    }

    @GetMapping
    public List<Invoice> list() {
        return invoiceService.listAll();
    }
}
```

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.domain.exception.InsufficientStockException;
import com.example.agentic.billing.domain.exception.InvalidInvoiceStateException;
import com.example.agentic.billing.domain.exception.ResourceNotFoundException;
import com.example.agentic.billing.dto.ApiErrorResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class BillingExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(BillingExceptionHandler.class);

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNotFound(ResourceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler({InsufficientStockException.class, InvalidInvoiceStateException.class})
    public ResponseEntity<ApiErrorResponse> handleConflict(BillingDomainException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiErrorResponse.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(BillingDomainException.class)
    public ResponseEntity<ApiErrorResponse> handleDomain(BillingDomainException ex) {
        HttpStatus status = switch (ex.getErrorCode()) {
            case "DUPLICATE_SKU" -> HttpStatus.CONFLICT;
            case "FORBIDDEN_ROLE" -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status)
                .body(ApiErrorResponse.of(ex.getErrorCode(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError err : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(err.getField(), err.getDefaultMessage());
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.validation(fieldErrors));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleUnreadable(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiErrorResponse.of("MALFORMED_JSON", "Request body could not be parsed"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex) {
        log.error("Unhandled billing API failure", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiErrorResponse.of("INTERNAL_ERROR", "An unexpected error occurred"));
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

Start the app in one terminal (`mvn spring-boot:run`), then execute the `curl.exe` checks:

### Command Prompt (`cmd`)

```bat
mvn test -Dtest=StockServiceTest,BillingApiMockMvcTest

curl.exe -s -X POST http://localhost:8080/api/v1/billing/products ^
  -H "Content-Type: application/json" ^
  -d "{\"sku\":\"RICE-25KG\",\"name\":\"Basmati Rice\",\"unit\":\"bag\",\"unitPrice\":1850.00,\"gstRatePercent\":5.00,\"initialStock\":10}"

curl.exe -s -X POST http://localhost:8080/api/v1/billing/customers ^
  -H "Content-Type: application/json" ^
  -d "{\"name\":\"Sharma Traders\",\"gstin\":\"27AABCU9603R1ZM\",\"phoneMasked\":\"+91-XXXX-1024\",\"messagingOptIn\":false}"

curl.exe -s -X POST http://localhost:8080/api/v1/billing/stock/movements ^
  -H "Content-Type: application/json" ^
  -d "{\"productId\":\"REPLACE_PRODUCT_ID\",\"movementType\":\"OUTWARD\",\"quantity\":25,\"reference\":\"SO-900\"}"
```

### PowerShell

```powershell
mvn test "-Dtest=StockServiceTest,BillingApiMockMvcTest"

curl.exe -s -X POST http://localhost:8080/api/v1/billing/products `
  -H "Content-Type: application/json" `
  -d '{"sku":"RICE-25KG","name":"Basmati Rice","unit":"bag","unitPrice":1850.00,"gstRatePercent":5.00,"initialStock":10}'
```

---

## 7. Expected Output

Product created (`201 Created`):

```json
{
  "id": "prod-a1b2c3d4",
  "sku": "RICE-25KG",
  "name": "Basmati Rice",
  "unit": "bag",
  "unitPrice": 1850.00,
  "gstRatePercent": 5.00,
  "stockQuantity": 10,
  "active": true,
  "updatedAt": "2026-12-26T07:10:00Z"
}
```

Outward movement exceeding stock (`409 Conflict`):

```json
{
  "errorCode": "INSUFFICIENT_STOCK",
  "message": "Insufficient stock for SKU RICE-25KG: available=10, requested=25",
  "fieldErrors": {},
  "timestamp": "2026-12-26T07:11:00Z"
}
```

---

## 8. Tests (Unit + `@WebMvcTest` MockMvc with `@MockitoBean`)

```java
package com.example.agentic.billing.service;

import com.example.agentic.billing.domain.MovementType;
import com.example.agentic.billing.domain.Product;
import com.example.agentic.billing.domain.StockMovement;
import com.example.agentic.billing.domain.exception.InsufficientStockException;
import com.example.agentic.billing.dto.StockMovementRequest;
import com.example.agentic.billing.infrastructure.persistence.InMemoryProductRepository;
import com.example.agentic.billing.infrastructure.persistence.InMemoryStockMovementRepository;
import com.example.agentic.billing.infrastructure.persistence.InMemorySupplierRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StockServiceTest {
    private InMemoryProductRepository productRepo;
    private StockService stockService;

    @BeforeEach
    void setUp() {
        productRepo = new InMemoryProductRepository();
        stockService = new StockService(
                productRepo,
                new InMemorySupplierRepository(),
                new InMemoryStockMovementRepository()
        );
        productRepo.save(new Product(
                "prod-rice", "RICE-25KG", "Basmati Rice", "bag",
                new BigDecimal("1850.00"), new BigDecimal("5.00"), 10, true, Instant.now()
        ));
    }

    @Test
    void recordsInwardAndOutwardMovementsSafely() {
        StockMovement in = stockService.recordMovement(
                new StockMovementRequest("prod-rice", null, MovementType.INWARD, 5, "PO-101"),
                "warehouse-1"
        );
        assertEquals(MovementType.INWARD, in.movementType());
        assertEquals(15, productRepo.findById("prod-rice").orElseThrow().stockQuantity());

        stockService.recordMovement(
                new StockMovementRequest("prod-rice", null, MovementType.OUTWARD, 4, "INV-1001"),
                "warehouse-1"
        );
        assertEquals(11, productRepo.findById("prod-rice").orElseThrow().stockQuantity());
    }

    @Test
    void rejectsOutwardMovementThatWouldMakeStockNegative() {
        assertThrows(InsufficientStockException.class, () -> stockService.recordMovement(
                new StockMovementRequest("prod-rice", null, MovementType.OUTWARD, 11, "INV-1002"),
                "warehouse-1"
        ));
        assertEquals(10, productRepo.findById("prod-rice").orElseThrow().stockQuantity());
    }
}
```

```java
package com.example.agentic.billing.api;

import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.domain.InvoiceItem;
import com.example.agentic.billing.domain.InvoiceStatus;
import com.example.agentic.billing.domain.exception.InsufficientStockException;
import com.example.agentic.billing.service.InvoiceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InvoiceController.class)
@Import(BillingExceptionHandler.class)
class BillingApiMockMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InvoiceService invoiceService;

    @Test
    void createsDraftInvoiceWithServerComputedTotals() throws Exception {
        InvoiceItem item = new InvoiceItem(
                "prod-rice", "RICE-25KG", "Basmati Rice", "bag", 2,
                new BigDecimal("1850.00"), new BigDecimal("0.00"), new BigDecimal("5.00"),
                new BigDecimal("3700.00"), new BigDecimal("0.00"),
                new BigDecimal("3700.00"), new BigDecimal("185.00"), new BigDecimal("3885.00")
        );
        Invoice draft = new Invoice(
                "inv-1", "INV-2026-1001", "tenant-sharma-hq", "cust-1", "Sharma Traders",
                InvoiceStatus.DRAFT, List.of(item),
                new BigDecimal("3700.00"), new BigDecimal("0.00"),
                new BigDecimal("185.00"), new BigDecimal("3885.00"),
                "MANUAL_API", "", Instant.now(), Instant.now()
        );
        when(invoiceService.createDraft(any(), eq("MANUAL_API"))).thenReturn(draft);

        String body = """
                {
                  "customerId": "cust-1",
                  "items": [
                    { "productId": "prod-rice", "quantity": 2, "discountPercent": 0.00 }
                  ]
                }
                """;

        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.totalTax").value(185.00))
                .andExpect(jsonPath("$.grandTotal").value(3885.00));
    }

    @Test
    void rejectsInvalidQuantityWith400ValidationError() throws Exception {
        String body = """
                {
                  "customerId": "cust-1",
                  "items": [
                    { "productId": "prod-rice", "quantity": 0, "discountPercent": 0.00 }
                  ]
                }
                """;

        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
    }

    @Test
    void returns409WhenStockInsufficient() throws Exception {
        when(invoiceService.createDraft(any(), eq("MANUAL_API")))
                .thenThrow(new InsufficientStockException("RICE-25KG", 2, 10));

        String body = """
                {
                  "customerId": "cust-1",
                  "items": [
                    { "productId": "prod-rice", "quantity": 10, "discountPercent": 0.00 }
                  ]
                }
                """;

        mockMvc.perform(post("/api/v1/billing/invoices")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_STOCK"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **`MethodArgumentNotValidException` missing nested item errors** — Happens if you forget `@Valid` inside `List<@Valid InvoiceItemRequest> items`. Without element-level `@Valid`, Jakarta skips item validation.
2. **Double-counted product stock bypass** — Suppose an invoice passes two separate lines for the *same* `productId` (`qty: 6` and `qty: 6` when stock is `10`). `InvoiceService` catches this by summing into `aggregateQtyByProduct`.
3. **Deprecated `@MockBean` compile error in Spring Boot 3.5.16** — Use `@MockitoBean` from `org.springframework.test.context.bean.override.mockito.MockitoBean`.
4. **Leaking stack traces in 500 responses** — Ensure `server.error.include-stacktrace: never` AND handle `Exception.class` explicitly in `BillingExceptionHandler`.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Day 82) | Production |
| :--- | :--- | :--- |
| Stock deduction | `synchronized` per-product JVM lock | `@Transactional` + `SELECT ... FOR UPDATE` or atomic `UPDATE products SET stock = stock - ? WHERE id = ? AND stock >= ?` |
| Auth | `X-Actor-Id` header default | Verified JWT / Spring Security `SecurityContextHolder` (never trust raw headers from internet!) |
| Draft vs stock reservation | Checks available stock on `DRAFT` | Soft-reserve stock with TTL or deduct strictly on `APPROVED` invoice commit |
| Pagination | `List<Product>` | `Pageable` cursor/offset pagination to protect memory |

**Engineering Rules applied today:**
- **Rule 1:** Backend computes every price, GST, and total (`CreateInvoiceDraftRequest` has NO price or total fields!).
- **Rule 2:** Strict Jakarta Bean Validation on every incoming payload.
- **Rule 9:** Full deterministic backend works completely independently of Ollama/LLMs.

---

## 11. Real-World Example

During a busy Saturday billing rush, two warehouse operators simultaneously dispatch `RICE-25KG` while a third drafts a bulk invoice. With `StockService` locking per product and `InvoiceService` aggregating duplicate line SKUs, negative inventory is structurally impossible, and every rejection returns an actionable `409 Conflict` JSON payload that UIs can render clearly.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Trace every HTTP status code (`201`, `400`, `404`, `409`, `500`).
2. **10 min — Architecture:** Walk through `InvoiceController -> InvoiceService -> PricingCalculator`.
3. **30–45 min — Coding:** Add DTOs, services, controllers, and `BillingExceptionHandler`.
4. **10 min — Testing:** Run `StockServiceTest` and `BillingApiMockMvcTest`; also test `curl.exe` manually.
5. **5–10 min — Notes:** Document the difference between checking stock on `DRAFT` vs deducting on `APPROVE`.

**Assignment:** Add a `@Test` verifying that passing two lines for the same `productId` (`qty: 6` + `qty: 6` when stock is `10`) throws `InsufficientStockException`.

**Definition of Done:**
- [ ] Product CRUD, customer/supplier creation, stock inward/outward, and `DRAFT` invoice endpoints compile and run with **zero AI dependency**.
- [ ] Negative stock is rejected with `409 Conflict`.
- [ ] Request DTOs do not accept client-supplied prices, tax rates, or grand totals.
- [ ] Unit tests + `@WebMvcTest` with `@MockitoBean` pass.
- [ ] Code committed to Git with notes.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Why omit `unitPrice` and `grandTotal` from `CreateInvoiceDraftRequest`?**
   So clients (and later LLMs) cannot tamper with prices, GST rates, or totals. The server always resolves authoritative catalog prices and computes totals via `PricingCalculator`.
2. **Why validate both `@Valid` on the list field and `@Valid` on the generic type parameter `List<@Valid InvoiceItemRequest>`?**
   `@NotEmpty` validates that the list has elements, whereas `@Valid` on the element type tells Jakarta Bean Validation to recurse into every `InvoiceItemRequest`.
3. **How do you prevent negative stock under concurrent requests in PostgreSQL vs in-memory?**
   In-memory uses per-product JVM locking; PostgreSQL uses a conditional atomic `UPDATE ... WHERE stock_qty >= :qty` (checking affected row count == 1) or pessimistic locking (`SELECT ... FOR UPDATE`) inside `@Transactional`.
4. **Why return `409 Conflict` for `InsufficientStockException` instead of `400 Bad Request`?**
   The JSON syntax and schema are valid (`quantity >= 1`), but the request conflicts with the *current server resource state* (available stock). `409 Conflict` accurately signals a business-state collision.
5. **Why use `@MockitoBean` in Spring Boot 3.5.16 tests?**
   Spring Framework 6.2 / Spring Boot 3.4+ deprecated `@MockBean` in favor of `@MockitoBean` (`org.springframework.test.context.bean.override.mockito.MockitoBean`), which works consistently across slice and context tests.
