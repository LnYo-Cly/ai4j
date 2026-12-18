package io.github.lnyocly.ai4j.ambient.ceo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Decision emitted by {@link ResidentCeoAuthorizationPolicy}. */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ResidentCeoAuthorizationDecision {

    public static final String REASON_ALLOWED = "allowed";
    public static final String REASON_TIER2_DENIED = "tier2_permanently_denied";
    public static final String REASON_FOREIGN_LEASE_BLOCKED = "foreign_lease_blocked";
    public static final String REASON_SANDBOX_VIOLATION = "sandbox_violation";
    public static final String REASON_INVALID_REQUEST = "invalid_request";
    public static final String REASON_PENDING_APPROVAL_ADVISORY = "pending_approval_advisory_only";
    public static final String REASON_PENDING_APPROVAL_UNTRUSTED = "pending_approval_untrusted_sender";
    public static final String REASON_PENDING_APPROVAL_OVERLAP = "pending_approval_surface_overlap";
    public static final String REASON_TRUSTED_AUTO_DELEGATE = "trusted_sender_auto_delegate";

    private boolean allowed;
    private boolean requiresApproval;
    private int tier;
    private ResidentCeoAction action;
    private String reasonCode;
    private String message;
    private ResidentCeoProposal proposal;

    public static ResidentCeoAuthorizationDecision allow(ResidentCeoAction action, String reasonCode, String message) {
        return ResidentCeoAuthorizationDecision.builder()
                .allowed(true)
                .requiresApproval(false)
                .tier(action == null ? -1 : action.tier())
                .action(action)
                .reasonCode(reasonCode)
                .message(message)
                .build();
    }

    public static ResidentCeoAuthorizationDecision deny(ResidentCeoAction action, String reasonCode, String message) {
        return ResidentCeoAuthorizationDecision.builder()
                .allowed(false)
                .requiresApproval(false)
                .tier(action == null ? -1 : action.tier())
                .action(action)
                .reasonCode(reasonCode)
                .message(message)
                .build();
    }

    public static ResidentCeoAuthorizationDecision pendingApproval(ResidentCeoAction action,
                                                                   String reasonCode,
                                                                   String message,
                                                                   ResidentCeoProposal proposal) {
        return ResidentCeoAuthorizationDecision.builder()
                .allowed(false)
                .requiresApproval(true)
                .tier(action == null ? -1 : action.tier())
                .action(action)
                .reasonCode(reasonCode)
                .message(message)
                .proposal(proposal)
                .build();
    }
}
