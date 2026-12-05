package io.github.lnyocly.ai4j.rag.multihop;

import io.github.lnyocly.ai4j.rag.RagHit;
import io.github.lnyocly.ai4j.rag.RagResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Input snapshot passed to {@link MultiHopBridgePlanner#planNextHop(MultiHopPlanRequest)}
 * after each retrieval hop.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MultiHopPlanRequest {

    private String originalQuery;

    /** 1-based hop index that just completed. */
    private int currentHop;

    private int maxHops;

    private int maxFollowUpQueries;

    @Builder.Default
    private List<RagHit> accumulatedHits = Collections.emptyList();

    @Builder.Default
    private List<String> executedQueries = Collections.emptyList();

    @Builder.Default
    private List<String> discoveredEntities = Collections.emptyList();

    private RagResult latestResult;
}
