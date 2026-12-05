package io.github.lnyocly.ai4j.plugin.auth.directory;

import java.util.Locale;

/**
 * Lifecycle state of a mirrored enterprise directory member.
 */
public enum DirectoryMemberStatus {

    /** Member is currently present within the tenant's synced enterprise directory visible scope. */
    ACTIVE,

    /** Member left the organization or exited visible scope; retained read-only for ledger audit trails. */
    DISABLED;

    public static DirectoryMemberStatus fromName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return ACTIVE;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (DirectoryMemberStatus status : values()) {
            if (status.name().equals(normalized)) {
                return status;
            }
        }
        return ACTIVE;
    }
}
