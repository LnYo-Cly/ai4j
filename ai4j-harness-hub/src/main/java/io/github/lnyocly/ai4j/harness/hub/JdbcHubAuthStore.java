package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * JDBC persistence for Hub managed accounts, durable sessions, and dynamic tenant auth settings.
 * Compatible with PostgreSQL ({@code FORCE ROW LEVEL SECURITY}) and H2 ({@code MODE=PostgreSQL}).
 */
final class JdbcHubAuthStore {

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;

    JdbcHubAuthStore(DataSource dataSource, HarnessSqlDialect dialect, boolean autoInitializeSchema) {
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
        }
    }

    void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            boolean prevAuto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                for (String sql : HubAuthSchemaSql.schemaDdlStatements(dialect)) {
                    st.execute(sql);
                }
                connection.commit();
            } catch (SQLException err) {
                rollbackQuietly(connection);
                throw new HarnessStoreException("failed to initialize Hub auth schema", err);
            } finally {
                try {
                    connection.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                    // Best-effort reset.
                }
            }
        } catch (SQLException err) {
            throw new HarnessStoreException("failed to initialize Hub auth schema", err);
        }
    }

    boolean insertAccountIfAbsent(final HubAuthModels.HubAccountRecord account) {
        final String normTenant = TenantContext.normalizeTenantId(account.tenantId);
        final String rolesJson = encodeRoles(account.roles);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to insert hub account if absent", new TenantContext.TenantConnectionAction<Boolean>() {
                    @Override
                    public Boolean run(Connection c, String activeTenant) throws SQLException {
                        if (dialect == HarnessSqlDialect.POSTGRESQL) {
                            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.PG_INSERT_ACCOUNT_IF_ABSENT)) {
                                bindAccountInsert(st, activeTenant, account, rolesJson);
                                return Boolean.valueOf(st.executeUpdate() > 0);
                            }
                        }
                        try (PreparedStatement check = c.prepareStatement(HubAuthSchemaSql.SQL_SELECT_ACCOUNT_BY_PRINCIPAL)) {
                            check.setString(1, activeTenant);
                            check.setString(2, account.principalId);
                            try (ResultSet rs = check.executeQuery()) {
                                if (rs.next()) {
                                    return Boolean.FALSE;
                                }
                            }
                        }
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.H2_INSERT_ACCOUNT)) {
                            bindAccountInsert(st, activeTenant, account, rolesJson);
                            return Boolean.valueOf(st.executeUpdate() > 0);
                        } catch (SQLException dup) {
                            String state = dup.getSQLState();
                            if ("23505".equals(state)) {
                                return Boolean.FALSE;
                            }
                            throw dup;
                        }
                    }
                }).booleanValue();
    }

    void insertSsoFlow(final String flowKey,
                       final String flowKind,
                       final String tenantId,
                       final String payloadJson,
                       final long expiresAtEpochMs) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        try (Connection c = dataSource.getConnection()) {
            boolean prevAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_INSERT_SSO_FLOW)) {
                st.setString(1, flowKey);
                st.setString(2, flowKind);
                st.setString(3, normTenant);
                st.setString(4, payloadJson);
                st.setLong(5, expiresAtEpochMs);
                st.executeUpdate();
                c.commit();
            } catch (SQLException err) {
                rollbackQuietly(c);
                throw new HarnessStoreException("failed to insert SSO flow record", err);
            } finally {
                try {
                    c.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                    // Best-effort pool state reset.
                }
            }
        } catch (SQLException err) {
            throw new HarnessStoreException("failed to insert SSO flow record", err);
        }
    }

    /**
     * Atomically consumes a single-use SSO flow across all stateless Hub replicas via SQL CAS.
     * Returns {@code null} when missing, already consumed, or expired.
     */
    String consumeSsoFlowAtomically(final String flowKey, final String flowKind, final long nowEpochMs) {
        if (HarnessSupport.trimToNull(flowKey) == null) {
            return null;
        }
        try (Connection c = dataSource.getConnection()) {
            boolean prevAuto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement cas = c.prepareStatement(HubAuthSchemaSql.SQL_CONSUME_SSO_FLOW_CAS)) {
                    cas.setString(1, flowKey);
                    cas.setString(2, flowKind);
                    cas.setLong(3, nowEpochMs);
                    updated = cas.executeUpdate();
                }
                if (updated != 1) {
                    c.commit();
                    return null;
                }
                String payload = null;
                try (PreparedStatement sel = c.prepareStatement(HubAuthSchemaSql.SQL_SELECT_SSO_FLOW)) {
                    sel.setString(1, flowKey);
                    sel.setString(2, flowKind);
                    try (ResultSet rs = sel.executeQuery()) {
                        if (rs.next()) {
                            payload = rs.getString(2);
                        }
                    }
                }
                c.commit();
                return payload;
            } catch (SQLException err) {
                rollbackQuietly(c);
                throw new HarnessStoreException("failed to consume SSO flow record", err);
            } finally {
                try {
                    c.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                    // Best-effort pool state reset.
                }
            }
        } catch (SQLException err) {
            throw new HarnessStoreException("failed to consume SSO flow record", err);
        }
    }

    void pruneExpiredSsoFlows(final long nowEpochMs) {
        try (Connection c = dataSource.getConnection()) {
            boolean prevAuto = c.getAutoCommit();
            c.setAutoCommit(true);
            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_PRUNE_SSO_FLOWS)) {
                st.setLong(1, nowEpochMs);
                st.executeUpdate();
            } finally {
                try {
                    c.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                    // Best-effort reset.
                }
            }
        } catch (SQLException ignored) {
            // Non-fatal background pruning.
        }
    }

    HubAuthModels.HubAccountRecord saveAccount(final HubAuthModels.HubAccountRecord account) {
        final String normTenant = TenantContext.normalizeTenantId(account.tenantId);
        final String rolesJson = encodeRoles(account.roles);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to save hub account", new TenantContext.TenantConnectionAction<HubAuthModels.HubAccountRecord>() {
                    @Override
                    public HubAuthModels.HubAccountRecord run(Connection c, String activeTenant) throws SQLException {
                        if (dialect == HarnessSqlDialect.POSTGRESQL) {
                            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.PG_UPSERT_ACCOUNT)) {
                                bindAccountInsert(st, activeTenant, account, rolesJson);
                                st.executeUpdate();
                            }
                        } else {
                            int updated;
                            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.H2_UPDATE_ACCOUNT)) {
                                st.setString(1, account.username);
                                setNullable(st, 2, account.displayName);
                                setNullable(st, 3, account.email);
                                st.setString(4, account.passwordHash);
                                st.setString(5, rolesJson);
                                st.setBoolean(6, account.root);
                                st.setBoolean(7, account.active);
                                st.setLong(8, account.updatedAtEpochMs);
                                st.setString(9, activeTenant);
                                st.setString(10, account.principalId);
                                updated = st.executeUpdate();
                            }
                            if (updated == 0) {
                                try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.H2_INSERT_ACCOUNT)) {
                                    bindAccountInsert(st, activeTenant, account, rolesJson);
                                    st.executeUpdate();
                                }
                            }
                        }
                        account.tenantId = activeTenant;
                        return account;
                    }
                });
    }

    HubAuthModels.HubAccountRecord findAccountByPrincipal(String tenantId, final String principalId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String pid = HarnessSupport.trimToNull(principalId);
        if (pid == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find hub account by principal",
                new TenantContext.TenantConnectionAction<HubAuthModels.HubAccountRecord>() {
                    @Override
                    public HubAuthModels.HubAccountRecord run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_SELECT_ACCOUNT_BY_PRINCIPAL)) {
                            st.setString(1, activeTenant);
                            st.setString(2, pid);
                            try (ResultSet rs = st.executeQuery()) {
                                return rs.next() ? readAccount(rs) : null;
                            }
                        }
                    }
                });
    }

    HubAuthModels.HubAccountRecord findAccountByUsername(String tenantId, final String username) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String uname = HarnessSupport.trimToNull(username);
        if (uname == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find hub account by username",
                new TenantContext.TenantConnectionAction<HubAuthModels.HubAccountRecord>() {
                    @Override
                    public HubAuthModels.HubAccountRecord run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_SELECT_ACCOUNT_BY_USERNAME)) {
                            st.setString(1, activeTenant);
                            st.setString(2, uname);
                            try (ResultSet rs = st.executeQuery()) {
                                return rs.next() ? readAccount(rs) : null;
                            }
                        }
                    }
                });
    }

    List<HubAuthModels.HubAccountRecord> listAccounts(String tenantId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list hub accounts",
                new TenantContext.TenantConnectionAction<List<HubAuthModels.HubAccountRecord>>() {
                    @Override
                    public List<HubAuthModels.HubAccountRecord> run(Connection c, String activeTenant) throws SQLException {
                        List<HubAuthModels.HubAccountRecord> list = new ArrayList<HubAuthModels.HubAccountRecord>();
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_LIST_ACCOUNTS)) {
                            st.setString(1, activeTenant);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    list.add(readAccount(rs));
                                }
                            }
                        }
                        return Collections.unmodifiableList(list);
                    }
                });
    }

    boolean deleteAccount(String tenantId, final String principalId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String pid = HarnessSupport.trimToNull(principalId);
        if (pid == null) {
            return false;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to delete hub account", new TenantContext.TenantConnectionAction<Boolean>() {
                    @Override
                    public Boolean run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_DELETE_ACCOUNT)) {
                            st.setString(1, activeTenant);
                            st.setString(2, pid);
                            return Boolean.valueOf(st.executeUpdate() > 0);
                        }
                    }
                }).booleanValue();
    }

    void insertSession(final HubAuthModels.HubSessionRecord session) {
        final String normTenant = TenantContext.normalizeTenantId(session.tenantId);
        final String rolesJson = encodeRoles(session.roles);
        TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to save hub session", new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_INSERT_SESSION)) {
                            st.setString(1, activeTenant);
                            st.setString(2, session.tokenHash);
                            st.setString(3, session.principalId);
                            setNullable(st, 4, session.displayName);
                            setNullable(st, 5, session.email);
                            st.setString(6, rolesJson);
                            st.setString(7, session.authSource == null ? "hub" : session.authSource);
                            setNullable(st, 8, session.deviceId);
                            st.setLong(9, session.issuedAtEpochMs);
                            st.setLong(10, session.expiresAtEpochMs);
                            st.setBoolean(11, session.revoked);
                            st.executeUpdate();
                        }
                        return null;
                    }
                });
    }

    HubAuthModels.HubSessionRecord findSession(String tenantId, final String tokenHash) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (HarnessSupport.trimToNull(tokenHash) == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to load hub session",
                new TenantContext.TenantConnectionAction<HubAuthModels.HubSessionRecord>() {
                    @Override
                    public HubAuthModels.HubSessionRecord run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_SELECT_SESSION)) {
                            st.setString(1, activeTenant);
                            st.setString(2, tokenHash);
                            try (ResultSet rs = st.executeQuery()) {
                                return rs.next() ? readSession(rs) : null;
                            }
                        }
                    }
                });
    }

    void revokeSession(String tenantId, final String tokenHash) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        if (HarnessSupport.trimToNull(tokenHash) == null) {
            return;
        }
        TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to revoke hub session", new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_REVOKE_SESSION_BY_HASH)) {
                            st.setString(1, activeTenant);
                            st.setString(2, tokenHash);
                            st.executeUpdate();
                        }
                        return null;
                    }
                });
    }

    void revokeSubjectSessions(String tenantId, final String principalId, final String deviceId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String pid = HarnessSupport.trimToNull(principalId);
        if (pid == null) {
            return;
        }
        final String dev = HarnessSupport.trimToNull(deviceId);
        TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to revoke subject hub sessions", new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection c, String activeTenant) throws SQLException {
                        String sql = dev == null
                                ? HubAuthSchemaSql.SQL_REVOKE_SESSIONS_BY_PRINCIPAL
                                : HubAuthSchemaSql.SQL_REVOKE_SESSIONS_BY_DEVICE;
                        try (PreparedStatement st = c.prepareStatement(sql)) {
                            st.setString(1, activeTenant);
                            st.setString(2, pid);
                            if (dev != null) {
                                st.setString(3, dev);
                            }
                            st.executeUpdate();
                        }
                        return null;
                    }
                });
    }

    HubAuthModels.HubAuthSettings loadSettings(String tenantId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to load hub auth settings",
                new TenantContext.TenantConnectionAction<HubAuthModels.HubAuthSettings>() {
                    @Override
                    public HubAuthModels.HubAuthSettings run(Connection c, String activeTenant) throws SQLException {
                        try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.SQL_SELECT_SETTINGS)) {
                            st.setString(1, activeTenant);
                            try (ResultSet rs = st.executeQuery()) {
                                if (!rs.next()) {
                                    return null;
                                }
                                String json = rs.getString(1);
                                HubAuthModels.HubAuthSettings parsed = HarnessJson.fromJson(
                                        json, HubAuthModels.HubAuthSettings.class);
                                if (parsed != null) {
                                    parsed.updatedAtEpochMs = rs.getLong(2);
                                }
                                return parsed;
                            }
                        }
                    }
                });
    }

    HubAuthModels.HubAuthSettings saveSettings(String tenantId, final HubAuthModels.HubAuthSettings settings) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final HubAuthModels.HubAuthSettings copy = settings == null
                ? new HubAuthModels.HubAuthSettings() : settings.copy();
        copy.updatedAtEpochMs = System.currentTimeMillis();
        final String json = HarnessJson.toJson(copy);
        TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to save hub auth settings", new TenantContext.TenantConnectionAction<Void>() {
                    @Override
                    public Void run(Connection c, String activeTenant) throws SQLException {
                        if (dialect == HarnessSqlDialect.POSTGRESQL) {
                            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.PG_UPSERT_SETTINGS)) {
                                st.setString(1, activeTenant);
                                st.setString(2, json);
                                st.setLong(3, copy.updatedAtEpochMs);
                                st.executeUpdate();
                            }
                        } else {
                            int updated;
                            try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.H2_UPDATE_SETTINGS)) {
                                st.setString(1, json);
                                st.setLong(2, copy.updatedAtEpochMs);
                                st.setString(3, activeTenant);
                                updated = st.executeUpdate();
                            }
                            if (updated == 0) {
                                try (PreparedStatement st = c.prepareStatement(HubAuthSchemaSql.H2_INSERT_SETTINGS)) {
                                    st.setString(1, activeTenant);
                                    st.setString(2, json);
                                    st.setLong(3, copy.updatedAtEpochMs);
                                    st.executeUpdate();
                                }
                            }
                        }
                        return null;
                    }
                });
        return copy;
    }

    private static void bindAccountInsert(PreparedStatement st,
                                          String tenantId,
                                          HubAuthModels.HubAccountRecord account,
                                          String rolesJson) throws SQLException {
        st.setString(1, tenantId);
        st.setString(2, account.principalId);
        st.setString(3, account.username);
        setNullable(st, 4, account.displayName);
        setNullable(st, 5, account.email);
        st.setString(6, account.passwordHash);
        st.setString(7, rolesJson);
        st.setBoolean(8, account.root);
        st.setBoolean(9, account.active);
        st.setLong(10, account.createdAtEpochMs);
        st.setLong(11, account.updatedAtEpochMs);
    }

    private static HubAuthModels.HubAccountRecord readAccount(ResultSet rs) throws SQLException {
        HubAuthModels.HubAccountRecord rec = new HubAuthModels.HubAccountRecord();
        rec.tenantId = rs.getString(1);
        rec.principalId = rs.getString(2);
        rec.username = rs.getString(3);
        rec.displayName = rs.getString(4);
        rec.email = rs.getString(5);
        rec.passwordHash = rs.getString(6);
        rec.roles = decodeRoles(rs.getString(7));
        rec.root = rs.getBoolean(8);
        rec.active = rs.getBoolean(9);
        rec.createdAtEpochMs = rs.getLong(10);
        rec.updatedAtEpochMs = rs.getLong(11);
        return rec;
    }

    private static HubAuthModels.HubSessionRecord readSession(ResultSet rs) throws SQLException {
        HubAuthModels.HubSessionRecord rec = new HubAuthModels.HubSessionRecord();
        rec.tenantId = rs.getString(1);
        rec.tokenHash = rs.getString(2);
        rec.principalId = rs.getString(3);
        rec.displayName = rs.getString(4);
        rec.email = rs.getString(5);
        rec.roles = decodeRoles(rs.getString(6));
        rec.authSource = rs.getString(7);
        rec.deviceId = rs.getString(8);
        rec.issuedAtEpochMs = rs.getLong(9);
        rec.expiresAtEpochMs = rs.getLong(10);
        rec.revoked = rs.getBoolean(11);
        return rec;
    }

    private static String encodeRoles(Set<TenantRole> roles) {
        List<String> names = new ArrayList<String>();
        if (roles != null) {
            for (TenantRole r : roles) {
                if (r != null) {
                    names.add(r.name());
                }
            }
        }
        return HarnessJson.toJson(names);
    }

    private static Set<TenantRole> decodeRoles(String json) {
        Set<TenantRole> out = new LinkedHashSet<TenantRole>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        try {
            List<?> raw = HarnessJson.fromJson(json, List.class);
            if (raw != null) {
                for (Object item : raw) {
                    if (item != null) {
                        try {
                            out.add(TenantRole.valueOf(String.valueOf(item).trim()));
                        } catch (IllegalArgumentException ignored) {
                            // Skip unknown role.
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to empty set.
        }
        return out;
    }

    private static void setNullable(PreparedStatement st, int idx, String value) throws SQLException {
        String trimmed = HarnessSupport.trimToNull(value);
        if (trimmed == null) {
            st.setNull(idx, Types.VARCHAR);
        } else {
            st.setString(idx, trimmed);
        }
    }

    private static void rollbackQuietly(Connection c) {
        try {
            c.rollback();
        } catch (SQLException ignored) {
            // Preserve original error.
        }
    }
}
