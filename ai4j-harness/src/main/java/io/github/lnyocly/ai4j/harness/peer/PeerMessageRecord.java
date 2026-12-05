package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Durable same-center peer collaboration message stored in {@code ai4j_harness_peer_inbox}
 * under PostgreSQL {@code ENABLE + FORCE ROW LEVEL SECURITY}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerMessageRecord {

    private String tenantId;
    private String harnessId;
    private String messageId;
    private String senderActorId;
    private String recipientActorId;
    private String topic;
    @Builder.Default
    private String messageType = "MESSAGE";
    @Builder.Default
    private PeerMessageStatus status = PeerMessageStatus.UNREAD;
    private String idempotencyKey;
    private String correlationId;
    private String replyToMessageId;
    private String replyMessageId;
    private String body;
    @Builder.Default
    private Map<String, Object> payload = new LinkedHashMap<String, Object>();
    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    private long createdAtEpochMs;
    private long updatedAtEpochMs;
    private Long expiresAtEpochMs;
    private Long acknowledgedAtEpochMs;
    private String acknowledgedBy;
    private Long repliedAtEpochMs;
    private String repliedBy;

    /** Returns true when this message carries a TTL deadline that has elapsed at {@code nowEpochMs}. */
    public boolean isExpiredAt(long nowEpochMs) {
        return expiresAtEpochMs != null
                && expiresAtEpochMs.longValue() > 0L
                && nowEpochMs >= expiresAtEpochMs.longValue();
    }
}
