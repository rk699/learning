package com.example.agentic.week2.api;

import com.example.agentic.week2.rag.RagModels;
import com.example.agentic.week2.service.PolicySupportRagService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Set;

/**
 * Note: tenantId and role come from trusted gateway/security headers, NEVER from LLM prompts or request body.
 */
@RestController
@RequestMapping("/api/week2")
public class PolicyRagController {

    private final PolicySupportRagService ragService;

    public PolicyRagController(PolicySupportRagService ragService) {
        this.ragService = ragService;
    }

    @PostMapping("/policies")
    public Map<String, Object> ingest(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @Valid @RequestBody IngestRequest request) {
        int added = ragService.ingestPolicy(
                request.docId(), tenantId, request.allowedRoles(), request.title(), request.content());
        return Map.of("docId", request.docId(), "tenantId", tenantId, "chunksAdded", added);
    }

    @PostMapping("/ask")
    public RagModels.GroundedAnswer ask(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Caller-Role") String role,
            @RequestHeader(value = "X-Session-Id", defaultValue = "default") String sessionId,
            @Valid @RequestBody AskRequest request) {
        return ragService.ask(tenantId, role, sessionId, request.question());
    }

    public record IngestRequest(
            @NotBlank String docId,
            @NotEmpty Set<String> allowedRoles,
            @NotBlank String title,
            @NotBlank String content) {}

    public record AskRequest(@NotBlank String question) {}
}
