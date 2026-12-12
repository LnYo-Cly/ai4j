package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * Package-private JDBC row mapping and upsert binding helpers for {@link JdbcProjectMemberStore}.
 */
final class JdbcProjectMemberRowMapper {

    private JdbcProjectMemberRowMapper() {
    }

    static void upsertMemberRow(Connection connection,
                                HarnessSqlDialect dialect,
                                ProjectMemberRecord m) throws SQLException {
        String role = (m.getRole() == null ? ProjectMemberRole.MEMBER : m.getRole()).name();
        String status = (m.getStatus() == null ? ProjectMemberStatus.PENDING_APPROVAL : m.getStatus()).name();
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.PG_UPSERT_MEMBER)) {
                bindMemberInsert(st, m, role, status);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.H2_UPDATE_MEMBER)) {
            setNullableString(st, 1, m.getDisplayName());
            setNullableString(st, 2, m.getEmail());
            st.setString(3, role);
            st.setString(4, status);
            setNullableString(st, 5, m.getInviteId());
            st.setLong(6, Math.max(1L, m.getGrantGeneration()));
            setNullableString(st, 7, m.getInvitedBy());
            setNullableString(st, 8, m.getApprovedBy());
            st.setLong(9, m.getApprovedAtEpochMs());
            setNullableString(st, 10, m.getRevokedBy());
            st.setLong(11, m.getRevokedAtEpochMs());
            setNullableString(st, 12, m.getRevokeReason());
            st.setLong(13, m.getJoinedAtEpochMs());
            st.setLong(14, m.getUpdatedAtEpochMs());
            st.setLong(15, Math.max(1L, m.getVersion()));
            st.setString(16, m.getTenantId());
            st.setString(17, m.getProjectId());
            st.setString(18, m.getPrincipalId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.H2_INSERT_MEMBER)) {
                bindMemberInsert(st, m, role, status);
                st.executeUpdate();
            }
        }
    }

    static void bindMemberInsert(PreparedStatement st,
                                 ProjectMemberRecord m,
                                 String role,
                                 String status) throws SQLException {
        st.setString(1, m.getTenantId());
        st.setString(2, m.getProjectId());
        st.setString(3, m.getPrincipalId());
        setNullableString(st, 4, m.getDisplayName());
        setNullableString(st, 5, m.getEmail());
        st.setString(6, role);
        st.setString(7, status);
        setNullableString(st, 8, m.getInviteId());
        st.setLong(9, Math.max(1L, m.getGrantGeneration()));
        setNullableString(st, 10, m.getInvitedBy());
        setNullableString(st, 11, m.getApprovedBy());
        st.setLong(12, m.getApprovedAtEpochMs());
        setNullableString(st, 13, m.getRevokedBy());
        st.setLong(14, m.getRevokedAtEpochMs());
        setNullableString(st, 15, m.getRevokeReason());
        st.setLong(16, m.getJoinedAtEpochMs());
        st.setLong(17, m.getUpdatedAtEpochMs());
        st.setLong(18, Math.max(1L, m.getVersion()));
    }

    static void upsertDeviceRow(Connection connection,
                                HarnessSqlDialect dialect,
                                ProjectDeviceBindingRecord d) throws SQLException {
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.PG_UPSERT_DEVICE)) {
                bindDeviceInsert(st, d);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.H2_UPDATE_DEVICE)) {
            st.setString(1, d.getOwnerPrincipalId());
            st.setBoolean(2, d.isBlocked());
            setNullableString(st, 3, d.getBlockReason());
            st.setLong(4, d.getBoundAtEpochMs());
            st.setLong(5, d.getBlockedAtEpochMs());
            st.setLong(6, d.getUpdatedAtEpochMs());
            st.setString(7, d.getTenantId());
            st.setString(8, d.getProjectId());
            st.setString(9, d.getNodeId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.H2_INSERT_DEVICE)) {
                bindDeviceInsert(st, d);
                st.executeUpdate();
            }
        }
    }

    static void bindDeviceInsert(PreparedStatement st, ProjectDeviceBindingRecord d) throws SQLException {
        st.setString(1, d.getTenantId());
        st.setString(2, d.getProjectId());
        st.setString(3, d.getNodeId());
        st.setString(4, d.getOwnerPrincipalId());
        st.setBoolean(5, d.isBlocked());
        setNullableString(st, 6, d.getBlockReason());
        st.setLong(7, d.getBoundAtEpochMs());
        st.setLong(8, d.getBlockedAtEpochMs());
        st.setLong(9, d.getUpdatedAtEpochMs());
    }

    static ProjectMemberRecord selectMember(Connection connection,
                                            String sql,
                                            String tenantId,
                                            String projectId,
                                            String principalId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tenantId);
            st.setString(2, projectId);
            st.setString(3, principalId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readMember(rs) : null;
            }
        }
    }

    static ProjectDeviceBindingRecord selectDevice(Connection connection,
                                                   String tenantId,
                                                   String projectId,
                                                   String nodeId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_SELECT_DEVICE)) {
            st.setString(1, tenantId);
            st.setString(2, projectId);
            st.setString(3, nodeId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readDevice(rs) : null;
            }
        }
    }

    static List<ProjectDeviceBindingRecord> selectDevicesByOwner(Connection connection,
                                                                 String tenantId,
                                                                 String projectId,
                                                                 String ownerPrincipalId) throws SQLException {
        List<ProjectDeviceBindingRecord> list = new ArrayList<ProjectDeviceBindingRecord>();
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_LIST_DEVICES_BY_OWNER)) {
            st.setString(1, tenantId);
            st.setString(2, projectId);
            st.setString(3, ownerPrincipalId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    list.add(readDevice(rs));
                }
            }
        }
        return list;
    }

    static List<ProjectDeviceBindingRecord> selectDevicesByNode(Connection connection,
                                                                String tenantId,
                                                                String nodeId) throws SQLException {
        List<ProjectDeviceBindingRecord> list = new ArrayList<ProjectDeviceBindingRecord>();
        try (PreparedStatement st = connection.prepareStatement(ProjectMemberSql.SQL_LIST_DEVICES_BY_NODE)) {
            st.setString(1, tenantId);
            st.setString(2, nodeId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    list.add(readDevice(rs));
                }
            }
        }
        return list;
    }

    static List<String> listActiveDeviceIds(Connection connection,
                                            String tenantId,
                                            String projectId,
                                            String principalId) throws SQLException {
        List<ProjectDeviceBindingRecord> bindings = selectDevicesByOwner(connection, tenantId, projectId, principalId);
        List<String> ids = new ArrayList<String>();
        for (ProjectDeviceBindingRecord rec : bindings) {
            if (!rec.isBlocked()) {
                ids.add(rec.getNodeId());
            }
        }
        return ids;
    }

    static ProjectInviteRecord readInvite(ResultSet rs) throws SQLException {
        return ProjectInviteRecord.builder()
                .tenantId(rs.getString(1))
                .inviteId(rs.getString(2))
                .projectId(rs.getString(3))
                .role(ProjectMemberRole.fromName(rs.getString(4)))
                .targetPrincipalId(rs.getString(5))
                .requiresApproval(rs.getBoolean(6))
                .status(ProjectInviteStatus.fromName(rs.getString(7)))
                .tokenHash(rs.getString(8))
                .invitedBy(rs.getString(9))
                .createdAtEpochMs(rs.getLong(10))
                .expiresAtEpochMs(rs.getLong(11))
                .acceptedBy(rs.getString(12))
                .acceptedAtEpochMs(rs.getLong(13))
                .updatedAtEpochMs(rs.getLong(14))
                .version(rs.getLong(15))
                .build();
    }

    static ProjectMemberRecord readMember(ResultSet rs) throws SQLException {
        return ProjectMemberRecord.builder()
                .tenantId(rs.getString(1))
                .projectId(rs.getString(2))
                .principalId(rs.getString(3))
                .displayName(rs.getString(4))
                .email(rs.getString(5))
                .role(ProjectMemberRole.fromName(rs.getString(6)))
                .status(ProjectMemberStatus.fromName(rs.getString(7)))
                .inviteId(rs.getString(8))
                .grantGeneration(rs.getLong(9))
                .invitedBy(rs.getString(10))
                .approvedBy(rs.getString(11))
                .approvedAtEpochMs(rs.getLong(12))
                .revokedBy(rs.getString(13))
                .revokedAtEpochMs(rs.getLong(14))
                .revokeReason(rs.getString(15))
                .joinedAtEpochMs(rs.getLong(16))
                .updatedAtEpochMs(rs.getLong(17))
                .version(rs.getLong(18))
                .build();
    }

    static ProjectDeviceBindingRecord readDevice(ResultSet rs) throws SQLException {
        return ProjectDeviceBindingRecord.builder()
                .tenantId(rs.getString(1))
                .projectId(rs.getString(2))
                .nodeId(rs.getString(3))
                .ownerPrincipalId(rs.getString(4))
                .blocked(rs.getBoolean(5))
                .blockReason(rs.getString(6))
                .boundAtEpochMs(rs.getLong(7))
                .blockedAtEpochMs(rs.getLong(8))
                .updatedAtEpochMs(rs.getLong(9))
                .build();
    }

    @SuppressWarnings("unchecked")
    static List<String> decodeStringList(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new ArrayList<String>();
        }
        List<Object> raw = HarnessJson.fromJson(json, List.class);
        if (raw == null || raw.isEmpty()) {
            return new ArrayList<String>();
        }
        List<String> out = new ArrayList<String>(raw.size());
        for (Object item : raw) {
            if (item != null && !String.valueOf(item).trim().isEmpty()) {
                out.add(String.valueOf(item).trim());
            }
        }
        return out;
    }

    static void setNullableString(PreparedStatement st, int index, String value) throws SQLException {
        if (value == null) {
            st.setNull(index, Types.VARCHAR);
        } else {
            st.setString(index, value);
        }
    }

    static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve original exception.
        }
    }
}
