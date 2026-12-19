package io.github.lnyocly.ai4j.harness.hub;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Compile-time constant SQL statements for migrating all 13 Harness JDBC tables
 * from H2 single-file storage to PostgreSQL 15+ ({@code FORCE ROW LEVEL SECURITY}).
 *
 * <p>Zero dynamic SQL construction: every query is a compile-time constant string
 * to satisfy SpotBugs static analysis with zero suppressions.</p>
 */
final class H2ToPostgresMigrationSql {

    static final String H2_LIST_TABLES_SQL =
            "SELECT LOWER(TABLE_NAME) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = SCHEMA()";

    static final String SQLITE_LIST_TABLES_SQL =
            "SELECT LOWER(name) FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'";

    static final String PG_SET_TENANT_SQL =
            "SELECT set_config('app.tenant_id', ?, true)";

    enum ColumnType {
        STRING,
        INT,
        LONG,
        JSON
    }

    static final class TableSpec {
        final String tableName;
        final boolean directoryTable;
        final String selectTenantsSql;
        final String selectRowsByTenantSql;
        final String countRowsByTenantSql;
        final String pgUpsertSql;
        final ColumnType[] columnTypes;

        TableSpec(String tableName,
                  boolean directoryTable,
                  String selectTenantsSql,
                  String selectRowsByTenantSql,
                  String countRowsByTenantSql,
                  String pgUpsertSql,
                  ColumnType... columnTypes) {
            this.tableName = tableName;
            this.directoryTable = directoryTable;
            this.selectTenantsSql = selectTenantsSql;
            this.selectRowsByTenantSql = selectRowsByTenantSql;
            this.countRowsByTenantSql = countRowsByTenantSql;
            this.pgUpsertSql = pgUpsertSql;
            this.columnTypes = columnTypes;
        }
    }

    private static final TableSpec SPEC_HEADS = new TableSpec(
            "ai4j_harness_heads",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_heads ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                    + "holder_node_id, epoch_acquired_at, legacy_migrated_at, updated_at "
                    + "FROM ai4j_harness_heads WHERE tenant_id = ? ORDER BY harness_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_heads WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_heads "
                    + "(tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                    + "holder_node_id, epoch_acquired_at, legacy_migrated_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id) DO UPDATE SET "
                    + "schema_version = EXCLUDED.schema_version, state_version = EXCLUDED.state_version, "
                    + "head_seq = EXCLUDED.head_seq, writer_epoch = EXCLUDED.writer_epoch, "
                    + "holder_node_id = EXCLUDED.holder_node_id, epoch_acquired_at = EXCLUDED.epoch_acquired_at, "
                    + "legacy_migrated_at = EXCLUDED.legacy_migrated_at, updated_at = EXCLUDED.updated_at",
            ColumnType.STRING, ColumnType.STRING, ColumnType.INT, ColumnType.LONG, ColumnType.LONG,
            ColumnType.LONG, ColumnType.STRING, ColumnType.LONG, ColumnType.LONG, ColumnType.LONG
    );

    private static final TableSpec SPEC_EVENTS = new TableSpec(
            "ai4j_harness_events",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_events ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json, schema_version "
                    + "FROM ai4j_harness_events WHERE tenant_id = ? ORDER BY harness_id ASC, seq ASC",
            "SELECT COUNT(*) FROM ai4j_harness_events WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_events "
                    + "(tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json, schema_version) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?) "
                    + "ON CONFLICT (tenant_id, harness_id, seq) DO UPDATE SET "
                    + "event_id = EXCLUDED.event_id, entity_type = EXCLUDED.entity_type, "
                    + "entity_id = EXCLUDED.entity_id, event_type = EXCLUDED.event_type, "
                    + "expected_version = EXCLUDED.expected_version, entity_version = EXCLUDED.entity_version, "
                    + "writer_epoch = EXCLUDED.writer_epoch, actor = EXCLUDED.actor, "
                    + "idempotency_key = EXCLUDED.idempotency_key, timestamp_epoch_ms = EXCLUDED.timestamp_epoch_ms, "
                    + "payload_json = EXCLUDED.payload_json, schema_version = EXCLUDED.schema_version",
            ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.LONG, ColumnType.LONG,
            ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.JSON, ColumnType.INT
    );

    private static final TableSpec SPEC_ENTITIES = new TableSpec(
            "ai4j_harness_entities",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_entities ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                    + "task_id, execution_id, ref_id, status, updated_at, payload_json "
                    + "FROM ai4j_harness_entities WHERE tenant_id = ? ORDER BY harness_id ASC, entity_type ASC, entity_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_entities WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_entities "
                    + "(tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                    + "task_id, execution_id, ref_id, status, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO UPDATE SET "
                    + "entity_version = EXCLUDED.entity_version, scope_key = EXCLUDED.scope_key, "
                    + "task_id = EXCLUDED.task_id, execution_id = EXCLUDED.execution_id, "
                    + "ref_id = EXCLUDED.ref_id, status = EXCLUDED.status, "
                    + "updated_at = EXCLUDED.updated_at, payload_json = EXCLUDED.payload_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.LONG,
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.LONG, ColumnType.JSON
    );

    private static final TableSpec SPEC_LEASES = new TableSpec(
            "ai4j_harness_leases",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_leases ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, lease_id, execution_id, task_id, scope_key, worker_id, node_id, "
                    + "status, fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                    + "released_at, entity_version, updated_at, payload_json "
                    + "FROM ai4j_harness_leases WHERE tenant_id = ? ORDER BY harness_id ASC, lease_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_leases WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_leases "
                    + "(tenant_id, harness_id, lease_id, execution_id, task_id, scope_key, worker_id, node_id, "
                    + "status, fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                    + "released_at, entity_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, lease_id) DO UPDATE SET "
                    + "execution_id = EXCLUDED.execution_id, task_id = EXCLUDED.task_id, "
                    + "scope_key = EXCLUDED.scope_key, worker_id = EXCLUDED.worker_id, node_id = EXCLUDED.node_id, "
                    + "status = EXCLUDED.status, fencing_token = EXCLUDED.fencing_token, priority = EXCLUDED.priority, "
                    + "required_tags_json = EXCLUDED.required_tags_json, acquired_at = EXCLUDED.acquired_at, "
                    + "lease_expires_at = EXCLUDED.lease_expires_at, released_at = EXCLUDED.released_at, "
                    + "entity_version = EXCLUDED.entity_version, updated_at = EXCLUDED.updated_at, "
                    + "payload_json = EXCLUDED.payload_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.LONG,
            ColumnType.INT, ColumnType.JSON, ColumnType.LONG, ColumnType.LONG, ColumnType.LONG,
            ColumnType.LONG, ColumnType.LONG, ColumnType.JSON
    );

    private static final TableSpec SPEC_RELATIONS = new TableSpec(
            "ai4j_harness_relations",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_relations ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json "
                    + "FROM ai4j_harness_relations WHERE tenant_id = ? ORDER BY harness_id ASC, relation_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_relations WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, relation_id) DO UPDATE SET "
                    + "scope_key = EXCLUDED.scope_key, relation_type = EXCLUDED.relation_type, "
                    + "from_kind = EXCLUDED.from_kind, from_id = EXCLUDED.from_id, "
                    + "to_kind = EXCLUDED.to_kind, to_id = EXCLUDED.to_id, created_by = EXCLUDED.created_by, "
                    + "created_at = EXCLUDED.created_at, entity_version = EXCLUDED.entity_version, "
                    + "metadata_json = EXCLUDED.metadata_json, payload_json = EXCLUDED.payload_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.LONG, ColumnType.LONG, ColumnType.JSON, ColumnType.JSON
    );

    private static final TableSpec SPEC_BLOBS = new TableSpec(
            "ai4j_harness_blobs",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_blobs ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                    + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json "
                    + "FROM ai4j_harness_blobs WHERE tenant_id = ? ORDER BY harness_id ASC, blob_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_blobs WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_blobs "
                    + "(tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                    + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, blob_id) DO UPDATE SET "
                    + "sha256 = EXCLUDED.sha256, storage_backend = EXCLUDED.storage_backend, "
                    + "storage_key = EXCLUDED.storage_key, content_type = EXCLUDED.content_type, "
                    + "size_bytes = EXCLUDED.size_bytes, entity_type = EXCLUDED.entity_type, "
                    + "entity_id = EXCLUDED.entity_id, created_by = EXCLUDED.created_by, "
                    + "created_at = EXCLUDED.created_at, metadata_json = EXCLUDED.metadata_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.LONG, ColumnType.JSON
    );

    private static final TableSpec SPEC_NODES = new TableSpec(
            "ai4j_harness_nodes",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_nodes ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json "
                    + "FROM ai4j_harness_nodes WHERE tenant_id = ? ORDER BY harness_id ASC, node_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_nodes WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_nodes "
                    + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), "
                    + "CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, node_id) DO UPDATE SET "
                    + "topology = EXCLUDED.topology, display_name = EXCLUDED.display_name, status = EXCLUDED.status, "
                    + "credential_token_hash = EXCLUDED.credential_token_hash, "
                    + "invite_code_hash = EXCLUDED.invite_code_hash, invite_expires_at = EXCLUDED.invite_expires_at, "
                    + "protocol_version = EXCLUDED.protocol_version, "
                    + "writer_epoch_at_join = EXCLUDED.writer_epoch_at_join, last_sync_seq = EXCLUDED.last_sync_seq, "
                    + "max_concurrent_executions = EXCLUDED.max_concurrent_executions, "
                    + "active_executions = EXCLUDED.active_executions, tags_json = EXCLUDED.tags_json, "
                    + "allowed_agents_json = EXCLUDED.allowed_agents_json, "
                    + "allowed_scopes_json = EXCLUDED.allowed_scopes_json, joined_at = EXCLUDED.joined_at, "
                    + "last_heartbeat_at = EXCLUDED.last_heartbeat_at, unregistered_at = EXCLUDED.unregistered_at, "
                    + "unregister_reason = EXCLUDED.unregister_reason, node_version = EXCLUDED.node_version, "
                    + "updated_at = EXCLUDED.updated_at, payload_json = EXCLUDED.payload_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.STRING,
            ColumnType.LONG, ColumnType.LONG, ColumnType.INT, ColumnType.INT, ColumnType.JSON,
            ColumnType.JSON, ColumnType.JSON, ColumnType.LONG, ColumnType.LONG, ColumnType.LONG,
            ColumnType.STRING, ColumnType.LONG, ColumnType.LONG, ColumnType.JSON
    );

    private static final TableSpec SPEC_WATERMARKS = new TableSpec(
            "ai4j_harness_watermarks",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_watermarks ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, pipeline_name, last_event_seq, last_archived_before_ms, "
                    + "last_run_at, metadata_json "
                    + "FROM ai4j_harness_watermarks WHERE tenant_id = ? ORDER BY harness_id ASC, pipeline_name ASC",
            "SELECT COUNT(*) FROM ai4j_harness_watermarks WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_watermarks "
                    + "(tenant_id, harness_id, pipeline_name, last_event_seq, last_archived_before_ms, "
                    + "last_run_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, pipeline_name) DO UPDATE SET "
                    + "last_event_seq = EXCLUDED.last_event_seq, "
                    + "last_archived_before_ms = EXCLUDED.last_archived_before_ms, "
                    + "last_run_at = EXCLUDED.last_run_at, metadata_json = EXCLUDED.metadata_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.LONG,
            ColumnType.LONG, ColumnType.JSON
    );

    private static final TableSpec SPEC_ARCHIVE_INDEX = new TableSpec(
            "ai4j_harness_archive_index",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_archive_index ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, entity_type, entity_id, archive_state, manifest_sha256, "
                    + "bundle_sha256, archived_at, purged_at "
                    + "FROM ai4j_harness_archive_index WHERE tenant_id = ? ORDER BY harness_id ASC, entity_type ASC, entity_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_archive_index WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_archive_index "
                    + "(tenant_id, harness_id, entity_type, entity_id, archive_state, manifest_sha256, "
                    + "bundle_sha256, archived_at, purged_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO UPDATE SET "
                    + "archive_state = EXCLUDED.archive_state, manifest_sha256 = EXCLUDED.manifest_sha256, "
                    + "bundle_sha256 = EXCLUDED.bundle_sha256, archived_at = EXCLUDED.archived_at, "
                    + "purged_at = EXCLUDED.purged_at",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.LONG, ColumnType.LONG
    );

    private static final TableSpec SPEC_TENANT_ROLES = new TableSpec(
            "ai4j_harness_tenant_roles",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_tenant_roles ORDER BY tenant_id ASC",
            "SELECT tenant_id, principal_id, role_name, department_id, granted_by, granted_at, updated_at "
                    + "FROM ai4j_harness_tenant_roles WHERE tenant_id = ? ORDER BY principal_id ASC, role_name ASC",
            "SELECT COUNT(*) FROM ai4j_harness_tenant_roles WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_tenant_roles "
                    + "(tenant_id, principal_id, role_name, department_id, granted_by, granted_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, principal_id, role_name) DO UPDATE SET "
                    + "department_id = EXCLUDED.department_id, granted_by = EXCLUDED.granted_by, "
                    + "granted_at = EXCLUDED.granted_at, updated_at = EXCLUDED.updated_at",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.LONG, ColumnType.LONG
    );

    private static final TableSpec SPEC_PEER_INBOX = new TableSpec(
            "ai4j_harness_peer_inbox",
            false,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_peer_inbox ORDER BY tenant_id ASC",
            "SELECT tenant_id, harness_id, message_id, sender_actor_id, recipient_actor_id, topic, "
                    + "message_type, status, idempotency_key, correlation_id, reply_to_message_id, "
                    + "reply_message_id, body, payload_json, metadata_json, created_at, updated_at, "
                    + "expires_at, acknowledged_at, acknowledged_by, replied_at, replied_by "
                    + "FROM ai4j_harness_peer_inbox WHERE tenant_id = ? ORDER BY harness_id ASC, message_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_peer_inbox WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_peer_inbox "
                    + "(tenant_id, harness_id, message_id, sender_actor_id, recipient_actor_id, topic, "
                    + "message_type, status, idempotency_key, correlation_id, reply_to_message_id, "
                    + "reply_message_id, body, payload_json, metadata_json, created_at, updated_at, "
                    + "expires_at, acknowledged_at, acknowledged_by, replied_at, replied_by) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), "
                    + "?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, message_id) DO UPDATE SET "
                    + "sender_actor_id = EXCLUDED.sender_actor_id, recipient_actor_id = EXCLUDED.recipient_actor_id, "
                    + "topic = EXCLUDED.topic, message_type = EXCLUDED.message_type, status = EXCLUDED.status, "
                    + "idempotency_key = EXCLUDED.idempotency_key, correlation_id = EXCLUDED.correlation_id, "
                    + "reply_to_message_id = EXCLUDED.reply_to_message_id, reply_message_id = EXCLUDED.reply_message_id, "
                    + "body = EXCLUDED.body, payload_json = EXCLUDED.payload_json, "
                    + "metadata_json = EXCLUDED.metadata_json, created_at = EXCLUDED.created_at, "
                    + "updated_at = EXCLUDED.updated_at, expires_at = EXCLUDED.expires_at, "
                    + "acknowledged_at = EXCLUDED.acknowledged_at, acknowledged_by = EXCLUDED.acknowledged_by, "
                    + "replied_at = EXCLUDED.replied_at, replied_by = EXCLUDED.replied_by",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.JSON, ColumnType.JSON,
            ColumnType.LONG, ColumnType.LONG, ColumnType.LONG, ColumnType.LONG, ColumnType.STRING,
            ColumnType.LONG, ColumnType.STRING
    );

    private static final TableSpec SPEC_DIRECTORY_DEPTS = new TableSpec(
            "ai4j_harness_directory_depts",
            true,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_directory_depts ORDER BY tenant_id ASC",
            "SELECT tenant_id, department_id, name, parent_department_id, path, attributes_json, synced_at "
                    + "FROM ai4j_harness_directory_depts WHERE tenant_id = ? ORDER BY department_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_directory_depts WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_directory_depts "
                    + "(tenant_id, department_id, name, parent_department_id, path, attributes_json, synced_at) "
                    + "VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?) "
                    + "ON CONFLICT (tenant_id, department_id) DO UPDATE SET "
                    + "name = EXCLUDED.name, parent_department_id = EXCLUDED.parent_department_id, "
                    + "path = EXCLUDED.path, attributes_json = EXCLUDED.attributes_json, "
                    + "synced_at = EXCLUDED.synced_at",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.JSON, ColumnType.LONG
    );

    private static final TableSpec SPEC_DIRECTORY_MEMBERS = new TableSpec(
            "ai4j_harness_directory_members",
            true,
            "SELECT DISTINCT tenant_id FROM ai4j_harness_directory_members ORDER BY tenant_id ASC",
            "SELECT tenant_id, principal_id, display_name, email, department_id, department_path, "
                    + "department_ids_json, auth_provider, external_id_type, external_id, status, "
                    + "synced_at, disabled_at, attributes_json "
                    + "FROM ai4j_harness_directory_members WHERE tenant_id = ? ORDER BY principal_id ASC",
            "SELECT COUNT(*) FROM ai4j_harness_directory_members WHERE tenant_id = ?",
            "INSERT INTO ai4j_harness_directory_members "
                    + "(tenant_id, principal_id, display_name, email, department_id, department_path, "
                    + "department_ids_json, auth_provider, external_id_type, external_id, status, "
                    + "synced_at, disabled_at, attributes_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, principal_id) DO UPDATE SET "
                    + "display_name = EXCLUDED.display_name, email = EXCLUDED.email, "
                    + "department_id = EXCLUDED.department_id, department_path = EXCLUDED.department_path, "
                    + "department_ids_json = EXCLUDED.department_ids_json, auth_provider = EXCLUDED.auth_provider, "
                    + "external_id_type = EXCLUDED.external_id_type, external_id = EXCLUDED.external_id, "
                    + "status = EXCLUDED.status, synced_at = EXCLUDED.synced_at, "
                    + "disabled_at = EXCLUDED.disabled_at, attributes_json = EXCLUDED.attributes_json",
            ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.JSON, ColumnType.STRING, ColumnType.STRING, ColumnType.STRING,
            ColumnType.STRING, ColumnType.LONG, ColumnType.LONG, ColumnType.JSON
    );

    static final List<TableSpec> ALL_TABLES = Collections.unmodifiableList(Arrays.asList(
            SPEC_HEADS,
            SPEC_EVENTS,
            SPEC_ENTITIES,
            SPEC_LEASES,
            SPEC_RELATIONS,
            SPEC_BLOBS,
            SPEC_NODES,
            SPEC_WATERMARKS,
            SPEC_ARCHIVE_INDEX,
            SPEC_TENANT_ROLES,
            SPEC_PEER_INBOX,
            SPEC_DIRECTORY_DEPTS,
            SPEC_DIRECTORY_MEMBERS
    ));

    private H2ToPostgresMigrationSql() {
    }
}
