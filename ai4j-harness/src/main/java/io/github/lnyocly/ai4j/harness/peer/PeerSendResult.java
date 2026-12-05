package io.github.lnyocly.ai4j.harness.peer;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result of sending or replying to a peer message, indicating whether an existing
 * idempotent message was replayed without creating a duplicate row.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class PeerSendResult {

    private PeerMessageRecord message;
    private boolean idempotentReplay;
}
