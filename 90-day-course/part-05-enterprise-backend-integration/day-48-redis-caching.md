# Day 48 — Redis Caching for AI Backends

| Field | Value |
| :--- | :--- |
| **Part** | Part V — Enterprise Backend Integration |
| **Day** | Day 48 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Redis \| Maven |
| **Deliverable** | Tenant-safe Redis cache-aside service (`tenant:{tenantId}:product:{sku}`), explicit write invalidation, version-pinned FAQ answer cache, Redis-outage fallback, and explicit non-caching guard for authorization decisions |
| **Navigation** | [← Prev: Day 47](./day-47-database-design.md) · [Index](../README.md) · [Next: Day 49 →](./day-49-kafka-ingestion.md) |

---

## 1. Concept

Database lookups and LLM inference are both expensive under load. If 500 retail buyers ask *"What is the pack size and wholesale price of SKU-OIL-1L?"* during a morning flash sale, hitting PostgreSQL and `qwen3:4b` 500 times wastes CPU, latency, and money.

**Redis caching** speeds up AI backends using four core disciplines:
1. **Cache-aside pattern:** App checks Redis first → on miss, reads DB/LLM → writes result to Redis with a **TTL** (Time-To-Live) → returns response. On update, app updates DB first, then **evicts** the cache key.
2. **Strict tenant-scoped key design:** Every key includes `tenantId`: `tenant:{tenantId}:product:{sku}`. Never use bare `product:{sku}` — that leaks Tenant A's private pricing to Tenant B!
3. **Killing stale AI answers:** Cached LLM answers go stale the moment a policy PDF is updated. Pin every AI-answer key to the **document version**: `tenant:{tenantId}:faq:v{docVersion}:{questionHash}` with a short TTL.
4. **Hard security boundary:** **NEVER cache authorization decisions across users!** Sharing `isAllowed("delete-invoice")` or caching a manager's response and serving it to an intern causes catastrophic privilege escalation. Authorization must evaluate live for the authenticated principal on every call.

**Hinglish intuition:** *Redis cache ek receptionist ke desk pe rakhi quick-reference slip jaisi hai — "Oil 1L ka pack rate kya hai?" baar-baar godown (DB) bhaagne ke bajaye desk se bata do. Lekin do golden rules yaad rakho: (1) har slip pe `tenant:{tenantId}:` likho taaki ek customer ka rate dusre ko na chala jaaye, aur (2) **permission/authorization decisions kabhi cache mat karo** — warna agar kisi employee ka access revoke hua, Redis usse phir bhi "ALLOWED" bolega!*

### When to Use Redis vs When NOT to

| Cache in Redis | NEVER Cache in Redis (Across Users) |
| :--- | :--- |
| Tenant-scoped read-mostly catalog rows (`tenant:{id}:product:{sku}`) | Authorization decisions, RBAC/ABAC checks, revoked permissions |
| Version-pinned non-personalized FAQ answers (`tenant:{id}:faq:v3:{hash}`) | User-specific billing balances, credit approvals, or live stock reservation locks |
| Short-lived rate-limit counters and deduplication keys | Unmasked PII or raw credentials/API keys |

> **Local Dev Fallback Note (Caffeine):** If you do not have Docker/Redis running locally, you can add `com.github.ben-manes.caffeine:caffeine` and activate a `@Profile("local")` in-memory `CaffeineCacheManager` for single-instance testing. Note that Caffeine is per-JVM — in multi-replica production deployments, Redis is required so invalidations apply across all pods.

---

## 2. Internals (Under the Hood)

1. **Why `StringRedisTemplate` + hardened `ObjectMapper` instead of default Java serialization?**
   - Spring's default `JdkSerializationRedisSerializer` produces unreadable binary blobs and breaks on class refactors.
   - `GenericJackson2JsonRedisSerializer` with polymorphic typing embeds `@class` metadata that widens deserialization risk if Redis is ever tampered with.
   - Storing explicit UTF-8 JSON via `StringRedisTemplate` + a strict `ObjectMapper` (with `JavaTimeModule`) works cleanly with **Java 17 `record`s**, makes keys human-readable in `redis-cli`, and avoids polymorphic deserialization hazards!
2. **Fail-open cache for reads:** Redis is an accelerator, not the database of record. Catching `DataAccessException` on `get`/`set` lets `CachedProductCatalogService` fall back to PostgreSQL cleanly when Redis blips.
3. **Update order (DB first, then `DEL`):** Writing DB first and then deleting the Redis key avoids leaving stale values forever if the write fails. (For strict consistency under heavy concurrent reads, pair short TTLs with a delayed double-delete or Redis Streams/Kafka invalidation.)
4. **Canonical key hashing:** `CacheKeyBuilder` sanitizes `tenantId` and `sku` (rejecting colons, whitespace, or wildcards like `*`) so user input cannot spoof another tenant's Redis key!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Client["Client Request (X-Tenant-Id)"] --> Auth["AuthorizationCheckService (NEVER Cached Across Users)"]
    Auth -->|"Allowed"| Svc["CachedProductCatalogService"]
    Svc -->|"1. GET tenant:alpha:product:SKU-OIL-1L"| Redis["Redis Cache (TTL 5m)"]
    Redis -.->|"Hit"| Svc
    Redis -->|"Miss / Redis Down"| Repo["ProductCatalogRepository (Source of Truth)"]
    Repo --> Svc
    Svc -->|"2. SETEX (TTL 5m)"| Redis
    Update["PUT /api/v1/catalog/SKU-OIL-1L"] --> Repo
    Update -->|"DEL tenant:alpha:product:SKU-OIL-1L"| Redis
```

### Package Tree Diff (`com.example.agentic.cache`)

```text
src/main/java/com/example/agentic/cache/
├── config/
│   └── RedisConfig.java
├── domain/
│   ├── ProductCatalogDto.java
│   └── ProductCatalogRepository.java
├── service/
│   ├── CacheKeyBuilder.java
│   ├── CachedProductCatalogService.java
│   ├── FaqAnswerCacheService.java
│   └── AuthorizationCheckService.java
└── api/
    └── ProductCacheController.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` (deltas on top of Spring Boot `3.5.16` starter)

```xml
<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-redis</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-cache</artifactId>
    </dependency>
    <!-- Optional local-only fallback when Redis is unavailable:
    <dependency>
        <groupId>com.github.ben-manes.caffeine</groupId>
        <artifactId>caffeine</artifactId>
    </dependency>
    -->
</dependencies>
```

### `src/main/resources/application.yml`

```yaml
spring:
  application:
    name: agentic-cache
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      timeout: 500ms
      connect-timeout: 500ms

app:
  cache:
    product-ttl-seconds: 300
    faq-ttl-seconds: 180
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### `config/RedisConfig.java`

```java
package com.example.agentic.cache.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Duration;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

@Configuration
@EnableCaching
public class RedisConfig {

    @Bean
    public ObjectMapper cacheObjectMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Bean
    public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory connectionFactory) {
        return new StringRedisTemplate(connectionFactory);
    }

    @Bean
    public RedisCacheManager redisCacheManager(RedisConnectionFactory connectionFactory) {
        RedisCacheConfiguration defaults = RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(Duration.ofMinutes(5))
                .disableCachingNullValues()
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()));
        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaults)
                .build();
    }
}
```

### `domain/ProductCatalogDto.java`

```java
package com.example.agentic.cache.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record ProductCatalogDto(
        String tenantId,
        String sku,
        String name,
        BigDecimal unitPriceInr,
        int packSize,
        Instant updatedAt
) {
}
```

### `domain/ProductCatalogRepository.java`

```java
package com.example.agentic.cache.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

@Repository
public class ProductCatalogRepository {

    private final Map<String, ProductCatalogDto> store = new ConcurrentHashMap<>();

    public ProductCatalogRepository() {
        store.put("tenant-alpha:SKU-OIL-1L", new ProductCatalogDto(
                "tenant-alpha", "SKU-OIL-1L", "Sunflower Oil 1L Carton",
                new BigDecimal("1620.00"), 12, Instant.parse("2026-12-26T07:00:00Z")));
        store.put("tenant-beta:SKU-OIL-1L", new ProductCatalogDto(
                "tenant-beta", "SKU-OIL-1L", "Sunflower Oil 1L Economy",
                new BigDecimal("1580.00"), 10, Instant.parse("2026-12-26T07:00:00Z")));
    }

    public Optional<ProductCatalogDto> findByTenantAndSku(String tenantId, String sku) {
        return Optional.ofNullable(store.get(tenantId + ":" + sku));
    }

    public ProductCatalogDto save(ProductCatalogDto product) {
        store.put(product.tenantId() + ":" + product.sku(), product);
        return product;
    }
}
```

### `service/CacheKeyBuilder.java`

```java
package com.example.agentic.cache.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class CacheKeyBuilder {

    private static final Pattern SAFE_TENANT = Pattern.compile("^[a-z0-9-]{2,48}$");
    private static final Pattern SAFE_SKU = Pattern.compile("^[A-Z0-9-]{3,40}$");

    public String productKey(String tenantId, String sku) {
        String normalizedTenant = normalizeTenant(tenantId);
        String normalizedSku = normalizeSku(sku);
        return "tenant:" + normalizedTenant + ":product:" + normalizedSku;
    }

    public String faqAnswerKey(String tenantId, int docVersion, String normalizedQuestion) {
        String normalizedTenant = normalizeTenant(tenantId);
        if (docVersion < 1) {
            throw new IllegalArgumentException("docVersion must be >= 1");
        }
        String hash = sha256(normalizedQuestion.trim().toLowerCase());
        return "tenant:" + normalizedTenant + ":faq:v" + docVersion + ":" + hash;
    }

    private String normalizeTenant(String tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId must not be null");
        }
        String value = tenantId.trim().toLowerCase();
        if (!SAFE_TENANT.matcher(value).matches()) {
            throw new IllegalArgumentException("Unsafe tenantId for cache key: " + value);
        }
        return value;
    }

    private String normalizeSku(String sku) {
        if (sku == null) {
            throw new IllegalArgumentException("sku must not be null");
        }
        String value = sku.trim().toUpperCase();
        if (!SAFE_SKU.matcher(value).matches()) {
            throw new IllegalArgumentException("Unsafe sku for cache key: " + value);
        }
        return value;
    }

    private String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}
```

### `service/CachedProductCatalogService.java`

```java
package com.example.agentic.cache.service;

import com.example.agentic.cache.domain.ProductCatalogDto;
import com.example.agentic.cache.domain.ProductCatalogRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class CachedProductCatalogService {

    private static final Logger log = LoggerFactory.getLogger(CachedProductCatalogService.class);

    private final ProductCatalogRepository repository;
    private final StringRedisTemplate redisTemplate;
    private final CacheKeyBuilder keyBuilder;
    private final ObjectMapper objectMapper;
    private final Duration productTtl;

    public CachedProductCatalogService(
            ProductCatalogRepository repository,
            StringRedisTemplate redisTemplate,
            CacheKeyBuilder keyBuilder,
            ObjectMapper objectMapper,
            @Value("${app.cache.product-ttl-seconds:300}") long ttlSeconds
    ) {
        this.repository = repository;
        this.redisTemplate = redisTemplate;
        this.keyBuilder = keyBuilder;
        this.objectMapper = objectMapper;
        this.productTtl = Duration.ofSeconds(ttlSeconds);
    }

    public CacheLookupResult getProduct(String tenantId, String sku) {
        String key = keyBuilder.productKey(tenantId, sku);

        String cachedJson = readSafely(key);
        if (cachedJson != null) {
            try {
                ProductCatalogDto hit = objectMapper.readValue(cachedJson, ProductCatalogDto.class);
                if (hit.tenantId().equalsIgnoreCase(tenantId.trim())) {
                    return new CacheLookupResult(hit, "HIT", key);
                }
                log.warn("cache_tenant_mismatch key={}", key);
            } catch (JsonProcessingException ex) {
                log.warn("cache_corrupt_entry key={} action=evict", key);
                evictSafely(key);
            }
        }

        ProductCatalogDto fromDb = repository.findByTenantAndSku(
                        tenantId.trim().toLowerCase(),
                        sku.trim().toUpperCase())
                .orElseThrow(() -> new NoSuchElementException("SKU not found: " + sku));

        writeSafely(key, fromDb);
        return new CacheLookupResult(fromDb, "MISS", key);
    }

    public ProductCatalogDto updatePrice(String tenantId, String sku, BigDecimal newPriceInr) {
        if (newPriceInr == null || newPriceInr.signum() <= 0) {
            throw new IllegalArgumentException("newPriceInr must be positive");
        }
        String normalizedTenant = tenantId.trim().toLowerCase();
        String normalizedSku = sku.trim().toUpperCase();
        ProductCatalogDto existing = repository.findByTenantAndSku(normalizedTenant, normalizedSku)
                .orElseThrow(() -> new NoSuchElementException("SKU not found: " + normalizedSku));

        ProductCatalogDto updated = new ProductCatalogDto(
                existing.tenantId(),
                existing.sku(),
                existing.name(),
                newPriceInr,
                existing.packSize(),
                Instant.now()
        );
        // Step 1: persist source of truth first
        ProductCatalogDto saved = repository.save(updated);
        // Step 2: invalidate exact tenant key only
        String key = keyBuilder.productKey(normalizedTenant, normalizedSku);
        evictSafely(key);
        return saved;
    }

    private String readSafely(String key) {
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (DataAccessException ex) {
            log.warn("redis_read_fallback key={} reason={}", key, ex.getMessage());
            return null;
        }
    }

    private void writeSafely(String key, ProductCatalogDto value) {
        try {
            String json = objectMapper.writeValueAsString(value);
            redisTemplate.opsForValue().set(key, json, productTtl);
        } catch (DataAccessException | JsonProcessingException ex) {
            log.warn("redis_write_skipped key={} reason={}", key, ex.getMessage());
        }
    }

    private void evictSafely(String key) {
        try {
            redisTemplate.delete(key);
        } catch (DataAccessException ex) {
            log.warn("redis_evict_failed key={} rely_on_ttl=true reason={}", key, ex.getMessage());
        }
    }

    public record CacheLookupResult(ProductCatalogDto product, String cacheStatus, String cacheKey) {
    }
}
```

### `service/FaqAnswerCacheService.java`

```java
package com.example.agentic.cache.service;

import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class FaqAnswerCacheService {

    private final StringRedisTemplate redisTemplate;
    private final CacheKeyBuilder keyBuilder;
    private final Duration faqTtl;

    public FaqAnswerCacheService(
            StringRedisTemplate redisTemplate,
            CacheKeyBuilder keyBuilder,
            @Value("${app.cache.faq-ttl-seconds:180}") long ttlSeconds
    ) {
        this.redisTemplate = redisTemplate;
        this.keyBuilder = keyBuilder;
        this.faqTtl = Duration.ofSeconds(ttlSeconds);
    }

    /**
     * Caches ONLY non-personalized, tenant-scoped FAQ answers pinned to docVersion.
     * Bumping docVersion automatically avoids serving stale AI answers after policy updates.
     */
    public String getOrCompute(
            String tenantId,
            int docVersion,
            String question,
            Supplier<String> llmAnswerSupplier
    ) {
        String key = keyBuilder.faqAnswerKey(tenantId, docVersion, question);
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null) {
                return cached;
            }
        } catch (DataAccessException ex) {
            return llmAnswerSupplier.get();
        }

        String computed = llmAnswerSupplier.get();
        try {
            redisTemplate.opsForValue().set(key, computed, faqTtl);
        } catch (DataAccessException ex) {
            // Fall through and still return fresh computed answer
        }
        return computed;
    }
}
```

### `service/AuthorizationCheckService.java`

```java
package com.example.agentic.cache.service;

import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class AuthorizationCheckService {

    /**
     * SECURITY RULE: NEVER cache authorization decisions across users in Redis.
     * Always evaluate permissions against the live security context / policy store.
     */
    public void requireRole(String authenticatedUserId, Set<String> currentRoles, String requiredRole) {
        if (authenticatedUserId == null || authenticatedUserId.isBlank()) {
            throw new SecurityException("Unauthenticated principal");
        }
        if (currentRoles == null || !currentRoles.contains(requiredRole)) {
            throw new SecurityException("User '" + authenticatedUserId + "' lacks role " + requiredRole);
        }
    }
}
```

### `api/ProductCacheController.java`

```java
package com.example.agentic.cache.api;

import com.example.agentic.cache.domain.ProductCatalogDto;
import com.example.agentic.cache.service.AuthorizationCheckService;
import com.example.agentic.cache.service.CachedProductCatalogService;
import com.example.agentic.cache.service.CachedProductCatalogService.CacheLookupResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/catalog")
public class ProductCacheController {

    private final CachedProductCatalogService cacheService;
    private final AuthorizationCheckService authorizationCheckService;

    public ProductCacheController(
            CachedProductCatalogService cacheService,
            AuthorizationCheckService authorizationCheckService
    ) {
        this.cacheService = cacheService;
        this.authorizationCheckService = authorizationCheckService;
    }

    @GetMapping("/{sku}")
    public CacheLookupResult getProduct(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @PathVariable String sku
    ) {
        return cacheService.getProduct(tenantId, sku);
    }

    @PutMapping("/{sku}")
    public ProductCatalogDto updatePrice(
            @RequestHeader("X-Tenant-Id") @NotBlank String tenantId,
            @RequestHeader("X-User-Id") @NotBlank String userId,
            @RequestHeader("X-Roles") @NotBlank String rolesHeader,
            @PathVariable String sku,
            @Valid @RequestBody UpdatePriceRequest request
    ) {
        Set<String> roles = Arrays.stream(rolesHeader.split(","))
                .map(String::trim)
                .collect(Collectors.toSet());
        // Live uncached authorization check (prototype headers replaced by JWT on Day 52)
        authorizationCheckService.requireRole(userId, roles, "CATALOG_ADMIN");
        return cacheService.updatePrice(tenantId, sku, request.newPriceInr());
    }

    public record UpdatePriceRequest(@Positive BigDecimal newPriceInr) {
    }
}
```

---

## 6. Windows Commands (Command Prompt & PowerShell)

### Start Redis via Docker & Run App (Command Prompt)

```bat
docker run --name agentic-redis -p 6379:6379 -d redis:7-alpine
mvn spring-boot:run
```

### Verify Miss → Hit → Invalidation → Miss (PowerShell)

```powershell
curl.exe -s "http://localhost:8080/api/v1/catalog/SKU-OIL-1L" -H "X-Tenant-Id: tenant-alpha"
curl.exe -s "http://localhost:8080/api/v1/catalog/SKU-OIL-1L" -H "X-Tenant-Id: tenant-alpha"
docker exec agentic-redis redis-cli TTL "tenant:tenant-alpha:product:SKU-OIL-1L"

curl.exe -s -X PUT "http://localhost:8080/api/v1/catalog/SKU-OIL-1L" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-alpha" -H "X-User-Id: admin-1" -H "X-Roles: CATALOG_ADMIN" -d "{\"newPriceInr\":1690.00}"
curl.exe -s "http://localhost:8080/api/v1/catalog/SKU-OIL-1L" -H "X-Tenant-Id: tenant-alpha"
```

---

## 7. Expected Output

First GET (cache miss):
```json
{
  "product": {
    "tenantId": "tenant-alpha",
    "sku": "SKU-OIL-1L",
    "name": "Sunflower Oil 1L Carton",
    "unitPriceInr": 1620.00,
    "packSize": 12,
    "updatedAt": "2026-12-26T07:00:00Z"
  },
  "cacheStatus": "MISS",
  "cacheKey": "tenant:tenant-alpha:product:SKU-OIL-1L"
}
```

Second GET (cache hit):
```json
{
  "product": {
    "tenantId": "tenant-alpha",
    "sku": "SKU-OIL-1L",
    "name": "Sunflower Oil 1L Carton",
    "unitPriceInr": 1620.00,
    "packSize": 12,
    "updatedAt": "2026-12-26T07:00:00Z"
  },
  "cacheStatus": "HIT",
  "cacheKey": "tenant:tenant-alpha:product:SKU-OIL-1L"
}
```

Redis TTL check:
```text
298
```

After PUT update to `1690.00`, next GET returns `"cacheStatus": "MISS"` with `"unitPriceInr": 1690.00`!

---

## 8. Tests

### `CachedProductCatalogServiceTest.java`

```java
package com.example.agentic.cache.service;

import com.example.agentic.cache.domain.ProductCatalogDto;
import com.example.agentic.cache.domain.ProductCatalogRepository;
import com.example.agentic.cache.service.CachedProductCatalogService.CacheLookupResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CachedProductCatalogServiceTest {

    @Mock
    private ProductCatalogRepository repository;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private CachedProductCatalogService service;
    private ObjectMapper objectMapper;
    private CacheKeyBuilder keyBuilder;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        keyBuilder = new CacheKeyBuilder();
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new CachedProductCatalogService(repository, redisTemplate, keyBuilder, objectMapper, 300);
    }

    @Test
    void cacheMissLoadsRepositoryAndStoresWithTtl() {
        ProductCatalogDto dto = new ProductCatalogDto(
                "tenant-alpha", "SKU-OIL-1L", "Oil", new BigDecimal("1620.00"), 12,
                Instant.parse("2026-12-26T07:00:00Z"));
        when(valueOperations.get("tenant:tenant-alpha:product:SKU-OIL-1L")).thenReturn(null);
        when(repository.findByTenantAndSku("tenant-alpha", "SKU-OIL-1L")).thenReturn(Optional.of(dto));

        CacheLookupResult result = service.getProduct("tenant-alpha", "SKU-OIL-1L");

        assertThat(result.cacheStatus()).isEqualTo("MISS");
        verify(valueOperations).set(
                eq("tenant:tenant-alpha:product:SKU-OIL-1L"),
                anyString(),
                eq(Duration.ofSeconds(300)));
    }

    @Test
    void cacheHitSkipsRepository() throws Exception {
        ProductCatalogDto dto = new ProductCatalogDto(
                "tenant-alpha", "SKU-OIL-1L", "Oil", new BigDecimal("1620.00"), 12,
                Instant.parse("2026-12-26T07:00:00Z"));
        when(valueOperations.get("tenant:tenant-alpha:product:SKU-OIL-1L"))
                .thenReturn(objectMapper.writeValueAsString(dto));

        CacheLookupResult result = service.getProduct("tenant-alpha", "SKU-OIL-1L");

        assertThat(result.cacheStatus()).isEqualTo("HIT");
        verify(repository, never()).findByTenantAndSku(anyString(), anyString());
    }

    @Test
    void updateEvictsOnlyMatchingTenantKey() {
        ProductCatalogDto existing = new ProductCatalogDto(
                "tenant-alpha", "SKU-OIL-1L", "Oil", new BigDecimal("1620.00"), 12,
                Instant.parse("2026-12-26T07:00:00Z"));
        when(repository.findByTenantAndSku("tenant-alpha", "SKU-OIL-1L")).thenReturn(Optional.of(existing));
        when(repository.save(org.mockito.ArgumentMatchers.any(ProductCatalogDto.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        service.updatePrice("tenant-alpha", "SKU-OIL-1L", new BigDecimal("1690.00"));

        verify(redisTemplate).delete("tenant:tenant-alpha:product:SKU-OIL-1L");
        verify(redisTemplate, never()).delete("tenant:tenant-beta:product:SKU-OIL-1L");
    }

    @Test
    void redisOutageFallsBackToRepositoryCleanly() {
        ProductCatalogDto dto = new ProductCatalogDto(
                "tenant-alpha", "SKU-OIL-1L", "Oil", new BigDecimal("1620.00"), 12,
                Instant.parse("2026-12-26T07:00:00Z"));
        when(valueOperations.get("tenant:tenant-alpha:product:SKU-OIL-1L"))
                .thenThrow(new RedisConnectionFailureException("Redis down"));
        when(repository.findByTenantAndSku("tenant-alpha", "SKU-OIL-1L")).thenReturn(Optional.of(dto));

        CacheLookupResult result = service.getProduct("tenant-alpha", "SKU-OIL-1L");

        assertThat(result.cacheStatus()).isEqualTo("MISS");
        assertThat(result.product().unitPriceInr()).isEqualByComparingTo("1620.00");
    }

    @Test
    void rejectsUnsafeKeyInjectionCharacters() {
        assertThatThrownBy(() -> keyBuilder.productKey("tenant-alpha:product:*", "SKU-OIL-1L"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsafe tenantId");
    }

    @Test
    void authorizationCheckNeverCachesAcrossUsers() {
        AuthorizationCheckService auth = new AuthorizationCheckService();
        assertThatThrownBy(() -> auth.requireRole("user-2", Set.of("VIEWER"), "CATALOG_ADMIN"))
                .isInstanceOf(SecurityException.class);
        verify(redisTemplate, never()).opsForValue();
    }
}
```

### `ProductCacheControllerTest.java`

```java
package com.example.agentic.cache.api;

import com.example.agentic.cache.domain.ProductCatalogDto;
import com.example.agentic.cache.service.AuthorizationCheckService;
import com.example.agentic.cache.service.CachedProductCatalogService;
import com.example.agentic.cache.service.CachedProductCatalogService.CacheLookupResult;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ProductCacheController.class)
class ProductCacheControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CachedProductCatalogService cacheService;

    @MockitoBean
    private AuthorizationCheckService authorizationCheckService;

    @Test
    void returnsCacheHitMetadata() throws Exception {
        ProductCatalogDto dto = new ProductCatalogDto(
                "tenant-alpha", "SKU-OIL-1L", "Oil", new BigDecimal("1620.00"), 12,
                Instant.parse("2026-12-26T07:00:00Z"));
        when(cacheService.getProduct("tenant-alpha", "SKU-OIL-1L"))
                .thenReturn(new CacheLookupResult(dto, "HIT", "tenant:tenant-alpha:product:SKU-OIL-1L"));

        mockMvc.perform(get("/api/v1/catalog/SKU-OIL-1L").header("X-Tenant-Id", "tenant-alpha"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cacheStatus").value("HIT"))
                .andExpect(jsonPath("$.cacheKey").value("tenant:tenant-alpha:product:SKU-OIL-1L"));
    }
}
```

---

## 9. Common Errors & Debugging

1. **Cross-tenant data leak from bare key `product:{sku}`:**  
   Using `sku` alone lets Tenant B read Tenant A's negotiated price. Always prefix with `tenant:{tenantId}:` and double-check `hit.tenantId().equalsIgnoreCase(tenantId)` on read.
2. **Stale AI answers after a policy document changes:**  
   Caching `faq:{questionHash}` without `docVersion` keeps returning obsolete refund rules until TTL expires. Always embed `v{docVersion}` in the key.
3. **`InvalidDefinitionException: Java 8 date/time type java.time.Instant not supported`:**  
   A bare `new ObjectMapper()` lacks `JavaTimeModule`. Register `new JavaTimeModule()` and disable `WRITE_DATES_AS_TIMESTAMPS`.
4. **Redis blip takes down the whole API:**  
   Uncaught `RedisConnectionFailureException` turns a cache miss into a `500` outage. Keep tight timeouts (`500ms`) and fall back to the repository on `DataAccessException`.

---

## 10. Production Considerations & Engineering Rules

| Aspect | Day 48 Implementation | Production Hardening |
| :--- | :--- | :--- |
| Authorization | `X-Roles` demo header checked live | Replace with verified JWT + `@PreAuthorize` (Day 52); still zero cross-user caching! |
| Cache stampede | Direct cache-aside | Add per-key lock or jittered TTL (±10%) so thousands of keys don't expire at the same second |
| Multi-region / eviction | Immediate `DEL` + 5m TTL | Emit Kafka invalidation events (Day 49) on price/document updates |
| Memory policy | Default Redis config | Set `maxmemory` and `maxmemory-policy allkeys-lru` on Redis server |

**Engineering rules applied today:**
- **Rule 1 (DB is source of truth):** `updatePrice` persists to repository first and evicts Redis second; Redis outage degrades speed, never correctness.
- **Rule 2 (Validate inputs):** `CacheKeyBuilder` blocks colons, wildcards, and malformed tenant/SKU strings.
- **Rule 3 (Live authorization):** `AuthorizationCheckService` explicitly bypasses Redis so permissions are never cached across users.
- **Rule 11 (Separate local fallback):** Caffeine noted for single-node local dev only; Redis used for shared distributed state.

---

## 11. Real-World Example

On a wholesale ordering assistant, distributors ask *"What is the return policy?"* hundreds of times a day. Caching the non-personalized answer under `tenant:dist-09:faq:v4:8f1c9a...` drops response latency from 1,800 ms (RAG + `qwen3:4b`) to 4 ms. When legal publishes Return Policy `v5`, the tenant's active `docVersion` flips to `5` — instantly bypassing stale `v4` answers without running dangerous `KEYS *` scans on Redis. Meanwhile, checking whether a buyer can approve a ₹5 lakh credit order always executes live with zero caching.

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Compare cache-aside keys, TTLs, and why auth checks must stay uncached.
2. **10 min — Architecture:** Trace both `MISS` → `SETEX` and `PUT` → `DEL` flows in the diagram.
3. **35 min — Coding:** Implement `CacheKeyBuilder`, `CachedProductCatalogService`, `FaqAnswerCacheService`, and `AuthorizationCheckService`.
4. **10 min — Testing:** Run `mvn test` and verify `MISS`, `HIT`, `TTL`, and invalidation against Redis.
5. **10 min — Notes:** Note one key in your workplace app that is currently missing a `tenantId` or version prefix.

**Assignment:** Write a test in `FaqAnswerCacheServiceTest` proving that bumping `docVersion` from `1` to `2` invokes `llmAnswerSupplier` again even for the exact same question string. Also remove the redundant `when(repository.save(existing))` line in your own copy of `CachedProductCatalogServiceTest` (Mockito strict stubbing check!).

### Definition of Done
- [ ] All product cache keys follow `tenant:{tenantId}:product:{sku}` with explicit TTL.
- [ ] Updating a price invalidates only that tenant's key.
- [ ] `FaqAnswerCacheService` includes `docVersion` in every key to stop stale AI answers.
- [ ] Authorization checks never read from or write to Redis.
- [ ] Redis outage falls back cleanly to the repository in tests.
- [ ] Changes committed to Git.

---

## 13. Interview Questions

1. **Why must you NEVER cache authorization decisions across users in Redis?**
   - Shared authorization entries leak privileges between roles/users and ignore instant revocations, turning a stale cache entry into a critical security breach.
2. **How do you prevent stale AI answers when a RAG source document is updated?**
   - Include the document's `version` in the cache key (`tenant:{id}:faq:v{ver}:{hash}`) and keep a bounded TTL. Updating the document increments `version` and retires old answers immediately without `KEYS *` scans.
3. **Why should `PUT` update the database first and delete Redis second (instead of updating Redis directly)?**
   - Updating Redis directly invites race conditions where two concurrent writes leave mismatched data in DB vs cache. Deleting lets the next read repopulate Redis cleanly from the committed DB state.
4. **How do you protect against cache stampede when a popular key expires?**
   - Add small random jitter to TTLs, use request coalescing / single-flight locks for expensive LLM recomputations, or proactively refresh hot keys before expiration.
5. **What is the risk of allowing raw user input inside Redis keys?**
   - Characters like `:`, whitespace, or `*` enable key collisions across tenants or pattern spoofing. Always validate segments with a strict regex and hash free-form text like FAQ questions.
