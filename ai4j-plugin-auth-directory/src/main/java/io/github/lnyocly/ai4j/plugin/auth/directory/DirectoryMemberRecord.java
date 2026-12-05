package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable mirrored enterprise directory member record carrying minimal PII,
 * external identity metadata, department memberships, and ACTIVE/DISABLED lifecycle status.
 */
public final class DirectoryMemberRecord {

    private final String tenantId;
    private final String principalId;
    private final String displayName;
    private final String email;
    private final String departmentId;
    private final String departmentPath;
    private final List<String> departmentIds;
    private final String authProvider;
    private final String externalIdType;
    private final String externalId;
    private final DirectoryMemberStatus status;
    private final long syncedAtEpochMs;
    private final long disabledAtEpochMs;
    private final Map<String, Object> attributes;

    private DirectoryMemberRecord(Builder builder) {
        this.tenantId = TenantContext.normalizeTenantId(builder.tenantId);
        this.principalId = requireText(builder.principalId, "principalId");
        String trimmedName = trimToNull(builder.displayName);
        this.displayName = trimmedName == null ? this.principalId : trimmedName;
        this.email = trimToNull(builder.email);
        Set<String> deptSet = new LinkedHashSet<String>();
        String primaryDept = trimToNull(builder.departmentId);
        if (primaryDept != null) {
            deptSet.add(primaryDept);
        }
        if (builder.departmentIds != null) {
            for (String dept : builder.departmentIds) {
                String norm = trimToNull(dept);
                if (norm != null) {
                    deptSet.add(norm);
                }
            }
        }
        if (primaryDept == null && !deptSet.isEmpty()) {
            primaryDept = deptSet.iterator().next();
        }
        this.departmentId = primaryDept;
        this.departmentIds = Collections.unmodifiableList(new ArrayList<String>(deptSet));
        this.departmentPath = trimToNull(builder.departmentPath);
        this.authProvider = trimToNull(builder.authProvider);
        this.externalIdType = trimToNull(builder.externalIdType);
        String extId = trimToNull(builder.externalId);
        this.externalId = extId == null ? this.principalId : extId;
        this.status = builder.status == null ? DirectoryMemberStatus.ACTIVE : builder.status;
        this.syncedAtEpochMs = builder.syncedAtEpochMs;
        this.disabledAtEpochMs = this.status == DirectoryMemberStatus.DISABLED ? builder.disabledAtEpochMs : 0L;
        Map<String, Object> attrCopy = new LinkedHashMap<String, Object>();
        if (builder.attributes != null) {
            attrCopy.putAll(builder.attributes);
        }
        this.attributes = Collections.unmodifiableMap(attrCopy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder()
                .tenantId(tenantId)
                .principalId(principalId)
                .displayName(displayName)
                .email(email)
                .departmentId(departmentId)
                .departmentPath(departmentPath)
                .departmentIds(departmentIds)
                .authProvider(authProvider)
                .externalIdType(externalIdType)
                .externalId(externalId)
                .status(status)
                .syncedAtEpochMs(syncedAtEpochMs)
                .disabledAtEpochMs(disabledAtEpochMs)
                .attributes(attributes);
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getPrincipalId() {
        return principalId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getEmail() {
        return email;
    }

    public String getDepartmentId() {
        return departmentId;
    }

    public String getDepartmentPath() {
        return departmentPath;
    }

    public List<String> getDepartmentIds() {
        return departmentIds;
    }

    public String getAuthProvider() {
        return authProvider;
    }

    public String getExternalIdType() {
        return externalIdType;
    }

    public String getExternalId() {
        return externalId;
    }

    public DirectoryMemberStatus getStatus() {
        return status;
    }

    public boolean isActive() {
        return status == DirectoryMemberStatus.ACTIVE;
    }

    public boolean isDisabled() {
        return status == DirectoryMemberStatus.DISABLED;
    }

    public long getSyncedAtEpochMs() {
        return syncedAtEpochMs;
    }

    public long getDisabledAtEpochMs() {
        return disabledAtEpochMs;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    public boolean belongsToDepartment(String deptId) {
        String norm = trimToNull(deptId);
        if (norm == null) {
            return false;
        }
        return norm.equals(departmentId) || departmentIds.contains(norm);
    }

    /** Converts this mirrored member into an immutable {@link AuthPrincipal}. */
    public AuthPrincipal toAuthPrincipal() {
        Map<String, Object> mergedAttrs = new LinkedHashMap<String, Object>(attributes);
        mergedAttrs.put("directory_status", status.name());
        if (externalIdType != null) {
            mergedAttrs.put("external_id_type", externalIdType);
        }
        if (externalId != null) {
            mergedAttrs.put("external_id", externalId);
        }
        if (!departmentIds.isEmpty()) {
            mergedAttrs.put("department_ids", departmentIds);
        }
        if (disabledAtEpochMs > 0L) {
            mergedAttrs.put("disabled_at_epoch_ms", Long.valueOf(disabledAtEpochMs));
        }
        return AuthPrincipal.builder()
                .principalId(principalId)
                .tenantId(tenantId)
                .displayName(displayName)
                .email(email)
                .departmentId(departmentId)
                .departmentPath(departmentPath)
                .authProvider(authProvider)
                .attributes(mergedAttrs)
                .build();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DirectoryMemberRecord)) {
            return false;
        }
        DirectoryMemberRecord that = (DirectoryMemberRecord) o;
        return syncedAtEpochMs == that.syncedAtEpochMs
                && disabledAtEpochMs == that.disabledAtEpochMs
                && Objects.equals(tenantId, that.tenantId)
                && Objects.equals(principalId, that.principalId)
                && Objects.equals(displayName, that.displayName)
                && Objects.equals(email, that.email)
                && Objects.equals(departmentId, that.departmentId)
                && Objects.equals(departmentPath, that.departmentPath)
                && Objects.equals(departmentIds, that.departmentIds)
                && Objects.equals(authProvider, that.authProvider)
                && Objects.equals(externalIdType, that.externalIdType)
                && Objects.equals(externalId, that.externalId)
                && status == that.status
                && Objects.equals(attributes, that.attributes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, principalId, displayName, email, departmentId, departmentPath,
                departmentIds, authProvider, externalIdType, externalId, status,
                syncedAtEpochMs, disabledAtEpochMs, attributes);
    }

    @Override
    public String toString() {
        return "DirectoryMemberRecord{tenantId='" + tenantId + "', principalId='" + principalId
                + "', status=" + status + ", departmentId='" + departmentId
                + "', authProvider='" + authProvider + "'}";
    }

    private static String requireText(String value, String field) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private String tenantId;
        private String principalId;
        private String displayName;
        private String email;
        private String departmentId;
        private String departmentPath;
        private final Set<String> departmentIds = new LinkedHashSet<String>();
        private String authProvider;
        private String externalIdType;
        private String externalId;
        private DirectoryMemberStatus status = DirectoryMemberStatus.ACTIVE;
        private long syncedAtEpochMs;
        private long disabledAtEpochMs;
        private final Map<String, Object> attributes = new LinkedHashMap<String, Object>();

        private Builder() {
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder principalId(String principalId) {
            this.principalId = principalId;
            return this;
        }

        public Builder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder email(String email) {
            this.email = email;
            return this;
        }

        public Builder departmentId(String departmentId) {
            this.departmentId = departmentId;
            return this;
        }

        public Builder departmentPath(String departmentPath) {
            this.departmentPath = departmentPath;
            return this;
        }

        public Builder departmentIdEntry(String departmentId) {
            String trimmed = trimToNull(departmentId);
            if (trimmed != null) {
                this.departmentIds.add(trimmed);
            }
            return this;
        }

        public Builder departmentIds(Collection<String> departmentIds) {
            this.departmentIds.clear();
            if (departmentIds != null) {
                for (String id : departmentIds) {
                    departmentIdEntry(id);
                }
            }
            return this;
        }

        public Builder authProvider(String authProvider) {
            this.authProvider = authProvider;
            return this;
        }

        public Builder externalIdType(String externalIdType) {
            this.externalIdType = externalIdType;
            return this;
        }

        public Builder externalId(String externalId) {
            this.externalId = externalId;
            return this;
        }

        public Builder status(DirectoryMemberStatus status) {
            this.status = status;
            return this;
        }

        public Builder syncedAtEpochMs(long syncedAtEpochMs) {
            this.syncedAtEpochMs = syncedAtEpochMs;
            return this;
        }

        public Builder disabledAtEpochMs(long disabledAtEpochMs) {
            this.disabledAtEpochMs = disabledAtEpochMs;
            return this;
        }

        public Builder attribute(String key, Object value) {
            if (key != null && !key.trim().isEmpty()) {
                this.attributes.put(key.trim(), value);
            }
            return this;
        }

        public Builder attributes(Map<String, Object> attributes) {
            this.attributes.clear();
            if (attributes != null) {
                this.attributes.putAll(attributes);
            }
            return this;
        }

        public DirectoryMemberRecord build() {
            return new DirectoryMemberRecord(this);
        }
    }
}
