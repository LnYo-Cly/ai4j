package io.github.lnyocly.ai4j.plugin.channel;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Point-in-time health snapshot of an outbound long-connection IM receiver.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ChannelReceiverHealth {

    private String channelId;
    @Builder.Default
    private ReceiverStatus status = ReceiverStatus.STOPPED;
    private long lastConnectedAt;
    private long lastEventAt;
    private String lastError;
    private int reconnectAttempts;
}
