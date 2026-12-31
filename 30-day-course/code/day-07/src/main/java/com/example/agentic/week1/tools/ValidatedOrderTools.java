package com.example.agentic.week1.tools;

import com.example.agentic.week1.domain.OrderRecord;
import com.example.agentic.week1.domain.OrderRepository;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

@Component
public class ValidatedOrderTools {

    private static final Pattern ORDER_ID_PATTERN = Pattern.compile("^ORD-\\d{4}$");
    private static final Pattern CUSTOMER_ID_PATTERN = Pattern.compile("^CUST-[A-Z0-9]{2,16}$");

    private final OrderRepository orderRepository;

    public ValidatedOrderTools(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Tool(description = "Fetch authoritative order status, exact BigDecimal total amount, days since delivery, and items.")
    public String getOrderDetails(
            @ToolParam(description = "Exact order ID matching ORD-####, e.g., ORD-1002") String orderId) {
        String normalized = normalize(orderId);
        if (!ORDER_ID_PATTERN.matcher(normalized).matches()) {
            return "VALIDATION_ERROR: orderId must match ORD-#### (received: " + normalized + ")";
        }
        Optional<OrderRecord> opt = orderRepository.findById(normalized);
        if (opt.isEmpty()) {
            return "NOT_FOUND: No order exists with ID " + normalized;
        }
        OrderRecord order = opt.get();
        return "orderId=" + order.orderId()
                + ", customerId=" + order.customerId()
                + ", status=" + order.status()
                + ", totalAmount=" + order.totalAmount().toPlainString() + " " + order.currency()
                + ", daysSinceDelivery=" + order.daysSinceDelivery()
                + ", items=" + order.itemSummary();
    }

    @Tool(description = "List all orders belonging to a customer ID along with refund eligibility.")
    public String listCustomerOrders(
            @ToolParam(description = "Customer ID matching CUST-NAME, e.g., CUST-ACME") String customerId) {
        String normalized = normalize(customerId);
        if (!CUSTOMER_ID_PATTERN.matcher(normalized).matches()) {
            return "VALIDATION_ERROR: customerId must match CUST-XXXX (received: " + normalized + ")";
        }
        List<OrderRecord> matches = orderRepository.findByCustomerId(normalized);
        if (matches.isEmpty()) {
            return "NOT_FOUND: No orders found for customer " + normalized;
        }
        StringBuilder sb = new StringBuilder();
        for (OrderRecord order : matches) {
            OrderRecord.RefundEligibility elig = orderRepository.evaluateRefundEligibility(order.orderId());
            sb.append(order.orderId()).append(" | status=").append(order.status())
                    .append(" | amount=").append(order.totalAmount().toPlainString()).append(" ").append(order.currency())
                    .append(" | decision=").append(elig.decisionCode())
                    .append(" | needsApproval=").append(elig.requiresHumanApproval())
                    .append('\n');
        }
        return sb.toString().trim();
    }

    @Tool(description = "Evaluate deterministic refund eligibility, policy decision code, approval flag, and max refund amount.")
    public OrderRecord.RefundEligibility evaluateRefundEligibility(
            @ToolParam(description = "Exact order ID matching ORD-####, e.g., ORD-1002") String orderId) {
        return orderRepository.evaluateRefundEligibility(normalize(orderId));
    }

    private static String normalize(String input) {
        return input == null ? "" : input.trim().toUpperCase();
    }
}
