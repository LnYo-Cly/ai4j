package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Container-neutral HTTP response and dispatch outcome emitted by channel webhook handlers.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class WebhookResponse {

    public enum EventKind {
        CHALLENGE,
        MESSAGE,
        ESCALATION_CALLBACK,
        IGNORED,
        UNAUTHORIZED,
        INVALID_REQUEST
    }

    @Builder.Default
    private int statusCode = 200;
    @Builder.Default
    private String contentType = "application/json; charset=utf-8";
    @Builder.Default
    private Map<String, String> headers = new LinkedHashMap<String, String>();
    @Builder.Default
    private String body = "{\"ok\":true}";
    @Builder.Default
    private EventKind eventKind = EventKind.IGNORED;
    private ChannelGateway.InboundDispatchResult inboundResult;
    private ChannelGateway.EscalationCallbackResult callbackResult;
}
