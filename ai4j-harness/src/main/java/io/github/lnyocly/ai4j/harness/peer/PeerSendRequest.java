package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request to send or reply to a same-center peer collaboration message.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerSendRequest {

    private String senderActorId;
    private String recipientActorId;
    private String topic;
    private String messageType;
    private String body;
    @Builder.Default
    private Map<String, Object> payload = new LinkedHashMap<String, Object>();
    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    private String idempotencyKey;
    private String correlationId;
    private String replyToMessageId;
    private Long ttlMillis;
    private Long expiresAtEpochMs;
}
