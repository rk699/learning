# Java Developer (4 Years Experience) — 7-Day Complete Interview Prep Guide

> **Purpose:** End-to-end, single-file interview mastery guide built from your complete 150-page Java/Spring/JPA/Microservices/SQL/Docker/K8s PDF and your JUnit 5 / Mockito / Testcontainers / WireMock / MockWebServer / Spring Boot 3 Migration notes — expanded with the **pending topics**, **source-note bug fixes**, **production code structures**, and **38 real-world scenario-based interview Q&As** expected at the **4-YoE (Mid-Senior / SSE-track)** bar.
>
> **Target Stack Baseline:** Java 17 / Java 21 LTS (with Java 24/25 JEP 491 update notes) · Spring Boot 3.x (with 3.4+ `@MockitoBean` notes) · Spring Cloud · Hibernate 6 / Jakarta EE 10 · Redis · PostgreSQL / MySQL · Kafka · Docker · Kubernetes · JUnit 5 / Mockito / Testcontainers.

---

## Table of Contents

1. [7-Day Intensive Interview Battle Plan](#1-7-day-intensive-interview-battle-plan)
2. [Source Notes Audit — Critical Corrections & Interview Traps](#2-source-notes-audit--critical-corrections--interview-traps)
3. [Core Java, JVM Internals, Design Patterns & String Programs](#3-core-java-jvm-internals-design-patterns--string-programs)
4. [Multithreading, Concurrency & Virtual Threads](#4-multithreading-concurrency--virtual-threads)
5. [Modern Java Features (Java 8 → Java 21 / 25 LTS)](#5-modern-java-features-java-8--java-21--25-lts)
6. [Spring Framework, Spring Boot & Spring Security 6](#6-spring-framework-spring-boot--spring-security-6)
7. [JPA / Hibernate, Redis Caching & SQL Mastery](#7-jpa--hibernate-redis-caching--sql-mastery)
8. [Microservices, Distributed Systems, Docker & Kubernetes](#8-microservices-distributed-systems-docker--kubernetes)
9. [Testing Strategy & Spring Boot 2 → 3 / Java 17 Migration](#9-testing-strategy--spring-boot-2--3--java-17-migration)
10. [38 Real-World Scenario-Based Interview Questions & Answers](#10-38-real-world-scenario-based-interview-questions--answers)
11. [Last-Night Rapid-Fire Cheat Sheet & Behavioral Framing](#11-last-night-rapid-fire-cheat-sheet--behavioral-framing)

---

## 1. 7-Day Intensive Interview Battle Plan

At **4 years of experience**, interviewers stop asking *only* definitions ("What is HashMap?"). They expect:
1. **Internals** (how `HashMap`, `@Transactional` proxy, Spring Data JPA, Resilience4j aspects, JVM GC work under the hood),
2. **Production trade-offs** (`SEQUENCE` vs `IDENTITY`, `JOIN FETCH` vs `@BatchSize`, Saga vs 2PC, `ThreadPoolExecutor` sizing),
3. **Hands-on coding** (Stream API queries, Strings, concurrency fixes, clean REST controller/service/repo + unit test structure),
4. **Debugging & incident storytelling** (OOM, deadlocks, N+1 spikes, cascading failures, duplicate payments).

### Daily Schedule (~6–7 Hours/Day)

| Day | Focus Area & Interview Round | Morning Block (3 hrs) | Afternoon Block (2.5 hrs) | Evening Drill (1–1.5 hrs) | Exit Gate (Must Pass Before Sleeping) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Day 1** | **Core Java, Collections, JVM & Coding** | Read [Sec 2](#2-source-notes-audit--critical-corrections--interview-traps) + [Sec 3](#3-core-java-jvm-internals-design-patterns--string-programs): Collections, `HashMap`, `equals`/`hashCode`, `Comparable`/`Comparator`, JMM, GC, Singleton, Immutable, Serialization, Generics (PECS) | Code 10 String problems from memory (#1–#7, #12, #14, #15) + write Thread-safe Singleton & Immutable class | Read SOLID + GoF patterns + answer Scenarios **A1–A6** aloud | Can explain `HashMap` `put()`/`get()` + treeification + why `o1-o2` overflows + draw JVM Heap/Stack/Metaspace |
| **Day 2** | **Concurrency + Java 8–21 Streams** | [Sec 4](#4-multithreading-concurrency--virtual-threads): Lifecycle, Race Condition, `synchronized` vs `ReentrantLock` vs `ReadWriteLock` vs `Condition`, `volatile` vs `Atomic*`, Deadlock, `ThreadLocal` | `ThreadPoolExecutor` sizing, `CompletableFuture` pipeline, Virtual Threads + JEP 491 + [Sec 5](#5-modern-java-features-java-8--java-21--25-lts) Java 8–21 features | Solve **Top 15 Stream Problems** without IDE + Scenarios **B1–B6** | Can write Producer-Consumer, fix `SimpleDateFormat` bug, explain `thenApply` vs `thenCompose`, solve 2nd-highest salary with ties |
| **Day 3** | **Spring Boot Core & Security 6** | [Sec 6](#6-spring-framework-spring-boot--spring-security-6): IoC/DI, Constructor vs Field injection, `@Lookup`, `@Resource` trap, Bean Lifecycle, Scopes, Profiles, `@ConditionalOn*` | `@Transactional` deep dive (proxies, self-invocation, propagation, isolation), `@Async`/`@Scheduled`, Validation, `@RestControllerAdvice` + `ProblemDetail`, AOP | Spring Security 6 `SecurityFilterChain` + OAuth2 JWT/Keycloak + Scenarios **C1–C6** | Can explain why `@Transactional` fails on self-invocation/private/checked exceptions + trace a JWT request through `SecurityFilterChain` |
| **Day 4** | **JPA/Hibernate, Redis & SQL** | [Sec 7](#7-jpa--hibernate-redis-caching--sql-mastery): Lifecycle states, `save` vs `saveAll` batching, `IDENTITY` vs `SEQUENCE`, Relationships/`mappedBy`, Inheritance, Optimistic vs Pessimistic locking | N+1 problem & fixes, `@EntityGraph`, Criteria/Specification, Projections, L1/L2 Cache, Redis (`@Cacheable`/`@Caching`, stampede/penetration/avalanche, Redisson) | SQL logical execution order, Window functions, Indexing/`EXPLAIN`, write Top 10 SQL queries + Scenarios **D1–D6** | Can diagnose & fix N+1 in code, explain why `FetchType.EAGER` doesn't fix JPQL N+1, write `DENSE_RANK()` top-N-per-dept |
| **Day 5** | **Microservices & Distributed Systems** | [Sec 8](#8-microservices-distributed-systems-docker--kubernetes): Reference architecture, folder/code structure, Gateway, Eureka vs K8s DNS, OpenFeign vs `RestClient` vs `WebClient`, Config Server & `@RefreshScope` | Resilience4j (all 5 patterns + **aspect order fix!**), **Saga**, **Transactional Outbox**, **Idempotency Keys**, Kafka fundamentals, Observability | Multi-stage `Dockerfile`, `docker-compose.yml`, K8s probes/graceful shutdown + Scenarios **E1–E10** | Can whiteboard Order→Payment→Inventory Saga + Outbox + Resilience4j ordering on paper in 5 minutes |
| **Day 6** | **Testing & Spring Boot 3 Migration** | [Sec 9](#9-testing-strategy--spring-boot-2--3--java-17-migration): JUnit 5 lifecycle, `@ParameterizedTest`, Mockito pitfalls (`MockedStatic`, `any()`, `ArgumentCaptor`), `@WebMvcTest` vs `@DataJpaTest` vs `@SpringBootTest` | Write 1 Controller test, 1 Service Mockito test, 1 Testcontainers (`@ServiceConnection`) test, 1 WireMock/`MockWebServer` test | Spring Boot 2.7 → 3.x / Java 17 migration (OpenRewrite, `javax`→`jakarta`, Lombok+MapStruct, Security 6) + Scenarios **F1–F4** | Can narrate a real Spring Boot 2→3 migration end-to-end including 3 breaking issues you hit and fixed |
| **Day 7** | **Mock Interviews & Final Polish** | Timed 60-min Mock 1: Core Java + Concurrency + 2 live coding problems (Stream + String) | Timed 60-min Mock 2: Spring + JPA + SQL + Microservices System Design (e.g., Payment/Order service) | Fill in your **2 STAR Project Stories** ([Sec 11](#11-last-night-rapid-fire-cheat-sheet--behavioral-framing)), review [Sec 2 Traps](#2-source-notes-audit--critical-corrections--interview-traps), light scan of Cheat Sheet | Calm, crisp 2-minute answers for every core topic; stop studying 2 hours before sleep! |

> [!TIP]
> **How to answer like a 4-YoE engineer (The C-T-E Framework):**
> For every question, structure your answer in 60–90 seconds:
> 1. **Concept (15s):** Crisp 1-line definition.
> 2. **Trade-off / Under-the-hood (30s):** *How* it works internally and *when NOT* to use it.
> 3. **Experience / Production example (30s):** *"In our Order/Task service, we hit X, diagnosed it with Y, and fixed it with Z."*

---

## 2. Source Notes Audit — Critical Corrections & Interview Traps

Your original 150-page PDF and attached migration/testing notes contain great coverage, **plus several subtle bugs, typos, or outdated statements** that interviewers routinely use as traps. Memorize this table before Day 1 ends!

| Source Location | What Your Original Notes Say | Actual Fact / What to Say in the Interview |
| :--- | :--- | :--- |
| PDF p. 10 | `Queue<Integer> q = new ArrayList<>();` | **Won't compile.** `ArrayList` does not implement `Queue`. Use `new LinkedList<>()` or `new ArrayDeque<>()`. |
| PDF p. 11 | `HashMap` collision uses LinkedList (omits Java 8+ tree) | Since **Java 8**, a bucket converts LinkedList → **Red-Black Tree** when bucket length `>= 8` **AND** table capacity `>= 64` (otherwise it resizes first!). Converts back when `<= 6`. Worst-case lookup improved `O(n)` → `O(log n)`. |
| PDF p. 14 | `return student1.age - student2.age;` & `nullsFast` | Subtraction causes **integer overflow** (`Integer.MIN_VALUE - 1`). Always use `Integer.compare(s1.age, s2.age)`. Method name is `Comparator.nullsFirst(...)`, not `nullsFast`. |
| PDF p. 18 | "`hashCode()` determines its memory address" | **Inaccurate.** Default `Object.hashCode()` is a JVM-generated identity hash (not necessarily the object's memory address, especially because GC relocates objects). |
| PDF p. 20 | DCL Singleton uses `public static synchronized getInstance()` AND non-`volatile` `instance` | **Defeats DCL.** Remove `synchronized` from the method signature AND mark `instance` as **`volatile`** to prevent instruction reordering (half-constructed object visibility). |
| PDF p. 21 | `transient final int m = 50` prints `50` ("use of transient has no impact") | True *only* because `final int m = 50` is a **compile-time constant** inlined by `javac`. If initialized in a constructor (`this.m = value;`), `transient` **does** suppress serialization and deserializes to `0`. |
| PDF p. 31 | `myClass.newInstance()` | **Deprecated since Java 9.** Use `myClass.getDeclaredConstructor().newInstance()`. |
| PDF p. 42 | `wait()` example without `while` loop note | Always call `wait()` inside a **`while (!condition)`** loop (never `if`), to guard against **spurious wakeups** and stolen notifications. |
| PDF p. 46 | "By default, `DateTimeFormatter` is not thread-safe, but with `ThreadLocal`..." | **HUGE TRAP — FALSE!** `java.time.format.DateTimeFormatter` IS **immutable and thread-safe**. Only legacy `java.text.SimpleDateFormat` is NOT thread-safe. |
| PDF p. 48 | `CompletableFuture.supplyAsync(...)` without custom executor | Uses `ForkJoinPool.commonPool()` (size ≈ CPU cores − 1). For **blocking I/O** (HTTP/DB), **always pass a dedicated `Executor`** or you starve the entire JVM's parallel streams and default async tasks. |
| PDF p. 54–55 | Stream header lists all intermediate ops as "Stateful" and terminal ops as "Stateless" | `map`, `filter`, `flatMap`, `peek` are **stateless** intermediate. `distinct`, `sorted`, `limit`, `skip` are **stateful** intermediate (`limit`/`skip` are also short-circuiting). Terminal ops are classified as short-circuiting vs non-short-circuiting. |
| PDF p. 58 | `mapSorting()` collects sorted entries with `Collectors.toMap(...)` | `Collectors.toMap()` returns a **`HashMap`**, which **destroys sort order**! Pass `(v1, v2) -> v1, LinkedHashMap::new` to preserve order. |
| PDF p. 78 | Field injection circular dependency "goes unnoticed" in Spring Boot 2.6+ | **Opposite.** Spring Boot **2.6+ disallows circular references by default** (`spring.main.allow-circular-references=false`) for *both* field and constructor injection, failing startup with `BeanCurrentlyInCreationException`. |
| PDF p. 84 | `DisposableBean.afterPropertiesSet()` | Typo. Destruction callback is **`DisposableBean.destroy()`** (`InitializingBean` has `afterPropertiesSet()`). |
| PDF p. 93 | `@Transactional private void updateOrderStatus(...)` called via `this.updateOrderStatus(...)` | **DOUBLE INTERVIEW TRAP!** Spring AOP proxy **ignores `@Transactional`** on `private` methods **AND** on internal self-invocation (`this.method()`). Extract to another bean (or self-inject / use `TransactionTemplate`). |
| PDF p. 104 | `@GeneratedValue(strategy = GenerationType.IDENTITY)` with `saveAll()` batching | **`IDENTITY` silently disables Hibernate JDBC insert batching** because Hibernate needs the DB-generated ID immediately upon insert. Use **`SEQUENCE`** with `allocationSize` (e.g., `50`). |
| PDF p. 105 | `@Lock(PESSIMISTIC_WRITE)` "Used for Long transaction" | **Opposite.** Holding pessimistic row locks across long transactions causes deadlocks and pool exhaustion. Keep locked transactions as short as possible; use **Optimistic locking (`@Version`)** for long user think-times. |
| PDF p. 118 | Lists `FetchType.EAGER` as a solution to N+1 | **FALSE for JPQL!** `SELECT a FROM Author a` still fires 1 + N queries even with `EAGER`. Real fixes: `JOIN FETCH`, `@EntityGraph`, `@BatchSize`, `@Fetch(FetchMode.SUBSELECT)`, or DTO projections. |
| PDF p. 123–124 | `spring.redis.*` properties & `implements Serializable` | In **Spring Boot 3**, Redis properties moved to **`spring.data.redis.*`**. Also prefer `GenericJackson2JsonRedisSerializer` (JSON) over JDK binary serialization (`Serializable`) for readability, cross-version safety, and security. |
| PDF p. 127 | `org.hibernate.dialect.MySQL5Dialect` | Removed in **Hibernate 6** (Spring Boot 3). Use `org.hibernate.dialect.MySQLDialect` (usually auto-detected; no need to hardcode). |
| PDF p. 135 | Resilience4j aspect order table: Bulkhead=1 … Retry=5 | **Backwards conceptually** for Spring `Ordered`! In Spring AOP, **lower number = OUTER wrapper (runs first)**. Resilience4j's actual default nesting (outer → inner) is **`Retry → CircuitBreaker → RateLimiter → TimeLimiter → Bulkhead → Target`**. And in prod you typically **flip** `CircuitBreaker` outside `Retry`! (See [Sec 8.6](#86-fault-tolerance-with-resilience4j--aspect-ordering).) |
| PDF p. 135 & Test notes | Hystrix (`@HystrixCommand`) | **Deprecated / maintenance mode.** Say *"We migrated legacy `@HystrixCommand` services to Resilience4j."* |
| Migration notes | `hibernate-ehcache` 6.0.0.Alpha7 + `hibernate-jcache` 6.2.0 | Do **not** pull `hibernate-ehcache` Alpha in Hibernate 6; use `org.hibernate.orm:hibernate-jcache` (version managed by Spring Boot BOM) + `org.ehcache:ehcache:3.10.x`. |
| Migration notes | `CorsConfiguration`: `setAllowCredentials(true)` + `setAllowedOrigins(List.of("*"))` | **Throws `IllegalArgumentException` at runtime** in Spring Boot 2.4+! Use **`setAllowedOriginPatterns(List.of("*"))`** (or explicit origin list in prod). |
| Migration notes | `http.cors().and().csrf().disable()` & `@MockBean` | Spring Security 6.1+ deprecated method chaining → use **Lambda DSL** (`http.cors(c -> ...).csrf(AbstractHttpConfigurer::disable)`). Spring Boot **3.4+** deprecated `@MockBean`/`@SpyBean` → use **`@MockitoBean`/`@MockitoSpyBean`** (`org.springframework.test.context.bean.override.mockito`). |
| Migration notes | `lombok 1.18.16` with Java 17 | Java 17 support requires **Lombok `1.18.22+`** (use `1.18.30+` for Java 21, `1.18.38+` for Java 24). Also note Spring Boot 3.0+ uses **`lombok-mapstruct-binding:0.2.0`**. |

---

## 3. Core Java, JVM Internals, Design Patterns & String Programs

### 3.1 Time Complexity & Java Collections Decision Matrix

| Class | Backing Structure | Ordering | Nulls | Duplicates | Thread-Safe? | Get / Lookup | Insert / Delete | When to Use |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `ArrayList` | Resizable `Object[]` (default cap `10`, grows **+50%**) | Insertion | Yes | Yes | No | `O(1)` by index | `O(1)` amortized end; `O(n)` middle | Default list; read-heavy |
| `LinkedList` | Doubly-linked nodes | Insertion | Yes | Yes | No | `O(n)` | `O(1)` at head/tail (or iterator) | Rare in prod (`ArrayDeque` beats it for queue/stack due to CPU cache locality) |
| `Vector` / `Stack` | Resizable array (grows +100%) | Insertion | Yes | Yes | Yes (`synchronized` every method) | `O(1)` | `O(1)` amortized | **Legacy** — avoid; use `ArrayDeque` / `CopyOnWriteArrayList` |
| `ArrayDeque` | Circular resizable array | Insertion | **No** | Yes | No | `O(1)` ends | `O(1)` amortized ends | Preferred `Queue` and `Stack` replacement |
| `PriorityQueue` | Binary Min-Heap array | Comparator / natural | **No** | Yes | No | `O(1)` `peek()` | `O(log n)` `offer`/`poll` | Top-K, scheduling, Dijkstra |
| `HashSet` | Backed by `HashMap` (dummy value) | None | 1 null | No | No | `O(1)` avg | `O(1)` avg | Unique membership checks |
| `LinkedHashSet` | Backed by `LinkedHashMap` | Insertion | 1 null | No | No | `O(1)` avg | `O(1)` avg | Deduplicate preserving order |
| `TreeSet` | Backed by `TreeMap` (Red-Black Tree) | Sorted | **No** | No | No | `O(log n)` | `O(log n)` | Range queries (`subSet`, `ceiling`, `floor`) |
| `HashMap` | `Node<K,V>[]` (cap `16`, load factor `0.75`, grows **×2**) + LinkedList / RB-Tree | None | 1 null key, many null values | No dup keys | No | `O(1)` avg, `O(log n)` worst (Java 8+) | `O(1)` avg | Default key-value map |
| `LinkedHashMap` | `HashMap` + doubly-linked list | Insertion or **access order** | 1 null key | No dup keys | No | `O(1)` avg | `O(1)` avg | Ordered JSON maps & **LRU Cache** (`accessOrder=true` + override `removeEldestEntry`) |
| `TreeMap` | Red-Black Tree | Sorted by key | **No** null key | No dup keys | No | `O(log n)` | `O(log n)` | Sorted maps, range lookups |
| `EnumMap` / `EnumSet` | Compact array / bit vector (`long`) | Enum declaration | No | No | No | `O(1)` (fastest!) | `O(1)` | Keys/elements are strictly an `enum` |
| `ConcurrentHashMap` | `Node[]` + CAS + per-bin `synchronized` (Java 8+) | None | **No** null key/value | No dup keys | **Yes** | `O(1)` lock-free reads | `O(1)` avg (bin-level lock) | High-concurrency maps (why no nulls? To avoid `get()==null` ambiguity vs absent key in concurrent code!) |
| `CopyOnWriteArrayList` | Immutable snapshot array (copied on every write) | Insertion | Yes | Yes | **Yes** | `O(1)` lock-free | **`O(n)`** expensive copy | 99% reads, rare writes (listeners, feature flags) |

```text
Collection Hierarchy (Key Split: Map does NOT extend Collection!)

Iterable<T>
  └── Collection<T>
        ├── List<T>      ── ArrayList, LinkedList, Vector -> Stack, CopyOnWriteArrayList
        ├── Queue<T>     ── PriorityQueue, BlockingQueue (ArrayBlockingQueue, LinkedBlockingQueue)
        │     └── Deque<T> ── ArrayDeque, LinkedList
        └── Set<T>       ── HashSet -> LinkedHashSet, CopyOnWriteArraySet, EnumSet
              └── SortedSet<T> -> NavigableSet<T> ── TreeSet, ConcurrentSkipListSet

Map<K,V>  (separate hierarchy!)
  ├── HashMap -> LinkedHashMap
  ├── Hashtable (legacy)
  ├── EnumMap
  ├── ConcurrentHashMap (ConcurrentMap)
  └── SortedMap -> NavigableMap ── TreeMap, ConcurrentSkipListMap
```

### 3.2 `HashMap` Internals, Collisions & Java 8+ Improvements

```text
put(key, value):
  1. hash = (key == null) ? 0 : (h = key.hashCode()) ^ (h >>> 16)   // mixes upper bits into lower bits
  2. bucketIndex = hash & (capacity - 1)                             // fast bitwise modulo (capacity is always 2^k)
  3. If bucket empty -> insert Node<K,V> directly.
  4. If bucket occupied (hash collision):
       - Compare hash AND (k == key || key.equals(k)).
       - If match -> overwrite value (does NOT increment modCount -> no CME!).
       - Else traverse LinkedList (tail insertion since Java 8 — fixes Java 7 infinite-loop bug during resize!)
         OR Red-Black Tree if bin is already treeified.
  5. Treeification rule:
       - If bin length >= TREEIFY_THRESHOLD (8):
           * If table.length < MIN_TREEIFY_CAPACITY (64) -> RESIZE table (doubles capacity) instead of treeifying!
           * Else -> convert bucket LinkedList into Red-Black Tree (O(n) -> O(log n)).
       - On shrink/remove, if tree size <= UNTREEIFY_THRESHOLD (6) -> convert back to LinkedList.
  6. Resize check: if ++size > capacity * loadFactor (16 * 0.75 = 12) -> double capacity (16 -> 32) and rehash.
     Java 8 resize trick: since capacity doubles (bit mask gains 1 bit), each node either stays at
     index `i` OR moves to `i + oldCapacity` — NO full hash recomputation needed!
```

**Why `equals()` and `hashCode()` Contract Must Never Be Broken:**
- If `a.equals(b)` is `true`, then `a.hashCode() == b.hashCode()` **MUST** be `true`.
- If `a.hashCode() == b.hashCode()`, `a.equals(b)` may be `false` (hash collision — valid, just slower).
- **Mutable Key Trap:** Mutating a field used in `hashCode()` *after* inserting into a `HashMap`/`HashSet` changes its bucket index — the entry becomes unreachable (memory leak!). Always use immutable keys (`String`, `Integer`, `record`, immutable value objects).

**Why `ConcurrentHashMap` Forbids `null` Keys/Values:**
In single-threaded `HashMap`, `map.get(k) == null` can be disambiguated via `map.containsKey(k)`. In concurrent code, another thread could insert/remove `k` between `get(k)` and `containsKey(k)`, making the result ambiguous.

**Built-in LRU Cache with `LinkedHashMap` (Common Coding Question):**
```java
public class LruCache<K, V> extends LinkedHashMap<K, V> {
    private final int maxCapacity;

    public LruCache(int maxCapacity) {
        // accessOrder = true moves accessed entry to tail
        super(maxCapacity, 0.75f, true);
        this.maxCapacity = maxCapacity;
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
        return size() > maxCapacity;
    }
}
```
*(In multi-threaded prod code, wrap or use **Caffeine** — `LinkedHashMap` is not thread-safe.)*

### 3.3 Fail-Fast vs Fail-Safe & `Iterator` vs `ListIterator`

- **Fail-Fast** (`ArrayList`, `HashMap`, `HashSet`): Tracks structural changes via `modCount` vs iterator's `expectedModCount`. On structural add/remove *outside* the iterator, throws `ConcurrentModificationException` on best-effort basis (not guaranteed in multithreading!).
- **Fail-Safe (Weakly Consistent)** (`CopyOnWriteArrayList`, `ConcurrentHashMap`): Iterates over a snapshot or tolerates concurrent writes without throwing `CME`. `CopyOnWriteArrayList` iterator **does not support `remove()`** (`UnsupportedOperationException`) and may see stale data.
- **`Iterator`** (List, Set): Forward only (`hasNext`, `next`, `remove`).
- **`ListIterator`** (List only): Bidirectional (`hasPrevious`, `previous`, `add`, `set`, `nextIndex`, `previousIndex`).
- **4 Safe Ways to Remove While Iterating:**
  1. `iterator.remove()` (single-threaded)
  2. `list.removeIf(name -> name.equals("Bob"))` (Java 8+ — preferred, O(n) single pass in `ArrayList`!)
  3. Stream filter to new list: `list.stream().filter(...).toList()`
  4. Concurrent collections (`CopyOnWriteArrayList` / `ConcurrentHashMap`)

### 3.4 `Comparable` vs `Comparator` & Array/List Conversions

```java
// Comparable (java.lang) — natural ordering, inside entity class, single sort order
public record Student(int id, String name, int age) implements Comparable<Student> {
    @Override
    public int compareTo(Student other) {
        int nameCmp = this.name.compareTo(other.name);
        return (nameCmp != 0) ? nameCmp : Integer.compare(this.age, other.age); // NO subtraction overflow!
    }
}

// Comparator (java.util) — external, multiple sort orders, null-safe chaining
Comparator<Student> byNameThenAgeDesc = Comparator
    .comparing(Student::name, Comparator.nullsLast(String::compareToIgnoreCase))
    .thenComparing(Comparator.comparingInt(Student::age).reversed());

// Array <-> List TRAPS
String[] arr = {"A", "B", "C"};
List<String> fixedView = Arrays.asList(arr);       // Fixed-size, backed by arr! add/remove -> UnsupportedOperationException; set() mutates arr!
List<String> immutable = List.of(arr);             // Truly immutable (Java 9+); NO nulls allowed (NPE)!
List<String> mutable   = new ArrayList<>(Arrays.asList(arr)); // Safe mutable copy!
String[] backToArray   = mutable.toArray(String[]::new);      // Modern Java 11+
List<Integer> primList = Arrays.stream(new int[]{1, 2, 3}).boxed().toList(); // Primitive int[] -> List<Integer>
```
> **Trap:** Calling `Collections.sort(list)` on a class that doesn't implement `Comparable` throws `ClassCastException` at runtime.

### 3.5 JVM Architecture, JMM & Garbage Collection

```mermaid
flowchart TB
    CL["ClassLoader Subsystem\n(Bootstrap -> Platform -> App)\nLoading -> Linking (Verify, Prepare, Resolve) -> Init"]
    subgraph RDA["Runtime Data Areas"]
        direction LR
        Shared["Shared Across All Threads\n• Heap (Objects, Young: Eden/S0/S1 + Old Gen)\n• Metaspace (Native mem: class metadata, Java 8+)\n• String Constant Pool (in Heap since Java 7)"]
        PerThread["Per-Thread (Private)\n• JVM Stack (Frames: locals, operand stack, return addr)\n• PC Register\n• Native Method Stack"]
    end
    EE["Execution Engine\nInterpreter + JIT Compiler (C1/C2, HotSpot) + GC"]
    JNI["JNI / Native Libraries"]
    CL --> RDA --> EE --> JNI
```

- **Parent Delegation Model:** Child ClassLoader delegates loading up to parent (App → Platform → Bootstrap) first so core classes like `java.lang.String` can never be spoofed.
- **Heap vs Stack vs Metaspace Errors:**
  - `OutOfMemoryError: Java heap space` → memory leak / huge heap objects / under-sized `-Xmx`.
  - `OutOfMemoryError: Metaspace` → too many dynamically loaded classes (CGLIB proxies, classloader leak in hot redeploys).
  - `OutOfMemoryError: Unable to create new native thread` → OS thread limit hit (often creating threads per request instead of pools / virtual threads).
  - `StackOverflowError` → unbounded recursion or deep call chain (adjust with `-Xss` only if genuinely needed).
- **JMM (Java Memory Model)** ≠ Memory Allocation! JMM defines **happens-before** rules for visibility, ordering, and atomicity across threads:
  - Program order within one thread · `synchronized` unlock → subsequent lock of same monitor · `volatile` write → subsequent `volatile` read · `Thread.start()` → actions in started thread · actions in thread → `Thread.join()` return.
- **Garbage Collectors (Know When to Pick Each):**

| GC | Mechanism | Latency / Throughput | Use Case |
| :--- | :--- | :--- | :--- |
| **Serial GC** (`-XX:+UseSerialGC`) | Single-threaded STW | Low memory footprint | Tiny containers (< 100 MB), single core |
| **Parallel GC** (`-XX:+UseParallelGC`) | Multi-threaded STW | Highest throughput | Batch jobs, offline ETL |
| **G1 GC** (`-XX:+UseG1GC`, **default JDK 9+**) | Region-based, Mixed GC, pause-time target (`-XX:MaxGCPauseMillis=200`) | Balanced | General Spring Boot microservices (4 GB – 32 GB heap) |
| **ZGC** (`-XX:+UseZGC -XX:+ZGenerational` JDK 21; generational default JDK 23+) | Colored pointers + load barriers, concurrent compaction | **Sub-millisecond pauses** even on multi-TB heaps | Latency-sensitive APIs, fintech, gaming |
| **Shenandoah GC** | Concurrent compaction via Brooks/load-reference barriers | Very low pause | RedHat/OpenJDK alternative to ZGC |

*(Note: CMS was removed in Java 14! PermGen was replaced by Metaspace in Java 8!)*

### 3.6 `Singleton`, `Immutable`, `Enum`, `Serialization`, `Generics` (PECS) & `String`

#### Bulletproof Thread-Safe Singleton (3 Ways)
```java
// Way 1: Double-Checked Locking (MUST use volatile + NO synchronized on method!)
public final class ConfigSingleton {
    private static volatile ConfigSingleton instance; // volatile prevents instruction reordering

    private ConfigSingleton() {
        if (instance != null) {
            throw new IllegalStateException("Use getInstance()"); // blocks reflection attack
        }
    }

    public static ConfigSingleton getInstance() {
        ConfigSingleton local = instance;             // single volatile read optimization
        if (local == null) {
            synchronized (ConfigSingleton.class) {
                local = instance;
                if (local == null) {
                    instance = local = new ConfigSingleton();
                }
            }
        }
        return local;
    }

    @Serial
    protected Object readResolve() { return getInstance(); } // prevents deserialization creating 2nd instance
}

// Way 2: Bill Pugh Static Holder (Lazy, lock-free via JVM class init guarantee!)
public final class HolderSingleton {
    private HolderSingleton() {}
    private static final class Holder {
        private static final HolderSingleton INSTANCE = new HolderSingleton();
    }
    public static HolderSingleton getInstance() { return Holder.INSTANCE; }
}

// Way 3: Enum Singleton (Josh Bloch's best — immune to Reflection & Serialization!)
public enum AppRegistry {
    INSTANCE;
    public void register(String key) { /* ... */ }
}
```
*(In Spring, beans are singleton **per `ApplicationContext`**, NOT per JVM — that's the Registry/Container pattern, not classic GoF Singleton.)*

#### Deep Copy vs Shallow Copy & True Immutable Class
- **Shallow Copy** (`super.clone()`): Copies primitives & object *references* (mutating nested `Address` affects original!).
- **Deep Copy**: Prefer a **copy constructor / static factory** over `Cloneable` (which is widely considered broken: skips constructor, checked `CloneNotSupportedException`, awkward final fields).
- **Immutable Class Rules:** `final` class · `private final` fields · no setters · constructor makes **defensive copies** of mutable inputs (and `List.copyOf(...)`) · getters return **defensive copies** of mutable fields (not the internal reference!).

#### `Serialization` vs `Externalizable`
- `Serializable`: Marker interface; JVM auto-serializes non-`transient`, non-`static` fields; **does not invoke constructor** on deserialization. Always declare `private static final long serialVersionUID = 1L;` to prevent `InvalidClassException` across minor class edits.
- `Externalizable`: Extends `Serializable` with `writeExternal()` / `readExternal()`; gives full custom control; **requires a `public` no-arg constructor**.
- **If superclass is NOT `Serializable`:** Superclass must have an accessible no-arg constructor (invoked during deserialization). If a field's type is not `Serializable`, mark it `transient` or `NotSerializableException` is thrown!
- **Modern Production Alternatives:** JSON (Jackson), **Protobuf / gRPC**, Apache Avro (Kafka Schema Registry) — Java native serialization is slow and a major security risk (deserialization gadget attacks!).

#### Generics & PECS (`Producer Extends, Consumer Super`)
```java
// Generic types are INVARIANT: List<Integer> is NOT a subtype of List<Number>!
// Producer Extends (? extends T): You READ T from it; cannot ADD (except null)
public static double sum(List<? extends Number> numbers) {
    return numbers.stream().mapToDouble(Number::doubleValue).sum();
}

// Consumer Super (? super T): You ADD T to it; reading only guarantees Object
public static void addDefaults(List<? super Integer> target) {
    target.add(10);
    target.add(20);
}

// Classic JDK example: Collections.copy(List<? super T> dest, List<? extends T> src)
// Type Erasure: JVM replaces <T> with Object (or upper bound) at compile time!
// Consequence: No `new T()`, no `instanceof List<String>`, no generic array `new T[10]`, no overload clash `m(List<String>)` vs `m(List<Integer>)`.
```

#### `String`, `StringBuilder`, `StringBuffer`, `Integer` Cache & Exception Rules
- **`String` is immutable** (reasons: String Constant Pool sharing, thread-safety, security for DB URLs/file paths/class names, hashCode caching). `String.intern()` adds/fetches from pool.
- **`StringBuilder`** (mutable, non-synchronized, fastest — default for loops) vs **`StringBuffer`** (mutable, `synchronized` — legacy). Default capacity `16`, growth `(old * 2) + 2`.
- **`StringUtils.isEmpty(" ")` → `false`**, **`StringUtils.isBlank(" ")` → `true`** (both return `true` for `null` and `""`).
- **Autoboxing Trap:** `Integer a = 100, b = 100; a == b` → **`true`** (Integer cache `-128` to `127`). `Integer x = 200, y = 200; x == y` → **`false`**! Always use `.equals()`! Unboxing a `null` `Integer` throws `NullPointerException`.
- **`try-catch-finally` & Exception Traps:**
  - `catch` blocks must go **most specific → most general**.
  - **Do NOT `return` from `finally`** — it swallows exceptions thrown in `try`/`catch` and overwrites their return value!
  - `finally` skips execution only on `System.exit()`, JVM crash/SIGKILL, infinite loop, or power loss.
  - **`try-with-resources`** (Java 7+, effectively final vars allowed in Java 9+): Calls `close()` in reverse declaration order; if both `try` body and `close()` throw, the `close()` exception is attached as a **suppressed exception** (`e.getSuppressed()`), unlike manual `finally` which loses the original exception!
  - **Method Overriding Rule:** Child class can throw narrower/same/no checked exceptions, or any unchecked exception — never a *broader* checked exception.
  - **`final` / `finally` / `finalize()`:** Keyword (immutable ref / non-overridable method / non-subclassable class) · cleanup block · GC hook (**deprecated in Java 9, deprecated for removal in Java 18** — use `Cleaner` or `try-with-resources`).

### 3.7 SOLID Principles & Essential Design Patterns

| Principle | Meaning | Violation → Fix in Spring/Java |
| :--- | :--- | :--- |
| **S**ingle Responsibility | One reason to change | God `OrderService` (save + email + PDF) → split into `OrderService`, `EmailNotifier`, `InvoiceGenerator` |
| **O**pen/Closed | Open for extension, closed for modification | `if/else` on payment type → `PaymentStrategy` interface + Spring `Map<String, PaymentStrategy>` injection! |
| **L**iskov Substitution | Subtype must honor parent contract | `Square extends Rectangle` breaks `setWidth`/`setHeight` → use `Shape` interface |
| **I**nterface Segregation | Small, focused interfaces | Fat `Worker` (`code()`, `cook()`) → split `Developer`, `Chef` |
| **D**ependency Inversion | Depend on abstractions, not concretions | `new StripeClient()` → inject `PaymentGateway` interface via constructor |

**High-Frequency GoF Patterns in Interviews (with Spring Examples):**

| Pattern | Category | Real Spring / JDK Example |
| :--- | :--- | :--- |
| **Singleton** | Creational | Spring default bean scope (per `ApplicationContext`), `Runtime.getRuntime()` |
| **Factory Method** | Creational | `BeanFactory.getBean()`, `Calendar.getInstance()`, `Optional.of()` |
| **Builder** | Creational | Lombok `@Builder`, `StringBuilder`, `WebClient.builder()`, `UriComponentsBuilder` |
| **Prototype** | Creational | Spring `@Scope("prototype")`, `clone()` |
| **Adapter** | Structural | `HandlerAdapter` in Spring MVC, `Arrays.asList()`, `InputStreamReader` |
| **Decorator** | Structural | Java I/O (`BufferedInputStream(new FileInputStream(...))`), Resilience4j `Decorators` |
| **Proxy** | Structural | Spring AOP (`@Transactional`, `@Cacheable`, `@Async`), Hibernate lazy proxies, Feign client |
| **Facade** | Structural | `JdbcTemplate`, `SLF4J` over Logback/Log4j2, API Gateway |
| **Strategy** | Behavioral | `Comparator`, Spring Security `AuthenticationProvider`, `Map<String, PaymentStrategy>` |
| **Template Method** | Behavioral | `JdbcTemplate`, `RestTemplate`, `AbstractList` |
| **Observer** | Behavioral | Spring `ApplicationEventPublisher` / `@EventListener` / `@TransactionalEventListener` |
| **Chain of Responsibility** | Behavioral | Servlet `FilterChain`, Spring Security `SecurityFilterChain`, Spring Cloud Gateway filters |

```java
// Strategy Pattern — Spring DI Idiom (INSTANT 4-YoE bonus points!)
public interface PaymentStrategy {
    PaymentMode mode();
    PaymentResult pay(BigDecimal amount);
}

@Service
public class PaymentProcessor {
    private final Map<PaymentMode, PaymentStrategy> strategies;

    public PaymentProcessor(List<PaymentStrategy> strategyList) {
        this.strategies = strategyList.stream()
            .collect(Collectors.toUnmodifiableMap(PaymentStrategy::mode, Function.identity()));
    }

    public PaymentResult process(PaymentMode mode, BigDecimal amount) {
        PaymentStrategy strategy = Optional.ofNullable(strategies.get(mode))
            .orElseThrow(() -> new IllegalArgumentException("Unsupported mode: " + mode));
        return strategy.pay(amount);
    }
}
```

### 3.8 All 20 String Interview Coding Problems (Optimal Solutions)

```java
public final class StringInterviewSolutions {

    // 1. Reverse a String — O(n) time, O(n) space
    static String reverse(String s) {
        char[] ch = s.toCharArray();
        for (int l = 0, r = ch.length - 1; l < r; l++, r--) {
            char tmp = ch[l]; ch[l] = ch[r]; ch[r] = tmp;
        }
        return new String(ch);
    }

    // 2. Palindrome Check — O(n) time, O(1) space
    static boolean isPalindrome(String s) {
        for (int l = 0, r = s.length() - 1; l < r; l++, r--) {
            if (s.charAt(l) != s.charAt(r)) return false;
        }
        return true;
    }

    // 3. Count Words (handles multiple spaces) — O(n)
    static long countWords(String s) {
        if (s == null || s.isBlank()) return 0;
        return s.trim().split("\\s+").length;
    }

    // 4. Character Frequency (insertion order) — O(n)
    static Map<Character, Integer> charFrequency(String s) {
        Map<Character, Integer> freq = new LinkedHashMap<>();
        for (char c : s.toCharArray()) freq.merge(c, 1, Integer::sum);
        return freq;
    }

    // 5. Anagram Check (Unicode-safe with Map; int[26] if lowercase ASCII) — O(n)
    static boolean isAnagram(String a, String b) {
        if (a.length() != b.length()) return false;
        int[] counts = new int[26];
        for (int i = 0; i < a.length(); i++) {
            counts[a.charAt(i) - 'a']++;
            counts[b.charAt(i) - 'a']--;
        }
        for (int c : counts) if (c != 0) return false;
        return true;
    }

    // 6. Remove Duplicate Characters (preserving order) — O(n)
    static String removeDuplicates(String s) {
        Set<Character> seen = new LinkedHashSet<>();
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) if (seen.add(c)) sb.append(c);
        return sb.toString();
    }

    // 7. First Non-Repeating Character — O(n)
    static Optional<Character> firstNonRepeating(String s) {
        Map<Character, Integer> freq = charFrequency(s); // LinkedHashMap preserves order!
        return freq.entrySet().stream()
            .filter(e -> e.getValue() == 1)
            .map(Map.Entry::getKey)
            .findFirst();
    }

    // 8. Only Digits Check — O(n)
    static boolean onlyDigits(String s) {
        return s != null && !s.isEmpty() && s.chars().allMatch(Character::isDigit);
    }

    // 9. Count Vowels and Consonants — O(n)
    static int[] countVowelsConsonants(String s) {
        int v = 0, c = 0;
        for (char ch : s.toLowerCase(Locale.ROOT).toCharArray()) {
            if (ch >= 'a' && ch <= 'z') {
                if ("aeiou".indexOf(ch) >= 0) v++; else c++;
            }
        }
        return new int[]{v, c};
    }

    // 10. Longest Word in a Sentence — O(n)
    static String longestWord(String s) {
        return Arrays.stream(s.trim().split("\\s+"))
            .max(Comparator.comparingInt(String::length))
            .orElse("");
    }

    // 11. All Substrings — O(n^2) substrings (O(n^3) total char copy)
    static List<String> allSubstrings(String s) {
        List<String> res = new ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            for (int j = i + 1; j <= s.length(); j++) res.add(s.substring(i, j));
        }
        return res;
    }

    // 12. String Rotation Check ("abcd", "cdab") — O(n)
    static boolean isRotation(String a, String b) {
        return a.length() == b.length() && (a + a).contains(b);
    }

    // 13. All Unique Characters — O(n)
    static boolean hasUniqueChars(String s) {
        Set<Character> seen = new HashSet<>();
        for (char c : s.toCharArray()) if (!seen.add(c)) return false;
        return true;
    }

    // 14. Longest Palindromic Substring (Expand Around Center) — O(n^2) time, O(1) space
    static String longestPalindrome(String s) {
        if (s == null || s.length() < 2) return s;
        int start = 0, maxLen = 1;
        for (int i = 0; i < s.length(); i++) {
            int odd = expand(s, i, i);
            int even = expand(s, i, i + 1);
            int len = Math.max(odd, even);
            if (len > maxLen) {
                maxLen = len;
                start = i - (len - 1) / 2;
            }
        }
        return s.substring(start, start + maxLen);
    }
    private static int expand(String s, int l, int r) {
        while (l >= 0 && r < s.length() && s.charAt(l) == s.charAt(r)) { l--; r++; }
        return r - l - 1;
    }

    // 15. Run-Length String Compression ("aaabbc" -> "a3b2c1") — O(n)
    static String compress(String s) {
        if (s == null || s.isEmpty()) return s;
        StringBuilder sb = new StringBuilder();
        int count = 1;
        for (int i = 1; i <= s.length(); i++) {
            if (i < s.length() && s.charAt(i) == s.charAt(i - 1)) {
                count++;
            } else {
                sb.append(s.charAt(i - 1)).append(count);
                count = 1;
            }
        }
        return sb.toString();
    }

    // 16. Title Case ("java is fun" -> "Java Is Fun") — O(n)
    static String toTitleCase(String s) {
        return Arrays.stream(s.trim().split("\\s+"))
            .filter(w -> !w.isEmpty())
            .map(w -> Character.toUpperCase(w.charAt(0)) + w.substring(1).toLowerCase(Locale.ROOT))
            .collect(Collectors.joining(" "));
    }

    // 17. Remove Specific Character — O(n)
    static String removeChar(String s, char target) {
        StringBuilder sb = new StringBuilder(s.length());
        for (char c : s.toCharArray()) if (c != target) sb.append(c);
        return sb.toString();
    }

    // 18. Split Without Built-in split() — O(n)
    static List<String> manualSplit(String s, char delim) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c == delim) { parts.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        parts.add(cur.toString());
        return parts;
    }

    // 19. Regex Match ("abc123" vs "[a-z]+[0-9]+")
    static boolean matchesPattern(String s, String regex) {
        return s.matches(regex); // Note: precompile Pattern.compile(regex) if called in a hot loop!
    }

    // 20. Most Frequent Character — O(n)
    static Optional<Character> mostFrequentChar(String s) {
        return charFrequency(s).entrySet().stream()
            .max(Map.Entry.comparingByValue())
            .map(Map.Entry::getKey);
    }
}
```

---

## 4. Multithreading, Concurrency & Virtual Threads

### 4.1 Thread Lifecycle, `start()` vs `run()`, Methods & Daemon Threads

```mermaid
stateDiagram-v2
    [*] --> NEW : new Thread()
    NEW --> RUNNABLE : start()
    RUNNABLE --> BLOCKED : waiting for monitor lock
    BLOCKED --> RUNNABLE : lock acquired
    RUNNABLE --> WAITING : wait() / join() / LockSupport.park()
    WAITING --> RUNNABLE : notify() / notifyAll() / target finishes / unpark()
    RUNNABLE --> TIMED_WAITING : sleep(ms) / wait(ms) / join(ms)
    TIMED_WAITING --> RUNNABLE : timeout / notify()
    RUNNABLE --> TERMINATED : run() exits or uncaught exception
    TERMINATED --> [*]
```

- Calling `run()` directly executes on the **current thread** (no new OS thread!). Always call `start()`.
- Prefer `Runnable` / `Callable` over `extends Thread` (Java lacks multiple inheritance + decouples task from execution pool).
- **8 `Thread` constructors:** `()`, `(Runnable)`, `(String)`, `(Runnable, String)`, `(ThreadGroup, String)`, `(ThreadGroup, Runnable)`, `(ThreadGroup, Runnable, String)`, `(ThreadGroup, Runnable, String, long stackSize)`.
- **Daemon threads** (GC, metrics): Must call `setDaemon(true)` **before `start()`**; JVM exits once all non-daemon (user) threads finish (never put critical DB cleanup in daemon threads!).
- **`join()` Trap:** Starting `t1.start(); t2.start(); t3.start();` then calling `t1.join(); t2.join(); t3.join();` runs all three **concurrently**; `main` simply waits for all three to finish before proceeding.
- **`wait()` vs `sleep()`:** `wait()` is on `Object`, **releases monitor lock**, called inside `synchronized` (else `IllegalMonitorStateException`). `sleep()` is static on `Thread`, **keeps all locks**!
- **`interrupt()` vs `interrupted()` vs `isInterrupted()`:** Cooperative cancellation only. `Thread.interrupted()` (static) checks **and clears** the current thread's flag; `t.isInterrupted()` (instance) checks **without clearing**. When catching `InterruptedException`, **restore the flag**: `Thread.currentThread().interrupt();`!

### 4.2 Synchronization, `ReentrantLock`, `ReadWriteLock` *(Pending)* & `Reentrant Monitor` *(Pending)*

| Mechanism | Reentrant? | Fair Mode? | Timed / Interruptible Acquire? | Multiple Wait Queues (`Condition`)? | Releases Lock on Exception? | Best Use Case |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `synchronized` | Yes | No | No | 1 (`wait`/`notify`) | Automatic | Simple critical sections (and great with Virtual Threads on Java 24+/25!) |
| `ReentrantLock` | Yes | Optional (`new ReentrantLock(true)`) | Yes (`tryLock(t, unit)`, `lockInterruptibly()`) | Yes (`lock.newCondition()`) | Manual (`try/finally`!) | Need timeout, fairness, interruptibility, or multiple wait conditions |
| `ReadWriteLock` | Yes | Optional | Yes | Write lock only | Manual (`try/finally`!) | Read-heavy shared state (in-memory config/cache) |
| `StampedLock` (Java 8) | **No** | No | Yes | No | Manual (`try/finally`!) | Extreme read-heavy stats with optimistic read (must validate stamp!) |

#### `ReadWriteLock` (Completes PDF Pending Topic)
Allows **many concurrent readers OR exactly one exclusive writer** (no reader during write). Note: lock **downgrade** (write → read while holding write) is allowed; lock **upgrade** (read → write) **deadlocks**!
```java
public class InMemoryPriceCache {
    private final Map<String, BigDecimal> prices = new HashMap<>();
    private final ReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final Lock readLock = rwLock.readLock();
    private final Lock writeLock = rwLock.writeLock();

    public BigDecimal getPrice(String sku) {
        readLock.lock(); // multiple threads can enter here simultaneously
        try {
            return prices.get(sku);
        } finally {
            readLock.unlock();
        }
    }

    public void updatePrice(String sku, BigDecimal price) {
        writeLock.lock(); // exclusive: blocks all readers & other writers
        try {
            prices.put(sku, price);
        } finally {
            writeLock.unlock();
        }
    }
}
```

#### Reentrant Monitor & Bounded Producer-Consumer with `Condition` (Completes PDF Pending Topic)
A **reentrant monitor** tracks a **hold count** plus the owning thread so the same thread calling `methodA()` → `methodB()` (both guarded by the same lock) increments the count (`1 → 2`) instead of deadlocking itself, releasing the monitor only when the count returns to `0`.
Using `ReentrantLock` + **two `Condition` queues** (`notFull`, `notEmpty`) avoids waking up the wrong thread type (better than single `notifyAll()`):
```java
public class BoundedBuffer<T> {
    private final Queue<T> queue = new ArrayDeque<>();
    private final int capacity;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notFull  = lock.newCondition();
    private final Condition notEmpty = lock.newCondition();

    public BoundedBuffer(int capacity) { this.capacity = capacity; }

    public void put(T item) throws InterruptedException {
        lock.lock();
        try {
            while (queue.size() == capacity) { // ALWAYS `while`, never `if` (spurious wakeup!)
                notFull.await();
            }
            queue.add(item);
            notEmpty.signal(); // wakes only a consumer, not another producer
        } finally {
            lock.unlock();
        }
    }

    public T take() throws InterruptedException {
        lock.lock();
        try {
            while (queue.isEmpty()) {
                notEmpty.await();
            }
            T item = queue.remove();
            notFull.signal();
            return item;
        } finally {
            lock.unlock();
        }
    }
}
```
*(In real applications, simply use `ArrayBlockingQueue` or `LinkedBlockingQueue` — don't reinvent it unless asked in an interview!)*

#### `volatile` vs `Atomic*` (CAS) vs `synchronized`
- **`volatile`**: Guarantees **visibility** (flushes/reads CPU cache ↔ main memory) and **ordering** (memory barrier prevents reordering). Does **NOT** guarantee **atomicity** for compound operations (`count++` is read → add → write = race condition!). Great for boolean stop flags and DCL Singleton reference.
- **`AtomicInteger` / `AtomicReference` / `LongAdder`**: Lock-free **CAS (Compare-And-Swap)** CPU instruction. Wait-free reads; retry loop on contention.
  - **ABA Problem:** Value changes `A → B → A`; plain CAS thinks nothing changed. Fix with `AtomicStampedReference<T>` (value + integer version stamp).
  - Under extreme write contention (e.g., metrics counters), prefer **`LongAdder`** over `AtomicLong` (stripes counters across cells and sums on read!).
- **Lock Striping (Custom Lock Objects):** Guard two independent fields with two `private final Object lockA = new Object();` / `lockB` (never lock on `String` literals or boxed `Integer` — they're interned/cached and shared globally!).

### 4.3 Deadlock, Starvation, Priority Inversion, `Semaphore`, `CountDownLatch`, `CyclicBarrier` & `ThreadLocal`

- **4 Coffman Conditions for Deadlock:** Mutual Exclusion · Hold & Wait · No Preemption · Circular Wait.
- **Break Deadlock:** Enforce **consistent lock ordering** (e.g., lock account with smaller `id` first!), use `tryLock(timeout)` with backoff, detect in prod via `jstack <pid>` / `ThreadMXBean.findDeadlockedThreads()`.
- **Starvation:** Low-priority or unlucky thread never gets CPU/lock (use fair `ReentrantLock(true)`).
- **Priority Inversion:** High-priority thread blocked on a lock held by a low-priority thread that keeps getting preempted by medium-priority threads.
- **Synchronizers Comparison:**
  - **`Semaphore(permits)`**: Caps concurrent access to N resources (DB connections, rate guard).
  - **`CountDownLatch(n)`**: One-shot gate (`await()` waits until `n` calls to `countDown()` reach `0`). Cannot be reset.
  - **`CyclicBarrier(n, action)`**: N threads wait for *each other* at a rendezvous point, runs optional barrier action, **auto-resets** for next round.
- **`ThreadLocal` Memory Leak Trap:** In Servlet containers (Tomcat), worker threads are **reused from a pool**. If you set `ThreadLocal` (user context, tenant ID, `SimpleDateFormat`) and forget **`threadLocal.remove()` in a `finally` block**, the next HTTP request on that thread inherits the previous user's data (**security breach + memory leak!**).

### 4.4 `ThreadPoolExecutor` Sizing & `CompletableFuture` Production Pipeline

Avoid `Executors.newFixedThreadPool()` / `newCachedThreadPool()` in high-traffic prod!
- `newFixedThreadPool` / `newSingleThreadExecutor`: **unbounded `LinkedBlockingQueue`** → `OutOfMemoryError` if tasks pile up!
- `newCachedThreadPool`: **`Integer.MAX_VALUE` max threads** → OS thread exhaustion!

Always construct **`ThreadPoolExecutor` explicitly**:
```java
@Bean(name = "ioExecutor", destroyMethod = "shutdown")
public ExecutorService ioExecutor() {
    int cores = Runtime.getRuntime().availableProcessors();
    // Sizing Formulas:
    //   CPU-bound tasks:  threads ≈ N_cpu + 1
    //   I/O-bound tasks:  threads ≈ N_cpu * U_cpu * (1 + W/C)  (e.g., 4 cores * 1 * (1 + 9) = 40, capped by downstream pool!)
    return new ThreadPoolExecutor(
        cores * 2,                                     // corePoolSize
        cores * 4,                                     // maxPoolSize
        60L, TimeUnit.SECONDS,                         // keepAliveTime for idle non-core threads
        new ArrayBlockingQueue<>(200),                 // BOUNDED queue -> prevents OOM!
        r -> {
            Thread t = new Thread(r, "order-io-" + UUID.randomUUID().toString().substring(0, 6));
            t.setDaemon(false);
            return t;
        },
        new ThreadPoolExecutor.CallerRunsPolicy()      // natural backpressure (or AbortPolicy + 429)
    );
}
```
> **Thread Execution Order in `ThreadPoolExecutor`:**
> 1. Running threads `< corePoolSize` → create core thread immediately.
> 2. Else if queue NOT full → enqueue task! (Does **NOT** scale to `maxPoolSize` yet!)
> 3. Else if running threads `< maxPoolSize` → create non-core thread.
> 4. Else → `RejectedExecutionHandler` (`AbortPolicy`, `CallerRunsPolicy`, `DiscardPolicy`, `DiscardOldestPolicy`).

#### Production `CompletableFuture` Aggregation (Fan-Out / Fan-In)
```java
public OrderSummary fetchSummary(String userId, String orderId, ExecutorService ioExecutor) {
    // Pass custom executor — NEVER block ForkJoinPool.commonPool()!
    CompletableFuture<UserDto> userF = CompletableFuture
        .supplyAsync(() -> userClient.getUser(userId), ioExecutor)
        .orTimeout(2, TimeUnit.SECONDS)                                // Java 9+ timeout
        .exceptionally(ex -> UserDto.guest(userId));                   // graceful fallback

    // Sequential dependent call -> thenCompose (flattens CF<CF<Credit>> -> CF<Credit>!)
    // Use thenApply ONLY for sync transformations (User -> UserName)
    CompletableFuture<CreditDto> creditF = userF
        .thenComposeAsync(u -> creditClient.getScore(u.pan()), ioExecutor)
        .handle((res, ex) -> ex != null ? CreditDto.unknown() : res);  // runs on success OR failure

    CompletableFuture<OrderDto> orderF = CompletableFuture
        .supplyAsync(() -> orderClient.getOrder(orderId), ioExecutor)
        .orTimeout(2, TimeUnit.SECONDS);

    // Combine two independent futures -> thenCombine; wait for N futures -> allOf; race -> anyOf
    return orderF.thenCombine(creditF, (order, credit) ->
            new OrderSummary(order, userF.join(), credit))
        .join();
}
```
- `thenApply(fn)` = `map` (sync transform) · `thenCompose(fn)` = `flatMap` (async dependent call) · `thenAccept(consumer)` = terminal side-effect (`Void`) · `thenRun(runnable)` = no input, no output.
- `allOf(f1, f2, f3)` returns `CompletableFuture<Void>`; combine results inside `thenApply(v -> List.of(f1.join(), f2.join(), f3.join()))`.
- **Exception Handling:** `exceptionally` runs *only on error* and recovers; `handle` runs *always* (can transform result or recover error); `whenComplete` runs *always* for logging/metrics without changing the result or swallowing the error.
- **Shutdown:** `shutdown()` stops accepting new tasks & drains; `shutdownNow()` interrupts running tasks. Always follow `shutdown()` with `awaitTermination(...)`!

### 4.5 Virtual Threads (Project Loom — Java 21 LTS & JEP 491 in Java 24/25)

- **What:** Lightweight JVM-managed threads (`M:N` scheduling) mounted onto a small pool of OS **carrier threads** (`ForkJoinPool`, size ≈ CPU cores). When a virtual thread hits a blocking I/O call (`Socket`, JDBC, `Thread.sleep`), the JVM **unmounts** its continuation stack onto the heap and frees the carrier thread to run another virtual thread.
- **Spring Boot 3.2+ Enablement (1 property!):** `spring.threads.virtual.enabled=true`
- **Virtual vs Platform Threads:**
  - **Virtual Threads:** I/O-bound workloads (REST APIs, microservices, DB calls). **Never pool virtual threads!** Create one per task (`Executors.newVirtualThreadPerTaskExecutor()`). Always daemon threads, fixed normal priority.
  - **Platform Threads:** CPU-bound computations (video encoding, crypto, matrix math) where blocking doesn't occur.
- **Pinning Trap (CRITICAL 4-YoE Detail!):**
  - **In Java 21–23:** Blocking inside a **`synchronized` block/method** or native JNI call **pinned** the carrier thread, starving the whole JVM! Fix: replace `synchronized` around I/O with `ReentrantLock`, detect via `-Djdk.tracePinnedThreads=full` or JFR `jdk.VirtualThreadPinned`.
  - **In Java 24 & Java 25 LTS (JEP 491):** **`synchronized` pinning is eliminated!** Monitors are tracked per virtual thread, so blocking inside `synchronized` / `Object.wait()` cleanly unmounts. Residual pinning only remains for native JNI / FFM calls and class initialization (`<clinit>`).
- **Moved Bottleneck Warning:** Scaling from 200 Tomcat threads to 50,000 virtual threads **will crush HikariCP (default 10 connections)** or downstream APIs unless you throttle with `Semaphore` / Resilience4j `Bulkhead` / connection pool tuning!

---

## 5. Modern Java Features (Java 8 → Java 21 / 25 LTS)

### 5.1 Functional Interfaces, Lambdas & Method References

A **Functional Interface** (`@FunctionalInterface` optional, recommended) has **exactly one abstract method (SAM)** plus any number of `default`, `static`, or `java.lang.Object` methods.

| Interface | Signature | Helper Composition | Example |
| :--- | :--- | :--- | :--- |
| `Predicate<T>` | `boolean test(T t)` | `and()`, `or()`, `negate()`, `Predicate.not()` | `s -> s.length() > 3` |
| `Consumer<T>` | `void accept(T t)` | `andThen()` | `System.out::println` |
| `Supplier<T>` | `T get()` | — | `UUID::randomUUID` |
| `Function<T,R>` | `R apply(T t)` | `andThen()` (this → after) · **`compose()` (before → this!)** | `String::length` |
| `UnaryOperator<T>` | `T apply(T t)` | extends `Function<T,T>` | `s -> s.trim()` |
| `BinaryOperator<T>` | `T apply(T a, T b)` | extends `BiFunction<T,T,T>` | `Integer::sum` |
| `BiPredicate/BiConsumer/BiFunction` | 2 inputs | Same chaining | `(k, v) -> ...` |

- **Lambda variable capture:** Local variables referenced inside a lambda must be **final or effectively final** (because lambdas capture the value copy on the stack, avoiding thread-safety hazards).
- **4 Method References:** `StaticClass::method` · `instance::method` · `ClassName::instanceMethod` (arbitrary object, e.g., `String::toUpperCase`) · `ClassName::new` (constructor).
- **Default Method Diamond Problem:** If a class implements two interfaces with the same `default` method signature, it **must override** it and explicitly pick `InterfaceA.super.foo()`.

### 5.2 Stream API Classification & Rules

| Stage | Stateless | Stateful | Short-Circuiting |
| :--- | :--- | :--- | :--- |
| **Intermediate (Lazy)** | `map`, `flatMap`, `filter`, `peek`, `mapToInt/Long/Double` | `distinct`, `sorted` | `limit`, `skip` *(bounded stateful)*, `takeWhile`, `dropWhile` (Java 9) |
| **Terminal (Eager)** | `forEach`, `collect`, `reduce`, `count`, `min`, `max`, `toArray`, `toList` (Java 16) | — | `findFirst`, `findAny`, `anyMatch`, `allMatch`, `noneMatch` |

- **Single-Use Rule:** Calling a second terminal op on a consumed `Stream` throws `IllegalStateException: stream has already been operated upon or closed`. Fix: wrap creation in `Supplier<Stream<T>>` or stream from the source collection again.
- **Lazy Evaluation:** Intermediate operations do **zero work** until a terminal operation fires. `peek()` is strictly for debugging — never mutate state in `peek()`.
- **`Collectors.toList()` vs `Stream.toList()` (Java 16) vs `Collectors.toUnmodifiableList()` (Java 10):**
  - `Collectors.toList()`: Mutable `ArrayList` (by contract not guaranteed, practically yes), **allows `null`**.
  - `Stream.toList()`: **Unmodifiable**, **allows `null`**.
  - `Collectors.toUnmodifiableList()`: **Unmodifiable**, **rejects `null` (NPE)**.
- **Parallel Stream Dangers:** Shares global `ForkJoinPool.commonPool()`. **Never** use for blocking I/O (DB/HTTP), tiny collections (< 10k elements), ordered/stateful ops (`limit`/`findFirst`), or mutating shared non-thread-safe collections (`list.add(...)` inside `forEach`).

### 5.3 Top 15 4-YoE Stream Coding Interview Problems

```java
record Employee(int id, String name, String dept, double salary, List<String> skills) {}

public class StreamInterviewProblems {

    // 1. 2nd Highest Salary (HANDLES TIES properly — PDF p.6 skips duplicate salaries wrong!)
    static Optional<Double> secondHighestSalary(List<Employee> emps) {
        return emps.stream()
            .map(Employee::salary)
            .distinct()                                     // critical for ties!
            .sorted(Comparator.reverseOrder())
            .skip(1)
            .findFirst();
    }

    // 2. All Employees Having the Nth Highest Salary
    static List<Employee> nthHighestEarners(List<Employee> emps, int n) {
        return emps.stream()
            .collect(Collectors.groupingBy(Employee::salary,
                () -> new TreeMap<>(Comparator.reverseOrder()), Collectors.toList()))
            .values().stream()
            .skip(n - 1L)
            .findFirst()
            .orElse(List.of());
    }

    // 3. Highest Paid Employee in Each Department
    static Map<String, Optional<Employee>> topEarnerByDept(List<Employee> emps) {
        return emps.stream().collect(Collectors.groupingBy(
            Employee::dept,
            Collectors.maxBy(Comparator.comparingDouble(Employee::salary))
        ));
    }

    // 4. Average Salary & Count per Department
    static Map<String, DoubleSummaryStatistics> deptStats(List<Employee> emps) {
        return emps.stream().collect(Collectors.groupingBy(
            Employee::dept,
            Collectors.summarizingDouble(Employee::salary)
        ));
    }

    // 5. Sort Map by Value Descending (MUST use LinkedHashMap — NOT default HashMap!)
    static Map<String, Integer> sortMapByValueDesc(Map<String, Integer> map) {
        return map.entrySet().stream()
            .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()))
            .collect(Collectors.toMap(
                Map.Entry::getKey,
                Map.Entry::getValue,
                (oldVal, newVal) -> oldVal,
                LinkedHashMap::new                          // preserves sort order!
            ));
    }

    // 6. Character Frequency Preserving Insertion Order — O(n)
    static Map<Character, Long> charFreq(String input) {
        return input.chars()
            .mapToObj(c -> (char) c)
            .collect(Collectors.groupingBy(Function.identity(), LinkedHashMap::new, Collectors.counting()));
    }

    // 7. Find Duplicate Words & Counts (O(n) — NOT O(n^2) Collections.frequency!)
    static Map<String, Long> duplicateWords(String sentence) {
        return Arrays.stream(sentence.toLowerCase(Locale.ROOT).split("\\s+"))
            .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()))
            .entrySet().stream()
            .filter(e -> e.getValue() > 1)
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    // 8. Flatten Nested Skills (Unique, Sorted) — flatMap
    static List<String> uniqueSortedSkills(List<Employee> emps) {
        return emps.stream()
            .map(Employee::skills)
            .filter(Objects::nonNull)
            .flatMap(Collection::stream)
            .distinct()
            .sorted()
            .toList();
    }

    // 9. Partition Employees: Salary >= 100k vs < 100k
    static Map<Boolean, List<Employee>> partitionBySalary(List<Employee> emps, double threshold) {
        return emps.stream().collect(Collectors.partitioningBy(e -> e.salary() >= threshold));
    }

    // 10. Group by First Letter -> List of Employee IDs (groupingBy + mapping)
    static Map<Character, List<Integer>> idsByInitial(List<Employee> emps) {
        return emps.stream().collect(Collectors.groupingBy(
            e -> Character.toUpperCase(e.name().charAt(0)),
            Collectors.mapping(Employee::id, Collectors.toList())
        ));
    }

    // 11. Duplicate Key Handling in Collectors.toMap (avoids IllegalStateException!)
    static Map<String, Double> highestSalaryByName(List<Employee> emps) {
        return emps.stream().collect(Collectors.toMap(
            Employee::name,
            Employee::salary,
            Math::max                                       // merge function resolves collisions!
        ));
    }

    // 12. Join Department Names with Delimiter, Prefix & Suffix
    static String joinDepts(List<Employee> emps) {
        return emps.stream().map(Employee::dept).distinct().sorted()
            .collect(Collectors.joining(", ", "[", "]"));
    }

    // 13. Sum of Even Numbers using reduce vs primitive IntStream (zero boxing!)
    static int sumEvens(int[] nums) {
        return Arrays.stream(nums).filter(n -> n % 2 == 0).sum();
    }

    // 14. Collectors.collectingAndThen (unwrap Optional directly)
    static Map<String, String> highestPaidNameByDept(List<Employee> emps) {
        return emps.stream().collect(Collectors.groupingBy(
            Employee::dept,
            Collectors.collectingAndThen(
                Collectors.maxBy(Comparator.comparingDouble(Employee::salary)),
                opt -> opt.map(Employee::name).orElse("N/A")
            )
        ));
    }

    // 15. Merge Two Lists Without Duplicates Preserving Order
    static <T> List<T> mergeUnique(List<T> a, List<T> b) {
        return Stream.concat(a.stream(), b.stream()).distinct().toList();
    }
}
```

### 5.4 `Optional` Best Practices & `java.time` API

- **`orElse(default)` vs `orElseGet(supplier)`:**
  - `orElse(expensiveCall())` **ALWAYS invokes `expensiveCall()`** even when `Optional` is present!
  - `orElseGet(() -> expensiveCall())` invokes the supplier **lazily ONLY when empty**.
- **`map()` vs `flatMap()`:** Use `map()` when mapper returns `U`; use `flatMap()` when mapper already returns `Optional<U>` (prevents `Optional<Optional<U>>`).
- **Safe Nested Navigation:**
  ```java
  String dName = Optional.ofNullable(objA)
      .map(ClassA::getClassB)
      .map(ClassB::getClassC)
      .map(ClassC::getClassD)
      .map(ClassD::getDname)
      .orElse("DEFAULT");
  ```
- **Chaining Optionals (Java 9+):** `optA.or(() -> optB).or(() -> optC)` · `opt.stream()` returns 0 or 1 element stream · `opt.ifPresentOrElse(val -> ..., () -> ...)`.
- **Anti-Patterns:** Never use `Optional` as a **method parameter**, **entity/DTO field** (not `Serializable`!), or wrap a `List` (return `List.of()` instead). Never call `.get()` without checking — use `orElseThrow(...)`.
- **`java.time` (JSR-310) vs Legacy `Date`/`SimpleDateFormat`:**
  - `SimpleDateFormat` is **mutable & NOT thread-safe** (corrupts dates or throws `NumberFormatException` under concurrency!).
  - **`DateTimeFormatter` IS immutable & thread-safe** — reuse as a `static final` constant!
  - Prefer `Instant` (UTC epoch) for DB/APIs, `LocalDate` for DOB/holidays, `ZonedDateTime` for DST-aware scheduling, `Duration` (time) vs `Period` (dates).

### 5.5 Java 9 → Java 21 Quick Feature Matrix

| Version | Feature | Key Syntax / Interview Point |
| :--- | :--- | :--- |
| **Java 9** | `try-with-resources` effectively final · Stream `takeWhile`/`dropWhile`/`iterate(seed, hasNext, next)`/`ofNullable` · Private interface methods · `List.of`/`Map.of` · JPMS Modules | `takeWhile` stops on first `false` (unlike `filter` which checks all elements!) |
| **Java 10** | `var` (local type inference only — NOT fields/params/returns; must be initialized!) · `Collectors.toUnmodifiableList()` | `var map = new HashMap<String, List<Order>>();` |
| **Java 11** *(LTS)* | `var` in lambdas (allows annotations like `(@NonNull var x) ->`) · `HttpClient` · `String.isBlank/strip/repeat/lines` · `Files.readString` | `strip()` handles Unicode whitespace; `trim()` only ASCII `<= \u0020` |
| **Java 14** | **Switch Expressions** (`->`, `yield` for multi-line blocks, exhaustive, no fall-through!) | `int days = switch (m) { case FEB -> 28; default -> { yield 30; } };` |
| **Java 15** | **Text Blocks** (`"""..."""`) | Ideal for SQL/JPQL/JSON test fixtures |
| **Java 16** | **Pattern Matching for `instanceof`** · **Records** · `Stream.toList()` | `if (obj instanceof String s && !s.isBlank())` |
| **Java 17** *(LTS)* | **Sealed Classes** (`permits`, subclasses must be `final`, `sealed`, or `non-sealed`) | Algebraic Data Types (ADTs) — compiler enforces exhaustive `switch`! |
| **Java 21** *(LTS)* | **Virtual Threads** (JEP 444) · **Pattern Matching for `switch`** · **Record Patterns** · **Sequenced Collections** (`getFirst`/`getLast`/`reversed`) · Unnamed classes/instance `main` (preview in 21; finalized in Java 25!) | Great for modeling domain states & I/O-bound microservices |

```java
// Combined Java 17/21 Domain Modeling: Sealed Interface + Record + Exhaustive Switch
public sealed interface PaymentStatus permits Pending, Completed, Failed {
    record Pending(String txId, Instant startedAt) implements PaymentStatus {}
    record Completed(String txId, BigDecimal amount) implements PaymentStatus {}
    record Failed(String txId, String reason) implements PaymentStatus {}
}

String describe(PaymentStatus status) {
    return switch (status) {
        case Pending(var id, var at)      -> "Processing " + id + " since " + at;
        case Completed(var id, var amt)   -> "Paid " + amt + " (" + id + ")";
        case Failed(var id, var reason)   -> "Failed " + id + ": " + reason;
        // No `default` needed — compiler proves exhaustiveness!
    };
}
```
*(Record rules: implicitly `final`, cannot extend another class (can implement interfaces), immutable shallow fields, compact constructor for validation, auto-generates `equals`/`hashCode`/`toString`/accessors (`field()` not `getField()`). Don't use Records as JPA `@Entity` — Hibernate requires mutable proxies & no-arg constructor!)*

---

## 6. Spring Framework, Spring Boot & Spring Security 6

### 6.1 IoC Container, Auto-Configuration & Dependency Injection

- **`BeanFactory` vs `ApplicationContext`:** `BeanFactory` is the basic lazy container (creates beans on `getBean()`). `ApplicationContext` extends it with **eager singleton initialization**, i18n, `ApplicationEventPublisher`, AOP auto-proxy, and `Environment`/properties. Always use `ApplicationContext` (Spring Boot does).
- **`@SpringBootApplication`** = `@SpringBootConfiguration` + `@EnableAutoConfiguration` (reads `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` in Boot 3, previously `spring.factories`!) + `@ComponentScan`.
- **DI Types — Why Constructor Injection Wins:**
  - Allows **`private final`** immutable dependencies.
  - Fails fast at **startup** (no hidden `NullPointerException`).
  - Easy unit testing **without Spring or Mockito reflection** (`new OrderService(mockRepo)`).
  - Surfaces SRP violations (too many constructor args = class doing too much).
  - No `@Autowired` needed when there is a single constructor (use Lombok `@RequiredArgsConstructor`).
- **Circular Dependencies:** Spring Boot **2.6+ forbids circular references by default** (`allow-circular-references=false`). Fix properly by extracting the shared logic to a 3rd service, publishing a Spring Event, or using `@Lazy` only as a last resort.
- **`@Lookup` Method Injection (Prototype inside Singleton):**
  Normally, injecting a `@Scope("prototype")` bean into a singleton gives the **same instance forever**. Fix: annotate a non-private, non-final, non-static method with `@Lookup` (Spring subclasses via CGLIB and returns a fresh prototype each call) OR inject `ObjectProvider<PrototypeBean>`.
- **Autowiring Conflict & `@Autowired` vs `@Inject` vs `@Resource` (Classic Trap!):**
  - `@Qualifier` **always overrides** `@Primary`. On constructors, place `@Qualifier("name")` on the **parameter**, NOT above the constructor!
  - **`@Autowired` & `@Inject` resolution order:** **1. Type → 2. `@Qualifier` → 3. Field Name**.
  - **`@Resource` (JSR-250) resolution order:** **1. Name → 2. Type → 3. `@Qualifier`** *(ignores `@Qualifier` if bean name matches the field name!)*.
  - Injecting `List<PaymentStrategy>` automatically wires **all** beans implementing that interface!

### 6.2 Bean Lifecycle, Scopes & `@Lazy`

```text
Instantiation -> Populate Properties (DI)
  -> Aware Interfaces (BeanNameAware, BeanFactoryAware, ApplicationContextAware)
  -> BeanPostProcessor.postProcessBeforeInitialization()
  -> @PostConstruct  -> InitializingBean.afterPropertiesSet()  -> @Bean(initMethod="...")
  -> BeanPostProcessor.postProcessAfterInitialization()   <-- Spring AOP / @Transactional wraps bean in PROXY HERE!
  -> [Bean Ready for Use]
  -> On Context Shutdown (singletons ONLY!):
     @PreDestroy  -> DisposableBean.destroy()  -> @Bean(destroyMethod="...")
```

> **3 High-Frequency Lifecycle Traps:**
> 1. **Prototype beans** do **NOT** have destruction callbacks invoked by Spring — caller must clean up resources!
> 2. **`@PostConstruct` runs BEFORE AOP proxy wrapping completes** on the bean itself — avoid calling `@Transactional` methods inside `@PostConstruct` (`ApplicationListener<ApplicationReadyEvent>` is safer for startup DB work!).
> 3. **Standalone non-Boot `AnnotationConfigApplicationContext`** won't trigger `@PreDestroy` unless you call `context.registerShutdownHook()` or `context.close()`.
> 4. **Injecting into a `static` field:** Assign inside the constructor or `@PostConstruct` (avoid in clean design — pass dependencies normally instead).

- **Scopes:** `singleton` (default, 1 per `ApplicationContext`) · `prototype` (new per request) · `request` · `session` · `application` (1 per `ServletContext`) · `websocket` · custom `SimpleThreadScope`. Web-aware scopes injected into singletons require `proxyMode = ScopedProxyMode.TARGET_CLASS` (automatic in `@RequestScope`/`@SessionScope`).
- **`@Lazy`:** To defer creation of a singleton, put `@Lazy` on **BOTH** the bean definition **AND** the injection point (otherwise eager injection forces creation anyway!).

### 6.3 Profiles, Externalized Config & `@ConditionalOn*`

- **Property Precedence (highest → lowest):** CLI args (`--server.port=8081`) → Java System Props (`-Dserver.port=...`) → OS Env Vars (`SERVER_PORT=...`) → `@TestPropertySource` → `application-{profile}.properties`/`.yml` → `application.properties`/`.yml` → `@PropertySource` → defaults.
- **Boot 2.4+ multi-doc YAML/properties:** Use `spring.config.activate.on-profile=dev` separated by `---`. Never mix `spring.profiles.active` inside a profile-specific document (`ConfigDataException`)!
- **`@ConfigurationProperties(prefix = "app.mail")` + `@Validated`:** Strongly preferred over scattered `@Value` — gives type-safe binding, relaxed binding (`max-retries` ↔ `maxRetries`), nested lists/records, and startup fail-fast validation.
- **Conditionals:** `@ConditionalOnProperty`, `@ConditionalOnMissingBean`, `@ConditionalOnBean`, `@ConditionalOnClass`, `@ConditionalOnExpression` (how Spring Boot auto-configuration decides what to load!).

### 6.4 `@Transactional` Deep Dive (Top 4-YoE Interview Topic!)

```java
// How it works: Spring wraps your bean in a Proxy (CGLIB/JDK).
// Caller -> Proxy.placeOrder() -> opens TX -> target.placeOrder() -> commits (or rolls back on RuntimeException/Error)
```

| Trap | Why It Breaks | Correct Fix |
| :--- | :--- | :--- |
| **Self-invocation** (`this.helper()`) | Bypasses the Spring proxy completely! | Extract `helper()` into another `@Service` bean, or use `TransactionTemplate`. |
| **`private` / `final` / `static` method** | Proxy cannot intercept `private`/`static` (or override `final` in CGLIB). | Make method `public` (and non-`final`). |
| **Checked exception** (`IOException`, `SQLException`) | Default rollback rule only covers **`RuntimeException` and `Error`**! | Add `@Transactional(rollbackFor = Exception.class)`. |
| **Swallowed exception** (`catch (Exception e) { log... }`) | Proxy never sees the exception → commits partial writes! | Rethrow, or call `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()`. |
| **External HTTP call inside `@Transactional`** | Holds DB connection from HikariCP for seconds → **pool exhaustion!** | Fetch/call external HTTP **outside** TX; keep `@Transactional` strictly around DB writes! |
| **Multi-threaded `@Async` inside `@Transactional`** | TX context is bound to `ThreadLocal` — new thread gets **no transaction**! | Pass IDs and open a fresh TX inside the async worker. |

**All 7 Propagation Types:**
- `REQUIRED` *(default)*: Join existing TX or start a new one.
- `REQUIRES_NEW`: **Suspend** outer TX, start an independent TX (commits/rolls back independently — great for audit logs!). *Warning: uses 2 DB connections simultaneously — can deadlock tiny HikariCP pools!*
- `SUPPORTS`: Join if exists, else run non-transactionally.
- `NOT_SUPPORTED`: Suspend existing TX, run non-transactionally.
- `MANDATORY`: Must run inside an existing TX, else throws exception.
- `NEVER`: Throws exception if a TX already exists.
- `NESTED`: Uses JDBC **savepoint** inside outer TX (not supported by all JPA dialects).

**Isolation Levels & Read Anomalies:**

| Isolation Level | Dirty Read | Non-Repeatable Read | Phantom Read | Cost |
| :--- | :---: | :---: | :---: | :--- |
| `READ_UNCOMMITTED` | Possible | Possible | Possible | Lowest |
| `READ_COMMITTED` *(PostgreSQL/Oracle default)* | Prevented | Possible | Possible | Low |
| `REPEATABLE_READ` *(MySQL InnoDB default)* | Prevented | Prevented | Prevented in InnoDB (MVCC/Gap locks); allowed by SQL std | Medium |
| `SERIALIZABLE` | Prevented | Prevented | Prevented | Highest (slow) |

*(Also use `@Transactional(readOnly = true)` on queries: skips Hibernate dirty-checking snapshot overhead and allows read-replica routing!)*

### 6.5 Scheduling, `@Async`, Logging, Validation & Global Exception Handling

- **`@Scheduled`:** Enable with `@EnableScheduling`. Default runs on a **single thread** (1 slow job blocks all others!). Configure `spring.task.scheduling.pool.size=5` or a custom `ThreadPoolTaskScheduler`. **`fixedRate`** measures start→start; **`fixedDelay`** measures end→start. In Kubernetes with 3 replicas, **ShedLock** prevents all 3 pods firing the same cron!
- **`@Async`:** Enable with `@EnableAsync`. Define a custom bounded `ThreadPoolTaskExecutor` (avoid default `SimpleAsyncTaskExecutor` which spawns unbounded threads!). Also implement `TaskDecorator` to propagate **MDC `traceId` & `SecurityContext`** across threads! Handle uncaught `void` errors with `AsyncUncaughtExceptionHandler`.
- **Logging:** SLF4J facade + Logback (default) or Log4j2. Always use parameterized logging `log.info("Order {} total {}", id, total)` (never string concatenation!). Use **MDC** (`MDC.put("traceId", ...)`) + JSON structured logging (`logstash-logback-encoder`) in microservices.
- **Validation:**
  - `@Valid` (Jakarta): Validates `@RequestBody` + nested objects (must place `@Valid` on nested field!). Failure → **`MethodArgumentNotValidException` (HTTP 400)**.
  - `@Validated` (Spring): Class-level annotation enabling validation on **`@PathVariable` / `@RequestParam` / `@Service` params** and **validation groups** (`CreateUser.class`, `UpdateUser.class`). Failure → **`ConstraintViolationException` (HTTP 500 by default unless mapped to 400 in `@RestControllerAdvice`!)**.
  - Custom constraint: `@Constraint(validatedBy = IpAddressValidator.class)` + `ConstraintValidator<Ann, String>`.
- **Global Exception Handling — Modern Spring Boot 3 RFC 7807 `ProblemDetail`:**
```java
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleNotFound(ResourceNotFoundException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        pd.setTitle("Resource Not Found");
        pd.setProperty("timestamp", Instant.now());
        return pd;
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setTitle("Invalid Request Parameter");
        return pd;
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
            .forEach(e -> fieldErrors.put(e.getField(), e.getDefaultMessage()));
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Validation failed");
        pd.setProperty("errors", fieldErrors);
        return ResponseEntity.badRequest().body(pd);
    }

    // Catch-all prevents Spring Security / Tomcat masking unhandled 500s as 403!
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error");
    }
}
```
- **Spring AOP:** Separates cross-cutting concerns (`@Aspect`, `@Pointcut`, `@Before`, `@After`, `@AfterReturning`, `@AfterThrowing`, `@Around`). Uses **JDK Dynamic Proxy** (when target implements an interface — though Spring Boot 2+ defaults to `proxy-target-class=true` → **CGLIB** subclass proxy!). Remember: Spring AOP is **runtime proxy-based** (method-level only, no self-invocation); AspectJ does bytecode weaving.

### 6.6 Spring Security 6 + OAuth2 Resource Server + Keycloak JWT (Complete Structure)

```mermaid
sequenceDiagram
    participant C as Client
    participant SFC as SecurityFilterChain
    participant JWT as BearerTokenAuthFilter
    participant JWKS as Keycloak JWKS Endpoint
    participant Conv as JwtAuthenticationConverter
    participant Ctrl as @RestController (@PreAuthorize)
    C->>SFC: GET /api/v1/orders (Authorization: Bearer <JWT>)
    SFC->>JWT: Extract Bearer token
    JWT->>JWKS: Validate RS256 signature (cached public keys) + exp + iss
    JWT->>Conv: Extract realm_access + resource_access roles -> GrantedAuthority
    Conv->>SFC: Store JwtAuthenticationToken in SecurityContextHolder
    SFC->>Ctrl: Authorize endpoint -> execute controller
    Ctrl-->>C: 200 OK (or 401 if invalid/missing token, 403 if lacking role)
```

```java
// application.yml (Spring Boot 3 + Keycloak / OAuth2 Resource Server)
// spring.security.oauth2.resourceserver.jwt.issuer-uri=https://sso.example.com/realms/myrealm
// spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://sso.example.com/realms/myrealm/protocol/openid-connect/certs

@Configuration
@EnableWebSecurity
@EnableMethodSecurity // replaces deprecated @EnableGlobalMethodSecurity!
public class SecurityConfig {

    private static final String CLIENT_ID = "orders-api";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
            // Modern Lambda DSL (Spring Security 6.1+ — NO .and() chaining!)
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .csrf(AbstractHttpConfigurer::disable) // stateless REST API with Bearer JWT
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((req, res, e) ->
                    res.sendError(HttpStatus.UNAUTHORIZED.value(), "Unauthorized"))
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/error", "/actuator/health/**", "/actuator/prometheus",
                                 "/v3/api-docs/**", "/swagger-ui/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/orders/**").hasAnyAuthority("ROLE_USER", "ROLE_ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/orders/**").hasAuthority("ROLE_ADMIN")
                .anyRequest().authenticated()
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
            )
            .build();
    }

    @Bean
    @SuppressWarnings("unchecked")
    public Converter<Jwt, AbstractAuthenticationToken> jwtAuthenticationConverter() {
        return jwt -> {
            Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
            Collection<String> realmRoles = realmAccess != null
                ? (Collection<String>) realmAccess.getOrDefault("roles", List.of()) : List.of();

            Map<String, Object> resourceAccess = jwt.getClaimAsMap("resource_access");
            Map<String, Object> client = resourceAccess != null
                ? (Map<String, Object>) resourceAccess.getOrDefault(CLIENT_ID, Map.of()) : Map.of();
            Collection<String> clientRoles =
                (Collection<String>) client.getOrDefault("roles", List.of());

            List<GrantedAuthority> authorities = Stream.concat(realmRoles.stream(), clientRoles.stream())
                .map(r -> r.startsWith("ROLE_") ? r : "ROLE_" + r)
                .map(SimpleGrantedAuthority::new)
                .collect(Collectors.toList());

            String principalName = jwt.getClaimAsString("preferred_username");
            return new JwtAuthenticationToken(jwt, authorities, principalName);
        };
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration cfg = new CorsConfiguration();
        cfg.setAllowCredentials(true);
        // FIX: allowedOriginPatterns (NOT allowedOrigins("*") with allowCredentials=true!)
        cfg.setAllowedOriginPatterns(List.of("https://*.example.com", "http://localhost:3000"));
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cfg.setAllowedHeaders(List.of("*"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cfg);
        return source;
    }
}
```
> **401 vs 403:** **401 Unauthorized** = unauthenticated (missing/expired/invalid JWT). **403 Forbidden** = authenticated, but lacks required role/authority (or CSRF blocked).

---

## 7. JPA / Hibernate, Redis Caching & SQL Mastery

### 7.1 Architecture, Entity Lifecycle & Core API Comparisons

```text
Spring Data JPA (JpaRepository Proxy: JDK Dynamic Proxy)
        └── JPA Specification (jakarta.persistence: EntityManager, JPQL, Criteria API)
                └── Hibernate 6 (Implementation: Session, HQL, L1/L2 Cache, Dirty Checking)
                        └── JDBC Driver (HikariCP Pool)
                                └── RDBMS (PostgreSQL / MySQL)
```

| Concept | Comparison & Interview Point |
| :--- | :--- |
| **`SessionFactory` vs `EntityManagerFactory`** | Heavyweight, **thread-safe**, 1 per datasource (holds L2 cache & metadata). |
| **`Session` vs `EntityManager`** | Lightweight, **NOT thread-safe**, 1 per transaction/unit-of-work (holds L1 cache / `PersistenceContext`). |
| **Entity States (4)** | **Transient** (`new User()`) → `persist()` → **Managed/Persistent** (dirty-checked!) → `close()`/`evict()`/`clear()` → **Detached** (`merge()` reattaches) → `remove()` → **Removed**. |
| **`save()` vs `saveAll()`** | `saveAll()` just loops `save()` — **NO magic speedup** unless JDBC batching is enabled **AND** ID strategy is NOT `IDENTITY`! |
| **`save()` vs `saveAndFlush()`** | `save()` buffers SQL in `PersistenceContext` until flush/commit. `saveAndFlush()` forces immediate SQL `INSERT`/`UPDATE` inside the same TX (still rollback-able!). |
| **`findById()` vs `getReferenceById()`** (`getOne()` deprecated) | `findById()` hits DB immediately (`Optional<T>`). `getReferenceById()` returns a lazy proxy (no SELECT until a non-ID getter is called — ideal for setting FK references!). |

**Enabling TRUE Hibernate JDBC Batching (Use `SEQUENCE`, NOT `IDENTITY`!):**
```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc.batch_size: 50
        order_inserts: true
        order_updates: true
```
```java
@Id
@GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "order_seq")
@SequenceGenerator(name = "order_seq", sequenceName = "order_seq", allocationSize = 50) // matches batch_size!
private Long id;
// For MySQL (no native sequences), consider UUIDv7 or TABLE/HI-LO or rewriteBatchedStatements=true!
```

### 7.2 Relationships, Inheritance, Locking & Key Annotations

- **Bidirectional `mappedBy` Rules:**
  - `mappedBy` ALWAYS goes on the **inverse (non-owning)** side — never on `@ManyToOne`!
  - The **owning side** holds the foreign key (`@JoinColumn`) and dictates DB updates.
  - `@OneToMany` unidirectional creates an extra join table unless `@JoinColumn` is added (still triggers extra UPDATEs — prefer bidirectional!).
  - **`@ManyToMany`:** Prefer `Set<>` over `List<>` (Hibernate deletes & re-inserts the *entire* join table on `List` remove!). Better yet, promote join table to an explicit entity when it has extra columns (`createdAt`, `role`).
- **Default Fetch Types:** `@OneToMany` / `@ManyToMany` → **`LAZY`** · `@ManyToOne` / `@OneToOne` → **`EAGER`** *(best practice: change `@ManyToOne` to **`LAZY`** explicitly to avoid accidental eager join explosions!)*.
- **Cascade & `orphanRemoval`:** `CascadeType.REMOVE` deletes child when parent is deleted. `orphanRemoval = true` *also* deletes child when removed from parent's Java collection (`parent.getChildren().remove(child)`). Never use `CascadeType.ALL` on `@ManyToOne` or `@ManyToMany`!
- **Inheritance Strategies:**
  - `SINGLE_TABLE` (fastest reads, nullable subclass cols, discriminator column)
  - `JOINED` (normalized, joins on read, slower)
  - `TABLE_PER_CLASS` (rare, ugly `UNION` polymorphic queries)
  - `@MappedSuperclass` (not an entity/table — ideal for `BaseAuditEntity` with `@CreatedDate`, `@LastModifiedDate`, `@CreatedBy`, `@Version`!).
- **Optimistic vs Pessimistic Locking:**
  - **Optimistic (`@Version private Long version;`):** No DB lock; SQL adds `WHERE id=? AND version=?`. If 0 rows updated → `ObjectOptimisticLockingFailureException`. Best for **low-to-medium contention** & web forms (retry on conflict!).
  - **Pessimistic (`@Lock(LockModeType.PESSIMISTIC_WRITE)`):** Emits `SELECT ... FOR UPDATE`. Best for **high contention** (wallet balance, seat booking). Keep TX **very short** and always lock rows in consistent ID order to avoid deadlocks!
- **Other Key Annotations:** `@Enumerated(EnumType.STRING)` (never `ORDINAL`!), `@Embedded`/`@Embeddable`/`@AttributeOverrides`, `@MapsId` (shared PK 1-to-1), `@Converter(autoApply = true)` (`AttributeConverter`), `@Modifying(clearAutomatically = true, flushAutomatically = true)` (critical so bulk JPQL `UPDATE`/`DELETE` flushes pending writes and evicts stale L1 entities!), `@EntityListeners(AuditingEntityListener.class)` + `@EnableJpaAuditing`, `@Indexes` on frequently queried columns.

### 7.3 The N+1 Problem — Real Fixes vs The `EAGER` Trap

**What happens:** Fetching 100 `Author` rows (1 query), then accessing `author.getBooks()` in a loop fires 100 extra `SELECT` queries = **101 queries**!
**Why `FetchType.EAGER` does NOT fix JPQL N+1:** Hibernate executes the JPQL `SELECT a FROM Author a` first, *then* fires 100 individual queries for each author's `EAGER` collection!

**5 Real Fixes (Know Trade-offs!):**
```java
public interface AuthorRepository extends JpaRepository<Author, Long>, JpaSpecificationExecutor<Author> {

    // Fix 1: JOIN FETCH (single query! WARNING: causes HHH90003004 in-memory pagination if combined with Pageable!)
    @Query("SELECT DISTINCT a FROM Author a LEFT JOIN FETCH a.books")
    List<Author> findAllWithBooks();

    // Fix 2: @EntityGraph (clean declarative fetch plan per query)
    @EntityGraph(attributePaths = {"books"})
    @Query("SELECT a FROM Author a")
    List<Author> findAllGraph();

    // Fix 3: DTO / Interface Projection (fastest for read APIs — skips entity tracking overhead!)
    @Query("SELECT new com.app.dto.AuthorSummary(a.id, a.name, COUNT(b)) " +
           "FROM Author a LEFT JOIN a.books b GROUP BY a.id, a.name")
    Page<AuthorSummary> findSummaries(Pageable pageable);
}
// Fix 4: @BatchSize(size = 25) on @OneToMany -> reduces 101 queries to 1 + ceil(100/25) = 5 IN-clause queries! (SAFE with Pageable!)
// Fix 5: @Fetch(FetchMode.SUBSELECT) -> 2 queries total (1 for parents + 1 subselect for all children).
```
> **Pagination + `JOIN FETCH` Gold Standard:** Query **page of IDs first** (`Page<Long>`), then `findAllByIdInWithBooks(ids)` using `JOIN FETCH` — **zero in-memory paging, zero N+1**!

### 7.4 Dynamic Queries (`Specification` / Criteria), Hibernate L1/L2 Cache & Redis Production Guide

```java
// Dynamic Filter with JpaSpecificationExecutor (type-safe, clean for REST search APIs)
public final class OrderSpecs {
    public static Specification<Order> hasStatus(OrderStatus status) {
        return (root, q, cb) -> status == null ? null : cb.equal(root.get("status"), status);
    }
    public static Specification<Order> minTotal(BigDecimal min) {
        return (root, q, cb) -> min == null ? null : cb.greaterThanOrEqualTo(root.get("total"), min);
    }
}
// Usage: orderRepo.findAll(Specification.where(hasStatus(s)).and(minTotal(m)), pageable);
```

- **Hibernate Caching Levels:**
  - **L1 Cache:** Always ON, scoped to `Session`/`PersistenceContext` (within 1 TX). Repeated `findById(1L)` returns same object (`==`). `evict()`/`clear()` removes entries.
  - **L2 Cache:** Disabled by default; shared across `SessionFactory`. Hibernate 6 uses JCache (`hibernate-jcache` + `ehcache 3` or Redisson/Infinispan).
  - **Query Cache:** Caches *entity IDs* returned by a query (requires L2 cache!). Invalidates whenever the underlying table is written — avoid for write-heavy tables!
  - **Diagnostics (never leave on in high-QPS prod!):** `hibernate.generate_statistics=true` · `hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS=200`.

#### Redis Caching (Spring Boot 3 + JSON Serialization + Redisson Lock)
```yaml
spring:
  cache:
    type: redis
  data: # Boot 3 moved spring.redis -> spring.data.redis!
    redis:
      host: localhost
      port: 6379
      timeout: 2s
```
```java
@Configuration
@EnableCaching
public class RedisCacheConfig {
    @Bean
    public RedisCacheConfiguration cacheConfiguration() {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule());
        GenericJackson2JsonRedisSerializer jsonSerializer = new GenericJackson2JsonRedisSerializer(om);
        return RedisCacheConfiguration.defaultCacheConfig()
            .entryTtl(Duration.ofMinutes(10))
            .disableCachingNullValues() // or enable briefly to mitigate Cache Penetration!
            .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(jsonSerializer));
    }
}

@Service
public class ProductService {
    @Cacheable(value = "product", key = "#id", unless = "#result == null")   // check cache first; `unless` runs AFTER!
    public ProductDto getProduct(Long id) { return mapper.toDto(repo.findById(id).orElseThrow()); }

    @Caching(
        put   = { @CachePut(value = "product", key = "#id", condition = "#req.active()") }, // runs method ALWAYS! `condition` runs BEFORE!
        evict = { @CacheEvict(value = "productList", allEntries = true) }
    )
    public ProductDto updateProduct(Long id, UpdateProductReq req) { /* save & return */ }
}

// Distributed Lock with Redisson (safe across multiple Kubernetes pods!)
public void runExclusive(String lockKey, Runnable work) {
    RLock lock = redissonClient.getLock("lock:" + lockKey);
    boolean acquired = false;
    try {
        acquired = lock.tryLock(5, 30, TimeUnit.SECONDS); // wait 5s, lease 30s
        if (!acquired) throw new IllegalStateException("Resource busy");
        work.run();
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
    } finally {
        if (acquired && lock.isHeldByCurrentThread()) lock.unlock(); // ALWAYS check ownership!
    }
}
```
> **3 Famous Redis Production Failure Modes:**
> 1. **Cache Stampede (Thundering Herd):** Hot key expires → 1,000 concurrent requests hit DB simultaneously. **Fix:** Mutex/Redisson lock on refill, `sync = true` on `@Cacheable`, probabilistic early refresh, or staggered jitter TTL!
> 2. **Cache Penetration:** Attackers query nonexistent IDs (`id = -999`) → bypasses cache every time. **Fix:** Cache empty sentinel with short TTL (30–60s) + **Bloom Filter** + input validation.
> 3. **Cache Avalanche:** Thousands of keys share exact same TTL and expire together (or Redis crashes). **Fix:** Randomize TTL jitter (`10m ± 2m`), Redis Sentinel/Cluster, Circuit Breaker fallback to DB/rate limit.

*(Multiple DataSources reminder: Mark ONE set `@Primary` — `DataSourceProperties`, `DataSource`, `LocalContainerEntityManagerFactoryBean`, `PlatformTransactionManager` — and isolate repository packages via `@EnableJpaRepositories(basePackages=..., entityManagerFactoryRef=..., transactionManagerRef=...)`. Cross-DB transactions require Outbox/Saga, NOT plain `@Transactional`!)*

### 7.5 SQL Mastery (Execution Order, Window Functions, Indexing & Top 10 Queries)

**Logical Execution Order (Memorize!):**
`FROM / JOIN` → `WHERE` → `GROUP BY` → `HAVING` → `SELECT` → `DISTINCT` → `ORDER BY` → `LIMIT / OFFSET / FETCH`
*(This explains why you **cannot** use a `SELECT` alias in `WHERE`, and why `WHERE` filters rows **before** grouping while `HAVING` filters groups **after** aggregation!)*

- **Key Differences:**
  - `DELETE` (DML, row-by-row, rollback-able, fires triggers) vs `TRUNCATE` (DDL, deallocates pages, resets identity, fast) vs `DROP` (removes table schema).
  - `UNION` (deduplicates, sorts = slower) vs `UNION ALL` (keeps duplicates, faster).
  - `WHERE col IS NULL` (never `col = NULL`, which evaluates to UNKNOWN!).
  - **`ROW_NUMBER()`** (1,2,3,4) vs **`RANK()`** (1,1,3,4 — skips) vs **`DENSE_RANK()`** (1,1,2,3 — no gaps).
  - **PostgreSQL `DISTINCT ON (dept)`** returns first row per group based on `ORDER BY`. `ILIKE` is PostgreSQL case-insensitive; portable alternative is `WHERE LOWER(col) = LOWER(?)`.
  - **B-Tree Composite Index `(a, b, c)` — Leftmost Prefix Rule:** Helps `WHERE a=?`, `WHERE a=? AND b=?`, `WHERE a=? AND b=? AND c=?`. Does **NOT** efficiently serve `WHERE b=?` alone! Also avoid wrapping indexed columns in functions (`WHERE YEAR(created_at) = 2025` kills the index — use range `>= '2025-01-01' AND < '2026-01-01'`!).
  - **Offset Pagination Trap:** `LIMIT 20 OFFSET 100000` scans and discards 100,000 rows! Fix with **Keyset / Cursor Pagination**: `WHERE id > :lastSeenId ORDER BY id LIMIT 20` (`O(log n)`!).

```sql
-- 1. 2nd Highest Salary (handles ties & NULL safely across MySQL/Postgres/Oracle!)
SELECT DISTINCT salary FROM (
    SELECT salary, DENSE_RANK() OVER (ORDER BY salary DESC) AS drk
    FROM employees
) t WHERE drk = 2;

-- 2. Top 2 Highest-Paid Employees per Department
WITH ranked AS (
    SELECT dept_id, name, salary,
           DENSE_RANK() OVER (PARTITION BY dept_id ORDER BY salary DESC) AS drk
    FROM employees
)
SELECT dept_id, name, salary FROM ranked WHERE drk <= 2;

-- 3. Employees Earning More Than Their Manager (Self Join)
SELECT e.name AS employee, m.name AS manager
FROM employees e
JOIN employees m ON e.manager_id = m.id
WHERE e.salary > m.salary;

-- 4. Departments With NO Employees (Anti-Join — handles NULLs safely unlike NOT IN!)
SELECT d.id, d.name
FROM departments d
LEFT JOIN employees e ON e.dept_id = d.id
WHERE e.id IS NULL;

-- 5. Find Duplicate Emails
SELECT email, COUNT(*) AS cnt
FROM users GROUP BY email HAVING COUNT(*) > 1;

-- 6. Delete Duplicate Rows Keeping Lowest ID (PostgreSQL / MySQL 8+)
DELETE FROM users
WHERE id IN (
    SELECT id FROM (
        SELECT id, ROW_NUMBER() OVER (PARTITION BY email ORDER BY id) AS rn
        FROM users
    ) t WHERE rn > 1
);

-- 7. Running Total & Month-over-Month Growth (SUM OVER + LAG)
SELECT order_date, daily_rev,
       SUM(daily_rev) OVER (ORDER BY order_date) AS running_total,
       daily_rev - LAG(daily_rev) OVER (ORDER BY order_date) AS day_diff
FROM daily_sales;

-- 8. Consecutive Login Streak / 3 Days in a Row (Gaps & Islands)
SELECT DISTINCT user_id FROM (
    SELECT user_id, login_date,
           LAG(login_date, 1) OVER (PARTITION BY user_id ORDER BY login_date) AS prev1,
           LAG(login_date, 2) OVER (PARTITION BY user_id ORDER BY login_date) AS prev2
    FROM (SELECT DISTINCT user_id, login_date FROM logins) d
) t
WHERE prev1 = login_date - INTERVAL '1 day'
  AND prev2 = login_date - INTERVAL '2 day';

-- 9. Customers Who Bought in BOTH 2025 and 2026 (INTERSECT / Conditional Aggregation)
SELECT customer_id
FROM orders
WHERE order_year IN (2025, 2026)
GROUP BY customer_id
HAVING COUNT(DISTINCT order_year) = 2;

-- 10. Check Slow Query Execution Plan
EXPLAIN ANALYZE
SELECT * FROM orders WHERE customer_id = 42 AND status = 'PAID' ORDER BY created_at DESC LIMIT 20;
-- Look for: Seq Scan on huge table (add composite index (customer_id, status, created_at DESC)),
-- Rows Removed by Filter, Hash Join vs Nested Loop blowup, Disk Sort.
```

---

## 8. Microservices, Distributed Systems, Docker & Kubernetes

### 8.1 Monolith vs Microservices & Production Reference Architecture

| Dimension | Monolith | Microservices |
| :--- | :--- | :--- |
| **Deployment & Scaling** | Single WAR/JAR; scale entire app | Independent deploys; scale hot services (e.g., `order-service`) horizontally |
| **Data & Transactions** | Single DB; easy ACID `@Transactional` | **Database-per-service**; eventual consistency (**Saga + Outbox**) |
| **Failure Blast Radius** | One memory leak can crash whole app | Isolated via Circuit Breakers / Bulkheads |
| **Ops Complexity** | Simple to run/debug/test | High (K8s, CI/CD, distributed tracing, contract tests, network latency) |
| **Rule of Thumb** | Start here for small teams / unclear domain boundaries | Split when teams, scale, or release cadence diverge |

```mermaid
flowchart LR
    Client["Web / Mobile / Partner"] --> GW["Spring Cloud Gateway\n(JWT Validation, Rate Limit,\nRouting, Correlation-ID)"]
    GW --> OS["order-service\n(Spring Boot 3 + Virtual Threads)"]
    GW --> PS["payment-service"]
    GW --> IS["inventory-service"]

    OS -- "OpenFeign / RestClient\n+ Resilience4j" --> PS
    OS --> ODB[("Order DB\n(Postgres + Outbox)")]
    PS --> PDB[("Payment DB\n(Postgres + Idempotency)")]
    IS --> IDB[("Inventory DB")]
    OS --> Redis[("Redis Cache &\nDistributed Lock")]

    OS -. "Debezium / Poller" .-> Kafka[["Apache Kafka\n(Events + DLQ)"]]
    Kafka --> PS
    Kafka --> IS
    Kafka --> NS["notification-service"]

    Config["Config Server / K8s ConfigMap"] -.-> OS
    Disc["K8s DNS (or Eureka)"] -.-> GW
    OS -. "OTel / Micrometer Traces\n+ Prometheus + JSON Logs" .-> Obs["Grafana / Tempo / Loki"]
```

### 8.2 Detailed Production Microservice Project Structure (Maven)

Interviewers love asking *"How do you structure a Spring Boot microservice in your company?"* Keep this layered, package-by-feature/domain structure crisp:

```text
ecommerce-platform/
├── pom.xml                                  # Parent POM (BOM version alignment: Boot 3.x, Spring Cloud, Testcontainers)
├── common-events/                           # Shared immutable event schemas (Kafka DTOs / Avro), NO business logic!
│   └── src/main/java/com/acme/events/OrderCreatedEvent.java
├── api-gateway/                             # Spring Cloud Gateway (Netty/WebFlux)
│   ├── pom.xml
│   └── src/main/java/com/acme/gateway/
│       ├── ApiGatewayApplication.java
│       ├── config/GatewayRoutesConfig.java
│       └── filter/CorrelationIdFilter.java  # GlobalFilter adding X-Correlation-Id
├── order-service/                           # Autonomous microservice (database-per-service!)
│   ├── Dockerfile                           # Multi-stage non-root image
│   ├── pom.xml
│   ├── k8s/
│   │   ├── deployment.yaml                  # Probes, resource limits, graceful shutdown
│   │   └── service.yaml
│   └── src/
│       ├── main/java/com/acme/order/
│       │   ├── OrderServiceApplication.java
│       │   ├── api/                         # Web layer (Controllers, Request/Response DTOs, Validation)
│       │   │   ├── OrderController.java
│       │   │   ├── dto/CreateOrderRequest.java      # Java record + Jakarta annotations
│       │   │   ├── dto/OrderResponse.java
│       │   │   └── GlobalExceptionHandler.java      # @RestControllerAdvice + ProblemDetail
│       │   ├── application/                 # Use cases / Orchestration / @Transactional boundaries
│       │   │   ├── OrderService.java
│       │   │   ├── OrderOutboxPublisher.java
│       │   │   └── IdempotencyService.java
│       │   ├── domain/                      # Entities, Value Objects, Enums, Domain exceptions
│       │   │   ├── Order.java
│       │   │   ├── OutboxEvent.java
│       │   │   ├── OrderStatus.java
│       │   │   └── OrderNotFoundException.java
│       │   ├── infrastructure/              # External adapters (DB, HTTP, Kafka, Redis, Security)
│       │   │   ├── persistence/OrderRepository.java
│       │   │   ├── persistence/OutboxEventRepository.java
│       │   │   ├── client/PaymentFeignClient.java   # OpenFeign + Fallback + ErrorDecoder
│       │   │   ├── messaging/PaymentEventConsumer.java
│       │   │   └── config/SecurityConfig.java       # OAuth2 Resource Server + SecurityFilterChain
│       │   └── mapper/OrderMapper.java              # MapStruct interface
│       └── main/resources/
│           ├── application.yml
│           ├── application-prod.yml
│           └── db/migration/V1__init_orders.sql     # Flyway / Liquibase versioned DDL (NEVER ddl-auto=update in prod!)
│       └── test/java/com/acme/order/
│           ├── api/OrderControllerTest.java         # @WebMvcTest + MockMvc
│           ├── application/OrderServiceTest.java    # Pure JUnit 5 + Mockito
│           ├── infrastructure/OrderRepositoryIT.java# @DataJpaTest + Testcontainers
│           └── OrderServiceIntegrationIT.java       # @SpringBootTest + Testcontainers + WireMock
└── docker-compose.yml                       # Local dev stack (Postgres, Redis, Kafka, Zipkin, Services)
```

### 8.3 Actuator, Service Discovery (Eureka vs Kubernetes DNS) & Config Server

- **Spring Boot Actuator (Production YAML):**
  ```yaml
  management:
    endpoints:
      web:
        exposure:
          include: health,info,prometheus,metrics   # NEVER expose env/heapdump/beans publicly in prod!
    endpoint:
      health:
        probes:
          enabled: true                           # exposes /actuator/health/liveness & /readiness
        show-details: when_authorized
    metrics:
      tags:
        application: ${spring.application.name}
  ```
- **Eureka (Spring Cloud Netflix) vs Kubernetes Native DNS Discovery:**
  - **Eureka:** Needed when running on bare VMs / EC2 without K8s. Server uses `@EnableEurekaServer` (`register-with-eureka=false`, `fetch-registry=false`). Clients use `@EnableEurekaClient` (optional in Spring Cloud 2022+ if starter is on classpath) + `eureka.instance.instance-id=${spring.application.name}:${random.value}`.
  - **Kubernetes (Modern Default):** **No Eureka needed!** K8s Service provides stable DNS (`http://payment-service.prod.svc.cluster.local:8080` or just `http://payment-service` inside the same namespace) + built-in kube-proxy load balancing. Spring Cloud Kubernetes Discovery can optionally inspect K8s Services/Endpoints via `spring-cloud-starter-kubernetes-discovery`.
- **Spring Cloud Config Server & `@RefreshScope`:**
  - Centralized Git-backed config server (`@EnableConfigServer`). Clients connect via `spring.config.import=optional:configserver:http://config-server:8888`.
  - Beans annotated with `@RefreshScope` reload `@Value` fields dynamically when `POST /actuator/refresh` is called (in multi-pod deployments, pair with **Spring Cloud Bus** over Kafka/RabbitMQ — or use K8s `ConfigMap` + Reloader / rolling restart!). Note: `@ConfigurationProperties` beans auto-rebind on refresh without `@RefreshScope`!

### 8.4 API Gateway (Spring Cloud Gateway) — Routing, Auth & Rate Limiting

Built on **Netty / WebFlux / Project Reactor** (non-blocking — **do NOT block inside a Gateway filter with JDBC or `RestTemplate`!**).

```yaml
spring:
  cloud:
    gateway:
      routes:
        - id: order-service
          uri: lb://ORDER-SERVICE           # dynamic via Eureka/LoadBalancer (or http://order-service in K8s!)
          predicates:
            - Path=/api/v1/orders/**
          filters:
            - StripPrefix=0
            - name: RequestRateLimiter      # Redis-backed distributed token bucket!
              args:
                redis-rate-limiter.replenishRate: 50
                redis-rate-limiter.burstCapacity: 100
                key-resolver: "#{@userKeyResolver}"
            - name: CircuitBreaker
              args:
                name: orderGatewayCB
                fallbackUri: forward:/fallback/orders
```
```java
@Component
public class CorrelationIdFilter implements GlobalFilter, Ordered {
    public static final String HEADER = "X-Correlation-Id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String cid = Optional.ofNullable(exchange.getRequest().getHeaders().getFirst(HEADER))
            .filter(s -> !s.isBlank())
            .orElseGet(() -> UUID.randomUUID().toString());
        ServerHttpRequest mutated = exchange.getRequest().mutate().header(HEADER, cid).build();
        exchange.getResponse().getHeaders().add(HEADER, cid);
        return chain.filter(exchange.mutate().request(mutated).build());
    }
    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
}
```

### 8.5 Inter-Service Communication: OpenFeign vs `RestClient` vs `WebClient` vs Kafka

| Client | Style | Best For | Key Interview Note |
| :--- | :--- | :--- | :--- |
| **`RestTemplate`** | Sync, blocking (legacy) | Maintenance mode | Still supported; prefer `RestClient` for new code |
| **`RestClient`** *(Spring Boot 3.2+)* | Sync, fluent API | Modern Spring Boot MVC / Virtual Threads | Supports HTTP Interface `@HttpExchange` declarative clients! |
| **`OpenFeign`** | Sync, declarative proxy | Spring Cloud microservices | Clean interface + auto LoadBalancer + interceptors for JWT forwarding; always configure connect/read timeouts & `ErrorDecoder`! |
| **`WebClient`** | Non-blocking, reactive (`Mono`/`Flux`) | High-concurrency reactive pipelines / WebFlux | Do NOT call `.block()` inside WebFlux event loop! |
| **Apache Kafka** | Async, event-driven | Loose coupling, eventual consistency, spikes | Eliminates temporal coupling — downstream outage doesn't fail producer! |

```java
// OpenFeign Client with Timeout, JWT Propagation Interceptor & Resilience4j
@FeignClient(name = "payment-service", url = "${clients.payment.url}",
             configuration = FeignClientConfig.class)
public interface PaymentFeignClient {
    @PostMapping("/api/v1/payments")
    PaymentResponse charge(@RequestHeader("Idempotency-Key") String idempotencyKey,
                           @RequestBody ChargeRequest request);
}

public class FeignClientConfig {
    @Bean
    public RequestInterceptor authForwardInterceptor() {
        return template -> {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth instanceof JwtAuthenticationToken jwtAuth) {
                template.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAuth.getToken().getTokenValue());
            }
            Optional.ofNullable(MDC.get("traceId"))
                .ifPresent(id -> template.header("X-Correlation-Id", id));
        };
    }

    @Bean
    public ErrorDecoder errorDecoder() {
        return (methodKey, response) -> switch (response.status()) {
            case 400 -> new InvalidPaymentException("Bad payment request");
            case 404 -> new ResourceNotFoundException("Payment resource missing");
            case 503, 504 -> new RetryableException(response.status(), "Downstream unavailable",
                response.request().httpMethod(), (Long) null, response.request());
            default -> new ErrorDecoder.Default().decode(methodKey, response);
        };
    }
}
```
*(In Spring Boot 3.2+, `feign.okhttp` or Apache HttpClient 5 is recommended for connection pooling — default `HttpURLConnection` has no pool!)*

### 8.6 Fault Tolerance with Resilience4j & Aspect Ordering

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN : failureRate >= threshold\n(after minimumNumberOfCalls)
    OPEN --> HALF_OPEN : after waitDurationInOpenState
    HALF_OPEN --> CLOSED : trial calls succeed
    HALF_OPEN --> OPEN : trial calls fail again
```

| Pattern | Question It Answers | Key Config |
| :--- | :--- | :--- |
| **RateLimiter** | *How many calls per time period?* (throughput) | `limit-for-period`, `limit-refresh-period`, `timeout-duration` |
| **Bulkhead** | *How many concurrent calls right now?* (concurrency isolation) | Semaphore (`max-concurrent-calls`) vs `ThreadPoolBulkhead` (isolated pool, returns `CompletableFuture`) |
| **TimeLimiter** | *How long am I willing to wait?* | `timeout-duration`, `cancel-running-future` (requires `CompletableFuture` / reactive!) |
| **CircuitBreaker** | *Is downstream dead? Stop hammering it!* | `sliding-window-type` (`COUNT_BASED`/`TIME_BASED`), `failure-rate-threshold`, `wait-duration-in-open-state`, `slow-call-duration-threshold` |
| **Retry** | *Was it a transient blip? Try again!* | `max-attempts`, `wait-duration`, `enable-exponential-backoff`, `retry-exceptions`, `ignore-exceptions` *(only retry **idempotent** ops — NEVER blind retry non-idempotent POST payments!)* |

**CRITICAL — Default Aspect Order vs Production Override:**
In Spring AOP, **lower integer value = higher priority = OUTER wrapper** (runs first on entry, last on exit):
- **Resilience4j Default:** `Retry (OUTER)` → `CircuitBreaker` → `RateLimiter` → `TimeLimiter` → `Bulkhead (INNER)` → `Target Method`
  *(Offsets relative to `Ordered.LOWEST_PRECEDENCE`: `-5`, `-4`, `-3`, `-2`, `-1` — some 1.x/2.x docs show `-4..0`)*
- **THE TRAP:** With `Retry` outside `CircuitBreaker`, **each failed retry counts as a separate failure** — 1 failing request with `maxAttempts=3` records 3 failures and trips the breaker prematurely! Also, retrying when the circuit is already `OPEN` wastes latency!
- **THE FIX (Production Standard):** Put **`CircuitBreaker` OUTSIDE `Retry`** (and `Retry` outside `Bulkhead`/`TimeLimiter` so retries count only final outcome OR wrap `Retry` around `CircuitBreaker` only if you want `CallNotPermittedException` ignored):

```yaml
resilience4j:
  circuitbreaker:
    circuitBreakerAspectOrder: 1        # OUTER (lower = runs first!)
    instances:
      paymentCB:
        slidingWindowType: COUNT_BASED
        slidingWindowSize: 20
        minimumNumberOfCalls: 10
        failureRateThreshold: 50
        slowCallDurationThreshold: 2s
        slowCallRateThreshold: 80
        waitDurationInOpenState: 15s
        permittedNumberOfCallsInHalfOpenState: 5
        automaticTransitionFromOpenToHalfOpenEnabled: true
        ignoreExceptions:               # NEVER trip breaker on 400 Bad Request / business errors!
          - com.acme.order.domain.InvalidPaymentException
  retry:
    retryAspectOrder: 2                 # INNER relative to CircuitBreaker
    instances:
      paymentRetry:
        maxAttempts: 3
        waitDuration: 500ms
        enableExponentialBackoff: true
        exponentialBackoffMultiplier: 2
        retryExceptions:
          - java.io.IOException
          - feign.RetryableException
  ratelimiter:
    rateLimiterAspectOrder: 3
    instances:
      paymentRL:
        limitForPeriod: 100
        limitRefreshPeriod: 1s
        timeoutDuration: 0ms
  bulkhead:
    bulkheadAspectOrder: 4              # INNERMOST before method
    instances:
      paymentBH:
        maxConcurrentCalls: 25
        maxWaitDuration: 0ms
```
> **Fallback Method Rules:** Must be in the same class, same return type, same parameters + **last parameter `Throwable` (or specific exception subclass)**!
> **Alternative (Zero AOP Ambiguity):** Functional chaining via `Decorators.ofSupplier(...).withCircuitBreaker(cb).withRetry(retry).withBulkhead(bh).withFallback(...).get()`.

### 8.7 Essential Distributed Systems Patterns (Must-Know for 4-YoE!)

#### 1. Saga Pattern (Distributed Transactions Without 2PC)
Why not Two-Phase Commit (2PC)? Blocking locks across networks, single point of failure, terrible throughput, doesn't span Kafka/external APIs.

```mermaid
sequenceDiagram
    participant O as Order Service (Orchestrator)
    participant P as Payment Service
    participant I as Inventory Service
    O->>O: 1. Create Order (status = PENDING)
    O->>P: 2. Charge Payment (Idempotency-Key)
    P-->>O: Payment AUTHORIZED
    O->>I: 3. Reserve Stock
    I--xO: Out of Stock! (FAILURE)
    O->>P: 4. COMPENSATING TX: Refund Payment
    P-->>O: REFUNDED
    O->>O: 5. Update Order (status = CANCELLED)
```
- **Choreography** (event-driven, services react to Kafka events): Good for 2–4 simple steps; hard to trace/debug cyclic dependencies at scale.
- **Orchestration** (central Saga orchestrator / Temporal / Spring StateMachine): Explicit workflow, easier observability, clear compensating transactions!

#### 2. Transactional Outbox Pattern (Solving the Dual-Write Problem!)
**Problem:** Doing `orderRepo.save(order)` AND `kafkaTemplate.send(event)` in one method is NOT atomic — DB commits then pod crashes before Kafka send (lost event!), OR Kafka sends then DB rolls back (ghost event!).
**Solution:** Insert `Order` AND `OutboxEvent` in the **SAME local DB `@Transactional`**! A separate relay (**Debezium CDC** reading Postgres WAL — preferred! — OR scheduled poller with `SELECT ... FOR UPDATE SKIP LOCKED`) publishes to Kafka and marks `PUBLISHED`. Consumers **must be idempotent** (at-least-once delivery!).

```sql
CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    aggregate_type  VARCHAR(64) NOT NULL,   -- 'ORDER'
    aggregate_id    VARCHAR(64) NOT NULL,   -- order.id
    event_type      VARCHAR(64) NOT NULL,   -- 'ORDER_CREATED'
    payload         JSONB NOT NULL,
    status          VARCHAR(16) NOT NULL DEFAULT 'PENDING', -- PENDING | PUBLISHED
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_outbox_pending ON outbox_events (created_at) WHERE status = 'PENDING';
```
```java
@Service
@RequiredArgsConstructor
public class OrderService {
    private final OrderRepository orderRepo;
    private final OutboxEventRepository outboxRepo;
    private final ObjectMapper objectMapper;

    @Transactional // ONE atomic local DB transaction — NO dual write!
    public OrderResponse createOrder(CreateOrderRequest req, String idempotencyKey) {
        Order saved = orderRepo.save(Order.createPending(req, idempotencyKey));
        OutboxEvent event = OutboxEvent.of("ORDER", saved.getId().toString(),
            "ORDER_CREATED", serialize(new OrderCreatedEvent(saved.getId(), saved.getTotal())));
        outboxRepo.save(event);
        return OrderResponse.from(saved);
    }
}
```

#### 3. Idempotency Key Pattern (Preventing Duplicate Payments!)
Client sends `Idempotency-Key: <UUID>` on `POST /api/v1/payments`. Server stores a table with **`UNIQUE(idempotency_key)`**:
1. Check `idempotency_keys` (or atomic `INSERT ... ON CONFLICT DO NOTHING`).
2. If already `COMPLETED` → return **exact cached HTTP status + JSON body** without re-charging!
3. If `IN_PROGRESS` → return `409 Conflict` (duplicate concurrent request).
4. Otherwise execute payment, store response, mark `COMPLETED`, expire keys via TTL (e.g., 24–72h).

#### 4. Kafka Essentials & Observability
- **Partitions = parallelism unit.** Max active consumers in 1 consumer group = number of partitions! Use **`orderId` as message key** to guarantee per-order ordering within a partition.
- **At-least-once delivery:** Disable auto-commit (`enable.auto.commit=false`), commit offset *after* processing, make consumers idempotent (processed_event_id table), handle poison pills with **Non-Blocking Retry Topics → Dead Letter Topic (`@RetryableTopic(attempts = "4", backoff = @Backoff(delay = 2000, multiplier = 2))`)**!
- **Observability (3 Pillars):**
  - **Metrics:** Micrometer → Prometheus → Grafana (RED: Rate, Errors, Duration p95/p99; JVM heap/GC; HikariCP active/pending connections).
  - **Traces:** Micrometer Tracing + OpenTelemetry → Zipkin/Tempo (auto-propagates W3C `traceparent` header over Feign/WebClient/Kafka!).
  - **Logs:** Structured JSON with `traceId`, `spanId`, `service`, `userId` → Loki / ELK.

### 8.8 Production Docker, `docker-compose.yml` & Kubernetes YAML

```dockerfile
# Multi-stage Dockerfile — small, secure, container-aware JVM!
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
RUN ./mvnw -q -DskipTests package || (apk add --no-cache maven && mvn -q -DskipTests package)

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S spring && adduser -S spring -G spring
USER spring:spring
WORKDIR /app
COPY --from=build /workspace/target/*.jar app.jar
EXPOSE 8080
# MaxRAMPercentage respects K8s container memory limit (leaves headroom for Metaspace/stacks/native mem!)
ENTRYPOINT ["sh", "-c", "exec java -XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError $JAVA_OPTS -jar app.jar"]
```

```yaml
# docker-compose.yml (no obsolete `version:` key — Compose v2 standard!)
services:
  postgres:
    image: postgres:16-alpine
    environment:
      POSTGRES_DB: orders
      POSTGRES_USER: app
      POSTGRES_PASSWORD: app
    ports: ["5432:5432"]
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U app -d orders"]
      interval: 5s
      retries: 10

  redis:
    image: redis:7-alpine
    ports: ["6379:6379"]

  order-service:
    build: { context: ./order-service }
    image: order-service:dev
    ports: ["8080:8080"]
    environment:
      SPRING_PROFILES_ACTIVE: local
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/orders
      SPRING_DATA_REDIS_HOST: redis
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_started
```

```yaml
# k8s/deployment.yaml (Zero-downtime rolling update + graceful shutdown!)
apiVersion: apps/v1
kind: Deployment
metadata:
  name: order-service
spec:
  replicas: 3
  strategy:
    type: RollingUpdate
    rollingUpdate: { maxSurge: 1, maxUnavailable: 0 }
  selector:
    matchLabels: { app: order-service }
  template:
    metadata:
      labels: { app: order-service }
    spec:
      terminationGracePeriodSeconds: 45
      containers:
        - name: order-service
          image: ghcr.io/acme/order-service:1.4.2
          ports: [{ containerPort: 8080 }]
          env:
            - name: SPRING_PROFILES_ACTIVE
              value: prod
            - name: SERVER_SHUTDOWN
              value: graceful
            - name: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE
              value: 30s
          resources:
            requests: { cpu: "250m", memory: "512Mi" }
            limits:   { cpu: "1000m", memory: "1Gi" }
          lifecycle:
            preStop:
              exec: { command: ["sh", "-c", "sleep 5"] } # lets K8s endpoints drain before SIGTERM!
          readinessProbe:
            httpGet: { path: /actuator/health/readiness, port: 8080 }
            initialDelaySeconds: 20
            periodSeconds: 5
          livenessProbe:
            httpGet: { path: /actuator/health/liveness, port: 8080 }
            initialDelaySeconds: 45
            periodSeconds: 10
---
# k8s/service.yaml (Internal DNS: http://order-service -> routes port 80 to container targetPort 8080)
apiVersion: v1
kind: Service
metadata:
  name: order-service
spec:
  selector: { app: order-service }
  ports:
    - name: http
      port: 80
      targetPort: 8080
```

---

## 9. Testing Strategy & Spring Boot 2 → 3 / Java 17 Migration

### 9.1 Testing Pyramid & Annotation Selection Matrix

| Layer / Test Type | Annotation | Loads Full Context? | DB / HTTP | Speed |
| :--- | :--- | :--- | :--- | :--- |
| **Unit (Service/Util)** | `@ExtendWith(MockitoExtension.class)` | **No** | Mocked (`@Mock`, `@InjectMocks`) | ~5 ms |
| **Web / Controller Slice** | `@WebMvcTest(OrderController.class)` | Web slice only | `MockMvc` + `@MockitoBean` *(Boot 3.4+; `@MockBean` in ≤3.3)* | ~1–2 s |
| **JPA Repository Slice** | `@DataJpaTest` | JPA slice only | H2 or **Testcontainers** (`@AutoConfigureTestDatabase(replace = NONE)`); auto-`@Rollback`! | ~2–5 s |
| **External HTTP Client** | `MockRestServiceServer` / `MockWebServer` / `WireMock` | Optional | Fake local HTTP server | ~50 ms |
| **Full Integration Test** | `@SpringBootTest(webEnvironment = RANDOM_PORT)` + `@Testcontainers` | **Yes** | Real Postgres/Redis/Kafka Docker + `TestRestTemplate`/REST-assured | ~5–15 s |

> **`@DirtiesContext` Warning:** Forces Spring to destroy and rebuild the entire `ApplicationContext` cache — kills CI speed! Avoid unless a test truly mutates global singleton state.

### 9.2 JUnit 5 Complete Reference (Platform · Jupiter · Vintage)

- **3 Sub-projects:** **Platform** (launcher/TestEngine API) · **Jupiter** (new JUnit 5 annotations & engine) · **Vintage** (runs legacy JUnit 3/4 tests).
- **Lifecycle:** `@BeforeAll` (must be `static` unless `@TestInstance(PER_CLASS)`) → `@BeforeEach` → `@Test` → `@AfterEach` → `@AfterAll`.
- **Key Annotations:** `@DisplayName`, `@Disabled`, `@RepeatedTest(5)`, `@Tag("integration")`, `@Nested`, `@TempDir`, `@Timeout`, `@TestMethodOrder(MethodOrderer.OrderAnnotation.class)`, `@TestClassOrder`, Conditional (`@EnabledOnOs`, `@EnabledOnJre`, `@EnabledIfEnvironmentVariable`, `@EnabledIf`).
- **Assertions & Assumptions:** `assertAll` (groups multiple checks so all failures report!), `assertThrows` vs `assertThrowsExactly` (exact class, no subclass!), `assertDoesNotThrow`, `assertTimeout` (waits for finish) vs `assertTimeoutPreemptively` (aborts immediately on separate thread — careful with `ThreadLocal` TX!), `assertIterableEquals`, `Assumptions.assumeTrue(...)` (aborts/skips instead of failing!).
- **Parameterized Tests (All Sources):** `@ValueSource` (no nulls!), `@NullSource`, `@EmptySource`, `@NullAndEmptySource`, `@EnumSource`, `@MethodSource`, `@CsvSource`, `@CsvFileSource`, `@ArgumentsSource`.
- **Maven JaCoCo Coverage:** Configure `jacoco-maven-plugin` (`prepare-agent` → `report` → `check` minimum ratio e.g. `0.70`) passing `${surefireArgLine}` into `maven-surefire-plugin`'s `<argLine>` (else *"Skipping JaCoCo execution due to missing execution data file"*!).

### 9.3 Mockito Mastery & Top Pitfalls

```java
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock private OrderRepository orderRepo;
    @Mock private PaymentFeignClient paymentClient;
    @Captor private ArgumentCaptor<Order> orderCaptor;
    @InjectMocks private OrderService orderService; // prefers constructor injection!

    @Test
    void createOrder_happyPath() {
        // Arrange (BDD: given().willReturn())
        // PITFALL: Mockito matches via equals()! Use any(Order.class), NOT a newly constructed instance!
        when(orderRepo.save(any(Order.class))).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            return o; // returns exact saved instance
        });

        // PITFALL: If ANY arg uses a matcher (anyInt()), ALL args MUST use matchers (eq("red"))!
        when(paymentClient.charge(eq("idem-1"), any(ChargeRequest.class)))
            .thenReturn(new PaymentResponse("TX-1", "PAID"));

        // Act
        OrderResponse res = orderService.createOrder(sampleRequest(), "idem-1");

        // Assert & Verify
        assertEquals("PAID", res.status());
        verify(orderRepo, times(1)).save(orderCaptor.capture());
        assertEquals(new BigDecimal("99.50"), orderCaptor.getValue().getTotal());

        // Verify call ordering across mocks
        InOrder inOrder = inOrder(orderRepo, paymentClient);
        inOrder.verify(orderRepo).save(any(Order.class));
        inOrder.verify(paymentClient).charge(anyString(), any(ChargeRequest.class));
        verifyNoMoreInteractions(paymentClient);
    }

    @Test
    void mockVoidAndStaticMethods() {
        // Void methods: use doNothing() / doThrow() / doAnswer() — NOT when().thenReturn()!
        doThrow(new RuntimeException("DB down")).when(orderRepo).deleteById(99L);
        assertThrows(RuntimeException.class, () -> orderRepo.deleteById(99L));

        // Static method mocking (Mockito 3.4+ inline mock maker — default in Mockito 5 / Spring Boot 3.2+!)
        // ALWAYS wrap in try-with-resources so static mock deregisters cleanly!
        try (MockedStatic<SecurityUtil> mocked = mockStatic(SecurityUtil.class)) {
            mocked.when(SecurityUtil::currentUserId).thenReturn("user-42");
            assertEquals("user-42", SecurityUtil.currentUserId());
        }
    }
}
```
> **Cannot Mock with Mockito:** `private` methods (refactor or test via public method instead!) · constructors without `mockConstruction` · `equals()`/`hashCode()` (remember Mockito 5 mocks `final` classes, `final` methods, `static` methods, and `enum`s out of the box using inline mock maker!).
> **`@Mock` vs `@Spy`:** `@Mock` returns defaults (`null`/`0`/`false`) unless stubbed; `@Spy` wraps a **real object** (use `doReturn(x).when(spy).method()` so the real method isn't called during stubbing!).

### 9.4 Slice, Testcontainers & HTTP Client Integration Tests

```java
// 1. Controller Slice Test (@WebMvcTest + MockMvc)
@WebMvcTest(OrderController.class)
class OrderControllerTest {
    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @MockitoBean OrderService orderService; // Use @MockBean on Spring Boot <= 3.3

    @Test
    void createOrder_invalidPayload_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value("Validation failed"));
    }
}

// 2. Full Integration Test with Testcontainers + @ServiceConnection (Spring Boot 3.1+!)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class OrderIntegrationIT {

    @Container
    @ServiceConnection // Auto-wires JDBC URL, username, password! Replaces @DynamicPropertySource!
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    // Pre-Boot-3.1 fallback:
    // @DynamicPropertySource
    // static void props(DynamicPropertyRegistry r) {
    //     r.add("spring.datasource.url", postgres::getJdbcUrl);
    // }

    @Autowired TestRestTemplate restTemplate;

    @Test
    void persistsAndRetrievesOrder() { /* call endpoint & assert against real Postgres! */ }
}

// 3. Reactive WebClient Test with OkHttp MockWebServer + StepVerifier
@Test
void webClient_handles404AsResponseStatusException() throws Exception {
    try (MockWebServer server = new MockWebServer()) {
        server.enqueue(new MockResponse().setResponseCode(404)
            .addHeader("Content-Type", "application/json"));
        WebClient wc = WebClient.builder().baseUrl(server.url("/").toString()).build();
        OrderClient client = new OrderClient(wc);

        StepVerifier.create(client.fetchOrder("ORD-1"))
            .expectErrorMatches(ex -> ex instanceof ResponseStatusException rse
                && rse.getStatusCode().value() == 404)
            .verify(Duration.ofSeconds(5));

        RecordedRequest req = server.takeRequest();
        assertEquals("GET", req.getMethod());
        assertEquals("/orders/ORD-1", req.getPath());
    }
}
// RestTemplate client test -> MockRestServiceServer.createServer(restTemplate)
// Full-stack external API stub -> WireMockServer + stubFor(post(urlEqualTo(...))) + WireMock.verify(...)
```

### 9.5 Spring Boot 2.7 → 3.x & Java 17 Migration Playbook (From Your Upgrade Notes)

**Step 0 — Upgrade Path:** First reach **Spring Boot 2.7.x** + **Java 17**, then jump to **Spring Boot 3.x** (Spring Framework 6 baseline is Java 17 + Jakarta EE 10).

**Step 1 — Automated Refactor with OpenRewrite (First Pass):**
```xml
<plugin>
    <groupId>org.openrewrite.maven</groupId>
    <artifactId>rewrite-maven-plugin</artifactId>
    <version>5.40.0</version>
    <configuration>
        <activeRecipes>
            <recipe>org.openrewrite.java.spring.boot3.UpgradeSpringBoot_3_3</recipe>
            <recipe>org.openrewrite.java.testing.junit5.JUnit4to5Migration</recipe>
        </activeRecipes>
    </configuration>
    <dependencies>
        <dependency>
            <groupId>org.openrewrite.recipe</groupId>
            <artifactId>rewrite-spring</artifactId>
            <version>5.18.0</version>
        </dependency>
    </dependencies>
</plugin>
```
Run `mvn rewrite:dryRun` → review `target/rewrite/rewrite.patch` → run `mvn rewrite:run`. Also run `mvn dependency:analyze` to prune unused declared / spot used undeclared deps. Temporarily add `spring-boot-properties-migrator` (`runtime` scope) to detect renamed properties at startup (remove once done!).

**Step 2 — Top 10 Manual Breaking Issues You Will Be Asked About:**

| # | Area | Spring Boot 2.x (Old) | Spring Boot 3.x (New) |
| :--- | :--- | :--- | :--- |
| **1** | **Namespace** | `javax.persistence`, `javax.validation`, `javax.servlet`, `javax.annotation`, `javax.transaction` | **`jakarta.*`** *(NOT `javax.sql.*` or `javax.crypto.*` — those stay in JDK!)* |
| **2** | **Spring Security 6** | `extends WebSecurityConfigurerAdapter`, `authorizeRequests()`, `antMatchers()`, `@EnableGlobalMethodSecurity` | **`SecurityFilterChain` `@Bean`**, `authorizeHttpRequests()`, `requestMatchers()`, `@EnableMethodSecurity`, Lambda DSL |
| **3** | **Keycloak Adapter** | Deprecated Keycloak Spring Boot Adapter | **Spring Security OAuth2 Resource Server** (`issuer-uri`, `jwk-set-uri` + custom `JwtAuthenticationConverter`) |
| **4** | **Lombok + MapStruct** | Lombok `1.18.12` fails on JDK 17 (`IllegalAccessError`) | Lombok **`1.18.22+`** (1.18.30+ for JDK 21) + **`lombok-mapstruct-binding:0.2.0`** in `annotationProcessorPaths`! |
| **5** | **Redis & Property Keys** | `spring.redis.*`, `spring.profiles: dev` | **`spring.data.redis.*`**, **`spring.config.activate.on-profile: dev`**, `server.max-http-request-header-size` |
| **6** | **Hibernate 6** | `@TypeDef`/`@Type`, `MySQL5Dialect`, `EhCacheRegionFactory`, `UserType.sqlTypes()` | **`@JdbcTypeCode(SqlTypes.JSON)`** / `@Converter`, `MySQLDialect`, **JCache** (`hibernate-jcache` + `ehcache:3.10.x` + `region.factory_class=jcache`), `UserType.getSqlType()` |
| **7** | **OpenAPI / SpringDoc** | `springdoc-openapi-ui:1.x` | **`springdoc-openapi-starter-webmvc-ui:2.x`** |
| **8** | **Jackson JSR-310** | Custom `@Bean ObjectMapper` silently disables auto-config | Remove custom bean (use `Jackson2ObjectMapperBuilderCustomizer`) OR call `objectMapper.registerModule(new JavaTimeModule())`! |
| **9** | **Trailing Slash** | `GET /todos/` matched `@GetMapping("/todos")` | Disabled by default → **404**! Fix URLs or explicitly configure `PathMatchConfigurer` |
| **10** | **RestTemplate / HttpClient & 500s** | Apache HttpClient 4; unhandled exception inside Security filter could look like `403` | Upgrade to **HttpClient 5** (SQL Server JDBC may need `encrypt=true;trustServerCertificate=true`); add `@ExceptionHandler(Exception.class)` in `@RestControllerAdvice`! *(If Apache Camel is used: Camel 3 → Camel 4!)* |

---

## 10. 38 Real-World Scenario-Based Interview Questions & Answers

> **Tip:** Every answer below is structured the way senior interviewers score it: **Symptom → Root Cause → Exact Fix / Code → Follow-up Trap**.

### A. Core Java, Memory, GC & Production Debugging

#### A1. Production pod keeps restarting with `OOMKilled` (exit code 137) even though heap usage in Actuator looks normal!
- **Root Cause:** Container hit OS **cgroup memory limit**, NOT just `-Xmx`! Common culprits: JVM heap set without headroom (ignoring **Metaspace**, thread stacks `threads × 1MB`, direct ByteBuffers/Netty off-heap, GC metadata), OR native memory leak.
- **Fix:** Replace fixed `-Xmx` with **`-XX:MaxRAMPercentage=70.0` (to `75.0`)**, cap `-XX:MaxDirectMemorySize` if using Netty/WebFlux, add `-XX:+ExitOnOutOfMemoryError -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/dumps/heap.hprof`, analyze with **Eclipse MAT / VisualVM / async-profiler**, and check `jcmd <pid> VM.native_memory summary`.
- **Follow-up Trap:** *Why exit code 137?* `128 + 9 (SIGKILL)` sent by Linux OOM killer.

#### A2. CPU suddenly spikes to 100% on one microservice instance. Walk through debugging.
- **Steps:** (1) `top -H -p <pid>` to find hottest thread ID (TID). (2) Convert TID to hex (`printf "%x\n" <tid>`). (3) `jstack <pid>` → locate `nid=0x<hex>`! Common findings: infinite loop, **catastrophic regex backtracking**, continuous **GC thrashing** (`jstat -gcutil <pid> 1000`), or spin-lock contention. (4) Use **JFR / async-profiler** flame graph for zero-guesswork root cause.

#### A3. Objects inserted into a `HashSet` "disappear" when you call `set.contains(obj)`!
- **Root Cause:** A mutable field used in `hashCode()`/`equals()` was modified *after* insertion → lookup hashes to a different bucket!
- **Fix:** Never mutate key fields; use immutable types (`record`, `final` fields). Also verify `equals()` & `hashCode()` use the exact same field set and handle `null`s.

#### A4. You sort a `List<Order>` with `Collections.sort` and suddenly production sees wrong order for huge order amounts!
- **Root Cause:** Comparator used `(o1, o2) -> (int) (o1.getAmount() - o2.getAmount())` → **integer overflow** or truncation of cents!
- **Fix:** `Comparator.comparing(Order::getAmount)` (`BigDecimal`, never `double` for money!).

#### A5. Deserializing old cached objects after adding a new field throws `InvalidClassException`.
- **Root Cause:** No explicit `serialVersionUID` → JVM auto-computed a new hash after class structure changed.
- **Fix:** Declare `private static final long serialVersionUID = 1L;` — better yet, stop using JDK binary serialization in Redis/Kafka and switch to **JSON (Jackson)** or **Avro/Protobuf** with backward-compatible defaults!

#### A6. A method calls `return "fromFinally"` inside `finally`, hiding a `RuntimeException` thrown in `try`.
- **Root Cause:** A `return` or `throw` inside `finally` abruptly supersedes any pending exception/return from `try`/`catch`.
- **Fix:** Never `return` from `finally`; use `try-with-resources` so cleanup exceptions attach via `addSuppressed()`.

---

### B. Multithreading, Concurrency & Virtual Threads

#### B1. Request A occasionally shows User B's `tenantId` / `userId` in logs and queries under high concurrency!
- **Root Cause:** Classic **`ThreadLocal` contamination** on pooled Tomcat worker threads! `set()` was called at request start, an exception skipped cleanup, and Tomcat reused the same thread for User B!
- **Fix:** Always clear in `try { ... } finally { TenantContext.clear(); }` (inside a Servlet `Filter` or `OncePerRequestFilter`). For `SimpleDateFormat` bugs, switch to immutable `DateTimeFormatter`.

#### B2. Account transfer method deadlocks under concurrent opposite transfers (`A → B` and `B → A`).
- **Root Cause:** Thread 1 locks Account A then waits for B; Thread 2 locks Account B then waits for A (circular wait).
- **Fix:** Enforce **global lock ordering** — always lock `min(fromId, toId)` first, then `max(fromId, toId)`! (Or DB-level `SELECT ... WHERE id IN (:a, :b) ORDER BY id FOR UPDATE`!)

#### B3. You used `volatile int counter = 0;` expecting thread-safe increments, yet counts are always low!
- **Root Cause:** `volatile` ensures visibility/ordering, **NOT atomicity** of read-modify-write (`counter++`).
- **Fix:** Use `AtomicInteger.incrementAndGet()`, `LongAdder` (high contention), or `synchronized`/`ReentrantLock` if multiple fields must update together atomically.

#### B4. Your `ExecutorService` backed by `Executors.newFixedThreadPool(10)` ran out of memory during a downstream slowdown.
- **Root Cause:** `newFixedThreadPool` uses an **unbounded `LinkedBlockingQueue`** (`Integer.MAX_VALUE`). Slow downstream → millions of queued `Runnable`s → Heap OOM!
- **Fix:** Explicit `ThreadPoolExecutor` with a **bounded `ArrayBlockingQueue`**, explicit `RejectedExecutionHandler` (`CallerRunsPolicy` or `AbortPolicy` + HTTP `429`/`503`), and downstream timeouts.

#### B5. You enabled `spring.threads.virtual.enabled=true` on Java 21, and throughput actually dropped under load!
- **Root Cause:** Two possibilities: (1) **Carrier-thread pinning** — blocking JDBC/HTTP call inside a `synchronized` block (common in older JDBC drivers or logging libraries on JDK 21–23!). (2) **Downstream bottleneck** — 5,000 virtual threads fighting over 10 HikariCP connections (`connectionTimeout` storms!).
- **Fix:** Run with `-Djdk.tracePinnedThreads=full` / JFR `jdk.VirtualThreadPinned`; swap `synchronized` around I/O for `ReentrantLock` — **or upgrade to Java 25 LTS (JEP 491 eliminates `synchronized` pinning!)**. Also bound downstream access with `Semaphore` / Resilience4j `Bulkhead` and right-size HikariCP.

#### B6. `CompletableFuture.supplyAsync()` calls slow down *unrelated* parallel streams across the entire app!
- **Root Cause:** Default `supplyAsync()` (no executor arg) blocks **`ForkJoinPool.commonPool()`**, which is sized for CPU cores (`cores - 1`) and shared globally by parallel streams and `CompletableFuture`!
- **Fix:** Pass a dedicated bounded I/O `ExecutorService` (or Virtual Thread executor on Java 21+) as the 2nd argument to `supplyAsync(..., ioExecutor)`.

---

### C. Spring Boot, `@Transactional`, AOP & Security

#### C1. `@Transactional` didn't roll back when a method threw an exception — half the data saved!
- **Checklist of 5 Causes:** (1) Called via `this.method()` (**self-invocation** bypassed proxy). (2) Method is **`private`/`final`/`static`**. (3) Threw a **checked exception** without `rollbackFor = Exception.class`. (4) Exception was **caught and swallowed** without rethrowing or `setRollbackOnly()`. (5) Underlying MySQL table uses **MyISAM** instead of **InnoDB** (no TX support!).

#### C2. Payment succeeds, DB updates, but saving an audit log row in a separate service should NOT roll back even if the main order throws later — how?
- **Answer:** Annotate the audit service method (in a **separate Spring bean**!) with `@Transactional(propagation = Propagation.REQUIRES_NEW)`. Note the connection-pool caveat: outer TX holds Connection 1 while `REQUIRES_NEW` grabs Connection 2 — size HikariCP accordingly (else self-deadlock under load!). Better for decoupled audit trails: publish a Kafka/Outbox event or `@TransactionalEventListener(phase = AFTER_COMMIT)`.

#### C3. Two `@Service` beans (`OrderService` ↔ `UserService`) cause startup failure after upgrading to Spring Boot 2.6+/3.x!
- **Root Cause:** Spring Boot 2.6+ sets `spring.main.allow-circular-references=false` by default.
- **Fix:** Refactor! Extract shared logic into a 3rd service (e.g., `OrderQueryService`), decouple via Spring `ApplicationEventPublisher`, or (worst-case short-term patch) `@Lazy` on one constructor parameter. Never blindly enable `allow-circular-references=true`!

#### C4. HikariCP logs `"Connection is not available, request timed out after 30000ms"` even though SQL queries take only 5 ms!
- **Root Cause:** An `@Transactional` method is making a **slow external HTTP call** (or Kafka sync ack / sleep / file upload) while holding a DB connection open! 10 concurrent 3-second HTTP calls exhaust default HikariCP pool size 10!
- **Fix:** Move HTTP calls **outside** `@Transactional`. Keep transactions tight around DB reads/writes only (check `spring.jpa.open-in-view=false` too — OSIV holds DB connections open during JSON serialization!).

#### C5. `@Async` method logs lose `traceId` (MDC) and throw `NullPointerException` when reading `SecurityContextHolder`!
- **Root Cause:** Both MDC and `SecurityContext` live in `ThreadLocal` — not inherited by thread-pool worker threads.
- **Fix:** Attach a **`TaskDecorator`** to `ThreadPoolTaskExecutor` that copies `MDC.getCopyOfContextMap()` and `SecurityContextHolder.getContext()` before task run and clears both in `finally`!

#### C6. Valid JWT passes Keycloak, yet controller returns `403 Forbidden` (or an internal `NullPointerException` shows up as `403`!).
- **Root Cause (2 classic bugs):** (1) Role prefix mismatch — `hasRole("ADMIN")` checks `"ROLE_ADMIN"`, while Keycloak's `realm_access.roles` has `"ADMIN"` without `"ROLE_"` prefix! Fix in `JwtAuthenticationConverter`. (2) Unhandled exception triggers error dispatch to `/error`, which wasn't `.permitAll()` in `SecurityFilterChain`, turning **500 → 403**! Fix: `.requestMatchers("/error").permitAll()` + catch-all `@ExceptionHandler(Exception.class)` returning `500 ProblemDetail`.

---

### D. JPA / Hibernate, DB Performance & Redis Caching

#### D1. Endpoint `GET /api/orders?page=0&size=20` suddenly runs 61 SQL queries and takes 1.8 seconds in production!
- **Root Cause:** **N+1 problem** (`@OneToMany` items / lazy `@ManyToOne` accessed during JSON serialization or DTO mapping).
- **Fix:** Use DTO projection, `@EntityGraph`, **`@BatchSize(size = 25)`** (safe with `Pageable`!), or **two-step ID paging + `JOIN FETCH`**. Also set `spring.jpa.open-in-view=false` so accidental lazy fetches during view/JSON serialization fail fast in staging!

#### D2. You switched from `save()` in a loop to `saveAll(list)` for 10,000 rows, and insert time didn't improve at all!
- **Root Cause:** Two things: (1) `hibernate.jdbc.batch_size` wasn't configured. (2) Entity used **`GenerationType.IDENTITY`**, which **silently disables JDBC insert batching**!
- **Fix:** Switch to **`GenerationType.SEQUENCE`** (`allocationSize = 50`), set `jdbc.batch_size=50`, `order_inserts=true`, flush/clear `EntityManager` every batch to avoid L1 heap bloat — or use `JdbcTemplate.batchUpdate()` / Postgres `COPY` for massive ETL!

#### D3. Two users edit the same ticket simultaneously; User B silently overwrites User A's changes ("Lost Update")!
- **Fix:** Add **`@Version private Long version;`** (Optimistic Locking). Return HTTP **`409 Conflict`** on `ObjectOptimisticLockingFailureException` and let client reload & retry. For high-contention inventory/balance deduction, use **atomic SQL update** (`UPDATE inventory SET qty = qty - :n WHERE sku = :sku AND qty >= :n` — check affected rows == 1!) or short `@Lock(PESSIMISTIC_WRITE)`.

#### D4. `@Modifying @Query("UPDATE User u SET u.active = false WHERE ...")` ran, but reading `userRepo.findById(id)` right afterward in the same TX still returns `active = true`!
- **Root Cause:** Bulk JPQL updates bypass Hibernate's L1 cache (`PersistenceContext`), leaving stale cached entity instances!
- **Fix:** Add **`@Modifying(clearAutomatically = true, flushAutomatically = true)`**.

#### D5. A celebrity product's Redis key expires at 12:00 PM and CPU spikes 10× on Postgres ("Cache Stampede")!
- **Fix:** Use `@Cacheable(sync = true)` (single-JVM coalescing) OR **Redisson distributed lock** (double-checked Redis read after acquiring lock!) so only **1 request** rebuilds the key while others wait briefly or serve slightly stale data. Combine with **TTL jitter** (`10m + random(0..120s)`) to prevent avalanche and short-TTL empty sentinel/Bloom filter to prevent penetration!

#### D6. `LazyInitializationException: could not initialize proxy - no Session` when passing an `@Entity` to `@Async` or JSON serializer.
- **Root Cause:** Entity was detached after the `@Transactional` service method returned, then lazy collection was accessed outside any Hibernate `Session`.
- **Fix:** **Never return `@Entity` from Controllers or pass Entities to `@Async`!** Map eagerly to immutable **DTO / Record** inside `@Transactional(readOnly = true)` (using `JOIN FETCH` / `@EntityGraph` / projection).

---

### E. Microservices, Distributed Systems, Kafka, Docker & K8s

#### E1. `payment-service` slows to 15 seconds. Within 30 seconds, `order-service` and the API Gateway also go completely down!
- **Root Cause:** **Cascading failure** — `order-service` threads pile up waiting indefinitely (missing timeouts!) for `payment-service`, exhausting Tomcat/Netty threads across upstream services.
- **Fix:** (1) Aggressive connect/read timeouts (e.g., 1s / 3s). (2) Resilience4j **`CircuitBreaker`** (opens at 50% error/slow-call rate → fail fast with fallback!). (3) **`Bulkhead`** isolating payment calls to max 25 concurrent threads so `/orders/status` stays alive! (4) Never blindly retry slow overloaded services (**retry storm** — add exponential backoff + jitter!).

#### E2. A mobile client times out waiting for `POST /api/orders` and retries — customer gets charged TWICE!
- **Root Cause:** Network timeout happened *after* server charged the card (server succeeded, response dropped) and endpoint wasn't **idempotent**.
- **Fix:** Require client-generated **`Idempotency-Key` header** (UUID). Store in DB with `UNIQUE(idempotency_key)` constraint (or Redis `SET NX` + DB truth). Return the original cached `201 Created` response on retries! Apply same idempotency check when calling Stripe/external payment gateways!

#### E3. Design Order → Payment → Inventory across 3 microservices with separate databases. What if Inventory fails after Payment succeeds?
- **Answer:** Use **Saga Pattern** (prefer **Orchestration** for multi-step financial workflows so state/retries/observability live in one place, e.g., `order_saga_state` table or Temporal):
  1. Order created as `PENDING`.
  2. Payment authorized (`PAYMENT_COMPLETED`).
  3. Inventory reserve fails (`INSUFFICIENT_STOCK`).
  4. Orchestrator triggers **compensating transaction** → `payment-service` refunds/voids authorization (must be idempotent!) → Order marked `CANCELLED` + publish `OrderCancelledEvent`.
- **Follow-up Trap:** *What if the refund step itself fails?* Retry with exponential backoff → persist in a Saga retry queue → alert operations team / dead-letter workflow (**pivot/compensatable/retriable transactions**!).

#### E4. `order-service` saves an order to Postgres, then crashes 2 ms before `kafkaTemplate.send("orders", evt)` — downstream never ships the order!
- **Root Cause:** **Dual-write problem** (DB + Kafka cannot share an ACID transaction).
- **Fix:** **Transactional Outbox Pattern**! Insert `Order` + `OutboxEvent` row in the **same local DB `@Transactional`**. Use **Debezium CDC** (reads Postgres WAL, sub-second lag, zero extra polling load) to push into Kafka. Downstream consumers deduplicate via `processed_events(event_id PRIMARY KEY)`.

#### E5. Why did placing `@Retry(maxAttempts=3)` and `@CircuitBreaker` together trip your Circuit Breaker on the VERY FIRST bad request?
- **Root Cause:** Resilience4j default AOP order places **`Retry` OUTSIDE `CircuitBreaker`**, so 1 request failing 3 times records 3 separate failures in the breaker's sliding window!
- **Fix:** Override aspect order (`circuitBreakerAspectOrder: 1`, `retryAspectOrder: 2`) so **`CircuitBreaker` wraps `Retry`** — only the final exhausted result counts as 1 failure! Also put business `4xx` exceptions in `ignoreExceptions` so bad user input never trips the breaker!

#### E6. One of 5 microservices adds 2 seconds to a checkout flow — how do you pinpoint which one and why?
- **Answer:** Inspect **distributed trace** (OpenTelemetry / Micrometer Tracing → Tempo/Zipkin) using the `X-Correlation-Id` / `traceId` returned in response headers or gateway logs. Waterfall span view immediately shows *which* hop (Feign HTTP call, SQL query span, Kafka lag, or Redis miss) ate the 2 seconds, and whether independent calls were accidentally invoked **sequentially instead of in parallel** (`CompletableFuture` fan-out!).

#### E7. Kubernetes kills a pod during a rolling deploy and users see intermittent `502 Bad Gateway` errors!
- **Root Cause:** Pod received `SIGTERM` and Tomcat stopped immediately *while* K8s kube-proxy/Ingress still routed live traffic to its IP for a few seconds!
- **Fix:** Enable **graceful shutdown** (`server.shutdown=graceful`, `spring.lifecycle.timeout-per-shutdown-phase=30s`), add **`preStop: sleep 5`** hook (drains endpoints before `SIGTERM` closes listener!), configure `readinessProbe` + `maxUnavailable: 0`, and set `terminationGracePeriodSeconds: 45` (> `5 + 30`).

#### E8. Traffic doubles on a Kafka-backed `order-service` with 4 partitions; you scale from 4 pods to 8 pods — throughput doesn't increase!
- **Root Cause:** In Kafka, **one partition can be consumed by at most ONE consumer in the same consumer group**! Pods 5–8 sit completely idle!
- **Fix:** Increase partition count (`>= 8`, note partition count can only grow — increasing changes key hash routing if ordering matters!) OR decouple slow downstream I/O inside consumers carefully while preserving offset ordering and bounded concurrency.

#### E9. You must rename `userName` → `fullName` in a microservice REST response without breaking mobile apps still on v1!
- **Answer:** **Expand-and-Contract (Backward-Compatible Evolution):** Add `fullName` alongside `userName` (deprecated, kept populated) → migrate clients → deprecate via header/changelog → remove in a future `/v2/` major version only after traffic drops to 0. Same principle applies to **DB migrations (Flyway)** and **Kafka Avro schemas** (add optional fields with defaults first!).

#### E10. `order-service` needs to update `app.discount.rate` in production across 6 K8s pods without rebuilding images.
- **Options:** (1) Spring Cloud Config Server + `@RefreshScope` / `@ConfigurationProperties` + **Spring Cloud Bus** (Kafka broadcasts refresh event to all 6 pods, NOT just the 1 hit by `/actuator/refresh`!). (2) **K8s-native approach:** Update `ConfigMap`, trigger zero-downtime rolling restart (`kubectl rollout restart` or Stakater Reloader) — simpler and guarantees immutable pod state!

---

### F. Testing & Spring Boot 3 Migration Scenarios

#### F1. Your `@DataJpaTest` passes on H2 in-memory DB, then crashes in production on PostgreSQL!
- **Root Cause:** H2 SQL dialect differs from PostgreSQL (JSONB, `ILIKE`, `ON CONFLICT`, window syntax, native queries, sequence behavior).
- **Fix:** Use **Testcontainers** (`postgres:16-alpine`) + `@ServiceConnection` with `@AutoConfigureTestDatabase(replace = NONE)` so tests run against the **exact production DB engine** in CI!

#### F2. A Mockito test stubs `when(repo.save(new Order("A"))).thenReturn(saved)`, but `repo.save(...)` returns `null`!
- **Root Cause:** Service creates a *new* `Order` object whose `equals()` doesn't match the stubbed instance.
- **Fix:** Use `ArgumentMatchers.any(Order.class)` (or `thenAnswer(inv -> inv.getArgument(0))`) and verify field values using **`ArgumentCaptor<Order>`**!

#### F3. After migrating Spring Boot 2.7 → 3.x + Java 17, MapStruct generates empty mappers complaining `"Unknown property id in result type"`!
- **Root Cause:** Lombok 1.18.16+ changed AST processing; MapStruct runs *before* Lombok generates getters/setters unless the binding processor is declared.
- **Fix:** Upgrade Lombok to **`1.18.22+`** (1.18.30+ for JDK 21) and add **`org.projectlombok:lombok-mapstruct-binding:0.2.0`** inside `maven-compiler-plugin`'s `<annotationProcessorPaths>`!

#### F4. After migrating to Spring Boot 3, `LocalDateTime` throws `InvalidDefinitionException: Java 8 date/time type not supported` AND `/api/orders/` returns 404!
- **Root Cause:** (1) A custom `@Bean ObjectMapper` overrode Spring Boot's auto-configured `ObjectMapper`, omitting `JavaTimeModule`. Fix: remove it (use `Jackson2ObjectMapperBuilderCustomizer`) or call `om.registerModule(new JavaTimeModule())`. (2) Spring Boot 3 disabled **trailing slash matching** by default — fix client URLs or configure `PathMatchConfigurer.setUseTrailingSlashMatch(true)`.

---

## 11. Last-Night Rapid-Fire Cheat Sheet & Behavioral Framing

### 11.1 Top 25 Rapid-Fire One-Liners

1. **`HashMap` Java 8 treeify rule:** Bucket `>= 8` **AND** table capacity `>= 64` (else resize first); untreeify at `<= 6`.
2. **`ConcurrentHashMap`:** No `null` keys/values; Java 8+ uses CAS + bin-level `synchronized` (not Java 7 segments).
3. **Why `String` immutable:** Pool sharing, thread safety, security, cached hashCode.
4. **Integer cache:** `-128` to `127` (`==` true inside, false outside → always `.equals()`).
5. **DCL Singleton:** `private static volatile` + inner `synchronized` block (NOT on method).
6. **PECS:** Producer **`extends`** (read), Consumer **`super`** (write).
7. **`volatile` vs `Atomic`:** `volatile` = visibility + ordering; `Atomic*` = CAS atomicity (watch ABA → `AtomicStampedReference`).
8. **`wait()` vs `sleep()`:** `wait()` releases monitor (call in `while` loop inside `synchronized`); `sleep()` holds locks.
9. **Virtual Threads pinning:** JDK 21–23 pins on `synchronized` + I/O; **Java 24/25 (JEP 491)** fixes `synchronized` pinning!
10. **`DateTimeFormatter` vs `SimpleDateFormat`:** `DateTimeFormatter` **IS** thread-safe; `SimpleDateFormat` is **NOT**.
11. **`orElse()` vs `orElseGet()`:** `orElse()` always evaluates eagerly; `orElseGet()` is lazy.
12. **`thenApply()` vs `thenCompose()`:** `map` (sync value) vs `flatMap` (async `CompletableFuture`).
13. **Stream order preservation on `toMap`:** Pass `(a, b) -> a, LinkedHashMap::new`.
14. **`@Resource` vs `@Autowired`:** `@Resource` checks **Name → Type → Qualifier**; `@Autowired`/`@Inject` check **Type → Qualifier → Name**.
15. **`@Qualifier` vs `@Primary`:** `@Qualifier` always wins.
16. **Circular dependencies:** Disallowed by default since Spring Boot **2.6**.
17. **`@Transactional` bypasses:** Self-invocation, `private`/`final`/`static`, checked exceptions (add `rollbackFor`), swallowed exceptions.
18. **`@Valid` vs `@Validated`:** `@Valid` → `MethodArgumentNotValidException` (400); `@Validated` on params → `ConstraintViolationException` (500 unless handled!).
19. **`GenerationType.IDENTITY`:** Silently disables Hibernate JDBC batch inserts! Use `SEQUENCE` + `allocationSize`.
20. **N+1 trap:** `FetchType.EAGER` does **NOT** solve JPQL N+1! Use `JOIN FETCH`, `@EntityGraph`, `@BatchSize`, or projections.
21. **`@Modifying`:** Always set `clearAutomatically = true, flushAutomatically = true`.
22. **SQL execution order:** `FROM` → `WHERE` → `GROUP BY` → `HAVING` → `SELECT` → `DISTINCT` → `ORDER BY` → `LIMIT`.
23. **Resilience4j order:** Default `Retry → CB → RL → TL → BH`; flip **`CB` (1) outside `Retry` (2)** in prod!
24. **Dual-write fix:** **Transactional Outbox** (+ Debezium CDC / poller) + idempotent consumer.
25. **Boot 3 migration headlines:** JDK 17 baseline, `javax`→`jakarta`, `SecurityFilterChain`, `spring.data.redis.*`, Lombok `1.18.22+` + `lombok-mapstruct-binding`, `@MockitoBean` (Boot 3.4+).

### 11.2 HTTP Status Codes & REST Idempotency

| Method | Safe? | Idempotent? | Typical Status Codes |
| :--- | :---: | :---: | :--- |
| `GET` | Yes | Yes | `200 OK`, `304 Not Modified`, `404 Not Found` |
| `POST` | No | **No** *(use `Idempotency-Key`!)* | `201 Created` (+ `Location`), `202 Accepted` (async), `400`, `409` |
| `PUT` | No | Yes | `200 OK`, `204 No Content` |
| `PATCH` | No | Not guaranteed | `200 OK`, `204 No Content`, `409 Conflict` |
| `DELETE` | No | Yes | `204 No Content`, `404 Not Found` |

- `401` (unauthenticated) · `403` (authenticated, forbidden) · `404` (missing) · `409` (optimistic lock / duplicate conflict) · `422` (semantic validation error) · `429` (rate limit exceeded + `Retry-After`) · `500` (bug) · `502` (bad gateway/upstream) · `503` (circuit open / unavailable) · `504` (gateway timeout).

### 11.3 Your 4-YoE STAR Project Storytelling Template (Fill In On Day 7!)

Prepare **2 crisp 3-minute stories** from your real work experience (use your actual service metrics!):

- **Story 1 — Performance / Production Incident:**
  - **S**ituation: *"Our `[Service]` handled `[X RPS]` and p95 latency spiked from `[120ms]` to `[2.4s]` / HikariCP exhausted."*
  - **T**ask: *"I owned root-cause analysis and SLA recovery without downtime."*
  - **A**ction: *"Used `[Hibernate stats / EXPLAIN ANALYZE / Micrometer traces]` → discovered `[N+1 query / slow Feign call inside @Transactional / cache stampede]` → refactored using `[@EntityGraph + Redis TTL jitter / moved HTTP call outside TX + Resilience4j CB]` → added regression Testcontainers test."*
  - **R**esult: *"Queries dropped `[101 → 2]`, p95 fell `[2.4s → 140ms]`, zero timeouts during peak."*

- **Story 2 — Architecture / Migration / Reliability:**
  - **S/T:** *"Led upgrade of `[Service]` from Spring Boot 2.7 / Java 11 → Boot 3.x / Java 17 (or replaced Hystrix with Resilience4j / built Outbox + Idempotency for payment retries)."*
  - **A:** *"Ran OpenRewrite dry-run, resolved `javax→jakarta`, replaced `WebSecurityConfigurerAdapter` with `SecurityFilterChain` + Keycloak OAuth2 JWT, fixed Lombok+MapStruct binding & Jackson `JavaTimeModule`, validated with Testcontainers + WireMock."*
  - **R:** *"Cut build/startup/memory by `[X%]`, zero post-release P1s, created reusable runbook adopted across `[N]` team services."*

### 11.4 Smart Questions to Ask the Interviewer (Signals Seniority!)

1. *"How are your services handling distributed consistency today — Saga/Outbox with Kafka, or mostly synchronous REST?"*
2. *"What does your testing and observability stack look like in CI/CD (Testcontainers, OpenTelemetry, canary rollouts)?"*
3. *"What is the biggest scaling or technical-debt bottleneck this team expects to tackle over the next 6 months?"*
4. *"Are you standardizing on Java 21 / 25 LTS and Virtual Threads, or running WebFlux for I/O-heavy services?"*

---

*Good luck — stay calm, think aloud on trade-offs, own what you don't know cleanly, and anchor every answer in production behavior.*
