package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.ChannelEndpoint;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.ChannelType;
import io.github.lnyocly.ai4j.extension.Disposable;

/**
 * Bidirectional IM endpoint adapter bridging platform REST/webhook APIs with {@link ChannelGateway}.
 */
public interface ChannelEndpointAdapter extends ChannelEndpoint.ChannelTransport {

    String endpointId();

    ChannelType channelType();

    ChannelEndpoint toChannelEndpoint();

    default Disposable registerOn(ChannelGateway gateway) {
        if (gateway == null) {
            throw new IllegalArgumentException("channelGateway must not be null");
        }
        return gateway.registerEndpoint(toChannelEndpoint());
    }

    default WebhookResponse handleWebhook(WebhookRequest request, ChannelGateway gateway) {
        return WebhookResponse.builder()
                .statusCode(405)
                .eventKind(WebhookResponse.EventKind.INVALID_REQUEST)
                .body("{\"error\":\"webhook not supported by endpoint\"}")
                .build();
    }
}
