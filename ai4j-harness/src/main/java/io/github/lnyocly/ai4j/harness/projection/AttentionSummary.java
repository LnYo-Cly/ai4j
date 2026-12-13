package io.github.lnyocly.ai4j.harness.projection;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Human-attention budget summary quantifying pending waits, backlog depth,
 * and historical human response latency across a scope.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AttentionSummary {

    private String scopeKey;
    private int totalNeedsYouCount;
    private int openEscalationCount;
    private int openHumanWaitCount;
    private int pendingConsentCount;
    private int pendingReviewCount;
    private int pendingHandoffCount;
    private int blockedTaskCount;
    private long oldestOpenWaitAgeMs;
    private long answeredEscalationCount;
    private long averageResponseLatencyMs;
    private long p95ResponseLatencyMs;
    private long computedAtEpochMs;

    @Builder.Default
    private List<NeedsYouItem> topUrgentItems = new ArrayList<NeedsYouItem>();

    public AttentionSummary copy() {
        return HarnessJson.copy(this, AttentionSummary.class);
    }
}
