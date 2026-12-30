# Agentic AI: 90-Day Hands-on Learning Course

## Beginner to Advanced | Java 17 + Spring Boot 3.x | Practical Enterprise Approach

**Duration:** 90 days | **Daily time:** 60–90 minutes  
**Primary language:** Java 17 with Spring Boot 3.x | **Supporting language:** Python only when an AI ecosystem experiment genuinely benefits from it.  
**Teaching style:** Simple English + Hinglish, practical backend engineering focus, zero omitted code.

> [!NOTE]
> This 90-day course lives cleanly under `90-day-course/` so the existing 40-day roadmap at the workspace root (`../README.md`) remains completely untouched. Every lesson in this folder strictly targets **Java 17 + Spring Boot 3.5.16 + Maven + Ollama (`qwen3:4b`)**.

---

## Course Outcome

By the end of Day 90, you will be able to design, build, test, secure, observe, and deploy **Agentic AI backend systems** using Java 17 and Spring Boot. You will understand LLMs, prompts, embeddings, RAG, tools, memory, agent loops, multi-agent orchestration, Kafka integration, approvals, evaluation, and production operations.

---

## Development Environment

| Component | Recommendation | Verified Course Version |
| :--- | :--- | :--- |
| **Java** | Java 17 | JDK 17 LTS |
| **Framework** | Spring Boot 3.x, compatible patch | `3.5.16` (final OSS patch of 3.5.x; plan 4.x upgrade for new prod apps post-EOL) |
| **Build** | Maven | Maven 3.9+ |
| **IDE** | IntelliJ IDEA or VS Code | Any current release |
| **Local LLM** | Ollama with a small instruct model | `qwen3:4b` (quantized for 16 GB RAM CPU laptops) |
| **HTTP** | Spring `RestClient` / `WebClient` | Managed by Spring Boot `3.5.16` |
| **Database** | H2 first, then PostgreSQL | Managed by Spring Boot `3.5.16` |
| **Cache** | Caffeine first, then Redis | Managed by Spring Boot `3.5.16` |
| **Vector search** | pgvector or supported vector DB | `com.pgvector:pgvector:0.1.6` |
| **Messaging** | Kafka | `spring-kafka` (managed by Spring Boot `3.5.16`) |
| **Resilience** | Resilience4j (Day 13+) | `io.github.resilience4j:resilience4j-spring-boot3:2.4.0` |
| **Document Parsing** | Apache Tika (Day 18+) | `org.apache.tika:tika-core:4.3.0` + `tika-parsers-standard-package:4.3.0` |
| **Spring AI (Days 36–40, 42)** | Spring AI 1.1.x (Boot 3.5 compatible) | `org.springframework.ai:spring-ai-bom:1.1.8` |
| **OpenAPI (Day 46+)** | Springdoc OpenAPI v2 (Boot 3.5) | `org.springdoc:springdoc-openapi-starter-webmvc-ui:2.10.3` |
| **Testing** | JUnit 5, Mockito, Spring Boot Test, Testcontainers | Managed by Spring Boot `3.5.16` |

> On a 16 GB RAM laptop without an NVIDIA GPU, start with a small quantized model (`qwen3:4b`). Larger models may be slow. Verify installed versions and model availability rather than assuming they are present.

### Windows Checks (Command Prompt)

```bat
java -version
mvn -version
ollama --version
ollama list
ollama pull qwen3:4b
ollama run qwen3:4b
curl http://localhost:11434/api/tags
```

If `ollama` is not recognized, verify installation and `PATH`, then reopen the terminal.

---

## Suggested Package Structure (Cumulative Project: `com.example.agentic`)

```text
com.example.agentic
├── AgenticApplication.java
├── api/
├── application/
├── domain/
├── infrastructure/
│   ├── ollama/
│   └── persistence/
└── config/
```

---

## Complete 90-Day Curriculum Index

### Part I — Foundations (Days 1–7)
- [Day 1 — AI, Generative AI, and Agentic AI](./part-01-foundations/day-01-ai-genai-and-agentic-ai.md)
- [Day 2 — LLM Internals: Tokens and Context](./part-01-foundations/day-02-llm-internals-tokens-and-context.md)
- [Day 3 — Prompt Engineering](./part-01-foundations/day-03-prompt-engineering.md)
- [Day 4 — Model Parameters and Selection](./part-01-foundations/day-04-model-parameters-and-selection.md)
- [Day 5 — Embeddings and Semantic Similarity](./part-01-foundations/day-05-embeddings-and-semantic-similarity.md)
- [Day 6 — AI Application Architecture](./part-01-foundations/day-06-ai-application-architecture.md)
- [Day 7 — Week 1 Mini-Project](./part-01-foundations/day-07-week-1-mini-project.md)

### Part II — Calling LLMs from Java (Days 8–21)
- [Day 8 — Call Ollama from Spring Boot](./part-02-calling-llms-from-java/day-08-call-ollama-from-spring-boot.md)
- [Day 9 — LLM Adapter and Provider Independence](./part-02-calling-llms-from-java/day-09-llm-adapter-and-provider-independence.md)
- [Day 10 — Conversation API and History](./part-02-calling-llms-from-java/day-10-conversation-api-and-history.md)
- [Day 11 — Structured Output](./part-02-calling-llms-from-java/day-11-structured-output.md)
- [Day 12 — Streaming](./part-02-calling-llms-from-java/day-12-streaming.md)
- [Day 13 — Resilience](./part-02-calling-llms-from-java/day-13-resilience.md)
- [Day 14 — Tools](./part-02-calling-llms-from-java/day-14-tools.md)
- [Day 15 — Tool Orchestration](./part-02-calling-llms-from-java/day-15-tool-orchestration.md)
- [Day 16 — Memory](./part-02-calling-llms-from-java/day-16-memory.md)
- [Day 17 — RAG Fundamentals](./part-02-calling-llms-from-java/day-17-rag-fundamentals.md)
- [Day 18 — Document Parsing and Chunking](./part-02-calling-llms-from-java/day-18-document-parsing-and-chunking.md)
- [Day 19 — Embedding and Vector Storage](./part-02-calling-llms-from-java/day-19-embedding-and-vector-storage.md)
- [Day 20 — Retrieval and Grounded Answers](./part-02-calling-llms-from-java/day-20-retrieval-and-grounded-answers.md)
- [Day 21 — RAG Mini-Project](./part-02-calling-llms-from-java/day-21-rag-mini-project.md)

### Part III — Agentic AI Core (Days 22–35)
- [Day 22 — Agent Concepts](./part-03-agentic-ai-core/day-22-agent-concepts.md)
- [Day 23 — Agent Execution Loop](./part-03-agentic-ai-core/day-23-agent-execution-loop.md)
- [Day 24 — Planning and Decomposition](./part-03-agentic-ai-core/day-24-planning-and-decomposition.md)
- [Day 25 — Tool Selection and Authorization](./part-03-agentic-ai-core/day-25-tool-selection-and-authorization.md)
- [Day 26 — State and Checkpoints](./part-03-agentic-ai-core/day-26-state-and-checkpoints.md)
- [Day 27 — Human-in-the-Loop](./part-03-agentic-ai-core/day-27-human-in-the-loop.md)
- [Day 28 — Agent Testing](./part-03-agentic-ai-core/day-28-agent-testing.md)
- [Day 29 — Evaluation](./part-03-agentic-ai-core/day-29-evaluation.md)
- [Day 30 — Guardrails and Prompt Injection](./part-03-agentic-ai-core/day-30-guardrails-and-prompt-injection.md)
- [Day 31 — Observability](./part-03-agentic-ai-core/day-31-observability.md)
- [Day 32 — Reliability Patterns](./part-03-agentic-ai-core/day-32-reliability-patterns.md)
- [Day 33 — Multi-Agent Systems](./part-03-agentic-ai-core/day-33-multi-agent-systems.md)
- [Day 34 — Agent Communication](./part-03-agentic-ai-core/day-34-agent-communication.md)
- [Day 35 — Agent Mini-Project](./part-03-agentic-ai-core/day-35-agent-mini-project.md)

### Part IV — Frameworks and Protocols (Days 36–45)
- [Day 36 — Spring AI Overview](./part-04-frameworks-and-protocols/day-36-spring-ai-overview.md)
- [Day 37 — Spring AI Chat Client](./part-04-frameworks-and-protocols/day-37-spring-ai-chat-client.md)
- [Day 38 — Spring AI Tools](./part-04-frameworks-and-protocols/day-38-spring-ai-tools.md)
- [Day 39 — Spring AI Memory / Advisors](./part-04-frameworks-and-protocols/day-39-spring-ai-memory-and-advisors.md)
- [Day 40 — Spring AI RAG](./part-04-frameworks-and-protocols/day-40-spring-ai-rag.md)
- [Day 41 — LangChain / LangGraph Concepts](./part-04-frameworks-and-protocols/day-41-langchain-langgraph-concepts.md)
- [Day 42 — Model Context Protocol (MCP)](./part-04-frameworks-and-protocols/day-42-model-context-protocol-mcp.md)
- [Day 43 — External API Tools](./part-04-frameworks-and-protocols/day-43-external-api-tools.md)
- [Day 44 — Research Agents](./part-04-frameworks-and-protocols/day-44-research-agents.md)
- [Day 45 — Framework Comparison](./part-04-frameworks-and-protocols/day-45-framework-comparison.md)

### Part V — Enterprise Backend Integration (Days 46–56)
- [Day 46 — AI Microservices](./part-05-enterprise-backend-integration/day-46-ai-microservices.md)
- [Day 47 — Database Design](./part-05-enterprise-backend-integration/day-47-database-design.md)
- [Day 48 — Redis Caching](./part-05-enterprise-backend-integration/day-48-redis-caching.md)
- [Day 49 — Kafka Ingestion](./part-05-enterprise-backend-integration/day-49-kafka-ingestion.md)
- [Day 50 — Async AI Jobs](./part-05-enterprise-backend-integration/day-50-async-ai-jobs.md)
- [Day 51 — Transactions and Consistency](./part-05-enterprise-backend-integration/day-51-transactions-and-consistency.md)
- [Day 52 — Authentication and Authorization](./part-05-enterprise-backend-integration/day-52-authentication-and-authorization.md)
- [Day 53 — Secrets and Sensitive Data](./part-05-enterprise-backend-integration/day-53-secrets-and-sensitive-data.md)
- [Day 54 — Performance](./part-05-enterprise-backend-integration/day-54-performance.md)
- [Day 55 — Cost and Resource Optimization](./part-05-enterprise-backend-integration/day-55-cost-and-resource-optimization.md)
- [Day 56 — Enterprise Project](./part-05-enterprise-backend-integration/day-56-enterprise-project.md)

### Part VI — Production Engineering (Days 57–66)
- [Day 57 — Deployment Architecture](./part-06-production-engineering/day-57-deployment-architecture.md)
- [Day 58 — Docker](./part-06-production-engineering/day-58-docker.md)
- [Day 59 — Kubernetes](./part-06-production-engineering/day-59-kubernetes.md)
- [Day 60 — CI/CD](./part-06-production-engineering/day-60-ci-cd.md)
- [Day 61 — Monitoring](./part-06-production-engineering/day-61-monitoring.md)
- [Day 62 — Evaluation in CI](./part-06-production-engineering/day-62-evaluation-in-ci.md)
- [Day 63 — Red Teaming](./part-06-production-engineering/day-63-red-teaming.md)
- [Day 64 — Privacy and Governance](./part-06-production-engineering/day-64-privacy-and-governance.md)
- [Day 65 — Disaster Recovery](./part-06-production-engineering/day-65-disaster-recovery.md)
- [Day 66 — Production Readiness Review](./part-06-production-engineering/day-66-production-readiness-review.md)

### Part VII — Advanced Agent Patterns (Days 67–80)
- [Day 67 — Multi-Agent Supervisor](./part-07-advanced-agent-patterns/day-67-multi-agent-supervisor.md)
- [Day 68 — Parallel Execution](./part-07-advanced-agent-patterns/day-68-parallel-execution.md)
- [Day 69 — DAG Planning](./part-07-advanced-agent-patterns/day-69-dag-planning.md)
- [Day 70 — Reflection and Critique](./part-07-advanced-agent-patterns/day-70-reflection-and-critique.md)
- [Day 71 — Long-Running Agents](./part-07-advanced-agent-patterns/day-71-long-running-agents.md)
- [Day 72 — Browser / Computer-Use Safety](./part-07-advanced-agent-patterns/day-72-browser-computer-use-safety.md)
- [Day 73 — Recommendation Agents](./part-07-advanced-agent-patterns/day-73-recommendation-agents.md)
- [Day 74 — Fintech / Business Workflow Agents](./part-07-advanced-agent-patterns/day-74-fintech-business-workflow-agents.md)
- [Day 75 — Advanced RAG](./part-07-advanced-agent-patterns/day-75-advanced-rag.md)
- [Day 76 — Graph Retrieval](./part-07-advanced-agent-patterns/day-76-graph-retrieval.md)
- [Day 77 — Multimodal Concepts](./part-07-advanced-agent-patterns/day-77-multimodal-concepts.md)
- [Day 78 — Advanced Evaluation](./part-07-advanced-agent-patterns/day-78-advanced-evaluation.md)
- [Day 79 — Architecture Interview](./part-07-advanced-agent-patterns/day-79-architecture-interview.md)
- [Day 80 — Advanced Integration](./part-07-advanced-agent-patterns/day-80-advanced-integration.md)

### Part VIII — Capstone Projects (Days 81–90)
- [Day 81 — Wholesale Billing Assistant: Design](./part-08-capstone-projects/day-81-wholesale-billing-assistant-design.md)
- [Day 82 — Billing APIs](./part-08-capstone-projects/day-82-billing-apis.md)
- [Day 83 — Add AI Assistant to Billing](./part-08-capstone-projects/day-83-add-ai-assistant-to-billing.md)
- [Day 84 — Billing Approvals and Messaging](./part-08-capstone-projects/day-84-billing-approvals-and-messaging.md)
- [Day 85 — Job-Search Agent: Design](./part-08-capstone-projects/day-85-job-search-agent-design.md)
- [Day 86 — Job Matching Pipeline](./part-08-capstone-projects/day-86-job-matching-pipeline.md)
- [Day 87 — Enterprise Document Agent](./part-08-capstone-projects/day-87-enterprise-document-agent.md)
- [Day 88 — Final Testing and Security](./part-08-capstone-projects/day-88-final-testing-and-security.md)
- [Day 89 — Deployment and Documentation](./part-08-capstone-projects/day-89-deployment-and-documentation.md)
- [Day 90 — Final Review and Interview](./part-08-capstone-projects/day-90-final-review-and-interview.md)

---

## Reusable Spring Boot Starter Reference

### Application Class
```java
package com.example.agentic;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AgenticApplication {
    public static void main(String[] args) {
        SpringApplication.run(AgenticApplication.class, args);
    }
}
```

### Base Maven Dependencies (`pom.xml`)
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

---

## Daily Study Routine

1. **10 min — Concept:** What it is and why it exists.
2. **10 min — Architecture:** Draw request flow and boundaries.
3. **30–45 min — Coding:** Implement the day's Java task.
4. **10 min — Testing:** Test success, invalid input, and failure.
5. **5–10 min — Notes:** Record learning and open questions.

### Definition of Done
- Code compiles and application starts.
- At least one success test and one failure/validation test exist.
- You can explain the architecture.
- Code is committed to Git.
- You have recorded one lesson learned and one open question.

---

## 12 Engineering Rules

1. LLM is not the source of truth for stock, invoice totals, payments, permissions, or balances.
2. Validate every model-generated argument as untrusted input.
3. Enforce authorization in backend services, never only in prompts.
4. Use idempotency keys for operations that create or modify business data.
5. Require human approval for high-impact or irreversible actions.
6. Bound loops, deadlines, token budgets, and tool-call counts.
7. Treat retrieved documents, web pages, and tool outputs as untrusted.
8. Never place secrets in prompts, source code, or logs.
9. Keep deterministic fallback behavior when the model is unavailable.
10. Evaluate with versioned datasets; do not rely only on demos.
11. Clearly separate prototype code from production-ready code.
12. Verify framework APIs and dependency coordinates against the exact versions selected.

---

## Official Documentation

- Spring Boot: https://docs.spring.io/spring-boot/
- Spring AI: https://docs.spring.io/spring-ai/reference/
- Spring Framework: https://docs.spring.io/spring-framework/reference/
- Ollama API: https://github.com/ollama/ollama/blob/main/docs/api.md
- Apache Kafka: https://kafka.apache.org/documentation/
- Testcontainers: https://testcontainers.com/guides/
- PostgreSQL: https://www.postgresql.org/docs/
- Redis: https://redis.io/docs/
- Model Context Protocol: https://modelcontextprotocol.io/

---

Start with **[Day 1 — AI, Generative AI, and Agentic AI](./part-01-foundations/day-01-ai-genai-and-agentic-ai.md)**.
