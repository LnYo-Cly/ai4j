package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessValidationException;

/**
 * Exception raised when authentication fails or an authorization check is denied.
 */
public class HarnessAuthorizationException extends HarnessValidationException {

    public static final String ERROR_UNAUTHENTICATED = "AUTH_UNAUTHENTICATED";
    public static final String ERROR_FORBIDDEN = "AUTH_FORBIDDEN";
    public static final String ERROR_CROSS_TENANT_DENIED = "AUTH_CROSS_TENANT_DENIED";
    public static final String ERROR_SELF_REVIEW_DENIED = "AUTH_SELF_REVIEW_DENIED";
    public static final String ERROR_WORKER_PRIVILEGE_DENIED = "AUTH_WORKER_PRIVILEGE_DENIED";
    public static final String ERROR_INVALID_CREDENTIALS = "AUTH_INVALID_CREDENTIALS";
    public static final String ERROR_INVALID_TOKEN = "AUTH_INVALID_TOKEN";
    public static final String ERROR_TOKEN_EXPIRED = "AUTH_TOKEN_EXPIRED";
    public static final String ERROR_TOKEN_REVOKED = "AUTH_TOKEN_REVOKED";

    public HarnessAuthorizationException(String errorCode, String message) {
        super(errorCode == null || errorCode.trim().isEmpty() ? ERROR_FORBIDDEN : errorCode.trim(), message);
    }
}
