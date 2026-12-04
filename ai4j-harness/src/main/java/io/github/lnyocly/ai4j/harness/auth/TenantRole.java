package io.github.lnyocly.ai4j.harness.auth;

import java.util.Locale;

/**
 * Multi-tenant RBAC roles for Harness governance, ledger access, and edge workers.
 */
public enum TenantRole {

    /** Full tenant administration including member roles, auth config, and node approval/revocation. */
    TENANT_ADMIN,

    /** Owns works and tasks; resolves decisions/escalations, grants review consent, manages nodes. */
    WORK_OWNER,

    /** Collaborator who creates/submits tasks, records facts/evidence, and reviews others' submissions. */
    MEMBER,

    /** Read-only observer across tenant ledgers, directory, and node inventory. */
    OBSERVER,

    /**
     * Edge/remote worker node identity with strictly minimal execution privileges enforced by
     * {@link KernelGovernanceGuard}.
     */
    WORKER_NODE;

    /**
     * Parses a role name case-insensitively, accepting both {@code WORKER_NODE} and {@code worker-node} forms.
     */
    public static TenantRole fromName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (TenantRole role : values()) {
            if (role.name().equals(normalized)) {
                return role;
            }
        }
        return null;
    }
}
