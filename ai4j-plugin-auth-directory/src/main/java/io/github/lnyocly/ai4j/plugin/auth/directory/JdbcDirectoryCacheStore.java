package io.github.lnyocly.ai4j.plugin.auth.directory;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.DepartmentInfo;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * JDBC-backed multi-tenant {@link DirectoryCacheStore} operating through {@link DataSource},
 * {@link TenantContext#executeInTransaction}, and {@link HarnessSqlDialect}.
 *
 * <p>Persists mirrored departments in {@code ai4j_harness_directory_depts} and members in
 * {@code ai4j_harness_directory_members}. On PostgreSQL, enforces {@code ENABLE + FORCE ROW LEVEL SECURITY}
 * with fail-closed tenant isolation policies on both tables.</p>
 */
public final class JdbcDirectoryCacheStore implements DirectoryCacheStore {

    public static final String TABLE_DEPTS = DirectoryCacheSchemaSql.TABLE_DEPTS;
    public static final String TABLE_MEMBERS = DirectoryCacheSchemaSql.TABLE_MEMBERS;

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;

    public JdbcDirectoryCacheStore(DataSource dataSource) {
        this(dataSource, HarnessSqlDialect.detect(dataSource), true);
    }

    public JdbcDirectoryCacheStore(DataSource dataSource,
                                   HarnessSqlDialect dialect,
                                   boolean autoInitializeSchema) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        this.dataSource = dataSource;
        this.dialect = dialect;
        if (autoInitializeSchema) {
            initializeSchema();
        } else {
            verifySchemaSecurity();
        }
    }

    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    /** Creates directory mirror tables, indexes, and PostgreSQL FORCE RLS policies idempotently. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                if (dialect == HarnessSqlDialect.POSTGRESQL) {
                    st.executeUpdate(DirectoryCacheSchemaSql.DDL_DEPTS_PG);
                    st.executeUpdate(DirectoryCacheSchemaSql.DDL_MEMBERS_PG);
                } else {
                    st.executeUpdate(DirectoryCacheSchemaSql.DDL_DEPTS_H2);
                    st.executeUpdate(DirectoryCacheSchemaSql.DDL_MEMBERS_H2);
                }
                st.executeUpdate(DirectoryCacheSchemaSql.IDX_DEPTS_PARENT);
                st.executeUpdate(DirectoryCacheSchemaSql.IDX_MEMBERS_STATUS);
                st.executeUpdate(DirectoryCacheSchemaSql.IDX_MEMBERS_DEPT);
                if (dialect.supportsRowLevelSecurity()) {
                    st.execute(DirectoryCacheSchemaSql.RLS_ENABLE_DEPTS);
                    st.execute(DirectoryCacheSchemaSql.RLS_FORCE_DEPTS);
                    st.execute(DirectoryCacheSchemaSql.RLS_POLICY_DEPTS);
                    st.execute(DirectoryCacheSchemaSql.RLS_ENABLE_MEMBERS);
                    st.execute(DirectoryCacheSchemaSql.RLS_FORCE_MEMBERS);
                    st.execute(DirectoryCacheSchemaSql.RLS_POLICY_MEMBERS);
                }
                connection.commit();
            } catch (SQLException error) {
                rollbackQuietly(connection);
                throw new HarnessStoreException("failed to initialize directory mirror cache schema", error);
            } finally {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Best-effort pool state reset.
                }
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to initialize directory mirror cache schema", error);
        }
    }

    /** Returns true if PostgreSQL FORCE RLS and policies are enforced on both tables (always true on H2). */
    public boolean isRlsEnforced() {
        if (!dialect.supportsRowLevelSecurity()) {
            return true;
        }
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.PG_CHECK_FORCE_RLS);
                 ResultSet rs = st.executeQuery()) {
                if (!rs.next() || rs.getInt(1) < 2) {
                    return false;
                }
            }
            try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.PG_CHECK_POLICIES);
                 ResultSet rs = st.executeQuery()) {
                return rs.next() && rs.getInt(1) >= 2;
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to verify RLS status on directory mirror tables", error);
        }
    }

    private void verifySchemaSecurity() {
        if (!dialect.supportsRowLevelSecurity()) {
            return;
        }
        if (!isRlsEnforced()) {
            throw new HarnessStoreException(
                    "directory mirror tables lack PostgreSQL FORCE ROW LEVEL SECURITY or tenant policies");
        }
    }

    @Override
    public Optional<DirectoryMemberRecord> findMember(String tenantId,
                                                      final String principalId,
                                                      final boolean includeDisabled) {
        if (principalId == null || principalId.trim().isEmpty()) {
            return Optional.empty();
        }
        final String normPrincipal = principalId.trim();
        return TenantContext.executeInTransaction(dataSource, dialect, tenantId, true,
                "failed to find mirrored directory member",
                new TenantContext.TenantConnectionAction<Optional<DirectoryMemberRecord>>() {
                    @Override
                    public Optional<DirectoryMemberRecord> run(Connection connection, String activeTenant)
                            throws SQLException {
                        String sql = includeDisabled
                                ? DirectoryCacheSchemaSql.SQL_FIND_MEMBER_ANY
                                : DirectoryCacheSchemaSql.SQL_FIND_MEMBER_ACTIVE;
                        try (PreparedStatement st = connection.prepareStatement(sql)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normPrincipal);
                            try (ResultSet rs = st.executeQuery()) {
                                if (rs.next()) {
                                    return Optional.of(readMember(rs));
                                }
                            }
                        }
                        return Optional.empty();
                    }
                });
    }

    @Override
    public Optional<DepartmentInfo> findDepartment(String tenantId, final String departmentId) {
        if (departmentId == null || departmentId.trim().isEmpty()) {
            return Optional.empty();
        }
        final String normDept = departmentId.trim();
        return TenantContext.executeInTransaction(dataSource, dialect, tenantId, true,
                "failed to find mirrored directory department",
                new TenantContext.TenantConnectionAction<Optional<DepartmentInfo>>() {
                    @Override
                    public Optional<DepartmentInfo> run(Connection connection, String activeTenant)
                            throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.SQL_FIND_DEPT)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normDept);
                            try (ResultSet rs = st.executeQuery()) {
                                if (rs.next()) {
                                    return Optional.of(readDepartment(rs));
                                }
                            }
                        }
                        return Optional.empty();
                    }
                });
    }

    @Override
    public List<DepartmentInfo> listDepartments(String tenantId) {
        return TenantContext.executeInTransaction(dataSource, dialect, tenantId, true,
                "failed to list mirrored directory departments",
                new TenantContext.TenantConnectionAction<List<DepartmentInfo>>() {
                    @Override
                    public List<DepartmentInfo> run(Connection connection, String activeTenant) throws SQLException {
                        List<DepartmentInfo> result = new ArrayList<DepartmentInfo>();
                        try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.SQL_LIST_DEPTS)) {
                            st.setString(1, activeTenant);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    result.add(readDepartment(rs));
                                }
                            }
                        }
                        return Collections.unmodifiableList(result);
                    }
                });
    }

    @Override
    public List<DirectoryMemberRecord> listDepartmentMembers(String tenantId,
                                                             String departmentId,
                                                             boolean includeDisabled) {
        if (departmentId == null || departmentId.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String normDept = departmentId.trim();
        List<DirectoryMemberRecord> all = listAllMembers(tenantId, includeDisabled);
        List<DirectoryMemberRecord> filtered = new ArrayList<DirectoryMemberRecord>();
        for (DirectoryMemberRecord member : all) {
            if (member.belongsToDepartment(normDept)) {
                filtered.add(member);
            }
        }
        return Collections.unmodifiableList(filtered);
    }

    @Override
    public List<DirectoryMemberRecord> listAllMembers(String tenantId, final boolean includeDisabled) {
        return TenantContext.executeInTransaction(dataSource, dialect, tenantId, true,
                "failed to list mirrored directory members",
                new TenantContext.TenantConnectionAction<List<DirectoryMemberRecord>>() {
                    @Override
                    public List<DirectoryMemberRecord> run(Connection connection, String activeTenant)
                            throws SQLException {
                        String sql = includeDisabled
                                ? DirectoryCacheSchemaSql.SQL_LIST_MEMBERS_ANY
                                : DirectoryCacheSchemaSql.SQL_LIST_MEMBERS_ACTIVE;
                        List<DirectoryMemberRecord> result = new ArrayList<DirectoryMemberRecord>();
                        try (PreparedStatement st = connection.prepareStatement(sql)) {
                            st.setString(1, activeTenant);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    result.add(readMember(rs));
                                }
                            }
                        }
                        return Collections.unmodifiableList(result);
                    }
                });
    }

    @Override
    public long getLastSyncedAtEpochMs(String tenantId) {
        return TenantContext.executeInTransaction(dataSource, dialect, tenantId, true,
                "failed to read directory last synced timestamp",
                new TenantContext.TenantConnectionAction<Long>() {
                    @Override
                    public Long run(Connection connection, String activeTenant) throws SQLException {
                        long deptMax = queryLong(connection, DirectoryCacheSchemaSql.SQL_LAST_SYNCED_DEPTS, activeTenant);
                        long memberMax = queryLong(connection, DirectoryCacheSchemaSql.SQL_LAST_SYNCED_MEMBERS, activeTenant);
                        return Long.valueOf(Math.max(deptMax, memberMax));
                    }
                }).longValue();
    }

    @Override
    public SnapshotDiff replaceTenantSnapshot(String tenantId,
                                              final List<DepartmentInfo> departments,
                                              final List<DirectoryMemberRecord> activeMembers,
                                              final long syncedAtEpochMs) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final List<DepartmentInfo> safeDepts = new ArrayList<DepartmentInfo>();
        if (departments != null) {
            for (DepartmentInfo dept : departments) {
                if (dept != null) {
                    if (!normTenant.equals(dept.getTenantId())) {
                        throw new IllegalArgumentException("cross-tenant department rejected: "
                                + dept.getTenantId() + " != " + normTenant);
                    }
                    safeDepts.add(dept);
                }
            }
        }
        final Map<String, DirectoryMemberRecord> incomingActive = new LinkedHashMap<String, DirectoryMemberRecord>();
        if (activeMembers != null) {
            for (DirectoryMemberRecord member : activeMembers) {
                if (member != null) {
                    if (!normTenant.equals(member.getTenantId())) {
                        throw new IllegalArgumentException("cross-tenant member rejected: "
                                + member.getTenantId() + " != " + normTenant);
                    }
                    DirectoryMemberRecord activeCopy = member.toBuilder()
                            .status(DirectoryMemberStatus.ACTIVE)
                            .syncedAtEpochMs(syncedAtEpochMs)
                            .disabledAtEpochMs(0L)
                            .build();
                    incomingActive.put(activeCopy.getPrincipalId(), activeCopy);
                }
            }
        }

        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to persist mirrored directory snapshot",
                new TenantContext.TenantConnectionAction<SnapshotDiff>() {
                    @Override
                    public SnapshotDiff run(Connection connection, String activeTenant) throws SQLException {
                        List<DirectoryMemberRecord> previousActive = loadActiveMembers(connection, activeTenant);

                        // Replace department tree for this tenant atomically.
                        try (PreparedStatement del = connection.prepareStatement(
                                DirectoryCacheSchemaSql.SQL_DELETE_TENANT_DEPTS)) {
                            del.setString(1, activeTenant);
                            del.executeUpdate();
                        }
                        String insertDeptSql = dialect == HarnessSqlDialect.POSTGRESQL
                                ? DirectoryCacheSchemaSql.PG_INSERT_DEPT
                                : DirectoryCacheSchemaSql.H2_INSERT_DEPT;
                        try (PreparedStatement ins = connection.prepareStatement(insertDeptSql)) {
                            for (DepartmentInfo dept : safeDepts) {
                                ins.setString(1, activeTenant);
                                ins.setString(2, dept.getDepartmentId());
                                ins.setString(3, dept.getName());
                                setNullableString(ins, 4, dept.getParentDepartmentId());
                                ins.setString(5, dept.getPath());
                                setNullableString(ins, 6, encodeMap(dept.getAttributes()));
                                ins.setLong(7, syncedAtEpochMs);
                                ins.executeUpdate();
                            }
                        }

                        // Upsert all active members.
                        for (DirectoryMemberRecord member : incomingActive.values()) {
                            upsertMember(connection, activeTenant, member);
                        }

                        // Soft-mark previously ACTIVE members absent from new snapshot as DISABLED.
                        Set<String> activeIds = new LinkedHashSet<String>(incomingActive.keySet());
                        List<DirectoryMemberRecord> newlyOffboarded = new ArrayList<DirectoryMemberRecord>();
                        try (PreparedStatement disable = connection.prepareStatement(
                                DirectoryCacheSchemaSql.SQL_DISABLE_MEMBER)) {
                            for (DirectoryMemberRecord prev : previousActive) {
                                if (!activeIds.contains(prev.getPrincipalId())) {
                                    disable.setLong(1, syncedAtEpochMs);
                                    disable.setLong(2, syncedAtEpochMs);
                                    disable.setString(3, activeTenant);
                                    disable.setString(4, prev.getPrincipalId());
                                    disable.executeUpdate();
                                    newlyOffboarded.add(prev.toBuilder()
                                            .status(DirectoryMemberStatus.DISABLED)
                                            .syncedAtEpochMs(syncedAtEpochMs)
                                            .disabledAtEpochMs(syncedAtEpochMs)
                                            .build());
                                }
                            }
                        }

                        int disabledCount = (int) queryLong(
                                connection, DirectoryCacheSchemaSql.SQL_COUNT_DISABLED_MEMBERS, activeTenant);
                        return new SnapshotDiff(newlyOffboarded, incomingActive.size(), disabledCount);
                    }
                });
    }

    @Override
    public void clearTenant(String tenantId) {
        TenantContext.executeInTransaction(dataSource, dialect, tenantId, false,
                "failed to clear tenant directory cache",
                new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement delMembers = connection.prepareStatement(
                                DirectoryCacheSchemaSql.SQL_DELETE_TENANT_MEMBERS)) {
                            delMembers.setString(1, activeTenant);
                            delMembers.executeUpdate();
                        }
                        try (PreparedStatement delDepts = connection.prepareStatement(
                                DirectoryCacheSchemaSql.SQL_DELETE_TENANT_DEPTS)) {
                            delDepts.setString(1, activeTenant);
                            delDepts.executeUpdate();
                        }
                        return null;
                    }
                });
    }

    @Override
    public void clearAll() {
        throw new UnsupportedOperationException(
                "clearAll is disabled on multi-tenant JdbcDirectoryCacheStore; call clearTenant(tenantId)");
    }

    private List<DirectoryMemberRecord> loadActiveMembers(Connection connection, String activeTenant)
            throws SQLException {
        List<DirectoryMemberRecord> result = new ArrayList<DirectoryMemberRecord>();
        try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.SQL_LIST_MEMBERS_ACTIVE)) {
            st.setString(1, activeTenant);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    result.add(readMember(rs));
                }
            }
        }
        return result;
    }

    private void upsertMember(Connection connection, String activeTenant, DirectoryMemberRecord m)
            throws SQLException {
        String deptIdsJson = HarnessJson.toJson(m.getDepartmentIds());
        String attrsJson = encodeMap(m.getAttributes());
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.PG_UPSERT_MEMBER)) {
                bindFullMemberInsert(st, activeTenant, m, deptIdsJson, attrsJson);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.H2_UPDATE_MEMBER)) {
            st.setString(1, m.getDisplayName());
            setNullableString(st, 2, m.getEmail());
            setNullableString(st, 3, m.getDepartmentId());
            setNullableString(st, 4, m.getDepartmentPath());
            setNullableString(st, 5, deptIdsJson);
            setNullableString(st, 6, m.getAuthProvider());
            setNullableString(st, 7, m.getExternalIdType());
            setNullableString(st, 8, m.getExternalId());
            st.setString(9, m.getStatus().name());
            st.setLong(10, m.getSyncedAtEpochMs());
            st.setLong(11, m.getDisabledAtEpochMs());
            setNullableString(st, 12, attrsJson);
            st.setString(13, activeTenant);
            st.setString(14, m.getPrincipalId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = connection.prepareStatement(DirectoryCacheSchemaSql.H2_INSERT_MEMBER)) {
                bindFullMemberInsert(st, activeTenant, m, deptIdsJson, attrsJson);
                st.executeUpdate();
            }
        }
    }

    private static void bindFullMemberInsert(PreparedStatement st,
                                             String activeTenant,
                                             DirectoryMemberRecord m,
                                             String deptIdsJson,
                                             String attrsJson) throws SQLException {
        st.setString(1, activeTenant);
        st.setString(2, m.getPrincipalId());
        st.setString(3, m.getDisplayName());
        setNullableString(st, 4, m.getEmail());
        setNullableString(st, 5, m.getDepartmentId());
        setNullableString(st, 6, m.getDepartmentPath());
        setNullableString(st, 7, deptIdsJson);
        setNullableString(st, 8, m.getAuthProvider());
        setNullableString(st, 9, m.getExternalIdType());
        setNullableString(st, 10, m.getExternalId());
        st.setString(11, m.getStatus().name());
        st.setLong(12, m.getSyncedAtEpochMs());
        st.setLong(13, m.getDisabledAtEpochMs());
        setNullableString(st, 14, attrsJson);
    }

    private static DepartmentInfo readDepartment(ResultSet rs) throws SQLException {
        Map<String, Object> attrs = decodeMap(rs.getString(6));
        return DepartmentInfo.builder()
                .tenantId(rs.getString(1))
                .departmentId(rs.getString(2))
                .name(rs.getString(3))
                .parentDepartmentId(rs.getString(4))
                .path(rs.getString(5))
                .attributes(attrs)
                .build();
    }

    private static DirectoryMemberRecord readMember(ResultSet rs) throws SQLException {
        List<String> deptIds = decodeStringList(rs.getString(7));
        Map<String, Object> attrs = decodeMap(rs.getString(14));
        return DirectoryMemberRecord.builder()
                .tenantId(rs.getString(1))
                .principalId(rs.getString(2))
                .displayName(rs.getString(3))
                .email(rs.getString(4))
                .departmentId(rs.getString(5))
                .departmentPath(rs.getString(6))
                .departmentIds(deptIds)
                .authProvider(rs.getString(8))
                .externalIdType(rs.getString(9))
                .externalId(rs.getString(10))
                .status(DirectoryMemberStatus.fromName(rs.getString(11)))
                .syncedAtEpochMs(rs.getLong(12))
                .disabledAtEpochMs(rs.getLong(13))
                .attributes(attrs)
                .build();
    }

    private static long queryLong(Connection connection, String sql, String tenantId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tenantId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static String encodeMap(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        return HarnessJson.toJson(map);
    }

    private static Map<String, Object> decodeMap(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Object> parsed = HarnessJson.parseMap(json);
        return parsed == null ? Collections.<String, Object>emptyMap() : parsed;
    }

    private static List<String> decodeStringList(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<Object> raw = HarnessJson.parseList(json);
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<String>(raw.size());
        for (Object item : raw) {
            if (item != null) {
                String text = String.valueOf(item).trim();
                if (!text.isEmpty()) {
                    out.add(text);
                }
            }
        }
        return out;
    }

    private static void setNullableString(PreparedStatement st, int index, String value) throws SQLException {
        if (value == null) {
            st.setNull(index, Types.VARCHAR);
        } else {
            st.setString(index, value);
        }
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve original exception.
        }
    }
}
