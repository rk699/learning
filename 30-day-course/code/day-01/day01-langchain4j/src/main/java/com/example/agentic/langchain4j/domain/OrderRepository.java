package com.example.agentic.langchain4j.domain;

import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Authoritative in-memory order store for Day 1.
 * Kept isolated inside day01-langchain4j so this module runs independently as a standalone service.
 */
@Repository
public class OrderRepository {

    private static final BigDecimal AUTO_REVIEW_LIMIT = new BigDecimal("5000.00");
    private static final int RETURN_WINDOW_DAYS = 14;

    private final Map<String, OrderRecord> orders = new LinkedHashMap<>();

    public OrderRepository() {
        register(new OrderRecord(
                "ORD-1001", "CUST-ACME", OrderRecord.OrderStatus.DELIVERED,
                money("2450.00"), "INR", 5, "10x Industrial Barcode Scanners"));
        register(new OrderRecord(
                "ORD-1002", "CUST-NOVA", OrderRecord.OrderStatus.DELIVERED,
                money("18750.50"), "INR", 3, "5x Thermal Label Printers"));
        register(new OrderRecord(
                "ORD-1003", "CUST-ACME", OrderRecord.OrderStatus.DELIVERED,
                money("1200.00"), "INR", 21, "40x Packaging Tape Rolls"));
        register(new OrderRecord(
                "ORD-1004", "CUST-ORBIT", OrderRecord.OrderStatus.SHIPPED,
                money("6400.00"), "INR", 0, "2x Pallet Jacks"));
        register(new OrderRecord(
                "ORD-1005", "CUST-NOVA", OrderRecord.OrderStatus.REFUNDED,
                money("950.00"), "INR", 8, "12x Safety Gloves"));
    }

    private void register(OrderRecord order) {
        orders.put(order.orderId(), order);
    }

    public Optional<OrderRecord> findById(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(orders.get(orderId.trim().toUpperCase()));
    }

    public Collection<OrderRecord> findAll() {
        return orders.values();
    }

    /**
     * Deterministic refund policy enforced in pure Java.
     * The LLM never computes amounts, thresholds, or approval requirements.
     */
    public OrderRecord.RefundEligibility evaluateRefundEligibility(String orderId) {
        Optional<OrderRecord> maybeOrder = findById(orderId);
        if (maybeOrder.isEmpty()) {
            return new OrderRecord.RefundEligibility(
                    orderId, false, "ORDER_NOT_FOUND", false,
                    money("0.00"), "INR", "No order exists with ID " + orderId);
        }

        OrderRecord order = maybeOrder.get();
        if (order.status() != OrderRecord.OrderStatus.DELIVERED) {
            return new OrderRecord.RefundEligibility(
                    order.orderId(), false, "STATUS_NOT_ELIGIBLE", false,
                    money("0.00"), order.currency(),
                    "Only DELIVERED orders can be refunded. Current status: " + order.status());
        }

        if (order.daysSinceDelivery() > RETURN_WINDOW_DAYS) {
            return new OrderRecord.RefundEligibility(
                    order.orderId(), false, "WINDOW_EXPIRED", false,
                    money("0.00"), order.currency(),
                    "Return window expired (" + order.daysSinceDelivery()
                            + " days since delivery; max is " + RETURN_WINDOW_DAYS + " days).");
        }

        boolean needsApproval = order.totalAmount().compareTo(AUTO_REVIEW_LIMIT) > 0;
        String decisionCode = needsApproval ? "MANAGER_APPROVAL_REQUIRED" : "AUTO_REVIEW_ELIGIBLE";
        String reason = needsApproval
                ? "Order exceeds auto-review limit of " + AUTO_REVIEW_LIMIT.toPlainString()
                        + " " + order.currency() + "; human finance manager approval is required."
                : "Order is within the " + RETURN_WINDOW_DAYS + "-day window and within the "
                        + AUTO_REVIEW_LIMIT.toPlainString() + " " + order.currency() + " auto-review threshold.";

        return new OrderRecord.RefundEligibility(
                order.orderId(), true, decisionCode, needsApproval,
                order.totalAmount(), order.currency(), reason);
    }

    private static BigDecimal money(String value) {
        return new BigDecimal(value).setScale(2, RoundingMode.HALF_UP);
    }
}
