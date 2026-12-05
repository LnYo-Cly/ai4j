package io.github.lnyocly.ai4j.plugin.auth.directory;

/**
 * Runtime exception raised when an enterprise directory synchronization fails.
 *
 * <p>Error messages must never embed raw application secrets or access tokens.</p>
 */
public final class DirectorySyncException extends RuntimeException {

    public static final String ERROR_TENANT_NOT_CONFIGURED = "DIRECTORY_TENANT_NOT_CONFIGURED";
    public static final String ERROR_SECRET_MISSING = "DIRECTORY_SECRET_MISSING";
    public static final String ERROR_AUTH_FAILED = "DIRECTORY_AUTH_FAILED";
    public static final String ERROR_RATE_LIMITED = "DIRECTORY_RATE_LIMITED";
    public static final String ERROR_HTTP_ERROR = "DIRECTORY_HTTP_ERROR";
    public static final String ERROR_API_ERROR = "DIRECTORY_API_ERROR";
    public static final String ERROR_PAGE_LIMIT_EXCEEDED = "DIRECTORY_PAGE_LIMIT_EXCEEDED";
    public static final String ERROR_CLIENT_NOT_FOUND = "DIRECTORY_CLIENT_NOT_FOUND";

    private final String errorCode;
    private final String tenantId;
    private final int httpStatus;

    public DirectorySyncException(String errorCode, String tenantId, int httpStatus, String message) {
        this(errorCode, tenantId, httpStatus, message, null);
    }

    public DirectorySyncException(String errorCode,
                                  String tenantId,
                                  int httpStatus,
                                  String message,
                                  Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode == null ? ERROR_API_ERROR : errorCode;
        this.tenantId = tenantId;
        this.httpStatus = httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getTenantId() {
        return tenantId;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
