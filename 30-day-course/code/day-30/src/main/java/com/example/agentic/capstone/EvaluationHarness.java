package com.example.agentic.capstone;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic CI evaluation harness scoring any AgentGatewayPort implementation
 * across accuracy, tool F1, citation precision, numeric integrity, and abstention.
 */
public class EvaluationHarness {

    public AgentGatewayPort.EvalReport evaluate(
            AgentGatewayPort agent,
            List<AgentGatewayPort.GoldenCase> goldenCases) {
        if (goldenCases.isEmpty()) {
            throw new IllegalArgumentException("goldenCases must not be empty");
        }

        int decisionMatches = 0;
        int numericMatches = 0;
        int abstentionMatches = 0;
        double totalToolF1 = 0.0;
        int totalCitationsPredicted = 0;
        int validCitationsPredicted = 0;
        List<String> failures = new ArrayList<>();

        for (AgentGatewayPort.GoldenCase tc : goldenCases) {
            AgentGatewayPort.AgentResponse actual = agent.handle(tc.request());

            if (tc.expectedDecisionCode().equals(actual.policyDecisionCode())
                    && tc.expectedApproval() == actual.requiresHumanApproval()) {
                decisionMatches++;
            } else {
                failures.add(tc.id() + ": decision mismatch expected=" + tc.expectedDecisionCode()
                        + "/" + tc.expectedApproval() + " actual=" + actual.policyDecisionCode()
                        + "/" + actual.requiresHumanApproval());
            }

            if (tc.expectedAmount().compareTo(actual.authoritativeAmount()) == 0) {
                numericMatches++;
            } else {
                failures.add(tc.id() + ": amount mismatch expected=" + tc.expectedAmount()
                        + " actual=" + actual.authoritativeAmount());
            }

            if (tc.shouldAbstain() == actual.abstained()) {
                abstentionMatches++;
            } else {
                failures.add(tc.id() + ": abstention mismatch expected=" + tc.shouldAbstain()
                        + " actual=" + actual.abstained());
            }

            totalToolF1 += f1(tc.expectedTools(), actual.toolsInvoked());

            for (String cited : actual.citations()) {
                totalCitationsPredicted++;
                if (tc.expectedCitations().contains(cited)) {
                    validCitationsPredicted++;
                }
            }
        }

        int n = goldenCases.size();
        double citationPrecision = totalCitationsPredicted == 0
                ? 1.0
                : (double) validCitationsPredicted / totalCitationsPredicted;

        return new AgentGatewayPort.EvalReport(
                n,
                (double) decisionMatches / n,
                totalToolF1 / n,
                citationPrecision,
                (double) numericMatches / n,
                (double) abstentionMatches / n,
                failures);
    }

    private static double f1(Set<String> expected, Set<String> actual) {
        if (expected.isEmpty() && actual.isEmpty()) {
            return 1.0;
        }
        Set<String> intersection = new HashSet<>(expected);
        intersection.retainAll(actual);
        if (intersection.isEmpty()) {
            return 0.0;
        }
        double precision = (double) intersection.size() / actual.size();
        double recall = (double) intersection.size() / expected.size();
        return (2.0 * precision * recall) / (precision + recall);
    }
}
