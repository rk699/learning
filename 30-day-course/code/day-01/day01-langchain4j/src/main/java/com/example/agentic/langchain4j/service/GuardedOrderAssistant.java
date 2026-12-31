package com.example.agentic.langchain4j.service;

import com.example.agentic.langchain4j.domain.OrderSupportReply;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * Plain interface (deliberately WITHOUT @AiService) built programmatically in ManualModelConfig
 * using AiServices.builder(...) so we can enforce maxToolCallingRoundTrips and a custom
 * hallucinatedToolNameStrategy.
 */
public interface GuardedOrderAssistant {

    @SystemMessage("""
            You are an enterprise B2B order support triage assistant.
            Rules:
            1. Always call getOrderDetails and evaluateRefundEligibility before answering.
            2. Never invent order statuses, amounts, currencies, or policy decisions.
            3. Copy policyDecisionCode and requiresHumanApproval faithfully from evaluateRefundEligibility.
            4. Keep summary concise (1-2 sentences) and factual.
            5. Recommend safe next steps only; you cannot execute refunds yourself.
            """)
    @UserMessage("Customer support request: {{question}}")
    OrderSupportReply assist(@V("question") String question);
}
