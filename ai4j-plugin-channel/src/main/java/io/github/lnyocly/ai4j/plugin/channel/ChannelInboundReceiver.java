package io.github.lnyocly.ai4j.plugin.channel;

/**
 * Outbound no-public-IP long-connection receiver (long polling, Stream WebSocket, or binary WS)
 * for an IM channel.
 */
public interface ChannelInboundReceiver {

    String channelId();

    void start(ChannelInboundMessageHandler handler);

    void stop();

    boolean isRunning();

    ReceiverStatus status();

    default ChannelReceiverHealth health() {
        return ChannelReceiverHealth.builder()
                .channelId(channelId())
                .status(status())
                .build();
    }
}
