package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.SqliteHarnessDataSource;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Dedicated lossless migrator copying a local embedded SQLite Harness workspace database
 * ({@code ~/.ai4j/workspaces/<workspaceId>/harness.db}) into a PostgreSQL 15+/17 Hub
 * enforcing {@code FORCE ROW LEVEL SECURITY}.
 */
public final class SqliteToPostgresMigrator {

    private final JdbcToPostgresMigrator delegate = new JdbcToPostgresMigrator();

    public H2ToPostgresMigrationReport migrate(H2ToPostgresMigrationOptions options) {
        return delegate.migrate(options, HarnessSqlDialect.SQLITE);
    }

    public H2ToPostgresMigrationReport migrate(Path sqliteDbPath,
                                               String postgresJdbcUrl,
                                               String postgresUsername,
                                               String postgresPassword,
                                               boolean dryRun) {
        if (sqliteDbPath == null) {
            throw new IllegalArgumentException("SQLite database path is required");
        }
        return migrate(H2ToPostgresMigrationOptions.builder()
                .fromSqlite(sqliteDbPath.toAbsolutePath().normalize().toString())
                .toPostgres(postgresJdbcUrl)
                .postgresUsername(postgresUsername)
                .postgresPassword(postgresPassword)
                .dryRun(dryRun)
                .autoInitializeTargetSchema(true)
                .build());
    }

    public JdbcToPostgresMigrator.SourceInspection inspectSource(DataSource sqliteDataSource) {
        JdbcToPostgresMigrator.SourceInspection inspection = delegate.inspectSource(sqliteDataSource);
        if (inspection.getSourceDialect() != HarnessSqlDialect.SQLITE) {
            throw new IllegalArgumentException("Source database must be SQLite, but detected: "
                    + inspection.getSourceDialect());
        }
        return inspection;
    }

    public JdbcToPostgresMigrator.SourceInspection inspectFile(Path sqliteDbPath) {
        if (sqliteDbPath == null) {
            throw new IllegalArgumentException("SQLite database path is required");
        }
        Path normalized = sqliteDbPath.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) {
            throw new IllegalArgumentException(
                    "SQLite source database file does not exist or is not a regular file: " + normalized);
        }
        try (SqliteHarnessDataSource ds = SqliteHarnessDataSource.openReadOnly(normalized)) {
            return inspectSource(ds);
        }
    }

    public static Path normalizeSqliteSourcePath(String raw) {
        return JdbcToPostgresMigrator.normalizeSqliteSourcePath(raw);
    }
}
