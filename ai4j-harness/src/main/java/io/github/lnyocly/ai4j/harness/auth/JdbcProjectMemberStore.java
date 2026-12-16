package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.decodeStringList;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.listActiveDeviceIds;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.readInvite;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.readMember;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.rollbackQuietly;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.selectDevice;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.selectDevicesByNode;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.selectDevicesByOwner;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.selectMember;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.setNullableString;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.upsertDeviceRow;
import static io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberRowMapper.upsertMemberRow;

/**
 * JDBC-backed multi-tenant {@link ProjectMemberStore} compatible with PostgreSQL
 * ({@code FORCE ROW LEVEL SECURITY} + {@code JSONB}) and H2 ({@code MODE=PostgreSQL})
 * through {@link HarnessSqlDialect} and {@link TenantContext#executeInTransaction}.
 */
public final class JdbcProjectMemberStore implements ProjectMemberStore {

    public static final String TABLE_MEMBERS = ProjectMemberSql.TABLE_MEMBERS;
    public static final String TABLE_INVITES = ProjectMemberSql.TABLE_INVITES;
    public static final String TABLE_DEVICE_BINDINGS = ProjectMemberSql.TABLE_DEVICE_BINDINGS;
    public static final String TABLE_BINDING_SPECS = ProjectMemberSql.TABLE_BINDING_SPECS;

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;
    private final ProjectMemberReadCache readCache = new ProjectMemberReadCache();

    public JdbcProjectMemberStore(DataSource dataSource) {
        this(dataSource, HarnessSqlDialect.detect(dataSource), true);
    }

    public JdbcProjectMemberStore(DataSource dataSource,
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
        }
    }

    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    /** Evicts all cached project-membership and device-binding reads for {@code tenantId}. */
    public void invalidateTenantCache(String tenantId) {
        readCache.invalidateTenant(tenantId);
    }

    /** Returns the idempotent DDL statements for the given {@link HarnessSqlDialect}. */
    public static List<String> schemaDdlStatements(HarnessSqlDialect dialect) {
        return ProjectMemberSql.schemaDdlStatements(dialect);
    }

    /** Idempotently creates all 4 project-member tables, indexes, and PG FORCE RLS policies. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                for (String sql : ProjectMemberSql.schemaDdlStatements(dialect)) {
                    st.execute(sql);
                }
                connection.commit();
            } catch (SQLException error) {
                rollbackQuietly(connection);
                throw new HarnessStoreException("failed to initialize project member JDBC schema", error);
            } finally {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Best-effort pool state reset.
                }
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to initialize project member JDBC schema", error);
        }
    }

    /** Returns true when PostgreSQL FORCE RLS + policies are enforced on all 4 tables (always true on H2). */
    public boolean isRlsEnforced() {
        if (!dialect.supportsRowLevelSecurity()) {
            return true;
        }
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.PG_CHECK_FORCE_RLS);
                 ResultSet rs = st.executeQuery()) {
                if (!rs.next() || rs.getInt(1) < 4) {
                    return false;
                }
            }
            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.PG_CHECK_POLICIES);
                 ResultSet rs = st.executeQuery()) {
                return rs.next() && rs.getInt(1) >= 4;
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to verify project member RLS status", error);
        }
    }

    @Override
    public ProjectInviteRecord createInvite(final ProjectInviteRecord invite) {
        if (invite == null) {
            throw new HarnessValidationException("invite is required");
        }
        final String normTenant = TenantContext.normalizeTenantId(invite.getTenantId());
        final ProjectInviteRecord copy = invite.copy();
        copy.setTenantId(normTenant);
        HarnessSupport.requireText(copy.getInviteId(), "inviteId");
        HarnessSupport.requireText(copy.getProjectId(), "projectId");
        HarnessSupport.requireText(copy.getTokenHash(), "tokenHash");

        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to create project invite", new TenantContext.TenantConnectionAction<ProjectInviteRecord>() {
                    @Override
                    public ProjectInviteRecord run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_INSERT_INVITE)) {
                            st.setString(1, activeTenant);
                            st.setString(2, copy.getInviteId());
                            st.setString(3, copy.getProjectId());
                            st.setString(4, (copy.getRole() == null ? ProjectMemberRole.MEMBER : copy.getRole()).name());
                            setNullableString(st, 5, HarnessSupport.trimToNull(copy.getTargetPrincipalId()));
                            st.setBoolean(6, copy.isRequiresApproval());
                            st.setString(7, (copy.getStatus() == null ? ProjectInviteStatus.PENDING : copy.getStatus()).name());
                            st.setString(8, copy.getTokenHash());
                            setNullableString(st, 9, HarnessSupport.trimToNull(copy.getInvitedBy()));
                            st.setLong(10, copy.getCreatedAtEpochMs());
                            st.setLong(11, copy.getExpiresAtEpochMs());
                            setNullableString(st, 12, HarnessSupport.trimToNull(copy.getAcceptedBy()));
                            st.setLong(13, copy.getAcceptedAtEpochMs());
                            st.setLong(14, copy.getUpdatedAtEpochMs());
                            st.setLong(15, Math.max(1L, copy.getVersion()));
                            st.executeUpdate();
                        }
                        return copy.copy();
                    }
                });
    }

    @Override
    public ProjectInviteRecord findInviteById(String tenantId, final String inviteId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normId = HarnessSupport.trimToNull(inviteId);
        if (normId == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find project invite by id", new TenantContext.TenantConnectionAction<ProjectInviteRecord>() {
                    @Override
                    public ProjectInviteRecord run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_SELECT_INVITE_BY_ID)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normId);
                            try (ResultSet rs = st.executeQuery()) {
                                return rs.next() ? readInvite(rs) : null;
                            }
                        }
                    }
                });
    }

    @Override
    public ProjectInviteRecord findInviteByTokenHash(String tenantId, final String tokenHash) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normHash = HarnessSupport.trimToNull(tokenHash);
        if (normHash == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find project invite by token hash", new TenantContext.TenantConnectionAction<ProjectInviteRecord>() {
                    @Override
                    public ProjectInviteRecord run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_SELECT_INVITE_BY_TOKEN)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normHash);
                            try (ResultSet rs = st.executeQuery()) {
                                return rs.next() ? readInvite(rs) : null;
                            }
                        }
                    }
                });
    }

    @Override
    public ProjectMemberRecord acceptInviteAtomically(String tenantId,
                                                      final String tokenHash,
                                                      final String principalId,
                                                      final String displayName,
                                                      final String email,
                                                      final long nowEpochMs) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normHash = HarnessSupport.requireText(tokenHash, "tokenHash");
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");

        ProjectMemberRecord accepted = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to accept project invite", new TenantContext.TenantConnectionAction<ProjectMemberRecord>() {
                    @Override
                    public ProjectMemberRecord run(Connection connection, String activeTenant) throws SQLException {
                        ProjectInviteRecord invite;
                        try (PreparedStatement st = connection.prepareStatement(
                                dialect.supportsForUpdate()
                                        ? ProjectMemberSql.SQL_SELECT_INVITE_BY_TOKEN_FOR_UPDATE
                                        : ProjectMemberSql.SQL_SELECT_INVITE_BY_TOKEN)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normHash);
                            try (ResultSet rs = st.executeQuery()) {
                                invite = rs.next() ? readInvite(rs) : null;
                            }
                        }
                        if (invite == null) {
                            throw new HarnessValidationException(ProjectMemberService.ERROR_INVITE_NOT_FOUND,
                                    "Project invite not found");
                        }
                        if (invite.getStatus() == ProjectInviteStatus.ACCEPTED
                                || invite.getStatus() == ProjectInviteStatus.REVOKED
                                || invite.getAcceptedAtEpochMs() > 0L) {
                            throw new HarnessConflictException(ProjectMemberService.ERROR_INVITE_USED,
                                    "Project invite has already been used or revoked; request a new single-use invite");
                        }
                        if (invite.getStatus() == ProjectInviteStatus.EXPIRED
                                || (invite.getExpiresAtEpochMs() > 0L && nowEpochMs > invite.getExpiresAtEpochMs())) {
                            throw new HarnessValidationException(ProjectMemberService.ERROR_INVITE_EXPIRED,
                                    "Project invite expired at " + invite.getExpiresAtEpochMs() + ". "
                                            + ProjectMemberService.REINVITE_HINT_EXPIRED);
                        }
                        String targetPrincipal = HarnessSupport.trimToNull(invite.getTargetPrincipalId());
                        if (targetPrincipal != null && !targetPrincipal.equals(normPrincipal)) {
                            throw new HarnessAuthorizationException(ProjectMemberService.ERROR_INVITE_PRINCIPAL_MISMATCH,
                                    "Project invite is targeted to another principal. "
                                            + ProjectMemberService.REINVITE_HINT_MISMATCH);
                        }

                        ProjectMemberRecord existing = selectMember(
                                connection,
                                dialect.supportsForUpdate()
                                        ? ProjectMemberSql.SQL_SELECT_MEMBER_FOR_UPDATE
                                        : ProjectMemberSql.SQL_SELECT_MEMBER,
                                activeTenant, invite.getProjectId(), normPrincipal);
                        if (existing != null && existing.getStatus() == ProjectMemberStatus.ACTIVE) {
                            throw new HarnessConflictException(ProjectMemberService.ERROR_MEMBER_ALREADY_ACTIVE,
                                    "Principal '" + normPrincipal + "' is already an ACTIVE member of project '"
                                            + invite.getProjectId() + "'");
                        }

                        int consumed;
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_CONSUME_INVITE_CAS)) {
                            st.setString(1, normPrincipal);
                            st.setLong(2, nowEpochMs);
                            st.setLong(3, nowEpochMs);
                            st.setString(4, activeTenant);
                            st.setString(5, invite.getInviteId());
                            consumed = st.executeUpdate();
                        }
                        if (consumed != 1) {
                            throw new HarnessConflictException(ProjectMemberService.ERROR_INVITE_USED,
                                    "Project invite was concurrently consumed");
                        }

                        long nextGen = existing == null ? 1L : Math.max(1L, existing.getGrantGeneration()) + 1L;
                        long nextVer = existing == null ? 1L : Math.max(1L, existing.getVersion()) + 1L;
                        ProjectMemberStatus nextStatus = invite.isRequiresApproval()
                                ? ProjectMemberStatus.PENDING_APPROVAL
                                : ProjectMemberStatus.ACTIVE;

                        ProjectMemberRecord member = ProjectMemberRecord.builder()
                                .tenantId(activeTenant)
                                .projectId(invite.getProjectId())
                                .principalId(normPrincipal)
                                .displayName(HarnessSupport.trimToNull(displayName) == null
                                        ? normPrincipal : displayName.trim())
                                .email(HarnessSupport.trimToNull(email))
                                .role(invite.getRole() == null ? ProjectMemberRole.MEMBER : invite.getRole())
                                .status(nextStatus)
                                .inviteId(invite.getInviteId())
                                .grantGeneration(nextGen)
                                .invitedBy(invite.getInvitedBy())
                                .approvedBy(invite.isRequiresApproval() ? null : invite.getInvitedBy())
                                .approvedAtEpochMs(invite.isRequiresApproval() ? 0L : nowEpochMs)
                                .revokedBy(null)
                                .revokedAtEpochMs(0L)
                                .revokeReason(null)
                                .joinedAtEpochMs(nowEpochMs)
                                .updatedAtEpochMs(nowEpochMs)
                                .version(nextVer)
                                .build();
                        upsertMemberRow(connection, dialect, member);
                        member.setBoundDeviceIds(listActiveDeviceIds(
                                connection, activeTenant, invite.getProjectId(), normPrincipal));
                        return member;
                    }
                });
        readCache.invalidateTenant(normTenant);
        return accepted;
    }

    @Override
    public int revokePendingInvitesForPrincipal(String tenantId,
                                                final String projectId,
                                                final String principalId,
                                                final long nowEpochMs) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.requireText(projectId, "projectId");
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to revoke pending project invites", new TenantContext.TenantConnectionAction<Integer>() {
                    @Override
                    public Integer run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_REVOKE_PENDING_INVITES)) {
                            st.setLong(1, nowEpochMs);
                            st.setString(2, activeTenant);
                            st.setString(3, normProject);
                            st.setString(4, normPrincipal);
                            return Integer.valueOf(st.executeUpdate());
                        }
                    }
                }).intValue();
    }

    @Override
    public ProjectMemberRecord saveMember(final ProjectMemberRecord member) {
        if (member == null) {
            throw new HarnessValidationException("member is required");
        }
        final String normTenant = TenantContext.normalizeTenantId(member.getTenantId());
        final ProjectMemberRecord copy = member.copy();
        copy.setTenantId(normTenant);
        HarnessSupport.requireText(copy.getProjectId(), "projectId");
        HarnessSupport.requireText(copy.getPrincipalId(), "principalId");

        ProjectMemberRecord saved = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to save project member", new TenantContext.TenantConnectionAction<ProjectMemberRecord>() {
                    @Override
                    public ProjectMemberRecord run(Connection connection, String activeTenant) throws SQLException {
                        upsertMemberRow(connection, dialect, copy);
                        copy.setBoundDeviceIds(listActiveDeviceIds(
                                connection, activeTenant, copy.getProjectId(), copy.getPrincipalId()));
                        return copy.copy();
                    }
                });
        readCache.invalidateTenant(normTenant);
        return saved;
    }

    @Override
    public ProjectMemberRecord findMember(String tenantId, final String projectId, final String principalId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.trimToNull(projectId);
        final String normPrincipal = HarnessSupport.trimToNull(principalId);
        if (normProject == null || normPrincipal == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        ProjectMemberReadCache.CacheHit<ProjectMemberRecord> cached =
                readCache.getMember(normTenant, normProject, normPrincipal, now);
        if (cached != null) {
            return cached.value;
        }
        ProjectMemberRecord loaded = TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find project member", new TenantContext.TenantConnectionAction<ProjectMemberRecord>() {
                    @Override
                    public ProjectMemberRecord run(Connection connection, String activeTenant) throws SQLException {
                        ProjectMemberRecord found = selectMember(
                                connection, ProjectMemberSql.SQL_SELECT_MEMBER, activeTenant, normProject, normPrincipal);
                        if (found != null) {
                            found.setBoundDeviceIds(listActiveDeviceIds(connection, activeTenant, normProject, normPrincipal));
                        }
                        return found;
                    }
                });
        readCache.putMember(normTenant, normProject, normPrincipal, loaded, now);
        return loaded;
    }

    @Override
    public List<ProjectMemberRecord> listMembers(String tenantId, final String projectId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.requireText(projectId, "projectId");
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list project members", new TenantContext.TenantConnectionAction<List<ProjectMemberRecord>>() {
                    @Override
                    public List<ProjectMemberRecord> run(Connection connection, String activeTenant) throws SQLException {
                        List<ProjectMemberRecord> result = new ArrayList<ProjectMemberRecord>();
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_LIST_MEMBERS_BY_PROJECT)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normProject);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    ProjectMemberRecord rec = readMember(rs);
                                    rec.setBoundDeviceIds(listActiveDeviceIds(
                                            connection, activeTenant, normProject, rec.getPrincipalId()));
                                    result.add(rec);
                                }
                            }
                        }
                        return Collections.unmodifiableList(result);
                    }
                });
    }

    @Override
    public List<ProjectMemberRecord> listMembershipsForPrincipal(String tenantId, final String principalId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        long now = System.currentTimeMillis();
        List<ProjectMemberRecord> cached = readCache.getPrincipalMemberships(normTenant, normPrincipal, now);
        if (cached != null) {
            return cached;
        }
        List<ProjectMemberRecord> loaded = TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list principal project memberships",
                new TenantContext.TenantConnectionAction<List<ProjectMemberRecord>>() {
                    @Override
                    public List<ProjectMemberRecord> run(Connection connection, String activeTenant) throws SQLException {
                        List<ProjectMemberRecord> result = new ArrayList<ProjectMemberRecord>();
                        try (PreparedStatement st = connection.prepareStatement(
                                ProjectMemberSql.SQL_LIST_MEMBERS_BY_PRINCIPAL)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normPrincipal);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    ProjectMemberRecord rec = readMember(rs);
                                    rec.setBoundDeviceIds(listActiveDeviceIds(
                                            connection, activeTenant, rec.getProjectId(), normPrincipal));
                                    result.add(rec);
                                }
                            }
                        }
                        return Collections.unmodifiableList(result);
                    }
                });
        readCache.putPrincipalMemberships(normTenant, normPrincipal, loaded, now);
        return loaded;
    }

    @Override
    public ProjectDeviceBindingRecord bindDevice(final ProjectDeviceBindingRecord binding) {
        if (binding == null) {
            throw new HarnessValidationException("device binding is required");
        }
        final String normTenant = TenantContext.normalizeTenantId(binding.getTenantId());
        final ProjectDeviceBindingRecord copy = binding.copy();
        copy.setTenantId(normTenant);
        HarnessSupport.requireText(copy.getProjectId(), "projectId");
        HarnessSupport.requireText(copy.getNodeId(), "nodeId");
        HarnessSupport.requireText(copy.getOwnerPrincipalId(), "ownerPrincipalId");

        ProjectDeviceBindingRecord saved = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to bind device to project member",
                new TenantContext.TenantConnectionAction<ProjectDeviceBindingRecord>() {
                    @Override
                    public ProjectDeviceBindingRecord run(Connection connection, String activeTenant) throws SQLException {
                        upsertDeviceRow(connection, dialect, copy);
                        return copy.copy();
                    }
                });
        readCache.invalidateTenant(normTenant);
        return saved;
    }

    @Override
    public ProjectDeviceBindingRecord findDeviceBinding(String tenantId, final String projectId, final String nodeId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.trimToNull(projectId);
        final String normNode = HarnessSupport.trimToNull(nodeId);
        if (normProject == null || normNode == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find project device binding",
                new TenantContext.TenantConnectionAction<ProjectDeviceBindingRecord>() {
                    @Override
                    public ProjectDeviceBindingRecord run(Connection connection, String activeTenant) throws SQLException {
                        return selectDevice(connection, activeTenant, normProject, normNode);
                    }
                });
    }

    @Override
    public List<ProjectDeviceBindingRecord> listDeviceBindingsForPrincipal(String tenantId,
                                                                           final String projectId,
                                                                           final String principalId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.requireText(projectId, "projectId");
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list principal device bindings",
                new TenantContext.TenantConnectionAction<List<ProjectDeviceBindingRecord>>() {
                    @Override
                    public List<ProjectDeviceBindingRecord> run(Connection connection, String activeTenant) throws SQLException {
                        return selectDevicesByOwner(connection, activeTenant, normProject, normPrincipal);
                    }
                });
    }

    @Override
    public List<ProjectDeviceBindingRecord> listDeviceBindingsForNode(String tenantId, final String nodeId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNode = HarnessSupport.requireText(nodeId, "nodeId");
        long now = System.currentTimeMillis();
        List<ProjectDeviceBindingRecord> cached = readCache.getNodeDevices(normTenant, normNode, now);
        if (cached != null) {
            return cached;
        }
        List<ProjectDeviceBindingRecord> loaded = TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list device bindings for node",
                new TenantContext.TenantConnectionAction<List<ProjectDeviceBindingRecord>>() {
                    @Override
                    public List<ProjectDeviceBindingRecord> run(Connection connection, String activeTenant) throws SQLException {
                        return selectDevicesByNode(connection, activeTenant, normNode);
                    }
                });
        readCache.putNodeDevices(normTenant, normNode, loaded, now);
        return loaded;
    }

    @Override
    public List<String> blockDevicesForPrincipal(String tenantId,
                                                 final String projectId,
                                                 final String principalId,
                                                 final String reason,
                                                 final long nowEpochMs) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.requireText(projectId, "projectId");
        final String normPrincipal = HarnessSupport.requireText(principalId, "principalId");
        List<String> blocked = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to block project member devices", new TenantContext.TenantConnectionAction<List<String>>() {
                    @Override
                    public List<String> run(Connection connection, String activeTenant) throws SQLException {
                        List<ProjectDeviceBindingRecord> owned = selectDevicesByOwner(
                                connection, activeTenant, normProject, normPrincipal);
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_BLOCK_DEVICES_BY_OWNER)) {
                            setNullableString(st, 1, HarnessSupport.trimToNull(reason));
                            st.setLong(2, nowEpochMs);
                            st.setLong(3, nowEpochMs);
                            st.setString(4, activeTenant);
                            st.setString(5, normProject);
                            st.setString(6, normPrincipal);
                            st.executeUpdate();
                        }
                        List<String> blocked = new ArrayList<String>(owned.size());
                        for (ProjectDeviceBindingRecord rec : owned) {
                            blocked.add(rec.getNodeId());
                        }
                        return Collections.unmodifiableList(blocked);
                    }
                });
        readCache.invalidateTenant(normTenant);
        return blocked;
    }

    @Override
    public boolean isDeviceBlockedForClaims(String tenantId, final String nodeId, final String projectId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normNode = HarnessSupport.trimToNull(nodeId);
        if (normNode == null) {
            return false;
        }
        final String normProject = HarnessSupport.trimToNull(projectId);
        long now = System.currentTimeMillis();
        ProjectMemberReadCache.CacheHit<Boolean> cached = readCache.getDeviceBlocked(normTenant, normNode, normProject, now);
        if (cached != null) {
            return Boolean.TRUE.equals(cached.value);
        }
        boolean blocked = TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to check device claim eligibility", new TenantContext.TenantConnectionAction<Boolean>() {
                    @Override
                    public Boolean run(Connection connection, String activeTenant) throws SQLException {
                        if (normProject != null) {
                            ProjectDeviceBindingRecord binding = selectDevice(
                                    connection, activeTenant, normProject, normNode);
                            if (binding != null) {
                                if (binding.isBlocked()) {
                                    return Boolean.TRUE;
                                }
                                ProjectMemberRecord owner = selectMember(
                                        connection, ProjectMemberSql.SQL_SELECT_MEMBER,
                                        activeTenant, normProject, binding.getOwnerPrincipalId());
                                return Boolean.valueOf(owner == null || owner.getStatus() != ProjectMemberStatus.ACTIVE);
                            }
                            // Fail closed whenever the project is governed by project memberships/binding spec
                            // OR the device is personally bound to any project in this tenant.
                            // Standalone tenant-level fleet workers claiming an ad-hoc scope with no project ACLs remain allowed.
                            if (hasProjectGovernanceRecords(connection, activeTenant, normProject)
                                    || !selectDevicesByNode(connection, activeTenant, normNode).isEmpty()) {
                                return Boolean.TRUE;
                            }
                            return Boolean.FALSE;
                        }
                        List<ProjectDeviceBindingRecord> bindings = selectDevicesByNode(connection, activeTenant, normNode);
                        if (bindings.isEmpty()) {
                            return Boolean.FALSE;
                        }
                        boolean hasActiveUnblocked = false;
                        for (ProjectDeviceBindingRecord binding : bindings) {
                            if (binding.isBlocked()) {
                                return Boolean.TRUE;
                            }
                            ProjectMemberRecord owner = selectMember(
                                    connection, ProjectMemberSql.SQL_SELECT_MEMBER,
                                    activeTenant, binding.getProjectId(), binding.getOwnerPrincipalId());
                            if (owner != null && owner.getStatus() == ProjectMemberStatus.ACTIVE) {
                                hasActiveUnblocked = true;
                            }
                        }
                        return Boolean.valueOf(!hasActiveUnblocked);
                    }
                }).booleanValue();
        readCache.putDeviceBlocked(normTenant, normNode, normProject, blocked, now);
        return blocked;
    }

    @Override
    public ProjectBindingSpec saveBindingSpec(final ProjectBindingSpec spec) {
        if (spec == null) {
            throw new HarnessValidationException("bindingSpec is required");
        }
        final String normTenant = TenantContext.normalizeTenantId(spec.getTenantId());
        final ProjectBindingSpec copy = spec.copy();
        copy.setTenantId(normTenant);
        HarnessSupport.requireText(copy.getProjectId(), "projectId");
        final String remotesJson = HarnessJson.toJson(copy.getAllowedRepoRemotes() == null
                ? Collections.<String>emptyList() : copy.getAllowedRepoRemotes());

        ProjectBindingSpec saved = TenantContext.executeInTransaction(dataSource, dialect, normTenant, false,
                "failed to save project binding spec", new TenantContext.TenantConnectionAction<ProjectBindingSpec>() {
                    @Override
                    public ProjectBindingSpec run(Connection connection, String activeTenant) throws SQLException {
                        if (dialect == HarnessSqlDialect.POSTGRESQL) {
                            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.PG_UPSERT_SPEC)) {
                                st.setString(1, activeTenant);
                                st.setString(2, copy.getProjectId());
                                setNullableString(st, 3, HarnessSupport.trimToNull(copy.getCenterId()));
                                st.setString(4, remotesJson);
                                setNullableString(st, 5, HarnessSupport.trimToNull(copy.getRepoFingerprint()));
                                st.setBoolean(6, copy.isApprovalRequired());
                                st.setLong(7, copy.getUpdatedAtEpochMs());
                                st.executeUpdate();
                            }
                        } else {
                            int updated;
                            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.H2_UPDATE_SPEC)) {
                                setNullableString(st, 1, HarnessSupport.trimToNull(copy.getCenterId()));
                                st.setString(2, remotesJson);
                                setNullableString(st, 3, HarnessSupport.trimToNull(copy.getRepoFingerprint()));
                                st.setBoolean(4, copy.isApprovalRequired());
                                st.setLong(5, copy.getUpdatedAtEpochMs());
                                st.setString(6, activeTenant);
                                st.setString(7, copy.getProjectId());
                                updated = st.executeUpdate();
                            }
                            if (updated == 0) {
                                try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.H2_INSERT_SPEC)) {
                                    st.setString(1, activeTenant);
                                    st.setString(2, copy.getProjectId());
                                    setNullableString(st, 3, HarnessSupport.trimToNull(copy.getCenterId()));
                                    st.setString(4, remotesJson);
                                    setNullableString(st, 5, HarnessSupport.trimToNull(copy.getRepoFingerprint()));
                                    st.setBoolean(6, copy.isApprovalRequired());
                                    st.setLong(7, copy.getUpdatedAtEpochMs());
                                    st.executeUpdate();
                                }
                            }
                        }
                        return copy.copy();
                    }
                });
        readCache.invalidateTenant(normTenant);
        return saved;
    }

    @Override
    public ProjectBindingSpec findBindingSpec(String tenantId, final String projectId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        final String normProject = HarnessSupport.trimToNull(projectId);
        if (normProject == null) {
            return null;
        }
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to find project binding spec", new TenantContext.TenantConnectionAction<ProjectBindingSpec>() {
                    @Override
                    public ProjectBindingSpec run(Connection connection, String activeTenant) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_SELECT_SPEC)) {
                            st.setString(1, activeTenant);
                            st.setString(2, normProject);
                            try (ResultSet rs = st.executeQuery()) {
                                if (!rs.next()) {
                                    return null;
                                }
                                return ProjectBindingSpec.builder()
                                        .tenantId(rs.getString(1))
                                        .projectId(rs.getString(2))
                                        .centerId(rs.getString(3))
                                        .allowedRepoRemotes(decodeStringList(rs.getString(4)))
                                        .repoFingerprint(rs.getString(5))
                                        .approvalRequired(rs.getBoolean(6))
                                        .privateSessionsIsolated(true)
                                        .updatedAtEpochMs(rs.getLong(7))
                                        .build();
                            }
                        }
                    }
                });
    }

    @Override
    public List<String> listProjectIds(String tenantId) {
        final String normTenant = TenantContext.normalizeTenantId(tenantId);
        return TenantContext.executeInTransaction(dataSource, dialect, normTenant, true,
                "failed to list tenant project ids", new TenantContext.TenantConnectionAction<List<String>>() {
                    @Override
                    public List<String> run(Connection connection, String activeTenant) throws SQLException {
                        List<String> ids = new ArrayList<String>();
                        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_LIST_PROJECT_IDS)) {
                            st.setString(1, activeTenant);
                            st.setString(2, activeTenant);
                            try (ResultSet rs = st.executeQuery()) {
                                while (rs.next()) {
                                    String pid = HarnessSupport.trimToNull(rs.getString(1));
                                    if (pid != null) {
                                        ids.add(pid);
                                    }
                                }
                            }
                        }
                        return Collections.unmodifiableList(ids);
                    }
                });
    }

    private static boolean hasProjectGovernanceRecords(Connection connection,
                                                       String tenantId,
                                                       String projectId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_LIST_MEMBERS_BY_PROJECT)) {
            st.setString(1, tenantId);
            st.setString(2, projectId);
            try (ResultSet rs = st.executeQuery()) {
                if (rs.next()) {
                    return true;
                }
            }
        }
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_SELECT_SPEC)) {
            st.setString(1, tenantId);
            st.setString(2, projectId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next();
            }
        }
    }
}
