package io.github.lnyocly.ai4j.plugin.easytier;

/**
 * Operational lifecycle states for an externally-managed EasyTier P2P mesh daemon.
 */
public enum EasyTierState {
    /** Host does not have an executable {@code easytier-core} binary available. */
    UNAVAILABLE,
    /** Binary is detected on the host, and no managed EasyTier process is running. */
    STOPPED,
    /** Managed {@code easytier-core} process was spawned and is warming up. */
    STARTING,
    /** Managed process is alive and health / topology probes succeeded. */
    CONNECTED,
    /** Managed process is alive, but CLI telemetry or peer reachability is degraded. */
    DEGRADED,
    /** Process failed to start, crashed beyond restart budget, or encountered a runtime error. */
    ERROR
}
