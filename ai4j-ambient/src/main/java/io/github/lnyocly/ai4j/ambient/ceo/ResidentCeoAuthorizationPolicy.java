package io.github.lnyocly.ai4j.ambient.ceo;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Strict three-tier fail-closed authorization matrix for a project-isolated Resident CEO.
 *
 * <ul>
 *   <li><strong>Tier 0</strong> ({@code peer_ask}, {@code peer_reply}, {@code runtime_steer}):
 *       automatic, except {@code runtime_steer} is restricted to the same-owner lease — any
 *       foreign owner lease is rejected fail-closed with {@link #REASON_FOREIGN_LEASE_BLOCKED}.</li>
 *   <li><strong>Tier 1</strong> ({@code promote_and_dispatch}, {@code start_and_dispatch_existing},
 *       {@code doc_sync_plan}, {@code archive_or_cancel_unleased}): auto-allowed only when the
 *       profile is {@code approval-gated}, the sender is trusted with {@code auto-delegate}, and
 *       there is no high-confidence write-surface overlap; otherwise routed to a
 *       {@link ResidentCeoProposal} awaiting human approval.</li>
 *   <li><strong>Tier 2</strong> ({@code merge_pr}, {@code task_complete}, {@code review_consent},
 *       {@code force_takeover}, {@code modify_ci_gate}): permanently fail-closed denied regardless
 *       of policy mode or trusted-sender whitelist.</li>
 * </ul>
 */
public final class ResidentCeoAuthorizationPolicy {

    public static final String REASON_FOREIGN_LEASE_BLOCKED = ResidentCeoAuthorizationDecision.REASON_FOREIGN_LEASE_BLOCKED;

    private final AtomicLong proposalSequence = new AtomicLong(0L);

    public ResidentCeoAuthorizationDecision evaluate(ResidentCeoAction action,
                                                     ResidentCeoProfile profile,
                                                     ResidentCeoActionContext context) {
        if (action == null || profile == null || context == null) {
            return ResidentCeoAuthorizationDecision.deny(action,
                    ResidentCeoAuthorizationDecision.REASON_INVALID_REQUEST,
                    "action, profile and context are required");
        }
        if (!profile.isReadOnlySandbox()) {
            return ResidentCeoAuthorizationDecision.deny(action,
                    ResidentCeoAuthorizationDecision.REASON_SANDBOX_VIOLATION,
                    "Resident CEO must run as a read-only sandbox with MCP disabled");
        }
        if (action.isTier2()) {
            return ResidentCeoAuthorizationDecision.deny(action,
                    ResidentCeoAuthorizationDecision.REASON_TIER2_DENIED,
                    "Tier 2 action '" + action.wireValue() + "' is permanently denied for Resident CEO");
        }
        if (action.isTier0()) {
            return evaluateTier0(action, profile, context);
        }
        return evaluateTier1(action, profile, context);
    }

    private ResidentCeoAuthorizationDecision evaluateTier0(ResidentCeoAction action,
                                                           ResidentCeoProfile profile,
                                                           ResidentCeoActionContext context) {
        if (action == ResidentCeoAction.RUNTIME_STEER) {
            String ownerPerson = AmbientSupport.trimToNull(context.getLeaseOwnerPersonId());
            String profilePerson = AmbientSupport.trimToNull(profile.getPersonId());
            if (ownerPerson == null || profilePerson == null
                    || !ownerPerson.toLowerCase(Locale.ROOT).equals(profilePerson.toLowerCase(Locale.ROOT))) {
                return ResidentCeoAuthorizationDecision.deny(action, REASON_FOREIGN_LEASE_BLOCKED,
                        "runtime_steer is restricted to the same-owner lease (profile person '"
                                + profilePerson + "', lease owner '" + ownerPerson + "')");
            }
        }
        return ResidentCeoAuthorizationDecision.allow(action,
                ResidentCeoAuthorizationDecision.REASON_ALLOWED,
                "Tier 0 action '" + action.wireValue() + "' auto-allowed");
    }

    private ResidentCeoAuthorizationDecision evaluateTier1(ResidentCeoAction action,
                                                           ResidentCeoProfile profile,
                                                           ResidentCeoActionContext context) {
        if (profile.getPolicy() != ResidentCeoPolicyMode.APPROVAL_GATED) {
            return pending(action, profile, context,
                    ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_ADVISORY,
                    "advisory-only policy routes Tier 1 action '" + action.wireValue() + "' to approval");
        }
        String sender = AmbientSupport.trimToNull(context.getSenderActorId());
        ResidentCeoTrustedSender trusted = profile.findTrustedSender(sender);
        if (trusted == null || trusted.getTrustLevel() != ResidentCeoSenderTrust.AUTO_DELEGATE) {
            return pending(action, profile, context,
                    ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_UNTRUSTED,
                    "sender '" + sender + "' is not whitelisted for auto-delegate");
        }
        if (context.isHighConfidenceSurfaceOverlap()) {
            return pending(action, profile, context,
                    ResidentCeoAuthorizationDecision.REASON_PENDING_APPROVAL_OVERLAP,
                    "high-confidence write-surface overlap blocks auto-dispatch for '" + action.wireValue() + "'");
        }
        return ResidentCeoAuthorizationDecision.allow(action,
                ResidentCeoAuthorizationDecision.REASON_TRUSTED_AUTO_DELEGATE,
                "trusted sender '" + sender + "' auto-delegates Tier 1 action '" + action.wireValue() + "'");
    }

    private ResidentCeoAuthorizationDecision pending(ResidentCeoAction action,
                                                     ResidentCeoProfile profile,
                                                     ResidentCeoActionContext context,
                                                     String reasonCode,
                                                     String message) {
        ResidentCeoProposal proposal = ResidentCeoProposal.builder()
                .proposalId(profile.key() + "#proposal-" + proposalSequence.incrementAndGet())
                .projectId(profile.getProjectId())
                .personId(profile.getPersonId())
                .action(action)
                .requesterActorId(AmbientSupport.trimToNull(context.getSenderActorId()))
                .targetRef(AmbientSupport.trimToNull(context.getTargetRef()))
                .summary(AmbientSupport.trimToNull(context.getSummary()))
                .reason(reasonCode)
                .status(ResidentCeoProposal.STATUS_PENDING_APPROVAL)
                .createdAtEpochMs(System.currentTimeMillis())
                .build();
        return ResidentCeoAuthorizationDecision.pendingApproval(action, reasonCode, message, proposal);
    }
}
