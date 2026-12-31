package com.example.agentic.langchain4j.tools;

import com.example.agentic.langchain4j.domain.OrderRecord;
import com.example.agentic.langchain4j.domain.OrderRepository;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * LangChain4j tool component.
 * Note: Because this bean is in the Spring context, @AiService discovers and registers it automatically.
 */
@Component
public class OrderSupportTools {

    private final OrderRepository orderRepository;

    public OrderSupportTools(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Tool("Fetch authoritative order status, total amount, currency, days since delivery, and items for an order ID.")
    public String getOrderDetails(
            @P("The exact order identifier, for example ORD-1001") String orderId) {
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

    @Tool("Evaluate deterministic refund eligibility, policy decision code, maximum refund amount, and whether human manager approval is required.")
    public OrderRecord.RefundEligibility evaluateRefundEligibility(
            @P("The exact order identifier, for example ORD-1002") String orderId) {
        return orderRepository.evaluateRefundEligibility(orderId);
    }
}
