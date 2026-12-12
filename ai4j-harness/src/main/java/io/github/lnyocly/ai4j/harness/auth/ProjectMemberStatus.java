package io.github.lnyocly.ai4j.harness.auth;

import java.util.Locale;

/**
 * Lifecycle state of a human member within a Harness project.
 */
public enum ProjectMemberStatus {

    PENDING_APPROVAL,
    ACTIVE,
    REVOKED;

    public static ProjectMemberStatus fromName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (ProjectMemberStatus status : values()) {
            if (status.name().equals(normalized)) {
                return status;
            }
        }
        return null;
    }
}
