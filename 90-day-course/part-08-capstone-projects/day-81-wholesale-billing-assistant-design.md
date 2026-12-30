# Day 81 — Wholesale Billing Assistant: Domain Design, Invariants, and Deterministic Pricing

| Field | Value |
| :--- | :--- |
| **Part** | Part VIII — Capstone Projects |
| **Day** | Day 81 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Wholesale billing ER/domain model (`Product`, `Customer`, `Supplier`, `Invoice`, `InvoiceItem`, `StockMovement`), repository ports with `ConcurrentHashMap` implementations, deterministic `PricingCalculator` (`BigDecimal` + `HALF_UP`), and stock invariants |
| **Index** | [Course Index](../README.md) |
| **Previous** | [Day 80 — Advanced Integration](../part-07-advanced-agent-patterns/day-80-advanced-integration.md) |
| **Next** | [Day 82 — Billing APIs](./day-82-billing-apis.md) |

---

## 1. Concept (Simple English + Hinglish)

Welcome to **Part VIII — Capstone Projects**, where everything from Days 1–80 comes together into three realistic backend systems:
1. **Wholesale Billing Assistant** (Days 81–84)
2. **Job-Search Agent** (Days 85–86)
3. **Enterprise Document Agent** (Day 87)

Today we **design the Wholesale Billing Assistant BEFORE writing a single prompt or calling an LLM.** That ordering is deliberate. In real commerce software, an LLM is only a convenient *natural-language input layer* — the core business rules (stock, unit prices, discounts, GST/tax, and invoice totals) belong 100% to deterministic Java code.

**Hinglish intuition:**
Socho ek wholesale kirana/grain godown hai — **Sharma Traders** ko 2 bags Basmati Rice aur 5 boxes Sunflower Oil chahiye. Agar tumhara accountant (LLM) khud se price ya GST calculate karne lage aur kabhi 18% ki jagah 12% laga de ya stock check kiye bina invoice bana de, toh seedha paisa aur trust ka nuksaan hoga! Isliye pehle hum **pakka domain model, repository interfaces, stock rules, aur deterministic `PricingCalculator`** design karte hain. AI baad mein (Day 83) sirf draft intent parse karega — bill ka hisaab hamesha Java `BigDecimal` karega.

### Requirements & Use Cases

| ID | Use Case | Actor | Deterministic Rule / Guardrail |
| :--- | :--- | :--- | :--- |
| UC-1 | Maintain product catalog (SKU, price, GST rate, stock) | Store Manager | Unique SKU, price > 0, GST 0–28%, stock >= 0 |
| UC-2 | Maintain customers & suppliers (GSTIN, opt-in flag) | Store Manager | Messaging opt-in defaults to `false` |
| UC-3 | Record stock inward (from supplier) & outward (for sale/damage) | Warehouse Staff | Reject outward if `currentStock < quantity` (no negative stock) |
| UC-4 | Create `DRAFT` invoice (manual API on Day 82, AI-assisted on Day 83) | Billing Operator | Totals computed strictly by `PricingCalculator` (`BigDecimal`) |
| UC-5 | Approve / reject invoice & share via adapter (Day 84) | Approver | Human approval required; idempotency key prevents duplicate sends |

### When to Use This Design — and When NOT to

- **Use** an interface-backed domain model + `ConcurrentHashMap` repositories when building a clean MVP or capstone where you want fast unit tests today and a clean JPA/PostgreSQL swap tomorrow without rewriting business logic.
- **Do NOT** use `ConcurrentHashMap` in multi-instance production deployments — in-memory maps lose data on restart and cannot enforce distributed ACID transactions or unique SKU constraints across pods.
- **Do NOT** use `double` or `float` for money, tax, or discounts anywhere in billing code. Binary floating-point creates rounding bugs (`0.1 + 0.2 = 0.30000000000000004`). Always use `BigDecimal` with explicit `RoundingMode.HALF_UP`.

---

## 2. Internals (Under the Hood)

### Why Repository Interfaces First?

By placing `ProductRepository`, `CustomerRepository`, `SupplierRepository`, `InvoiceRepository`, and `StockMovementRepository` in `com.example.agentic.billing.repository` with zero Spring Data annotations on the domain classes (or clean mapper classes later), we follow **Ports & Adapters (Hexagonal Architecture)**:
- Day 81–84: `InMemory*Repository` backed by `ConcurrentHashMap`.
- Production swap: Add `Jpa*Repository implements *Repository` backed by Spring Data JPA + PostgreSQL + optimistic locking (`@Version`) or `SELECT ... FOR UPDATE` on product stock rows.

### Deterministic Pricing Formula (`PricingCalculator`)

For every invoice line item:
1. `grossLineAmount = unitPrice * quantity` (scaled to 2 decimals, `HALF_UP`)
2. `lineDiscountAmount = grossLineAmount * (discountPercent / 100)` (scaled to 2 decimals, `HALF_UP`)
3. `taxableAmount = grossLineAmount - lineDiscountAmount`
4. `gstAmount = taxableAmount * (gstRatePercent / 100)` (scaled to 2 decimals, `HALF_UP`)
5. `lineTotal = taxableAmount + gstAmount`

At invoice level:
- `subtotal` = sum of all `grossLineAmount`
- `totalDiscount` = sum of all `lineDiscountAmount`
- `totalTax` = sum of all `gstAmount`
- `grandTotal` = `subtotal - totalDiscount + totalTax`

> Notice why we round **per line** and sum the rounded values: invoices printed for GST accounting must reconcile visually row-by-row (`subtotal - discount + tax == grandTotal`).

### Stock Inward / Outward Invariants

1. `quantity` on any `StockMovement` must be strictly positive (`> 0`). Direction is represented by `MovementType` (`INWARD` or `OUTWARD`), never by negative numbers.
2. `INWARD` requires a valid `supplierId` (for purchases) or clear reference reason; `OUTWARD` requires `invoiceId` or dispatch reference.
3. Stock can **never** drop below `0`: `newStock = currentStock - qty >= 0`.
4. `Product.stockQuantity` is updated atomically inside the repository/service boundary — never read-modify-write unsafely from multiple threads.

---

## 3. Architecture & Request Flow

### ER / Domain Model Diagram

```mermaid
erDiagram
    SUPPLIER ||--o{ STOCK_MOVEMENT : "supplies"
    PRODUCT ||--o{ STOCK_MOVEMENT : "tracks"
    CUSTOMER ||--o{ INVOICE : "receives"
    INVOICE ||--|{ INVOICE_ITEM : "contains"
    PRODUCT ||--o{ INVOICE_ITEM : "priced as"

    PRODUCT {
        string id PK
        string sku UK
        string name
        string unit
        decimal unitPrice
        decimal gstRatePercent
        int stockQuantity
        boolean active
    }
    CUSTOMER {
        string id PK
        string name
        string gstin
        string phoneMasked
        boolean messagingOptIn
    }
    SUPPLIER {
        string id PK
        string name
        string gstin
    }
    STOCK_MOVEMENT {
        string id PK
        string productId FK
        string supplierId FK
        string movementType
        int quantity
        string reference
        instant createdAt
    }
    INVOICE {
        string id PK
        string invoiceNumber UK
        string customerId FK
        string status
        decimal subtotal
        decimal totalDiscount
        decimal totalTax
        decimal grandTotal
        instant createdAt
    }
    INVOICE_ITEM {
        string productId FK
        string productName
        int quantity
        decimal unitPrice
        decimal discountPercent
        decimal gstRatePercent
        decimal lineTotal
    }
```

### Package Tree Diff (Day 81)

```text
src/main/java/com/example/agentic/billing/
├── domain/
│   ├── Customer.java
│   ├── Invoice.java
│   ├── InvoiceItem.java
│   ├── InvoiceStatus.java
│   ├── Money.java
│   ├── MovementType.java
│   ├── PricingCalculator.java
│   ├── PricingInputLine.java
│   ├── PricingLine.java
│   ├── PricingSummary.java
│   ├── Product.java
│   ├── StockMovement.java
│   ├── Supplier.java
│   └── exception/
│       ├── BillingDomainException.java
│       ├── InsufficientStockException.java
│       ├── InvalidInvoiceStateException.java
│       └── ResourceNotFoundException.java
├── repository/
│   ├── CustomerRepository.java
│   ├── InvoiceRepository.java
│   ├── ProductRepository.java
│   ├── StockMovementRepository.java
│   └── SupplierRepository.java
└── infrastructure/
    └── persistence/
        ├── InMemoryCustomerRepository.java
        ├── InMemoryInvoiceRepository.java
        ├── InMemoryProductRepository.java
        ├── InMemoryStockMovementRepository.java
        └── InMemorySupplierRepository.java
```

---

## 4. Dependencies & Configuration

No new external libraries are required today! Day 81 uses pure Java 17 + Spring Boot `3.5.16` base starters from [Course Index](../README.md).

`pom.xml` (verify parent and Java version):

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.16</version>
    <relativePath/>
</parent>

<properties>
    <java.version>17</java.version>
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
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-test</artifactId>
        <scope>test</scope>
    </dependency>
</dependencies>
```

`src/main/resources/application.yml`:

```yaml
spring:
  application:
    name: agentic-billing-capstone

server:
  port: 8080

billing:
  currency: INR
  max-discount-percent: 30.00
  max-gst-percent: 28.00
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### Domain Exceptions

```java
package com.example.agentic.billing.domain.exception;

public class BillingDomainException extends RuntimeException {
    private final String errorCode;

    public BillingDomainException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
```

```java
package com.example.agentic.billing.domain.exception;

public class ResourceNotFoundException extends BillingDomainException {
    public ResourceNotFoundException(String resource, String id) {
        super("RESOURCE_NOT_FOUND", resource + " not found for id: " + id);
    }
}
```

```java
package com.example.agentic.billing.domain.exception;

public class InsufficientStockException extends BillingDomainException {
    public InsufficientStockException(String sku, int available, int requested) {
        super("INSUFFICIENT_STOCK",
                "Insufficient stock for SKU " + sku + ": available=" + available + ", requested=" + requested);
    }
}
```

```java
package com.example.agentic.billing.domain.exception;

public class InvalidInvoiceStateException extends BillingDomainException {
    public InvalidInvoiceStateException(String message) {
        super("INVALID_INVOICE_STATE", message);
    }
}
```

### Value Helpers & Enums

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class Money {
    public static final int SCALE = 2;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;
    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE, ROUNDING);
    public static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    private Money() {
    }

    public static BigDecimal normalize(BigDecimal value) {
        if (value == null) {
            throw new IllegalArgumentException("Monetary amount must not be null");
        }
        return value.setScale(SCALE, ROUNDING);
    }

    public static BigDecimal percentOf(BigDecimal base, BigDecimal percent) {
        return base.multiply(percent)
                .divide(ONE_HUNDRED, SCALE, ROUNDING);
    }
}
```

```java
package com.example.agentic.billing.domain;

public enum InvoiceStatus {
    DRAFT,
    PENDING_APPROVAL,
    APPROVED,
    REJECTED,
    SHARED
}
```

```java
package com.example.agentic.billing.domain;

public enum MovementType {
    INWARD,
    OUTWARD
}
```

### Domain Records (Immutable Models)

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

public record Product(
        String id,
        String sku,
        String name,
        String unit,
        BigDecimal unitPrice,
        BigDecimal gstRatePercent,
        int stockQuantity,
        boolean active,
        Instant updatedAt
) {
    public Product {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(sku, "sku is required");
        Objects.requireNonNull(name, "name is required");
        Objects.requireNonNull(unit, "unit is required");
        Objects.requireNonNull(unitPrice, "unitPrice is required");
        Objects.requireNonNull(gstRatePercent, "gstRatePercent is required");
        Objects.requireNonNull(updatedAt, "updatedAt is required");

        unitPrice = Money.normalize(unitPrice);
        gstRatePercent = Money.normalize(gstRatePercent);

        if (unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("unitPrice must be greater than zero");
        }
        if (gstRatePercent.compareTo(BigDecimal.ZERO) < 0
                || gstRatePercent.compareTo(new BigDecimal("28.00")) > 0) {
            throw new IllegalArgumentException("gstRatePercent must be between 0.00 and 28.00");
        }
        if (stockQuantity < 0) {
            throw new IllegalArgumentException("stockQuantity cannot be negative");
        }
    }

    public Product withStock(int newStockQuantity, Instant at) {
        return new Product(id, sku, name, unit, unitPrice, gstRatePercent, newStockQuantity, active, at);
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.util.Objects;

public record Customer(
        String id,
        String name,
        String gstin,
        String phoneMasked,
        boolean messagingOptIn
) {
    public Customer {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(name, "name is required");
        if (name.isBlank()) {
            throw new IllegalArgumentException("customer name must not be blank");
        }
        gstin = gstin == null ? "" : gstin.trim();
        phoneMasked = phoneMasked == null ? "" : phoneMasked.trim();
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.util.Objects;

public record Supplier(
        String id,
        String name,
        String gstin
) {
    public Supplier {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(name, "name is required");
        if (name.isBlank()) {
            throw new IllegalArgumentException("supplier name must not be blank");
        }
        gstin = gstin == null ? "" : gstin.trim();
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.time.Instant;
import java.util.Objects;

public record StockMovement(
        String id,
        String productId,
        String supplierId,
        MovementType movementType,
        int quantity,
        String reference,
        String actorId,
        Instant createdAt
) {
    public StockMovement {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(productId, "productId is required");
        Objects.requireNonNull(movementType, "movementType is required");
        Objects.requireNonNull(reference, "reference is required");
        Objects.requireNonNull(actorId, "actorId is required");
        Objects.requireNonNull(createdAt, "createdAt is required");

        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be strictly positive");
        }
        supplierId = supplierId == null ? "" : supplierId.trim();
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;
import java.util.Objects;

public record InvoiceItem(
        String productId,
        String sku,
        String productName,
        String unit,
        int quantity,
        BigDecimal unitPrice,
        BigDecimal discountPercent,
        BigDecimal gstRatePercent,
        BigDecimal grossAmount,
        BigDecimal discountAmount,
        BigDecimal taxableAmount,
        BigDecimal taxAmount,
        BigDecimal lineTotal
) {
    public InvoiceItem {
        Objects.requireNonNull(productId, "productId is required");
        Objects.requireNonNull(sku, "sku is required");
        Objects.requireNonNull(productName, "productName is required");
        Objects.requireNonNull(unit, "unit is required");
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        unitPrice = Money.normalize(unitPrice);
        discountPercent = Money.normalize(discountPercent);
        gstRatePercent = Money.normalize(gstRatePercent);
        grossAmount = Money.normalize(grossAmount);
        discountAmount = Money.normalize(discountAmount);
        taxableAmount = Money.normalize(taxableAmount);
        taxAmount = Money.normalize(taxAmount);
        lineTotal = Money.normalize(lineTotal);
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record Invoice(
        String id,
        String invoiceNumber,
        String tenantId,
        String customerId,
        String customerName,
        InvoiceStatus status,
        List<InvoiceItem> items,
        BigDecimal subtotal,
        BigDecimal totalDiscount,
        BigDecimal totalTax,
        BigDecimal grandTotal,
        String source,
        String notes,
        Instant createdAt,
        Instant updatedAt
) {
    public Invoice {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(invoiceNumber, "invoiceNumber is required");
        Objects.requireNonNull(tenantId, "tenantId is required");
        Objects.requireNonNull(customerId, "customerId is required");
        Objects.requireNonNull(customerName, "customerName is required");
        Objects.requireNonNull(status, "status is required");
        Objects.requireNonNull(items, "items are required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(updatedAt, "updatedAt is required");
        if (items.isEmpty()) {
            throw new IllegalArgumentException("invoice must contain at least one item");
        }
        items = List.copyOf(items);
        subtotal = Money.normalize(subtotal);
        totalDiscount = Money.normalize(totalDiscount);
        totalTax = Money.normalize(totalTax);
        grandTotal = Money.normalize(grandTotal);
        source = source == null ? "MANUAL_API" : source;
        notes = notes == null ? "" : notes;
    }

    public Invoice withStatus(InvoiceStatus newStatus, Instant at) {
        return new Invoice(
                id, invoiceNumber, tenantId, customerId, customerName,
                newStatus, items, subtotal, totalDiscount, totalTax, grandTotal,
                source, notes, createdAt, at
        );
    }
}
```

### Deterministic `PricingCalculator`

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;
import java.util.Objects;

public record PricingInputLine(
        Product product,
        int quantity,
        BigDecimal discountPercent
) {
    public PricingInputLine {
        Objects.requireNonNull(product, "product is required");
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be strictly positive");
        }
        discountPercent = discountPercent == null ? Money.ZERO : Money.normalize(discountPercent);
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;

public record PricingLine(
        InvoiceItem item
) {
    public BigDecimal grossAmount() {
        return item.grossAmount();
    }

    public BigDecimal discountAmount() {
        return item.discountAmount();
    }

    public BigDecimal taxAmount() {
        return item.taxAmount();
    }

    public BigDecimal lineTotal() {
        return item.lineTotal();
    }
}
```

```java
package com.example.agentic.billing.domain;

import java.math.BigDecimal;
import java.util.List;

public record PricingSummary(
        List<InvoiceItem> items,
        BigDecimal subtotal,
        BigDecimal totalDiscount,
        BigDecimal totalTax,
        BigDecimal grandTotal
) {
    public PricingSummary {
        items = List.copyOf(items);
        subtotal = Money.normalize(subtotal);
        totalDiscount = Money.normalize(totalDiscount);
        totalTax = Money.normalize(totalTax);
        grandTotal = Money.normalize(grandTotal);
    }
}
```

```java
package com.example.agentic.billing.domain;

import com.example.agentic.billing.domain.exception.BillingDomainException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Component
public class PricingCalculator {
    private static final BigDecimal DEFAULT_MAX_DISCOUNT = new BigDecimal("30.00");

    private final BigDecimal maxDiscountPercent;

    public PricingCalculator() {
        this(DEFAULT_MAX_DISCOUNT);
    }

    public PricingCalculator(BigDecimal maxDiscountPercent) {
        this.maxDiscountPercent = Money.normalize(maxDiscountPercent);
    }

    public PricingSummary calculate(List<PricingInputLine> inputLines) {
        if (inputLines == null || inputLines.isEmpty()) {
            throw new BillingDomainException("EMPTY_INVOICE_LINES", "At least one line item is required");
        }

        List<InvoiceItem> computedItems = new ArrayList<>(inputLines.size());
        BigDecimal subtotal = Money.ZERO;
        BigDecimal totalDiscount = Money.ZERO;
        BigDecimal totalTax = Money.ZERO;

        for (PricingInputLine line : inputLines) {
            PricingLine priced = calculateLine(line);
            computedItems.add(priced.item());
            subtotal = subtotal.add(priced.grossAmount());
            totalDiscount = totalDiscount.add(priced.discountAmount());
            totalTax = totalTax.add(priced.taxAmount());
        }

        BigDecimal grandTotal = subtotal.subtract(totalDiscount).add(totalTax);
        return new PricingSummary(computedItems, subtotal, totalDiscount, totalTax, grandTotal);
    }

    public PricingLine calculateLine(PricingInputLine input) {
        Product product = input.product();
        BigDecimal discountPct = input.discountPercent();
        if (discountPct.compareTo(BigDecimal.ZERO) < 0
                || discountPct.compareTo(maxDiscountPercent) > 0) {
            throw new BillingDomainException(
                    "INVALID_DISCOUNT",
                    "Discount must be between 0.00% and " + maxDiscountPercent + "% for SKU " + product.sku()
            );
        }

        BigDecimal grossAmount = Money.normalize(
                product.unitPrice().multiply(BigDecimal.valueOf(input.quantity()))
        );
        BigDecimal discountAmount = Money.percentOf(grossAmount, discountPct);
        BigDecimal taxableAmount = Money.normalize(grossAmount.subtract(discountAmount));
        BigDecimal taxAmount = Money.percentOf(taxableAmount, product.gstRatePercent());
        BigDecimal lineTotal = Money.normalize(taxableAmount.add(taxAmount));

        InvoiceItem item = new InvoiceItem(
                product.id(),
                product.sku(),
                product.name(),
                product.unit(),
                input.quantity(),
                product.unitPrice(),
                discountPct,
                product.gstRatePercent(),
                grossAmount,
                discountAmount,
                taxableAmount,
                taxAmount,
                lineTotal
        );
        return new PricingLine(item);
    }
}
```

### Repository Interfaces (Clean Swap to JPA Later)

```java
package com.example.agentic.billing.repository;

import com.example.agentic.billing.domain.Product;

import java.util.List;
import java.util.Optional;

public interface ProductRepository {
    Product save(Product product);
    Optional<Product> findById(String id);
    Optional<Product> findBySku(String sku);
    List<Product> findAll();
    void deleteById(String id);
}
```

```java
package com.example.agentic.billing.repository;

import com.example.agentic.billing.domain.Customer;

import java.util.List;
import java.util.Optional;

public interface CustomerRepository {
    Customer save(Customer customer);
    Optional<Customer> findById(String id);
    List<Customer> findAll();
}
```

```java
package com.example.agentic.billing.repository;

import com.example.agentic.billing.domain.Supplier;

import java.util.List;
import java.util.Optional;

public interface SupplierRepository {
    Supplier save(Supplier supplier);
    Optional<Supplier> findById(String id);
    List<Supplier> findAll();
}
```

```java
package com.example.agentic.billing.repository;

import com.example.agentic.billing.domain.Invoice;

import java.util.List;
import java.util.Optional;

public interface InvoiceRepository {
    Invoice save(Invoice invoice);
    Optional<Invoice> findById(String id);
    List<Invoice> findAll();
    long nextSequence();
}
```

```java
package com.example.agentic.billing.repository;

import com.example.agentic.billing.domain.StockMovement;

import java.util.List;

public interface StockMovementRepository {
    StockMovement save(StockMovement movement);
    List<StockMovement> findByProductId(String productId);
    List<StockMovement> findAll();
}
```

### In-Memory `ConcurrentHashMap` Repository Implementations

```java
package com.example.agentic.billing.infrastructure.persistence;

import com.example.agentic.billing.domain.Product;
import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.repository.ProductRepository;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryProductRepository implements ProductRepository {
    private final ConcurrentHashMap<String, Product> store = new ConcurrentHashMap<>();

    @Override
    public Product save(Product product) {
        String normalizedSku = product.sku().toUpperCase(Locale.ROOT);
        for (Product existing : store.values()) {
            if (!existing.id().equals(product.id())
                    && existing.sku().toUpperCase(Locale.ROOT).equals(normalizedSku)) {
                throw new BillingDomainException("DUPLICATE_SKU", "SKU already exists: " + product.sku());
            }
        }
        store.put(product.id(), product);
        return product;
    }

    @Override
    public Optional<Product> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public Optional<Product> findBySku(String sku) {
        if (sku == null) {
            return Optional.empty();
        }
        String normalized = sku.trim().toUpperCase(Locale.ROOT);
        return store.values().stream()
                .filter(p -> p.sku().toUpperCase(Locale.ROOT).equals(normalized))
                .findFirst();
    }

    @Override
    public List<Product> findAll() {
        List<Product> result = new ArrayList<>(store.values());
        result.sort(Comparator.comparing(Product::name));
        return result;
    }

    @Override
    public void deleteById(String id) {
        store.remove(id);
    }
}
```

```java
package com.example.agentic.billing.infrastructure.persistence;

import com.example.agentic.billing.domain.Customer;
import com.example.agentic.billing.repository.CustomerRepository;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemoryCustomerRepository implements CustomerRepository {
    private final ConcurrentHashMap<String, Customer> store = new ConcurrentHashMap<>();

    @Override
    public Customer save(Customer customer) {
        store.put(customer.id(), customer);
        return customer;
    }

    @Override
    public Optional<Customer> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public List<Customer> findAll() {
        List<Customer> result = new ArrayList<>(store.values());
        result.sort(Comparator.comparing(Customer::name));
        return result;
    }
}
```

```java
package com.example.agentic.billing.infrastructure.persistence;

import com.example.agentic.billing.domain.Supplier;
import com.example.agentic.billing.repository.SupplierRepository;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class InMemorySupplierRepository implements SupplierRepository {
    private final ConcurrentHashMap<String, Supplier> store = new ConcurrentHashMap<>();

    @Override
    public Supplier save(Supplier supplier) {
        store.put(supplier.id(), supplier);
        return supplier;
    }

    @Override
    public Optional<Supplier> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public List<Supplier> findAll() {
        List<Supplier> result = new ArrayList<>(store.values());
        result.sort(Comparator.comparing(Supplier::name));
        return result;
    }
}
```

```java
package com.example.agentic.billing.infrastructure.persistence;

import com.example.agentic.billing.domain.Invoice;
import com.example.agentic.billing.repository.InvoiceRepository;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Repository
public class InMemoryInvoiceRepository implements InvoiceRepository {
    private final ConcurrentHashMap<String, Invoice> store = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong(1000L);

    @Override
    public Invoice save(Invoice invoice) {
        store.put(invoice.id(), invoice);
        return invoice;
    }

    @Override
    public Optional<Invoice> findById(String id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public List<Invoice> findAll() {
        List<Invoice> result = new ArrayList<>(store.values());
        result.sort(Comparator.comparing(Invoice::createdAt).reversed());
        return result;
    }

    @Override
    public long nextSequence() {
        return sequence.incrementAndGet();
    }
}
```

```java
package com.example.agentic.billing.infrastructure.persistence;

import com.example.agentic.billing.domain.StockMovement;
import com.example.agentic.billing.repository.StockMovementRepository;
import org.springframework.stereotype.Repository;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Repository
public class InMemoryStockMovementRepository implements StockMovementRepository {
    private final ConcurrentHashMap<String, StockMovement> store = new ConcurrentHashMap<>();

    @Override
    public StockMovement save(StockMovement movement) {
        store.put(movement.id(), movement);
        return movement;
    }

    @Override
    public List<StockMovement> findByProductId(String productId) {
        return store.values().stream()
                .filter(m -> m.productId().equals(productId))
                .sorted(Comparator.comparing(StockMovement::createdAt))
                .collect(Collectors.toList());
    }

    @Override
    public List<StockMovement> findAll() {
        return store.values().stream()
                .sorted(Comparator.comparing(StockMovement::createdAt))
                .collect(Collectors.toList());
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Command Prompt (`cmd`)

```bat
java -version
mvn -version
mvn test -Dtest=PricingCalculatorTest
```

### PowerShell

```powershell
java -version
mvn -version
mvn test "-Dtest=PricingCalculatorTest"
```

> Note: In Windows PowerShell, quote `-Dtest=...` because unquoted dots or commas can occasionally be parsed oddly by PowerShell argument binding.

---

## 7. Expected Output

```text
[INFO] -------------------------------------------------------
[INFO]  T E S T S
[INFO] -------------------------------------------------------
[INFO] Running com.example.agentic.billing.domain.PricingCalculatorTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.08 s -- in com.example.agentic.billing.domain.PricingCalculatorTest
[INFO]
[INFO] Results:
[INFO]
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0
[INFO]
[INFO] BUILD SUCCESS
```

---

## 8. Tests (JUnit 5 — Success, Rounding, and Invariant Rejection)

```java
package com.example.agentic.billing.domain;

import com.example.agentic.billing.domain.exception.BillingDomainException;
import com.example.agentic.billing.infrastructure.persistence.InMemoryProductRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PricingCalculatorTest {

    private final PricingCalculator calculator = new PricingCalculator(new BigDecimal("25.00"));

    @Test
    void calculatesLineAndGrandTotalsWithHalfUpRounding() {
        Product rice = new Product(
                "prod-rice", "RICE-25KG", "Basmati Rice", "bag",
                new BigDecimal("1850.00"), new BigDecimal("5.00"), 20, true, Instant.now()
        );
        Product oil = new Product(
                "prod-oil", "OIL-15L", "Sunflower Oil", "box",
                new BigDecimal("1620.55"), new BigDecimal("12.00"), 15, true, Instant.now()
        );

        PricingSummary summary = calculator.calculate(List.of(
                new PricingInputLine(rice, 2, new BigDecimal("5.00")),
                new PricingInputLine(oil, 5, BigDecimal.ZERO)
        ));

        // Rice: gross 3700.00, disc 185.00, taxable 3515.00, tax 175.75, total 3690.75
        // Oil:  gross 8102.75, disc 0.00, taxable 8102.75, tax 972.33, total 9075.08
        assertEquals(new BigDecimal("11802.75"), summary.subtotal());
        assertEquals(new BigDecimal("185.00"), summary.totalDiscount());
        assertEquals(new BigDecimal("1148.08"), summary.totalTax());
        assertEquals(new BigDecimal("12765.83"), summary.grandTotal());
    }

    @Test
    void rejectsDiscountAbovePolicyMaximum() {
        Product rice = new Product(
                "prod-rice", "RICE-25KG", "Basmati Rice", "bag",
                new BigDecimal("1850.00"), new BigDecimal("5.00"), 20, true, Instant.now()
        );

        BillingDomainException ex = assertThrows(
                BillingDomainException.class,
                () -> calculator.calculate(List.of(
                        new PricingInputLine(rice, 1, new BigDecimal("40.00"))
                ))
        );
        assertEquals("INVALID_DISCOUNT", ex.getErrorCode());
    }

    @Test
    void rejectsNegativeStockOnProductConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new Product(
                "prod-1", "SKU-1", "Sugar", "bag",
                new BigDecimal("100.00"), new BigDecimal("5.00"), -1, true, Instant.now()
        ));
    }

    @Test
    void rejectsDuplicateSkuCaseInsensitive() {
        InMemoryProductRepository repo = new InMemoryProductRepository();
        repo.save(new Product(
                "prod-1", "RICE-25KG", "Basmati Rice", "bag",
                new BigDecimal("1850.00"), new BigDecimal("5.00"), 10, true, Instant.now()
        ));

        BillingDomainException ex = assertThrows(
                BillingDomainException.class,
                () -> repo.save(new Product(
                        "prod-2", "rice-25kg", "Duplicate Rice", "bag",
                        new BigDecimal("1900.00"), new BigDecimal("5.00"), 5, true, Instant.now()
                ))
        );
        assertEquals("DUPLICATE_SKU", ex.getErrorCode());
    }
}
```

---

## 9. Common Errors & Debugging

1. **`ArithmeticException: Non-terminating decimal expansion`** — Happens when dividing `BigDecimal` without scale and `RoundingMode`. Always pass both scale (`2`) and `RoundingMode.HALF_UP` via `Money.percentOf(...)`.
2. **Assertion mismatch `expected: <100.0> but was: <100.00>`** — `BigDecimal.equals()` compares scale too! Always normalize with `Money.normalize(...)` or compare via `compareTo(...) == 0`.
3. **Race condition on duplicate SKU check in `InMemoryProductRepository`** — Iterating over `store.values()` before `store.put()` is safe for single-threaded unit tests, but under concurrent writes you should synchronize SKU writes or use a PostgreSQL `UNIQUE` index on `LOWER(sku)`.
4. **Passing negative `StockMovement` quantities** — Reject `quantity <= 0` in the `StockMovement` compact constructor and express direction strictly with `MovementType.INWARD` / `OUTWARD`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Today) | Production (PostgreSQL + Multi-Pod) |
| :--- | :--- | :--- |
| Storage | `ConcurrentHashMap` | PostgreSQL with JPA/Flyway and `UNIQUE (tenant_id, sku)` |
| Concurrency | JVM memory lock (Day 82) | `@Version` optimistic lock or `SELECT ... FOR UPDATE` on product rows |
| Auditability | Basic `createdAt` | Append-only ledger (`stock_movements` never updated/deleted) |
| Tax rules | Flat GST% per product | Effective-dated HSN/SAC tax table + CGST/SGST vs IGST place-of-supply |
| Invoice numbering | `AtomicLong` | Fiscal-year DB sequence with gapless policy where legally required |

**Engineering Rules applied today:**
- **Rule 1:** LLM is NOT the source of truth for prices, stock, GST, or invoice totals (`PricingCalculator` owns math).
- **Rule 11:** Clearly separate `InMemory*Repository` prototype adapters from production PostgreSQL adapters.
- **Rule 12:** Strictly verify Java 17 + Spring Boot `3.5.16` APIs (zero Java 21 features).

---

## 11. Real-World Example

A regional wholesale grain distributor processes 400 orders a day over phone and WhatsApp. On Day 81, modeling `Product`, `Customer`, `Supplier`, `StockMovement`, and `PricingCalculator` first ensures that even when an operator later types `"2 bags of Basmati Rice and 5 boxes of Sunflower Oil for Sharma Traders"`, GST math (`5%` on rice, `12%` on refined oil), discount caps (`<= 30%`), and non-negative inventory rules cannot ever be violated.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Sketch the ER diagram on paper without looking at the lesson.
2. **10 min — Architecture:** Mark which classes belong to the domain vs infrastructure adapters.
3. **30–45 min — Coding:** Implement all domain records, repository interfaces, `InMemory*Repository` classes, and `PricingCalculator`.
4. **10 min — Testing:** Run `PricingCalculatorTest` and add 1 extra test for `0%` GST items.
5. **5–10 min — Notes:** Write down how you would swap `InMemoryProductRepository` to `JpaProductRepository`.

**Assignment:** Add a `tenantId` field to `Product` and `Customer` in your local branch so multi-tenant wholesale branches cannot share SKUs unintentionally.

**Definition of Done:**
- [ ] All domain records, exceptions, repository interfaces, and `InMemory*` adapters compile under Java 17.
- [ ] `PricingCalculator` uses `BigDecimal` + `RoundingMode.HALF_UP` (zero `double`/`float`).
- [ ] `PricingCalculatorTest` passes (success + discount cap + negative stock + duplicate SKU).
- [ ] You can explain why `InMemory*Repository` is behind interfaces and why LLM never computes totals.
- [ ] Code committed to Git with one lesson learned and one open question recorded.

---

## 13. Interview Questions (5 Crisp Q&As)

1. **Why must you use `BigDecimal` with `RoundingMode.HALF_UP` instead of `double` in billing systems?**
   Binary floating-point (`double`) cannot accurately represent base-10 fractions like `0.1` or `18.50`, causing silent rounding drift on GST and line totals. `BigDecimal` with explicit scale and `HALF_UP` gives deterministic, auditable decimal math.
2. **Why round tax per line item instead of only rounding the grand total?**
   Regulatory invoices (such as GST tax invoices) must reconcile visually line-by-line so `sum(taxable) + sum(tax) == grandTotal` with zero unexplained paisa/cent discrepancy.
3. **Why put `ProductRepository` behind an interface instead of injecting `ConcurrentHashMap` into services?**
   Ports-and-adapters keeps business rules completely decoupled from storage technology. Swapping `InMemoryProductRepository` for a PostgreSQL JPA adapter changes zero lines in `PricingCalculator` or service logic.
4. **Why model stock inward/outward with `MovementType` + positive `quantity` instead of signed integers?**
   It prevents accidental double-negation bugs, makes database `CHECK (quantity > 0)` constraints trivial, and turns `stock_movements` into a clean immutable audit ledger.
5. **Which part of the wholesale billing system should the LLM be allowed to own?**
   Only natural-language parsing into an untrusted draft intent (Day 83). Catalog lookup, stock availability, discount policy, GST math, approvals, and state transitions must stay 100% deterministic backend code.
