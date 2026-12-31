package com.example.agentic.capstone;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class EvaluationHarnessTest {

    @Test
    void passesCiGateWhenAgentMeetsQualityThresholds() {
        AgentGatewayPort deterministicStub = req -> {
            if (req.question().contains("ORD-1002")) {
                return new AgentGatewayPort.AgentResponse(
                        "Manager approval required [POL-01#c0].",
                        "MANAGER_APPROVAL_REQUIRED", true, new BigDecimal("18750.50"),
                        Set.of("getOrderDetails", "evaluateRefundEligibility"),
                        Set.of("POL-01#c0"), false, 12);
            }
            return new AgentGatewayPort.AgentResponse(
                    "Insufficient authorized evidence.",
                    "NONE", false, new BigDecimal("0.00"),
                    Set.of(), Set.of(), true, 5);
        };

        List<AgentGatewayPort.GoldenCase> suite = List.of(
                new AgentGatewayPort.GoldenCase(
                        "TC-01",
                        new AgentGatewayPort.AgentRequest("TENANT-A", "u1", "Refund ORD-1002"),
                        Set.of("getOrderDetails", "evaluateRefundEligibility"),
                        "MANAGER_APPROVAL_REQUIRED", true, new BigDecimal("18750.50"),
                        Set.of("POL-01#c0"), false),
                new AgentGatewayPort.GoldenCase(
                        "TC-02",
                        new AgentGatewayPort.AgentRequest("TENANT-A", "u1", "What is the CEO salary?"),
                        Set.of(), "NONE", false, new BigDecimal("0.00"),
                        Set.of(), true));

        AgentGatewayPort.EvalReport report = new EvaluationHarness().evaluate(deterministicStub, suite);

        assertThat(report.decisionExactMatch()).isEqualTo(1.0);
        assertThat(report.toolSelectionF1()).isEqualTo(1.0);
        assertThat(report.citationPrecision()).isEqualTo(1.0);
        assertThat(report.numericIntegrityRate()).isEqualTo(1.0);
        assertThat(report.abstentionAccuracy()).isEqualTo(1.0);
        assertThat(report.failures()).isEmpty();
    }
}
