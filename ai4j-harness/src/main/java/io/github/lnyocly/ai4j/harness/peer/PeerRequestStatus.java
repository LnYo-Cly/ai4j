package io.github.lnyocly.ai4j.harness.peer;

/**
 * Lifecycle states for a structured {@code PeerRequest}.
 *
 * <p>Allowed transitions: {@code OPEN -> CLAIMED -> ANSWERED | DONE | REJECTED | PROMOTED}.
 * Terminal states never reopen.</p>
 */
public enum PeerRequestStatus {
    OPEN,
    CLAIMED,
    ANSWERED,
    DONE,
    REJECTED,
    PROMOTED
}
