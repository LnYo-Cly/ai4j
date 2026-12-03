package io.github.lnyocly.ai4j.rag.multihop;

/**
 * SPI for CRAG evidence sufficiency gating and cross-document bridge query extraction.
 */
public interface MultiHopBridgePlanner {

    /**
     * Evaluates the evidence accumulated so far and decides whether retrieval can stop
     * early ({@link MultiHopDecision#isSufficient()}) or should execute follow-up bridge
     * queries in the next hop.
     */
    MultiHopDecision planNextHop(MultiHopPlanRequest request) throws Exception;
}
