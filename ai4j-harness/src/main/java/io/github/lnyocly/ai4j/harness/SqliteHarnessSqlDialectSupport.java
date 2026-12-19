package io.github.lnyocly.ai4j.harness;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Locale;

/**
 * Compile-time constant SQLite SQL templates and error classification helpers
 * wired into {@link HarnessSqlDialect} so {@link JdbcHarnessStore} supports
 * SQLite, H2, and PostgreSQL seamlessly without growing monolith dialect files.
 *
 * <p>SQLite 3.24+ natively supports {@code ON CONFLICT (...) DO UPDATE SET ...},
 * {@code ON CONFLICT (...) DO NOTHING}, partial unique indexes
 * ({@code WHERE idempotency_key IS NOT NULL}), {@code BLOB} binary columns, and
 * {@code BIGINT} epoch-millisecond timestamps, while disallowing PostgreSQL
 * {@code CAST(? AS jsonb)} and {@code SELECT ... FOR UPDATE} syntax.</p>
 */
public final class SqliteHarnessSqlDialectSupport {

    static final String SQLITE_CORE_TABLE_COUNT =
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' "
                    + "AND LOWER(name) IN ('ai4j_harness_heads','ai4j_harness_events','ai4j_harness_entities',"
                    + "'ai4j_harness_leases','ai4j_harness_relations','ai4j_harness_blobs','ai4j_harness_nodes')";

    static final String SQLITE_TABLE_EXISTS_STATE =
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND LOWER(name) = 'ai4j_harness_state'";

    static final String SQLITE_TABLE_EXISTS_EPOCH =
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND LOWER(name) = 'ai4j_harness_writer_epoch'";

    public static final String SQLITE_TABLE_EXISTS_ARCHIVE =
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND LOWER(name) = 'ai4j_harness_archive_index'";

    public static final String SQLITE_LIST_TABLES =
            "SELECT LOWER(name) FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'";

    private static final String SQLITE_INSERT_HEAD_IF_ABSENT =
            "INSERT INTO ai4j_harness_heads "
                    + "(tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                    + "holder_node_id, epoch_acquired_at, legacy_migrated_at, updated_at) "
                    + "VALUES (?, ?, 2, 0, 0, 0, NULL, 0, NULL, 0) "
                    + "ON CONFLICT (tenant_id, harness_id) DO NOTHING";

    private static final String SQLITE_INSERT_EVENT =
            "INSERT INTO ai4j_harness_events "
                    + "(tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json, schema_version) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQLITE_INSERT_EVENT_IF_ABSENT =
            SQLITE_INSERT_EVENT + " ON CONFLICT (tenant_id, harness_id, seq) DO NOTHING";

    private static final String SQLITE_INSERT_ENTITY =
            "INSERT INTO ai4j_harness_entities "
                    + "(tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                    + "task_id, execution_id, ref_id, status, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQLITE_INSERT_ENTITY_IF_ABSENT =
            SQLITE_INSERT_ENTITY
                    + " ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO NOTHING";

    private static final String SQLITE_UPSERT_ENTITY =
            SQLITE_INSERT_ENTITY
                    + " ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO UPDATE SET "
                    + "entity_version = excluded.entity_version, "
                    + "scope_key = excluded.scope_key, "
                    + "task_id = excluded.task_id, "
                    + "execution_id = excluded.execution_id, "
                    + "ref_id = excluded.ref_id, "
                    + "status = excluded.status, "
                    + "updated_at = excluded.updated_at, "
                    + "payload_json = excluded.payload_json";

    private static final String SQLITE_UPSERT_LEASE =
            "INSERT INTO ai4j_harness_leases "
                    + "(tenant_id, harness_id, lease_id, execution_id, task_id, scope_key, worker_id, node_id, "
                    + "status, fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                    + "released_at, entity_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, lease_id) DO UPDATE SET "
                    + "execution_id = excluded.execution_id, "
                    + "task_id = excluded.task_id, "
                    + "scope_key = excluded.scope_key, "
                    + "worker_id = excluded.worker_id, "
                    + "node_id = excluded.node_id, "
                    + "status = excluded.status, "
                    + "fencing_token = excluded.fencing_token, "
                    + "priority = excluded.priority, "
                    + "required_tags_json = excluded.required_tags_json, "
                    + "acquired_at = excluded.acquired_at, "
                    + "lease_expires_at = excluded.lease_expires_at, "
                    + "released_at = excluded.released_at, "
                    + "entity_version = excluded.entity_version, "
                    + "updated_at = excluded.updated_at, "
                    + "payload_json = excluded.payload_json";

    private static final String SQLITE_UPSERT_RELATION =
            "INSERT INTO ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, relation_id) DO UPDATE SET "
                    + "scope_key = excluded.scope_key, "
                    + "relation_type = excluded.relation_type, "
                    + "from_kind = excluded.from_kind, "
                    + "from_id = excluded.from_id, "
                    + "to_kind = excluded.to_kind, "
                    + "to_id = excluded.to_id, "
                    + "created_by = excluded.created_by, "
                    + "created_at = excluded.created_at, "
                    + "entity_version = excluded.entity_version, "
                    + "metadata_json = excluded.metadata_json, "
                    + "payload_json = excluded.payload_json";

    private static final String SQLITE_INSERT_RELATION_IF_ABSENT =
            "INSERT INTO ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT DO NOTHING";

    private static final String SQLITE_UPSERT_BLOB =
            "INSERT INTO ai4j_harness_blobs "
                    + "(tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                    + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, blob_id) DO UPDATE SET "
                    + "sha256 = excluded.sha256, "
                    + "storage_backend = excluded.storage_backend, "
                    + "storage_key = excluded.storage_key, "
                    + "content_type = excluded.content_type, "
                    + "size_bytes = excluded.size_bytes, "
                    + "entity_type = excluded.entity_type, "
                    + "entity_id = excluded.entity_id, "
                    + "created_by = excluded.created_by, "
                    + "created_at = excluded.created_at, "
                    + "metadata_json = excluded.metadata_json";

    private static final String SQLITE_UPSERT_NODE =
            "INSERT INTO ai4j_harness_nodes "
                    + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, node_id) DO UPDATE SET "
                    + "topology = excluded.topology, "
                    + "display_name = excluded.display_name, "
                    + "status = excluded.status, "
                    + "credential_token_hash = excluded.credential_token_hash, "
                    + "invite_code_hash = excluded.invite_code_hash, "
                    + "invite_expires_at = excluded.invite_expires_at, "
                    + "protocol_version = excluded.protocol_version, "
                    + "writer_epoch_at_join = excluded.writer_epoch_at_join, "
                    + "last_sync_seq = excluded.last_sync_seq, "
                    + "max_concurrent_executions = excluded.max_concurrent_executions, "
                    + "active_executions = excluded.active_executions, "
                    + "tags_json = excluded.tags_json, "
                    + "allowed_agents_json = excluded.allowed_agents_json, "
                    + "allowed_scopes_json = excluded.allowed_scopes_json, "
                    + "joined_at = excluded.joined_at, "
                    + "last_heartbeat_at = excluded.last_heartbeat_at, "
                    + "unregistered_at = excluded.unregistered_at, "
                    + "unregister_reason = excluded.unregister_reason, "
                    + "node_version = excluded.node_version, "
                    + "updated_at = excluded.updated_at, "
                    + "payload_json = excluded.payload_json";

    private static final int SQLITE_BUSY = 5;
    private static final int SQLITE_LOCKED = 6;
    private static final int SQLITE_CONSTRAINT = 19;

    private SqliteHarnessSqlDialectSupport() {
    }

    /** Returns the dialect-appropriate binary blob column type ({@code BYTEA} / {@code VARBINARY} / {@code BLOB}). */
    public static String binaryColumnType(HarnessSqlDialect dialect) {
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            return "BYTEA";
        }
        if (dialect == HarnessSqlDialect.SQLITE) {
            return "BLOB";
        }
        return "VARBINARY";
    }

    /** Returns the dialect-appropriate JSON column type ({@code JSONB} on PG, {@code TEXT} on H2/SQLite). */
    public static String jsonColumnType(HarnessSqlDialect dialect) {
        return dialect == HarnessSqlDialect.POSTGRESQL ? "JSONB" : "TEXT";
    }

    /** Returns the dialect-appropriate epoch-millisecond timestamp column type. */
    public static String timestampColumnType(HarnessSqlDialect dialect) {
        return "BIGINT";
    }

    static PreparedStatement prepareInsertHeadIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_INSERT_HEAD_IF_ABSENT);
    }

    static PreparedStatement prepareInsertEventIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_INSERT_EVENT_IF_ABSENT);
    }

    static PreparedStatement prepareInsertEntityIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_INSERT_ENTITY_IF_ABSENT);
    }

    static PreparedStatement prepareUpsertEntity(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_UPSERT_ENTITY);
    }

    static PreparedStatement prepareUpsertLease(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_UPSERT_LEASE);
    }

    static PreparedStatement prepareUpsertRelation(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_UPSERT_RELATION);
    }

    static PreparedStatement prepareInsertRelationIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_INSERT_RELATION_IF_ABSENT);
    }

    static PreparedStatement prepareUpsertBlob(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_UPSERT_BLOB);
    }

    static PreparedStatement prepareUpsertNode(Connection connection) throws SQLException {
        return connection.prepareStatement(SQLITE_UPSERT_NODE);
    }

    static boolean isSqliteDuplicateKey(SQLException error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException) {
                int code = ((SQLException) current).getErrorCode();
                if (code == SQLITE_CONSTRAINT || (code & 0xFF) == SQLITE_CONSTRAINT) {
                    return true;
                }
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("sqlite_constraint_unique")
                        || lower.contains("sqlite_constraint_primarykey")
                        || lower.contains("unique constraint failed")
                        || lower.contains("primary key constraint failed")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    static boolean isSqliteRetryableLockError(SQLException error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException) {
                int code = ((SQLException) current).getErrorCode();
                int primary = code & 0xFF;
                if (primary == SQLITE_BUSY || primary == SQLITE_LOCKED) {
                    return true;
                }
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("sqlite_busy")
                        || lower.contains("sqlite_locked")
                        || lower.contains("database is locked")
                        || lower.contains("database table is locked")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}
