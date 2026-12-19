package io.github.lnyocly.ai4j.harness;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Versioned, ordered, idempotent JDBC DDL migration runner managing
 * {@code ai4j_harness_schema_migrations} across SQLite, H2, and PostgreSQL.
 */
public final class HarnessSchemaMigrator {

    public static final String TABLE_SCHEMA_MIGRATIONS = "ai4j_harness_schema_migrations";
    public static final int LATEST_VERSION = 3;

    private static final String DDL_SCHEMA_MIGRATIONS =
            "CREATE TABLE IF NOT EXISTS ai4j_harness_schema_migrations ("
                    + "version INTEGER PRIMARY KEY, "
                    + "description VARCHAR(255) NOT NULL, "
                    + "checksum VARCHAR(64) NOT NULL, "
                    + "applied_at BIGINT NOT NULL)";

    private static final String PG_TABLE_EXISTS =
            "SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = current_schema() AND table_name = ?";

    private static final String H2_TABLE_EXISTS =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND LOWER(TABLE_NAME) = ?";

    private static final String SQLITE_TABLE_EXISTS =
            "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND LOWER(name) = ?";

    private static final String SQL_LIST_APPLIED =
            "SELECT version, description, checksum, applied_at FROM ai4j_harness_schema_migrations ORDER BY version ASC";

    private static final String SQL_MAX_VERSION =
            "SELECT COALESCE(MAX(version), 0) FROM ai4j_harness_schema_migrations";

    private static final String SQL_INSERT_MIGRATION_H2 =
            "INSERT INTO ai4j_harness_schema_migrations (version, description, checksum, applied_at) "
                    + "VALUES (?, ?, ?, ?)";

    private static final String SQL_INSERT_MIGRATION_CONFLICT =
            "INSERT INTO ai4j_harness_schema_migrations (version, description, checksum, applied_at) "
                    + "VALUES (?, ?, ?, ?) ON CONFLICT (version) DO NOTHING";

    // ---- Column introspection & v2 schema evolution constants ----

    private static final String PG_COLUMN_EXISTS_HEADS_LEGACY =
            "SELECT COUNT(*) FROM information_schema.columns "
                    + "WHERE table_schema = current_schema() AND table_name = 'ai4j_harness_heads' "
                    + "AND column_name = 'legacy_migrated_at'";

    private static final String H2_COLUMN_EXISTS_HEADS_LEGACY =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND UPPER(TABLE_NAME) = 'AI4J_HARNESS_HEADS' "
                    + "AND UPPER(COLUMN_NAME) = 'LEGACY_MIGRATED_AT'";

    private static final String SQLITE_TABLE_INFO_HEADS = "PRAGMA table_info(ai4j_harness_heads)";

    private static final String PG_COLUMN_EXISTS_ENTITIES_REF =
            "SELECT COUNT(*) FROM information_schema.columns "
                    + "WHERE table_schema = current_schema() AND table_name = 'ai4j_harness_entities' "
                    + "AND column_name = 'ref_id'";

    private static final String H2_COLUMN_EXISTS_ENTITIES_REF =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND UPPER(TABLE_NAME) = 'AI4J_HARNESS_ENTITIES' "
                    + "AND UPPER(COLUMN_NAME) = 'REF_ID'";

    private static final String SQLITE_TABLE_INFO_ENTITIES = "PRAGMA table_info(ai4j_harness_entities)";

    private static final String ALTER_HEADS_ADD_LEGACY_MIGRATED_AT =
            "ALTER TABLE ai4j_harness_heads ADD COLUMN legacy_migrated_at BIGINT";

    private static final String ALTER_ENTITIES_ADD_REF_ID =
            "ALTER TABLE ai4j_harness_entities ADD COLUMN ref_id VARCHAR(255)";

    private static final String IDX_V2_ENTITIES_TYPE_UPDATED =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_entities_type_updated "
                    + "ON ai4j_harness_entities (tenant_id, harness_id, entity_type, updated_at)";

    private static final String IDX_V2_EVENTS_TYPE_SEQ =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_events_type_seq "
                    + "ON ai4j_harness_events (tenant_id, harness_id, event_type, seq)";

    private static final String IDX_V2_LEASES_TASK =
            "CREATE INDEX IF NOT EXISTS idx_ai4j_harness_leases_task "
                    + "ON ai4j_harness_leases (tenant_id, harness_id, task_id, status)";

    private static final String UPDATE_HEADS_SCHEMA_VERSION_V2 =
            "UPDATE ai4j_harness_heads SET schema_version = 2 WHERE schema_version < 2";

    private static final String ALTER_EVENTS_ADD_SCHEMA_VERSION =
            "ALTER TABLE ai4j_harness_events ADD COLUMN schema_version INTEGER NOT NULL DEFAULT 1";

    private static final String PG_COLUMN_EXISTS_EVENTS_SCHEMA_VERSION =
            "SELECT COUNT(*) FROM information_schema.columns "
                    + "WHERE table_schema = current_schema() AND table_name = 'ai4j_harness_events' "
                    + "AND column_name = 'schema_version'";

    private static final String H2_COLUMN_EXISTS_EVENTS_SCHEMA_VERSION =
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                    + "WHERE TABLE_SCHEMA = SCHEMA() AND UPPER(TABLE_NAME) = 'AI4J_HARNESS_EVENTS' "
                    + "AND UPPER(COLUMN_NAME) = 'SCHEMA_VERSION'";

    private static final String SQLITE_TABLE_INFO_EVENTS = "PRAGMA table_info(ai4j_harness_events)";

    private static final String DESC_V1 = "v1_core_harness_schema";
    private static final String DESC_V2 = "v2_indexed_queries_and_column_evolution";
    private static final String DESC_V3 = "v3_event_schema_version_column";

    private static final String CHECKSUM_V1 = HarnessDigests.sha256Hex(
            "1:" + DESC_V1 + ":heads,events,entities,leases,relations,blobs,nodes");
    private static final String CHECKSUM_V2 = HarnessDigests.sha256Hex(
            "2:" + DESC_V2 + ":"
                    + ALTER_HEADS_ADD_LEGACY_MIGRATED_AT + ";"
                    + ALTER_ENTITIES_ADD_REF_ID + ";"
                    + IDX_V2_ENTITIES_TYPE_UPDATED + ";"
                    + IDX_V2_EVENTS_TYPE_SEQ + ";"
                    + IDX_V2_LEASES_TASK + ";"
                    + UPDATE_HEADS_SCHEMA_VERSION_V2);
    private static final String CHECKSUM_V3 = HarnessDigests.sha256Hex(
            "3:" + DESC_V3 + ":" + ALTER_EVENTS_ADD_SCHEMA_VERSION);

    private HarnessSchemaMigrator() {
    }

    /** Executes all pending ordered DDL migrations on {@code dataSource}. */
    public static MigrationReport migrate(DataSource dataSource, HarnessSqlDialect dialect) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        HarnessSqlDialect resolved = dialect == null ? HarnessSqlDialect.detect(dataSource) : dialect;
        try (Connection connection = openMigrationConnection(dataSource)) {
            return migrate(connection, resolved);
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to execute Harness schema migrations", error);
        }
    }

    /** Executes all pending ordered DDL migrations on an open JDBC {@code connection}. */
    public static MigrationReport migrate(Connection connection, HarnessSqlDialect dialect) throws SQLException {
        if (connection == null) {
            throw new IllegalArgumentException("connection is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        boolean useTransaction = dialect == HarnessSqlDialect.POSTGRESQL || dialect == HarnessSqlDialect.SQLITE;
        boolean originalAutoCommit = connection.getAutoCommit();
        if (useTransaction && originalAutoCommit) {
            connection.setAutoCommit(false);
        }
        try {
            ensureMigrationsTable(connection);
            Map<Integer, AppliedMigration> existing = readAppliedMigrations(connection);
            int beforeVersion = maxVersionFromMap(existing);
            List<Integer> newlyApplied = new ArrayList<Integer>();

            // Step 1: Core 7 tables + indexes + PostgreSQL FORCE RLS
            // If upgrading a pre-migration legacy schema where heads/entities already exist
            // without newer columns, add missing columns BEFORE core index creation.
            if (verifyOrNeedsApply(existing, 1, DESC_V1, CHECKSUM_V1)) {
                evolvePreExistingLegacyColumns(connection, dialect);
                dialect.executeCoreSchemaDdl(connection);
                dialect.executeRlsPolicyDdl(connection);
                if (dialect == HarnessSqlDialect.POSTGRESQL && !dialect.allRlsPoliciesEnforced(connection)) {
                    throw new HarnessStoreException(
                            "PostgreSQL FORCE ROW LEVEL SECURITY verification failed after v1 migration");
                }
                recordApplied(connection, dialect, 1, DESC_V1, CHECKSUM_V1, HarnessSupport.now());
                newlyApplied.add(Integer.valueOf(1));
            } else if (dialect == HarnessSqlDialect.POSTGRESQL && !dialect.allRlsPoliciesEnforced(connection)) {
                dialect.executeRlsPolicyDdl(connection);
                if (!dialect.allRlsPoliciesEnforced(connection)) {
                    throw new HarnessStoreException(
                            "PostgreSQL FORCE ROW LEVEL SECURITY verification failed");
                }
            }

            // Step 2: Frozen legacy column evolution + hot-query composite indexes + schema_version bump
            if (verifyOrNeedsApply(existing, 2, DESC_V2, CHECKSUM_V2)) {
                applyVersion2(connection, dialect);
                recordApplied(connection, dialect, 2, DESC_V2, CHECKSUM_V2, HarnessSupport.now());
                newlyApplied.add(Integer.valueOf(2));
            }

            // Step 3: event envelope schema_version column (existing rows default to legacy v1)
            if (verifyOrNeedsApply(existing, 3, DESC_V3, CHECKSUM_V3)) {
                applyVersion3(connection, dialect);
                recordApplied(connection, dialect, 3, DESC_V3, CHECKSUM_V3, HarnessSupport.now());
                newlyApplied.add(Integer.valueOf(3));
            }

            if (useTransaction && originalAutoCommit) {
                connection.commit();
            }
            int afterVersion = Math.max(beforeVersion, LATEST_VERSION);
            return new MigrationReport(dialect, beforeVersion, afterVersion, newlyApplied);
        } catch (SQLException error) {
            if (useTransaction && originalAutoCommit) {
                rollbackQuietly(connection);
            }
            throw error;
        } catch (RuntimeException error) {
            if (useTransaction && originalAutoCommit) {
                rollbackQuietly(connection);
            }
            throw error;
        } finally {
            if (useTransaction && originalAutoCommit) {
                restoreAutoCommitQuietly(connection, true);
            }
        }
    }

    /** Returns {@code true} when {@code ai4j_harness_schema_migrations} exists and is at {@link #LATEST_VERSION}. */
    public static boolean isAtLatestVersion(Connection connection, HarnessSqlDialect dialect) throws SQLException {
        return currentVersion(connection, dialect) >= LATEST_VERSION;
    }

    /** Returns the highest applied schema migration version, or {@code 0} if uninitialized. */
    public static int currentVersion(DataSource dataSource, HarnessSqlDialect dialect) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        HarnessSqlDialect resolved = dialect == null ? HarnessSqlDialect.detect(dataSource) : dialect;
        try (Connection connection = openReadOnlyOrDefault(dataSource)) {
            return currentVersion(connection, resolved);
        } catch (SQLException error) {
            throw new HarnessStoreException("cannot query Harness schema migration version", error);
        }
    }

    /** Returns the highest applied schema migration version on {@code connection}, or {@code 0}. */
    public static int currentVersion(Connection connection, HarnessSqlDialect dialect) throws SQLException {
        if (!migrationsTableExists(connection, dialect)) {
            return 0;
        }
        try (PreparedStatement st = connection.prepareStatement(SQL_MAX_VERSION);
             ResultSet rs = st.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Lists all applied schema migrations in ascending version order. */
    public static List<AppliedMigration> listApplied(DataSource dataSource, HarnessSqlDialect dialect) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        HarnessSqlDialect resolved = dialect == null ? HarnessSqlDialect.detect(dataSource) : dialect;
        try (Connection connection = openReadOnlyOrDefault(dataSource)) {
            if (!migrationsTableExists(connection, resolved)) {
                return Collections.emptyList();
            }
            return new ArrayList<AppliedMigration>(readAppliedMigrations(connection).values());
        } catch (SQLException error) {
            throw new HarnessStoreException("cannot list Harness schema migrations", error);
        }
    }

    private static void evolvePreExistingLegacyColumns(Connection connection,
                                                       HarnessSqlDialect dialect) throws SQLException {
        try (Statement st = connection.createStatement()) {
            if (tableExists(connection, dialect, "ai4j_harness_heads")
                    && !hasColumn(connection, dialect, true)) {
                executeIdempotentDdl(st, ALTER_HEADS_ADD_LEGACY_MIGRATED_AT);
            }
            if (tableExists(connection, dialect, "ai4j_harness_entities")
                    && !hasColumn(connection, dialect, false)) {
                executeIdempotentDdl(st, ALTER_ENTITIES_ADD_REF_ID);
            }
        }
    }

    private static void applyVersion2(Connection connection, HarnessSqlDialect dialect) throws SQLException {
        try (Statement st = connection.createStatement()) {
            if (!hasColumn(connection, dialect, true)) {
                executeIdempotentDdl(st, ALTER_HEADS_ADD_LEGACY_MIGRATED_AT);
            }
            if (!hasColumn(connection, dialect, false)) {
                executeIdempotentDdl(st, ALTER_ENTITIES_ADD_REF_ID);
            }
            executeIdempotentDdl(st, IDX_V2_ENTITIES_TYPE_UPDATED);
            executeIdempotentDdl(st, IDX_V2_EVENTS_TYPE_SEQ);
            executeIdempotentDdl(st, IDX_V2_LEASES_TASK);
            if (!dialect.supportsRowLevelSecurity()) {
                st.executeUpdate(UPDATE_HEADS_SCHEMA_VERSION_V2);
            }
        }
    }

    private static void applyVersion3(Connection connection, HarnessSqlDialect dialect) throws SQLException {
        if (!hasEventsSchemaVersionColumn(connection, dialect)) {
            try (Statement st = connection.createStatement()) {
                executeIdempotentDdl(st, ALTER_EVENTS_ADD_SCHEMA_VERSION);
            }
        }
    }

    private static boolean hasEventsSchemaVersionColumn(Connection connection,
                                                        HarnessSqlDialect dialect) throws SQLException {
        if (dialect == HarnessSqlDialect.SQLITE) {
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery(SQLITE_TABLE_INFO_EVENTS)) {
                while (rs.next()) {
                    String name = rs.getString("name");
                    if (name != null && "schema_version".equals(name.toLowerCase(Locale.ROOT))) {
                        return true;
                    }
                }
            }
            return false;
        }
        String sql = dialect == HarnessSqlDialect.POSTGRESQL
                ? PG_COLUMN_EXISTS_EVENTS_SCHEMA_VERSION
                : H2_COLUMN_EXISTS_EVENTS_SCHEMA_VERSION;
        try (PreparedStatement st = connection.prepareStatement(sql);
             ResultSet rs = st.executeQuery()) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    private static boolean hasColumn(Connection connection,
                                     HarnessSqlDialect dialect,
                                     boolean headsLegacyCol) throws SQLException {
        if (dialect == HarnessSqlDialect.SQLITE) {
            String pragma = headsLegacyCol ? SQLITE_TABLE_INFO_HEADS : SQLITE_TABLE_INFO_ENTITIES;
            String targetCol = headsLegacyCol ? "legacy_migrated_at" : "ref_id";
            try (Statement st = connection.createStatement();
                 ResultSet rs = st.executeQuery(pragma)) {
                while (rs.next()) {
                    String name = rs.getString("name");
                    if (name != null && targetCol.equals(name.toLowerCase(Locale.ROOT))) {
                        return true;
                    }
                }
            }
            return false;
        }
        String sql;
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            sql = headsLegacyCol ? PG_COLUMN_EXISTS_HEADS_LEGACY : PG_COLUMN_EXISTS_ENTITIES_REF;
        } else {
            sql = headsLegacyCol ? H2_COLUMN_EXISTS_HEADS_LEGACY : H2_COLUMN_EXISTS_ENTITIES_REF;
        }
        try (PreparedStatement st = connection.prepareStatement(sql);
             ResultSet rs = st.executeQuery()) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    private static void ensureMigrationsTable(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            executeIdempotentDdl(st, DDL_SCHEMA_MIGRATIONS);
        }
    }

    private static boolean migrationsTableExists(Connection connection,
                                                 HarnessSqlDialect dialect) throws SQLException {
        return tableExists(connection, dialect, TABLE_SCHEMA_MIGRATIONS);
    }

    private static boolean tableExists(Connection connection,
                                       HarnessSqlDialect dialect,
                                       String tableNameLower) throws SQLException {
        String sql = dialect == HarnessSqlDialect.POSTGRESQL
                ? PG_TABLE_EXISTS
                : (dialect == HarnessSqlDialect.SQLITE ? SQLITE_TABLE_EXISTS : H2_TABLE_EXISTS);
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setString(1, tableNameLower);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    private static Map<Integer, AppliedMigration> readAppliedMigrations(Connection connection) throws SQLException {
        Map<Integer, AppliedMigration> result = new LinkedHashMap<Integer, AppliedMigration>();
        try (PreparedStatement st = connection.prepareStatement(SQL_LIST_APPLIED);
             ResultSet rs = st.executeQuery()) {
            while (rs.next()) {
                AppliedMigration row = new AppliedMigration(
                        rs.getInt("version"),
                        rs.getString("description"),
                        rs.getString("checksum"),
                        rs.getLong("applied_at"));
                result.put(Integer.valueOf(row.getVersion()), row);
            }
        }
        return result;
    }

    private static boolean verifyOrNeedsApply(Map<Integer, AppliedMigration> existing,
                                              int version,
                                              String description,
                                              String expectedChecksum) {
        AppliedMigration applied = existing.get(Integer.valueOf(version));
        if (applied == null) {
            return true;
        }
        if (!expectedChecksum.equals(applied.getChecksum())) {
            throw new HarnessStoreException("Schema migration checksum mismatch for version " + version
                    + " (" + description + "): expected " + expectedChecksum
                    + " but found " + applied.getChecksum());
        }
        return false;
    }

    private static void recordApplied(Connection connection,
                                      HarnessSqlDialect dialect,
                                      int version,
                                      String description,
                                      String checksum,
                                      long appliedAt) throws SQLException {
        String sql = dialect.supportsNativeUpsert() ? SQL_INSERT_MIGRATION_CONFLICT : SQL_INSERT_MIGRATION_H2;
        try (PreparedStatement st = connection.prepareStatement(sql)) {
            st.setInt(1, version);
            st.setString(2, description);
            st.setString(3, checksum);
            st.setLong(4, appliedAt);
            st.executeUpdate();
        } catch (SQLException error) {
            if (!HarnessSqlDialect.isDuplicateKey(error)) {
                throw error;
            }
        }
    }

    private static void executeIdempotentDdl(Statement st, String sql) throws SQLException {
        try {
            st.executeUpdate(sql);
        } catch (SQLException error) {
            if (!HarnessSqlDialect.isSchemaObjectAlreadyExists(error)) {
                throw error;
            }
        }
    }

    private static int maxVersionFromMap(Map<Integer, AppliedMigration> map) {
        int max = 0;
        for (Integer ver : map.keySet()) {
            if (ver != null && ver.intValue() > max) {
                max = ver.intValue();
            }
        }
        return max;
    }

    private static Connection openMigrationConnection(DataSource dataSource) throws SQLException {
        if (dataSource instanceof SqliteHarnessDataSource) {
            return ((SqliteHarnessDataSource) dataSource).openWriteConnection();
        }
        return dataSource.getConnection();
    }

    private static Connection openReadOnlyOrDefault(DataSource dataSource) throws SQLException {
        if (dataSource instanceof SqliteHarnessDataSource) {
            return ((SqliteHarnessDataSource) dataSource).openReadConnection();
        }
        return dataSource.getConnection();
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
            // Preserve primary outcome.
        }
    }

    /** Record representing one applied row in {@code ai4j_harness_schema_migrations}. */
    public static final class AppliedMigration {
        private final int version;
        private final String description;
        private final String checksum;
        private final long appliedAtEpochMs;

        public AppliedMigration(int version, String description, String checksum, long appliedAtEpochMs) {
            this.version = version;
            this.description = description;
            this.checksum = checksum;
            this.appliedAtEpochMs = appliedAtEpochMs;
        }

        public int getVersion() { return version; }
        public String getDescription() { return description; }
        public String getChecksum() { return checksum; }
        public long getAppliedAtEpochMs() { return appliedAtEpochMs; }
    }

    /** Outcome summary returned by {@link #migrate(DataSource, HarnessSqlDialect)}. */
    public static final class MigrationReport {
        private final HarnessSqlDialect dialect;
        private final int previousVersion;
        private final int currentVersion;
        private final List<Integer> appliedVersions;

        public MigrationReport(HarnessSqlDialect dialect,
                               int previousVersion,
                               int currentVersion,
                               List<Integer> appliedVersions) {
            this.dialect = dialect;
            this.previousVersion = previousVersion;
            this.currentVersion = currentVersion;
            this.appliedVersions = Collections.unmodifiableList(new ArrayList<Integer>(appliedVersions));
        }

        public HarnessSqlDialect getDialect() { return dialect; }
        public int getPreviousVersion() { return previousVersion; }
        public int getCurrentVersion() { return currentVersion; }
        public List<Integer> getAppliedVersions() { return appliedVersions; }
        public boolean isChanged() { return !appliedVersions.isEmpty(); }
    }
}
