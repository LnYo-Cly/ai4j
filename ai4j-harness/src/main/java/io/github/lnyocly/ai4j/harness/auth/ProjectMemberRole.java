package io.github.lnyocly.ai4j.harness.auth;

import java.util.Locale;

/**
 * Project-scoped human member roles, strictly separated from device/worker node enrollment.
 */
public enum ProjectMemberRole {

    MEMBER(false, TenantRole.MEMBER),
    PROJECT_LEAD(true, TenantRole.WORK_OWNER),
    REVIEWER(false, TenantRole.MEMBER),
    ADMIN(true, TenantRole.TENANT_ADMIN);

    private final boolean projectManager;
    private final TenantRole mappedTenantRole;

    ProjectMemberRole(boolean projectManager, TenantRole mappedTenantRole) {
        this.projectManager = projectManager;
        this.mappedTenantRole = mappedTenantRole;
    }

    /** True for roles authorized to create invites, approve members, change roles, and revoke members. */
    public boolean canManageMembers() {
        return projectManager;
    }

    /** Maps this project-level role to the corresponding tenant RBAC {@link TenantRole}. */
    public TenantRole toTenantRole() {
        return mappedTenantRole;
    }

    /** Parses a role name case-insensitively (accepts {@code PROJECT_LEAD} or {@code project-lead}). */
    public static ProjectMemberRole fromName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (ProjectMemberRole role : values()) {
            if (role.name().equals(normalized)) {
                return role;
            }
        }
        return null;
    }
}
