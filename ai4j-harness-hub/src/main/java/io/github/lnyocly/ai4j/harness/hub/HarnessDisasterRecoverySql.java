package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.plugin.auth.directory.JdbcDirectoryCacheStore;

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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compile-time constant SQL statements and JDBC helper utilities for
 * {@link HarnessDisasterRecoveryService}, supporting both H2 ({@code MODE=PostgreSQL})
 * and PostgreSQL 15+ ({@code FORCE RLS}) with zero dynamic SQL construction (SpotBugs clean).
 */
final class HarnessDisasterRecoverySql {

    static final String PG_LIST_TABLES_SQL =
            "SELECT LOWER(table_name) FROM information_schema.tables WHERE table_schema = current_schema()";
    static final String H2_COUNT_HEADS_SQL = "SELECT COUNT(*) FROM ai4j_harness_heads";
    static final String H2_COUNT_ENTITIES_SQL = "SELECT COUNT(*) FROM ai4j_harness_entities";
    static final String H2_COUNT_EVENTS_SQL = "SELECT COUNT(*) FROM ai4j_harness_events";
    static final String COUNT_ENTITIES_BY_TYPE_SQL =
            "SELECT entity_type, COUNT(*) FROM ai4j_harness_entities WHERE tenant_id = ? GROUP BY entity_type";

    static final Map<String, String> H2_INSERT_BY_TABLE;

    static {
        Map<String, String> m = new LinkedHashMap<String, String>();
        m.put("ai4j_harness_heads",
                "INSERT INTO ai4j_harness_heads "
                        + "(tenant_id, harness_id, schema_version, state_version, head_seq, writer_epoch, "
                        + "holder_node_id, epoch_acquired_at, legacy_migrated_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_events",
                "INSERT INTO ai4j_harness_events "
                        + "(tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                        + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                        + "timestamp_epoch_ms, payload_json, schema_version) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_entities",
                "INSERT INTO ai4j_harness_entities "
                        + "(tenant_id, harness_id, entity_type, entity_id, entity_version, scope_key, "
                        + "task_id, execution_id, ref_id, status, updated_at, payload_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_leases",
                "INSERT INTO ai4j_harness_leases "
                        + "(tenant_id, harness_id, lease_id, execution_id, task_id, scope_key, worker_id, node_id, "
                        + "status, fencing_token, priority, required_tags_json, acquired_at, lease_expires_at, "
                        + "released_at, entity_version, updated_at, payload_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_relations",
                "INSERT INTO ai4j_harness_relations "
                        + "(tenant_id, harness_id, relation_id, scope_key, relation_type, from_kind, from_id, "
                        + "to_kind, to_id, created_by, created_at, entity_version, metadata_json, payload_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_blobs",
                "INSERT INTO ai4j_harness_blobs "
                        + "(tenant_id, harness_id, blob_id, sha256, storage_backend, storage_key, content_type, "
                        + "size_bytes, entity_type, entity_id, created_by, created_at, metadata_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_nodes",
                "INSERT INTO ai4j_harness_nodes "
                        + "(tenant_id, harness_id, node_id, topology, display_name, status, credential_token_hash, "
                        + "invite_code_hash, invite_expires_at, protocol_version, writer_epoch_at_join, last_sync_seq, "
                        + "max_concurrent_executions, active_executions, tags_json, allowed_agents_json, "
                        + "allowed_scopes_json, joined_at, last_heartbeat_at, unregistered_at, unregister_reason, "
                        + "node_version, updated_at, payload_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_watermarks",
                "INSERT INTO ai4j_harness_watermarks "
                        + "(tenant_id, harness_id, pipeline_name, last_event_seq, last_archived_before_ms, "
                        + "last_run_at, metadata_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_archive_index",
                "INSERT INTO ai4j_harness_archive_index "
                        + "(tenant_id, harness_id, entity_type, entity_id, archive_state, manifest_sha256, "
                        + "bundle_sha256, archived_at, purged_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_tenant_roles",
                "INSERT INTO ai4j_harness_tenant_roles "
                        + "(tenant_id, principal_id, role_name, department_id, granted_by, granted_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_peer_inbox",
                "INSERT INTO ai4j_harness_peer_inbox "
                        + "(tenant_id, harness_id, message_id, sender_actor_id, recipient_actor_id, topic, "
                        + "message_type, status, idempotency_key, correlation_id, reply_to_message_id, "
                        + "reply_message_id, body, payload_json, metadata_json, created_at, updated_at, "
                        + "expires_at, acknowledged_at, acknowledged_by, replied_at, replied_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_directory_depts",
                "INSERT INTO ai4j_harness_directory_depts "
                        + "(tenant_id, department_id, name, parent_department_id, path, attributes_json, synced_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)");
        m.put("ai4j_harness_directory_members",
                "INSERT INTO ai4j_harness_directory_members "
                        + "(tenant_id, principal_id, display_name, email, department_id, department_path, "
                        + "department_ids_json, auth_provider, external_id_type, external_id, status, "
                        + "synced_at, disabled_at, attributes_json) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        H2_INSERT_BY_TABLE = Collections.unmodifiableMap(m);
    }

    private HarnessDisasterRecoverySql() {
    }

    static Set<String> listExistingTables(DataSource ds, HarnessSqlDialect dialect) {
        Set<String> tables = new LinkedHashSet<String>();
        String sql = dialect == HarnessSqlDialect.POSTGRESQL
                ? PG_LIST_TABLES_SQL
                : H2ToPostgresMigrationSql.H2_LIST_TABLES_SQL;
        try (Connection conn = ds.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString(1);
                if (name != null) {
                    tables.add(name.toLowerCase(Locale.ROOT));
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed inspecting source database tables: " + ex.getMessage(), ex);
        }
        return tables;
    }

    static List<String> collectDistinctTenants(DataSource ds,
                                               HarnessSqlDialect dialect,
                                               Set<String> presentTables) {
        Set<String> tenants = new TreeSet<String>();
        try (Connection conn = ds.getConnection()) {
            for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                if (!presentTables.contains(spec.tableName)) {
                    continue;
                }
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery(spec.selectTenantsSql)) {
                    while (rs.next()) {
                        String tenantId = rs.getString(1);
                        if (tenantId != null && !tenantId.trim().isEmpty()) {
                            tenants.add(tenantId.trim());
                        }
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed enumerating tenants (" + dialect + "): " + ex.getMessage(), ex);
        }
        return new ArrayList<String>(tenants);
    }

    static List<List<Object>> readTableRowsForTenant(DataSource ds,
                                                     HarnessSqlDialect dialect,
                                                     H2ToPostgresMigrationSql.TableSpec spec,
                                                     String tenantId) {
        List<List<Object>> rows = new ArrayList<List<Object>>();
        try (Connection conn = ds.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            if (dialect == HarnessSqlDialect.POSTGRESQL) {
                conn.setAutoCommit(false);
                bindPgTenant(conn, tenantId);
            }
            try (PreparedStatement ps = conn.prepareStatement(spec.selectRowsByTenantSql)) {
                ps.setString(1, tenantId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        List<Object> row = new ArrayList<Object>(spec.columnTypes.length);
                        for (int i = 0; i < spec.columnTypes.length; i++) {
                            int col = i + 1;
                            H2ToPostgresMigrationSql.ColumnType type = spec.columnTypes[i];
                            if (type == H2ToPostgresMigrationSql.ColumnType.STRING
                                    || type == H2ToPostgresMigrationSql.ColumnType.JSON) {
                                row.add(rs.getString(col));
                            } else if (type == H2ToPostgresMigrationSql.ColumnType.INT) {
                                Object val = rs.getObject(col);
                                row.add(val == null ? null : Integer.valueOf(((Number) val).intValue()));
                            } else {
                                Object val = rs.getObject(col);
                                row.add(val == null ? null : Long.valueOf(((Number) val).longValue()));
                            }
                        }
                        rows.add(row);
                    }
                }
            } finally {
                if (dialect == HarnessSqlDialect.POSTGRESQL) {
                    rollbackQuietly(conn);
                    restoreAutoCommitQuietly(conn, originalAutoCommit);
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed reading table " + spec.tableName + ": " + ex.getMessage(), ex);
        }
        return rows;
    }

    static void initializeTargetSchema(DataSource targetDs,
                                       HarnessSqlDialect dialect,
                                       boolean includeDirectoryTables) {
        try (Connection conn = targetDs.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                dialect.executeCoreSchemaDdl(conn);
                if (dialect == HarnessSqlDialect.POSTGRESQL) {
                    dialect.executeRlsPolicyDdl(conn);
                }
                conn.commit();
            } catch (SQLException ex) {
                rollbackQuietly(conn);
                throw ex;
            } finally {
                restoreAutoCommitQuietly(conn, originalAutoCommit);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed initializing target schema: " + ex.getMessage(), ex);
        }
        new JdbcHarnessWatermarkStore(targetDs, dialect, "default", true, null, true);
        new JdbcRbacAuthorizer(targetDs, dialect, true, true);
        new JdbcPeerInboxStore(targetDs, dialect, "default", true, null, true);
        if (includeDirectoryTables) {
            new JdbcDirectoryCacheStore(targetDs, dialect, true);
        }
    }

    static void bindRowValues(PreparedStatement ps,
                              List<Object> row,
                              H2ToPostgresMigrationSql.ColumnType[] types) throws SQLException {
        for (int i = 0; i < types.length; i++) {
            int col = i + 1;
            Object raw = i < row.size() ? row.get(i) : null;
            H2ToPostgresMigrationSql.ColumnType type = types[i];
            if (type == H2ToPostgresMigrationSql.ColumnType.STRING || type == H2ToPostgresMigrationSql.ColumnType.JSON) {
                if (raw == null) {
                    ps.setNull(col, Types.VARCHAR);
                } else {
                    ps.setString(col, String.valueOf(raw));
                }
            } else if (type == H2ToPostgresMigrationSql.ColumnType.INT) {
                if (raw == null) {
                    ps.setNull(col, Types.INTEGER);
                } else {
                    ps.setInt(col, ((Number) raw).intValue());
                }
            } else {
                if (raw == null) {
                    ps.setNull(col, Types.BIGINT);
                } else {
                    ps.setLong(col, ((Number) raw).longValue());
                }
            }
        }
    }

    static void bindPgTenant(Connection conn, String tenantId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(H2ToPostgresMigrationSql.PG_SET_TENANT_SQL)) {
            ps.setString(1, tenantId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("set_config('app.tenant_id', ?, true) returned no row");
                }
            }
        }
    }

    static long querySingleLong(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    static void rollbackQuietly(Connection conn) {
        try {
            conn.rollback();
        } catch (SQLException ignored) {
            // Preserve primary failure.
        }
    }

    static void restoreAutoCommitQuietly(Connection conn, boolean originalAutoCommit) {
        try {
            if (conn.getAutoCommit() != originalAutoCommit) {
                conn.setAutoCommit(originalAutoCommit);
            }
        } catch (SQLException ignored) {
            // Preserve primary outcome.
        }
    }
}
