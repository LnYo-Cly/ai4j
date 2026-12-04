package io.github.lnyocly.ai4j.harness.auth;

/**
 * Pure Java 8 SPI for evaluating Harness authorization requests.
 *
 * <p>All authorization decisions remain strictly subordinate to {@link KernelGovernanceGuard};
 * callers wiring external authorizer plugins should wrap them via
 * {@link KernelGovernanceGuard#wrap(HarnessAuthorizer)}.</p>
 */
public interface HarnessAuthorizer {

    /** Evaluates the request and returns an allow/deny {@link AuthorizationDecision}. */
    AuthorizationDecision evaluate(AuthorizationRequest request);

    /** Evaluates the request and throws {@link HarnessAuthorizationException} when denied. */
    default void check(AuthorizationRequest request) {
        AuthorizationDecision decision = evaluate(request);
        if (decision == null || !decision.isAllowed()) {
            String code = decision == null
                    ? HarnessAuthorizationException.ERROR_FORBIDDEN : decision.getErrorCode();
            String reason = decision == null
                    ? "authorization denied" : decision.getReason();
            throw new HarnessAuthorizationException(code, reason);
        }
    }
}
