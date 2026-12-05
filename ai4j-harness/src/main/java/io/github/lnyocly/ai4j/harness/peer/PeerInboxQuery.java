package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Filter and keyset cursor parameters for querying {@code ai4j_harness_peer_inbox}.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerInboxQuery {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

    private String recipientActorId;
    private PeerMessageStatus status;
    private String correlationId;
    private boolean includeExpired;
    private String cursor;
    @Builder.Default
    private int limit = DEFAULT_LIMIT;
}
