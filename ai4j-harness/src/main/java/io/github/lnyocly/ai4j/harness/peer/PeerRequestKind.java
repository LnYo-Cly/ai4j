package io.github.lnyocly.ai4j.harness.peer;

/**
 * Structured same-center Resident CEO to Resident CEO request kinds.
 *
 * <p>{@link #DELEGATE} is the structured {@code ops-request(delegate)} form that can be
 * atomically promoted into a formal Harness task.</p>
 */
public enum PeerRequestKind {
    QUESTION,
    DELEGATE,
    MERGE_REQUEST,
    HANDOFF
}
