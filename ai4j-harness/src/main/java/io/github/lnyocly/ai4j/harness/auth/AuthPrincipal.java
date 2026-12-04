package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable authenticated principal identity carried across Harness APIs and plugins.
 */
public final class AuthPrincipal {

    private final String principalId;
    private final String tenantId;
    private final String displayName;
    private final String email;
    private final String departmentId;
    private final String departmentPath;
    private final String nodeId;
    private final String authProvider;
    private final Set<TenantRole> roles;
    private final Map<String, Object> attributes;
    private final long authenticatedAtEpochMs;
    private final long expiresAtEpochMs;

    private AuthPrincipal(Builder builder) {
        this.principalId = requireText(builder.principalId, "principalId");
        this.tenantId = TenantContext.normalizeTenantId(builder.tenantId);
        this.displayName = trimToNull(builder.displayName) == null ? this.principalId : builder.displayName.trim();
        this.email = trimToNull(builder.email);
        this.departmentId = trimToNull(builder.departmentId);
        this.departmentPath = trimToNull(builder.departmentPath);
        this.nodeId = trimToNull(builder.nodeId);
        this.authProvider = trimToNull(builder.authProvider);
        EnumSet<TenantRole> roleCopy = EnumSet.noneOf(TenantRole.class);
        if (builder.roles != null) {
            for (TenantRole role : builder.roles) {
                if (role != null) {
                    roleCopy.add(role);
                }
            }
        }
        if (this.nodeId != null) {
            roleCopy.add(TenantRole.WORKER_NODE);
        }
        this.roles = Collections.unmodifiableSet(roleCopy);
        Map<String, Object> attrCopy = new LinkedHashMap<String, Object>();
        if (builder.attributes != null) {
            attrCopy.putAll(builder.attributes);
        }
        this.attributes = Collections.unmodifiableMap(attrCopy);
        this.authenticatedAtEpochMs = builder.authenticatedAtEpochMs;
        this.expiresAtEpochMs = builder.expiresAtEpochMs;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        return new Builder()
                .principalId(principalId)
                .tenantId(tenantId)
                .displayName(displayName)
                .email(email)
                .departmentId(departmentId)
                .departmentPath(departmentPath)
                .nodeId(nodeId)
                .authProvider(authProvider)
                .roles(roles)
                .attributes(attributes)
                .authenticatedAtEpochMs(authenticatedAtEpochMs)
                .expiresAtEpochMs(expiresAtEpochMs);
    }

    public String getPrincipalId() {
        return principalId;
    }

    public String getTenantId() {
        return tenantId;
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

    public String getNodeId() {
        return nodeId;
    }

    public String getAuthProvider() {
        return authProvider;
    }

    public Set<TenantRole> getRoles() {
        return roles;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    public long getAuthenticatedAtEpochMs() {
        return authenticatedAtEpochMs;
    }

    public long getExpiresAtEpochMs() {
        return expiresAtEpochMs;
    }

    public boolean hasRole(TenantRole role) {
        return role != null && roles.contains(role);
    }

    /**
     * Returns true when this principal represents a worker/edge node.
     * Kernel invariants treat any principal with {@link TenantRole#WORKER_NODE} or a bound {@code nodeId}
     * as a restricted worker node regardless of any additional roles attached.
     */
    public boolean isWorkerNode() {
        return nodeId != null || roles.contains(TenantRole.WORKER_NODE);
    }

    public boolean isExpired(long nowEpochMs) {
        return expiresAtEpochMs > 0L && nowEpochMs >= expiresAtEpochMs;
    }

    public HarnessActor toHarnessActor() {
        if (isWorkerNode()) {
            return HarnessActor.builder()
                    .kind("worker")
                    .id(nodeId != null ? "fleet-node:" + nodeId : principalId)
                    .displayName(displayName)
                    .build();
        }
        if (hasRole(TenantRole.TENANT_ADMIN) || hasRole(TenantRole.WORK_OWNER)) {
            return HarnessActor.builder()
                    .kind("owner")
                    .id(principalId)
                    .displayName(displayName)
                    .build();
        }
        return HarnessActor.builder()
                .kind("human")
                .id(principalId)
                .displayName(displayName)
                .build();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AuthPrincipal)) {
            return false;
        }
        AuthPrincipal that = (AuthPrincipal) o;
        return authenticatedAtEpochMs == that.authenticatedAtEpochMs
                && expiresAtEpochMs == that.expiresAtEpochMs
                && Objects.equals(principalId, that.principalId)
                && Objects.equals(tenantId, that.tenantId)
                && Objects.equals(displayName, that.displayName)
                && Objects.equals(email, that.email)
                && Objects.equals(departmentId, that.departmentId)
                && Objects.equals(departmentPath, that.departmentPath)
                && Objects.equals(nodeId, that.nodeId)
                && Objects.equals(authProvider, that.authProvider)
                && Objects.equals(roles, that.roles)
                && Objects.equals(attributes, that.attributes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(principalId, tenantId, displayName, email, departmentId, departmentPath,
                nodeId, authProvider, roles, attributes, authenticatedAtEpochMs, expiresAtEpochMs);
    }

    @Override
    public String toString() {
        return "AuthPrincipal{principalId='" + principalId + "', tenantId='" + tenantId
                + "', roles=" + roles + ", nodeId='" + nodeId + "', authProvider='" + authProvider + "'}";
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
        private String principalId;
        private String tenantId;
        private String displayName;
        private String email;
        private String departmentId;
        private String departmentPath;
        private String nodeId;
        private String authProvider;
        private final EnumSet<TenantRole> roles = EnumSet.noneOf(TenantRole.class);
        private final Map<String, Object> attributes = new LinkedHashMap<String, Object>();
        private long authenticatedAtEpochMs;
        private long expiresAtEpochMs;

        private Builder() {
        }

        public Builder principalId(String principalId) {
            this.principalId = principalId;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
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

        public Builder nodeId(String nodeId) {
            this.nodeId = nodeId;
            return this;
        }

        public Builder authProvider(String authProvider) {
            this.authProvider = authProvider;
            return this;
        }

        public Builder role(TenantRole role) {
            if (role != null) {
                this.roles.add(role);
            }
            return this;
        }

        public Builder roles(Collection<TenantRole> roles) {
            this.roles.clear();
            if (roles != null) {
                for (TenantRole role : roles) {
                    if (role != null) {
                        this.roles.add(role);
                    }
                }
            }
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

        public Builder authenticatedAtEpochMs(long authenticatedAtEpochMs) {
            this.authenticatedAtEpochMs = authenticatedAtEpochMs;
            return this;
        }

        public Builder expiresAtEpochMs(long expiresAtEpochMs) {
            this.expiresAtEpochMs = expiresAtEpochMs;
            return this;
        }

        public AuthPrincipal build() {
            return new AuthPrincipal(this);
        }
    }
}
