package io.github.lnyocly.ai4j.harness.peer;

import java.util.Locale;

/** Availability lifecycle of a published single-expert A2A service. */
public enum A2aExpertServiceStatus {
    ONLINE,
    PAUSED,
    OFFLINE;

    public static A2aExpertServiceStatus fromName(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        for (A2aExpertServiceStatus status : values()) {
            if (status.name().equals(normalized)) {
                return status;
            }
        }
        return null;
    }
}
