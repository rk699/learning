package com.example.agentic.langchain4j.domain;

/**
 * Strongly-typed structured output returned automatically by LangChain4j @AiService proxies.
 */
public record OrderSupportReply(
        String orderId,
        String summary,
        String recommendedAction,
        boolean requiresHumanApproval,
        String policyDecisionCode
) {}
