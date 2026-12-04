package io.github.lnyocly.ai4j.plugin.auth.oidc;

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
 * Enterprise {@link DirectoryResolver} populated from verified OIDC JWT department/user claims
 * and optional pre-synced enterprise directory records, strictly fenced per {@code tenantId}.
 */
public final class OidcDirectoryResolver implements DirectoryResolver {

    public static final String RESOLVER_ID = "auth-oidc";

    private final Map<String, AuthPrincipal> principals = new ConcurrentHashMap<String, AuthPrincipal>();
    private final Map<String, DepartmentInfo> departments = new ConcurrentHashMap<String, DepartmentInfo>();

    public OidcDirectoryResolver registerPrincipal(AuthPrincipal principal) {
        if (principal != null) {
            principals.put(compositeKey(principal.getTenantId(), principal.getPrincipalId()), principal);
        }
        return this;
    }

    public OidcDirectoryResolver registerDepartment(DepartmentInfo department) {
        if (department != null) {
            departments.put(compositeKey(department.getTenantId(), department.getDepartmentId()), department);
        }
        return this;
    }

    void recordVerifiedToken(OidcJwtVerifier.VerifiedOidcToken verified) {
        if (verified == null) {
            return;
        }
        registerPrincipal(verified.getPrincipal());
        if (verified.getDepartment() != null) {
            registerDepartment(verified.getDepartment());
        }
    }

    void clear() {
        principals.clear();
        departments.clear();
    }

    @Override
    public String resolverId() {
        return RESOLVER_ID;
    }

    @Override
    public Optional<AuthPrincipal> findPrincipal(String tenantId, String principalId) {
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normPrincipal = HarnessSupport.trimToNull(principalId);
        if (normPrincipal == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(principals.get(compositeKey(normTenant, normPrincipal)));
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
        String normTenant = TenantContext.normalizeTenantId(tenantId);
        String normDept = HarnessSupport.trimToNull(departmentId);
        if (normDept == null) {
            return Collections.emptyList();
        }
        List<AuthPrincipal> members = new ArrayList<AuthPrincipal>();
        for (AuthPrincipal principal : principals.values()) {
            if (normTenant.equals(principal.getTenantId()) && normDept.equals(principal.getDepartmentId())) {
                members.add(principal);
            }
        }
        return Collections.unmodifiableList(members);
    }

    private static String compositeKey(String tenantId, String id) {
        return tenantId + "\u0000" + id;
    }
}
