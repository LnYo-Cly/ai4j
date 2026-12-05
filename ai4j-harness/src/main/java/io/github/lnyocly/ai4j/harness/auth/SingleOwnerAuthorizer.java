package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.TenantContext;

/**
 * Zero-configuration single-owner {@link HarnessAuthorizer} for local / single-machine deployments.
 *
 * <p>Always executes {@link KernelGovernanceGuard#checkInvariants(AuthorizationRequest)} first,
 * so cross-tenant isolation, no-self-review, and {@link TenantRole#WORKER_NODE} minimal privilege
 * remain strictly enforced even in local mode.</p>
 */
public final class SingleOwnerAuthorizer implements HarnessAuthorizer {

    private final String expectedTenantId;

    /** Creates a zero-config authorizer accepting any valid tenant matched by the principal. */
    public SingleOwnerAuthorizer() {
        this(null);
    }

    /** Creates a single-owner authorizer pinned to a single local tenant id. */
    public SingleOwnerAuthorizer(String expectedTenantId) {
        this.expectedTenantId = expectedTenantId == null || expectedTenantId.trim().isEmpty()
                ? null : TenantContext.normalizeTenantId(expectedTenantId);
    }

    @Override
    public AuthorizationDecision evaluate(AuthorizationRequest request) {
        AuthorizationDecision kernelDenial = KernelGovernanceGuard.checkInvariants(request);
        if (kernelDenial != null) {
            return kernelDenial;
        }
        String targetTenant = TenantContext.normalizeTenantId(request.getTargetTenantId());
        if (expectedTenantId != null && !expectedTenantId.equals(targetTenant)) {
            return AuthorizationDecision.denyByKernelGuard(
                    HarnessAuthorizationException.ERROR_CROSS_TENANT_DENIED,
                    "single-owner instance is pinned to tenant '" + expectedTenantId
                            + "' and denies tenant '" + targetTenant + "'");
        }
        AuthPrincipal principal = request.getPrincipal();
        if (principal.isWorkerNode()) {
            // Worker node actions were already constrained to the minimal allowed subset by KernelGovernanceGuard.
            return AuthorizationDecision.allow("worker-node minimal execution action permitted");
        }
        if (principal.getRoles().size() == 1 && principal.hasRole(TenantRole.OBSERVER)) {
            AuthAction action = request.getAction();
            if (action == AuthAction.READ_LEDGER || action == AuthAction.READ_DIRECTORY
                    || action == AuthAction.READ_NODES || action == AuthAction.READ_PEER_INBOX) {
                return AuthorizationDecision.allow("observer read action permitted");
            }
            return AuthorizationDecision.deny(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "OBSERVER principal cannot perform write action " + action.name());
        }
        return AuthorizationDecision.allow("single-owner authorized");
    }
}
