# 30-Day Agentic AI Course — Java 17, Spring Boot, Spring AI, LangChain4j & Ollama

> [!NOTE]
> This 30-day hands-on track lives under `30-day-course/` so the existing [`90-day-course/`](../90-day-course/README.md) and root [`README.md`](../README.md) stay completely untouched.

## Verified Tech Stack

| Layer | Technology | Course Version | Role |
| :--- | :--- | :--- | :--- |
| **Language** | Java | `17` LTS (runs on JDK 17 or 21) | Records, sealed types, strong typing, `BigDecimal` domain boundaries |
| **Runtime** | Spring Boot | `3.5.16` | DI container, auto-configuration, REST APIs, Actuator, testing |
| **Framework A** | Spring AI | `1.1.8` (`spring-ai-bom`) | Fluent `ChatClient`, `Advisor` chain, `@Tool`, `ToolCallingManager`, `BeanOutputConverter`, RAG, MCP |
| **Framework B** | LangChain4j | `1.25.0-beta35` (Spring Boot 3 starters) | Declarative `@AiService` proxies, `@Tool`/`@P`, `ChatModelListener`, loop guards, RAG, MCP |
| **Local LLM** | Ollama | Local daemon on `:11434` | Local GGUF inference via `llama.cpp` (`qwen3:4b` chat, `nomic-embed-text` embeddings) |
| **Build** | Maven | `3.9+` | Isolated modules so Spring AI and LangChain4j starters never clash |

## Runnable Milestone Code Modules

| Module | Port | What It Implements |
| :--- | :--- | :--- |
| [`code/day-01/`](./code/day-01/pom.xml) | `8081` / `8082` | Isolated dual-framework starter: Spring AI `1.1.8` (`ChatClient`, `AuditLoggingAdvisor`, manual loop) + LangChain4j (`@AiService`, `GuardedOrderAssistant`, `ChatModelListener`) |
| [`code/day-07/`](./code/day-07/pom.xml) | `8087` | Week 1 Mini-Project: Order Triage with `<think>` tag stripping, Jakarta validation + bounded repair loop, SSE streaming, post-LLM `BigDecimal` integrity verifier, deterministic fallback |
| [`code/day-14/`](./code/day-14/pom.xml) | `8084` | Week 2 Mini-Project: Policy-Grounded Hybrid RAG (chunker, SHA-256 dedup, cosine + lexical RRF, tenant/role ACL pre-filter, citation verifier, abstention, windowed memory) |
| [`code/day-21/`](./code/day-21/pom.xml) | `8089` | Week 3 Mini-Project: Refund Approval Agent (idempotency key with `409` mismatch check, Separation of Duties, `FINANCE_APPROVER` gate, `BigDecimal` ledger, SHA-256 hash-chained immutable audit) |
| [`code/day-30/`](./code/day-30/pom.xml) | `8080` | Week 4 Capstone: Hexagonal `AgentGatewayPort`, deterministic CI `EvaluationHarness`, multi-stage `Dockerfile`, and `docker-compose.yml` (`pgvector/pgvector:pg16` + `ollama` + `agent-app`) |

## Complete 30-Day Curriculum Index

### Week 1 — Foundations, Local LLMs & Dual-Framework Core (Days 1–7)
- [Day 1 — Agentic AI Foundations with Java 17, Spring Boot, Spring AI, LangChain4j & Ollama](./day-01-agentic-ai-foundations-spring-ai-langchain4j-ollama.md)
- [Day 2 — LLM Internals: Tokens, Context Windows, KV Cache, Temperature & Quantization](./day-02-llm-internals-tokens-context-kv-cache-quantization.md)
- [Day 3 — Structured Prompt Engineering & System Policies](./day-03-structured-prompt-engineering-and-system-policies.md)
- [Day 4 — Structured Output: Records, JSON Schema, Validation & Repair Loops](./day-04-structured-output-records-json-schema-validation-repair.md)
- [Day 5 — Streaming Responses (SSE / WebFlux) & Backpressure](./day-05-streaming-responses-sse-webflux-backpressure.md)
- [Day 6 — Tool Calling Deep Dive: Schema, Validation & Error Recovery](./day-06-tool-calling-deep-dive-schema-validation-recovery.md)
- [Day 7 — Week 1 Mini-Project: Dual-Framework Order Triage Service](./day-07-week-1-mini-project-dual-framework-order-triage.md)

### Week 2 — Memory, RAG & Retrieval Pipelines (Days 8–14)
- [Day 8 — Conversation Memory: Windowed, Token-Budgeted & JDBC/Redis Backed](./day-08-conversation-memory-windowed-token-budgeted-jdbc-redis.md)
- [Day 9 — Embeddings & Vector Similarity with Ollama](./day-09-embeddings-and-vector-similarity-ollama.md)
- [Day 10 — Document Ingestion & Chunking with Apache Tika](./day-10-document-ingestion-and-chunking-apache-tika.md)
- [Day 11 — Vector Stores with pgvector (Spring AI & LangChain4j)](./day-11-vector-stores-pgvector-spring-ai-langchain4j.md)
- [Day 12 — Grounded RAG: Citations, Thresholding & Hallucination Prevention](./day-12-grounded-rag-citations-thresholding-hallucination.md)
- [Day 13 — Hybrid Search, Reranking & Query Rewriting](./day-13-hybrid-search-reranking-and-query-rewriting.md)
- [Day 14 — Week 2 Mini-Project: Policy-Grounded Support Agent](./day-14-week-2-mini-project-policy-grounded-support-agent.md)

### Week 3 — True Agentic Workflows, Safety & Reliability (Days 15–21)
- [Day 15 — The ReAct Agent Loop, Planning & Task Decomposition](./day-15-react-agent-loop-planning-decomposition.md)
- [Day 16 — Explicit Loop Control, Budgets, Checkpoints & Resume](./day-16-explicit-loop-control-budgets-checkpoints-resume.md)
- [Day 17 — Human-in-the-Loop Approvals, Idempotency & Separation of Duties](./day-17-human-in-the-loop-approvals-idempotency-sod.md)
- [Day 18 — Guardrails, Prompt Injection Defense & Least Privilege](./day-18-guardrails-prompt-injection-least-privilege.md)
- [Day 19 — Resilience: Timeouts, Retries, Circuit Breakers & Model Fallback](./day-19-resilience-timeouts-retries-circuit-breakers-fallback.md)
- [Day 20 — Observability: Micrometer, OpenTelemetry & Tamper-Evident Audit](./day-20-observability-micrometer-opentelemetry-audit.md)
- [Day 21 — Week 3 Mini-Project: Guarded Refund Approval Agent](./day-21-week-3-mini-project-refund-approval-agent.md)

### Week 4 — Multi-Agent, MCP, Evaluation & Production (Days 22–30)
- [Day 22 — Model Context Protocol (MCP) Server & Client in Java](./day-22-model-context-protocol-mcp-server-client.md)
- [Day 23 — Multi-Agent Patterns: Supervisor, Router & Specialist Handoffs](./day-23-multi-agent-patterns-supervisor-router-handoffs.md)
- [Day 24 — Parallel Tool Execution, Virtual Threads & DAG Orchestration](./day-24-parallel-tool-execution-virtual-threads-dag.md)
- [Day 25 — Reflection, Critique & Self-Correction Loops](./day-25-reflection-critique-self-correction-loops.md)
- [Day 26 — Deterministic Unit Testing & Mocked LLM Contract Tests](./day-26-deterministic-unit-testing-mocked-llm-contracts.md)
- [Day 27 — Agent Evaluation Frameworks, Faithfulness & Tool Accuracy](./day-27-agent-evaluation-frameworks-faithfulness-tool-accuracy.md)
- [Day 28 — Docker, Ollama Containers, Kubernetes & Sizing](./day-28-docker-ollama-containers-kubernetes-sizing.md)
- [Day 29 — Choosing Between Spring AI, LangChain4j & Custom Orchestrators](./day-29-spring-ai-vs-langchain4j-vs-custom-orchestrators.md)
- [Day 30 — Capstone Production Readiness & System-Design Interview](./day-30-capstone-production-readiness-and-system-design-interview.md)
