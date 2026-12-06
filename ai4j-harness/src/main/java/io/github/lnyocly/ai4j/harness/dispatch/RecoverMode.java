package io.github.lnyocly.ai4j.harness.dispatch;

/**
 * Recovery action applied when taking over a disconnected or stale {@code RUNNING} execution.
 */
public enum RecoverMode {
    /** Release the stale lease and return the execution to {@code READY} for healthy workers. */
    REQUEUE,
    /** Release the stale lease, update target node / required tags, and return to {@code READY}. */
    REASSIGN,
    /** Release the stale lease and transition the execution to {@code UNKNOWN} for manual reconciliation. */
    MARK_UNKNOWN
}
