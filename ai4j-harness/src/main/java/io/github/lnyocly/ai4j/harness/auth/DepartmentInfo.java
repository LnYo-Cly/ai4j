package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.TenantContext;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable organizational department descriptor resolved by {@link DirectoryResolver}.
 */
public final class DepartmentInfo {

    private final String tenantId;
    private final String departmentId;
    private final String name;
    private final String parentDepartmentId;
    private final String path;
    private final Map<String, Object> attributes;

    private DepartmentInfo(Builder builder) {
        this.tenantId = TenantContext.normalizeTenantId(builder.tenantId);
        this.departmentId = requireText(builder.departmentId, "departmentId");
        this.name = trimToNull(builder.name) == null ? this.departmentId : builder.name.trim();
        this.parentDepartmentId = trimToNull(builder.parentDepartmentId);
        this.path = trimToNull(builder.path) == null ? "/" + this.departmentId : builder.path.trim();
        Map<String, Object> copy = new LinkedHashMap<String, Object>();
        if (builder.attributes != null) {
            copy.putAll(builder.attributes);
        }
        this.attributes = Collections.unmodifiableMap(copy);
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getDepartmentId() {
        return departmentId;
    }

    public String getName() {
        return name;
    }

    public String getParentDepartmentId() {
        return parentDepartmentId;
    }

    public String getPath() {
        return path;
    }

    public Map<String, Object> getAttributes() {
        return attributes;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DepartmentInfo)) {
            return false;
        }
        DepartmentInfo that = (DepartmentInfo) o;
        return Objects.equals(tenantId, that.tenantId)
                && Objects.equals(departmentId, that.departmentId)
                && Objects.equals(name, that.name)
                && Objects.equals(parentDepartmentId, that.parentDepartmentId)
                && Objects.equals(path, that.path)
                && Objects.equals(attributes, that.attributes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, departmentId, name, parentDepartmentId, path, attributes);
    }

    @Override
    public String toString() {
        return "DepartmentInfo{tenantId='" + tenantId + "', departmentId='" + departmentId
                + "', name='" + name + "', path='" + path + "'}";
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
        private String departmentId;
        private String name;
        private String parentDepartmentId;
        private String path;
        private final Map<String, Object> attributes = new LinkedHashMap<String, Object>();

        private Builder() {
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder departmentId(String departmentId) {
            this.departmentId = departmentId;
            return this;
        }

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Builder parentDepartmentId(String parentDepartmentId) {
            this.parentDepartmentId = parentDepartmentId;
            return this;
        }

        public Builder path(String path) {
            this.path = path;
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

        public DepartmentInfo build() {
            return new DepartmentInfo(this);
        }
    }
}
