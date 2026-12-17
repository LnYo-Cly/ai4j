package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.Locale;

/**
 * Unbypassable kernel governance guard enforcing Harness security iron laws
 * before any authorizer implementation or external plugin evaluates permissions.
 *
 * <p>Enforced invariants (cannot be relaxed by any plugin):</p>
 * <ol>
 *   <li>Strict tenant fence: cross-tenant access or thread-bound {@link TenantContext}
 *       mismatch is unconditionally denied ({@code AUTH_CROSS_TENANT_DENIED}).</li>
 *   <li>No self-review: the submitter of a submission cannot review it
 *       ({@code AUTH_SELF_REVIEW_DENIED}). Owner consent and task completion are
 *       governed at the ledger layer ({@code VersionedGovernanceSupport}) where the
 *       human owner identity is distinguished from the execution Agent/Worker identity.</li>
 *   <li>{@link TenantRole#WORKER_NODE} minimal privilege: worker node identities may submit
 *       independent read-only review reports but cannot unregister/manage other nodes, approve
 *       high-risk decisions/escalations/consents, complete tasks, or send PeerInbox messages,
 *       even if additional roles were attached ({@code AUTH_WORKER_PRIVILEGE_DENIED}).</li>
 * </ol>
 */
public final class KernelGovernanceGuard {

    private static final String[] ACTOR_PREFIXES = new String[]{
            "human:", "owner:", "agent:", "worker:", "user:", "system:", "unknown:",
            "fleet-node:", "fleet-worker:", "edge-worker:", "node:"
    };

    private KernelGovernanceGuard() {
    }

    /**
     * Checks all kernel invariants for {@code request}.
     *
     * @return {@code null} when all kernel invariants pass and evaluation may proceed,
     *         or a kernel-enforced denial {@link AuthorizationDecision} when any invariant is violated.
     */
    public static AuthorizationDecision checkInvariants(AuthorizationRequest request) {
        if (request == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "authorization request is required");
        }
        AuthPrincipal principal = request.getPrincipal();
        if (principal == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_UNAUTHENTICATED,
                    "authenticated principal is required");
        }
        AuthAction action = request.getAction();
        if (action == null) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "authorization action is required");
        }
        if (principal.isExpired(HarnessSupport.now())) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_TOKEN_EXPIRED,
                    "principal credentials have expired: " + principal.getPrincipalId());
        }

        // Iron Law 1: Strict cross-tenant hard fence
        String targetTenantId;
        try {
            targetTenantId = TenantContext.normalizeTenantId(request.getTargetTenantId());
        } catch (HarnessValidationException invalidTenant) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "valid targetTenantId is required: " + invalidTenant.getMessage());
        }
        if (!targetTenantId.equals(principal.getTenantId())) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "cross-tenant access denied: principal tenant '" + principal.getTenantId()
                            + "' cannot access target tenant '" + targetTenantId + "'");
        }
        String boundTenant = TenantContext.currentTenantId();
        if (boundTenant != null && !boundTenant.trim().isEmpty()
                && !targetTenantId.equals(boundTenant.trim())) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "thread TenantContext '" + boundTenant.trim()
                            + "' does not match target tenant '" + targetTenantId + "'");
        }

        // Iron Law 2: Submitter cannot self-review (owner consent/completion separation is
        // enforced by VersionedGovernanceSupport.assertIndependentConsenter/Completer).
        if (action.isSelfReviewSensitive()) {
            String submitter = request.getSubmitterPrincipalId();
            if (submitter != null && isSameActor(principal.getPrincipalId(), submitter)) {
                return AuthorizationDecision.denyByKernelGuard(
                        HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED,
                        "submitter '" + submitter + "' cannot perform " + action.name()
                                + " on their own submission");
            }
        }

        // Iron Law 3: WORKER_NODE minimal privilege (cannot be bypassed by attaching admin roles)
        if (principal.isWorkerNode()) {
            if (!action.isWorkerNodeAllowed()) {
                return AuthorizationDecision.denyByKernelGuard(
                        HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                        "WORKER_NODE principal '" + principal.getPrincipalId()
                                + "' is forbidden from privileged action " + action.name());
            }
            String targetNodeId = request.getTargetNodeId();
            if (targetNodeId != null) {
                String ownNodeId = principal.getNodeId();
                if (ownNodeId == null || !ownNodeId.equals(targetNodeId)) {
                    return AuthorizationDecision.denyByKernelGuard(
                            HarnessAuthorizationException.ERROR_WORKER_PRIVILEGE_DENIED,
                            "WORKER_NODE '" + (ownNodeId == null ? principal.getPrincipalId() : ownNodeId)
                                    + "' cannot operate on another node '" + targetNodeId + "'");
                }
            }
        }

        return null;
    }

    /**
     * Wraps any {@link HarnessAuthorizer} (including external plugins) so that
     * {@link #checkInvariants(AuthorizationRequest)} always runs first and cannot be overridden.
     */
    public static HarnessAuthorizer wrap(HarnessAuthorizer delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate HarnessAuthorizer must not be null");
        }
        if (delegate instanceof GuardedAuthorizer) {
            return delegate;
        }
        return new GuardedAuthorizer(delegate);
    }

    /**
     * Unwraps a guarded {@link HarnessAuthorizer} if its underlying delegate matches {@code targetType}.
     */
    public static <T extends HarnessAuthorizer> T unwrap(HarnessAuthorizer authorizer, Class<T> targetType) {
        if (authorizer == null || targetType == null) {
            return null;
        }
        if (targetType.isInstance(authorizer)) {
            return targetType.cast(authorizer);
        }
        if (authorizer instanceof GuardedAuthorizer) {
            HarnessAuthorizer inner = ((GuardedAuthorizer) authorizer).delegate;
            if (targetType.isInstance(inner)) {
                return targetType.cast(inner);
            }
        }
        return null;
    }

    static boolean isSameActor(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        String a = left.trim();
        String b = right.trim();
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        String canonA = stripActorPrefix(a);
        String canonB = stripActorPrefix(b);
        return !canonA.isEmpty() && canonA.equalsIgnoreCase(canonB);
    }

    private static String stripActorPrefix(String value) {
        String current = value.trim();
        boolean stripped = true;
        while (stripped && !current.isEmpty()) {
            stripped = false;
            String lower = current.toLowerCase(Locale.ROOT);
            for (String prefix : ACTOR_PREFIXES) {
                if (lower.startsWith(prefix)) {
                    current = current.substring(prefix.length()).trim();
                    stripped = true;
                    break;
                }
            }
        }
        return current;
    }

    private static final class GuardedAuthorizer implements HarnessAuthorizer {

        private final HarnessAuthorizer delegate;

        private GuardedAuthorizer(HarnessAuthorizer delegate) {
            this.delegate = delegate;
        }

        @Override
        public AuthorizationDecision evaluate(AuthorizationRequest request) {
            AuthorizationDecision kernelDenial = KernelGovernanceGuard.checkInvariants(request);
            if (kernelDenial != null) {
                return kernelDenial;
            }
            AuthorizationDecision decision = delegate.evaluate(request);
            if (decision == null) {
                return AuthorizationDecision.deny(
                        HarnessAuthorizationException.ERROR_FORBIDDEN,
                        "delegate authorizer returned null decision");
            }
            return decision;
        }
    }
}
