package io.github.lnyocly.ai4j.plugin.channel;

/**
 * Exception raised when outbound IM delivery or inbound webhook verification fails.
 */
public class ChannelTransportException extends RuntimeException {

    private final int httpStatus;
    private final String providerCode;

    public ChannelTransportException(String message) {
        this(message, 0, null, null);
    }

    public ChannelTransportException(String message, Throwable cause) {
        this(message, 0, null, cause);
    }

    public ChannelTransportException(int httpStatus, String message) {
        this(message, httpStatus, null, null);
    }

    public ChannelTransportException(String message, int httpStatus, String providerCode) {
        this(message, httpStatus, providerCode, null);
    }

    public ChannelTransportException(String message, int httpStatus, String providerCode, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.providerCode = providerCode;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getProviderCode() {
        return providerCode;
    }
}
