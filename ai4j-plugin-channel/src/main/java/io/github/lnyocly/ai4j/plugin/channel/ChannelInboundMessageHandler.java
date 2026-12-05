package io.github.lnyocly.ai4j.plugin.channel;

/**
 * Callback invoked by a {@link ChannelInboundReceiver} when an inbound message or card action arrives.
 */
@FunctionalInterface
public interface ChannelInboundMessageHandler {

    void onMessage(ChannelInboundMessage message);
}
