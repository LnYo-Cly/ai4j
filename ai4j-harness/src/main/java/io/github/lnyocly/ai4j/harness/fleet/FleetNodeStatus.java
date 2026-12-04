package io.github.lnyocly.ai4j.harness.fleet;

/**
 * Lifecycle state of a registered or onboarding Fleet node.
 */
public enum FleetNodeStatus {
    PENDING_APPROVAL,
    ACTIVE,
    DRAINING,
    REVOKED,
    DISCONNECTED,
    UNREGISTERED
}
