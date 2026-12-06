package io.github.lnyocly.ai4j.harness;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * SQL dialect abstraction for incremental Harness JDBC persistence supporting
 * PostgreSQL (production multi-tenant center with {@code FORCE ROW LEVEL SECURITY}
 * and {@code JSONB}) and H2 (local/unit-test compatibility).
 */
public enum HarnessSqlDialect {

    POSTGRESQL("postgresql", true, true, true),
    H2("h2", false, false, false);

    public static final String TABLE_HEADS = "ai4j_harness_heads";
    public static final String TABLE_EVENTS = "ai4j_harness_events";
    public static final String TABLE_ENTITIES = "ai4j_harness_entities";
    public static final String TABLE_LEASES = "ai4j_harness_leases";
    public static final String TABLE_RELATIONS = "ai4j_harness_relations";
    public static final String TABLE_BLOBS = "ai4j_harness_blobs";
    public static final String TABLE_NODES = "ai4j_harness_nodes";
    public static final String LEGACY_TABLE_STATE = "ai4j_harness_state";
    public static final String LEGACY_TABLE_WRITER_EPOCH = "ai4j_harness_writer_epoch";

    private static final List<String> CORE_TABLES = Collections.unmodifiableList(Arrays.asList(
            TABLE_HEADS,
            TABLE_EVENTS,
            TABLE_ENTITIES,
            TABLE_LEASES,
            TABLE_RELATIONS,
            TABLE_BLOBS,
            TABLE_NODES
    ));

    private static final String PG_SET_TENANT_SQL = "SELECT set_config('app.tenant_id', ?, true)";

    private static final String PG_TABLE_EXISTS_STATE =
            "SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() AND table_name = 'ai4j_harness_state'";
    private static final String PG_TABLE_EXISTS_EPOCH =
            "SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() AND table_name = 'ai4j_harness_writer_epoch'";
    private static final String PG_CORE_TABLE_COUNT =
            "SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() "
                    + "AND table_name IN ('ai4j_harness_heads','ai4j_harness_events','ai4j_harness_entities',"
                    + "'ai4j_harness_leases','ai4j_harness_relations','ai4j_harness_blobs','ai4j_harness_nodes')";
    private static final String PG_FORCE_RLS_TABLE_COUNT =
            "SELECT COUNT(*) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = current_schema() "
                    + "AND c.relname IN ('ai4j_harness_heads','ai4j_harness_events','ai4j_harness_entities',"
                    + "'ai4j_harness_leases','ai4j_harness_relations','ai4j_harness_blobs','ai4j_harness_nodes') "
                    + "AND c.relrowsecurity = true AND c.relforcerowsecurity = true";
    private static final String PG_RLS_POLICY_COUNT =
            "SELECT COUNT(*) FROM pg_policies "
                    + "WHERE schemaname = current_schema() "
                    + "AND ("
                    + "(tablename = 'ai4j_harness_heads' AND policyname = 'p_ai4j_harness_heads_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_events' AND policyname = 'p_ai4j_harness_events_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_entities' AND policyname = 'p_ai4j_harness_entities_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_leases' AND policyname = 'p_ai4j_harness_leases_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_relations' AND policyname = 'p_ai4j_harness_relations_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_blobs' AND policyname = 'p_ai4j_harness_blobs_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_nodes' AND policyname = 'p_ai4j_harness_nodes_tenant_isolation'))";

    private static final String H2_TABLE_EXISTS_STATE =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND UPPER(TABLE_NAME) = 'AI4J_HARNESS_STATE'";
    private static final String H2_TABLE_EXISTS_EPOCH =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND UPPER(TABLE_NAME) = 'AI4J_HARNESS_WRITER_EPOCH'";
    private static final String H2_CORE_TABLE_COUNT =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = SCHEMA() "
                    + "AND UPPER(TABLE_NAME) IN ('AI4J_HARNESS_HEADS','AI4J_HARNESS_EVENTS','AI4J_HARNESS_ENTITIES',"
                    + "'AI4J_HARNESS_LEASES','AI4J_HARNESS_RELATIONS','AI4J_HARNESS_BLOBS','AI4J_HARNESS_NODES')";

    // ---- Constant DDL (PG & H2) ----

    private static final String DDL_HEADS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_heads ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "schema_version INTEGER NOT NULL DEFAULT 2, "
                    + "state_version BIGINT NOT NULL DEFAULT 0, "
                    + "head_seq BIGINT NOT NULL DEFAULT 0, "
                    + "writer_epoch BIGINT NOT NULL DEFAULT 0, "
                    + "holder_node_id VARCHAR(255), "
                    + "epoch_acquired_at BIGINT NOT NULL DEFAULT 0, "
                    + "legacy_migrated_at BIGINT, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, harness_id))";

    private static final String DDL_EVENTS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_events ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "seq BIGINT NOT NULL, "
                    + "event_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "event_type VARCHAR(255) NOT NULL, "
                    + "expected_version BIGINT, "
                    + "entity_version BIGINT NOT NULL, "
                    + "writer_epoch BIGINT NOT NULL, "
                    + "actor VARCHAR(255), "
                    + "idempotency_key VARCHAR(255), "
                    + "timestamp_epoch_ms BIGINT NOT NULL, "
                    + "payload_json JSONB NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, seq))";

    private static final String DDL_EVENTS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_events ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "seq BIGINT NOT NULL, "
                    + "event_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "event_type VARCHAR(255) NOT NULL, "
                    + "expected_version BIGINT, "
                    + "entity_version BIGINT NOT NULL, "
                    + "writer_epoch BIGINT NOT NULL, "
                    + "actor VARCHAR(255), "
                    + "idempotency_key VARCHAR(255), "
                    + "timestamp_epoch_ms BIGINT NOT NULL, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, seq))";

    private static final String IDX_EVENTS_IDEM_PG =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_harness_events_idem "
                    + "ON ai4j_harness_events (tenant_id, harness_id, idempotency_key) "
                    + "WHERE idempotency_key IS NOT NULL";

    private static final String IDX_EVENTS_IDEM_H2 =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_harness_events_idem "
                    + "ON ai4j_harness_events (tenant_id, harness_id, idempotency_key)";

    private static final String IDX_EVENTS_ENTITY =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_events_entity "
                    + "ON ai4j_harness_events (tenant_id, harness_id, entity_type, entity_id, seq)";

    private static final String IDX_EVENTS_EVENT_ID =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_events_event_id "
                    + "ON ai4j_harness_events (tenant_id, harness_id, event_id)";

    private static final String DDL_ENTITIES_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_entities ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "entity_version BIGINT NOT NULL, "
                    + "scope_key VARCHAR(255), "
                    + "task_id VARCHAR(255), "
                    + "execution_id VARCHAR(255), "
                    + "ref_id VARCHAR(255), "
                    + "status VARCHAR(128), "
                    + "updated_at BIGINT NOT NULL, "
                    + "payload_json JSONB NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id))";

    private static final String DDL_ENTITIES_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_entities ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "entity_version BIGINT NOT NULL, "
                    + "scope_key VARCHAR(255), "
                    + "task_id VARCHAR(255), "
                    + "execution_id VARCHAR(255), "
                    + "ref_id VARCHAR(255), "
                    + "status VARCHAR(128), "
                    + "updated_at BIGINT NOT NULL, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id))";

    private static final String IDX_ENTITIES_PAGE =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_page "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, status, entity_id)";

    private static final String IDX_ENTITIES_SCOPE =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_scope "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, scope_key, status, entity_id)";

    private static final String IDX_ENTITIES_TASK =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_task "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, task_id)";

    private static final String IDX_ENTITIES_EXEC =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_exec "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, execution_id)";

    private static final String IDX_ENTITIES_REF =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_ref "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, ref_id)";

    private static final String IDX_ENTITIES_ACTIVE_PG =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_active "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, status, updated_at) "
                    + "WHERE status IN ('PLANNED','ACTIVE','WAITING','BLOCKED','IN_REVIEW',"
                    + "'READY','RUNNING','UNKNOWN','OPEN','DELIVERED','PROPOSED','STARTED')";

    private static final String DDL_LEASES_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_leases ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "lease_id VARCHAR(255) NOT NULL, "
                    + "execution_id VARCHAR(255) NOT NULL, "
                    + "task_id VARCHAR(255), "
                    + "scope_key VARCHAR(255), "
                    + "worker_id VARCHAR(255), "
                    + "node_id VARCHAR(255), "
                    + "status VARCHAR(64) NOT NULL, "
                    + "fencing_token BIGINT NOT NULL DEFAULT 0, "
                    + "priority INTEGER NOT NULL DEFAULT 0, "
                    + "required_tags_json JSONB, "
                    + "acquired_at BIGINT NOT NULL DEFAULT 0, "
                    + "lease_expires_at BIGINT NOT NULL DEFAULT 0, "
                    + "released_at BIGINT NOT NULL DEFAULT 0, "
                    + "entity_version BIGINT NOT NULL DEFAULT 1, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "payload_json JSONB NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, lease_id))";

    private static final String DDL_LEASES_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_leases ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "lease_id VARCHAR(255) NOT NULL, "
                    + "execution_id VARCHAR(255) NOT NULL, "
                    + "task_id VARCHAR(255), "
                    + "scope_key VARCHAR(255), "
                    + "worker_id VARCHAR(255), "
                    + "node_id VARCHAR(255), "
                    + "status VARCHAR(64) NOT NULL, "
                    + "fencing_token BIGINT NOT NULL DEFAULT 0, "
                    + "priority INTEGER NOT NULL DEFAULT 0, "
                    + "required_tags_json TEXT, "
                    + "acquired_at BIGINT NOT NULL DEFAULT 0, "
                    + "lease_expires_at BIGINT NOT NULL DEFAULT 0, "
                    + "released_at BIGINT NOT NULL DEFAULT 0, "
                    + "entity_version BIGINT NOT NULL DEFAULT 1, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, lease_id))";

    private static final String IDX_LEASES_EXEC =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_leases_exec "
                    + "ON ai4j_harness_leases (tenant_id, harness_id, execution_id, fencing_token)";

    private static final String IDX_LEASES_CLAIM =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_leases_claim "
                    + "ON ai4j_harness_leases (tenant_id, harness_id, status, lease_expires_at, priority, updated_at)";

    private static final String IDX_LEASES_WORKER =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_leases_worker "
                    + "ON ai4j_harness_leases (tenant_id, harness_id, worker_id, status)";

    private static final String IDX_LEASES_ACTIVE_PG =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_leases_active "
                    + "ON ai4j_harness_leases (tenant_id, harness_id, status, lease_expires_at, priority) "
                    + "WHERE released_at = 0";

    private static final String DDL_RELATIONS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_relations ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "relation_id VARCHAR(255) NOT NULL, "
                    + "scope_key VARCHAR(255), "
                    + "relation_type VARCHAR(64) NOT NULL, "
                    + "from_kind VARCHAR(64) NOT NULL, "
                    + "from_id VARCHAR(255) NOT NULL, "
                    + "to_kind VARCHAR(64) NOT NULL, "
                    + "to_id VARCHAR(255) NOT NULL, "
                    + "created_by VARCHAR(255), "
                    + "created_at BIGINT NOT NULL, "
                    + "entity_version BIGINT NOT NULL DEFAULT 1, "
                    + "metadata_json JSONB, "
                    + "payload_json JSONB NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, relation_id))";

    private static final String DDL_RELATIONS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_relations ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "relation_id VARCHAR(255) NOT NULL, "
                    + "scope_key VARCHAR(255), "
                    + "relation_type VARCHAR(64) NOT NULL, "
                    + "from_kind VARCHAR(64) NOT NULL, "
                    + "from_id VARCHAR(255) NOT NULL, "
                    + "to_kind VARCHAR(64) NOT NULL, "
                    + "to_id VARCHAR(255) NOT NULL, "
                    + "created_by VARCHAR(255), "
                    + "created_at BIGINT NOT NULL, "
                    + "entity_version BIGINT NOT NULL DEFAULT 1, "
                    + "metadata_json TEXT, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, relation_id))";

    private static final String IDX_RELATIONS_EDGE =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_harness_relations_edge "
                    + "ON ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_type, from_kind, from_id, to_kind, to_id)";

    private static final String IDX_RELATIONS_FROM =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_relations_from "
                    + "ON ai4j_harness_relations (tenant_id, harness_id, from_kind, from_id, relation_type)";

    private static final String IDX_RELATIONS_TO =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_relations_to "
                    + "ON ai4j_harness_relations (tenant_id, harness_id, to_kind, to_id, relation_type)";

    private static final String DDL_BLOBS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_blobs ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "blob_id VARCHAR(255) NOT NULL, "
                    + "sha256 VARCHAR(64) NOT NULL, "
                    + "storage_backend VARCHAR(64) NOT NULL, "
                    + "storage_key VARCHAR(1024) NOT NULL, "
                    + "content_type VARCHAR(255), "
                    + "size_bytes BIGINT NOT NULL DEFAULT 0, "
                    + "entity_type VARCHAR(128), "
                    + "entity_id VARCHAR(255), "
                    + "created_by VARCHAR(255), "
                    + "created_at BIGINT NOT NULL, "
                    + "metadata_json JSONB, "
                    + "PRIMARY KEY (tenant_id, harness_id, blob_id))";

    private static final String DDL_BLOBS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_blobs ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "blob_id VARCHAR(255) NOT NULL, "
                    + "sha256 VARCHAR(64) NOT NULL, "
                    + "storage_backend VARCHAR(64) NOT NULL, "
                    + "storage_key VARCHAR(1024) NOT NULL, "
                    + "content_type VARCHAR(255), "
                    + "size_bytes BIGINT NOT NULL DEFAULT 0, "
                    + "entity_type VARCHAR(128), "
                    + "entity_id VARCHAR(255), "
                    + "created_by VARCHAR(255), "
                    + "created_at BIGINT NOT NULL, "
                    + "metadata_json TEXT, "
                    + "PRIMARY KEY (tenant_id, harness_id, blob_id))";

    private static final String IDX_BLOBS_SHA =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_blobs_sha "
                    + "ON ai4j_harness_blobs (tenant_id, harness_id, sha256)";

    private static final String IDX_BLOBS_ENTITY =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_blobs_entity "
                    + "ON ai4j_harness_blobs (tenant_id, harness_id, entity_type, entity_id)";

    private static final String DDL_NODES_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_nodes ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "node_id VARCHAR(255) NOT NULL, "
                    + "topology VARCHAR(64), "
                    + "display_name VARCHAR(255), "
                    + "status VARCHAR(64) NOT NULL, "
                    + "credential_token_hash VARCHAR(255), "
                    + "invite_code_hash VARCHAR(255), "
                    + "invite_expires_at BIGINT, "
                    + "protocol_version VARCHAR(64), "
                    + "writer_epoch_at_join BIGINT NOT NULL DEFAULT 0, "
                    + "last_sync_seq BIGINT NOT NULL DEFAULT 0, "
                    + "max_concurrent_executions INTEGER NOT NULL DEFAULT 4, "
                    + "active_executions INTEGER NOT NULL DEFAULT 0, "
                    + "tags_json JSONB, "
                    + "allowed_agents_json JSONB, "
                    + "allowed_scopes_json JSONB, "
                    + "joined_at BIGINT NOT NULL DEFAULT 0, "
                    + "last_heartbeat_at BIGINT NOT NULL DEFAULT 0, "
                    + "unregistered_at BIGINT NOT NULL DEFAULT 0, "
                    + "unregister_reason VARCHAR(512), "
                    + "node_version BIGINT NOT NULL DEFAULT 1, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "payload_json JSONB NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, node_id))";

    private static final String DDL_NODES_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_nodes ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "node_id VARCHAR(255) NOT NULL, "
                    + "topology VARCHAR(64), "
                    + "display_name VARCHAR(255), "
                    + "status VARCHAR(64) NOT NULL, "
                    + "credential_token_hash VARCHAR(255), "
                    + "invite_code_hash VARCHAR(255), "
                    + "invite_expires_at BIGINT, "
                    + "protocol_version VARCHAR(64), "
                    + "writer_epoch_at_join BIGINT NOT NULL DEFAULT 0, "
                    + "last_sync_seq BIGINT NOT NULL DEFAULT 0, "
                    + "max_concurrent_executions INTEGER NOT NULL DEFAULT 4, "
                    + "active_executions INTEGER NOT NULL DEFAULT 0, "
                    + "tags_json TEXT, "
                    + "allowed_agents_json TEXT, "
                    + "allowed_scopes_json TEXT, "
                    + "joined_at BIGINT NOT NULL DEFAULT 0, "
                    + "last_heartbeat_at BIGINT NOT NULL DEFAULT 0, "
                    + "unregistered_at BIGINT NOT NULL DEFAULT 0, "
                    + "unregister_reason VARCHAR(512), "
                    + "node_version BIGINT NOT NULL DEFAULT 1, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "payload_json TEXT NOT NULL, "
                    + "PRIMARY KEY (tenant_id, harness_id, node_id))";

    private static final String IDX_NODES_STATUS =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_nodes_status "
                    + "ON ai4j_harness_nodes (tenant_id, harness_id, status, last_heartbeat_at)";

    private static final String IDX_NODES_INVITE =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_nodes_invite "
                    + "ON ai4j_harness_nodes (tenant_id, harness_id, invite_code_hash)";

    // ---- Constant PG FORCE RLS DDL ----

    private static final String RLS_ENABLE_HEADS = "ALTER TABLE ai4j_harness_heads ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_HEADS = "ALTER TABLE ai4j_harness_heads FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_HEADS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_heads' AND policyname = 'p_ai4j_harness_heads_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_heads_tenant_isolation ON ai4j_harness_heads "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_EVENTS = "ALTER TABLE ai4j_harness_events ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_EVENTS = "ALTER TABLE ai4j_harness_events FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_EVENTS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_events' AND policyname = 'p_ai4j_harness_events_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_events_tenant_isolation ON ai4j_harness_events "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_ENTITIES = "ALTER TABLE ai4j_harness_entities ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_ENTITIES = "ALTER TABLE ai4j_harness_entities FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_ENTITIES =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_entities' AND policyname = 'p_ai4j_harness_entities_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_entities_tenant_isolation ON ai4j_harness_entities "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_LEASES = "ALTER TABLE ai4j_harness_leases ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_LEASES = "ALTER TABLE ai4j_harness_leases FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_LEASES =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_leases' AND policyname = 'p_ai4j_harness_leases_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_leases_tenant_isolation ON ai4j_harness_leases "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_RELATIONS = "ALTER TABLE ai4j_harness_relations ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_RELATIONS = "ALTER TABLE ai4j_harness_relations FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_RELATIONS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_relations' AND policyname = 'p_ai4j_harness_relations_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_relations_tenant_isolation ON ai4j_harness_relations "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_BLOBS = "ALTER TABLE ai4j_harness_blobs ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_BLOBS = "ALTER TABLE ai4j_harness_blobs FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_BLOBS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_blobs' AND policyname = 'p_ai4j_harness_blobs_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_blobs_tenant_isolation ON ai4j_harness_blobs "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_NODES = "ALTER TABLE ai4j_harness_nodes ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_NODES = "ALTER TABLE ai4j_harness_nodes FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_NODES =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_nodes' AND policyname = 'p_ai4j_harness_nodes_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_nodes_tenant_isolation ON ai4j_harness_nodes "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    // ---- Constant DML (PG & H2) ----

    private static final String PG_INSERT_HEAD_IF_ABSENT =
            "INSERT INTO ai4j_harness_heads "
                    + "(tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                    + "holder_node_id, epoch_acquired_at, legacy_migrated_at, updated_at) "
                    + "VALUES (?, ?, 2, 0, 0, 0, NULL, 0, NULL, 0) "
                    + "ON CONFLICT (tenant_id, harness_id) DO NOTHING";

    private static final String H2_INSERT_HEAD_IF_ABSENT =
            "INSERT INTO ai4j_harness_heads "
                    + "(tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                    + "holder_node_id, epoch_acquired_at, legacy_migrated_at, updated_at) "
                    + "VALUES (?, ?, 2, 0, 0, 0, NULL, 0, NULL, 0)";

    private static final String PG_INSERT_EVENT =
            "INSERT INTO ai4j_harness_events "
                    + "(tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))";

    private static final String H2_INSERT_EVENT =
            "INSERT INTO ai4j_harness_events "
                    + "(tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String PG_INSERT_EVENT_IF_ABSENT =
            PG_INSERT_EVENT + " ON CONFLICT (tenant_id, harness_id, seq) DO NOTHING";

    private static final String PG_INSERT_ENTITY =
            "INSERT INTO ai4j_harness_entities "
                    + "(tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                    + "task_id, execution_id, ref_id, status, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))";

    private static final String H2_INSERT_ENTITY =
            "INSERT INTO ai4j_harness_entities "
                    + "(tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                    + "task_id, execution_id, ref_id, status, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String PG_INSERT_ENTITY_IF_ABSENT =
            PG_INSERT_ENTITY + " ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO NOTHING";

    private static final String PG_UPDATE_ENTITY_OPTIMISTIC =
            "UPDATE ai4j_harness_entities "
                    + "SET entity_version = ?, scope_key = ?, task_id = ?, execution_id = ?, ref_id = ?, "
                    + "status = ?, updated_at = ?, payload_json = CAST(? AS jsonb) "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ? "
                    + "AND entity_version = ?";

    private static final String H2_UPDATE_ENTITY_OPTIMISTIC =
            "UPDATE ai4j_harness_entities "
                    + "SET entity_version = ?, scope_key = ?, task_id = ?, execution_id = ?, ref_id = ?, "
                    + "status = ?, updated_at = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ? "
                    + "AND entity_version = ?";

    private static final String PG_UPSERT_ENTITY =
            PG_INSERT_ENTITY
                    + " ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO UPDATE SET "
                    + "entity_version = EXCLUDED.entity_version, "
                    + "scope_key = EXCLUDED.scope_key, "
                    + "task_id = EXCLUDED.task_id, "
                    + "execution_id = EXCLUDED.execution_id, "
                    + "ref_id = EXCLUDED.ref_id, "
                    + "status = EXCLUDED.status, "
                    + "updated_at = EXCLUDED.updated_at, "
                    + "payload_json = EXCLUDED.payload_json";

    private static final String H2_UPDATE_ENTITY_UNCONDITIONAL =
            "UPDATE ai4j_harness_entities "
                    + "SET entity_version = ?, scope_key = ?, task_id = ?, execution_id = ?, ref_id = ?, "
                    + "status = ?, updated_at = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String PG_UPSERT_LEASE =
            "INSERT INTO ai4j_harness_leases "
                    + "(tenant_id, harness_id, lease_id, execution_id, task_id, scope_key, worker_id, node_id, "
                    + "status, fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                    + "released_at, entity_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, lease_id) DO UPDATE SET "
                    + "execution_id = EXCLUDED.execution_id, "
                    + "task_id = EXCLUDED.task_id, "
                    + "scope_key = EXCLUDED.scope_key, "
                    + "worker_id = EXCLUDED.worker_id, "
                    + "node_id = EXCLUDED.node_id, "
                    + "status = EXCLUDED.status, "
                    + "fencing_token = EXCLUDED.fencing_token, "
                    + "priority = EXCLUDED.priority, "
                    + "required_tags_json = EXCLUDED.required_tags_json, "
                    + "acquired_at = EXCLUDED.acquired_at, "
                    + "lease_expires_at = EXCLUDED.lease_expires_at, "
                    + "released_at = EXCLUDED.released_at, "
                    + "entity_version = EXCLUDED.entity_version, "
                    + "updated_at = EXCLUDED.updated_at, "
                    + "payload_json = EXCLUDED.payload_json";

    private static final String H2_INSERT_LEASE =
            "INSERT INTO ai4j_harness_leases "
                    + "(tenant_id, harness_id, lease_id, execution_id, task_id, scope_key, worker_id, node_id, "
                    + "status, fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                    + "released_at, entity_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String H2_UPDATE_LEASE =
            "UPDATE ai4j_harness_leases SET execution_id = ?, task_id = ?, scope_key = ?, worker_id = ?, "
                    + "node_id = ?, status = ?, fencing_token = ?, priority = ?, required_tags_json = ?, "
                    + "acquired_at = ?, lease_expires_at = ?, released_at = ?, entity_version = ?, "
                    + "updated_at = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ?";

    private static final String LEASE_SLOT_COLS =
            "lease_id, execution_id, task_id, scope_key, worker_id, node_id, status, "
                    + "fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                    + "released_at, entity_version, updated_at, payload_json";

    private static final String LEASE_SLOT_COLS_ALIASED =
            "l.lease_id, l.execution_id, l.task_id, l.scope_key, l.worker_id, l.node_id, l.status, "
                    + "l.fencing_token, l.priority, l.required_tags_json, l.acquired_at, l.lease_expires_at, "
                    + "l.released_at, l.entity_version, l.updated_at, l.payload_json";

    private static final String PG_CLAIM_NEXT_LEASE_BASE =
            "SELECT " + LEASE_SLOT_COLS_ALIASED + " FROM ai4j_harness_leases l "
                    + "LEFT JOIN ai4j_harness_entities e "
                    + "ON e.tenant_id = l.tenant_id AND e.harness_id = l.harness_id "
                    + "AND e.entity_type = 'EXECUTION' AND e.entity_id = l.execution_id "
                    + "WHERE l.tenant_id = ? AND l.harness_id = ? AND l.status = 'READY' AND l.released_at = 0 "
                    + "AND (l.required_tags_json IS NULL OR CAST(? AS jsonb) @> l.required_tags_json) "
                    + "AND (e.payload_json IS NULL OR NOT EXISTS ("
                    + "SELECT 1 FROM jsonb_array_elements_text("
                    + "CASE WHEN jsonb_typeof(e.payload_json->'excludedNodeIds') = 'array' "
                    + "THEN e.payload_json->'excludedNodeIds' ELSE '[]'::jsonb END"
                    + ") AS ex_n(val) "
                    + "WHERE CAST(? AS jsonb) @> to_jsonb(lower(btrim(ex_n.val))))) "
                    + "AND (e.payload_json IS NULL OR NOT EXISTS ("
                    + "SELECT 1 FROM jsonb_array_elements_text("
                    + "CASE WHEN jsonb_typeof(e.payload_json->'excludedActors') = 'array' "
                    + "THEN e.payload_json->'excludedActors' ELSE '[]'::jsonb END"
                    + ") AS ex_a(val) "
                    + "WHERE CAST(? AS jsonb) @> to_jsonb(lower(btrim(ex_a.val))) "
                    + "OR CAST(? AS jsonb) @> to_jsonb(regexp_replace(lower(btrim(ex_a.val)), "
                    + "'^(human|owner|agent|worker|user|fleet-node|fleet-worker|edge-worker):', ''))))";

    private static final String PG_CLAIM_NEXT_ORDER_LOCK =
            " ORDER BY l.priority DESC, l.updated_at ASC, l.lease_id ASC LIMIT 1 FOR UPDATE OF l SKIP LOCKED";

    private static final String PG_CLAIM_NEXT_LEASE =
            PG_CLAIM_NEXT_LEASE_BASE + " AND l.node_id IS NULL" + PG_CLAIM_NEXT_ORDER_LOCK;

    private static final String PG_CLAIM_NEXT_LEASE_NODE =
            PG_CLAIM_NEXT_LEASE_BASE + " AND (l.node_id IS NULL OR l.node_id = ?)" + PG_CLAIM_NEXT_ORDER_LOCK;

    private static final String PG_CLAIM_NEXT_LEASE_SCOPE =
            PG_CLAIM_NEXT_LEASE_BASE + " AND l.scope_key = ? AND l.node_id IS NULL" + PG_CLAIM_NEXT_ORDER_LOCK;

    private static final String PG_CLAIM_NEXT_LEASE_SCOPE_NODE =
            PG_CLAIM_NEXT_LEASE_BASE + " AND l.scope_key = ? AND (l.node_id IS NULL OR l.node_id = ?)"
                    + PG_CLAIM_NEXT_ORDER_LOCK;

    private static final String H2_LIST_READY_LEASES =
            "SELECT " + LEASE_SLOT_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = 'READY' AND released_at = 0 "
                    + "ORDER BY priority DESC, updated_at ASC, lease_id ASC";

    private static final String H2_LIST_READY_LEASES_SCOPE =
            "SELECT " + LEASE_SLOT_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = 'READY' AND released_at = 0 "
                    + "AND scope_key = ? ORDER BY priority DESC, updated_at ASC, lease_id ASC";

    private static final String PG_CLAIM_LEASE_ROW_CAS =
            "UPDATE ai4j_harness_leases "
                    + "SET status = 'ACTIVE', worker_id = ?, node_id = ?, fencing_token = ?, "
                    + "acquired_at = ?, lease_expires_at = ?, entity_version = entity_version + 1, "
                    + "updated_at = ?, payload_json = CAST(? AS jsonb) "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ? "
                    + "AND status = 'READY' AND released_at = 0";

    private static final String H2_CLAIM_LEASE_ROW_CAS =
            "UPDATE ai4j_harness_leases "
                    + "SET status = 'ACTIVE', worker_id = ?, node_id = ?, fencing_token = ?, "
                    + "acquired_at = ?, lease_expires_at = ?, entity_version = entity_version + 1, "
                    + "updated_at = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND lease_id = ? "
                    + "AND status = 'READY' AND released_at = 0";

    private static final String PG_SELECT_EXPIRED_ACTIVE_LEASES =
            "SELECT " + LEASE_SLOT_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = 'ACTIVE' "
                    + "AND released_at = 0 AND lease_expires_at <= ? "
                    + "ORDER BY lease_expires_at ASC, lease_id ASC LIMIT ? FOR UPDATE SKIP LOCKED";

    private static final String H2_SELECT_EXPIRED_ACTIVE_LEASES =
            "SELECT " + LEASE_SLOT_COLS + " FROM ai4j_harness_leases "
                    + "WHERE tenant_id = ? AND harness_id = ? AND status = 'ACTIVE' "
                    + "AND released_at = 0 AND lease_expires_at <= ? "
                    + "ORDER BY lease_expires_at ASC, lease_id ASC LIMIT ?";

    private static final String PG_UPSERT_RELATION =
            "INSERT INTO ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, relation_id) DO UPDATE SET "
                    + "scope_key = EXCLUDED.scope_key, "
                    + "relation_type = EXCLUDED.relation_type, "
                    + "from_kind = EXCLUDED.from_kind, "
                    + "from_id = EXCLUDED.from_id, "
                    + "to_kind = EXCLUDED.to_kind, "
                    + "to_id = EXCLUDED.to_id, "
                    + "created_by = EXCLUDED.created_by, "
                    + "created_at = EXCLUDED.created_at, "
                    + "entity_version = EXCLUDED.entity_version, "
                    + "metadata_json = EXCLUDED.metadata_json, "
                    + "payload_json = EXCLUDED.payload_json";

    private static final String PG_INSERT_RELATION_IF_ABSENT =
            "INSERT INTO ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb)) "
                    + "ON CONFLICT DO NOTHING";

    private static final String H2_INSERT_RELATION =
            "INSERT INTO ai4j_harness_relations "
                    + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                    + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String H2_UPDATE_RELATION =
            "UPDATE ai4j_harness_relations SET scope_key = ?, relation_type = ?, from_kind = ?, from_id = ?, "
                    + "to_kind = ?, to_id = ?, created_by = ?, created_at = ?, entity_version = ?, "
                    + "metadata_json = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND relation_id = ?";

    private static final String PG_UPSERT_BLOB =
            "INSERT INTO ai4j_harness_blobs "
                    + "(tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                    + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, blob_id) DO UPDATE SET "
                    + "sha256 = EXCLUDED.sha256, "
                    + "storage_backend = EXCLUDED.storage_backend, "
                    + "storage_key = EXCLUDED.storage_key, "
                    + "content_type = EXCLUDED.content_type, "
                    + "size_bytes = EXCLUDED.size_bytes, "
                    + "entity_type = EXCLUDED.entity_type, "
                    + "entity_id = EXCLUDED.entity_id, "
                    + "created_by = EXCLUDED.created_by, "
                    + "created_at = EXCLUDED.created_at, "
                    + "metadata_json = EXCLUDED.metadata_json";

    private static final String H2_INSERT_BLOB =
            "INSERT INTO ai4j_harness_blobs "
                    + "(tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                    + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String H2_UPDATE_BLOB =
            "UPDATE ai4j_harness_blobs SET sha256 = ?, storage_backend = ?, storage_key = ?, content_type = ?, "
                    + "size_bytes = ?, entity_type = ?, entity_id = ?, created_by = ?, created_at = ?, "
                    + "metadata_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND blob_id = ?";

    private static final String PG_UPSERT_NODE =
            "INSERT INTO ai4j_harness_nodes "
                    + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), "
                    + "CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, node_id) DO UPDATE SET "
                    + "topology = EXCLUDED.topology, "
                    + "display_name = EXCLUDED.display_name, "
                    + "status = EXCLUDED.status, "
                    + "credential_token_hash = EXCLUDED.credential_token_hash, "
                    + "invite_code_hash = EXCLUDED.invite_code_hash, "
                    + "invite_expires_at = EXCLUDED.invite_expires_at, "
                    + "protocol_version = EXCLUDED.protocol_version, "
                    + "writer_epoch_at_join = EXCLUDED.writer_epoch_at_join, "
                    + "last_sync_seq = EXCLUDED.last_sync_seq, "
                    + "max_concurrent_executions = EXCLUDED.max_concurrent_executions, "
                    + "active_executions = EXCLUDED.active_executions, "
                    + "tags_json = EXCLUDED.tags_json, "
                    + "allowed_agents_json = EXCLUDED.allowed_agents_json, "
                    + "allowed_scopes_json = EXCLUDED.allowed_scopes_json, "
                    + "joined_at = EXCLUDED.joined_at, "
                    + "last_heartbeat_at = EXCLUDED.last_heartbeat_at, "
                    + "unregistered_at = EXCLUDED.unregistered_at, "
                    + "unregister_reason = EXCLUDED.unregister_reason, "
                    + "node_version = EXCLUDED.node_version, "
                    + "updated_at = EXCLUDED.updated_at, "
                    + "payload_json = EXCLUDED.payload_json";

    private static final String H2_INSERT_NODE =
            "INSERT INTO ai4j_harness_nodes "
                    + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                    + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                    + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                    + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                    + "node_version, updated_at, payload_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String H2_UPDATE_NODE =
            "UPDATE ai4j_harness_nodes SET topology = ?, display_name = ?, status = ?, credential_token_hash = ?, "
                    + "invite_code_hash = ?, invite_expires_at = ?, protocol_version = ?, writer_epoch_at_join = ?, "
                    + "last_sync_seq = ?, max_concurrent_executions = ?, active_executions = ?, tags_json = ?, "
                    + "allowed_agents_json = ?, allowed_scopes_json = ?, joined_at = ?, last_heartbeat_at = ?, "
                    + "unregistered_at = ?, unregister_reason = ?, node_version = ?, updated_at = ?, payload_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND node_id = ?";

    private final String id;
    private final boolean rowLevelSecuritySupported;
    private final boolean skipLockedSupported;
    private final boolean jsonbSupported;

    HarnessSqlDialect(String id,
                      boolean rowLevelSecuritySupported,
                      boolean skipLockedSupported,
                      boolean jsonbSupported) {
        this.id = id;
        this.rowLevelSecuritySupported = rowLevelSecuritySupported;
        this.skipLockedSupported = skipLockedSupported;
        this.jsonbSupported = jsonbSupported;
    }

    public String getId() {
        return id;
    }

    public boolean supportsRowLevelSecurity() {
        return rowLevelSecuritySupported;
    }

    public boolean supportsSkipLocked() {
        return skipLockedSupported;
    }

    public boolean usesJsonb() {
        return jsonbSupported;
    }

    public static List<String> allCoreTableNames() {
        return Collections.unmodifiableList(new ArrayList<String>(CORE_TABLES));
    }

    /** Detects dialect from a {@link DataSource}. */
    public static HarnessSqlDialect detect(DataSource dataSource) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        try (Connection connection = dataSource.getConnection()) {
            return detect(connection);
        } catch (SQLException error) {
            throw new HarnessStoreException("cannot detect JDBC Harness SQL dialect", error);
        }
    }

    /** Detects dialect from an open JDBC {@link Connection}. */
    public static HarnessSqlDialect detect(Connection connection) throws SQLException {
        if (connection == null) {
            throw new IllegalArgumentException("connection is required");
        }
        DatabaseMetaData meta = connection.getMetaData();
        String product = meta == null ? "" : safeLower(meta.getDatabaseProductName());
        String url = meta == null ? "" : safeLower(meta.getURL());
        if (product.contains("postgresql") || url.startsWith("jdbc:postgresql:")) {
            return POSTGRESQL;
        }
        if (product.contains("h2") || url.startsWith("jdbc:h2:")) {
            return H2;
        }
        throw new HarnessValidationException(
                "unsupported JDBC database for ai4j-harness (expected PostgreSQL or H2): "
                        + (product.isEmpty() ? url : product));
    }

    /**
     * Binds the active tenant id for the current transaction.
     *
     * <p>On PostgreSQL, executes {@code SELECT set_config('app.tenant_id', ?, true)}
     * (parameterized {@code SET LOCAL app.tenant_id = ?}) and verifies the active
     * GUC equals the requested tenant id. On H2, validates non-blank tenant id.</p>
     */
    public void applyTenantContext(Connection connection, String tenantId) throws SQLException {
        String normalized = TenantContext.normalizeTenantId(tenantId);
        if (this == POSTGRESQL) {
            if (connection.getAutoCommit()) {
                throw new HarnessStoreException(
                        "PostgreSQL RLS tenant context requires an active transaction (autoCommit=false)");
            }
            try (PreparedStatement statement = connection.prepareStatement(PG_SET_TENANT_SQL)) {
                statement.setString(1, normalized);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next() || !normalized.equals(result.getString(1))) {
                        throw new HarnessStoreException(
                                "failed to apply PostgreSQL transaction-local app.tenant_id");
                    }
                }
            }
        }
    }

    /** Returns true if all 7 core tables already exist in the current schema. */
    public boolean allCoreTablesExist(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                this == POSTGRESQL ? PG_CORE_TABLE_COUNT : H2_CORE_TABLE_COUNT);
             ResultSet result = statement.executeQuery()) {
            return result.next() && result.getInt(1) >= CORE_TABLES.size();
        }
    }

    /**
     * Returns true if PostgreSQL {@code ENABLE + FORCE ROW LEVEL SECURITY} and all
     * 7 tenant-isolation policies are active in {@code current_schema()}.
     * Always returns {@code true} for H2 where RLS is not supported.
     */
    public boolean allRlsPoliciesEnforced(Connection connection) throws SQLException {
        if (!rowLevelSecuritySupported) {
            return true;
        }
        try (PreparedStatement statement = connection.prepareStatement(PG_FORCE_RLS_TABLE_COUNT);
             ResultSet result = statement.executeQuery()) {
            if (!result.next() || result.getInt(1) < CORE_TABLES.size()) {
                return false;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(PG_RLS_POLICY_COUNT);
             ResultSet result = statement.executeQuery()) {
            return result.next() && result.getInt(1) >= CORE_TABLES.size();
        }
    }

    /** Returns true if legacy {@code ai4j_harness_state} exists in the current schema. */
    public boolean legacyStateTableExists(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                this == POSTGRESQL ? PG_TABLE_EXISTS_STATE : H2_TABLE_EXISTS_STATE);
             ResultSet result = statement.executeQuery()) {
            return result.next() && result.getInt(1) > 0;
        }
    }

    /** Returns true if legacy {@code ai4j_harness_writer_epoch} exists in the current schema. */
    public boolean legacyWriterEpochTableExists(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                this == POSTGRESQL ? PG_TABLE_EXISTS_EPOCH : H2_TABLE_EXISTS_EPOCH);
             ResultSet result = statement.executeQuery()) {
            return result.next() && result.getInt(1) > 0;
        }
    }

    /**
     * Returns the ordered, idempotent DDL statements creating all 7 core
     * incremental tables and their tenant-leading indexes.
     */
    public List<String> coreSchemaDdl() {
        List<String> ddl = new ArrayList<String>();
        ddl.add(DDL_HEADS);
        ddl.add(this == POSTGRESQL ? DDL_EVENTS_PG : DDL_EVENTS_H2);
        ddl.add(this == POSTGRESQL ? IDX_EVENTS_IDEM_PG : IDX_EVENTS_IDEM_H2);
        ddl.add(IDX_EVENTS_ENTITY);
        ddl.add(IDX_EVENTS_EVENT_ID);
        ddl.add(this == POSTGRESQL ? DDL_ENTITIES_PG : DDL_ENTITIES_H2);
        ddl.add(IDX_ENTITIES_PAGE);
        ddl.add(IDX_ENTITIES_SCOPE);
        ddl.add(IDX_ENTITIES_TASK);
        ddl.add(IDX_ENTITIES_EXEC);
        ddl.add(IDX_ENTITIES_REF);
        if (this == POSTGRESQL) {
            ddl.add(IDX_ENTITIES_ACTIVE_PG);
        }
        ddl.add(this == POSTGRESQL ? DDL_LEASES_PG : DDL_LEASES_H2);
        ddl.add(IDX_LEASES_EXEC);
        ddl.add(IDX_LEASES_CLAIM);
        ddl.add(IDX_LEASES_WORKER);
        if (this == POSTGRESQL) {
            ddl.add(IDX_LEASES_ACTIVE_PG);
        }
        ddl.add(this == POSTGRESQL ? DDL_RELATIONS_PG : DDL_RELATIONS_H2);
        ddl.add(IDX_RELATIONS_EDGE);
        ddl.add(IDX_RELATIONS_FROM);
        ddl.add(IDX_RELATIONS_TO);
        ddl.add(this == POSTGRESQL ? DDL_BLOBS_PG : DDL_BLOBS_H2);
        ddl.add(IDX_BLOBS_SHA);
        ddl.add(IDX_BLOBS_ENTITY);
        ddl.add(this == POSTGRESQL ? DDL_NODES_PG : DDL_NODES_H2);
        ddl.add(IDX_NODES_STATUS);
        ddl.add(IDX_NODES_INVITE);
        return Collections.unmodifiableList(ddl);
    }

    /**
     * Returns idempotent PostgreSQL {@code ENABLE + FORCE ROW LEVEL SECURITY}
     * and fail-closed tenant isolation policy DDL for all 7 core tables.
     * Returns an empty list for H2.
     */
    public List<String> rlsPolicyDdl() {
        if (!rowLevelSecuritySupported) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(Arrays.asList(
                RLS_ENABLE_HEADS, RLS_FORCE_HEADS, RLS_POLICY_HEADS,
                RLS_ENABLE_EVENTS, RLS_FORCE_EVENTS, RLS_POLICY_EVENTS,
                RLS_ENABLE_ENTITIES, RLS_FORCE_ENTITIES, RLS_POLICY_ENTITIES,
                RLS_ENABLE_LEASES, RLS_FORCE_LEASES, RLS_POLICY_LEASES,
                RLS_ENABLE_RELATIONS, RLS_FORCE_RELATIONS, RLS_POLICY_RELATIONS,
                RLS_ENABLE_BLOBS, RLS_FORCE_BLOBS, RLS_POLICY_BLOBS,
                RLS_ENABLE_NODES, RLS_FORCE_NODES, RLS_POLICY_NODES
        ));
    }

    /** Executes all core schema DDL statements (tables + indexes) idempotently. */
    public void executeCoreSchemaDdl(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            executeDdlConstant(statement, DDL_HEADS);
            executeDdlConstant(statement, this == POSTGRESQL ? DDL_EVENTS_PG : DDL_EVENTS_H2);
            executeDdlConstant(statement, this == POSTGRESQL ? IDX_EVENTS_IDEM_PG : IDX_EVENTS_IDEM_H2);
            executeDdlConstant(statement, IDX_EVENTS_ENTITY);
            executeDdlConstant(statement, IDX_EVENTS_EVENT_ID);
            executeDdlConstant(statement, this == POSTGRESQL ? DDL_ENTITIES_PG : DDL_ENTITIES_H2);
            executeDdlConstant(statement, IDX_ENTITIES_PAGE);
            executeDdlConstant(statement, IDX_ENTITIES_SCOPE);
            executeDdlConstant(statement, IDX_ENTITIES_TASK);
            executeDdlConstant(statement, IDX_ENTITIES_EXEC);
            executeDdlConstant(statement, IDX_ENTITIES_REF);
            if (this == POSTGRESQL) {
                executeDdlConstant(statement, IDX_ENTITIES_ACTIVE_PG);
            }
            executeDdlConstant(statement, this == POSTGRESQL ? DDL_LEASES_PG : DDL_LEASES_H2);
            executeDdlConstant(statement, IDX_LEASES_EXEC);
            executeDdlConstant(statement, IDX_LEASES_CLAIM);
            executeDdlConstant(statement, IDX_LEASES_WORKER);
            if (this == POSTGRESQL) {
                executeDdlConstant(statement, IDX_LEASES_ACTIVE_PG);
            }
            executeDdlConstant(statement, this == POSTGRESQL ? DDL_RELATIONS_PG : DDL_RELATIONS_H2);
            executeDdlConstant(statement, IDX_RELATIONS_EDGE);
            executeDdlConstant(statement, IDX_RELATIONS_FROM);
            executeDdlConstant(statement, IDX_RELATIONS_TO);
            executeDdlConstant(statement, this == POSTGRESQL ? DDL_BLOBS_PG : DDL_BLOBS_H2);
            executeDdlConstant(statement, IDX_BLOBS_SHA);
            executeDdlConstant(statement, IDX_BLOBS_ENTITY);
            executeDdlConstant(statement, this == POSTGRESQL ? DDL_NODES_PG : DDL_NODES_H2);
            executeDdlConstant(statement, IDX_NODES_STATUS);
            executeDdlConstant(statement, IDX_NODES_INVITE);
        }
    }

    /** Executes PostgreSQL {@code ENABLE + FORCE ROW LEVEL SECURITY} and tenant isolation policies. */
    public void executeRlsPolicyDdl(Connection connection) throws SQLException {
        if (!rowLevelSecuritySupported) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(RLS_ENABLE_HEADS);
            statement.execute(RLS_FORCE_HEADS);
            statement.execute(RLS_POLICY_HEADS);
            statement.execute(RLS_ENABLE_EVENTS);
            statement.execute(RLS_FORCE_EVENTS);
            statement.execute(RLS_POLICY_EVENTS);
            statement.execute(RLS_ENABLE_ENTITIES);
            statement.execute(RLS_FORCE_ENTITIES);
            statement.execute(RLS_POLICY_ENTITIES);
            statement.execute(RLS_ENABLE_LEASES);
            statement.execute(RLS_FORCE_LEASES);
            statement.execute(RLS_POLICY_LEASES);
            statement.execute(RLS_ENABLE_RELATIONS);
            statement.execute(RLS_FORCE_RELATIONS);
            statement.execute(RLS_POLICY_RELATIONS);
            statement.execute(RLS_ENABLE_BLOBS);
            statement.execute(RLS_FORCE_BLOBS);
            statement.execute(RLS_POLICY_BLOBS);
            statement.execute(RLS_ENABLE_NODES);
            statement.execute(RLS_FORCE_NODES);
            statement.execute(RLS_POLICY_NODES);
        }
    }

    // ---- Compile-time constant PreparedStatement factories ----

    PreparedStatement prepareInsertHeadIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(
                this == POSTGRESQL ? PG_INSERT_HEAD_IF_ABSENT : H2_INSERT_HEAD_IF_ABSENT);
    }

    PreparedStatement prepareInsertEvent(Connection connection) throws SQLException {
        return connection.prepareStatement(this == POSTGRESQL ? PG_INSERT_EVENT : H2_INSERT_EVENT);
    }

    PreparedStatement prepareInsertEventIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(
                this == POSTGRESQL ? PG_INSERT_EVENT_IF_ABSENT : H2_INSERT_EVENT);
    }

    PreparedStatement prepareInsertEntity(Connection connection) throws SQLException {
        return connection.prepareStatement(this == POSTGRESQL ? PG_INSERT_ENTITY : H2_INSERT_ENTITY);
    }

    PreparedStatement prepareInsertEntityIfAbsent(Connection connection) throws SQLException {
        return connection.prepareStatement(
                this == POSTGRESQL ? PG_INSERT_ENTITY_IF_ABSENT : H2_INSERT_ENTITY);
    }

    PreparedStatement prepareUpdateEntityOptimistic(Connection connection) throws SQLException {
        return connection.prepareStatement(
                this == POSTGRESQL ? PG_UPDATE_ENTITY_OPTIMISTIC : H2_UPDATE_ENTITY_OPTIMISTIC);
    }

    PreparedStatement prepareUpsertEntityPg(Connection connection) throws SQLException {
        return connection.prepareStatement(PG_UPSERT_ENTITY);
    }

    PreparedStatement prepareUpdateEntityUnconditionalH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_UPDATE_ENTITY_UNCONDITIONAL);
    }

    PreparedStatement prepareUpsertLeasePg(Connection connection) throws SQLException {
        return connection.prepareStatement(PG_UPSERT_LEASE);
    }

    PreparedStatement prepareInsertLeaseH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_INSERT_LEASE);
    }

    PreparedStatement prepareUpdateLeaseH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_UPDATE_LEASE);
    }

    PreparedStatement prepareClaimNextLeasePg(Connection connection,
                                              boolean hasScope,
                                              boolean hasNodeId) throws SQLException {
        if (hasScope && hasNodeId) {
            return connection.prepareStatement(PG_CLAIM_NEXT_LEASE_SCOPE_NODE);
        }
        if (hasScope) {
            return connection.prepareStatement(PG_CLAIM_NEXT_LEASE_SCOPE);
        }
        if (hasNodeId) {
            return connection.prepareStatement(PG_CLAIM_NEXT_LEASE_NODE);
        }
        return connection.prepareStatement(PG_CLAIM_NEXT_LEASE);
    }

    PreparedStatement prepareListReadyLeasesH2(Connection connection, boolean hasScope) throws SQLException {
        return connection.prepareStatement(hasScope ? H2_LIST_READY_LEASES_SCOPE : H2_LIST_READY_LEASES);
    }

    PreparedStatement prepareClaimLeaseRowCas(Connection connection) throws SQLException {
        return connection.prepareStatement(this == POSTGRESQL ? PG_CLAIM_LEASE_ROW_CAS : H2_CLAIM_LEASE_ROW_CAS);
    }

    PreparedStatement prepareSelectExpiredActiveLeases(Connection connection) throws SQLException {
        return connection.prepareStatement(
                this == POSTGRESQL ? PG_SELECT_EXPIRED_ACTIVE_LEASES : H2_SELECT_EXPIRED_ACTIVE_LEASES);
    }

    static boolean isRetryableLockError(SQLException error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException) {
                String sqlState = ((SQLException) current).getSQLState();
                if ("50200".equals(sqlState)
                        || "40001".equals(sqlState)
                        || "40P01".equals(sqlState)
                        || "55P03".equals(sqlState)) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    PreparedStatement prepareUpsertRelationPg(Connection connection) throws SQLException {
        return connection.prepareStatement(PG_UPSERT_RELATION);
    }

    PreparedStatement prepareInsertRelationIfAbsentPg(Connection connection) throws SQLException {
        return connection.prepareStatement(PG_INSERT_RELATION_IF_ABSENT);
    }

    PreparedStatement prepareInsertRelationH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_INSERT_RELATION);
    }

    PreparedStatement prepareUpdateRelationH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_UPDATE_RELATION);
    }

    PreparedStatement prepareUpsertBlobPg(Connection connection) throws SQLException {
        return connection.prepareStatement(PG_UPSERT_BLOB);
    }

    PreparedStatement prepareInsertBlobH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_INSERT_BLOB);
    }

    PreparedStatement prepareUpdateBlobH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_UPDATE_BLOB);
    }

    PreparedStatement prepareUpsertNodePg(Connection connection) throws SQLException {
        return connection.prepareStatement(PG_UPSERT_NODE);
    }

    PreparedStatement prepareInsertNodeH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_INSERT_NODE);
    }

    PreparedStatement prepareUpdateNodeH2(Connection connection) throws SQLException {
        return connection.prepareStatement(H2_UPDATE_NODE);
    }

    public String sqlForUpdateSkipLockedClause() {
        return skipLockedSupported ? "FOR UPDATE SKIP LOCKED" : "FOR UPDATE";
    }

    private static void executeDdlConstant(Statement statement, String sql) throws SQLException {
        try {
            statement.executeUpdate(sql);
        } catch (SQLException error) {
            if (!isSchemaObjectAlreadyExists(error)) {
                throw error;
            }
        }
    }

    static boolean isSchemaObjectAlreadyExists(SQLException error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException) {
                String sqlState = ((SQLException) current).getSQLState();
                if ("42S01".equals(sqlState)
                        || "42S11".equals(sqlState)
                        || "42710".equals(sqlState)
                        || "42P07".equals(sqlState)) {
                    return true;
                }
            }
            String message = current.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains("already exists")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    static boolean isDuplicateKey(SQLException error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SQLException) {
                String sqlState = ((SQLException) current).getSQLState();
                if (sqlState != null && sqlState.startsWith("23")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private static String safeLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
