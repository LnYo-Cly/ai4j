package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * PostgreSQL ({@code FORCE ROW LEVEL SECURITY}) and H2 ({@code MODE=PostgreSQL}) DDL/DML
 * for Hub managed accounts (including temporary bootstrap {@code root}), durable sessions,
 * and dynamic SSO / Trusted Proxy settings.
 */
final class HubAuthSchemaSql {

    static final String TABLE_ACCOUNTS = "ai4j_harness_hub_accounts";
    static final String TABLE_SESSIONS = "ai4j_harness_hub_sessions";
    static final String TABLE_AUTH_SETTINGS = "ai4j_harness_hub_auth_settings";
    static final String TABLE_SSO_FLOWS = "ai4j_harness_hub_sso_flows";

    static final String DDL_ACCOUNTS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_hub_accounts ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "principal_id VARCHAR(255) NOT NULL, "
                    + "username VARCHAR(255) NOT NULL, "
                    + "display_name VARCHAR(255), "
                    + "email VARCHAR(255), "
                    + "password_hash VARCHAR(512) NOT NULL, "
                    + "roles_json TEXT NOT NULL, "
                    + "is_root BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "active BOOLEAN NOT NULL DEFAULT TRUE, "
                    + "created_at BIGINT NOT NULL DEFAULT 0, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, principal_id))";

    static final String IDX_ACCOUNTS_USERNAME =
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_ai4j_hub_accounts_username "
                    + "ON ai4j_harness_hub_accounts (tenant_id, username)";

    static final String DDL_SESSIONS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_hub_sessions ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "token_hash VARCHAR(64) NOT NULL, "
                    + "principal_id VARCHAR(255) NOT NULL, "
                    + "display_name VARCHAR(255), "
                    + "email VARCHAR(255), "
                    + "roles_json TEXT NOT NULL, "
                    + "auth_source VARCHAR(64) NOT NULL, "
                    + "device_id VARCHAR(255), "
                    + "issued_at BIGINT NOT NULL DEFAULT 0, "
                    + "expires_at BIGINT NOT NULL DEFAULT 0, "
                    + "revoked BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "PRIMARY KEY (tenant_id, token_hash))";

    static final String IDX_SESSIONS_PRINCIPAL =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_hub_sessions_principal "
                    + "ON ai4j_harness_hub_sessions (tenant_id, principal_id, revoked)";

    static final String DDL_AUTH_SETTINGS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_hub_auth_settings ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "settings_json TEXT NOT NULL, "
                    + "updated_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id))";

    static final String DDL_SSO_FLOWS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_hub_sso_flows ("
                    + "flow_key VARCHAR(160) NOT NULL, "
                    + "flow_kind VARCHAR(32) NOT NULL, "
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "payload_json TEXT NOT NULL, "
                    + "expires_at BIGINT NOT NULL DEFAULT 0, "
                    + "consumed BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "PRIMARY KEY (flow_key))";

    static final String IDX_SSO_FLOWS_EXPIRES =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_hub_sso_flows_expires "
                    + "ON ai4j_harness_hub_sso_flows (expires_at)";

    static final String RLS_ENABLE_ACCOUNTS = "ALTER TABLE ai4j_harness_hub_accounts ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_ACCOUNTS = "ALTER TABLE ai4j_harness_hub_accounts FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_ACCOUNTS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_hub_accounts' "
                    + "AND policyname = 'p_ai4j_hub_accounts_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_hub_accounts_tenant_isolation ON ai4j_harness_hub_accounts "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String RLS_ENABLE_SESSIONS = "ALTER TABLE ai4j_harness_hub_sessions ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_SESSIONS = "ALTER TABLE ai4j_harness_hub_sessions FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_SESSIONS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_hub_sessions' "
                    + "AND policyname = 'p_ai4j_hub_sessions_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_hub_sessions_tenant_isolation ON ai4j_harness_hub_sessions "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String RLS_ENABLE_SETTINGS = "ALTER TABLE ai4j_harness_hub_auth_settings ENABLE ROW LEVEL SECURITY";
    static final String RLS_FORCE_SETTINGS = "ALTER TABLE ai4j_harness_hub_auth_settings FORCE ROW LEVEL SECURITY";
    static final String RLS_POLICY_SETTINGS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_hub_auth_settings' "
                    + "AND policyname = 'p_ai4j_hub_auth_settings_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_hub_auth_settings_tenant_isolation ON ai4j_harness_hub_auth_settings "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String ACCOUNT_COLS =
            "tenant_id, principal_id, username, display_name, email, password_hash, roles_json, is_root, active, created_at, updated_at";

    static final String PG_UPSERT_ACCOUNT =
            "INSERT INTO ai4j_harness_hub_accounts (" + ACCOUNT_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, principal_id) DO UPDATE SET "
                    + "username = EXCLUDED.username, display_name = EXCLUDED.display_name, email = EXCLUDED.email, "
                    + "password_hash = EXCLUDED.password_hash, roles_json = EXCLUDED.roles_json, "
                    + "is_root = EXCLUDED.is_root, active = EXCLUDED.active, updated_at = EXCLUDED.updated_at";

    static final String H2_UPDATE_ACCOUNT =
            "UPDATE ai4j_harness_hub_accounts "
                    + "SET username = ?, display_name = ?, email = ?, password_hash = ?, roles_json = ?, "
                    + "is_root = ?, active = ?, updated_at = ? "
                    + "WHERE tenant_id = ? AND principal_id = ?";

    static final String H2_INSERT_ACCOUNT =
            "INSERT INTO ai4j_harness_hub_accounts (" + ACCOUNT_COLS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_SELECT_ACCOUNT_BY_PRINCIPAL =
            "SELECT " + ACCOUNT_COLS + " FROM ai4j_harness_hub_accounts WHERE tenant_id = ? AND principal_id = ?";

    static final String SQL_SELECT_ACCOUNT_BY_USERNAME =
            "SELECT " + ACCOUNT_COLS + " FROM ai4j_harness_hub_accounts WHERE tenant_id = ? AND LOWER(username) = LOWER(?)";

    static final String SQL_LIST_ACCOUNTS =
            "SELECT " + ACCOUNT_COLS + " FROM ai4j_harness_hub_accounts WHERE tenant_id = ? ORDER BY is_root DESC, username ASC";

    static final String SQL_DELETE_ACCOUNT =
            "DELETE FROM ai4j_harness_hub_accounts WHERE tenant_id = ? AND principal_id = ?";

    static final String SESSION_COLS =
            "tenant_id, token_hash, principal_id, display_name, email, roles_json, auth_source, device_id, issued_at, expires_at, revoked";

    static final String SQL_INSERT_SESSION =
            "INSERT INTO ai4j_harness_hub_sessions (" + SESSION_COLS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_SELECT_SESSION =
            "SELECT " + SESSION_COLS + " FROM ai4j_harness_hub_sessions WHERE tenant_id = ? AND token_hash = ?";

    static final String SQL_REVOKE_SESSION_BY_HASH =
            "UPDATE ai4j_harness_hub_sessions SET revoked = TRUE WHERE tenant_id = ? AND token_hash = ?";

    static final String SQL_REVOKE_SESSIONS_BY_PRINCIPAL =
            "UPDATE ai4j_harness_hub_sessions SET revoked = TRUE WHERE tenant_id = ? AND principal_id = ?";

    static final String SQL_REVOKE_SESSIONS_BY_DEVICE =
            "UPDATE ai4j_harness_hub_sessions SET revoked = TRUE WHERE tenant_id = ? AND principal_id = ? AND device_id = ?";

    static final String PG_UPSERT_SETTINGS =
            "INSERT INTO ai4j_harness_hub_auth_settings (tenant_id, settings_json, updated_at) VALUES (?, ?, ?) "
                    + "ON CONFLICT (tenant_id) DO UPDATE SET settings_json = EXCLUDED.settings_json, updated_at = EXCLUDED.updated_at";

    static final String H2_UPDATE_SETTINGS =
            "UPDATE ai4j_harness_hub_auth_settings SET settings_json = ?, updated_at = ? WHERE tenant_id = ?";

    static final String H2_INSERT_SETTINGS =
            "INSERT INTO ai4j_harness_hub_auth_settings (tenant_id, settings_json, updated_at) VALUES (?, ?, ?)";

    static final String SQL_SELECT_SETTINGS =
            "SELECT settings_json, updated_at FROM ai4j_harness_hub_auth_settings WHERE tenant_id = ?";

    static final String PG_INSERT_ACCOUNT_IF_ABSENT =
            "INSERT INTO ai4j_harness_hub_accounts (" + ACCOUNT_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, principal_id) DO NOTHING";

    static final String SQL_INSERT_SSO_FLOW =
            "INSERT INTO ai4j_harness_hub_sso_flows (flow_key, flow_kind, tenant_id, payload_json, expires_at, consumed) "
                    + "VALUES (?, ?, ?, ?, ?, FALSE)";

    static final String SQL_CONSUME_SSO_FLOW_CAS =
            "UPDATE ai4j_harness_hub_sso_flows SET consumed = TRUE "
                    + "WHERE flow_key = ? AND flow_kind = ? AND consumed = FALSE AND expires_at > ?";

    static final String SQL_SELECT_SSO_FLOW =
            "SELECT tenant_id, payload_json, expires_at, consumed FROM ai4j_harness_hub_sso_flows "
                    + "WHERE flow_key = ? AND flow_kind = ?";

    static final String SQL_PRUNE_SSO_FLOWS =
            "DELETE FROM ai4j_harness_hub_sso_flows WHERE expires_at <= ? OR consumed = TRUE";

    private HubAuthSchemaSql() {
    }

    static List<String> schemaDdlStatements(HarnessSqlDialect dialect) {
        List<String> ddl = new ArrayList<String>();
        ddl.add(DDL_ACCOUNTS);
        ddl.add(IDX_ACCOUNTS_USERNAME);
        ddl.add(DDL_SESSIONS);
        ddl.add(IDX_SESSIONS_PRINCIPAL);
        ddl.add(DDL_AUTH_SETTINGS);
        ddl.add(DDL_SSO_FLOWS);
        ddl.add(IDX_SSO_FLOWS_EXPIRES);
        if (dialect != null && dialect.supportsRowLevelSecurity()) {
            ddl.add(RLS_ENABLE_ACCOUNTS);
            ddl.add(RLS_FORCE_ACCOUNTS);
            ddl.add(RLS_POLICY_ACCOUNTS);
            ddl.add(RLS_ENABLE_SESSIONS);
            ddl.add(RLS_FORCE_SESSIONS);
            ddl.add(RLS_POLICY_SESSIONS);
            ddl.add(RLS_ENABLE_SETTINGS);
            ddl.add(RLS_FORCE_SETTINGS);
            ddl.add(RLS_POLICY_SETTINGS);
        }
        return Collections.unmodifiableList(ddl);
    }
}
