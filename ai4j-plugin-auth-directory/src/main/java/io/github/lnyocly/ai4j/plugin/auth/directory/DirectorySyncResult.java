package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable summary returned by {@link CachedDirectorySyncService#syncTenant(String)}.
 */
public final class DirectorySyncResult {

    private final String tenantId;
    private final DirectoryProviderType providerType;
    private final int departmentCount;
    private final int activeMemberCount;
    private final int disabledMemberCount;
    private final List<String> newlyOffboardedPrincipalIds;
    private final long syncedAtEpochMs;

    public DirectorySyncResult(String tenantId,
                               DirectoryProviderType providerType,
                               int departmentCount,
                               int activeMemberCount,
                               int disabledMemberCount,
                               List<String> newlyOffboardedPrincipalIds,
                               long syncedAtEpochMs) {
        this.tenantId = TenantContext.normalizeTenantId(tenantId);
        if (providerType == null) {
            throw new IllegalArgumentException("providerType is required");
        }
        this.providerType = providerType;
        this.departmentCount = Math.max(0, departmentCount);
        this.activeMemberCount = Math.max(0, activeMemberCount);
        this.disabledMemberCount = Math.max(0, disabledMemberCount);
        if (newlyOffboardedPrincipalIds == null || newlyOffboardedPrincipalIds.isEmpty()) {
            this.newlyOffboardedPrincipalIds = Collections.emptyList();
        } else {
            this.newlyOffboardedPrincipalIds = Collections.unmodifiableList(
                    new ArrayList<String>(newlyOffboardedPrincipalIds));
        }
        this.syncedAtEpochMs = syncedAtEpochMs;
    }

    public String getTenantId() {
        return tenantId;
    }

    public DirectoryProviderType getProviderType() {
        return providerType;
    }

    public int getDepartmentCount() {
        return departmentCount;
    }

    public int getActiveMemberCount() {
        return activeMemberCount;
    }

    public int getDisabledMemberCount() {
        return disabledMemberCount;
    }

    public List<String> getNewlyOffboardedPrincipalIds() {
        return newlyOffboardedPrincipalIds;
    }

    public long getSyncedAtEpochMs() {
        return syncedAtEpochMs;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DirectorySyncResult)) {
            return false;
        }
        DirectorySyncResult that = (DirectorySyncResult) o;
        return departmentCount == that.departmentCount
                && activeMemberCount == that.activeMemberCount
                && disabledMemberCount == that.disabledMemberCount
                && syncedAtEpochMs == that.syncedAtEpochMs
                && Objects.equals(tenantId, that.tenantId)
                && providerType == that.providerType
                && Objects.equals(newlyOffboardedPrincipalIds, that.newlyOffboardedPrincipalIds);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, providerType, departmentCount, activeMemberCount,
                disabledMemberCount, newlyOffboardedPrincipalIds, syncedAtEpochMs);
    }

    @Override
    public String toString() {
        return "DirectorySyncResult{tenantId='" + tenantId + "', providerType=" + providerType
                + ", departments=" + departmentCount
                + ", activeMembers=" + activeMemberCount
                + ", disabledMembers=" + disabledMemberCount
                + ", newlyOffboarded=" + newlyOffboardedPrincipalIds.size()
                + ", syncedAtEpochMs=" + syncedAtEpochMs + '}';
    }
}
