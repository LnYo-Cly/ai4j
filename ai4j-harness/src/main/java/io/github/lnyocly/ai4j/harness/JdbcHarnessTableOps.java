package io.github.lnyocly.ai4j.harness;

import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.FleetTopology;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Package-private JDBC row operations and constant SQL queries for the 7 core
 * incremental Harness tables ({@code heads / events / entities / leases /
 * relations / blobs / nodes}). Every query binds {@code tenant_id} explicitly
 * in addition to PostgreSQL {@code FORCE ROW LEVEL SECURITY}.
 */
final class JdbcHarnessTableOps {

    // ---- Heads ----

    private static final String SQL_HEAD_SELECT =
            "SELECT schema_version, state_version, head_seq, writer_epoch, holder_node_id, "
                    + "epoch_acquired_at, legacy_migrated_at, updated_at "
                    + "FROM ai4j_harness_heads WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_HEAD_SELECT_FOR_UPDATE =
            "SELECT schema_version, state_version, head_seq, writer_epoch, holder_node_id, "
                    + "epoch_acquired_at, legacy_migrated_at, updated_at "
                    + "FROM ai4j_harness_heads WHERE tenant_id = ? AND harness_id = ? FOR UPDATE";

    private static final String SQL_HEAD_EXISTS =
            "SELECT 1 FROM ai4j_harness_heads WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_HEAD_UPDATE_COUNTERS =
            "UPDATE ai4j_harness_heads SET state_version = ?, head_seq = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_HEAD_CLAIM_EPOCH =
            "UPDATE ai4j_harness_heads SET writer_epoch = ?, holder_node_id = ?, epoch_acquired_at = ?, "
                    + "updated_at = ? WHERE tenant_id = ? AND harness_id = ? AND writer_epoch = ?";

    private static final String SQL_HEAD_MARK_MIGRATED =
            "UPDATE ai4j_harness_heads SET state_version = ?, head_seq = ?, writer_epoch = ?, "
                    + "holder_node_id = ?, epoch_acquired_at = ?, legacy_migrated_at = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_HEAD_UPDATE_FULL =
            "UPDATE ai4j_harness_heads SET state_version = ?, head_seq = ?, writer_epoch = ?, "
                    + "holder_node_id = ?, epoch_acquired_at = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    // ---- Events ----

    private static final String SQL_EVENT_FIND_BY_IDEM =
            "SELECT tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json "
                    + "FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ? AND idempotency_key = ?";

    private static final String SQL_EVENT_EXISTS_SEQ =
            "SELECT 1 FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ? AND seq = ?";

    private static final String SQL_EVENT_LIST_SINCE =
            "SELECT tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json "
                    + "FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ? AND seq > ? "
                    + "ORDER BY seq ASC LIMIT ?";

    private static final String SQL_EVENT_LIST_ALL =
            "SELECT tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json "
                    + "FROM ai4j_harness_events WHERE tenant_id = ? AND harness_id = ? ORDER BY seq ASC";

    // ---- Entities ----

    private static final String ENTITY_COLS =
            "tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                    + "task_id, execution_id, ref_id, status, updated_at, payload_json";

    private static final String SQL_ENTITY_GET =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String SQL_ENTITY_GET_FOR_UPDATE =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ? FOR UPDATE";

    private static final String SQL_ENTITY_EXISTS =
            "SELECT 1 FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String SQL_ENTITY_LIST_ALL =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY entity_type ASC, entity_id ASC";

    private static final String SQL_ENTITY_LIST_TYPE =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_LIST_TYPE_SCOPE =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND scope_key = ? "
                    + "ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_LIST_TYPE_STATUS =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND status = ? "
                    + "ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_LIST_TYPE_SCOPE_STATUS =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND scope_key = ? AND status = ? "
                    + "ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_LIST_BY_TASK =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND task_id = ? "
                    + "ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_LIST_BY_EXEC =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND execution_id = ? "
                    + "ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_LIST_BY_REF =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND ref_id = ? "
                    + "ORDER BY entity_id ASC";

    private static final String SQL_ENTITY_DELETE =
            "DELETE FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String SQL_ENTITY_DELETE_ALL_DOMAIN =
            "DELETE FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type <> 'IDEMPOTENCY'";

    private static final String SQL_ENTITY_VERSIONS =
            "SELECT entity_type, entity_id, entity_version FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    // ---- Entity Pagination (explicit indexed SQL variants) ----

    private static final String SQL_PAGE_BASE =
            "SELECT " + ENTITY_COLS + " FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type <> 'IDEMPOTENCY'";

    private static final String SQL_PAGE_ORDER = " ORDER BY entity_type ASC, entity_id ASC LIMIT ?";
    private static final String SQL_PAGE_CURSOR = " AND (entity_type > ? OR (entity_type = ? AND entity_id > ?))";

    private static final String SQL_PAGE_ALL = SQL_PAGE_BASE + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_ALL_C = SQL_PAGE_BASE + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_S = SQL_PAGE_BASE + " AND status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_S_C = SQL_PAGE_BASE + " AND status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_K = SQL_PAGE_BASE + " AND scope_key = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_K_C = SQL_PAGE_BASE + " AND scope_key = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_KS = SQL_PAGE_BASE + " AND scope_key = ? AND status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_KS_C =
            SQL_PAGE_BASE + " AND scope_key = ? AND status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_T = SQL_PAGE_BASE + " AND entity_type = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_T_C = SQL_PAGE_BASE + " AND entity_type = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TS = SQL_PAGE_BASE + " AND entity_type = ? AND status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TS_C =
            SQL_PAGE_BASE + " AND entity_type = ? AND status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TK = SQL_PAGE_BASE + " AND entity_type = ? AND scope_key = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TK_C =
            SQL_PAGE_BASE + " AND entity_type = ? AND scope_key = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TKS =
            SQL_PAGE_BASE + " AND entity_type = ? AND scope_key = ? AND status = ?" + SQL_PAGE_ORDER;
    private static final String SQL_PAGE_TKS_C =
            SQL_PAGE_BASE + " AND entity_type = ? AND scope_key = ? AND status = ?" + SQL_PAGE_CURSOR + SQL_PAGE_ORDER;

    private static final String SQL_COUNT_BASE =
            "SELECT COUNT(*) FROM ai4j_harness_entities "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type <> 'IDEMPOTENCY'";
    private static final String SQL_COUNT_ALL = SQL_COUNT_BASE;
    private static final String SQL_COUNT_S = SQL_COUNT_BASE + " AND status = ?";
    private static final String SQL_COUNT_K = SQL_COUNT_BASE + " AND scope_key = ?";
    private static final String SQL_COUNT_KS = SQL_COUNT_BASE + " AND scope_key = ? AND status = ?";
    private static final String SQL_COUNT_T = SQL_COUNT_BASE + " AND entity_type = ?";
    private static final String SQL_COUNT_TS = SQL_COUNT_BASE + " AND entity_type = ? AND status = ?";
    private static final String SQL_COUNT_TK = SQL_COUNT_BASE + " AND entity_type = ? AND scope_key = ?";
    private static final String SQL_COUNT_TKS =
            SQL_COUNT_BASE + " AND entity_type = ? AND scope_key = ? AND status = ?";

    // ---- Relations ----

    private static final String SQL_REL_GET =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND relation_id = ?";

    private static final String SQL_REL_EXISTS =
            "SELECT 1 FROM ai4j_harness_relations WHERE tenant_id = ? AND harness_id = ? AND relation_id = ?";

    private static final String SQL_REL_FIND_EDGE =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND relation_type = ? "
                    + "AND from_kind = ? AND from_id = ? AND to_kind = ? AND to_id = ?";

    private static final String SQL_REL_LIST_ALL =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY relation_id ASC";

    private static final String SQL_REL_LIST_SCOPE =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND scope_key = ? ORDER BY relation_id ASC";

    private static final String SQL_REL_LIST_FROM =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND from_kind = ? AND from_id = ? "
                    + "ORDER BY relation_id ASC";

    private static final String SQL_REL_LIST_FROM_TYPE =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND from_kind = ? AND from_id = ? "
                    + "AND relation_type = ? ORDER BY relation_id ASC";

    private static final String SQL_REL_LIST_TO =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND to_kind = ? AND to_id = ? "
                    + "ORDER BY relation_id ASC";

    private static final String SQL_REL_LIST_TO_TYPE =
            "SELECT payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND to_kind = ? AND to_id = ? "
                    + "AND relation_type = ? ORDER BY relation_id ASC";

    private static final String SQL_REL_DELETE =
            "DELETE FROM ai4j_harness_relations WHERE tenant_id = ? AND harness_id = ? AND relation_id = ?";

    private static final String SQL_REL_DELETE_ALL =
            "DELETE FROM ai4j_harness_relations WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_REL_GET_WITH_VER =
            "SELECT entity_version, payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND relation_id = ?";

    private static final String SQL_REL_LIST_ALL_WITH_VER =
            "SELECT entity_version, payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY relation_id ASC";

    private static final String SQL_REL_LIST_SCOPE_WITH_VER =
            "SELECT entity_version, payload_json FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ? AND scope_key = ? ORDER BY relation_id ASC";

    private static final String SQL_REL_VERSIONS =
            "SELECT relation_id, entity_version FROM ai4j_harness_relations "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    // ---- Leases ----

    private static final String LEASE_READ_COLS =
            "lease_id, execution_id, worker_id, status, fencing_token, acquired_at, "
                    + "lease_expires_at, released_at, entity_version, payload_json";

    private static final String SQL_LEASE_GET =
            "SELECT " + LEASE_READ_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ?";

    private static final String SQL_LEASE_GET_WITH_VER =
            "SELECT " + LEASE_READ_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ?";

    private static final String SQL_LEASE_LIST_ALL =
            "SELECT " + LEASE_READ_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status <> 'READY' ORDER BY lease_id ASC";

    private static final String SQL_LEASE_LIST_ALL_WITH_VER =
            "SELECT " + LEASE_READ_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status <> 'READY' ORDER BY lease_id ASC";

    private static final String SQL_LEASE_LIST_EXEC =
            "SELECT " + LEASE_READ_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND execution_id = ? AND status <> 'READY' "
                    + "ORDER BY fencing_token ASC";

    private static final String SQL_LEASE_VERSIONS =
            "SELECT lease_id, entity_version FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_LEASE_EXISTS =
            "SELECT 1 FROM ai4j_harness_leases WHERE tenant_id = ? AND harness_id = ? AND lease_id = ?";

    private static final String SQL_LEASE_HAS_OPEN_READY_EXEC =
            "SELECT 1 FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND execution_id = ? "
                    + "AND status = 'READY' AND released_at = 0 LIMIT 1";

    private static final String SQL_LEASE_MAX_FENCING_EXEC =
            "SELECT COALESCE(MAX(fencing_token), 0) FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND execution_id = ?";

    private static final String SQL_LEASE_HEARTBEAT =
            "UPDATE ai4j_harness_leases SET lease_expires_at = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ? AND worker_id = ? "
                    + "AND fencing_token = ? AND released_at = 0 AND lease_expires_at > ?";

    private static final String SQL_LEASE_HEARTBEAT_WITH_EXEC =
            "UPDATE ai4j_harness_leases SET lease_expires_at = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ? AND worker_id = ? "
                    + "AND fencing_token = ? AND released_at = 0 AND execution_id = ? AND lease_expires_at > ?";

    private static final String SQL_LEASE_RELEASE_READY_EXEC =
            "UPDATE ai4j_harness_leases SET status = 'RELEASED', released_at = ?, "
                    + "entity_version = entity_version + 1, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND execution_id = ? "
                    + "AND status = 'READY' AND released_at = 0";

    private static final String SQL_LEASE_RELEASE_READY_TASK =
            "UPDATE ai4j_harness_leases SET status = 'RELEASED', released_at = ?, "
                    + "entity_version = entity_version + 1, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND task_id = ? "
                    + "AND status = 'READY' AND released_at = 0";

    private static final String SQL_LEASE_RELEASE_BY_ID =
            "UPDATE ai4j_harness_leases SET status = 'RELEASED', released_at = ?, "
                    + "entity_version = entity_version + 1, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ? AND released_at = 0";

    private static final String SQL_LEASE_RELEASE_EXPIRED_CAS =
            "UPDATE ai4j_harness_leases SET status = 'RELEASED', released_at = ?, "
                    + "entity_version = entity_version + 1, updated_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ? "
                    + "AND status = 'ACTIVE' AND released_at = 0 AND lease_expires_at <= ?";

    private static final String SQL_LEASE_DELETE =
            "DELETE FROM ai4j_harness_leases WHERE tenant_id = ? AND harness_id = ? AND lease_id = ?";

    private static final String SQL_LEASE_DELETE_ALL =
            "DELETE FROM ai4j_harness_leases WHERE tenant_id = ? AND harness_id = ?";

    // ---- Blobs ----

    private static final String BLOB_COLS =
            "tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                    + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json";

    private static final String SQL_BLOB_GET =
            "SELECT " + BLOB_COLS + " FROM ai4j_harness_blobs "
                    + "WHERE tenant_id = ? AND harness_id = ? AND blob_id = ?";

    private static final String SQL_BLOB_FIND_SHA =
            "SELECT " + BLOB_COLS + " FROM ai4j_harness_blobs "
                    + "WHERE tenant_id = ? AND harness_id = ? AND sha256 = ? ORDER BY created_at ASC LIMIT 1";

    private static final String SQL_BLOB_LIST_ENTITY =
            "SELECT " + BLOB_COLS + " FROM ai4j_harness_blobs "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ? "
                    + "ORDER BY created_at ASC";

    private static final String SQL_BLOB_LIST_ALL =
            "SELECT " + BLOB_COLS + " FROM ai4j_harness_blobs "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY created_at ASC";

    // ---- Nodes ----

    private static final String SQL_NODE_EXISTS =
            "SELECT 1 FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String SQL_NODE_GET =
            "SELECT payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String SQL_NODE_LIST_ALL =
            "SELECT payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY node_id ASC";

    private static final String SQL_NODE_LIST_STATUS =
            "SELECT payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = ? ORDER BY node_id ASC";

    private static final String SQL_NODE_DELETE =
            "DELETE FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String SQL_NODE_DELETE_ALL =
            "DELETE FROM ai4j_harness_nodes WHERE tenant_id = ? AND harness_id = ?";

    private static final String SQL_NODE_GET_WITH_VER =
            "SELECT node_version, payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private static final String SQL_NODE_LIST_ALL_WITH_VER =
            "SELECT node_version, payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY node_id ASC";

    private static final String SQL_NODE_LIST_STATUS_WITH_VER =
            "SELECT node_version, payload_json FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = ? ORDER BY node_id ASC";

    private static final String SQL_NODE_VERSIONS =
            "SELECT node_id, node_version FROM ai4j_harness_nodes "
                    + "WHERE tenant_id = ? AND harness_id = ?";

    private JdbcHarnessTableOps() {
    }

    // ---- Head operations ----

    static void ensureHeadRow(Connection connection,
                              HarnessSqlDialect dialect,
                              String tenantId,
                              String harnessId) throws SQLException {
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement statement = dialect.prepareInsertHeadIfAbsent(connection)) {
                statement.setString(1, tenantId);
                statement.setString(2, harnessId);
                statement.executeUpdate();
            }
            return;
        }
        try (PreparedStatement check = connection.prepareStatement(SQL_HEAD_EXISTS)) {
            check.setString(1, tenantId);
            check.setString(2, harnessId);
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next()) {
                    return;
                }
            }
        }
        try (PreparedStatement insert = dialect.prepareInsertHeadIfAbsent(connection)) {
            insert.setString(1, tenantId);
            insert.setString(2, harnessId);
            insert.executeUpdate();
        } catch (SQLException error) {
            if (!HarnessSqlDialect.isDuplicateKey(error)) {
                throw error;
            }
        }
    }

    static HeadRow selectHead(Connection connection,
                              String tenantId,
                              String harnessId,
                              boolean forUpdate) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                forUpdate ? SQL_HEAD_SELECT_FOR_UPDATE : SQL_HEAD_SELECT)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long rawMigrated = rs.getLong("legacy_migrated_at");
                Long migratedAt = rs.wasNull() ? null : Long.valueOf(rawMigrated);
                return new HeadRow(
                        rs.getInt("schema_version"),
                        rs.getLong("state_version"),
                        rs.getLong("head_seq"),
                        rs.getLong("writer_epoch"),
                        rs.getString("holder_node_id"),
                        rs.getLong("epoch_acquired_at"),
                        migratedAt,
                        rs.getLong("updated_at"));
            }
        }
    }

    static HeadRow lockHeadRow(Connection connection,
                               HarnessSqlDialect dialect,
                               String tenantId,
                               String harnessId) throws SQLException {
        ensureHeadRow(connection, dialect, tenantId, harnessId);
        HeadRow row = selectHead(connection, tenantId, harnessId, true);
        return row == null ? new HeadRow(2, 0L, 0L, 0L, null, 0L, null, 0L) : row;
    }

    static void updateHeadCounters(Connection connection,
                                   String tenantId,
                                   String harnessId,
                                   long stateVersion,
                                   long headSeq,
                                   long updatedAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_HEAD_UPDATE_COUNTERS)) {
            statement.setLong(1, stateVersion);
            statement.setLong(2, headSeq);
            statement.setLong(3, updatedAt);
            statement.setString(4, tenantId);
            statement.setString(5, harnessId);
            statement.executeUpdate();
        }
    }

    static int claimHeadWriterEpoch(Connection connection,
                                    String tenantId,
                                    String harnessId,
                                    long expectedEpoch,
                                    long nextEpoch,
                                    String holderNodeId,
                                    long acquiredAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_HEAD_CLAIM_EPOCH)) {
            statement.setLong(1, nextEpoch);
            statement.setString(2, holderNodeId);
            statement.setLong(3, acquiredAt);
            statement.setLong(4, acquiredAt);
            statement.setString(5, tenantId);
            statement.setString(6, harnessId);
            statement.setLong(7, expectedEpoch);
            return statement.executeUpdate();
        }
    }

    static void markHeadLegacyMigrated(Connection connection,
                                       String tenantId,
                                       String harnessId,
                                       long stateVersion,
                                       long headSeq,
                                       long writerEpoch,
                                       String holderNodeId,
                                       long epochAcquiredAt,
                                       long migratedAt,
                                       long updatedAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_HEAD_MARK_MIGRATED)) {
            statement.setLong(1, stateVersion);
            statement.setLong(2, headSeq);
            statement.setLong(3, writerEpoch);
            setNullableString(statement, 4, holderNodeId);
            statement.setLong(5, epochAcquiredAt);
            statement.setLong(6, migratedAt);
            statement.setLong(7, updatedAt);
            statement.setString(8, tenantId);
            statement.setString(9, harnessId);
            statement.executeUpdate();
        }
    }

    static void updateHeadRow(Connection connection,
                              String tenantId,
                              String harnessId,
                              long stateVersion,
                              long headSeq,
                              long writerEpoch,
                              String holderNodeId,
                              long epochAcquiredAt,
                              long updatedAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_HEAD_UPDATE_FULL)) {
            statement.setLong(1, stateVersion);
            statement.setLong(2, headSeq);
            statement.setLong(3, writerEpoch);
            setNullableString(statement, 4, holderNodeId);
            statement.setLong(5, epochAcquiredAt);
            statement.setLong(6, updatedAt);
            statement.setString(7, tenantId);
            statement.setString(8, harnessId);
            statement.executeUpdate();
        }
    }

    // ---- Event operations ----

    static HarnessEventRecord findEventByIdempotencyKey(Connection connection,
                                                        String tenantId,
                                                        String harnessId,
                                                        String idempotencyKey) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_EVENT_FIND_BY_IDEM)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setString(3, idempotencyKey);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? readEventRow(rs) : null;
            }
        }
    }

    static void insertEvent(Connection connection,
                            HarnessSqlDialect dialect,
                            String tenantId,
                            String harnessId,
                            HarnessEventRecord event) throws SQLException {
        try (PreparedStatement statement = dialect.prepareInsertEvent(connection)) {
            bindEventInsert(statement, tenantId, harnessId, event);
            statement.executeUpdate();
        }
    }

    static boolean insertEventIfAbsent(Connection connection,
                                       HarnessSqlDialect dialect,
                                       String tenantId,
                                       String harnessId,
                                       HarnessEventRecord event) throws SQLException {
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement statement = dialect.prepareInsertEventIfAbsent(connection)) {
                bindEventInsert(statement, tenantId, harnessId, event);
                return statement.executeUpdate() > 0;
            }
        }
        try (PreparedStatement check = connection.prepareStatement(SQL_EVENT_EXISTS_SEQ)) {
            check.setString(1, tenantId);
            check.setString(2, harnessId);
            check.setLong(3, event.getSeq());
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next()) {
                    return false;
                }
            }
        }
        insertEvent(connection, dialect, tenantId, harnessId, event);
        return true;
    }

    static List<HarnessEventRecord> listEventsSince(Connection connection,
                                                    String tenantId,
                                                    String harnessId,
                                                    long afterSeq,
                                                    int limit) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_EVENT_LIST_SINCE)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setLong(3, afterSeq);
            statement.setInt(4, limit);
            try (ResultSet rs = statement.executeQuery()) {
                List<HarnessEventRecord> result = new ArrayList<HarnessEventRecord>();
                while (rs.next()) {
                    result.add(readEventRow(rs));
                }
                return result;
            }
        }
    }

    static List<HarnessEventRecord> listAllEvents(Connection connection,
                                                  String tenantId,
                                                  String harnessId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_EVENT_LIST_ALL)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            try (ResultSet rs = statement.executeQuery()) {
                List<HarnessEventRecord> result = new ArrayList<HarnessEventRecord>();
                while (rs.next()) {
                    result.add(readEventRow(rs));
                }
                return result;
            }
        }
    }

    private static void bindEventInsert(PreparedStatement statement,
                                        String tenantId,
                                        String harnessId,
                                        HarnessEventRecord event) throws SQLException {
        statement.setString(1, tenantId);
        statement.setString(2, harnessId);
        statement.setLong(3, event.getSeq());
        statement.setString(4, event.getEventId());
        statement.setString(5, event.getEntityType());
        statement.setString(6, event.getEntityId());
        statement.setString(7, event.getEventType());
        if (event.getExpectedVersion() == null) {
            statement.setNull(8, Types.BIGINT);
        } else {
            statement.setLong(8, event.getExpectedVersion().longValue());
        }
        statement.setLong(9, event.getEntityVersion());
        statement.setLong(10, event.getWriterEpoch());
        setNullableString(statement, 11, event.getActor());
        setNullableString(statement, 12, HarnessSupport.trimToNull(event.getIdempotencyKey()));
        statement.setLong(13, event.getTimestampEpochMs());
        String payloadJson = event.getPayloadJson();
        statement.setString(14, payloadJson == null || payloadJson.trim().isEmpty() ? "{}" : payloadJson);
    }

    // ---- Entity operations ----

    static HarnessEntityRecord getEntity(Connection connection,
                                         String tenantId,
                                         String harnessId,
                                         String entityType,
                                         String entityId,
                                         boolean forUpdate) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                forUpdate ? SQL_ENTITY_GET_FOR_UPDATE : SQL_ENTITY_GET)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setString(3, entityType);
            statement.setString(4, entityId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? readEntityRow(rs) : null;
            }
        }
    }

    static boolean entityExists(Connection connection,
                                String tenantId,
                                String harnessId,
                                String entityType,
                                String entityId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_ENTITY_EXISTS)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setString(3, entityType);
            statement.setString(4, entityId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    static boolean insertEntityIfAbsent(Connection connection,
                                        HarnessSqlDialect dialect,
                                        String tenantId,
                                        String harnessId,
                                        HarnessEntityRecord rawEntity) throws SQLException {
        HarnessEntityRecord entity = HarnessEntityIndex.enrichIndexes(tenantId, harnessId, rawEntity);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement statement = dialect.prepareInsertEntityIfAbsent(connection)) {
                bindEntityInsert(statement, tenantId, harnessId, entity);
                return statement.executeUpdate() == 1;
            }
        }
        if (entityExists(connection, tenantId, harnessId, entity.getEntityType(), entity.getEntityId())) {
            return false;
        }
        try (PreparedStatement statement = dialect.prepareInsertEntity(connection)) {
            bindEntityInsert(statement, tenantId, harnessId, entity);
            return statement.executeUpdate() == 1;
        } catch (SQLException error) {
            if (HarnessSqlDialect.isDuplicateKey(error)) {
                return false;
            }
            throw error;
        }
    }

    static int updateEntityOptimistic(Connection connection,
                                      HarnessSqlDialect dialect,
                                      String tenantId,
                                      String harnessId,
                                      HarnessEntityRecord rawEntity,
                                      long expectedVersion) throws SQLException {
        HarnessEntityRecord entity = HarnessEntityIndex.enrichIndexes(tenantId, harnessId, rawEntity);
        try (PreparedStatement statement = dialect.prepareUpdateEntityOptimistic(connection)) {
            statement.setLong(1, entity.getEntityVersion());
            setNullableString(statement, 2, entity.getScopeKey());
            setNullableString(statement, 3, entity.getTaskId());
            setNullableString(statement, 4, entity.getExecutionId());
            setNullableString(statement, 5, entity.getRefId());
            setNullableString(statement, 6, entity.getStatus());
            statement.setLong(7, entity.getUpdatedAtEpochMs());
            statement.setString(8, safeJsonObject(entity.getPayloadJson()));
            statement.setString(9, tenantId);
            statement.setString(10, harnessId);
            statement.setString(11, entity.getEntityType());
            statement.setString(12, entity.getEntityId());
            statement.setLong(13, expectedVersion);
            return statement.executeUpdate();
        }
    }

    static void upsertEntity(Connection connection,
                             HarnessSqlDialect dialect,
                             String tenantId,
                             String harnessId,
                             HarnessEntityRecord rawEntity) throws SQLException {
        HarnessEntityRecord entity = HarnessEntityIndex.enrichIndexes(tenantId, harnessId, rawEntity);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement statement = dialect.prepareUpsertEntityPg(connection)) {
                bindEntityInsert(statement, tenantId, harnessId, entity);
                statement.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement statement = dialect.prepareUpdateEntityUnconditionalH2(connection)) {
            statement.setLong(1, entity.getEntityVersion());
            setNullableString(statement, 2, entity.getScopeKey());
            setNullableString(statement, 3, entity.getTaskId());
            setNullableString(statement, 4, entity.getExecutionId());
            setNullableString(statement, 5, entity.getRefId());
            setNullableString(statement, 6, entity.getStatus());
            statement.setLong(7, entity.getUpdatedAtEpochMs());
            statement.setString(8, safeJsonObject(entity.getPayloadJson()));
            statement.setString(9, tenantId);
            statement.setString(10, harnessId);
            statement.setString(11, entity.getEntityType());
            statement.setString(12, entity.getEntityId());
            updated = statement.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement statement = dialect.prepareInsertEntity(connection)) {
                bindEntityInsert(statement, tenantId, harnessId, entity);
                statement.executeUpdate();
            }
        }
    }

    static void deleteEntity(Connection connection,
                             String tenantId,
                             String harnessId,
                             String entityType,
                             String entityId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_ENTITY_DELETE)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setString(3, entityType);
            statement.setString(4, entityId);
            statement.executeUpdate();
        }
    }

    static void deleteAllDomainEntities(Connection connection,
                                        String tenantId,
                                        String harnessId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_ENTITY_DELETE_ALL_DOMAIN)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.executeUpdate();
        }
    }

    static List<HarnessEntityRecord> listAllEntities(Connection connection,
                                                     String tenantId,
                                                     String harnessId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_ENTITY_LIST_ALL)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            return readEntityList(statement);
        }
    }

    static List<HarnessEntityRecord> listEntitiesByType(Connection connection,
                                                        String tenantId,
                                                        String harnessId,
                                                        String entityType,
                                                        String scopeKey,
                                                        String statusFilter) throws SQLException {
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String normalizedStatus = HarnessSupport.trimToNull(statusFilter);
        if (normalizedScope != null && normalizedStatus != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_TYPE_SCOPE_STATUS)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, entityType);
                st.setString(4, normalizedScope);
                st.setString(5, normalizedStatus);
                return readEntityList(st);
            }
        }
        if (normalizedScope != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_TYPE_SCOPE)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, entityType);
                st.setString(4, normalizedScope);
                return readEntityList(st);
            }
        }
        if (normalizedStatus != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_TYPE_STATUS)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, entityType);
                st.setString(4, normalizedStatus);
                return readEntityList(st);
            }
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_TYPE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            return readEntityList(st);
        }
    }

    static List<HarnessEntityRecord> listEntitiesByTask(Connection connection,
                                                        String tenantId,
                                                        String harnessId,
                                                        String entityType,
                                                        String taskId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_BY_TASK)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, taskId);
            return readEntityList(st);
        }
    }

    static List<HarnessEntityRecord> listEntitiesByExecution(Connection connection,
                                                             String tenantId,
                                                             String harnessId,
                                                             String entityType,
                                                             String executionId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_BY_EXEC)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, executionId);
            return readEntityList(st);
        }
    }

    static List<HarnessEntityRecord> listEntitiesByRef(Connection connection,
                                                       String tenantId,
                                                       String harnessId,
                                                       String entityType,
                                                       String refId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_LIST_BY_REF)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, refId);
            return readEntityList(st);
        }
    }

    static Map<HarnessProjectionEngine.EntityKey, Long> selectEntityVersions(Connection connection,
                                                                             String tenantId,
                                                                             String harnessId) throws SQLException {
        Map<HarnessProjectionEngine.EntityKey, Long> versions =
                new LinkedHashMap<HarnessProjectionEngine.EntityKey, Long>();
        try (PreparedStatement st = connection.prepareStatement(SQL_ENTITY_VERSIONS)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    versions.put(
                            new HarnessProjectionEngine.EntityKey(
                                    rs.getString("entity_type"), rs.getString("entity_id")),
                            Long.valueOf(rs.getLong("entity_version")));
                }
            }
        }
        return versions;
    }

    static long countEntities(Connection connection,
                              String tenantId,
                              String harnessId,
                              String entityType,
                              String scopeKey,
                              String status) throws SQLException {
        try (PreparedStatement st = prepareCountEntities(connection, entityType != null,
                scopeKey != null, status != null)) {
            int idx = 1;
            st.setString(idx++, tenantId);
            st.setString(idx++, harnessId);
            if (entityType != null) st.setString(idx++, entityType);
            if (scopeKey != null) st.setString(idx++, scopeKey);
            if (status != null) st.setString(idx, status);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static List<HarnessEntityRecord> queryEntityPage(Connection connection,
                                                     String tenantId,
                                                     String harnessId,
                                                     String entityType,
                                                     String scopeKey,
                                                     String status,
                                                     HarnessProjectionEngine.EntityCursor cursor,
                                                     int fetchLimit) throws SQLException {
        try (PreparedStatement st = preparePageEntities(connection, entityType != null,
                scopeKey != null, status != null, cursor != null)) {
            int idx = 1;
            st.setString(idx++, tenantId);
            st.setString(idx++, harnessId);
            if (entityType != null) st.setString(idx++, entityType);
            if (scopeKey != null) st.setString(idx++, scopeKey);
            if (status != null) st.setString(idx++, status);
            if (cursor != null) {
                st.setString(idx++, cursor.entityType);
                st.setString(idx++, cursor.entityType);
                st.setString(idx++, cursor.entityId);
            }
            st.setInt(idx, fetchLimit);
            return readEntityList(st);
        }
    }

    private static PreparedStatement prepareCountEntities(Connection connection,
                                                          boolean hasType,
                                                          boolean hasScope,
                                                          boolean hasStatus) throws SQLException {
        if (hasType && hasScope && hasStatus) return connection.prepareStatement(SQL_COUNT_TKS);
        if (hasType && hasScope) return connection.prepareStatement(SQL_COUNT_TK);
        if (hasType && hasStatus) return connection.prepareStatement(SQL_COUNT_TS);
        if (hasType) return connection.prepareStatement(SQL_COUNT_T);
        if (hasScope && hasStatus) return connection.prepareStatement(SQL_COUNT_KS);
        if (hasScope) return connection.prepareStatement(SQL_COUNT_K);
        if (hasStatus) return connection.prepareStatement(SQL_COUNT_S);
        return connection.prepareStatement(SQL_COUNT_ALL);
    }

    private static PreparedStatement preparePageEntities(Connection connection,
                                                         boolean hasType,
                                                         boolean hasScope,
                                                         boolean hasStatus,
                                                         boolean hasCursor) throws SQLException {
        if (hasType && hasScope && hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_TKS_C : SQL_PAGE_TKS);
        }
        if (hasType && hasScope) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_TK_C : SQL_PAGE_TK);
        }
        if (hasType && hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_TS_C : SQL_PAGE_TS);
        }
        if (hasType) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_T_C : SQL_PAGE_T);
        }
        if (hasScope && hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_KS_C : SQL_PAGE_KS);
        }
        if (hasScope) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_K_C : SQL_PAGE_K);
        }
        if (hasStatus) {
            return connection.prepareStatement(hasCursor ? SQL_PAGE_S_C : SQL_PAGE_S);
        }
        return connection.prepareStatement(hasCursor ? SQL_PAGE_ALL_C : SQL_PAGE_ALL);
    }

    private static void bindEntityInsert(PreparedStatement statement,
                                         String tenantId,
                                         String harnessId,
                                         HarnessEntityRecord entity) throws SQLException {
        statement.setString(1, tenantId);
        statement.setString(2, harnessId);
        statement.setString(3, entity.getEntityType());
        statement.setString(4, entity.getEntityId());
        statement.setLong(5, entity.getEntityVersion());
        setNullableString(statement, 6, entity.getScopeKey());
        setNullableString(statement, 7, entity.getTaskId());
        setNullableString(statement, 8, entity.getExecutionId());
        setNullableString(statement, 9, entity.getRefId());
        setNullableString(statement, 10, entity.getStatus());
        statement.setLong(11, entity.getUpdatedAtEpochMs());
        statement.setString(12, safeJsonObject(entity.getPayloadJson()));
    }

    // ---- Relation operations ----

    static RelationRecord getRelation(Connection connection,
                                      String tenantId,
                                      String harnessId,
                                      String relationId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_GET)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, relationId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? decodeStrict(rs.getString(1), RelationRecord.class, harnessId, "RELATION") : null;
            }
        }
    }

    static RelationRecord findRelation(Connection connection,
                                       String tenantId,
                                       String harnessId,
                                       RelationType type,
                                       EntityKind fromKind,
                                       String fromId,
                                       EntityKind toKind,
                                       String toId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_FIND_EDGE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, type.name());
            st.setString(4, fromKind.name());
            st.setString(5, fromId);
            st.setString(6, toKind.name());
            st.setString(7, toId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? decodeStrict(rs.getString(1), RelationRecord.class, harnessId, "RELATION") : null;
            }
        }
    }

    static List<RelationRecord> listRelations(Connection connection,
                                              String tenantId,
                                              String harnessId,
                                              String scopeKey) throws SQLException {
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        if (normalizedScope != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_REL_LIST_SCOPE)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, normalizedScope);
                return readRelationList(st, harnessId);
            }
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_LIST_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            return readRelationList(st, harnessId);
        }
    }

    static List<RelationRecord> listRelationsFrom(Connection connection,
                                                  String tenantId,
                                                  String harnessId,
                                                  EntityKind fromKind,
                                                  String fromId,
                                                  RelationType type) throws SQLException {
        if (type != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_REL_LIST_FROM_TYPE)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, fromKind.name());
                st.setString(4, fromId);
                st.setString(5, type.name());
                return readRelationList(st, harnessId);
            }
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_LIST_FROM)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, fromKind.name());
            st.setString(4, fromId);
            return readRelationList(st, harnessId);
        }
    }

    static List<RelationRecord> listRelationsTo(Connection connection,
                                                String tenantId,
                                                String harnessId,
                                                EntityKind toKind,
                                                String toId,
                                                RelationType type) throws SQLException {
        if (type != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_REL_LIST_TO_TYPE)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, toKind.name());
                st.setString(4, toId);
                st.setString(5, type.name());
                return readRelationList(st, harnessId);
            }
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_LIST_TO)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, toKind.name());
            st.setString(4, toId);
            return readRelationList(st, harnessId);
        }
    }

    static void upsertRelation(Connection connection,
                               HarnessSqlDialect dialect,
                               String tenantId,
                               String harnessId,
                               RelationRecord relation) throws SQLException {
        upsertRelation(connection, dialect, tenantId, harnessId, relation, 1L);
    }

    static void upsertRelation(Connection connection,
                               HarnessSqlDialect dialect,
                               String tenantId,
                               String harnessId,
                               RelationRecord relation,
                               long entityVersion) throws SQLException {
        long ver = Math.max(1L, entityVersion);
        String metaJson = HarnessJson.toJson(relation.getMetadata() == null
                ? Collections.<String, Object>emptyMap() : relation.getMetadata());
        String payloadJson = HarnessJson.toJson(relation);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = dialect.prepareUpsertRelationPg(connection)) {
                bindRelationInsert(st, tenantId, harnessId, relation, ver, metaJson, payloadJson);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = dialect.prepareUpdateRelationH2(connection)) {
            setNullableString(st, 1, HarnessSupport.normalizeScope(relation.getScopeKey()));
            st.setString(2, relation.getType().name());
            st.setString(3, relation.getFromKind().name());
            st.setString(4, relation.getFromId());
            st.setString(5, relation.getToKind().name());
            st.setString(6, relation.getToId());
            setNullableString(st, 7, relation.getCreatedBy());
            st.setLong(8, relation.getCreatedAtEpochMs());
            st.setLong(9, ver);
            st.setString(10, metaJson);
            st.setString(11, payloadJson);
            st.setString(12, tenantId);
            st.setString(13, harnessId);
            st.setString(14, relation.getRelationId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = dialect.prepareInsertRelationH2(connection)) {
                bindRelationInsert(st, tenantId, harnessId, relation, ver, metaJson, payloadJson);
                st.executeUpdate();
            }
        }
    }

    static boolean insertRelationIfAbsent(Connection connection,
                                          HarnessSqlDialect dialect,
                                          String tenantId,
                                          String harnessId,
                                          RelationRecord relation) throws SQLException {
        String metaJson = HarnessJson.toJson(relation.getMetadata() == null
                ? Collections.<String, Object>emptyMap() : relation.getMetadata());
        String payloadJson = HarnessJson.toJson(relation);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = dialect.prepareInsertRelationIfAbsentPg(connection)) {
                bindRelationInsert(st, tenantId, harnessId, relation, 1L, metaJson, payloadJson);
                return st.executeUpdate() > 0;
            }
        }
        try (PreparedStatement check = connection.prepareStatement(SQL_REL_EXISTS)) {
            check.setString(1, tenantId);
            check.setString(2, harnessId);
            check.setString(3, relation.getRelationId());
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next()) {
                    return false;
                }
            }
        }
        if (findRelation(connection, tenantId, harnessId, relation.getType(),
                relation.getFromKind(), relation.getFromId(), relation.getToKind(), relation.getToId()) != null) {
            return false;
        }
        try (PreparedStatement st = dialect.prepareInsertRelationH2(connection)) {
            bindRelationInsert(st, tenantId, harnessId, relation, 1L, metaJson, payloadJson);
            return st.executeUpdate() > 0;
        } catch (SQLException error) {
            if (HarnessSqlDialect.isDuplicateKey(error)) {
                return false;
            }
            throw error;
        }
    }

    static void deleteRelation(Connection connection,
                               String tenantId,
                               String harnessId,
                               String relationId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_DELETE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, relationId);
            st.executeUpdate();
        }
    }

    static void deleteAllRelations(Connection connection,
                                   String tenantId,
                                   String harnessId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_DELETE_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.executeUpdate();
        }
    }

    static HarnessEntityRecord getRelationEntity(Connection connection,
                                                 String tenantId,
                                                 String harnessId,
                                                 String relationId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_GET_WITH_VER)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, relationId);
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long version = Math.max(1L, rs.getLong(1));
                String json = rs.getString(2);
                RelationRecord r = decodeStrict(json, RelationRecord.class, harnessId, "RELATION");
                return toRelationEntity(tenantId, harnessId, r, version, json);
            }
        }
    }

    static List<HarnessEntityRecord> listRelationEntities(Connection connection,
                                                          String tenantId,
                                                          String harnessId,
                                                          String scopeKey,
                                                          String statusFilter) throws SQLException {
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String sql = normalizedScope != null ? SQL_REL_LIST_SCOPE_WITH_VER : SQL_REL_LIST_ALL_WITH_VER;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            if (normalizedScope != null) {
                st.setString(3, normalizedScope);
            }
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
                while (rs.next()) {
                    long version = Math.max(1L, rs.getLong(1));
                    String json = rs.getString(2);
                    RelationRecord r = decodeStrict(json, RelationRecord.class, harnessId, "RELATION");
                    String status = r.getType() == null ? null : r.getType().name();
                    if (statusFilter != null && !statusFilter.equals(status)) {
                        continue;
                    }
                    result.add(toRelationEntity(tenantId, harnessId, r, version, json));
                }
                return result;
            }
        }
    }

    static Map<String, Long> selectRelationVersions(Connection connection,
                                                    String tenantId,
                                                    String harnessId) throws SQLException {
        Map<String, Long> versions = new LinkedHashMap<String, Long>();
        try (PreparedStatement st = connection.prepareStatement(SQL_REL_VERSIONS)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    versions.put(rs.getString(1), Long.valueOf(rs.getLong(2)));
                }
            }
        }
        return versions;
    }

    private static HarnessEntityRecord toRelationEntity(String tenantId,
                                                        String harnessId,
                                                        RelationRecord r,
                                                        long version,
                                                        String payloadJson) {
        return HarnessEntityRecord.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .entityType(HarnessEntityIndex.TYPE_RELATION)
                .entityId(r.getRelationId())
                .entityVersion(Math.max(1L, version))
                .scopeKey(r.getScopeKey())
                .status(r.getType() == null ? null : r.getType().name())
                .updatedAtEpochMs(r.getCreatedAtEpochMs())
                .payloadJson(payloadJson != null ? payloadJson : HarnessJson.toJson(r))
                .build();
    }

    private static void bindRelationInsert(PreparedStatement st,
                                           String tenantId,
                                           String harnessId,
                                           RelationRecord relation,
                                           long entityVersion,
                                           String metaJson,
                                           String payloadJson) throws SQLException {
        st.setString(1, tenantId);
        st.setString(2, harnessId);
        st.setString(3, relation.getRelationId());
        setNullableString(st, 4, HarnessSupport.normalizeScope(relation.getScopeKey()));
        st.setString(5, relation.getType().name());
        st.setString(6, relation.getFromKind().name());
        st.setString(7, relation.getFromId());
        st.setString(8, relation.getToKind().name());
        st.setString(9, relation.getToId());
        setNullableString(st, 10, relation.getCreatedBy());
        st.setLong(11, relation.getCreatedAtEpochMs());
        st.setLong(12, Math.max(1L, entityVersion));
        st.setString(13, metaJson);
        st.setString(14, payloadJson);
    }

    // ---- Lease operations ----

    static LeaseRecord getLease(Connection connection,
                                String tenantId,
                                String harnessId,
                                String leaseId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_GET)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, leaseId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readLeaseRow(rs, harnessId) : null;
            }
        }
    }

    static boolean leaseExists(Connection connection,
                               String tenantId,
                               String harnessId,
                               String leaseId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_EXISTS)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, leaseId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next();
            }
        }
    }

    static boolean hasOpenReadyLease(Connection connection,
                                     String tenantId,
                                     String harnessId,
                                     String executionId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_HAS_OPEN_READY_EXEC)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, executionId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next();
            }
        }
    }

    static long selectMaxFencingTokenForExecution(Connection connection,
                                                  String tenantId,
                                                  String harnessId,
                                                  String executionId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_MAX_FENCING_EXEC)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, executionId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static List<LeaseRecord> listAllLeases(Connection connection,
                                           String tenantId,
                                           String harnessId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_LIST_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            return readLeaseList(st, harnessId);
        }
    }

    static List<LeaseRecord> listLeasesByExecution(Connection connection,
                                                   String tenantId,
                                                   String harnessId,
                                                   String executionId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_LIST_EXEC)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, executionId);
            return readLeaseList(st, harnessId);
        }
    }

    static boolean enqueueReadyLease(Connection connection,
                                     HarnessSqlDialect dialect,
                                     String tenantId,
                                     String harnessId,
                                     String executionId,
                                     String taskId,
                                     String scopeKey,
                                     String targetNodeId,
                                     int priority,
                                     List<String> requiredTags) throws SQLException {
        if (hasOpenReadyLease(connection, tenantId, harnessId, executionId)) {
            return false;
        }
        String leaseId = "lease_" + UUID.randomUUID().toString().replace("-", "");
        long now = HarnessSupport.now();
        LeaseRecord slot = LeaseRecord.builder()
                .leaseId(leaseId)
                .executionId(executionId)
                .workerId(null)
                .fencingToken(0L)
                .acquiredAtEpochMs(0L)
                .expiresAtEpochMs(0L)
                .releasedAtEpochMs(0L)
                .build();
        List<String> normalizedTags = normalizeTags(requiredTags);
        String tagsJson = HarnessJson.toJson(normalizedTags);
        String payloadJson = HarnessJson.toJson(slot);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = dialect.prepareUpsertLeasePg(connection)) {
                bindLeaseInsert(st, tenantId, harnessId, slot, taskId, scopeKey, targetNodeId,
                        "READY", priority, tagsJson, 1L, now, payloadJson);
                st.executeUpdate();
            }
            return true;
        }
        try (PreparedStatement st = dialect.prepareInsertLeaseH2(connection)) {
            bindLeaseInsert(st, tenantId, harnessId, slot, taskId, scopeKey, targetNodeId,
                    "READY", priority, tagsJson, 1L, now, payloadJson);
            st.executeUpdate();
        }
        return true;
    }

    /**
     * Atomically claims the highest-priority eligible {@code READY} lease slot from
     * {@code ai4j_harness_leases} using PostgreSQL {@code FOR UPDATE SKIP LOCKED LIMIT 1}
     * (with JSONB capability tag containment) or H2 atomic row-lock CAS.
     *
     * <p>Touches ONLY {@code ai4j_harness_leases} (never {@code ai4j_harness_heads})
     * so concurrent claims cannot deadlock with {@code heads -> entities} writes.</p>
     */
    static ClaimedLeaseSlot claimNextReadyLease(Connection connection,
                                                HarnessSqlDialect dialect,
                                                String tenantId,
                                                String harnessId,
                                                String workerId,
                                                String nodeId,
                                                String scopeKey,
                                                List<String> workerTags,
                                                long leaseDurationMillis,
                                                long nowEpochMs) throws SQLException {
        return claimNextReadyLease(connection, dialect, tenantId, harnessId, workerId, nodeId, null,
                scopeKey, workerTags, leaseDurationMillis, nowEpochMs);
    }

    static ClaimedLeaseSlot claimNextReadyLease(Connection connection,
                                                HarnessSqlDialect dialect,
                                                String tenantId,
                                                String harnessId,
                                                String workerId,
                                                String nodeId,
                                                String explicitActorId,
                                                String scopeKey,
                                                List<String> workerTags,
                                                long leaseDurationMillis,
                                                long nowEpochMs) throws SQLException {
        String normalizedScope = HarnessSupport.normalizeScope(scopeKey);
        String normalizedNode = HarnessSupport.trimToNull(nodeId);
        List<String> normalizedWorkerTags = normalizeTags(workerTags);
        long expiresAt = nowEpochMs + leaseDurationMillis;

        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            String workerTagsJson = HarnessJson.toJson(normalizedWorkerTags);
            String excludedNodeTermsJson = HarnessJson.toJson(
                    ExecutionExclusionMatcher.buildSqlExcludedNodeTerms(normalizedNode, workerId));
            String excludedActorTermsJson = HarnessJson.toJson(
                    ExecutionExclusionMatcher.buildSqlExcludedActorTerms(workerId, explicitActorId));
            try (PreparedStatement st = dialect.prepareClaimNextLeasePg(
                    connection, normalizedScope != null, normalizedNode != null)) {
                int idx = 1;
                st.setString(idx++, tenantId);
                st.setString(idx++, harnessId);
                st.setString(idx++, workerTagsJson);
                st.setString(idx++, excludedNodeTermsJson);
                st.setString(idx++, excludedActorTermsJson);
                st.setString(idx++, excludedActorTermsJson);
                if (normalizedScope != null) {
                    st.setString(idx++, normalizedScope);
                }
                if (normalizedNode != null) {
                    st.setString(idx, normalizedNode);
                }
                try (ResultSet rs = st.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    ClaimedLeaseSlot candidate = readLeaseSlot(rs);
                    return commitClaimedSlot(connection, dialect, tenantId, harnessId,
                            candidate, workerId, normalizedNode, nowEpochMs, expiresAt);
                }
            }
        }

        // H2 fallback: read READY candidates in priority order, match node, tags & review exclusions in Java,
        // and acquire an atomic row-level lock via conditional UPDATE ... WHERE status = 'READY'.
        List<ClaimedLeaseSlot> candidates = new ArrayList<ClaimedLeaseSlot>();
        try (PreparedStatement st = dialect.prepareListReadyLeasesH2(connection, normalizedScope != null)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            if (normalizedScope != null) {
                st.setString(3, normalizedScope);
            }
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    candidates.add(readLeaseSlot(rs));
                }
            }
        }
        Set<String> workerTagSet = new LinkedHashSet<String>(normalizedWorkerTags);
        for (ClaimedLeaseSlot candidate : candidates) {
            if (!matchesNodeAffinity(candidate.getNodeId(), normalizedNode)) {
                continue;
            }
            if (!matchesRequiredTags(candidate.getRequiredTags(), workerTagSet)) {
                continue;
            }
            HarnessEntityRecord execRow = getEntity(connection, tenantId, harnessId,
                    HarnessEntityIndex.TYPE_EXECUTION, candidate.getExecutionId(), false);
            ExecutionRecord execution = execRow == null ? null : execRow.decode(ExecutionRecord.class);
            if (ExecutionExclusionMatcher.isExcluded(execution, normalizedNode, workerId, explicitActorId)) {
                continue;
            }
            ClaimedLeaseSlot claimed = commitClaimedSlot(connection, dialect, tenantId, harnessId,
                    candidate, workerId, normalizedNode, nowEpochMs, expiresAt);
            if (claimed != null) {
                return claimed;
            }
        }
        return null;
    }

    private static ClaimedLeaseSlot commitClaimedSlot(Connection connection,
                                                      HarnessSqlDialect dialect,
                                                      String tenantId,
                                                      String harnessId,
                                                      ClaimedLeaseSlot candidate,
                                                      String workerId,
                                                      String normalizedNode,
                                                      long nowEpochMs,
                                                      long expiresAt) throws SQLException {
        long maxToken = selectMaxFencingTokenForExecution(
                connection, tenantId, harnessId, candidate.getExecutionId());
        long nextToken = Math.max(candidate.getFencingToken(), maxToken) + 1L;
        String effectiveNode = normalizedNode != null ? normalizedNode : candidate.getNodeId();
        LeaseRecord updatedLease = LeaseRecord.builder()
                .leaseId(candidate.getLeaseId())
                .executionId(candidate.getExecutionId())
                .workerId(workerId)
                .fencingToken(nextToken)
                .acquiredAtEpochMs(nowEpochMs)
                .expiresAtEpochMs(expiresAt)
                .releasedAtEpochMs(0L)
                .build();
        String payloadJson = HarnessJson.toJson(updatedLease);
        try (PreparedStatement upd = dialect.prepareClaimLeaseRowCas(connection)) {
            upd.setString(1, workerId);
            setNullableString(upd, 2, effectiveNode);
            upd.setLong(3, nextToken);
            upd.setLong(4, nowEpochMs);
            upd.setLong(5, expiresAt);
            upd.setLong(6, nowEpochMs);
            upd.setString(7, payloadJson);
            upd.setString(8, tenantId);
            upd.setString(9, harnessId);
            upd.setString(10, candidate.getLeaseId());
            if (upd.executeUpdate() != 1) {
                return null;
            }
        }
        return new ClaimedLeaseSlot(
                candidate.getLeaseId(),
                candidate.getExecutionId(),
                candidate.getTaskId(),
                candidate.getScopeKey(),
                workerId,
                effectiveNode,
                candidate.getNodeId(),
                nextToken,
                candidate.getPriority(),
                candidate.getRequiredTags(),
                nowEpochMs,
                expiresAt);
    }

    /**
     * Lightweight heartbeat renewal: executes ONLY a single {@code UPDATE} on
     * {@code ai4j_harness_leases} updating {@code lease_expires_at} and
     * {@code updated_at}. Never writes {@code ai4j_harness_events} or locks
     * {@code ai4j_harness_heads}.
     */
    static int heartbeatLease(Connection connection,
                              String tenantId,
                              String harnessId,
                              String executionId,
                              String leaseId,
                              String workerId,
                              long fencingToken,
                              long newExpiresAtEpochMs,
                              long nowEpochMs) throws SQLException {
        String normalizedExec = HarnessSupport.trimToNull(executionId);
        if (normalizedExec != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_HEARTBEAT_WITH_EXEC)) {
                st.setLong(1, newExpiresAtEpochMs);
                st.setLong(2, nowEpochMs);
                st.setString(3, tenantId);
                st.setString(4, harnessId);
                st.setString(5, leaseId);
                st.setString(6, workerId);
                st.setLong(7, fencingToken);
                st.setString(8, normalizedExec);
                st.setLong(9, nowEpochMs);
                return st.executeUpdate();
            }
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_HEARTBEAT)) {
            st.setLong(1, newExpiresAtEpochMs);
            st.setLong(2, nowEpochMs);
            st.setString(3, tenantId);
            st.setString(4, harnessId);
            st.setString(5, leaseId);
            st.setString(6, workerId);
            st.setLong(7, fencingToken);
            st.setLong(8, nowEpochMs);
            return st.executeUpdate();
        }
    }

    /**
     * Atomically locates and releases expired {@code ACTIVE} leases using
     * {@code FOR UPDATE SKIP LOCKED} on PostgreSQL and CAS guards on both PG &amp; H2.
     */
    static List<ClaimedLeaseSlot> releaseExpiredActiveLeases(Connection connection,
                                                             HarnessSqlDialect dialect,
                                                             String tenantId,
                                                             String harnessId,
                                                             long nowEpochMs,
                                                             int limit) throws SQLException {
        int effectiveLimit = limit <= 0 ? 50 : limit;
        List<ClaimedLeaseSlot> expiredCandidates = new ArrayList<ClaimedLeaseSlot>();
        try (PreparedStatement st = dialect.prepareSelectExpiredActiveLeases(connection)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setLong(3, nowEpochMs);
            st.setInt(4, effectiveLimit);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    expiredCandidates.add(readLeaseSlot(rs));
                }
            }
        }
        List<ClaimedLeaseSlot> released = new ArrayList<ClaimedLeaseSlot>(expiredCandidates.size());
        for (ClaimedLeaseSlot candidate : expiredCandidates) {
            try (PreparedStatement upd = connection.prepareStatement(SQL_LEASE_RELEASE_EXPIRED_CAS)) {
                upd.setLong(1, nowEpochMs);
                upd.setLong(2, nowEpochMs);
                upd.setString(3, tenantId);
                upd.setString(4, harnessId);
                upd.setString(5, candidate.getLeaseId());
                upd.setLong(6, nowEpochMs);
                if (upd.executeUpdate() == 1) {
                    released.add(candidate);
                }
            }
        }
        return released;
    }

    static int releaseReadyLeasesForExecution(Connection connection,
                                              String tenantId,
                                              String harnessId,
                                              String executionId,
                                              long releasedAtEpochMs) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_RELEASE_READY_EXEC)) {
            st.setLong(1, releasedAtEpochMs);
            st.setLong(2, releasedAtEpochMs);
            st.setString(3, tenantId);
            st.setString(4, harnessId);
            st.setString(5, executionId);
            return st.executeUpdate();
        }
    }

    static int releaseReadyLeasesForTask(Connection connection,
                                         String tenantId,
                                         String harnessId,
                                         String taskId,
                                         long releasedAtEpochMs) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_RELEASE_READY_TASK)) {
            st.setLong(1, releasedAtEpochMs);
            st.setLong(2, releasedAtEpochMs);
            st.setString(3, tenantId);
            st.setString(4, harnessId);
            st.setString(5, taskId);
            return st.executeUpdate();
        }
    }

    static int releaseLeaseById(Connection connection,
                                String tenantId,
                                String harnessId,
                                String leaseId,
                                long releasedAtEpochMs) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_RELEASE_BY_ID)) {
            st.setLong(1, releasedAtEpochMs);
            st.setLong(2, releasedAtEpochMs);
            st.setString(3, tenantId);
            st.setString(4, harnessId);
            st.setString(5, leaseId);
            return st.executeUpdate();
        }
    }

    static boolean insertLeaseIfAbsent(Connection connection,
                                       HarnessSqlDialect dialect,
                                       String tenantId,
                                       String harnessId,
                                       LeaseRecord lease,
                                       String taskId,
                                       String scopeKey,
                                       String nodeId,
                                       int priority,
                                       List<String> requiredTags) throws SQLException {
        if (leaseExists(connection, tenantId, harnessId, lease.getLeaseId())) {
            return false;
        }
        upsertLease(connection, dialect, tenantId, harnessId, lease, taskId, scopeKey, nodeId,
                priority, requiredTags, 1L);
        return true;
    }

    static void upsertLease(Connection connection,
                            HarnessSqlDialect dialect,
                            String tenantId,
                            String harnessId,
                            LeaseRecord lease,
                            String taskId,
                            String scopeKey,
                            String nodeId,
                            int priority,
                            List<String> requiredTags) throws SQLException {
        upsertLease(connection, dialect, tenantId, harnessId, lease, taskId, scopeKey, nodeId,
                priority, requiredTags, 1L);
    }

    static void upsertLease(Connection connection,
                            HarnessSqlDialect dialect,
                            String tenantId,
                            String harnessId,
                            LeaseRecord lease,
                            String taskId,
                            String scopeKey,
                            String nodeId,
                            int priority,
                            List<String> requiredTags,
                            long entityVersion) throws SQLException {
        long ver = Math.max(1L, entityVersion);
        String status = lease.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE";
        long updatedAt = Math.max(lease.getAcquiredAtEpochMs(),
                Math.max(lease.getReleasedAtEpochMs(), HarnessSupport.now()));
        String tagsJson = HarnessJson.toJson(requiredTags == null ? Collections.<String>emptyList() : requiredTags);
        String payloadJson = HarnessJson.toJson(lease);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = dialect.prepareUpsertLeasePg(connection)) {
                bindLeaseInsert(st, tenantId, harnessId, lease, taskId, scopeKey, nodeId,
                        status, priority, tagsJson, ver, updatedAt, payloadJson);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = dialect.prepareUpdateLeaseH2(connection)) {
            st.setString(1, lease.getExecutionId());
            setNullableString(st, 2, HarnessSupport.trimToNull(taskId));
            setNullableString(st, 3, HarnessSupport.normalizeScope(scopeKey));
            setNullableString(st, 4, HarnessSupport.trimToNull(lease.getWorkerId()));
            setNullableString(st, 5, HarnessSupport.trimToNull(nodeId));
            st.setString(6, status);
            st.setLong(7, lease.getFencingToken());
            st.setInt(8, priority);
            st.setString(9, tagsJson);
            st.setLong(10, lease.getAcquiredAtEpochMs());
            st.setLong(11, lease.getExpiresAtEpochMs());
            st.setLong(12, lease.getReleasedAtEpochMs());
            st.setLong(13, ver);
            st.setLong(14, updatedAt);
            st.setString(15, payloadJson);
            st.setString(16, tenantId);
            st.setString(17, harnessId);
            st.setString(18, lease.getLeaseId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = dialect.prepareInsertLeaseH2(connection)) {
                bindLeaseInsert(st, tenantId, harnessId, lease, taskId, scopeKey, nodeId,
                        status, priority, tagsJson, ver, updatedAt, payloadJson);
                st.executeUpdate();
            }
        }
    }

    static void deleteLease(Connection connection,
                            String tenantId,
                            String harnessId,
                            String leaseId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_DELETE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, leaseId);
            st.executeUpdate();
        }
    }

    static void deleteAllLeases(Connection connection,
                                String tenantId,
                                String harnessId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_DELETE_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.executeUpdate();
        }
    }

    static HarnessEntityRecord getLeaseEntity(Connection connection,
                                              String tenantId,
                                              String harnessId,
                                              String leaseId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_GET_WITH_VER)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, leaseId);
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long version = Math.max(1L, rs.getLong("entity_version"));
                LeaseRecord r = readLeaseRow(rs, harnessId);
                return toLeaseEntity(tenantId, harnessId, r, version, HarnessJson.toJson(r));
            }
        }
    }

    static List<HarnessEntityRecord> listLeaseEntities(Connection connection,
                                                       String tenantId,
                                                       String harnessId,
                                                       String statusFilter) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_LIST_ALL_WITH_VER)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
                while (rs.next()) {
                    long version = Math.max(1L, rs.getLong("entity_version"));
                    LeaseRecord r = readLeaseRow(rs, harnessId);
                    String status = r.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE";
                    if (statusFilter != null && !statusFilter.equals(status)) {
                        continue;
                    }
                    result.add(toLeaseEntity(tenantId, harnessId, r, version, HarnessJson.toJson(r)));
                }
                return result;
            }
        }
    }

    static Map<String, Long> selectLeaseVersions(Connection connection,
                                                 String tenantId,
                                                 String harnessId) throws SQLException {
        Map<String, Long> versions = new LinkedHashMap<String, Long>();
        try (PreparedStatement st = connection.prepareStatement(SQL_LEASE_VERSIONS)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    versions.put(rs.getString(1), Long.valueOf(rs.getLong(2)));
                }
            }
        }
        return versions;
    }

    private static HarnessEntityRecord toLeaseEntity(String tenantId,
                                                     String harnessId,
                                                     LeaseRecord r,
                                                     long version,
                                                     String payloadJson) {
        return HarnessEntityRecord.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .entityType(HarnessEntityIndex.TYPE_LEASE)
                .entityId(r.getLeaseId())
                .entityVersion(Math.max(1L, version))
                .executionId(r.getExecutionId())
                .status(r.getReleasedAtEpochMs() > 0L ? "RELEASED" : "ACTIVE")
                .updatedAtEpochMs(Math.max(r.getAcquiredAtEpochMs(), r.getReleasedAtEpochMs()))
                .payloadJson(payloadJson != null ? payloadJson : HarnessJson.toJson(r))
                .build();
    }

    private static void bindLeaseInsert(PreparedStatement st,
                                        String tenantId,
                                        String harnessId,
                                        LeaseRecord lease,
                                        String taskId,
                                        String scopeKey,
                                        String nodeId,
                                        String status,
                                        int priority,
                                        String tagsJson,
                                        long entityVersion,
                                        long updatedAt,
                                        String payloadJson) throws SQLException {
        st.setString(1, tenantId);
        st.setString(2, harnessId);
        st.setString(3, lease.getLeaseId());
        st.setString(4, lease.getExecutionId());
        setNullableString(st, 5, HarnessSupport.trimToNull(taskId));
        setNullableString(st, 6, HarnessSupport.normalizeScope(scopeKey));
        setNullableString(st, 7, HarnessSupport.trimToNull(lease.getWorkerId()));
        setNullableString(st, 8, HarnessSupport.trimToNull(nodeId));
        st.setString(9, status);
        st.setLong(10, lease.getFencingToken());
        st.setInt(11, priority);
        st.setString(12, tagsJson);
        st.setLong(13, lease.getAcquiredAtEpochMs());
        st.setLong(14, lease.getExpiresAtEpochMs());
        st.setLong(15, lease.getReleasedAtEpochMs());
        st.setLong(16, Math.max(1L, entityVersion));
        st.setLong(17, updatedAt);
        st.setString(18, payloadJson);
    }

    // ---- Blob operations ----

    static HarnessBlobRecord getBlob(Connection connection,
                                     String tenantId,
                                     String harnessId,
                                     String blobId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_BLOB_GET)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, blobId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readBlobRow(rs) : null;
            }
        }
    }

    static HarnessBlobRecord findBlobBySha256(Connection connection,
                                              String tenantId,
                                              String harnessId,
                                              String sha256) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_BLOB_FIND_SHA)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, sha256);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readBlobRow(rs) : null;
            }
        }
    }

    static List<HarnessBlobRecord> listBlobsByEntity(Connection connection,
                                                     String tenantId,
                                                     String harnessId,
                                                     String entityType,
                                                     String entityId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_BLOB_LIST_ENTITY)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, entityId);
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessBlobRecord> result = new ArrayList<HarnessBlobRecord>();
                while (rs.next()) {
                    result.add(readBlobRow(rs));
                }
                return result;
            }
        }
    }

    static List<HarnessBlobRecord> listAllBlobs(Connection connection,
                                                String tenantId,
                                                String harnessId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_BLOB_LIST_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessBlobRecord> result = new ArrayList<HarnessBlobRecord>();
                while (rs.next()) {
                    result.add(readBlobRow(rs));
                }
                return result;
            }
        }
    }

    static void upsertBlob(Connection connection,
                           HarnessSqlDialect dialect,
                           String tenantId,
                           String harnessId,
                           HarnessBlobRecord blob) throws SQLException {
        String metaJson = HarnessJson.toJson(blob.getMetadata() == null
                ? Collections.<String, Object>emptyMap() : blob.getMetadata());
        long createdAt = blob.getCreatedAtEpochMs() > 0L ? blob.getCreatedAtEpochMs() : HarnessSupport.now();
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = dialect.prepareUpsertBlobPg(connection)) {
                bindBlobInsert(st, tenantId, harnessId, blob, createdAt, metaJson);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = dialect.prepareUpdateBlobH2(connection)) {
            st.setString(1, blob.getSha256());
            st.setString(2, blob.getStorageBackend());
            st.setString(3, blob.getStorageKey());
            setNullableString(st, 4, blob.getContentType());
            st.setLong(5, blob.getSizeBytes());
            setNullableString(st, 6, blob.getEntityType());
            setNullableString(st, 7, blob.getEntityId());
            setNullableString(st, 8, blob.getCreatedBy());
            st.setLong(9, createdAt);
            st.setString(10, metaJson);
            st.setString(11, tenantId);
            st.setString(12, harnessId);
            st.setString(13, blob.getBlobId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = dialect.prepareInsertBlobH2(connection)) {
                bindBlobInsert(st, tenantId, harnessId, blob, createdAt, metaJson);
                st.executeUpdate();
            }
        }
    }

    private static void bindBlobInsert(PreparedStatement st,
                                       String tenantId,
                                       String harnessId,
                                       HarnessBlobRecord blob,
                                       long createdAt,
                                       String metaJson) throws SQLException {
        st.setString(1, tenantId);
        st.setString(2, harnessId);
        st.setString(3, blob.getBlobId());
        st.setString(4, blob.getSha256());
        st.setString(5, blob.getStorageBackend());
        st.setString(6, blob.getStorageKey());
        setNullableString(st, 7, blob.getContentType());
        st.setLong(8, blob.getSizeBytes());
        setNullableString(st, 9, blob.getEntityType());
        setNullableString(st, 10, blob.getEntityId());
        setNullableString(st, 11, blob.getCreatedBy());
        st.setLong(12, createdAt);
        st.setString(13, metaJson);
    }

    // ---- Node operations ----

    static FleetNodeRecord getNode(Connection connection,
                                   String tenantId,
                                   String harnessId,
                                   String nodeId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_NODE_GET)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, nodeId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? decodeStrict(rs.getString(1), FleetNodeRecord.class, harnessId, "FLEET_NODE") : null;
            }
        }
    }

    static boolean insertNodeIfAbsent(Connection connection,
                                      HarnessSqlDialect dialect,
                                      String tenantId,
                                      String harnessId,
                                      FleetNodeRecord node) throws SQLException {
        try (PreparedStatement check = connection.prepareStatement(SQL_NODE_EXISTS)) {
            check.setString(1, tenantId);
            check.setString(2, harnessId);
            check.setString(3, node.getNodeId());
            try (ResultSet rs = check.executeQuery()) {
                if (rs.next()) {
                    return false;
                }
            }
        }
        upsertNode(connection, dialect, tenantId, harnessId, node);
        return true;
    }

    static List<FleetNodeRecord> listNodes(Connection connection,
                                           String tenantId,
                                           String harnessId,
                                           String statusFilter) throws SQLException {
        String status = HarnessSupport.trimToNull(statusFilter);
        if (status != null) {
            try (PreparedStatement st = connection.prepareStatement(SQL_NODE_LIST_STATUS)) {
                st.setString(1, tenantId);
                st.setString(2, harnessId);
                st.setString(3, status);
                return readNodeList(st, harnessId);
            }
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_NODE_LIST_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            return readNodeList(st, harnessId);
        }
    }

    static void upsertNode(Connection connection,
                           HarnessSqlDialect dialect,
                           String tenantId,
                           String harnessId,
                           FleetNodeRecord node) throws SQLException {
        String topology = node.getTopology() == null ? FleetTopology.FLEET_EDGE.name() : node.getTopology().name();
        String status = node.getStatus() == null ? FleetNodeStatus.ACTIVE.name() : node.getStatus().name();
        String tokenHash = node.getCredentialToken() == null
                ? null : HarnessDigests.sha256Hex(node.getCredentialToken());
        String tagsJson = HarnessJson.toJson(node.getTags() == null ? Collections.<String>emptyList() : node.getTags());
        String agentsJson = HarnessJson.toJson(
                node.getAllowedAgents() == null ? Collections.<String>emptyList() : node.getAllowedAgents());
        String scopesJson = HarnessJson.toJson(
                node.getAllowedScopeKeys() == null ? Collections.<String>emptyList() : node.getAllowedScopeKeys());
        long updatedAt = Math.max(node.getJoinedAtEpochMs(),
                Math.max(node.getLastHeartbeatEpochMs(), HarnessSupport.now()));
        String payloadJson = HarnessJson.toJson(node);
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = dialect.prepareUpsertNodePg(connection)) {
                bindNodeInsert(st, tenantId, harnessId, node, topology, status, tokenHash,
                        tagsJson, agentsJson, scopesJson, updatedAt, payloadJson);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = dialect.prepareUpdateNodeH2(connection)) {
            st.setString(1, topology);
            setNullableString(st, 2, node.getDisplayName());
            st.setString(3, status);
            setNullableString(st, 4, tokenHash);
            st.setNull(5, Types.VARCHAR);
            st.setNull(6, Types.BIGINT);
            st.setNull(7, Types.VARCHAR);
            st.setLong(8, node.getWriterEpochAtJoin());
            st.setLong(9, node.getLastSyncSeq());
            st.setInt(10, node.getMaxConcurrentExecutions());
            st.setInt(11, node.getActiveExecutions());
            st.setString(12, tagsJson);
            st.setString(13, agentsJson);
            st.setString(14, scopesJson);
            st.setLong(15, node.getJoinedAtEpochMs());
            st.setLong(16, node.getLastHeartbeatEpochMs());
            st.setLong(17, node.getUnregisteredAtEpochMs());
            setNullableString(st, 18, node.getUnregisterReason());
            st.setLong(19, Math.max(1L, node.getVersion()));
            st.setLong(20, updatedAt);
            st.setString(21, payloadJson);
            st.setString(22, tenantId);
            st.setString(23, harnessId);
            st.setString(24, node.getNodeId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = dialect.prepareInsertNodeH2(connection)) {
                bindNodeInsert(st, tenantId, harnessId, node, topology, status, tokenHash,
                        tagsJson, agentsJson, scopesJson, updatedAt, payloadJson);
                st.executeUpdate();
            }
        }
    }

    static void deleteNode(Connection connection,
                           String tenantId,
                           String harnessId,
                           String nodeId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_NODE_DELETE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, nodeId);
            st.executeUpdate();
        }
    }

    static void deleteAllNodes(Connection connection,
                               String tenantId,
                               String harnessId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_NODE_DELETE_ALL)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.executeUpdate();
        }
    }

    static HarnessEntityRecord getNodeEntity(Connection connection,
                                             String tenantId,
                                             String harnessId,
                                             String nodeId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_NODE_GET_WITH_VER)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, nodeId);
            try (ResultSet rs = st.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long version = Math.max(1L, rs.getLong(1));
                String json = rs.getString(2);
                FleetNodeRecord r = decodeStrict(json, FleetNodeRecord.class, harnessId, "FLEET_NODE");
                return toNodeEntity(tenantId, harnessId, r, version, json);
            }
        }
    }

    static List<HarnessEntityRecord> listNodeEntities(Connection connection,
                                                      String tenantId,
                                                      String harnessId,
                                                      String statusFilter) throws SQLException {
        String status = HarnessSupport.trimToNull(statusFilter);
        String sql = status != null ? SQL_NODE_LIST_STATUS_WITH_VER : SQL_NODE_LIST_ALL_WITH_VER;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            if (status != null) {
                st.setString(3, status);
            }
            try (ResultSet rs = st.executeQuery()) {
                List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
                while (rs.next()) {
                    long version = Math.max(1L, rs.getLong(1));
                    String json = rs.getString(2);
                    FleetNodeRecord r = decodeStrict(json, FleetNodeRecord.class, harnessId, "FLEET_NODE");
                    result.add(toNodeEntity(tenantId, harnessId, r, version, json));
                }
                return result;
            }
        }
    }

    static Map<String, Long> selectNodeVersions(Connection connection,
                                                String tenantId,
                                                String harnessId) throws SQLException {
        Map<String, Long> versions = new LinkedHashMap<String, Long>();
        try (PreparedStatement st = connection.prepareStatement(SQL_NODE_VERSIONS)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            try (ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    versions.put(rs.getString(1), Long.valueOf(rs.getLong(2)));
                }
            }
        }
        return versions;
    }

    private static HarnessEntityRecord toNodeEntity(String tenantId,
                                                    String harnessId,
                                                    FleetNodeRecord r,
                                                    long version,
                                                    String payloadJson) {
        return HarnessEntityRecord.builder()
                .tenantId(tenantId)
                .harnessId(harnessId)
                .entityType(HarnessEntityIndex.TYPE_FLEET_NODE)
                .entityId(r.getNodeId())
                .entityVersion(Math.max(Math.max(1L, r.getVersion()), version))
                .status(r.getStatus() == null ? null : r.getStatus().name())
                .updatedAtEpochMs(Math.max(r.getJoinedAtEpochMs(), r.getLastHeartbeatEpochMs()))
                .payloadJson(payloadJson != null ? payloadJson : HarnessJson.toJson(r))
                .build();
    }

    private static void bindNodeInsert(PreparedStatement st,
                                       String tenantId,
                                       String harnessId,
                                       FleetNodeRecord node,
                                       String topology,
                                       String status,
                                       String tokenHash,
                                       String tagsJson,
                                       String agentsJson,
                                       String scopesJson,
                                       long updatedAt,
                                       String payloadJson) throws SQLException {
        st.setString(1, tenantId);
        st.setString(2, harnessId);
        st.setString(3, node.getNodeId());
        st.setString(4, topology);
        setNullableString(st, 5, node.getDisplayName());
        st.setString(6, status);
        setNullableString(st, 7, tokenHash);
        st.setNull(8, Types.VARCHAR);
        st.setNull(9, Types.BIGINT);
        st.setNull(10, Types.VARCHAR);
        st.setLong(11, node.getWriterEpochAtJoin());
        st.setLong(12, node.getLastSyncSeq());
        st.setInt(13, node.getMaxConcurrentExecutions());
        st.setInt(14, node.getActiveExecutions());
        st.setString(15, tagsJson);
        st.setString(16, agentsJson);
        st.setString(17, scopesJson);
        st.setLong(18, node.getJoinedAtEpochMs());
        st.setLong(19, node.getLastHeartbeatEpochMs());
        st.setLong(20, node.getUnregisteredAtEpochMs());
        setNullableString(st, 21, node.getUnregisterReason());
        st.setLong(22, Math.max(1L, node.getVersion()));
        st.setLong(23, updatedAt);
        st.setString(24, payloadJson);
    }

    // ---- Row decoders ----

    private static List<HarnessEntityRecord> readEntityList(PreparedStatement st) throws SQLException {
        try (ResultSet rs = st.executeQuery()) {
            List<HarnessEntityRecord> result = new ArrayList<HarnessEntityRecord>();
            while (rs.next()) {
                result.add(readEntityRow(rs));
            }
            return result;
        }
    }

    private static HarnessEntityRecord readEntityRow(ResultSet rs) throws SQLException {
        return HarnessEntityRecord.builder()
                .tenantId(rs.getString("tenant_id"))
                .harnessId(rs.getString("harness_id"))
                .entityType(rs.getString("entity_type"))
                .entityId(rs.getString("entity_id"))
                .entityVersion(rs.getLong("entity_version"))
                .scopeKey(rs.getString("scope_key"))
                .taskId(rs.getString("task_id"))
                .executionId(rs.getString("execution_id"))
                .refId(rs.getString("ref_id"))
                .status(rs.getString("status"))
                .updatedAtEpochMs(rs.getLong("updated_at"))
                .payloadJson(rs.getString("payload_json"))
                .build();
    }

    private static HarnessEventRecord readEventRow(ResultSet rs) throws SQLException {
        long rawExpected = rs.getLong("expected_version");
        Long expectedVersion = rs.wasNull() ? null : Long.valueOf(rawExpected);
        return HarnessEventRecord.builder()
                .harnessId(rs.getString("harness_id"))
                .seq(rs.getLong("seq"))
                .eventId(rs.getString("event_id"))
                .entityType(rs.getString("entity_type"))
                .entityId(rs.getString("entity_id"))
                .eventType(rs.getString("event_type"))
                .expectedVersion(expectedVersion)
                .entityVersion(rs.getLong("entity_version"))
                .writerEpoch(rs.getLong("writer_epoch"))
                .actor(rs.getString("actor"))
                .idempotencyKey(rs.getString("idempotency_key"))
                .timestampEpochMs(rs.getLong("timestamp_epoch_ms"))
                .payloadJson(rs.getString("payload_json"))
                .build();
    }

    private static List<RelationRecord> readRelationList(PreparedStatement st, String harnessId) throws SQLException {
        try (ResultSet rs = st.executeQuery()) {
            List<RelationRecord> result = new ArrayList<RelationRecord>();
            while (rs.next()) {
                result.add(decodeStrict(rs.getString(1), RelationRecord.class, harnessId, "RELATION"));
            }
            return result;
        }
    }

    private static List<LeaseRecord> readLeaseList(PreparedStatement st, String harnessId) throws SQLException {
        try (ResultSet rs = st.executeQuery()) {
            List<LeaseRecord> result = new ArrayList<LeaseRecord>();
            while (rs.next()) {
                result.add(readLeaseRow(rs, harnessId));
            }
            return result;
        }
    }

    private static LeaseRecord readLeaseRow(ResultSet rs, String harnessId) throws SQLException {
        LeaseRecord decoded = decodeStrict(rs.getString("payload_json"), LeaseRecord.class, harnessId, "LEASE");
        decoded.setLeaseId(rs.getString("lease_id"));
        decoded.setExecutionId(rs.getString("execution_id"));
        decoded.setWorkerId(rs.getString("worker_id"));
        decoded.setFencingToken(rs.getLong("fencing_token"));
        decoded.setAcquiredAtEpochMs(rs.getLong("acquired_at"));
        decoded.setExpiresAtEpochMs(rs.getLong("lease_expires_at"));
        decoded.setReleasedAtEpochMs(rs.getLong("released_at"));
        return decoded;
    }

    private static ClaimedLeaseSlot readLeaseSlot(ResultSet rs) throws SQLException {
        List<String> tags = parseTagList(rs.getString("required_tags_json"));
        return new ClaimedLeaseSlot(
                rs.getString("lease_id"),
                rs.getString("execution_id"),
                rs.getString("task_id"),
                rs.getString("scope_key"),
                rs.getString("worker_id"),
                rs.getString("node_id"),
                rs.getLong("fencing_token"),
                rs.getInt("priority"),
                tags,
                rs.getLong("acquired_at"),
                rs.getLong("lease_expires_at"));
    }

    private static List<String> normalizeTags(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> unique = new LinkedHashSet<String>();
        for (String tag : raw) {
            String trimmed = HarnessSupport.trimToNull(tag);
            if (trimmed != null) {
                unique.add(trimmed);
            }
        }
        return new ArrayList<String>(unique);
    }

    private static List<String> parseTagList(String json) {
        if (json == null || json.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            List<?> raw = HarnessJson.fromJson(json, List.class);
            if (raw == null || raw.isEmpty()) {
                return Collections.emptyList();
            }
            List<String> result = new ArrayList<String>(raw.size());
            for (Object item : raw) {
                if (item != null) {
                    String trimmed = HarnessSupport.trimToNull(String.valueOf(item));
                    if (trimmed != null) {
                        result.add(trimmed);
                    }
                }
            }
            return result;
        } catch (RuntimeException ignored) {
            return Collections.emptyList();
        }
    }

    private static boolean matchesNodeAffinity(String requiredNodeId, String workerNodeId) {
        String req = HarnessSupport.trimToNull(requiredNodeId);
        if (req == null) {
            return true;
        }
        String actual = HarnessSupport.trimToNull(workerNodeId);
        return req.equals(actual);
    }

    private static boolean matchesRequiredTags(List<String> requiredTags, Set<String> workerTags) {
        if (requiredTags == null || requiredTags.isEmpty()) {
            return true;
        }
        if (workerTags == null || workerTags.isEmpty()) {
            return false;
        }
        for (String tag : requiredTags) {
            if (tag != null && !workerTags.contains(tag)) {
                return false;
            }
        }
        return true;
    }

    private static List<FleetNodeRecord> readNodeList(PreparedStatement st, String harnessId) throws SQLException {
        try (ResultSet rs = st.executeQuery()) {
            List<FleetNodeRecord> result = new ArrayList<FleetNodeRecord>();
            while (rs.next()) {
                result.add(decodeStrict(rs.getString(1), FleetNodeRecord.class, harnessId, "FLEET_NODE"));
            }
            return result;
        }
    }

    private static HarnessBlobRecord readBlobRow(ResultSet rs) throws SQLException {
        String metaJson = rs.getString("metadata_json");
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (metaJson != null && !metaJson.trim().isEmpty()) {
            Map<String, Object> parsed = HarnessJson.parseMap(metaJson);
            if (parsed != null) {
                metadata.putAll(parsed);
            }
        }
        return HarnessBlobRecord.builder()
                .tenantId(rs.getString("tenant_id"))
                .harnessId(rs.getString("harness_id"))
                .blobId(rs.getString("blob_id"))
                .sha256(rs.getString("sha256"))
                .storageBackend(rs.getString("storage_backend"))
                .storageKey(rs.getString("storage_key"))
                .contentType(rs.getString("content_type"))
                .sizeBytes(rs.getLong("size_bytes"))
                .entityType(rs.getString("entity_type"))
                .entityId(rs.getString("entity_id"))
                .createdBy(rs.getString("created_by"))
                .createdAtEpochMs(rs.getLong("created_at"))
                .metadata(metadata)
                .build();
    }

    private static <T> T decodeStrict(String json, Class<T> type, String harnessId, String label) {
        if (json == null || json.trim().isEmpty()) {
            throw new HarnessStoreException("cannot decode JDBC Harness state for " + harnessId
                    + ": empty " + label + " payload");
        }
        try {
            T decoded = HarnessJson.fromJson(json, type);
            if (decoded == null) {
                throw new IllegalArgumentException(label + " decoded to null");
            }
            return decoded;
        } catch (RuntimeException error) {
            throw new HarnessStoreException("cannot decode JDBC Harness state for " + harnessId
                    + ": corrupt " + label + " payload", error);
        }
    }

    private static String safeJsonObject(String json) {
        return json == null || json.trim().isEmpty() ? "{}" : json;
    }

    private static void setNullableString(PreparedStatement st, int index, String value) throws SQLException {
        if (value == null) {
            st.setNull(index, Types.VARCHAR);
        } else {
            st.setString(index, value);
        }
    }

    static final class HeadRow {
        final int schemaVersion;
        final long stateVersion;
        final long headSeq;
        final long writerEpoch;
        final String holderNodeId;
        final long epochAcquiredAt;
        final Long legacyMigratedAt;
        final long updatedAt;

        HeadRow(int schemaVersion,
                long stateVersion,
                long headSeq,
                long writerEpoch,
                String holderNodeId,
                long epochAcquiredAt,
                Long legacyMigratedAt,
                long updatedAt) {
            this.schemaVersion = schemaVersion;
            this.stateVersion = stateVersion;
            this.headSeq = headSeq;
            this.writerEpoch = writerEpoch;
            this.holderNodeId = holderNodeId;
            this.epochAcquiredAt = epochAcquiredAt;
            this.legacyMigratedAt = legacyMigratedAt;
            this.updatedAt = updatedAt;
        }
    }
}
