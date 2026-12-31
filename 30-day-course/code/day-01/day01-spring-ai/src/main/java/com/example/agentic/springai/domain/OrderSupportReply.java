package com.example.agentic.springai.domain;

/**
 * Strongly-typed structured output returned by both Spring AI (.entity())
 * and LangChain4j (@AiService return type).
 */
public record OrderSupportReply(
        String orderId,
        String summary,
        String recommendedAction,
        boolean requiresHumanApproval,
        String policyDecisionCode
) {}
