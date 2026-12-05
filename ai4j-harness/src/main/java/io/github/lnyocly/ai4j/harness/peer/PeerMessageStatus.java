package io.github.lnyocly.ai4j.harness.peer;

/**
 * Lifecycle states of a same-center {@link PeerMessageRecord} inside {@code ai4j_harness_peer_inbox}.
 */
public enum PeerMessageStatus {
    UNREAD,
    ACKNOWLEDGED,
    REPLIED,
    EXPIRED
}
