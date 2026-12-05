package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Local tenant-isolated read-only directory mirror cache SPI.
 *
 * <p>All reads are strictly scoped to a single {@code tenantId}. Replacing a tenant's snapshot
 * soft-marks missing previously-active members as {@link DirectoryMemberStatus#DISABLED}
 * without deleting historical audit records.</p>
 */
public interface DirectoryCacheStore {

    /** Finds a member within {@code tenantId}, optionally including {@code DISABLED} records for audit queries. */
    Optional<DirectoryMemberRecord> findMember(String tenantId, String principalId, boolean includeDisabled);

    /** Finds a department within {@code tenantId}. */
    Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId);

    /** Lists all cached departments belonging to {@code tenantId}. */
    List<DepartmentInfo> listDepartments(String tenantId);

    /** Lists members belonging to {@code departmentId} within {@code tenantId}. */
    List<DirectoryMemberRecord> listDepartmentMembers(String tenantId, String departmentId, boolean includeDisabled);

    /** Lists all members within {@code tenantId}. */
    List<DirectoryMemberRecord> listAllMembers(String tenantId, boolean includeDisabled);

    /** Returns the epoch millisecond timestamp of the last successful sync for {@code tenantId}, or {@code 0}. */
    long getLastSyncedAtEpochMs(String tenantId);

    /**
     * Atomically replaces the cached department tree and active member set for {@code tenantId},
     * soft-marking previously active members absent from {@code activeMembers} as {@code DISABLED}.
     */
    SnapshotDiff replaceTenantSnapshot(String tenantId,
                                       List<DepartmentInfo> departments,
                                       List<DirectoryMemberRecord> activeMembers,
                                       long syncedAtEpochMs);

    /** Clears all cached state for {@code tenantId}. */
    void clearTenant(String tenantId);

    /** Clears all cached state across all tenants. */
    void clearAll();

    /** Outcome of applying a tenant snapshot to the cache store. */
    final class SnapshotDiff {
        private final List<DirectoryMemberRecord> newlyOffboarded;
        private final int activeMemberCount;
        private final int disabledMemberCount;

        public SnapshotDiff(List<DirectoryMemberRecord> newlyOffboarded,
                            int activeMemberCount,
                            int disabledMemberCount) {
            this.newlyOffboarded = newlyOffboarded == null
                    ? Collections.<DirectoryMemberRecord>emptyList()
                    : Collections.unmodifiableList(new ArrayList<DirectoryMemberRecord>(newlyOffboarded));
            this.activeMemberCount = activeMemberCount;
            this.disabledMemberCount = disabledMemberCount;
        }

        public List<DirectoryMemberRecord> getNewlyOffboarded() {
            return newlyOffboarded;
        }

        public int getActiveMemberCount() {
            return activeMemberCount;
        }

        public int getDisabledMemberCount() {
            return disabledMemberCount;
        }
    }
}
