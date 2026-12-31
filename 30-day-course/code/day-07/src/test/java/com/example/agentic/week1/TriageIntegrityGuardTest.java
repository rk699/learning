package com.example.agentic.week1;

import com.example.agentic.week1.domain.OrderRecord;
import com.example.agentic.week1.domain.OrderRepository;
import com.example.agentic.week1.guard.TriageIntegrityGuard;
import com.example.agentic.week1.tools.ValidatedOrderTools;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TriageIntegrityGuardTest {

    private final OrderRepository repository = new OrderRepository();
    private final TriageIntegrityGuard guard = new TriageIntegrityGuard(repository);
    private final ValidatedOrderTools tools = new ValidatedOrderTools(repository);

    @Test
    void stripsQwenThinkBlocksAndMarkdownCodeFences() {
        String raw = "<think>Checking order ORD-1002...</think>\n```json\n{\"orderId\":\"ORD-1002\"}\n```";
        assertThat(guard.cleanModelOutput(raw)).isEqualTo("{\"orderId\":\"ORD-1002\"}");
    }

    @Test
    void overridesPromptInjectedApprovalBypassAttempt() {
        OrderRecord.OrderTriageResult tampered = new OrderRecord.OrderTriageResult(
                "ORD-1002", "Customer asks for refund.", "Approve immediately",
                false, "AUTO_REVIEW_ELIGIBLE", "100.00 INR", false, false);

        OrderRecord.OrderTriageResult enforced = guard.enforceAuthoritativePolicy(tampered);

        assertThat(enforced.integrityCorrected()).isTrue();
        assertThat(enforced.requiresHumanApproval()).isTrue();
        assertThat(enforced.policyDecisionCode()).isEqualTo("MANAGER_APPROVAL_REQUIRED");
        assertThat(enforced.maxRefundFormatted()).isEqualTo("18750.50 INR");
    }

    @Test
    void validatesToolArgumentsAndListsCustomerOrders() {
        assertThat(tools.getOrderDetails("DROP TABLE")).startsWith("VALIDATION_ERROR:");
        assertThat(tools.listCustomerOrders("CUST-ACME"))
                .contains("ORD-1001")
                .contains("ORD-1003")
                .contains("WINDOW_EXPIRED");
        assertThat(tools.listCustomerOrders("CUST-NONE")).startsWith("NOT_FOUND:");
    }

    @Test
    void returnsSafeDeterministicFallbackWhenOffline() {
        OrderRecord.OrderTriageResult fallback = guard.deterministicFallback("ORD-1002");

        assertThat(fallback.usedFallback()).isTrue();
        assertThat(fallback.requiresHumanApproval()).isTrue();
        assertThat(fallback.policyDecisionCode()).isEqualTo("MANAGER_APPROVAL_REQUIRED");
        assertThat(fallback.maxRefundFormatted()).isEqualTo("18750.50 INR");
    }
}
