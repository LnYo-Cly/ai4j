package io.github.lnyocly.ai4j.harness.dispatch;

import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Result of a capability-tag and identity-package dispatch operation.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class DispatchResult {

    private ExecutionRecord execution;
    private String resolvedAgentId;
    private String resolvedSquadId;
    private String effectiveTargetModel;
    private int eligibleNodeCount;

    @Builder.Default
    private List<String> effectiveRequiredTags = new ArrayList<String>();

    @Builder.Default
    private List<DispatchCandidateMatch> candidates = new ArrayList<DispatchCandidateMatch>();

    /** Advisory cross-task / cross-edge write-surface overlaps detected at dispatch time (RFC #4998). */
    @Builder.Default
    private List<SurfaceOverlapAdvisory> surfaceOverlaps = new ArrayList<SurfaceOverlapAdvisory>();

    private boolean surfaceOverlapsTruncated;

    /** Pre-formatted bounded ({@code <= 8 KiB}) {@code <collisions>} XML block for worker prompt injection. */
    private String collisionContextXml;
}
