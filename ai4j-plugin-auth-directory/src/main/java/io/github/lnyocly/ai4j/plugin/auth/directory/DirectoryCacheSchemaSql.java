package io.github.lnyocly.ai4j.plugin.auth.directory;

/**
 * Constant DDL, PostgreSQL {@code FORCE ROW LEVEL SECURITY} policies, and DML statements
 * for {@link JdbcDirectoryCacheStore}.
 */
final class DirectoryCacheSchemaSql {

    static final String TABLE_DEPTS = "ai4j_harness_directory_depts";
    static final String TABLE_MEMBERS = "ai4j_harness_directory_members";

    static final String DDL_DEPTS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_directory_depts ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "department_id VARCHAR(255) NOT NULL, "
                    + "name VARCHAR(255) NOT NULL, "
                    + "parent_department_id VARCHAR(255), "
                    + "path VARCHAR(1024) NOT NULL, "
                    + "attributes_json JSONB, "
                    + "synced_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, department_id))";

    static final String DDL_DEPTS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_directory_depts ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "department_id VARCHAR(255) NOT NULL, "
                    + "name VARCHAR(255) NOT NULL, "
                    + "parent_department_id VARCHAR(255), "
                    + "path VARCHAR(1024) NOT NULL, "
                    + "attributes_json TEXT, "
                    + "synced_at BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (tenant_id, department_id))";

    static final String IDX_DEPTS_PARENT =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_dir_depts_parent "
                    + "ON ai4j_harness_directory_depts (tenant_id, parent_department_id)";

    static final String DDL_MEMBERS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_directory_members ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "principal_id VARCHAR(255) NOT NULL, "
                    + "display_name VARCHAR(255) NOT NULL, "
                    + "email VARCHAR(255), "
                    + "department_id VARCHAR(255), "
                    + "department_path VARCHAR(1024), "
                    + "department_ids_json JSONB, "
                    + "auth_provider VARCHAR(64), "
                    + "external_id_type VARCHAR(64), "
                    + "external_id VARCHAR(255), "
                    + "status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE', "
                    + "synced_at BIGINT NOT NULL DEFAULT 0, "
                    + "disabled_at BIGINT NOT NULL DEFAULT 0, "
                    + "attributes_json JSONB, "
                    + "PRIMARY KEY (tenant_id, principal_id))";

    static final String DDL_MEMBERS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_directory_members ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "principal_id VARCHAR(255) NOT NULL, "
                    + "display_name VARCHAR(255) NOT NULL, "
                    + "email VARCHAR(255), "
                    + "department_id VARCHAR(255), "
                    + "department_path VARCHAR(1024), "
                    + "department_ids_json TEXT, "
                    + "auth_provider VARCHAR(64), "
                    + "external_id_type VARCHAR(64), "
                    + "external_id VARCHAR(255), "
                    + "status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE', "
                    + "synced_at BIGINT NOT NULL DEFAULT 0, "
                    + "disabled_at BIGINT NOT NULL DEFAULT 0, "
                    + "attributes_json TEXT, "
                    + "PRIMARY KEY (tenant_id, principal_id))";

    static final String IDX_MEMBERS_STATUS =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_dir_members_status "
                    + "ON ai4j_harness_directory_members (tenant_id, status)";

    static final String IDX_MEMBERS_DEPT =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_dir_members_dept "
                    + "ON ai4j_harness_directory_members (tenant_id, department_id, status)";

    static final String RLS_ENABLE_DEPTS =
            "ALTER TABLE ai4j_harness_directory_depts ENABLE ROW LEVEL SECURITY";

    static final String RLS_FORCE_DEPTS =
            "ALTER TABLE ai4j_harness_directory_depts FORCE ROW LEVEL SECURITY";

    static final String RLS_POLICY_DEPTS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_directory_depts' "
                    + "AND policyname = 'p_ai4j_harness_directory_depts_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_directory_depts_tenant_isolation "
                    + "ON ai4j_harness_directory_depts "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String RLS_ENABLE_MEMBERS =
            "ALTER TABLE ai4j_harness_directory_members ENABLE ROW LEVEL SECURITY";

    static final String RLS_FORCE_MEMBERS =
            "ALTER TABLE ai4j_harness_directory_members FORCE ROW LEVEL SECURITY";

    static final String RLS_POLICY_MEMBERS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_directory_members' "
                    + "AND policyname = 'p_ai4j_harness_directory_members_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_directory_members_tenant_isolation "
                    + "ON ai4j_harness_directory_members "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    static final String PG_CHECK_FORCE_RLS =
            "SELECT COUNT(*) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = current_schema() "
                    + "AND c.relname IN ('ai4j_harness_directory_depts', 'ai4j_harness_directory_members') "
                    + "AND c.relrowsecurity = true AND c.relforcerowsecurity = true";

    static final String PG_CHECK_POLICIES =
            "SELECT COUNT(*) FROM pg_policies "
                    + "WHERE schemaname = current_schema() "
                    + "AND ((tablename = 'ai4j_harness_directory_depts' "
                    + "      AND policyname = 'p_ai4j_harness_directory_depts_tenant_isolation') "
                    + "  OR (tablename = 'ai4j_harness_directory_members' "
                    + "      AND policyname = 'p_ai4j_harness_directory_members_tenant_isolation'))";

    static final String MEMBER_COLS =
            "tenant_id, principal_id, display_name, email, department_id, department_path, "
                    + "department_ids_json, auth_provider, external_id_type, external_id, "
                    + "status, synced_at, disabled_at, attributes_json";

    static final String SQL_FIND_MEMBER_ACTIVE =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_directory_members "
                    + "WHERE tenant_id = ? AND principal_id = ? AND status = 'ACTIVE'";

    static final String SQL_FIND_MEMBER_ANY =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_directory_members "
                    + "WHERE tenant_id = ? AND principal_id = ?";

    static final String SQL_LIST_MEMBERS_ACTIVE =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_directory_members "
                    + "WHERE tenant_id = ? AND status = 'ACTIVE' ORDER BY principal_id";

    static final String SQL_LIST_MEMBERS_ANY =
            "SELECT " + MEMBER_COLS + " FROM ai4j_harness_directory_members "
                    + "WHERE tenant_id = ? ORDER BY principal_id";

    static final String SQL_FIND_DEPT =
            "SELECT tenant_id, department_id, name, parent_department_id, path, attributes_json "
                    + "FROM ai4j_harness_directory_depts WHERE tenant_id = ? AND department_id = ?";

    static final String SQL_LIST_DEPTS =
            "SELECT tenant_id, department_id, name, parent_department_id, path, attributes_json "
                    + "FROM ai4j_harness_directory_depts WHERE tenant_id = ? ORDER BY path, department_id";

    static final String SQL_LAST_SYNCED_DEPTS =
            "SELECT COALESCE(MAX(synced_at), 0) FROM ai4j_harness_directory_depts WHERE tenant_id = ?";

    static final String SQL_LAST_SYNCED_MEMBERS =
            "SELECT COALESCE(MAX(synced_at), 0) FROM ai4j_harness_directory_members WHERE tenant_id = ?";

    static final String SQL_DELETE_TENANT_DEPTS =
            "DELETE FROM ai4j_harness_directory_depts WHERE tenant_id = ?";

    static final String SQL_DELETE_TENANT_MEMBERS =
            "DELETE FROM ai4j_harness_directory_members WHERE tenant_id = ?";

    static final String PG_INSERT_DEPT =
            "INSERT INTO ai4j_harness_directory_depts "
                    + "(tenant_id, department_id, name, parent_department_id, path, attributes_json, synced_at) "
                    + "VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?) "
                    + "ON CONFLICT (tenant_id, department_id) DO UPDATE SET "
                    + "name = EXCLUDED.name, "
                    + "parent_department_id = EXCLUDED.parent_department_id, "
                    + "path = EXCLUDED.path, "
                    + "attributes_json = EXCLUDED.attributes_json, "
                    + "synced_at = EXCLUDED.synced_at";

    static final String H2_INSERT_DEPT =
            "INSERT INTO ai4j_harness_directory_depts "
                    + "(tenant_id, department_id, name, parent_department_id, path, attributes_json, synced_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)";

    static final String PG_UPSERT_MEMBER =
            "INSERT INTO ai4j_harness_directory_members "
                    + "(" + MEMBER_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, principal_id) DO UPDATE SET "
                    + "display_name = EXCLUDED.display_name, "
                    + "email = EXCLUDED.email, "
                    + "department_id = EXCLUDED.department_id, "
                    + "department_path = EXCLUDED.department_path, "
                    + "department_ids_json = EXCLUDED.department_ids_json, "
                    + "auth_provider = EXCLUDED.auth_provider, "
                    + "external_id_type = EXCLUDED.external_id_type, "
                    + "external_id = EXCLUDED.external_id, "
                    + "status = EXCLUDED.status, "
                    + "synced_at = EXCLUDED.synced_at, "
                    + "disabled_at = EXCLUDED.disabled_at, "
                    + "attributes_json = EXCLUDED.attributes_json";

    static final String H2_UPDATE_MEMBER =
            "UPDATE ai4j_harness_directory_members SET "
                    + "display_name = ?, email = ?, department_id = ?, department_path = ?, "
                    + "department_ids_json = ?, auth_provider = ?, external_id_type = ?, external_id = ?, "
                    + "status = ?, synced_at = ?, disabled_at = ?, attributes_json = ? "
                    + "WHERE tenant_id = ? AND principal_id = ?";

    static final String H2_INSERT_MEMBER =
            "INSERT INTO ai4j_harness_directory_members "
                    + "(" + MEMBER_COLS + ") "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String SQL_DISABLE_MEMBER =
            "UPDATE ai4j_harness_directory_members "
                    + "SET status = 'DISABLED', disabled_at = ?, synced_at = ? "
                    + "WHERE tenant_id = ? AND principal_id = ?";

    static final String SQL_COUNT_DISABLED_MEMBERS =
            "SELECT COUNT(*) FROM ai4j_harness_directory_members "
                    + "WHERE tenant_id = ? AND status = 'DISABLED'";

    private DirectoryCacheSchemaSql() {
    }
}
