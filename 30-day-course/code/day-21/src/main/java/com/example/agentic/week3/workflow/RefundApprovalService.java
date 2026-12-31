package com.example.agentic.week3.workflow;

import com.example.agentic.week3.audit.ImmutableAuditService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic refund workflow enforcing:
 * 1. Exact BigDecimal ledger balances & remaining refundable cap
 * 2. Idempotency key scoped by tenantId (replays return existing request; payload mismatch -> 409 Conflict)
 * 3. Human-in-the-loop pause (WAITING_APPROVAL checkpoint)
 * 4. Separation of duties (requestedBy != approvedBy) + FINANCE_APPROVER role check
 * 5. SHA-256 hash-chained audit logging on every state transition
 */
@Service
public class RefundApprovalService {

    public static final String APPROVER_ROLE = "FINANCE_APPROVER";

    private final ImmutableAuditService auditService;
    private final Map<String, Payment> ledger = new HashMap<>();
    private final Map<String, RefundRequest> requestsById = new HashMap<>();
    private final Map<String, IdempotencyEntry> idempotencyIndex = new HashMap<>();

    public RefundApprovalService(ImmutableAuditService auditService) {
        this.auditService = auditService;
        ledger.put("PAY-1001", new Payment("PAY-1001", "TENANT-A", "SETTLED", money("10000.00"), money("0.00")));
        ledger.put("PAY-1002", new Payment("PAY-1002", "TENANT-A", "FAILED", money("4500.00"), money("0.00")));
    }

    public synchronized SubmitResult submitRefundRequest(
            String tenantId,
            String requestedBy,
            String idempotencyKey,
            String paymentId,
            BigDecimal amount,
            String reason) {
        BigDecimal normalizedAmount = amount.setScale(2, RoundingMode.HALF_UP);
        if (normalizedAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Refund amount must be positive");
        }

        String idempScope = tenantId + ":" + idempotencyKey.trim();
        String payloadHash = ImmutableAuditService.sha256(paymentId + "|" + normalizedAmount.toPlainString() + "|" + reason.trim());

        IdempotencyEntry existing = idempotencyIndex.get(idempScope);
        if (existing != null) {
            if (!existing.payloadHash().equals(payloadHash)) {
                throw new ConflictException("Idempotency key reused with different payload: " + idempotencyKey);
            }
            return new SubmitResult(requestsById.get(existing.requestId()), true);
        }

        Payment payment = ledger.get(paymentId);
        if (payment == null || !payment.tenantId().equals(tenantId)) {
            throw new IllegalArgumentException("Payment not found for tenant: " + paymentId);
        }
        if (!"SETTLED".equals(payment.status())) {
            throw new ConflictException("Payment is not eligible for refund; status=" + payment.status());
        }
        BigDecimal remaining = payment.originalAmount().subtract(payment.refundedAmount());
        if (normalizedAmount.compareTo(remaining) > 0) {
            throw new ConflictException("Requested refund " + normalizedAmount + " exceeds remaining " + remaining);
        }

        String requestId = "REF-" + UUID.randomUUID().toString().substring(0, 8);
        RefundRequest created = new RefundRequest(
                requestId, tenantId, paymentId, normalizedAmount, reason.trim(),
                requestedBy.trim(), null, AgentRunState.WAITING_APPROVAL, 1);

        requestsById.put(requestId, created);
        idempotencyIndex.put(idempScope, new IdempotencyEntry(requestId, payloadHash));
        auditService.append(tenantId, requestedBy, "REFUND_REQUESTED", requestId,
                "payment=" + paymentId + ",amount=" + normalizedAmount.toPlainString() + ",state=WAITING_APPROVAL");
        return new SubmitResult(created, false);
    }

    public synchronized RefundRequest approve(
            String tenantId,
            String requestId,
            String approvedBy,
            Set<String> callerRoles) {
        if (callerRoles == null || !callerRoles.contains(APPROVER_ROLE)) {
            throw new ForbiddenException("Caller lacks required role: " + APPROVER_ROLE);
        }
        RefundRequest request = requestsById.get(requestId);
        if (request == null || !request.tenantId().equals(tenantId)) {
            throw new IllegalArgumentException("Refund request not found: " + requestId);
        }
        if (request.state() != AgentRunState.WAITING_APPROVAL) {
            throw new ConflictException("Refund request is already finalized in state=" + request.state());
        }
        // Separation of Duties (Four-Eyes Principle)
        if (request.requestedBy().toLowerCase(Locale.ROOT).equals(approvedBy.trim().toLowerCase(Locale.ROOT))) {
            auditService.append(tenantId, approvedBy, "SOD_VIOLATION_BLOCKED", requestId,
                    "Requester attempted self-approval");
            throw new ForbiddenException("Separation of duties violation: requester cannot approve own refund.");
        }

        Payment payment = ledger.get(request.paymentId());
        BigDecimal newRefunded = payment.refundedAmount().add(request.amount());
        if (newRefunded.compareTo(payment.originalAmount()) > 0) {
            throw new ConflictException("Insufficient remaining refundable balance.");
        }
        String nextPaymentStatus = newRefunded.compareTo(payment.originalAmount()) == 0 ? "REFUNDED" : "SETTLED";
        ledger.put(payment.paymentId(), new Payment(
                payment.paymentId(), payment.tenantId(), nextPaymentStatus, payment.originalAmount(), newRefunded));

        RefundRequest completed = new RefundRequest(
                request.requestId(), request.tenantId(), request.paymentId(), request.amount(),
                request.reason(), request.requestedBy(), approvedBy.trim(),
                AgentRunState.COMPLETED, request.version() + 1);
        requestsById.put(requestId, completed);
        auditService.append(tenantId, approvedBy, "REFUND_APPROVED_AND_POSTED", requestId,
                "payment=" + request.paymentId() + ",amount=" + request.amount().toPlainString() + ",newRefunded=" + newRefunded.toPlainString());
        return completed;
    }

    public synchronized Payment getPayment(String paymentId) {
        return ledger.get(paymentId);
    }

    private static BigDecimal money(String val) {
        return new BigDecimal(val).setScale(2, RoundingMode.HALF_UP);
    }

    public enum AgentRunState { RUNNING, WAITING_APPROVAL, COMPLETED, REJECTED, BUDGET_EXCEEDED }
    public record Payment(String paymentId, String tenantId, String status, BigDecimal originalAmount, BigDecimal refundedAmount) {}
    public record RefundRequest(String requestId, String tenantId, String paymentId, BigDecimal amount,
                                String reason, String requestedBy, String approvedBy, AgentRunState state, int version) {}
    public record SubmitResult(RefundRequest request, boolean replayed) {}
    private record IdempotencyEntry(String requestId, String payloadHash) {}

    public static class ConflictException extends RuntimeException {
        public ConflictException(String msg) { super(msg); }
    }
    public static class ForbiddenException extends RuntimeException {
        public ForbiddenException(String msg) { super(msg); }
    }
}
