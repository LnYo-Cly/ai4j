package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable read-only directory snapshot fetched from an external enterprise platform
 * for a single tenant.
 */
public final class DirectorySnapshot {

    private final String tenantId;
    private final DirectoryProviderType providerType;
    private final List<DepartmentInfo> departments;
    private final List<DirectoryMemberRecord> members;
    private final long fetchedAtEpochMs;

    public DirectorySnapshot(String tenantId,
                             DirectoryProviderType providerType,
                             List<DepartmentInfo> departments,
                             List<DirectoryMemberRecord> members,
                             long fetchedAtEpochMs) {
        this.tenantId = TenantContext.normalizeTenantId(tenantId);
        if (providerType == null) {
            throw new IllegalArgumentException("providerType is required");
        }
        this.providerType = providerType;
        this.departments = departments == null
                ? Collections.<DepartmentInfo>emptyList()
                : Collections.unmodifiableList(new ArrayList<DepartmentInfo>(departments));
        this.members = members == null
                ? Collections.<DirectoryMemberRecord>emptyList()
                : Collections.unmodifiableList(new ArrayList<DirectoryMemberRecord>(members));
        this.fetchedAtEpochMs = fetchedAtEpochMs;
    }

    public String getTenantId() {
        return tenantId;
    }

    public DirectoryProviderType getProviderType() {
        return providerType;
    }

    public List<DepartmentInfo> getDepartments() {
        return departments;
    }

    public List<DirectoryMemberRecord> getMembers() {
        return members;
    }

    public long getFetchedAtEpochMs() {
        return fetchedAtEpochMs;
    }
}
