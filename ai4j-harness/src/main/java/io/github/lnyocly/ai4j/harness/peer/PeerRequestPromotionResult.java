package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.SurfaceOverlapAdvisory;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Outcome of promoting a {@code PeerRequest} into a formal Harness task.
 *
 * <p>When high-confidence write-surface overlap exists and automatic dependency
 * insertion is not allowed, promotion is blocked and the request is routed to a
 * {@code PENDING_APPROVAL} proposal ({@link #OUTCOME_PENDING_APPROVAL}).</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerRequestPromotionResult {

    public static final String OUTCOME_PROMOTED = "PROMOTED";
    public static final String OUTCOME_PENDING_APPROVAL = "PENDING_APPROVAL";

    private String outcome;
    private String requestId;
    private String promotedTaskId;
    @Builder.Default
    private List<String> dependsOnTaskIds = new ArrayList<String>();
    @Builder.Default
    private List<SurfaceOverlapAdvisory> highConfidenceOverlaps = new ArrayList<SurfaceOverlapAdvisory>();
    private String message;

    public boolean isPromoted() {
        return OUTCOME_PROMOTED.equals(outcome);
    }

    public boolean isPendingApproval() {
        return OUTCOME_PENDING_APPROVAL.equals(outcome);
    }
}
