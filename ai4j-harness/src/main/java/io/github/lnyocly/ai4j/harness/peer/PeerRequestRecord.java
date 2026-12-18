package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Durable structured Resident CEO to Resident CEO request record.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerRequestRecord {

    private String requestId;
    private String scopeKey;
    private PeerRequestKind kind;
    @Builder.Default
    private PeerRequestStatus status = PeerRequestStatus.OPEN;

    private String senderActorId;
    private String senderProjectId;
    private String senderPersonId;
    private String recipientActorId;
    private String recipientProjectId;
    private String recipientPersonId;

    private String title;
    private String body;
    /** Required requested action (e.g. {@code delegate}, {@code question}, {@code merge-request}, {@code handoff}). */
    private String requestedAction;
    private String idempotencyKey;

    private String claimerActorId;
    private Long claimedAtEpochMs;
    private long writerEpoch;

    private String answer;
    private String resultSummary;
    private String rejectedReason;
    private String promotedTaskId;
    @Builder.Default
    private List<String> dependsOnTaskIds = new ArrayList<String>();

    @Builder.Default
    private Map<String, Object> metadata = new LinkedHashMap<String, Object>();

    private long createdAtEpochMs;
    private long updatedAtEpochMs;
    private long version;

    public boolean isTerminal() {
        return status == PeerRequestStatus.ANSWERED
                || status == PeerRequestStatus.DONE
                || status == PeerRequestStatus.REJECTED
                || status == PeerRequestStatus.PROMOTED;
    }
}
