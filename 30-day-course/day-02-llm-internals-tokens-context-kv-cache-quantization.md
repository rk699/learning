# Day 2 — LLM Internals: Tokens, Context Windows, KV Cache Math, Sampling & Quantization

| Attribute | Details |
| :--- | :--- |
| **Course** | 30-Day Agentic AI Course (Java Enterprise Track) |
| **Day** | Day 2 of 30 |
| **Estimated Study Time** | 2.5–3 hours (theory + KV cache calculator + local Ollama benchmarks + tests) |
| **Stack** | `Java 17` · `Spring Boot 3.5.16` · `Spring AI 1.1.8` · `LangChain4j 1.25.0-beta35` · `Ollama (qwen3:4b, llama3.2:3b)` · `Maven` |
| **Deliverable** | Pure-Java **Token & KV Cache Estimator**, **Ollama Wire Benchmark Service** (`RestClient` reading nanosecond metrics), plus side-by-side **Spring AI `OllamaChatOptions`** and **LangChain4j `OllamaChatModel`** sampling configs with offline JUnit 5 tests |
| **Navigation** | [← Day 1](./day-01-agentic-ai-foundations-spring-ai-langchain4j-ollama.md) · [Index](./README.md) · [Day 3 →](./day-03-structured-prompt-engineering-and-system-policies.md) |

---

## Learning Objectives

By the end of Day 2, you will be able to:

1. Explain how **Byte-Pair Encoding (BPE)** converts text, JSON schemas, and Java identifiers into token IDs — and estimate token budgets accurately in Java without calling an external API.
2. Derive the **exact KV cache RAM formula** (`bytes/token`) for Grouped-Query Attention (GQA) models and compute real memory footprints for `qwen3:4b` and `llama3.2:3b` across `num_ctx` settings.
3. Differentiate the **prefill phase** (compute-bound, prompt evaluation) from the **decode phase** (memory-bandwidth-bound, autoregressive token generation) and explain how Ollama exposes both in `/api/chat` metrics.
4. Configure **sampling parameters** (`temperature`, `top_p`, `top_k`, `repeat_penalty`, `seed`, `num_predict`) safely for deterministic tool calling vs prose explanation in both **Spring AI** and **LangChain4j**.
5. Compare **GGUF quantization formats** (`Q4_K_M`, `Q8_0`, `FP16`) and benchmark `qwen3:4b` vs `llama3.2:3b` locally in `tokens/sec` using Spring `RestClient`.

---

## 1. Core Concepts

### 1.1 What LLMs Actually Consume: BPE Tokenization

LLMs never read characters, words, or UTF-16 `String` values. They read sequences of **integer token IDs** produced by a tokenizer trained via **Byte-Pair Encoding (BPE)**:

1. Start from raw UTF-8 bytes (vocabulary size 256).
2. Repeatedly merge the most frequent adjacent pair of tokens in the training corpus into a new token ID until the vocabulary reaches target size (e.g., ~128,256 for Llama 3.2, ~151,936 for Qwen3).
3. At inference time, input text is split greedily into the learned subwords and mapped to embedding vectors.

Why this matters to Java engineers:

| Input Type | Rough Rule of Thumb (English / JSON) | Why It Matters |
| :--- | :--- | :--- |
| Plain English prose | ~1 token ≈ 4 chars (~0.75 words) | Baseline budget heuristic |
| Java stack traces / UUIDs / order IDs | ~1 token ≈ 2.2–2.8 chars | `ORD-1002` becomes `["ORD", "-", "100", "2"]` (4 tokens, not 1!) |
| Tool JSON schemas & formatted JSON | ~1 token ≈ 2.5–3.2 chars | Braces, quotes, keys, and punctuation inflate prompt size rapidly |
| Non-ASCII / Indic / CJK scripts | Often 1–3x more tokens than English | English-only `chars / 4` heuristics **underestimate** multi-lingual prompts |
| `<think>...</think>` blocks (`qwen3:4b`) | 100–800+ extra output tokens | Huge impact on decode latency on CPU laptops |

> **Golden Rule of Token Budgeting:** Never rely on `chars / 4` as a hard limit without a safety margin (typically **+20–30%** plus explicit chat-template and tool-schema overhead). Always verify exact counts using Ollama's `prompt_eval_count` and `eval_count`.

### 1.2 Attention & Context Windows

A Transformer's **context window** (`num_ctx`) is the maximum number of tokens (system prompt + tool schemas + chat history + tool results + current user input + generated output) the model can attend to simultaneously.

- During self-attention, every token projects three vectors: **Query (Q)**, **Key (K)**, and **Value (V)**.
- Each token scores relevance against all earlier tokens via scaled dot-product attention: `softmax((Q · K^T) / sqrt(d_k)) · V`.
- **Prefill cost grows quadratically** `O(n² · d)` with sequence length `n` in vanilla attention (mitigated in kernels via FlashAttention memory tiling, though FLOPs remain quadratic).
- **Bigger `num_ctx` is NOT free.** Setting `num_ctx: 32768` on a 16 GB RAM CPU laptop reserves gigabytes of KV cache up front — often forcing OS paging to SSD and dropping speed from `12 tok/s` to `0.5 tok/s`.

### 1.3 KV Cache RAM Math (Exact Formula)

To avoid recomputing Keys and Values for all previous tokens every time a new token is decoded, `llama.cpp` caches the **K** and **V** tensors for every layer and every token inside the context window.

Modern 3B–4B models use **Grouped-Query Attention (GQA)**: fewer KV heads than Query heads, dramatically shrinking KV cache size!

```text
bytes_per_token = 2 (K and V) × num_hidden_layers × num_key_value_heads × head_dim × bytes_per_element
total_kv_bytes  = bytes_per_token × num_ctx × batch_size
```

Let's plug in the **verified architecture parameters** for our two course models (at FP16 KV cache = `2 bytes/element`, `batch_size = 1`):

| Model | `num_hidden_layers` | `num_attention_heads` (Q) | `num_key_value_heads` (K/V) | `head_dim` | Bytes / Token (FP16 KV) | KV Cache @ `4,096` ctx | KV Cache @ `32,768` ctx |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **`qwen3:4b`** | `36` | `32` | `8` | `128` | `2 × 36 × 8 × 128 × 2 = 147,456 B` (**144 KiB**) | **576 MiB** (~0.56 GiB) | **4.50 GiB** |
| **`llama3.2:3b`** | `28` | `24` | `8` | `128` | `2 × 28 × 8 × 128 × 2 = 114,688 B` (**112 KiB**) | **448 MiB** (~0.44 GiB) | **3.50 GiB** |

Check the arithmetic step by step:
- **`qwen3:4b`**: `36 × 8 = 288`, `288 × 128 = 36,864`, `36,864 × 2 (K+V) = 73,728` scalars/token, `× 2 bytes (FP16) = 147,456 bytes/token` (`÷ 1024 = 144 KiB`). At `4,096` tokens: `144 × 4,096 = 589,824 KiB = 576 MiB`.
- **`llama3.2:3b`**: `28 × 8 = 224`, `224 × 128 = 28,672`, `28,672 × 2 = 57,344` scalars/token, `× 2 bytes = 114,688 bytes/token` (`÷ 1024 = 112 KiB`). At `4,096` tokens: `112 × 4,096 = 458,752 KiB = 448 MiB`.

> [!NOTE]
> `total_ram ≈ quantized_weights + kv_cache + compute_scratch_buffers (~0.4–1.0 GiB) + OS/JVM overhead`.  
> Quantizing KV cache itself in Ollama (`OLLAMA_KV_CACHE_TYPE=q8_0`) roughly halves KV cache RAM (1 byte/element instead of 2) with minimal quality loss — ideal for tight laptops.

### 1.4 Prefill vs Decode Phases

Every LLM request executes in **two physically distinct phases**:

| Dimension | Prefill (Prompt Processing) | Decode (Token Generation) |
| :--- | :--- | :--- |
| **Input** | All prompt tokens processed in parallel | 1 new token per step, generated sequentially |
| **Bottleneck** | **Compute-bound** (matrix × matrix GEMM) | **Memory-bandwidth-bound** (must stream all weights from RAM for *each* token!) |
| **Latency Impact** | Controls **TTFT** (Time To First Token) | Controls **tokens/sec** and total completion time |
| **Ollama Metric** | `prompt_eval_count` / `prompt_eval_duration` (ns) | `eval_count` / `eval_duration` (ns) |
| **Mitigation** | Trim bloated schemas, keep system prompts static for prefix KV reuse | Smaller quantized model, lower `num_predict`, disable unnecessary `<think>` |

**CPU memory bandwidth intuition:** Suppose your laptop's DDR4/DDR5 dual-channel RAM delivers ~40 GB/s effective bandwidth. Streaming a `2.5 GB` `Q4_K_M` 4B model **once per decoded token** caps theoretical peak speed at `40 GB/s ÷ 2.5 GB ≈ 16 tokens/sec` (and ~7–14 tok/s in practice after cache/compute overhead). That single calculation explains why quantization makes CPU inference viable!

### 1.5 Sampling Parameters — Controlling Determinism

After computing raw **logits** across the entire vocabulary, the sampler chooses the next token ID:

| Parameter | Ollama Key | What It Does | Recommended for Agents / Tool Calling | Recommended for Creative Prose |
| :--- | :--- | :--- | :---: | :---: |
| **Temperature** | `temperature` | Divides logits before softmax (`0.0` = greedy argmax) | `0.0` | `0.6–0.8` |
| **Top-P (nucleus)** | `top_p` | Keeps smallest set of tokens whose probabilities sum to `p` | `1.0` (with temp `0.0`) or `0.9` | `0.9–0.95` |
| **Top-K** | `top_k` | Restricts sampling to top `K` candidates | `1` or `20` | `40–60` |
| **Repeat Penalty** | `repeat_penalty` | Penalizes recently emitted tokens to prevent loops | `1.0–1.05` (too high corrupts JSON keys!) | `1.1–1.15` |
| **Seed** | `seed` | Fixes RNG state for near-reproducible testing | Fixed int (e.g., `42`) in evals | Unset |
| **Max Output** | `num_predict` | Hard cap on generated tokens | `256–512` (concise JSON) | `1024+` |

> [!WARNING]
> **Trap: Setting `repeat_penalty: 1.3` on JSON outputs.**  
> In structured JSON arrays, field names like `"orderId"`, `"status"`, and `"amount"` MUST repeat across objects. Aggressive `repeat_penalty` forces the model to invent synonyms (`"order_id"`, `"orderCode"`) and break schema parsing!

### 1.6 GGUF Quantization Formats

**GGUF** is `llama.cpp`'s single-file format bundling tensor weights, tokenizer vocabulary, chat template, and architecture metadata.

| Format | Approx Bits / Weight | 4B Model Disk/RAM Size | Quality vs FP16 | When to Use |
| :--- | :---: | :---: | :---: | :--- |
| **`FP16`** | `16.0` | ~8.0 GB | 100% baseline | GPU servers, fine-tuning, accuracy baseline |
| **`Q8_0`** | `8.5` | ~4.3 GB | ~99.5% (near lossless) | 24–32 GB RAM laptops, strict JSON extraction |
| **`Q4_K_M`** | `~4.8–5.0` | ~2.5 GB | ~96–98% (sweet spot) | **Default Ollama tag (`qwen3:4b`, `llama3.2:3b`) for 16 GB RAM CPU laptops** |

`Q4_K_M` means **4-bit K-quant (Medium)**: sensitive layers (attention output, feed-forward down projections, embeddings) keep higher precision (e.g., 5–6 bit) while bulk weights use 4-bit blocks with super-block scales.

### 1.7 When NOT to Obsess Over Local Model Micro-Tuning

Do **not** waste days tuning `top_k` from `40` to `35` when:
- Your tool descriptions are ambiguous or missing `-parameters` (fix schemas first).
- Your prompt dumps 6,000 tokens of raw JSON when Java could filter to 3 relevant rows (cut context first).
- The task needs frontier reasoning accuracy across 100k tokens (route selectively to a hosted model or deterministic Java workflow).

---

## 2. Internal Working — Deep Under the Hood

### 2.1 Exact Ollama `/api/chat` Response Metrics (Nanoseconds)

When `stream: false`, Ollama returns exact hardware timing in **nanoseconds** (not milliseconds!):

```json
{
  "model": "qwen3:4b",
  "created_at": "2026-12-31T17:02:11.421Z",
  "message": {
    "role": "assistant",
    "content": "{\"status\":\"OK\"}"
  },
  "done": true,
  "done_reason": "stop",
  "total_duration": 2945120000,
  "load_duration": 48120000,
  "prompt_eval_count": 118,
  "prompt_eval_duration": 910500000,
  "eval_count": 24,
  "eval_duration": 1962000000
}
```

How to convert accurately (avoiding divide-by-zero and floating-point drift):

- `prefillTokensPerSec = prompt_eval_count / (prompt_eval_duration / 1_000_000_000)` → `118 / 0.9105 = 129.60 tok/s`
- `decodeTokensPerSec = eval_count / (eval_duration / 1_000_000_000)` → `24 / 1.9620 = 12.23 tok/s`
- `loadMs = load_duration / 1_000_000` → `48.12 ms` (warm hit! Cold SSD load is typically `1,500–6,000 ms`)
- **Prefix caching effect:** On repeated requests sharing the exact same system prompt + tool schema prefix, `llama.cpp` reuses the cached KV state so `prompt_eval_duration` drops dramatically on request #2+.

### 2.2 How Spring AI `1.1.8` Maps Options to Ollama

When you build `OllamaChatOptions`:

```java
OllamaChatOptions.builder()
    .model("qwen3:4b")
    .temperature(0.0)
    .topP(1.0)
    .topK(1)
    .repeatPenalty(1.05)
    .seed(42)
    .numCtx(4096)
    .numPredict(256)
    .keepAlive("10m")
    .build();
```

Inside `OllamaChatModel`, Spring AI copies these into `OllamaApi.ChatRequest.options` (`Map<String, Object>`), translating camelCase Java fields (`topP`, `numCtx`, `numPredict`, `repeatPenalty`) to Ollama's snake_case JSON (`top_p`, `num_ctx`, `num_predict`, `repeat_penalty`). `keepAlive` sits at the **top level** of the JSON body, not inside `options`.

### 2.3 How LangChain4j `1.25.0-beta35` Maps Options to Ollama

`OllamaChatModel.builder()` maps builder methods directly onto Ollama's `/api/chat` payload:

```java
OllamaChatModel.builder()
    .baseUrl("http://localhost:11434")
    .modelName("qwen3:4b")
    .temperature(0.0)
    .topP(1.0)
    .topK(1)
    .repeatPenalty(1.05)
    .seed(42)
    .numCtx(4096)
    .numPredict(256)
    .timeout(Duration.ofSeconds(120))
    .build();
```

Internally, `OllamaChatModel` serializes those into `ChatOptions` snake_case keys inside `OllamaClient` (JDK/Spring HTTP client depending on classpath), and extracts `prompt_eval_count` / `eval_count` into LangChain4j's `TokenUsage` (`inputTokenCount()`, `outputTokenCount()`).

> [!TIP]
> Notice the subtle gap: `TokenUsage` in high-level frameworks hides `load_duration`, `prompt_eval_duration`, and `eval_duration`! That is why real performance engineering teams keep a tiny **Spring `RestClient` benchmark harness** talking directly to `/api/chat` for hardware profiling, capacity planning, and regression alerts.

---

## 3. Real-World Enterprise Examples

### Example 1 — Capacity Planning for an Internal On-Prem Helpdesk
- **Problem:** Platform team wants to run `qwen3:4b` on a 32 GB RAM VM handling 8 concurrent support agents with `num_ctx = 8192`.
- **Deterministic Java Calculation:** Weight RAM (~2.5 GiB) + KV cache **per slot** (`144 KiB × 8,192 = 1.125 GiB × 8 slots = 9.0 GiB`) + compute buffers (~1 GiB) = **~12.5 GiB** (fits easily). Had they blindly configured `num_ctx = 65536` × 8 slots, KV cache alone would hit **72 GiB** and OOM-kill the container!
- **LLM Role:** Answers ticket drafting requests inside capped `num_ctx` and `num_predict`.
- **Human Gate:** SRE approves any `OLLAMA_NUM_PARALLEL` or `num_ctx` increase after running the Day 2 benchmark suite.

### Example 2 — Token-Budgeted Financial Document Summarizer
- **Problem:** B2B invoicing engine feeds multi-page invoice JSON into a local model for anomaly narration.
- **Deterministic Java:** Estimates tokens via `TokenEstimator` (applying a stricter `2.6 chars/token` factor for JSON + 25% safety margin). If estimated tokens exceed `num_ctx - reservedOutputTokens - overhead`, Java deterministically aggregates/truncates line items *before* calling Ollama — never letting `llama.cpp` silently drop the system prompt from the front of the window!
- **LLM Role:** Summarizes only the top anomalous invoice lines.
- **Human Gate:** Finance analyst verifies variance totals (calculated strictly in `BigDecimal`).

### Example 3 — Model Upgrade Regression Gate in CI/CD
- **Problem:** Upgrading from `llama3.2:3b` to `qwen3:4b` (or switching quantization from `Q4_K_M` to `Q8_0`).
- **Deterministic Java:** Benchmark runner executes 20 fixed prompts with `temperature = 0.0`, `seed = 42`, asserts `decodeTokensPerSec >= floor` and `promptTokens <= budget`, and logs cold vs warm `loadMs`.
- **Human Gate:** Tech lead reviews latency vs accuracy report before changing `OLLAMA_MODEL` in production.

---

## 4. Architecture

### 4.1 Token Budgeting, KV Cache Planning & Benchmark Flow

```mermaid
flowchart LR
    Input["Prompt + Tool Schemas"] --> Est["TokenEstimator (Pure Java)"]
    Config["ModelSpec (layers, kvHeads, headDim)"] --> Kv["KvCacheCalculator (BigDecimal)"]
    Est --> Gate{"Estimated <= 75% num_ctx?"}
    Gate -- "No" --> Trim["Reject or Trim Context in Java"]
    Gate -- "Yes" --> Bench["OllamaBenchmarkClient (RestClient)"]
    Bench --> Ollama["Ollama /api/chat (stream: false)"]
    Ollama --> Metrics["BenchmarkResult (loadMs, prefill tok/s, decode tok/s)"]
    Metrics --> Report["Side-by-Side Model Report"]
    Kv --> Report
```

### 4.2 Prefill vs Decode Execution Timeline

```mermaid
sequenceDiagram
    actor Dev as Developer / Benchmark
    participant RC as RestClient / Spring AI / LC4j
    participant Ol as Ollama Daemon (llama.cpp)
    participant RAM as System RAM (Weights + KV Cache)

    Dev->>RC: POST /api/chat (model, options, messages)
    RC->>Ol: HTTP JSON request
    Ol->>RAM: Load GGUF weights if cold (load_duration ns)
    Note over Ol,RAM: Prefill Phase (compute-bound, parallel)
    Ol->>RAM: Process prompt tokens, populate K/V tensors (prompt_eval_duration ns)
    Note over Ol,RAM: Decode Phase (memory-bandwidth-bound, sequential)
    Ol-->>RAM: Generate token 1..N reading weights + KV cache (eval_duration ns)
    Ol-->>RC: JSON reply + exact nanosecond counts
    RC-->>Dev: Computed prefill tok/s, decode tok/s, warm/cold status
```

### 4.3 Package Layout (Single Isolated Demo per Framework)

```text
day02-llm-internals/
├── pom.xml                                        # Shared Spring Boot 3.5.16 + Spring AI 1.1.8 (keep LC4j in separate module!)
└── src/
    ├── main/
    │   ├── java/com/example/agentic/day02/
    │   │   ├── Day02Application.java
    │   │   ├── model/ModelSpec.java               # Verified architecture constants
    │   │   ├── model/KvCacheEstimate.java         # Exact bytes/KiB/MiB/GiB breakdown
    │   │   ├── model/TokenBudgetEstimate.java     # Safe budget check record
    │   │   ├── model/BenchmarkResult.java         # Nanosecond -> tok/s report
    │   │   ├── service/KvCacheCalculator.java     # Pure BigDecimal math
    │   │   ├── service/TokenEstimator.java        # Heuristic prose/JSON/code estimator
    │   │   ├── service/OllamaBenchmarkClient.java # RestClient calling /api/chat
    │   │   ├── service/SpringAiSamplingService.java # OllamaChatOptions sampling presets
    │   │   └── web/DiagnosticsController.java     # REST endpoints for KV math & benchmarks
    │   └── resources/application.yml
    └── test/java/com/example/agentic/day02/
        ├── KvCacheCalculatorTest.java             # Offline exact math verification
        ├── TokenEstimatorTest.java                # Offline prose/JSON/budget guard tests
        └── OllamaBenchmarkClientTest.java         # Offline MockRestServiceServer test

day02-langchain4j-sampling/                        # Separate Maven module — never mix starters!
├── pom.xml                                        # LangChain4j 1.25.0-beta35 + Boot 3.5.16
└── src/main/java/com/example/agentic/day02/lc4j/
    └── LangChain4jSamplingConfig.java             # OllamaChatModel deterministic vs balanced presets
```

---

## 5. Complete Runnable Code

### 5.1 `day02-llm-internals/pom.xml`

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

    <groupId>com.example.agentic</groupId>
    <artifactId>day02-llm-internals</artifactId>
    <version>1.0.0</version>

    <properties>
        <java.version>17</java.version>
        <spring-ai.version>1.1.8</spring-ai.version>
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

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-starter-model-ollama</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
            </plugin>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-compiler-plugin</artifactId>
                <configuration>
                    <parameters>true</parameters>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

### 5.2 `src/main/resources/application.yml`

```yaml
server:
  port: 8083

spring:
  application:
    name: day02-llm-internals
  ai:
    ollama:
      base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
      chat:
        options:
          model: ${OLLAMA_MODEL:qwen3:4b}
          num-ctx: 4096
          temperature: 0.0
          keep-alive: 10m

app:
  ollama:
    base-url: ${OLLAMA_BASE_URL:http://localhost:11434}
    default-models:
      - qwen3:4b
      - llama3.2:3b
```

### 5.3 Application Entry Point & Domain Records

```java
package com.example.agentic.day02;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Day02Application {
    public static void main(String[] args) {
        SpringApplication.run(Day02Application.class, args);
    }
}
```

```java
package com.example.agentic.day02.model;

import java.math.BigDecimal;

public record ModelSpec(
        String modelTag,
        int numHiddenLayers,
        int numAttentionHeads,
        int numKeyValueHeads,
        int headDim,
        BigDecimal q4KmWeightsGiB,
        BigDecimal q80WeightsGiB,
        BigDecimal fp16WeightsGiB
) {
    public static final ModelSpec QWEN3_4B = new ModelSpec(
            "qwen3:4b",
            36,
            32,
            8,
            128,
            new BigDecimal("2.50"),
            new BigDecimal("4.30"),
            new BigDecimal("8.00")
    );

    public static final ModelSpec LLAMA_3_2_3B = new ModelSpec(
            "llama3.2:3b",
            28,
            24,
            8,
            128,
            new BigDecimal("2.02"),
            new BigDecimal("3.42"),
            new BigDecimal("6.43")
    );
}
```

```java
package com.example.agentic.day02.model;

import java.math.BigDecimal;

public record KvCacheEstimate(
        String modelTag,
        int numCtx,
        int concurrentSlots,
        int kvCacheBytesPerElement,
        long bytesPerToken,
        long totalKvBytes,
        BigDecimal kibPerToken,
        BigDecimal totalKvMiB,
        BigDecimal totalKvGiB,
        BigDecimal estimatedTotalRamGiB
) {}
```

```java
package com.example.agentic.day02.model;

public record TokenBudgetEstimate(
        int proseChars,
        int jsonChars,
        int codeChars,
        int messageCount,
        int estimatedRawTokens,
        int safetyBufferTokens,
        int estimatedTotalTokens,
        int numCtx,
        int reservedOutputTokens,
        boolean fitsWithinBudget
) {}
```

```java
package com.example.agentic.day02.model;

import java.math.BigDecimal;

public record BenchmarkResult(
        String model,
        int numCtx,
        double temperature,
        long totalDurationMs,
        long loadDurationMs,
        int promptEvalCount,
        long promptEvalDurationMs,
        BigDecimal prefillTokensPerSec,
        int evalCount,
        long evalDurationMs,
        BigDecimal decodeTokensPerSec,
        String doneReason,
        boolean coldLoad,
        String responsePreview
) {}
```

### 5.4 `KvCacheCalculator.java` & `TokenEstimator.java`

```java
package com.example.agentic.day02.service;

import com.example.agentic.day02.model.KvCacheEstimate;
import com.example.agentic.day02.model.ModelSpec;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Service
public class KvCacheCalculator {

    private static final BigDecimal BYTES_PER_KIB = new BigDecimal("1024");
    private static final BigDecimal BYTES_PER_MIB = new BigDecimal("1048576");
    private static final BigDecimal BYTES_PER_GIB = new BigDecimal("1073741824");
    private static final BigDecimal COMPUTE_SCRATCH_GIB = new BigDecimal("0.60");

    public KvCacheEstimate estimate(
            ModelSpec spec,
            int numCtx,
            int concurrentSlots,
            int kvCacheBytesPerElement,
            BigDecimal weightSizeGiB
    ) {
        if (numCtx <= 0 || concurrentSlots <= 0) {
            throw new IllegalArgumentException("numCtx and concurrentSlots must be positive");
        }
        if (kvCacheBytesPerElement != 1 && kvCacheBytesPerElement != 2 && kvCacheBytesPerElement != 4) {
            throw new IllegalArgumentException("kvCacheBytesPerElement must be 1 (Q8), 2 (FP16), or 4 (FP32)");
        }

        // Exact GQA KV formula: 2 (K and V) * layers * kv_heads * head_dim * bytes_per_element
        long bytesPerToken = Math.multiplyExact(
                2L * spec.numHiddenLayers(),
                Math.multiplyExact((long) spec.numKeyValueHeads() * spec.headDim(), kvCacheBytesPerElement)
        );
        long totalKvBytes = Math.multiplyExact(
                bytesPerToken,
                Math.multiplyExact((long) numCtx, concurrentSlots)
        );

        BigDecimal kibPerToken = BigDecimal.valueOf(bytesPerToken)
                .divide(BYTES_PER_KIB, 2, RoundingMode.HALF_UP);
        BigDecimal totalKvMiB = BigDecimal.valueOf(totalKvBytes)
                .divide(BYTES_PER_MIB, 2, RoundingMode.HALF_UP);
        BigDecimal totalKvGiB = BigDecimal.valueOf(totalKvBytes)
                .divide(BYTES_PER_GIB, 3, RoundingMode.HALF_UP);
        BigDecimal totalRamGiB = weightSizeGiB
                .add(totalKvGiB)
                .add(COMPUTE_SCRATCH_GIB)
                .setScale(2, RoundingMode.HALF_UP);

        return new KvCacheEstimate(
                spec.modelTag(),
                numCtx,
                concurrentSlots,
                kvCacheBytesPerElement,
                bytesPerToken,
                totalKvBytes,
                kibPerToken,
                totalKvMiB,
                totalKvGiB,
                totalRamGiB
        );
    }
}
```

```java
package com.example.agentic.day02.service;

import com.example.agentic.day02.model.TokenBudgetEstimate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Service
public class TokenEstimator {

    private static final BigDecimal CHARS_PER_PROSE_TOKEN = new BigDecimal("4.0");
    private static final BigDecimal CHARS_PER_JSON_TOKEN = new BigDecimal("2.6");
    private static final BigDecimal CHARS_PER_CODE_TOKEN = new BigDecimal("2.8");
    private static final int CHAT_TEMPLATE_OVERHEAD_PER_MESSAGE = 6;
    private static final BigDecimal SAFETY_MARGIN_MULTIPLIER = new BigDecimal("0.25");

    public TokenBudgetEstimate estimateBudget(
            String proseText,
            String jsonSchemasOrPayloads,
            String codeOrIds,
            int messageCount,
            int numCtx,
            int reservedOutputTokens
    ) {
        int proseChars = safeLength(proseText);
        int jsonChars = safeLength(jsonSchemasOrPayloads);
        int codeChars = safeLength(codeOrIds);

        int proseTokens = ceilDiv(proseChars, CHARS_PER_PROSE_TOKEN);
        int jsonTokens = ceilDiv(jsonChars, CHARS_PER_JSON_TOKEN);
        int codeTokens = ceilDiv(codeChars, CHARS_PER_CODE_TOKEN);
        int templateTokens = Math.max(0, messageCount) * CHAT_TEMPLATE_OVERHEAD_PER_MESSAGE;

        int rawTokens = proseTokens + jsonTokens + codeTokens + templateTokens;
        int safetyBuffer = BigDecimal.valueOf(rawTokens)
                .multiply(SAFETY_MARGIN_MULTIPLIER)
                .setScale(0, RoundingMode.CEILING)
                .intValue();
        int totalEstimated = rawTokens + safetyBuffer;
        boolean fits = totalEstimated + Math.max(0, reservedOutputTokens) <= numCtx;

        return new TokenBudgetEstimate(
                proseChars,
                jsonChars,
                codeChars,
                messageCount,
                rawTokens,
                safetyBuffer,
                totalEstimated,
                numCtx,
                reservedOutputTokens,
                fits
        );
    }

    private int safeLength(String text) {
        return text == null ? 0 : text.length();
    }

    private int ceilDiv(int chars, BigDecimal charsPerToken) {
        if (chars == 0) {
            return 0;
        }
        return BigDecimal.valueOf(chars)
                .divide(charsPerToken, 0, RoundingMode.CEILING)
                .intValue();
    }
}
```

### 5.5 `OllamaBenchmarkClient.java` (Spring `RestClient`)

```java
package com.example.agentic.day02.service;

import com.example.agentic.day02.model.BenchmarkResult;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OllamaBenchmarkClient {

    private static final BigDecimal NANOS_PER_SECOND = new BigDecimal("1000000000");
    private static final long COLD_LOAD_THRESHOLD_MS = 500L;

    private final RestClient restClient;

    @Autowired
    public OllamaBenchmarkClient(
            RestClient.Builder restClientBuilder,
            @Value("${app.ollama.base-url:http://localhost:11434}") String baseUrl
    ) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    public BenchmarkResult runBenchmark(String model, String prompt, int numCtx, double temperature, int numPredict) {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("num_ctx", numCtx);
        options.put("temperature", temperature);
        options.put("num_predict", numPredict);
        options.put("seed", 42);

        OllamaChatRequest payload = new OllamaChatRequest(
                model,
                false,
                "10m",
                options,
                List.of(new OllamaMessage("user", prompt))
        );

        OllamaChatResponse response = restClient.post()
                .uri("/api/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(OllamaChatResponse.class);

        if (response == null) {
            throw new IllegalStateException("Empty response from Ollama /api/chat for model " + model);
        }
        return toBenchmarkResult(response, numCtx, temperature);
    }

    public BenchmarkResult toBenchmarkResult(OllamaChatResponse response, int numCtx, double temperature) {
        long totalMs = nanosToMillis(response.totalDuration());
        long loadMs = nanosToMillis(response.loadDuration());
        long promptEvalMs = nanosToMillis(response.promptEvalDuration());
        long evalMs = nanosToMillis(response.evalDuration());

        BigDecimal prefillTps = tokensPerSecond(response.promptEvalCount(), response.promptEvalDuration());
        BigDecimal decodeTps = tokensPerSecond(response.evalCount(), response.evalDuration());

        String content = response.message() != null && response.message().content() != null
                ? response.message().content().trim()
                : "";
        String preview = content.length() > 140 ? content.substring(0, 140) + "..." : content;

        return new BenchmarkResult(
                response.model(),
                numCtx,
                temperature,
                totalMs,
                loadMs,
                response.promptEvalCount(),
                promptEvalMs,
                prefillTps,
                response.evalCount(),
                evalMs,
                decodeTps,
                response.doneReason() != null ? response.doneReason() : "unknown",
                loadMs >= COLD_LOAD_THRESHOLD_MS,
                preview
        );
    }

    private long nanosToMillis(long nanos) {
        return nanos <= 0 ? 0L : nanos / 1_000_000L;
    }

    private BigDecimal tokensPerSecond(int tokenCount, long durationNanos) {
        if (tokenCount <= 0 || durationNanos <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal seconds = BigDecimal.valueOf(durationNanos)
                .divide(NANOS_PER_SECOND, 9, RoundingMode.HALF_UP);
        return BigDecimal.valueOf(tokenCount)
                .divide(seconds, 2, RoundingMode.HALF_UP);
    }

    public record OllamaChatRequest(
            String model,
            boolean stream,
            @JsonProperty("keep_alive") String keepAlive,
            Map<String, Object> options,
            List<OllamaMessage> messages
    ) {}

    public record OllamaMessage(String role, String content) {}

    public record OllamaChatResponse(
            String model,
            OllamaMessage message,
            boolean done,
            @JsonProperty("done_reason") String doneReason,
            @JsonProperty("total_duration") long totalDuration,
            @JsonProperty("load_duration") long loadDuration,
            @JsonProperty("prompt_eval_count") int promptEvalCount,
            @JsonProperty("prompt_eval_duration") long promptEvalDuration,
            @JsonProperty("eval_count") int evalCount,
            @JsonProperty("eval_duration") long evalDuration
    ) {}
}
```

### 5.6 `SpringAiSamplingService.java` & `DiagnosticsController.java`

```java
package com.example.agentic.day02.service;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.stereotype.Service;

@Service
public class SpringAiSamplingService {

    private final ChatClient chatClient;

    public SpringAiSamplingService(ChatClient.Builder chatClientBuilder) {
        this.chatClient = chatClientBuilder.build();
    }

    public String runWithPreset(String prompt, String model, String preset) {
        OllamaChatOptions options = buildOptions(model, preset);
        return chatClient.prompt()
                .options(options)
                .user(prompt)
                .call()
                .content();
    }

    public OllamaChatOptions buildOptions(String model, String preset) {
        return switch (preset.toLowerCase()) {
            case "deterministic" -> OllamaChatOptions.builder()
                    .model(model)
                    .temperature(0.0)
                    .topP(1.0)
                    .topK(1)
                    .repeatPenalty(1.05)
                    .seed(42)
                    .numCtx(4096)
                    .numPredict(256)
                    .keepAlive("10m")
                    .build();
            case "balanced" -> OllamaChatOptions.builder()
                    .model(model)
                    .temperature(0.6)
                    .topP(0.9)
                    .topK(40)
                    .repeatPenalty(1.1)
                    .numCtx(4096)
                    .numPredict(512)
                    .keepAlive("10m")
                    .build();
            default -> throw new IllegalArgumentException("Unknown preset: " + preset + " (use deterministic|balanced)");
        };
    }
}
```

```java
package com.example.agentic.day02.web;

import com.example.agentic.day02.model.BenchmarkResult;
import com.example.agentic.day02.model.KvCacheEstimate;
import com.example.agentic.day02.model.ModelSpec;
import com.example.agentic.day02.model.TokenBudgetEstimate;
import com.example.agentic.day02.service.KvCacheCalculator;
import com.example.agentic.day02.service.OllamaBenchmarkClient;
import com.example.agentic.day02.service.SpringAiSamplingService;
import com.example.agentic.day02.service.TokenEstimator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/day02")
public class DiagnosticsController {

    private final KvCacheCalculator kvCacheCalculator;
    private final TokenEstimator tokenEstimator;
    private final OllamaBenchmarkClient benchmarkClient;
    private final SpringAiSamplingService samplingService;

    public DiagnosticsController(
            KvCacheCalculator kvCacheCalculator,
            TokenEstimator tokenEstimator,
            OllamaBenchmarkClient benchmarkClient,
            SpringAiSamplingService samplingService
    ) {
        this.kvCacheCalculator = kvCacheCalculator;
        this.tokenEstimator = tokenEstimator;
        this.benchmarkClient = benchmarkClient;
        this.samplingService = samplingService;
    }

    @GetMapping("/kv-cache")
    public List<KvCacheEstimate> compareKvCache(
            @RequestParam(defaultValue = "4096") int numCtx,
            @RequestParam(defaultValue = "1") int slots,
            @RequestParam(defaultValue = "2") int kvBytesPerElement
    ) {
        return List.of(
                kvCacheCalculator.estimate(ModelSpec.QWEN3_4B, numCtx, slots, kvBytesPerElement, ModelSpec.QWEN3_4B.q4KmWeightsGiB()),
                kvCacheCalculator.estimate(ModelSpec.LLAMA_3_2_3B, numCtx, slots, kvBytesPerElement, ModelSpec.LLAMA_3_2_3B.q4KmWeightsGiB())
        );
    }

    @PostMapping("/tokens/estimate")
    public TokenBudgetEstimate estimateTokens(@RequestBody TokenEstimateRequest request) {
        return tokenEstimator.estimateBudget(
                request.proseText(),
                request.jsonText(),
                request.codeText(),
                request.messageCount(),
                request.numCtx(),
                request.reservedOutputTokens()
        );
    }

    @GetMapping("/benchmark")
    public List<BenchmarkResult> benchmarkModels(
            @RequestParam(defaultValue = "Explain BPE tokenization in two concise sentences.") String prompt,
            @RequestParam(defaultValue = "4096") int numCtx,
            @RequestParam(defaultValue = "0.0") double temperature,
            @RequestParam(defaultValue = "128") int numPredict
    ) {
        return List.of(
                benchmarkClient.runBenchmark("qwen3:4b", prompt, numCtx, temperature, numPredict),
                benchmarkClient.runBenchmark("llama3.2:3b", prompt, numCtx, temperature, numPredict)
        );
    }

    @GetMapping("/sample")
    public Map<String, String> sampleWithSpringAi(
            @RequestParam(defaultValue = "qwen3:4b") String model,
            @RequestParam(defaultValue = "deterministic") String preset,
            @RequestParam(defaultValue = "List 3 benefits of BigDecimal for currency.") String prompt
    ) {
        return Map.of(
                "model", model,
                "preset", preset,
                "output", samplingService.runWithPreset(prompt, model, preset)
        );
    }

    public record TokenEstimateRequest(
            String proseText,
            String jsonText,
            String codeText,
            int messageCount,
            int numCtx,
            int reservedOutputTokens
    ) {}
}
```

### 5.7 Isolated LangChain4j Module (`day02-langchain4j-sampling`)

```xml
<!-- Minimal dependency delta for day02-langchain4j-sampling/pom.xml (Boot parent 3.5.16) -->
<dependency>
    <groupId>dev.langchain4j</groupId>
    <artifactId>langchain4j-spring-boot-starter</artifactId>
    <version>1.25.0-beta35</version>
</dependency>
<dependency>
    <groupId>dev.langchain4j</groupId>
    <artifactId>langchain4j-ollama-spring-boot-starter</artifactId>
    <version>1.25.0-beta35</version>
</dependency>
```

```java
package com.example.agentic.day02.lc4j;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class LangChain4jSamplingConfig {

    @Bean("deterministicChatModel")
    public ChatModel deterministicChatModel(
            @Value("${OLLAMA_BASE_URL:http://localhost:11434}") String baseUrl,
            @Value("${OLLAMA_MODEL:qwen3:4b}") String modelName
    ) {
        return OllamaChatModel.builder()
                .baseUrl(baseUrl)
                .modelName(modelName)
                .temperature(0.0)
                .topP(1.0)
                .topK(1)
                .repeatPenalty(1.05)
                .seed(42)
                .numCtx(4096)
                .numPredict(256)
                .timeout(Duration.ofSeconds(120))
                .build();
    }

    @Bean("balancedChatModel")
    public ChatModel balancedChatModel(
            @Value("${OLLAMA_BASE_URL:http://localhost:11434}") String baseUrl,
            @Value("${OLLAMA_MODEL:llama3.2:3b}") String modelName
    ) {
        return OllamaChatModel.builder()
                .baseUrl(baseUrl)
                .modelName(modelName)
                .temperature(0.6)
                .topP(0.9)
                .topK(40)
                .repeatPenalty(1.1)
                .numCtx(4096)
                .numPredict(512)
                .timeout(Duration.ofSeconds(120))
                .build();
    }
}
```

### 5.8 Complete Offline JUnit 5 Tests

```java
package com.example.agentic.day02;

import com.example.agentic.day02.model.KvCacheEstimate;
import com.example.agentic.day02.model.ModelSpec;
import com.example.agentic.day02.service.KvCacheCalculator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KvCacheCalculatorTest {

    private final KvCacheCalculator calculator = new KvCacheCalculator();

    @Test
    void computesExactFp16KvCacheForQwen3_4BAt4096Ctx() {
        KvCacheEstimate estimate = calculator.estimate(
                ModelSpec.QWEN3_4B, 4096, 1, 2, ModelSpec.QWEN3_4B.q4KmWeightsGiB()
        );

        assertThat(estimate.bytesPerToken()).isEqualTo(147_456L);
        assertThat(estimate.kibPerToken()).isEqualByComparingTo("144.00");
        assertThat(estimate.totalKvMiB()).isEqualByComparingTo("576.00");
        assertThat(estimate.totalKvGiB()).isEqualByComparingTo("0.563");
        assertThat(estimate.estimatedTotalRamGiB()).isEqualByComparingTo("3.66");
    }

    @Test
    void computesExactFp16KvCacheForLlama32_3BAt32768Ctx() {
        KvCacheEstimate estimate = calculator.estimate(
                ModelSpec.LLAMA_3_2_3B, 32768, 1, 2, ModelSpec.LLAMA_3_2_3B.q4KmWeightsGiB()
        );

        assertThat(estimate.bytesPerToken()).isEqualTo(114_688L);
        assertThat(estimate.kibPerToken()).isEqualByComparingTo("112.00");
        assertThat(estimate.totalKvGiB()).isEqualByComparingTo("3.500");
    }

    @Test
    void halvesKvCacheWhenUsingQ8KvCache() {
        KvCacheEstimate fp16 = calculator.estimate(
                ModelSpec.QWEN3_4B, 8192, 4, 2, ModelSpec.QWEN3_4B.q4KmWeightsGiB()
        );
        KvCacheEstimate q8 = calculator.estimate(
                ModelSpec.QWEN3_4B, 8192, 4, 1, ModelSpec.QWEN3_4B.q4KmWeightsGiB()
        );

        assertThat(q8.totalKvBytes()).isEqualTo(fp16.totalKvBytes() / 2);
    }

    @Test
    void rejectsInvalidParameters() {
        assertThatThrownBy(() -> calculator.estimate(
                ModelSpec.QWEN3_4B, 0, 1, 2, new BigDecimal("2.50")
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calculator.estimate(
                ModelSpec.QWEN3_4B, 4096, 1, 3, new BigDecimal("2.50")
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
```

```java
package com.example.agentic.day02;

import com.example.agentic.day02.model.TokenBudgetEstimate;
import com.example.agentic.day02.service.TokenEstimator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenEstimatorTest {

    private final TokenEstimator estimator = new TokenEstimator();

    @Test
    void weightsJsonDenserThanProseAndAddsSafetyMargin() {
        String prose = "a".repeat(260);
        String json = "{".repeat(260);

        TokenBudgetEstimate proseOnly = estimator.estimateBudget(prose, "", "", 2, 4096, 256);
        TokenBudgetEstimate jsonOnly = estimator.estimateBudget("", json, "", 2, 4096, 256);

        assertThat(jsonOnly.estimatedRawTokens()).isGreaterThan(proseOnly.estimatedRawTokens());
        assertThat(jsonOnly.safetyBufferTokens()).isPositive();
        assertThat(jsonOnly.fitsWithinBudget()).isTrue();
    }

    @Test
    void detectsContextOverflowBeforeCallingOllama() {
        String hugeJson = "{\"item\":\"ORD-1002\"}".repeat(800);

        TokenBudgetEstimate estimate = estimator.estimateBudget("Check these", hugeJson, "", 3, 4096, 512);

        assertThat(estimate.fitsWithinBudget()).isFalse();
    }
}
```

```java
package com.example.agentic.day02;

import com.example.agentic.day02.model.BenchmarkResult;
import com.example.agentic.day02.service.OllamaBenchmarkClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OllamaBenchmarkClientTest {

    @Test
    void parsesOllamaNanosecondMetricsIntoTokensPerSecond() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        String mockOllamaJson = """
                {
                  "model": "qwen3:4b",
                  "message": { "role": "assistant", "content": "BPE merges frequent byte pairs." },
                  "done": true,
                  "done_reason": "stop",
                  "total_duration": 2945000000,
                  "load_duration": 48000000,
                  "prompt_eval_count": 100,
                  "prompt_eval_duration": 500000000,
                  "eval_count": 20,
                  "eval_duration": 2000000000
                }
                """;

        server.expect(requestTo("http://localhost:11434/api/chat"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(mockOllamaJson, MediaType.APPLICATION_JSON));

        OllamaBenchmarkClient client = new OllamaBenchmarkClient(builder, "http://localhost:11434");
        BenchmarkResult result = client.runBenchmark("qwen3:4b", "Explain BPE.", 4096, 0.0, 64);

        server.verify();
        assertThat(result.loadDurationMs()).isEqualTo(48L);
        assertThat(result.coldLoad()).isFalse();
        assertThat(result.prefillTokensPerSec()).isEqualByComparingTo("200.00");
        assertThat(result.decodeTokensPerSec()).isEqualByComparingTo("10.00");
        assertThat(result.doneReason()).isEqualTo("stop");
    }
}
```

---

## 6. Running, Testing & Verifying on Windows

### Step 1 — Run Offline Unit Tests (No Ollama Required)

```powershell
cd "e:\Agentic AI Learning with code\30-day-course\code\day02-llm-internals"
mvn test
```

Expected: `Tests run: 7, Failures: 0, Errors: 0, Skipped: 0`.

### Step 2 — Ensure Both Models Are Pulled & Start the App

```powershell
ollama pull qwen3:4b
ollama pull llama3.2:3b
mvn spring-boot:run
```

### Step 3 — Verify Endpoints in PowerShell (`curl.exe`, NOT `curl` alias!)

```powershell
# 1. Exact KV cache comparison at 4096 ctx (FP16 KV, 1 slot)
curl.exe -s "http://localhost:8083/api/day02/kv-cache?numCtx=4096&slots=1&kvBytesPerElement=2"

# 2. Check KV cache impact at 32768 ctx with 4 concurrent slots!
curl.exe -s "http://localhost:8083/api/day02/kv-cache?numCtx=32768&slots=4&kvBytesPerElement=2"

# 3. Estimate token budget before sending JSON payload
curl.exe -s -X POST "http://localhost:8083/api/day02/tokens/estimate" `
  -H "Content-Type: application/json" `
  -d "{\"proseText\":\"Check order refund\",\"jsonText\":\"{\\\"orderId\\\":\\\"ORD-1002\\\"}\",\"codeText\":\"ORD-1002\",\"messageCount\":2,\"numCtx\":4096,\"reservedOutputTokens\":512}"

# 4. Run live benchmark (call TWICE to see cold load -> warm load drop!)
curl.exe -s "http://localhost:8083/api/day02/benchmark?numCtx=4096&temperature=0.0&numPredict=128"
```

### Expected Live Benchmark Pattern (Typical 16 GB RAM CPU Laptop)

| Model | Cold `loadDurationMs` | Warm `loadDurationMs` | Prefill (`tok/s`) | Decode (`tok/s`) | Note |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `llama3.2:3b` (`Q4_K_M`) | 1,200–4,000 ms | 20–120 ms | 60–220 tok/s | 10–22 tok/s | Faster, no `<think>` overhead |
| `qwen3:4b` (`Q4_K_M`) | 1,800–5,500 ms | 30–150 ms | 45–160 tok/s | 6–15 tok/s | Stronger tool/reasoning; watch `<think>` tokens |

### Troubleshooting Matrix

| Symptom | Root Cause | Fix |
| :--- | :--- | :--- |
| `model 'llama3.2:3b' not found` | Model not downloaded | Run `ollama pull llama3.2:3b` |
| `decodeTokensPerSec` drops below `1.0` | RAM paging / oversized `numCtx` | Drop `numCtx` to `4096`, close browser tabs, or set `OLLAMA_KV_CACHE_TYPE=q8_0` |
| `doneReason: "length"` in response | Hit `numPredict` ceiling mid-sentence | Raise `numPredict` or disable verbose reasoning |
| JSON keys mutated by model | `repeatPenalty` set too high | Reset `repeatPenalty` to `1.0–1.05` |

---

## 7. Interview Questions & Model Answers (11 Questions)

**Q1. Why does `"ORD-1002"` consume more than 1 token in BPE tokenizers?**  
BPE merges frequent corpus substrings. Rare alphanumeric IDs, hyphens, and digits split into separate subwords (typically `["ORD", "-", "100", "2"]`), so code, UUIDs, and JSON keys average ~2.5–3 chars/token rather than ~4 chars/token.

**Q2. Write down the exact KV cache formula and explain why GQA shrinks memory.**  
`2 (K + V) × num_hidden_layers × num_key_value_heads × head_dim × bytes_per_element × num_ctx × batch_size`. Grouped-Query Attention shares fewer KV heads across many Query heads (e.g., `qwen3:4b` uses `8` KV heads vs `32` Q heads), cutting KV cache RAM by **4×**.

**Q3. How much FP16 KV cache does `qwen3:4b` use at `num_ctx = 8,192` for 1 slot?**  
`2 × 36 × 8 × 128 × 2 = 147,456 bytes/token` (`144 KiB`). Multiplied by `8,192` tokens = `1,179,648 KiB = 1,152 MiB = 1.125 GiB`.

**Q4. Why is the decode phase memory-bandwidth-bound while prefill is compute-bound?**  
Prefill multiplies matrices across all prompt tokens in parallel (high arithmetic intensity). Decode generates **one** token at a time while still streaming all model weights from RAM/VRAM on every single step — so memory bandwidth (`GB/s ÷ weight GB`) caps max `tok/s`.

**Q5. What is the difference between `temperature = 0.0`, `top_p`, and `top_k`?**  
`temperature` scales logit sharpness (`0.0` picks argmax deterministically). `top_k` keeps the `K` highest-probability tokens. `top_p` (nucleus sampling) keeps the smallest token set summing to probability `p`. For deterministic JSON/tool calling, use `temperature = 0.0` (with fixed `seed` in evals).

**Q6. Why can high `repeat_penalty` silently break structured JSON extraction?**  
JSON requires repeating keys, quotes, braces, and enum values. High penalties (`> 1.2`) force the model to pick alternate tokens to avoid repetition, producing invalid JSON or renamed fields.

**Q7. What does `Q4_K_M` mean compared to `FP16` and `Q8_0`?**  
`FP16` stores weights in 16 bits (~8 GB for 4B). `Q8_0` uses ~8.5 bits/weight (~4.3 GB, near-lossless). `Q4_K_M` is a 4-bit mixed K-quant (~4.8–5 bits average, ~2.5 GB), keeping higher precision on sensitive layers while fitting comfortably in 16 GB RAM CPU laptops.

**Q8. Why does Ollama report `load_duration`, `prompt_eval_duration`, and `eval_duration` in nanoseconds, and why track `load_duration` separately?**  
Separating cold model load time (SSD → RAM) from prefill and decode prevents misdiagnosing occasional cold-start spikes as slow inference. Warm hits keep `load_duration` near tens of milliseconds thanks to `keep_alive`.

**Q9. What happens if your prompt silently exceeds `num_ctx`?**  
Ollama/`llama.cpp` truncates tokens from the start (sliding out your **system policy** or earliest instructions!). Proactive server-side token estimation with a 20–30% safety buffer prevents silent policy amnesia.

**Q10. When is Spring AI's `OllamaChatOptions` preferable to manual `RestClient` calls?**  
Use `OllamaChatOptions` for application code (portable `ChatClient`, advisors, tools, structured outputs). Keep a small `RestClient` harness strictly for low-level benchmarking and reading hardware nanosecond timings not exposed cleanly by high-level wrappers.

**Q11. Why does `OLLAMA_KV_CACHE_TYPE=q8_0` help concurrency on fixed RAM?**  
Halving KV precision from FP16 (2 bytes/element) to Q8 (1 byte/element) cuts KV cache RAM roughly in half per concurrent slot, doubling available context/slot capacity with minimal quality degradation on short-to-medium prompts.

---

## 8. Hands-On Assignments

### Assignment 1 — Foundation *(30 min)*: Add `OLLAMA_NUM_PARALLEL` OOM Guard
- **Task:** Add a `validateRamBudget(KvCacheEstimate estimate, BigDecimal hostRamGiB, BigDecimal jvmReserveGiB)` method to `KvCacheCalculator` returning a boolean warning when estimated RAM exceeds `80%` of usable memory (`hostRam - jvmReserve`).
- **Acceptance Criteria:** Unit test passes for `16 GiB` laptop with `qwen3:4b` at `num_ctx = 4096` (safe) and rejects `num_ctx = 32768, slots = 4` (unsafe).

### Assignment 2 — Core *(45 min)*: Multi-Prompt Quantization & Prefix-Cache Experiment
- **Task:** Extend `GET /api/day02/benchmark` to send a **large static 600-token system prompt** followed by 3 different short user questions. Log `promptEvalDurationMs` and `loadDurationMs` for run #1 vs run #2 vs run #3.
- **Acceptance Criteria:** Capture a 5-line Markdown table comparing `qwen3:4b` vs `llama3.2:3b` on your laptop showing `cold loadMs`, `warm loadMs`, `prefill tok/s`, and `decode tok/s`.

### Assignment 3 — Architect Stretch *(60 min)*: Exact `jtokkit` Tokenizer Port
- **Task:** Define a `TokenCounter` interface with two implementations: today's offline `HeuristicTokenEstimator` and an exact tokenizer check calling Ollama's `/api/chat` with `num_predict: 0` (to measure exact `prompt_eval_count` without paying decode cost!).
- **Acceptance Criteria:** Compare heuristic vs exact `prompt_eval_count` across 3 inputs (plain English, Java stack trace, JSON tool schema) and tune your safety margin so zero test cases underestimate.

### Self-Check Rubric
- [ ] I can compute `bytes/token` for any GQA Transformer given `layers`, `kvHeads`, and `headDim`.
- [ ] `mvn test` passes all 7 offline tests cleanly.
- [ ] I benchmarked `qwen3:4b` vs `llama3.2:3b` locally and observed cold vs warm `loadDurationMs`.
- [ ] I never tune `repeatPenalty` above `1.05` for strict JSON outputs.

---

## 9. Day 2 Cheat Sheet & What's Next

```text
KV Cache Formula:   2 (K,V) × layers × kv_heads × head_dim × bytes_per_elem × num_ctx × slots
qwen3:4b (FP16 KV): 144 KiB/token  |  4096 ctx = 576 MiB  |  32768 ctx = 4.50 GiB
llama3.2:3b (FP16): 112 KiB/token  |  4096 ctx = 448 MiB  |  32768 ctx = 3.50 GiB
Agent Sampling:     temp=0.0, top_p=1.0, top_k=1, repeat_penalty=1.05, seed=42, keep_alive=10m
Perf Bottlenecks:   Prefill = compute-bound (TTFT)  |  Decode = RAM-bandwidth-bound (tok/s)
```

**Coming up on Day 3:** *Structured Prompt Engineering & System Policies — Role Separation, Versioned `.st` Prompt Templates, Few-Shot Grounding, Delimiter Isolation Against Prompt Injection, and Offline Regression Tests.*
