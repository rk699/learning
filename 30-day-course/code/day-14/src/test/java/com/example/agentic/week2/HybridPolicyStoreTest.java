package com.example.agentic.week2;

import com.example.agentic.week2.rag.HybridPolicyStore;
import com.example.agentic.week2.rag.RagModels;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class HybridPolicyStoreTest {

    private static float[] toyEmbed(String text) {
        String lower = text.toLowerCase();
        return new float[] {
                lower.contains("refund") ? 1.0f : 0.0f,
                lower.contains("shipping") ? 1.0f : 0.0f,
                lower.contains("warranty") ? 1.0f : 0.0f
        };
    }

    @Test
    void enforcesTenantAndRoleIsolationAndDeduplicatesChunks() {
        HybridPolicyStore store = new HybridPolicyStore();
        RagModels.PolicyDocument docA = new RagModels.PolicyDocument(
                "POL-ACME", "TENANT-A", Set.of("SUPPORT"),
                "Refund Policy", "SKU-901 refund window is 14 days for delivered items.");
        RagModels.PolicyDocument docB = new RagModels.PolicyDocument(
                "POL-SECRET", "TENANT-B", Set.of("ADMIN"),
                "Secret Policy", "SKU-901 refund override code is secret.");

        assertThat(store.ingest(docA, 200, 30, HybridPolicyStoreTest::toyEmbed)).isEqualTo(1);
        assertThat(store.ingest(docA, 200, 30, HybridPolicyStoreTest::toyEmbed)).isZero(); // SHA-256 dedup
        assertThat(store.ingest(docB, 200, 30, HybridPolicyStoreTest::toyEmbed)).isEqualTo(1);

        List<RagModels.ScoredChunk> tenantAResults = store.hybridSearch(
                "TENANT-A", "SUPPORT", "SKU-901 refund", toyEmbed("refund"), 3, 0.2);

        assertThat(tenantAResults).hasSize(1);
        assertThat(tenantAResults.get(0).chunk().chunkId()).isEqualTo("POL-ACME#c0");

        List<RagModels.ScoredChunk> wrongRole = store.hybridSearch(
                "TENANT-B", "SUPPORT", "SKU-901 refund", toyEmbed("refund"), 3, 0.2);
        assertThat(wrongRole).isEmpty();
    }

    @Test
    void verifiesInlineCitationsAndAbstainsOnHallucinatedSources() {
        HybridPolicyStore store = new HybridPolicyStore();
        store.ingest(new RagModels.PolicyDocument(
                "POL-01", "TENANT-A", Set.of("SUPPORT"),
                "Return Rules", "Refunds above 5000 INR require finance manager approval."),
                200, 20, HybridPolicyStoreTest::toyEmbed);

        List<RagModels.ScoredChunk> hits = store.hybridSearch(
                "TENANT-A", "SUPPORT", "refund approval", toyEmbed("refund"), 2, 0.2);

        RagModels.GroundedAnswer valid = store.verifyCitationsAndAbstain(
                "Large refunds require manager approval [POL-01#c0].", hits);
        assertThat(valid.abstained()).isFalse();
        assertThat(valid.verifiedCitations()).containsExactly("POL-01#c0");

        RagModels.GroundedAnswer hallucinated = store.verifyCitationsAndAbstain(
                "All refunds are instant [FAKE-99#c0].", hits);
        assertThat(hallucinated.abstained()).isTrue();
        assertThat(hallucinated.rejectedCitations()).containsExactly("FAKE-99#c0");
    }
}
