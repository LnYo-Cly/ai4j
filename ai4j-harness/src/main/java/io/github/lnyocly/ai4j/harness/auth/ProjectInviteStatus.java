package io.github.lnyocly.ai4j.harness.auth;

import java.util.Locale;

/**
 * Lifecycle state of a single-use human project invitation.
 */
public enum ProjectInviteStatus {

    PENDING,
    ACCEPTED,
    EXPIRED,
    REVOKED;

    public static ProjectInviteStatus fromName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (ProjectInviteStatus status : values()) {
            if (status.name().equals(normalized)) {
                return status;
            }
        }
        return null;
    }
}
