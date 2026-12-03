package io.github.lnyocly.ai4j.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * Per-hop diagnostic trace emitted by multi-hop RAG orchestration.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RagHopTrace {

    /** 1-based hop number (1 = initial retrieval, 2+ = bridge follow-up hops). */
    private int hop;

    /** Sub-queries executed during this hop. */
    @Builder.Default
    private List<String> queries = Collections.emptyList();

    /** Bridge entities discovered or carried into this hop. */
    @Builder.Default
    private List<String> bridgeEntities = Collections.emptyList();

    /** Total hits returned across all sub-queries in this hop before deduplication. */
    private int retrievedCount;

    /** Net-new unique hits contributed by this hop. */
    private int newHitCount;

    /** Distinct document IDs touched during this hop. */
    @Builder.Default
    private List<String> documentIds = Collections.emptyList();

    /** Whether the CRAG evidence gate judged accumulated evidence sufficient after this hop. */
    private boolean sufficient;

    /** Concise decision rationale or stop reason (e.g. sufficient, bridge_needed, no_new_evidence). */
    private String rationale;

    /** Total wall-clock latency of this hop (retrieval + optional gate evaluation) in milliseconds. */
    private long durationMs;
}
