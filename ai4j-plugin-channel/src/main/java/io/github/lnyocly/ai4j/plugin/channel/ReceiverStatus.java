package io.github.lnyocly.ai4j.plugin.channel;

/**
 * Lifecycle and connection state for an outbound long-connection IM receiver.
 */
public enum ReceiverStatus {
    STOPPED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}
