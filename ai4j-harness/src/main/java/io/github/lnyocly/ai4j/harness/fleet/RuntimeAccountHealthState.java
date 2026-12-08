package io.github.lnyocly.ai4j.harness.fleet;

import java.util.Locale;

/**
 * Runtime account / node health state used for dispatch eligibility and half-open cooldown recovery.
 */
public enum RuntimeAccountHealthState {

    HEALTHY,
    COOLDOWN_429,
    QUOTA_EXHAUSTED,
    AUTH_EXPIRED,
    CIRCUIT_OPEN;

    /**
     * Returns whether a node in this health state may accept routed work at {@code nowEpochMs}.
     */
    public boolean isRoutable(long nowEpochMs, long cooldownUntilEpochMs) {
        switch (this) {
            case HEALTHY:
                return true;
            case COOLDOWN_429:
            case CIRCUIT_OPEN:
                return cooldownUntilEpochMs <= 0L || nowEpochMs >= cooldownUntilEpochMs;
            case QUOTA_EXHAUSTED:
                return cooldownUntilEpochMs > 0L && nowEpochMs >= cooldownUntilEpochMs;
            case AUTH_EXPIRED:
                return false;
            default:
                return true;
        }
    }

    /**
     * Parses a health state string (case-insensitive); returns {@link #HEALTHY} for null or unknown values.
     */
    public static RuntimeAccountHealthState fromString(String value) {
        if (value == null) {
            return HEALTHY;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (normalized.isEmpty()) {
            return HEALTHY;
        }
        for (RuntimeAccountHealthState state : values()) {
            if (state.name().equals(normalized)) {
                return state;
            }
        }
        return HEALTHY;
    }
}
