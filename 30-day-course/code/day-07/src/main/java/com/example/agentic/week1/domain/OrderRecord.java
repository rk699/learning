package com.example.agentic.week1.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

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
        CONFIRMED, SHIPPED, DELIVERED, CANCELLED, REFUNDED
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

    public record OrderTriageResult(
            @NotBlank @Pattern(regexp = "ORD-\\d{4}") String orderId,
            @NotBlank @Size(max = 500) String summary,
            @NotBlank @Size(max = 300) String recommendedAction,
            boolean requiresHumanApproval,
            @NotBlank String policyDecisionCode,
            @NotBlank String maxRefundFormatted,
            boolean integrityCorrected,
            boolean usedFallback
    ) {}
}
