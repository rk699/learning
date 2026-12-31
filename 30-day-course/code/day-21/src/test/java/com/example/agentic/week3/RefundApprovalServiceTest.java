package com.example.agentic.week3;

import com.example.agentic.week3.audit.ImmutableAuditService;
import com.example.agentic.week3.workflow.RefundApprovalService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefundApprovalServiceTest {

    @Test
    void enforcesIdempotencyReplayAndRejectsPayloadMismatch() {
        ImmutableAuditService audit = new ImmutableAuditService();
        RefundApprovalService service = new RefundApprovalService(audit);

        var first = service.submitRefundRequest(
                "TENANT-A", "alice", "key-001", "PAY-1001", new BigDecimal("2500.00"), "Damaged unit");
        var replay = service.submitRefundRequest(
                "TENANT-A", "alice", "key-001", "PAY-1001", new BigDecimal("2500.00"), "Damaged unit");

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.request().requestId()).isEqualTo(first.request().requestId());

        assertThatThrownBy(() -> service.submitRefundRequest(
                "TENANT-A", "alice", "key-001", "PAY-1001", new BigDecimal("9999.00"), "Damaged unit"))
                .isInstanceOf(RefundApprovalService.ConflictException.class);
    }

    @Test
    void enforcesSeparationOfDutiesAndRoleCheckAndKeepsValidHashChain() {
        ImmutableAuditService audit = new ImmutableAuditService();
        RefundApprovalService service = new RefundApprovalService(audit);

        var created = service.submitRefundRequest(
                "TENANT-A", "alice", "key-002", "PAY-1001", new BigDecimal("4000.00"), "Short shipment");

        assertThatThrownBy(() -> service.approve("TENANT-A", created.request().requestId(), "ALICE", Set.of("FINANCE_APPROVER")))
                .isInstanceOf(RefundApprovalService.ForbiddenException.class);

        assertThatThrownBy(() -> service.approve("TENANT-A", created.request().requestId(), "bob", Set.of("SUPPORT")))
                .isInstanceOf(RefundApprovalService.ForbiddenException.class);

        var approved = service.approve("TENANT-A", created.request().requestId(), "bob", Set.of("FINANCE_APPROVER"));

        assertThat(approved.state()).isEqualTo(RefundApprovalService.AgentRunState.COMPLETED);
        assertThat(service.getPayment("PAY-1001").refundedAmount()).isEqualByComparingTo("4000.00");
        assertThat(audit.verifyChainIntegrity()).isTrue();
    }

    @Test
    void blocksFailedPaymentsAndOverRefunds() {
        RefundApprovalService service = new RefundApprovalService(new ImmutableAuditService());

        assertThatThrownBy(() -> service.submitRefundRequest(
                "TENANT-A", "alice", "key-003", "PAY-1002", new BigDecimal("100.00"), "Test"))
                .isInstanceOf(RefundApprovalService.ConflictException.class);

        assertThatThrownBy(() -> service.submitRefundRequest(
                "TENANT-A", "alice", "key-004", "PAY-1001", new BigDecimal("10000.01"), "Too high"))
                .isInstanceOf(RefundApprovalService.ConflictException.class);
    }
}
