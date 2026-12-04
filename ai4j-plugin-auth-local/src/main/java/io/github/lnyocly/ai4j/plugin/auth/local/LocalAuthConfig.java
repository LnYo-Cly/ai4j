package io.github.lnyocly.ai4j.plugin.auth.local;

import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Configuration for the zero-configuration {@code auth-local} plugin.
 */
public final class LocalAuthConfig {

    public static final String DEFAULT_OWNER_ID = "local-owner";
    public static final String DEFAULT_OWNER_NAME = "Local Owner";
    public static final String DEFAULT_DEPARTMENT_ID = "local";
    public static final String DEFAULT_DEPARTMENT_NAME = "Local Workspace";

    private final String tenantId;
    private final String ownerPrincipalId;
    private final String ownerDisplayName;
    private final String ownerEmail;
    private final String departmentId;
    private final String departmentName;
    private final String staticToken;
    private final List<AuthPrincipal> extraPrincipals;
    private final List<DepartmentInfo> extraDepartments;

    private LocalAuthConfig(Builder builder) {
        this.tenantId = TenantContext.normalizeTenantId(
                trimToNull(builder.tenantId) == null ? TenantContext.DEFAULT_TENANT_ID : builder.tenantId);
        this.ownerPrincipalId = trimToNull(builder.ownerPrincipalId) == null
                ? DEFAULT_OWNER_ID : builder.ownerPrincipalId.trim();
        this.ownerDisplayName = trimToNull(builder.ownerDisplayName) == null
                ? DEFAULT_OWNER_NAME : builder.ownerDisplayName.trim();
        this.ownerEmail = trimToNull(builder.ownerEmail);
        this.departmentId = trimToNull(builder.departmentId) == null
                ? DEFAULT_DEPARTMENT_ID : builder.departmentId.trim();
        this.departmentName = trimToNull(builder.departmentName) == null
                ? DEFAULT_DEPARTMENT_NAME : builder.departmentName.trim();
        this.staticToken = trimToNull(builder.staticToken);
        this.extraPrincipals = Collections.unmodifiableList(new ArrayList<AuthPrincipal>(builder.extraPrincipals));
        this.extraDepartments = Collections.unmodifiableList(new ArrayList<DepartmentInfo>(builder.extraDepartments));
    }

    public static LocalAuthConfig defaults() {
        return builder().build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getOwnerPrincipalId() {
        return ownerPrincipalId;
    }

    public String getOwnerDisplayName() {
        return ownerDisplayName;
    }

    public String getOwnerEmail() {
        return ownerEmail;
    }

    public String getDepartmentId() {
        return departmentId;
    }

    public String getDepartmentName() {
        return departmentName;
    }

    public String getStaticToken() {
        return staticToken;
    }

    public List<AuthPrincipal> getExtraPrincipals() {
        return extraPrincipals;
    }

    public List<DepartmentInfo> getExtraDepartments() {
        return extraDepartments;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class Builder {
        private String tenantId = TenantContext.DEFAULT_TENANT_ID;
        private String ownerPrincipalId = DEFAULT_OWNER_ID;
        private String ownerDisplayName = DEFAULT_OWNER_NAME;
        private String ownerEmail;
        private String departmentId = DEFAULT_DEPARTMENT_ID;
        private String departmentName = DEFAULT_DEPARTMENT_NAME;
        private String staticToken;
        private final List<AuthPrincipal> extraPrincipals = new ArrayList<AuthPrincipal>();
        private final List<DepartmentInfo> extraDepartments = new ArrayList<DepartmentInfo>();

        private Builder() {
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder ownerPrincipalId(String ownerPrincipalId) {
            this.ownerPrincipalId = ownerPrincipalId;
            return this;
        }

        public Builder ownerDisplayName(String ownerDisplayName) {
            this.ownerDisplayName = ownerDisplayName;
            return this;
        }

        public Builder ownerEmail(String ownerEmail) {
            this.ownerEmail = ownerEmail;
            return this;
        }

        public Builder departmentId(String departmentId) {
            this.departmentId = departmentId;
            return this;
        }

        public Builder departmentName(String departmentName) {
            this.departmentName = departmentName;
            return this;
        }

        public Builder staticToken(String staticToken) {
            this.staticToken = staticToken;
            return this;
        }

        public Builder extraPrincipal(AuthPrincipal principal) {
            if (principal != null) {
                this.extraPrincipals.add(principal);
            }
            return this;
        }

        public Builder extraPrincipals(Collection<AuthPrincipal> principals) {
            this.extraPrincipals.clear();
            if (principals != null) {
                for (AuthPrincipal p : principals) {
                    extraPrincipal(p);
                }
            }
            return this;
        }

        public Builder extraDepartment(DepartmentInfo department) {
            if (department != null) {
                this.extraDepartments.add(department);
            }
            return this;
        }

        public Builder extraDepartments(Collection<DepartmentInfo> departments) {
            this.extraDepartments.clear();
            if (departments != null) {
                for (DepartmentInfo d : departments) {
                    extraDepartment(d);
                }
            }
            return this;
        }

        public LocalAuthConfig build() {
            return new LocalAuthConfig(this);
        }
    }
}
