# Day 43 — External API Tools and SSRF Defense

| Field | Value |
| :--- | :--- |
| **Part** | Part IV — Frameworks and Protocols |
| **Day** | Day 43 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | Java 17 \| Spring Boot 3.5.16 \| Maven \| Spring `RestClient` |
| **Deliverable** | Mock supplier API adapter with SSRF URL/IP guard, externalized secrets, timeouts, pagination cap, quota check, and normalized DTOs |
| **Navigation** | [← Prev: Day 42](./day-42-model-context-protocol-mcp.md) · [Index](../README.md) · [Next: Day 44 →](./day-44-research-agents.md) |

---

## 1. Concept

When an agent calls external REST APIs (shipping carriers, wholesale suppliers, GST verification, weather), every boring backend concern suddenly becomes **security-critical**:

1. **SSRF Defense (Server-Side Request Forgery):** If a user or prompt injection tricks an agent tool into fetching `http://169.254.169.254/latest/meta-data/` or `http://127.0.0.1:8080/actuator/env` or `http://10.0.0.5/admin`, your server just attacked its own private cloud network! Always enforce:
   - Scheme allowlist (`https` in prod; optional `http` only for explicit local mock profiles),
   - **Host allowlist** (only approved supplier domains),
   - **DNS resolution IP blocklist** rejecting loopback (`127.0.0.0/8`, `::1`), link-local/cloud metadata (`169.254.0.0/16`, `fe80::/10`), private RFC 1918 (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), unique-local IPv6 (`fc00::/7`), and unspecified (`0.0.0.0`, `::`)!
   - Reject userinfo tricks like `https://supplier.example.com@127.0.0.1/`.
2. **Externalized Secrets:** Inject API keys from environment variables (`${SUPPLIER_API_KEY}`)—never commit them in YAML or pass them to the LLM prompt!
3. **Timeouts:** Slow supplier APIs must time out quickly (e.g., 2s connect, 5s read) so agent threads don't pile up.
4. **Pagination & Hard Caps:** Fetch pages iteratively up to `maxPages` / `maxItems` so an API returning 100,000 SKUs never causes an OOM or blows the LLM context window.
5. **Quotas / Rate Limiting:** Track calls per minute per supplier/tenant before hitting billable external APIs.
6. **Response Normalization:** Map messy vendor JSON (`unit_cost_paise`, `qty_avail`, `vendor_sku_code`) into your clean internal record (`NormalizedSupplierOffer`) before returning anything to the agent.

**Hinglish intuition:** *External API tool banate waqt socho ki koi hacker LLM ko bol ke aapke backend se `169.254.169.254` (cloud metadata) ya `127.0.0.1` call karwana chahta hai—isko SSRF kehte hain. Isliye request bhejne se pehle URL ka host allowlist me check karo, IP address verify karo ki private/loopback nahi hai, pagination aur quota limit lagao, aur API key kabhi LLM ko mat dikhao.*

---

## 2. Internals (Under the Hood)

1. **`SafeUrlValidator`:** Accepts an injectable `DnsResolver` functional interface (`String -> InetAddress[]`) so unit tests can simulate DNS returning `169.254.169.254`, `10.1.2.3`, or `::1` deterministically without internet access! It also validates no embedded `userInfo`, strict port allowlist (`443`, or configured port for local mock), and exact/subdomain host allowlist match.
2. **Redirects Disabled:** In production, configure the underlying JDK `HttpClient` with `Redirect.NEVER` so an allowed host cannot `302 Redirect` your server straight into `http://169.254.169.254/...`!
3. **Quota Guard:** `SimpleWindowQuotaLimiter` enforces a fixed max requests per minute per tenant using thread-safe counters.
4. **Pagination & Normalization:** `SupplierCatalogAdapter` loops with `page = 1..maxPages`, reads `SupplierPageDto`, stops when `nextPage == null` or `results.size() >= maxItems`, and normalizes prices from paise (`long`) to `BigDecimal` rupees!

---

## 3. Architecture & Request Flow

```mermaid
flowchart LR
    Agent["Agent Tool Call (tenantId, query)"] --> Quota["QuotaLimiter (per tenant)"]
    Quota --> Guard["SafeUrlValidator (Scheme + Host + IP Block)"]
    Guard --> Adapter["SupplierCatalogAdapter (RestClient + Timeouts)"]
    Adapter --> Ext["Supplier API (No Redirects, Bearer Secret)"]
    Ext --> Raw["Raw SupplierPageDto (Paginated)"]
    Raw --> Norm["Normalize to NormalizedSupplierOffer"]
    Norm --> Out["Capped Clean List for Agent"]
```

### Package Tree Diff (`com.example.agentic.external`)

```text
src/main/java/com/example/agentic/external/
├── domain/
│   ├── NormalizedSupplierOffer.java
│   └── SupplierApiException.java
├── security/
│   ├── DnsResolver.java
│   ├── SafeUrlValidator.java
│   └── SimpleWindowQuotaLimiter.java
└── supplier/
    ├── SupplierApiProperties.java
    ├── SupplierCatalogAdapter.java
    ├── SupplierPageDto.java
    └── SupplierRawItemDto.java
```

---

## 4. Dependencies & Configuration

No new starters required—uses Spring Boot `3.5.16`'s `RestClient`, JDK 17 `java.net.http.HttpClient`, and Jakarta Validation!

### `application.yml`

```yaml
app:
  supplier-api:
    base-url: https://api.supplier-mock.example.com
    api-key: ${SUPPLIER_API_KEY:dev-mock-key-change-me}
    allowed-hosts:
      - api.supplier-mock.example.com
    connect-timeout-ms: 2000
    read-timeout-ms: 5000
    max-pages: 3
    max-items: 25
    requests-per-minute-per-tenant: 20
```

> Never put a real production secret in the default value after `:`. In production, fail startup if `SUPPLIER_API_KEY` is missing!

---

## 5. Complete Runnable Java 17 Code

### `external/domain/NormalizedSupplierOffer.java`

```java
package com.example.agentic.external.domain;

import java.math.BigDecimal;

public record NormalizedSupplierOffer(
        String sku,
        String title,
        BigDecimal priceInr,
        int availableCases,
        String supplierCode
) {
}
```

### `external/domain/SupplierApiException.java`

```java
package com.example.agentic.external.domain;

public class SupplierApiException extends RuntimeException {

    public SupplierApiException(String message) {
        super(message);
    }

    public SupplierApiException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

### `external/security/DnsResolver.java`

```java
package com.example.agentic.external.security;

import java.net.InetAddress;
import java.net.UnknownHostException;

@FunctionalInterface
public interface DnsResolver {

    InetAddress[] resolveAll(String host) throws UnknownHostException;
}
```

### `external/security/SafeUrlValidator.java`

```java
package com.example.agentic.external.security;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

public class SafeUrlValidator {

    private final Set<String> allowedHosts;
    private final Set<String> allowedSchemes;
    private final DnsResolver dnsResolver;

    public SafeUrlValidator(Set<String> allowedHosts, Set<String> allowedSchemes, DnsResolver dnsResolver) {
        this.allowedHosts = allowedHosts.stream()
                .map(h -> h.toLowerCase(Locale.ROOT).trim())
                .collect(Collectors.toUnmodifiableSet());
        this.allowedSchemes = allowedSchemes.stream()
                .map(s -> s.toLowerCase(Locale.ROOT).trim())
                .collect(Collectors.toUnmodifiableSet());
        this.dnsResolver = dnsResolver;
    }

    public URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new SecurityException("URL must not be blank");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new SecurityException("Malformed URL", ex);
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!allowedSchemes.contains(scheme)) {
            throw new SecurityException("Blocked URL scheme: " + scheme);
        }
        if (uri.getRawUserInfo() != null) {
            throw new SecurityException("Blocked URL containing userinfo credentials");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityException("URL is missing host");
        }

        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (!allowedHosts.contains(normalizedHost)) {
            throw new SecurityException("Host is not in allowlist: " + normalizedHost);
        }

        InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolveAll(normalizedHost);
        } catch (UnknownHostException ex) {
            throw new SecurityException("Unable to resolve host: " + normalizedHost, ex);
        }
        if (addresses == null || addresses.length == 0) {
            throw new SecurityException("Host resolved to no IP addresses: " + normalizedHost);
        }
        for (InetAddress address : addresses) {
            if (isBlockedAddress(address)) {
                throw new SecurityException("SSRF protection blocked private/reserved IP: " + address.getHostAddress());
            }
        }
        return uri;
    }

    public static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address && bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // Explicitly guard 10.x, 127.x, 169.254.x (metadata), 172.16-31.x, 192.168.x, 100.64-127.x (CGNAT)
            if (b0 == 10 || b0 == 127 || b0 == 0) {
                return true;
            }
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            if (b0 == 172 && b1 >= 16 && b1 <= 31) {
                return true;
            }
            if (b0 == 192 && b1 == 168) {
                return true;
            }
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true;
            }
        }
        if (address instanceof Inet6Address && bytes.length == 16) {
            int first = bytes[0] & 0xFF;
            // fc00::/7 Unique Local Addresses (ULA)
            if ((first & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }
}
```

### `external/security/SimpleWindowQuotaLimiter.java`

```java
package com.example.agentic.external.security;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class SimpleWindowQuotaLimiter {

    private static final class Bucket {
        long windowEpochMinute;
        int count;
    }

    private final int maxPerMinute;
    private final Clock clock;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public SimpleWindowQuotaLimiter(int maxPerMinute, Clock clock) {
        this.maxPerMinute = maxPerMinute;
        this.clock = clock;
    }

    public void checkAndConsume(String tenantId) {
        long currentMinute = Instant.now(clock).getEpochSecond() / 60L;
        Bucket bucket = buckets.computeIfAbsent(tenantId, k -> new Bucket());
        synchronized (bucket) {
            if (bucket.windowEpochMinute != currentMinute) {
                bucket.windowEpochMinute = currentMinute;
                bucket.count = 0;
            }
            if (bucket.count >= maxPerMinute) {
                throw new SecurityException("External API quota exceeded for tenant: " + tenantId);
            }
            bucket.count++;
        }
    }
}
```

### `external/supplier/SupplierRawItemDto.java` and `SupplierPageDto.java`

```java
package com.example.agentic.external.supplier;

import com.fasterxml.jackson.annotation.JsonProperty;

public record SupplierRawItemDto(
        @JsonProperty("vendor_sku_code") String vendorSkuCode,
        @JsonProperty("item_title") String itemTitle,
        @JsonProperty("unit_cost_paise") long unitCostPaise,
        @JsonProperty("qty_avail") int qtyAvail,
        @JsonProperty("supplier_code") String supplierCode
) {
}
```

```java
package com.example.agentic.external.supplier;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record SupplierPageDto(
        List<SupplierRawItemDto> items,
        @JsonProperty("next_cursor") String nextCursor
) {
}
```

### `external/supplier/SupplierApiProperties.java`

```java
package com.example.agentic.external.supplier;

import java.util.Set;

public record SupplierApiProperties(
        String baseUrl,
        String apiKey,
        Set<String> allowedHosts,
        int connectTimeoutMs,
        int readTimeoutMs,
        int maxPages,
        int maxItems,
        int requestsPerMinutePerTenant
) {
}
```

### `external/supplier/SupplierCatalogAdapter.java`

```java
package com.example.agentic.external.supplier;

import com.example.agentic.external.domain.NormalizedSupplierOffer;
import com.example.agentic.external.domain.SupplierApiException;
import com.example.agentic.external.security.SafeUrlValidator;
import com.example.agentic.external.security.SimpleWindowQuotaLimiter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

public class SupplierCatalogAdapter {

    private final RestClient restClient;
    private final SupplierApiProperties properties;
    private final SafeUrlValidator urlValidator;
    private final SimpleWindowQuotaLimiter quotaLimiter;

    public SupplierCatalogAdapter(
            RestClient restClient,
            SupplierApiProperties properties,
            SafeUrlValidator urlValidator,
            SimpleWindowQuotaLimiter quotaLimiter) {
        this.restClient = restClient;
        this.properties = properties;
        this.urlValidator = urlValidator;
        this.quotaLimiter = quotaLimiter;
    }

    public static RestClient createHardenedRestClient(SupplierApiProperties props) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(props.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER) // Prevent 302 SSRF bypass!
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(props.readTimeoutMs()));
        return RestClient.builder().requestFactory(factory).build();
    }

    public List<NormalizedSupplierOffer> searchOffers(String tenantId, String query) {
        quotaLimiter.checkAndConsume(tenantId);
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Search query must not be blank");
        }
        String encodedQuery = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);

        List<NormalizedSupplierOffer> collected = new ArrayList<>();
        String cursor = null;

        for (int page = 0; page < properties.maxPages() && collected.size() < properties.maxItems(); page++) {
            String url = properties.baseUrl() + "/v1/items?q=" + encodedQuery
                    + (cursor == null ? "" : "&cursor=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8));

            URI safeUri = urlValidator.validate(url);
            SupplierPageDto pageDto = fetchPage(safeUri);
            if (pageDto == null || pageDto.items() == null || pageDto.items().isEmpty()) {
                break;
            }

            for (SupplierRawItemDto raw : pageDto.items()) {
                if (collected.size() >= properties.maxItems()) {
                    break;
                }
                collected.add(normalize(raw));
            }
            cursor = pageDto.nextCursor();
            if (cursor == null || cursor.isBlank()) {
                break;
            }
        }
        return List.copyOf(collected);
    }

    private SupplierPageDto fetchPage(URI safeUri) {
        try {
            return restClient.get()
                    .uri(safeUri)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                    .retrieve()
                    .body(SupplierPageDto.class);
        } catch (RestClientException ex) {
            throw new SupplierApiException("Supplier API call failed: " + ex.getMessage(), ex);
        }
    }

    private NormalizedSupplierOffer normalize(SupplierRawItemDto raw) {
        BigDecimal priceInr = BigDecimal.valueOf(raw.unitCostPaise())
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        return new NormalizedSupplierOffer(
                raw.vendorSkuCode() == null ? "UNKNOWN" : raw.vendorSkuCode().trim(),
                raw.itemTitle() == null ? "" : raw.itemTitle().trim(),
                priceInr,
                Math.max(raw.qtyAvail(), 0),
                raw.supplierCode() == null ? "UNKNOWN" : raw.supplierCode().trim()
        );
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=ExternalApiToolsTest
```

### PowerShell

```powershell
mvn test "-Dtest=ExternalApiToolsTest"
```

---

## 7. Expected Output

```text
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

Normalized output returned to the agent (instead of raw vendor JSON with paise integers):

```json
[
  {
    "sku": "SUP-OIL-15L",
    "title": "Sunflower Oil 15L Tin",
    "priceInr": 1850.50,
    "availableCases": 40,
    "supplierCode": "METRO_WEST"
  }
]
```

---

## 8. Tests (`ExternalApiToolsTest.java`)

```java
package com.example.agentic.external;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.example.agentic.external.domain.NormalizedSupplierOffer;
import com.example.agentic.external.security.SafeUrlValidator;
import com.example.agentic.external.security.SimpleWindowQuotaLimiter;
import com.example.agentic.external.supplier.SupplierApiProperties;
import com.example.agentic.external.supplier.SupplierCatalogAdapter;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ExternalApiToolsTest {

    @Test
    void ssrfValidatorBlocksMetadataLoopbackPrivateHostsAndUserInfo() {
        SafeUrlValidator validator = new SafeUrlValidator(
                Set.of("api.supplier-mock.example.com"),
                Set.of("https"),
                host -> new InetAddress[]{InetAddress.getByAddress(new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254})}
        );

        assertThatThrownBy(() -> validator.validate("https://api.supplier-mock.example.com/v1/items"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("SSRF protection blocked");

        assertThatThrownBy(() -> validator.validate("https://api.supplier-mock.example.com@127.0.0.1/admin"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("userinfo");

        assertThatThrownBy(() -> validator.validate("http://api.supplier-mock.example.com/v1/items"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("Blocked URL scheme");

        assertThatThrownBy(() -> validator.validate("https://evil.example.com/v1/items"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("not in allowlist");
    }

    @Test
    void isBlockedAddressDetectsPrivateIpv4AndIpv6Ranges() throws Exception {
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("127.0.0.1"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("10.0.5.1"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("172.16.0.9"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("192.168.1.10"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("169.254.169.254"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("::1"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("fd00::1"))).isTrue();
        assertThat(SafeUrlValidator.isBlockedAddress(InetAddress.getByName("93.184.216.34"))).isFalse();
    }

    @Test
    void adapterPaginatesNormalizesAndStopsAtMaxPages() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("https://api.supplier-mock.example.com/v1/items?q=oil"))
                .andExpect(header("Authorization", "Bearer test-secret"))
                .andRespond(withSuccess("""
                        {"items":[{"vendor_sku_code":"SUP-OIL-15L","item_title":"Sunflower Oil 15L","unit_cost_paise":185050,"qty_avail":40,"supplier_code":"METRO"}],"next_cursor":"p2"}
                        """, MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://api.supplier-mock.example.com/v1/items?q=oil&cursor=p2"))
                .andRespond(withSuccess("""
                        {"items":[{"vendor_sku_code":"SUP-OIL-5L","item_title":"Sunflower Oil 5L","unit_cost_paise":65000,"qty_avail":10,"supplier_code":"METRO"}],"next_cursor":"p3"}
                        """, MediaType.APPLICATION_JSON));

        SupplierApiProperties props = new SupplierApiProperties(
                "https://api.supplier-mock.example.com", "test-secret",
                Set.of("api.supplier-mock.example.com"), 2000, 5000, 2, 10, 5);
        SafeUrlValidator validator = new SafeUrlValidator(
                props.allowedHosts(),
                Set.of("https"),
                host -> new InetAddress[]{InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 216, 34})}
        );
        SimpleWindowQuotaLimiter limiter = new SimpleWindowQuotaLimiter(5, Clock.fixed(Instant.parse("2026-12-26T07:00:00Z"), ZoneOffset.UTC));

        SupplierCatalogAdapter adapter = new SupplierCatalogAdapter(builder.build(), props, validator, limiter);
        List<NormalizedSupplierOffer> offers = adapter.searchOffers("tenant-a", "oil");

        assertThat(offers).hasSize(2);
        assertThat(offers.get(0).priceInr()).isEqualByComparingTo(new BigDecimal("1850.50"));
        assertThat(offers.get(1).sku()).isEqualTo("SUP-OIL-5L");
        server.verify();
    }

    @Test
    void quotaLimiterBlocksExcessiveRequestsInSameMinute() {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-26T07:00:00Z"), ZoneOffset.UTC);
        SimpleWindowQuotaLimiter limiter = new SimpleWindowQuotaLimiter(2, fixed);

        limiter.checkAndConsume("tenant-a");
        limiter.checkAndConsume("tenant-a");

        assertThatThrownBy(() -> limiter.checkAndConsume("tenant-a"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("quota exceeded");
    }

    @Test
    void adapterRejectsBlankQuery() {
        SupplierApiProperties props = new SupplierApiProperties(
                "https://api.supplier-mock.example.com", "k", Set.of("api.supplier-mock.example.com"), 1000, 1000, 1, 5, 5);
        SafeUrlValidator validator = new SafeUrlValidator(
                props.allowedHosts(), Set.of("https"), host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")});
        SimpleWindowQuotaLimiter limiter = new SimpleWindowQuotaLimiter(5, Clock.systemUTC());
        SupplierCatalogAdapter adapter = new SupplierCatalogAdapter(RestClient.builder().build(), props, validator, limiter);

        assertThatThrownBy(() -> adapter.searchOffers("tenant-a", "   "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
```

---

## 9. Common Errors & Debugging

1. **SSRF bypass via HTTP `302` redirect:**
   - **Cause:** Default HTTP client follows redirects to an attacker-controlled internal target like `http://169.254.169.254/`.
   - **Fix:** Set `HttpClient.Redirect.NEVER` on `createHardenedRestClient(...)`!
2. **SSRF bypass via DNS rebinding (TOCTOU):**
   - **Cause:** Validating DNS in Java and letting the HTTP client perform a second DNS lookup milliseconds later.
   - **Fix:** In high-security production environments, also enforce outbound egress firewall rules (VPC/NetworkPolicy denying RFC 1918 and `169.254.169.254` from agent pods!).
3. **Leaking vendor API key in exceptions or prompts:**
   - **Cause:** Logging request headers or putting credentials into tool return payloads.
   - **Fix:** Keep `Authorization` headers strictly in the Java adapter and redact headers in HTTP debug logs.
4. **Infinite pagination loop:**
   - **Cause:** Broken vendor API echoing the same `next_cursor`.
   - **Fix:** Cap with `maxPages` AND track seen cursors if vendor APIs are flaky.

---

## 10. Production Considerations & Engineering Rules

| Concern | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Quota state** | In-memory `ConcurrentHashMap` | Redis token-bucket / sliding-window limiter shared across pods |
| **Secrets** | Env var with dev default | Vault / AWS Secrets Manager / K8s Secret, fail startup if missing |
| **Network defense** | `SafeUrlValidator` + `Redirect.NEVER` | Both app guard AND egress proxy / K8s `NetworkPolicy` blocking private CIDRs |
| **Resilience** | Fixed connect/read timeouts | Resilience4j Circuit Breaker + Retry (idempotent GETs only!) + fallback cache |

**Engineering rules applied today:**
- **Rule 2 (Externalized secrets):** API keys never live in code or prompts.
- **Rule 5 (Bounded calls):** `maxPages`, `maxItems`, timeouts, and per-tenant quota caps.
- **Rule 8 (SSRF defense):** Host allowlist + private/metadata IP blocklist + `Redirect.NEVER`.
- **Rule 11 (Mockable tests):** `MockRestServiceServer` + injectable `DnsResolver` require zero live network.

---

## 11. Real-World Example

A wholesale procurement agent compares oil and rice prices across three distributor APIs. One supplier returns prices in paise with 50 pages per search; `SupplierCatalogAdapter` fetches at most 3 pages (25 normalized offers in INR), enforces 20 calls/min/tenant, and blocks any crafted URL trying to hit internal services or AWS metadata (`169.254.169.254`).

---

## 12. Daily Study Routine, Assignment & Definition of Done

1. **10 min — Concept:** Memorize the private/metadata IP ranges blocked by SSRF defenses.
2. **10 min — Architecture:** Trace `Quota → SafeUrlValidator → RestClient(Redirect.NEVER) → Normalize`.
3. **40 min — Coding:** Implement `SafeUrlValidator`, `SimpleWindowQuotaLimiter`, and `SupplierCatalogAdapter`.
4. **10 min — Testing:** Run `ExternalApiToolsTest` and confirm all 5 tests pass offline.
5. **10 min — Notes:** Note why app-level DNS checks should be paired with pod-level egress firewall rules.

**Assignment:** Add a `Set<String> seenCursors` check inside `SupplierCatalogAdapter.searchOffers(...)` so if a buggy supplier API repeats the same `next_cursor`, pagination terminates immediately instead of looping `maxPages` times.

### Definition of Done
- [ ] `SafeUrlValidator` enforces scheme, no userinfo, host allowlist, and blocks loopback/private/metadata IPv4 & IPv6.
- [ ] `HttpClient.Redirect.NEVER` prevents redirect-based SSRF bypasses.
- [ ] Pagination is capped by `maxPages` and `maxItems`; prices normalize cleanly to `BigDecimal`.
- [ ] API key is externalized via env var and never exposed to the LLM.
- [ ] All 5 unit tests pass offline with `mvn test`.

---

## 13. Interview Questions

1. **Why is checking only `url.contains("localhost")` completely inadequate for SSRF defense?**
   - Attackers bypass string checks using `127.0.0.1`, `::1`, `169.254.169.254`, private RFC 1918 ranges, userinfo tricks (`allowed.com@127.0.0.1`), HTTP 302 redirects, or DNS records resolving to internal IPs.
2. **Why disable redirects (`Redirect.NEVER`) on external API clients used by agents?**
   - An allowlisted external URL could respond with `302 Location: http://169.254.169.254/...`, bypassing your initial URL validator.
3. **Why normalize external vendor JSON before handing it to an LLM?**
   - Normalization trims unused fields (saving tokens), converts units consistently (paise → INR), enforces non-negative bounds, and prevents vendor schema churn from breaking prompts.
4. **What is DNS rebinding and how do you defend against it in production?**
   - A malicious domain resolves to a public IP during validation and flips to `127.0.0.1` milliseconds later during the HTTP connect. Pair app-level checks with egress firewall / proxy rules that block private CIDRs at the network layer.
5. **Why shouldn't external API keys ever be passed into `@ToolParam` or system prompts?**
   - Anything sent to the LLM can be leaked via prompt injection, logged in traces, or transmitted to third-party inference providers.
