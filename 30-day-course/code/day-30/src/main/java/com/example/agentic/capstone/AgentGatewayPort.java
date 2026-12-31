package com.example.agentic.capstone;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * Hexagonal port decoupling enterprise domain workflows from Spring AI,
 * LangChain4j, or a custom RestClient orchestrator.
 */
public interface AgentGatewayPort {

    AgentResponse handle(AgentRequest request);

    record AgentRequest(String tenantId, String actorId, String question) {}

    record AgentResponse(
            String answer,
            String policyDecisionCode,
            boolean requiresHumanApproval,
            BigDecimal authoritativeAmount,
            Set<String> toolsInvoked,
            Set<String> citations,
            boolean abstained,
            long latencyMs
    ) {}

    record GoldenCase(
            String id,
            AgentRequest request,
            Set<String> expectedTools,
            String expectedDecisionCode,
            boolean expectedApproval,
            BigDecimal expectedAmount,
            Set<String> expectedCitations,
            boolean shouldAbstain
    ) {}

    record EvalReport(
            int totalCases,
            double decisionExactMatch,
            double toolSelectionF1,
            double citationPrecision,
            double numericIntegrityRate,
            double abstentionAccuracy,
            List<String> failures
    ) {}
}
