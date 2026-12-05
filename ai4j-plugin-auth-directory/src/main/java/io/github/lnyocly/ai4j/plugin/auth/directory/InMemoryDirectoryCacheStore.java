package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Thread-safe in-memory {@link DirectoryCacheStore} strictly sharded by {@code tenantId},
 * tracking sync timestamps for TTL staleness checks and preserving {@code DISABLED} members for audit.
 */
public final class InMemoryDirectoryCacheStore implements DirectoryCacheStore {

    private final ConcurrentHashMap<String, TenantBucket> buckets = new ConcurrentHashMap<String, TenantBucket>();
    private final LongSupplier clockMs;

    public InMemoryDirectoryCacheStore() {
        this(System::currentTimeMillis);
    }

    public InMemoryDirectoryCacheStore(LongSupplier clockMs) {
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    @Override
    public Optional<DirectoryMemberRecord> findMember(String tenantId, String principalId, boolean includeDisabled) {
        if (principalId == null || principalId.trim().isEmpty()) {
            return Optional.empty();
        }
        TenantBucket bucket = buckets.get(TenantContext.normalizeTenantId(tenantId));
        if (bucket == null) {
            return Optional.empty();
        }
        DirectoryMemberRecord record = bucket.members.get(principalId.trim());
        if (record == null || (!includeDisabled && record.isDisabled())) {
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId) {
        if (departmentId == null || departmentId.trim().isEmpty()) {
            return Optional.empty();
        }
        TenantBucket bucket = buckets.get(TenantContext.normalizeTenantId(tenantId));
        if (bucket == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(bucket.departments.get(departmentId.trim()));
    }

    @Override
    public List<DepartmentInfo> listDepartments(String tenantId) {
        TenantBucket bucket = buckets.get(TenantContext.normalizeTenantId(tenantId));
        if (bucket == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<DepartmentInfo>(bucket.departments.values()));
    }

    @Override
    public List<DirectoryMemberRecord> listDepartmentMembers(String tenantId,
                                                             String departmentId,
                                                             boolean includeDisabled) {
        if (departmentId == null || departmentId.trim().isEmpty()) {
            return Collections.emptyList();
        }
        TenantBucket bucket = buckets.get(TenantContext.normalizeTenantId(tenantId));
        if (bucket == null) {
            return Collections.emptyList();
        }
        String normDept = departmentId.trim();
        List<DirectoryMemberRecord> result = new ArrayList<DirectoryMemberRecord>();
        for (DirectoryMemberRecord member : bucket.members.values()) {
            if (!includeDisabled && member.isDisabled()) {
                continue;
            }
            if (member.belongsToDepartment(normDept)) {
                result.add(member);
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public List<DirectoryMemberRecord> listAllMembers(String tenantId, boolean includeDisabled) {
        TenantBucket bucket = buckets.get(TenantContext.normalizeTenantId(tenantId));
        if (bucket == null) {
            return Collections.emptyList();
        }
        List<DirectoryMemberRecord> result = new ArrayList<DirectoryMemberRecord>();
        for (DirectoryMemberRecord member : bucket.members.values()) {
            if (includeDisabled || member.isActive()) {
                result.add(member);
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public long getLastSyncedAtEpochMs(String tenantId) {
        TenantBucket bucket = buckets.get(TenantContext.normalizeTenantId(tenantId));
        return bucket == null ? 0L : bucket.lastSyncedAtEpochMs;
    }

    /** Returns true if {@code tenantId} has never been synced or exceeded {@code ttlSeconds}. */
    public boolean isExpired(String tenantId, long ttlSeconds) {
        long syncedAt = getLastSyncedAtEpochMs(tenantId);
        if (syncedAt <= 0L) {
            return true;
        }
        long ttlMs = Math.max(1L, ttlSeconds) * 1000L;
        return (clockMs.getAsLong() - syncedAt) >= ttlMs;
    }

    @Override
    public SnapshotDiff replaceTenantSnapshot(String tenantId,
                                              List<DepartmentInfo> departments,
                                              List<DirectoryMemberRecord> activeMembers,
                                              long syncedAtEpochMs) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final Map<String, DepartmentInfo> nextDepts = new LinkedHashMap<String, DepartmentInfo>();
        if (departments != null) {
            for (DepartmentInfo dept : departments) {
                if (dept != null) {
                    if (!normTenant.equals(dept.getTenantId())) {
                        throw new IllegalArgumentException("cross-tenant department rejected: "
                                + dept.getTenantId() + " != " + normTenant);
                    }
                    nextDepts.put(dept.getDepartmentId(), dept);
                }
            }
        }

        final Map<String, DirectoryMemberRecord> incomingActive = new LinkedHashMap<String, DirectoryMemberRecord>();
        if (activeMembers != null) {
            for (DirectoryMemberRecord member : activeMembers) {
                if (member != null) {
                    if (!normTenant.equals(member.getTenantId())) {
                        throw new IllegalArgumentException("cross-tenant member rejected: "
                                + member.getTenantId() + " != " + normTenant);
                    }
                    DirectoryMemberRecord activeCopy = member.toBuilder()
                            .status(DirectoryMemberStatus.ACTIVE)
                            .syncedAtEpochMs(syncedAtEpochMs)
                            .disabledAtEpochMs(0L)
                            .build();
                    incomingActive.put(activeCopy.getPrincipalId(), activeCopy);
                }
            }
        }

        final List<DirectoryMemberRecord> newlyOffboarded = new ArrayList<DirectoryMemberRecord>();
        final int[] counts = new int[2];

        buckets.compute(normTenant, (k, previous) -> {
            Map<String, DirectoryMemberRecord> nextMembers = new LinkedHashMap<String, DirectoryMemberRecord>();
            Set<String> activeIds = new LinkedHashSet<String>(incomingActive.keySet());
            nextMembers.putAll(incomingActive);

            int disabledCount = 0;
            if (previous != null) {
                for (DirectoryMemberRecord prevMember : previous.members.values()) {
                    if (activeIds.contains(prevMember.getPrincipalId())) {
                        continue;
                    }
                    if (prevMember.isActive()) {
                        DirectoryMemberRecord disabled = prevMember.toBuilder()
                                .status(DirectoryMemberStatus.DISABLED)
                                .syncedAtEpochMs(syncedAtEpochMs)
                                .disabledAtEpochMs(syncedAtEpochMs)
                                .build();
                        nextMembers.put(disabled.getPrincipalId(), disabled);
                        newlyOffboarded.add(disabled);
                        disabledCount++;
                    } else {
                        nextMembers.put(prevMember.getPrincipalId(), prevMember);
                        disabledCount++;
                    }
                }
            }

            counts[0] = incomingActive.size();
            counts[1] = disabledCount;
            return new TenantBucket(
                    Collections.unmodifiableMap(nextDepts),
                    Collections.unmodifiableMap(nextMembers),
                    syncedAtEpochMs);
        });

        return new SnapshotDiff(newlyOffboarded, counts[0], counts[1]);
    }

    @Override
    public void clearTenant(String tenantId) {
        buckets.remove(TenantContext.normalizeTenantId(tenantId));
    }

    @Override
    public void clearAll() {
        buckets.clear();
    }

    private static final class TenantBucket {
        private final Map<String, DepartmentInfo> departments;
        private final Map<String, DirectoryMemberRecord> members;
        private final long lastSyncedAtEpochMs;

        private TenantBucket(Map<String, DepartmentInfo> departments,
                             Map<String, DirectoryMemberRecord> members,
                             long lastSyncedAtEpochMs) {
            this.departments = departments;
            this.members = members;
            this.lastSyncedAtEpochMs = lastSyncedAtEpochMs;
        }
    }
}
