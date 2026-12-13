package io.github.lnyocly.ai4j.harness;

import java.nio.file.Path;

/**
 * Factory creating embedded SQLite {@link JdbcHarnessStore} instances configured with
 * {@link SqliteHarnessDataSource}, WAL durability, per-connection PRAGMAs, single-writer
 * {@code BEGIN IMMEDIATE} serialization, and versioned {@link HarnessSchemaMigrator}
 * initialization.
 */
public final class SqliteHarnessStoreFactory {

    private SqliteHarnessStoreFactory() {
    }

    /** Resolves {@code ~/.ai4j/workspaces/<workspaceId>/harness.db}. */
    public static Path defaultDatabasePath(String workspaceId) {
        return SqliteHarnessDataSource.defaultDatabasePath(workspaceId);
    }

    /** Resolves {@code ~/.ai4j/native} (or {@code -Dai4j.sqlite.tmpdir=...}). */
    public static Path defaultNativeTmpDir() {
        return SqliteHarnessDataSource.defaultNativeTmpDir();
    }

    /** Creates a hardened {@link SqliteHarnessDataSource} at {@code databasePath}. */
    public static SqliteHarnessDataSource createDataSource(Path databasePath) {
        return new SqliteHarnessDataSource(databasePath);
    }

    /** Creates a hardened {@link SqliteHarnessDataSource} with an explicit native tmpdir override. */
    public static SqliteHarnessDataSource createDataSource(Path databasePath, Path nativeTmpDir) {
        return new SqliteHarnessDataSource(databasePath, nativeTmpDir);
    }

    /** Creates a hardened {@link SqliteHarnessDataSource} with explicit native tmpdir and busy timeout. */
    public static SqliteHarnessDataSource createDataSource(Path databasePath,
                                                           Path nativeTmpDir,
                                                           int busyTimeoutMillis) {
        return new SqliteHarnessDataSource(databasePath, nativeTmpDir, busyTimeoutMillis);
    }

    /** Opens a local SQLite {@link JdbcHarnessStore} at {@code databasePath} for harness {@code "default"}. */
    public static JdbcHarnessStore open(Path databasePath) {
        return open(databasePath, "default");
    }

    /** Opens a local SQLite {@link JdbcHarnessStore} at {@code databasePath} for {@code harnessId}. */
    public static JdbcHarnessStore open(Path databasePath, String harnessId) {
        return open(databasePath, null, null, harnessId);
    }

    /**
     * Opens a local SQLite {@link JdbcHarnessStore} with explicit native tmpdir, optional tenant pin,
     * and harness id.
     */
    public static JdbcHarnessStore open(Path databasePath,
                                        Path nativeTmpDir,
                                        String tenantId,
                                        String harnessId) {
        SqliteHarnessDataSource dataSource = createDataSource(databasePath, nativeTmpDir);
        JdbcHarnessStore.Builder builder = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .dialect(HarnessSqlDialect.SQLITE)
                .harnessId(harnessId == null || harnessId.trim().isEmpty() ? "default" : harnessId.trim())
                .autoInitializeSchema(true)
                .autoMigrateLegacyState(true);
        if (tenantId != null && !tenantId.trim().isEmpty()) {
            builder.tenantId(tenantId.trim());
        }
        return builder.build();
    }

    /** Opens a workspace-scoped local SQLite store at {@code ~/.ai4j/workspaces/<workspaceId>/harness.db}. */
    public static JdbcHarnessStore openForWorkspace(String workspaceId) {
        return openForWorkspace(workspaceId, "default");
    }

    /** Opens a workspace-scoped local SQLite store for a specific {@code harnessId}. */
    public static JdbcHarnessStore openForWorkspace(String workspaceId, String harnessId) {
        return open(defaultDatabasePath(workspaceId), harnessId);
    }
}
