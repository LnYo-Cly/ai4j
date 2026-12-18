package io.github.lnyocly.ai4j.ambient.ceo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Pending human approval proposal emitted for a Tier 1 action that cannot auto-execute. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoProposal {

    public static final String STATUS_PENDING_APPROVAL = "PENDING_APPROVAL";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";

    private String proposalId;
    private String projectId;
    private String personId;
    private ResidentCeoAction action;
    private String requesterActorId;
    private String targetRef;
    private String summary;
    private String reason;
    @Builder.Default
    private String status = STATUS_PENDING_APPROVAL;
    private long createdAtEpochMs;
    private String rejectionReason;
    private String decidedByActorId;
    private long decidedAtEpochMs;
    private String approvedTargetNodeId;
    private String approvedAgentId;
}
