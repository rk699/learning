package com.example.agentic.week1.guard;

import com.example.agentic.week1.domain.OrderRecord;
import com.example.agentic.week1.domain.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Deterministic post-LLM integrity guard + qwen3 <think> tag sanitizer.
 * The LLM can NEVER flip requiresHumanApproval, policyDecisionCode, or maxRefundFormatted.
 */
@Component
public class TriageIntegrityGuard {

    private static final Logger log = LoggerFactory.getLogger(TriageIntegrityGuard.class);
    private static final Pattern THINK_BLOCK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern CODE_FENCE = Pattern.compile("(?s)^```(?:json)?\\s*(.*?)\\s*```$");

    private final OrderRepository orderRepository;

    public TriageIntegrityGuard(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public String cleanModelOutput(String raw) {
        if (raw == null) {
            return "";
        }
        String withoutThink = THINK_BLOCK.matcher(raw).replaceAll("").trim();
        var matcher = CODE_FENCE.matcher(withoutThink);
        return matcher.matches() ? matcher.group(1).trim() : withoutThink;
    }

    public OrderRecord.OrderTriageResult enforceAuthoritativePolicy(OrderRecord.OrderTriageResult draft) {
        OrderRecord.RefundEligibility truth = orderRepository.evaluateRefundEligibility(draft.orderId());
        String expectedRefund = truth.maxRefundAmount().toPlainString() + " " + truth.currency();

        boolean mismatch = draft.requiresHumanApproval() != truth.requiresHumanApproval()
                || !truth.decisionCode().equals(draft.policyDecisionCode())
                || !expectedRefund.equals(draft.maxRefundFormatted());

        if (mismatch) {
            log.warn("[IntegrityGuard] Overrode LLM output for {} | llmDecision={} truthDecision={} | llmApproval={} truthApproval={}",
                    truth.orderId(), draft.policyDecisionCode(), truth.decisionCode(),
                    draft.requiresHumanApproval(), truth.requiresHumanApproval());
        }

        return new OrderRecord.OrderTriageResult(
                truth.orderId(),
                draft.summary(),
                draft.recommendedAction(),
                truth.requiresHumanApproval(),
                truth.decisionCode(),
                expectedRefund,
                mismatch,
                draft.usedFallback());
    }

    public OrderRecord.OrderTriageResult deterministicFallback(String orderId) {
        OrderRecord.RefundEligibility truth = orderRepository.evaluateRefundEligibility(orderId);
        String nextStep = truth.eligible()
                ? (truth.requiresHumanApproval()
                    ? "Route refund request to a FINANCE_APPROVER for manual sign-off."
                    : "Queue refund request for standard review processing.")
                : "Inform the customer why the order is ineligible based on policy.";
        return new OrderRecord.OrderTriageResult(
                truth.orderId(),
                truth.reason(),
                nextStep,
                truth.requiresHumanApproval(),
                truth.decisionCode(),
                truth.maxRefundAmount().toPlainString() + " " + truth.currency(),
                false,
                true);
    }
}
