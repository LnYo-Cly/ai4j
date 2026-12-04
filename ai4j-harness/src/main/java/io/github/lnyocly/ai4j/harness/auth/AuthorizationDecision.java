package io.github.lnyocly.ai4j.harness.auth;

import java.util.Objects;

/**
 * Immutable result of evaluating an {@link AuthorizationRequest}.
 */
public final class AuthorizationDecision {

    private final boolean allowed;
    private final String errorCode;
    private final String reason;
    private final boolean enforcedByKernelGuard;

    private AuthorizationDecision(boolean allowed,
                                  String errorCode,
                                  String reason,
                                  boolean enforcedByKernelGuard) {
        this.allowed = allowed;
        this.errorCode = errorCode;
        this.reason = reason;
        this.enforcedByKernelGuard = enforcedByKernelGuard;
    }

    public static AuthorizationDecision allow(String reason) {
        return new AuthorizationDecision(true, null, reason == null ? "allowed" : reason, false);
    }

    public static AuthorizationDecision deny(String errorCode, String reason) {
        return new AuthorizationDecision(false,
                errorCode == null || errorCode.trim().isEmpty()
                        ? HarnessAuthorizationException.ERROR_FORBIDDEN : errorCode.trim(),
                reason == null ? "authorization denied" : reason,
                false);
    }

    public static AuthorizationDecision denyByKernelGuard(String errorCode, String reason) {
        return new AuthorizationDecision(false,
                errorCode == null || errorCode.trim().isEmpty()
                        ? HarnessAuthorizationException.ERROR_FORBIDDEN : errorCode.trim(),
                reason == null ? "denied by kernel governance invariant" : reason,
                true);
    }

    public boolean isAllowed() {
        return allowed;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getReason() {
        return reason;
    }

    public boolean isEnforcedByKernelGuard() {
        return enforcedByKernelGuard;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AuthorizationDecision)) {
            return false;
        }
        AuthorizationDecision that = (AuthorizationDecision) o;
        return allowed == that.allowed
                && enforcedByKernelGuard == that.enforcedByKernelGuard
                && Objects.equals(errorCode, that.errorCode)
                && Objects.equals(reason, that.reason);
    }

    @Override
    public int hashCode() {
        return Objects.hash(allowed, errorCode, reason, enforcedByKernelGuard);
    }

    @Override
    public String toString() {
        return "AuthorizationDecision{allowed=" + allowed + ", errorCode='" + errorCode
                + "', reason='" + reason + "', enforcedByKernelGuard=" + enforcedByKernelGuard + "}";
    }
}
