package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compile-time constant DDL, PostgreSQL {@code FORCE ROW LEVEL SECURITY} policy, and DML
 * statements for {@code ai4j_harness_peer_inbox} (SpotBugs-clean, zero dynamic SQL).
 */
final class JdbcPeerInboxSql {

    static final String TABLE_PEER_INBOX = "ai4j_harness_peer_inbox";
    static final String POLICY_PEER_INBOX = "p_ai4j_harness_peer_inbox_tenant_isolation";

    private JdbcPeerInboxSql() {
    }

    static final String DDL_PEER_INBOX_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_peer_inbox ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "message_id VARCHAR(255) NOT NULL, "
                    + "sender_actor_id VARCHAR(255) NOT NULL, "
                    + "recipient_actor_id VARCHAR(255) NOT NULL, "
                    + "topic VARCHAR(255), "
                    + "message_type VARCHAR(64) NOT NULL DEFAULT 'MESSAGE', "
                    + "status VARCHAR(32) NOT NULL, "
                    + "idempotency_key VARCHAR(255), "
                    + "correlation_id VARCHAR(255), "
                    + "reply_to_message_id VARCHAR(255), "
                    + "reply_message_id VARCHAR(255), "
                    + "body TEXT, "
                    + "payload_json JSONB, "
                    + "metadata_json JSONB, "
                    + "created_at BIGINT NOT NULL, "
                    + "updated_at BIGINT NOT NULL, "
                    + "expires_at BIGINT, "
                    + "acknowledged_at BIGINT, "
                    + "acknowledged_by VARCHAR(255), "
                    + "replied_at BIGINT, "
                    + "replied_by VARCHAR(255), "
                    + "PRIMARY KEY (tenant_id, harness_id, message_id))";

    static final String DDL_PEER_INBOX_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_peer_inbox ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "message_id VARCHAR(255) NOT NULL, "
                    + "sender_actor_id VARCHAR(255) NOT NULL, "
                    + "recipient_actor_id VARCHAR(255) NOT NULL, "
                    + "topic VARCHAR(255), "
                    + "message_type VARCHAR(64) NOT NULL DEFAULT 'MESSAGE', "
                    + "status VARCHAR(32) NOT NULL, "
                    + "idempotency_key VARCHAR(255), "
                    + "correlation_id VARCHAR(255), "
                    + "reply_to_message_id VARCHAR(255), "
                    + "reply_message_id VARCHAR(255), "
                    + "body TEXT, "
                    + "payload_json TEXT, "
                    + "metadata_json TEXT, "
                    + "created_at BIGINT NOT NULL, "
                    + "updated_at BIGINT NOT NULL, "
                    + "expires_at BIGINT, "
                    + "acknowledged_at BIGINT, "
                    + "acknowledged_by VARCHAR(255), "
                    + "replied_at BIGINT, "
                    + "replied_by VARCHAR(255), "
                    + "PRIMARY KEY (tenant_id, harness_id, message_id))";

    static final String IDX_PEER_IDEM_PG =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_harness_peer_inbox_idem "
                    + "ON ai4j_harness_peer_inbox (tenant_id, harness_id, idempotency_key) "
                    + "WHERE idempotency_key IS NOT NULL";

    static final String IDX_PEER_IDEM_H2 =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_harness_peer_inbox_idem "
                    + "ON ai4j_harness_peer_inbox (tenant_id, harness_id, idempotency_key)";

    static final String IDX_PEER_RECIPIENT =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_peer_inbox_recipient "
                    + "ON ai4j_harness_peer_inbox (tenant_id, harness_id, recipient_actor_id, status, created_at, message_id)";

    static final String IDX_PEER_CORRELATION =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_peer_inbox_corr "
                    + "ON ai4j_harness_peer_inbox (tenant_id, harness_id, correlation_id, created_at)";

    static final String IDX_PEER_EXPIRES =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_peer_inbox_expires "
                    + "ON ai4j_harness_peer_inbox (tenant_id, harness_id, status, expires_at)";

    static final String RLS_ENABLE_PEER_INBOX =
            "ALTER TABLE ai4j_harness_peer_inbox ENABLE ROW LEVEL SECURITY";

    static final String RLS_FORCE_PEER_INBOX =
            "ALTER TABLE ai4j_harness_peer_inbox FORCE ROW LEVEL SECURITY";

    static final String RLS_POLICY_PEER_INBOX =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_peer_inbox' "
                    + "AND policyname = 'p_ai4j_harness_peer_inbox_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_peer_inbox_tenant_isolation ON ai4j_harness_peer_inbox "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String PG_CHECK_FORCE_RLS =
            "SELECT COUNT(*) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = current_schema() "
                    + "AND c.relname = 'ai4j_harness_peer_inbox' "
                    + "AND c.relrowsecurity = true AND c.relforcerowsecurity = true";

    static final String PG_CHECK_POLICY =
            "SELECT COUNT(*) FROM pg_policies "
                    + "WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_peer_inbox' "
                    + "AND policyname = 'p_ai4j_harness_peer_inbox_tenant_isolation'";

    static final String COLS =
            "tenant_id, harness_id, message_id, sender_actor_id, recipient_actor_id, topic, "
                    + "message_type, status, idempotency_key, correlation_id, reply_to_message_id, "
                    + "reply_message_id, body, payload_json, metadata_json, created_at, updated_at, "
                    + "expires_at, acknowledged_at, acknowledged_by, replied_at, replied_by";

    static final String PG_INSERT_MESSAGE =
            "INSERT INTO ai4j_harness_peer_inbox (" + COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), "
                    + "?, ?, ?, ?, ?, ?, ?)";

    static final String PG_INSERT_MESSAGE_IDEM =
            PG_INSERT_MESSAGE
                    + " ON CONFLICT (tenant_id, harness_id, idempotency_key) "
                    + "WHERE idempotency_key IS NOT NULL DO NOTHING";

    static final String H2_INSERT_MESSAGE =
            "INSERT INTO ai4j_harness_peer_inbox (" + COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_GET_BY_ID =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? AND message_id = ?";

    static final String SQL_GET_BY_IDEM =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? AND idempotency_key = ?";

    static final String SQL_QUERY_BY_RECIPIENT_STATUS =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? AND recipient_actor_id = ? AND status = ? "
                    + "AND (? = '' OR correlation_id = ?) "
                    + "AND (status <> 'UNREAD' OR expires_at IS NULL OR expires_at > ?) "
                    + "AND (created_at > ? OR (created_at = ? AND message_id > ?)) "
                    + "ORDER BY created_at ASC, message_id ASC LIMIT ?";

    static final String SQL_QUERY_BY_RECIPIENT_EXPIRED =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? AND recipient_actor_id = ? "
                    + "AND (status = 'EXPIRED' OR (status = 'UNREAD' AND expires_at IS NOT NULL AND expires_at <= ?)) "
                    + "AND (? = '' OR correlation_id = ?) "
                    + "AND (created_at > ? OR (created_at = ? AND message_id > ?)) "
                    + "ORDER BY created_at ASC, message_id ASC LIMIT ?";

    static final String SQL_QUERY_BY_RECIPIENT =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? AND recipient_actor_id = ? "
                    + "AND (? = '' OR correlation_id = ?) "
                    + "AND (? = 1 OR (status <> 'EXPIRED' AND (status <> 'UNREAD' OR expires_at IS NULL OR expires_at > ?))) "
                    + "AND (created_at > ? OR (created_at = ? AND message_id > ?)) "
                    + "ORDER BY created_at ASC, message_id ASC LIMIT ?";

    static final String SQL_QUERY_TENANT_STATUS =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = ? "
                    + "AND (? = '' OR correlation_id = ?) "
                    + "AND (status <> 'UNREAD' OR expires_at IS NULL OR expires_at > ?) "
                    + "AND (created_at > ? OR (created_at = ? AND message_id > ?)) "
                    + "ORDER BY created_at ASC, message_id ASC LIMIT ?";

    static final String SQL_QUERY_TENANT_EXPIRED =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? "
                    + "AND (status = 'EXPIRED' OR (status = 'UNREAD' AND expires_at IS NOT NULL AND expires_at <= ?)) "
                    + "AND (? = '' OR correlation_id = ?) "
                    + "AND (created_at > ? OR (created_at = ? AND message_id > ?)) "
                    + "ORDER BY created_at ASC, message_id ASC LIMIT ?";

    static final String SQL_QUERY_TENANT_ALL =
            "SELECT " + COLS + " FROM ai4j_harness_peer_inbox "
                    + "WHERE tenant_id = ? AND harness_id = ? "
                    + "AND (? = '' OR correlation_id = ?) "
                    + "AND (? = 1 OR (status <> 'EXPIRED' AND (status <> 'UNREAD' OR expires_at IS NULL OR expires_at > ?))) "
                    + "AND (created_at > ? OR (created_at = ? AND message_id > ?)) "
                    + "ORDER BY created_at ASC, message_id ASC LIMIT ?";

    static final String SQL_MARK_ACKNOWLEDGED =
            "UPDATE ai4j_harness_peer_inbox "
                    + "SET status = 'ACKNOWLEDGED', acknowledged_at = ?, acknowledged_by = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND message_id = ? AND status = 'UNREAD'";

    static final String SQL_MARK_REPLIED =
            "UPDATE ai4j_harness_peer_inbox "
                    + "SET status = 'REPLIED', replied_at = ?, replied_by = ?, reply_message_id = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND message_id = ?";

    static final String SQL_EXPIRE_OVERDUE =
            "UPDATE ai4j_harness_peer_inbox "
                    + "SET status = 'EXPIRED', updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = 'UNREAD' "
                    + "AND expires_at IS NOT NULL AND expires_at <= ?";

    static String getCreateTableDdl(HarnessSqlDialect dialect) {
        return dialect == HarnessSqlDialect.POSTGRESQL ? DDL_PEER_INBOX_PG : DDL_PEER_INBOX_H2;
    }

    static String getIdempotencyIndexDdl(HarnessSqlDialect dialect) {
        return (dialect == HarnessSqlDialect.POSTGRESQL || dialect == HarnessSqlDialect.SQLITE)
                ? IDX_PEER_IDEM_PG : IDX_PEER_IDEM_H2;
    }

    static List<String> getPostgresRlsDdlStatements() {
        return Collections.unmodifiableList(Arrays.asList(
                RLS_ENABLE_PEER_INBOX,
                RLS_FORCE_PEER_INBOX,
                RLS_POLICY_PEER_INBOX
        ));
    }

    static void bindInsert(PreparedStatement st, PeerMessageRecord r) throws SQLException {
        int i = 1;
        st.setString(i++, r.getTenantId());
        st.setString(i++, r.getHarnessId());
        st.setString(i++, r.getMessageId());
        st.setString(i++, r.getSenderActorId());
        st.setString(i++, r.getRecipientActorId());
        setNullableString(st, i++, r.getTopic());
        st.setString(i++, r.getMessageType());
        st.setString(i++, r.getStatus().name());
        setNullableString(st, i++, r.getIdempotencyKey());
        setNullableString(st, i++, r.getCorrelationId());
        setNullableString(st, i++, r.getReplyToMessageId());
        setNullableString(st, i++, r.getReplyMessageId());
        setNullableString(st, i++, r.getBody());
        st.setString(i++, HarnessJson.toJson(
                r.getPayload() == null ? new LinkedHashMap<String, Object>() : r.getPayload()));
        st.setString(i++, HarnessJson.toJson(
                r.getMetadata() == null ? new LinkedHashMap<String, Object>() : r.getMetadata()));
        st.setLong(i++, r.getCreatedAtEpochMs());
        st.setLong(i++, r.getUpdatedAtEpochMs());
        setNullableLong(st, i++, r.getExpiresAtEpochMs());
        setNullableLong(st, i++, r.getAcknowledgedAtEpochMs());
        setNullableString(st, i++, r.getAcknowledgedBy());
        setNullableLong(st, i++, r.getRepliedAtEpochMs());
        setNullableString(st, i, r.getRepliedBy());
    }

    static List<PeerMessageRecord> readList(PreparedStatement st, long nowEpochMs) throws SQLException {
        try (ResultSet rs = st.executeQuery()) {
            List<PeerMessageRecord> out = new ArrayList<PeerMessageRecord>();
            while (rs.next()) {
                out.add(applyEffectiveStatus(readRow(rs), nowEpochMs));
            }
            return out;
        }
    }

    static PeerMessageRecord readRow(ResultSet rs) throws SQLException {
        return PeerMessageRecord.builder()
                .tenantId(rs.getString("tenant_id"))
                .harnessId(rs.getString("harness_id"))
                .messageId(rs.getString("message_id"))
                .senderActorId(rs.getString("sender_actor_id"))
                .recipientActorId(rs.getString("recipient_actor_id"))
                .topic(rs.getString("topic"))
                .messageType(rs.getString("message_type"))
                .status(PeerMessageStatus.valueOf(rs.getString("status")))
                .idempotencyKey(rs.getString("idempotency_key"))
                .correlationId(rs.getString("correlation_id"))
                .replyToMessageId(rs.getString("reply_to_message_id"))
                .replyMessageId(rs.getString("reply_message_id"))
                .body(rs.getString("body"))
                .payload(parseJsonMap(rs.getString("payload_json")))
                .metadata(parseJsonMap(rs.getString("metadata_json")))
                .createdAtEpochMs(rs.getLong("created_at"))
                .updatedAtEpochMs(rs.getLong("updated_at"))
                .expiresAtEpochMs(readNullableLong(rs, "expires_at"))
                .acknowledgedAtEpochMs(readNullableLong(rs, "acknowledged_at"))
                .acknowledgedBy(rs.getString("acknowledged_by"))
                .repliedAtEpochMs(readNullableLong(rs, "replied_at"))
                .repliedBy(rs.getString("replied_by"))
                .build();
    }

    static PeerMessageRecord applyEffectiveStatus(PeerMessageRecord record, long nowEpochMs) {
        if (record == null) {
            return null;
        }
        if (record.getStatus() == PeerMessageStatus.UNREAD && record.isExpiredAt(nowEpochMs)) {
            return record.toBuilder().status(PeerMessageStatus.EXPIRED).build();
        }
        return record;
    }

    static boolean checkPgRlsEnforced(Connection connection) throws SQLException {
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

    static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve primary failure.
        }
    }

    static void restoreAutoCommitQuietly(Connection connection, boolean originalAutoCommit) {
        try {
            if (connection.getAutoCommit() != originalAutoCommit) {
                connection.setAutoCommit(originalAutoCommit);
            }
        } catch (SQLException ignored) {
            // Best-effort pool state reset.
        }
    }

    private static Map<String, Object> parseJsonMap(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new LinkedHashMap<String, Object>();
        }
        Map<String, Object> parsed = HarnessJson.parseMap(json);
        return parsed == null ? new LinkedHashMap<String, Object>() : parsed;
    }

    private static Long readNullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Long.valueOf(value);
    }

    private static void setNullableString(PreparedStatement st, int idx, String value) throws SQLException {
        if (value == null) {
            st.setNull(idx, Types.VARCHAR);
        } else {
            st.setString(idx, value);
        }
    }

    private static void setNullableLong(PreparedStatement st, int idx, Long value) throws SQLException {
        if (value == null) {
            st.setNull(idx, Types.BIGINT);
        } else {
            st.setLong(idx, value.longValue());
        }
    }
}
