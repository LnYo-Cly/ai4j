package io.github.lnyocly.ai4j.harness.auth;

import java.util.Locale;

/**
 * Project-scoped human member roles, strictly separated from device/worker node enrollment.
 */
public enum ProjectMemberRole {

    MEMBER(false, TenantRole.MEMBER),
    PROJECT_LEAD(true, TenantRole.WORK_OWNER),
    REVIEWER(false, TenantRole.MEMBER),
    ADMIN(true, TenantRole.WORK_OWNER);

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

    /** True for project-level administrators (distinct from tenant-wide {@link TenantRole#TENANT_ADMIN}). */
    public boolean isProjectAdmin() {
        return this == ADMIN;
    }

    /**
     * Maps this project-level role to the corresponding project-scoped RBAC {@link TenantRole}.
     * Project {@link #ADMIN} intentionally maps to {@link TenantRole#WORK_OWNER} so project-scoped
     * grants never escalate to tenant-wide {@link TenantRole#TENANT_ADMIN}.
     */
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
