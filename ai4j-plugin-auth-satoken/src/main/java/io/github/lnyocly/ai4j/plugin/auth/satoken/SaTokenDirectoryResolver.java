package io.github.lnyocly.ai4j.plugin.auth.satoken;

import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tenant-isolated {@link DirectoryResolver} adapter for the {@code auth-satoken} plugin.
 */
public final class SaTokenDirectoryResolver implements DirectoryResolver {

    public static final String RESOLVER_ID = "auth-satoken";

    private final SaTokenAccountStore accountStore;
    private final Map<String, DepartmentInfo> departments = new ConcurrentHashMap<String, DepartmentInfo>();

    public SaTokenDirectoryResolver(SaTokenAccountStore accountStore) {
        this.accountStore = accountStore == null ? new InMemorySaTokenAccountStore() : accountStore;
    }

    public SaTokenDirectoryResolver registerDepartment(DepartmentInfo department) {
        if (department == null) {
            throw new IllegalArgumentException("department is required");
        }
        departments.put(compositeKey(department.getTenantId(), department.getDepartmentId()), department);
        return this;
    }

    @Override
    public String resolverId() {
        return RESOLVER_ID;
    }

    @Override
    public Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId) {
        return accountStore.findPrincipal(tenantId, principalId);
    }

    @Override
    public Optional<DepartmentInfo> findDepartment(String tenantId, String departmentId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normDept = HarnessSupport.trimToNull(departmentId);
        if (normDept == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(departments.get(compositeKey(normTenant, normDept)));
    }

    @Override
    public List<DepartmentInfo> listDepartments(String tenantId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        List<DepartmentInfo> result = new ArrayList<DepartmentInfo>();
        for (DepartmentInfo dept : departments.values()) {
            if (normTenant.equals(dept.getTenantId())) {
                result.add(dept);
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public List<AuthPrincipal> listDepartmentMembers(String tenantId, String departmentId) {
        return accountStore.listPrincipalsByDepartment(tenantId, departmentId);
    }

    private static String compositeKey(String tenantId, String departmentId) {
        return tenantId + "\u0000" + departmentId;
    }
}
