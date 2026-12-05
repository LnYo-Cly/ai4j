package io.github.lnyocly.ai4j.plugin.channel;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * Normalized inbound IM message or interactive card callback event delivered by a {@link ChannelInboundReceiver}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ChannelInboundMessage {

    private String channelId;
    private String eventId;
    private String conversationId;
    private String senderId;
    private String senderName;
    private String text;
    private String replyToken;
    private String messageId;
    private Map<String, Object> cardAction;
    private String rawPayload;
    private long receivedAtEpochMs;

    public boolean isCardAction() {
        return cardAction != null && !cardAction.isEmpty();
    }
}
