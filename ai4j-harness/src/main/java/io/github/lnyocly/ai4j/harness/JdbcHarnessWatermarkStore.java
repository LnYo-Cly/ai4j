package io.github.lnyocly.ai4j.harness;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Multi-tenant JDBC store for {@code ai4j_harness_watermarks} and
 * {@code ai4j_harness_archive_index} with PostgreSQL {@code ENABLE + FORCE ROW LEVEL SECURITY}
 * and H2 compatibility.
 *
 * <p>Every read and write executes inside {@link TenantContext#executeInTransaction}
 * with fail-closed tenant resolution when {@code requireTenantContext=true}.</p>
 */
public final class JdbcHarnessWatermarkStore {

    public static final String TABLE_WATERMARKS = "ai4j_harness_watermarks";
    public static final String TABLE_ARCHIVE_INDEX = "ai4j_harness_archive_index";

    public static final String POLICY_WATERMARKS = "p_ai4j_harness_watermarks_tenant_isolation";
    public static final String POLICY_ARCHIVE_INDEX = "p_ai4j_harness_archive_index_tenant_isolation";

    public static final String PIPELINE_DISTILLATION = "distillation";
    public static final String PIPELINE_COLD_ARCHIVE = "cold_archive";

    // ---- DDL ----

    private static final String DDL_WATERMARKS_PG =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_watermarks ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "pipeline_name VARCHAR(128) NOT NULL, "
                    + "last_event_seq BIGINT NOT NULL DEFAULT 0, "
                    + "last_archived_before_ms BIGINT NOT NULL DEFAULT 0, "
                    + "last_run_at BIGINT NOT NULL DEFAULT 0, "
                    + "metadata_json JSONB, "
                    + "PRIMARY KEY (tenant_id, harness_id, pipeline_name))";

    private static final String DDL_WATERMARKS_H2 =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_watermarks ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "pipeline_name VARCHAR(128) NOT NULL, "
                    + "last_event_seq BIGINT NOT NULL DEFAULT 0, "
                    + "last_archived_before_ms BIGINT NOT NULL DEFAULT 0, "
                    + "last_run_at BIGINT NOT NULL DEFAULT 0, "
                    + "metadata_json TEXT, "
                    + "PRIMARY KEY (tenant_id, harness_id, pipeline_name))";

    private static final String DDL_ARCHIVE_INDEX =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_archive_index ("
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "harness_id VARCHAR(255) NOT NULL, "
                    + "entity_type VARCHAR(128) NOT NULL, "
                    + "entity_id VARCHAR(255) NOT NULL, "
                    + "archive_state VARCHAR(32) NOT NULL, "
                    + "manifest_sha256 VARCHAR(64) NOT NULL, "
                    + "bundle_sha256 VARCHAR(64) NOT NULL, "
                    + "archived_at BIGINT NOT NULL DEFAULT 0, "
                    + "purged_at BIGINT, "
                    + "PRIMARY KEY (tenant_id, harness_id, entity_type, entity_id))";

    private static final String IDX_ARCHIVE_INDEX_STATE =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_archive_index_state "
                    + "ON ai4j_harness_archive_index (tenant_id, harness_id, archive_state, archived_at)";

    private static final String IDX_ARCHIVE_INDEX_MANIFEST =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_archive_index_manifest "
                    + "ON ai4j_harness_archive_index (tenant_id, harness_id, manifest_sha256)";

    // ---- PG FORCE RLS DDL ----

    private static final String RLS_ENABLE_WATERMARKS =
            "ALTER TABLE ai4j_harness_watermarks ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_WATERMARKS =
            "ALTER TABLE ai4j_harness_watermarks FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_WATERMARKS =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_watermarks' "
                    + "AND policyname = 'p_ai4j_harness_watermarks_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_watermarks_tenant_isolation ON ai4j_harness_watermarks "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String RLS_ENABLE_ARCHIVE_INDEX =
            "ALTER TABLE ai4j_harness_archive_index ENABLE ROW LEVEL SECURITY";
    private static final String RLS_FORCE_ARCHIVE_INDEX =
            "ALTER TABLE ai4j_harness_archive_index FORCE ROW LEVEL SECURITY";
    private static final String RLS_POLICY_ARCHIVE_INDEX =
            "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE schemaname = current_schema() "
                    + "AND tablename = 'ai4j_harness_archive_index' "
                    + "AND policyname = 'p_ai4j_harness_archive_index_tenant_isolation') "
                    + "THEN CREATE POLICY p_ai4j_harness_archive_index_tenant_isolation ON ai4j_harness_archive_index "
                    + "USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')) "
                    + "WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')); END IF; END $$";

    private static final String PG_CHECK_FORCE_RLS =
            "SELECT COUNT(*) FROM pg_class c "
                    + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                    + "WHERE n.nspname = current_schema() "
                    + "AND c.relname IN ('ai4j_harness_watermarks', 'ai4j_harness_archive_index') "
                    + "AND c.relrowsecurity = true AND c.relforcerowsecurity = true";

    private static final String PG_CHECK_POLICIES =
            "SELECT COUNT(*) FROM pg_policies "
                    + "WHERE schemaname = current_schema() "
                    + "AND ("
                    + "(tablename = 'ai4j_harness_watermarks' "
                    + "AND policyname = 'p_ai4j_harness_watermarks_tenant_isolation') OR "
                    + "(tablename = 'ai4j_harness_archive_index' "
                    + "AND policyname = 'p_ai4j_harness_archive_index_tenant_isolation'))";

    // ---- Watermark DML ----

    private static final String SQL_WM_GET =
            "SELECT tenant_id, harness_id, pipeline_name, last_event_seq, "
                    + "last_archived_before_ms, last_run_at, metadata_json "
                    + "FROM ai4j_harness_watermarks "
                    + "WHERE tenant_id = ? AND harness_id = ? AND pipeline_name = ?";

    private static final String SQL_WM_LIST =
            "SELECT tenant_id, harness_id, pipeline_name, last_event_seq, "
                    + "last_archived_before_ms, last_run_at, metadata_json "
                    + "FROM ai4j_harness_watermarks "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY pipeline_name ASC";

    private static final String PG_WM_UPSERT =
            "INSERT INTO ai4j_harness_watermarks "
                    + "(tenant_id, harness_id, pipeline_name, last_event_seq, "
                    + "last_archived_before_ms, last_run_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) "
                    + "ON CONFLICT (tenant_id, harness_id, pipeline_name) DO UPDATE SET "
                    + "last_event_seq = EXCLUDED.last_event_seq, "
                    + "last_archived_before_ms = EXCLUDED.last_archived_before_ms, "
                    + "last_run_at = EXCLUDED.last_run_at, "
                    + "metadata_json = EXCLUDED.metadata_json";

    private static final String H2_WM_UPDATE =
            "UPDATE ai4j_harness_watermarks "
                    + "SET last_event_seq = ?, last_archived_before_ms = ?, last_run_at = ?, metadata_json = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND pipeline_name = ?";

    private static final String H2_WM_INSERT =
            "INSERT INTO ai4j_harness_watermarks "
                    + "(tenant_id, harness_id, pipeline_name, last_event_seq, "
                    + "last_archived_before_ms, last_run_at, metadata_json) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)";

    // ---- Archive Index DML ----

    private static final String ARCHIVE_COLS =
            "tenant_id, harness_id, entity_type, entity_id, archive_state, "
                    + "manifest_sha256, bundle_sha256, archived_at, purged_at";

    private static final String SQL_ARCH_GET =
            "SELECT " + ARCHIVE_COLS + " FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String SQL_ARCH_LIST_ALL =
            "SELECT " + ARCHIVE_COLS + " FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? "
                    + "ORDER BY archived_at DESC, entity_type ASC, entity_id ASC";

    private static final String SQL_ARCH_LIST_STATE =
            "SELECT " + ARCHIVE_COLS + " FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? AND archive_state = ? "
                    + "ORDER BY archived_at DESC, entity_type ASC, entity_id ASC";

    private static final String SQL_ARCH_LIST_MANIFEST =
            "SELECT " + ARCHIVE_COLS + " FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? AND manifest_sha256 = ? "
                    + "ORDER BY entity_type ASC, entity_id ASC";

    private static final String SQL_ARCH_DISTINCT_MANIFESTS_STATE =
            "SELECT DISTINCT manifest_sha256 FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? AND archive_state = ? "
                    + "ORDER BY manifest_sha256 ASC";

    private static final String PG_ARCH_UPSERT =
            "INSERT INTO ai4j_harness_archive_index "
                    + "(tenant_id, harness_id, entity_type, entity_id, archive_state, "
                    + "manifest_sha256, bundle_sha256, archived_at, purged_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (tenant_id, harness_id, entity_type, entity_id) DO UPDATE SET "
                    + "archive_state = EXCLUDED.archive_state, "
                    + "manifest_sha256 = EXCLUDED.manifest_sha256, "
                    + "bundle_sha256 = EXCLUDED.bundle_sha256, "
                    + "archived_at = EXCLUDED.archived_at, "
                    + "purged_at = EXCLUDED.purged_at";

    private static final String H2_ARCH_UPDATE =
            "UPDATE ai4j_harness_archive_index "
                    + "SET archive_state = ?, manifest_sha256 = ?, bundle_sha256 = ?, "
                    + "archived_at = ?, purged_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String H2_ARCH_INSERT =
            "INSERT INTO ai4j_harness_archive_index "
                    + "(tenant_id, harness_id, entity_type, entity_id, archive_state, "
                    + "manifest_sha256, bundle_sha256, archived_at, purged_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_ARCH_MARK_PURGED =
            "UPDATE ai4j_harness_archive_index "
                    + "SET archive_state = 'PURGED', purged_at = ? "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ? "
                    + "AND archive_state = 'ARCHIVED' AND manifest_sha256 = ?";

    private static final String SQL_ARCH_DELETE_ENTITY =
            "DELETE FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? AND entity_type = ? AND entity_id = ?";

    private static final String SQL_ARCH_DELETE_MANIFEST =
            "DELETE FROM ai4j_harness_archive_index "
                    + "WHERE tenant_id = ? AND harness_id = ? AND manifest_sha256 = ?";

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;
    private final String harnessId;
    private final boolean requireTenantContext;
    private final String pinnedTenantId;

    public JdbcHarnessWatermarkStore(JdbcHarnessStore harnessStore) {
        this(harnessStore, true);
    }

    public JdbcHarnessWatermarkStore(JdbcHarnessStore harnessStore, boolean autoInitializeSchema) {
        this(requireStore(harnessStore).getDataSource(),
                harnessStore.getDialect(),
                harnessStore.getHarnessId(),
                harnessStore.isRequireTenantContext(),
                harnessStore.getPinnedTenantId(),
                autoInitializeSchema);
    }

    public JdbcHarnessWatermarkStore(DataSource dataSource, String harnessId) {
        this(dataSource, HarnessSqlDialect.detect(dataSource), harnessId, true, null, true);
    }

    public JdbcHarnessWatermarkStore(DataSource dataSource,
                                     HarnessSqlDialect dialect,
                                     String harnessId,
                                     boolean requireTenantContext,
                                     String pinnedTenantId,
                                     boolean autoInitializeSchema) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        this.dataSource = dataSource;
        this.dialect = dialect;
        this.harnessId = HarnessSupport.trimToNull(harnessId) == null ? "default" : harnessId.trim();
        this.requireTenantContext = requireTenantContext;
        this.pinnedTenantId = pinnedTenantId == null ? null : TenantContext.normalizeTenantId(pinnedTenantId);
        if (autoInitializeSchema) {
            initializeSchema();
        } else {
            verifySchemaSecurity();
        }
    }

    private static JdbcHarnessStore requireStore(JdbcHarnessStore store) {
        if (store == null) {
            throw new IllegalArgumentException("JdbcHarnessStore is required");
        }
        return store;
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    public String getHarnessId() {
        return harnessId;
    }

    public static List<String> allTableNames() {
        return Collections.unmodifiableList(Arrays.asList(TABLE_WATERMARKS, TABLE_ARCHIVE_INDEX));
    }

    public static String getWatermarkDdlSql(HarnessSqlDialect targetDialect) {
        return targetDialect == HarnessSqlDialect.POSTGRESQL ? DDL_WATERMARKS_PG : DDL_WATERMARKS_H2;
    }

    public static String getArchiveIndexDdlSql() {
        return DDL_ARCHIVE_INDEX;
    }

    public static List<String> getPostgresRlsDdlStatements() {
        return Collections.unmodifiableList(Arrays.asList(
                RLS_ENABLE_WATERMARKS,
                RLS_FORCE_WATERMARKS,
                RLS_POLICY_WATERMARKS,
                RLS_ENABLE_ARCHIVE_INDEX,
                RLS_FORCE_ARCHIVE_INDEX,
                RLS_POLICY_ARCHIVE_INDEX
        ));
    }

    /** Creates {@code ai4j_harness_watermarks}, {@code ai4j_harness_archive_index}, indexes, and PG FORCE RLS. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(getWatermarkDdlSql(dialect));
                st.executeUpdate(DDL_ARCHIVE_INDEX);
                st.executeUpdate(IDX_ARCHIVE_INDEX_STATE);
                st.executeUpdate(IDX_ARCHIVE_INDEX_MANIFEST);
                if (dialect.supportsRowLevelSecurity()) {
                    st.execute(RLS_ENABLE_WATERMARKS);
                    st.execute(RLS_FORCE_WATERMARKS);
                    st.execute(RLS_POLICY_WATERMARKS);
                    st.execute(RLS_ENABLE_ARCHIVE_INDEX);
                    st.execute(RLS_FORCE_ARCHIVE_INDEX);
                    st.execute(RLS_POLICY_ARCHIVE_INDEX);
                    if (!checkPgRlsEnforced(connection)) {
                        throw new HarnessStoreException(
                                "PostgreSQL FORCE ROW LEVEL SECURITY verification failed for watermark/archive tables");
                    }
                }
                connection.commit();
            } catch (SQLException error) {
                rollbackQuietly(connection);
                throw new HarnessStoreException("failed to initialize watermark/archive schema", error);
            } catch (RuntimeException error) {
                rollbackQuietly(connection);
                throw error;
            } finally {
                restoreAutoCommitQuietly(connection, previousAutoCommit);
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to initialize watermark/archive schema", error);
        }
    }

    /** Returns true if PostgreSQL FORCE RLS and tenant policies are enforced on both tables (always true on H2). */
    public boolean isRlsEnforced() {
        if (!dialect.supportsRowLevelSecurity()) {
            return true;
        }
        try (Connection connection = dataSource.getConnection()) {
            return checkPgRlsEnforced(connection);
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to verify RLS status on watermark/archive tables", error);
        }
    }

    private void verifySchemaSecurity() {
        if (dialect.supportsRowLevelSecurity() && !isRlsEnforced()) {
            throw new HarnessStoreException(
                    "ai4j_harness_watermarks / ai4j_harness_archive_index lack PostgreSQL FORCE ROW LEVEL SECURITY");
        }
    }

    public String resolveTenantId() {
        String threadTenant = TenantContext.currentTenantId();
        if (requireTenantContext) {
            String required = TenantContext.requireTenantId();
            if (pinnedTenantId != null && !pinnedTenantId.equals(required)) {
                throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                        "TenantContext mismatch: watermark store pinned to " + pinnedTenantId
                                + " but context is " + required);
            }
            return required;
        }
        if (pinnedTenantId != null) {
            if (threadTenant != null && !threadTenant.trim().isEmpty()) {
                String normalized = TenantContext.normalizeTenantId(threadTenant);
                if (!pinnedTenantId.equals(normalized)) {
                    throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                            "TenantContext mismatch: watermark store pinned to " + pinnedTenantId
                                    + " but context is " + normalized);
                }
            }
            return pinnedTenantId;
        }
        if (threadTenant != null && !threadTenant.trim().isEmpty()) {
            return TenantContext.normalizeTenantId(threadTenant);
        }
        return TenantContext.DEFAULT_TENANT_ID;
    }

    // ---- Public Watermark Operations ----

    public WatermarkRecord getWatermark(final String pipelineName) {
        final String pipeline = HarnessSupport.requireText(pipelineName, "pipeline name");
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to get harness watermark",
                new TenantContext.TenantConnectionAction<WatermarkRecord>() {
                    @Override
                    public WatermarkRecord run(Connection connection, String tenantId) throws SQLException {
                        return getWatermark(connection, tenantId, harnessId, pipeline);
                    }
                });
    }

    public List<WatermarkRecord> listWatermarks() {
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to list harness watermarks",
                new TenantContext.TenantConnectionAction<List<WatermarkRecord>>() {
                    @Override
                    public List<WatermarkRecord> run(Connection connection, String tenantId) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(SQL_WM_LIST)) {
                            st.setString(1, tenantId);
                            st.setString(2, harnessId);
                            try (ResultSet rs = st.executeQuery()) {
                                List<WatermarkRecord> out = new ArrayList<WatermarkRecord>();
                                while (rs.next()) {
                                    out.add(readWatermarkRow(rs));
                                }
                                return out;
                            }
                        }
                    }
                });
    }

    public WatermarkRecord upsertWatermark(final WatermarkRecord record) {
        if (record == null) {
            throw new HarnessValidationException("watermark record is required");
        }
        final String pipeline = HarnessSupport.requireText(record.getPipelineName(), "pipeline name");
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "failed to upsert harness watermark",
                new TenantContext.TenantConnectionAction<WatermarkRecord>() {
                    @Override
                    public WatermarkRecord run(Connection connection, String tenantId) throws SQLException {
                        WatermarkRecord normalized = record.toBuilder()
                                .tenantId(tenantId)
                                .harnessId(harnessId)
                                .pipelineName(pipeline)
                                .build();
                        upsertWatermark(connection, dialect, normalized);
                        return normalized;
                    }
                });
    }

    // ---- Public Archive Index Operations ----

    public ArchiveIndexRecord getArchiveIndex(final String entityType, final String entityId) {
        final String type = HarnessSupport.requireText(entityType, "entity type");
        final String id = HarnessSupport.requireText(entityId, "entity id");
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to get archive index record",
                new TenantContext.TenantConnectionAction<ArchiveIndexRecord>() {
                    @Override
                    public ArchiveIndexRecord run(Connection connection, String tenantId) throws SQLException {
                        return getArchiveIndex(connection, tenantId, harnessId, type, id);
                    }
                });
    }

    public List<ArchiveIndexRecord> listArchiveIndex(final ArchiveState stateFilter) {
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to list archive index records",
                new TenantContext.TenantConnectionAction<List<ArchiveIndexRecord>>() {
                    @Override
                    public List<ArchiveIndexRecord> run(Connection connection, String tenantId) throws SQLException {
                        return listArchiveIndex(connection, tenantId, harnessId, stateFilter);
                    }
                });
    }

    public List<ArchiveIndexRecord> listArchiveIndexByManifest(final String manifestSha256) {
        final String sha = HarnessBlobKeys.requireSafeSha256(manifestSha256);
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to list archive index by manifest",
                new TenantContext.TenantConnectionAction<List<ArchiveIndexRecord>>() {
                    @Override
                    public List<ArchiveIndexRecord> run(Connection connection, String tenantId) throws SQLException {
                        return listArchiveIndexByManifest(connection, tenantId, harnessId, sha);
                    }
                });
    }

    public List<String> listManifestSha256ByState(final ArchiveState state) {
        if (state == null) {
            throw new HarnessValidationException("archive state is required");
        }
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to list archive manifests by state",
                new TenantContext.TenantConnectionAction<List<String>>() {
                    @Override
                    public List<String> run(Connection connection, String tenantId) throws SQLException {
                        return listManifestSha256ByState(connection, tenantId, harnessId, state);
                    }
                });
    }

    // ---- Package-Private Connection-Level Operations (for atomic cross-table transactions) ----

    static WatermarkRecord getWatermark(Connection connection,
                                        String tenantId,
                                        String harnessId,
                                        String pipelineName) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_WM_GET)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, pipelineName);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readWatermarkRow(rs) : null;
            }
        }
    }

    static void upsertWatermark(Connection connection,
                                HarnessSqlDialect dialect,
                                WatermarkRecord record) throws SQLException {
        String meta = HarnessSupport.trimToNull(record.getMetadataJson());
        if (meta == null) {
            meta = "{}";
        }
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = connection.prepareStatement(PG_WM_UPSERT)) {
                st.setString(1, record.getTenantId());
                st.setString(2, record.getHarnessId());
                st.setString(3, record.getPipelineName());
                st.setLong(4, record.getLastEventSeq());
                st.setLong(5, record.getLastArchivedBeforeMs());
                st.setLong(6, record.getLastRunAtEpochMs());
                st.setString(7, meta);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = connection.prepareStatement(H2_WM_UPDATE)) {
            st.setLong(1, record.getLastEventSeq());
            st.setLong(2, record.getLastArchivedBeforeMs());
            st.setLong(3, record.getLastRunAtEpochMs());
            st.setString(4, meta);
            st.setString(5, record.getTenantId());
            st.setString(6, record.getHarnessId());
            st.setString(7, record.getPipelineName());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = connection.prepareStatement(H2_WM_INSERT)) {
                st.setString(1, record.getTenantId());
                st.setString(2, record.getHarnessId());
                st.setString(3, record.getPipelineName());
                st.setLong(4, record.getLastEventSeq());
                st.setLong(5, record.getLastArchivedBeforeMs());
                st.setLong(6, record.getLastRunAtEpochMs());
                st.setString(7, meta);
                st.executeUpdate();
            }
        }
    }

    static ArchiveIndexRecord getArchiveIndex(Connection connection,
                                              String tenantId,
                                              String harnessId,
                                              String entityType,
                                              String entityId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ARCH_GET)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, entityId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? readArchiveRow(rs) : null;
            }
        }
    }

    static List<ArchiveIndexRecord> listArchiveIndex(Connection connection,
                                                     String tenantId,
                                                     String harnessId,
                                                     ArchiveState stateFilter) throws SQLException {
        String sql = stateFilter == null ? SQL_ARCH_LIST_ALL : SQL_ARCH_LIST_STATE;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            if (stateFilter != null) {
                st.setString(3, stateFilter.name());
            }
            return readArchiveList(st);
        }
    }

    static List<ArchiveIndexRecord> listArchiveIndexByManifest(Connection connection,
                                                               String tenantId,
                                                               String harnessId,
                                                               String manifestSha256) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ARCH_LIST_MANIFEST)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, manifestSha256);
            return readArchiveList(st);
        }
    }

    static List<String> listManifestSha256ByState(Connection connection,
                                                  String tenantId,
                                                  String harnessId,
                                                  ArchiveState state) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ARCH_DISTINCT_MANIFESTS_STATE)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, state.name());
            try (ResultSet rs = st.executeQuery()) {
                List<String> out = new ArrayList<String>();
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
                return out;
            }
        }
    }

    static void upsertArchiveIndex(Connection connection,
                                   HarnessSqlDialect dialect,
                                   ArchiveIndexRecord record) throws SQLException {
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            try (PreparedStatement st = connection.prepareStatement(PG_ARCH_UPSERT)) {
                bindArchiveInsert(st, record);
                st.executeUpdate();
            }
            return;
        }
        int updated;
        try (PreparedStatement st = connection.prepareStatement(H2_ARCH_UPDATE)) {
            st.setString(1, record.getArchiveState().name());
            st.setString(2, record.getManifestSha256());
            st.setString(3, record.getBundleSha256());
            st.setLong(4, record.getArchivedAtEpochMs());
            setNullableLong(st, 5, record.getPurgedAtEpochMs());
            st.setString(6, record.getTenantId());
            st.setString(7, record.getHarnessId());
            st.setString(8, record.getEntityType());
            st.setString(9, record.getEntityId());
            updated = st.executeUpdate();
        }
        if (updated == 0) {
            try (PreparedStatement st = connection.prepareStatement(H2_ARCH_INSERT)) {
                bindArchiveInsert(st, record);
                st.executeUpdate();
            }
        }
    }

    static int markPurged(Connection connection,
                          String tenantId,
                          String harnessId,
                          String entityType,
                          String entityId,
                          String manifestSha256,
                          long purgedAtEpochMs) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ARCH_MARK_PURGED)) {
            st.setLong(1, purgedAtEpochMs);
            st.setString(2, tenantId);
            st.setString(3, harnessId);
            st.setString(4, entityType);
            st.setString(5, entityId);
            st.setString(6, manifestSha256);
            return st.executeUpdate();
        }
    }

    static int deleteArchiveIndexEntity(Connection connection,
                                        String tenantId,
                                        String harnessId,
                                        String entityType,
                                        String entityId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ARCH_DELETE_ENTITY)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, entityType);
            st.setString(4, entityId);
            return st.executeUpdate();
        }
    }

    static int deleteArchiveIndexByManifest(Connection connection,
                                            String tenantId,
                                            String harnessId,
                                            String manifestSha256) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(SQL_ARCH_DELETE_MANIFEST)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, manifestSha256);
            return st.executeUpdate();
        }
    }

    private static void bindArchiveInsert(PreparedStatement st, ArchiveIndexRecord record) throws SQLException {
        st.setString(1, record.getTenantId());
        st.setString(2, record.getHarnessId());
        st.setString(3, record.getEntityType());
        st.setString(4, record.getEntityId());
        st.setString(5, record.getArchiveState().name());
        st.setString(6, record.getManifestSha256());
        st.setString(7, record.getBundleSha256());
        st.setLong(8, record.getArchivedAtEpochMs());
        setNullableLong(st, 9, record.getPurgedAtEpochMs());
    }

    private static WatermarkRecord readWatermarkRow(ResultSet rs) throws SQLException {
        return WatermarkRecord.builder()
                .tenantId(rs.getString("tenant_id"))
                .harnessId(rs.getString("harness_id"))
                .pipelineName(rs.getString("pipeline_name"))
                .lastEventSeq(rs.getLong("last_event_seq"))
                .lastArchivedBeforeMs(rs.getLong("last_archived_before_ms"))
                .lastRunAtEpochMs(rs.getLong("last_run_at"))
                .metadataJson(rs.getString("metadata_json"))
                .build();
    }

    private static List<ArchiveIndexRecord> readArchiveList(PreparedStatement st) throws SQLException {
        try (ResultSet rs = st.executeQuery()) {
            List<ArchiveIndexRecord> out = new ArrayList<ArchiveIndexRecord>();
            while (rs.next()) {
                out.add(readArchiveRow(rs));
            }
            return out;
        }
    }

    private static ArchiveIndexRecord readArchiveRow(ResultSet rs) throws SQLException {
        long rawPurged = rs.getLong("purged_at");
        Long purgedAt = rs.wasNull() ? null : Long.valueOf(rawPurged);
        return ArchiveIndexRecord.builder()
                .tenantId(rs.getString("tenant_id"))
                .harnessId(rs.getString("harness_id"))
                .entityType(rs.getString("entity_type"))
                .entityId(rs.getString("entity_id"))
                .archiveState(ArchiveState.valueOf(rs.getString("archive_state")))
                .manifestSha256(rs.getString("manifest_sha256"))
                .bundleSha256(rs.getString("bundle_sha256"))
                .archivedAtEpochMs(rs.getLong("archived_at"))
                .purgedAtEpochMs(purgedAt)
                .build();
    }

    private static boolean checkPgRlsEnforced(Connection connection) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(PG_CHECK_FORCE_RLS);
             ResultSet rs = st.executeQuery()) {
            if (!rs.next() || rs.getInt(1) < 2) {
                return false;
            }
        }
        try (PreparedStatement st = connection.prepareStatement(PG_CHECK_POLICIES);
             ResultSet rs = st.executeQuery()) {
            return rs.next() && rs.getInt(1) >= 2;
        }
    }

    private static void setNullableLong(PreparedStatement st, int idx, Long value) throws SQLException {
        if (value == null) {
            st.setNull(idx, Types.BIGINT);
        } else {
            st.setLong(idx, value.longValue());
        }
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve primary failure.
        }
    }

    private static void restoreAutoCommitQuietly(Connection connection, boolean originalAutoCommit) {
        try {
            if (connection.getAutoCommit() != originalAutoCommit) {
                connection.setAutoCommit(originalAutoCommit);
            }
        } catch (SQLException ignored) {
            // Best-effort pool state reset.
        }
    }
}
