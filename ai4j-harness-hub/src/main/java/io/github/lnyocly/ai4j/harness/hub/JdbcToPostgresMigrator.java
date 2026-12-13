package io.github.lnyocly.ai4j.harness.hub;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.lnyocly.ai4j.harness.HarnessSchemaMigrator;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.SqliteHarnessDataSource;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.plugin.auth.directory.JdbcDirectoryCacheStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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
 * Generalized, lossless, idempotent, tenant-transactional migrator copying all Harness JDBC
 * ledger tables from either an embedded SQLite workspace database or a single-file H2 database
 * into a PostgreSQL 15+/17 database enforcing {@code FORCE ROW LEVEL SECURITY}.
 *
 * <p>Executes one atomic transaction per {@code tenant_id} with
 * {@code SELECT set_config('app.tenant_id', ?, true)} as its first statement so migration succeeds
 * even when connected as a non-superuser {@code NOBYPASSRLS} application role.</p>
 */
public final class JdbcToPostgresMigrator {

    private static final Logger log = LoggerFactory.getLogger(JdbcToPostgresMigrator.class);

    public H2ToPostgresMigrationReport migrate(H2ToPostgresMigrationOptions options) {
        return migrate(options, null);
    }

    public H2ToPostgresMigrationReport migrate(H2ToPostgresMigrationOptions options,
                                               HarnessSqlDialect expectedSourceDialect) {
        if (options == null) {
            throw new IllegalArgumentException("migration options are required");
        }
        long startNs = System.nanoTime();

        AutoCloseable ownedSource = null;
        HikariDataSource ownedTarget = null;
        DataSource sourceDs = options.getSourceDataSource();
        DataSource targetDs = options.getTargetDataSource();
        String sourceLabel;
        String targetLabel;

        try {
            if (sourceDs == null) {
                boolean hasH2 = hasText(options.getFromH2());
                boolean hasSqlite = hasText(options.getFromSqlite());
                if (hasH2 && hasSqlite) {
                    throw new IllegalArgumentException("Specify either --from-sqlite or --from-h2, not both");
                }
                if (expectedSourceDialect == HarnessSqlDialect.SQLITE) {
                    if (!hasSqlite) {
                        throw new IllegalArgumentException("--from-sqlite source SQLite URL or file path is required");
                    }
                    SqliteHarnessDataSource sqliteDs = openReadOnlySqliteSource(options.getFromSqlite());
                    ownedSource = sqliteDs;
                    sourceDs = sqliteDs;
                    sourceLabel = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(sqliteDs.getJdbcUrl());
                } else if (expectedSourceDialect == HarnessSqlDialect.H2) {
                    String normalizedH2Url = normalizeH2SourceUrl(options.getFromH2());
                    HikariDataSource h2Pool = openPool("ai4j-migrate-h2", normalizedH2Url, "org.h2.Driver",
                            options.getH2Username(), options.getH2Password());
                    ownedSource = h2Pool;
                    sourceDs = h2Pool;
                    sourceLabel = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(normalizedH2Url);
                } else if (hasSqlite) {
                    SqliteHarnessDataSource sqliteDs = openReadOnlySqliteSource(options.getFromSqlite());
                    ownedSource = sqliteDs;
                    sourceDs = sqliteDs;
                    sourceLabel = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(sqliteDs.getJdbcUrl());
                } else if (hasH2) {
                    String normalizedH2Url = normalizeH2SourceUrl(options.getFromH2());
                    HikariDataSource h2Pool = openPool("ai4j-migrate-h2", normalizedH2Url, "org.h2.Driver",
                            options.getH2Username(), options.getH2Password());
                    ownedSource = h2Pool;
                    sourceDs = h2Pool;
                    sourceLabel = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(normalizedH2Url);
                } else {
                    throw new IllegalArgumentException("Either --from-sqlite or --from-h2 source is required");
                }
            } else {
                sourceLabel = "datasource:" + HarnessSqlDialect.detect(sourceDs).name().toLowerCase(Locale.ROOT);
            }

            if (targetDs == null) {
                String pgUrl = requireNonBlank(options.getToPostgres(), "--to-pg PostgreSQL JDBC URL is required");
                if (!pgUrl.toLowerCase(Locale.ROOT).startsWith("jdbc:postgresql:")) {
                    throw new IllegalArgumentException("Target URL must be a jdbc:postgresql: URL");
                }
                ownedTarget = openPool("ai4j-migrate-pg", pgUrl, "org.postgresql.Driver",
                        options.getPostgresUsername(), options.getPostgresPassword());
                targetDs = ownedTarget;
                targetLabel = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(pgUrl);
            } else {
                targetLabel = "datasource:postgresql";
            }

            HarnessSqlDialect sourceDialect = validateDialects(sourceDs, targetDs, expectedSourceDialect);
            Set<String> sourceTables = listExistingSourceTables(sourceDs, sourceDialect);
            boolean hasDirectoryTables = sourceTables.contains("ai4j_harness_directory_depts")
                    || sourceTables.contains("ai4j_harness_directory_members");

            if (options.isAutoInitializeTargetSchema()) {
                initializeTargetPostgresSchema(targetDs, hasDirectoryTables);
            }

            List<String> tenants = collectDistinctTenants(sourceDs, sourceTables);
            Map<String, TableCounters> countersByTable = new LinkedHashMap<String, TableCounters>();
            for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                countersByTable.put(spec.tableName, new TableCounters(sourceTables.contains(spec.tableName)));
            }

            for (String tenantId : tenants) {
                migrateSingleTenant(sourceDs, targetDs, sourceTables, tenantId, options.isDryRun(), countersByTable);
            }

            long totalSource = 0L;
            long totalMigrated = 0L;
            boolean allVerified = true;
            Map<String, H2ToPostgresMigrationReport.TableMigrationReport> tableReports =
                    new LinkedHashMap<String, H2ToPostgresMigrationReport.TableMigrationReport>();
            for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                TableCounters c = countersByTable.get(spec.tableName);
                boolean tableOk = !c.presentInSource
                        || (c.migratedRows == c.sourceRows && (options.isDryRun() || c.targetRowsAfter >= c.sourceRows));
                if (!tableOk) {
                    allVerified = false;
                }
                totalSource += c.sourceRows;
                totalMigrated += c.migratedRows;
                tableReports.put(spec.tableName, new H2ToPostgresMigrationReport.TableMigrationReport(
                        spec.tableName, c.presentInSource, c.sourceRows, c.migratedRows, c.targetRowsAfter, tableOk));
            }

            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new H2ToPostgresMigrationReport(
                    sourceLabel, targetLabel, options.isDryRun(), allVerified,
                    durationMs, totalSource, totalMigrated, tenants, tableReports);
        } finally {
            closeQuietly(ownedSource);
            closeQuietly(ownedTarget);
        }
    }

    /**
     * Read-only preflight inspection of a SQLite or H2 Harness source database without touching
     * any target PostgreSQL server.
     */
    public SourceInspection inspectSource(DataSource sourceDs) {
        if (sourceDs == null) {
            throw new IllegalArgumentException("source DataSource is required");
        }
        HarnessSqlDialect dialect = HarnessSqlDialect.detect(sourceDs);
        if (dialect != HarnessSqlDialect.SQLITE && dialect != HarnessSqlDialect.H2) {
            throw new IllegalArgumentException("Source database must be SQLite or H2, but detected: " + dialect);
        }
        Set<String> tables = listExistingSourceTables(sourceDs, dialect);
        List<String> tenants = collectDistinctTenants(sourceDs, tables);
        Map<String, Long> rowCounts = new LinkedHashMap<String, Long>();
        long totalRows = 0L;
        try (Connection conn = openSourceReadConnection(sourceDs)) {
            for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                if (!tables.contains(spec.tableName)) {
                    continue;
                }
                long tableTotal = 0L;
                for (String tenantId : tenants) {
                    tableTotal += countRowsForTenant(conn, spec, tenantId);
                }
                rowCounts.put(spec.tableName, Long.valueOf(tableTotal));
                totalRows += tableTotal;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to inspect source database rows: " + ex.getMessage(), ex);
        }
        return new SourceInspection(dialect, tables, tenants, rowCounts, totalRows);
    }

    public static Path normalizeSqliteSourcePath(String raw) {
        String value = requireNonBlank(raw, "--from-sqlite source SQLite URL or file path is required");
        String lower = value.toLowerCase(Locale.ROOT);
        String stripped = value;
        if (lower.startsWith("jdbc:sqlite:")) {
            stripped = value.substring("jdbc:sqlite:".length());
            int queryIdx = stripped.indexOf('?');
            if (queryIdx >= 0) {
                stripped = stripped.substring(0, queryIdx);
            }
            if (stripped.startsWith("file:")) {
                stripped = stripped.substring("file:".length());
            }
        }
        String trimmed = stripped.trim();
        if (trimmed.isEmpty() || ":memory:".equalsIgnoreCase(trimmed)) {
            throw new IllegalArgumentException(
                    "SQLite source path must point to a file-backed database, got: " + raw);
        }
        return Paths.get(trimmed).toAbsolutePath().normalize();
    }

    public static String normalizeH2SourceUrl(String raw) {
        String value = requireNonBlank(raw, "--from-h2 source H2 URL or file path is required");
        if (value.toLowerCase(Locale.ROOT).startsWith("jdbc:h2:")) {
            return value;
        }
        String stripped = value;
        if (stripped.endsWith(".mv.db")) {
            stripped = stripped.substring(0, stripped.length() - ".mv.db".length());
        }
        Path path = Paths.get(stripped).toAbsolutePath().normalize();
        String unixPath = path.toString().replace('\\', '/');
        return "jdbc:h2:file:" + unixPath + HarnessHubDataSourceConfiguration.H2_JDBC_OPTIONS;
    }

    private static HarnessSqlDialect validateDialects(DataSource sourceDs,
                                                      DataSource targetDs,
                                                      HarnessSqlDialect expectedSourceDialect) {
        HarnessSqlDialect sourceDialect = HarnessSqlDialect.detect(sourceDs);
        if (expectedSourceDialect != null) {
            if (sourceDialect != expectedSourceDialect) {
                throw new IllegalArgumentException("Source database must be " + expectedSourceDialect
                        + ", but detected: " + sourceDialect);
            }
        } else if (sourceDialect != HarnessSqlDialect.H2 && sourceDialect != HarnessSqlDialect.SQLITE) {
            throw new IllegalArgumentException("Source database must be SQLite or H2, but detected: " + sourceDialect);
        }
        HarnessSqlDialect targetDialect = HarnessSqlDialect.detect(targetDs);
        if (targetDialect != HarnessSqlDialect.POSTGRESQL) {
            throw new IllegalArgumentException("Target database must be PostgreSQL, but detected: " + targetDialect);
        }
        return sourceDialect;
    }

    private static Set<String> listExistingSourceTables(DataSource sourceDs, HarnessSqlDialect sourceDialect) {
        String sql = sourceDialect == HarnessSqlDialect.SQLITE
                ? H2ToPostgresMigrationSql.SQLITE_LIST_TABLES_SQL
                : H2ToPostgresMigrationSql.H2_LIST_TABLES_SQL;
        Set<String> tables = new LinkedHashSet<String>();
        try (Connection conn = openSourceReadConnection(sourceDs);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString(1);
                if (name != null) {
                    tables.add(name.toLowerCase(Locale.ROOT));
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to inspect source " + sourceDialect
                    + " tables: " + ex.getMessage(), ex);
        }
        return tables;
    }

    private static void initializeTargetPostgresSchema(DataSource targetDs, boolean includeDirectoryTables) {
        try (Connection conn = targetDs.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                HarnessSchemaMigrator.migrate(conn, HarnessSqlDialect.POSTGRESQL);
                HarnessSqlDialect.POSTGRESQL.executeRlsPolicyDdl(conn);
                if (!HarnessSqlDialect.POSTGRESQL.allRlsPoliciesEnforced(conn)) {
                    throw new IllegalStateException("Target PostgreSQL FORCE RLS check failed on core tables");
                }
                conn.commit();
            } catch (SQLException ex) {
                rollbackQuietly(conn);
                throw ex;
            } finally {
                restoreAutoCommitQuietly(conn, originalAutoCommit);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to initialize target PostgreSQL core schema: " + ex.getMessage(), ex);
        }

        new JdbcHarnessWatermarkStore(targetDs, HarnessSqlDialect.POSTGRESQL, "default", true, null, true);
        new JdbcRbacAuthorizer(targetDs, HarnessSqlDialect.POSTGRESQL, true, true);
        new JdbcPeerInboxStore(targetDs, HarnessSqlDialect.POSTGRESQL, "default", true, null, true);
        if (includeDirectoryTables) {
            new JdbcDirectoryCacheStore(targetDs, HarnessSqlDialect.POSTGRESQL, true);
        }
    }

    private static List<String> collectDistinctTenants(DataSource sourceDs, Set<String> sourceTables) {
        Set<String> tenants = new TreeSet<String>();
        try (Connection conn = openSourceReadConnection(sourceDs)) {
            for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                if (!sourceTables.contains(spec.tableName)) {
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
            throw new IllegalStateException("Failed to enumerate tenants in source database: " + ex.getMessage(), ex);
        }
        return new ArrayList<String>(tenants);
    }

    private static void migrateSingleTenant(DataSource sourceDs,
                                            DataSource targetDs,
                                            Set<String> sourceTables,
                                            String tenantId,
                                            boolean dryRun,
                                            Map<String, TableCounters> countersByTable) {
        log.info("Migrating tenant '{}' (dryRun={})", tenantId, Boolean.valueOf(dryRun));
        try (Connection srcConn = openSourceReadConnection(sourceDs);
             Connection pgConn = targetDs.getConnection()) {
            boolean originalAutoCommit = pgConn.getAutoCommit();
            pgConn.setAutoCommit(false);
            try {
                bindTenantRls(pgConn, tenantId);
                for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
                    if (!sourceTables.contains(spec.tableName)) {
                        continue;
                    }
                    TableCounters counters = countersByTable.get(spec.tableName);
                    long migrated = copyTableForTenant(srcConn, pgConn, spec, tenantId);
                    counters.sourceRows += migrated;
                    counters.migratedRows += migrated;
                    if (!dryRun) {
                        long targetCount = countRowsForTenant(pgConn, spec, tenantId);
                        counters.targetRowsAfter += targetCount;
                        if (targetCount < migrated) {
                            throw new IllegalStateException("Row count verification failed for table "
                                    + spec.tableName + " tenant=" + tenantId
                                    + " (source=" + migrated + ", target=" + targetCount + ")");
                        }
                    }
                }
                if (dryRun) {
                    pgConn.rollback();
                } else {
                    pgConn.commit();
                }
            } catch (SQLException ex) {
                rollbackQuietly(pgConn);
                throw new IllegalStateException(
                        "Failed to migrate tenant '" + tenantId + "': " + ex.getMessage(), ex);
            } catch (RuntimeException ex) {
                rollbackQuietly(pgConn);
                throw ex;
            } finally {
                restoreAutoCommitQuietly(pgConn, originalAutoCommit);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Database connection error migrating tenant '" + tenantId + "'", ex);
        }
    }

    private static void bindTenantRls(Connection pgConn, String tenantId) throws SQLException {
        try (PreparedStatement ps = pgConn.prepareStatement(H2ToPostgresMigrationSql.PG_SET_TENANT_SQL)) {
            ps.setString(1, tenantId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("set_config('app.tenant_id', ?, true) returned no row");
                }
            }
        }
    }

    private static long copyTableForTenant(Connection srcConn,
                                           Connection pgConn,
                                           H2ToPostgresMigrationSql.TableSpec spec,
                                           String tenantId) throws SQLException {
        long copied = 0L;
        try (PreparedStatement select = srcConn.prepareStatement(spec.selectRowsByTenantSql);
             PreparedStatement upsert = pgConn.prepareStatement(spec.pgUpsertSql)) {
            select.setString(1, tenantId);
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    bindRow(rs, upsert, spec.columnTypes);
                    upsert.addBatch();
                    copied++;
                    if (copied % 250L == 0L) {
                        upsert.executeBatch();
                    }
                }
            }
            if (copied % 250L != 0L) {
                upsert.executeBatch();
            }
        }
        return copied;
    }

    private static void bindRow(ResultSet rs,
                                PreparedStatement ps,
                                H2ToPostgresMigrationSql.ColumnType[] types) throws SQLException {
        for (int i = 0; i < types.length; i++) {
            int col = i + 1;
            H2ToPostgresMigrationSql.ColumnType type = types[i];
            if (type == H2ToPostgresMigrationSql.ColumnType.STRING || type == H2ToPostgresMigrationSql.ColumnType.JSON) {
                String value = rs.getString(col);
                if (value == null) {
                    ps.setNull(col, Types.VARCHAR);
                } else {
                    ps.setString(col, value);
                }
            } else if (type == H2ToPostgresMigrationSql.ColumnType.INT) {
                Object raw = rs.getObject(col);
                if (raw == null) {
                    ps.setNull(col, Types.INTEGER);
                } else {
                    ps.setInt(col, ((Number) raw).intValue());
                }
            } else if (type == H2ToPostgresMigrationSql.ColumnType.LONG) {
                Object raw = rs.getObject(col);
                if (raw == null) {
                    ps.setNull(col, Types.BIGINT);
                } else {
                    ps.setLong(col, ((Number) raw).longValue());
                }
            }
        }
    }

    private static long countRowsForTenant(Connection conn,
                                           H2ToPostgresMigrationSql.TableSpec spec,
                                           String tenantId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(spec.countRowsByTenantSql)) {
            ps.setString(1, tenantId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static SqliteHarnessDataSource openReadOnlySqliteSource(String raw) {
        Path dbPath = normalizeSqliteSourcePath(raw);
        if (!Files.isRegularFile(dbPath)) {
            throw new IllegalArgumentException(
                    "SQLite source database file does not exist or is not a regular file: " + dbPath);
        }
        return SqliteHarnessDataSource.openReadOnly(dbPath);
    }

    private static Connection openSourceReadConnection(DataSource sourceDs) throws SQLException {
        if (sourceDs instanceof SqliteHarnessDataSource) {
            return ((SqliteHarnessDataSource) sourceDs).openReadConnection();
        }
        return sourceDs.getConnection();
    }

    private static HikariDataSource openPool(String poolName,
                                             String jdbcUrl,
                                             String driverClassName,
                                             String username,
                                             String password) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setJdbcUrl(jdbcUrl);
        config.setDriverClassName(driverClassName);
        if (username != null) {
            config.setUsername(username);
        }
        if (password != null) {
            config.setPassword(password);
        }
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        return new HikariDataSource(config);
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String requireNonBlank(String value, String message) {
        if (!hasText(value)) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private static void rollbackQuietly(Connection conn) {
        try {
            conn.rollback();
        } catch (SQLException ignored) {
            // Preserve primary failure.
        }
    }

    private static void restoreAutoCommitQuietly(Connection conn, boolean originalAutoCommit) {
        try {
            if (conn.getAutoCommit() != originalAutoCommit) {
                conn.setAutoCommit(originalAutoCommit);
            }
        } catch (SQLException ignored) {
            // Preserve primary outcome.
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Best-effort cleanup.
            }
        }
    }

    private static final class TableCounters {
        final boolean presentInSource;
        long sourceRows;
        long migratedRows;
        long targetRowsAfter;

        TableCounters(boolean presentInSource) {
            this.presentInSource = presentInSource;
        }
    }

    /**
     * Read-only preflight inspection snapshot of a SQLite or H2 Harness database.
     */
    public static final class SourceInspection {
        private final HarnessSqlDialect sourceDialect;
        private final Set<String> existingTables;
        private final List<String> tenants;
        private final Map<String, Long> rowCountsByTable;
        private final long totalRows;

        public SourceInspection(HarnessSqlDialect sourceDialect,
                                Set<String> existingTables,
                                List<String> tenants,
                                Map<String, Long> rowCountsByTable,
                                long totalRows) {
            this.sourceDialect = sourceDialect;
            this.existingTables = Collections.unmodifiableSet(new LinkedHashSet<String>(existingTables));
            this.tenants = Collections.unmodifiableList(new ArrayList<String>(tenants));
            this.rowCountsByTable = Collections.unmodifiableMap(new LinkedHashMap<String, Long>(rowCountsByTable));
            this.totalRows = totalRows;
        }

        public HarnessSqlDialect getSourceDialect() {
            return sourceDialect;
        }

        public Set<String> getExistingTables() {
            return existingTables;
        }

        public List<String> getTenants() {
            return tenants;
        }

        public Map<String, Long> getRowCountsByTable() {
            return rowCountsByTable;
        }

        public long getTotalRows() {
            return totalRows;
        }
    }
}
