package io.github.lnyocly.ai4j.harness.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable authorization check request evaluated by {@link HarnessAuthorizer}
 * and enforced first by {@link KernelGovernanceGuard}.
 */
public final class AuthorizationRequest {

    private final AuthPrincipal principal;
    private final String targetTenantId;
    private final AuthAction action;
    private final String resourceType;
    private final String resourceId;
    private final String submitterPrincipalId;
    private final String targetNodeId;
    private final Map<String, Object> attributes;

    private AuthorizationRequest(Builder builder) {
        this.principal = builder.principal;
        this.targetTenantId = trimToNull(builder.targetTenantId);
        this.action = builder.action;
        this.resourceType = trimToNull(builder.resourceType);
        this.resourceId = trimToNull(builder.resourceId);
        this.submitterPrincipalId = trimToNull(builder.submitterPrincipalId);
        this.targetNodeId = trimToNull(builder.targetNodeId);
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        if (builder.attributes != null) {
            copy.putAll(builder.attributes);
        }
        this.attributes = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public AuthPrincipal getPrincipal() {
        return principal;
    }

    public String getTargetTenantId() {
        return targetTenantId;
    }

    public AuthAction getAction() {
        return action;
    }

    public String getResourceType() {
        return resourceType;
    }

    public String getResourceId() {
        return resourceId;
    }

    public String getSubmitterPrincipalId() {
        return submitterPrincipalId;
    }

    public String getTargetNodeId() {
        return targetNodeId;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private AuthPrincipal principal;
        private String targetTenantId;
        private AuthAction action;
        private String resourceType;
        private String resourceId;
        private String submitterPrincipalId;
        private String targetNodeId;
        private final Map<String, Object> attributes = new LinkedHashMap<String, Object>();

        private Builder() {
        }

        public Builder principal(AuthPrincipal principal) {
            this.principal = principal;
            return this;
        }

        public Builder targetTenantId(String targetTenantId) {
            this.targetTenantId = targetTenantId;
            return this;
        }

        public Builder action(AuthAction action) {
            this.action = action;
            return this;
        }

        public Builder resourceType(String resourceType) {
            this.resourceType = resourceType;
            return this;
        }

        public Builder resourceId(String resourceId) {
            this.resourceId = resourceId;
            return this;
        }

        public Builder submitterPrincipalId(String submitterPrincipalId) {
            this.submitterPrincipalId = submitterPrincipalId;
            return this;
        }

        public Builder targetNodeId(String targetNodeId) {
            this.targetNodeId = targetNodeId;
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

        public AuthorizationRequest build() {
            return new AuthorizationRequest(this);
        }
    }
}
