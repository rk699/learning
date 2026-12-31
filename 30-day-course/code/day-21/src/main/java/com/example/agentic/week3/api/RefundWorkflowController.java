package com.example.agentic.week3.api;

import com.example.agentic.week3.audit.ImmutableAuditService;
import com.example.agentic.week3.workflow.RefundApprovalService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/week3")
public class RefundWorkflowController {

    private final RefundApprovalService workflowService;
    private final ImmutableAuditService auditService;

    public RefundWorkflowController(RefundApprovalService workflowService, ImmutableAuditService auditService) {
        this.workflowService = workflowService;
        this.auditService = auditService;
    }

    @PostMapping("/refunds")
    public RefundApprovalService.SubmitResult submit(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Actor-Id") String actorId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody SubmitBody body) {
        return workflowService.submitRefundRequest(
                tenantId, actorId, idempotencyKey, body.paymentId(), body.amount(), body.reason());
    }

    @PostMapping("/refunds/{requestId}/approve")
    public RefundApprovalService.RefundRequest approve(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestHeader("X-Actor-Id") String actorId,
            @RequestHeader("X-Actor-Roles") String rolesHeader,
            @PathVariable String requestId) {
        Set<String> roles = Arrays.stream(rolesHeader.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        return workflowService.approve(tenantId, requestId, actorId, roles);
    }

    @GetMapping("/audit/verify")
    public Map<String, Object> verifyAudit() {
        return Map.of(
                "chainValid", auditService.verifyChainIntegrity(),
                "entries", auditService.listAll());
    }

    @ExceptionHandler(RefundApprovalService.ConflictException.class)
    public ResponseEntity<Map<String, String>> handleConflict(RefundApprovalService.ConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(RefundApprovalService.ForbiddenException.class)
    public ResponseEntity<Map<String, String>> handleForbidden(RefundApprovalService.ForbiddenException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", ex.getMessage()));
    }

    public record SubmitBody(
            @NotBlank String paymentId,
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank String reason) {}
}
