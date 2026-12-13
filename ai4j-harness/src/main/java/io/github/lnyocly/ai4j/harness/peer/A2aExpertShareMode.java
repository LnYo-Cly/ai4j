package io.github.lnyocly.ai4j.harness.peer;

import java.util.Locale;

/**
 * Explicit sharing boundary for a single-expert A2A service published to the Hub directory.
 *
 * <p>{@link #DEFINITION_SHARE} distributes a read-only copy of an expert definition/blueprint
 * without invoking the provider's runtime, whereas {@link #REMOTE_A2A_INVOCATION} exposes a
 * grant-governed remote A2A endpoint executing on the provider's declared {@code executionHost}.</p>
 */
public enum A2aExpertShareMode {
    DEFINITION_SHARE,
    REMOTE_A2A_INVOCATION;

    public static A2aExpertShareMode fromName(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (normalized.isEmpty()) {
            return null;
        }
        for (A2aExpertShareMode mode : values()) {
            if (mode.name().equals(normalized)) {
                return mode;
            }
        }
        return null;
    }
}
