package com.example.agentic.langchain4j;

import com.example.agentic.langchain4j.domain.OrderRecord;
import com.example.agentic.langchain4j.domain.OrderRepository;
import com.example.agentic.langchain4j.tools.OrderSupportTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class OrderSupportToolsTest {

    private OrderSupportTools tools;

    @BeforeEach
    void setUp() {
        tools = new OrderSupportTools(new OrderRepository());
    }

    @Test
    void returnsAutoReviewEligibleWithinThresholdAndWindow() {
        OrderRecord.RefundEligibility result = tools.evaluateRefundEligibility("ORD-1001");

        assertThat(result.eligible()).isTrue();
        assertThat(result.requiresHumanApproval()).isFalse();
        assertThat(result.decisionCode()).isEqualTo("AUTO_REVIEW_ELIGIBLE");
        assertThat(result.maxRefundAmount()).isEqualByComparingTo(new BigDecimal("2450.00"));
    }

    @Test
    void requiresHumanApprovalAboveFiveThousandThreshold() {
        OrderRecord.RefundEligibility result = tools.evaluateRefundEligibility("ORD-1002");

        assertThat(result.eligible()).isTrue();
        assertThat(result.requiresHumanApproval()).isTrue();
        assertThat(result.decisionCode()).isEqualTo("MANAGER_APPROVAL_REQUIRED");
        assertThat(result.maxRefundAmount()).isEqualByComparingTo(new BigDecimal("18750.50"));
    }

    @Test
    void rejectsExpiredWindowAndNonDeliveredOrders() {
        assertThat(tools.evaluateRefundEligibility("ORD-1003").decisionCode())
                .isEqualTo("WINDOW_EXPIRED");
        assertThat(tools.evaluateRefundEligibility("ORD-1004").decisionCode())
                .isEqualTo("STATUS_NOT_ELIGIBLE");
        assertThat(tools.evaluateRefundEligibility("ORD-1005").decisionCode())
                .isEqualTo("STATUS_NOT_ELIGIBLE");
    }

    @Test
    void handlesMissingOrderGracefully() {
        assertThat(tools.getOrderDetails("ORD-9999")).startsWith("NOT_FOUND:");
        assertThat(tools.evaluateRefundEligibility("ORD-9999").decisionCode())
                .isEqualTo("ORDER_NOT_FOUND");
    }
}
