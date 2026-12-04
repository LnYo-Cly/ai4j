package io.github.lnyocly.ai4j.harness.auth;

import java.util.Objects;

/**
 * Immutable persisted binding assigning a {@link TenantRole} to a principal within a tenant.
 */
public final class TenantRoleBinding {

    private final String tenantId;
    private final String principalId;
    private final TenantRole role;
    private final String departmentId;
    private final String grantedBy;
    private final long grantedAtEpochMs;
    private final long updatedAtEpochMs;

    public TenantRoleBinding(String tenantId,
                             String principalId,
                             TenantRole role,
                             String departmentId,
                             String grantedBy,
                             long grantedAtEpochMs,
                             long updatedAtEpochMs) {
        this.tenantId = tenantId;
        this.principalId = principalId;
        this.role = role;
        this.departmentId = departmentId;
        this.grantedBy = grantedBy;
        this.grantedAtEpochMs = grantedAtEpochMs;
        this.updatedAtEpochMs = updatedAtEpochMs;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getPrincipalId() {
        return principalId;
    }

    public TenantRole getRole() {
        return role;
    }

    public String getDepartmentId() {
        return departmentId;
    }

    public String getGrantedBy() {
        return grantedBy;
    }

    public long getGrantedAtEpochMs() {
        return grantedAtEpochMs;
    }

    public long getUpdatedAtEpochMs() {
        return updatedAtEpochMs;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TenantRoleBinding)) {
            return false;
        }
        TenantRoleBinding that = (TenantRoleBinding) o;
        return grantedAtEpochMs == that.grantedAtEpochMs
                && updatedAtEpochMs == that.updatedAtEpochMs
                && Objects.equals(tenantId, that.tenantId)
                && Objects.equals(principalId, that.principalId)
                && role == that.role
                && Objects.equals(departmentId, that.departmentId)
                && Objects.equals(grantedBy, that.grantedBy);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, principalId, role, departmentId, grantedBy, grantedAtEpochMs, updatedAtEpochMs);
    }

    @Override
    public String toString() {
        return "TenantRoleBinding{tenantId='" + tenantId + "', principalId='" + principalId
                + "', role=" + role + ", departmentId='" + departmentId + "'}";
    }
}
