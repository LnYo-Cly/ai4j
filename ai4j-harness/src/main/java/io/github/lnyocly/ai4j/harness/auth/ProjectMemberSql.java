package io.github.lnyocly.ai4j.harness.auth;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Compile-time constant PostgreSQL and H2 DDL/DML statements for {@link JdbcProjectMemberStore}.
 * Every table enforces {@code tenant_id} partitioning and PostgreSQL {@code FORCE ROW LEVEL SECURITY}.
 */
final class ProjectMemberSql {

    static final String TABLE_MEMBERS = "ai4j_harness_project_members";
    static final String TABLE_INVITES = "ai4j_harness_project_invites";
    static final String TABLE_DEVICE_BINDINGS = "ai4j_harness_project_device_bindings";
    static final String TABLE_BINDING_SPECS = "ai4j_harness_project_binding_specs";

    // ---- DDL ----

    static final String DDL_MEMBERS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_project_members ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "project_id VARCHAR(255) NOT NULL, "
                    + "principal_id VARCHAR(255) NOT NULL, "
                    + "display_name VARCHAR(255), "
                    + "email VARCHAR(255), "
                    + "role_name VARCHAR(64) NOT NULL, "
                    + "status VARCHAR(64) NOT NULL, "
                    + "invite_id VARCHAR(255), "
                    + "grant_generation BIGINT NOT NULL DEFAULT 1, "
                    + "invited_by VARCHAR(255), "
                    + "approved_by VARCHAR(255), "
                    + "approved_at BIGINT NOT NULL DEFAULT 0, "
                    + "revoked_by VARCHAR(255), "
                    + "revoked_at BIGINT NOT NULL DEFAULT 0, "
                    + "revoke_reason VARCHAR(512), "
                    + "joined_at BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "version BIGINT NOT NULL DEFAULT 1, "
                    + "PRIMARY KEY (tenant_id, project_id, principal_id))";

    static final String IDX_MEMBERS_PRINCIPAL =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_proj_members_principal "
                    + "ON ai4j_harness_project_members (tenant_id, principal_id, status)";

    static final String DDL_INVITES =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_project_invites ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "invite_id VARCHAR(255) NOT NULL, "
                    + "project_id VARCHAR(255) NOT NULL, "
                    + "role_name VARCHAR(64) NOT NULL, "
                    + "target_principal_id VARCHAR(255), "
                    + "requires_approval BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "status VARCHAR(64) NOT NULL, "
                    + "token_hash VARCHAR(64) NOT NULL, "
                    + "invited_by VARCHAR(255), "
                    + "created_at BIGINT NOT NULL DEFAULT 0, "
                    + "expires_at BIGINT NOT NULL DEFAULT 0, "
                    + "accepted_by VARCHAR(255), "
                    + "accepted_at BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "version BIGINT NOT NULL DEFAULT 1, "
                    + "PRIMARY KEY (tenant_id, invite_id))";

    static final String IDX_INVITES_TOKEN =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_harness_proj_invites_token "
                    + "ON ai4j_harness_project_invites (tenant_id, token_hash)";

    static final String IDX_INVITES_PROJECT =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_proj_invites_project "
                    + "ON ai4j_harness_project_invites (tenant_id, project_id, status)";

    static final String DDL_DEVICE_BINDINGS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_project_device_bindings ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "project_id VARCHAR(255) NOT NULL, "
                    + "node_id VARCHAR(255) NOT NULL, "
                    + "owner_principal_id VARCHAR(255) NOT NULL, "
                    + "blocked BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "block_reason VARCHAR(512), "
                    + "bound_at BIGINT NOT NULL DEFAULT 0, "
                    + "blocked_at BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, project_id, node_id))";

    static final String IDX_DEVICE_OWNER =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_proj_dev_owner "
                    + "ON ai4j_harness_project_device_bindings (tenant_id, project_id, owner_principal_id)";

    static final String IDX_DEVICE_NODE =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_proj_dev_node "
                    + "ON ai4j_harness_project_device_bindings (tenant_id, node_id, blocked)";

    static final String DDL_BINDING_SPECS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_project_binding_specs ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "project_id VARCHAR(255) NOT NULL, "
                    + "center_id VARCHAR(255), "
                    + "allowed_repo_remotes_json JSONB, "
                    + "repo_fingerprint VARCHAR(255), "
                    + "approval_required BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, project_id))";

    static final String DDL_BINDING_SPECS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_project_binding_specs ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "project_id VARCHAR(255) NOT NULL, "
                    + "center_id VARCHAR(255), "
                    + "allowed_repo_remotes_json TEXT, "
                    + "repo_fingerprint VARCHAR(255), "
                    + "approval_required BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, project_id))";

    // ---- PG FORCE RLS ----

    static final String RLS_ENABLE_MEMBERS = "ALTER TABLE ai4j_harness_project_members ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_MEMBERS = "ALTER TABLE ai4j_harness_project_members FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_MEMBERS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_project_members' "
                    + "AND policyname = 'p_ai4j_harness_project_members_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_project_members_tenant_isolation ON ai4j_harness_project_members "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String RLS_ENABLE_INVITES = "ALTER TABLE ai4j_harness_project_invites ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_INVITES = "ALTER TABLE ai4j_harness_project_invites FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_INVITES =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_project_invites' "
                    + "AND policyname = 'p_ai4j_harness_project_invites_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_project_invites_tenant_isolation ON ai4j_harness_project_invites "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String RLS_ENABLE_DEVICES = "ALTER TABLE ai4j_harness_project_device_bindings ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_DEVICES = "ALTER TABLE ai4j_harness_project_device_bindings FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_DEVICES =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_project_device_bindings' "
                    + "AND policyname = 'p_ai4j_harness_project_device_bindings_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_project_device_bindings_tenant_isolation "
                    + "ON ai4j_harness_project_device_bindings "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String RLS_ENABLE_SPECS = "ALTER TABLE ai4j_harness_project_binding_specs ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_SPECS = "ALTER TABLE ai4j_harness_project_binding_specs FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_SPECS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_project_binding_specs' "
                    + "AND policyname = 'p_ai4j_harness_project_binding_specs_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_project_binding_specs_tenant_isolation "
                    + "ON ai4j_harness_project_binding_specs "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String PG_CHECK_FORCE_RLS =
            "SELECT COUNT(*) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = current_schema() "
                    + "AND c.relname IN ('ai4j_harness_project_members','ai4j_harness_project_invites',"
                    + "'ai4j_harness_project_device_bindings','ai4j_harness_project_binding_specs') "
                    + "AND c.relrowsecurity = true AND c.relforcerowsecurity = true";

    static final String PG_CHECK_POLICIES =
            "SELECT COUNT(*) FROM pg_policies "
                    + "WHERE schemaname = current_schema() "
                    + "AND tablename IN ('ai4j_harness_project_members','ai4j_harness_project_invites',"
                    + "'ai4j_harness_project_device_bindings','ai4j_harness_project_binding_specs')";

    // ---- DML: Invites ----

    static final String SQL_INSERT_INVITE =
            "INSERT INTO ai4j_harness_project_invites "
                    + "(tenant_id, invite_id, project_id, role_name, target_principal_id, requires_approval, "
                    + "status, token_hash, invited_by, created_at, expires_at, accepted_by, accepted_at, updated_at, version) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String INVITE_COLS =
            "tenant_id, invite_id, project_id, role_name, target_principal_id, requires_approval, "
                    + "status, token_hash, invited_by, created_at, expires_at, accepted_by, accepted_at, updated_at, version";

    static final String SQL_SELECT_INVITE_BY_ID =
            "SELECT " + INVITE_COLS + " FROM ai4j_harness_project_invites WHERE tenant_id = ? AND invite_id = ?";

    static final String SQL_SELECT_INVITE_BY_TOKEN =
            "SELECT " + INVITE_COLS + " FROM ai4j_harness_project_invites WHERE tenant_id = ? AND token_hash = ?";

    static final String SQL_SELECT_INVITE_BY_TOKEN_FOR_UPDATE =
            "SELECT " + INVITE_COLS + " FROM ai4j_harness_project_invites WHERE tenant_id = ? AND token_hash = ? FOR UPDATE";

    static final String SQL_CONSUME_INVITE_CAS =
            "UPDATE ai4j_harness_project_invites "
                    + "SET status = 'ACCEPTED', accepted_by = ?, accepted_at = ?, updated_at = ?, version = version + 1 "
                    + "WHERE tenant_id = ? AND invite_id = ? AND status = 'PENDING'";

    static final String SQL_REVOKE_PENDING_INVITES =
            "UPDATE ai4j_harness_project_invites "
                    + "SET status = 'REVOKED', updated_at = ?, version = version + 1 "
                    + "WHERE tenant_id = ? AND project_id = ? AND target_principal_id = ? AND status = 'PENDING'";

    // ---- DML: Members ----

    static final String MEMBER_COLS =
            "tenant_id, project_id, principal_id, display_name, email, role_name, status, invite_id, "
                    + "grant_generation, invited_by, approved_by, approved_at, revoked_by, revoked_at, "
                    + "revoke_reason, joined_at, updated_at, version";

    static final String PG_UPSERT_MEMBER =
            "INSERT INTO ai4j_harness_project_members (" + MEMBER_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, project_id, principal_id) DO UPDATE SET "
                    + "display_name = EXCLUDED.display_name, email = EXCLUDED.email, role_name = EXCLUDED.role_name, "
                    + "status = EXCLUDED.status, invite_id = EXCLUDED.invite_id, "
                    + "grant_generation = EXCLUDED.grant_generation, invited_by = EXCLUDED.invited_by, "
                    + "approved_by = EXCLUDED.approved_by, approved_at = EXCLUDED.approved_at, "
                    + "revoked_by = EXCLUDED.revoked_by, revoked_at = EXCLUDED.revoked_at, "
                    + "revoke_reason = EXCLUDED.revoke_reason, joined_at = EXCLUDED.joined_at, "
                    + "updated_at = EXCLUDED.updated_at, version = EXCLUDED.version";

    static final String H2_UPDATE_MEMBER =
            "UPDATE ai4j_harness_project_members "
                    + "SET display_name = ?, email = ?, role_name = ?, status = ?, invite_id = ?, "
                    + "grant_generation = ?, invited_by = ?, approved_by = ?, approved_at = ?, "
                    + "revoked_by = ?, revoked_at = ?, revoke_reason = ?, joined_at = ?, updated_at = ?, version = ? "
                    + "WHERE tenant_id = ? AND project_id = ? AND principal_id = ?";

    static final String H2_INSERT_MEMBER =
            "INSERT INTO ai4j_harness_project_members (" + MEMBER_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_SELECT_MEMBER =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_project_members "
                    + "WHERE tenant_id = ? AND project_id = ? AND principal_id = ?";

    static final String SQL_SELECT_MEMBER_FOR_UPDATE =
            SQL_SELECT_MEMBER + " FOR UPDATE";

    static final String SQL_LIST_MEMBERS_BY_PROJECT =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_project_members "
                    + "WHERE tenant_id = ? AND project_id = ? ORDER BY principal_id ASC";

    static final String SQL_LIST_MEMBERS_BY_PRINCIPAL =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_project_members "
                    + "WHERE tenant_id = ? AND principal_id = ? ORDER BY project_id ASC";

    // ---- DML: Device Bindings ----

    static final String DEVICE_COLS =
            "tenant_id, project_id, node_id, owner_principal_id, blocked, block_reason, bound_at, blocked_at, updated_at";

    static final String PG_UPSERT_DEVICE =
            "INSERT INTO ai4j_harness_project_device_bindings (" + DEVICE_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, project_id, node_id) DO UPDATE SET "
                    + "owner_principal_id = EXCLUDED.owner_principal_id, blocked = EXCLUDED.blocked, "
                    + "block_reason = EXCLUDED.block_reason, bound_at = EXCLUDED.bound_at, "
                    + "blocked_at = EXCLUDED.blocked_at, updated_at = EXCLUDED.updated_at";

    static final String H2_UPDATE_DEVICE =
            "UPDATE ai4j_harness_project_device_bindings "
                    + "SET owner_principal_id = ?, blocked = ?, block_reason = ?, bound_at = ?, blocked_at = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND project_id = ? AND node_id = ?";

    static final String H2_INSERT_DEVICE =
            "INSERT INTO ai4j_harness_project_device_bindings (" + DEVICE_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_SELECT_DEVICE =
            "SELECT " + DEVICE_COLS + " FROM ai4j_harness_project_device_bindings "
                    + "WHERE tenant_id = ? AND project_id = ? AND node_id = ?";

    static final String SQL_LIST_DEVICES_BY_OWNER =
            "SELECT " + DEVICE_COLS + " FROM ai4j_harness_project_device_bindings "
                    + "WHERE tenant_id = ? AND project_id = ? AND owner_principal_id = ? ORDER BY node_id ASC";

    static final String SQL_LIST_DEVICES_BY_NODE =
            "SELECT " + DEVICE_COLS + " FROM ai4j_harness_project_device_bindings "
                    + "WHERE tenant_id = ? AND node_id = ? ORDER BY project_id ASC";

    static final String SQL_BLOCK_DEVICES_BY_OWNER =
            "UPDATE ai4j_harness_project_device_bindings "
                    + "SET blocked = TRUE, block_reason = ?, blocked_at = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND project_id = ? AND owner_principal_id = ?";

    // ---- DML: Binding Specs ----

    static final String PG_UPSERT_SPEC =
            "INSERT INTO ai4j_harness_project_binding_specs "
                    + "(tenant_id, project_id, center_id, allowed_repo_remotes_json, repo_fingerprint, approval_required, updated_at) "
                    + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, project_id) DO UPDATE SET "
                    + "center_id = EXCLUDED.center_id, allowed_repo_remotes_json = EXCLUDED.allowed_repo_remotes_json, "
                    + "repo_fingerprint = EXCLUDED.repo_fingerprint, approval_required = EXCLUDED.approval_required, "
                    + "updated_at = EXCLUDED.updated_at";

    static final String H2_UPDATE_SPEC =
            "UPDATE ai4j_harness_project_binding_specs "
                    + "SET center_id = ?, allowed_repo_remotes_json = ?, repo_fingerprint = ?, approval_required = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND project_id = ?";

    static final String H2_INSERT_SPEC =
            "INSERT INTO ai4j_harness_project_binding_specs "
                    + "(tenant_id, project_id, center_id, allowed_repo_remotes_json, repo_fingerprint, approval_required, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_SELECT_SPEC =
            "SELECT tenant_id, project_id, center_id, allowed_repo_remotes_json, repo_fingerprint, approval_required, updated_at "
                    + "FROM ai4j_harness_project_binding_specs WHERE tenant_id = ? AND project_id = ?";

    static final String SQL_LIST_PROJECT_IDS =
            "SELECT project_id FROM ai4j_harness_project_members WHERE tenant_id = ? "
                    + "UNION "
                    + "SELECT project_id FROM ai4j_harness_project_binding_specs WHERE tenant_id = ? "
                    + "ORDER BY project_id ASC";

    private ProjectMemberSql() {
    }

    static List<String> schemaDdlStatements(HarnessSqlDialect dialect) {
        List<String> ddl = new ArrayList<String>();
        ddl.add(DDL_MEMBERS);
        ddl.add(IDX_MEMBERS_PRINCIPAL);
        ddl.add(DDL_INVITES);
        ddl.add(IDX_INVITES_TOKEN);
        ddl.add(IDX_INVITES_PROJECT);
        ddl.add(DDL_DEVICE_BINDINGS);
        ddl.add(IDX_DEVICE_OWNER);
        ddl.add(IDX_DEVICE_NODE);
        ddl.add(dialect == HarnessSqlDialect.POSTGRESQL ? DDL_BINDING_SPECS_PG : DDL_BINDING_SPECS_H2);
        if (dialect != null && dialect.supportsRowLevelSecurity()) {
            ddl.add(RLS_ENABLE_MEMBERS);
            ddl.add(RLS_FORCE_MEMBERS);
            ddl.add(RLS_POLICY_MEMBERS);
            ddl.add(RLS_ENABLE_INVITES);
            ddl.add(RLS_FORCE_INVITES);
            ddl.add(RLS_POLICY_INVITES);
            ddl.add(RLS_ENABLE_DEVICES);
            ddl.add(RLS_FORCE_DEVICES);
            ddl.add(RLS_POLICY_DEVICES);
            ddl.add(RLS_ENABLE_SPECS);
            ddl.add(RLS_FORCE_SPECS);
            ddl.add(RLS_POLICY_SPECS);
        }
        return Collections.unmodifiableList(ddl);
    }
}
