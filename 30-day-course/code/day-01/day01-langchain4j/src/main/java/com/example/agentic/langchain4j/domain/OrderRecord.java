package com.example.agentic.langchain4j.domain;

import java.math.BigDecimal;

/**
 * Immutable B2B order domain model.
 * Monetary values strictly use BigDecimal (never double/float) to avoid IEEE 754 precision errors.
 */
public record OrderRecord(
        String orderId,
        String customerId,
        OrderStatus status,
        BigDecimal totalAmount,
        String currency,
        int daysSinceDelivery,
        String itemSummary
) {
    public enum OrderStatus {
        CONFIRMED,
        SHIPPED,
        DELIVERED,
        CANCELLED,
        REFUNDED
    }

    public record RefundEligibility(
            String orderId,
            boolean eligible,
            String decisionCode,
            boolean requiresHumanApproval,
            BigDecimal maxRefundAmount,
            String currency,
            String reason
    ) {}
}
