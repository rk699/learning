package com.example.agentic.springai.tools;

import com.example.agentic.springai.domain.OrderRecord;
import com.example.agentic.springai.domain.OrderRepository;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Spring AI tool definitions exposed to Ollama via JSON Schema.
 * Every method is read-only and backed by authoritative Java services.
 */
@Component
public class OrderLookupTools {

    private final OrderRepository orderRepository;

    public OrderLookupTools(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Tool(description = "Fetch authoritative order status, total amount, currency, days since delivery, and items for an order ID.")
    public String getOrderDetails(
            @ToolParam(description = "The exact order identifier, for example ORD-1001") String orderId) {
        Optional<OrderRecord> orderOpt = orderRepository.findById(orderId);
        if (orderOpt.isEmpty()) {
            return "NOT_FOUND: No order found with ID '" + orderId + "'.";
        }
        OrderRecord order = orderOpt.get();
        return "orderId=" + order.orderId()
                + ", customerId=" + order.customerId()
                + ", status=" + order.status()
                + ", totalAmount=" + order.totalAmount().toPlainString()
                + " " + order.currency()
                + ", daysSinceDelivery=" + order.daysSinceDelivery()
                + ", items=" + order.itemSummary();
    }

    @Tool(description = "Evaluate deterministic refund eligibility, policy decision code, maximum refund amount, and whether human manager approval is required.")
    public OrderRecord.RefundEligibility evaluateRefundEligibility(
            @ToolParam(description = "The exact order identifier, for example ORD-1002") String orderId) {
        return orderRepository.evaluateRefundEligibility(orderId);
    }
}
