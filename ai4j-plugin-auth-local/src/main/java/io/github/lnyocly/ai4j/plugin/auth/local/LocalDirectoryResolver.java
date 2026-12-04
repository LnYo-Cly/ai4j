package io.github.lnyocly.ai4j.plugin.auth.local;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Static single-tenant local {@link DirectoryResolver} paired with {@link LocalIdentityProvider}.
 */
public final class LocalDirectoryResolver implements DirectoryResolver {

    public static final String RESOLVER_ID = "auth-local";

    private final String tenantId;
    private final Map<String, AuthPrincipal> principals;
    private final Map<String, DepartmentInfo> departments;

    public LocalDirectoryResolver() {
        this(LocalAuthConfig.defaults());
    }

    public LocalDirectoryResolver(LocalAuthConfig config) {
        LocalAuthConfig effective = config == null ? LocalAuthConfig.defaults() : config;
        this.tenantId = effective.getTenantId();

        Map<String, DepartmentInfo> deptMap = new LinkedHashMap<String, DepartmentInfo>();
        DepartmentInfo rootDept = DepartmentInfo.builder()
                .tenantId(tenantId)
                .departmentId(effective.getDepartmentId())
                .name(effective.getDepartmentName())
                .path("/" + effective.getDepartmentId())
                .build();
        deptMap.put(rootDept.getDepartmentId(), rootDept);
        for (DepartmentInfo extra : effective.getExtraDepartments()) {
            if (extra != null && tenantId.equals(extra.getTenantId())) {
                deptMap.put(extra.getDepartmentId(), extra);
            }
        }
        this.departments = Collections.unmodifiableMap(deptMap);

        Map<String, AuthPrincipal> principalMap = new LinkedHashMap<String, AuthPrincipal>();
        AuthPrincipal owner = AuthPrincipal.builder()
                .principalId(effective.getOwnerPrincipalId())
                .tenantId(tenantId)
                .displayName(effective.getOwnerDisplayName())
                .email(effective.getOwnerEmail())
                .departmentId(effective.getDepartmentId())
                .departmentPath(rootDept.getPath())
                .authProvider(LocalIdentityProvider.PROVIDER_ID)
                .role(TenantRole.TENANT_ADMIN)
                .role(TenantRole.WORK_OWNER)
                .build();
        principalMap.put(owner.getPrincipalId(), owner);
        for (AuthPrincipal extra : effective.getExtraPrincipals()) {
            if (extra != null && tenantId.equals(extra.getTenantId())) {
                principalMap.put(extra.getPrincipalId(), extra);
            }
        }
        this.principals = Collections.unmodifiableMap(principalMap);
    }

    @Override
    public String resolverId() {
        return RESOLVER_ID;
    }

    @Override
    public Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normPrincipal = HarnessSupport.trimToNull(principalId);
        if (!this.tenantId.equals(normTenant) || normPrincipal == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(principals.get(normPrincipal));
    }

    @Override
    public Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normDept = HarnessSupport.trimToNull(departmentId);
        if (!this.tenantId.equals(normTenant) || normDept == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(departments.get(normDept));
    }

    @Override
    public List<DepartmentInfo> listDepartments(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (!this.tenantId.equals(normTenant)) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<DepartmentInfo>(departments.values()));
    }

    @Override
    public List<AuthPrincipal> listDepartmentMembers(String tenantId, String departmentId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normDept = HarnessSupport.trimToNull(departmentId);
        if (!this.tenantId.equals(normTenant) || normDept == null) {
            return Collections.emptyList();
        }
        List<AuthPrincipal> members = new ArrayList<AuthPrincipal>();
        for (AuthPrincipal principal : principals.values()) {
            if (normDept.equals(principal.getDepartmentId())) {
                members.add(principal);
            }
        }
        return Collections.unmodifiableList(members);
    }
}
