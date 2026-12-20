package io.github.lnyocly.ai4j.cli.rpc;

/** Domain error carrying an HTTP status and stable machine-readable error code. */
final class DaSessionException extends RuntimeException {
    final int status;
    final String errorCode;

    DaSessionException(int status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }
}
