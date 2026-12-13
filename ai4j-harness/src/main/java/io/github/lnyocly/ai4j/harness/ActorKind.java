package io.github.lnyocly.ai4j.harness;

import java.util.Locale;

/**
 * Controlled actor classification at the Harness governance boundary.
 *
 * <p>Any {@code null}, blank, or unrecognized kind value strictly resolves to
 * {@link #UNKNOWN} and must never satisfy any privileged authorization check.</p>
 */
public enum ActorKind {
    HUMAN("human"),
    OWNER("owner"),
    AGENT("agent"),
    WORKER("worker"),
    SYSTEM("system"),
    UNKNOWN("unknown");

    private final String wireValue;

    ActorKind(String wireValue) {
        this.wireValue = wireValue;
    }

    /** Canonical lowercase wire value preserved in JSON snapshots and events. */
    public String wireValue() {
        return wireValue;
    }

    /**
     * Parses a wire/string actor kind into a controlled {@link ActorKind}.
     * Null, blank, or unrecognized values strictly map to {@link #UNKNOWN}.
     */
    public static ActorKind fromString(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return UNKNOWN;
        }
        switch (normalized) {
            case "human":
                return HUMAN;
            case "owner":
                return OWNER;
            case "agent":
                return AGENT;
            case "worker":
                return WORKER;
            case "system":
                return SYSTEM;
            default:
                return UNKNOWN;
        }
    }

    public boolean isHumanOrOwner() {
        return this == HUMAN || this == OWNER;
    }

    public boolean isKnown() {
        return this != UNKNOWN;
    }
}
