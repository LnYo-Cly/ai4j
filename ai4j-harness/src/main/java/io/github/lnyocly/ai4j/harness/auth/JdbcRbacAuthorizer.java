package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JDBC-backed multi-tenant RBAC {@link HarnessAuthorizer} operating through
 * {@link DataSource}, {@link TenantContext#executeInTransaction}, and {@link HarnessSqlDialect}.
 *
 * <p>Stores tenant role bindings in {@code ai4j_harness_tenant_roles}. On PostgreSQL,
 * enables {@code ENABLE + FORCE ROW LEVEL SECURITY} with fail-closed tenant policy
 * {@code tenant_id = NULLIF(current_setting('app.tenant_id', true), '')}.</p>
 */
public final class JdbcRbacAuthorizer implements HarnessAuthorizer {

    public static final String TABLE_TENANT_ROLES = "ai4j_harness_tenant_roles";

    private static final String DDL_ROLES =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_tenant_roles ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "principal_id VARCHAR(255) NOT NULL, "
                    + "role_name VARCHAR(64) NOT NULL, "
                    + "department_id VARCHAR(255), "
                    + "granted_by VARCHAR(255), "
                    + "granted_at BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, principal_id, role_name))";

    private static final String IDX_ROLES_PRINCIPAL =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_tenant_roles_principal "
                    + "ON ai4j_harness_tenant_roles (tenant_id, principal_id)";

    private static final String RLS_ENABLE_ROLES =
            "ALTER TABLE ai4j_harness_tenant_roles ENABLE ROW LEVEL SECURITY";

    private static final String RLS_FORCE_ROLES =
            "ALTER TABLE ai4j_harness_tenant_roles FORCE ROW LEVEL SECURITY";

    private static final String RLS_POLICY_ROLES =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_tenant_roles' "
                    + "AND policyname = 'p_ai4j_harness_tenant_roles_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_tenant_roles_tenant_isolation ON ai4j_harness_tenant_roles "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String PG_CHECK_FORCE_RLS =
            "SELECT COUNT(*) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = current_schema() "
                    + "AND c.relname = 'ai4j_harness_tenant_roles' "
                    + "AND c.relrowsecurity = true AND c.relforcerowsecurity = true";

    private static final String PG_CHECK_POLICY =
            "SELECT COUNT(*) FROM pg_policies "
                    + "WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_tenant_roles' "
                    + "AND policyname = 'p_ai4j_harness_tenant_roles_tenant_isolation'";

    private static final String PG_UPSERT_ROLE =
            "INSERT INTO ai4j_harness_tenant_roles "
                    + "(tenant_id, principal_id, role_name, department_id, granted_by, granted_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, principal_id, role_name) DO UPDATE SET "
                    + "department_id = EXCLUDED.department_id, "
                    + "granted_by = EXCLUDED.granted_by, "
                    + "updated_at = EXCLUDED.updated_at";

    private static final String H2_UPDATE_ROLE =
            "UPDATE ai4j_harness_tenant_roles SET department_id = ?, granted_by = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND principal_id = ? AND role_name = ?";

    private static final String H2_INSERT_ROLE =
            "INSERT INTO ai4j_harness_tenant_roles "
                    + "(tenant_id, principal_id, role_name, department_id, granted_by, granted_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_DELETE_ROLE =
            "DELETE FROM ai4j_harness_tenant_roles WHERE tenant_id = ? AND principal_id = ? AND role_name = ?";

    private static final String SQL_LIST_PRINCIPAL_ROLES =
            "SELECT role_name FROM ai4j_harness_tenant_roles WHERE tenant_id = ? AND principal_id = ?";

    private static final String SQL_LIST_TENANT_BINDINGS =
            "SELECT tenant_id, principal_id, role_name, department_id, granted_by, granted_at, updated_at "
                    + "FROM ai4j_harness_tenant_roles WHERE tenant_id = ? ORDER BY principal_id, role_name";

    private static final long ROLE_CACHE_TTL_MILLIS = 2_000L;
    private static final int ROLE_CACHE_MAX_ENTRIES = 16_384;

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;
    private final boolean mergePrincipalRoles;
    private final ConcurrentHashMap<String, CachedRoleSet> roleCache = new ConcurrentHashMap<String, CachedRoleSet>();
    private volatile ProjectMemberStore projectMemberStore;

    public JdbcRbacAuthorizer(DataSource dataSource) {
        this(dataSource, HarnessSqlDialect.detect(dataSource), true, false);
    }

    public JdbcRbacAuthorizer(DataSource dataSource,
                              HarnessSqlDialect dialect,
                              boolean autoInitializeSchema,
                              boolean mergePrincipalRoles) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        this.dataSource = dataSource;
        this.dialect = dialect;
        this.mergePrincipalRoles = mergePrincipalRoles;
        if (autoInitializeSchema) {
            initializeSchema();
        } else {
            verifySchemaSecurity();
        }
    }

    public void setProjectMemberStore(ProjectMemberStore projectMemberStore) {
        this.projectMemberStore = projectMemberStore;
    }

    public ProjectMemberStore getProjectMemberStore() {
        return projectMemberStore;
    }

    /** Returns true when {@code principal} holds genuine {@link TenantRole#TENANT_ADMIN} authority in {@code targetTenant}. */
    public boolean isTenantAdmin(String targetTenant, AuthPrincipal principal) {
        if (principal == null) {
            return false;
        }
        if (mergePrincipalRoles && principal.hasRole(TenantRole.TENANT_ADMIN)) {
            return true;
        }
        String normTenant = TenantContext.normalizeTenantId(targetTenant);
        return listRoles(normTenant, principal.getPrincipalId()).contains(TenantRole.TENANT_ADMIN);
    }

    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    /** Creates {@code ai4j_harness_tenant_roles}, its index, and PostgreSQL FORCE RLS policy idempotently. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(DDL_ROLES);
                st.executeUpdate(IDX_ROLES_PRINCIPAL);
                if (dialect.supportsRowLevelSecurity()) {
                    st.execute(RLS_ENABLE_ROLES);
                    st.execute(RLS_FORCE_ROLES);
                    st.execute(RLS_POLICY_ROLES);
                }
                connection.commit();
            } catch (SQLException error) {
                rollbackQuietly(connection);
                throw new HarnessStoreException("failed to initialize ai4j_harness_tenant_roles schema", error);
            } finally {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Best-effort pool state reset.
                }
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to initialize ai4j_harness_tenant_roles schema", error);
        }
    }

    /** Returns true if PostgreSQL FORCE RLS and tenant policy are enforced (always true on H2). */
    public boolean isRlsEnforced() {
        if (!dialect.supportsRowLevelSecurity()) {
            return true;
        }
        try (Connection connection = dataSource.getConnection()) {
            return checkPgRlsEnforced(connection);
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to verify RLS status on ai4j_harness_tenant_roles", error);
        }
    }

    private void verifySchemaSecurity() {
        if (!dialect.supportsRowLevelSecurity()) {
            return;
        }
        if (!isRlsEnforced()) {
            throw new HarnessStoreException(
                    "ai4j_harness_tenant_roles lacks PostgreSQL FORCE ROW LEVEL SECURITY or tenant policy");
        }
    }

    /**
     * Grants a {@link TenantRole} to {@code principalId} in {@code tenantId} without operator check
     * (for bootstrap / administrative seeding).
     */
    public TenantRoleBinding grantRole(String tenantId,
                                       String principalId,
                                       TenantRole role,
                                       String departmentId,
                                       String grantedBy) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        if (role == null) {
            throw new IllegalArgumentException("role is required");
        }
        final String normDept = HarnessSupport.trimToNull(departmentId);
        final String normGranter = HarnessSupport.trimToNull(grantedBy);
        final long now = HarnessSupport.now();
        TenantRoleBinding binding = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to grant tenant role", new TenantContext.TenantConnectionAction<TenantRoleBinding>() {
                    @Override
                    public TenantRoleBinding run(Connection connection, String activeTenant) throws SQLException {
                        if (dialect == HarnessSqlDialect.POSTGRESQL) {
                            try (PreparedStatement st = connection.prepareStatement(PG_UPSERT_ROLE)) {
                                st.setString(1, activeTenant);
                                st.setString(2, normPrincipal);
                                st.setString(3, role.name());
                                setNullableString(st, 4, normDept);
                                setNullableString(st, 5, normGranter);
                                st.setLong(6, now);
                                st.setLong(7, now);
                                st.executeUpdate();
                            }
                        } else {
                            int updated;
                            try (PreparedStatement st = connection.prepareStatement(H2_UPDATE_ROLE)) {
                                setNullableString(st, 1, normDept);
                                setNullableString(st, 2, normGranter);
                                st.setLong(3, now);
                                st.setString(4, activeTenant);
                                st.setString(5, normPrincipal);
                                st.setString(6, role.name());
                                updated = st.executeUpdate();
                            }
                            if (updated == 0) {
                                try (PreparedStatement st = connection.prepareStatement(H2_INSERT_ROLE)) {
                                    st.setString(1, activeTenant);
                                    st.setString(2, normPrincipal);
                                    st.setString(3, role.name());
                                    setNullableString(st, 4, normDept);
                                    setNullableString(st, 5, normGranter);
                                    st.setLong(6, now);
                                    st.setLong(7, now);
                                    st.executeUpdate();
                                }
                            }
                        }
                        return new TenantRoleBinding(activeTenant, normPrincipal, role, normDept, normGranter, now, now);
                    }
                });
        invalidateRoleCache(normTenant, normPrincipal);
        return binding;
    }

    /**
     * Operator-authorized role grant enforcing {@link AuthAction#MANAGE_TENANT_ROLES} and kernel iron laws.
     */
    public TenantRoleBinding grantRole(AuthPrincipal operator,
                                       String targetTenantId,
                                       String principalId,
                                       TenantRole role,
                                       String departmentId) {
        check(AuthorizationRequest.builder()
                .principal(operator)
                .targetTenantId(targetTenantId)
                .action(AuthAction.MANAGE_TENANT_ROLES)
                .resourceType("tenant_role")
                .resourceId(principalId)
                .build());
        return grantRole(targetTenantId, principalId, role, departmentId, operator.getPrincipalId());
    }

    /** Revokes a {@link TenantRole} from {@code principalId} in {@code tenantId}. */
    public boolean revokeRole(String tenantId, String principalId, TenantRole role) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        if (role == null) {
            throw new IllegalArgumentException("role is required");
        }
        boolean revoked = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to revoke tenant role", new TenantContext.TenantConnectionAction<Boolean>() {
                    @Override
                    public Boolean run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(SQL_DELETE_ROLE)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normPrincipal);
                            st.setString(3, role.name());
                            return Boolean.valueOf(st.executeUpdate() > 0);
                        }
                    }
                }).booleanValue();
        invalidateRoleCache(normTenant, normPrincipal);
        return revoked;
    }

    /** Operator-authorized role revocation enforcing {@link AuthAction#MANAGE_TENANT_ROLES}. */
    public boolean revokeRole(AuthPrincipal operator,
                              String targetTenantId,
                              String principalId,
                              TenantRole role) {
        check(AuthorizationRequest.builder()
                .principal(operator)
                .targetTenantId(targetTenantId)
                .action(AuthAction.MANAGE_TENANT_ROLES)
                .resourceType("tenant_role")
                .resourceId(principalId)
                .build());
        return revokeRole(targetTenantId, principalId, role);
    }

    /** Lists all persisted {@link TenantRole}s for {@code principalId} in {@code tenantId}. */
    public Set<TenantRole> listRoles(String tenantId, String principalId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        final String cacheKey = normTenant + '\0' + normPrincipal;
        long now = System.currentTimeMillis();
        CachedRoleSet cached = roleCache.get(cacheKey);
        if (cached != null && now < cached.expiresAtEpochMs) {
            return cached.roles;
        }
        Set<TenantRole> loaded = TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to query tenant roles", new TenantContext.TenantConnectionAction<Set<TenantRole>>() {
                    @Override
                    public Set<TenantRole> run(Connection connection, String activeTenant) throws SQLException {
                        EnumSet<TenantRole> roles = EnumSet.noneOf(TenantRole.class);
                        try (PreparedStatement st = connection.prepareStatement(SQL_LIST_PRINCIPAL_ROLES)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normPrincipal);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    TenantRole parsed = TenantRole.fromName(rs.getString(1));
                                    if (parsed != null) {
                                        roles.add(parsed);
                                    }
                                }
                            }
                        }
                        return Collections.unmodifiableSet(roles);
                    }
                });
        if (roleCache.size() >= ROLE_CACHE_MAX_ENTRIES) {
            roleCache.clear();
        }
        roleCache.put(cacheKey, new CachedRoleSet(loaded, now + ROLE_CACHE_TTL_MILLIS));
        return loaded;
    }

    /** Immediately evicts cached tenant role entries for {@code tenantId} (used on cross-replica invalidation). */
    public void invalidateTenantCache(String tenantId) {
        String prefix = TenantContext.normalizeTenantId(tenantId) + '\0';
        for (String key : roleCache.keySet()) {
            if (key != null && key.startsWith(prefix)) {
                roleCache.remove(key);
            }
        }
    }

    private void invalidateRoleCache(String tenantId, String principalId) {
        roleCache.remove(tenantId + '\0' + principalId);
    }

    private static final class CachedRoleSet {
        final Set<TenantRole> roles;
        final long expiresAtEpochMs;

        CachedRoleSet(Set<TenantRole> roles, long expiresAtEpochMs) {
            this.roles = roles;
            this.expiresAtEpochMs = expiresAtEpochMs;
        }
    }

    /** Lists all role bindings within {@code tenantId}. */
    public List<TenantRoleBinding> listTenantBindings(String tenantId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list tenant role bindings", new TenantContext.TenantConnectionAction<List<TenantRoleBinding>>() {
                    @Override
                    public List<TenantRoleBinding> run(Connection connection, String activeTenant) throws SQLException {
                        List<TenantRoleBinding> bindings = new ArrayList<TenantRoleBinding>();
                        try (PreparedStatement st = connection.prepareStatement(SQL_LIST_TENANT_BINDINGS)) {
                            st.setString(1, activeTenant);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    TenantRole role = TenantRole.fromName(rs.getString(3));
                                    if (role != null) {
                                        bindings.add(new TenantRoleBinding(
                                                rs.getString(1),
                                                rs.getString(2),
                                                role,
                                                rs.getString(4),
                                                rs.getString(5),
                                                rs.getLong(6),
                                                rs.getLong(7)));
                                    }
                                }
                            }
                        }
                        return Collections.unmodifiableList(bindings);
                    }
                });
    }

    @Override
    public AuthorizationDecision evaluate(AuthorizationRequest request) {
        AuthorizationDecision kernelDenial = KernelGovernanceGuard.checkInvariants(request);
        if (kernelDenial != null) {
            return kernelDenial;
        }
        AuthPrincipal principal = request.getPrincipal();
        String targetTenant = TenantContext.normalizeTenantId(request.getTargetTenantId());
        AuthAction action = request.getAction();

        String projectId = extractProjectId(request);
        ProjectMemberStore memberStore = this.projectMemberStore;

        // Worker node principals have already passed KernelGovernanceGuard minimal-privilege checks.
        // When project membership integration is active, also enforce separate human-vs-device checks
        // and block new claims from devices whose owning human member was revoked.
        if (principal.isWorkerNode()) {
            if (memberStore != null) {
                String effectiveNodeId = HarnessSupport.trimToNull(principal.getNodeId());
                if (effectiveNodeId == null) {
                    effectiveNodeId = HarnessSupport.trimToNull(request.getTargetNodeId());
                }
                if (effectiveNodeId != null
                        && memberStore.isDeviceBlockedForClaims(targetTenant, effectiveNodeId, projectId)) {
                    return AuthorizationDecision.deny(
                            ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                            "device '" + effectiveNodeId + "' lacks active human project membership or was blocked"
                                    + (projectId == null ? "" : " for project '" + projectId + "'"));
                }
            }
            return AuthorizationDecision.allow("WORKER_NODE minimal execution privilege granted");
        }

        EnumSet<TenantRole> effectiveRoles = EnumSet.noneOf(TenantRole.class);
        Set<TenantRole> persistedRoles = listRoles(targetTenant, principal.getPrincipalId());

        if (memberStore != null && projectId != null) {
            ProjectMemberRecord member = memberStore.findMember(
                    targetTenant, projectId, principal.getPrincipalId());
            if (member != null && member.getStatus() == ProjectMemberStatus.REVOKED) {
                return AuthorizationDecision.deny(
                        ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                        "principal '" + principal.getPrincipalId()
                                + "' is not ACTIVE in project '" + projectId
                                + "' (status=" + member.getStatus() + ")");
            }
            boolean isGenuineTenantAdmin = persistedRoles.contains(TenantRole.TENANT_ADMIN)
                    || (mergePrincipalRoles && principal.hasRole(TenantRole.TENANT_ADMIN));
            if (isGenuineTenantAdmin) {
                if (isRoleAllowed(TenantRole.TENANT_ADMIN, action)) {
                    return AuthorizationDecision.allow("granted by role TENANT_ADMIN");
                }
            }
            if (member == null || member.getStatus() != ProjectMemberStatus.ACTIVE) {
                return AuthorizationDecision.deny(
                        ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                        "principal '" + principal.getPrincipalId()
                                + "' is not an ACTIVE member of project '" + projectId + "'");
            }
            TenantRole projectRole = member.getRole() == null ? null : member.getRole().toTenantRole();
            if (projectRole != null && isRoleAllowed(projectRole, action)) {
                return AuthorizationDecision.allow("granted by project role " + member.getRole().name());
            }
            return AuthorizationDecision.deny(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "project role " + member.getRole() + " in project '" + projectId
                            + "' do not permit action " + action.name());
        }

        effectiveRoles.addAll(persistedRoles);
        boolean allowMergedPrincipalRoles = mergePrincipalRoles;
        if (memberStore != null && persistedRoles.isEmpty()) {
            List<ProjectMemberRecord> memberships = memberStore.listMembershipsForPrincipal(
                    targetTenant, principal.getPrincipalId());
            boolean hasActive = false;
            boolean hasRevoked = false;
            for (ProjectMemberRecord rec : memberships) {
                if (rec.getStatus() == ProjectMemberStatus.ACTIVE) {
                    hasActive = true;
                    if (rec.getRole() != null) {
                        effectiveRoles.add(rec.getRole().toTenantRole());
                    }
                } else if (rec.getStatus() == ProjectMemberStatus.REVOKED) {
                    hasRevoked = true;
                }
            }
            if (hasRevoked && !hasActive) {
                allowMergedPrincipalRoles = false;
                return AuthorizationDecision.deny(
                        ProjectMemberService.ERROR_MEMBER_NOT_ACTIVE,
                        "principal '" + principal.getPrincipalId()
                                + "' membership has been revoked in tenant '" + targetTenant + "'");
            }
        }

        if (allowMergedPrincipalRoles && principal.getRoles() != null) {
            effectiveRoles.addAll(principal.getRoles());
        }
        if (effectiveRoles.isEmpty()) {
            return AuthorizationDecision.deny(
                    HarnessAuthorizationException.ERROR_FORBIDDEN,
                    "principal '" + principal.getPrincipalId() + "' holds no roles in tenant '" + targetTenant + "'");
        }

        for (TenantRole role : effectiveRoles) {
            if (isRoleAllowed(role, action)) {
                return AuthorizationDecision.allow("granted by role " + role.name());
            }
        }
        return AuthorizationDecision.deny(
                HarnessAuthorizationException.ERROR_FORBIDDEN,
                "roles " + effectiveRoles + " in tenant '" + targetTenant
                        + "' do not permit action " + action.name());
    }

    /** Pure RBAC role-to-action permission matrix (always evaluated after {@link KernelGovernanceGuard}). */
    public static boolean isRoleAllowed(TenantRole role, AuthAction action) {
        if (role == null || action == null) {
            return false;
        }
        switch (role) {
            case TENANT_ADMIN:
                return true;
            case WORK_OWNER:
                return !action.isTenantAdmin();
            case MEMBER:
                return !action.isTenantAdmin()
                        && !action.isNodeManagement()
                        && !action.isHighRiskGovernance();
            case OBSERVER:
                return action == AuthAction.READ_LEDGER
                        || action == AuthAction.READ_DIRECTORY
                        || action == AuthAction.READ_NODES
                        || action == AuthAction.READ_PEER_INBOX;
            case WORKER_NODE:
                return action.isWorkerNodeAllowed();
            default:
                return false;
        }
    }

    private static boolean checkPgRlsEnforced(Connection connection) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(PG_CHECK_FORCE_RLS);
             ResultSet rs = st.executeQuery()) {
            if (!rs.next() || rs.getInt(1) < 1) {
                return false;
            }
        }
        try (PreparedStatement st = connection.prepareStatement(PG_CHECK_POLICY);
             ResultSet rs = st.executeQuery()) {
            return rs.next() && rs.getInt(1) >= 1;
        }
    }

    private static void setNullableString(PreparedStatement st, int index, String value) throws SQLException {
        if (value == null) {
            st.setNull(index, Types.VARCHAR);
        } else {
            st.setString(index, value);
        }
    }

    private static String extractProjectId(AuthorizationRequest request) {
        if (request == null) {
            return null;
        }
        if (request.getAttributes() != null) {
            Object attr = request.getAttributes().get("projectId");
            if (attr != null) {
                String trimmed = ProjectMemberService.normalizeProjectId(String.valueOf(attr));
                if (trimmed != null) {
                    return trimmed;
                }
            }
        }
        if ("project".equalsIgnoreCase(request.getResourceType())) {
            return ProjectMemberService.normalizeProjectId(request.getResourceId());
        }
        return null;
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve original exception.
        }
    }
}
