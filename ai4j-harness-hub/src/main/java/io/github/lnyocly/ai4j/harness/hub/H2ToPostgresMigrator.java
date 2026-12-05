package io.github.lnyocly.ai4j.harness.hub;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessWatermarkStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.peer.JdbcPeerInboxStore;
import io.github.lnyocly.ai4j.plugin.auth.directory.JdbcDirectoryCacheStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Smooth, idempotent, tenant-transactional migrator copying all Harness JDBC ledger tables
 * from a single-file H2 database to a PostgreSQL 15+ database enforcing {@code FORCE ROW LEVEL SECURITY}.
 *
 * <p>Executes one atomic transaction per {@code tenant_id} with
 * {@code SELECT set_config('app.tenant_id', ?, true)} as its first statement so migration succeeds
 * even when connected as a non-superuser {@code NOBYPASSRLS} application role.</p>
 */
public final class H2ToPostgresMigrator {

    private static final Logger log = LoggerFactory.getLogger(H2ToPostgresMigrator.class);

    public H2ToPostgresMigrationReport migrate(H2ToPostgresMigrationOptions options) {
        if (options == null) {
            throw new IllegalArgumentException("migration options are required");
        }
        long startNs = System.nanoTime();

        HikariDataSource ownedSource = null;
        HikariDataSource ownedTarget = null;
        DataSource sourceDs = options.getSourceDataSource();
        DataSource targetDs = options.getTargetDataSource();
        String sourceLabel;
        String targetLabel;

        try {
            if (sourceDs == null) {
                String normalizedH2Url = normalizeH2SourceUrl(options.getFromH2());
                ownedSource = openPool("ai4j-migrate-h2", normalizedH2Url, "org.h2.Driver",
                        options.getH2Username(), options.getH2Password());
                sourceDs = ownedSource;
                sourceLabel = HarnessHubDataSourceConfiguration.sanitizeJdbcUrl(normalizedH2Url);
            } else {
                sourceLabel = "datasource:h2";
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

            validateDialects(sourceDs, targetDs);

            Set<String> sourceTables = listExistingH2Tables(sourceDs);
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
                        spec.tableName,
                        c.presentInSource,
                        c.sourceRows,
                        c.migratedRows,
                        c.targetRowsAfter,
                        tableOk
                ));
            }

            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new H2ToPostgresMigrationReport(
                    sourceLabel,
                    targetLabel,
                    options.isDryRun(),
                    allVerified,
                    durationMs,
                    totalSource,
                    totalMigrated,
                    tenants,
                    tableReports
            );
        } finally {
            closeQuietly(ownedSource);
            closeQuietly(ownedTarget);
        }
    }

    static String normalizeH2SourceUrl(String raw) {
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

    private static void validateDialects(DataSource sourceDs, DataSource targetDs) {
        HarnessSqlDialect sourceDialect = HarnessSqlDialect.detect(sourceDs);
        if (sourceDialect != HarnessSqlDialect.H2) {
            throw new IllegalArgumentException("Source database must be H2, but detected: " + sourceDialect);
        }
        HarnessSqlDialect targetDialect = HarnessSqlDialect.detect(targetDs);
        if (targetDialect != HarnessSqlDialect.POSTGRESQL) {
            throw new IllegalArgumentException("Target database must be PostgreSQL, but detected: " + targetDialect);
        }
    }

    private static Set<String> listExistingH2Tables(DataSource sourceDs) {
        Set<String> tables = new LinkedHashSet<String>();
        try (Connection conn = sourceDs.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(H2ToPostgresMigrationSql.H2_LIST_TABLES_SQL)) {
            while (rs.next()) {
                String name = rs.getString(1);
                if (name != null) {
                    tables.add(name.toLowerCase(Locale.ROOT));
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to inspect source H2 tables: " + ex.getMessage(), ex);
        }
        return tables;
    }

    private static void initializeTargetPostgresSchema(DataSource targetDs, boolean includeDirectoryTables) {
        try (Connection conn = targetDs.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                HarnessSqlDialect.POSTGRESQL.executeCoreSchemaDdl(conn);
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

        // Initialize auxiliary Harness tables + FORCE RLS policies idempotently.
        new JdbcHarnessWatermarkStore(targetDs, HarnessSqlDialect.POSTGRESQL, "default", true, null, true);
        new JdbcRbacAuthorizer(targetDs, HarnessSqlDialect.POSTGRESQL, true, true);
        new JdbcPeerInboxStore(targetDs, HarnessSqlDialect.POSTGRESQL, "default", true, null, true);
        if (includeDirectoryTables) {
            new JdbcDirectoryCacheStore(targetDs, HarnessSqlDialect.POSTGRESQL, true);
        }
    }

    private static List<String> collectDistinctTenants(DataSource sourceDs, Set<String> sourceTables) {
        Set<String> tenants = new TreeSet<String>();
        try (Connection conn = sourceDs.getConnection()) {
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
            throw new IllegalStateException("Failed to enumerate tenants in H2 source: " + ex.getMessage(), ex);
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
        try (Connection h2Conn = sourceDs.getConnection();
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
                    long migrated = copyTableForTenant(h2Conn, pgConn, spec, tenantId);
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

    private static long copyTableForTenant(Connection h2Conn,
                                           Connection pgConn,
                                           H2ToPostgresMigrationSql.TableSpec spec,
                                           String tenantId) throws SQLException {
        long copied = 0L;
        try (PreparedStatement select = h2Conn.prepareStatement(spec.selectRowsByTenantSql);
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

    private static long countRowsForTenant(Connection pgConn,
                                           H2ToPostgresMigrationSql.TableSpec spec,
                                           String tenantId) throws SQLException {
        try (PreparedStatement ps = pgConn.prepareStatement(spec.countRowsByTenantSql)) {
            ps.setString(1, tenantId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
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

    private static String requireNonBlank(String value, String message) {
        if (value == null || value.trim().isEmpty()) {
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

    private static void closeQuietly(HikariDataSource ds) {
        if (ds != null) {
            try {
                ds.close();
            } catch (RuntimeException ignored) {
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
}
