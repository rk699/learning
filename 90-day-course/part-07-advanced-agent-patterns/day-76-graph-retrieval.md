# Day 76 — Graph Retrieval (Multi-Hop Entity Relationships & Bounded Traversal)

| Attribute | Details |
| :--- | :--- |
| **Part** | Part VII — Advanced Agent Patterns |
| **Day** | Day 76 of 90 |
| **Duration** | 60–90 minutes |
| **Stack** | `Java 17 \| Spring Boot 3.5.16 \| Maven` |
| **Deliverable** | Domain knowledge graph (`Product`, `Supplier`, `Category`, `Invoice` nodes; `SUPPLIED_BY`, `IN_CATEGORY`, `CONTAINS_PRODUCT` edges), `EntityExtractor`, tenant-scoped `InMemoryGraphStore`, bounded BFS/DFS `RelationshipGraphService` with cycle guard and fan-out cap answering multi-hop queries |
| **Navigation** | [← Day 75 — Advanced RAG](./day-75-advanced-rag.md) · [Index](../README.md) · [Day 77 — Multimodal Concepts](./day-77-multimodal-concepts.md) |

---

## 1. Concept

### Simple English
Vector search excels at **semantic similarity** (*"Find documents about late delivery refunds"*). It struggles horribly at **multi-hop relational questions** scattered across normalized records:

> *"Which invoices contain products supplied by **AgroFresh** in category **Grains**?"*

No single product chunk contains the invoice ID, the supplier name, *and* the category together. Answering that question requires **hopping along typed relationships**:

```text
Invoice --CONTAINS_PRODUCT--> Product --SUPPLIED_BY--> Supplier (AgroFresh)
                                 |
                                 +--IN_CATEGORY--> Category (Grains)
```

**Graph retrieval** represents domain entities as **nodes** (`Product`, `Supplier`, `Category`, `Invoice`) and relationships as **typed directed edges** (`SUPPLIED_BY`, `IN_CATEGORY`, `CONTAINS_PRODUCT`). Using **bounded Breadth-First Search (BFS)** or **Depth-First Search (DFS)** with strict hop limits and cycle guards, the backend fetches exact, auditable relationship paths and passes those grounded evidence chains to the LLM.

### Natural Hinglish
Socho ek wholesale store ka data: `INV-501` mein `Basmati Rice` hai, `Basmati Rice` ka supplier `AgroFresh` hai, aur uski category `Grains` hai. Agar tum plain vector search se puchho *"Kaunse invoices mein AgroFresh ke Grains products hain?"*, toh similarity search tukke marega kyunki relationship **3 alag records** mein toota hua hai!

Graph retrieval mein hum:
- **Entities ko nodes** banate hain (`Product`, `Supplier`, `Category`, `Invoice`).
- **Relations ko typed edges** banate hain (`SUPPLIED_BY`, `IN_CATEGORY`, `CONTAINS_PRODUCT`).
- **Bounded BFS/DFS traversal** chalate hain — **`maxDepth` + `visited` cycle guard + `maxVisitedNodes` budget** ke saath, taaki cyclic graph mein infinite loop ya super-node fan-out explosion kabhi na ho!

### When Graph Adds Value vs Plain Vector Search

| Question Pattern | Best Retrieval Strategy | Why |
| :--- | :--- | :--- |
| *"What is our return policy for damaged bags?"* | **Hybrid Vector + BM25** | Single-passage factual lookup; no multi-hop joins needed. |
| *"Which invoices contain products from Supplier X in Category Y?"* | **Graph Retrieval (or SQL JOIN)** | Requires exact multi-hop set intersection over typed entities. |
| *"Which suppliers affected delayed invoices AND what do their SLA PDFs say?"* | **Hybrid Graph + Vector RAG** | Graph finds exact affected suppliers/invoices; Vector RAG fetches matching SLA clauses! |

> [!TIP]
> **Pragmatic Backend Rule:** If your data already lives cleanly in normalized PostgreSQL tables with 2–3 predictable joins, **a parameterized SQL JOIN is faster and simpler than standing up Neo4j!** Introduce a dedicated graph store (Neo4j, Amazon Neptune, or recursive CTEs + Apache AGE) when traversal depths vary dynamically or schemas are heavily interconnected.

---

## 2. Internals (Under the Hood)

1. **Bidirectional Adjacency Lists:**
   - Edges are stored as directed facts (`Invoice -> CONTAINS_PRODUCT -> Product`, `Product -> SUPPLIED_BY -> Supplier`, `Product -> IN_CATEGORY -> Category`).
   - Querying *"invoices from Supplier X"* starts at `Supplier X` and walks **incoming** `SUPPLIED_BY` edges to find products, then **outgoing** `IN_CATEGORY` edges to verify `Category Y`, then **incoming** `CONTAINS_PRODUCT` edges to collect matching `Invoice` nodes!
   - `InMemoryGraphStore` indexes both `outgoing` and `incoming` adjacency lists per `tenantId` in `O(1)` lookup time.
2. **Three Hard Safety Bounds (Rule 6 — Prevent Runaway Traversal):**
   - **`maxDepth`:** Stops hopping once path edge count reaches the limit (default `3`, hard cap `5`).
   - **`visited` cycle guard:** Tracks visited nodes (in BFS) or active-path nodes (in DFS) so a cycle (`A -> B -> A`) never causes an infinite loop or `StackOverflowError`.
   - **`maxVisitedNodes`:** Protects against "super-nodes" (for example, a top-selling SKU appearing on 50,000 invoices) exploding memory and CPU.
3. **Deterministic Entity Extraction First:**
   - `EntityExtractor` resolves supplier names, category names, and invoice/product IDs against known tenant graph nodes (gazetteer matching) instead of blindly trusting LLM-invented entity names. In production, pair an LLM structured JSON extractor with strict canonical entity-linking against your DB.
4. **Explainable Evidence Paths:**
   - Every result returns the exact edge chain (`INV-501 --CONTAINS_PRODUCT--> SKU-RICE-01 --SUPPLIED_BY--> AgroFresh`), giving both users and automated evaluators 100% verifiable lineage.

---

## 3. Architecture & Request Flow

```mermaid
flowchart TD
    Q["Natural Language Query"] --> EE["EntityExtractor (Supplier, Category, SKU, Invoice)"]
    EE --> RGS["RelationshipGraphService"]
    RGS --> Store["InMemoryGraphStore (Tenant Adjacency Lists)"]
    Store --> BFS["Bounded BFS / DFS (maxDepth, cycle guard, maxVisited)"]
    BFS --> Filter["Intersect Supplier X AND Category Y Products"]
    Filter --> Inv["Collect Incoming CONTAINS_PRODUCT Invoices"]
    Inv --> Resp["GraphQueryResponse (Invoices + Evidence Paths)"]
```

### Entity-Relationship Schema (Wholesale Domain)

```mermaid
flowchart LR
    INV["Invoice (INV-501)"] -->|"CONTAINS_PRODUCT"| PROD["Product (SKU-RICE-01)"]
    PROD -->|"SUPPLIED_BY"| SUP["Supplier (AgroFresh)"]
    PROD -->|"IN_CATEGORY"| CAT["Category (Grains)"]
```

### Package Tree Diff (`com.example.agentic`)

```text
src/main/java/com/example/agentic/graph/         [NEW - Day 76]
├── domain/
│   ├── EdgeType.java
│   ├── ExtractedEntities.java
│   ├── GraphEdge.java
│   ├── GraphNode.java
│   ├── GraphPath.java
│   ├── GraphQueryRequest.java
│   ├── GraphQueryResponse.java
│   ├── GraphTraversalRequest.java
│   ├── MultiHopInvoiceResult.java
│   └── NodeType.java
├── application/
│   ├── EntityExtractor.java
│   ├── InMemoryGraphStore.java
│   └── RelationshipGraphService.java
└── api/
    └── GraphRetrievalController.java
src/test/java/com/example/agentic/graph/         [NEW - Day 76]
├── RelationshipGraphServiceTest.java
└── GraphRetrievalControllerTest.java
```

---

## 4. Dependencies & Configuration

### `pom.xml` Deltas

Uses only Spring Boot `3.5.16` managed starters (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-test`). No external graph database is required to run today's code.

### `src/main/resources/application.yml`

```yaml
agentic:
  graph:
    default-max-depth: 3
    hard-max-depth: 5
    max-visited-nodes: 200
```

---

## 5. Complete Runnable Java 17 + Spring Boot Code

### 5.1 Domain Enums & Records

```java
package com.example.agentic.graph.domain;

public enum NodeType {
    PRODUCT,
    SUPPLIER,
    CATEGORY,
    INVOICE
}
```

```java
package com.example.agentic.graph.domain;

public enum EdgeType {
    SUPPLIED_BY,
    IN_CATEGORY,
    CONTAINS_PRODUCT
}
```

```java
package com.example.agentic.graph.domain;

import java.util.Map;

public record GraphNode(
        String nodeId,
        String tenantId,
        NodeType type,
        String label,
        Map<String, String> properties
) {
    public GraphNode {
        properties = properties == null ? Map.of() : Map.copyOf(properties);
    }
}
```

```java
package com.example.agentic.graph.domain;

import java.util.Map;

public record GraphEdge(
        String edgeId,
        String tenantId,
        String fromNodeId,
        String toNodeId,
        EdgeType type,
        Map<String, String> properties
) {
    public GraphEdge {
        properties = properties == null ? Map.of() : Map.copyOf(properties);
    }
}
```

```java
package com.example.agentic.graph.domain;

import java.util.List;

public record GraphPath(
        List<String> nodeIds,
        List<String> edgeDescriptions
) {
    public GraphPath {
        nodeIds = List.copyOf(nodeIds);
        edgeDescriptions = List.copyOf(edgeDescriptions);
    }
}
```

```java
package com.example.agentic.graph.domain;

import java.util.List;

public record ExtractedEntities(
        List<String> supplierIds,
        List<String> categoryIds,
        List<String> productIds,
        List<String> invoiceIds
) {
}
```

```java
package com.example.agentic.graph.domain;

import java.util.List;

public record MultiHopInvoiceResult(
        String invoiceId,
        String invoiceLabel,
        List<String> matchedProducts,
        List<String> evidenceChain
) {
}
```

```java
package com.example.agentic.graph.domain;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record GraphQueryRequest(
        @NotBlank @Size(max = 400) String question,
        @Min(1) @Max(5) Integer maxDepth
) {
    public int resolvedMaxDepth() {
        return maxDepth == null ? 3 : maxDepth;
    }
}
```

```java
package com.example.agentic.graph.domain;

import java.util.List;

public record GraphQueryResponse(
        String question,
        ExtractedEntities extractedEntities,
        int maxDepthUsed,
        int visitedNodeCount,
        String answer,
        List<MultiHopInvoiceResult> invoices
) {
}
```

```java
package com.example.agentic.graph.domain;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record GraphTraversalRequest(
        @NotBlank String startNodeId,
        @Min(1) @Max(5) int maxDepth,
        @Min(1) @Max(500) int maxVisitedNodes
) {
}
```

### 5.2 `InMemoryGraphStore.java`

```java
package com.example.agentic.graph.application;

import com.example.agentic.graph.domain.EdgeType;
import com.example.agentic.graph.domain.GraphEdge;
import com.example.agentic.graph.domain.GraphNode;
import com.example.agentic.graph.domain.NodeType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class InMemoryGraphStore {

    private final Map<String, Map<String, GraphNode>> nodesByTenant = new ConcurrentHashMap<>();
    private final Map<String, Map<String, List<GraphEdge>>> outgoingByTenant = new ConcurrentHashMap<>();
    private final Map<String, Map<String, List<GraphEdge>>> incomingByTenant = new ConcurrentHashMap<>();

    public InMemoryGraphStore() {
        seedWholesaleGraph();
    }

    public void addNode(GraphNode node) {
        nodesByTenant
                .computeIfAbsent(node.tenantId(), t -> new ConcurrentHashMap<>())
                .put(node.nodeId(), node);
    }

    public void addEdge(GraphEdge edge) {
        outgoingByTenant
                .computeIfAbsent(edge.tenantId(), t -> new ConcurrentHashMap<>())
                .computeIfAbsent(edge.fromNodeId(), k -> new ArrayList<>())
                .add(edge);
        incomingByTenant
                .computeIfAbsent(edge.tenantId(), t -> new ConcurrentHashMap<>())
                .computeIfAbsent(edge.toNodeId(), k -> new ArrayList<>())
                .add(edge);
    }

    public Optional<GraphNode> findNode(String tenantId, String nodeId) {
        return Optional.ofNullable(nodesByTenant.getOrDefault(tenantId, Map.of()).get(nodeId));
    }

    public List<GraphNode> findNodesByType(String tenantId, NodeType type) {
        return nodesByTenant.getOrDefault(tenantId, Map.of()).values().stream()
                .filter(n -> n.type() == type)
                .toList();
    }

    public List<GraphEdge> getOutgoing(String tenantId, String nodeId) {
        return List.copyOf(outgoingByTenant.getOrDefault(tenantId, Map.of()).getOrDefault(nodeId, List.of()));
    }

    public List<GraphEdge> getIncoming(String tenantId, String nodeId) {
        return List.copyOf(incomingByTenant.getOrDefault(tenantId, Map.of()).getOrDefault(nodeId, List.of()));
    }

    private void seedWholesaleGraph() {
        String t1 = "tenant-acme";
        addNode(new GraphNode("SUP-AGRO", t1, NodeType.SUPPLIER, "AgroFresh", Map.of("city", "Nashik")));
        addNode(new GraphNode("SUP-KISAN", t1, NodeType.SUPPLIER, "KisanFoods", Map.of("city", "Pune")));

        addNode(new GraphNode("CAT-GRAINS", t1, NodeType.CATEGORY, "Grains", Map.of()));
        addNode(new GraphNode("CAT-SPICES", t1, NodeType.CATEGORY, "Spices", Map.of()));

        addNode(new GraphNode("PRD-RICE-01", t1, NodeType.PRODUCT, "Basmati Rice 25kg", Map.of("sku", "SKU-RICE-25KG")));
        addNode(new GraphNode("PRD-CHILI-01", t1, NodeType.PRODUCT, "Red Chili Powder 5kg", Map.of("sku", "SKU-CHILI-5KG")));
        addNode(new GraphNode("PRD-WHEAT-01", t1, NodeType.PRODUCT, "Whole Wheat 50kg", Map.of("sku", "SKU-WHEAT-50KG")));

        addNode(new GraphNode("INV-501", t1, NodeType.INVOICE, "Invoice INV-501", Map.of("total", "24500.00")));
        addNode(new GraphNode("INV-502", t1, NodeType.INVOICE, "Invoice INV-502", Map.of("total", "8900.00")));
        addNode(new GraphNode("INV-503", t1, NodeType.INVOICE, "Invoice INV-503", Map.of("total", "15200.00")));

        addEdge(new GraphEdge("E1", t1, "PRD-RICE-01", "SUP-AGRO", EdgeType.SUPPLIED_BY, Map.of()));
        addEdge(new GraphEdge("E2", t1, "PRD-RICE-01", "CAT-GRAINS", EdgeType.IN_CATEGORY, Map.of()));
        addEdge(new GraphEdge("E3", t1, "PRD-CHILI-01", "SUP-AGRO", EdgeType.SUPPLIED_BY, Map.of()));
        addEdge(new GraphEdge("E4", t1, "PRD-CHILI-01", "CAT-SPICES", EdgeType.IN_CATEGORY, Map.of()));
        addEdge(new GraphEdge("E5", t1, "PRD-WHEAT-01", "SUP-KISAN", EdgeType.SUPPLIED_BY, Map.of()));
        addEdge(new GraphEdge("E6", t1, "PRD-WHEAT-01", "CAT-GRAINS", EdgeType.IN_CATEGORY, Map.of()));

        addEdge(new GraphEdge("E7", t1, "INV-501", "PRD-RICE-01", EdgeType.CONTAINS_PRODUCT, Map.of("qty", "10")));
        addEdge(new GraphEdge("E8", t1, "INV-502", "PRD-CHILI-01", EdgeType.CONTAINS_PRODUCT, Map.of("qty", "6")));
        addEdge(new GraphEdge("E9", t1, "INV-503", "PRD-WHEAT-01", EdgeType.CONTAINS_PRODUCT, Map.of("qty", "8")));
        addEdge(new GraphEdge("E10", t1, "INV-503", "PRD-RICE-01", EdgeType.CONTAINS_PRODUCT, Map.of("qty", "2")));

        String t2 = "tenant-beta";
        addNode(new GraphNode("SUP-AGRO", t2, NodeType.SUPPLIER, "AgroFresh", Map.of("city", "Surat")));
        addNode(new GraphNode("CAT-GRAINS", t2, NodeType.CATEGORY, "Grains", Map.of()));
        addNode(new GraphNode("PRD-BETA-1", t2, NodeType.PRODUCT, "Millet 10kg", Map.of()));
        addNode(new GraphNode("INV-900", t2, NodeType.INVOICE, "Invoice INV-900", Map.of("total", "3200.00")));
        addEdge(new GraphEdge("EB1", t2, "PRD-BETA-1", "SUP-AGRO", EdgeType.SUPPLIED_BY, Map.of()));
        addEdge(new GraphEdge("EB2", t2, "PRD-BETA-1", "CAT-GRAINS", EdgeType.IN_CATEGORY, Map.of()));
        addEdge(new GraphEdge("EB3", t2, "INV-900", "PRD-BETA-1", EdgeType.CONTAINS_PRODUCT, Map.of("qty", "4")));
    }
}
```

### 5.3 `EntityExtractor.java`

```java
package com.example.agentic.graph.application;

import com.example.agentic.graph.domain.ExtractedEntities;
import com.example.agentic.graph.domain.GraphNode;
import com.example.agentic.graph.domain.NodeType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic gazetteer entity linker over known tenant graph nodes.
 * Production enhancement: extract candidate spans with an LLM structured JSON call,
 * then canonically link/validate them against this tenant registry.
 */
@Component
public class EntityExtractor {

    private final InMemoryGraphStore graphStore;

    public EntityExtractor(InMemoryGraphStore graphStore) {
        this.graphStore = graphStore;
    }

    public ExtractedEntities extract(String tenantId, String question) {
        String lower = question == null ? "" : question.toLowerCase(Locale.ROOT);
        return new ExtractedEntities(
                matchNodes(tenantId, NodeType.SUPPLIER, lower),
                matchNodes(tenantId, NodeType.CATEGORY, lower),
                matchNodes(tenantId, NodeType.PRODUCT, lower),
                matchNodes(tenantId, NodeType.INVOICE, lower)
        );
    }

    private List<String> matchNodes(String tenantId, NodeType type, String lowerQuestion) {
        List<String> matched = new ArrayList<>();
        for (GraphNode node : graphStore.findNodesByType(tenantId, type)) {
            String labelLower = node.label().toLowerCase(Locale.ROOT);
            String idLower = node.nodeId().toLowerCase(Locale.ROOT);
            if (lowerQuestion.contains(labelLower) || lowerQuestion.contains(idLower)) {
                matched.add(node.nodeId());
            }
        }
        return List.copyOf(matched);
    }
}
```

### 5.4 `RelationshipGraphService.java` (Bounded BFS, Bounded DFS & Multi-Hop Query)

```java
package com.example.agentic.graph.application;

import com.example.agentic.graph.domain.EdgeType;
import com.example.agentic.graph.domain.ExtractedEntities;
import com.example.agentic.graph.domain.GraphEdge;
import com.example.agentic.graph.domain.GraphNode;
import com.example.agentic.graph.domain.GraphPath;
import com.example.agentic.graph.domain.GraphQueryRequest;
import com.example.agentic.graph.domain.GraphQueryResponse;
import com.example.agentic.graph.domain.MultiHopInvoiceResult;
import com.example.agentic.graph.domain.NodeType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class RelationshipGraphService {

    private final InMemoryGraphStore graphStore;
    private final EntityExtractor entityExtractor;
    private final int hardMaxDepth;
    private final int defaultMaxVisitedNodes;

    public RelationshipGraphService(
            InMemoryGraphStore graphStore,
            EntityExtractor entityExtractor,
            @Value("${agentic.graph.hard-max-depth:5}") int hardMaxDepth,
            @Value("${agentic.graph.max-visited-nodes:200}") int defaultMaxVisitedNodes
    ) {
        this.graphStore = graphStore;
        this.entityExtractor = entityExtractor;
        this.hardMaxDepth = hardMaxDepth;
        this.defaultMaxVisitedNodes = defaultMaxVisitedNodes;
    }

    public List<GraphPath> boundedBfsTraversal(
            String tenantId,
            String startNodeId,
            int requestedDepth,
            int requestedMaxVisited
    ) {
        int maxDepth = Math.max(1, Math.min(requestedDepth, hardMaxDepth));
        int maxVisited = Math.max(1, Math.min(requestedMaxVisited, defaultMaxVisitedNodes));

        if (graphStore.findNode(tenantId, startNodeId).isEmpty()) {
            return List.of();
        }

        List<GraphPath> discovered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Deque<TraversalState> queue = new ArrayDeque<>();

        visited.add(startNodeId);
        queue.add(new TraversalState(startNodeId, List.of(startNodeId), List.of(), 0));

        while (!queue.isEmpty()) {
            TraversalState current = queue.poll();
            if (current.depth() > 0) {
                discovered.add(new GraphPath(current.nodeIds(), current.edgeDescriptions()));
            }
            if (current.depth() >= maxDepth || visited.size() >= maxVisited) {
                continue;
            }
            for (Neighbor neighbor : getAllNeighbors(tenantId, current.nodeId())) {
                if (visited.size() >= maxVisited) {
                    break;
                }
                if (visited.add(neighbor.nodeId())) {
                    List<String> nextNodes = new ArrayList<>(current.nodeIds());
                    nextNodes.add(neighbor.nodeId());
                    List<String> nextEdges = new ArrayList<>(current.edgeDescriptions());
                    nextEdges.add(neighbor.description());
                    queue.add(new TraversalState(neighbor.nodeId(), nextNodes, nextEdges, current.depth() + 1));
                }
            }
        }
        return List.copyOf(discovered);
    }

    public List<GraphPath> boundedDfsPaths(
            String tenantId,
            String startNodeId,
            String targetNodeId,
            int requestedDepth,
            int maxPaths
    ) {
        int maxDepth = Math.max(1, Math.min(requestedDepth, hardMaxDepth));
        List<GraphPath> results = new ArrayList<>();
        if (graphStore.findNode(tenantId, startNodeId).isEmpty()
                || graphStore.findNode(tenantId, targetNodeId).isEmpty()) {
            return List.of();
        }
        Set<String> activePath = new HashSet<>();
        activePath.add(startNodeId);
        dfsRecursive(tenantId, startNodeId, targetNodeId, 0, maxDepth, maxPaths,
                activePath, new ArrayList<>(List.of(startNodeId)), new ArrayList<>(), results);
        return List.copyOf(results);
    }

    public List<MultiHopInvoiceResult> findInvoicesBySupplierAndCategory(
            String tenantId,
            String supplierNodeId,
            String categoryNodeId,
            int requestedDepth
    ) {
        int maxDepth = Math.max(1, Math.min(requestedDepth, hardMaxDepth));
        if (maxDepth < 2) {
            return List.of();
        }

        GraphNode supplier = graphStore.findNode(tenantId, supplierNodeId).orElse(null);
        GraphNode category = graphStore.findNode(tenantId, categoryNodeId).orElse(null);
        if (supplier == null || category == null
                || supplier.type() != NodeType.SUPPLIER || category.type() != NodeType.CATEGORY) {
            return List.of();
        }

        Set<String> productsBySupplier = new LinkedHashSet<>();
        for (GraphEdge edge : graphStore.getIncoming(tenantId, supplierNodeId)) {
            if (edge.type() == EdgeType.SUPPLIED_BY) {
                productsBySupplier.add(edge.fromNodeId());
            }
        }

        Set<String> matchingProducts = new LinkedHashSet<>();
        for (String productId : productsBySupplier) {
            boolean inCategory = graphStore.getOutgoing(tenantId, productId).stream()
                    .anyMatch(e -> e.type() == EdgeType.IN_CATEGORY && e.toNodeId().equals(categoryNodeId));
            if (inCategory) {
                matchingProducts.add(productId);
            }
        }

        Map<String, InvoiceAccumulator> invoices = new LinkedHashMap<>();
        for (String productId : matchingProducts) {
            GraphNode productNode = graphStore.findNode(tenantId, productId).orElse(null);
            if (productNode == null) {
                continue;
            }
            for (GraphEdge edge : graphStore.getIncoming(tenantId, productId)) {
                if (edge.type() != EdgeType.CONTAINS_PRODUCT) {
                    continue;
                }
                GraphNode invoiceNode = graphStore.findNode(tenantId, edge.fromNodeId()).orElse(null);
                if (invoiceNode == null || invoiceNode.type() != NodeType.INVOICE) {
                    continue;
                }
                InvoiceAccumulator acc = invoices.computeIfAbsent(invoiceNode.nodeId(),
                        id -> new InvoiceAccumulator(invoiceNode));
                acc.products.add(productNode.label() + " (" + productNode.nodeId() + ")");
                acc.evidence.add(invoiceNode.nodeId() + " --CONTAINS_PRODUCT--> " + productNode.nodeId()
                        + " --SUPPLIED_BY--> " + supplier.label()
                        + " AND " + productNode.nodeId() + " --IN_CATEGORY--> " + category.label());
            }
        }

        List<MultiHopInvoiceResult> results = new ArrayList<>();
        for (InvoiceAccumulator acc : invoices.values()) {
            results.add(new MultiHopInvoiceResult(
                    acc.invoice.nodeId(),
                    acc.invoice.label(),
                    List.copyOf(acc.products),
                    List.copyOf(acc.evidence)
            ));
        }
        return List.copyOf(results);
    }

    public GraphQueryResponse answerQuery(String tenantId, GraphQueryRequest request) {
        ExtractedEntities entities = entityExtractor.extract(tenantId, request.question());
        int maxDepth = Math.max(1, Math.min(request.resolvedMaxDepth(), hardMaxDepth));

        if (entities.supplierIds().isEmpty() || entities.categoryIds().isEmpty()) {
            return new GraphQueryResponse(
                    request.question(),
                    entities,
                    maxDepth,
                    0,
                    "Please specify both a known supplier and category in the query.",
                    List.of()
            );
        }

        String supplierId = entities.supplierIds().get(0);
        String categoryId = entities.categoryIds().get(0);
        List<GraphPath> bfsSample = boundedBfsTraversal(tenantId, supplierId, maxDepth, defaultMaxVisitedNodes);
        List<MultiHopInvoiceResult> invoices = findInvoicesBySupplierAndCategory(
                tenantId, supplierId, categoryId, maxDepth);

        String answer;
        if (invoices.isEmpty()) {
            answer = "No invoices found containing products from " + supplierId + " in category " + categoryId + ".";
        } else {
            String ids = invoices.stream().map(MultiHopInvoiceResult::invoiceId).collect(Collectors.joining(", "));
            answer = "Found " + invoices.size() + " matching invoice(s): " + ids + ".";
        }

        return new GraphQueryResponse(
                request.question(),
                entities,
                maxDepth,
                bfsSample.size() + 1,
                answer,
                invoices
        );
    }

    private void dfsRecursive(
            String tenantId,
            String currentId,
            String targetId,
            int depth,
            int maxDepth,
            int maxPaths,
            Set<String> activePath,
            List<String> nodePath,
            List<String> edgePath,
            List<GraphPath> results
    ) {
        if (results.size() >= maxPaths) {
            return;
        }
        if (currentId.equals(targetId) && depth > 0) {
            results.add(new GraphPath(nodePath, edgePath));
            return;
        }
        if (depth >= maxDepth) {
            return;
        }
        for (Neighbor neighbor : getAllNeighbors(tenantId, currentId)) {
            if (!activePath.add(neighbor.nodeId())) {
                continue;
            }
            nodePath.add(neighbor.nodeId());
            edgePath.add(neighbor.description());
            dfsRecursive(tenantId, neighbor.nodeId(), targetId, depth + 1, maxDepth, maxPaths,
                    activePath, nodePath, edgePath, results);
            nodePath.remove(nodePath.size() - 1);
            edgePath.remove(edgePath.size() - 1);
            activePath.remove(neighbor.nodeId());
        }
    }

    private List<Neighbor> getAllNeighbors(String tenantId, String nodeId) {
        List<Neighbor> neighbors = new ArrayList<>();
        for (GraphEdge e : graphStore.getOutgoing(tenantId, nodeId)) {
            neighbors.add(new Neighbor(e.toNodeId(),
                    e.fromNodeId() + " --" + e.type() + "--> " + e.toNodeId()));
        }
        for (GraphEdge e : graphStore.getIncoming(tenantId, nodeId)) {
            neighbors.add(new Neighbor(e.fromNodeId(),
                    e.fromNodeId() + " --" + e.type() + "--> " + e.toNodeId()));
        }
        return neighbors;
    }

    private record TraversalState(String nodeId, List<String> nodeIds, List<String> edgeDescriptions, int depth) {
    }

    private record Neighbor(String nodeId, String description) {
    }

    private static final class InvoiceAccumulator {
        final GraphNode invoice;
        final List<String> products = new ArrayList<>();
        final List<String> evidence = new ArrayList<>();

        InvoiceAccumulator(GraphNode invoice) {
            this.invoice = invoice;
        }
    }
}
```

### 5.5 `GraphRetrievalController.java`

```java
package com.example.agentic.graph.api;

import com.example.agentic.graph.application.RelationshipGraphService;
import com.example.agentic.graph.domain.GraphPath;
import com.example.agentic.graph.domain.GraphQueryRequest;
import com.example.agentic.graph.domain.GraphQueryResponse;
import com.example.agentic.graph.domain.GraphTraversalRequest;
import com.example.agentic.graph.domain.MultiHopInvoiceResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/graph")
public class GraphRetrievalController {

    private final RelationshipGraphService graphService;

    public GraphRetrievalController(RelationshipGraphService graphService) {
        this.graphService = graphService;
    }

    @PostMapping("/query")
    public GraphQueryResponse query(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody GraphQueryRequest request
    ) {
        return graphService.answerQuery(tenantId, request);
    }

    @GetMapping("/invoices")
    public List<MultiHopInvoiceResult> findInvoices(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestParam String supplierId,
            @RequestParam String categoryId,
            @RequestParam(defaultValue = "3") int maxDepth
    ) {
        return graphService.findInvoicesBySupplierAndCategory(tenantId, supplierId, categoryId, maxDepth);
    }

    @PostMapping("/traverse")
    public List<GraphPath> traverse(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody GraphTraversalRequest request
    ) {
        return graphService.boundedBfsTraversal(
                tenantId, request.startNodeId(), request.maxDepth(), request.maxVisitedNodes());
    }
}
```

---

## 6. Windows Commands

### Command Prompt (`cmd.exe`)

```bat
mvn test -Dtest=RelationshipGraphServiceTest,GraphRetrievalControllerTest
mvn spring-boot:run
```

```bat
curl.exe -s -X POST "http://localhost:8080/api/v1/graph/query" ^
  -H "Content-Type: application/json" ^
  -H "X-Tenant-Id: tenant-acme" ^
  -d "{\"question\":\"Which invoices contain products from AgroFresh in Grains?\",\"maxDepth\":3}"

curl.exe -s "http://localhost:8080/api/v1/graph/invoices?supplierId=SUP-AGRO&categoryId=CAT-GRAINS&maxDepth=3" ^
  -H "X-Tenant-Id: tenant-acme"
```

### PowerShell

```powershell
$body = '{"question":"Which invoices contain products from AgroFresh in Grains?","maxDepth":3}'
curl.exe -s -X POST "http://localhost:8080/api/v1/graph/query" `
  -H "Content-Type: application/json" `
  -H "X-Tenant-Id: tenant-acme" `
  -d $body
```

---

## 7. Expected Output

```json
{
  "question": "Which invoices contain products from AgroFresh in Grains?",
  "extractedEntities": {
    "supplierIds": ["SUP-AGRO"],
    "categoryIds": ["CAT-GRAINS"],
    "productIds": [],
    "invoiceIds": []
  },
  "maxDepthUsed": 3,
  "visitedNodeCount": 8,
  "answer": "Found 2 matching invoice(s): INV-501, INV-503.",
  "invoices": [
    {
      "invoiceId": "INV-501",
      "invoiceLabel": "Invoice INV-501",
      "matchedProducts": ["Basmati Rice 25kg (PRD-RICE-01)"],
      "evidenceChain": [
        "INV-501 --CONTAINS_PRODUCT--> PRD-RICE-01 --SUPPLIED_BY--> AgroFresh AND PRD-RICE-01 --IN_CATEGORY--> Grains"
      ]
    },
    {
      "invoiceId": "INV-503",
      "invoiceLabel": "Invoice INV-503",
      "matchedProducts": ["Basmati Rice 25kg (PRD-RICE-01)"],
      "evidenceChain": [
        "INV-503 --CONTAINS_PRODUCT--> PRD-RICE-01 --SUPPLIED_BY--> AgroFresh AND PRD-RICE-01 --IN_CATEGORY--> Grains"
      ]
    }
  ]
}
```

Notice why `INV-502` (Red Chili Powder from AgroFresh, category **Spices**) is correctly excluded, and `INV-503` IS included even though it also contains Wheat from KisanFoods — because `INV-503` contains `PRD-RICE-01`!

---

## 8. Tests

### 8.1 `RelationshipGraphServiceTest.java`

```java
package com.example.agentic.graph;

import com.example.agentic.graph.application.EntityExtractor;
import com.example.agentic.graph.application.InMemoryGraphStore;
import com.example.agentic.graph.application.RelationshipGraphService;
import com.example.agentic.graph.domain.EdgeType;
import com.example.agentic.graph.domain.GraphEdge;
import com.example.agentic.graph.domain.GraphPath;
import com.example.agentic.graph.domain.GraphQueryRequest;
import com.example.agentic.graph.domain.GraphQueryResponse;
import com.example.agentic.graph.domain.MultiHopInvoiceResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RelationshipGraphServiceTest {

    private InMemoryGraphStore store;
    private RelationshipGraphService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryGraphStore();
        service = new RelationshipGraphService(store, new EntityExtractor(store), 5, 200);
    }

    @Test
    void answersMultiHopSupplierAndCategoryInvoiceQueryAccurately() {
        GraphQueryResponse response = service.answerQuery(
                "tenant-acme",
                new GraphQueryRequest("Which invoices contain products from AgroFresh in Grains?", 3)
        );

        assertThat(response.invoices())
                .extracting(MultiHopInvoiceResult::invoiceId)
                .containsExactlyInAnyOrder("INV-501", "INV-503");
        assertThat(response.invoices())
                .extracting(MultiHopInvoiceResult::invoiceId)
                .doesNotContain("INV-502", "INV-900");
    }

    @Test
    void cycleGuardAndMaxVisitedNodesTerminateSafely() {
        store.addEdge(new GraphEdge("CYC-1", "tenant-acme", "SUP-AGRO", "INV-501", EdgeType.SUPPLIED_BY, Map.of()));
        store.addEdge(new GraphEdge("CYC-2", "tenant-acme", "INV-501", "SUP-AGRO", EdgeType.SUPPLIED_BY, Map.of()));

        List<GraphPath> bfsPaths = service.boundedBfsTraversal("tenant-acme", "SUP-AGRO", 5, 4);
        assertThat(bfsPaths.size()).isLessThanOrEqualTo(3);

        List<GraphPath> dfsPaths = service.boundedDfsPaths("tenant-acme", "SUP-AGRO", "INV-501", 4, 5);
        assertThat(dfsPaths).isNotEmpty();
        for (GraphPath path : dfsPaths) {
            assertThat(path.nodeIds()).doesNotHaveDuplicates();
        }
    }

    @Test
    void depthOneCannotCompleteMultiHopAndTenantsAreIsolated() {
        assertThat(service.findInvoicesBySupplierAndCategory("tenant-acme", "SUP-AGRO", "CAT-GRAINS", 1))
                .isEmpty();

        List<MultiHopInvoiceResult> betaInvoices = service.findInvoicesBySupplierAndCategory(
                "tenant-beta", "SUP-AGRO", "CAT-GRAINS", 3);
        assertThat(betaInvoices)
                .extracting(MultiHopInvoiceResult::invoiceId)
                .containsExactly("INV-900");
    }
}
```

### 8.2 `GraphRetrievalControllerTest.java`

```java
package com.example.agentic.graph;

import com.example.agentic.graph.api.GraphRetrievalController;
import com.example.agentic.graph.application.RelationshipGraphService;
import com.example.agentic.graph.domain.ExtractedEntities;
import com.example.agentic.graph.domain.GraphQueryRequest;
import com.example.agentic.graph.domain.GraphQueryResponse;
import com.example.agentic.graph.domain.MultiHopInvoiceResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(GraphRetrievalController.class)
class GraphRetrievalControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RelationshipGraphService graphService;

    @Test
    void returnsMultiHopResponseAndRejectsExcessiveDepth() throws Exception {
        GraphQueryResponse stub = new GraphQueryResponse(
                "AgroFresh Grains",
                new ExtractedEntities(List.of("SUP-AGRO"), List.of("CAT-GRAINS"), List.of(), List.of()),
                3,
                5,
                "Found 1 matching invoice(s): INV-501.",
                List.of(new MultiHopInvoiceResult("INV-501", "Invoice INV-501",
                        List.of("Basmati Rice 25kg"), List.of("INV-501 -> PRD-RICE-01 -> SUP-AGRO")))
        );
        when(graphService.answerQuery(eq("tenant-acme"), any(GraphQueryRequest.class))).thenReturn(stub);

        mockMvc.perform(post("/api/v1/graph/query")
                        .header("X-Tenant-Id", "tenant-acme")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"AgroFresh Grains\",\"maxDepth\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.invoices[0].invoiceId").value("INV-501"));

        mockMvc.perform(post("/api/v1/graph/query")
                        .header("X-Tenant-Id", "tenant-acme")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"AgroFresh Grains\",\"maxDepth\":99}"))
                .andExpect(status().isBadRequest());
    }
}
```

---

## 9. Common Errors & Debugging

| Error | Cause | Fix |
| :--- | :--- | :--- |
| `StackOverflowError` or hang on DFS | Missing `activePath` cycle guard when edges form loops | Track active recursion nodes in a `Set`, backtrack on exit, and cap `maxDepth` + `maxPaths`. |
| Unbounded latency on popular product node | Super-node has 100k incoming invoice edges | Enforce `maxVisitedNodes` plus per-hop edge limit and time deadline; add pagination for large result sets. |
| Cross-tenant entity leak via shared ID (`SUP-AGRO`) | Global node map keyed only by `nodeId` | Partition nodes and adjacency maps by `tenantId` (or enforce `WHERE n.tenant_id = $tenantId` on every Cypher/SQL hop). |
| Wrong empty results when edge directions differ | Walking only `outgoing` edges from a `Supplier` | Store both `outgoing` and `incoming` adjacency lists, or explicitly specify edge direction in traversal plans. |

---

## 10. Production Considerations & Engineering Rules

| Aspect | Prototype (Today) | Production |
| :--- | :--- | :--- |
| **Storage** | `InMemoryGraphStore` | PostgreSQL normalized tables with recursive CTEs (simple 2–4 hop queries) OR Neo4j / Apache AGE (rich dynamic graphs) |
| **Entity extraction** | Gazetteer substring match | LLM structured entity extraction + canonical fuzzy entity linker verified against DB IDs |
| **Hybrid pattern** | Graph-only response | Graph resolves exact entity IDs -> Day 75 Hybrid RAG fetches SLA/contract clauses scoped to those IDs |
| **Observability** | Returned `visitedNodeCount` | Micrometer timer + counter for traversal depth, truncated fan-out hits, and unresolved entities |

### 12 Engineering Rules Applied
- **Rule 1:** Graph edges/SQL DB hold factual relationships; LLM never fabricates which invoice contains which SKU.
- **Rule 2 & 3:** Tenant isolation enforced inside graph store lookups; query depth validated via Bean Validation.
- **Rule 6:** Hard `maxDepth`, `maxVisitedNodes`, `maxPaths`, and cycle guard prevent runaway traversal loops.

---

## 11. Real-World Example

During a **food-safety batch recall**, a wholesale distributor asks: *"Which invoices shipped products from supplier AgroFresh in category Grains?"* Plain vector search cannot reliably enumerate every matching invoice without omissions or hallucinations. A bounded graph traversal starting at `SUP-AGRO` returns the exact set (`INV-501`, `INV-503`) along with deterministic evidence paths for regulatory auditors — then passes those supplier IDs to Day 75's Hybrid RAG to pull the matching recall-notice template.

---

## 12. Daily Study Routine, Assignment & Definition of Done

### Study Routine (60–90 min)
1. **10 min — Concept:** Compare vector similarity vs multi-hop traversal using the 3-row decision table.
2. **10 min — Architecture:** Trace `INV-503` inclusion vs `INV-502` exclusion by hand.
3. **35 min — Coding:** Implement `com.example.agentic.graph` and test with `curl.exe`.
4. **15 min — Testing:** Run BFS cycle tests, DFS path tests, depth limit tests, and MockMvc tests.
5. **10 min — Notes:** Write the equivalent PostgreSQL SQL JOIN for `findInvoicesBySupplierAndCategory` and note when you'd still want a graph DB.

### Assignment
Add a `Customer` node type and `BILLED_TO` edge (`Invoice -> BILLED_TO -> Customer`), then add `findAffectedCustomersBySupplier(tenantId, supplierId, maxDepth)` to trace supplier recalls all the way to impacted buyers.

### Definition of Done
- [ ] All graph classes compile on Java 17 + Spring Boot `3.5.16`.
- [ ] Multi-hop query returns `INV-501` and `INV-503` with evidence chains and excludes `INV-502`.
- [ ] Cycle guard, `maxDepth`, `maxVisitedNodes`, and tenant isolation tests pass.
- [ ] `@WebMvcTest` passes using `@MockitoBean`.

---

## 13. Interview Questions

1. **When does Graph Retrieval beat plain vector RAG?**  
   When answers depend on exact multi-hop relationships, set intersections, lineage, or impact analysis across separate entities (invoices, products, suppliers, categories) that never appear inside one document chunk.

2. **Why is a relational SQL JOIN often better than deploying a dedicated graph database?**  
   If relationships are fixed and 2–3 hops deep in PostgreSQL, parameterized JOINs avoid extra infrastructure, sync lag, and operational cost while giving ACID consistency. Use a graph DB when hop counts are variable, schemas evolve frequently, or path algorithms dominate queries.

3. **What three guardrails prevent graph traversal from crashing a service?**  
   Strict `maxDepth`, a `visited` / active-path cycle guard, and a `maxVisitedNodes` (plus timeout) fan-out budget against super-nodes.

4. **How do Graph RAG and Vector RAG complement each other?**  
   Use Graph Retrieval to resolve exact structured entity sets (for example, affected suppliers and invoices), then filter Hybrid Vector+BM25 RAG to those IDs to retrieve unstructured clauses, contracts, or SOP instructions.

5. **Why shouldn't you trust raw entity strings extracted by an LLM to query a graph?**  
   LLMs may output typos, aliases, or hallucinated IDs. Always canonically link extracted names against tenant-scoped database/graph nodes and treat missing links as explicit ambiguities rather than silent guesses.
